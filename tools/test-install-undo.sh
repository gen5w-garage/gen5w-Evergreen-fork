#!/bin/sh
# Off-car test of an install that fails half way (packages/wireless-carplay-aa/scripts/post.sh):
# what it says at the end must be true. Either /system is byte for byte what it was, or the
# log and the pop-up say the undo was not complete. A made-up unit with no build for it, so
# the install is basic mode (part 1 only) and needs no stock files.
#   tools/test-install-undo.sh [shell]   (default sh; CI also runs mksh)
set -e
SH=$(command -v "${1:-sh}") || { echo "no shell: ${1:-sh}"; exit 1; }
ROOT=$(cd "$(dirname "$0")/.." && pwd)
T=$(mktemp -d); trap 'rm -rf "$T"' EXIT
fail=0
check() { if [ "$2" = "$3" ]; then echo "ok    $1"; else echo "FAIL  $1: wanted [$2], got [$3]"; fail=1; fi; }
AA=com.hkmc.software.connectivity.androidauto_wireless.xml
CP=com.hkmc.software.connectivity.carplay_wireless.xml
HOTSPOT=com.hkmc.software.wifihotspot.xml
WIFI=android.hardware.wifi.xml

# the package's scripts with the unit's paths moved into the sandbox, and the unit's commands
P=$T/pkg; B=$T/stub
mkdir -p "$B"
cp -R "$ROOT/packages/wireless-carplay-aa" "$P"; cp -R "$ROOT/patches" "$P/patches"
find "$P" -name '*.sh' | while read -r f; do
    sed -i -e "s|/system/|$T/root/system/|g" -e "s|/data/|$T/root/data/|g" -e "s|/storage/|$T/root/storage/|g" \
        -e "s|/sys/class/|$T/root/sys/class/|g" -e "s|/mnt/media_rw/|$T/root/mnt/media_rw/|g" \
        -e "s|^export PATH=.*|export PATH=$B:$PATH|" "$f"
done
cat > "$B/getprop" <<E
#!/bin/sh
case "\$1" in
 ro.build.product) echo XQ9.USA.0000.V015.012.260507 ;;
 ro.mobis.targetdir) echo $T/root/system/onebin/xq9_us ;;
 sys.boot_completed) echo 1 ;;
 *) cat $T/prop_\$1 2>/dev/null || echo "" ;;
esac
E
printf '#!/bin/sh\necho "$2" > %s/prop_$1\n' "$T" > "$B/setprop"
printf '#!/bin/sh\necho "$*" >> %s/am.calls\n' "$T" > "$B/am"
printf '#!/bin/sh\necho null\n' > "$B/settings"
printf '#!/bin/sh\nexit 0\n' > "$B/chown"
# cp: a copy to the file FAIL_WRITE names (the end of its path) fails and leaves a cut-off
# file, as on a full filesystem: the first time only, or every time with FAIL_ALWAYS=1
cat > "$B/cp" <<E
#!/bin/sh
for _dst; do :; done
if [ -n "\$FAIL_WRITE" ] && [ "\${_dst%/\$FAIL_WRITE}" != "\$_dst" ]; then
    if [ "\$FAIL_ALWAYS" = 1 ] || [ ! -e $T/write.failed ]; then
        : > $T/write.failed; echo cut > "\$_dst"
        echo "cp: \$_dst: No space left on device" >&2
        exit 1
    fi
