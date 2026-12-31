#!/system/bin/sh
# The package's switches, for a settings UI.
#
#   ctl.sh get                  key=value lines: each switch as its readers see it (ar_hud=1;
#                               aa_dpi=240 for the car's own)
#   ctl.sh set <name> <value>   switch persist.eg.<name>: 0 or 1; aa_dpi 100-320, or default or empty
#                               for the car's own (stored as 240, which GPM doesn't override);
#                               side_roads off, lanes, map or both. aa_hevc is read as GPM starts:
#                               it takes effect after a restart; aa_ev and carplay_ev at the next
#                               install or update of this package.
#
# A bad name or value prints error=<reason> and exits 1. Run as root, each argument
# quoted: nemesis root -c "sh '/data/nemesis/apps/wireless.carplay.aa/bin/ctl.sh' set 'ar_hud' '1'"
# mksh and toolbox only.

export PATH=/data/nemesis/bin:/sbin:/vendor/bin:/system/sbin:/system/bin:/system/xbin
. /data/nemesis/apps/wireless.carplay.aa/scripts/contract.sh

fail() {
    echo "error=$1"
    exit 1
}

case "$1" in
    get)
        [ $# -eq 1 ] || fail usage
        for _n in $EG_SWITCHES; do
            eg_switch "$_n"
            echo "$_n=$EG_VALUE"
        done
        ;;
    set)
        [ $# -eq 3 ] || fail usage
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
    *)
        fail usage
        ;;
esac
exit 0
