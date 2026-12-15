#!/bin/sh
# Rebuild the HUD turn-by-turn apps from the 260903 stock files and our
# sources, and check them against the committed patches:
#   GPM and navigation (universal, keyed to the code in the stock .odex):
#     patches/universal/HKMC_GPM.tbt.b0a8811e.lpd, HKMC_Navi_ExSL.tbt.16e7883d.lpd
#   EV GPM (universal, the same code key): patches/universal/HKMC_GPM.ev.b0a8811e.lpd
# For each: the dex md5 (universal/manifest, the set's code lines, the .lpd
# header), the APK md5 on this stock APK (universal/results; the set's +ev
# line), the .lpd bytes (reported only: they vary by platform), and a smali
# diff against the committed build.
# See notes/hud-build.md.
#
# usage: src/hud/build.sh <stock dir> <work dir>
#   <stock dir>  HKMC_GPM.apk/.odex and HKMC_Navi_ExSL.apk/.odex of the 260903
#                set (patches/neev23_260903/stock), directly or in app/
#   <work dir>   outside the repo; it holds decompiled app trees, so it must
#                never be committed or shared. Results go to <work dir>/out.
# environment:
#   ANDROID_HOME  SDK with platforms/android-19 and build-tools/34.0.0
#   SMALI_JAR, BAKSMALI_JAR  smali/baksmali 2.5.2 (default: Ubuntu's
#                 libsmali-java, /usr/share/java/{smali,baksmali}.jar)
#   LPATCH        host lpatch (default tools/lpatch/lpatch-host,
#                 cc -DHOST -O2 -o tools/lpatch/lpatch-host tools/lpatch/lpatch.c)
#   PYTHON        python3 with bsdiff4 (tools/requirements.txt); default python3
#   BASE_REV      commit whose universal builds are the base (default 34c338d,
#                 beta/1.5 with the cluster cards)
set -eu

die() { echo "build.sh: $*" >&2; exit 1; }

