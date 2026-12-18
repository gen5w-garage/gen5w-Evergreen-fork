#!/system/bin/sh
# The core's settings, sourced by bin/ctl.sh, svc/core.sh and scripts/preun.sh.
#
# Each switch is the persistent property persist.eg.<name>, which every app can read and only
# root (or uid 1000) can set. Status is eg.core.<name>; requests are eg.req.core
# (<verb>[:<arg>]:<uptime>:<seq>, uptime: when it was made, in seconds since boot), answered in
# eg.res.core (<verb>:<seq>:ok|failed|expired) by svc/core.sh.
#
# mksh and toolbox only.
# shellcheck disable=SC2034 # the scripts that source this file read its variables

# aa_ev (Android Auto's EV features) and carplay_ev (CarPlay EV routing), each on while unset, are
# read by the install and update hooks only (scripts/build.sh): a change takes effect at the next
# install or update of this package.
EG_SWITCHES="ar_hud aa_lanes car_lanes side_roads night_hold aa_dpi aa_resume aa_link aa_hevc tbt_log detailed_logs aa_ev carplay_ev"
# Root only: the request lock is made here
EG_DATA_DIR=/data/nemesis/evergreen
# What a mark request (mark:<category>:<seq>) may say
EG_MARKS="ar_right ar_early_late ar_wrong_way fork_right fork_wrong roundabout_wrong lanes_wrong spinner other"
# The car's own density: persist.eg.aa_dpi at this value asks for no override
EG_DPI_DEFAULT=240
# The driver-assist map log (the navigation app's tap): 1 on, 0 off; not persistent, so the head
# unit's restart at car-off ends it. The core service publishes 0 at start, so a settings UI can
# tell a core that takes it. Its start, in seconds since 1970, while it is on.
EG_ADAS_LOG=debug.eg.adas_log
EG_ADAS_SINCE=debug.eg.adas_since

# 0 when $1 is one of the words in $2 (a word: lower-case letters, digits and _).
eg_word_in() {
    case "$1" in
        ""|*[!a-z0-9_]*) return 1 ;;
    esac
    case " $2 " in
        *" $1 "*) return 0 ;;
    esac
    return 1
}

# 0 when $2 is a value switch $1 takes: 0 or 1; aa_dpi 100-320 (EG_DPI_DEFAULT, the car's own, is no
# override); side_roads off, lanes, map or both (where the 3D turn view's other roads at the
# junction come from: none, the ways the step's lanes point, the car navigation's map, or the
# lanes where they give a picture and else the map).
eg_valid() {
    case "$1" in
        side_roads)
            case "$2" in
                off|lanes|map|both) return 0 ;;
            esac
            return 1
            ;;
        aa_dpi)
            case "$2" in
                [1-3][0-9][0-9]) [ "$2" -ge 100 ] && [ "$2" -le 320 ] ;;
                *) return 1 ;;
            esac
            ;;
        *)
            case "$2" in
                0|1) return 0 ;;
            esac
            return 1
            ;;
    esac
}

# Switch $1 as its readers see it, in EG_VALUE: the property, or while that is unset 0 (aa_dpi:
# EG_DPI_DEFAULT, the car's own; aa_ev and carplay_ev: 1; side_roads: map).
eg_switch() {
    EG_VALUE=$(getprop "persist.eg.$1" 2>/dev/null)
    [ -n "$EG_VALUE" ] && return 0
    case "$1" in
        aa_ev|carplay_ev) EG_VALUE=1 ;;
        side_roads) EG_VALUE=map ;;
        aa_dpi) EG_VALUE=$EG_DPI_DEFAULT ;;
        *) EG_VALUE=0 ;;
    esac
    return 0
}

# Sets switch $1 to $2 (a valid value); 0 when the property reads back as set. A switch set this
# way is the owner's (ctl.sh set): one an install drive's marker turned on loses its flag file, so
# a later install without the marker leaves it as it is.
EG_HUD_FLAG=/data/nemesis/wireless.carplay.aa.hud
eg_set() {
    setprop "persist.eg.$1" "$2" 2>/dev/null
    [ "$(getprop "persist.eg.$1" 2>/dev/null)" = "$2" ] || return 1
    [ ! -f "$EG_HUD_FLAG.$1" ] || rm "$EG_HUD_FLAG.$1" 2>/dev/null
    return 0
}

# Seconds since boot, in EG_UPTIME (0 when it can't be read).
eg_uptime() {
    EG_UPTIME=
    read -r EG_UPTIME _eu_rest 2>/dev/null < /proc/uptime
    EG_UPTIME=${EG_UPTIME%%.*}
    case "$EG_UPTIME" in
        ""|*[!0-9]*) EG_UPTIME=0 ;;
    esac
}

# Takes the request lock of package $1: a directory, which only one mkdir can make, so two callers
# never take the same seq. Its file "up" says when it was taken. One taken more than 5 s ago, or
# still there after 10 tries a second apart, was left by a caller that died: it is taken over.
eg_lock() {
    EG_LOCK=$EG_DATA_DIR/req.$1.lock
    if [ ! -d "$EG_DATA_DIR" ]; then
        mkdir -p "$EG_DATA_DIR" 2>/dev/null
        chmod 700 "$EG_DATA_DIR" 2>/dev/null
    fi
    _lk_n=0
    while ! mkdir "$EG_LOCK" 2>/dev/null; do
        eg_uptime
        _lk_up=
        read -r _lk_up 2>/dev/null < "$EG_LOCK/up"
        case "$_lk_up" in
            ""|*[!0-9]*) _lk_up=$EG_UPTIME ;;
        esac
        if [ $((EG_UPTIME - _lk_up)) -gt 5 ] || [ "$_lk_n" -ge 10 ]; then
            rm -r "$EG_LOCK" 2>/dev/null
            _lk_n=0
            continue
        fi
        _lk_n=$((_lk_n + 1))
        sleep 1
    done
    eg_uptime
    echo "$EG_UPTIME" > "$EG_LOCK/up"
}

eg_unlock() {
    rm -r "$EG_LOCK" 2>/dev/null
}

# The next request number for package $1, in EG_SEQ: one more than the last in eg.req.$1 or
# eg.res.$1 (both clear at a restart, so it counts from 1 again).
eg_next_seq() {
    _sq_a=$(getprop "eg.req.$1" 2>/dev/null)
    _sq_b=$(getprop "eg.res.$1" 2>/dev/null)
    _sq_a=${_sq_a##*:}
    _sq_b=${_sq_b#*:}
    _sq_b=${_sq_b%%:*}
    case "$_sq_a" in
        ""|0?*|*[!0-9]*|?????????*) _sq_a=0 ;;
    esac
    case "$_sq_b" in
        ""|0?*|*[!0-9]*|?????????*) _sq_b=0 ;;
    esac
    [ "$_sq_b" -gt "$_sq_a" ] && _sq_a=$_sq_b
    EG_SEQ=$((_sq_a + 1))
}
