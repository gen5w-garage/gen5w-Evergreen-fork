import android.os.SystemProperties;
import com.google.android.projection.sink.navigation.LaneLogger;
import com.google.android.projection.sink.navigation.NameLines;
import com.google.android.projection.sink.navigation.NameProbe;
import com.google.android.projection.sink.navigation.TurnFormat;
import com.hkmc.cluster.NavigationCluster;
import java.io.File;
import java.io.FileOutputStream;
import java.nio.file.Files;
import java.nio.file.attribute.PosixFilePermissions;

public class LaneLoggerTest {
    private static File sTmp;

    private static void assertTrue(String msg, boolean cond) {
        if (!cond) {
            System.err.println("FAIL: " + msg);
            System.exit(1);
        }
    }

    private static void assertEquals(String msg, int expected, int actual) {
        if (expected != actual) {
            System.err.println("FAIL: " + msg + " expected " + expected + " got " + actual);
            System.exit(1);
        }
    }

    private static void assertEquals(String msg, String expected, String actual) {
        if (expected == null ? actual != null : !expected.equals(actual)) {
            System.err.println("FAIL: " + msg + " expected [" + expected + "] got [" + actual + "]");
            System.exit(1);
        }
    }

    /** A cluster message with a name field, as LaneLogger reads it. */
    static final class Named {
        private final String name;

        Named(String name) {
            this.name = name;
        }
    }

    private static String read(File f) throws Exception {
        return f.exists() ? new String(Files.readAllBytes(f.toPath()), "UTF-8") : "";
    }

    private static void write(File f, String text) throws Exception {
        FileOutputStream out = new FileOutputStream(f);
        try {
            out.write(text.getBytes("UTF-8"));
        } finally {
            out.close();
        }
    }

    private static void props(String... kv) {
        SystemProperties.clearForTest();
        for (int i = 0; i < kv.length; i += 2) SystemProperties.setForTest(kv[i], kv[i + 1]);
        LaneLogger.resetSwitchCachesForTest();
        TurnFormat.resetFlagCachesForTest();
    }

    /** The switch is read at its first use, also in GPM's first 2 s after boot: unset is off. */
    private static void testNightHoldFirstRead() {
        try {
            props("persist.eg.night_hold", "1");
            assertTrue("night_hold 1: on", LaneLogger.isNightHoldEnabled());
            android.os.SystemClock.setUptimeForTest(1000L);
            props();
            assertTrue("night_hold unset, 1 s after boot: off", !LaneLogger.isNightHoldEnabled());
        } finally {
            android.os.SystemClock.setUptimeForTest(-1L);
        }
    }

    public static void main(String[] args) throws Exception {
        // A North American unit, as the drives were recorded: GPM's start() gives TurnFormat
        // GPM's exit rule (the car navigation's exit cards)
        TurnFormat.setExitCards(164);
        // The lane box is behind its switch (aa_lanes); these tests are about it
        LaneLogger.setLaneBoxForTest(Boolean.TRUE);
        TurnFormat.setSpeedUnitDirForTest(new java.io.File("/proc/evergreen-speed-unit-cannot-write"));
        System.out.println("Running LaneLoggerTest...");
        sTmp = File.createTempFile("hudtest", "");
        sTmp.delete();
        sTmp.mkdirs();
        File logs = new File(sTmp, "files/evergreen");
        LaneLogger.setLogDirForTest(logs);
        try {
            testSwitches();
            testLaneBoxOffAndEndClear();
            testCarLanesStraightOrUnlit();
            testUnsureIsTakenAgain();
            testCarLanesPicked();
            testPickedLanesThroughBuild();
            testPlainOrSharp();
            testLaneProbe();
            testTurnGuidance();
            testTurnGuidanceInFrames();
            testRangeVerdictFor();
            testCoarseApproaches();
            testTurnRangePlaceholderAndSpeed();
            testAppKindAndPlaceholder();
            testStepsCountdown();
            testJunctionLanesBeforeGoogleTurn();
            testSwitchesApart();
            testVerdictSnapshot();
            testJunctionRise();
            testStaleNoClaimJunction();
            testJunctionLanesStopOnceTurnStarted();
            testCarAllSameJunctionLaneBox();
            testCarLanesPushRefreshForNoPhoneLanes();
            testResetLaneDedupeClearsBoxState();
            testDaylightBlue();
            testNightHoldFirstRead();
            testNightHold();
            testNightTickWithoutSession();
            testRawManeuver();
            testStepTextRoadFirst();
            testDensity();
            testLogs(logs);
            testTurnImages(logs);
            testGalVersion(logs);
            testPerfStat(logs);
        } finally {
            props();
            for (File f : logs.listFiles()) f.delete();
            logs.delete();
            new File(sTmp, "files").delete();
            for (File f : sTmp.listFiles()) f.delete();
            sTmp.delete();
        }
        System.out.println("PASS: LaneLoggerTest.");
    }

    private static void testSwitches() throws Exception {
        // Each switch is on only when its property is 1.
        props("persist.eg.ar_hud", "1");
        assertTrue("ar_hud=1: on", TurnFormat.isArHudEnabled());
        props("persist.eg.ar_hud", "0");
        assertTrue("ar_hud=0: off", !TurnFormat.isArHudEnabled());
        props();
        assertTrue("ar_hud unset: off", !TurnFormat.isArHudEnabled());
        props("persist.eg.ar_hud", "");
        assertTrue("ar_hud empty: off", !TurnFormat.isArHudEnabled());
        props("persist.eg.ar_hud", "yes");
        assertTrue("ar_hud other than 1: off", !TurnFormat.isArHudEnabled());

        // Forks always use the car's own arrows with the car-style format; ar_forks is no longer read
        props("persist.eg.ar_hud", "1", "persist.eg.ar_forks", "0");
        assertTrue("forks follow ar_hud (ar_forks=0 ignored)", TurnFormat.isArForksEnabled());
        props("persist.eg.ar_hud", "0", "persist.eg.ar_forks", "1");
        assertTrue("forks need ar_hud", !TurnFormat.isArForksEnabled());

        // The smooth countdown and the driver-assist feed follow ar_hud (ar_smooth, adas_cluster not read)
        props("persist.eg.ar_hud", "1", "persist.eg.ar_smooth", "0", "persist.eg.adas_cluster", "0");
        assertTrue("ar_hud=1: smooth", TurnFormat.isArSmoothEnabled());
        assertTrue("ar_hud=1: the feed", TurnFormat.isAdasClusterEnabled());
        props("persist.eg.ar_hud", "0", "persist.eg.ar_smooth", "1", "persist.eg.adas_cluster", "1");
        assertTrue("ar_hud=0: not smooth", !TurnFormat.isArSmoothEnabled());
        assertTrue("ar_hud=0: no feed", !TurnFormat.isAdasClusterEnabled());

        // The 2 s cache stands until it runs out.
        props("persist.eg.car_lanes", "1");
        assertTrue("car_lanes=1: on", LaneLogger.isCarLanesEnabled());
        SystemProperties.setForTest("persist.eg.car_lanes", "0");
        assertTrue("car_lanes: cached for 2 s", LaneLogger.isCarLanesEnabled());
        LaneLogger.resetSwitchCachesForTest();
        assertTrue("car_lanes=0 once the cache runs out: off", !LaneLogger.isCarLanesEnabled());
        props();
        assertTrue("car_lanes unset: off", !LaneLogger.isCarLanesEnabled());

        // The log: tbt_log.
        props("persist.eg.tbt_log", "1");
        assertTrue("tbt_log=1: logging", LaneLogger.isEnabled());
        props("persist.eg.tbt_log", "0");
        assertTrue("tbt_log=0: not logging", !LaneLogger.isEnabled());
        props("persist.eg.lane_log", "1");
        assertTrue("lane_log is not read", !LaneLogger.isEnabled());
        props();
        assertTrue("nothing set: not logging", !LaneLogger.isEnabled());
        System.out.println("PASS: switches from persist.eg.*, on only at 1.");
    }

    /**
     * The verdict on ranges is verdictFor's on two points, but for past where verdictFor is unsure
     * or not yet; on ranges it holds wherever in them the two distances fall.
     */
    private static void testRangeVerdictFor() throws Exception {
        int differ = 0;
        for (int g = 0; g <= 2400; g += 7) {
            for (int c = 0; c <= 2400; c += 11) {
                for (int k = 0; k < 2; k++) {
                    boolean fine = k == 0;
                    int old = LaneLogger.verdictFor(g, c, fine);
                    int now = LaneLogger.rangeVerdictFor(g, g, true, c, c, fine);
                    if (now == old) continue;
                    differ++;
                    assertEquals(g + " m vs " + c + " m: only past differs", LaneLogger.VERDICT_PAST, now);
                    assertTrue(g + " m vs " + c + " m: past where the old verdict was unsure or not yet",
                            old == LaneLogger.VERDICT_UNSURE || old == LaneLogger.VERDICT_NONE);
                    assertTrue(g + " m vs " + c + " m: past more than the margin beyond", c - g > LaneLogger.CAR_INTERSECTION_MARGIN_METERS);
                }
            }
        }
        assertTrue("some past verdicts", differ > 0);
        assertEquals("the turn 0.3 mi on, read either way (322-644 m), a junction 137 m on: before",
                LaneLogger.VERDICT_BEFORE, LaneLogger.rangeVerdictFor(322, 644, false, 137, 137, true));
        assertEquals("the turn 0.2 mi on (161-483 m), a junction 137 m on: unsure",
                LaneLogger.VERDICT_UNSURE, LaneLogger.rangeVerdictFor(161, 483, false, 137, 137, true));
        assertEquals("the turn 0.2 mi on, a junction 30 m on: not the turn on a range",
                LaneLogger.VERDICT_UNSURE, LaneLogger.rangeVerdictFor(161, 483, false, 160, 160, true));
        assertEquals("the turn 21 m on, a junction 259 m on: past",
                LaneLogger.VERDICT_PAST, LaneLogger.rangeVerdictFor(21, 21, true, 259, 259, true));
        assertEquals("the turn 21 m on, a junction 0.2 mi on in tenths (161-483 m): not yet",
                LaneLogger.VERDICT_NONE, LaneLogger.rangeVerdictFor(21, 21, true, 161, 483, false));
        assertEquals("the turn 21 m on, a junction 0.3 mi on in tenths (322-644 m): past",
                LaneLogger.VERDICT_PAST, LaneLogger.rangeVerdictFor(21, 21, true, 322, 644, false));
        System.out.println("PASS: the verdict on ranges, and verdictFor's on points but for past (" + differ + " past).");
    }

    /**
     * Approaches to a turn from an app that sends its displayed distance as its metres (tenths of a
     * mile, then feet by 50 below 0.1 mi), each second, rounding down, to the nearest or up, with car
     * junctions before the turn, at it and past it. The app's range always holds the true distance;
     * the rounding is learned from the first turns; no verdict is wrong; and once it is learned, a
     * step edge places a junction 400 m before the turn as before, and the turn's own as the turn's,
     * while the app still counts tenths.
     */
    private static void testCoarseApproaches() throws Exception {
        File unitDir = new File(sTmp, "speed-unit");
        unitDir.mkdirs();
        write(new File(unitDir, "car-speed-unit-ok"), "kmh\n");
        final float tenth = 160.9344f;
        String[] modes = {"down", "nearest", "up"};
        float[] wantRounding = {1.0f, 0.5f, 0.0f};
        byte[] car = carFrame(new int[]{0x05, 0x05}, new int[][]{{0x09, 0x0c}, {0x10, 0x12}}); // [S+L | S+R]
        for (int mi = 0; mi < modes.length; mi++) {
            String mode = modes[mi];
            props("persist.eg.car_lanes", "1", "persist.eg.lanes_all", "1", "persist.eg.ar_hud", "1");
            LaneLogger.resetLaneDedupe();
            TurnFormat.resetTrapForTest();
            TurnFormat.setSpeedUnitDirForTest(unitDir);
            TurnFormat.setArHudFlagForTest(true);
            TurnFormat.setArSmoothFlagForTest(false);
            TurnFormat.resetTravelForTest();
            TurnFormat.onStatus(0);
            TurnFormat.onStatus(1);
            long t = 100000L;
            TurnFormat.setMockNowForTest(t);
            LaneLogger.setMockNowForTest(t);
            final float v = 15.0f; // 54 km/h
            TurnFormat.onVehicleSpeed(54, true);
            int wrong = 0, notHeld = 0, earlyBefore = 0, earlyTurn = 0;
            float trav = 0.0f;
            for (int turn = 0; turn < 4; turn++) {
                TurnFormat.onNextTurn(turn % 2 == 0 ? 4 : 5, 2, -1);
                float turnAt = trav + 1300.0f;
                // the car's junctions, against the turn: 400 m before, at it, 300 m past it
                float[] junctions = {turnAt - 400.0f, turnAt + 5.0f, turnAt + 300.0f};
                int ji = -1;
                for (int step = 0; ; step++) {
                    float d = turnAt - trav;
                    if (d < 5.0f) break;
                    // the app's reading
                    int meters, disp, unit;
                    if (d >= tenth) {
                        double x = d / tenth;
                        int n = "down".equals(mode) ? (int) Math.floor(x) : "up".equals(mode) ? (int) Math.ceil(x) : (int) Math.round(x);
                        disp = n * 100;
                        unit = 4;
                        meters = Math.round(n * tenth);
                    } else {
                        int ft = (int) Math.floor(d / 0.3048f / 50.0f) * 50;
                        disp = ft * 1000;
                        unit = 6;
                        meters = Math.round(ft * 0.3048f);
                    }
                    TurnFormat.onNextTurnDistance(meters, disp, unit);
                    float[] r = TurnFormat.turnRangeForTest();
                    // (feet by 50 are the app's own reading: a point up to 15 m short)
                    if (r != null && (d < r[0] - 16.0f || d > r[1] + (r[2] > 0.0f ? 16.0f : 1.0f))) {
                        notHeld++;
                        if (notHeld < 4) System.out.println("  " + mode + ": " + d + " m outside " + r[0] + ".." + r[1]);
                    }
                    // the car's junction ahead, as the car reports it (feet by 50 within 1,000 ft, else tenths)
                    int next = -1;
                    for (int k = 0; k < junctions.length; k++) if (junctions[k] - trav > 3.0f) { next = k; break; }
                    if (next >= 0) {
                        float cd = junctions[next] - trav;
                        if (next != ji) {
                            ji = next;
                            LaneLogger.onCarFrameForTest(new byte[]{(byte) 0xf1, 0});
                            LaneLogger.onCarFrameForTest(car);
                        }
                        if (cd < 1000 * 0.3048f) {
                            LaneLogger.onCarDistForTest(new int[]{Math.round(cd / 0.3048f / 50.0f) * 50, 3, 0});
                        } else {
                            int tenths = Math.round(cd / tenth);
                            LaneLogger.onCarDistForTest(new int[]{tenths / 10, 2, tenths % 10});
                        }
                        int verdict = LaneLogger.rangeVerdictForTest();
                        float gap = d - cd;
                        boolean bad = (verdict == LaneLogger.VERDICT_BEFORE && gap < 120.0f)
                                || (verdict == LaneLogger.VERDICT_PAST && -gap < 120.0f)
                                || (verdict == LaneLogger.VERDICT_TURN && Math.abs(gap) > Math.max(40.0f, 0.25f * d) + 20.0f);
                        if (bad) {
                            wrong++;
                            System.out.println("  " + mode + ": verdict " + verdict + " with the turn " + d + " m on, the junction " + cd + " m on");
                        }
                        if (turn >= 2 && next == 0 && unit == 4 && verdict == LaneLogger.VERDICT_BEFORE) earlyBefore++;
                        if (turn >= 2 && next == 1 && unit == 4 && verdict == LaneLogger.VERDICT_TURN) earlyTurn++;
                        if (Float.isNaN(TurnFormat.learnedRoundingForTest()) && unit == 4) {
                            assertTrue(mode + ": never the turn's in tenths before the rounding is learned", verdict != LaneLogger.VERDICT_TURN);
                        }
                    }
                    t += 1000L;
                    trav += v;
                    TurnFormat.setMockNowForTest(t);
                    LaneLogger.setMockNowForTest(t);
                    // the car reports its speed on a change: 54 and 55 km/h by turns, every 20 s
                    if (step % 20 == 19) TurnFormat.onVehicleSpeed(step % 40 == 19 ? 55 : 54, true);
                }
                trav = turnAt + 40.0f;
            }
            float learned = TurnFormat.learnedRoundingForTest();
            System.out.println("  " + mode + ": rounding learned " + learned + ", junction 400 m before placed in tenths " + earlyBefore + " times");
            assertTrue(mode + ": the true distance inside the app's range (" + notHeld + " not)", notHeld == 0);
            assertTrue(mode + ": no wrong verdict (" + wrong + ")", wrong == 0);
            assertTrue(mode + ": the rounding learned (" + learned + ", want " + wantRounding[mi] + ")",
                    !Float.isNaN(learned) && Math.abs(learned - wantRounding[mi]) <= 0.15f);
            assertTrue(mode + ": a junction 400 m before the turn placed as before while the app counts tenths", earlyBefore > 0);
            assertTrue(mode + ": the turn's own junction told while the app counts tenths (" + earlyTurn + ")", earlyTurn > 0);
        }
        TurnFormat.onStatus(0);
        TurnFormat.setMockNowForTest(null);
        LaneLogger.setMockNowForTest(null);
        TurnFormat.setArHudFlagForTest(false);
        TurnFormat.resetTrapForTest();
        TurnFormat.resetTravelForTest();
        TurnFormat.setSpeedUnitDirForTest(new java.io.File("/proc/evergreen-speed-unit-cannot-write"));
        LaneLogger.resetLaneDedupe();
        props();
        System.out.println("PASS: an app's displayed distance as a range, its step edges and its rounding.");
    }

    /**
     * Two readings that leave the car's junction unsure don't settle it: the turn's own, 46 m off
     * only because one reading was older, is lit once both are carried on to the same moment. One 61 m
     * from the turn never is, also when one distance stands still (nothing sent, or
     * the app sending the same again) while the other comes down to it,
     * nor does one 76 m short of the turn come before it when the app's distance stands still, nor any while the car's speed isn't known.
     */
    private static void testUnsureIsTakenAgain() throws Exception {
        File unitDir = new File(sTmp, "speed-unit-unsure");
        unitDir.mkdirs();
        write(new File(unitDir, "car-speed-unit-ok"), "kmh\n");
        byte[] car = carFrame(new int[]{0x05, 0x05}, new int[][]{{0x09, 0x0c}, {0x10, 0x12}}); // [S+L | S+R]
        byte[] stock0 = new byte[82];
        // {the car's feet at 0 s and at each second after (0: nothing sent), the speed in km/h (-1:
        // none), the verdict at the end, the app's feet likewise}
        int[][] cases = {
                {650, 550, 500, 450, 58, LaneLogger.VERDICT_TURN, 500, 0, 0, 0},
                {700, 650, 600, 550, 58, LaneLogger.VERDICT_UNSURE, 500, 0, 0, 0},
                {700, 650, 600, 550, 58, LaneLogger.VERDICT_UNSURE, 500, 500, 500, 500},
                {500, 0, 0, 0, 58, LaneLogger.VERDICT_UNSURE, 700, 650, 600, 550},
                {650, 550, 500, 400, 90, LaneLogger.VERDICT_UNSURE, 900, 0, 0, 0},
                {650, 550, 500, 450, -1, LaneLogger.VERDICT_UNSURE, 500, 0, 0, 0},
        };
        for (int c = 0; c < cases.length; c++) {
            int[] k = cases[c];
            String at = "a junction " + k[0] + " ft on, the turn " + k[6] + " ft on, " + k[4] + " km/h: ";
            props("persist.eg.car_lanes", "1", "persist.eg.ar_hud", "1");
            LaneLogger.resetLaneDedupe();
            TurnFormat.resetTrapForTest();
            TurnFormat.setSpeedUnitDirForTest(unitDir);
            TurnFormat.setArHudFlagForTest(true);
            TurnFormat.setArSmoothFlagForTest(false);
            TurnFormat.resetTravelForTest();
            TurnFormat.onStatus(0);
            TurnFormat.onStatus(1);
            long t = 500000L + 100000L * c;
            TurnFormat.setMockNowForTest(t);
            LaneLogger.setMockNowForTest(t);
            if (k[4] >= 0) TurnFormat.onVehicleSpeed(k[4], true);
            TurnFormat.onNextTurn(4, 2, -1);
            appFeet(k[6]);
            LaneLogger.buildLaneFrame("", stock0);
            junction(car, k[0]);
            assertEquals(at + "unsure at first", LaneLogger.VERDICT_UNSURE, LaneLogger.rangeVerdictForTest());
            byte[] grey = LaneLogger.buildLaneFrame("", stock0);
            assertTrue(at + "none lit at first", st(grey, 0) == 0x0f && st(grey, 1) == 0x0f);
            for (int s = 1; s <= 3; s++) {
                TurnFormat.setMockNowForTest(t + 1000L * s);
                LaneLogger.setMockNowForTest(t + 1000L * s);
                if (k[6 + s] > 0) appFeet(k[6 + s]);
                if (k[s] > 0) LaneLogger.onCarDistForTest(new int[]{k[s], 3, 0});
                assertEquals(at + s + " s on", k[5], LaneLogger.rangeVerdictForTest());
            }
            byte[] box = LaneLogger.buildLaneFrame("", stock0);
            boolean lit = k[5] == LaneLogger.VERDICT_TURN;
            assertTrue(at + (lit ? "the right turn lit" : "none lit"), st(box, 0) == 0x0f && st(box, 1) == (lit ? 0x07 : 0x0f));
        }
        TurnFormat.onStatus(0);
        TurnFormat.setMockNowForTest(null);
        LaneLogger.setMockNowForTest(null);
        TurnFormat.setArHudFlagForTest(false);
        TurnFormat.resetTrapForTest();
        TurnFormat.resetTravelForTest();
        TurnFormat.setSpeedUnitDirForTest(new java.io.File("/proc/evergreen-speed-unit-cannot-write"));
        LaneLogger.resetLaneDedupe();
        props();
        System.out.println("PASS: an unsure junction is taken again, both distances at one moment.");
    }

