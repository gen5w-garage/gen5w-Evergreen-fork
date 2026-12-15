#!/bin/sh
# Host test for the navigation app's LaneLogger: its switches.
# Runs on the JVM with android-19, GPM's android.os shims (src/hud/gpm/test/shim),
# the NaviConfig stub and a stand-in cluster sender (test/shim, the hook's call order); nothing is written to the repo. Then its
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
    test/NaviLoggerTest.java
java -cp "$OUT:$AJAR" NaviLoggerTest
"${PYTHON:-python3}" test/patch_smali_test.py
