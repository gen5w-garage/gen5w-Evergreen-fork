#!/system/bin/sh
. ./scripts/common.sh
# every way out of this run starts again whatever it, or an earlier run, stopped
trap apps_release EXIT
log "preuninstall wireless.carplay.aa"
check_addons || exit 1
_rev=$(installed_parts_rev)
log "undoing: $_rev"
_aa_off=""
aa_feature_ours && _aa_off=1
apps_hold "$_rev"
uninstall_parts "$_rev" || exit 1
[ -n "$_aa_off" ] && aa_bt_key_reset
apps_release
rm -f "$PARTS_FILE"
# the opt-in flags (EVERGREEN-TRACE, EVERGREEN-SCREEN-RECOVER, EVERGREEN-LANES-ID): the new version decides again on an update
rm -f "$TRACE_FLAG" "$SCREEN_FLAG" "$LANEID_FLAG"
# the hotspot firewall rules (memory only; on an update the new version's service
# puts them back within seconds)
sh ./svc/hotspot-firewall.sh remove && log "hotspot firewall rules taken out (if there were any)"
# On an update the new version keeps ADB over network as it is: putting the stock
# switch back would restart adbd and end an `adb shell` running the update (#17).
# The switches and the status stay for it too. A real uninstall removes the switches
# and clears the status and requests.
if updating; then
    log "update: ADB over network left as it is for the new version"
    log "update: the switches (persist.eg.*) stay"
else
    # the turn-by-turn apps' switches this package turned on (EVERGREEN-AR-HUD and the others)
    hud_clear
    adb_net_restore
    . ./scripts/contract.sh
    for _n in $EG_SWITCHES; do
        setprop "persist.eg.$_n" "" 2>/dev/null
        rm -f "/data/property/persist.eg.$_n"
    done
    for _n in eg.core.build eg.core.logs eg.req.core eg.res.core eg.car.hud eg.car.dist_unit "$EG_ADAS_LOG" "$EG_ADAS_SINCE"; do
        setprop "$_n" "" 2>/dev/null
    done
    log "removed the switches (persist.eg.*), cleared the status and requests (eg.core.*, eg.req.core, eg.res.core) and the driver-assist map log's switch"
fi
sync
ui_status "Removed, restart to finish"
log "all parts back to stock - reboot the head unit to finish"
exit 0
