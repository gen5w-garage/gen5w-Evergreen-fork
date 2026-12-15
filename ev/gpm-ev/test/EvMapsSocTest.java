package com.google.android.projection.protocol;

import java.io.File;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.file.Files;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.List;

/**
 * Host unit tests for Sensor 26 (EV battery % curve), Sensor 6 (FuelData),
 * pre-first-read behavior, non-finite rejection, and Sensor 5 odometer absence.
 */
public final class EvMapsSocTest {
    private static final class RecordingSource extends SensorSource {
        final List<byte[]> rawMessages = new ArrayList<byte[]>();
        int fuelCalls;
        boolean lastHasPercent;
        int lastPercent;
        boolean lastHasRange;
        int lastRangeKm;
        boolean lastHasLowWarning;
        boolean lastLowWarning;

        @Override
        public int sendRawMessage(byte[] msg) {
            rawMessages.add(msg);
            return 0;
        }

        @Override
        public int reportFuelData(boolean hasPercent, int percent,
                boolean hasRange, int rangeKm,
                boolean hasLowWarning, boolean lowWarning) {
            fuelCalls++;
            lastHasPercent = hasPercent;
            lastPercent = percent;
            lastHasRange = hasRange;
            lastRangeKm = rangeKm;
            lastHasLowWarning = hasLowWarning;
            lastLowWarning = lowWarning;
            return 0;
        }
    }

    private static final class CurvePoint {
        final float raw;
        final float shown;

        CurvePoint(float raw, float shown) {
            this.raw = raw;
            this.shown = shown;
        }
    }

    private static void check(boolean cond, String msg) {
        if (!cond) {
            throw new AssertionError(msg);
        }
    }

    /** Strictly parse an AA 0x8003 SensorBatch Sensor 26 frame into (raw, shown) points. */
    private static List<CurvePoint> parseSensor26Frame(byte[] b) {
        check(b != null && b.length >= 6, "frame too short");
        check((b[0] & 0xff) == 0x80 && (b[1] & 0xff) == 0x03, "expected 0x8003 header");
        int p = 2;
        // Field 26, length-delimited: tag = (26 << 3) | 2 = 0xd2 0x01
        check((b[p++] & 0xff) == 0xd2 && (b[p++] & 0xff) == 0x01, "expected field 26 tag");
        int[] outerLen = readVarint(b, p);
        p = outerLen[1];
        int outerEnd = p + outerLen[0];
        check(outerEnd == b.length, "outer length mismatch");

        // Inner EvBatteryCurve: field 1, length-delimited (tag 0x0a)
        check((b[p++] & 0xff) == 0x0a, "expected curve field 1 tag");
        int[] listLen = readVarint(b, p);
        p = listLen[1];
        check(p + listLen[0] == outerEnd, "list length mismatch");

        List<CurvePoint> pts = new ArrayList<CurvePoint>();
        while (p < outerEnd) {
            check((b[p++] & 0xff) == 0x22, "expected point tag 0x22");
            int[] itemLen = readVarint(b, p);
            p = itemLen[1];
            int itemEnd = p + itemLen[0];
            check(itemEnd <= outerEnd, "item length overflow");
            float raw = Float.NaN;
            float shown = Float.NaN;
            while (p < itemEnd) {
                int tag = b[p++] & 0xff;
                if (tag == 0x1d) {
                    raw = readFloatLe(b, p);
                    p += 4;
                } else if (tag == 0x25) {
                    shown = readFloatLe(b, p);
                    p += 4;
                } else {
                    throw new AssertionError("unexpected point tag: 0x" + Integer.toHexString(tag));
                }
            }
            check(p == itemEnd, "point boundary mismatch");
            pts.add(new CurvePoint(raw, shown));
        }
        assertValidPoints(pts);
        return pts;
    }

