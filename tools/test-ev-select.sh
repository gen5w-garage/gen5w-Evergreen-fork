#!/bin/sh
# Off-car test of the EV build selection in packages/wireless-carplay-aa/scripts/build.sh:
# +ev manifest lines replace the plain line for the same part and file unless
# EVERGREEN-NO-EV is next to our NEMESIS.data on the install drive; a set with no
# +ev lines builds as before; a "code" line that doesn't fit falls back to the next
# line for the same file, and a file none of whose lines fit fails the build. The EV builds of files that also have a plain line (GPM and
# the Android Auto library) go in all together or not at all; a file with only an EV
# line (CarPlay EV routing's libiap2session.so) goes in on its own if it fits, else it
# stays stock. Neither takes the other out or stops the build. Each half can also be left
# out on purpose: persist.eg.aa_ev=0 or EVERGREEN-NO-AA-EV, persist.eg.carplay_ev=0 or
# EVERGREEN-NO-CARPLAY-EV (properties read from $T/prop_<name> here).
# build_one is stubbed (it records what would be built and writes the file it would
# build, holding the patch's name; a patch named *nofit* fails).
#   tools/test-ev-select.sh [shell]   (default sh; CI also runs mksh)
set -e
SH=${1:-sh}
ROOT=$(cd "$(dirname "$0")/.." && pwd)
T=$(mktemp -d); trap 'rm -rf "$T"' EXIT
fail=0
check() { if [ "$2" = "$3" ]; then echo "ok    $1"; else echo "FAIL  $1: wanted [$2], got [$3]"; fail=1; fi; }

mkdir -p "$T/pkg/scripts" "$T/pkg/patches/car" "$T/drive"
# the drive paths rewritten into the sandbox, as tools/mock/install-test.sh does
sed -e "s|/storage/usb0|$T/drive|g" -e "s|/storage/usb[12]|$T/none|g" -e "s|/mnt/media_rw/usb[0-9]|$T/none|g" \
    "$ROOT/packages/wireless-carplay-aa/scripts/build.sh" > "$T/pkg/scripts/build.sh"
: > "$T/pkg/scripts/lpatch.sh"; : > "$T/pkg/scripts/cars.sh"; : > "$T/pkg/scripts/universal.sh"
cat > "$T/pkg/run.sh" <<'R'
log() { echo "log: $1" >> "$T/log"; }
car_variant() { cat "$T/variant" 2>/dev/null || echo car; }
getprop() { cat "$T/prop_$1" 2>/dev/null; }
. ./scripts/build.sh
BUILD_DIR=$T/build
universal_rebuilt() { :; }
# as the real one with no build of its own to reuse: the output goes before each attempt
build_one() {
    if [ "$2" = file ]; then rm -f "$BUILD_DIR/$1/$3"; else rm -f "$BUILD_DIR/$1/$3.apk"; fi
    case "$4" in *nofit*) echo "$1 $3 $4 (no fit)" >> "$T/built"; return 1 ;; esac
    echo "$1 $3 $4" >> "$T/built"
    mkdir -p "$BUILD_DIR/$1"
    if [ "$2" = file ]; then echo "$4" > "$BUILD_DIR/$1/$3"; else echo "$4" > "$BUILD_DIR/$1/$3.apk"; fi
}
build_optional() { :; }
build_payloads
R
run() { rm -rf "$T/build"; run_again; }
# run_again: a build over what an earlier one left in the build folder
run_again() { rm -rf "$T/built" "$T/log"; ( cd "$T/pkg" && T=$T "$SH" run.sh ); }
built() { tr '\n' '|' < "$T/built"; }
# what the build leaves for the parts: <part>/<file>=<the patch it was built from>
left() { (cd "$T/build" && find . -type f ! -name ev ! -name aa_ev ! -name carplay_ev | LC_ALL=C sort | while read -r f; do echo "${f#./}=$(cat "$f")"; done) | tr '\n' '|'; }

