#!/bin/sh
# Host tests for TurnFormat (roundabout icons by angle and their memory, the
# no-spinner fallback, the AR HUD format and forks, and smooth distance),
# LaneLogger (switches, the density override, the log and its names),
# MediaResume (when a press of MEDIA_PLAY follows a dropped session),
# TbtReplayTest (virtual-time countdown and lane-box replay), AaState,
# ConnectivityKey (when the custom key's pop-over is closed), AaLink (the
# connection timing: GPM's own values unless persist.eg.aa_link is 1), AaHevc (H.265
# offered only with persist.eg.aa_hevc 1 at GPM's start, the H.265 library and a passed decoder
# test; why not, otherwise), NameProbe
# (the parked name probe's values and the names it takes over; NameLines, at most
# two lines in every name), and DriveReplayTest
# (recorded drives in test/fixtures replayed through TurnFormat and LaneLogger:
# the turn display, its lanes and the lane box), ClusterBudgetTest (the sends to
# the cluster through those drives, by kind, against the build before the lane box
# sequence, and no repeats but keep-alives), SwitchesOffReplayTest (those drives
# with every switch unset: GPM's own frames, nothing of ours) and PerfBudgetTest (allocation and time
# of the lane box rebuild, the verdict and the bar). Runs on the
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
    src/com/google/android/projection/sink/navigation/AaState.java \
    src/com/google/android/projection/sink/navigation/ConnectivityKey.java \
    src/com/google/android/projection/sink/navigation/AaLink.java \
    src/com/google/android/projection/sink/navigation/AaHevc.java \
    src/com/google/android/projection/sink/navigation/NameProbe.java \
    src/com/google/android/projection/sink/navigation/NameLines.java \
    test/TurnFormatTest.java test/LaneLoggerTest.java test/MediaResumeTest.java \
    test/TbtReplayTest.java test/AaStateTest.java test/ConnectivityKeyTest.java test/AaLinkTest.java \
    test/AaHevcTest.java \
    test/DriveReplayTest.java \
    test/ClusterBudgetTest.java test/SwitchesOffReplayTest.java test/PerfBudgetTest.java test/NameProbeTest.java
java -cp "$OUT:$AJAR" TurnFormatTest
java -cp "$OUT:$AJAR" LaneLoggerTest
java -cp "$OUT:$AJAR" MediaResumeTest
java -cp "$OUT:$AJAR" com.google.android.projection.sink.navigation.AaStateTest
java -cp "$OUT:$AJAR" TbtReplayTest
java -cp "$OUT:$AJAR" com.google.android.projection.sink.navigation.ConnectivityKeyTest
java -cp "$OUT:$AJAR" com.google.android.projection.sink.navigation.NameProbeTest
java -cp "$OUT:$AJAR" com.google.android.projection.sink.navigation.AaLinkTest
java -cp "$OUT:$AJAR" com.google.android.projection.sink.navigation.AaHevcTest
java -cp "$OUT:$AJAR" DriveReplayTest test/fixtures
java -cp "$OUT:$AJAR" ClusterBudgetTest test/fixtures
java -cp "$OUT:$AJAR" SwitchesOffReplayTest test/fixtures
# C1 only (no escape analysis or dead-allocation removal): what the code allocates is what is
# counted, as on the head unit's Dalvik
java -XX:TieredStopAtLevel=1 -cp "$OUT:$AJAR" PerfBudgetTest test/fixtures
"${PYTHON:-python3}" test/patch_smali_test.py