    private static void assertValidPoints(List<CurvePoint> pts) {
        check(pts.size() >= 2, "expected >= 2 points");
        for (int i = 0; i < pts.size(); i++) {
            CurvePoint pt = pts.get(i);
            check(!Float.isNaN(pt.raw) && !Float.isInfinite(pt.raw), "non-finite raw");
            check(!Float.isNaN(pt.shown) && !Float.isInfinite(pt.shown), "non-finite shown");
            check(pt.raw > 0.0f && pt.raw < 100.0f, "raw out of (0,100): " + pt.raw);
            check(pt.shown >= 0.0f && pt.shown <= 100.0f, "shown out of [0,100]: " + pt.shown);
            if (i > 0) {
                check(pt.raw > pts.get(i - 1).raw, "raw not strictly increasing");
                check(pt.shown >= pts.get(i - 1).shown, "shown decreased");
            }
        }
    }

    private static int[] readVarint(byte[] b, int p) {
        int val = 0;
        int shift = 0;
        while (p < b.length) {
            int x = b[p++] & 0xff;
            val |= (x & 0x7f) << shift;
            if ((x & 0x80) == 0) {
                return new int[] { val, p };
            }
            shift += 7;
            check(shift < 32, "varint too long");
        }
        throw new AssertionError("truncated varint");
    }

    private static float readFloatLe(byte[] b, int p) {
        return ByteBuffer.wrap(b, p, 4).order(ByteOrder.LITTLE_ENDIAN).getFloat();
    }

    private static void testSensor26Ranges() {
        // 2% dash SoC, small energy left (0.046% raw < 0.1% low anchor)
        List<CurvePoint> lowTiny = parseSensor26Frame(EvBatteryCurve.buildMessage(4, 30, 65000));
        check(lowTiny.size() == 2, "tiny 2% expected 2 points");
        check(lowTiny.get(0).shown == 2.0f && lowTiny.get(1).shown == 100.0f, "tiny 2% shown");

        // 2% dash SoC, normal energy left (~0.77% raw > 0.1% low anchor)
        List<CurvePoint> lowNorm = parseSensor26Frame(EvBatteryCurve.buildMessage(4, 500, 65000));
        check(lowNorm.size() == 3, "normal 2% expected 3 points");
        check(lowNorm.get(1).shown == 2.0f, "2% mid shown");

        // 1.5% dash SoC -> low anchor must clamp down to 1.5 so shown doesn't decrease
        List<CurvePoint> subTwo = parseSensor26Frame(EvBatteryCurve.buildMessage(3, 300, 65000));
        check(subTwo.get(0).shown == 1.5f && subTwo.get(1).shown == 1.5f, "1.5% monotonic shown");

        // Mid SoC (56.5%, ~54% energy)
        List<CurvePoint> mid = parseSensor26Frame(EvBatteryCurve.buildMessage(113, 35070, 65000));
        check(mid.size() == 3, "mid SoC expected 3 points");
        check(mid.get(1).shown == 56.5f, "mid shown 56.5");

        // 99% and 99.5% (including raw > 99.9%)
        parseSensor26Frame(EvBatteryCurve.buildMessage(198, 64350, 65000));
        List<CurvePoint> p995 = parseSensor26Frame(EvBatteryCurve.buildMessage(199, 64968, 65000));
        check(p995.size() == 2, "99.5% skips live point >= 99.9");

        // 100% SoC (raw == 100% and raw == 101.5% before capacity EMA catches up)
        parseSensor26Frame(EvBatteryCurve.buildMessage(200, 65000, 65000));
        parseSensor26Frame(EvBatteryCurve.buildMessage(200, 66000, 65000));
    }