cat > "$T/pkg/patches/car/manifest" <<'M'
2_tbt app HKMC_GPM car/HKMC_GPM.tbt.lpd aaa
2_tbt app HKMC_DiPO car/HKMC_DiPO.tbt.lpd bbb
3_bridge app HKMC_DiPO car/HKMC_DiPO.bridge.lpd ccc
2_tbt file libautoreceiver_infobank.so common/lib.tbt.lpd ddd
2_tbt+ev app HKMC_GPM car/HKMC_GPM.ev.lpd eee
2_tbt+ev file libautoreceiver_infobank.so common/lib.ev.lpd fff
M
run
check "EV by default: the +ev builds replace the plain GPM and library" \
    "2_tbt HKMC_GPM car/HKMC_GPM.ev.lpd|2_tbt libautoreceiver_infobank.so common/lib.ev.lpd|2_tbt HKMC_DiPO car/HKMC_DiPO.tbt.lpd|3_bridge HKMC_DiPO car/HKMC_DiPO.bridge.lpd|" "$(built)"
check "EV choice recorded" "1" "$(cat "$T/build/ev")"

: > "$T/drive/EVERGREEN-NO-EV"
printf '[nemesis]\ntype=install\npath=packages/wireless.carplay.aa.zip\n' > "$T/drive/NEMESIS.data"
run
check "EVERGREEN-NO-EV: plain builds only" \
    "2_tbt HKMC_GPM car/HKMC_GPM.tbt.lpd|2_tbt HKMC_DiPO car/HKMC_DiPO.tbt.lpd|3_bridge HKMC_DiPO car/HKMC_DiPO.bridge.lpd|2_tbt libautoreceiver_infobank.so common/lib.tbt.lpd|" "$(built)"
check "plain choice recorded" "0" "$(cat "$T/build/ev")"
grep -q "EVERGREEN-NO-EV on the install drive" "$T/log" && echo "ok    the opt-out is logged" || { echo "FAIL  the opt-out isn't logged"; fail=1; }

printf '[nemesis]\ntype=install\npath=packages/other.package.zip\n' > "$T/drive/NEMESIS.data"
run
check "EVERGREEN-NO-EV for another package's drive is ignored" "1" "$(cat "$T/build/ev")"

rm -f "$T/drive/EVERGREEN-NO-EV"
grep -v '+ev' "$T/pkg/patches/car/manifest" > "$T/m" && mv "$T/m" "$T/pkg/patches/car/manifest"
run
check "a set without +ev lines builds as before" \
    "2_tbt HKMC_GPM car/HKMC_GPM.tbt.lpd|2_tbt HKMC_DiPO car/HKMC_DiPO.tbt.lpd|3_bridge HKMC_DiPO car/HKMC_DiPO.bridge.lpd|2_tbt libautoreceiver_infobank.so common/lib.tbt.lpd|" "$(built)"
check "no EV recorded" "0" "$(cat "$T/build/ev")"

# code lines (built from the code in the car's own .odex), each followed by a plain line
cat > "$T/pkg/patches/car/manifest" <<'M'
2_tbt code HKMC_GPM universal/HKMC_GPM.tbt.code.lpd aaa
2_tbt app HKMC_GPM car/HKMC_GPM.tbt.lpd aaa
2_tbt app HKMC_DiPO car/HKMC_DiPO.tbt.lpd bbb
2_tbt file libautoreceiver_infobank.so common/lib.tbt.lpd ddd
2_tbt+ev code HKMC_GPM universal/HKMC_GPM.ev.code.lpd eee
2_tbt+ev file libautoreceiver_infobank.so common/lib.ev.lpd fff
M
run
check "code lines that fit: EV GPM from the car's code" \
    "2_tbt HKMC_GPM universal/HKMC_GPM.ev.code.lpd|2_tbt libautoreceiver_infobank.so common/lib.ev.lpd|2_tbt HKMC_DiPO car/HKMC_DiPO.tbt.lpd|" "$(built)"
check "EV recorded" "1" "$(cat "$T/build/ev")"

sed -i 's#HKMC_GPM.ev.code.lpd#HKMC_GPM.ev.nofit.lpd#' "$T/pkg/patches/car/manifest"
run
check "the EV code line doesn't fit: no EV at all, plain GPM from the code line" \
    "2_tbt HKMC_GPM universal/HKMC_GPM.ev.nofit.lpd (no fit)|2_tbt libautoreceiver_infobank.so common/lib.ev.lpd|2_tbt HKMC_GPM universal/HKMC_GPM.tbt.code.lpd|2_tbt HKMC_DiPO car/HKMC_DiPO.tbt.lpd|2_tbt libautoreceiver_infobank.so common/lib.tbt.lpd|" "$(built)"
check "plain recorded after the EV fallback" "0" "$(cat "$T/build/ev")"
grep -q "doesn't fit this car's files: building without the EV features" "$T/log" && echo "ok    the EV fallback is logged" || { echo "FAIL  the EV fallback isn't logged"; fail=1; }