    /**
     * A display-step app's countdown between its steps (TurnFormat.stepsEstimateForTest), from a step
     * edge on while the app still reads the same tenth, half a second after a reading as well as at
     * it, for rounding down, to the nearest and up: before the app's rounding is learned, from the
     * starting rounding (off by at most its difference from the app's, in a step, and 25 m); once it
     * is learned, within 25 m of the true distance. An exact app never gets one.
     */
    private static void testStepsCountdown() throws Exception {
        File unitDir = new File(sTmp, "speed-unit-steps");
        unitDir.mkdirs();
        write(new File(unitDir, "car-speed-unit-ok"), "kmh\n");
        final float tenth = 160.9344f;
        String[] modes = {"down", "nearest", "up"};
        float[] share = {1.0f, 0.5f, 0.0f};
        for (int mi = 0; mi < modes.length; mi++) {
            String mode = modes[mi];
            float startAllow = Math.abs(TurnFormat.roundingStartForTest() - share[mi]) * tenth + 25.0f;
            props("persist.eg.ar_hud", "1");
            LaneLogger.resetLaneDedupe();
            TurnFormat.resetTrapForTest();
            TurnFormat.setSpeedUnitDirForTest(unitDir);
            TurnFormat.setArHudFlagForTest(true);
            TurnFormat.setArSmoothFlagForTest(false);
            TurnFormat.resetTravelForTest();
            TurnFormat.onStatus(0);
            TurnFormat.onStatus(1);
            long t = 100000L;
            TurnFormat.setMockNowForTest(t);
            final float v = 15.0f; // 54 km/h
            TurnFormat.onVehicleSpeed(54, true);
            int early = 0, earlyOff = 0, checked = 0, off = 0;
            float trav = 0.0f, worst = 0.0f;
            for (int turn = 0; turn < 4; turn++) {
                TurnFormat.onNextTurn(turn % 2 == 0 ? 4 : 5, 2, -1);
                float turnAt = trav + 1300.0f;
                for (int step = 0; ; step++) {
                    float d = turnAt - trav;
                    if (d < 5.0f) break;
                    int meters, disp, unit;
                    if (d >= tenth) {
                        double x = d / tenth;
                        int n = "down".equals(mode) ? (int) Math.floor(x) : "up".equals(mode) ? (int) Math.ceil(x) : (int) Math.round(x);
                        disp = n * 100;
                        unit = 4;
                        meters = Math.round(n * tenth);
                    } else {
                        int ft = (int) Math.floor(d / 0.3048f / 50.0f) * 50;
                        disp = ft * 1000;
                        unit = 6;
                        meters = Math.round(ft * 0.3048f);
                    }
                    TurnFormat.onNextTurnDistance(meters, disp, unit);
                    for (int half = 0; half < 2; half++) {
                        float est = TurnFormat.stepsEstimateForTest();
                        float dt = d - half * v / 2.0f;
                        if (!Float.isNaN(est) && Float.isNaN(TurnFormat.learnedRoundingForTest())) {
                            early++;
                            if (Math.abs(est - dt) > startAllow) {
                                earlyOff++;
                                if (earlyOff < 4) System.out.println("  " + mode + ": before learning, estimate " + est + " with the turn " + dt + " m on");
                            }
                        } else if (!Float.isNaN(est)) {
                            checked++;
                            worst = Math.max(worst, Math.abs(est - dt));
                            if (Math.abs(est - dt) > 25.0f) {
                                off++;
                                if (off < 4) System.out.println("  " + mode + ": estimate " + est + " with the turn " + dt + " m on");
                            }
                        }
                        TurnFormat.setMockNowForTest(t + 500L * (half + 1));
                    }
                    t += 1000L;
                    trav += v;
                    TurnFormat.setMockNowForTest(t);
                    if (step % 20 == 19) TurnFormat.onVehicleSpeed(step % 40 == 19 ? 55 : 54, true);
                }
                trav = turnAt + 40.0f;
            }
            System.out.println("  " + mode + ": " + early + " estimates before the rounding is learned, " + checked + " after, the worst " + worst + " m off");
            assertTrue(mode + ": estimates from the starting rounding before it is learned (" + early + ")", early >= 5);
            assertTrue(mode + ": each within " + startAllow + " m before it is learned (" + earlyOff + " not)", earlyOff == 0);
            assertTrue(mode + ": estimates once it is (" + checked + ")", checked >= 20);
            assertTrue(mode + ": each within 25 m (" + off + " not)", off == 0);
        }
        // an exact app: its metres aren't its display value, so never
        TurnFormat.onStatus(0);
        TurnFormat.onStatus(1);
        TurnFormat.onNextTurn(4, 2, -1);
        TurnFormat.onNextTurnDistance(617, 400, 4);
        TurnFormat.onNextTurnDistance(600, 400, 4);
        TurnFormat.onNextTurnDistance(470, 300, 4);
        assertTrue("an exact app: no estimate", Float.isNaN(TurnFormat.stepsEstimateForTest()));
        TurnFormat.onStatus(0);
        TurnFormat.setMockNowForTest(null);
        TurnFormat.setArHudFlagForTest(false);
        TurnFormat.resetTrapForTest();
        TurnFormat.resetTravelForTest();
        TurnFormat.setSpeedUnitDirForTest(new java.io.File("/proc/evergreen-speed-unit-cannot-write"));
        LaneLogger.resetLaneDedupe();
        props();
        System.out.println("PASS: a display-step app's countdown between its steps.");
    }

    /**
     * What the app sends as its metres, decided per guidance: exact after two readings in wide steps
     * that weren't the display value, in steps after two that were. A placeholder distance (0 m, or
     * the last turn's when it was near, at a new maneuver; 0 m mid-maneuver from farther than the car
     * went) is held only for an app in steps.
     */
    private static void testAppKindAndPlaceholder() throws Exception {
        File unitDir = new File(sTmp, "speed-unit-kind");
        unitDir.mkdirs();
        write(new File(unitDir, "car-speed-unit-ok"), "kmh\n");
        props("persist.eg.ar_hud", "1");
        LaneLogger.resetLaneDedupe();
        TurnFormat.resetTrapForTest();
        TurnFormat.setSpeedUnitDirForTest(unitDir);
        TurnFormat.setArHudFlagForTest(true);
        TurnFormat.setArSmoothFlagForTest(false);
        TurnFormat.resetTravelForTest();
        long t = 300000L;
        TurnFormat.setMockNowForTest(t);
        TurnFormat.onVehicleSpeed(54, true);

        // An exact app: its metres aren't the 0.1 mi steps it displays
        TurnFormat.onStatus(0);
        TurnFormat.onStatus(1);
        assertTrue("unknown at the start", TurnFormat.appKindForTest() == TurnFormat.APP_UNKNOWN);
        TurnFormat.onNextTurn(4, 2, -1);
        TurnFormat.onNextTurnDistance(617, 400, 5);
        assertTrue("one exact reading: not decided", TurnFormat.appKindForTest() == TurnFormat.APP_UNKNOWN);
        TurnFormat.onNextTurnDistance(617, 400, 5);
        assertTrue("the same value again doesn't count", TurnFormat.appKindForTest() == TurnFormat.APP_UNKNOWN);
        TurnFormat.onNextTurnDistance(600, 400, 5);
        assertTrue("two exact readings: exact", TurnFormat.appKindForTest() == TurnFormat.APP_EXACT);
        TurnFormat.onNextTurnDistance(483, 300, 5);
        TurnFormat.onNextTurnDistance(322, 200, 5);
        assertTrue("exact stays exact for the guidance", TurnFormat.appKindForTest() == TurnFormat.APP_EXACT);
        assertTrue("exact: not in steps", !TurnFormat.appInSteps());
        TurnFormat.onNextTurnDistance(8, 25000, 6);
        TurnFormat.onNextTurn(5, 2, -1);
        TurnFormat.onNextTurnDistance(8, 25000, 6);
        assertTrue("exact: the last turn's distance first is no placeholder", !TurnFormat.placeholderForTest());
        TurnFormat.onNextTurn(4, 1, -1);
        TurnFormat.onNextTurnDistance(0, 0, 1);
        assertTrue("exact: 0 m first is no placeholder", !TurnFormat.placeholderForTest());

        // An exact app whose readings land on its display value twice: in steps until one doesn't
        TurnFormat.onStatus(0);
        TurnFormat.onStatus(1);
        TurnFormat.onNextTurn(4, 2, -1);
        TurnFormat.onNextTurnDistance(644, 400, 5);
        TurnFormat.onNextTurnDistance(483, 300, 5);
        assertTrue("two display values by chance: in steps", TurnFormat.appInSteps());
        TurnFormat.onNextTurnDistance(470, 300, 5);
        assertTrue("then one that isn't: no longer", !TurnFormat.appInSteps());
        TurnFormat.onNextTurnDistance(455, 300, 5);
        assertTrue("and a second: exact", TurnFormat.appKindForTest() == TurnFormat.APP_EXACT);

        // An exact app whose first reading lands on its display value: not in steps on one reading
        TurnFormat.onStatus(0);
        TurnFormat.onStatus(1);
        TurnFormat.onNextTurn(4, 2, -1);
        TurnFormat.onNextTurnDistance(644, 400, 5);
        assertTrue("one display-value reading: not decided", TurnFormat.appKindForTest() == TurnFormat.APP_UNKNOWN);
        TurnFormat.onNextTurnDistance(612, 400, 5);
        TurnFormat.onNextTurnDistance(590, 400, 5);
        assertTrue("then two exact: exact", TurnFormat.appKindForTest() == TurnFormat.APP_EXACT);

        // An app in steps: its metres are the tenths it displays
        TurnFormat.onStatus(0);
        TurnFormat.onStatus(1);
        assertTrue("a new guidance starts unknown", TurnFormat.appKindForTest() == TurnFormat.APP_UNKNOWN);
        TurnFormat.onNextTurn(4, 2, -1);
        TurnFormat.onNextTurnDistance(483, 300, 4);
        TurnFormat.onNextTurnDistance(483, 300, 4);
        assertTrue("one display value, twice: not decided", TurnFormat.appKindForTest() == TurnFormat.APP_UNKNOWN);
        TurnFormat.onNextTurnDistance(484, 301, 4);
        assertTrue("a value off the display's step doesn't count", TurnFormat.appKindForTest() == TurnFormat.APP_UNKNOWN);
        t += 1000L;
        TurnFormat.setMockNowForTest(t);
        TurnFormat.onNextTurnDistance(322, 200, 4);
        assertTrue("two display values: in steps", TurnFormat.appInSteps());
        TurnFormat.onNextTurnDistance(15, 50000, 6);
        TurnFormat.onNextTurnDistance(8, 25000, 6);
        // the next maneuver with the last turn's 8 m: a placeholder until a real distance
        TurnFormat.onNextTurn(19, 3, -1);
        TurnFormat.onNextTurnDistance(8, 25000, 6);
        assertTrue("steps: the last turn's near distance first is a placeholder", TurnFormat.placeholderForTest());
        assertTrue("steps: the frame waits", TurnFormat.isHoldPending());
        TurnFormat.onNextTurnDistance(8, 25000, 6);
        assertTrue("the same again: still", TurnFormat.placeholderForTest());
        TurnFormat.onNextTurnDistance(966, 600, 4);
        assertTrue("a real distance ends it", !TurnFormat.placeholderForTest());
        assertTrue("and goes at once: its jump up is no next maneuver's distance", !TurnFormat.isHoldPending());
        // a new maneuver whose first distance in tenths equals the last, far one: real
        TurnFormat.onNextTurnDistance(322, 200, 4);
        TurnFormat.onNextTurn(4, 1, -1);
        TurnFormat.onNextTurnDistance(322, 200, 4);
        assertTrue("steps: a far distance repeated at a new maneuver is real", !TurnFormat.placeholderForTest());
        // 0 m in the middle of a maneuver, from farther than the car went: a placeholder
        t += 1000L;
        TurnFormat.setMockNowForTest(t);
        TurnFormat.onNextTurnDistance(0, 0, 1);
        assertTrue("steps: 0 m from 322 m a second before is a placeholder", TurnFormat.placeholderForTest());
        t += 1000L;
        TurnFormat.setMockNowForTest(t);
        TurnFormat.onNextTurnDistance(322, 200, 4);
        assertTrue("the distance back ends it", !TurnFormat.placeholderForTest());
        assertTrue("but mid-maneuver it may be the next maneuver's: it waits", TurnFormat.isHoldPending());
        TurnFormat.onNextTurn(4, 1, -1);
        assertTrue("until the maneuver comes", !TurnFormat.isHoldPending());
        // a jump up with no placeholder before it: the next maneuver's distance first, held
        TurnFormat.onNextTurnDistance(1127, 700, 4);
        assertTrue("a jump up without a placeholder waits for its maneuver", TurnFormat.isHoldPending());
        TurnFormat.onNextTurn(4, 1, -1);
        assertTrue("which ends it", !TurnFormat.isHoldPending());
        // a turn reached: 8 m then 0 m is real
        TurnFormat.onNextTurnDistance(15, 50000, 6);
        TurnFormat.onNextTurnDistance(8, 25000, 6);
        t += 1000L;
        TurnFormat.setMockNowForTest(t);
        TurnFormat.onNextTurnDistance(0, 0, 6);
        assertTrue("steps: 8 m then 0 m at the turn is real", !TurnFormat.placeholderForTest());
        // a new maneuver at 0 m: a placeholder, released after PLACEHOLDER_HOLD_MAX_MS
        TurnFormat.onNextTurn(4, 2, -1);
        TurnFormat.onNextTurnDistance(0, 0, 6);
        assertTrue("steps: 0 m first is a placeholder", TurnFormat.placeholderForTest());
        TurnFormat.formatTBT(13, 0, 90.0f, 10.0f, 3, 10);
        assertTrue("held as a placeholder", "placeholder".equals(TurnFormat.getHoldForTest()));
        t += TurnFormat.PLACEHOLDER_HOLD_MAX_MS + 100L;
        TurnFormat.setMockNowForTest(t);
        TurnFormat.formatTBT(13, 0, 90.0f, 10.0f, 3, 10);
        assertTrue("after the hold's limit the frame goes", TurnFormat.getHoldForTest() == null);
        assertTrue("and the box no longer waits", !TurnFormat.isHoldPending());

        TurnFormat.onStatus(0);
        TurnFormat.setMockNowForTest(null);
        TurnFormat.resetTravelForTest();
        TurnFormat.setSpeedUnitDirForTest(new java.io.File("/proc/evergreen-speed-unit-cannot-write"));
        LaneLogger.resetLaneDedupe();
        props();
        System.out.println("PASS: the app's kind from its metres; a step app's placeholders held.");
    }

    /**
     * A maneuver's first distance that is 0 or the last maneuver's holds no range until it changes;
     * a step edge stops counting once the car's speed went unknown after it.
     */
    private static void testTurnRangePlaceholderAndSpeed() throws Exception {
        File unitDir = new File(sTmp, "speed-unit");
        unitDir.mkdirs();
        write(new File(unitDir, "car-speed-unit-ok"), "kmh\n");
        props("persist.eg.ar_hud", "1");
        LaneLogger.resetLaneDedupe();
        TurnFormat.resetTrapForTest();
        TurnFormat.setSpeedUnitDirForTest(unitDir);
        TurnFormat.setArHudFlagForTest(true);
        TurnFormat.setArSmoothFlagForTest(false);
        TurnFormat.resetTravelForTest();
        TurnFormat.onStatus(0);
        TurnFormat.onStatus(1);
        long t = 200000L;
        TurnFormat.setMockNowForTest(t);
        TurnFormat.onVehicleSpeed(54, true);
        TurnFormat.onNextTurn(4, 2, -1);
        TurnFormat.onNextTurnDistance(46, 150000, 6);
        assertTrue("an exact first distance: a range", TurnFormat.turnRangeForTest() != null);
        // the next maneuver, with the last one's distance first
        TurnFormat.onNextTurn(4, 1, -1);
        TurnFormat.onNextTurnDistance(46, 150000, 6);
        assertTrue("the last maneuver's distance first: no range", TurnFormat.turnRangeForTest() == null);
        TurnFormat.onNextTurnDistance(46, 150000, 6);
        assertTrue("the same again: still none", TurnFormat.turnRangeForTest() == null);
        TurnFormat.onNextTurnDistance(30, 100000, 6);
        assertTrue("once it changes: a range", TurnFormat.turnRangeForTest() != null);
        // a maneuver that starts at 0 m
        TurnFormat.onNextTurn(5, 2, -1);
        TurnFormat.onNextTurnDistance(0, 0, 1);
        assertTrue("0 m first: no range", TurnFormat.turnRangeForTest() == null);

        // a step edge (0.3 to 0.2 mi within a second): the range narrows from 161-483 m
        TurnFormat.onNextTurn(4, 2, -1);
        TurnFormat.onNextTurnDistance(483, 300, 4);
        t += 1000L;
        TurnFormat.setMockNowForTest(t);
        TurnFormat.onNextTurnDistance(322, 200, 4);
        float[] edge = TurnFormat.turnRangeForTest();
        assertTrue("a step edge: inside 322-483 m (" + edge[0] + ".." + edge[1] + ")", edge[0] >= 322.0f - 31.0f && edge[1] <= 483.0f + 16.0f);
        assertTrue("a step edge: a range, not the app's own reading", edge[2] == 0.0f);
        // the car's speed goes unknown and comes back: the edge no longer counts
        TurnFormat.onVehicleSpeed(0, false);
        t += 1000L;
        TurnFormat.setMockNowForTest(t);
        TurnFormat.onVehicleSpeed(54, true);
        TurnFormat.onNextTurnDistance(322, 200, 4);
        float[] plain = TurnFormat.turnRangeForTest();
        assertTrue("after a gap in the speed: 0.2 mi read either way (" + plain[0] + ".." + plain[1] + ")",
                Math.abs(plain[0] - 161.0f) < 1.0f && Math.abs(plain[1] - 483.0f) < 1.0f);

        TurnFormat.onStatus(0);
        TurnFormat.setMockNowForTest(null);
        TurnFormat.setArHudFlagForTest(false);
        TurnFormat.resetTrapForTest();
        TurnFormat.resetTravelForTest();
        TurnFormat.setSpeedUnitDirForTest(new java.io.File("/proc/evergreen-speed-unit-cannot-write"));
        props();
        System.out.println("PASS: a placeholder distance holds no range; a step edge counts only while the speed is known.");
    }

    private static byte[] carFrame(int[] status, int[][] pieces) {
        byte[] f = new byte[43];
        f[0] = (byte) 0xf1;
        f[1] = (byte) pieces.length;
        f[2] = 0;
        for (int k = 0; k < pieces.length; k++) {
            f[3 + k] = (byte) status[k];
            for (int j = 0; j < pieces[k].length; j++) f[19 + 3 * k + j] = (byte) pieces[k][j];
        }
        return f;
    }

    private static int st(byte[] f, int k) { return f[3 + k] & 0xff; }

    /**
     * Lane guidance from the car's lanes at the app's own turn: each maneuver's direction, a slight
     * turn's fallback to the full turn, and every case that keeps the frame as it was (null).
     */
    private static void testTurnGuidance() throws Exception {
        // [U+L | L | S | S+sr | R]
        byte[] car = carFrame(new int[]{0x05, 0x01, 0x01, 0x05, 0x01},
                new int[][]{{0x0a, 0x07}, {0x07}, {0x01}, {0x10, 0x13}, {0x03}});
        String[][] cases = {
            // event, side, then the five statuses
            {"4", "2", "0f", "03", "03", "0f", "01"},  // turn right: R
            {"5", "2", "0f", "03", "03", "0f", "01"},  // sharp right: R
            {"4", "1", "07", "01", "03", "0f", "03"},  // turn left: L
            {"5", "1", "07", "01", "03", "0f", "03"},  // sharp left: L
            {"3", "2", "0f", "03", "03", "07", "03"},  // slight right: sr
            {"7", "2", "0f", "03", "03", "07", "03"},  // on-ramp right: sr
            {"8", "2", "0f", "03", "03", "07", "03"},  // off-ramp right: sr
            {"9", "2", "0f", "03", "03", "07", "03"},  // fork right: sr
            {"3", "1", "07", "01", "03", "0f", "03"},  // slight left: no sl, so L
            {"9", "1", "07", "01", "03", "0f", "03"},  // fork left: no sl, so L
            {"6", "1", "0d", "03", "03", "0f", "03"},  // U-turn: U
            {"6", "2", "0d", "03", "03", "0f", "03"},  // U-turn, either side: U
            {"14", "3", "0f", "03", "01", "0d", "03"}, // straight, no side: S
            {"14", "0", "0f", "03", "01", "0d", "03"}, // straight, side 0: S
            {"2", "3", "0f", "03", "01", "0d", "03"},  // name change, no side: S
            {"10", "3", "0f", "03", "01", "0d", "03"}, // merge, no side: S
        };
        for (String[] c : cases) {
            int ev = Integer.parseInt(c[0]), side = Integer.parseInt(c[1]);
            byte[] out = LaneLogger.carLanesAtTurn(car, true, new int[]{ev, side, 300});
            assertTrue("guidance " + ev + "/" + side + ": a frame", out != null);
            for (int k = 0; k < 5; k++) {
                assertEquals("guidance " + ev + "/" + side + " lane " + k, Integer.parseInt(c[2 + k], 16), st(out, k));
            }
            assertTrue("guidance " + ev + "/" + side + ": the pieces kept", (out[19 + 9] & 0xff) == 0x10 && (out[20 + 9] & 0xff) == 0x13);
        }
        // With a slight-left piece, a slight left takes it, not the full left
        byte[] sl = carFrame(new int[]{0x01, 0x01, 0x01}, new int[][]{{0x07}, {0x08}, {0x01}});
        byte[] slOut = LaneLogger.carLanesAtTurn(sl, true, new int[]{3, 1, 300});
        assertTrue("slight left with an sl piece: sl only", st(slOut, 0) == 0x03 && st(slOut, 1) == 0x01 && st(slOut, 2) == 0x03);

        // The phone's keep (turn[5]: 1 left, 2 right) stays on its side, often straight on:
        // [S+U+sharp L | S+sr+R], a left lane that also turns back and sharp left
        byte[] two = carFrame(new int[]{0x3f, 0x3f}, new int[][]{{0x25, 0x29, 0x28}, {0x2a, 0x2b, 0x2c}});
        byte[] kl = LaneLogger.carLanesAtTurn(two, true, new int[]{3, 1, 300, 0, 300, 1});
        assertTrue("keep left, no sl piece: the left lane's straight white, its U-turn and sharp left grey",
                kl != null && st(kl, 0) == 0x3d && st(kl, 1) == 0x3f);
        byte[] sl2 = LaneLogger.carLanesAtTurn(two, true, new int[]{3, 1, 300, 0, 300, 0});
        assertTrue("a slight left on the same lanes: the sharp left, as before", sl2 != null && st(sl2, 0) == 0x1f && st(sl2, 1) == 0x3f);
        byte[] sl5 = LaneLogger.carLanesAtTurn(two, true, new int[]{3, 1, 300, 0, 300});
        assertTrue("a turn without the keep field: as before", sl5 != null && st(sl5, 0) == 0x1f);
        byte[] kr = LaneLogger.carLanesAtTurn(two, true, new int[]{3, 2, 300, 0, 300, 2});
        assertTrue("keep right: the slight right white, the rest grey", kr != null && st(kr, 0) == 0x3f && st(kr, 1) == 0x37);
        byte[] kls = LaneLogger.carLanesAtTurn(sl, true, new int[]{3, 1, 300, 0, 300, 1});
        assertTrue("keep left with an sl piece: sl only", kls != null && st(kls, 0) == 0x03 && st(kls, 1) == 0x01 && st(kls, 2) == 0x03);
        // Every straight lane also goes the other way: the straight pieces of all of them
        byte[] allOther = carFrame(new int[]{0x0f, 0x0f}, new int[][]{{0x01, 0x03}, {0x01, 0x02}});
        byte[] ka = LaneLogger.carLanesAtTurn(allOther, true, new int[]{3, 1, 300, 0, 300, 1});
        assertTrue("keep left, every straight lane also goes right: all the straight pieces",
                ka != null && st(ka, 0) == 0x0d && st(ka, 1) == 0x0d);
        // No straight or slight piece: none (never a turn or U-turn)
        byte[] turnsOnly = carFrame(new int[]{0x01, 0x01}, new int[][]{{0x07}, {0x03}});
        assertTrue("keep left with only turn pieces: none", LaneLogger.carLanesAtTurn(turnsOnly, true, new int[]{3, 1, 300, 0, 300, 1}) == null);
        assertTrue("keep, the car's distance in tenths: none yet", LaneLogger.carLanesAtTurn(two, false, new int[]{3, 1, 300, 0, 300, 1}) == null);

        // No guidance: roundabouts, other maneuvers, no side, a side on a straight-on maneuver
        int[][] none = {{11, 2}, {12, 2}, {13, 1}, {19, 2}, {16, 2}, {0, 2}, {1, 2}, {4, 3}, {4, 0}, {3, 3}, {9, 0},
                {14, 2}, {2, 1}, {10, 2}};
        for (int[] n : none) {
            assertTrue("no direction for " + n[0] + "/" + n[1], LaneLogger.turnDirections(n[0], n[1]) == null);
            assertTrue("no guidance for " + n[0] + "/" + n[1], LaneLogger.carLanesAtTurn(car, true, new int[]{n[0], n[1], 300}) == null);
        }
        // No piece going the maneuver's way: [S | S+sr | sr] for a fork left or a right turn
        byte[] noLeft = carFrame(new int[]{0x01, 0x05, 0x01}, new int[][]{{0x01}, {0x16, 0x17}, {0x02}});
        assertTrue("fork left with no sl or L piece: none", LaneLogger.carLanesAtTurn(noLeft, true, new int[]{9, 1, 200}) == null);
        assertTrue("turn right with no R piece: none", LaneLogger.carLanesAtTurn(noLeft, true, new int[]{4, 2, 200}) == null);
        // A piece that can't be decoded: none
        byte[] odd = carFrame(new int[]{0x01, 0x01}, new int[][]{{0x7f}, {0x03}});
        assertTrue("an undecodable piece: none", LaneLogger.carLanesAtTurn(odd, true, new int[]{4, 2, 300}) == null);
        // The junction's verdict: at the turn within max(40 m, 25 %) of its distance, either way;
        // before it more than 150 m short of it; else unsure (no claim)
        assertEquals("300 m vs 375 m (75 m, 25 %): at the turn", LaneLogger.VERDICT_TURN, LaneLogger.verdictFor(300, 375, true));
        assertEquals("300 m vs 225 m: at the turn", LaneLogger.VERDICT_TURN, LaneLogger.verdictFor(300, 225, true));
        assertEquals("300 m vs 376 m: unsure", LaneLogger.VERDICT_UNSURE, LaneLogger.verdictFor(300, 376, true));
        assertEquals("300 m vs 224 m: unsure", LaneLogger.VERDICT_UNSURE, LaneLogger.verdictFor(300, 224, true));
        assertEquals("100 m vs 140 m (40 m): at the turn", LaneLogger.VERDICT_TURN, LaneLogger.verdictFor(100, 140, true));
        assertEquals("100 m vs 141 m: unsure", LaneLogger.VERDICT_UNSURE, LaneLogger.verdictFor(100, 141, true));
        assertEquals("100 m vs 600 m (the junction beyond the turn): unsure", LaneLogger.VERDICT_UNSURE, LaneLogger.verdictFor(100, 600, true));
        assertEquals("350 m vs 200 m (150 m short): unsure", LaneLogger.VERDICT_UNSURE, LaneLogger.verdictFor(350, 200, true));
        assertEquals("351 m vs 200 m (151 m short): before", LaneLogger.VERDICT_BEFORE, LaneLogger.verdictFor(351, 200, true));
        assertEquals("the same junction 96 m apart (the most measured, 370 m vs 274 m): unsure, no claim",
                LaneLogger.VERDICT_UNSURE, LaneLogger.verdictFor(370, 274, true));
        assertEquals("a junction 161 m before the turn (the least measured): before", LaneLogger.VERDICT_BEFORE, LaneLogger.verdictFor(252, 91, true));
        // The car's distance in tenths: only "before" can be told
        assertEquals("in tenths, 161 m short: before", LaneLogger.VERDICT_BEFORE, LaneLogger.verdictFor(483, 322, false));
        assertEquals("in tenths, 0 m apart: not yet", LaneLogger.VERDICT_NONE, LaneLogger.verdictFor(322, 322, false));
        assertEquals("in tenths, 100 m apart: not yet", LaneLogger.VERDICT_NONE, LaneLogger.verdictFor(422, 322, false));
        assertTrue("no maneuver distance: none", LaneLogger.carLanesAtTurn(car, true, null) == null);
        assertTrue("the car's distance in tenths of a mile or km: none yet", LaneLogger.carLanesAtTurn(car, false, new int[]{4, 2, 300}) == null);
        assertTrue("no car frame: none", LaneLogger.carLanesAtTurn(null, true, new int[]{4, 2, 300}) == null);
    }