[ $# -eq 2 ] || die "usage: src/hud/build.sh <stock dir> <work dir>"
ROOT=$(cd "$(dirname "$0")/../.." && pwd)
HUD=$ROOT/src/hud
SET=$ROOT/patches/neev23_260903
UNI=$ROOT/patches/universal
STOCK=$(cd "$1" && pwd)
case "$2" in /*) WORK=$2 ;; *) WORK=$PWD/$2 ;; esac
case "$WORK/" in "$ROOT"/*) die "<work dir> must be outside the repo" ;; esac
mkdir -p "$WORK"
WORK=$(cd "$WORK" && pwd)
case "$WORK/" in "$ROOT"/*) die "<work dir> must be outside the repo" ;; esac

: "${ANDROID_HOME:?set ANDROID_HOME}"
SMALI_JAR=${SMALI_JAR:-/usr/share/java/smali.jar}
BAKSMALI_JAR=${BAKSMALI_JAR:-/usr/share/java/baksmali.jar}
LPATCH=${LPATCH:-$ROOT/tools/lpatch/lpatch-host}
PYTHON=${PYTHON:-python3}
BASE_REV=${BASE_REV:-34c338d}
AJAR=$ANDROID_HOME/platforms/android-19/android.jar
D8=$ANDROID_HOME/build-tools/34.0.0/d8
[ -f "$AJAR" ] || die "missing $AJAR"
[ -x "$D8" ] || die "missing $D8"
[ -f "$SMALI_JAR" ] || die "missing $SMALI_JAR (smali 2.5.2; set SMALI_JAR)"
[ -f "$BAKSMALI_JAR" ] || die "missing $BAKSMALI_JAR (baksmali 2.5.2; set BAKSMALI_JAR)"
[ -x "$LPATCH" ] || die "missing $LPATCH (see the header of this script)"
"$PYTHON" -c 'import bsdiff4' 2>/dev/null ||
    die "$PYTHON lacks bsdiff4: pip install --require-hashes -r tools/requirements.txt"

# The code inside each stock .odex (the universal key) and the turn-by-turn dex
# the universal patch made from it at BASE_REV, before the HUD work.
CODE_GPM=b0a8811e819ffa2cdb87a2dbc54905ec
CODE_NAVI=16e7883de1f5382e086cadca85f73800
BASE_GPM=23c0fa695e118afe11bd46266bf4291e
BASE_NAVI=668e53833f81ef72f98bbc6fe7b237be

. "$HUD/steps.sh"
lpd_target_md5() { "$PYTHON" -c 'import sys; print(open(sys.argv[1], "rb").read(44)[28:].hex())' "$1"; }

stock_file() {
    if [ -f "$STOCK/app/$1" ]; then f=$STOCK/app/$1
    elif [ -f "$STOCK/$1" ]; then f=$STOCK/$1
    else die "no $1 in $STOCK"; fi
    want=$(awk -v n="$1" '$1 == n { print $2 }' "$SET/stock")
    [ "$(md5 "$f")" = "$want" ] || die "$f is not the stock file this set needs ($want)"
    echo "$f"
}

GPM_APK=$(stock_file HKMC_GPM.apk)
GPM_ODEX=$(stock_file HKMC_GPM.odex)
NAVI_APK=$(stock_file HKMC_Navi_ExSL.apk)
NAVI_ODEX=$(stock_file HKMC_Navi_ExSL.odex)

OUT=$WORK/out
rm -rf "${WORK:?}/base" "${WORK:?}/java" "${WORK:?}/bin" "${WORK:?}/cmp" "$OUT"
mkdir -p "$WORK/base" "$WORK/java" "$WORK/bin" "$WORK/cmp" "$OUT"
# ev/gpm-ev/build.sh calls baksmali from PATH.
printf '#!/bin/sh\nexec java -jar "%s" "$@"\n' "$BAKSMALI_JAR" > "$WORK/bin/baksmali"
chmod +x "$WORK/bin/baksmali"

# 1. Base: the code in each stock .odex, and the BASE_REV universal build made
# from it, as smali.
code_dex "$GPM_ODEX" "$CODE_GPM" "$WORK/base/HKMC_GPM.code.dex"
code_dex "$NAVI_ODEX" "$CODE_NAVI" "$WORK/base/HKMC_Navi_ExSL.code.dex"
base_tree() { # <app> <code md5> <base md5> <tree>
    p=patches/universal/$1.tbt.$(echo "$2" | cut -c1-8).lpd
    git -C "$ROOT" show "$BASE_REV:$p" > "$WORK/base/$1.base.lpd"
    "$LPATCH" delta "$WORK/base/$1.base.lpd" "$WORK/base/$1.code.dex" "$WORK/base/$1.base.dex" > /dev/null ||
        die "$p at $BASE_REV does not rebuild from the stock code"
    [ "$(md5 "$WORK/base/$1.base.dex")" = "$3" ] || die "$p at $BASE_REV is not the expected base"
    disassemble "$WORK/base/$1.base.dex" "$4"
}
base_tree HKMC_GPM "$CODE_GPM" "$BASE_GPM" "$WORK/gpm-base-smali"
base_tree HKMC_Navi_ExSL "$CODE_NAVI" "$BASE_NAVI" "$WORK/navi-base-smali"

# 2. Our Java, compiled against android-19 and the stubs (never dexed).
compile gpm
compile navi

# 3. Our smali edits on the base trees, plus the compiled classes.
"$PYTHON" "$HUD/patch_hud_smali.py" gpm "$WORK/gpm-base-smali" "$WORK/java/gpm/smali" "$WORK/gpm-tbt-smali"
"$PYTHON" "$HUD/patch_hud_smali.py" navi "$WORK/navi-base-smali" "$WORK/java/navi/smali" "$WORK/navi-tbt-smali"
assemble "$WORK/gpm-tbt-smali" "$OUT/HKMC_GPM.tbt.dex"
assemble "$WORK/navi-tbt-smali" "$OUT/HKMC_Navi_ExSL.tbt.dex"

# 4. EV: the turn-by-turn tree plus the EV build, unchanged (notes/ev-features.md).
# patch_gpm_smali.py writes ev/build/gpm-smali (git-ignored); move it out.
PATH="$WORK/bin:$PATH" ANDROID_HOME="$ANDROID_HOME" sh "$ROOT/ev/gpm-ev/build.sh"
"$PYTHON" "$ROOT/ev/tools/patch_gpm_smali.py" "$WORK/gpm-tbt-smali"
rm -rf "$WORK/gpm-ev-smali"
mv "$ROOT/ev/build/gpm-smali" "$WORK/gpm-ev-smali"
rmdir "$ROOT/ev/build" 2> /dev/null || true
# Every name the EV build sends still goes through NameLines (two lines at most).
"$PYTHON" "$HUD/patch_hud_smali.py" check-names "$WORK/gpm-ev-smali"
assemble "$WORK/gpm-ev-smali" "$OUT/HKMC_GPM.ev.dex"

# 5. APKs and deltas, compared with the committed patches. A difference leaves
# $WORK/cmp/FAILED (the checks run in command substitutions).
same() { # <got> <committed>
    if [ "$1" = "$2" ]; then echo same; else : > "$WORK/cmp/FAILED"; echo "DIFFERS (committed $2)"; fi
}
# The .lpd bytes: bsdiff's output differs between platforms (Ubuntu 24.04's
# Python 3.12 doesn't give the committed deltas back either), so a delta that
# differs only in its bytes, giving the same dex, is reported but not a failure.
lpd_cmp() { # <got> <committed> <dex md5> <committed dex md5>
    if cmp -s "$1" "$2"; then echo same
    elif [ "$3" = "$4" ]; then echo "bytes differ, same dex"
    else : > "$WORK/cmp/FAILED"; echo DIFFERS; fi
}
smali_diff() { # <name> <committed dex>
    rm -rf "$WORK/cmp/$1"
    baksmali d --api 18 "$2" -o "$WORK/cmp/$1/committed"
    baksmali d --api 18 "$OUT/$1.dex" -o "$WORK/cmp/$1/rebuilt"
    if (cd "$WORK/cmp/$1" && diff -r committed rebuilt > "../$1.smali.diff"); then
        rm -f "$WORK/cmp/$1.smali.diff"; echo same
    else
        : > "$WORK/cmp/FAILED"; echo "DIFFERS ($WORK/cmp/$1.smali.diff)"
    fi
}
universal() { # <app> <stock apk> <code md5>
    n=$1.tbt k=$(echo "$3" | cut -c1-8)
    lpd=$UNI/$n.$k.lpd
    "$LPATCH" zipadd "$2" "$OUT/$n.dex" "$OUT/$n.apk" > /dev/null
    "$PYTHON" "$ROOT/tools/mkdelta.py" "$WORK/base/$1.code.dex" "$OUT/$n.dex" "$OUT/$n.$k.lpd" > /dev/null
    dex=$(md5 "$OUT/$n.dex") apk=$(md5 "$OUT/$n.apk") sapk=$(md5 "$2")
    m_uni=$(awk -v p="universal/$n.$k.lpd" '$2 == "app" && $5 == p { print $6 }' "$UNI/manifest")
    m_set=$(awk -v p="universal/$n.$k.lpd" '$2 == "code" && $4 == p { print $5 }' "$SET/manifest")
    m_res=$(awk -v s="$sapk" -v d="$dex" '$1 == s && $2 == d { print $3 }' "$UNI/results")
    "$LPATCH" delta "$lpd" "$WORK/base/$1.code.dex" "$WORK/base/$n.committed.dex" > /dev/null
    echo "$n: dex $dex $(same "$dex" "$(lpd_target_md5 "$lpd")")"
    echo "  universal/manifest $(same "$dex" "$m_uni"), neev23_260903 code line $(same "$dex" "$m_set")"
    echo "  apk on stock $(echo "$sapk" | cut -c1-8): $apk, universal/results $(same "$apk" "$m_res")"
    echo "  lpd $(lpd_cmp "$OUT/$n.$k.lpd" "$lpd" "$dex" "$(lpd_target_md5 "$lpd")"), smali $(smali_diff "$n" "$WORK/base/$n.committed.dex")"
}
ev() { # the EV GPM, a universal build on the same code key (its own set lines, no universal/manifest line)
    n=HKMC_GPM.ev k=$(echo "$CODE_GPM" | cut -c1-8)
    lpd=$UNI/$n.$k.lpd
    "$LPATCH" zipadd "$GPM_APK" "$OUT/$n.dex" "$OUT/$n.apk" > /dev/null
    "$PYTHON" "$ROOT/tools/mkdelta.py" "$WORK/base/HKMC_GPM.code.dex" "$OUT/$n.dex" "$OUT/$n.$k.lpd" > /dev/null
    dex=$(md5 "$OUT/$n.dex") apk=$(md5 "$OUT/$n.apk") sapk=$(md5 "$GPM_APK")
    m_set=$(awk -v p="universal/$n.$k.lpd" '$1 == "2_tbt+ev" && $2 == "code" && $4 == p { print $5 }' "$SET/manifest")
    m_res=$(awk -v s="$sapk" -v d="$dex" '$1 == s && $2 == d { print $3 }' "$UNI/results")
    "$LPATCH" delta "$lpd" "$WORK/base/HKMC_GPM.code.dex" "$WORK/base/$n.committed.dex" > /dev/null
    echo "$n: dex $dex $(same "$dex" "$(lpd_target_md5 "$lpd")")"
    echo "  neev23_260903 +ev code line $(same "$dex" "$m_set")"
    echo "  apk on stock $(echo "$sapk" | cut -c1-8): $apk, universal/results $(same "$apk" "$m_res")"
    echo "  lpd $(lpd_cmp "$OUT/$n.$k.lpd" "$lpd" "$dex" "$(lpd_target_md5 "$lpd")"), smali $(smali_diff "$n" "$WORK/base/$n.committed.dex")"
}
echo
universal HKMC_GPM "$GPM_APK" "$CODE_GPM"
ev
universal HKMC_Navi_ExSL "$NAVI_APK" "$CODE_NAVI"
[ -e "$WORK/cmp/FAILED" ] && exit 1
echo "all match the committed patches (results in $OUT)"