sed -i 's#HKMC_GPM.tbt.code.lpd#HKMC_GPM.tbt.nofit.lpd#' "$T/pkg/patches/car/manifest"
run
check "neither code line fits: the set's own GPM patch" \
    "2_tbt HKMC_GPM universal/HKMC_GPM.ev.nofit.lpd (no fit)|2_tbt libautoreceiver_infobank.so common/lib.ev.lpd|2_tbt HKMC_GPM universal/HKMC_GPM.tbt.nofit.lpd (no fit)|2_tbt HKMC_GPM car/HKMC_GPM.tbt.lpd|2_tbt HKMC_DiPO car/HKMC_DiPO.tbt.lpd|2_tbt libautoreceiver_infobank.so common/lib.tbt.lpd|" "$(built)"

sed -i 's#car/HKMC_DiPO.tbt.lpd#car/HKMC_DiPO.tbt.nofit.lpd#' "$T/pkg/patches/car/manifest"
if run 2>/dev/null; then echo "FAIL  a plain line that doesn't fit should stop the build"; fail=1; else echo "ok    a plain line that doesn't fit stops the build"; fi

# The two EV features fall back on their own: the Android Auto one (EV lines for GPM and
# the library, which have plain lines) and CarPlay EV routing (an EV line for
# libiap2session.so, which has none: the plain build leaves the library stock).
cat > "$T/pkg/patches/car/manifest" <<'M'
2_tbt app HKMC_GPM car/HKMC_GPM.tbt.lpd aaa
2_tbt app HKMC_DiPO car/HKMC_DiPO.tbt.lpd bbb
2_tbt file libautoreceiver_infobank.so common/lib.tbt.lpd ddd
2_tbt+ev app HKMC_GPM car/HKMC_GPM.ev.lpd eee
2_tbt+ev file libautoreceiver_infobank.so common/lib.ev.lpd fff
2_tbt+ev file libiap2session.so common/iap2.ev.lpd ggg
M
run
check "both EV features fit: EV GPM, library and session library" \
    "2_tbt/HKMC_DiPO.apk=car/HKMC_DiPO.tbt.lpd|2_tbt/HKMC_GPM.apk=car/HKMC_GPM.ev.lpd|2_tbt/libautoreceiver_infobank.so=common/lib.ev.lpd|2_tbt/libiap2session.so=common/iap2.ev.lpd|" "$(left)"
check "EV recorded with both" "1" "$(cat "$T/build/ev")"
check "both halves recorded" "1 1" "$(cat "$T/build/aa_ev") $(cat "$T/build/carplay_ev")"

sed -i 's#common/iap2.ev.lpd#common/iap2.ev.nofit.lpd#' "$T/pkg/patches/car/manifest"
if run; then
    check "the session library doesn't fit: it stays stock, the Android Auto EV build goes in" \
        "2_tbt/HKMC_DiPO.apk=car/HKMC_DiPO.tbt.lpd|2_tbt/HKMC_GPM.apk=car/HKMC_GPM.ev.lpd|2_tbt/libautoreceiver_infobank.so=common/lib.ev.lpd|" "$(left)"
    check "EV recorded without the session library" "1" "$(cat "$T/build/ev")"
    grep -q "CarPlay EV routing without 2_tbt/libiap2session.so" "$T/log" && echo "ok    the stock session library is logged" || { echo "FAIL  the stock session library isn't logged"; fail=1; }
else
    echo "FAIL  the session library doesn't fit: the build stopped (basic mode)"; fail=1
fi

sed -i -e 's#common/iap2.ev.nofit.lpd#common/iap2.ev.lpd#' -e 's#car/HKMC_GPM.ev.lpd#car/HKMC_GPM.ev.nofit.lpd#' "$T/pkg/patches/car/manifest"
if run; then
    check "the EV GPM doesn't fit: plain GPM and library, the session library's EV build stays" \
        "2_tbt/HKMC_DiPO.apk=car/HKMC_DiPO.tbt.lpd|2_tbt/HKMC_GPM.apk=car/HKMC_GPM.tbt.lpd|2_tbt/libautoreceiver_infobank.so=common/lib.tbt.lpd|2_tbt/libiap2session.so=common/iap2.ev.lpd|" "$(left)"
    check "EV recorded with only the session library" "1" "$(cat "$T/build/ev")"
    check "only CarPlay's half recorded" "0 1" "$(cat "$T/build/aa_ev") $(cat "$T/build/carplay_ev")"
    grep -q "the Android Auto EV build doesn't fit this car's files" "$T/log" && echo "ok    the dropped Android Auto half is logged" || { echo "FAIL  the dropped Android Auto half isn't logged"; fail=1; }
