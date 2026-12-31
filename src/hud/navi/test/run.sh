#!/bin/sh
# Host test for the navigation app's LaneLogger: its switches, its log and the driver-assist
# feed's tap. Runs on the JVM with android-19, GPM's android.os shims (src/hud/gpm/test/shim),
# the NaviConfig stub and a stand-in cluster sender (test/shim, the hook's call order); nothing is written to the repo. Then the tap's caller-thread path is
# checked to allocate nothing (javap, and NaviPerfTest over 100,000 calls on the JVM), and its
# smali hooks (test/patch_smali_test.py).
#   sh src/hud/navi/test/run.sh
set -e
cd "$(dirname "$0")/.."
: "${ANDROID_HOME:?set ANDROID_HOME (an SDK with platforms/android-19)}"
AJAR=$ANDROID_HOME/platforms/android-19/android.jar
SHIM=../gpm/test/shim/android/os
OUT=$(mktemp -d)
trap 'rm -rf "$OUT"' EXIT
javac -nowarn -d "$OUT" -cp "$AJAR" \
    $SHIM/SystemClock.java $SHIM/SystemProperties.java \
    stubs/com/mnsoft/navi/util/NaviConfig.java \
    test/shim/com/mnsoft/navi/d/a.java \
    src/com/mnsoft/navi/d/LaneLogger.java \
    test/NaviLoggerTest.java test/NaviPerfTest.java
java -cp "$OUT:$AJAR" NaviLoggerTest
# C1 only (no escape analysis or dead-allocation removal): what the code allocates is what is
# counted, as on the head unit's Dalvik
java -XX:TieredStopAtLevel=1 -cp "$OUT:$AJAR" NaviPerfTest
javap -c -p -classpath "$OUT" com.mnsoft.navi.d.LaneLogger > "$OUT/LaneLogger.javap"
"${PYTHON:-python3}" test/adas_alloc_check.py "$OUT/LaneLogger.javap"
"${PYTHON:-python3}" test/patch_smali_test.py