    /**
     * The guidance in the frames an app with no lanes gets (ABRP): at its turn's junction the
     * pieces going its way highlighted (white at night, blue by day) and the rest grey; at a
     * junction before the turn the straight pieces as before; a junction past the turn, none; and
     * where the junction can't be placed yet (the car's distance in tenths, or the maneuver's
     * distance still to come), its lanes with no piece lit.
     */
    private static void testTurnGuidanceInFrames() throws Exception {
        props("persist.eg.car_lanes", "1", "persist.eg.ar_hud", "1");
        LaneLogger.resetLaneDedupe();
        TurnFormat.resetTrapForTest();
        TurnFormat.setArHudFlagForTest(true);
        TurnFormat.setArSmoothFlagForTest(false);
        TurnFormat.onStatus(0);
        TurnFormat.onStatus(1);
        LaneLogger.setMockNowForTest(1000L);
        TurnFormat.setMockNowForTest(1000L);
        byte[] stock0 = new byte[81];
        stock0[0] = (byte) 0xf1;
        // [S+L | S+R], the right turn's junction 137 m on, the app's turn at 152 m
        byte[] car = carFrame(new int[]{0x05, 0x05}, new int[][]{{0x09, 0x0c}, {0x10, 0x12}});
        TurnFormat.onNextTurn(4, 2, -1);
        TurnFormat.onNextTurnDistance(152, 500000, 6);
        LaneLogger.logDist(152, 500000, 6);
        LaneLogger.onCarFrameForTest(car);
        LaneLogger.onCarDistForTest(new int[]{450, 3, 0});
        LaneLogger.setNightForTest(1);
        byte[] night = LaneLogger.buildLaneFrame("", stock0);
        assertTrue("at the turn's junction: car-all", LaneLogger.isCarAllActiveForTest());
        assertEquals("at night: straight and left grey", 0x0f, st(night, 0));
        assertEquals("at night: straight grey, the right turn white", 0x07, st(night, 1));
        LaneLogger.setNightForTest(0);
        byte[] day = LaneLogger.buildLaneFrame("", stock0);
        assertEquals("by day: grey stays grey", 0x0f, st(day, 0));
        assertEquals("by day: the right turn blue", 0x0b, st(day, 1));
        LaneLogger.setNightForTest(1);

        // The car's distance in tenths of a mile (0.1 mi, 161 m) matches too, but too coarsely: none lit
        LaneLogger.onCarDistForTest(new int[]{0, 2, 1});
        byte[] coarse = LaneLogger.buildLaneFrame("", stock0);
        assertTrue("the car's distance in tenths of a mile: its lanes, none lit", st(coarse, 0) == 0x0f && st(coarse, 1) == 0x0f);
        LaneLogger.onCarFrameForTest(new byte[]{(byte) 0xf1, 0});
        LaneLogger.onCarFrameForTest(car);
        LaneLogger.onCarDistForTest(new int[]{450, 3, 0});

        // A junction clearly before the turn (the turn 450 m on, its maneuver repeated after the jump):
        // the straight pieces, as before
        TurnFormat.onNextTurnDistance(150, 500000, 6);
        LaneLogger.logDist(450, 1500000, 6);
        TurnFormat.onNextTurnDistance(450, 1500000, 6);
        TurnFormat.onNextTurn(4, 2, -1);
        byte[] before = LaneLogger.buildLaneFrame("", stock0);
        assertEquals("before the turn: straight white, left grey", 0x0d, st(before, 0));
        assertEquals("before the turn: straight white, right grey", 0x0d, st(before, 1));

        // The maneuver changes before its distance: none lit, not the old turn's direction
        TurnFormat.onNextTurn(4, 1, -1);
        LaneLogger.logDist(140, 450000, 6);
        byte[] pending = LaneLogger.buildLaneFrame("", stock0);
        assertTrue("a new maneuver before its distance: its lanes, none lit", st(pending, 0) == 0x0f && st(pending, 1) == 0x0f);
        TurnFormat.onNextTurnDistance(140, 450000, 6);
        byte[] left = LaneLogger.buildLaneFrame("", stock0);
        assertEquals("its distance came: the left turn white", 0x07, st(left, 0));
        assertEquals("its distance came: the right lane grey", 0x0f, st(left, 1));

        // The app's turn 140 m on and the car's junction 457 m on, past it: the box empty
        LaneLogger.onCarDistForTest(new int[]{1500, 3, 0});
        byte[] beyond = LaneLogger.buildLaneFrame("", stock0);
        assertEquals("the junction past the turn: no lanes", 0, beyond[1] & 0xff);

        // The verdict holds for the junction: closer, still empty
        LaneLogger.onCarDistForTest(new int[]{790, 3, 0});
        assertEquals("past holds for the junction", 0, LaneLogger.buildLaneFrame("", stock0)[1] & 0xff);

        // A next junction 100 m beyond the turn (it may be the turn's own, the two maps placing it
        // apart): its lanes, none lit
        LaneLogger.onCarFrameForTest(new byte[]{(byte) 0xf1, 0});
        LaneLogger.onCarFrameForTest(car);
        LaneLogger.onCarDistForTest(new int[]{790, 3, 0});
        byte[] apart = LaneLogger.buildLaneFrame("", stock0);
        assertTrue("100 m beyond the turn: its lanes, none lit", st(apart, 0) == 0x0f && st(apart, 1) == 0x0f);

        LaneLogger.setNightForTest(-1);
        TurnFormat.onStatus(0);
        TurnFormat.setMockNowForTest(null);
        LaneLogger.setMockNowForTest(null);
        TurnFormat.setArHudFlagForTest(false);
        TurnFormat.resetTrapForTest();
        LaneLogger.resetLaneDedupe();
        props();
    }

    /**
     * Google Maps' exit with car junctions before it inside its window: the 3D exit starts at once;
     * each junction shows its lanes (straight on lit) while it is ahead, the box is empty between
     * them, and Maps' own lanes come at 0.3 mi.
     */
    private static void testJunctionLanesStopOnceTurnStarted() throws Exception {
        props("persist.eg.car_lanes", "1", "persist.eg.ar_hud", "1");
        LaneLogger.resetLaneDedupe();
        TurnFormat.resetTrapForTest();
        TurnFormat.setArHudFlagForTest(true);
        TurnFormat.setArSmoothFlagForTest(false);
        TurnFormat.onStatus(0);
        TurnFormat.onStatus(1);
        LaneLogger.setMockNowForTest(2000L);
        TurnFormat.setMockNowForTest(2000L);
        String maps4 = "0401010000010100000202010002020000";
        byte[] stock = new byte[81];
        stock[0] = (byte) 0xf1;
        stock[1] = 4;
        byte[] car = carFrame(new int[]{0x01, 0x01, 0x01, 0x01, 0x05}, new int[][]{{0x01}, {0x01}, {0x01}, {0x01}, {0x10, 0x13}});

        // An exit at 1,760 m (inside its 1,770 m window) with the car's junction 244 m on: the 3D exit at once
        TurnFormat.onRawManeuver(24, -1, -1);
        TurnFormat.onNextTurn(8, 2, -1);
        LaneLogger.buildLaneFrame(maps4, stock); // Maps' lanes first, their distance a few ms later
        LaneLogger.logDist(1760, 1100, 5);
        TurnFormat.onNextTurnDistance(1760, 1100, 5);
        LaneLogger.onCarFrameForTest(car);
        LaneLogger.onCarDistForTest(new int[]{800, 3, 0});
        TurnFormat.formatTBT(81, 65535, 30.0f, 1.1f, 2, 32);
        assertEquals("the exit doesn't wait: the 3D exit", 17, TurnFormat.getTbtDisplayType());
        byte[] junction = LaneLogger.buildLaneFrame(maps4, stock);
        assertEquals("the junction's 5 lanes, not Maps' 4", 5, junction[1] & 0xff);
        assertTrue("its straight lanes lit, the right branch grey", st(junction, 0) == 0x01 && st(junction, 4) == 0x0d);

        // The junction clears: an empty box, the 3D exit stays
        LaneLogger.onCarFrameForTest(new byte[]{(byte) 0xf1, 0});
        LaneLogger.logDist(1493, 900, 5);
        TurnFormat.onNextTurnDistance(1493, 900, 5);
        TurnFormat.formatTBT(81, 65535, 30.0f, 0.9f, 2, 32);
        assertEquals("the 3D exit", 17, TurnFormat.getTbtDisplayType());
        assertEquals("between junctions: an empty box", 0, LaneLogger.buildLaneFrame(maps4, stock)[1] & 0xff);

        // Another junction 274 m on with the exit at 606 m: its lanes
        LaneLogger.onCarFrameForTest(car);
        LaneLogger.onCarDistForTest(new int[]{900, 3, 0});
        LaneLogger.logDist(606, 400, 5);
        TurnFormat.onNextTurnDistance(606, 400, 5);
        TurnFormat.formatTBT(81, 65535, 30.0f, 0.4f, 2, 32);
        assertEquals("a junction after the start: still the 3D exit", 17, TurnFormat.getTbtDisplayType());
        assertEquals("the next junction's 5 lanes", 5, LaneLogger.buildLaneFrame(maps4, stock)[1] & 0xff);
        assertTrue("... car-all", LaneLogger.isCarAllActiveForTest());

        // Cleared, the exit at 0.3 mi: Maps' own lanes
        LaneLogger.onCarFrameForTest(new byte[]{(byte) 0xf1, 0});
        LaneLogger.logDist(480, 300, 5);
        TurnFormat.onNextTurnDistance(480, 300, 5);
        assertEquals("from 0.3 mi: Maps' 4 lanes", 4, LaneLogger.buildLaneFrame(maps4, stock)[1] & 0xff);
        assertTrue("... not car-all", !LaneLogger.isCarAllActiveForTest());

        TurnFormat.onStatus(0);
        TurnFormat.setMockNowForTest(null);
        LaneLogger.setMockNowForTest(null);
        TurnFormat.setArHudFlagForTest(false);
        TurnFormat.resetTrapForTest();
        LaneLogger.resetLaneDedupe();
        props();
    }

    /**
     * The lane probe (debug.eg.lane_probe): unset, nothing changes; set while the box has a
     * cluster, the box is exactly its frame, uncoloured, whatever the car says; unset again, the
     * box is built as before.
     */
    private static void testLaneProbe() throws Exception {
        class LaneCluster extends NavigationCluster {
            int laneCalls = 0;
            byte[] last = null;
            @Override public void updateLaneInfo(byte[] f) { laneCalls++; last = f; }
            @Override public void updateRemainDis(int d, int u, int ten, int tg) {}
        }
        assertTrue("lane probe value: empty is off", LaneLogger.parseLaneProbe("") == null && LaneLogger.parseLaneProbe(null) == null);
        assertTrue("lane probe value: not hex, odd length and one byte are off", LaneLogger.parseLaneProbe("f1zz") == null
                && LaneLogger.parseLaneProbe("f1010") == null && LaneLogger.parseLaneProbe("f1") == null);
        assertTrue("lane probe value: another first byte is off", LaneLogger.parseLaneProbe("f20100") == null);
        assertTrue("lane probe value: nine lanes are off", LaneLogger.parseLaneProbe("f109") == null);
        StringBuilder longer = new StringBuilder("f101");
        while (longer.length() < 88) longer.append("00");
        assertTrue("lane probe value: 44 bytes are off", LaneLogger.parseLaneProbe(longer.toString()) == null);
        assertTrue("lane probe value: 43 bytes pass", LaneLogger.parseLaneProbe(longer.substring(0, 86)) != null);
        String v = "f103001501050000000000000000000000000007282901000010";
        byte[] p = LaneLogger.parseLaneProbe(" " + v.toUpperCase() + " ");
        assertTrue("lane probe value: 81 bytes", p != null && p.length == 81);
        assertTrue("lane probe value: count, statuses and pieces in place", (p[1] & 0xff) == 3 && st(p, 0) == 0x15
                && (p[19] & 0xff) == 0x07 && (p[20] & 0xff) == 0x28 && (p[21] & 0xff) == 0x29 && (p[25] & 0xff) == 0x10 && p[26] == 0);

        byte[] car = carFrame(new int[]{0x01, 0x01, 0x05}, new int[][]{{0x07}, {0x01}, {0x10, 0x12}});
        byte[] stock0 = new byte[81];
        stock0[0] = (byte) 0xf1;
        props("persist.eg.car_lanes", "1", "persist.eg.ar_hud", "1");
        TurnFormat.setArHudFlagForTest(true);
        TurnFormat.setArSmoothFlagForTest(false);
        TurnFormat.resetTrapForTest();
        LaneLogger.resetLaneDedupe();
        LaneLogger.stopLaneProbe();
        LaneLogger.setNightForTest(0);
        LaneCluster lc = new LaneCluster();
        TurnFormat.setSmoothHandlerForTest(null, lc);
        TurnFormat.setMockNowForTest(1000L);
        LaneLogger.setMockNowForTest(1000L);
        TurnFormat.onStatus(1);
        TurnFormat.onNextTurn(8, 2, -1);
        TurnFormat.onNextTurnDistance(4506, 2800, 5);
        LaneLogger.logDist(4506, 2800, 5);
        LaneLogger.buildLaneFrame("", stock0);
        LaneLogger.onLanesDispatched(lc, false, 2.8f, 2);

        LaneLogger.laneProbe();
        assertEquals("unset: nothing sent", 0, lc.laneCalls);
        assertTrue("unset: nothing written back", "".equals(android.os.SystemProperties.get(LaneLogger.LANE_PROBE_SEEN_PROP, "")));

        android.os.SystemProperties.setForTest(LaneLogger.LANE_PROBE_PROP, v);
        LaneLogger.laneProbe();
        assertEquals("set: sent at once", 1, lc.laneCalls);
        assertTrue("set: exactly the frame, white left white in daylight", lc.last != null && lc.last.length == 81
                && java.util.Arrays.equals(lc.last, p));
        assertTrue("set: written back", v.equals(android.os.SystemProperties.get(LaneLogger.LANE_PROBE_SEEN_PROP, "")));
        LaneLogger.laneProbe();
        assertEquals("unchanged: not sent again", 1, lc.laneCalls);

        // The car's own lanes arrive: the probe's frame stays
        LaneLogger.setMockNowForTest(2500L);
        LaneLogger.onCarFrameForTest(car);
        LaneLogger.onCarDistForTest(new int[]{600, 3, 0});
        LaneLogger.refreshCarAllLanesForTest();
        assertEquals("the car's lanes during a probe: nothing sent", 1, lc.laneCalls);
        LaneLogger.buildLaneFrame("", stock0);
        LaneLogger.sendLanes(null, lc, "", stock0, 2.8f, 2);
        assertEquals("the phone's lane message during a probe: the same frame isn't sent again", 1, lc.laneCalls);

        android.os.SystemProperties.setForTest(LaneLogger.LANE_PROBE_PROP, "f1020001010000000000000000000000000000010000030000");
        LaneLogger.laneProbe();
        assertEquals("changed: sent", 2, lc.laneCalls);
        assertTrue("changed: two lanes", (lc.last[1] & 0xff) == 2 && (lc.last[22] & 0xff) == 0x03);

        android.os.SystemProperties.setForTest(LaneLogger.LANE_PROBE_PROP, "lanes");
        LaneLogger.laneProbe();
        assertTrue("refused: written back as off", "off".equals(android.os.SystemProperties.get(LaneLogger.LANE_PROBE_SEEN_PROP, "")));
        assertEquals("refused: the box is the car's lanes again", 3, lc.last[1] & 0xff);
        assertTrue("refused: built as ever (straight on blue in daylight, the left grey)", st(lc.last, 0) == 0x03 && st(lc.last, 1) == 0x02);

        android.os.SystemProperties.setForTest(LaneLogger.LANE_PROBE_PROP, v);
        LaneLogger.laneProbe();
        assertTrue("set again: the frame", java.util.Arrays.equals(lc.last, p));
        // Moving: the probe reads as unset, the car's lanes are back; stopped, the probe again
        TurnFormat.onVehicleSpeed(30, true);
        LaneLogger.laneProbe();
        assertTrue("moving: nothing written back", "".equals(android.os.SystemProperties.get(LaneLogger.LANE_PROBE_SEEN_PROP, "")));
        assertTrue("moving: the car's lanes", (lc.last[1] & 0xff) == 3);
        TurnFormat.onVehicleSpeed(0, true);
        LaneLogger.laneProbe();
        assertTrue("stopped: the probe's frame again", java.util.Arrays.equals(lc.last, p));
        TurnFormat.onVehicleSpeed(0, false);
        android.os.SystemProperties.setForTest(LaneLogger.LANE_PROBE_PROP, "");
        LaneLogger.laneProbe();
        assertTrue("unset: nothing written back", "".equals(android.os.SystemProperties.get(LaneLogger.LANE_PROBE_SEEN_PROP, "")));
        assertTrue("unset: the car's lanes again", (lc.last[1] & 0xff) == 3 && st(lc.last, 1) == 0x02);

        LaneLogger.stopLaneProbe();
        LaneLogger.setNightForTest(-1);
        TurnFormat.onStatus(0);
        TurnFormat.setMockNowForTest(null);
        LaneLogger.setMockNowForTest(null);
        TurnFormat.setArHudFlagForTest(false);
        TurnFormat.resetTrapForTest();
        LaneLogger.resetLaneDedupe();
        props();
    }

    private static java.util.List<LaneLogger.LaneDir> lane(int[] shapes, int highlighted) {
        java.util.List<LaneLogger.LaneDir> l = new java.util.ArrayList<LaneLogger.LaneDir>();
        for (int s : shapes) l.add(new LaneLogger.LaneDir(s, s == highlighted));
        return l;
    }

    /** At the turn, the app's highlighted lanes narrow the car's lanes going that way (carLanesPicked). */
    /**
     * Through the box's build: an exit at the car's junction for the turn, the car's lanes
     * [S | S | S+sr | sr], the app's the same with only the shared lane's slight right highlighted:
     * only that lane's slight right piece is white. With both slight right lanes highlighted, both
     * are white.
     */
    private static void testPickedLanesThroughBuild() throws Exception {
        String laneHex = "040101000001010000020200000202000000";
        byte[] stock0 = new byte[81];
        stock0[0] = (byte) 0xf1;
        byte[] car = carFrame(new int[]{0x01, 0x01, 0x05, 0x01}, new int[][]{{0x01}, {0x01}, {0x10, 0x13}, {0x13}});
        String straightLane = "1a040a020801";
        String srLane = "1a040a020803";
        String srPickedLane = "1a060a0408031001";
        String sharedPicked = "1a0a0a0408031001" + "0a020801";
        String sharedLane = "1a080a020803" + "0a020801";
        String[][] steps = {
            {"0a1e" + straightLane + straightLane + sharedPicked + srLane, "one"},
            {"0a20" + straightLane + straightLane + sharedPicked + srPickedLane, "both"},
        };
        assertEquals("step lengths", 0x1e * 2, (straightLane + straightLane + sharedPicked + srLane).length());
        assertEquals("step lengths", 0x20 * 2, (straightLane + straightLane + sharedPicked + srPickedLane).length());
        for (String[] step : steps) {
            props("persist.eg.car_lanes", "1", "persist.eg.ar_hud", "1", "persist.eg.aa_lanes", "1");
            LaneLogger.resetSwitchCachesForTest();
            TurnFormat.setArHudFlagForTest(true);
            TurnFormat.setArSmoothFlagForTest(false);
            TurnFormat.resetTrapForTest();
            TurnFormat.onStatus(0);
            LaneLogger.resetLaneDedupe();
            LaneLogger.onCarFrameForTest(new byte[]{(byte) 0xf1, 0});
            TurnFormat.setMockNowForTest(1000L);
            LaneLogger.setMockNowForTest(1000L);
            TurnFormat.onStatus(1);
            TurnFormat.onNextTurn(8, 2, -1);
            LaneLogger.logDist(483, 300, 4);
            TurnFormat.onNextTurnDistance(483, 300, 4);
            TurnFormat.formatTBT(81, 65535, 30.0f, 0.3f, 2, 32);
            LaneLogger.onNavDump("S 14 " + step[0]);
            LaneLogger.buildLaneFrame(laneHex, stock0);
            LaneLogger.logDist(300, 200, 4);
            TurnFormat.onNextTurnDistance(300, 200, 4);
            LaneLogger.onCarFrameForTest(car);
            LaneLogger.onCarDistForTest(new int[]{850, 3, 0});
            byte[] box = LaneLogger.buildLaneFrame(laneHex, stock0);
            String who = step[1] + " picked: ";
            assertEquals(who + "the car's junction for the turn", LaneLogger.VERDICT_TURN, LaneLogger.junctionVerdictForTest());
            assertEquals(who + "the car's 4 lanes", 4, box[1] & 0xff);
            assertEquals(who + "the straight lanes grey", 0x03, st(box, 0));
            assertEquals(who + "... both", 0x03, st(box, 1));
            assertEquals(who + "the shared lane: straight grey, slight right white", 0x07, st(box, 2));
            assertEquals(who + "the slight right lane", "one".equals(step[1]) ? 0x03 : 0x01, st(box, 3));
        }
        System.out.println("PASS: through the box's build, the app's one picked lane narrows the car's lanes at the turn.");
    }