else
    echo "FAIL  the EV GPM doesn't fit: the build stopped (basic mode)"; fail=1
fi

sed -i 's#common/iap2.ev.lpd#common/iap2.ev.nofit.lpd#' "$T/pkg/patches/car/manifest"
if run; then
    check "neither EV feature fits: the plain build" \
        "2_tbt/HKMC_DiPO.apk=car/HKMC_DiPO.tbt.lpd|2_tbt/HKMC_GPM.apk=car/HKMC_GPM.tbt.lpd|2_tbt/libautoreceiver_infobank.so=common/lib.tbt.lpd|" "$(left)"
    check "no EV recorded when neither fits" "0" "$(cat "$T/build/ev")"
    check "neither half recorded" "0 0" "$(cat "$T/build/aa_ev") $(cat "$T/build/carplay_ev")"
else
    echo "FAIL  neither EV feature fits: the build stopped (basic mode)"; fail=1
fi

# GPM from code lines (as on the EV6 sets): the EV code doesn't match this car's
cat > "$T/pkg/patches/car/manifest" <<'M'
2_tbt code HKMC_GPM universal/HKMC_GPM.tbt.code.lpd aaa
2_tbt app HKMC_GPM car/HKMC_GPM.tbt.lpd aaa
2_tbt app HKMC_DiPO car/HKMC_DiPO.tbt.lpd bbb
2_tbt file libautoreceiver_infobank.so common/lib.tbt.lpd ddd
2_tbt+ev code HKMC_GPM universal/HKMC_GPM.ev.nofit.lpd eee
2_tbt+ev file libautoreceiver_infobank.so common/lib.ev.lpd fff
2_tbt+ev file libiap2session.so common/iap2.ev.lpd ggg
M
run
check "the EV GPM code doesn't match: plain GPM from the code line and plain library, the session library's EV build stays" \
    "2_tbt/HKMC_DiPO.apk=car/HKMC_DiPO.tbt.lpd|2_tbt/HKMC_GPM.apk=universal/HKMC_GPM.tbt.code.lpd|2_tbt/libautoreceiver_infobank.so=common/lib.tbt.lpd|2_tbt/libiap2session.so=common/iap2.ev.lpd|" "$(left)"
check "EV recorded with only the session library (code lines)" "1" "$(cat "$T/build/ev")"

: > "$T/drive/EVERGREEN-NO-EV"
printf '[nemesis]\ntype=install\npath=packages/wireless.carplay.aa.zip\n' > "$T/drive/NEMESIS.data"
run
check "EVERGREEN-NO-EV leaves out both EV features" \
    "2_tbt/HKMC_DiPO.apk=car/HKMC_DiPO.tbt.lpd|2_tbt/HKMC_GPM.apk=universal/HKMC_GPM.tbt.code.lpd|2_tbt/libautoreceiver_infobank.so=common/lib.tbt.lpd|" "$(left)"
rm -f "$T/drive/EVERGREEN-NO-EV"

