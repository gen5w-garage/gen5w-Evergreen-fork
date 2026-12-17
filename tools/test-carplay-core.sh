#!/bin/sh
# Off-car test of comp/3_bridge/scripts/common.sh libCarPlayCore handling (synthetic libraries):
#   1. Native Wi-Fi (260903 layout): only the screen recipe applies; check, snapshot, apply,
#      the record of what was applied, restore.
#   2. 260507 layout: the Wi-Fi recipe and its screen recipe on one work copy, one swap, restore.
#   3. Installs that kept no record of what they applied (one that found the library already
#      patched, or couldn't write the record; the 260903 screen patch, Wi-Fi + screen, Wi-Fi
#      only): restore_core still puts the stock snapshot back, and a 260903 library that
#      already has the screen patch reads as done, not a mismatch.
#   4. Unrecognised / OTA-changed library: restore_core leaves it untouched.
#   5. Optional real 260903 stock lib check (set STOCK_260903_CORE=/path/to/libCarPlayCore.so).
#   6. Every toolbox command takes options as the head unit's toolbox does (tools/toolbox-stubs.sh).
# Usage: tools/test-carplay-core.sh [shell]   (default sh; CI also runs mksh)
set -e
SH=$(command -v "${1:-sh}") || { echo "no shell: ${1:-sh}"; exit 1; }
ROOT=$(cd "$(dirname "$0")/.." && pwd)
T=$(mktemp -d); trap 'rm -rf "$T"' EXIT
fail=0
ok()   { echo "ok    $1"; }
bad()  { echo "FAIL  $1"; fail=1; }
check() { if [ "$2" = "$3" ]; then ok "$1"; else bad "$1: wanted [$2], got [$3]"; fi; }

cc -DHOST -O2 -o "$T/lpatch-host" "$ROOT/tools/lpatch/lpatch.c"

P=$T/pkg; S=$T/root; BIN=$T/bin
mkdir -p "$P/comp/3_bridge/scripts" "$P/scripts" "$P/recipes" "$P/patches" \
    "$S/system/lib" "$S/system/xbin" "$S/data/nemesis/backup/wireless.carplay.bt" "$BIN" "$T/gen"

# Stub system binaries expected by comp/3_bridge/scripts/common.sh
cat > "$BIN/md5" <<'EOF'
#!/bin/sh
md5sum "$1"
EOF
cat > "$BIN/getprop" <<'EOF'
#!/bin/sh
echo "NEEV23.USA.0000.V016.010.260903"
EOF
printf '#!/bin/sh\nexit 0\n' > "$BIN/chown"
cp "$BIN/chown" "$BIN/restorecon"
cp "$BIN/chown" "$S/system/xbin/nemesis"
chmod 755 "$BIN/md5" "$BIN/getprop" "$BIN/chown" "$BIN/restorecon" "$S/system/xbin/nemesis"
# the head unit's toolbox mv, rm, cp, ln, chmod, mkdir and rmdir, first on the scripts' PATH; each
# call it would refuse is recorded (mv takes no options there: "mv -f" fails)
. "$ROOT/tools/toolbox-stubs.sh"
make_toolbox "$BIN" mv rm cp ln chmod mkdir rmdir
export TOOLBOX_REFUSED="$T/refused"
: > "$TOOLBOX_REFUSED"

# Minimal cars.sh and lpatch.sh stubs; real comp/3_bridge/scripts/common.sh with sandboxed paths
cat > "$P/scripts/cars.sh" <<'EOF'
car_variant() { echo unknown; }
built_sum() { :; }
EOF
cp "$ROOT/packages/wireless-carplay-aa/scripts/lpatch.sh" "$P/scripts/lpatch.sh"
: > "$P/patches/cars"

sed -e "s|^export PATH=.*|export PATH=$BIN:/usr/bin:/bin|" \
    -e "s|/system/|$S/system/|g" \
    -e "s|/vendor/|$S/vendor/|g" \
    -e "s|/data/|$S/data/|g" \
    "$ROOT/packages/wireless-carplay-aa/comp/3_bridge/scripts/common.sh" \
    > "$P/comp/3_bridge/scripts/common.sh"