    /**
     * A lane that goes both left and sharp left (or right and sharp right): only the arrow the app
     * highlights, or the maneuver's kind for an app without lanes.
     */
    private static void testPlainOrSharp() throws Exception {
        // [L+sharp L+U | S | S+R]
        byte[] left = carFrame(new int[]{0x15, 0x01, 0x05}, new int[][]{{0x07, 0x28, 0x29}, {0x01}, {0x10, 0x12}});
        // [S+short L | S+R+sharp R]
        byte[] right = carFrame(new int[]{0x05, 0x15}, new int[][]{{0x09, 0x0c}, {0x2a, 0x2c, 0x2d}});
        int[] one = {1}, plainSharp = {4, 6}, rightLane = {1, 5}, rightBoth = {5, 7}, leftLane = {1, 4};
        byte[] plain = LaneLogger.carLanesTowardAppForTest(left, lanes(lane(plainSharp, 4), lane(one, -1), lane(rightLane, -1)));
        assertEquals("left highlighted: the left arrow only", 0x3d, st(plain, 0));
        assertTrue("... the other lanes grey", st(plain, 1) == 0x03 && st(plain, 2) == 0x0f);
        assertTrue("... the pieces kept", (plain[19] & 0xff) == 0x07 && (plain[20] & 0xff) == 0x28 && (plain[21] & 0xff) == 0x29);
        assertEquals("sharp left highlighted: the sharp left arrow only", 0x37,
                st(LaneLogger.carLanesTowardAppForTest(left, lanes(lane(plainSharp, 6), lane(one, -1), lane(rightLane, -1))), 0));
        assertEquals("the app's lane has no sharp left: the left arrow only", 0x3d,
                st(LaneLogger.carLanesTowardAppForTest(left, lanes(lane(new int[]{4}, 4), lane(one, -1), lane(rightLane, -1))), 0));
        java.util.List<LaneLogger.LaneDir> bothLit = new java.util.ArrayList<LaneLogger.LaneDir>();
        bothLit.add(new LaneLogger.LaneDir(4, true));
        bothLit.add(new LaneLogger.LaneDir(6, true));
        assertEquals("both highlighted: both", 0x35,
                st(LaneLogger.carLanesTowardAppForTest(left, lanes(bothLit, lane(one, -1), lane(rightLane, -1))), 0));
        byte[] r = LaneLogger.carLanesTowardAppForTest(right, lanes(lane(leftLane, -1), lane(rightBoth, 5)));
        assertTrue("right highlighted: the right arrow only", st(r, 0) == 0x0f && st(r, 1) == 0x37);
        assertEquals("sharp right highlighted: the sharp right arrow only", 0x1f,
                st(LaneLogger.carLanesTowardAppForTest(right, lanes(lane(leftLane, -1), lane(rightBoth, 7))), 1));
        // A lane with one of the two keeps it, whichever the app calls it
        byte[] onlySharp = carFrame(new int[]{0x05, 0x01}, new int[][]{{0x25, 0x28}, {0x2a}});
        assertEquals("only a sharp left arrow, left highlighted: it stays", 0x07,
                st(LaneLogger.carLanesTowardAppForTest(onlySharp, lanes(lane(leftLane, 4), lane(one, -1))), 0));
        byte[] onlyPlain = carFrame(new int[]{0x05, 0x01}, new int[][]{{0x25, 0x27}, {0x2a}});
        assertEquals("only a left arrow, sharp left highlighted: it stays", 0x07,
                st(LaneLogger.carLanesTowardAppForTest(onlyPlain, lanes(lane(new int[]{1, 6}, 6), lane(one, -1))), 0));

        // Every sharp piece the cluster draws, beside a plain one of its side
        for (int code : new int[]{0x06, 0x0b, 0x1b, 0x28, 0x32}) {
            byte[] f = carFrame(new int[]{0x05}, new int[][]{{0x07, code}});
            assertEquals("sharp left piece 0x" + Integer.toHexString(code), 0x0d, st(LaneLogger.carLanesTowardAppForTest(f, lanes(lane(plainSharp, 4))), 0));
        }
        for (int code : new int[]{0x04, 0x11, 0x19, 0x2d, 0x36}) {
            byte[] f = carFrame(new int[]{0x05}, new int[][]{{0x03, code}});
            assertEquals("sharp right piece 0x" + Integer.toHexString(code), 0x0d, st(LaneLogger.carLanesTowardAppForTest(f, lanes(lane(rightBoth, 5))), 0));
        }

        // An app without lanes: by its maneuver
        assertEquals("a left turn: the left arrow", 0x3d, st(LaneLogger.carLanesAtTurn(left, true, new int[]{4, 1, 300}), 0));
        assertEquals("a slight left, no slight arrow: the left arrow", 0x3d, st(LaneLogger.carLanesAtTurn(left, true, new int[]{3, 1, 300}), 0));
        assertEquals("a sharp left: the sharp left arrow", 0x37, st(LaneLogger.carLanesAtTurn(left, true, new int[]{5, 1, 300}), 0));
        assertEquals("a U-turn: its arrow, as before", 0x1f, st(LaneLogger.carLanesAtTurn(left, true, new int[]{6, 1, 300}), 0));
        assertEquals("a right turn: the right arrow", 0x37, st(LaneLogger.carLanesAtTurn(right, true, new int[]{4, 2, 300}), 1));
        assertEquals("a sharp right: the sharp right arrow", 0x1f, st(LaneLogger.carLanesAtTurn(right, true, new int[]{5, 2, 300}), 1));

        // Through the box's build: a slight left at the car's junction for the turn, the app's
        // lanes [L+sharp L | S | S+R] with the left highlighted
        String step = "0a1c" + "1a0a" + "0a0408041001" + "0a020806" + "1a040a020801" + "1a080a020801" + "0a020805";
        assertEquals("step length", 0x1c * 2, step.length() - 4);
        String laneHex = "03020706000101000001010300";
        byte[] stock0 = new byte[81];
        stock0[0] = (byte) 0xf1;
        props("persist.eg.car_lanes", "1", "persist.eg.ar_hud", "1", "persist.eg.aa_lanes", "1");
        LaneLogger.resetSwitchCachesForTest();
        TurnFormat.setArHudFlagForTest(true);
        TurnFormat.setArSmoothFlagForTest(false);
        TurnFormat.resetTrapForTest();
        TurnFormat.onStatus(0);
        LaneLogger.resetLaneDedupe();
        LaneLogger.onCarFrameForTest(new byte[]{(byte) 0xf1, 0});
        TurnFormat.setMockNowForTest(1000L);
        LaneLogger.setMockNowForTest(1000L);
        TurnFormat.onStatus(1);
        TurnFormat.onNextTurn(3, 1, -1);
        TurnFormat.onNextTurnDistance(483, 300, 4);
        TurnFormat.formatTBT(71, 65535, 330.0f, 0.3f, 2, 32);
        LaneLogger.onNavDump("S 30 " + step);
        LaneLogger.buildLaneFrame(laneHex, stock0);
        TurnFormat.onNextTurnDistance(300, 200, 4);
        LaneLogger.onCarFrameForTest(left);
        LaneLogger.onCarDistForTest(new int[]{850, 3, 0});
        byte[] box = LaneLogger.buildLaneFrame(laneHex, stock0);
        assertEquals("through the build: the car's junction for the turn", LaneLogger.VERDICT_TURN, LaneLogger.junctionVerdictForTest());
        assertEquals("through the build: the car's sharp left piece is there", 0x28, box[20] & 0xff);
        assertEquals("through the build: the left arrow only", 0x3d, st(box, 0));
        assertTrue("through the build: the other lanes grey", st(box, 1) == 0x03 && st(box, 2) == 0x0f);
        System.out.println("PASS: a lane going both left and sharp left (or right) lights only the arrow of the turn.");
    }

    private static java.util.List<java.util.List<LaneLogger.LaneDir>> lanes(java.util.List<?>... all) {
        java.util.List<java.util.List<LaneLogger.LaneDir>> l = new java.util.ArrayList<java.util.List<LaneLogger.LaneDir>>();
        for (java.util.List<?> x : all) {
            java.util.List<LaneLogger.LaneDir> one = new java.util.ArrayList<LaneLogger.LaneDir>();
            for (Object d : x) one.add((LaneLogger.LaneDir) d);
            l.add(one);
        }
        return l;
    }

    private static void testCarLanesPicked() throws Exception {
        java.util.Set<String> straight = new java.util.HashSet<String>();
        straight.add("S");
        // A keep: the car's [L+sharp L+U | S | S+R], the app's [sl+L | S | S+R] with only the middle lane picked
        byte[] car = carFrame(new int[]{0x15, 0x01, 0x05}, new int[][]{{0x07, 0x28, 0x29}, {0x01}, {0x10, 0x12}});
        java.util.List<java.util.List<LaneLogger.LaneDir>> app = new java.util.ArrayList<java.util.List<LaneLogger.LaneDir>>();
        app.add(lane(new int[]{2, 4}, -1));
        app.add(lane(new int[]{1}, 1));
        app.add(lane(new int[]{1, 5}, -1));
        byte[] lit = LaneLogger.carLanesTowardForTest(car, straight);
        assertTrue("toward straight: both straight lanes white", st(lit, 1) == 0x01 && st(lit, 2) == 0x0d);
        byte[] picked = LaneLogger.carLanesPickedForTest(lit, car, app);
        assertTrue("picked: a frame", picked != null);
        assertTrue("picked: the left lane grey", st(picked, 0) == 0x3f);
        assertTrue("picked: the middle lane white", st(picked, 1) == 0x01);
        assertTrue("picked: the straight-and-right lane all grey", st(picked, 2) == 0x0f);
        assertTrue("picked: pieces kept", (picked[19 + 6] & 0xff) == 0x10 && (picked[20 + 6] & 0xff) == 0x12);

        // The app picks every lane going that way: nothing to narrow
        java.util.List<java.util.List<LaneLogger.LaneDir>> both = new java.util.ArrayList<java.util.List<LaneLogger.LaneDir>>();
        both.add(lane(new int[]{2, 4}, -1));
        both.add(lane(new int[]{1}, 1));
        both.add(lane(new int[]{1, 5}, 1));
        assertTrue("both picked: unchanged", LaneLogger.carLanesPickedForTest(lit, car, both) == null);

        // A different count of lanes: they can't be lined up
        java.util.List<java.util.List<LaneLogger.LaneDir>> two = new java.util.ArrayList<java.util.List<LaneLogger.LaneDir>>();
        two.add(lane(new int[]{1}, 1));
        two.add(lane(new int[]{1, 5}, -1));
        assertTrue("other count: unchanged", LaneLogger.carLanesPickedForTest(lit, car, two) == null);

        // A lane with no direction in common: not lined up
        java.util.List<java.util.List<LaneLogger.LaneDir>> off = new java.util.ArrayList<java.util.List<LaneLogger.LaneDir>>();
        off.add(lane(new int[]{5}, -1));
        off.add(lane(new int[]{1}, 1));
        off.add(lane(new int[]{1, 5}, -1));
        assertTrue("no shared direction: unchanged", LaneLogger.carLanesPickedForTest(lit, car, off) == null);

        // The app picks a lane the car's lanes don't light that way: unchanged
        java.util.List<java.util.List<LaneLogger.LaneDir>> wrong = new java.util.ArrayList<java.util.List<LaneLogger.LaneDir>>();
        wrong.add(lane(new int[]{2, 4}, 4));
        wrong.add(lane(new int[]{1}, 1));
        wrong.add(lane(new int[]{1, 5}, -1));
        assertTrue("a picked lane not lit: unchanged", LaneLogger.carLanesPickedForTest(lit, car, wrong) == null);

        // The app and the car disagree which lanes go that way (the car's middle lane turns left, the
        // app's doesn't): unchanged
        java.util.Set<String> left = new java.util.HashSet<String>();
        left.add("L");
        byte[] carDis = carFrame(new int[]{0x01, 0x05, 0x05}, new int[][]{{0x07}, {0x01, 0x0b}, {0x10, 0x12}});
        java.util.List<java.util.List<LaneLogger.LaneDir>> appDis = new java.util.ArrayList<java.util.List<LaneLogger.LaneDir>>();
        appDis.add(lane(new int[]{4}, 4));
        appDis.add(lane(new int[]{5, 1}, -1));
        appDis.add(lane(new int[]{5}, -1));
        byte[] litDis = LaneLogger.carLanesTowardForTest(carDis, left);
        assertTrue("disagree: both left lanes lit", st(litDis, 0) == 0x01 && st(litDis, 1) == 0x07);
        assertTrue("disagree: unchanged", LaneLogger.carLanesPickedForTest(litDis, carDis, appDis) == null);

        // The app's lane in a place goes the turn's way where the car's doesn't: unchanged
        java.util.List<java.util.List<LaneLogger.LaneDir>> shifted = new java.util.ArrayList<java.util.List<LaneLogger.LaneDir>>();
        shifted.add(lane(new int[]{1}, 1));
        shifted.add(lane(new int[]{1, 5}, 1));
        shifted.add(lane(new int[]{5}, -1));
        byte[] carShift = carFrame(new int[]{0x15, 0x01, 0x05}, new int[][]{{0x01, 0x07, 0x29}, {0x01}, {0x10, 0x12}});
        byte[] litShift = LaneLogger.carLanesTowardForTest(carShift, straight);
        assertTrue("shifted: unchanged", LaneLogger.carLanesPickedForTest(litShift, carShift, shifted) == null);

        // A slight-right lane picked where it is the only lane going that way: unchanged
        java.util.Set<String> slightRight = new java.util.HashSet<String>();
        slightRight.add("sr");
        byte[] fork = carFrame(new int[]{0x01, 0x05}, new int[][]{{0x07}, {0x02, 0x03}});
        java.util.List<java.util.List<LaneLogger.LaneDir>> forkApp = new java.util.ArrayList<java.util.List<LaneLogger.LaneDir>>();
        forkApp.add(lane(new int[]{4}, -1));
        forkApp.add(lane(new int[]{3, 5}, 3));
        byte[] forkLit = LaneLogger.carLanesTowardForTest(fork, slightRight);
        assertTrue("one lane going that way: unchanged", LaneLogger.carLanesPickedForTest(forkLit, fork, forkApp) == null);
        System.out.println("PASS: the app's picked lanes narrow the car's lanes at the turn when they line up.");
    }

    private static void testCarLanesStraightOrUnlit() throws Exception {
        java.util.Set<String> straight = java.util.Collections.singleton("S");
        // The car's own frame: [L | S | S+R], every piece white (as it sends them)
        byte[] car = carFrame(new int[]{0x01, 0x01, 0x05}, new int[][]{{0x07}, {0x01}, {0x10, 0x12}});
        byte[] unlit = LaneLogger.carLanesUnlit(car);
        assertTrue("unlit: 3 lanes, every piece grey",
                (unlit[1] & 0xff) == 3 && st(unlit, 0) == 0x03 && st(unlit, 1) == 0x03 && st(unlit, 2) == 0x0f);
        assertTrue("pieces kept", (unlit[19 + 6] & 0xff) == 0x10 && (unlit[20 + 6] & 0xff) == 0x12);

        byte[] through = LaneLogger.carLanesTowardForTest(car, straight);
        assertTrue("straight through: left grey", st(through, 0) == 0x03);
        assertTrue("straight through: straight white", st(through, 1) == 0x01);
        assertTrue("straight through: stem white, right branch grey", st(through, 2) == 0x0d);

        // A left lane that also goes sharp left and turns back: [L+sharp L+U | S | S+R]
        byte[] sharp = carFrame(new int[]{0x15, 0x01, 0x05}, new int[][]{{0x07, 0x28, 0x29}, {0x01}, {0x10, 0x12}});
        byte[] sharpOut = LaneLogger.carLanesTowardForTest(sharp, straight);
        assertTrue("left, sharp left and U-turn pieces: that lane all grey", st(sharpOut, 0) == 0x3f);
        assertTrue("left, sharp left and U-turn pieces: straight white", st(sharpOut, 1) == 0x01);
        assertTrue("left, sharp left and U-turn pieces: stem white, right branch grey", st(sharpOut, 2) == 0x0d);
        // Toward the left the U-turn piece stays grey, toward a U-turn only it is white
        java.util.Set<String> left = new java.util.HashSet<String>();
        left.add("L");
        assertTrue("toward the left, plain or sharp: left and sharp left white, the U-turn piece grey", st(LaneLogger.carLanesTowardForTest(sharp, left), 0) == 0x35);
        java.util.Set<String> back = new java.util.HashSet<String>();
        back.add("U");
        assertTrue("a U-turn: only the U-turn piece white", st(LaneLogger.carLanesTowardForTest(sharp, back), 0) == 0x1f);
        // Every U-turn piece the cluster draws has a direction
        for (int code : new int[]{0x05, 0x0a, 0x1a, 0x22, 0x23, 0x24, 0x29, 0x2e, 0x33, 0x37, 0x38, 0x39}) {
            byte[] u = LaneLogger.carLanesTowardForTest(carFrame(new int[]{0x01, 0x01}, new int[][]{{code}, {0x01}}), back);
            assertTrue("U-turn piece 0x" + Integer.toHexString(code) + ": white toward a U-turn, the straight lane grey",
                    u != null && st(u, 0) == 0x01 && st(u, 1) == 0x03);
        }

        // An undecodable piece, or nothing straight: none toward straight, so the box greys them all
        assertTrue("undecodable: none", LaneLogger.carLanesTowardForTest(carFrame(new int[]{0x01, 0x01}, new int[][]{{0x7f}, {0x01}}), straight) == null);
        assertTrue("no straight piece: none", LaneLogger.carLanesTowardForTest(carFrame(new int[]{0x01, 0x01}, new int[][]{{0x07}, {0x03}}), straight) == null);
        assertTrue("an empty frame: none", LaneLogger.carLanesTowardForTest(carFrame(new int[0], new int[0][]), straight) == null
                && LaneLogger.carLanesUnlit(carFrame(new int[0], new int[0][])) == null);

        // Approach >5 s kept fresh by car distance updates until 0-lane frame; lane box blanks with no countdown and matches active countdown
        class RemainCluster extends NavigationCluster {
            int dist = -1, unit = -1, tenths = -1;
            @Override
            public void updateRemainDis(int d, int u, int ten, int tg) { dist = d; unit = u; tenths = ten; }
        }
        props("persist.eg.car_lanes", "1", "persist.eg.ar_hud", "1");
        TurnFormat.setArHudFlagForTest(true);
        TurnFormat.setArSmoothFlagForTest(false);
        TurnFormat.resetTrapForTest();
        TurnFormat.onStatus(0);
        LaneLogger.resetLaneDedupe();
        RemainCluster rc = new RemainCluster();
        byte[] stock0 = new byte[81];
        stock0[0] = (byte) 0xf1;
        TurnFormat.setMockNowForTest(1000L);
        LaneLogger.setMockNowForTest(1000L);
        LaneLogger.logDist(1000, 1000, 3);
        LaneLogger.onCarFrameForTest(car);
        LaneLogger.onCarDistForTest(new int[]{500, 3, 0});
        byte[] built = LaneLogger.buildLaneFrame("", stock0);
        assertTrue("car lanes: hasLanes true even with 0 Google lanes", LaneLogger.hasLanes(built));
        LaneLogger.onLanesDispatched(rc, LaneLogger.hasLanes(built), 0.6f, 2);
        assertEquals("car lanes with no countdown: lane box blanks dist", 65535, rc.dist);
        assertEquals("car lanes with no countdown: blank unit 15", 15, rc.unit);
        assertEquals("car lanes with no countdown: blank tenths 15", 15, rc.tenths);
        TurnFormat.onStatus(1);
        TurnFormat.onNextTurn(4, 2, 90);
        TurnFormat.onNextTurnDistance(1000, 1000, 2);
        for (long t = 3000L; t <= 11000L; t += 2000L) {
            TurnFormat.setMockNowForTest(t);
            LaneLogger.setMockNowForTest(t);
            LaneLogger.onCarDistForTest(new int[]{200, 3, 0});
        }
        byte[] stillFresh = LaneLogger.buildLaneFrame("", stock0);
        assertTrue("car lanes: car lanes stay fresh after 10 s of distance updates", LaneLogger.hasLanes(stillFresh));
        LaneLogger.onDistanceChanged(rc, 0.6f, 2);
        assertEquals("car lanes with countdown: lane box shows car junction distance (200 ft)", 200, rc.dist);
        assertEquals("car lanes with countdown: lane box unit ft", 3, rc.unit);
        assertEquals("car lanes with countdown: lane box tenths 0", 0, rc.tenths);
        assertEquals("the junction 61 m on, the turn 1000 m: before it", LaneLogger.VERDICT_BEFORE, LaneLogger.junctionVerdictForTest());
        TurnFormat.setMockNowForTest(20000L);
        LaneLogger.setMockNowForTest(20000L);
        assertEquals("the verdict holds > 5 s without distance updates", LaneLogger.VERDICT_BEFORE, LaneLogger.junctionVerdictForTest());
        TurnFormat.onNextTurnDistance(150, 492, 3);
        assertEquals("... and while the distances drift (150 m vs 61 m)", LaneLogger.VERDICT_BEFORE, LaneLogger.junctionVerdictForTest());
        assertTrue("... the junction's lanes still show", LaneLogger.hasLanes(LaneLogger.buildLaneFrame("", stock0)));
        TurnFormat.setMockNowForTest(11000L);
        LaneLogger.setMockNowForTest(11000L);
        LaneLogger.onCarFrameForTest(new byte[]{(byte) 0xf1, 0});
        assertEquals("a 0-lane frame: no junction", LaneLogger.VERDICT_NONE, LaneLogger.junctionVerdictForTest());
        byte[] cleared = LaneLogger.buildLaneFrame("", stock0);
        assertTrue("car lanes: 0-lane frame ends car lanes", !LaneLogger.hasLanes(cleared));
        LaneLogger.onLanesDispatched(rc, LaneLogger.hasLanes(cleared), 0.6f, 2);
        assertEquals("car lanes: 0-lane frame clears lane box", 65535, rc.dist);

        // Lane box follows distance-first hold (ignores callback-thread jump until maneuver arrives)
        TurnFormat.resetTrapForTest();
        TurnFormat.onStatus(1);
        TurnFormat.onNextTurn(4, 1, 270);
        TurnFormat.onNextTurnDistance(100, 328, 3);
        LaneLogger.buildLaneFrame("0101010000", stock0); // the app's lanes for it, within 0.3 mi
        LaneLogger.onLanesDispatched(rc, true, 328.0f, 3);
        assertEquals("lane box shows initial maneuver distance (100 - 28 = 72 m -> 250 ft)", 250, rc.dist);
        TurnFormat.onNextTurnDistance(1530, 5020, 3); // jumps >40m without maneuver change
        LaneLogger.onDistanceChanged(rc, 5020.0f, 3);
        assertEquals("lane box stays held at 250 ft during distance-first hold", 250, rc.dist);
        TurnFormat.onNextTurn(4, 2, 90);
        TurnFormat.onNextTurnDistance(1500, 4921, 3);
        LaneLogger.onDistanceChanged(rc, 0.9f, 2);
        assertEquals("maneuver and distance agree, 0.9 mi on: the app's lanes aren't due yet, the box is empty", 65535, rc.dist);
        TurnFormat.onNextTurnDistance(450, 1476, 3);
        LaneLogger.onDistanceChanged(rc, 0.3f, 2);
        assertEquals("within 0.3 mi: the app's lanes with the turn's distance (450 - 28 m, 0.3 mi)", 0, rc.dist);
        assertEquals("... 3 tenths", 3, rc.tenths);

        TurnFormat.setMockNowForTest(null);
        LaneLogger.setMockNowForTest(null);
        TurnFormat.setArHudFlagForTest(false);
        TurnFormat.resetTrapForTest();
        TurnFormat.resetFlagCachesForTest();
        LaneLogger.resetLaneDedupe();
        props();
    }