# Each half left out on purpose, by its switch or its marker
cat > "$T/pkg/patches/car/manifest" <<'M'
2_tbt app HKMC_GPM car/HKMC_GPM.tbt.lpd aaa
2_tbt app HKMC_DiPO car/HKMC_DiPO.tbt.lpd bbb
2_tbt file libautoreceiver_infobank.so common/lib.tbt.lpd ddd
2_tbt+ev app HKMC_GPM car/HKMC_GPM.ev.lpd eee
2_tbt+ev file libautoreceiver_infobank.so common/lib.ev.lpd fff
2_tbt+ev file libiap2session.so common/iap2.ev.lpd ggg
M
both="2_tbt/HKMC_DiPO.apk=car/HKMC_DiPO.tbt.lpd|2_tbt/HKMC_GPM.apk=car/HKMC_GPM.ev.lpd|2_tbt/libautoreceiver_infobank.so=common/lib.ev.lpd|2_tbt/libiap2session.so=common/iap2.ev.lpd|"
aa_only="2_tbt/HKMC_DiPO.apk=car/HKMC_DiPO.tbt.lpd|2_tbt/HKMC_GPM.apk=car/HKMC_GPM.ev.lpd|2_tbt/libautoreceiver_infobank.so=common/lib.ev.lpd|"
cp_only="2_tbt/HKMC_DiPO.apk=car/HKMC_DiPO.tbt.lpd|2_tbt/HKMC_GPM.apk=car/HKMC_GPM.tbt.lpd|2_tbt/libautoreceiver_infobank.so=common/lib.tbt.lpd|2_tbt/libiap2session.so=common/iap2.ev.lpd|"
plain="2_tbt/HKMC_DiPO.apk=car/HKMC_DiPO.tbt.lpd|2_tbt/HKMC_GPM.apk=car/HKMC_GPM.tbt.lpd|2_tbt/libautoreceiver_infobank.so=common/lib.tbt.lpd|"
both_first="2_tbt/HKMC_DiPO.apk=car/HKMC_DiPO.tbt.lpd|2_tbt/HKMC_GPM.apk=car/HKMC_GPM.ev.lpd|2_tbt/libautoreceiver_infobank.so=common/lib.ev.lpd|2_tbt/libiap2session.so=common/iap2.ev.first.lpd|"
records() { echo "$(cat "$T/build/ev") $(cat "$T/build/aa_ev") $(cat "$T/build/carplay_ev")"; }
logged() { # <what> <text>
    grep -qF -- "$2" "$T/log" && echo "ok    $1 is logged" || { echo "FAIL  $1 isn't logged"; fail=1; }
}
not_logged() { # <what> <text>
    if grep -qF -- "$2" "$T/log"; then echo "FAIL  $1 is logged"; fail=1; else echo "ok    $1 isn't logged"; fi
}
# case_ <name> <expected left()> <expected records>: one build with the switches and markers set
case_() {
    if run; then
        check "$1" "$2" "$(left)"
        check "$1: recorded" "$3" "$(records)"
    else
        echo "FAIL  $1: the build stopped (basic mode)"; fail=1
    fi
}
drive() { # <marker>: that marker next to our NEMESIS.data on the install drive
    : > "$T/drive/$1"
    printf '[nemesis]\ntype=install\npath=packages/wireless.carplay.aa.zip\n' > "$T/drive/NEMESIS.data"
}

echo 0 > "$T/prop_persist.eg.carplay_ev"
case_ "persist.eg.carplay_ev=0: the session library stays stock, Android Auto's EV builds go in" "$aa_only" "1 1 0"
logged "the CarPlay switch" "CarPlay EV routing left out (persist.eg.carplay_ev=0): the stock libiap2session.so stays"
echo 1 > "$T/prop_persist.eg.carplay_ev"
case_ "persist.eg.carplay_ev=1: both halves" "$both" "1 1 1"
rm -f "$T/prop_persist.eg.carplay_ev"
drive EVERGREEN-NO-CARPLAY-EV
case_ "EVERGREEN-NO-CARPLAY-EV: the session library stays stock" "$aa_only" "1 1 0"
logged "the CarPlay marker" "CarPlay EV routing left out (EVERGREEN-NO-CARPLAY-EV on the install drive)"
printf '[nemesis]\ntype=install\npath=packages/other.package.zip\n' > "$T/drive/NEMESIS.data"
case_ "EVERGREEN-NO-CARPLAY-EV for another package's drive is ignored" "$both" "1 1 1"
rm -f "$T/drive/EVERGREEN-NO-CARPLAY-EV" "$T/drive/NEMESIS.data"

echo 0 > "$T/prop_persist.eg.aa_ev"
case_ "persist.eg.aa_ev=0: plain GPM and library, CarPlay EV routing goes in" "$cp_only" "1 0 1"
logged "the Android Auto switch" "Android Auto EV features left out (persist.eg.aa_ev=0)"
not_logged "with its switch off, an Android Auto EV build that doesn't fit" "the Android Auto EV build doesn't fit"
echo 0 > "$T/prop_persist.eg.carplay_ev"
case_ "both switches 0: the plain build" "$plain" "0 0 0"
rm -f "$T/prop_persist.eg.aa_ev" "$T/prop_persist.eg.carplay_ev"
drive EVERGREEN-NO-AA-EV
case_ "EVERGREEN-NO-AA-EV: plain GPM and library, CarPlay EV routing goes in" "$cp_only" "1 0 1"
logged "the Android Auto marker" "Android Auto EV features left out (EVERGREEN-NO-AA-EV on the install drive)"
rm -f "$T/drive/EVERGREEN-NO-AA-EV"
drive EVERGREEN-NO-EV
case_ "EVERGREEN-NO-EV still leaves both halves out" "$plain" "0 0 0"
rm -f "$T/drive/EVERGREEN-NO-EV" "$T/drive/NEMESIS.data"