    private static void testSensor26InvalidAndPreRead() {
        // Before first reads
        check(EvBatteryCurve.buildMessage(-1, 30000, 65000) == null, "halfPct=-1 must return null");
        check(EvBatteryCurve.buildMessage(100, -1, 65000) == null, "availWh=-1 must return null");
        check(EvBatteryCurve.buildMessage(100, 0, 65000) == null, "availWh=0 must return null");
        check(EvBatteryCurve.buildMessage(100, 30000, 0) == null, "capWh=0 must return null");
        check(EvBatteryCurve.buildMessage(201, 30000, 65000) == null, "halfPct>200 must return null");

        // Non-finite values
        check(EvBatteryCurve.buildMessage(Float.NaN, 50.0f) == null, "NaN raw rejected");
        check(EvBatteryCurve.buildMessage(50.0f, Float.NaN) == null, "NaN shown rejected");
        check(EvBatteryCurve.buildMessage(Float.POSITIVE_INFINITY, 50.0f) == null, "+Inf raw rejected");
        check(EvBatteryCurve.buildMessage(Float.NEGATIVE_INFINITY, 50.0f) == null, "-Inf raw rejected");
        check(EvBatteryCurve.buildMessage(50.0f, Float.POSITIVE_INFINITY) == null, "+Inf shown rejected");
        check(EvBatteryCurve.buildMessage(50.0f, Float.NEGATIVE_INFINITY) == null, "-Inf shown rejected");

        // Out-of-bounds / non-monotone direct encoder validation
        check(EvBatteryCurve.buildMessage(0.0f, 2.0f) == null, "raw=0 rejected");
        check(EvBatteryCurve.buildMessage(-1.0f, 2.0f) == null, "raw<0 rejected");
        check(EvBatteryCurve.buildMessage(120.0f, 100.0f) == null, "raw>105 rejected");
        check(EvBatteryCurve.buildMessage(50.0f, -0.5f) == null, "shown<0 rejected");
        check(EvBatteryCurve.buildMessage(50.0f, 100.5f) == null, "shown>100 rejected");

        check(EvBatteryCurve.encodeCurveMessage(
                new float[] { 50.0f, 50.0f }, new float[] { 50.0f, 60.0f }) == null,
                "duplicate raw rejected");
        check(EvBatteryCurve.encodeCurveMessage(
                new float[] { 20.0f, 80.0f }, new float[] { 60.0f, 50.0f }) == null,
                "decreasing shown rejected");
        check(EvBatteryCurve.encodeCurveMessage(
                new float[] { 20.0f, 100.0f }, new float[] { 20.0f, 100.0f }) == null,
                "raw==100 rejected");
        check(EvBatteryCurve.encodeCurveMessage(
                new float[] { Float.NaN, 90.0f }, new float[] { 10.0f, 90.0f }) == null,
                "NaN point rejected");

        // Period before first car reads in EvModelSender.tickOnceForTest: Sensor 23 sent, no Sensor 26, no Sensor 6
        RecordingSource src = new RecordingSource();
        EvModelSender.tickOnceForTest(src);
        check(src.rawMessages.size() == 1, "expected only Sensor 23 before first reads, got "
                + src.rawMessages.size());
        byte[] s23 = src.rawMessages.get(0);
        check((s23[0] & 0xff) == 0x80 && (s23[1] & 0xff) == 0x03
                && (s23[2] & 0xff) == 0xba && (s23[3] & 0xff) == 0x01,
                "first raw message must be Sensor 23");
        check(src.fuelCalls == 0, "expected 0 Sensor 6 calls before first reads");
    }

