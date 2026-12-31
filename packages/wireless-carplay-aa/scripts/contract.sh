#!/system/bin/sh
# The package's switches, sourced by bin/ctl.sh and scripts/preun.sh. Each is the persistent
# property persist.eg.<name>, which every app can read and only root (or uid 1000) can set.
#
# mksh and toolbox only.
# shellcheck disable=SC2034 # the scripts that source this file read its variables

# aa_ev (Android Auto's EV features) and carplay_ev (CarPlay EV routing), each on while unset, are
# read by the install and update hooks only (scripts/build.sh): a change takes effect at the next
# install or update of this package.
EG_SWITCHES="ar_hud aa_lanes car_lanes side_roads night_hold aa_dpi aa_resume aa_link aa_hevc tbt_log detailed_logs aa_ev carplay_ev"
# The car's own density: persist.eg.aa_dpi at this value asks for no override
EG_DPI_DEFAULT=240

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