# a session library an earlier build left in the build folder (one that never reached the
# install, e.g. refused by the preinstall checks) never goes in when this build leaves it out
run
echo 0 > "$T/prop_persist.eg.carplay_ev"
if run_again; then
    check "persist.eg.carplay_ev=0 over an earlier build: its session library is gone" "$aa_only" "$(left)"
else
    echo "FAIL  persist.eg.carplay_ev=0 over an earlier build: the build stopped"; fail=1
fi
rm -f "$T/prop_persist.eg.carplay_ev"
run
drive EVERGREEN-NO-EV
if run_again; then
    check "EVERGREEN-NO-EV over an earlier build: its session library is gone" "$plain" "$(left)"
else
    echo "FAIL  EVERGREEN-NO-EV over an earlier build: the build stopped"; fail=1
fi
rm -f "$T/drive/EVERGREEN-NO-EV" "$T/drive/NEMESIS.data"
run
sed -i 's#common/iap2.ev.lpd#common/iap2.ev.nofit.lpd#' "$T/pkg/patches/car/manifest"
if run_again; then
    check "a session library that doesn't fit, over an earlier build: it is gone" "$aa_only" "$(left)"
else
    echo "FAIL  a session library that doesn't fit, over an earlier build: the build stopped"; fail=1
fi

# two lines for the session library: the first that fits is built, and one built isn't
# tried again (its next line would take it out)
sed -i 's#^2_tbt+ev file libiap2session.so common/iap2.ev.nofit.lpd ggg$#&\n2_tbt+ev file libiap2session.so common/iap2.ev.second.lpd hhh#' "$T/pkg/patches/car/manifest"
case_ "the session library's first line doesn't fit, its second does: the second goes in" \
    "2_tbt/HKMC_DiPO.apk=car/HKMC_DiPO.tbt.lpd|2_tbt/HKMC_GPM.apk=car/HKMC_GPM.ev.lpd|2_tbt/libautoreceiver_infobank.so=common/lib.ev.lpd|2_tbt/libiap2session.so=common/iap2.ev.second.lpd|" "1 1 1"
not_logged "a session library that went in, as left out," "CarPlay EV routing without"
sed -i -e 's#common/iap2.ev.nofit.lpd ggg#common/iap2.ev.first.lpd ggg#' -e 's#common/iap2.ev.second.lpd hhh#common/iap2.ev.second.nofit.lpd hhh#' "$T/pkg/patches/car/manifest"
case_ "the session library's first line fits, its second doesn't: the first stays" "$both_first" "1 1 1"
sed -i 's#common/iap2.ev.first.lpd ggg#common/iap2.ev.first.nofit.lpd ggg#' "$T/pkg/patches/car/manifest"
case_ "neither of the session library's lines fits" "$aa_only" "1 1 0"
check "a session library none of whose lines fit is logged once" "1" "$(grep -c 'CarPlay EV routing without 2_tbt/libiap2session.so' "$T/log")"

# two EV lines for GPM (a code line, then an app line, as in the neev set)
cat > "$T/pkg/patches/car/manifest" <<'M'
2_tbt app HKMC_GPM car/HKMC_GPM.tbt.lpd aaa
2_tbt app HKMC_DiPO car/HKMC_DiPO.tbt.lpd bbb
2_tbt file libautoreceiver_infobank.so common/lib.tbt.lpd ddd
2_tbt+ev code HKMC_GPM universal/HKMC_GPM.ev.code.lpd eee
2_tbt+ev app HKMC_GPM car/HKMC_GPM.ev.nofit.lpd eef
2_tbt+ev file libautoreceiver_infobank.so common/lib.ev.lpd fff
2_tbt+ev file libiap2session.so common/iap2.ev.lpd ggg
M
case_ "the EV GPM's code line fits, its app line doesn't: the code line's build stays" \
    "2_tbt/HKMC_DiPO.apk=car/HKMC_DiPO.tbt.lpd|2_tbt/HKMC_GPM.apk=universal/HKMC_GPM.ev.code.lpd|2_tbt/libautoreceiver_infobank.so=common/lib.ev.lpd|2_tbt/libiap2session.so=common/iap2.ev.lpd|" "1 1 1"

