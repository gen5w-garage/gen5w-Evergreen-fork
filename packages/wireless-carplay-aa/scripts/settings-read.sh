#!/system/bin/sh
# The switches as they are now, a key=value on each line, for the package's page in NEMESIS Manager
# (NEMESIS.data, [settings] read=). No density of the owner's (an empty aa_dpi) is the car's own, 240.
sh /data/nemesis/apps/wireless.carplay.aa/bin/ctl.sh get | while IFS='=' read -r _k _v; do
    case "$_k=$_v" in
        *.*) ;;
        aa_dpi=) echo "aa_dpi=240" ;;
        *) echo "$_k=$_v" ;;
    esac
done
