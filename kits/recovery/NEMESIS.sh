#!/system/bin/sh
# Evergreen recovery stick: uninstalls Evergreen (package wireless.carplay.aa) and
# restarts the head unit. For a unit that won't finish starting after an Evergreen
# install or update.
#
# NEMESIS runs this from the stick (as root, the stick as the working folder):
# - Android won't start: with NEMESIS 1.17.2 or later, NEMESIS mounts the stick
#   about 20 seconds after Android has stopped and runs this without asking,
#   because the stick has a NEMESIS.emergency file.
# - Android is up: NEMESIS asks first. Answering Yes uninstalls Evergreen.
# Uninstall puts every file Evergreen changed back to stock, as it does from
# NEMESIS Manager. Nothing happens if Evergreen isn't installed.
export PATH=/data/nemesis/bin:/sbin:/vendor/bin:/system/sbin:/system/bin:/system/xbin
export LD_LIBRARY_PATH=/vendor/lib:/system/lib

ID=wireless.carplay.aa
LOG=/data/nemesis/evergreen-recovery.log
OUT=./evergreen-recovery.log

log() {
    echo "$1"
    mkdir -p /data/nemesis 2>/dev/null
    echo "$1" >> "$LOG" 2>/dev/null
    echo "$1" >> "$OUT" 2>/dev/null
    true
}

log "== Evergreen recovery stick ($(date 2>/dev/null))"
log "head unit: $(getprop ro.build.product 2>/dev/null)"
if [ ! -d "/data/nemesis/apps/$ID" ]; then
    log "Evergreen is not installed: nothing to do"
    exit 0
fi
if [ ! -x /system/xbin/nemesis ]; then
    log "FAIL: /system/xbin/nemesis is missing, so the uninstall can't run"
    exit 1
fi
log "uninstalling Evergreen ($ID)"
/system/xbin/nemesis uninstall "$ID" >> "$OUT" 2>&1
rc=$?
if [ $rc -ne 0 ]; then
    log "FAIL: the uninstall stopped (exit $rc). Nothing more was done. Evergreen's own log is"
    log "  /data/nemesis/wireless.carplay.aa.log; NEMESIS Manager > Logs > Copy to USB saves it."
    exit 1
fi
log "Evergreen uninstalled, every file it changed is stock again: restarting"
sync
reboot
log "FAIL: reboot returned; restart the head unit yourself"
exit 1