# Synthetic libraries: a 260507-like one (Wi-Fi patch site, and the screen site at another
# place) and a 260903-like one (accepts Wi-Fi natively; the screen site only)
python3 - "$T/gen" <<'EOF'
import os, random, sys
d = sys.argv[1]
r = random.Random(42)
pre_stock = bytearray(r.randbytes(100000))
pre_wifi = bytearray(pre_stock)
pre_wifi[0x1010:0x1014] = b'\xff\xf7\x00\xbe'
pre_screen = bytearray(pre_stock)
pre_screen[0x8010] = 0x0a
pre_screen[0x8016:0x801a] = b'\xc0\xf2\x00\x07'
pre_comb = bytearray(pre_wifi)
pre_comb[0x8010] = 0x0a
pre_comb[0x8016:0x801a] = b'\xc0\xf2\x00\x07'

v039_stock = bytearray(r.randbytes(100000))
v039_wait = bytearray(v039_stock)
v039_wait[0x9010] = 0x0a
v039_wait[0x9016:0x901a] = b'\xc0\xf2\x00\x07'

other = r.randbytes(100000)

for name, data in (
    ('pre_stock', pre_stock),
    ('pre_wifi', pre_wifi),
    ('pre_screen', pre_screen),
    ('pre_comb', pre_comb),
    ('v039_stock', v039_stock),
    ('v039_wait', v039_wait),
    ('other', other),
):
    with open(os.path.join(d, name), 'wb') as f:
        f.write(data)
EOF

md5_of() { md5sum "$1" | cut -d' ' -f1; }

V039_STOCK_MD5=$(md5_of "$T/gen/v039_stock")
V039_WAIT_MD5=$(md5_of "$T/gen/v039_wait")

# the recipes as recipes/ has them: Wi-Fi (native on the 260903 library, stock or with its
# screen patch), and one screen recipe per layout
recipe() { # <id> <stock> <patched> [native lines]
    _id=$1 _s=$2 _p=$3; shift 3
    {
        echo "id $_id"
        echo "file $S/system/lib/libCarPlayCore.so"
        for _n in "$@"; do echo "native $_n"; done
        python3 "$ROOT/tools/mkrecipe.py" "$_id" /system/lib/libCarPlayCore.so "$T/gen/$_s" "$T/gen/$_p" | grep -E '^(verify|patch) '
    } > "$P/recipes/$_id.recipe"
}
recipe carplay-core-wifi pre_stock pre_wifi "$V039_STOCK_MD5 kr-v039-accepts-wifi-natively" "$V039_WAIT_MD5 260903-screen-patched"
recipe carplay-core-screen-260507 pre_stock pre_screen
recipe carplay-core-screen-260903 v039_stock v039_wait

B=$S/data/nemesis/backup/wireless.carplay.bt
L=$S/system/lib/libCarPlayCore.so
run_core() {
    if ! (cd "$P/comp/3_bridge" && LP_ROOT="$P" LPATCH="$T/lpatch-host" "$SH" -c ". ./scripts/common.sh; $1" > "$T/cmd.log" 2>&1); then
        cat "$T/cmd.log" >&2
        return 1
    fi
}
# fresh <live> [snapshot]: the live library, and the stock snapshot an earlier install left
fresh() {
    rm -rf "${B:?}/"*
    cp "$T/gen/$1" "$L"
    if [ -n "${2:-}" ]; then
        cp "$T/gen/$2" "$B/libCarPlayCore.so"
        echo "$L" > "$B/libCarPlayCore.path"
    fi
}

# ---- Test 1: 260903 layout (native Wi-Fi; the screen recipe only) ----
fresh v039_stock
run_core "check_core && echo state=\$(core_state) extra=\$(core_extra)"
grep -q "state=NATIVE extra=carplay-core-screen-260903 PATCHABLE" "$T/cmd.log" && ok "260903 check_core: NATIVE, screen recipe fits" || bad "260903 check_core"
run_core "snapshot_core && apply_core && echo state=\$(core_state) extra=\$(core_extra)"
grep -q "state=NATIVE extra=carplay-core-screen-260903 APPLIED" "$T/cmd.log" && ok "260903 apply_core: NATIVE, screen APPLIED" || bad "260903 apply_core"
cmp -s "$L" "$T/gen/v039_wait" && ok "260903 apply_core bytes match" || bad "260903 apply_core bytes"
check "260903 record of what was applied" " carplay-core-screen-260903" "$(cat "$B/libCarPlayCore.applied")"
run_core "restore_core"
cmp -s "$L" "$T/gen/v039_stock" && ok "260903 restore_core restores stock" || bad "260903 restore_core"

