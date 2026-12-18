#!/system/bin/sh
# Evergreen core: the settings UI's way to this package's switches, status and requests.
#
#   ctl.sh get                  key=value lines: each switch as its readers see it (ar_hud=1;
#                               aa_dpi=240 for the car's own), then adas_log=0|1, then the status
#                               (core.build=..., core.logs=..., car.hud=<type>:<mode>:<tbt>,
#                               car.dist_unit=mi|km, adas.since=<seconds since 1970, or empty>)
#   ctl.sh set <name> <value>   switch persist.eg.<name>: 0 or 1; aa_dpi 100-320, or default or empty
#                               for the car's own (stored as 240, which GPM doesn't override);
#                               side_roads off, lanes, map or both. aa_hevc is read as GPM starts:
#                               it takes effect after a restart; aa_ev and carplay_ev at the next
#                               install or update of this package.
#                               adas_log 0 or 1: the driver-assist map log, the one switch that
#                               ends at the next restart (debug.eg.adas_log: the head unit's restart
#                               at car-off ends it), with its start time (debug.eg.adas_since, kept
#                               while it stays on; cleared when off).
#   ctl.sh req <verb> [<arg>]   a request to the core service in eg.req.core: clear_logs, or mark
#                               <category>, stamped with the time since boot. Prints seq=<n>; the
#                               answer comes in eg.res.core as <verb>:<n>:ok or <verb>:<n>:failed,
#                               or <verb>:<n>:expired when the service saw it more than 30 s late.
#
# A bad name, value or request prints error=<reason> and exits 1. Run as root, each argument
# quoted: nemesis root -c "sh '/data/nemesis/apps/wireless.carplay.aa/bin/ctl.sh' set 'ar_hud' '1'"
# mksh and toolbox only.

export PATH=/data/nemesis/bin:/sbin:/vendor/bin:/system/sbin:/system/bin:/system/xbin
. /data/nemesis/apps/wireless.carplay.aa/scripts/contract.sh

fail() {
    echo "error=$1"
    exit 1
}

# The driver-assist map log's start as get shows it: adas.since=<seconds, or empty while it is off>.
adas_since() {
    if [ "$(getprop "$EG_ADAS_LOG" 2>/dev/null)" = 1 ]; then
        echo "adas.since=$(getprop "$EG_ADAS_SINCE" 2>/dev/null)"
    else
        echo "adas.since="
    fi
}

# set adas_log $1: the driver-assist map log on (1) or off (0), with its start.
adas_set() {
    case "$1" in
        1)
            _since=$(getprop "$EG_ADAS_SINCE" 2>/dev/null)
            if [ "$(getprop "$EG_ADAS_LOG" 2>/dev/null)" != 1 ] || [ -z "$_since" ]; then
                _since=$(date +%s 2>/dev/null)
                case "$_since" in
                    ""|*[!0-9]*) _since= ;;
                esac
                setprop "$EG_ADAS_SINCE" "$_since" 2>/dev/null
            fi
            ;;
        0)
            setprop "$EG_ADAS_SINCE" "" 2>/dev/null
            ;;
        *)
            fail bad_value
            ;;
    esac
    setprop "$EG_ADAS_LOG" "$1" 2>/dev/null
    [ "$(getprop "$EG_ADAS_LOG" 2>/dev/null)" = "$1" ] || fail setprop_failed
    echo "adas_log=$1"
}

case "$1" in
    get)
        [ $# -eq 1 ] || fail usage
        for _n in $EG_SWITCHES; do
            eg_switch "$_n"
            echo "$_n=$EG_VALUE"
        done
        _a=$(getprop "$EG_ADAS_LOG" 2>/dev/null)
        [ "$_a" = 1 ] || _a=0
        echo "adas_log=$_a"
        echo "core.build=$(getprop eg.core.build 2>/dev/null)"
        echo "core.logs=$(getprop eg.core.logs 2>/dev/null)"
        echo "car.hud=$(getprop eg.car.hud 2>/dev/null)"
        echo "car.dist_unit=$(getprop eg.car.dist_unit 2>/dev/null)"
        adas_since
        ;;
    set)
        [ $# -eq 3 ] || fail usage
        if [ "$2" = adas_log ]; then
            adas_set "$3"
            exit 0
        fi
        eg_word_in "$2" "$EG_SWITCHES" || fail unknown_name
        _v=$3
        if [ "$2" = aa_dpi ]; then
            case "$_v" in
                ""|default) _v=$EG_DPI_DEFAULT ;;
            esac
        fi
        eg_valid "$2" "$_v" || fail bad_value
        eg_set "$2" "$_v" || fail setprop_failed
        echo "$2=$_v"
        ;;
    req)
        case "$2" in
            clear_logs)
                [ $# -eq 2 ] || fail usage
                _body=clear_logs
                ;;
            mark)
                [ $# -eq 3 ] || fail usage
                eg_word_in "$3" "$EG_MARKS" || fail bad_arg
                _body="mark:$3"
                ;;
            *)
                fail unknown_verb
                ;;
        esac
        eg_lock core
        eg_next_seq core
        eg_uptime
        _req="$_body:$EG_UPTIME:$EG_SEQ"
        setprop eg.req.core "$_req" 2>/dev/null
        _got=$(getprop eg.req.core 2>/dev/null)
        eg_unlock
        [ "$_got" = "$_req" ] || fail setprop_failed
        echo "seq=$EG_SEQ"
        ;;
    *)
        fail usage
        ;;
esac
exit 0
