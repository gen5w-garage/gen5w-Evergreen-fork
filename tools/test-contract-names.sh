#!/bin/sh
# Every property name of the Evergreen settings (switches persist.eg.*, status eg.*, requests
# eg.req.* and their answers eg.res.*, and the switches a restart clears, debug.eg.*) fits
# Android 4.4's limit, 31 characters (PROP_NAME_MAX less one), and the longest value each can take
# fits 91 (PROP_VALUE_MAX less one). Every name the package's scripts and the app sources use
# must be one listed here.
#
# usage: tools/test-contract-names.sh
set -e
ROOT=$(cd "$(dirname "$0")/.." && pwd)
fail=0
ok() {
    if eval "$2"; then
        echo "ok    $1"
    else
        echo "FAIL  $1"
        fail=1
    fi
}

NAMES="
persist.eg.ar_hud persist.eg.aa_lanes persist.eg.car_lanes persist.eg.side_roads persist.eg.night_hold
persist.eg.aa_dpi persist.eg.aa_resume persist.eg.aa_link persist.eg.aa_hevc persist.eg.tbt_log
persist.eg.detailed_logs persist.eg.aa_ev persist.eg.carplay_ev persist.eg.gal_version
persist.eg.ar_smooth persist.eg.ar_forks persist.eg.lanes_all persist.eg.lane_log persist.eg.adas_cluster
persist.eg.tbt_win_st persist.eg.tbt_win_fw
eg.core.build eg.core.logs eg.req.core eg.res.core eg.car.hud eg.car.dist_unit
debug.eg.tbt_probe debug.eg.tbt_probe_seen debug.eg.adas_log debug.eg.adas_since
debug.eg.lane_probe debug.eg.lane_probe_seen debug.eg.name_probe debug.eg.name_probe_seen
debug.eg.chg_next debug.eg.nav_image debug.eg.gal_version
"

_n=0
_long=""
for _p in $NAMES; do
    _n=$((_n + 1))
    [ ${#_p} -le 31 ] || _long="$_long $_p(${#_p})"
done
ok "all $_n names are 31 characters or fewer" '[ -z "$_long" ]'
[ -z "$_long" ] || echo "      too long:$_long"

# The longest value of each formatted one: 8-digit request numbers, 9-digit times since boot (the
# services take no more), sizes in kB of 6 digits at most (the core service's kb() caps them).
for _v in \
    "eg.core.logs tbt=999999 navi=999999 marks=999999" \
    "eg.req.core mark:roundabout_wrong:999999999:99999999" \
    "eg.res.core clear_logs:99999999:expired" \
    "eg.core.build v99.99.99-9999-g0123456789ab-dirty YYYY-MM-DD" \
    "eg.car.hud -2147483648:-2147483648:-2147483648" \
    "debug.eg.adas_since 9999999999" \
    "debug.eg.tbt_probe 255:359:65535:4" \
    "debug.eg.lane_probe f1080000000000000000000000000000000000000000000000000000000000000000000000000000000000" \
    "debug.eg.name_probe_seen rhd:words:120" \
    "debug.eg.gal_version 99.99" \
    "persist.eg.gal_version 99.99" \
    "debug.eg.chg_next m=99999900;s=5999940;kw=9999;c=599940;p=100;n=99;x=1;u=4294967" ; do
    _k=${_v%% *}
    _val=${_v#* }
    ok "$_k: its longest value (${#_val}) is 91 characters or fewer" '[ ${#_val} -le 91 ]'
done

# Names used in the sources: whole names only (a prefix with a variable, * or <key> after it is
# a pattern, checked where the name is built).
_used=$(cd "$ROOT" && for d in packages/wireless-carplay-aa src/hud ev/gpm-ev; do
        [ -d "$d" ] || continue
        grep -rhoE '(persist\.eg|debug\.eg|eg\.(core|req|res|car))\.[a-z0-9_.]*[a-z0-9_](\.[$*<])?' \
            --include='*.sh' --include='*.java' --include='*.data' --include='*.properties' "$d" || true
    done | grep -v '[$*<]$' | sort -u)
_unknown=""
for _u in $_used; do
    case " $(echo $NAMES) " in
        *" $_u "*) ;;
        *) _unknown="$_unknown $_u" ;;
    esac
done
ok "every name the sources use is listed ($(echo "$_used" | wc -w) found)" '[ -n "$_used" ] && [ -z "$_unknown" ]'
[ -z "$_unknown" ] || echo "      not listed:$_unknown"

[ $fail = 0 ] && echo "All property names fit." || echo "Some property names don't fit."
exit $fail
