#!/usr/bin/env sh
# Consistent backup of a MOVER deployment: database (business data, identities, policies, form/workflow versions,
# Flowable runtime + history, audit), attachment/export files and installed map packages, plus a manifest with
# SHA-256 checksums and record counts.
#
# Usage: ops/backup.sh [compose-project] [output-root]
set -eu
export MSYS_NO_PATHCONV=1
cd "$(dirname "$0")/.."
PROJECT="${1:-tmrkz}"
OUT_ROOT="${2:-backups}"
STAMP="$(date -u +%Y%m%dT%H%M%SZ)"
OUT="$OUT_ROOT/$PROJECT-$STAMP"
mkdir -p "$OUT"
dc() { docker compose -p "$PROJECT" "$@"; }

# The fingerprint must describe what the dump holds. The application keeps writing (the HR sync, sign-ins), so the dump counts only
# when the fingerprint before it equals the one after it; otherwise it is taken again.
fingerprint() { dc exec -T db psql -U tmrkz -d tmrkz -At -f - < ops/sql/fingerprint.sql; }
# «المباني والطرق» (ADR-157): the millions of rows are left out; the kept file travels in files.tgz and the program loads it again by itself
echo "[backup] database → $OUT/db.dump"
tries=0
while :; do
  fingerprint > "$OUT/fingerprint.txt"
  dc exec -T db pg_dump -U tmrkz -d tmrkz -Fc --no-owner --exclude-table-data=land_building --exclude-table-data=land_road > "$OUT/db.dump"
  fingerprint > "$OUT/fingerprint.after.txt"
  cmp -s "$OUT/fingerprint.txt" "$OUT/fingerprint.after.txt" && break
  tries=$((tries + 1))
  [ "$tries" -lt 5 ] || { echo "[backup] the database kept changing during the dump; try again when it is quieter" >&2; exit 1; }
  echo "[backup] the database changed during the dump; taking it again"
done
rm -f "$OUT/fingerprint.after.txt"

echo "[backup] identity database → $OUT/keycloak.dump"
dc exec -T db pg_dump -U tmrkz -d keycloak -Fc --no-owner > "$OUT/keycloak.dump"
dc exec -T db psql -U tmrkz -d keycloak -At -c "select 'realms', count(*) from realm union all select 'users', count(*) from user_entity union all select 'clients', count(*) from client" > "$OUT/identity-fingerprint.txt"

echo "[backup] authorisation database → $OUT/openfga.dump"
dc exec -T db pg_dump -U tmrkz -d openfga -Fc --no-owner > "$OUT/openfga.dump"

echo "[backup] files volume → $OUT/files.tgz"
# the folder installation mounts ./backups read-only at /var/lib/tmrkz/backups (docker-compose.override.yml): earlier backups
# are not part of the files volume, and archiving them would also read the archive being written (tar «file changed»)
# «إدارة الخرائط» (ADR-155): unfinished uploads and the uploaded originals are never part of it; the converted maps are, up to 2 GB —
# larger ones would make every backup slow, and they do not change after publishing: copy data/files/map-library/items once by hand
MAPS_MB="$(dc exec -T backend sh -c 'du -sm /var/lib/tmrkz/map-library/items 2>/dev/null | cut -f1' | tr -d '\r')"
LEAVE="--exclude=./map-library/uploads --exclude=./map-library/items/*/source --exclude=./map-library/items/*/work"
if [ "${MAPS_MB:-0}" -gt 2048 ]; then
  LEAVE="--exclude=./map-library/uploads --exclude=./map-library/items"
  echo "[backup] the uploaded maps ($MAPS_MB MB) are NOT in this backup: copy the folder map-library/items from the files folder once by hand"
fi
# shellcheck disable=SC2086
set -f
dc exec -T backend tar czf - -C /var/lib/tmrkz --exclude=./backups --exclude=./db-backups $LEAVE . > "$OUT/files.tgz"
set +f

echo "[backup] map packages → $OUT/map-packages.tgz"
dc exec -T backend tar czf - -C /opt/tmrkz/map-packages . > "$OUT/map-packages.tgz"

sha() { (sha256sum "$1" 2>/dev/null || shasum -a 256 "$1") | cut -d' ' -f1; }
# numeric order: versions are text, and max('9', '17') would report 9
SCHEMA="$(dc exec -T db psql -U tmrkz -d tmrkz -Atc "select max(version::int) from flyway_schema_history where success and version is not null")"
cat > "$OUT/manifest.json" <<EOF
{
  "project": "$PROJECT",
  "createdAt": "$STAMP",
  "application": "mover-backend 1.0.0",
  "schemaVersion": "$SCHEMA",
  "files": {
    "db.dump": "$(sha "$OUT/db.dump")",
    "keycloak.dump": "$(sha "$OUT/keycloak.dump")",
    "openfga.dump": "$(sha "$OUT/openfga.dump")",
    "identity-fingerprint.txt": "$(sha "$OUT/identity-fingerprint.txt")",
    "files.tgz": "$(sha "$OUT/files.tgz")",
    "map-packages.tgz": "$(sha "$OUT/map-packages.tgz")",
    "fingerprint.txt": "$(sha "$OUT/fingerprint.txt")"
  }
}
EOF
echo "[backup] done: $OUT"
echo "$OUT"
