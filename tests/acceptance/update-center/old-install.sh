#!/usr/bin/env sh
# A throw-away installation (Compose project tmrkz-vmsim) at an OLD commit, with the images before 30 Dec, to rehearse the update from the
# browser only (ADR-158).  sh tests/acceptance/update-center/old-install.sh <commit> <new base dir> [port]
set -eu
export MSYS_NO_PATHCONV=1
cd "$(dirname "$0")/../../.."
C="$1"; mkdir -p "$2"; BASE="$(cd "$2" && (pwd -W 2>/dev/null || pwd))"; PORT="${3:-8188}"; VM="$BASE/vm/TMRKZ"
[ ! -e "$BASE/vm" ] || { echo "refused: $BASE/vm exists"; exit 2; }
mkdir -p "$VM"
git -c core.autocrlf=false archive "$C" -- $(git ls-tree --name-only "$C" | grep -vE '^(tests|prototypes|dist|unified|\.git.*|\.vscode|CLAUDE.md|AGENTS.md)$') | tar -xf - -C "$VM"
MAPS="$(pwd -W 2>/dev/null || pwd)/map-data/runtime"
cat > "$VM/.env" <<EOF
COMPOSE_PROJECT_NAME=tmrkz-vmsim
COMPOSE_PATH_SEPARATOR=:
COMPOSE_FILE=docker-compose.yml:docker-compose.override.yml:docker-compose.dc-hosts.yml
TMRKZ_IP=localhost
TMRKZ_PORT=$PORT
TMRKZ_MAP_ROOT=$MAPS
TMRKZ_STATIONING_V3=true
EOF
cat > "$VM/docker-compose.dc-hosts.yml" <<'EOF'
services:
  backend:
    image: tmrkz/folder-backend:before-ocr
  maintenance:
    image: tmrkz/folder-backend:before-ocr
  keycloak:
    image: tmrkz/keycloak:before-font-20261230
EOF
mkdir -p "$VM/certs" "$VM/map-runtime" "$VM/ops/local/.generated" "$VM/backups/updates" "$VM/ops/keycloak/truststores"
cp ops/local/.generated/release-signing.pub "$VM/ops/local/.generated/release-trust.pub"
openssl req -x509 -newkey rsa:2048 -nodes -days 30 -subj "/CN=invented directory issuer" -keyout "$BASE/x.key" -out "$VM/ops/keycloak/truststores/organisation-ca.pem" 2>/dev/null
# every file «changed on this machine» since the last browser update, as the drag tool or option F leaves them
(cd "$VM" && find backend/src/main frontend/src ops/update ops/local/workspace docs -type f | awk '{print "app\t0000000000000000000000000000000000000000000000000000000000000000\t1\t" $0}') > "$VM/backups/updates/installed-MANIFEST.tsv"
NAME="$(cd "$VM" && docker compose config --no-interpolate 2>/dev/null | sed -n 's/^name: //p' | head -n 1)"
[ "$NAME" = "tmrkz-vmsim" ] || { echo "refused: project «$NAME»"; exit 2; }
(cd "$VM" && TMRKZ_IP=localhost TMRKZ_PORT="$PORT" sh start.sh)