fi
exec $(command -v cp) "\$@"
E
chmod 755 "$B"/*

# unit [name ...]: a fresh made-up unit. Its firmware ships the wireless Android Auto and
# hotspot feature files and no others; the names given are left out as well.
unit() {
    rm -rf "$T/root" "$T/write.failed" "$T/am.calls" "$T"/prop_*
    mkdir -p "$T/root/system/bin" "$T/root/system/xbin" "$T/root/system/etc/permissions" \
        "$T/root/system/onebin/xq9_us" "$T/root/data/nemesis" "$T/root/storage/usb0"
    ln -s "$SH" "$T/root/system/bin/sh"
    printf '#!/bin/sh\nexit 0\n' > "$T/root/system/xbin/nemesis"; chmod 755 "$T/root/system/xbin/nemesis"
    printf 'ro.build.id=TEST\npersist.ium.support=none\npersist.wifi.state=0\nro.last=1\n' > "$T/root/system/build.prop"
    printf -- '-/system/etc/permissions/%s\n-/system/etc/permissions/%s\n' "$AA" "$CP" > "$T/root/system/onebin/xq9_us/featurexml.cfg"
    for _n in com.hkmc.software.wifi.module.xml "$AA" "$HOTSPOT"; do echo "stock $_n" > "$T/root/system/etc/permissions/$_n"; done
    for _n; do rm -f "$T/root/system/etc/permissions/$_n"; done
    sums > "$T/before.md5"
}
sums() { (cd "$T/root" && find system -type f -exec md5sum {} \; | sort -k2); }
# what differs from the unit as unit() made it
changed() { sums | diff "$T/before.md5" - | sed -n 's/^> [^ ]*  system\///p' | tr '\n' ' '; }
install() { (cd "$P" && EV6_TEST_ROOT=1 "$SH" scripts/post.sh) > "$T/post.log" 2>&1 && echo installed || echo failed; }
said() { grep -c "$@" "$T/post.log" "$T/am.calls" | tr '\n' ' ' | sed "s|$T/||g"; }

unit
check "nothing fails: the install goes through" installed "$(FAIL_WRITE='' install)"
check "and changes build.prop, featurexml.cfg and the feature files" \
    "build.prop etc/permissions/$AA etc/permissions/$CP onebin/xq9_us/featurexml.cfg " "$(changed)"

unit
check "a feature file can't be written: the install fails" failed "$(FAIL_WRITE=etc/permissions/$CP install)"
check "it says it is back to stock" "post.log:1 am.calls:1 " "$(said 'back to stock')"
check "and /system is what it was" "" "$(changed)"

unit
check "the feature file can't be put back either: the install fails" failed "$(FAIL_WRITE=etc/permissions/$AA FAIL_ALWAYS=1 install)"
check "it doesn't say it is back to stock" "post.log:0 am.calls:0 " "$(said 'back to stock')"
check "it says the undo is not complete" "post.log:1 am.calls:1 " "$(said -e 'undo incomplete' -e 'could not be fully undone')"

unit
check "the snapshot can't be written: the install fails" failed "$(FAIL_WRITE=backup/wireless.projection/build.prop install)"
check "it says it is back to stock" "post.log:1 am.calls:1 " "$(said 'back to stock')"
check "/system is what it was" "" "$(changed)"
check "and the half snapshot is gone" "" "$(ls "$T/root/data/nemesis/backup")"

# the Wi-Fi client pieces, changed only when asked for or where the firmware lacks them
unit
printf '[nemesis]\ntype=install\npath=packages/wireless.carplay.aa.zip\n' > "$T/root/storage/usb0/NEMESIS.data"
: > "$T/root/storage/usb0/LEAFIA-WIFI-CLIENT"
check "Wi-Fi client asked for, its feature file can't be written: the install fails" failed "$(FAIL_WRITE=etc/permissions/$WIFI install)"
check "it says it is back to stock" "post.log:1 am.calls:1 " "$(said 'back to stock')"
check "and /system is what it was" "" "$(changed)"

unit "$HOTSPOT"
check "firmware without the hotspot feature, the Wi-Fi feature file can't be written: the install fails" failed "$(FAIL_WRITE=etc/permissions/$WIFI install)"
check "it says it is back to stock" "post.log:1 am.calls:1 " "$(said 'back to stock')"
check "and /system is what it was" "" "$(changed)"

[ "$fail" = 0 ] && echo "install undo: PASS" || { echo "install undo: FAIL"; exit 1; }
