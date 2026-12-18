#!/bin/sh
# TMRKZ «F — force the update» (owner, 18 Dec 2026). CONNECT_VM.cmd sends three files into the PAM account's home: the TMRKZ folder of the USB
# packed (tmrkz-force.tgz), the VM tool's own helper (tmrkz-app-vm.sh) and this script, then runs:
#   sudo sh ~/tmrkz-force-update.sh ~/tmrkz-force.tgz ~/tmrkz-app-vm.sh /data/TMRKZ
# Every file of the signed release is checked, backed up and written (the helper; it refuses a damaged or changed copy and never writes .env,
# data, certificates, backups, map data or keys). Source files the release no longer has (backend/src/main, frontend/src) are moved aside into
# the same backup, so no old file stops the build. Then TMRKZ starts. If the start fails, everything is put back and the old files start again.
set -u
PAY=${1:-}; HELPER=${2:-}; TARGET=${3:-/data/TMRKZ}
[ "$(id -u)" = 0 ] || exec sudo sh "$0" "$@"
die() { echo; echo "STOPPED: $*"; exit 1; }
[ -f "$PAY" ] && [ -f "$HELPER" ] || die "usage: sudo sh $0 <tmrkz-force.tgz> <tmrkz-app-vm.sh> [/data/TMRKZ]"
[ -f "$TARGET/start.sh" ] && [ -d "$TARGET/backend" ] && [ -d "$TARGET/frontend" ] || die "no TMRKZ at $TARGET"
START=${TMRKZ_FORCE_START:-sh start.sh}            # tests put a stand-in here
STAGE="$(dirname "$PAY")/tmrkz-force.d"; rm -rf "$STAGE"; mkdir -p "$STAGE/TMRKZ" || die "cannot unpack next to $PAY"
tar -xzf "$PAY" -C "$STAGE/TMRKZ" || die "the package could not be unpacked (cut off on the way?): choose F again. Nothing changed."
M="$STAGE/TMRKZ/release/MANIFEST.tsv"
[ -f "$M" ] || die "the package has no release list. Nothing changed."
echo "== 1/4  check, back up and write every file of the release"
sh "$HELPER" apply "$STAGE/TMRKZ" "$TARGET" all --no-restart 2>&1 | grep -vE '^ {4}|^$' || true
BK=$(cat "$TARGET/backups/app-vm/LAST" 2>/dev/null)
[ -n "$BK" ] && [ -f "$BK/info.txt" ] && grep -q "^copy=$STAGE/TMRKZ\$" "$BK/info.txt" || {
  # the helper wrote nothing new: either it refused, or every file was already the release's
  bad=$(cd "$TARGET" && awk -F'\t' '{print $2 "  " $4}' "$M" | grep -vE '  (release/)' | sha256sum -c 2>/dev/null | grep -vc ': OK$')
  [ "$bad" = 0 ] || die "the files were not written (see the lines above). Nothing changed."
  BK="$TARGET/backups/app-vm/force-$(date +%Y%m%d-%H%M%S)"; mkdir -p "$BK/tree"; : > "$BK/created.txt"; echo "$BK" > "$TARGET/backups/app-vm/LAST"; }
echo "== 2/4  source files the release no longer has (kept in $BK)"
cut -f4 "$M" | LC_ALL=C sort > "$STAGE/listed"
( cd "$TARGET" && find backend/src/main frontend/src -type f 2>/dev/null ) | LC_ALL=C sort > "$STAGE/here"
LC_ALL=C comm -23 "$STAGE/here" "$STAGE/listed" > "$STAGE/stale"
n=0
while IFS= read -r f; do
  [ -n "$f" ] || continue
  mkdir -p "$BK/tree/$(dirname "$f")" && cp -p "$TARGET/$f" "$BK/tree/$f" && rm -f "$TARGET/$f" && echo "   moved aside: $f" && n=$((n + 1))
done < "$STAGE/stale"
echo "   $n moved aside"
echo "== 3/4  «مركز التحديث» is told that these are the release's files"
mkdir -p "$TARGET/backups/updates"
[ ! -f "$TARGET/backups/updates/installed-MANIFEST.tsv" ] || cp -p "$TARGET/backups/updates/installed-MANIFEST.tsv" "$BK/installed-MANIFEST.before.tsv"
awk -F'\t' '{print $2 "\t" $4}' "$M" > "$TARGET/backups/updates/installed-MANIFEST.tsv"
echo "== 4/4  starting TMRKZ: it rebuilds the backend and the web (several minutes)"
if ( cd "$TARGET" && $START < /dev/null ); then
  echo; echo "UPDATE OK - TMRKZ runs release $(sed -n 's/.*"release":"\([^"]*\)".*/\1/p' "$STAGE/TMRKZ/release/RELEASE.json" 2>/dev/null)"
  rm -rf "$STAGE" "$PAY"
  echo "Open TMRKZ, press Ctrl+F5. To go back to the files before:  sudo sh $HELPER undo $TARGET"
  exit 0
fi
echo; echo "THE START FAILED - putting every file back and starting the previous version"
[ ! -f "$BK/installed-MANIFEST.before.tsv" ] || cp -p "$BK/installed-MANIFEST.before.tsv" "$TARGET/backups/updates/installed-MANIFEST.tsv"
APPVM_RESTART="cd '$TARGET' && $START < /dev/null" sh "$HELPER" undo "$TARGET"
rm -rf "$STAGE"
echo "Nothing of the update is left. Send the lines above, or run option 6 (diagnosis)."
exit 1
