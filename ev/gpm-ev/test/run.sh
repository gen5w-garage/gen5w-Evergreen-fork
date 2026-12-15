#!/bin/sh
# Host tests: the preconditioning logic (NavProto + PrecondCore with a fake
# vehicle and journal, plain JVM), the EV log row (EvDriveLog, SenderRowTest;
# android.jar plus small Log/SystemClock shims in test/shim), the EV log
# aggregation, folder cap and buffered writer (EvLogTest), and the 4.1/8.1
# capacity scaling (ScaleTest), the transaction lookup by name (TxTest),
# the battery % curve and fuel data (EvMapsSocTest), and the replies to the
# body control service's calls (BcmReplyTest, with the Binder and Parcel of
# test/shim-binder).
#   sh gpm-ev/test/run.sh          (VERBOSE=1 to see the EvPrecond log lines)
set -e
cd "$(dirname "$0")/.."
PKG=com/google/android/projection/protocol
OUT=build/test-classes
rm -rf "$OUT"
mkdir -p "$OUT"
javac -nowarn -d "$OUT" \
    src/$PKG/NavProto.java src/$PKG/PrecondCore.java src/$PKG/NextCharge.java test/PrecondTest.java
java -cp "$OUT" com.google.android.projection.protocol.PrecondTest

# EvDriveLog rows on the JVM (car services absent -> all unknown), EvRowAgg
# and EvLogger, and the charge curve/table capacity scaling (scaleTemplate)
[ -z "$ANDROID_HOME" ] && . "$HOME/tools/env.sh"
SOUT=build/test-sender
rm -rf "$SOUT"
mkdir -p "$SOUT"
javac -nowarn -d "$SOUT" -cp "$ANDROID_HOME/platforms/android-19/android.jar" \
    test/shim/android/util/Log.java test/shim/android/util/Base64.java \
    test/shim/android/os/SystemClock.java \
    src/$PKG/EvModelSender.java src/$PKG/EvModelTemplate.java src/$PKG/EvBatteryCurve.java \
    src/$PKG/EvLogger.java src/$PKG/EvCar.java src/$PKG/EvDriveLog.java src/$PKG/EvRowAgg.java \
    src/$PKG/NavProto.java src/$PKG/PrecondCore.java src/$PKG/NextCharge.java src/$PKG/Precond.java \
    stubs/$PKG/SensorSource.java stubs/com/hkmc/cluster/NavigationCluster.java \
    stubs/com/hkmc/cluster/NavigationClusterListener.java test/SenderRowTest.java \
    test/ScaleTest.java test/EvLogTest.java test/TxTest.java test/EvMapsSocTest.java \
    test/fake/com/hkmc/hev/IHEVService.java
java -cp "$SOUT:$ANDROID_HOME/platforms/android-19/android.jar" \
    com.google.android.projection.protocol.SenderRowTest
java -cp "$SOUT:$ANDROID_HOME/platforms/android-19/android.jar" \
    com.google.android.projection.protocol.EvLogTest
java -cp "$SOUT:$ANDROID_HOME/platforms/android-19/android.jar" \
    com.google.android.projection.protocol.ScaleTest
java -cp "$SOUT:$ANDROID_HOME/platforms/android-19/android.jar" \
    com.google.android.projection.protocol.TxTest
java -cp "$SOUT:$ANDROID_HOME/platforms/android-19/android.jar" \
    com.google.android.projection.protocol.EvMapsSocTest

# On its own: test/shim-binder's Binder and Parcel come before android.jar's
BOUT=build/test-binder
rm -rf "$BOUT"
mkdir -p "$BOUT"
javac -nowarn -d "$BOUT" -cp "$ANDROID_HOME/platforms/android-19/android.jar" \
    test/shim-binder/android/os/Parcel.java test/shim-binder/android/os/Binder.java \
    test/fake/com/hkmc/bcm/IBCMListener.java
javac -nowarn -d "$BOUT" -cp "$BOUT:$SOUT:$ANDROID_HOME/platforms/android-19/android.jar" \
    test/BcmReplyTest.java
java -cp "$BOUT:$SOUT:$ANDROID_HOME/platforms/android-19/android.jar" \
    com.google.android.projection.protocol.BcmReplyTest
