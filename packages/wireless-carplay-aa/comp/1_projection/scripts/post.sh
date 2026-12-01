#!/system/bin/sh
export PATH=/data/nemesis/bin:/sbin:/vendor/bin:/system/sbin:/system/bin:/system/xbin
. ./scripts/common.sh

log "postinstall wireless.projection"
# nothing is changed yet, and a snapshot that stopped half way is not one to restore from
snapshot_all || { remove_backup_dir; exit 1; }
if ! sys_rw; then
    log "FAIL: remount /system rw"
    exit 1
fi
if ! apply_all; then
    sys_ro
    exit 1
fi
sys_ro
log "reboot the HU so PackageManager reloads wireless features"
exit 0
