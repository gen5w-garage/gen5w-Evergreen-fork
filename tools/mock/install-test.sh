#!/bin/sh
# Mock head unit: install and uninstall the Wireless CarPlay/AA package against a
# copy of a car's stock /system, entirely on this computer. Nothing touches a car.
#
# usage: tools/mock/install-test.sh <package zip> <ro.build.product> <region dir> <stock system dir>
#   package zip         dist/Evergreen_Wireless_CarPlay_AA.zip (tools/build-package.sh)
#   ro.build.product    the product id to pretend to be, e.g. CVEV.USA.0000.V015.012.260507
#   region dir          the onebin folder name, e.g. cvev_us (any name works)
#   stock system dir    a stock /system tree: app/, lib/, framework/, etc/permissions/,
#                       build.prop. The kit's LEAFIA/private/stock/ folder works as is.
#
# Passes (exit 0) when the install completes and uninstall leaves /system
# byte-identical to stock. Prints the sandbox folder with all logs either way.
#
# Options (environment):
#   MOCK_SH=<shell>         run the hooks with this shell; use mksh, the head unit's
#                           shell, to catch commands it lacks (default /bin/sh)
#   MOCK_NEMESIS=1.15       NEMESIS 1.15 hook environment: its mount wrapper first on PATH
#   MOCK_ANDROID_DOWN=1     am/settings fail, as in a NEMESIS install while Android is down
#   MOCK_LEFTOVER_STOPPED=1 start as if an earlier run died with the projection apps stopped
#   MOCK_USB_DESCRIPTOR=1   put our install descriptor on the mock USB drive
#   MOCK_ADB_TCP=1          ADB over network on the stock way (as NEMESIS's Enable ADB
#                           leaves it); checks the switch to persist.adb.tcp.port and back
#   MOCK_WIFI_CLIENT=1      LEAFIA-WIFI-CLIENT on the install drive: part 1 also turns on
#                           the Wi-Fi client (implies MOCK_USB_DESCRIPTOR=1)
#   MOCK_WIFI_ON=1          the owner's Wi-Fi client is already on (wifi_on=1): the install
#                           log must warn about it
#   MOCK_NO_WIFI=1          a unit whose Wi-Fi chip never responds (no wlan0, driver
#                           gives up): the install must be refused
#   MOCK_NO_EV=1            EVERGREEN-NO-EV on the install drive: the plain turn-by-turn
#                           build instead of the EV one (implies MOCK_USB_DESCRIPTOR=1)
#   MOCK_OWNER_WIFI=1       after the install the owner turns the Wi-Fi client on
#                           (android.hardware.wifi.xml, persist.wifi.state=3, wifi_on=1):
#                           the uninstall must leave it on and everything else stock (#17)
#   MOCK_UPDATE=1           the uninstall is the first half of an update (NEMESIS has
#                           staged the new version, here the same package again): ADB over
#                           network stays as the install left it, for the new version (#17)
#   MOCK_FAIL_WRITE=<name>  an install that fails half way: the first copy to the /system
#                           file of this name fails, as in a folder the remount can't make
#                           writable or on a full filesystem. Passes when the failed install
#                           left /system as stock, or said that it could not undo it
#   MOCK_FAIL_ALWAYS=1      with MOCK_FAIL_WRITE: every copy to it fails while the install
#                           runs, the undo's too
#   MOCK_PP_SETTINGS=1      while installed, the head unit's Phone Projection pages rewrite
#                           its projection settings (wired CarPlay off): the uninstall must put
#                           the stock values back, or leave them for the new version on an update
#   MOCK_FROM=<older zip>   that package is installed first and this one comes as its update
#                           (NEMESIS stages this one and runs the installed one's
#                           preuninstall), then everything above runs on this one as usual
#   MOCK_PROPS="k=v ..."    persistent properties set before this package's install (with
#                           MOCK_FROM: after the older one's, before the update)
#   MOCK_FROM_PROPS="k=v .." the same, before the older package's install
#   MOCK_IAP2=1             a stand-in libiap2session.so in /system/lib, with the packages'
#                           EV session delta and its md5s rewritten for it, so the CarPlay EV
#                           routing install and restore run (needs MOCK_PYTHON, default
#                           python3, with bsdiff4: tools/requirements.txt); MOCK_IAP2=other:
#                           the same, but the library on the unit isn't the one the delta needs
#   MOCK_AA_EV_MISFIT=1     each EV GPM delta (a set's own, and the universal ones) is swapped
#                           for another's (made from a different stock GPM), so Android
#                           Auto's EV build can't apply
#   MOCK_EXPECT_CARPLAY_EV=1|0  after the install, CarPlay EV routing must be in (the EV
#                           session library and our two libraries) or out (the library as it
#                           was before the install, and neither of ours)
#   MOCK_EXPECT_AA_EV=1|0   after the install, GPM and the AA library must be the EV builds
#                           (the +ev lines' md5s) or the plain ones
#   MOCK_EXPECT_LOG="a;b"   each of these texts must be in the install's hook output
#   MOCK_TOOLBOX=host       the hooks get the host's programs as well, as before the toolbox
#                           stand-ins below (to compare a run with them and without)
#
# The head unit's toolbox: the hooks' PATH holds only the sandbox's folders, none of the host's.
# mv, rm, cp, ln, chmod, mkdir and rmdir are stand-ins that take exactly the options the unit's
# toolbox takes and fail as it does otherwise (tools/toolbox-stubs.sh: mv takes no options, so
# "mv -f" fails, and only renames, so a move between the unit's mounts fails); head, tail, wc,
# printf, sed, awk and the other programs the unit lacks say "not found" (127). The rest of what
# the hooks call on the unit (cat, cmp, date, dd, grep, ls, sleep, touch, ...) runs the host's
# program, and md5 takes files only. Every call the unit's toolbox would refuse, and every
# program it lacks, is written to toolbox-refused.log in the sandbox (from-toolbox-refused.log
# for the older version with MOCK_FROM), even where a hook throws the error away, and fails the
# run. printf is a program in mksh but a builtin in bash and dash: only MOCK_SH=mksh catches it.
#
# Needs: qemu-arm-static (runs the ARM lpatch), unzip, md5sum.
set -e
if [ $# -ne 4 ] || [ "$1" = -h ] || [ "$1" = --help ]; then
    sed -n '2,/^[^#]/s/^# \{0,1\}//p' "$0"
    exit 2
fi
for t in qemu-arm-static unzip md5sum; do
    command -v $t > /dev/null || { echo "missing: $t" >&2; exit 2; }
done
ZIP=$(cd "$(dirname "$1")" && pwd)/$(basename "$1"); PROD=$2; TD=$3; SRC=$4
# by its full path: the unit's /system/bin/sh becomes a link to it, and a bare name there
# would point at system/bin/<name>
SH=$(command -v "${MOCK_SH:-/bin/sh}") || { echo "no shell: ${MOCK_SH:-/bin/sh}" >&2; exit 2; }
[ "$MOCK_OWNER_WIFI" = 1 ] && [ "$MOCK_WIFI_CLIENT" = 1 ] && { echo "MOCK_OWNER_WIFI and MOCK_WIFI_CLIENT: the package already turns the client on" >&2; exit 2; }
X=$(mktemp -d "${TMPDIR:-/tmp}/mock-hu.XXXX"); R=$X/root
mkdir -p "$R/data/nemesis" "$R/data/dalvik-cache" "$R/storage/usb0" "$R/sys/class/net" "$X/stub" "$X/pkg"
if [ "$MOCK_NO_WIFI" = 1 ]; then
    printf '#!/bin/sh\necho "<4>[   68.585868] failed to power up DHD generic adapter, max retry reached**"\n' > "$X/stub/dmesg"
else
    mkdir "$R/sys/class/net/wlan0"; printf '#!/bin/sh\nexit 0\n' > "$X/stub/dmesg"
fi
cp -r "$SRC" "$R/system"; mkdir -p "$R/system/bin" "$R/system/xbin" "$R/system/onebin/$TD"
IAP2_STOCK=fc7cb675b46a44bd893a1edc054c5e71 IAP2_EV=b32703e6d702009da1cca02f4088ad58
if [ -n "$MOCK_IAP2" ]; then
    # a made-up stock library and EV build (no bytes of the real ones), and the delta between them
    mkdir -p "$X/iap2" "$R/system/lib"
    "${MOCK_PYTHON:-python3}" -c '
import random, sys
r = random.Random(7)
stock = bytearray(r.randbytes(65536))
ev = bytearray(stock)
ev[0x1a04:0x1a08] = b"\x00\xf0\x00\xb8"
ev += r.randbytes(4096)
open(sys.argv[1], "wb").write(stock)
open(sys.argv[2], "wb").write(ev)
open(sys.argv[3], "wb").write(r.randbytes(65536))
' "$X/iap2/stock.so" "$X/iap2/ev.so" "$X/iap2/other.so"
    "${MOCK_PYTHON:-python3}" "$(dirname "$0")/../mkdelta.py" "$X/iap2/stock.so" "$X/iap2/ev.so" "$X/iap2/ev.lpd" > /dev/null \
        || { echo "MOCK_IAP2: tools/mkdelta.py failed (MOCK_PYTHON with bsdiff4?)" >&2; exit 2; }
    if [ "$MOCK_IAP2" = other ]; then cp "$X/iap2/other.so" "$R/system/lib/libiap2session.so"; else cp "$X/iap2/stock.so" "$R/system/lib/libiap2session.so"; fi
    _o_ev=$IAP2_EV
    IAP2_STOCK=$(md5sum < "$X/iap2/stock.so" | cut -c1-32) IAP2_EV=$(md5sum < "$X/iap2/ev.so" | cut -c1-32)
fi
rm -f "$R/system/bin/sh"; ln -s "$SH" "$R/system/bin/sh"

# head unit commands, stubbed: dexopt copies the apk to the odex; nemesis logs its calls
printf '#!/bin/sh\n[ "$1" = "--preopt" ] && { cp "$2" "$3"; exit 0; }\nexit 1\n' > "$R/system/bin/dexopt"
printf '#!/bin/sh\necho "$*" >> %s/nemesis.calls\nexit 0\n' "$X" > "$R/system/xbin/nemesis"
chmod 755 "$R/system/bin/dexopt" "$R/system/xbin/nemesis"
if [ "$MOCK_NEMESIS" = 1.15 ]; then
    # NEMESIS 1.15 puts this wrapper at /data/nemesis/bin/mount (native/util.c install_mount_wrap)
    mkdir -p "$R/data/nemesis/bin"
    cat > "$R/data/nemesis/bin/mount" <<W
#!/bin/sh
_a=" \$* "
case "\$_a" in
*' remount'*)
  case "\$_a" in
  *'/system'*|*' / '*|*' /')
    case "\$_a" in
    *',ro '*|*' ro '*|*'-o ro '*|*',ro') exec $R/system/xbin/nemesis remount ro ;;
    esac
    exec $R/system/xbin/nemesis remount rw
    ;;
  esac
  ;;