    /**
     * The lane box with an app that sends lanes (Google Maps), like the car's own navigation near a
     * turn: Google sends its lanes for an exit 2.7 km ahead. The box stays empty until a car junction
     * on the way shows its lanes (straight on lit) with its own distance, empties again when the car
     * clears it, and shows Google's lanes with the card's distance from 0.3 mi. At the car's junction
     * for the turn the car's pieces are coloured by Google's highlighted directions. With either
     * switch off, only Google's lanes from 0.3 mi.
     */
    private static void testJunctionLanesBeforeGoogleTurn() throws Exception {
        class RemainCluster extends NavigationCluster {
            int dist = -1, unit = -1, tenths = -1;
            @Override
            public void updateRemainDis(int d, int u, int ten, int tg) { dist = d; unit = u; tenths = ten; }
        }
        String google5 = "050101000001010000010100000202000002020000"; // 3 straight, 2 slight right
        byte[] car = carFrame(new int[]{0x01, 0x01, 0x05}, new int[][]{{0x07}, {0x01}, {0x10, 0x12}});
        byte[] clear = new byte[]{(byte) 0xf1, 0};
        byte[] stock0 = new byte[81];
        stock0[0] = (byte) 0xf1;
        props("persist.eg.car_lanes", "1", "persist.eg.ar_hud", "1");
        TurnFormat.setArHudFlagForTest(true);
        TurnFormat.setArSmoothFlagForTest(false);
        TurnFormat.resetTrapForTest();
        TurnFormat.onStatus(0);
        LaneLogger.resetLaneDedupe();
        RemainCluster rc = new RemainCluster();
        TurnFormat.setMockNowForTest(1000L);
        LaneLogger.setMockNowForTest(1000L);
        TurnFormat.onStatus(1);
        TurnFormat.onNextTurn(8, 2, -1);
        LaneLogger.buildLaneFrame(google5, stock0); // the new lanes wait for their distance
        LaneLogger.logDist(2687, 1700, 4);
        TurnFormat.onNextTurnDistance(2687, 1700, 4);
        byte[] far = LaneLogger.buildLaneFrame(google5, stock0);
        assertEquals("Google's lanes 2.7 km before the exit, no car junction: an empty box", 0, far[1] & 0xff);
        LaneLogger.onDistanceChanged(rc, 1.7f, 2);
        assertEquals("... and a blank distance", 65535, rc.dist);

        LaneLogger.onCarFrameForTest(car);
        LaneLogger.onCarDistForTest(new int[]{850, 3, 0}); // 850 ft = 259 m, 2.4 km before Google's turn
        byte[] junction = LaneLogger.buildLaneFrame(google5, stock0);
        assertEquals("a car junction on the way: before the turn", LaneLogger.VERDICT_BEFORE, LaneLogger.junctionVerdictForTest());
        assertTrue("its 3 lanes", (junction[1] & 0xff) == 3);
        assertTrue("its left lane grey", st(junction, 0) == 0x03);
        assertTrue("its straight lane white", st(junction, 1) == 0x01);
        assertTrue("its straight+right lane: stem white, branch grey", st(junction, 2) == 0x0d);
        LaneLogger.onDistanceChanged(rc, 1.7f, 2);
        assertEquals("the box shows the junction's own distance, 850 ft", 850, rc.dist);
        assertEquals("in feet", 3, rc.unit);
        assertEquals("tenths 0", 0, rc.tenths);

        // Car unit km: the junction's distance in metres (259 m -> 250 m)
        props("persist.eg.car_lanes", "1", "persist.eg.ar_hud", "1", "eg.car.dist_unit", "km");
        TurnFormat.setMockNowForTest(1500L);
        LaneLogger.onDistanceChanged(rc, 1.7f, 2);
        assertEquals("metric rounds 259 m to 250 m", 250, rc.dist);
        assertEquals("in metres", 0, rc.unit);
        props("persist.eg.car_lanes", "1", "persist.eg.ar_hud", "1");

        // The junction's lanes hold with no word from the car for more than 5 s (a red light)
        TurnFormat.setMockNowForTest(9000L);
        LaneLogger.setMockNowForTest(9000L);
        LaneLogger.onDistanceChanged(rc, 1.7f, 2);
        assertEquals("9 s on: still its distance", 850, rc.dist);
        assertTrue("... and its lanes", (LaneLogger.buildLaneFrame(google5, stock0)[1] & 0xff) == 3);

        // The car clears it: the box empties
        LaneLogger.onCarFrameForTest(clear);
        LaneLogger.logDist(2400, 1500, 4);
        TurnFormat.onNextTurnDistance(2400, 1500, 4);
        byte[] after = LaneLogger.buildLaneFrame(google5, stock0);
        assertEquals("cleared: an empty box", 0, after[1] & 0xff);
        LaneLogger.onDistanceChanged(rc, 1.5f, 2);
        assertEquals("cleared: a blank distance", 65535, rc.dist);

        // From 0.3 mi (483 m): Google's lanes with the card's distance (an exit: no stop-line offset)
        LaneLogger.logDist(483, 300, 4);
        TurnFormat.onNextTurnDistance(483, 300, 4);
        TurnFormat.formatTBT(81, 65535, 30.0f, 0.3f, 2, 32);
        byte[] due = LaneLogger.buildLaneFrame(google5, stock0);
        assertTrue("from 0.3 mi: Google's 5 lanes", (due[1] & 0xff) == 5);
        LaneLogger.onDistanceChanged(rc, 0.3f, 2);
        assertTrue("the box shows the card's distance (0.3 mi)", rc.dist == 0 && rc.unit == 2 && rc.tenths == 3);
        assertTrue("... the same as the card", TurnFormat.getTbtDistance() == 0.3f && TurnFormat.getTbtScale() == 2);
        LaneLogger.logDist(520, 300, 4);
        TurnFormat.onNextTurnDistance(520, 300, 4);
        assertTrue("a distance stepping back past 483 m (520 m, within its margin): they stay",
                (LaneLogger.buildLaneFrame(google5, stock0)[1] & 0xff) == 5);
        LaneLogger.logDist(450, 300, 4);
        TurnFormat.onNextTurnDistance(450, 300, 4);

        // The car's junction at the turn (300 m vs 259 m): the car's pieces coloured by Google's highlights
        String step = "0a0e" + "1a040a020801" + "1a060a0408031001"; // a straight lane, and a slight right one highlighted
        LaneLogger.onNavDump("S 14 " + step);
        byte[] carSr = carFrame(new int[]{0x01, 0x05}, new int[][]{{0x01}, {0x10, 0x13}});
        LaneLogger.buildLaneFrame("0201010000010010130000", stock0);
        LaneLogger.logDist(300, 200, 4);
        TurnFormat.onNextTurnDistance(300, 200, 4);
        LaneLogger.onCarFrameForTest(carSr);
        LaneLogger.onCarDistForTest(new int[]{850, 3, 0});
        byte[] atTurn = LaneLogger.buildLaneFrame("0201010000010010130000", stock0);
        assertEquals("the car's junction for the turn", LaneLogger.VERDICT_TURN, LaneLogger.junctionVerdictForTest());
        assertEquals("the car's 2 lanes", 2, atTurn[1] & 0xff);
        assertEquals("the straight lane grey", 0x03, st(atTurn, 0));
        assertEquals("the slight right piece white, the straight one grey", 0x07, st(atTurn, 1));
        LaneLogger.onDistanceChanged(rc, 0.2f, 2);
        assertTrue("the box shows the card's distance (0.2 mi), not the junction's 850 ft", rc.dist == 0 && rc.unit == 2 && rc.tenths == 2);

        // The verdict holds while the distances drift apart
        LaneLogger.logDist(150, 500, 6);
        TurnFormat.onNextTurnDistance(150, 500, 6);
        LaneLogger.onCarDistForTest(new int[]{150, 3, 0}); // 46 m: 104 m apart, outside 25 % of 150 m
        assertEquals("the verdict holds", LaneLogger.VERDICT_TURN, LaneLogger.junctionVerdictForTest());
        assertEquals("the coloured lanes stay", 0x07, st(LaneLogger.buildLaneFrame("0201010000010010130000", stock0), 1));

        // The colouring can't be made (Google highlights nothing the car's pieces go): Google's lanes
        LaneLogger.onNavDump("S 14 " + "0a0e" + "1a040a020801" + "1a060a0408071001"); // a right turn highlighted
        byte[] noColour = LaneLogger.buildLaneFrame("0201010000010010130001", stock0);
        assertEquals("no car piece goes Google's way: Google's 2 lanes", 0x02, noColour[1] & 0xff);
        assertTrue("... not the car's pieces", (noColour[20] & 0xff) != 0x13 || (noColour[19 + 3] & 0xff) != 0x10);

        // car_lanes off: no car junction lanes; Google's lanes only from 0.3 mi
        for (String[] off : new String[][]{{"persist.eg.car_lanes", "0"}}) {
            props("persist.eg.car_lanes", "1", "persist.eg.ar_hud", "1", off[0], off[1]);
            LaneLogger.setMockNowForTest(10000L);
            TurnFormat.onNextTurn(8, 1, -1);
            LaneLogger.logDist(2000, 1200, 4);
            TurnFormat.onNextTurnDistance(2000, 1200, 4);
            TurnFormat.onNextTurn(8, 1, -1); // the maneuver its distance is for (the app repeats it)
            LaneLogger.onCarFrameForTest(clear);
            LaneLogger.onCarFrameForTest(car);
            LaneLogger.onCarDistForTest(new int[]{850, 3, 0});
            assertEquals(off[0] + "=0: the junction is before the turn", LaneLogger.VERDICT_BEFORE, LaneLogger.junctionVerdictForTest());
            assertEquals(off[0] + "=0, a junction before the turn: an empty box", 0, LaneLogger.buildLaneFrame(google5, stock0)[1] & 0xff);
            LaneLogger.logDist(400, 200, 4);
            TurnFormat.onNextTurnDistance(400, 200, 4);
            assertEquals(off[0] + "=0, within 0.3 mi: Google's lanes", 5, LaneLogger.buildLaneFrame(google5, stock0)[1] & 0xff);
        }

        TurnFormat.setMockNowForTest(null);
        LaneLogger.setMockNowForTest(null);
        TurnFormat.setArHudFlagForTest(false);
        TurnFormat.resetTrapForTest();
        TurnFormat.resetFlagCachesForTest();
        LaneLogger.resetLaneDedupe();
        props();
    }

    private static void laneSetup(long t) throws Exception {
        props("persist.eg.car_lanes", "1", "persist.eg.ar_hud", "1");
        LaneLogger.resetLaneDedupe();
        TurnFormat.resetTrapForTest();
        TurnFormat.setArHudFlagForTest(true);
        TurnFormat.setArSmoothFlagForTest(false);
        TurnFormat.onStatus(0);
        TurnFormat.onStatus(1);
        TurnFormat.setMockNowForTest(t);
        LaneLogger.setMockNowForTest(t);
    }

    private static void laneTeardown() throws Exception {
        LaneLogger.setEpochHookForTest(null);
        TurnFormat.onStatus(0);
        TurnFormat.setMockNowForTest(null);
        LaneLogger.setMockNowForTest(null);
        TurnFormat.setArHudFlagForTest(false);
        TurnFormat.resetTrapForTest();
        LaneLogger.resetLaneDedupe();
        props();
    }

    /**
     * The cluster handler judging a junction while the car's next junction arrives on another
     * thread: it sees the new junction's epoch with its distance, never the new epoch with the last
     * junction's distance (which it would keep for that junction).
     */
    private static void testVerdictSnapshot() throws Exception {
        laneSetup(60000L);
        byte[] car = carFrame(new int[]{0x01, 0x05}, new int[][]{{0x01}, {0x10, 0x13}});
        turn(4, 2, 300);
        junction(car, 10); // 3 m on, the turn 300 m: before it
        assertEquals("the junction the car is at: before the turn", LaneLogger.VERDICT_BEFORE, LaneLogger.junctionVerdictForTest());
        final int[] seen = {-99};
        final Thread[] judge = new Thread[1];
        LaneLogger.setEpochHookForTest(new Runnable() {
            @Override public void run() {
                // Between the new epoch and its distance: the cluster handler takes the verdict now
                judge[0] = new Thread(new Runnable() {
                    @Override public void run() { seen[0] = LaneLogger.junctionVerdictForTest(); }
                });
                judge[0].start();
                try { judge[0].join(300); } catch (InterruptedException ignored) {}
            }
        });
        LaneLogger.onCarDistForTest(new int[]{900, 3, 0}); // the next junction, 274 m on: the turn's (300 m)
        LaneLogger.setEpochHookForTest(null);
        assertTrue("the verdict was taken across the new junction's arrival", judge[0] != null);
        judge[0].join(2000);
        assertEquals("judged on the new junction's distance, not the last one's", LaneLogger.VERDICT_TURN, seen[0]);
        assertEquals("... and kept so", LaneLogger.VERDICT_TURN, LaneLogger.junctionVerdictForTest());
        laneTeardown();
        System.out.println("PASS: a junction's verdict is taken on one snapshot of its epoch, frame and distance.");
    }

    /**
     * A rise in the car's distance is the next junction when the car had reached the last one
     * (within 15 m) or it is more than 30 m; a smaller one further out is the same junction.
     */
    private static void testJunctionRise() throws Exception {
        laneSetup(61000L);
        byte[] car = carFrame(new int[]{0x01}, new int[][]{{0x01}});
        LaneLogger.onCarFrameForTest(new byte[]{(byte) 0xf1, 0});
        LaneLogger.onCarFrameForTest(car);
        LaneLogger.onCarDistForTest(new int[]{0, 2, 1}); // 0.1 mi, 161 m
        int e = LaneLogger.getCarJunctionEpoch();
        LaneLogger.onCarDistForTest(new int[]{550, 3, 0}); // 168 m: the unit changing
        assertEquals("0.1 mi to 550 ft: the same junction", e, LaneLogger.getCarJunctionEpoch());
        LaneLogger.onCarDistForTest(new int[]{150, 3, 0});
        LaneLogger.onCarDistForTest(new int[]{200, 3, 0}); // 46 m to 61 m: a step back
        assertEquals("150 ft back up to 200 ft: the same junction", e, LaneLogger.getCarJunctionEpoch());
        LaneLogger.onCarDistForTest(new int[]{300, 3, 0}); // 61 m to 91 m: more than 30 m
        assertEquals("200 ft to 300 ft (+30.5 m): the next junction", e + 1, LaneLogger.getCarJunctionEpoch());
        LaneLogger.onCarDistForTest(new int[]{10, 3, 0});
        LaneLogger.onCarDistForTest(new int[]{40, 3, 0}); // 3 m to 12 m: the junction passed, the next close by
        assertEquals("at the junction, 10 ft to 40 ft: the next junction", e + 2, LaneLogger.getCarJunctionEpoch());
        laneTeardown();
        System.out.println("PASS: the next junction starts on a rise past the last one or of more than 30 m.");
    }

    /**
     * A junction an app without lanes gets every piece lit for (no claim) goes once the car's
     * navigation has sent nothing for CAR_LANES_FRESH_MS without clearing it; a junction with a
     * verdict holds (a red light).
     */
    private static void testStaleNoClaimJunction() throws Exception {
        class LaneCluster extends NavigationCluster {
            int lanes = -1;
            @Override public void updateLaneInfo(byte[] f) { lanes = f != null && f.length >= 2 ? f[1] & 0xff : -1; }
        }
        laneSetup(62000L);
        LaneCluster lc = new LaneCluster();
        byte[] stock0 = new byte[81];
        stock0[0] = (byte) 0xf1;
        byte[] carLr = carFrame(new int[]{0x05, 0x05}, new int[][]{{0x09, 0x0c}, {0x10, 0x12}});
        turn(4, 1, 250);
        LaneLogger.buildLaneFrame("", stock0);
        junction(carLr, 450); // 137 m, the turn 250 m: unsure
        assertEquals("unsure", LaneLogger.VERDICT_UNSURE, LaneLogger.junctionVerdictForTest());
        LaneLogger.onDistanceChanged(lc, 0.2f, 2);
        assertEquals("fresh: every piece lit", 2, lc.lanes);
        LaneLogger.setMockNowForTest(62000L + 5001L);
        TurnFormat.setMockNowForTest(62000L + 5001L);
        LaneLogger.onDistanceChanged(lc, 0.2f, 2);
        assertEquals("nothing from the car for 5 s: the next turn frame empties the box", 0, lc.lanes);
        LaneLogger.onCarDistForTest(new int[]{400, 3, 0});
        LaneLogger.onDistanceChanged(lc, 0.2f, 2);
        assertEquals("the car again: its lanes again", 2, lc.lanes);

        // With a verdict (before the turn) they hold
        turn(4, 2, 1000);
        junction(carLr, 450);
        assertEquals("before", LaneLogger.VERDICT_BEFORE, LaneLogger.junctionVerdictForTest());
        LaneLogger.onDistanceChanged(lc, 0.6f, 2);
        assertEquals("before: its lanes", 2, lc.lanes);
        LaneLogger.setMockNowForTest(62000L + 20000L);
        TurnFormat.setMockNowForTest(62000L + 20000L);
        LaneLogger.onDistanceChanged(lc, 0.6f, 2);
        assertEquals("before, 15 s with nothing from the car: they hold", 2, lc.lanes);
        laneTeardown();
        System.out.println("PASS: the car's lanes with no claim go after 5 s without word from the car; a verdict's hold.");
    }

    /** A new car junction (its own epoch): the car clears its last one, then this frame and distance. */
    private static void junction(byte[] car, int feet) {
        LaneLogger.onCarFrameForTest(new byte[]{(byte) 0xf1, 0});
        LaneLogger.onCarFrameForTest(car);
        LaneLogger.onCarDistForTest(new int[]{feet, 3, 0});
    }

    private static void appFeet(int feet) {
        int m = Math.round(feet * 0.3048f);
        LaneLogger.logDist(m, feet * 1000, 6);
        TurnFormat.onNextTurnDistance(m, feet * 1000, 6);
    }

    /** A turn (as the app sends it: the maneuver, its distance, the maneuver again). */
    private static void turn(int event, int side, int meters) {
        TurnFormat.onNextTurn(event, side, -1);
        LaneLogger.logDist(meters, meters, 0);
        TurnFormat.onNextTurnDistance(meters, meters, 0);
        TurnFormat.onNextTurn(event, side, -1);
    }

    /**
     * car_lanes: the car navigation's lanes, at the turn's junction, at the junctions on the way
     * (straight on lit) and, for an app without lanes, at a junction it can't place (its lanes, none
     * lit); off, the box shows only the app's lanes from 0.3 mi.
     */
    private static void testSwitchesApart() throws Exception {
        String step = "0a0e" + "1a040a020801" + "1a060a0408031001"; // a straight lane, and a slight right one highlighted
        String maps2 = "0201010000010010130000";
        byte[] carSr = carFrame(new int[]{0x01, 0x05}, new int[][]{{0x01}, {0x10, 0x13}});
        byte[] carLr = carFrame(new int[]{0x05, 0x05}, new int[][]{{0x09, 0x0c}, {0x10, 0x12}}); // [S+L | S+R]
        byte[] stock0 = new byte[81];
        stock0[0] = (byte) 0xf1;
        String[][] sets = {
            {"car_lanes=1", "persist.eg.car_lanes", "1", "persist.eg.lanes_all", "0"},
            {"car_lanes=0", "persist.eg.car_lanes", "0", "persist.eg.lanes_all", "1"},
        };
        long t = 50000L;
        for (String[] set : sets) {
            String n = set[0];
            props(set[1], set[2], set[3], set[4], "persist.eg.ar_hud", "1");
            LaneLogger.resetLaneDedupe();
            TurnFormat.resetTrapForTest();
            TurnFormat.setArHudFlagForTest(true);
            TurnFormat.setArSmoothFlagForTest(false);
            TurnFormat.onStatus(0);
            TurnFormat.onStatus(1);
            LaneLogger.setNightForTest(1);
            boolean car = !"car_lanes=0".equals(n), all = car;

            // Maps, the car's junction at its turn (300 m vs 259 m): the car's pieces coloured by Maps', or Maps' lanes
            t += 10000L; TurnFormat.setMockNowForTest(t); LaneLogger.setMockNowForTest(t);
            LaneLogger.onNavDump("S 14 " + step);
            turn(3, 2, 300);
            LaneLogger.buildLaneFrame(maps2, stock0);
            junction(carSr, 850);
            assertEquals(n + ", Maps: the car's junction at the turn", LaneLogger.VERDICT_TURN, LaneLogger.junctionVerdictForTest());
            byte[] mapsTurn = LaneLogger.buildLaneFrame(maps2, stock0);
            assertEquals(n + ", Maps at its turn's junction: " + (car ? "the car's slight right piece white" : "Maps' own lanes"),
                    car ? 0x07 : 0x01, st(mapsTurn, 1));
            assertEquals(n + ", Maps at its turn's junction: the turn's distance", LaneLogger.BOX_TURN, LaneLogger.boxKindForTest());

            // Maps, a junction on the way (2000 m vs 259 m): its lanes only with both on, else an empty box
            turn(8, 2, 2000);
            junction(carSr, 850);
            assertEquals(n + ", Maps: a junction before the turn", LaneLogger.VERDICT_BEFORE, LaneLogger.junctionVerdictForTest());
            assertEquals(n + ", Maps, a junction on the way: " + (all ? "its 2 lanes" : "an empty box"),
                    all ? 2 : 0, LaneLogger.buildLaneFrame(maps2, stock0)[1] & 0xff);

            // ... and one with no straight-on piece ([L | R]): none lit, as for an app without lanes
            turn(8, 2, 2000);
            junction(carFrame(new int[]{0x01, 0x01}, new int[][]{{0x06}, {0x03}}), 850);
            byte[] mapsNoStraight = LaneLogger.buildLaneFrame(maps2, stock0);
            assertTrue(n + ", Maps, a junction on the way with no straight piece: " + (all ? "none lit" : "an empty box"),
                    all ? (mapsNoStraight[1] & 0xff) == 2 && st(mapsNoStraight, 0) == 0x03 && st(mapsNoStraight, 1) == 0x03
                            : (mapsNoStraight[1] & 0xff) == 0);

            // ABRP (no lanes), the car's junction at its right turn (152 m vs 137 m): guidance, or nothing
            t += 10000L; TurnFormat.setMockNowForTest(t); LaneLogger.setMockNowForTest(t);
            LaneLogger.onNavDump("S 6 " + "0a04" + "1a020a00");
            turn(4, 2, 152);
            LaneLogger.buildLaneFrame("", stock0);
            junction(carLr, 450);
            assertEquals(n + ", ABRP: the car's junction at the turn", LaneLogger.VERDICT_TURN, LaneLogger.junctionVerdictForTest());
            byte[] abrpTurn = LaneLogger.buildLaneFrame("", stock0);
            if (car) {
                assertTrue(n + ", ABRP at its turn's junction: the right turn white, the rest grey", st(abrpTurn, 0) == 0x0f && st(abrpTurn, 1) == 0x07);
            } else {
                assertEquals(n + ", ABRP at its turn's junction: an empty box", 0, abrpTurn[1] & 0xff);
            }

            // ABRP, a junction it can't place (250 m vs 137 m: unsure): its lanes, none lit, only with both on
            turn(4, 1, 250);
            junction(carLr, 450);
            assertEquals(n + ", ABRP: unsure", LaneLogger.VERDICT_UNSURE, LaneLogger.junctionVerdictForTest());
            assertEquals(n + ", ABRP: unsure on ranges too", LaneLogger.VERDICT_UNSURE, LaneLogger.rangeVerdictForTest());
            // the app's next reading agrees with the car's older one (170 m vs 137 m): with the car's
            // speed not known the two can't be put at one moment, so it stays unsure
            LaneLogger.logDist(170, 170, 0);
            TurnFormat.onNextTurnDistance(170, 170, 0);
            assertEquals(n + ", ABRP: unsure on two points holds", LaneLogger.VERDICT_UNSURE, LaneLogger.rangeVerdictForTest());
            byte[] unsure = LaneLogger.buildLaneFrame("", stock0);
            if (all) {
                assertTrue(n + ", ABRP, unsure: its lanes, none lit", st(unsure, 0) == 0x0f && st(unsure, 1) == 0x0f);
                assertEquals(n + ", ABRP, unsure: the junction's distance", LaneLogger.BOX_JUNCTION, LaneLogger.boxKindForTest());
            } else {
                assertEquals(n + ", ABRP, unsure: an empty box", 0, unsure[1] & 0xff);
            }

            // ABRP, a junction on the way (1000 m vs 137 m): straight on lit only with both on
            turn(4, 2, 1000);
            junction(carLr, 450);
            assertEquals(n + ", ABRP: before the turn", LaneLogger.VERDICT_BEFORE, LaneLogger.junctionVerdictForTest());
            byte[] before = LaneLogger.buildLaneFrame("", stock0);
            if (all) {
                assertTrue(n + ", ABRP, a junction on the way: straight white, the turns grey", st(before, 0) == 0x0d && st(before, 1) == 0x0d);
            } else {
                assertEquals(n + ", ABRP, a junction on the way: an empty box", 0, before[1] & 0xff);
            }

            // A junction on the way with no straight-on piece ([L | R], 1000 m vs 137 m): none lit
            turn(4, 2, 1000);
            junction(carFrame(new int[]{0x01, 0x01}, new int[][]{{0x06}, {0x03}}), 450);
            assertEquals(n + ", no straight piece: before the turn", LaneLogger.VERDICT_BEFORE, LaneLogger.rangeVerdictForTest());
            byte[] noStraight = LaneLogger.buildLaneFrame("", stock0);
            if (all) {
                assertTrue(n + ", a junction on the way with no straight piece: none lit", st(noStraight, 0) == 0x03 && st(noStraight, 1) == 0x03);
            } else {
                assertEquals(n + ", a junction on the way with no straight piece: an empty box", 0, noStraight[1] & 0xff);
            }

            // An app in tenths (0.2 mi: 161-483 m) against the car's junction at 137 m: unsure, taken
            // again once the app's distance is exact (152 m): the turn
            TurnFormat.onNextTurn(5, 2, -1);
            LaneLogger.logDist(322, 200, 4);
            TurnFormat.onNextTurnDistance(322, 200, 4);
            TurnFormat.onNextTurn(5, 2, -1);
            junction(carLr, 450);
            assertEquals(n + ", tenths: unsure", LaneLogger.VERDICT_UNSURE, LaneLogger.rangeVerdictForTest());
            LaneLogger.logDist(152, 500, 6);
            TurnFormat.onNextTurnDistance(152, 500, 6);
            assertEquals(n + ", tenths, then 500 ft: unsure on a range is taken again", LaneLogger.VERDICT_TURN, LaneLogger.rangeVerdictForTest());
        }
        LaneLogger.setNightForTest(-1);
        TurnFormat.onStatus(0);
        TurnFormat.setMockNowForTest(null);
        LaneLogger.setMockNowForTest(null);
        TurnFormat.setArHudFlagForTest(false);
        TurnFormat.resetTrapForTest();
        LaneLogger.resetLaneDedupe();
        props();
        System.out.println("PASS: car_lanes: the car's lanes at the turn and on the way (lanes_all not read).");
    }

