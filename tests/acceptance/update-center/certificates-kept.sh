#!/usr/bin/env sh
# ADR-145: certificates survive every kind of update. Runs in a throw-away container without a network; touches nothing here.
#   sh tests/acceptance/update-center/certificates-kept.sh
set -eu
export MSYS_NO_PATHCONV=1
cd "$(dirname "$0")/../../.."
R="$(pwd -W 2>/dev/null || pwd)"
exec docker run --rm --network none --entrypoint sh -v "$R/ops:/install/ops:ro" -v "$R/tests/acceptance/update-center:/t:ro" tmrkz/folder-backend:1 /t/certificates-kept-inside.sh
