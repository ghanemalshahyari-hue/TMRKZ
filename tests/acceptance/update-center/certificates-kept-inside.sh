#!/bin/sh
bad=0; ok() { if eval "$2"; then echo "  ok    $1"; else echo "  FAIL  $1"; bad=1; fi; }
echo "== the browser update's rules"
mkdir /tmp/o; javac -nowarn -d /tmp/o /install/ops/update/UpdateWorker.java /t/CertificatesKeptTest.java 2>&1 | grep -v "^Note"
TMRKZ_INSTALL_DIR=/install java -cp /tmp/o CertificatesKeptTest || bad=1
echo "== the save and restore"
A=/tmp/app; mkdir -p $A/ops/tls $A/ops/keycloak/truststores; cp /install/ops/tls/*.sh $A/ops/tls/; cd $A || exit 1
printf 'TMRKZ_PUBLIC_URL=https://tmrkz.example.local\n' > .env; K="sh ops/tls/keep-certificates.sh"; T=ops/keycloak/truststores; P=ops/tls/private
mk() { openssl req -x509 -newkey rsa:2048 -nodes -days "${3:-400}" -subj "/CN=$2" -addext "subjectAltName=DNS:$2" -keyout "$1.key" -out "$1.crt" 2>/dev/null; }
mk /tmp/ca "Test CA"; mk /tmp/ca2 "Old backup CA"; mk /tmp/web tmrkz.example.local; mk /tmp/other other.example.local
sum() { cat $P/server.crt $P/server.key | sha256sum; }
cp /tmp/ca.crt $T/ca.pem; mkdir -p $P; cp /tmp/web.crt $P/server.crt; cp /tmp/web.key $P/server.key; W=$(sum)
$K >/dev/null; ok "both are saved" '[ -s backups/certificates/https/server.key ] && [ -s backups/certificates/trust-truststores/ca.pem ]'
ok "the saved key is readable by its owner only" '[ "$(stat -c %a backups/certificates/https/server.key)" = 600 ]'
rm -rf ops/keycloak ops/tls/private; out=$($K); echo "$out" | sed 's/^/        /'
ok "the whole folders gone: the directory's issuer is back" 'cmp -s /tmp/ca.crt $T/ca.pem'
ok "the same https certificate and key are back" '[ "$(sum)" = "$W" ]'
ok "the start is told to restart what runs" '[ -f ops/local/.generated/certificates-restored ]'
ok "no key is printed" '! echo "$out" | grep -q PRIVATE'
rm -f ops/local/.generated/certificates-restored; $K >/dev/null; ok "nothing missing: nothing is restarted" '[ ! -f ops/local/.generated/certificates-restored ]'
rm -f $T/ca.pem; $K forget ca.pem >/dev/null; $K >/dev/null; ok "an issuer removed on purpose stays away" '[ ! -e $T/ca.pem ]'
mk /tmp/web2 tmrkz.example.local; cp /tmp/web2.crt $P/server.crt; cp /tmp/web2.key $P/server.key; $K >/dev/null
ok "a renewed certificate replaces the saved one, the previous is kept" 'cmp -s /tmp/web2.crt backups/certificates/https/server.crt && cmp -s /tmp/web.crt backups/certificates/https-previous/server.crt'
echo "== what an update took away before this version"
rm -rf backups $T $P; mkdir -p backups/updates/u1/before/$T backups/updates/u1/before/$P backups/updates/u0/before/$P $T
cp /tmp/ca2.crt backups/updates/u1/before/$T/dc.pem; cp /tmp/web.crt backups/updates/u0/before/$P/server.crt; cp /tmp/web.key backups/updates/u0/before/$P/server.key
cp /tmp/other.crt backups/updates/u1/before/$P/server.crt; cp /tmp/other.key backups/updates/u1/before/$P/server.key; $K >/dev/null
ok "the issuer is found in the update's own backup" 'cmp -s /tmp/ca2.crt $T/dc.pem'
ok "the https certificate too, and never one made for another name" '[ "$(sum)" = "$W" ]'
echo "== no certificate anywhere"
rm -rf backups $P; $K | sed 's/^/        /'
ok "a temporary one opens the site, for its name" 'openssl x509 -in $P/server.crt -noout -checkhost tmrkz.example.local | grep -q "does match"'
ok "the request for the organisation's CA is ready, on the same key" '[ "$(openssl req -in $P/server.csr -noout -pubkey)" = "$(openssl pkey -in $P/server.key -pubout)" ]'
ok "a temporary one is not kept as the real one" '[ ! -e backups/certificates/https ]'
S=$(sum); $K >/dev/null; ok "it is not made again at every start" '[ "$(sum)" = "$S" ]'
mkdir -p backups/updates/u2/before/$P; cp /tmp/web.crt backups/updates/u2/before/$P/server.crt; cp /tmp/web.key backups/updates/u2/before/$P/server.key; $K >/dev/null
ok "the real one replaces it when found" '[ "$(sum)" = "$W" ] && [ ! -e $P/temporary ]'
rm -rf backups $P; printf 'TMRKZ_PUBLIC_URL=http://127.0.0.1:8088\n' > .env; $K >/dev/null; ok "without https nothing is made" '[ ! -e $P/server.crt ]'
[ $bad = 0 ] && echo "ALL PASSED" || echo FAILED; exit $bad
