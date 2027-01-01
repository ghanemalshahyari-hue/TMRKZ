#!/usr/bin/env sh
# «F» of the TMRKZ console rehearsed on the throw-away installation of old-install.sh: the console's own files, packed as it packs them, applied by
# root in a Linux container without network; then the real start.sh.  sh …/console-force.sh <VM TMRKZ folder> <release folder> <0_UPDATE_TOOL folder> [port]
set -eu
export MSYS_NO_PATHCONV=1
VM="$(cd "$1" && (pwd -W 2>/dev/null || pwd))"; REL="$2"; TOOL="$3"; PORT="${4:-8188}"
grep -q '^COMPOSE_PROJECT_NAME=tmrkz-vmsim' "$VM/.env" || { echo "refused: not the throw-away installation"; exit 2; }
W="$(cd "$VM/../.." && (pwd -W 2>/dev/null || pwd))/home"; mkdir -p "$W"
/c/Windows/System32/tar.exe -czf "$W/tmrkz-force.tgz" -C "$REL" .
cp "$TOOL/tmrkz-app-vm.sh" "$TOOL/tmrkz-force-update.sh" "$W/"
docker run --rm --network none -v "$W:/home/u" -v "$VM:/data/TMRKZ" -e TMRKZ_FORCE_START="true" --entrypoint sh tmrkz/folder-backend:1 \
  -c 'sh /home/u/tmrkz-force-update.sh /home/u/tmrkz-force.tgz /home/u/tmrkz-app-vm.sh /data/TMRKZ'
echo "== the real start"
(cd "$VM" && TMRKZ_IP=localhost TMRKZ_PORT="$PORT" sh start.sh) 2>&1 | tail -6
