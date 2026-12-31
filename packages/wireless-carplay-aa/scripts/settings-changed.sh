#!/system/bin/sh
# Sets switch $1 to $2, for the package's page in NEMESIS Manager (NEMESIS.data, [settings]
# changed=). When it fails, NEMESIS shows the line printed here.
sh /data/nemesis/apps/wireless.carplay.aa/bin/ctl.sh set "$1" "$2" > /dev/null && exit 0
echo "The head unit didn't save it."
exit 1
