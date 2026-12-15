import android.os.SystemProperties;
import com.google.android.projection.sink.navigation.LaneLogger;
import com.google.android.projection.sink.navigation.NameLines;
import com.google.android.projection.sink.navigation.NameProbe;
import com.google.android.projection.sink.navigation.TurnFormat;
import java.io.File;
import java.io.FileOutputStream;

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
        TurnFormat.setSpeedUnitDirForTest(new java.io.File("/proc/evergreen-speed-unit-cannot-write"));
        System.out.println("Running LaneLoggerTest...");
        sTmp = File.createTempFile("hudtest", "");
        sTmp.delete();
        sTmp.mkdirs();
        try {
            testSwitches();
            testCoarseApproaches();
            testAppKindAndPlaceholder();
            testStepsCountdown();
            testNightHoldFirstRead();
            testNightHold();
            testNightTickWithoutSession();
            testStepTextRoadFirst();
            testDensity();
        } finally {
            props();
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

        // The smooth countdown follows ar_hud (ar_smooth not read)
        props("persist.eg.ar_hud", "1", "persist.eg.ar_smooth", "0");
        assertTrue("ar_hud=1: smooth", TurnFormat.isArSmoothEnabled());
        props("persist.eg.ar_hud", "0", "persist.eg.ar_smooth", "1");
        assertTrue("ar_hud=0: not smooth", !TurnFormat.isArSmoothEnabled());
        System.out.println("PASS: switches from persist.eg.*, on only at 1.");
    }

    /**
     * Approaches to a turn from an app that sends its displayed distance as its metres (tenths of a
     * mile, then feet by 50 below 0.1 mi), each second, rounding down, to the nearest or up. The
     * rounding is learned from the first turns.
     */
    private static void testCoarseApproaches() throws Exception {
        File unitDir = new File(sTmp, "speed-unit");
        unitDir.mkdirs();
        write(new File(unitDir, "car-speed-unit-ok"), "kmh\n");
        final float tenth = 160.9344f;
        String[] modes = {"down", "nearest", "up"};
        float[] wantRounding = {1.0f, 0.5f, 0.0f};
        for (int mi = 0; mi < modes.length; mi++) {
            String mode = modes[mi];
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
            LaneLogger.setMockNowForTest(t);
            final float v = 15.0f; // 54 km/h
            TurnFormat.onVehicleSpeed(54, true);
            float trav = 0.0f;
            for (int turn = 0; turn < 4; turn++) {
                TurnFormat.onNextTurn(turn % 2 == 0 ? 4 : 5, 2, -1);
                float turnAt = trav + 1300.0f;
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
            System.out.println("  " + mode + ": rounding learned " + learned);
            assertTrue(mode + ": the rounding learned (" + learned + ", want " + wantRounding[mi] + ")",
                    !Float.isNaN(learned) && Math.abs(learned - wantRounding[mi]) <= 0.15f);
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
        System.out.println("PASS: an app's displayed distance, its step edges and its rounding.");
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
     * With the car's theme following hours or the sun, the night GPM reports to the phone
     * is the car's system night mode, at once and whatever the light sensor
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
     * The phone's night follows the cluster's theme: not the dark of a tunnel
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
        props();
        LaneLogger.resetNightForTest();
        LaneLogger.setMockNowForTest(null);
        System.out.println("PASS: day/night kept to the cluster's.");
        LaneLogger.setInSessionForTest(null);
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
}
