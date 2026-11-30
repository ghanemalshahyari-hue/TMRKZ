#!/usr/bin/env sh
# Puts back the https certificate and the generated files an update removed (owner, 30 Nov 2026: on the VM the drag update replaced
# ops/, and with it ops/tls/private — the proxy kept serving only from memory — and possibly ops/local/.generated).
#   cd /data/TMRKZ && sudo sh ops/vm/tls-restore.sh
# Safe: copies a saved certificate only when it has not expired and its key matches it; restores ONLY missing generated files
# (never overwrites); restarts the proxy only after a verified certificate is in place; prints no key or secret.
cd /data/TMRKZ 2>/dev/null || cd "$(dirname "$0")/../.." || exit 1
D="$(grep -E '^TMRKZ_TLS_DIR=' .env 2>/dev/null | cut -d= -f2 | tr -d '\r')"; D="${D:-./ops/tls/private}"
mkdir -p "$D"

echo "== 1. https certificate in $D"
if [ -s "$D/server.crt" ] && [ -s "$D/server.key" ]; then
  echo "present"
else
  PICK=""
  U="$(grep -E '^TMRKZ_PUBLIC_URL=' .env 2>/dev/null | cut -d= -f2 | tr -d '\r')"; HN="${U#https://}"; HN="${HN%%/*}"; HN="${HN%%:*}"
  # only TMRKZ's own folders, and only a certificate issued for this installation's name
  for c in $(find /data/TMRKZ /data/tmrkz-incoming -name server.crt -size +0 2>/dev/null | xargs -r ls -t 2>/dev/null); do
    dir="$(dirname "$c")"
    [ -s "$dir/server.key" ] || continue
    if [ -n "$HN" ] && ! openssl x509 -noout -text -in "$c" 2>/dev/null | grep -q "$HN"; then echo "  skipped (not for $HN): $dir"; continue; fi
    if ! openssl x509 -checkend 0 -noout -in "$c" >/dev/null 2>&1; then echo "  skipped (expired): $dir"; continue; fi
    a="$(openssl x509 -noout -pubkey -in "$c" 2>/dev/null | sha256sum)"
    b="$(openssl pkey -pubout -in "$dir/server.key" 2>/dev/null | sha256sum)"
    [ "$a" = "$b" ] || { echo "  skipped (key does not match): $dir"; continue; }
    PICK="$dir"; break
  done
  if [ -z "$PICK" ]; then
    echo "NO saved certificate found. https keeps working only until the proxy restarts: do not restart the VM."
    echo "A new certificate is needed: «إعدادات النظام ← الشهادات» (or ops/tls/make-csr.sh), issued by the organisation's CA."
  else
    echo "restoring from: $PICK"
    openssl x509 -noout -subject -enddate -in "$PICK/server.crt" 2>/dev/null | sed 's/^/  /'
    cp -p "$PICK/server.crt" "$PICK/server.key" "$D/" && chmod 600 "$D/server.key" && echo "copied server.crt and server.key"
  fi
fi

echo "== 2. generated files (ops/local/.generated)"
G=ops/local/.generated
if [ -s "$G/release-trust.pub" ]; then
  echo "present"
else
  SRC="$(find /data/TMRKZ -path '*ops/local/.generated/release-trust.pub' -not -path '/data/TMRKZ/ops/*' 2>/dev/null | xargs -r ls -t 2>/dev/null | head -1)"
  if [ -n "$SRC" ]; then
    mkdir -p "$G" && cp -rpn "$(dirname "$SRC")/." "$G/" && echo "restored the missing files from $(dirname "$SRC")"
  else
    echo "no saved copy found (the browser update centre then asks to approve an unsigned folder)"
  fi
fi

echo "== 3. proxy"
if [ -s "$D/server.crt" ] && [ -s "$D/server.key" ]; then
  if docker compose exec -T proxy nginx -t >/dev/null 2>&1; then
    docker compose exec -T proxy nginx -s reload && echo "proxy reloaded"
  else
    echo "the proxy does not see the files (its folder was replaced): restarting it"; docker compose restart proxy >/dev/null 2>&1; sleep 8
  fi
  docker compose exec -T proxy nginx -t 2>&1 | tail -1
fi
docker compose ps proxy --format '{{.Service}} {{.Status}}' 2>&1
echo "== 4. update worker (loads the current code: «مركز التحديث» then also takes an unsigned folder with your approval)"
docker compose restart maintenance >/dev/null 2>&1 && echo "maintenance restarted"
echo "== end"
