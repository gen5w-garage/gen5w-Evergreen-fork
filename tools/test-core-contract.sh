#!/bin/sh
# Off-car tests of the core's settings: bin/ctl.sh (get, set, req), svc/core.sh (status,
# requests, the car's units, the logs saved with a mark), a request's round trip between them,
# scripts/scrub.sh, and scripts/preun.sh (an update keeps the switches, an uninstall removes
# them). The scripts run with only toolbox stand-ins on their PATH (tools/toolbox-stubs.sh), plus getprop and setprop
# stand-ins that keep each property in a file and refuse what property_service refuses.
#
# usage: tools/test-core-contract.sh [shell]   (default sh; the scripts use mksh's base-16
# arithmetic, which dash lacks: CI runs bash and mksh)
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
# service call com.hkmc.micom.usm <code>: the int in $STUB_DIR/usm.<code> (8 hex digits), as the car's
# own service answers; an exception code without one.
cat << 'EOF' > "$T/tb/service"
#!/bin/sh
[ "$1" = call ] && [ "$2" = com.hkmc.micom.usm ] || exit 1
echo "$3" >> "$STUB_DIR/service.log"
if [ -f "$STUB_DIR/usm.$3" ]; then
    echo "Result: Parcel(00000000 $(cat "$STUB_DIR/usm.$3")   '........')"
else
    echo "Result: Parcel(fffffffc 00000000   '........')"
fi
EOF
chmod +x "$T/tb/getprop" "$T/tb/setprop" "$T/tb/service"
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
rw scripts/scrub.sh
rw bin/ctl.sh
rw svc/core.sh
# The service's sleep runs $T/on_sleep (what happens meanwhile), if there is one.
{ echo 'sleep() { [ -f "$STUB_DIR/on_sleep" ] && . "$STUB_DIR/on_sleep"; return 0; }'; cat "$A/svc/core.sh"; } > "$A/svc/core.sh.new"
mv "$A/svc/core.sh.new" "$A/svc/core.sh"
echo "abc1234 stamp" > "$A/BUILD"

