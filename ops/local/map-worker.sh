#!/bin/sh
# Nginx rebuilds its workers' supplementary groups from /etc/group. On shared filesystems such as vboxsf,
# gid-based bind-mount permissions survive only when the nginx account belongs to the mount's group.
set -eu
GID="${TMRKZ_MAP_GID:-0}"
case "$GID" in
  ''|*[!0-9]*) echo "[map-worker] TMRKZ_MAP_GID must be a numeric group id" >&2; exit 1 ;;
esac
if [ "$GID" -gt 0 ]; then
  if getent group tmrkzmap >/dev/null; then
    ACTUAL="$(getent group tmrkzmap | cut -d: -f3)"
    [ "$ACTUAL" = "$GID" ] || { echo "[map-worker] tmrkzmap group id changed; recreate the web container" >&2; exit 1; }
  else
    addgroup -g "$GID" -S tmrkzmap
  fi
  id -Gn nginx | tr ' ' '\n' | grep -qx tmrkzmap || addgroup nginx tmrkzmap
fi
# which version of this script runs: start.sh restarts this container once when the folder holds another one (ADR-135)
md5sum < "$0" | cut -c1-32 > /run/tmrkz-map-worker.md5 2>/dev/null || true
# The sites that may frame TMRKZ (ADR-102, ADR-108, ADR-135). A restart keeps the list this container already had: writing
# «'none'» at every start made the browser refuse the page and the sign-in inside an allowed site until the backend had
# started again and the next poll had run. The backend's first answer replaces it.
EMBED_CONF=/etc/nginx/conf.d/embedding.conf
# prints the list in its one written form; fails for anything that is not «'none'» or «'self'» with https sites
_embedding_clean() {
  _v="$(printf '%s' "$1" | tr '\n' '#' | tr -s ' ' | sed "s/^ //; s/ \$//; s/^\('self' \)*//")"
  [ "$_v" = "'none'" ] && { echo "'none'"; return 0; }
  printf '%s\n' "$_v" | grep -qxE 'https://[A-Za-z0-9._-]+(:[0-9]+)?( https://[A-Za-z0-9._-]+(:[0-9]+)?)*' || return 1
  echo "'self' $_v"
}
_embedding_write() {
  cat > "$EMBED_CONF" <<CONF
map \$uri \$tmrkz_frame_ancestors {
    default "$1";
}
CONF
}
_kept="$(sed -n 's/^ *default "\(.*\)";$/\1/p' "$EMBED_CONF" 2>/dev/null | head -n 1)"
_kept="$(_embedding_clean "$_kept")" || _kept="'none'"
_embedding_write "$_kept"

# Ask the backend for the list: every 2 s until its first answer, then every 30 s; reload nginx when it differs
_embedding_poll() {
  _prev="$_kept"
  _wait=2
  _conf="$(md5sum /etc/nginx/conf.d/default.conf 2>/dev/null)"
  while sleep "$_wait"; do
    # ADR-104: a changed frontend/nginx.conf (an update) is loaded when it passes nginx -t; a broken one is not
    _now="$(md5sum /etc/nginx/conf.d/default.conf 2>/dev/null)"
    if [ "$_now" != "$_conf" ]; then
      if nginx -t >/dev/null 2>&1; then nginx -s reload 2>/dev/null && _conf="$_now" && echo "[map-worker] nginx configuration reloaded"
      else echo "[map-worker] nginx configuration changed but does not pass nginx -t: the running one is kept"; _conf="$_now"; fi
    fi
    # a backend that does not answer (restarting, still building) keeps the sites already allowed, it does not turn them off
    _fa="$(wget -qO- -T 3 http://backend:8080/api/v1/system/embedding/csp 2>/dev/null)" || continue
    _new="$(_embedding_clean "$_fa")" || { echo "[map-worker] the embedding list is not a list of https sites: the running one is kept"; _wait=30; continue; }
    [ "$_new" = "$_prev" ] && { _wait=30; continue; }
    _embedding_write "$_new"
    nginx -s reload 2>/dev/null && _prev="$_new" && _wait=30 && echo "[map-worker] sites allowed to frame TMRKZ: $_new"
  done
}
_embedding_poll &

exec /docker-entrypoint.sh "$@"
