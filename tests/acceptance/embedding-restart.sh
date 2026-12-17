#!/usr/bin/env sh
# An allowed site may still frame TMRKZ right after the web container restarts (ADR-135).
#   sh tests/acceptance/embedding-restart.sh
# It runs the real ops/local/map-worker.sh and frontend/nginx.conf in a container of its own, beside a stand-in backend that
# answers only the embedding list. Own network, own names, no published port; the running installation is not touched.
set -eu
cd "$(dirname "$0")/../.."
export MSYS_NO_PATHCONV=1
ROOT="$(pwd -W 2>/dev/null || pwd)"
IMG=nginx:1.28.3-alpine
T=tmrkz-embedtest
SITE=https://portal.example
failed=0

clean() { docker rm -f "$T-web" "$T-backend" "$T-keycloak" >/dev/null 2>&1 || true; docker network rm "$T" >/dev/null 2>&1 || true; }
trap clean EXIT INT TERM
clean

ok() { echo "  ok    $1"; }
bad() { echo "  FAIL  $1"; failed=$((failed + 1)); }

# the stand-in backend: answers with the given list on /api/v1/system/embedding/csp
backend_says() {
  docker exec "$T-backend" sh -c "printf 'server { listen 8080; location / { default_type text/plain; return 200 \"%s\"; } }\n' \"$1\" > /etc/nginx/conf.d/default.conf && nginx -s reload" >/dev/null 2>&1
}
# a backend still building or starting: its container is there, nothing listens yet
backend_silent() { docker exec "$T-backend" sh -c "echo 'server { listen 8081; }' > /etc/nginx/conf.d/default.conf && nginx -s reload" >/dev/null 2>&1; }
# what a browser reads: the ancestors of the application's page and of the sign-in pages
ancestors() { docker exec "$T-web" sh -c "wget -S -qO /dev/null http://127.0.0.1$1 2>&1" 2>/dev/null | tr -d '\r' | sed -n 's/.*frame-ancestors \([^;]*\).*/\1/p' | tail -1; }
frame_options() { docker exec "$T-web" sh -c 'wget -S -qO /dev/null http://127.0.0.1/ 2>&1' 2>/dev/null | tr -d '\r' | sed -n 's/.*X-Frame-Options: *//p' | tail -1; }
answers() { i=0; until docker exec "$T-web" wget -qO- http://127.0.0.1/healthz >/dev/null 2>&1; do i=$((i + 1)); [ "$i" -lt 30 ] || return 1; sleep 1; done; }
# seconds until the page's ancestors match, at most $2
within() { i=0; while [ "$i" -le "$2" ]; do ancestors / | grep -q -- "$1" && { echo "$i"; return 0; }; sleep 1; i=$((i + 1)); done; return 1; }

docker network create "$T" >/dev/null
docker run -d --pull never --name "$T-backend" --network "$T" --network-alias backend "$IMG" >/dev/null
docker run -d --pull never --name "$T-keycloak" --network "$T" --network-alias keycloak --entrypoint /bin/sh "$IMG" \
  -c "echo 'server { listen 8080; location / { return 200 ok; } }' > /etc/nginx/conf.d/default.conf && exec nginx -g 'daemon off;'" >/dev/null
sleep 1
backend_says "'self' $SITE"
docker run -d --pull never --name "$T-web" --network "$T" --entrypoint /bin/sh \
  -v "$ROOT/frontend/nginx.conf:/etc/nginx/conf.d/default.conf:ro" \
  -v "$ROOT/${MAP_WORKER:-ops/local/map-worker.sh}:/etc/tmrkz/map-worker.sh:ro" \
  "$IMG" /etc/tmrkz/map-worker.sh nginx -g 'daemon off;' >/dev/null
answers || { bad "the web container does not answer"; docker logs --tail 20 "$T-web"; exit 1; }

echo "1. first start, the backend answers"
if s="$(within "$SITE" 45)"; then
  [ "$s" -le 6 ] && ok "the site is allowed after ${s}s" || bad "the site is allowed only after ${s}s (the page is refused until then)"
else bad "the site is never allowed: $(ancestors /)"; fi

echo "2. the web container restarts while the backend is still starting"
backend_silent
docker restart -t 1 "$T-web" >/dev/null
answers || { bad "no answer after the restart"; docker logs --tail 20 "$T-web"; exit 1; }
case "$(ancestors /)" in *"$SITE"*) ok "the page may still be framed by the site" ;; *) bad "the page refuses the site: $(ancestors /)" ;; esac
case "$(ancestors /auth/realms/x)" in *"$SITE"*) ok "the sign-in pages may still be framed by the site" ;; *) bad "the sign-in pages refuse the site: $(ancestors /auth/realms/x)" ;; esac
[ -z "$(frame_options)" ] && ok "no X-Frame-Options while a site is allowed" || bad "X-Frame-Options: $(frame_options)"

echo "3. the site is removed from the list"
backend_says "'none'"
if s="$(within "'none'" 45)"; then ok "every frame is refused again after ${s}s"; else bad "the removed site is still allowed: $(ancestors /)"; fi
[ "$(frame_options)" = DENY ] && ok "X-Frame-Options DENY again" || bad "X-Frame-Options: $(frame_options)"
docker restart -t 1 "$T-web" >/dev/null; answers
[ "$(ancestors /)" = "'none'" ] && ok "a restart does not bring the removed site back" || bad "after a restart: $(ancestors /)"

echo "4. an answer that is not a list of https sites is not written into the configuration"
backend_says "'self' https://a.example; script-src *"
sleep 35
[ "$(ancestors /)" = "'none'" ] && ok "refused" || bad "written: $(ancestors /)"

[ "$failed" -eq 0 ] && echo "embedding after a restart: all passed" || { echo "embedding after a restart: $failed failed"; exit 1; }
