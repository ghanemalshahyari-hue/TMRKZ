#!/usr/bin/env sh
# A signed folder with the update's own two files only (ADR-158): chosen first in «مركز التحديث» of an installation whose worker is older than
# ADR-145, so that the whole release after it cannot delete a certificate.
#   sh ops/update/make-first-step.sh <new empty folder>
set -eu
export LC_ALL=C
cd "$(dirname "$0")/../.."
OUT="${1:?a new folder}"
[ ! -e "$OUT" ] || { echo "refused: $OUT exists" >&2; exit 2; }
KEY="${TMRKZ_RELEASE_KEY:-ops/local/.generated/release-signing.key}"
[ -f "$KEY" ] || { echo "no signing key" >&2; exit 2; }
mkdir -p "$OUT/ops/update" "$OUT/release"
for f in ops/update/UpdateWorker.java ops/update/managed-paths.conf; do
  cp "$f" "$OUT/$f"
  printf 'app\t%s\t%s\t%s\n' "$(sha256sum "$f" | cut -d' ' -f1)" "$(wc -c < "$f" | tr -d ' ')" "$f" >> "$OUT/release/MANIFEST.tsv"
done
C="$(git rev-parse HEAD)"
printf '{"format":1,"release":"%s-first-step","createdAt":"%s","commit":"%s","localChanges":false,"files":2,"bytes":%s,"manifestSha256":"%s","rulesSha256":"%s"}\n' \
  "$(date -u +%Y%m%d-%H%M%S)" "$(date -u +%Y-%m-%dT%H:%M:%SZ)" "$C" "$(awk -F '\t' '{s += $3} END {print s}' "$OUT/release/MANIFEST.tsv")" \
  "$(sha256sum "$OUT/release/MANIFEST.tsv" | cut -d' ' -f1)" "$(sha256sum ops/update/managed-paths.conf | cut -d' ' -f1)" > "$OUT/release/RELEASE.json"
openssl pkeyutl -sign -rawin -inkey "$KEY" -in "$OUT/release/RELEASE.json" -out "$OUT/release/sig.bin"
base64 < "$OUT/release/sig.bin" | tr -d '\n' > "$OUT/release/RELEASE.sig"
rm "$OUT/release/sig.bin"
echo "first step: $OUT"