# ---- Test 2: 260507 layout (Wi-Fi and screen on one work copy) ----
fresh pre_stock
run_core "check_core && snapshot_core && apply_core && echo state=\$(core_state) extra=\$(core_extra)"
grep -q "state=APPLIED extra=carplay-core-screen-260507 APPLIED" "$T/cmd.log" && ok "260507 apply_core: Wi-Fi and screen APPLIED" || { bad "260507 apply_core"; cat "$T/cmd.log"; }
cmp -s "$L" "$T/gen/pre_comb" && ok "260507 both patches' bytes match" || bad "260507 patch bytes"
check "260507 record of what was applied" " carplay-core-wifi carplay-core-screen-260507" "$(cat "$B/libCarPlayCore.applied")"
run_core "restore_core"
cmp -s "$L" "$T/gen/pre_stock" && ok "260507 restore_core restores stock" || bad "260507 restore_core"

# ---- Test 3: installs that kept no record of what they applied ----
for c in "v039_wait v039_stock 260903 screen patch" "pre_comb pre_stock Wi-Fi + screen" "pre_wifi pre_stock Wi-Fi only"; do
    set -- $c; live=$1 st=$2; shift 2
    fresh "$live" "$st"
    run_core "restore_core"
    cmp -s "$L" "$T/gen/$st" && ok "no record, $*: restore_core restores the stock snapshot" || { bad "no record, $*: restore_core"; cat "$T/cmd.log"; }
done
fresh v039_wait v039_stock
run_core "check_core && snapshot_core && apply_core && echo state=\$(core_state) extra=\$(core_extra)"
grep -q "state=NATIVE extra=carplay-core-screen-260903 APPLIED" "$T/cmd.log" && ok "260903 library that already has the screen patch: done, not a mismatch" || { bad "260903 already patched"; cat "$T/cmd.log"; }
cmp -s "$L" "$T/gen/v039_wait" && cmp -s "$B/libCarPlayCore.so" "$T/gen/v039_stock" && ok "already patched: library and stock snapshot kept" || bad "already patched: files changed"

# ---- Test 4: unrecognised / OTA-updated library must not be overwritten ----
fresh other pre_stock
run_core "restore_core"
grep -q "not this package's patch" "$T/cmd.log" && ok "foreign library refused by restore_core" || bad "foreign library log"
cmp -s "$L" "$T/gen/other" && ok "foreign library left untouched" || bad "foreign library overwritten"

# ---- Test 5: optional real 260903 stock libCarPlayCore.so end-to-end ----
if [ -n "${STOCK_260903_CORE:-}" ] && [ -s "$STOCK_260903_CORE" ]; then
    rm -f "$P"/recipes/*.recipe
    cp "$ROOT"/recipes/carplay-core-*.recipe "$P/recipes/"
    rm -rf "${B:?}/"*
    cp "$STOCK_260903_CORE" "$L"
    run_core "check_core && snapshot_core && apply_core && echo state=\$(core_state) extra=\$(core_extra)"
    check "real 260903 applied md5" "36c65d80ea46f833f84c7567f43ffc2b" "$(md5_of "$L")"
    grep -q "state=NATIVE extra=carplay-core-screen-260903 APPLIED" "$T/cmd.log" && ok "real 260903 check/apply state NATIVE, screen APPLIED" || bad "real 260903 state"
    run_core "restore_core"
    check "real 260903 restored md5" "ef49c09b7ab5eb72298f9973443b66b3" "$(md5_of "$L")"
    run_core "snapshot_core && apply_core"
    rm -f "$B/libCarPlayCore.applied"
    run_core "restore_core"
    check "real 260903, no record of what was applied: restored md5" "ef49c09b7ab5eb72298f9973443b66b3" "$(md5_of "$L")"
fi

# lpatch without its exec bit (a copy that dropped the mode), with LPATCH unset as on the car:
# lp_bin sets 755 before the first use, so the parts still run it.
mkdir -p "$T/lpx/tools"
printf '#!/bin/sh\necho "lpatch ran: $*"\n' > "$T/lpx/tools/lpatch"
chmod 644 "$T/lpx/tools/lpatch"
_out=$(unset LPATCH; LP_ROOT="$T/lpx" "$SH" -c ". '$P/scripts/lpatch.sh'; \"\$(lp_bin)\" check a.recipe b.so" 2>&1)
check "lpatch at mode 0644, LPATCH unset: lp_bin makes it runnable" "lpatch ran: check a.recipe b.so" "$_out"

check "no option the head unit's toolbox refuses" "" "$(cat "$TOOLBOX_REFUSED")"

echo "shell $SH: test-carplay-core done"
[ "$fail" = 0 ]
