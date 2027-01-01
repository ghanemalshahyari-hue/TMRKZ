#!/bin/sh
# The fictional environment (tmrkz-film, :8096) as it was before the full press test. Nothing of the owner's application is touched.
set -e
cd "$(dirname "$0")/../../.."; B=ops/test-env/.generated/before-press; export MSYS_NO_PATHCONV=1
docker stop tmrkz-film-backend-1 tmrkz-film-openfga-1 tmrkz-film-keycloak-1 >/dev/null
for d in tmrkz openfga keycloak; do
  docker exec tmrkz-film-db-1 psql -U tmrkz -d postgres -qc "ALTER DATABASE $d RENAME TO ${d}_pressed" && docker exec tmrkz-film-db-1 psql -U tmrkz -d postgres -qc "CREATE DATABASE $d OWNER $d TEMPLATE template0"
  docker exec -i tmrkz-film-db-1 pg_restore -U tmrkz -d $d --exit-on-error < $B/$d.dump
  docker exec tmrkz-film-db-1 psql -U tmrkz -d postgres -qc "DROP DATABASE ${d}_pressed"
done
docker start tmrkz-film-openfga-1 tmrkz-film-keycloak-1 tmrkz-film-backend-1 >/dev/null
docker exec -i tmrkz-film-backend-1 sh -c 'find /var/lib/tmrkz -mindepth 1 -delete; tar -C /var/lib/tmrkz -xf -' < $B/files.tar
