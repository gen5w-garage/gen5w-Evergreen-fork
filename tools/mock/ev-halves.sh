#!/bin/sh
# The EV halves on the mock head unit: Android Auto's EV features and CarPlay EV routing,
# each switched on and off, each failing to fit, and updates between those states, for
# one car whose set has both halves. Each case installs (after an older version where it
# says so), checks which builds GPM, the AA library and the session library ended up as,
# and the log lines that say why, then uninstalls: /system must come back as it was.
# usage: tools/mock/ev-halves.sh <package zip> <ro.build.product> <region dir> <stock system dir> [older zip ...]
#
# Uses install-test.sh's stand-in session library (MOCK_IAP2), so it needs MOCK_PYTHON
# (default python3) with bsdiff4 (tools/requirements.txt). Each older zip is installed first
# and updated to this package with CarPlay EV routing switched off. Other MOCK_* options
# (MOCK_SH, MOCK_NEMESIS, ...) apply to every case. Exits 1 if any case fails.
set -e
HERE=$(cd "$(dirname "$0")" && pwd)
[ $# -ge 4 ] || { sed -n '2,/^[^#]/s/^# \{0,1\}//p' "$0"; exit 2; }
ZIP=$(cd "$(dirname "$1")" && pwd)/$(basename "$1"); PROD=$2; TD=$3; SRC=$4
shift 4
fail=0 n=0
# case <name> <expected AA EV> <expected CarPlay EV> <log texts, ;-separated> [VAR=value ...]
case_() {
    _name=$1 _aa=$2 _cp=$3 _log=$4
    shift 4
    n=$((n + 1))
    if out=$(env MOCK_IAP2=1 MOCK_EXPECT_AA_EV="$_aa" MOCK_EXPECT_CARPLAY_EV="$_cp" MOCK_EXPECT_LOG="$_log" "$@" \
        sh "$HERE/install-test.sh" "$ZIP" "$PROD" "$TD" "$SRC" 2>&1) \
        && echo "$out" | grep -q '^INSTALL OK full mode'; then
        r=PASS
    else
        r=FAIL; fail=1
    fi
    printf '%-4s %-34s AA EV %s, CarPlay EV %s | %s | %s\n' "$r" "$_name" "$_aa" "$_cp" \
        "$(echo "$out" | grep -E '^aa ev after install' | head -1)" "$(echo "$out" | grep -E '^carplay ev after install' | head -1)"
    [ $r = PASS ] || echo "$out" | grep -E 'not as expected|not in the install|FAIL|UNINSTALL|INSTALL|^toolbox: [0-9]|^    [a-z]' | sed 's/^/     /'
    return 0
}
OFF="CarPlay EV routing left out (persist.eg.carplay_ev=0)"
AAOFF="Android Auto EV features left out (persist.eg.aa_ev=0)"
STOCK="CarPlay EV routing not in this build: libiap2session.so stays stock"
IN="OK: CarPlay EV routing: "

case_ "default: both halves"                 1 1 "EV features: 3 file(s) built (Android Auto EV 1, CarPlay EV routing 1);$IN"
case_ "persist.eg.carplay_ev=0"              1 0 "$OFF;$STOCK" MOCK_PROPS=persist.eg.carplay_ev=0
case_ "persist.eg.aa_ev=0"                   0 1 "$AAOFF;$IN" MOCK_PROPS=persist.eg.aa_ev=0
case_ "both switches 0"                      0 0 "$AAOFF;$OFF;$STOCK" "MOCK_PROPS=persist.eg.aa_ev=0 persist.eg.carplay_ev=0"
case_ "EVERGREEN-NO-CARPLAY-EV"              1 0 "CarPlay EV routing left out (EVERGREEN-NO-CARPLAY-EV on the install drive)" MOCK_OPT=EVERGREEN-NO-CARPLAY-EV
case_ "EVERGREEN-NO-AA-EV"                   0 1 "Android Auto EV features left out (EVERGREEN-NO-AA-EV on the install drive);$IN" MOCK_OPT=EVERGREEN-NO-AA-EV
case_ "EVERGREEN-NO-EV"                      0 0 "EVERGREEN-NO-EV on the install drive" MOCK_NO_EV=1
case_ "session library not the stock one"    1 0 "CarPlay EV routing without 2_tbt/libiap2session.so;$STOCK" MOCK_IAP2=other
case_ "EV GPM delta doesn't fit"             0 1 "the Android Auto EV build doesn't fit this car's files;$IN" MOCK_AA_EV_MISFIT=1
case_ "neither half fits"                    0 0 "the Android Auto EV build doesn't fit this car's files;CarPlay EV routing without 2_tbt/libiap2session.so" MOCK_IAP2=other MOCK_AA_EV_MISFIT=1
case_ "update: both -> carplay_ev=0"         1 0 "$OFF;$STOCK" MOCK_FROM="$ZIP" MOCK_PROPS=persist.eg.carplay_ev=0
case_ "update: both -> aa_ev=0"              0 1 "$AAOFF;$IN" MOCK_FROM="$ZIP" MOCK_PROPS=persist.eg.aa_ev=0
case_ "update: both off -> both"             1 1 "$IN" MOCK_FROM="$ZIP" "MOCK_FROM_PROPS=persist.eg.aa_ev=0 persist.eg.carplay_ev=0" "MOCK_PROPS=persist.eg.aa_ev=1 persist.eg.carplay_ev=1"
case_ "update: carplay_ev=0 -> aa_ev=0"      0 1 "$AAOFF;$IN" MOCK_FROM="$ZIP" MOCK_FROM_PROPS=persist.eg.carplay_ev=0 "MOCK_PROPS=persist.eg.aa_ev=0 persist.eg.carplay_ev=1"
for _o in "$@"; do
    case_ "update: $(basename "$(dirname "$_o")") -> carplay_ev=0" 1 0 "$OFF;$STOCK" MOCK_FROM="$_o" MOCK_PROPS=persist.eg.carplay_ev=0
done
echo "$n cases, $([ $fail = 0 ] && echo all passed || echo some FAILED)"
exit $fail
