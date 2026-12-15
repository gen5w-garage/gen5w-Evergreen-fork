#!/bin/sh
# Host tests for TurnFormat (roundabout icons by angle and their memory, the
# no-spinner fallback and forks),
# LaneLogger (the density override),
# MediaResume (when a press of MEDIA_PLAY follows a dropped session),
# TbtReplayTest (virtual-time roundabout replay),
# ConnectivityKey (when the custom key's pop-over is closed), AaLink (the
# connection timing: GPM's own values unless persist.eg.aa_link is 1), and
# SwitchesOffReplayTest (recorded drives in test/fixtures replayed through TurnFormat
# and LaneLogger by DriveReplayTest's harness, with every switch unset: GPM's own
# frames, nothing of ours). Runs on the
# JVM with android-19 plus small android.os shims (test/shim) and the
# stubs; nothing is written to the repo. Then the smali edits
# (test/patch_smali_test.py).
#   sh src/hud/gpm/test/run.sh
set -e
cd "$(dirname "$0")/.."
: "${ANDROID_HOME:?set ANDROID_HOME (an SDK with platforms/android-19)}"
AJAR=$ANDROID_HOME/platforms/android-19/android.jar
OUT=$(mktemp -d)
trap 'rm -rf "$OUT"' EXIT
javac -nowarn -d "$OUT" -cp "$AJAR" \
    test/shim/android/os/Handler.java test/shim/android/os/Message.java \
    test/shim/android/os/SystemClock.java test/shim/android/os/SystemProperties.java \
    test/shim/android/os/Looper.java \
    test/shim/com/google/android/projection/protocol/SensorSource.java \
    stubs/com/hkmc/cluster/NavigationCluster.java \
    stubs/com/google/android/projection/service/GalConnectionSession.java \
    stubs/com/google/android/projection/sink/d/d.java \
    src/com/google/android/projection/sink/navigation/TurnFormat.java \
    src/com/google/android/projection/sink/navigation/LaneLogger.java \
    src/com/google/android/projection/sink/navigation/MediaResume.java \
    src/com/google/android/projection/sink/navigation/ConnectivityKey.java \
    src/com/google/android/projection/sink/navigation/AaLink.java \
    test/TurnFormatTest.java test/LaneLoggerTest.java test/MediaResumeTest.java \
    test/TbtReplayTest.java test/ConnectivityKeyTest.java test/AaLinkTest.java \
    test/DriveReplayTest.java \
    test/SwitchesOffReplayTest.java
java -cp "$OUT:$AJAR" TurnFormatTest
java -cp "$OUT:$AJAR" LaneLoggerTest
java -cp "$OUT:$AJAR" MediaResumeTest
java -cp "$OUT:$AJAR" TbtReplayTest
java -cp "$OUT:$AJAR" com.google.android.projection.sink.navigation.ConnectivityKeyTest
java -cp "$OUT:$AJAR" com.google.android.projection.sink.navigation.AaLinkTest
java -cp "$OUT:$AJAR" SwitchesOffReplayTest test/fixtures
"${PYTHON:-python3}" test/patch_smali_test.py
