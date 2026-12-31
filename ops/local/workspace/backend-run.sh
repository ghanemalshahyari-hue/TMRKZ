#!/bin/sh
# The backend straight from the source (docker-compose.override.yml, owner 19 Nov 2026). Copies ./backend into the container
# and builds it there — nothing (no target/) is written into the folder — with the Maven repository of its image
# (tmrkz/folder-backend), offline. Then it runs the application and builds again a few seconds after a file under
# backend/src/main or backend/pom.xml changes. A build that fails keeps the running version and prints why.
# A restart of the container (a reboot, docker compose restart) reuses the last build when ./backend has not changed since:
# building takes minutes of every core on a small server (the VM slowness check, 23 Nov 2026).
# TMRKZ_BUILD_ONLY=1 builds once and exits with the result (used when the images are packed).
# docker-compose.override.yml mounts this file over the copy in the image, so a change here needs no new tmrkz-images.tar.
set -u
SRC=/workspace/backend
WORK=/tmp/tmrkz-backend
JAR=/tmp/mover-backend.jar
BUILT=/tmp/tmrkz-backend.built   # the source state the jar was built from
POLL="${TMRKZ_WORKSPACE_POLL_SECONDS:-3}"
PID=""

# The step an update has reached, for the waiting page (ADR-161): frontend/public/updating/page.js. Only written where the folder is mounted.
LIVE=/var/lib/tmrkz-live/live.json
live() {  # step, from %, to %, the usual seconds of the step
  [ -d "${LIVE%/*}" ] || return 0
  _now="$(date +%s)"
  _began="$(sed -n 's/.*"started":\([0-9]*\).*/\1/p' "$LIVE" 2>/dev/null)"
  [ -n "$_began" ] && [ $((_now - _began)) -lt 10800 ] || _began="$_now"
  printf '{"state":"running","step":"%s","from":%s,"to":%s,"pace":%s,"started":%s,"at":%s}\n' "$1" "$2" "$3" "$4" "$_began" "$_now" \
    > "$LIVE.next" 2>/dev/null && chmod 644 "$LIVE.next" && mv -f "$LIVE.next" "$LIVE" || true
}
live_end() { rm -f "$LIVE" 2>/dev/null || true; }

# what the source looks like now: every file's time, size and name (a save, a new file and a deleted file all change it);
# find prints them itself, so a check every few seconds starts three small processes and no stat per file
state() { find "$SRC/pom.xml" "$SRC/src/main" -type f -printf '%T@ %s %p\n' 2>/dev/null | sort | md5sum; }

build() {
  echo "[backend] building ./backend …"
  live build 5 65 120
  rm -rf "$WORK" && mkdir -p "$WORK/src" && cp "$SRC/pom.xml" "$WORK/" && cp -r "$SRC/src/main" "$WORK/src/" || return 1
  if ! (cd "$WORK" && mvn -B -q -o -Dmaven.test.skip=true package); then
    echo "[backend] BUILD FAILED — the running version is kept (a new dependency in pom.xml needs a new tmrkz-images.tar,"
    echo "          made on a connected machine with: sh ops/local/workspace/pack-images.sh)"
    live_end
    return 1
  fi
  cp "$WORK/target/mover-backend.jar" "$JAR.new" && mv "$JAR.new" "$JAR"
  echo "[backend] build ready"
}
STARTING=""
# a start that follows a build (or that start.sh announced) is the update's last step; a plain restart announces nothing
start() { [ ! -f "$LIVE" ] || live start 65 99 60; java $JAVA_OPTS -jar "$JAR" & PID=$!; STARTING=1; }
stop() { [ -n "$PID" ] && { kill "$PID" 2>/dev/null; wait "$PID" 2>/dev/null; }; PID=""; }
trap 'stop; exit 0' TERM INT
# ADR-104: when an update changes this script, the new copy takes over at the next check (no container restart)
SELF="$(md5sum < "$0")"

if [ "${TMRKZ_BUILD_ONLY:-}" = 1 ]; then build; exit $?; fi
last="$(state)"
if [ -s "$JAR" ] && [ "$(cat "$BUILT" 2>/dev/null)" = "$last" ]; then
  echo "[backend] ./backend has not changed since the last build — starting it without building"
else
  until build; do
    while [ "$(state)" = "$last" ]; do sleep "$POLL" & wait $!; done
    sleep 2; last="$(state)"
  done
  echo "$last" > "$BUILT"
fi
start
while :; do
  sleep "$POLL" & wait $!
  if [ "$(md5sum < "$0")" != "$SELF" ]; then echo "[backend] this script was updated: running the new copy"; stop; exec sh "$0"; fi
  if [ -n "$STARTING" ] && curl -fsS -m 3 -o /dev/null http://127.0.0.1:8080/api/v1/system/health 2>/dev/null; then STARTING=""; live_end; fi
  now="$(state)"
  if [ "$now" = "$last" ]; then
    if ! kill -0 "$PID" 2>/dev/null; then live_end; echo "[backend] the application stopped; starting it again in 15 s"; sleep 15; start; fi
    continue
  fi
  sleep 2; last="$(state)"   # several files are often saved together
  if build; then echo "$last" > "$BUILT"; echo "[backend] restarting with the new build"; stop; start; fi
done