    /**
     * In every lane mode (car-all same-junction, car-all straight-through earlier junction, or Google),
     * the lane box follows TurnFormat.shownDisplay whenever a turn countdown is showing, and blanks its
     * number (65535, 15, 15) whenever no countdown is active (idle or recalculating).
     */
    private static void testCarAllSameJunctionLaneBox() throws Exception {
        class RemainCluster extends NavigationCluster {
            int dist = -1, unit = -1, tenths = -1;
            @Override
            public void updateRemainDis(int d, int u, int ten, int tg) { dist = d; unit = u; tenths = ten; }
        }
        class RerouteHandler extends android.os.Handler {
            Runnable last;
            @Override public boolean postDelayed(Runnable r, long delay) { last = r; return true; }
            @Override public void removeCallbacks(Runnable r) { if (last == r) last = null; }
        }
        byte[] car = carFrame(new int[]{0x01, 0x01, 0x05}, new int[][]{{0x07}, {0x01}, {0x10, 0x12}});
        byte[] stock0 = new byte[81];
        stock0[0] = (byte) 0xf1;
        props("persist.eg.car_lanes", "1", "persist.eg.ar_hud", "1");
        TurnFormat.setArHudFlagForTest(true);
        TurnFormat.setArSmoothFlagForTest(false);
        TurnFormat.resetTrapForTest();
        LaneLogger.resetLaneDedupe();
        RemainCluster rc = new RemainCluster();
        RerouteHandler rh = new RerouteHandler();
        TurnFormat.setSmoothHandlerForTest(rh, rc);
        TurnFormat.setMockNowForTest(1000L);
        LaneLogger.setMockNowForTest(1000L);

        // 1. The car's junction at an app's turn without phone lanes: the car's lanes coloured for the
        // turn, and the lane box shows the turn's distance, the card's (91 - 28 m, 200 ft)
        TurnFormat.onStatus(1);
        TurnFormat.onNextTurn(4, 2, 90);
        TurnFormat.onNextTurnDistance(91, 300000, 6);
        LaneLogger.logDist(91, 300000, 6);
        LaneLogger.onCarFrameForTest(car);
        LaneLogger.onCarDistForTest(new int[]{250, 3, 0}); // 76 m -> 250 ft
        byte[] sameFrame = LaneLogger.buildLaneFrame("", stock0);
        assertTrue("same-junction no-google-lanes borrows car lanes", LaneLogger.hasLanes(sameFrame));
        assertTrue("car-all active", LaneLogger.isCarAllActiveForTest());
        LaneLogger.onLanesDispatched(rc, true, 300.0f, 3);
        assertEquals("at the turn: the turn's distance (200 ft), not the junction's 250 ft", 200, rc.dist);
        assertEquals("in feet", 3, rc.unit);

        // The turn counts down to 25 m: the lane box follows the card
        TurnFormat.setMockNowForTest(2000L);
        LaneLogger.setMockNowForTest(2000L);
        TurnFormat.onNextTurnDistance(60, 200000, 6);
        TurnFormat.setMockNowForTest(3000L);
        LaneLogger.setMockNowForTest(3000L);
        TurnFormat.onNextTurnDistance(25, 82000, 6);
        LaneLogger.logDist(25, 82000, 6);
        LaneLogger.onCarDistForTest(new int[]{100, 3, 0});
        LaneLogger.buildLaneFrame("", stock0);
        LaneLogger.onLanesDispatched(rc, true, 100.0f, 3);
        int card = (int) TurnFormat.shownDisplay(82.0f, 3)[0];
        assertEquals("at the turn: the turn's distance, the card's (10 ft while moving)", 10, card);
        assertEquals("... in the box", card, rc.dist);

        LaneLogger.onCarDistForTest(new int[]{50, 3, 0});
        LaneLogger.onDistanceChanged(rc, 82.0f, 3);
        assertEquals("the car's distance changing doesn't move it", card, rc.dist);

        // 2. Earlier straight-through junction ahead of a distant maneuver shows the car junction's
        // own distance (850 ft), NOT the app's 1.6 mi turn distance
        TurnFormat.setMockNowForTest(5000L);
        LaneLogger.setMockNowForTest(5000L);
        TurnFormat.onNextTurn(19, 2, 0);
        TurnFormat.onNextTurnDistance(2575, 1600, 4);
        LaneLogger.logDist(2575, 1600, 4);
        LaneLogger.onCarDistForTest(new int[]{850, 3, 0}); // 259 m -> 850 ft
        byte[] earlier = LaneLogger.buildLaneFrame("", stock0);
        assertTrue("earlier straight-through junction active", LaneLogger.hasLanes(earlier));
        LaneLogger.onLanesDispatched(rc, true, 1.6f, 2);
        assertEquals("earlier straight-through junction shows car junction 850 ft (not 1.6 mi)", 850, rc.dist);
        assertEquals("in feet", 3, rc.unit);
        assertEquals("tenths 0", 0, rc.tenths);

        // 2b. App's own lanes (mode=google) keep TurnFormat.shownDisplay (app's turn distance)
        String google5 = "050101000001010000010100000202000002020000";
        TurnFormat.setMockNowForTest(6000L);
        LaneLogger.setMockNowForTest(6000L);
        LaneLogger.onCarFrameForTest(new byte[]{(byte) 0xf1, 0}); // clear car lanes
        TurnFormat.onNextTurn(4, 2, 90);
        TurnFormat.onNextTurnDistance(91, 300000, 6); // 91 - 28 = 63 m -> 200 ft
        LaneLogger.logDist(91, 300000, 6);
        LaneLogger.buildLaneFrame(google5, stock0);
        LaneLogger.logDist(91, 300000, 6);
        byte[] gFrame = LaneLogger.buildLaneFrame(google5, stock0);
        assertTrue("mode=google active", LaneLogger.hasLanes(gFrame) && !LaneLogger.isCarAllActiveForTest());
        LaneLogger.onLanesDispatched(rc, true, 300.0f, 3);
        assertEquals("mode=google uses TurnFormat.shownDisplay (200 ft)", 200, rc.dist);
        assertEquals("in feet", 3, rc.unit);

        // Distance-first hold still blocks mode=google updates in onDistanceChanged
        TurnFormat.onNextTurnDistance(500, 500, 0); // >40 m jump without maneuver change -> sDistJump hold
        LaneLogger.onDistanceChanged(rc, 500.0f, 3);
        assertEquals("mode=google honors distance-first hold (stays 200 ft)", 200, rc.dist);

        // 3. Recalculating... replaces turn countdown -> lane box blanks (65535, 15, 15); new turn restores number
        TurnFormat.onStatus(3);
        TurnFormat.handleStatusReroute(rh, rc, null, 3);
        assertTrue("reroute timer posted", rh.last != null);
        rh.last.run();
        assertEquals("recalculating blanks lane box dist", 65535, rc.dist);
        assertEquals("recalculating blanks lane box unit", 15, rc.unit);
        assertEquals("recalculating blanks lane box tenths", 15, rc.tenths);

        // Status 0 clears countdown -> remains blanked; active turn restores shownDisplay (mode=google)
        TurnFormat.onStatus(1);
        TurnFormat.handleStatusReroute(rh, rc, null, 1);
        TurnFormat.onNextTurn(4, 2, 90);
        TurnFormat.onNextTurnDistance(195, 640, 3);
        LaneLogger.onDistanceChanged(rc, 640.0f, 3);
        assertEquals("active turn restores lane box after reroute (195 - 28 = 167 m -> 550 ft)", 550, rc.dist);
        assertEquals("in feet", 3, rc.unit);

        TurnFormat.onStatus(0);
        LaneLogger.onDistanceChanged(rc, 640.0f, 3);
        assertEquals("status 0 without turn countdown blanks lane box dist", 65535, rc.dist);

        TurnFormat.setMockNowForTest(null);
        LaneLogger.setMockNowForTest(null);
        TurnFormat.setArHudFlagForTest(false);
        TurnFormat.resetTrapForTest();
        TurnFormat.resetFlagCachesForTest();
        LaneLogger.resetLaneDedupe();
        props();
    }

    /**
     * The lane box off (aa_lanes and car_lanes unset): nothing parses, builds or sends lanes or a
     * distance, so GPM's sendLanes (its base code, patch_smali_test.py) is all the cluster gets. And
     * at the end of guidance (releaseGuidance: resetLaneDedupe, then clearRemainDis, on every phone
     * status but 1 and 3) the box is blanked only if GPM drew a distance in it since it last blanked
     * it, whatever the switch: the car navigation draws in the same box.
     */
    private static void testLaneBoxOffAndEndClear() throws Exception {
        class BoxCluster extends NavigationCluster {
            int laneCalls = 0, remainCalls = 0, dist = -1;
            @Override public void updateLaneInfo(byte[] f) { laneCalls++; }
            @Override public void updateRemainDis(int d, int u, int ten, int tg) { remainCalls++; dist = d; }
        }
        LaneLogger.setLaneBoxForTest(null);
        props();
        assertTrue("unset: the lane box is off", !LaneLogger.isLaneBoxEnabled());
        props("persist.eg.aa_lanes", "1");
        assertTrue("aa_lanes=1: on", LaneLogger.isLaneBoxEnabled());
        props("persist.eg.car_lanes", "1");
        assertTrue("car_lanes=1: on (the car's lanes are shown in it)", LaneLogger.isLaneBoxEnabled());
        props("persist.eg.aa_lanes", "0", "persist.eg.ar_hud", "1", "persist.eg.night_hold", "1");
        assertTrue("aa_lanes=0 and other switches on: off", !LaneLogger.isLaneBoxEnabled());

        // Off: a turn with the phone's lanes, its distance, the step lanes and the end of guidance
        props("persist.eg.ar_hud", "1");
        TurnFormat.setArHudFlagForTest(true);
        LaneLogger.resetLaneDedupe();
        BoxCluster bc = new BoxCluster();
        TurnFormat.setSmoothHandlerForTest(null, bc);
        TurnFormat.setMockNowForTest(500000L);
        LaneLogger.setMockNowForTest(500000L);
        TurnFormat.onStatus(1);
        TurnFormat.onNextTurn(4, 2, -1);
        TurnFormat.onNextTurnDistance(150, 500, 3);
        byte[] phone = new byte[81];
        phone[0] = (byte) 0xf1;
        phone[1] = 2;
        phone[3] = 2;
        phone[4] = 1;
        phone[19] = 0x01;
        phone[22] = 0x05;
        LaneLogger.sendLanes(null, bc, "0201", phone, 500f, 3);
        LaneLogger.onDistanceChanged(bc, 500f, 3);
        LaneLogger.onNavDump("S 0 0");
        // The dump's maneuver still reaches TurnFormat (the roundabout and ramp icons use it): an
        // off-ramp to the right (22) in a step of its own
        LaneLogger.onNavDump("S 14 0a040a020816");
        assertEquals("lane box off: the dump's maneuver reaches TurnFormat", 22, TurnFormat.rawTypeForTest(3));
        LaneLogger.resetLaneDedupe();
        LaneLogger.clearRemainDis(bc);
        assertEquals("lane box off: no lane frame from LaneLogger", 0, bc.laneCalls);
        assertEquals("lane box off: no distance box", 0, bc.remainCalls);

        // On, nothing drawn: the end of guidance leaves the box alone, however often it comes
        LaneLogger.setLaneBoxForTest(Boolean.TRUE);
        for (int k = 0; k < 3; k++) {
            LaneLogger.resetLaneDedupe();
            LaneLogger.clearRemainDis(bc);
        }
        assertEquals("nothing drawn: no blank at the end of guidance", 0, bc.remainCalls);

        // On, a distance drawn (the car's junction, as testCarLanesPushRefreshForNoPhoneLanes): one
        // blank at the end, then none
        props("persist.eg.car_lanes", "1", "persist.eg.ar_hud", "1");
        drawCarJunction(bc, 600000L);
        int drawn = bc.remainCalls;
        assertTrue("a distance drawn", drawn > 0 && bc.dist == 600);
        LaneLogger.resetLaneDedupe();
        LaneLogger.clearRemainDis(bc);
        assertEquals("drawn: blanked once at the end", drawn + 1, bc.remainCalls);
        assertEquals("drawn: the blank", 65535, bc.dist);
        LaneLogger.resetLaneDedupe();
        LaneLogger.clearRemainDis(bc);
        assertEquals("blanked: not again", drawn + 1, bc.remainCalls);

        // Drawn, then the switch turned off: still blanked once at the end (GPM's own box)
        drawCarJunction(bc, 700000L);
        int drawn2 = bc.remainCalls;
        LaneLogger.setLaneBoxForTest(Boolean.FALSE);
        LaneLogger.resetLaneDedupe();
        LaneLogger.clearRemainDis(bc);
        assertEquals("drawn, switch off since: blanked once", drawn2 + 1, bc.remainCalls);
        assertEquals("drawn, switch off since: the blank", 65535, bc.dist);

        LaneLogger.setLaneBoxForTest(Boolean.TRUE);
        LaneLogger.resetLaneDedupe();
        TurnFormat.setSmoothHandlerForTest(null, null);
        props();
        System.out.println("PASS: the lane box off sends nothing; the end of guidance blanks only a box GPM drew.");
    }

    /** A car junction's lanes and its distance (600 ft) drawn in the box, as the car's lanes do it. */
    private static void drawCarJunction(NavigationCluster c, long t) {
        byte[] car = carFrame(new int[]{0x01, 0x01, 0x05}, new int[][]{{0x07}, {0x01}, {0x10, 0x12}});
        byte[] stock0 = new byte[81];
        stock0[0] = (byte) 0xf1;
        TurnFormat.setArHudFlagForTest(true);
        TurnFormat.setArSmoothFlagForTest(false);
        TurnFormat.resetTrapForTest();
        LaneLogger.resetLaneDedupe();
        TurnFormat.setSmoothHandlerForTest(null, c);
        TurnFormat.setMockNowForTest(t);
        LaneLogger.setMockNowForTest(t);
        TurnFormat.onStatus(1);
        TurnFormat.onNextTurn(8, 2, -1);
        TurnFormat.onNextTurnDistance(4506, 2800, 5);
        LaneLogger.logDist(4506, 2800, 5);
        LaneLogger.buildLaneFrame("", stock0);
        LaneLogger.onLanesDispatched(c, false, 2.8f, 2);
        LaneLogger.setMockNowForTest(t + 1500L);
        LaneLogger.onCarFrameForTest(car);
        LaneLogger.refreshCarAllLanesForTest();
        LaneLogger.onCarDistForTest(new int[]{600, 3, 0});
        LaneLogger.refreshCarAllLanesForTest();
    }

    /**
     * When the phone supplies no lanes (e.g. ABRP, whose distance/lane callbacks arrive only every
     * few seconds), car-lanes-rx arrival and clear push car-all lane updates and clears to the cluster
     * immediately. When the phone has its own lanes (Google Maps), push refresh is a strict no-op.
     */
    private static void testCarLanesPushRefreshForNoPhoneLanes() throws Exception {
        class LaneCluster extends NavigationCluster {
            int laneCalls = 0, lastLaneCount = -1;
            int remainCalls = 0, dist = -1, unit = -1, tenths = -1;
            @Override
            public void updateLaneInfo(byte[] laneInfo) {
                laneCalls++;
                lastLaneCount = (laneInfo != null && laneInfo.length >= 2) ? (laneInfo[1] & 0xff) : -1;
            }
            @Override
            public void updateRemainDis(int d, int u, int ten, int tg) {
                remainCalls++; dist = d; unit = u; tenths = ten;
            }
        }
        byte[] car = carFrame(new int[]{0x01, 0x01, 0x05}, new int[][]{{0x07}, {0x01}, {0x10, 0x12}});
        byte[] carClear = new byte[81];
        carClear[0] = (byte) 0xf1;
        byte[] stock0 = new byte[81];
        stock0[0] = (byte) 0xf1;

        props("persist.eg.car_lanes", "1", "persist.eg.ar_hud", "1");
        TurnFormat.setArHudFlagForTest(true);
        TurnFormat.setArSmoothFlagForTest(false);
        TurnFormat.resetTrapForTest();
        LaneLogger.resetLaneDedupe();

        LaneCluster lc = new LaneCluster();
        TurnFormat.setSmoothHandlerForTest(null, lc);
        TurnFormat.setMockNowForTest(1000L);
        LaneLogger.setMockNowForTest(1000L);

        // ABRP starts a turn with no phone lanes (empty lane callback once)
        TurnFormat.onStatus(1);
        TurnFormat.onNextTurn(8, 2, -1);
        TurnFormat.onNextTurnDistance(4506, 2800, 5); // 2.8 mi
        LaneLogger.logDist(4506, 2800, 5);
        byte[] init = LaneLogger.buildLaneFrame("", stock0);
        assertTrue("initial empty frame has no lanes", !LaneLogger.hasLanes(init));
        assertTrue("initial empty frame passes dedupe", LaneLogger.shouldSendFrame(init));
        LaneLogger.onLanesDispatched(lc, false, 2.8f, 2);
        assertEquals("initial blank remain", 65535, lc.dist);
        assertEquals("no push yet", 0, lc.laneCalls);

        // Car sends junction frame + dist without any new ABRP callback -> pushed immediately
        LaneLogger.setMockNowForTest(2500L);
        LaneLogger.onCarFrameForTest(car);
        LaneLogger.refreshCarAllLanesForTest();
        assertEquals("frame without car dist does not push yet", 0, lc.laneCalls);

        LaneLogger.onCarDistForTest(new int[]{600, 3, 0}); // 183 m -> 600 ft
        LaneLogger.refreshCarAllLanesForTest();
        assertEquals("car dist completes car-all and pushes immediately", 1, lc.laneCalls);
        assertEquals("pushed 3 car lanes", 3, lc.lastLaneCount);
        assertEquals("lane box shows car junction distance (600 ft, not 2.8 mi)", 600, lc.dist);
        assertEquals("lane box unit feet", 3, lc.unit);
        assertEquals("lane box tenths 0", 0, lc.tenths);

        // Repeated car dist tick with identical lane layout dedupes updateLaneInfo but updates car distance
        LaneLogger.setMockNowForTest(3500L);
        LaneLogger.onCarDistForTest(new int[]{500, 3, 0});
        LaneLogger.refreshCarAllLanesForTest();
        assertEquals("unchanged car-all frame deduped", 1, lc.laneCalls);
        assertEquals("car-all junction distance counts down to 500 ft", 500, lc.dist);

        // Car clears junction (0 lanes) without any new ABRP callback -> cleared immediately
        LaneLogger.setMockNowForTest(4500L);
        LaneLogger.onCarFrameForTest(carClear);
        LaneLogger.refreshCarAllLanesForTest();
        assertEquals("car clear pushes 0-lane frame immediately", 2, lc.laneCalls);
        assertEquals("cleared lane count is 0", 0, lc.lastLaneCount);
        assertEquals("car clear blanks remain dist", 65535, lc.dist);
        assertEquals("car clear blanks remain unit", 15, lc.unit);

        // Google Maps 2.7 km before its exit: its lanes aren't due, so nothing is sent and the box stays blank.
        // Maps' lane callbacks go as GPM's sendLanes hands them over (no handler here: at once).
        String google5 = "050101000001010000010100000202000002020000";
        LaneLogger.setMockNowForTest(6000L);
        TurnFormat.onNextTurnDistance(2687, 1700, 5);
        TurnFormat.onNextTurn(8, 2, -1);
        LaneLogger.sendLanes(null, lc, google5, stock0, 1.7f, 2); // new lanes, their distance to come
        LaneLogger.logDist(2687, 2687, 0);
        LaneLogger.sendLanes(null, lc, google5, stock0, 1.7f, 2);
        assertEquals("Maps 2.7 km before the exit: no lanes sent", 2, lc.laneCalls);
        assertEquals("... the box blank", 65535, lc.dist);

        // A junction on the way (car-lanes-rx): its lanes and its own distance at once, without a Maps callback
        lc.laneCalls = 0;
        LaneLogger.onCarFrameForTest(car);
        LaneLogger.onCarDistForTest(new int[]{850, 3, 0});
        LaneLogger.refreshCarAllLanesForTest();
        assertTrue("junction-before-turn enters car-all", LaneLogger.isCarAllActiveForTest());
        assertEquals("junction-before-turn: the junction's lanes sent", 1, lc.laneCalls);
        assertEquals("junction-before-turn: the car's 3 lanes", 3, lc.lastLaneCount);
        assertEquals("junction-before-turn shows car 850 ft", 850, lc.dist);
        assertEquals("in feet", 3, lc.unit);
        LaneLogger.sendLanes(null, lc, google5, stock0, 1.7f, 2);
        assertEquals("Maps' next callback: the same junction lanes, not sent again", 1, lc.laneCalls);
        LaneLogger.setMockNowForTest(7000L);
        LaneLogger.onCarDistForTest(new int[]{750, 3, 0});
        LaneLogger.refreshCarAllLanesForTest();
        assertEquals("junction-before-turn refresh: the same lanes, not sent again", 1, lc.laneCalls);
        assertEquals("junction-before-turn counts down to 750 ft", 750, lc.dist);

        // The car clears the junction: an empty box at once
        LaneLogger.setMockNowForTest(7500L);
        LaneLogger.onCarFrameForTest(carClear);
        LaneLogger.refreshCarAllLanesForTest();
        assertEquals("car clear: the empty frame sent at once", 2, lc.laneCalls);
        assertEquals("car clear: 0 lanes", 0, lc.lastLaneCount);
        assertEquals("car clear: the box blank", 65535, lc.dist);

        // The exit at 0.3 mi: Maps' lanes with its next turn frame, not its next lane callback
        LaneLogger.setMockNowForTest(8000L);
        TurnFormat.setMockNowForTest(8000L);
        TurnFormat.onNextTurnDistance(480, 300, 5);
        TurnFormat.formatTBT(81, 65535, 30.0f, 0.3f, 2, 32);
        LaneLogger.onDistanceChanged(lc, 0.3f, 2);
        assertEquals("0.3 mi: Maps' lanes sent", 3, lc.laneCalls);
        assertEquals("0.3 mi: Maps' 5 lanes", 5, lc.lastLaneCount);
        assertTrue("0.3 mi: the card's distance", lc.dist == 0 && lc.tenths == 3 && lc.unit == 2);

        // Guidance end blocks push refresh even when phone had no lanes
        LaneLogger.buildLaneFrame("", stock0);
        LaneLogger.resetLaneDedupe();
        lc.laneCalls = 0;
        TurnFormat.onStatus(0);
        LaneLogger.onCarFrameForTest(car);
        LaneLogger.onCarDistForTest(new int[]{600, 3, 0});
        LaneLogger.refreshCarAllLanesForTest();
        assertEquals("inactive guidance never pushes car lanes", 0, lc.laneCalls);

        TurnFormat.setMockNowForTest(null);
        LaneLogger.setMockNowForTest(null);
        TurnFormat.setArHudFlagForTest(false);
        TurnFormat.resetTrapForTest();
        TurnFormat.resetFlagCachesForTest();
        LaneLogger.resetLaneDedupe();
        props();
    }

    /**
     * resetLaneDedupe() clears both sLanesActive and the cached RemainDis values so a post-reset
     * distance update ignores stale active state and a re-dispatched identical countdown resends.
     */
    private static void testResetLaneDedupeClearsBoxState() throws Exception {
        class CountCluster extends NavigationCluster {
            int calls = 0, dist = -1, unit = -1, tenths = -1;
            @Override
            public void updateRemainDis(int d, int u, int ten, int tg) {
                calls++; dist = d; unit = u; tenths = ten;
            }
        }
        props("persist.eg.car_lanes", "1", "persist.eg.ar_hud", "1");
        TurnFormat.setArHudFlagForTest(true);
        TurnFormat.setArSmoothFlagForTest(false);
        TurnFormat.resetTrapForTest();
        LaneLogger.resetLaneDedupe();
        TurnFormat.setMockNowForTest(1000L);
        LaneLogger.setMockNowForTest(1000L);

        CountCluster cc = new CountCluster();
        TurnFormat.setSmoothHandlerForTest(null, cc);
        byte[] stock0 = new byte[81];
        stock0[0] = (byte) 0xf1;
        TurnFormat.onStatus(1);
        TurnFormat.onNextTurn(4, 2, 90);
        TurnFormat.onNextTurnDistance(91, 300000, 6); // 200 ft
        LaneLogger.buildLaneFrame("0101010000", stock0); // the app's lanes for it

        LaneLogger.onLanesDispatched(cc, true, 300.0f, 3);
        assertEquals("initial lane dispatch sends remain", 1, cc.calls);
        assertEquals("initial remain dist", 200, cc.dist);
        LaneLogger.onDistanceChanged(cc, 300.0f, 3);
        assertEquals("identical remain distance deduped", 1, cc.calls);

        // The end of guidance (GPM's releaseGuidance: the reset, then the status)
        LaneLogger.resetLaneDedupe();
        TurnFormat.onStatus(0);
        cc.calls = 0;
        cc.dist = -1;
        LaneLogger.onDistanceChanged(cc, 300.0f, 3);
        assertEquals("distance change after the end does not send while lanes inactive", 0, cc.calls);

        TurnFormat.onStatus(1);
        TurnFormat.onNextTurn(4, 2, 90);
        TurnFormat.onNextTurnDistance(91, 300000, 6);
        LaneLogger.buildLaneFrame("0101010000", stock0);
        LaneLogger.onLanesDispatched(cc, true, 300.0f, 3);
        assertEquals("re-dispatching identical distance after reset resends", 1, cc.calls);
        assertEquals("resent dist", 200, cc.dist);

        // Repeat with fractional miles to verify tenths dedupe is also cleared
        TurnFormat.onNextTurn(19, 2, 0);
        TurnFormat.onNextTurnDistance(480, 300, 4); // 0.3 mi
        LaneLogger.buildLaneFrame("0101010000", stock0);
        LaneLogger.onLanesDispatched(cc, true, 0.3f, 2);
        assertEquals("0.3 mi dispatched", 0, cc.dist);
        assertEquals("0.3 mi tenths", 3, cc.tenths);
        int prevCalls = cc.calls;

        LaneLogger.resetLaneDedupe();
        TurnFormat.onStatus(0);
        LaneLogger.onDistanceChanged(cc, 0.3f, 2);
        assertEquals("distance change after the end stays silent while lanes inactive", prevCalls, cc.calls);

        TurnFormat.onStatus(1);
        TurnFormat.onNextTurn(19, 2, 0);
        TurnFormat.onNextTurnDistance(480, 300, 4);
        LaneLogger.buildLaneFrame("0101010000", stock0);
        LaneLogger.onLanesDispatched(cc, true, 0.3f, 2);
        assertEquals("0.3 mi resends after reset", prevCalls + 1, cc.calls);
        assertEquals("resent 0.3 mi tenths", 3, cc.tenths);

        TurnFormat.setMockNowForTest(null);
        LaneLogger.setMockNowForTest(null);
        TurnFormat.setArHudFlagForTest(false);
        TurnFormat.resetTrapForTest();
        TurnFormat.resetFlagCachesForTest();
        LaneLogger.resetLaneDedupe();
        props();
    }


