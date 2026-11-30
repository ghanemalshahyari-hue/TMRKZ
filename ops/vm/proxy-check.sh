#!/usr/bin/env sh
# https entry point check (owner, 30 Nov 2026) — READ-ONLY: changes nothing, prints no secret. Run on the VM in the TMRKZ folder:
#   cd /data/TMRKZ && sudo sh ops/vm/proxy-check.sh
# It answers: why the proxy reports «unhealthy», what its log says, and whether the page, every script file and the API come
# through https the same as straight from the web container (compare with ops/vm/page-check.sh).
cd /data/TMRKZ 2>/dev/null || cd "$(dirname "$0")/../.." || exit 1
S="$(grep -E '^TMRKZ_HTTPS_PORT=' .env 2>/dev/null | cut -d= -f2 | tr -d '\r')"; S="${S:-443}"
U="$(grep -E '^TMRKZ_PUBLIC_URL=' .env 2>/dev/null | cut -d= -f2 | tr -d '\r')"; HN="${U#https://}"; HN="${HN%%/*}"; HN="${HN%%:*}"
echo "== 1. why the proxy is unhealthy (nginx -t)"; docker compose exec -T proxy nginx -t 2>&1 | tail -4
echo "== 2. proxy log (not 200/304)"; docker compose logs --no-log-prefix --tail 80 proxy 2>&1 | grep -vE '" (200|304) ' | tail -12
echo "== 3. the page through https://$HN (port $S on this server)"
H="$(curl -sk -m 15 --resolve "$HN:$S:127.0.0.1" "https://$HN:$S/")"
printf 'index.html: %s bytes\n' "$(printf '%s' "$H" | wc -c | tr -d ' ')"
for a in $(printf '%s' "$H" | grep -oE '/assets/[^"]+\.(js|css)' | sort -u); do
  curl -sk -m 60 -o /dev/null -w "$a %{http_code} %{size_download} bytes %{time_total}s\n" --resolve "$HN:$S:127.0.0.1" "https://$HN:$S$a"
done
curl -sk -m 15 -o /dev/null -w "/api/v1/auth/status %{http_code}\n" --resolve "$HN:$S:127.0.0.1" "https://$HN:$S/api/v1/auth/status"
echo "== 4. certificate files (names and sizes)"
D="$(grep -E '^TMRKZ_TLS_DIR=' .env 2>/dev/null | cut -d= -f2 | tr -d '\r')"; ls -l "${D:-./ops/tls/private}" 2>&1 | tail -8
echo "== end"