    private static void testSensor6FuelData() {
        RecordingSource src = new RecordingSource();

        // Pre-read unknown -> skipped
        check(EvModelSender.sendFuelLocked(src, -1, -1) == -1 && src.fuelCalls == 0,
                "pre-read fuel should be skipped");

        // 56.5% SoC (113 halfPct) shows as 56%, as the dash cuts it; 243 km DTE is sent as km
        EvModelSender.sendFuelLocked(src, 113, 243);
        check(src.fuelCalls == 1 && src.lastHasPercent && src.lastPercent == 56
                && src.lastHasRange && src.lastRangeKm == 243
                && src.lastHasLowWarning && !src.lastLowWarning,
                "normal fuel data mismatch");

        // Low SoC: 10% (halfPct=20) -> lowWarning=true
        EvModelSender.sendFuelLocked(src, 20, 40);
        check(src.lastPercent == 10 && src.lastLowWarning && src.lastRangeKm == 40,
                "lowWarning at 10%");

        // 10.5% (halfPct=21) shows as 10%, with the warning; 11% (22) clears it
        EvModelSender.sendFuelLocked(src, 21, 42);
        check(src.lastPercent == 10 && src.lastLowWarning, "lowWarning at 10.5%");
        EvModelSender.sendFuelLocked(src, 22, 42);
        check(src.lastPercent == 11 && !src.lastLowWarning, "lowWarning false at 11%");

        // The dash's readings: 72.5% shows 72, 70.5% shows 70, 99.5% shows 99
        EvModelSender.sendFuelLocked(src, 145, 320);
        check(src.lastPercent == 72, "72.5% shows as 72%");
        EvModelSender.sendFuelLocked(src, 141, 303);
        check(src.lastPercent == 70 && src.lastRangeKm == 303, "70.5% shows as 70%, 303 km");
        EvModelSender.sendFuelLocked(src, 199, 400);
        check(src.lastPercent == 99, "99.5% shows as 99%");

        // 100% SoC, sentinel DTE 0xFFFF (65535) and wake-up 0 must omit the range
        EvModelSender.sendFuelLocked(src, 200, 65535);
        check(src.lastHasPercent && src.lastPercent == 100 && !src.lastHasRange
                && src.lastRangeKm == 0, "sentinel DTE must omit the range");

        EvModelSender.sendFuelLocked(src, 100, 0);
        check(src.lastHasPercent && src.lastPercent == 50 && !src.lastHasRange
                && src.lastRangeKm == 0, "zero wake-up DTE must omit the range");
    }

    private static void testLearnedCapacityOperatingEnvelope() {
        RecordingSource src = new RecordingSource();

        // Learned ~62.7 kWh capacity: 79.5% dash SoC (raw ~80.22% > shown, shows as 79%), 358 km DTE
        List<CurvePoint> cHigh = parseSensor26Frame(EvBatteryCurve.buildMessage(159, 50298, 62700));
        check(cHigh.size() == 3, "79.5% curve expected 3 points");
        check(Math.abs(cHigh.get(1).raw - (50298f * 100f / 62700f)) < 1e-4f, "79.5% mid raw");
        check(cHigh.get(1).shown == 79.5f, "79.5% mid shown");
        EvModelSender.sendFuelLocked(src, 159, 358);
        check(src.lastHasPercent && src.lastPercent == 79 && src.lastHasRange
                && src.lastRangeKm == 358 && src.lastHasLowWarning && !src.lastLowWarning,
                "79.5% / 358 km fuel mismatch");

        // Learned 62.7 kWh capacity: 70.0% dash SoC (raw ~69.81%), 306 km DTE
        List<CurvePoint> cMid = parseSensor26Frame(EvBatteryCurve.buildMessage(140, 43772, 62700));
        check(cMid.size() == 3, "70.0% curve expected 3 points");
        check(cMid.get(0).shown == 2.0f && cMid.get(1).shown == 70.0f
                && cMid.get(2).shown == 100.0f, "70.0% curve shown anchors");
        EvModelSender.sendFuelLocked(src, 140, 306);
        check(src.lastHasPercent && src.lastPercent == 70 && src.lastHasRange
                && src.lastRangeKm == 306 && src.lastHasLowWarning && !src.lastLowWarning,
                "70.0% / 306 km fuel mismatch");

        // Learned 63.0 kWh capacity: 73.0% dash SoC while DTE reads 0 -> omit the range
        List<CurvePoint> cZeroDte = parseSensor26Frame(EvBatteryCurve.buildMessage(146, 45996, 63000));
        check(cZeroDte.size() == 3 && cZeroDte.get(1).shown == 73.0f, "73.0% curve mismatch");
        EvModelSender.sendFuelLocked(src, 146, 0);
        check(src.lastHasPercent && src.lastPercent == 73 && !src.lastHasRange
                && src.lastRangeKm == 0, "73.0% / DTE=0 fuel mismatch");

        // Brief HEV SoC dropout with valid energy & fresh nav DTE -> Sensor 26 skipped, Sensor 6 sends range only
        check(EvBatteryCurve.buildMessage(-1, 45996, 63000) == null,
                "SoC dropout must skip Sensor 26");
        EvModelSender.sendFuelLocked(src, -1, 324);
        check(!src.lastHasPercent && src.lastPercent == 0 && src.lastHasRange
                && src.lastRangeKm == 324 && !src.lastHasLowWarning && !src.lastLowWarning,
                "SoC dropout / 324 km fuel mismatch");
    }

