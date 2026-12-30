#!/usr/bin/env sh
# Certificates are never lost to an update (ADR-145, owner 29 Dec 2026: «each time we update we lose the certificate»).
# start.sh runs this before the containers start; it can be run at any time:
#   sh ops/tls/keep-certificates.sh                  save, put back what is missing, say what expires soon
#   sh ops/tls/keep-certificates.sh forget <file>    a trusted issuer removed on purpose: its saved copy goes too, so it stays away
#
# Kept: the https certificate (TMRKZ_TLS_DIR) and the issuers trusted for the directory and Keycloak (the two default folders
# and TMRKZ_TRUSTSTORE_DIR), in backups/certificates — a folder no update tool writes to. Missing ones come from there, or the first time from the
# backups an earlier update made on this machine. A file that is present is never overwritten, except a temporary certificate.
# With https on and no certificate anywhere, a temporary one is made so that the site still opens (browsers warn about it), with the
# request (server.csr) for the organisation's CA beside it. Only the organisation's CA can issue one that browsers accept.
# Prints no key and no password.
set -eu
export MSYS_NO_PATHCONV=1
cd "$(dirname "$0")/../.."
value() { sed -n "s/^$1=//p" .env 2>/dev/null | tail -n 1 | tr -d '\r' | tr -d "'\""; }
say() { echo "  certificates: $*"; }
command -v openssl >/dev/null 2>&1 || { say "openssl is not on this machine; nothing was checked"; exit 0; }
umask 077
SAFE=backups/certificates
G=ops/local/.generated
TLS="$(value TMRKZ_TLS_DIR)"; TLS="${TLS:-./ops/tls/private}"
TRUST="$(value TMRKZ_TRUSTSTORE_DIR)"
if [ "${1:-}" = forget ]; then
  case "${2:-}" in ''|*/*) echo "usage: sh ops/tls/keep-certificates.sh forget <file name>" >&2; exit 2 ;; esac
  n=0
  for s in "$SAFE"/trust-*; do if [ -f "$s/$2" ]; then rm -f "$s/$2"; n=$((n + 1)); fi; done
  say "$2: $n saved copies removed; delete the file in the trust folder too"
  exit 0
fi
[ $# -eq 0 ] || { echo "usage: sh ops/tls/keep-certificates.sh [forget <file name>]" >&2; exit 2; }
# both default folders always (the backend and Keycloak have different ones when .env names none), and the one .env names
set -- ./ops/keycloak/truststores "./$G/truststore"
case "${TRUST%/}" in ''|./ops/keycloak/truststores|ops/keycloak/truststores|"./$G/truststore"|"$G/truststore") ;; *) set -- "$@" "${TRUST%/}" ;; esac

RESTORED=0
valid() { openssl x509 -in "$1" -noout -checkend 0 >/dev/null 2>&1; }
pair() {   # $1 folder: server.crt is valid now and belongs to server.key
  [ -s "$1/server.crt" ] && [ -s "$1/server.key" ] && valid "$1/server.crt" || return 1
  [ "$(openssl x509 -in "$1/server.crt" -noout -pubkey 2>/dev/null)" = "$(openssl pkey -in "$1/server.key" -pubout 2>/dev/null)" ]
}
TLSFILES="server.crt server.key ca-chain.pem server.csr csr.cnf"
put() {    # $1 from $2 to: the https files that exist
  mkdir -p "$2"
  for f in $TLSFILES; do [ ! -f "$1/$f" ] || cp -p "$1/$f" "$2/$f.new"; done
  for f in $TLSFILES; do [ ! -f "$2/$f.new" ] || mv -f "$2/$f.new" "$2/$f"; done
  chmod 600 "$2/server.key"
}

# ---- 1. https
URL="$(value TMRKZ_PUBLIC_URL)"; HOST=""
case "$URL" in https://*) HOST="${URL#https://}"; HOST="${HOST%%/*}"; HOST="${HOST%%:*}" ;; esac
# the certificate is for this installation's address; openssl's IP check answers «does match» to a name, so each has its own check
case "$HOST" in *[!0-9.]*) CHECK=-checkhost ;; *) CHECK=-checkip ;; esac
named() { [ -z "$HOST" ] || openssl x509 -in "$1/server.crt" -noout $CHECK "$HOST" 2>/dev/null | grep -q "does match"; }
if pair "$TLS" && [ ! -f "$TLS/temporary" ]; then
  if ! cmp -s "$TLS/server.crt" "$SAFE/https/server.crt" || ! cmp -s "$TLS/server.key" "$SAFE/https/server.key"; then
    if [ -s "$SAFE/https/server.crt" ]; then rm -rf "$SAFE/https-previous"; mv "$SAFE/https" "$SAFE/https-previous"; fi
    put "$TLS" "$SAFE/https"; say "the https certificate is saved in $SAFE/https"
  fi
elif [ ! -s "$TLS/server.crt" ] || [ ! -s "$TLS/server.key" ] || [ -f "$TLS/temporary" ]; then
  FROM=""
  for d in "$SAFE/https" $(ls -1dt backups/*/*/before/ops/tls/private backups/*/*/tree/ops/tls/private backups/*/*/ops/tls/private 2>/dev/null); do
    if pair "$d" && named "$d"; then FROM="$d"; break; fi
  done
  if [ -n "$FROM" ]; then
    put "$FROM" "$TLS"; rm -f "$TLS/temporary"; RESTORED=1
    [ "$FROM" = "$SAFE/https" ] || put "$TLS" "$SAFE/https"
    say "the https certificate was missing: put back from $FROM"
  elif [ -n "$HOST" ] && ! { [ -f "$TLS/temporary" ] && pair "$TLS"; }; then
    # none anywhere: a temporary one on the key of the request, so the certificate issued for that request fits later
    if [ ! -s "$TLS/server.key" ]; then
      mkdir -p "$TLS"; openssl genpkey -algorithm RSA -pkeyopt rsa_keygen_bits:2048 -out "$TLS/server.key" 2>/dev/null
    fi
    case "$HOST" in *[!0-9.]*) kind=DNS ;; *) kind=IP ;; esac
    printf '[req]\nprompt = no\ndistinguished_name = dn\nreq_extensions = ext\n[dn]\nCN = %s\n[ext]\nsubjectAltName = %s:%s\nkeyUsage = critical, digitalSignature, keyEncipherment\nextendedKeyUsage = serverAuth\n' \
      "$HOST" "$kind" "$HOST" > "$TLS/temporary.cnf"
    [ -s "$TLS/server.csr" ] || { cp "$TLS/temporary.cnf" "$TLS/csr.cnf"; openssl req -new -sha256 -key "$TLS/server.key" -config "$TLS/csr.cnf" -out "$TLS/server.csr"; }
    openssl req -x509 -sha256 -days 90 -key "$TLS/server.key" -config "$TLS/temporary.cnf" -extensions ext -out "$TLS/server.crt" 2>/dev/null
    rm -f "$TLS/temporary.cnf"; : > "$TLS/temporary"; RESTORED=1
    say "NO https certificate on this machine: a TEMPORARY one was made for $HOST. Browsers will warn."
    say "send $TLS/server.csr to the organisation's CA, then install what it issues in «إدارة النظام ← الشهادات»"
  fi
