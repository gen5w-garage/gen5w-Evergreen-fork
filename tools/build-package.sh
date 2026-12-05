#!/bin/sh
# Build the Wireless CarPlay/AA NEMESIS package. Everything comes from this repo:
# scripts, lpatch, recipes and the per-car patch sets in patches/. No modified
# app is shipped - the head unit rebuilds them from its own stock files.
# usage: build-package.sh [output zip]
set -e
ROOT=$(cd "$(dirname "$0")/.." && pwd)
OUT=${1:-$ROOT/dist/Evergreen_Wireless_CarPlay_AA.zip}
case "$OUT" in /*) ;; *) OUT=$(pwd)/$OUT ;; esac
# the HU's shell (mksh) has no printf, but the host shells the tests run in do;
# the only allowed use is putline's host fallback
if grep -rn --include='*.sh' 'printf' "$ROOT/packages/wireless-carplay-aa" \
    | grep -vE ':[0-9]+:[[:space:]]*#' | grep -vF "printf '%s\n' \"\$1\""; then
    echo "build-package: printf in package scripts (not on the head unit) - use echo or putline" >&2
    exit 1
fi
python3 "$ROOT/tools/check-descriptor.py" >&2
# Each zip holds its files in a sorted order with one fixed time and the modes git checks out
# (644, or 755 for executables, whatever the umask), so the same source gives the same bytes
# (BUILD below still names the commit and the day).
zipsorted() { # <dir> <zip>: everything under <dir>, directories included
    (cd "$1" && chmod -R u+rwX,go-w,go+rX . && find . -mindepth 1 -exec touch -t 200001010000.00 {} + \
        && find . -mindepth 1 | sed 's|^\./||' | LC_ALL=C sort | zip -qX "$2" -@)
}
STAGE=$(mktemp -d)
cp -R "$ROOT/packages/wireless-carplay-aa/." "$STAGE/inner"
rm -f "$STAGE/inner/README.md"
mkdir -p "$STAGE/inner/tools" "$STAGE/inner/recipes"
cp "$ROOT/tools/lpatch/lpatch" "$STAGE/inner/tools/lpatch"
cp "$ROOT"/recipes/*.recipe "$STAGE/inner/recipes/"
# patches: only the sets the cars table reaches (sets kept in the repo but not listed,
# like the Korean K5 Hybrid and Ioniq 5, can't be installed), the shared common/ and
# universal/ folders, and any set their manifests take patches from (ev6_ca uses ev6/)
mkdir -p "$STAGE/inner/patches"
cp "$ROOT/patches/cars" "$STAGE/inner/patches/"
SETS="common universal $(awk '!/^#/ && NF >= 2 {print $2}' "$ROOT/patches/cars" | sort -u)"
for s in $SETS; do
    for f in "$ROOT/patches/$s"/*; do
        case "$f" in *.lpd) ;; *) [ -f "$f" ] && SETS="$SETS $(awk '!/^#/ {for (i = 1; i <= NF; i++) if ($i ~ /\.lpd$/) {sub(/\/.*/, "", $i); print $i}}' "$f")" ;; esac
    done
done
for s in $(echo "$SETS" | tr ' ' '\n' | sort -u); do
    [ -d "$ROOT/patches/$s" ] || { echo "build-package: patches/$s is referenced but missing" >&2; exit 1; }
    cp -R "$ROOT/patches/$s" "$STAGE/inner/patches/$s"
done
# which source this package was built from; logged at install, read by the Leafia kit
echo "$(git -C "$ROOT" describe --always --dirty 2>/dev/null || echo unknown) $(date -u +%Y-%m-%d)" > "$STAGE/inner/BUILD"
mkdir -p "$STAGE/outer/packages"
zipsorted "$STAGE/inner" "$STAGE/outer/packages/wireless.carplay.aa.zip"
printf '[nemesis]\nversion=1.0\ntype=install\npath=packages/wireless.carplay.aa.zip\n' > "$STAGE/outer/NEMESIS.data"
mkdir -p "$(dirname "$OUT")" && rm -f "$OUT"
zipsorted "$STAGE/outer" "$OUT"
rm -r "$STAGE"
echo "$OUT"
