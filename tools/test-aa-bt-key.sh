#!/bin/sh
# Off-car test of the uninstall's reset of the Android Auto app's saved Bluetooth address
# (aa_bt_key_reset in packages/wireless-carplay-aa/scripts/common.sh): the package's own preun.sh
# in a sandbox, with getprop, pm, rm and nemesis stubbed and no parts to undo.
#   tools/test-aa-bt-key.sh [shell]   (default sh; CI also runs mksh)
# shellcheck disable=SC2034 # the checks ok evals read the values kept in variables
set -e
SH=${1:-sh}
ROOT=$(cd "$(dirname "$0")/.." && pwd)
T=$(mktemp -d); trap 'rm -rf "$T"' EXIT
fail=0
ok() { if eval "$2"; then echo "ok    $1"; else echo "FAIL  $1"; fail=1; fi; }

P=$T/pkg; S=$T/root
mkdir -p "$T/bin" "$P/scripts" "$P/svc" "$S/system/xbin"
for f in common.sh cars.sh contract.sh preun.sh; do
    sed -e "s|^export PATH=.*|export PATH=$T/bin:/usr/bin:/bin|" -e "s|/system/|$S/system/|g" -e "s|/data/|$S/data/|g" \
        "$ROOT/packages/wireless-carplay-aa/scripts/$f" > "$P/scripts/$f"
done
echo "exit 0" > "$P/svc/hotspot-firewall.sh"
printf '#!/bin/sh\n[ "$1" = sys.boot_completed ] && echo 1\nexit 0\n' > "$T/bin/getprop"
printf '#!/bin/sh\nexit 0\n' > "$T/bin/pm"
cp "$T/bin/pm" "$T/bin/setprop"; cp "$T/bin/pm" "$T/bin/am"
# rm: root without capabilities ($T/nocaps) cannot remove from an app's folder; the app's uid can
cat > "$T/bin/rm" <<EOF
#!/bin/sh
if [ -f $T/nocaps ] && [ -z "\$AS_UID" ]; then
    case "\$*" in *"/data/data/"*) echo "rm: Permission denied" >&2; exit 1 ;; esac
fi
exec /bin/rm "\$@"
EOF
# nemesis root <uid> -c <command>: runs it as that uid, unless this NEMESIS cannot ($T/noroot)
cat > "$S/system/xbin/nemesis" <<EOF
#!/bin/sh
echo "\$*" >> $T/nemesis.calls
[ "\$1" = root ] || exit 0
[ -f $T/noroot ] && exit 1
AS_UID=\$2 sh -c "\$4"
EOF
chmod +x "$T/bin/"* "$S/system/xbin/nemesis"

AA=com.hkmc.software.connectivity.androidauto_wireless.xml
KEY=$S/data/data/com.google.android.projection.sink/shared_prefs/local_bt_addr.xml
B=$S/data/nemesis/backup/wireless.projection
LOG=$S/data/nemesis/wireless.carplay.aa.log
# unit <parts> <absent|shipped> [featurexml line]: a unit with the package installed, as part 1's snapshot
# of it says: the feature file absent or shipped at install, and its featurexml.cfg line if it has one
unit() {
    rm -rf "$S/data" "$T/nocaps" "$T/noroot" "$T/nemesis.calls"
    mkdir -p "$B" "${KEY%/*}"
    echo "$1" > "$S/data/nemesis/wireless.carplay.aa.parts"
    echo 1 > "$B/saved"
    if [ "$2" = absent ]; then echo absent > "$B/perm.$AA.absent"; else echo "<permissions/>" > "$B/perm.$AA"; fi
    [ -z "${3:-}" ] || echo "$3" > "$B/featurexml.cfg"
    echo '<map><int name="key_index" value="700" /></map>' > "$KEY"
}
uninstall() { rc=0; (cd "$P" && "$SH" scripts/preun.sh) > "$T/out" 2>&1 || rc=$?; }
said() { grep -q "$1" "$LOG"; }
FULL="1_projection 2_tbt 3_bridge 4_audio 5_menu"
REMOVED="^removed the Android Auto app's saved Bluetooth address"

unit "$FULL" absent; uninstall
ok "feature file added by the install: the saved address is removed" '[ ! -e "$KEY" ] && said "$REMOVED"'
ok "  removed while the app is stopped" '[ "$(grep -n -E "^stopped com.google.android.projection.sink|$REMOVED|^started com.google.android.projection.sink" "$LOG" | cut -d: -f2 | cut -c1-7 | tr "\n" " ")" = "stopped removed started " ]'
ok "  as root itself" '! grep -q "^root" "$T/nemesis.calls" 2>/dev/null'
ok "  the uninstall completes" '[ $rc = 0 ] && said "all parts back to stock"'

unit "$FULL" shipped "-/system/etc/permissions/$AA"; uninstall
ok "feature taken out by featurexml.cfg before the install: removed" '[ ! -e "$KEY" ] && said "$REMOVED"'

unit "$FULL" shipped "#-/system/etc/permissions/$AA"; uninstall
ok "a unit that had the feature before the install keeps its saved address" '[ -f "$KEY" ] && ! said "$REMOVED" && [ $rc = 0 ]'
unit "$FULL" shipped; uninstall
ok "  also with no featurexml.cfg" '[ -f "$KEY" ] && ! said "$REMOVED" && [ $rc = 0 ]'

unit "1_projection" absent; uninstall
ok "basic mode (no app stopped): removed" '[ ! -e "$KEY" ] && said "$REMOVED" && ! said "^stopped "'

unit "$FULL" absent; rm "$KEY"; uninstall
ok "no saved address: nothing said, the uninstall completes" '! said "$REMOVED" && ! said "WARN" && [ $rc = 0 ]'

unit "$FULL" absent; : > "$T/nocaps"; uninstall
ok "root cannot remove it: removed as the app's uid" '[ ! -e "$KEY" ] && said "$REMOVED" && grep -q "^root 1000 -c " "$T/nemesis.calls"'

unit "$FULL" absent; : > "$T/nocaps"; : > "$T/noroot"; uninstall
ok "nothing can remove it: a warning, and the uninstall still completes" '[ -f "$KEY" ] && said "^WARN: could not remove .*local_bt_addr.xml" && ! said "$REMOVED" && [ $rc = 0 ] && said "all parts back to stock"'

[ $fail = 0 ] && echo "all passed ($SH)" || { echo "FAILED ($SH)"; exit 1; }
