#!/usr/bin/env sh
# A throw-away copy of this installation for trying changes on the real screens, never on :8088. It restores a database dump into a
# database of its own, with its own OpenFGA (in memory) and no directory, Keycloak or HR secret, serves the web build of this folder,
# and is removed whole.
#   sh ops/local/trial-copy.sh up <dump> [port]     then sign in with: sh ops/local/trial-copy.sh session <person id or username>
#   sh ops/local/trial-copy.sh down
set -eu
export MSYS_NO_PATHCONV=1
cd "$(dirname "$0")/../.."
HERE="$(pwd -W 2>/dev/null || pwd)"
N=tmrkz-trial
PORT="${3:-8099}"
sql() { docker exec -i "$N-db" psql -X -q -U tmrkz -d tmrkz -At "$@"; }
down() {
  docker rm -f "$N-web" "$N-backend" "$N-fga" "$N-db" >/dev/null 2>&1 || true
  docker network rm "$N" "$N-edge" >/dev/null 2>&1 || true
}
case "${1:-}" in
  down) down; echo "[trial] removed"; exit 0 ;;
  session)
    TOKEN="trial-$(date +%s)-$$"
    HASH="$(printf %s "$TOKEN" | sha256sum | cut -d' ' -f1)"
    sql -v who="$2" -v hash="$HASH" <<'SQL' >/dev/null
insert into user_session(id, person_id, created_at, last_seen_at, expires_at, authenticated_at)
select :'hash', id, now(), now(), now() + interval '8 hours', now() from person where username = :'who' or id::text = :'who';
SQL
    echo "$TOKEN"; exit 0 ;;
  sql) sql -c "$2"; exit 0 ;;
  up) ;;
  *) sed -n '2,8p' "$0"; exit 2 ;;
esac
DUMP="$2"
[ "$PORT" != 8088 ] || { echo "8088 is the installation itself" >&2; exit 2; }
[ -s "$DUMP" ] || { echo "no dump at $DUMP" >&2; exit 2; }
down
docker network create --internal "$N" >/dev/null
docker network create "$N-edge" >/dev/null
docker run -d --pull never --name "$N-db" --network "$N" --network-alias db -e POSTGRES_DB=tmrkz -e POSTGRES_USER=tmrkz -e POSTGRES_PASSWORD=trial \
  postgis/postgis:17-3.5-alpine >/dev/null
docker run -d --pull never --name "$N-fga" --network "$N" --network-alias openfga openfga/openfga:v1.8.16 run --datastore-engine memory \
  --authn-method preshared --authn-preshared-keys trial-key --playground-enabled=false --log-level warn >/dev/null
until docker exec "$N-db" pg_isready -U tmrkz -d tmrkz >/dev/null 2>&1; do sleep 1; done
sleep 3
echo "[trial] restoring the database …"
docker exec -i "$N-db" pg_restore -U tmrkz -d tmrkz --clean --if-exists --no-owner --no-privileges < "$DUMP" 2>/dev/null || true
# nothing of the installation's outside connections, and nothing it had queued, leaves this copy
sql -c "update hr_source set enabled = false; delete from integration_setting; delete from user_session; truncate authz_tuple; update authz_sync_state set store_id = null, model_id = null" 2>/dev/null || true
docker run -d --pull never --name "$N-backend" --network "$N" --network-alias backend --network-alias keycloak \
  -e JAVA_OPTS="-XX:MaxRAMPercentage=40 -Duser.timezone=UTC -Dfile.encoding=UTF-8" \
  -e TMRKZ_DB_URL=jdbc:postgresql://db:5432/tmrkz -e TMRKZ_DB_USER=tmrkz -e TMRKZ_DB_PASSWORD=trial \
  -e TMRKZ_OPENFGA_API_URL=http://openfga:8080 -e TMRKZ_OPENFGA_API_TOKEN=trial-key \
  -e TMRKZ_ATTESTATION_KEY=trial-attestation-key-0123456789abcdef -e TMRKZ_PUBLIC_URL="http://localhost:$PORT" \
  -e TMRKZ_LOCAL_OIDC_ISSUER="http://localhost:$PORT/auth/realms/tmrkz" -e TMRKZ_OIDC_REDIRECT_URI="http://localhost:$PORT/api/v1/auth/oidc/callback" \
  -v "$HERE/backend:/workspace/backend:ro" -v "$HERE/ops/local/workspace/backend-run.sh:/usr/local/bin/tmrkz-backend-run:ro" \
  tmrkz/folder-backend:1 >/dev/null
docker run -d --pull never --name "$N-web" --network "$N-edge" -p "127.0.0.1:$PORT:80" -v tmrkz_web-html:/usr/share/nginx/html:ro \
  -v tmrkz_web-docs:/usr/share/nginx/docs:ro -v "$HERE/frontend/nginx.conf:/etc/nginx/conf.d/default.conf:ro" --entrypoint sh nginx:1.28.3-alpine \
  -c 'echo "map \$host \$tmrkz_frame_ancestors { default \"'"'none'"'\"; }" > /etc/nginx/conf.d/00-trial.conf
      until getent hosts backend >/dev/null; do sleep 1; done; exec nginx -g "daemon off;"' >/dev/null
docker network connect "$N" "$N-web"
echo "[trial] building and starting the application …"
tries=0
until docker exec "$N-backend" curl -fsS -o /dev/null http://127.0.0.1:8080/api/v1/system/health 2>/dev/null; do
  tries=$((tries + 1))
  [ "$tries" -lt 80 ] || { docker logs --tail 40 "$N-backend" >&2; exit 1; }
  sleep 3
done
echo "[trial] http://localhost:$PORT"