LOGS=$T/data/nemesis/evergreen/logs
GPM=$T/data/data/com.google.android.projection.sink/files/evergreen
NAVI=$T/data/data/com.mnsoft.navi/files/evergreen
ctl() { "$SH" "$A/bin/ctl.sh" "$@" 2>> "$T/stderr"; }
# A line of `ctl get`, its output read whole first: grep -q stops reading at the first match,
# and a writer that is still writing then fails with EPIPE, said on stderr where SIGPIPE is
# ignored (as on GitHub's runners).
get_has() { _g=$(ctl get); echo "$_g" | grep -qx "$1"; }
core() { CORE_PASSES=${1:-1} CORE_POLL_S=0 "$SH" "$A/svc/core.sh" >> "$T/core.out" 2>> "$T/stderr"; }
prop() { cat "$T/props/$1" 2>/dev/null || true; }
setp() { echo "$2" > "$T/props/$1"; }
clear_props() { rm -f "$T"/props/* "$T"/refuse.*; }
bytes() { mkdir -p "${1%/*}"; head -c "$2" /dev/zero > "$1"; }
# Files of these sizes for the service's on_sleep hooks (they run in the scripts' toolbox shell).
for _b in 4096 8192; do head -c $_b /dev/zero > "$T/blob$_b"; done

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
carplay_ev=1
adas_log=0
core.build=
core.logs=
car.hud=
car.dist_unit=
adas.since="
_out=$(ctl get) || _rc=$?
ok "get: every switch off, the car's own density, side roads from the car's map, no status yet" '[ "$_out" = "$_all0" ]'
setp persist.eg.ar_hud 1
setp persist.eg.aa_dpi 200
setp eg.core.build "abc1234 stamp"
setp eg.core.logs "tbt=1 navi=0 marks=0"
_out=$(ctl get)
ok "get: the properties and the status" 'echo "$_out" | grep -qx "ar_hud=1" && echo "$_out" | grep -qx "aa_dpi=200" && echo "$_out" | grep -qx "core.build=abc1234 stamp" && echo "$_out" | grep -qx "core.logs=tbt=1 navi=0 marks=0"'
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
# ctl.sh set adas_log (the driver-assist map log: the one switch that ends at the next restart)
# =============================================================================
clear_props
_t0=$(date +%s)
_out=$(ctl set adas_log 1) && _rc=0 || _rc=$?
_since=$(prop debug.eg.adas_since)
ok "set adas_log 1: debug.eg.adas_log 1, its start in seconds since 1970" '[ "$_rc" = 0 ] && [ "$(prop debug.eg.adas_log)" = 1 ] && [ "$_since" -ge "$_t0" ] && [ "$_since" -le "$(date +%s)" ] && [ "$_out" = adas_log=1 ]'
ok "get: adas_log=1 and its start" 'get_has "adas_log=1" && get_has "adas.since=$_since"'
setp debug.eg.adas_since 1000000000
_out=$(ctl set adas_log 1) && _rc=0 || _rc=$?
ok "set adas_log 1 while on: its start kept" '[ "$_rc" = 0 ] && [ "$(prop debug.eg.adas_since)" = 1000000000 ] && [ "$_out" = adas_log=1 ]'
_out=$(ctl set adas_log 0) && _rc=0 || _rc=$?
ok "set adas_log 0: debug.eg.adas_log 0, its start cleared" '[ "$_rc" = 0 ] && [ "$(prop debug.eg.adas_log)" = 0 ] && [ -z "$(prop debug.eg.adas_since)" ] && [ "$_out" = adas_log=0 ]'
ok "get: adas_log=0, no start" 'get_has "adas_log=0" && get_has "adas.since="'
setp debug.eg.adas_log 0
setp debug.eg.adas_since 1000000000
ok "get: a start left while off isn't shown" 'get_has "adas.since="'
ok "set adas_log: not a persistent property" '[ -z "$(prop persist.eg.adas_log)" ]'
clear_props
: > "$T/refuse.debug.eg.adas_log"
_out=$(ctl set adas_log 1) && _rc=0 || _rc=$?
ok "set adas_log 1: a property the system refuses is an error (setprop_failed)" '[ "$_rc" = 1 ] && [ "$_out" = error=setprop_failed ]'
rm -f "$T/refuse.debug.eg.adas_log"
for _a in "set adas_log" "set adas_log 1 x" "set adas_log on" "set adas_log 2" "adas on"; do
    _out=$(ctl $_a) && _rc=0 || _rc=$?
    case "$_a" in
        "set adas_log"|"set adas_log 1 x"|"adas on") _want=error=usage ;;
        *) _want=error=bad_value ;;
    esac
    ok "'ctl.sh $_a': $_want" '[ "$_rc" = 1 ] && [ "$_out" = "$_want" ] && [ -z "$(prop debug.eg.adas_log)" ]'
done
clear_props

# =============================================================================
# ctl.sh req
# =============================================================================
# Seconds since boot now, as the scripts read it
up() { _up=$(cat /proc/uptime); echo "${_up%%.*}"; }
# 0 when request $1 is <verb>[:<arg>]:<uptime>:<seq> $2, stamped within the last 2 s
stamped() {
    _st_up=${1%:*}
    _st_up=${_st_up##*:}
    [ "${1%:*:*}:$_st_up:${1##*:}" = "$1" ] && [ "${1%:*:*}:${1##*:}" = "$2" ] &&
        [ "$_st_up" -le "$(up)" ] && [ "$_st_up" -ge $(($(up) - 2)) ]
}
clear_props
_out=$(ctl req clear_logs) && _rc=0 || _rc=$?
ok "req clear_logs: seq=1 in eg.req.core, stamped with the time since boot" '[ "$_rc" = 0 ] && [ "$_out" = seq=1 ] && stamped "$(prop eg.req.core)" clear_logs:1'
_out=$(ctl req mark ar_right) && _rc=0 || _rc=$?
ok "req mark ar_right: the next seq" '[ "$_rc" = 0 ] && [ "$_out" = seq=2 ] && stamped "$(prop eg.req.core)" mark:ar_right:2'
setp eg.res.core mark:7:ok
ok "req: the seq follows an answer with a higher one" '[ "$(ctl req mark other)" = seq=8 ] && stamped "$(prop eg.req.core)" mark:other:8'
ok "req: the lock is given back" '[ ! -e "$T/data/nemesis/evergreen/req.core.lock" ]'
for _c in ar_right ar_early_late ar_wrong_way fork_right fork_wrong roundabout_wrong lanes_wrong spinner other; do
    ctl req mark "$_c" > /dev/null || echo "$_c" >> "$T/bad_marks"
done
ok "req mark: every category" '[ ! -e "$T/bad_marks" ]'
setp eg.req.core mark:other:x
setp eg.res.core garbage
ok "req: unreadable numbers count from 1" '[ "$(ctl req clear_logs)" = seq=1 ]'
for _a in "mark nosuch" "mark 'ar_right;x'" "mark 'ar_right other'" "mark ''"; do
    eval "_out=\$(ctl req $_a)" && _rc=0 || _rc=$?
    ok "req $_a: refused (bad_arg)" '[ "$_rc" = 1 ] && [ "$_out" = error=bad_arg ]'
done
for _a in "mark" "clear_logs x" "mark other x"; do
    _out=$(ctl req $_a) && _rc=0 || _rc=$?
    ok "req $_a: usage error" '[ "$_rc" = 1 ] && [ "$_out" = error=usage ]'
done
_out=$(ctl req learn) && _rc=0 || _rc=$?
ok "req learn: refused (unknown_verb)" '[ "$_rc" = 1 ] && [ "$_out" = error=unknown_verb ]'
: > "$T/refuse.eg.req.core"
_out=$(ctl req clear_logs) && _rc=0 || _rc=$?
ok "req: a refused property is an error (setprop_failed)" '[ "$_rc" = 1 ] && [ "$_out" = error=setprop_failed ] && [ ! -e "$T/data/nemesis/evergreen/req.core.lock" ]'
rm -f "$T/refuse.eg.req.core"

# Two callers at once never share a seq (the lock); one left by a caller that died is taken over.
clear_props
for _p in a b; do
    ( for _i in 1 2 3 4 5; do ctl req mark other >> "$T/seqs.$_p"; done ) &
done
wait
ok "req: two callers at once, ten requests, ten different seqs" '[ "$(cat "$T/seqs.a" "$T/seqs.b" | sort -u | wc -l)" = 10 ] && [ "$(cat "$T/seqs.a" "$T/seqs.b" | sort -t= -k2 -n | tail -1)" = seq=10 ]'
rm -f "$T/seqs.a" "$T/seqs.b"
mkdir -p "$T/data/nemesis/evergreen/req.core.lock"
echo $(($(up) - 6)) > "$T/data/nemesis/evergreen/req.core.lock/up"
_out=$(ctl req clear_logs) && _rc=0 || _rc=$?
ok "req: a lock taken more than 5 s ago is taken over" '[ "$_rc" = 0 ] && [ "$_out" = seq=11 ] && [ ! -e "$T/data/nemesis/evergreen/req.core.lock" ]'
mkdir -p "$T/data/nemesis/evergreen/req.core.lock"
echo "rm -r \"\$STUB_DIR/data/nemesis/evergreen/req.core.lock\"" > "$T/release_lock"
( sleep 2; . "$T/release_lock" ) &
_out=$(ctl req clear_logs) && _rc=0 || _rc=$?
wait
ok "req: a lock held now is waited for" '[ "$_rc" = 0 ] && [ "$_out" = seq=12 ] && grep -q "^eg.req.core=clear_logs:[0-9]*:12$" "$T/setprop.log"'

# =============================================================================
# svc/core.sh: status
# =============================================================================
clear_props
core 1
ok "service: publishes the BUILD stamp" '[ "$(prop eg.core.build)" = "abc1234 stamp" ]'
ok "service: publishes the driver-assist map log off (debug.eg.adas_log=0)" '[ "$(prop debug.eg.adas_log)" = 0 ]'
setp debug.eg.adas_log 1
core 1
ok "service: ...but doesn't turn it off when on" '[ "$(prop debug.eg.adas_log)" = 1 ]'
setp debug.eg.adas_log 0
ok "service: publishes the log sizes (none yet)" '[ "$(prop eg.core.logs)" = "tbt=0 navi=0 marks=0" ]'
ok "service: the logs folder is root only (0700)" '[ "$(stat -c %a "$LOGS")" = 700 ] && [ "$(stat -c %a "$T/data/nemesis/evergreen")" = 700 ]'
bytes "$GPM/evergreen_tbt_aa.log" 2048
bytes "$GPM/evergreen_tbt_aa.log.1" 1
bytes "$NAVI/evergreen_tbt_navi.log" 1024
bytes "$LOGS/evergreen_marks.log" 100
core 1
ok "service: each log's kB, rounded up, rotated copies included" '[ "$(prop eg.core.logs)" = "tbt=3 navi=1 marks=1" ]'
rm -f "$A/BUILD"
core 1
ok "service: no BUILD stamp -> unknown" '[ "$(prop eg.core.build)" = unknown ]'
echo "abc1234 stamp" > "$A/BUILD"

# Every 30 s (CORE_LOGS_S=0 here: every pass), when the sizes changed.
nlogs() { grep -c "^eg.core.logs=" "$T/setprop.log" || true; }
echo "cat \"\$STUB_DIR/blob4096\" > \"$NAVI/evergreen_tbt_navi.log\"; rm -f \"\$STUB_DIR/on_sleep\"" > "$T/on_sleep"
_n=$(nlogs)
CORE_LOGS_S=0 core 3
ok "service: the sizes are published again when they change, once" '[ "$(prop eg.core.logs)" = "tbt=3 navi=4 marks=1" ] && [ "$(nlogs)" = $((_n + 2)) ]'
_n=$(nlogs)
CORE_LOGS_S=0 core 3
ok "service: sizes that didn't change aren't set again (only at start)" '[ "$(nlogs)" = $((_n + 1)) ]'
truncate -s 1100000000 "$NAVI/evergreen_tbt_navi.log.9"
core 1
ok "service: a size over 999999 kB is given as 999999, so the value fits" '[ "$(prop eg.core.logs)" = "tbt=3 navi=999999 marks=1" ]'
rm -f "$NAVI/evergreen_tbt_navi.log.9"

# =============================================================================
# Requests: the round trip
# =============================================================================
rm -f "$LOGS/evergreen_marks.log"
clear_props
_seq=$(ctl req mark ar_right)
_seq=${_seq#seq=}
core 1
ok "round trip: mark answered with its seq" '[ "$(prop eg.res.core)" = "mark:$_seq:ok" ]'
ok "round trip: the marks log's size published right after" '[ "$(prop eg.core.logs)" = "tbt=3 navi=4 marks=1" ]'
ok "round trip: the mark is written with the date, the time since boot and the category" 'grep -qE "^[0-9]{4}-[0-9]{2}-[0-9]{2} [0-9]{2}:[0-9]{2}:[0-9]{2}	[0-9]+	ar_right\$" "$LOGS/evergreen_marks.log" && [ "$(wc -l < "$LOGS/evergreen_marks.log")" = 1 ]'
core 2
ok "round trip: a request already answered isn't done again (service restarted)" '[ "$(wc -l < "$LOGS/evergreen_marks.log")" = 1 ]'
_seq1=$_seq
_seq=$(ctl req mark spinner)
_seq=${_seq#seq=}
core 1
ok "round trip: the next mark, the next seq (across the service's restarts)" '[ "$_seq" = $((_seq1 + 1)) ] && [ "$(prop eg.res.core)" = "mark:$_seq:ok" ] && [ "$(wc -l < "$LOGS/evergreen_marks.log")" = 2 ] && grep -q "	spinner\$" "$LOGS/evergreen_marks.log"'
setp eg.req.core "mark:nosuch:$(up):20"
core 1
ok "request: a mark with an unknown category fails, nothing written" '[ "$(prop eg.res.core)" = mark:20:failed ] && [ "$(wc -l < "$LOGS/evergreen_marks.log")" = 2 ]'
setp eg.req.core "foo:$(up):21"
core 1
ok "request: an unknown verb fails" '[ "$(prop eg.res.core)" = foo:21:failed ]'
setp eg.req.core "clear_logs:x:$(up):22"
core 1
ok "request: clear_logs with an argument fails" '[ "$(prop eg.res.core)" = clear_logs:22:failed ]'
setp eg.req.core clear_logs
setp eg.res.core foo:21:failed
core 1
ok "request: one without a seq is left" '[ "$(prop eg.res.core)" = foo:21:failed ]'
setp eg.req.core mark:other:23
core 1
ok "request: one without the time it was made fails" '[ "$(prop eg.res.core)" = mark:23:failed ] && [ "$(wc -l < "$LOGS/evergreen_marks.log")" = 2 ]'
setp eg.req.core "mark:other:$(($(up) - 40)):24"
core 1
ok "request: one made more than 30 s ago is expired, not done" '[ "$(prop eg.res.core)" = mark:24:expired ] && [ "$(wc -l < "$LOGS/evergreen_marks.log")" = 2 ]'
setp eg.req.core "clear_logs:$(($(up) - 31)):25"
core 1
ok "request: clear_logs made 31 s ago is expired, nothing removed" '[ "$(prop eg.res.core)" = clear_logs:25:expired ] && [ -f "$GPM/evergreen_tbt_aa.log" ]'
setp eg.req.core "mark:other:$(($(up) + 5)):26"
core 1
ok "request: one made later than now (not this boot's) is expired" '[ "$(prop eg.res.core)" = mark:26:expired ] && [ "$(wc -l < "$LOGS/evergreen_marks.log")" = 2 ]'
setp eg.req.core "mark:other:$(($(up) - 28)):27"
core 1
ok "request: one made 28 s ago is still done" '[ "$(prop eg.res.core)" = mark:27:ok ] && [ "$(wc -l < "$LOGS/evergreen_marks.log")" = 3 ]'

bytes "$GPM/evergreen_tbt_aa.log" 100
bytes "$GPM/evergreen_tbt_aa.log.2" 100
bytes "$NAVI/evergreen_tbt_navi.log.1" 100
bytes "$NAVI/evergreen_adas_navi.log" 100
bytes "$NAVI/evergreen_adas_navi.log.1" 100
bytes "$LOGS/captures/7-mark/logcat.txt" 100
bytes "$LOGS/captures/8-mark/summary.txt" 100
echo 8 > "$LOGS/captures/seq"
_seq=$(ctl req clear_logs)
_seq=${_seq#seq=}
core 1
ok "round trip: clear_logs answered ok" '[ "$(prop eg.res.core)" = "clear_logs:$_seq:ok" ]'
ok "clear_logs: every turn-by-turn and navigation log gone, rotated copies too" '[ -z "$(ls "$GPM")" ] && [ -z "$(ls "$NAVI")" ]'
ok "clear_logs: the driver-assist map log and the captures gone, the captures' count kept" '[ -z "$(ls "$NAVI")" ] && [ -z "$(ls -d "$LOGS"/captures/*-* 2>/dev/null)" ] && [ "$(cat "$LOGS/captures/seq")" = 8 ]'
ok "clear_logs: the marks kept" '[ "$(wc -l < "$LOGS/evergreen_marks.log")" = 3 ]'
ok "clear_logs: the sizes published again" '[ "$(prop eg.core.logs)" = "tbt=0 navi=0 marks=1" ]'

# =============================================================================
# scripts/preun.sh: an update keeps the switches and the status; a real uninstall removes them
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
    setp eg.core.build "abc1234 stamp"
    setp eg.core.logs "tbt=1 navi=0 marks=0"
    setp eg.req.core "mark:other:100:3"
    setp eg.res.core mark:3:ok
    setp eg.car.hud 2:3:1
    setp eg.car.dist_unit mi
    setp eg.other.status 1
    setp debug.eg.adas_log 1
    setp debug.eg.adas_since 1000000000
}
preun() { (cd "$P" && "$SH" scripts/preun.sh) > "$T/preun.out" 2>> "$T/stderr"; }
all_kept() {
    for _n in ar_hud aa_dpi detailed_logs aa_ev carplay_ev; do
        [ -f "$T/data/property/persist.eg.$_n" ] && [ "$(prop "persist.eg.$_n")" = 1 ] || return 1
    done
    [ -f "$T/data/property/persist.eg.side_roads" ] && [ "$(prop persist.eg.side_roads)" = both ] &&
    [ "$(prop eg.core.build)" = "abc1234 stamp" ] && [ -n "$(prop eg.core.logs)" ] &&
        [ -n "$(prop eg.req.core)" ] && [ -n "$(prop eg.res.core)" ] && [ "$(prop eg.car.dist_unit)" = mi ]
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
ok "preun, update (the new version staged): the switches and the status stay" 'all_kept && others_kept && grep -q "update: the switches" "$T/preun.out"'
preun_setup
mkdir -p "$T/stage/wireless.carplay.aa/Evergreen"
: > "$T/stage/wireless.carplay.aa/Evergreen/NEMESIS.data"
preun
ok "preun, update with the package in a folder of its zip (NEMESIS takes that too): all stay" 'all_kept && others_kept'
preun_setup
mkdir -p "$T/stage/wireless.carplay.aa" "$T/stage/other.package"
: > "$T/stage/other.package/NEMESIS.data"
preun
ok "preun, uninstall (another package staged, ours empty): the core's switches go, their files too" '! ls "$T/data/property" | grep -q -e ar_hud -e aa_dpi -e detailed_logs -e aa_ev -e carplay_ev -e side_roads && [ -z "$(prop persist.eg.side_roads)" ] && [ -z "$(prop persist.eg.ar_hud)" ] && [ -z "$(prop persist.eg.aa_dpi)" ] && [ -z "$(prop persist.eg.detailed_logs)" ] && [ -z "$(prop persist.eg.aa_ev)" ] && [ -z "$(prop persist.eg.carplay_ev)" ]'
ok "preun, uninstall: the status and requests cleared" '[ -z "$(prop eg.core.build)" ] && [ -z "$(prop eg.core.logs)" ] && [ -z "$(prop eg.req.core)" ] && [ -z "$(prop eg.res.core)" ] && [ -z "$(prop eg.car.hud)" ] && [ -z "$(prop eg.car.dist_unit)" ]'
ok "preun, uninstall: the driver-assist map log's switch and start cleared" '[ -z "$(prop debug.eg.adas_log)" ] && [ -z "$(prop debug.eg.adas_since)" ]'
ok "preun, uninstall: properties that aren't the core's stay" 'others_kept'
ok "preun: the parts are undone in an update and an uninstall alike" '[ "$(grep -c "^undone 1_projection$" "$T/preun.calls")" = 3 ]'
ok "preun: the hotspot firewall rules are taken out in an update and an uninstall alike" '[ "$(grep -c "^firewall remove$" "$T/preun.calls")" = 3 ]'

# =============================================================================
# svc/core.sh: the car's HUD and distance unit, from read-only getters
# =============================================================================
car_case() { clear_props; rm -f "$T"/usm.* "$T/service.log"; }
car_case
setp ro.build.product NEEV23.USA.0000.V016.010.260903
printf 00000002 > "$T/usm.308"; printf 00000003 > "$T/usm.310"; printf 00000001 > "$T/usm.314"; printf 00000001 > "$T/usm.490"
core 1
ok "car: the HUD's type, mode and turn-by-turn" '[ "$(prop eg.car.hud)" = 2:3:1 ]'
ok "car: distance in miles" '[ "$(prop eg.car.dist_unit)" = mi ]'
ok "car: get shows them" 'get_has "car.hud=2:3:1" && get_has "car.dist_unit=mi"'
ok "car: only the four getters were called" '[ "$(sort -u "$T/service.log" | tr "\n" " ")" = "308 310 314 490 " ]'
printf 00000002 > "$T/usm.310"; printf 00000000 > "$T/usm.314"; printf 00000000 > "$T/usm.490"
core 1
ok "car: normal mode, turn-by-turn off on the HUD, km" '[ "$(prop eg.car.hud)" = 2:2:0 ] && [ "$(prop eg.car.dist_unit)" = km ]'
rm -f "$T/usm.314"; printf 00000007 > "$T/usm.490"
core 1
ok "car: an unreadable getter leaves its field empty" '[ "$(prop eg.car.hud)" = 2:2: ]'
ok "car: an unknown unit is empty" '[ -z "$(prop eg.car.dist_unit)" ]'
car_case
setp ro.build.product NEEV23.USA.0000.V015.012.260507
printf 00000002 > "$T/usm.308"
core 1
ok "car: a firmware without confirmed numbers: nothing read or published" '[ -z "$(prop eg.car.hud)" ] && [ ! -s "$T/service.log" ]'
car_case

# =============================================================================
# svc/core.sh: a mark saves the system log and kernel log, scrubbed
# =============================================================================
# The car's logcat and dmesg: lines with a MAC, an IP, a network name and a location.
cat > "$T/tb/logcat" << 'EOS'
#!/bin/sh
[ "$*" = "-d -v threadtime -b main -b system -b events" ] || { echo "logcat: $*" >> "$STUB_DIR/logcat.bad"; exit 1; }
echo "01-01 12:00:00.100  1219  1219 I GalReceiver: session ended peer=3a:4b:5c:6d:7e:8f"
echo "01-01 12:00:00.200   610   611 D dnsmasq: DHCPACK(wlan0) 192.168.0.23"
echo "01-01 12:00:00.300   600   601 I wpa: ssid=MyHomeNet freq=2437"
echo "01-01 12:00:00.400   700   701 I GpsLocationProvider: fix 12.3 45.6"
EOS
cat > "$T/tb/dmesg" << 'EOS'
#!/bin/sh
[ $# -eq 0 ] || { echo "dmesg: $*" >> "$STUB_DIR/logcat.bad"; exit 1; }
echo "<6>[ 41.000] wlan0: deauth from 12:34:56:78:9a:bc reason 3"
EOS
chmod +x "$T/tb/logcat" "$T/tb/dmesg"
CAPS=$LOGS/captures
export TOOLBOX_REFUSED="$T/refused"
: > "$T/refused"
captured() { # <n>: waits up to 5 s for the background capture's files
    _w=0
    while [ $_w -lt 50 ]; do
        [ -s "$CAPS/$1-mark/logcat.txt" ] && [ -s "$CAPS/$1-mark/dmesg.txt" ] && return 0
        sleep 0.1; _w=$((_w + 1))
    done
    return 1
}
ncaps() { ls -d "$CAPS"/*-* 2>/dev/null | wc -l | tr -d ' '; }
rm -rf "$CAPS"
clear_props

_seq=$(ctl req mark other)
core 2
ok "capture: a mark saves the logs" 'captured 1 && grep -qx "reason=mark" "$CAPS/1-mark/summary.txt" && grep -q "mark other" "$CAPS/1-mark/summary.txt"'
ok "capture: the mark is answered as before" '[ "$(prop eg.res.core)" = "mark:${_seq#seq=}:ok" ]'
_w=0; while [ $_w -lt 50 ] && ! grep -q "saved 1-mark: " "$T/core.out"; do sleep 0.1; _w=$((_w + 1)); done
ok "capture: its saved line is in the service's log" 'grep -q "saved 1-mark: " "$T/core.out"'
ok "capture: addresses masked, network names hidden, location lines left out" \
    'grep -q "peer=\*\*:\*\*:\*\*:\*\*:\*\*:8f" "$CAPS/1-mark/logcat.txt" && grep -q "\*\.\*\.\*\.23" "$CAPS/1-mark/logcat.txt" && grep -q "ssid=<ssid>" "$CAPS/1-mark/logcat.txt" && ! grep -q -e MyHomeNet -e 3a:4b -e 192.168 -e GpsLocation "$CAPS/1-mark/logcat.txt" && grep -q "\*\*:\*\*:\*\*:\*\*:\*\*:bc" "$CAPS/1-mark/dmesg.txt"'
ok "capture: root only" '[ "$(ls -ld "$CAPS" | cut -c1-10)" = drwx------ ] && [ "$(ls -ld "$CAPS/1-mark" | cut -c1-10)" = drwx------ ] && [ "$(ls -l "$CAPS/1-mark/logcat.txt" | cut -c1-10)" = -rw------- ]'
ok "capture: the service's own files keep their mode (the umask stays in the capture)" '[ "$(ls -l "$LOGS/evergreen_marks.log" | cut -c5-7)" != "---" ]'
setp eg.req.core "mark:nosuch:$(up):99"
core 1
sleep 0.3
ok "capture: a mark that fails saves nothing" '[ "$(prop eg.res.core)" = mark:99:failed ] && [ "$(ncaps)" = 1 ]'

# The last CAPTURE_KEEP (8) are kept.
for _i in 2 3 4 5 6 7 8 9 10; do
    ctl req mark other > /dev/null
    core 2
    captured $_i || true
done
ok "capture: only the last 8 are kept" '[ "$(ncaps)" = 8 ] && [ ! -e "$CAPS/1-mark" ] && [ ! -e "$CAPS/2-mark" ] && [ -d "$CAPS/10-mark" ]'
# One left behind further back (a gap in the numbers) goes with the next; a folder without a number stays.
mkdir "$CAPS/1-left" "$CAPS/x-odd"
ctl req mark other > /dev/null
core 2
captured 11 || true
_w=0; while [ $_w -lt 50 ] && ! grep -q "saved 11-mark: " "$T/core.out"; do sleep 0.1; _w=$((_w + 1)); done
ok "capture: any further back than the last 8 goes, a gap in the numbers too" '[ ! -e "$CAPS/1-left" ] && [ ! -e "$CAPS/3-mark" ] && [ -d "$CAPS/4-mark" ] && [ -d "$CAPS/11-mark" ]'
ok "capture: a folder without a number is left alone" '[ -d "$CAPS/x-odd" ]'
rmdir "$CAPS/x-odd"
ok "capture: logcat and dmesg called as the car's take them" '[ ! -e "$T/logcat.bad" ]'
ok "capture: no option or command a toolbox lacks" '[ ! -s "$T/refused" ]'
[ -s "$T/refused" ] && sed 's/^/    /' "$T/refused"
unset TOOLBOX_REFUSED
rm -f "$T/on_sleep"

# The scrub, one line at a time.
scrub_is() { # <rule> <input> <expected output; empty when the line is dropped>
    _got=$(printf '%s\n' "$2" | PATH="$T/tb" "$SH" "$A/scripts/scrub.sh" scrub 2>> "$T/stderr")
    _want=$3
    ok "scrub, $1" '[ "$_got" = "$_want" ]'
}
scrub_is "MAC keeps its last octet" "Bt: connect aa:bb:cc:dd:ee:0f done" "Bt: connect **:**:**:**:**:0f done"
scrub_is "every MAC on a line, either case" "pair AA:BB:CC:DD:EE:FF,01:23:45:67:89:ab" "pair **:**:**:**:**:FF,**:**:**:**:**:ab"
scrub_is "IPv4 keeps its last octet" "addr 192.168.0.23 gw 10.0.0.1" "addr *.*.*.23 gw *.*.*.1"
scrub_is "IPv4 with a port" "dst=172.16.5.4:5288 src 8.8.4.4" "dst=*.*.*.4:5288 src *.*.*.4"
scrub_is "times and versions stay" "01-01 10:00:00.123   812 I x: v4.4.2 at 12:00:00.250" "01-01 10:00:00.123   812 I x: v4.4.2 at 12:00:00.250"
scrub_is "text after ssid=" "wpa: ssid=MyHomeNet freq=2437" "wpa: ssid=<ssid>"
scrub_is "text after SSID:" "WifiInfo: SSID: Home Net, BSSID: 12:34:56:78:9a:bc, RSSI: -50" "WifiInfo: SSID: <ssid>"
scrub_is "quotes on an SSID line" "wpa: associate with 12:34:56:78:9a:bc (SSID='Cafe Net' freq=2437 MHz)" "wpa: associate with **:**:**:**:**:bc (SSID='<ssid>' freq=2437 MHz)"
scrub_is "a BSSID is an address, not a name" "wpa: bssid=12:34:56:78:9a:bc freq=2412" "wpa: bssid=**:**:**:**:**:bc freq=2412"
for _w in "wpa_passphrase=hunter2" "psk=0123abcd" "password hunter2" "preSharedKey=hunter2"; do
    scrub_is "drops a key line ($_w)" "x: $_w" ""
done
for _w in "LocationManagerService: update" "x: GPS fix" "x: latitude 12.345" "x: fix lon=-67.890"; do
    scrub_is "drops a location line ($_w)" "$_w" ""
done
scrub_is "other lines stay as they are, backslashes too" 'x: path C:\new\temp \c end' 'x: path C:\new\temp \c end'

ok "toolbox only: no option or command a toolbox lacks was used" '[ ! -s "$T/stderr" ]'
[ -s "$T/stderr" ] && sed 's/^/    /' "$T/stderr"

[ $fail = 0 ] && echo "All core settings checks passed." || echo "Some core settings checks failed."
exit $fail
