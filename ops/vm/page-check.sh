#!/usr/bin/env sh
# Empty page check (owner, 30 Nov 2026) — READ-ONLY: changes nothing, prints no secret. Run on the VM in the TMRKZ folder:
#   cd /data/TMRKZ && sudo sh ops/vm/page-check.sh
# It answers: which release is installed, did the web build succeed, is the page and every script file it names served, is it the
# build with the empty-screen panel, is the map package there.
cd "$(dirname "$0")/../.." || exit 1
P="$(grep -E '^TMRKZ_HTTP_PORT=' .env 2>/dev/null | cut -d= -f2 | tr -d '\r')"; P="${P:-8088}"
echo "== 1. installed release"; head -c 160 release/RELEASE.json 2>/dev/null || echo "(no release/RELEASE.json)"; echo
echo "== 2. containers"; docker compose ps --format '{{.Service}} {{.State}} {{.Status}}' 2>&1 | head -14
echo "== 3. web build (last result)"; docker compose logs --no-log-prefix --tail 60 web-build 2>&1 | grep -E '\[web\]|error TS|ERROR|FAILED' | tail -6
echo "== 4. backend"; docker compose logs --no-log-prefix --tail 400 backend 2>&1 | grep -E 'Started TmrkzApplication|\[backend\]|ERROR|Exception' | tail -5
echo "== 5. the page on 127.0.0.1:$P"
H="$(curl -s -m 10 "http://127.0.0.1:$P/")"
printf 'index.html: %s bytes\n' "$(printf '%s' "$H" | wc -c | tr -d ' ')"
NEW=0
for a in $(printf '%s' "$H" | grep -oE '/assets/[^"]+\.(js|css)' | sort -u); do
  B="$(curl -s -m 20 "http://127.0.0.1:$P$a")"
  printf '%s %s bytes\n' "$a" "$(printf '%s' "$B" | wc -c | tr -d ' ')"
  case "$a" in *.js) printf '%s' "$B" | grep -q 'screen-watch' && NEW=1 ;; esac
done
[ "$NEW" = 1 ] && echo "served build: NEW (has the empty-screen panel)" || echo "served build: OLD (no empty-screen panel) - the update is not live"
echo "== 6. map package and switches"
ls map-data/runtime/current/manifest.json 2>/dev/null || echo "(no map-data/runtime/current/manifest.json)"
grep -E '^TMRKZ_MAP_ROOT=|^TMRKZ_STATIONING_V3=|^TMRKZ_PUBLIC_URL=' .env 2>/dev/null | tr -d '\r'
echo "== end"