esac
echo "mount \$*" >> $X/nemesis.calls
W
    chmod 755 "$R/data/nemesis/bin/mount"
fi
cat > "$X/stub/getprop" <<E
#!/bin/sh
case "\$1" in
 ro.build.product) echo $PROD ;;
 ro.mobis.targetdir) echo $R/system/onebin/$TD ;;
 persist.*) cat $X/prop_\$1 2>/dev/null || echo "" ;;
 sys.boot_completed) [ "$MOCK_ANDROID_DOWN" = 1 ] || echo 1 ;;
 *) echo "" ;;
esac
E
printf '#!/bin/sh\necho "$2" > %s/prop_$1\n' "$X" > "$X/stub/setprop"
printf '#!/bin/sh\necho "TOAST: $*" >> %s/toasts\n' "$X" > "$X/stub/am"
# md5: files only, as the unit's toolbox md5
cat > "$X/stub/md5" <<'EOS'
#!/bin/sh
[ $# -gt 0 ] || { [ -z "$TOOLBOX_REFUSED" ] || echo md5 >> "$TOOLBOX_REFUSED"; echo "usage: md5 file ..." >&2; exit 1; }
md5sum "$@"
EOS
printf '#!/bin/sh\nexit 0\n' > "$X/stub/chown"; cp "$X/stub/chown" "$X/stub/restorecon"
printf '#!/bin/sh\ncase "$1" in get) cat %s/set_$3 2>/dev/null || echo null ;; put) echo "$4" > %s/set_$3 ;; delete) rm -f %s/set_$3 ;; esac\n' "$X" "$X" "$X" > "$X/stub/settings"
[ "$MOCK_WIFI_ON" = 1 ] && echo 1 > "$X/set_wifi_on"
# stock: wired CarPlay on (carplay_information=1), the wireless-mode settings never written
[ "$MOCK_PP_SETTINGS" = 1 ] && echo 1 > "$X/set_carplay_information"
# pm: every app exists; disable/enable keep a marker per app, so leftovers can be checked
cat > "$X/stub/pm" <<E
#!/bin/sh
echo "\$*" >> $X/pm.calls
case "\$1" in
 path) echo "package:/system/app/\$2.apk" ;;
 disable) : > $X/pm_disabled_\$2 ;;
 enable) rm -f $X/pm_disabled_\$2 ;;