    /** GPM's driving sensors as the held night needs them: setNightMode from the car's light, and the send to the phone. */
    public static class FakeSensorsBase {
        public int sent, sentType;

        protected final void v(int type) {
            sent++;
            sentType = type;
        }
    }

    public static class FakeSensors extends FakeSensorsBase {
        public boolean illuminate = true, night;

        public final void setNightMode(int dim) {
            boolean raw = (dim == 0 || dim == 3) ? !illuminate : dim == 2;
            night = LaneLogger.nightFor(this, dim, raw);
        }


        /** The car's light at time t, as its listener hands it on. */
        void light(long t, boolean on) {
            LaneLogger.setMockNowForTest(t);
            illuminate = on;
            setNightMode(0);
        }
    }

    /** One re-check a second from 'from' to 'to', as the handler runs them. */
    private static void ticks(long from, long to) {
        for (long t = from; t <= to; t += 1000L) {
            LaneLogger.setMockNowForTest(t);
            LaneLogger.nightTickForTest();
        }
    }

    private static FakeSensors daySensors(long t) {
        LaneLogger.resetNightForTest();
        FakeSensors s = new FakeSensors();
        s.light(t, true);
        return s;
    }

    private static void theme(int mode, int night) {
        LaneLogger.setThemeForTest(new int[]{mode, night});
    }

    /** Sensors at day in a session (the re-check needs one), the car's theme as given. */
    private static FakeSensors themeSensors(long t, int mode, int night) {
        FakeSensors s = daySensors(t);
        LaneLogger.setInSessionForTest(Boolean.TRUE);
        theme(mode, night);
        return s;
    }

    /**
     * With the car's theme following hours or the sun, the night GPM reports to the phone and the
     * lane colours follow is the car's system night mode, at once and whatever the light sensor
     * says; a configuration change in a session sets it again and sends it if it changed. A fixed
     * theme, or one that can't be read: the light sensor and the hold.
     */
    private static void testNightTheme() throws Exception {
        props("persist.eg.night_hold", "1");
        final int SUN = LaneLogger.THEME_SUNRISE_SUNSET, HOURS = LaneLogger.THEME_SCHEDULED;
        final int DAY = LaneLogger.SYSTEM_DAY, NIGHT = LaneLogger.SYSTEM_NIGHT;

        // A morning drive after the car's sunrise: the phone stays day through a tunnel and the dark
        FakeSensors s = themeSensors(9600000L, SUN, DAY);
        LaneLogger.onTunnelState(true, 9600500L);
        s.light(9601000L, false);
        assertTrue("theme day, the light dark: the phone day", !s.night && s.sent == 0);
        assertEquals("theme day, the light dark: the lane colours day", 0, LaneLogger.nightForTest());
        LaneLogger.onTunnelState(false, 9640000L);
        ticks(9602000L, 9700000L);
        assertTrue("theme day: the phone day however long the dark lasts", !s.night && s.sent == 0);
        assertEquals("theme day: the lane colours day however long the dark lasts", 0, LaneLogger.nightForTest());

        // Sunset by the theme: a configuration change in a session, night set again and sent once
        s = themeSensors(9700500L, SUN, DAY);
        theme(SUN, NIGHT);
        LaneLogger.setMockNowForTest(9701000L);
        LaneLogger.nightRecheck();
        assertTrue("sunset: night, sent once as the night-mode sensor", s.night && s.sent == 1 && s.sentType == 10);
        assertEquals("sunset, the light still bright: the lane colours night", 1, LaneLogger.nightForTest());
        s.light(9702000L, true);
        assertTrue("theme night, the light bright: night", s.night);
        LaneLogger.nightRecheck();
        assertTrue("a configuration change that changes nothing: nothing sent", s.sent == 1);

        // Sunrise by the theme, the light bright: day, sent
        theme(SUN, DAY);
        LaneLogger.nightRecheck();
        assertTrue("sunrise: day, sent", !s.night && s.sent == 2);
        assertEquals("sunrise: the lane colours day", 0, LaneLogger.nightForTest());

        // Scheduled hours: the same
        theme(HOURS, NIGHT);
        LaneLogger.nightRecheck();
        assertTrue("scheduled hours, night: night, sent", s.night && s.sent == 3);
        theme(HOURS, DAY);
        s.light(9710000L, false);
        assertTrue("scheduled hours, day, the light dark: day", !s.night);

        // No session: a configuration change leaves the last session's sensors alone
        s = themeSensors(9750000L, SUN, DAY);
        LaneLogger.setInSessionForTest(Boolean.FALSE);
        theme(SUN, NIGHT);
        LaneLogger.nightRecheck();
        assertTrue("no session: nothing set or sent", !s.night && s.sent == 0);
        s.light(9751000L, true);
        assertTrue("no session, then the sensors' own call: the theme's night", s.night);

        // A fixed theme (always light, always dark): the light sensor and the hold, as before
        for (int fixed : new int[]{0, 1}) {
            s = themeSensors(9800000L + fixed * 100000L, fixed, fixed == 1 ? NIGHT : DAY);
            long t = 9801000L + fixed * 100000L;
            s.light(t, false);
            assertTrue("fixed theme " + fixed + ", the light dark: day at first (shade)", !s.night);
            ticks(t + 1000L, t + 15000L);
            assertTrue("fixed theme " + fixed + ", the light dark: night after 15 s", s.night);
            s.light(t + 20000L, true);
            assertTrue("fixed theme " + fixed + ", the light bright: day", !s.night);
        }

        // A night mode that can't be read (the system's automatic, 0): the light sensor
        s = themeSensors(10000000L, SUN, 0);
        s.light(10001000L, false);
        assertTrue("night mode unknown, the light dark: day at first (shade)", !s.night);
        ticks(10002000L, 10016000L);
        assertTrue("night mode unknown, the light dark: night after 15 s", s.night);

        // From the hold to the theme: a withheld night ends with the theme's day
        s = daySensors(10100000L);
        LaneLogger.setInSessionForTest(Boolean.TRUE);
        s.light(10101000L, false);
        theme(SUN, DAY);
        LaneLogger.nightRecheck();
        ticks(10102000L, 10130000L);
        assertTrue("withheld, then the theme: day, nothing sent", !s.night && s.sent == 0);
        assertEquals("withheld, then the theme: the lane colours day", 0, LaneLogger.nightForTest());

        // Night or day chosen by hand: as chosen, whatever the theme
        s = themeSensors(10200000L, SUN, NIGHT);
        LaneLogger.setMockNowForTest(10201000L);
        s.setNightMode(1);
        assertTrue("day by hand at night: day", !s.night);
        LaneLogger.nightRecheck();
        assertTrue("day by hand: a configuration change keeps it", !s.night && s.sent == 0);
        theme(SUN, DAY);
        s.setNightMode(2);
        assertTrue("night by hand by day: night", s.night);

        // night_hold off: the light sensor as before, and no re-check
        props("persist.eg.night_hold", "0");
        s = themeSensors(10300000L, SUN, DAY);
        s.light(10301000L, false);
        assertTrue("switched off, theme day, the light dark: night at once", s.night);
        theme(SUN, NIGHT);
        s.light(10302000L, true);
        LaneLogger.nightRecheck();
        assertTrue("switched off: the light's day, and nothing sent", !s.night && s.sent == 0);

        // The log names what decided
        File log = new File(sTmp, "files/evergreen/evergreen_tbt_aa.log");
        props("persist.eg.night_hold", "1", "persist.eg.tbt_log", "1");
        Thread.sleep(2500);
        int from = log.exists() ? read(log).length() : 0;
        s = themeSensors(10400000L, SUN, DAY);
        s.light(10401000L, false);
        theme(SUN, NIGHT);
        LaneLogger.nightRecheck();
        Thread.sleep(2500);
        String text = read(log);
        text = text.length() >= from ? text.substring(from) : text;
        StringBuilder seen = new StringBuilder();
        for (String l : text.split("\n")) {
            int i = l.indexOf("\tgpm-night-source\t");
            if (i >= 0) seen.append(l.substring(i + 18)).append('|');
        }
        assertEquals("the source and the night, each change",
                "light\treported=day\tlight=day\tdim=0|theme\treported=day\tlight=night\tdim=0|"
                        + "theme\treported=night\tlight=night\tdim=0|", seen.toString());
        props("persist.eg.night_hold", "1");
        LaneLogger.resetNightForTest();
    }


    /** Dusk held as in testNightHold, but the session has ended: the tick sends nothing to it. */
    private static void testNightTickWithoutSession() throws Exception {
        System.out.println("Testing that a held night isn't sent once the session has ended...");
        props("persist.eg.night_hold", "1");
        FakeSensors s = daySensors(1700000L);
        LaneLogger.setInSessionForTest(Boolean.FALSE);
        s.light(4000000L, false);
        ticks(4001000L, 4030000L);
        assertEquals("no session: nothing sent to it", 0, s.sent);
        LaneLogger.setInSessionForTest(null);
        System.out.println("PASS: no session, no held night sent.");
    }
    /**
     * The phone's and the lane colours' night follows the cluster's theme: not the dark of a tunnel
     * or of shade, but a night that lasts. Times are from recorded drives (ms).
     */
    private static void testNightHold() throws Exception {
        System.out.println("Testing day/night kept to the cluster's through tunnels and shade...");
        // In a session throughout (daySensors resets that): the held night goes to it
        props("persist.eg.night_hold", "1");

        // A tunnel: reported, dark 0.7 s later, left 72 s on, light again 24 s after that
        FakeSensors s = daySensors(1700000L);
        LaneLogger.setInSessionForTest(Boolean.TRUE);
        LaneLogger.onTunnelState(true, 1793972L);
        s.light(1794712L, false);
        assertTrue("tunnel: the phone stays day", !s.night);
        assertEquals("tunnel: the lane colours stay day", 0, LaneLogger.nightForTest());
        for (long t = 1795000L; t < 1865000L; t += 1000L) {
            if ((t - 1795000L) % 5000L == 0) LaneLogger.onTunnelState(true, t);
            LaneLogger.setMockNowForTest(t);
            LaneLogger.nightTickForTest();
            assertTrue("tunnel: still day at " + t, !s.night && s.sent == 0);
        }
        LaneLogger.onTunnelState(false, 1865878L);
        ticks(1866000L, 1889000L);
        assertTrue("after the tunnel, still dark: day until the car's light is back", !s.night && s.sent == 0);
        s.light(1890024L, true);
        assertTrue("light back: day", !s.night);
        assertEquals("light back: day for the lanes", 0, LaneLogger.nightForTest());

        // A second tunnel, light again 2.8 s after it
        LaneLogger.onTunnelState(true, 2038176L);
        s.light(2039221L, false);
        for (long t = 2040000L; t <= 2080000L; t += 1000L) {
            if (t % 5000L == 0) LaneLogger.onTunnelState(true, t);
            ticks(t, t);
        }
        LaneLogger.onTunnelState(false, 2080935L);
        ticks(2081000L, 2083000L);
        s.light(2083739L, true);
        assertTrue("second tunnel: never night", !s.night && s.sent == 0);

        // Shade: dark for 10.5 s, 9.5 s and 7.6 s
        long[][] shade = {{2385971L, 2396435L}, {2413098L, 2422548L}, {3313608L, 3321226L}};
        for (long[] f : shade) {
            s.light(f[0], false);
            assertTrue("shade: day at first", !s.night);
            ticks(f[0] + 1000L, f[1]);
            assertTrue("shade: day throughout", !s.night && s.sent == 0);
            s.light(f[1], true);
            assertTrue("shade over: day", !s.night);
        }

        // Dusk: dark and staying dark is night after 15 s, set again and sent to the phone once
        s.light(4000000L, false);
        ticks(4001000L, 4014000L);
        assertTrue("dusk: day for the first 14 s", !s.night && s.sent == 0);
        ticks(4015000L, 4015000L);
        assertTrue("dusk: night at 15 s", s.night);
        assertEquals("dusk: night for the lanes", 1, LaneLogger.nightForTest());
        assertEquals("dusk: sent to the phone once", 1, s.sent);
        assertEquals("dusk: as the night-mode sensor", 10, s.sentType);
        ticks(4016000L, 4030000L);
        assertEquals("dusk: not sent again", 1, s.sent);
        s.light(4031000L, false);
        assertTrue("night, and the car says dark again: night stays", s.night);
        assertEquals("night stays for the lanes", 1, LaneLogger.nightForTest());
        // and day at once when the light is back
        s.light(4040000L, true);
        assertTrue("dawn: day at once", !s.night);
        assertEquals("dawn: day for the lanes", 0, LaneLogger.nightForTest());

        // Dusk falls in a tunnel: night 60 s after it at the latest
        s = daySensors(5000000L);
        LaneLogger.setInSessionForTest(Boolean.TRUE);
        LaneLogger.onTunnelState(true, 5010000L);
        s.light(5011000L, false);
        LaneLogger.onTunnelState(false, 5030000L);
        ticks(5031000L, 5089000L);
        assertTrue("dark in a tunnel and after: day for 59 s after it", !s.night);
        ticks(5090000L, 5090000L);
        assertTrue("dark in a tunnel and after: night at 60 s", s.night && s.sent == 1);

        // Dark that began well before the tunnel isn't the tunnel's: only the tunnel itself withholds it
        s = daySensors(6000000L);
        LaneLogger.setInSessionForTest(Boolean.TRUE);
        s.light(6010000L, false);
        LaneLogger.onTunnelState(true, 6020000L);
        ticks(6011000L, 6026000L);
        assertTrue("dark before a tunnel: day in it", !s.night);
        LaneLogger.onTunnelState(false, 6027000L);
        ticks(6027000L, 6027000L);
        assertTrue("dark before a tunnel: night once out of it, 15 s having passed", s.night);

        // A tunnel never reported over (the navigation app stopped): it lapses 15 s after its last report, and the car's own night passes
        s = daySensors(7000000L);
        LaneLogger.setInSessionForTest(Boolean.TRUE);
        LaneLogger.onTunnelState(true, 7010000L);
        s.light(7011000L, false);
        ticks(7012000L, 7025000L);
        assertTrue("tunnel not repeated: day while it may still be one", !s.night);
        ticks(7026000L, 7026000L);
        assertTrue("tunnel not repeated: then the car's own night", s.night && s.sent == 1);

        // A tunnel longer than 10 minutes: night from then
        s = daySensors(8000000L);
        LaneLogger.setInSessionForTest(Boolean.TRUE);
        LaneLogger.onTunnelState(true, 8010000L);
        s.light(8011000L, false);
        for (long t = 8012000L; t <= 8610000L; t += 1000L) {
            if (t % 5000L == 0) LaneLogger.onTunnelState(true, t);
            LaneLogger.setMockNowForTest(t);
            LaneLogger.nightTickForTest();
        }
        assertTrue("long tunnel: day for 10 minutes", !s.night);
        ticks(8611000L, 8611000L);
        assertTrue("long tunnel: then night", s.night);

        // The first value from a session's sensors passes as it is (a start at night is night at once)
        LaneLogger.resetNightForTest();
        s = new FakeSensors();
        s.light(9000000L, false);
        assertTrue("start in the dark: night at once", s.night);
        FakeSensors s2 = new FakeSensors();
        s.light(9001000L, true);
        s2.light(9002000L, false);
        assertTrue("another session's sensors, dark: night at once", s2.night);

        // Night or day chosen by hand passes at once, in a tunnel too
        s = daySensors(9100000L);
        LaneLogger.setInSessionForTest(Boolean.TRUE);
        LaneLogger.onTunnelState(true, 9101000L);
        LaneLogger.setMockNowForTest(9102000L);
        s.setNightMode(2);
        assertTrue("night by hand: night", s.night);
        s.setNightMode(1);
        assertTrue("day by hand: day", !s.night);
        LaneLogger.onTunnelState(false, 9103000L);

        // persist.eg.night_hold=0 or unset: the car's own, as before
        props("persist.eg.night_hold", "0");
        s = daySensors(9200000L);
        LaneLogger.setInSessionForTest(Boolean.TRUE);
        s.light(9201000L, false);
        assertTrue("switched off: night at once", s.night);
        props();
        s = daySensors(9250000L);
        LaneLogger.setInSessionForTest(Boolean.TRUE);
        s.light(9251000L, false);
        assertTrue("unset: night at once", s.night);
        props("persist.eg.night_hold", "1");

        // Sensors without the send we know: nothing withheld, since it couldn't be let go again
        LaneLogger.resetNightForTest();
        Object other = new Object();
        LaneLogger.setMockNowForTest(9300000L);
        assertTrue("unknown sensors: day", !LaneLogger.nightFor(other, 0, false));
        assertTrue("unknown sensors: night at once", LaneLogger.nightFor(other, 0, true));

        testNightTheme();

        // The log says what was withheld and when it ended
        props("persist.eg.night_hold", "1", "persist.eg.tbt_log", "1");
        s = daySensors(9400000L);
        LaneLogger.setInSessionForTest(Boolean.TRUE);
        s.light(9401000L, false);
        s.light(9405000L, true);
        s.light(9500000L, false);
        ticks(9501000L, 9515000L);
        props();
        LaneLogger.resetNightForTest();
        LaneLogger.setMockNowForTest(null);
        System.out.println("PASS: day/night kept to the cluster's.");
        LaneLogger.setInSessionForTest(null);
    }

    /** In daylight the lanes to use are blue (the cluster's day theme is white); grey stays; at night or before the car says, unchanged. */
    private static void testDaylightBlue() throws Exception {
        byte[] f = carFrame(new int[]{0x03, 0x01, 0x0d}, new int[][]{{0x07}, {0x01}, {0x10, 0x12}});
        LaneLogger.setNightForTest(-1);
        assertTrue("not said yet: unchanged", java.util.Arrays.equals(f, LaneLogger.daylight(f)));
        LaneLogger.setNightForTest(1);
        assertTrue("night: unchanged", java.util.Arrays.equals(f, LaneLogger.daylight(f)));
        LaneLogger.setNightForTest(0);
        byte[] day = LaneLogger.daylight(f);
        assertTrue("day: grey lane stays grey", st(day, 0) == 0x03);
        assertTrue("day: white lane blue", st(day, 1) == 0x02);
        assertTrue("day: white stem blue, grey branch grey", st(day, 2) == 0x0e);
        assertTrue("day: pieces kept", (day[19 + 6] & 0xff) == 0x10 && (day[20 + 6] & 0xff) == 0x12);
        assertTrue("day: the frame given isn't changed", st(f, 1) == 0x01);
        assertTrue("no lanes: unchanged", LaneLogger.daylight(new byte[]{(byte) 0xf1, 0}).length == 2);

        // Through the builder: the car's junction lanes before Google's turn, in daylight
        props("persist.eg.car_lanes", "1", "persist.eg.ar_hud", "1");
        LaneLogger.resetLaneDedupe();
        byte[] stock0 = new byte[81];
        stock0[0] = (byte) 0xf1;
        LaneLogger.setMockNowForTest(1000L);
        LaneLogger.setNightForTest(0);
        String google5 = "050101000001010000010100000202000002020000";
        LaneLogger.buildLaneFrame(google5, stock0);
        LaneLogger.logDist(2687, 2687, 0);
        LaneLogger.onCarFrameForTest(carFrame(new int[]{0x01, 0x01, 0x05}, new int[][]{{0x07}, {0x01}, {0x10, 0x12}}));
        LaneLogger.onCarDistForTest(new int[]{850, 3, 0});
        byte[] junction = LaneLogger.buildLaneFrame(google5, stock0);
        assertTrue("day, junction first: left grey", st(junction, 0) == 0x03);
        assertTrue("day, junction first: straight blue", st(junction, 1) == 0x02);
        LaneLogger.setNightForTest(1);
        assertTrue("night again: straight white", st(LaneLogger.buildLaneFrame(google5, stock0), 1) == 0x01);
        LaneLogger.setNightForTest(-1);
        LaneLogger.setMockNowForTest(null);
        LaneLogger.resetLaneDedupe();
        props();
    }


    private static void testRawManeuver() {
        // A step (field 1) holding a maneuver (field 1): type 34 (roundabout, exit number and angle),
        // exit 2, angle 225; and one lane (field 3) with one straight direction
        String hex = "0a0f" + "0a07" + "0822" + "1002" + "18e101" + "1a04" + "0a020801";
        LaneLogger.onNavDump("S 17 " + hex);
        assertTrue("raw maneuver: type, exit, angle, lanes (" + LaneLogger.getLastRawManeuverForTest() + ")",
                "34\t2\t225\tlanes=1".equals(LaneLogger.getLastRawManeuverForTest()));
        // Without a maneuver: -1 for each
        LaneLogger.onNavDump("S 6 " + "0a04" + "1a020a00");
        assertTrue("raw maneuver absent: -1 (" + LaneLogger.getLastRawManeuverForTest() + ")",
                "-1\t-1\t-1\tlanes=1".equals(LaneLogger.getLastRawManeuverForTest()));
        // A keep right (type 4) whose one lane lights only its slight right: logged as such
        LaneLogger.onNavDump("S 14 " + "0a0c" + "0a020804" + "1a060a0408031001");
        assertTrue("keep right, only a slight arrow lit: slight=1 (" + LaneLogger.getLastRawManeuverForTest() + ")",
                "4\t-1\t-1\tlanes=1\tslight=1".equals(LaneLogger.getLastRawManeuverForTest()));
        // ... and with its straight arrow lit: not
        LaneLogger.onNavDump("S 14 " + "0a0c" + "0a020804" + "1a060a0408011001");
        assertTrue("keep right, a straight arrow lit: no slight (" + LaneLogger.getLastRawManeuverForTest() + ")",
                "4\t-1\t-1\tlanes=1".equals(LaneLogger.getLastRawManeuverForTest()));
    }

    /** A length-delimited protobuf field: its tag, length and bytes. */
    private static byte[] pbField(int fn, byte[] payload) {
        java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
        int tag = (fn << 3) | 2;
        for (int v : new int[]{tag, payload.length}) {
            while (v >= 0x80) {
                out.write((v & 0x7f) | 0x80);
                v >>>= 7;
            }
            out.write(v);
        }
        out.write(payload, 0, payload.length);
        return out.toByteArray();
    }

    private static byte[] cat(byte[]... parts) {
        java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
        for (byte[] b : parts) out.write(b, 0, b.length);
        return out.toByteArray();
    }

    /** A step block (field 1, the step) with a road name (2: 1), an instruction (4: 1) and an optional maneuver (1). */
    private static String stepDump(String road, String cue, byte[] maneuver) throws Exception {
        byte[] step = cat(maneuver == null ? new byte[0] : pbField(1, maneuver),
                road == null ? new byte[0] : pbField(2, pbField(1, road.getBytes("UTF-8"))),
                cue == null ? new byte[0] : pbField(4, pbField(1, cue.getBytes("UTF-8"))));
        byte[] state = pbField(1, step);
        return "S " + state.length + " " + LaneLogger.bytesToHex(state, 0, state.length);
    }