else
  say "the https certificate in $TLS is expired or does not match its key; it was left as it is"
fi
if [ -s "$TLS/server.crt" ] && ! openssl x509 -in "$TLS/server.crt" -noout -checkend 2592000 >/dev/null 2>&1; then
  say "the https certificate ends $(openssl x509 -in "$TLS/server.crt" -noout -enddate | cut -d= -f2): renew it"
fi

# ---- 2. the issuers trusted for the directory and Keycloak
certs_in() { ls -1 "$1" 2>/dev/null | grep -iE '\.(pem|crt|cer)$' || true; }
for dir in "$@"; do
  slot="$SAFE/trust-$(basename "$dir")"
  if [ ! -d "$slot" ]; then   # the first time: what an earlier update took away
    rel="${dir#./}"; mkdir -p "$slot"
    for old in $(ls -1dt backups/*/*/before/"$rel" backups/*/*/tree/"$rel" backups/*/*/"$rel" 2>/dev/null); do
      certs_in "$old" | while IFS= read -r f; do [ -f "$slot/$f" ] || cp -p "$old/$f" "$slot/$f"; done
    done
  fi
  certs_in "$slot" | while IFS= read -r f; do
    [ ! -s "$dir/$f" ] || continue
    if valid "$slot/$f"; then mkdir -p "$dir"; cp -p "$slot/$f" "$dir/$f"; chmod 644 "$dir/$f"; echo "$f"; fi
  done > "$SAFE/.back"
  if [ -s "$SAFE/.back" ]; then
    RESTORED=1; say "put back in $dir: $(tr '\n' ' ' < "$SAFE/.back")"
    say "(one removed on purpose: sh ops/tls/keep-certificates.sh forget <file>)"
  fi
  rm -f "$SAFE/.back"
  certs_in "$dir" | while IFS= read -r f; do
    ! grep -q "PRIVATE KEY" "$dir/$f" || continue
    cmp -s "$dir/$f" "$slot/$f" || cp -p "$dir/$f" "$slot/$f"
  done
  # the containers read these folders under their own accounts
  [ ! -d "$dir" ] || chmod a+rx "$dir" 2>/dev/null || true
done
if [ $RESTORED = 1 ]; then mkdir -p "$G"; : > "$G/certificates-restored"; fi
exit 0