esac
exit 0
E
if [ "$MOCK_ANDROID_DOWN" = 1 ]; then
    printf '#!/bin/sh\necho "Error: Android is down" >&2\nexit 1\n' > "$X/stub/am"
    cp "$X/stub/am" "$X/stub/settings"
    cp "$X/stub/am" "$X/stub/pm"
fi
printf '#!/bin/sh\nexec qemu-arm-static %s/pkg/tools/lpatch "$@"\n' "$X" > "$X/stub/lpatch_q"
if [ -n "$MOCK_FAIL_WRITE" ]; then
    # the parts copy apps and libraries beside the target first (.ev6tmp, .lftmp)
    cat > "$X/stub/cp" <<E
#!/bin/sh
for _dst; do :; done
case "\$_dst" in
 $R/system/*/$MOCK_FAIL_WRITE|$R/system/*/$MOCK_FAIL_WRITE.ev6tmp|$R/system/*/$MOCK_FAIL_WRITE.lftmp)
    if [ "$MOCK_FAIL_ALWAYS" = 1 ] || [ ! -e $X/write.failed ]; then
        echo "\$_dst" >> $X/write.failed
        echo "cp: \$_dst: Read-only file system" >&2
        exit 1
    fi ;;
esac
exec $(command -v cp) "\$@"
E
fi
# the stubs run the host's programs: the hooks' PATH below has none of them
for _s in "$X"/stub/* "$R/system/bin/dexopt" "$R/system/xbin/nemesis"; do
    # $X/stub first: with MOCK_FAIL_WRITE the stand-ins (dexopt) copy through the failing cp, as the hooks do
    { head -n 1 "$_s"; echo "PATH=\"$X/stub:$PATH\"; export PATH"; tail -n +2 "$_s"; } > "$_s.new" && mv "$_s.new" "$_s"
done
chmod 755 "$X"/stub/* "$R/system/bin/dexopt" "$R/system/xbin/nemesis"

# the head unit's toolbox (see above): its stand-ins, the programs it lacks, the host's for the rest
TB=$X/toolbox REFUSED_N=toolbox-refused.log
REFUSED=$X/$REFUSED_N
if [ "$MOCK_TOOLBOX" = host ]; then
    TBP="" HOOK_PATH=$PATH
else
    . "$(dirname "$0")/../toolbox-stubs.sh"
    make_toolbox "$TB" mv rm cp ln chmod mkdir rmdir
    make_tripwires "$TB" awk basename cut dirname expr find head md5sum od printf readlink sed seq \
        sha1sum sha256sum sort stat tail tee timeout tr uniq wc xargs
    for _c in cat cmp date dd df du grep id kill ls ps sleep sync touch uptime; do
        _h=$(_tb_host "$_c") || continue
        printf '#!/bin/sh\nexec %s "$@"\n' "$_h" > "$TB/$_c"; chmod 755 "$TB/$_c"
    done
    # NEMESIS's hook PATH, in the sandbox
    TBP=$TB: HOOK_PATH=$R/data/nemesis/bin:$X/stub:$TB:$R/sbin:$R/vendor/bin:$R/system/sbin:$R/system/bin:$R/system/xbin
fi
# the unit's mounts, for the toolbox mv (rename only): /data, /system, the install drive, and
# the package's own folder, where NEMESIS runs the hooks (the older package's too, with MOCK_FROM).
# The package folder as a mount of its own is the mock's strictness, beyond a unit, where the
# hooks run under /data
[ -z "$MOCK_FROM" ] || mkdir -p "$X/from/pkg"
MOUNTS=""
for _m in "$R/data" "$R/system" "$R/storage/usb0" "$X/pkg" "$X/from/pkg"; do
    [ -d "$_m" ] && MOUNTS="$MOUNTS $(cd "$_m" && pwd -P)"
done
# hook <script> [refused log]: one of the package's hooks, in the current folder
hook() { env PATH="$HOOK_PATH" TOOLBOX_REFUSED="${2:-$REFUSED}" TOOLBOX_MOUNTS="$MOUNTS" "$SH" "$1"; }

# unpack <zip> <dir>: the package into <dir>/pkg, its scripts pointed at the sandbox
# instead of the real paths
unpack() {
    (cd "$2" && unzip -q "$1" packages/wireless.carplay.aa.zip && unzip -q packages/wireless.carplay.aa.zip -d pkg)
    find "$2/pkg" -name '*.sh' | while read -r f; do
        sed -i -e "1s|^#!.*|#!/bin/sh|" -e "s|/system/|$R/system/|g" -e "s|/data/|$R/data/|g" \
            -e "s|/storage/|$R/storage/|g" -e "s|/sys/class/|$R/sys/class/|g" -e "s|/mnt/media_rw/|$R/mnt/media_rw/|g" \
            -e "s|^export PATH=|export PATH=$X/stub:$TBP|" \
            -e "s|^export PATH=$X/stub:$TBP$R/data/nemesis/bin:|export PATH=$R/data/nemesis/bin:$X/stub:$TBP|" "$f"
        if [ "$MOCK_TOOLBOX" = host ]; then
            sed -i -e "s|^\(export PATH=.*\)$|\1:/usr/bin:/bin|" "$f"
        else
            sed -i -e "/^export PATH=/s|:/sbin:|:$R/sbin:|" -e "/^export PATH=/s|:/vendor/bin:|:$R/vendor/bin:|" "$f"
        fi
    done
    if [ -n "$MOCK_IAP2" ]; then
        cp "$X/iap2/ev.lpd" "$2/pkg/patches/common/libiap2session.ev.lpd" 2>/dev/null || return 0
        sed -i "s/$_o_ev/$IAP2_EV/" "$2"/pkg/patches/*/manifest
        sed -i -e "s/^IAP2LIB_STOCK=.*/IAP2LIB_STOCK=$IAP2_STOCK/" -e "s/^IAP2LIB_EV=.*/IAP2LIB_EV=$IAP2_EV/" \
            "$2/pkg/comp/2_tbt/scripts/common.sh"
    fi
}
unpack "$ZIP" "$X"
if [ "$MOCK_AA_EV_MISFIT" = 1 ]; then
    # each EV GPM delta takes the next one's bytes (the last takes the first's)
    _first=""; _prev=""
    for _f in "$X"/pkg/patches/*/HKMC_GPM.ev*.lpd; do
        [ -f "$_f" ] || continue
        [ -n "$_first" ] || { _first=$_f; cp "$_f" "$X/gpm-ev-first.lpd"; }
        [ -z "$_prev" ] || cp "$_f" "$_prev"
        _prev=$_f
    done
    [ -n "$_prev" ] && [ "$_prev" != "$_first" ] && cp "$X/gpm-ev-first.lpd" "$_prev"
fi
if [ -n "$MOCK_FROM" ]; then
    mkdir -p "$X/from"
    unpack "$(cd "$(dirname "$MOCK_FROM")" && pwd)/$(basename "$MOCK_FROM")" "$X/from"
fi
[ "$MOCK_WIFI_CLIENT" = 1 ] && MOCK_USB_DESCRIPTOR=1 && : > "$R/storage/usb0/LEAFIA-WIFI-CLIENT"
[ "$MOCK_NO_EV" = 1 ] && MOCK_USB_DESCRIPTOR=1 && : > "$R/storage/usb0/EVERGREEN-NO-EV"
# MOCK_OPT="EVERGREEN-TRACE EVERGREEN-SCREEN-RECOVER": opt-in markers on the install drive
for _o in $MOCK_OPT; do MOCK_USB_DESCRIPTOR=1; : > "$R/storage/usb0/$_o"; done
[ "$MOCK_USB_DESCRIPTOR" = 1 ] && printf '[nemesis]\nversion=1.0\ntype=install\npath=packages/wireless.carplay.aa.zip\n' > "$R/storage/usb0/NEMESIS.data"

(cd "$R" && find system -type f -exec md5sum {} \; | sort -k2) > "$X/before.md5"
if [ "$MOCK_LEFTOVER_STOPPED" = 1 ]; then
    echo "com.daudio.app.dipo com.tcc.iap2server" > "$R/data/nemesis/wireless.carplay.aa.stopped"
    : > "$X/pm_disabled_com.daudio.app.dipo"; : > "$X/pm_disabled_com.tcc.iap2server"
fi
# shellcheck disable=SC2010 # file names the mock made
stopped_left() { ls "$X" | grep '^pm_disabled_' | sed 's/^pm_disabled_//' | tr '\n' ' '; }
[ "$MOCK_ADB_TCP" = 1 ] && echo 1 > "$X/prop_persist.service.adb.tcp.enable"
adb_props() { echo "enable=$(cat "$X/prop_persist.service.adb.tcp.enable" 2>/dev/null) port=$(cat "$X/prop_persist.adb.tcp.port" 2>/dev/null)"; }
# NEMESIS unpacks the package here first and removes it after the postinstall hook,
# unless the hook rebooted the head unit (post.sh does): then nothing removes it
STAGE=$R/data/local/tmp/nemesis/stage/wireless.carplay.aa
stage() { rm -rf "$STAGE"; mkdir -p "$STAGE"; cp -R "$X/pkg/." "$STAGE/"; }
stage
cd "$X/pkg"; export LPATCH="$X/stub/lpatch_q"
ok=1
# set_props "k=v ...": persistent properties, as getprop reads them here
set_props() { for _kv in $1; do echo "${_kv#*=}" > "$X/prop_${_kv%%=*}"; done; }
if [ -n "$MOCK_FROM" ]; then
    set_props "$MOCK_FROM_PROPS"
    # the older version installed as NEMESIS installs it, then the update: NEMESIS stages
    # this version and runs the installed one's preuninstall before this one's hooks
    rm -rf "$STAGE"; mkdir -p "$STAGE"; cp -R "$X/from/pkg/." "$STAGE/"
    # post.sh ends in the head unit's reboot, which isn't in the sandbox
    (cd "$X/from/pkg" && hook scripts/pre.sh "$X/from-$REFUSED_N" > "$X/from-pre.log" 2>&1 \
        && hook scripts/post.sh "$X/from-$REFUSED_N" > "$X/from-post.log" 2>&1) || true
    if grep -q 'all parts installed' "$X/from-post.log" 2>/dev/null; then
        echo "OLDER VERSION INSTALL OK $(grep -o -E "(full|basic) mode[^)]*" "$X/from-post.log" | head -1)"
    else
        echo "OLDER VERSION INSTALL FAILED"; ok=0
    fi
    _cl=0; for _c in libcarplayev.so libcarplayidentity.so; do [ -e "$R/system/lib/$_c" ] && _cl=$((_cl + 1)); done
    echo "older version: carplay ev $(md5sum "$R/system/lib/libiap2session.so" 2>/dev/null | cut -c1-8), our libraries $_cl"
    stage
    if (cd "$X/from/pkg" && hook scripts/preun.sh "$X/from-$REFUSED_N" > "$X/from-preun.log" 2>&1); then
        echo "update: the older version's preuninstall ran"
    else
        echo "update: the older version's preuninstall failed"; ok=0
    fi
    : > "$X/pm.calls"
fi
set_props "$MOCK_PROPS"
if hook scripts/pre.sh > "$X/pre.log" 2>&1; then
    hook scripts/post.sh > "$X/post.log" 2>&1 || true
    if grep -q 'all parts installed' "$X/post.log"; then
        echo "INSTALL OK $(grep -o -E "(full|basic) mode[^)]*" "$X/post.log" | head -1)"
        # what the install left in /system, to compare two builds' installs (installed.md5)
        (cd "$R" && find system -type f -exec md5sum {} \; | sort -k2) > "$X/installed.md5"
        if [ -e "$STAGE" ]; then echo "NEMESIS stage left after the reboot: an uninstall would look like an update"; ok=0; fi
    else
        echo "INSTALL FAILED"; grep -i 'fail' "$X/post.log" | head; ok=0
        rm -rf "$STAGE"
        # what the failed install left behind, before the uninstall below; with
        # MOCK_FAIL_WRITE the failure is the test, and what the log says of it must be true
        (cd "$R" && find system -type f -exec md5sum {} \; | sort -k2) > "$X/failed.md5"
        if grep -q 'unit is back to stock' "$X/post.log"; then
            if diff "$X/before.md5" "$X/failed.md5" > "$X/failed.diff"; then
                echo "FAILED INSTALL UNDONE -> identical to stock"
                [ -s "$X/write.failed" ] && ok=1
            else
                echo "FAILED INSTALL: the log says back to stock, but /system differs:"
                sed -n 's/^> [^ ]*  /    /p' "$X/failed.diff"
            fi
        elif grep -q 'undo incomplete' "$X/post.log"; then
            echo "FAILED INSTALL NOT UNDONE, and the log says so"
            [ -s "$X/write.failed" ] && ok=1
        fi
        rm -f "$X/stub/cp"
    fi
    if [ "$MOCK_ADB_TCP" = 1 ]; then
        _a=$(adb_props); echo "adb after install: $_a"; [ "$_a" = "enable=0 port=5555" ] || ok=0
    fi
    [ "$MOCK_USB_DESCRIPTOR" = 1 ] && echo "usb drive after install: $(ls "$R/storage/usb0" | tr '\n' ' ')"
    _n=$(grep -c '^disable ' "$X/pm.calls" 2>/dev/null || true); echo "apps stopped for the swap: ${_n:-0}"
    _l=$(stopped_left); [ -z "$_l" ] || if [ "$MOCK_ANDROID_DOWN" = 1 ]; then echo "apps still stopped after install (Android down: started on the next run with Android up): $_l"; else echo "apps left stopped after install: $_l"; ok=0; fi
    # each Dalvik cache entry the install left must be the odex beside its APK
    _dc=""
    for _c in "$R"/data/dalvik-cache/system@app@*@classes.dex; do
        [ -f "$_c" ] || continue
        _n=${_c##*/system@app@}; _n=${_n%.apk@classes.dex}; _dc="$_dc $_n"
        cmp -s "$_c" "$R/system/app/$_n.odex" || { echo "dalvik cache for $_n differs from its odex"; ok=0; }
    done
    echo "dalvik cache after install:${_dc:- none}"
    # CarPlay EV routing: the EV session library and our two libraries, all or none
    _cs=$(md5sum "$R/system/lib/libiap2session.so" 2>/dev/null | cut -c1-8)
    _cl=0; for _c in libcarplayev.so libcarplayidentity.so; do [ -e "$R/system/lib/$_c" ] && _cl=$((_cl + 1)); done
    echo "carplay ev after install: libiap2session ${_cs:-missing}, our libraries $_cl"
    _ev8=$(echo "$IAP2_EV" | cut -c1-8)
    case "$_cs:$_cl" in
        "$_ev8:2") [ "$MOCK_NO_EV" = 1 ] && { echo "EVERGREEN-NO-EV but CarPlay EV installed"; ok=0; } ;;
        *:0) ;;
        *) echo "CarPlay EV half installed"; ok=0 ;;
    esac
    _was=$(grep ' system/lib/libiap2session.so$' "$X/before.md5" | cut -c1-8)
    case "$MOCK_EXPECT_CARPLAY_EV:$_cs:$_cl" in
        ":"*|"1:$_ev8:2"|"0:$_was:0") ;;
        *) echo "CarPlay EV routing not as expected (MOCK_EXPECT_CARPLAY_EV=$MOCK_EXPECT_CARPLAY_EV)"; ok=0 ;;
    esac
    # Android Auto's EV half: GPM and the AA library as the +ev lines' builds or the plain ones
    aa_kind() { # <file on the unit> <manifest kind> <name>
        _h=$(md5sum < "$1" 2>/dev/null | cut -c1-32)
        # a "code" line's md5 is the dex it builds; patches/universal/results gives the APK
        # that dex makes from a known stock APK
        _k=; [ ! -f "$X/pkg/patches/universal/results" ] ||
            _k=$(awk -v h="$_h" '$3 == h { print $2 }' "$X/pkg/patches/universal/results")
        if grep -q "^[^ ]*+ev $2 $3 [^ ]* $_h\$" "$X"/pkg/patches/*/manifest; then echo ev
        elif grep -q "^[^ +]* $2 $3 [^ ]* $_h\$" "$X"/pkg/patches/*/manifest; then echo plain
        else
            _r=other
            for _d in $_k; do
                if grep -q "^[^ ]*+ev code $3 [^ ]* $_d\$" "$X"/pkg/patches/*/manifest; then _r=ev; break; fi
                if grep -q "^[^ +]* code $3 [^ ]* $_d\$" "$X"/pkg/patches/*/manifest; then _r=plain; break; fi
            done
            echo $_r
        fi
    }
    _ag=$(aa_kind "$R/system/app/HKMC_GPM.apk" app HKMC_GPM)
    _al=$(aa_kind "$R/system/lib/libautoreceiver_infobank.so" file libautoreceiver_infobank.so)
    echo "aa ev after install: GPM $_ag, AA library $_al"
    case "$MOCK_EXPECT_AA_EV:$_ag:$_al" in
        ":"*|"1:ev:ev"|"0:plain:plain") ;;
        *) echo "Android Auto EV not as expected (MOCK_EXPECT_AA_EV=$MOCK_EXPECT_AA_EV)"; ok=0 ;;
    esac
    _IFS=$IFS; IFS=';'
    for _e in $MOCK_EXPECT_LOG; do
        grep -qF -- "$_e" "$X/pre.log" "$X/post.log" || { echo "not in the install's log: $_e"; ok=0; }
    done
    IFS=$_IFS
    # switches the owner set: two of ours, and a property that isn't one of our switches
    mkdir -p "$R/data/property"
    for _p in persist.eg.ar_hud persist.eg.aa_dpi persist.eg.other; do echo 1 > "$R/data/property/$_p"; done
    if [ "$MOCK_OWNER_WIFI" = 1 ]; then
        # what Tilepad / NEMESIS's WiFi button / stock settings leave after turning the client on
        cp "$X/pkg/comp/1_projection/files/permissions/android.hardware.wifi.xml" "$R/system/etc/permissions/" 2>/dev/null \
            || cp "$(find "$X/pkg" -name android.hardware.wifi.xml | head -1)" "$R/system/etc/permissions/"
        echo 3 > "$X/prop_persist.wifi.state"; echo 1 > "$X/set_wifi_on"
        echo "owner turned the Wi-Fi client on after the install"
    fi
    if [ "$MOCK_PP_SETTINGS" = 1 ]; then
        echo 0 > "$X/set_carplay_information"; echo 0 > "$X/set_phoneprojection_setting_enable_usb_cable"
        echo 1 > "$X/set_phoneprojection_setting_enable_wireless"
        echo "head unit rewrote its projection settings after the install (wired CarPlay off)"
    fi
    # the Android Auto app's saved Bluetooth address: the uninstall removes it when it turns the Android Auto
    # wireless feature off again, and keeps it on a unit that had the feature before the install
    _key=$R/data/data/com.google.android.projection.sink/shared_prefs/local_bt_addr.xml
    mkdir -p "${_key%/*}"; echo '<map><int name="key_index" value="700" /></map>' > "$_key"
    _aa=com.hkmc.software.connectivity.androidauto_wireless.xml
    if [ -f "$SRC/etc/permissions/$_aa" ] && ! grep -q "^-.*$_aa" "$SRC/onebin/$TD/featurexml.cfg" 2>/dev/null; then _keep=1; else _keep=0; fi
    [ "$MOCK_UPDATE" = 1 ] && stage
    hook scripts/preun.sh > "$X/preun.log" 2>&1 || true
    if [ -s "$X/write.failed" ] && grep -q 'unit is back to stock' "$X/post.log"; then
        # the failed install was undone already (feature off, no reboot in between): nothing for the uninstall to do
        echo "Android Auto's saved Bluetooth address after uninstall (failed install, undone before): $([ -f "$_key" ] && echo kept || echo removed)"
    elif ! grep -q '^aa_bt_key_reset()' "$X/pkg/scripts/common.sh"; then
        # a package from before the reset (an older release): its uninstall never touches the file
        echo "Android Auto's saved Bluetooth address after uninstall: not checked (this package's uninstall has no reset)"
    elif [ $_keep = 1 ]; then
        echo "Android Auto's saved Bluetooth address after uninstall (feature was on before the install): $([ -f "$_key" ] && echo kept || echo removed)"
        [ -f "$_key" ] || ok=0
    else
        echo "Android Auto's saved Bluetooth address after uninstall (feature turned on by the install): $([ -f "$_key" ] && echo kept || echo removed)"
        [ ! -f "$_key" ] && grep -q "^removed the Android Auto app's saved Bluetooth address" "$X/preun.log" || ok=0
    fi
    # the switches stay for an update; an uninstall removes ours
    _props=$(ls "$R/data/property" | tr '\n' ' ')
    echo "switch files after uninstall: ${_props:-none}"
    if [ "$MOCK_UPDATE" = 1 ]; then
        [ "$_props" = "persist.eg.aa_dpi persist.eg.ar_hud persist.eg.other " ] || ok=0
    else
        [ "$_props" = "persist.eg.other " ] || ok=0
    fi
    (cd "$R" && find system -type f -exec md5sum {} \; | sort -k2) > "$X/after.md5"
    if [ "$MOCK_OWNER_WIFI" = 1 ]; then
        _w=$(grep -c 'etc/permissions/android.hardware.wifi.xml$' "$X/after.md5" || true)
        echo "owner's Wi-Fi client after uninstall: xml=$_w wifi_on=$(cat "$X/set_wifi_on" 2>/dev/null) persist.wifi.state=$(cat "$X/prop_persist.wifi.state" 2>/dev/null)"
        [ "$_w" = 1 ] && [ "$(cat "$X/set_wifi_on" 2>/dev/null)" = 1 ] && [ "$(cat "$X/prop_persist.wifi.state")" = 3 ] || ok=0
        # the rest must be stock: compare without the owner's file
        grep -v 'etc/permissions/android.hardware.wifi.xml$' "$X/after.md5" > "$X/after.tmp" && mv "$X/after.tmp" "$X/after.md5"
        grep -v 'etc/permissions/android.hardware.wifi.xml$' "$X/before.md5" > "$X/before.tmp" && mv "$X/before.tmp" "$X/before.md5"
    fi
    if [ "$MOCK_PP_SETTINGS" = 1 ]; then
        _p="carplay_information=$(cat "$X/set_carplay_information" 2>/dev/null || echo unset)"
        _p="$_p usb_cable=$(cat "$X/set_phoneprojection_setting_enable_usb_cable" 2>/dev/null || echo unset)"
        _p="$_p wireless=$(cat "$X/set_phoneprojection_setting_enable_wireless" 2>/dev/null || echo unset)"
        if [ "$MOCK_UPDATE" = 1 ]; then
            echo "projection settings after the update's uninstall half: $_p"; [ "$_p" = "carplay_information=0 usb_cable=0 wireless=1" ] || ok=0
        elif [ "$MOCK_ANDROID_DOWN" = 1 ]; then
            echo "projection settings after uninstall (Android down: not readable at install, left as they are): $_p"
        else
            echo "projection settings after uninstall: $_p"; [ "$_p" = "carplay_information=1 usb_cable=unset wireless=unset" ] || ok=0
        fi
    fi
    if [ "$MOCK_ADB_TCP" = 1 ]; then
        _a=$(adb_props)
        if [ "$MOCK_UPDATE" = 1 ]; then
            echo "adb after the update's uninstall half: $_a"; [ "$_a" = "enable=0 port=5555" ] || ok=0
            [ -s "$R/data/nemesis/wireless.carplay.aa.adb" ] || { echo "the ADB record must stay for the new version"; ok=0; }
        else
            echo "adb after uninstall: $_a"; [ "$_a" = "enable=1 port=" ] || ok=0
        fi
    fi
    _l=$(stopped_left); [ -z "$_l" ] || if [ "$MOCK_ANDROID_DOWN" = 1 ]; then echo "apps still stopped after uninstall (Android down: started on the next run with Android up): $_l"; else echo "apps left stopped after uninstall: $_l"; ok=0; fi
    # shellcheck disable=SC2010 # file names the mock made
    _left=$(ls "$R/data/dalvik-cache" | grep '^system@app@' | tr '\n' ' ')
    [ -z "$_left" ] || { echo "dalvik cache left after uninstall: $_left"; ok=0; }
    # NEMESIS Manager's status line under "Installing..." (`nemesis ui status`), cut at 40 characters there
    _ui=$(grep -c '^ui status ' "$X/nemesis.calls" 2>/dev/null) || true
    _long=$(grep '^ui status ' "$X/nemesis.calls" 2>/dev/null | cut -c11- | awk 'length > 40' | head -3)
    if ! grep -q '^ui_status()' "$X/pkg/scripts/common.sh"; then
        # a package from before the status lines (an older release)
        echo "status lines for NEMESIS Manager: not checked (this package shows none)"
    else
        echo "status lines for NEMESIS Manager: ${_ui:-0}"
        [ "${_ui:-0}" -gt 0 ] || { echo "no status line was shown during the install"; ok=0; }
        [ -z "$_long" ] || { echo "status lines over 40 characters: $_long"; ok=0; }
    fi
    if diff -q "$X/before.md5" "$X/after.md5" > /dev/null; then
        echo "UNINSTALL -> identical to stock"
    else
        echo "UNINSTALL left differences"; ok=0
    fi
else
    echo "PREINSTALL REFUSED"; grep -h -E 'FAIL|basic mode' "$X/pre.log" | head -5; ok=0
fi
for _l in "$X/from-$REFUSED_N" "$REFUSED"; do
    [ -s "$_l" ] || continue
    echo "toolbox: $(wc -l < "$_l" | tr -d ' ') call(s) the head unit's toolbox refuses or lacks (${_l##*/}):"
    sed 's/^/    /' "$_l"; ok=0
done
echo "toolbox: $([ "$MOCK_TOOLBOX" = host ] && echo "the host's programs (MOCK_TOOLBOX=host)" || echo "the head unit's (stand-ins)")"
echo "shell $SH, nemesis ${MOCK_NEMESIS:-before 1.15}, android $([ "$MOCK_ANDROID_DOWN" = 1 ] && echo down || echo up)"
echo "sandbox (logs: pre.log post.log preun.log${MOCK_FROM:+, from-*.log}): $X"
[ $ok = 1 ]
