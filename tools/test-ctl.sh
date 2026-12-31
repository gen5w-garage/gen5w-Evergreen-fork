#!/bin/sh
# Off-car tests of the switches' interface: bin/ctl.sh (get, set) and scripts/preun.sh (an update
# keeps the switches, an uninstall removes them). The scripts run with only toolbox stand-ins on
# their PATH (tools/toolbox-stubs.sh), plus getprop and setprop stand-ins that keep each property in
# a file and refuse what property_service refuses.
#
# usage: tools/test-ctl.sh [shell]   (default sh; CI runs bash and mksh)
set -e
SH=$(command -v "${1:-sh}")
ROOT=$(cd "$(dirname "$0")/.." && pwd)
PKG=$ROOT/packages/wireless-carplay-aa
T=$(mktemp -d)
trap 'rm -rf "$T"' EXIT
fail=0
ok() {
    if eval "$2"; then
        echo "ok    $1"
    else
        echo "FAIL  $1"
        fail=1
    fi
}
. "$ROOT/tools/toolbox-stubs.sh"
make_toolbox "$T/tb"
ln -s "$SH" "$T/tb/sh"

# Properties: one file each in $T/props. Names over 31 characters, values over 91 and names with
# a refuse.<name> file are refused (nothing changes), as property_service does.
cat << 'EOF' > "$T/tb/getprop"
#!/bin/sh
[ $# -eq 1 ] || { echo "getprop: one name" >&2; exit 1; }
cat "$STUB_DIR/props/$1" 2>/dev/null || echo ""
EOF
cat << 'EOF' > "$T/tb/setprop"
#!/bin/sh
[ $# -eq 2 ] || { echo "usage: setprop <key> <value>" >&2; exit 1; }
echo "$1=$2" >> "$STUB_DIR/setprop.log"
[ ${#1} -le 31 ] && [ ${#2} -le 91 ] && [ ! -e "$STUB_DIR/refuse.$1" ] || exit 0
echo "$2" > "$STUB_DIR/props/$1"
EOF
chmod +x "$T/tb/getprop" "$T/tb/setprop"
export STUB_DIR="$T"

A=$T/apps/wireless.carplay.aa
mkdir -p "$T/props" "$A/bin" "$A/scripts" "$A/svc" "$T/data/nemesis/evergreen"
rw() {
    sed -e "s|/data/nemesis/apps|$T/apps|g" \
        -e "s|/data/nemesis/evergreen|$T/data/nemesis/evergreen|g" \
        -e "s|/data/data/|$T/data/data/|g" \
        -e "s|/data/property/|$T/data/property/|g" \
        -e "s|^export PATH=.*|export PATH=$T/tb|" \
        "$PKG/$1" > "$A/$1"
}
rw scripts/contract.sh
rw bin/ctl.sh
ctl() { "$SH" "$A/bin/ctl.sh" "$@" 2>> "$T/stderr"; }
# A line of `ctl get`, its output read whole first: grep -q stops reading at the first match,
# and a writer that is still writing then fails with EPIPE, said on stderr where SIGPIPE is
# ignored (as on GitHub's runners).
get_has() { _g=$(ctl get); echo "$_g" | grep -qx "$1"; }
prop() { cat "$T/props/$1" 2>/dev/null || true; }
setp() { echo "$2" > "$T/props/$1"; }
clear_props() { rm -f "$T"/props/* "$T"/refuse.*; }

# =============================================================================
# ctl.sh get
# =============================================================================
_all0="ar_hud=0
aa_lanes=0
car_lanes=0
side_roads=map
night_hold=0
aa_dpi=240
aa_resume=0
aa_link=0
aa_hevc=0
tbt_log=0
detailed_logs=0
aa_ev=1
carplay_ev=1"
_out=$(ctl get) || _rc=$?
ok "get: every switch off, the car's own density, side roads from the car's map" '[ "$_out" = "$_all0" ]'
setp persist.eg.ar_hud 1
setp persist.eg.aa_dpi 200
_out=$(ctl get)
ok "get: the properties" 'echo "$_out" | grep -qx "ar_hud=1" && echo "$_out" | grep -qx "aa_dpi=200"'
clear_props

# =============================================================================
# ctl.sh set
# =============================================================================
_out=$(ctl set ar_hud 1) && _rc=0 || _rc=$?
ok "set ar_hud 1: set and said so" '[ "$_rc" = 0 ] && [ "$_out" = ar_hud=1 ] && [ "$(prop persist.eg.ar_hud)" = 1 ]'
_out=$(ctl set ar_hud 0) && _rc=0 || _rc=$?
ok "set ar_hud 0" '[ "$_rc" = 0 ] && [ "$(prop persist.eg.ar_hud)" = 0 ]'
for _n in car_lanes tbt_log detailed_logs; do
    ctl set "$_n" 1 > /dev/null || true
done
ok "set: every 0/1 switch" '[ "$(cat "$T"/props/persist.eg.car_lanes "$T"/props/persist.eg.tbt_log "$T"/props/persist.eg.detailed_logs | tr -d "\n")" = 111 ]'
ctl set night_hold 1 > /dev/null
ok "set night_hold 1: on (off while unset)" '[ "$(prop persist.eg.night_hold)" = 1 ] && get_has "night_hold=1"'
ctl set aa_resume 1 > /dev/null
ok "set aa_resume 1: on (off while unset)" '[ "$(prop persist.eg.aa_resume)" = 1 ] && get_has "aa_resume=1"'
ctl set aa_link 1 > /dev/null
ok "set aa_link 1: on (off while unset)" '[ "$(prop persist.eg.aa_link)" = 1 ] && get_has "aa_link=1"'
_out=$(ctl set aa_hevc 1) && _rc=0 || _rc=$?
ok "set aa_hevc 1: on (off while unset)" '[ "$_rc" = 0 ] && [ "$_out" = aa_hevc=1 ] && [ "$(prop persist.eg.aa_hevc)" = 1 ] && get_has "aa_hevc=1"'
_out=$(ctl set aa_hevc 7) && _rc=0 || _rc=$?
ok "set aa_hevc 7: refused (bad_value), nothing changed" '[ "$_rc" = 1 ] && [ "$_out" = error=bad_value ] && [ "$(prop persist.eg.aa_hevc)" = 1 ]'
ctl set aa_hevc 0 > /dev/null
ok "set aa_hevc 0: off" '[ "$(prop persist.eg.aa_hevc)" = 0 ] && get_has "aa_hevc=0"'
ctl set aa_lanes 0 > /dev/null
ok "set aa_lanes 0: off" '[ "$(prop persist.eg.aa_lanes)" = 0 ] && get_has "aa_lanes=0"'
_out=$(ctl set carplay_ev 0) && _rc=0 || _rc=$?
ok "set carplay_ev 0: off (on while unset; read at the next install)" '[ "$_rc" = 0 ] && [ "$_out" = carplay_ev=0 ] && [ "$(prop persist.eg.carplay_ev)" = 0 ] && get_has "carplay_ev=0"'
_out=$(ctl set carplay_ev 2) && _rc=0 || _rc=$?
ok "set carplay_ev 2: refused (bad_value), nothing changed" '[ "$_rc" = 1 ] && [ "$_out" = error=bad_value ] && [ "$(prop persist.eg.carplay_ev)" = 0 ]'
ctl set carplay_ev 1 > /dev/null
ok "set carplay_ev 1: on" '[ "$(prop persist.eg.carplay_ev)" = 1 ] && get_has "carplay_ev=1"'
_out=$(ctl set aa_ev 0) && _rc=0 || _rc=$?
ok "set aa_ev 0: off (on while unset; read at the next install)" '[ "$_rc" = 0 ] && [ "$_out" = aa_ev=0 ] && [ "$(prop persist.eg.aa_ev)" = 0 ] && get_has "aa_ev=0" && get_has "carplay_ev=1"'
_out=$(ctl set aa_ev on) && _rc=0 || _rc=$?
ok "set aa_ev on: refused (bad_value), nothing changed" '[ "$_rc" = 1 ] && [ "$_out" = error=bad_value ] && [ "$(prop persist.eg.aa_ev)" = 0 ]'
ctl set aa_ev 1 > /dev/null
ok "set aa_ev 1: on" '[ "$(prop persist.eg.aa_ev)" = 1 ] && get_has "aa_ev=1"'
for _v in off lanes both map; do
    _out=$(ctl set side_roads "$_v") && _rc=0 || _rc=$?
    ok "set side_roads $_v" '[ "$_rc" = 0 ] && [ "$_out" = "side_roads=$_v" ] && [ "$(prop persist.eg.side_roads)" = "$_v" ] && get_has "side_roads=$_v"'
done
for _v in 1 0 "" MAP Both on "lanes map" "map;x"; do
    _out=$(ctl set side_roads "$_v") && _rc=0 || _rc=$?
    ok "set side_roads '$_v': refused (bad_value), nothing changed" '[ "$_rc" = 1 ] && [ "$_out" = error=bad_value ] && [ "$(prop persist.eg.side_roads)" = map ]'
done
for _v in 2 -1 "" on "1 " " 1" "1;x"; do
    _out=$(ctl set ar_hud "$_v") && _rc=0 || _rc=$?
    ok "set ar_hud '$_v': refused (bad_value), nothing changed" '[ "$_rc" = 1 ] && [ "$_out" = error=bad_value ] && [ "$(prop persist.eg.ar_hud)" = 0 ]'
done
for _n in nosuch gal_version persist.eg.ar_hud AR_HUD "ar_hud aa_lanes" "ar_hud;x" ""; do
    _out=$(ctl set "$_n" 1) && _rc=0 || _rc=$?
    ok "set '$_n': refused (unknown_name)" '[ "$_rc" = 1 ] && [ "$_out" = error=unknown_name ]'
done
for _v in 100 240 320; do
    _out=$(ctl set aa_dpi "$_v") && _rc=0 || _rc=$?
    ok "set aa_dpi $_v" '[ "$_rc" = 0 ] && [ "$_out" = "aa_dpi=$_v" ] && [ "$(prop persist.eg.aa_dpi)" = "$_v" ]'
done
for _v in 99 321 0160 2e2 abc 1 -200; do
    _out=$(ctl set aa_dpi "$_v") && _rc=0 || _rc=$?
    ok "set aa_dpi '$_v': refused (bad_value)" '[ "$_rc" = 1 ] && [ "$_out" = error=bad_value ] && [ "$(prop persist.eg.aa_dpi)" = 320 ]'
done
_out=$(ctl set aa_dpi default) && _rc=0 || _rc=$?
ok "set aa_dpi default: the car's own density, 240" '[ "$_rc" = 0 ] && [ "$_out" = aa_dpi=240 ] && [ "$(prop persist.eg.aa_dpi)" = 240 ]'
ctl set aa_dpi 200 > /dev/null
_out=$(ctl set aa_dpi "") && _rc=0 || _rc=$?
ok "set aa_dpi '': 240 as well" '[ "$_rc" = 0 ] && [ "$_out" = aa_dpi=240 ] && [ "$(prop persist.eg.aa_dpi)" = 240 ]'
ok "get: 240, the car's own" 'get_has "aa_dpi=240"'
: > "$T/refuse.persist.eg.car_lanes"
_out=$(ctl set car_lanes 0) && _rc=0 || _rc=$?
ok "set: a property the system refuses is an error (setprop_failed)" '[ "$_rc" = 1 ] && [ "$_out" = error=setprop_failed ] && [ "$(prop persist.eg.car_lanes)" = 1 ]'
rm -f "$T/refuse.persist.eg.car_lanes"
for _a in "set" "set ar_hud" "set ar_hud 1 2" "" "nosuch" "get x"; do
    _out=$(ctl $_a) && _rc=0 || _rc=$?
    ok "'ctl.sh $_a': usage error" '[ "$_rc" = 1 ] && [ "$_out" = error=usage ]'
done

# =============================================================================
# scripts/preun.sh: an update keeps the switches; a real uninstall removes them
# =============================================================================
# The rest of the preuninstall (scripts/common.sh: the parts, the apps) is the mock install's to
# test (tools/mock/install-test.sh); here it only records that the parts were undone.
P=$T/pkg
mkdir -p "$P/scripts"
sed -e "s|/data/local/tmp/nemesis/stage/|$T/stage/|g" -e "s|/data/property/|$T/data/property/|g" \
    "$PKG/scripts/preun.sh" > "$P/scripts/preun.sh"
cp "$A/scripts/contract.sh" "$P/scripts/contract.sh"
cat << EOF > "$P/scripts/common.sh"
export PATH=$T/tb
PARTS_FILE=$T/parts
NEMESIS_STAGE=$T/stage/wireless.carplay.aa
log() { echo "\$1"; }
check_addons() { :; }
installed_parts_rev() { echo 1_projection; }
apps_hold() { :; }
apps_release() { :; }
aa_feature_ours() { return 1; }
aa_bt_key_reset() { :; }
ui_status() { :; }
hud_clear() { :; }
uninstall_parts() { echo "undone \$1" >> "$T/preun.calls"; }
adb_net_restore() { :; }
updating() {
    [ -f "\$NEMESIS_STAGE/NEMESIS.data" ] && return 0
    ls "\$NEMESIS_STAGE"/*/NEMESIS.data >/dev/null 2>&1
}
EOF
# the hotspot firewall service: records that the rules are taken out
mkdir -p "$P/svc"
printf '#!/bin/sh\necho "firewall $1" >> "%s/preun.calls"\n' "$T" > "$P/svc/hotspot-firewall.sh"
# toolbox's sync
printf '#!/bin/sh\nexit 0\n' > "$T/tb/sync"
chmod +x "$T/tb/sync"
preun_setup() {
    clear_props
    rm -rf "$T/stage" "$T/data/property"
    mkdir -p "$T/data/property"
    for _n in ar_hud aa_dpi detailed_logs aa_ev carplay_ev not_a_switch; do
        echo 1 > "$T/data/property/persist.eg.$_n"
        setp "persist.eg.$_n" 1
    done
    echo both > "$T/data/property/persist.eg.side_roads"
    setp persist.eg.side_roads both
    setp eg.other.status 1
}
preun() { (cd "$P" && "$SH" scripts/preun.sh) > "$T/preun.out" 2>> "$T/stderr"; }
all_kept() {
    for _n in ar_hud aa_dpi detailed_logs aa_ev carplay_ev; do
        [ -f "$T/data/property/persist.eg.$_n" ] && [ "$(prop "persist.eg.$_n")" = 1 ] || return 1
    done
    [ -f "$T/data/property/persist.eg.side_roads" ] && [ "$(prop persist.eg.side_roads)" = both ]
}
others_kept() {
    [ -f "$T/data/property/persist.eg.not_a_switch" ] && [ "$(prop persist.eg.not_a_switch)" = 1 ] &&
        [ "$(prop eg.other.status)" = 1 ]
}
rm -f "$T/preun.calls"
preun_setup
mkdir -p "$T/stage/wireless.carplay.aa"
: > "$T/stage/wireless.carplay.aa/NEMESIS.data"
preun
ok "preun, update (the new version staged): the switches stay" 'all_kept && others_kept && grep -q "update: the switches" "$T/preun.out"'
preun_setup
mkdir -p "$T/stage/wireless.carplay.aa/Evergreen"
: > "$T/stage/wireless.carplay.aa/Evergreen/NEMESIS.data"
preun
ok "preun, update with the package in a folder of its zip (NEMESIS takes that too): all stay" 'all_kept && others_kept'
preun_setup
mkdir -p "$T/stage/wireless.carplay.aa" "$T/stage/other.package"
: > "$T/stage/other.package/NEMESIS.data"
preun
ok "preun, uninstall (another package staged, ours empty): the switches go, their files too" '! ls "$T/data/property" | grep -q -e ar_hud -e aa_dpi -e detailed_logs -e aa_ev -e carplay_ev -e side_roads && [ -z "$(prop persist.eg.side_roads)" ] && [ -z "$(prop persist.eg.ar_hud)" ] && [ -z "$(prop persist.eg.aa_dpi)" ] && [ -z "$(prop persist.eg.detailed_logs)" ] && [ -z "$(prop persist.eg.aa_ev)" ] && [ -z "$(prop persist.eg.carplay_ev)" ]'
ok "preun, uninstall: other properties stay" 'others_kept'
ok "preun: the parts are undone in an update and an uninstall alike" '[ "$(grep -c "^undone 1_projection$" "$T/preun.calls")" = 3 ]'
ok "preun: the hotspot firewall rules are taken out in an update and an uninstall alike" '[ "$(grep -c "^firewall remove$" "$T/preun.calls")" = 3 ]'

ok "toolbox only: no option or command a toolbox lacks was used" '[ ! -s "$T/stderr" ]'
[ -s "$T/stderr" ] && sed 's/^/    /' "$T/stderr"

[ $fail = 0 ] && echo "All settings checks passed." || echo "Some settings checks failed."
exit $fail