    private static void testShownSocHold() {
        long hold = EvModelSender.SOC_HOLD_MS;
        check(EvModelSender.shownSocHalfPct(141, 1000, 1000) == 141, "a fresh read is shown");
        check(EvModelSender.shownSocHalfPct(141, 1000, 1000 + hold) == 141,
                "a failed read keeps the last good one for the hold");
        check(EvModelSender.shownSocHalfPct(141, 1000, 1001 + hold) == -1,
                "after the hold no battery % is shown");
        check(EvModelSender.shownSocHalfPct(141, Long.MIN_VALUE, 1000) == -1,
                "no good read yet: none shown");
        check(EvModelSender.shownSocHalfPct(-1, 1000, 1000) == -1, "none read: none shown");
        // What sensors 6 and 26 do with it after the hold: 26 skipped, 6 range only
        check(EvBatteryCurve.buildMessage(EvModelSender.shownSocHalfPct(141, 0, 1 + hold), 45996, 63000) == null,
                "a stale battery % skips Sensor 26");
        RecordingSource src = new RecordingSource();
        EvModelSender.sendFuelLocked(src, EvModelSender.shownSocHalfPct(141, 0, 1 + hold), 303);
        check(src.fuelCalls == 1 && !src.lastHasPercent && src.lastHasRange && src.lastRangeKm == 303,
                "a stale battery % sends Sensor 6 with the range only");
    }

    private static void testNoSensor5Odometer() throws Exception {
        String smaliPatch = new String(Files.readAllBytes(
                Paths.get("../tools/patch_gpm_smali.py")), "UTF-8");
        check(!smaliPatch.contains("nativeReportOdometerData"),
                "patch_gpm_smali.py must never reference nativeReportOdometerData");
        check(!smaliPatch.contains("reportOdometer"),
                "patch_gpm_smali.py must never reference reportOdometer");
        check(smaliPatch.contains("0x17") && smaliPatch.contains("0x1a")
                && smaliPatch.contains("0x6"),
                "patch_gpm_smali.py must register sensors 23, 26, and 6");
        check(!smaliPatch.contains("0x5\n\n    invoke-direct {p0, v1}, Lcom/google/android/projection/protocol/SensorSource;->nativeRegisterSensor"),
                "patch_gpm_smali.py must never register sensor 5");

        File[] javaFiles = Paths.get("src/com/google/android/projection/protocol")
                .toFile().listFiles();
        check(javaFiles != null && javaFiles.length > 0, "no java files found");
        for (File f : javaFiles) {
            if (!f.getName().endsWith(".java")) {
                continue;
            }
            String src = new String(Files.readAllBytes(f.toPath()), "UTF-8");
            check(!src.contains("Odometer") && !src.contains("odometer"),
                    f.getName() + " must never reference odometer");
        }
    }

    public static void main(String[] args) throws Exception {
        testSensor26Ranges();
        testSensor26InvalidAndPreRead();
        testSensor6FuelData();
        testLearnedCapacityOperatingEnvelope();
        testShownSocHold();
        testNoSensor5Odometer();
        System.out.println("EvMapsSocTest: OK");
    }
}