# a set that doesn't name the session library, over an earlier build that made it
cat > "$T/pkg/patches/car/manifest" <<'M'
2_tbt app HKMC_GPM car/HKMC_GPM.tbt.lpd aaa
2_tbt app HKMC_DiPO car/HKMC_DiPO.tbt.lpd bbb
2_tbt file libautoreceiver_infobank.so common/lib.tbt.lpd ddd
2_tbt+ev app HKMC_GPM car/HKMC_GPM.ev.lpd eee
2_tbt+ev file libautoreceiver_infobank.so common/lib.ev.lpd fff
M
mkdir -p "$T/build/2_tbt"; echo old > "$T/build/2_tbt/libiap2session.so"
if run_again; then
    check "a set without CarPlay EV routing, over an earlier build's session library: it is gone" "$aa_only" "$(left)"
    check "a set without CarPlay EV routing: recorded" "1 1 0" "$(records)"
else
    echo "FAIL  a set without CarPlay EV routing: the build stopped"; fail=1
fi
echo 0 > "$T/prop_persist.eg.carplay_ev"
case_ "persist.eg.carplay_ev=0 on a set without CarPlay EV routing" "$aa_only" "1 1 0"
not_logged "on a set without it, CarPlay EV routing" "CarPlay EV routing left out"
rm -f "$T/prop_persist.eg.carplay_ev"

# the universal build (no set of its own) over an earlier build's session library
mkdir -p "$T/build/2_tbt"; echo old > "$T/build/2_tbt/libiap2session.so"
echo auto > "$T/variant"
if run_again; then
    check "the universal build: an earlier build's session library is gone" "" "$([ -e "$T/build/2_tbt/libiap2session.so" ] && echo left)"
else
    echo "FAIL  the universal build stopped"; fail=1
fi
rm -f "$T/variant"

# a CarPlay-only set: no Android Auto EV lines
cat > "$T/pkg/patches/car/manifest" <<'M'
2_tbt app HKMC_GPM car/HKMC_GPM.tbt.lpd aaa
2_tbt app HKMC_DiPO car/HKMC_DiPO.tbt.lpd bbb
2_tbt file libautoreceiver_infobank.so common/lib.tbt.lpd ddd
2_tbt+ev file libiap2session.so common/iap2.ev.lpd ggg
M
case_ "a set with only CarPlay EV routing: Android Auto's half recorded off" "$cp_only" "1 0 1"
echo 0 > "$T/prop_persist.eg.aa_ev"
case_ "persist.eg.aa_ev=0 on a set with only CarPlay EV routing" "$cp_only" "1 0 1"
not_logged "on a set without them, Android Auto's EV features" "Android Auto EV features left out"
rm -f "$T/prop_persist.eg.aa_ev"

# whatever the halves did, a plain line that doesn't fit still stops the build
sed -i 's#car/HKMC_DiPO.tbt.lpd#car/HKMC_DiPO.tbt.nofit.lpd#' "$T/pkg/patches/car/manifest"
echo 0 > "$T/prop_persist.eg.carplay_ev"
if run 2>/dev/null; then echo "FAIL  a plain line that doesn't fit should stop the build with a half switched off"; fail=1; else echo "ok    a plain line that doesn't fit stops the build with a half switched off"; fi
rm -f "$T/prop_persist.eg.carplay_ev"

# a file whose only line is a code line (as Iap2ServerApp, or every app on the 260903 Ioniq 5
# and the Sportage): if it doesn't fit, the build fails (basic mode), never goes on without it
cat > "$T/pkg/patches/car/manifest" <<'M'
2_tbt code HKMC_GPM universal/HKMC_GPM.tbt.nofit.lpd aaa
2_tbt app HKMC_DiPO car/HKMC_DiPO.tbt.lpd bbb
2_tbt file libautoreceiver_infobank.so common/lib.tbt.lpd ddd
M
if run; then
    echo "FAIL  the only line for GPM doesn't fit: the build went on without it"; fail=1
else
    check "the only line for GPM doesn't fit: the build fails and says which file" \
        "1" "$(grep -c 'no line of patches/car/manifest builds 2_tbt/HKMC_GPM' "$T/log")"
fi
[ $fail = 0 ]
