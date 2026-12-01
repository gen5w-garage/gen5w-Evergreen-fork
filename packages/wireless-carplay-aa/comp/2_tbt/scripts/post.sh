#!/system/bin/sh
export PATH=/data/nemesis/bin:/sbin:/vendor/bin:/system/sbin:/system/bin:/system/xbin
. ./scripts/common.sh

log "postinstall projection.tbt"
check_sums || exit 1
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
sync
log "done (reboot comes at the end)"
exit 0   # bundle: one reboot at the end
log "FAIL: reboot returned"
exit 1
