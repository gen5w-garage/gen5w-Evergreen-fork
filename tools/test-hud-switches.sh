#!/bin/sh
# Off-car test of the turn-by-turn apps' switches (packages/wireless-carplay-aa/scripts/common.sh:
# hud_setup, hud_clear): `setprop`/`getprop` answer from files, the install drive is a folder.
#   tools/test-hud-switches.sh [shell]   (default sh; CI also runs mksh)
set -e
SH=${1:-sh}
ROOT=$(cd "$(dirname "$0")/.." && pwd)
T=$(mktemp -d); trap 'rm -rf "$T"' EXIT
fail=0
ok() { if eval "$2"; then echo "ok    $1"; else echo "FAIL  $1"; fail=1; fi; }

mkdir -p "$T/bin" "$T/data/nemesis" "$T/usb0" "$T/props" "$T/pkg/scripts"
printf '#!/bin/sh\necho "$2" > %s/props/$1\n' "$T" > "$T/bin/setprop"
printf '#!/bin/sh\ncat %s/props/$1 2>/dev/null || echo ""\n' "$T" > "$T/bin/getprop"
chmod +x "$T/bin/setprop" "$T/bin/getprop"
cp "$ROOT/packages/wireless-carplay-aa/scripts/cars.sh" "$T/pkg/scripts/"
sed -e "s|/data/nemesis|$T/data/nemesis|g" -e "s|^export PATH=.*|export PATH=$T/bin:/usr/bin:/bin|" \
    -e "s|for _d in /storage/usb0 .*; do|for _d in $T/usb0; do|" \
    "$ROOT/packages/wireless-carplay-aa/scripts/common.sh" > "$T/pkg/scripts/common.sh"
grep -q "for _d in $T/usb0; do" "$T/pkg/scripts/common.sh" || { echo "FAIL  the install drive's folders are not where the test expects"; exit 1; }
printf '[nemesis]\nversion=1.0\ntype=install\npath=packages/wireless.carplay.aa.zip\n' > "$T/usb0/NEMESIS.data"

sed -e "s|/data/nemesis|$T/data/nemesis|g" "$ROOT/packages/wireless-carplay-aa/scripts/contract.sh" > "$T/pkg/scripts/contract.sh"
run() { (cd "$T/pkg" && "$SH" -c ". ./scripts/common.sh; $1") > "$T/out" 2>&1; }
prop() { cat "$T/props/persist.eg.$1" 2>/dev/null || true; }
markers() { rm -f "$T/usb0"/EVERGREEN-*; for m in "$@"; do : > "$T/usb0/$m"; done; }

# Another way (the owner's own setprop) set these before any install; an earlier install's marker
# turned ar_smooth on (part of ar_hud now)
echo 1 > "$T/props/persist.eg.night_hold"
echo 0 > "$T/props/persist.eg.car_lanes"
mkdir -p "$T/data/nemesis"
echo 1 > "$T/props/persist.eg.ar_smooth"
: > "$T/data/nemesis/wireless.carplay.aa.hud.ar_smooth"

markers EVERGREEN-AR-HUD EVERGREEN-TBT-LOG
run hud_setup
ok "a marker sets its switch to 1" '[ "$(prop ar_hud)" = 1 ] && [ "$(prop tbt_log)" = 1 ]'
ok "EVERGREEN-AR-HUD sets ar_hud alone; an ar_smooth an earlier install turned on goes back to 0" '[ "$(prop ar_smooth)" = 0 ] && [ ! -e "$T/data/nemesis/wireless.carplay.aa.hud.ar_smooth" ]'
ok "and says so in the install log" 'grep -q "EVERGREEN-AR-HUD on the install drive" "$T/out"'
ok "no marker: a switch set another way is left as it is" '[ "$(prop night_hold)" = 1 ] && [ "$(prop car_lanes)" = 0 ]'
ok "no marker, never set: still unset" '[ -z "$(prop aa_resume)" ] && [ -z "$(prop aa_link)" ] && [ -z "$(prop aa_lanes)" ]'

markers EVERGREEN-AR-HUD
run hud_setup
ok "install again without one marker: its switch back to 0" '[ "$(prop tbt_log)" = 0 ]'
ok "the other marker's switch stays 1" '[ "$(prop ar_hud)" = 1 ]'
ok "the switch set another way: as it was" '[ "$(prop night_hold)" = 1 ]'
run hud_setup
ok "a switch turned off once is not touched again" '! grep -q "tbt_log\|turn-by-turn and lane log" "$T/out"'

markers EVERGREEN-CAR-LANES EVERGREEN-AA-LINK EVERGREEN-AA-LANES
run hud_setup
ok "a marker turns on a switch the owner had at 0" '[ "$(prop car_lanes)" = 1 ]'
ok "EVERGREEN-AA-LANES sets aa_lanes" '[ "$(prop aa_lanes)" = 1 ]'
ok "EVERGREEN-AA-LINK sets aa_link alone" '[ "$(prop aa_link)" = 1 ] && grep -q "EVERGREEN-AA-LINK on the install drive" "$T/out" && [ "$(prop ar_hud)" = 0 ]'

run hud_clear
ok "uninstall: every switch this package turned on is 0" '[ "$(prop ar_hud)" = 0 ] && [ "$(prop car_lanes)" = 0 ] && [ "$(prop aa_link)" = 0 ] && [ "$(prop aa_lanes)" = 0 ]'
ok "uninstall: the switch set another way is left as it is" '[ "$(prop night_hold)" = 1 ]'
ok "uninstall: no flag files left" '! ls "$T/data/nemesis"/wireless.carplay.aa.hud.* > /dev/null 2>&1'

# The owner sets a switch a marker had turned on (ctl.sh set, through eg_set): it's the owner's
# from then on, so an update without the marker leaves it, and so does hud_clear (on an uninstall, preun.sh's
# switch loop clears it).
markers EVERGREEN-AR-HUD
run hud_setup
run ". ./scripts/contract.sh; eg_set ar_hud 1"
ok "owner sets a switch a marker turned on: its flag file goes" '[ ! -f "$T/data/nemesis/wireless.carplay.aa.hud.ar_hud" ]'
markers
run hud_setup
ok "update without the marker: the owner's switch stays on" '[ "$(prop ar_hud)" = 1 ]'
run hud_clear
ok "uninstall's clear: the owner's switch isn't among this package's" '[ "$(prop ar_hud)" = 1 ]'
ok "preun: the package's switches are cleared on an uninstall only, not on an update" 'awk "/^if updating; then/ { u = 1 } u && /^else/ { e = 1 } /^ *hud_clear\$/ { n++; if (!e) bad = 1 } END { exit !(n == 1 && !bad) }" "$ROOT/packages/wireless-carplay-aa/scripts/preun.sh"'

printf '#!/bin/sh\nexit 0\n' > "$T/bin/setprop"
markers EVERGREEN-AA-RESUME
run hud_setup
ok "setprop that doesn't take: a warning, no flag file" 'grep -q "WARN: could not turn" "$T/out" && [ ! -f "$T/data/nemesis/wireless.carplay.aa.hud.aa_resume" ]'
[ $fail = 0 ]