    /**
     * The road-name line with the road name first: a turn whose text is the step block's instruction
     * gets NameLines.roadFirst of it and the step's road name; another text, a turn of another kind and
     * a turn after the route ends are left alone; a roundabout with a blank instruction gets its road
     * name after the exit number.
     */
    private static void testStepTextRoadFirst() throws Exception {
        TurnFormat.onStatus(0);
        TurnFormat.onStatus(1);
        String instr = "I-90 W Halvering / Lakeview";
        LaneLogger.onNavDump(stepDump("I-90 W", instr, null));
        assertEquals("the step's instruction: road first", "I-90 W\nHalvering / Lakeview", TurnFormat.formatRoadName(instr, 7, -1, -1));
        assertEquals("another text: as given", "Pellmoor St", TurnFormat.formatRoadName("Pellmoor St", 7, -1, -1));
        assertEquals("not a turn event (32): as given", instr, TurnFormat.formatRoadName(instr, 32, -1, -1));
        String waze = "41 WEST   Dunmarrow\nHalvering / Lakeview";
        LaneLogger.onNavDump(stepDump("41 WEST   Dunmarrow", waze, null));
        assertEquals("road, break, destinations: unchanged", waze, TurnFormat.formatRoadName(waze, 8, -1, -1));
        LaneLogger.onNavDump(stepDump(null, "Turn right", null));
        assertEquals("no road name: the instruction", "Turn right", TurnFormat.formatRoadName("Turn right", 4, -1, -1));
        // A roundabout (type 34, exit 2) whose instruction is blank and road set
        byte[] roundabout = {0x08, 0x22, 0x10, 0x02};
        LaneLogger.onNavDump(stepDump("Lakeview, Halvering", "    ", roundabout));
        assertEquals("roundabout, blank instruction: exit number, then the road name", "Exit 2 · Lakeview, Halvering",
                TurnFormat.formatRoadName("    ", 13, -1, 2));
        // The cluster's line: one line too wide is broken onto two where line 1 is longest and fits
        assertEquals("roundabout, the cluster's line: at the exit's number, line 2 fitting", "Exit 2\nLakeview, Halvering",
                NameProbe.road(null, "Exit 2 · Lakeview, Halvering"));
        // A roundabout's instruction with its road name and more: one line (the exit number goes in front); the
        // cluster's line breaks at the road name's end, the step's, the HUD's stays one line
        String rbCue = "Pellmoor St toward Halvering";
        LaneLogger.onNavDump(stepDump("Pellmoor St", rbCue, roundabout));
        String rbLine = TurnFormat.formatRoadName(rbCue, 13, -1, 2);
        assertEquals("roundabout with its road name: one line, as before", "Exit 2 · Pellmoor St toward Halvering", rbLine);
        assertEquals("... the step's road name kept for the cluster's line", "Pellmoor St", TurnFormat.stepRoadIn(rbLine));
        assertEquals("... the cluster's line breaks at its end", "Exit 2 · Pellmoor St\ntoward Halvering", NameProbe.road(null, rbLine));
        assertEquals("... the HUD's as before", NameLines.forHud(rbLine), NameProbe.hud(rbLine));
        assertEquals("another line: no road name", null, TurnFormat.stepRoadIn("Exit 2 · Pellmoor St"));
        String other = "Exit 2 · Pellmoor St toward Halvering";
        TurnFormat.formatRoadName("Turn right", 4, -1, -1);
        assertEquals("a text not the step's: no road name", null, TurnFormat.stepRoadIn("Turn right"));
        assertEquals("... the cluster's line breaks at the join", "Exit 2\nPellmoor St toward Halvering", NameProbe.road(null, other));
        LaneLogger.onNavDump(stepDump("I-90 W", instr, null));
        TurnFormat.onStatus(0);
        assertEquals("after the route ends: as given", instr, TurnFormat.formatRoadName(instr, 7, -1, -1));
        assertEquals("after the route ends: no road name", null, TurnFormat.stepRoadIn(instr));
        LaneLogger.onNavDump("S 6 " + "0a04" + "1a020a00");
    }

    private static void testDensity() throws Exception {
        props("persist.eg.aa_dpi", "200");
        assertEquals("aa_dpi=200 scales 240 to 200", 200, LaneLogger.overrideDensity(1920, 720, 240));
        assertEquals("aa_dpi=200 scales 160 to 133", 133, LaneLogger.overrideDensity(1280, 480, 160));
        props("persist.eg.aa_dpi", "99");
        assertEquals("aa_dpi below 100: the car's own", 240, LaneLogger.overrideDensity(1920, 720, 240));
        props("persist.eg.aa_dpi", "321");
        assertEquals("aa_dpi above 320: the car's own", 240, LaneLogger.overrideDensity(1920, 720, 240));
        props("persist.eg.aa_dpi", "x");
        assertEquals("aa_dpi not a number: the car's own", 240, LaneLogger.overrideDensity(1920, 720, 240));
        props();
        assertEquals("aa_dpi unset: the car's own", 240, LaneLogger.overrideDensity(1920, 720, 240));
        props("persist.eg.aa_dpi", "300");
        assertEquals("aa_dpi=300 scales 240 to 300", 300, LaneLogger.overrideDensity(1920, 720, 240));
        props("persist.eg.aa_dpi", "240");
        assertEquals("aa_dpi=240 (the car's own): no override", 160, LaneLogger.overrideDensity(1280, 480, 160));
        props();
        assertEquals("nothing set: the car's own", 240, LaneLogger.overrideDensity(1920, 720, 240));
        System.out.println("PASS: AA density from persist.eg.aa_dpi.");
    }

    /**
     * The perf-stat line: the box's rebuilds (calls, builds, their time), waits for the verdict's
     * lock, and the sends to the cluster by kind, counted where they happen and written by the
     * logger thread once a minute, only while guidance is active, the counts then back to 0.
     */
    private static void testPerfStat(File logs) throws Exception {
        class Cluster extends NavigationCluster {
            @Override public void updateLaneInfo(byte[] f) {}
            @Override public void updateRemainDis(int d, int u, int t, int g) {}
            @Override public void updateTBTSubInfo2C(int d1, int t1, int u1, int d2, int t2, int u2, int d3, int t3, int u3) {}
        }
        File log = new File(logs, "evergreen_tbt_aa.log");
        laneSetup(70000L);
        LaneLogger.perfStatForTest(); // from 0
        Cluster c = new Cluster();
        byte[] stock0 = new byte[81];
        stock0[0] = (byte) 0xf1;
        turn(4, 2, 300);
        LaneLogger.buildLaneFrame("0101010000", stock0);
        LaneLogger.onDistanceChanged(c, 0.2f, 2); // a rebuild: the app's lanes and the box
        LaneLogger.onDistanceChanged(c, 0.2f, 2); // nothing changed: no build
        LaneLogger.sendHudDistIfChanged(c, 0.2f, 2);
        LaneLogger.logClusterCrossroadName(null);
        String line = LaneLogger.perfStatForTest();
        java.util.regex.Matcher m = java.util.regex.Pattern.compile(
                "^box=(\\d+)\tbuilds=(\\d+)\tbox-us=(\\d+)\tbox-max-us=(\\d+)\tlock-waits=(\\d+)\tlock-max-us=(\\d+)\t"
                + "sends=tbt:(\\d+),trap:(\\d+),lanes:(\\d+),remain:(\\d+),hud:(\\d+),gpm-sub:(\\d+),gpm-crossroad:(\\d+),gpm-turnlist:(\\d+),gpm-lanes:(\\d+)$").matcher(line);
        assertTrue("perf-stat: its fields (" + line + ")", m.find());
        assertEquals("perf-stat: two box rebuilds", 2, Integer.parseInt(m.group(1)));
        assertEquals("perf-stat: one of them built", 1, Integer.parseInt(m.group(2)));
        assertTrue("perf-stat: their time, the longest no more than all", Long.parseLong(m.group(4)) <= Long.parseLong(m.group(3)));
        assertEquals("perf-stat: one lane frame sent", 1, Integer.parseInt(m.group(9)));
        assertEquals("perf-stat: one box distance sent", 1, Integer.parseInt(m.group(10)));
        assertEquals("perf-stat: one HUD distance sent", 1, Integer.parseInt(m.group(11)));
        assertEquals("perf-stat: GPM's own crossroad name counted", 1, Integer.parseInt(m.group(13)));
        assertTrue("perf-stat: read, then back to 0", LaneLogger.perfStatForTest().startsWith("box=0\tbuilds=0\t"));

        // Written by the logger thread while guidance is active, and not otherwise
        props("persist.eg.tbt_log", "1", "persist.eg.car_lanes", "1", "persist.eg.ar_hud", "1");
        log.delete();
        Thread.sleep(2500); // the logger looks for a removed log once a second; until then a line goes to the old one
        LaneLogger.onDistanceChanged(c, 0.2f, 2);
        LaneLogger.perfTickForTest();
        Thread.sleep(2500);
        String text = read(log);
        assertTrue("perf-stat written while guidance is active", text.contains("\tperf-stat\tbox=1\tbuilds="));
        TurnFormat.onStatus(0);
        LaneLogger.perfTickForTest();
        Thread.sleep(2500);
        assertEquals("not written without guidance", 1, read(log).split("\tperf-stat\t").length - 1);
        laneTeardown();
        System.out.println("PASS: perf-stat: the box's rebuilds and the cluster sends, once a minute while guidance is active.");
    }

    private static void testTurnImages(File logs) throws Exception {
        File log = new File(logs, "evergreen_tbt_aa.log");
        log.delete();
        Thread.sleep(2500);
        props("persist.eg.tbt_log", "1");
        assertTrue("nav_image unset: symbols, as GPM asks", !LaneLogger.navImageMode());
        props("persist.eg.tbt_log", "1", "debug.eg.nav_image", "1");
        assertTrue("nav_image=1: turn pictures", LaneLogger.navImageMode());
        byte[] png = {(byte) 0x89, 'P', 'N', 'G', 13, 10, 26, 10, 1, 2, 3};
        byte[] other = {7, 7, 7};
        java.util.zip.CRC32 c = new java.util.zip.CRC32();
        c.update(png, 0, png.length);
        String crc = String.format("%08x", c.getValue());
        LaneLogger.logRawTurn("Main Street", 1, 13, png, 3, 270);
        LaneLogger.logRawTurn("Main Street", 1, 13, png, 3, 270);
        LaneLogger.logRawTurn("Main Street", 2, 4, other, -1, -1);
        Thread.sleep(2500);
        String text = read(log);
        assertTrue("the setup's choice logged", text.contains("\tnav-cluster-type\tENUM\n") && text.contains("\tnav-cluster-type\tIMAGE\n"));
        String first = "turnimg-001-e13-s1-n3-a270-" + crc + ".png";
        assertTrue("a new picture: its length, CRC and file on the turn's line",
                text.contains("\traw-turn\t<11 chars>\t1\t13\t11\t3\t270\t" + crc + "\t" + first + "\n"));
        assertTrue("the same picture again: its CRC only", text.contains("\t11\t3\t270\t" + crc + "\n"));
        File f = new File(logs, first);
        assertTrue("the picture kept beside the log, as sent", f.exists() && java.util.Arrays.equals(Files.readAllBytes(f.toPath()), png));
        int kept = 0;
        for (File x : logs.listFiles()) if (x.getName().startsWith("turnimg-")) kept++;
        assertEquals("a repeat is not kept twice; a picture that is not a PNG is kept as .bin", 2, kept);
        assertTrue("not a PNG: .bin", new File(logs, "turnimg-002-e4-s2-n-1-a-1-" + String.format("%08x", crc32(other)) + ".bin").exists());
        LaneLogger.logRawTurn("Main Street", 1, 4, null, -1, -1);
        Thread.sleep(2500);
        assertTrue("the log goes on after the pictures are kept", read(log).contains("\traw-turn\t<11 chars>\t1\t4\t0\t-1\t-1\n"));
        for (File x : logs.listFiles()) if (x.getName().startsWith("turnimg-")) x.delete();
        System.out.println("PASS: turn pictures: asked for only with nav_image=1; each new one kept beside the log, named by its turn and CRC.");
    }

    private static void testGalVersion(File logs) throws Exception {
        assertTrue("unset, blank, junk or below 1.6: the library's own", LaneLogger.galVersion(null) == null
                && LaneLogger.galVersion("") == null && LaneLogger.galVersion("7") == null && LaneLogger.galVersion("7.") == null
                && LaneLogger.galVersion("x7.0") == null && LaneLogger.galVersion("7.0.1") == null
                && LaneLogger.galVersion("1.5") == null && LaneLogger.galVersion("0.9") == null
                && LaneLogger.galVersion("100.0") == null && LaneLogger.galVersion("7.100") == null
                && LaneLogger.galVersion("-1.6") == null);
        assertTrue("M.m read as major, minor", java.util.Arrays.equals(LaneLogger.galVersion("7.0"), new int[]{7, 0})
                && java.util.Arrays.equals(LaneLogger.galVersion(" 5.1 "), new int[]{5, 1})
                && java.util.Arrays.equals(LaneLogger.galVersion("1.6"), new int[]{1, 6})
                && java.util.Arrays.equals(LaneLogger.galVersion("99.99"), new int[]{99, 99}));

        File log = new File(logs, "evergreen_tbt_aa.log");
        File dir = new File(logs, "gal-version-test");
        File f = new File(dir, "gal-version");
        LaneLogger.setGalVersionFileForTest(f);
        try {
            props("persist.eg.tbt_log", "1", "debug.eg.gal_version", "7.0");
            LaneLogger.galVersionForSession();
            assertTrue("set: the folder made and the file written, major then minor",
                    f.exists() && java.util.Arrays.equals(Files.readAllBytes(f.toPath()), new byte[]{7, 0}));
            props("persist.eg.tbt_log", "1", "debug.eg.gal_version", "5.1");
            LaneLogger.galVersionForSession();
            assertTrue("set again: rewritten", java.util.Arrays.equals(Files.readAllBytes(f.toPath()), new byte[]{5, 1}));
            props("persist.eg.tbt_log", "1", "debug.eg.gal_version", "junk");
            LaneLogger.galVersionForSession();
            assertTrue("not a version: the file removed", !f.exists());
            props("persist.eg.tbt_log", "1", "debug.eg.gal_version", "6.1");
            LaneLogger.galVersionForSession();
            props("persist.eg.tbt_log", "1");
            LaneLogger.galVersionForSession();
            assertTrue("cleared: the file removed", !f.exists());
            LaneLogger.galVersionForSession();
            assertTrue("cleared, no file: none made", !f.exists());
            props("persist.eg.tbt_log", "1", "persist.eg.gal_version", "5.1");
            LaneLogger.galVersionForSession();
            assertTrue("the persistent one alone: written", java.util.Arrays.equals(Files.readAllBytes(f.toPath()), new byte[]{5, 1}));
            props("persist.eg.tbt_log", "1", "persist.eg.gal_version", "5.1", "debug.eg.gal_version", "7.0");
            LaneLogger.galVersionForSession();
            assertTrue("both: the one a restart clears comes first", java.util.Arrays.equals(Files.readAllBytes(f.toPath()), new byte[]{7, 0}));
            props("persist.eg.tbt_log", "1", "persist.eg.gal_version", "5.1", "debug.eg.gal_version", "1.6");
            LaneLogger.galVersionForSession();
            assertTrue("1.6 until a restart over a persistent 5.1: 1.6 asked", java.util.Arrays.equals(Files.readAllBytes(f.toPath()), new byte[]{1, 6}));
            props("persist.eg.tbt_log", "1", "persist.eg.gal_version", "5.1", "debug.eg.gal_version", "junk");
            LaneLogger.galVersionForSession();
            assertTrue("junk until a restart over a persistent 5.1: the library's own", !f.exists());
            props("persist.eg.tbt_log", "1", "persist.eg.gal_version", "junk");
            LaneLogger.galVersionForSession();
            assertTrue("a persistent one that is not a version: the library's own", !f.exists());
            props("debug.eg.gal_version", "7.0");
            LaneLogger.galVersionForSession();
            assertTrue("written with the log off too", f.exists());
            props("persist.eg.tbt_log", "1");
            LaneLogger.galVersionForSession();
            Thread.sleep(2500);
            String text = read(log);
            StringBuilder seen = new StringBuilder();
            for (String l : text.split("\n")) if (l.contains("\tgal-version\t")) seen.append(l.substring(l.indexOf("\tgal-version\t") + 13)).append(' ');
            assertTrue("each session's choice logged while the log is on, in order: " + seen,
                    seen.toString().equals("7.0 5.1 1.6 6.1 1.6 1.6 5.1 7.0 1.6 1.6 1.6 1.6 "));
        } finally {
            f.delete();
            dir.delete();
            props();
        }
        System.out.println("PASS: gal_version: M.m from 1.6 up written for the library at each session start; otherwise no file.");
    }

    private static long crc32(byte[] b) {
        java.util.zip.CRC32 c = new java.util.zip.CRC32();
        c.update(b, 0, b.length);
        return c.getValue();
    }

    private static void testLogs(File logs) throws Exception {
        File log = new File(logs, "evergreen_tbt_aa.log");
        props("persist.eg.tbt_log", "1");
        LaneLogger.logRawTurn("Main Street", 1, 2, null, 3, 90);
        LaneLogger.logAhead(0, "Rue \u00c9t\u00e9", 1, 2, 0);
        LaneLogger.logClusterCrossroadName(new Named("Elm & 5th"));
        LaneLogger.logClusterDestName(new Named("Home"));
        LaneLogger.logRawDist(120, 9, 120000, 1);
        LaneLogger.logClusterTurnListNew("Elm".getBytes("UTF-8"));
        // A turn frame: where its side roads came from as its last field, on the frames that have one
        LaneLogger.logClusterTbtInfo(13, 2065, 90.0f, 0.2f, 0, 0, 2, 7, 0, 0, "lanes");
        LaneLogger.logClusterTbtInfo(13, 5, 45.0f, 0.1f, 0, 0, 2, 3, 0, 1, "fixed");
        LaneLogger.logClusterTbtInfo(31, 0, 180.0f, 0.3f, 0, 0, 2, 9, 0);
        Thread.sleep(2500);
        String text = read(log);
        assertTrue("log: a frame's side roads from the lanes", text.contains("\tcluster-TBTInfo\t13\t2065\t90.0\t0.2\t0\t0\t2\t7\t0\tside=lanes\n"));
        assertTrue("log: ... after smooth=1", text.contains("\tcluster-TBTInfo\t13\t5\t45.0\t0.1\t0\t0\t2\t3\t0\tsmooth=1\tside=fixed\n"));
        assertTrue("log: no side field without a source", text.contains("\tcluster-TBTInfo\t31\t0\t180.0\t0.3\t0\t0\t2\t9\t0\n"));
        // ... as the turn view sends it: a right turn whose lanes point straight and right, side_roads=lanes
        props("persist.eg.tbt_log", "1", "persist.eg.ar_hud", "1", "persist.eg.side_roads", "lanes");
        TurnFormat.onStatus(1);
        LaneLogger.onNavDump("S 20 " + "0a12" + "0a020808" + "1a040a020801" + "1a060a0408051001");
        TurnFormat.onNextTurn(4, 2, -1);
        TurnFormat.onNextTurnDistance(300, 300, 0);
        TurnFormat.formatTBT(67, 65535, 90.0f, 300, 0, 0, 0, 32);
        TurnFormat.sendTBT(new com.hkmc.cluster.NavigationCluster(), TurnFormat.getTbtDisplayType(), TurnFormat.getTbtSideStreet(),
                TurnFormat.getTbtDirection(), TurnFormat.getTbtDistance(), 0, TurnFormat.getTbtCombi(), TurnFormat.getTbtScale(),
                TurnFormat.getTbtBar(), TurnFormat.getTbtBarErr());
        TurnFormat.onStatus(0);
        Thread.sleep(2500);
        text = read(log);
        assertTrue("log: the turn view's frame, its side roads from the lanes", text.contains("\tcluster-TBTInfo\t13\t17\t90.0\t")
                && text.contains("\tside=lanes\n"));
        props("persist.eg.tbt_log", "1");
        assertTrue("log: in the app's files folder, with its header", text.contains("\theader\tEvergreenAALogger"));
        assertTrue("log: folder is 0700",
                "rwx------".equals(PosixFilePermissions.toString(Files.getPosixFilePermissions(logs.toPath()))));
        assertTrue("log: road name as its length", text.contains("\traw-turn\t<11 chars>\t1\t2\t0\t3\t90\n"));
        assertTrue("log: ahead road as its length (characters, not bytes)", text.contains("\tahead\t0\t<7 chars>\t"));
        assertTrue("log: crossroad as its length", text.contains("\tcluster-CrossroadName\t<9 chars>\n"));
        assertTrue("log: destination as its length", text.contains("\tcluster-DestName\t<4 chars>\n"));
        assertTrue("log: numbers as they are", text.contains("\traw-dist\t120\t9\t120000\t1\n"));
        assertTrue("log: the turn list's bytes as their length", text.contains("\tcluster-TurnListNew\t<3 bytes>\n"));
        assertTrue("log: no name in it", !text.contains("Main") && !text.contains("Elm") && !text.contains("Home")
                && !text.contains("Rue") && !text.contains("456c6d"));

        props("persist.eg.tbt_log", "1", "persist.eg.detailed_logs", "1");
        LaneLogger.logRawTurn("Main Street", 1, 2, null, 3, 90);
        LaneLogger.logClusterDestName(new Named("Home"));
        LaneLogger.logClusterTurnListNew("Elm".getBytes("UTF-8"));
        Thread.sleep(2500);
        text = read(log);
        assertTrue("detailed_logs=1: names as they are", text.contains("\traw-turn\tMain Street\t")
                && text.contains("\tcluster-DestName\tHome\n"));
        assertTrue("detailed_logs=1: the turn list in hex", text.contains("\tcluster-TurnListNew\t456c6d\n"));
        // A name with a line break or a tab stays on its line and in its field
        LaneLogger.logClusterCrossroadName(new Named("Route 9 EAST\nRiverside\tWest \\ North\r"));
        Thread.sleep(2500);
        text = read(log);
        assertTrue("detailed_logs=1: a break, a tab, a backslash and a CR escaped",
                text.contains("\tcluster-CrossroadName\tRoute 9 EAST\\nRiverside\\tWest \\\\ North\\r\n"));

        // The density: 240 (the car's own, what "default" stores) is no override, so nothing is logged.
        props("persist.eg.tbt_log", "1", "persist.eg.aa_dpi", "240");
        assertEquals("aa_dpi=240: the density as it is", 160, LaneLogger.overrideDensity(1280, 480, 160));
        props("persist.eg.tbt_log", "1", "persist.eg.aa_dpi", "200");
        assertEquals("aa_dpi=200: scaled", 133, LaneLogger.overrideDensity(1280, 480, 160));
        Thread.sleep(2500);
        text = read(log);
        assertTrue("aa_dpi=240: no override logged, 200: logged", text.contains("\taa-density\t1280x480\told=160\tnew=133\tD=200\n")
                && !text.contains("D=240"));

        // Clear Logs removes the file while it is open: the next lines go to a new one.
        props("persist.eg.tbt_log", "1");
        log.delete();
        Thread.sleep(2500);
        LaneLogger.logRawDist(80, 6, 80000, 1);
        Thread.sleep(2500);
        text = read(log);
        assertTrue("removed while open: a new log, with its header", text.contains("\theader\t")
                && text.contains("\traw-dist\t80\t") && !text.contains("\traw-dist\t120\t"));

        // Car speed logging: logs initial value, changes, and 1 s heartbeat with callback count
        props("persist.eg.tbt_log", "1");
        LaneLogger.resetLaneDedupe();
        LaneLogger.setMockNowForTest(1000L);
        LaneLogger.logCarSpeed(0, true);
        LaneLogger.setMockNowForTest(1100L);
        LaneLogger.logCarSpeed(0, true);
        LaneLogger.setMockNowForTest(1200L);
        LaneLogger.logCarSpeed(36, true);
        LaneLogger.setMockNowForTest(1700L);
        LaneLogger.logCarSpeed(36, true);
        LaneLogger.setMockNowForTest(2250L);
        LaneLogger.logCarSpeed(36, true);
        LaneLogger.setMockNowForTest(null);
        Thread.sleep(2500);
        text = read(log);
        assertTrue("car-speed logs initial 0 and km/h change 36", text.contains("\tcar-speed\t0\tvalid=1\tmps_if_kmh=0.00\tcalls=1\n")
                && text.contains("\tcar-speed\t36\tvalid=1\tmps_if_kmh=10.00\tcalls=2\n")
                && text.contains("\tcar-speed\t36\tvalid=1\tmps_if_kmh=10.00\tcalls=2\n"));

        props();
        LaneLogger.logRawDist(40, 3, 40000, 1);
        Thread.sleep(1500);
        assertTrue("log off: nothing written", !read(log).contains("\traw-dist\t40\t"));
        System.out.println("PASS: logs in the app's own folder; names and the turn list only with detailed_logs.");
    }
}
