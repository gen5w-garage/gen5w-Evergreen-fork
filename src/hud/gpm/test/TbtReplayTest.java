import android.os.Handler;
import android.os.Message;
import android.os.SystemProperties;
import com.google.android.projection.sink.navigation.LaneLogger;
import com.google.android.projection.sink.navigation.TurnFormat;
import com.hkmc.cluster.NavigationCluster;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.PriorityQueue;

/**
 * Virtual-time replay verification of TurnFormat and LaneLogger across smooth countdown,
 * car-speed validation, coarse-step approaches, car-all lane-box synchronization, stop-line
 * release, orphan-tick races, and inside-window maneuver latching.
 */
public class TbtReplayTest {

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

    private static void assertEquals(String msg, float expected, float actual) {
        if (Math.abs(expected - actual) > 0.001f) {
            System.err.println("FAIL: " + msg + " expected " + expected + " got " + actual);
            System.exit(1);
        }
    }

    static final class VirtualEnv {
        long now;
        long seq;
        final PriorityQueue<long[]> q = new PriorityQueue<long[]>(16, new Comparator<long[]>() {
            @Override
            public int compare(long[] a, long[] b) {
                if (a[0] != b[0]) return a[0] < b[0] ? -1 : 1;
                return a[1] < b[1] ? -1 : (a[1] > b[1] ? 1 : 0);
            }
        });
        final Map<Long, Runnable> tasks = new HashMap<Long, Runnable>();

        int event = -1;
        int side = -1;
        int angle = -1;
        int lastDisplay = 0;
        int lastUnit = 6;
        /** A task of the handler is running (the cluster handler's thread is busy). */
        boolean running = false;

        int ticksPosted = 0;
        int stepUps = 0;
        int mismatches = 0;
        float prevShownMeters = -1.0f;

        final Handler handler = new Handler() {
            @Override
            public boolean post(Runnable r) {
                return postDelayed(r, 0L);
            }

            @Override
            public boolean postDelayed(Runnable r, long delayMillis) {
                if (r == null) return false;
                if (delayMillis == 250L) ticksPosted++;
                long id = seq++;
                q.add(new long[]{now + Math.max(0L, delayMillis), id});
                tasks.put(id, r);
                return true;
            }

            @Override
            public void removeCallbacks(Runnable r) {
                List<Long> drop = new ArrayList<Long>();
                for (Map.Entry<Long, Runnable> e : tasks.entrySet()) {
                    if (e.getValue() == r) drop.add(e.getKey());
                }
                for (Long id : drop) tasks.remove(id);
            }

            @Override
            public boolean sendMessage(Message m) {
                if (m != null && m.what == 3) {
                    return post(new Runnable() {
                        @Override public void run() { dispatchUpdateTbt(); }
                    });
                }
                return true;
            }
        };

        final RecCluster cluster = new RecCluster();

        final class RecCluster extends NavigationCluster {
            int tbtType = -1;
            float tbtDist = -1.0f;
            int tbtScale = -1;
            int tbtBar = -1;
            int hudUnit = -1;
            int hudTenths = -1;
            int hudInt = -1;
            int remDist = -1;
            int remUnit = -1;
            int remTenths = -1;
            /** Every lane-box distance sent, in order. */
            final List<Integer> remSent = new ArrayList<Integer>();
            /** Every turn frame's display type, in order. */
            final List<Integer> types = new ArrayList<Integer>();
            int trapBar = -1;
            /** The lane count of the last lane frame (-1 before any), and how many frames went. */
            int laneCount = -1;
            int laneFrames = 0;
            /**
             * Runs once inside the next lane frame with lanes, before it lands: what happened on other
             * threads while that binder call went.
             */
            Runnable duringLaneSend = null;

            @Override
            public void updateLaneInfo(byte[] laneInfo) {
                if (duringLaneSend != null && laneInfo != null && laneInfo.length >= 2 && (laneInfo[1] & 0xff) > 0) {
                    Runnable r = duringLaneSend;
                    duringLaneSend = null;
                    r.run();
                }
                laneFrames++;
                laneCount = (laneInfo != null && laneInfo.length >= 2) ? (laneInfo[1] & 0xff) : -1;
            }

            @Override
            public void updateTBTInfo(int displayType, int sideStreet, float direction, float distance,
                    int distanceErr, int combiSideStreet, int scale, int barGraphLevel, int barGraphLevelErr) {
                tbtType = displayType;
                types.add(displayType);
                tbtDist = distance;
                tbtScale = scale;
                tbtBar = barGraphLevel;
                if (displayType > 0 && displayType < 64) {
                    float m = toMeters(distance, scale);
                    if (prevShownMeters >= 0.0f && m > prevShownMeters + 0.5f) {
                        stepUps++;
                    }
                    prevShownMeters = m;
                } else {
                    prevShownMeters = -1.0f;
                }
            }

            @Override
            public void updateTBTSubInfo2C(int d1, int t1, int u1, int d2, int t2, int u2, int d3, int t3, int u3) {
                hudUnit = d1;
                hudTenths = t1;
                hudInt = u1;
            }

            @Override
            public void updateRemainDis(int remainedDistance, int scaleUnit, int underDecimal, int tg) {
                remDist = remainedDistance;
                remUnit = scaleUnit;
                remTenths = underDecimal;
                remSent.add(remainedDistance);
            }

            @Override
            public void updateTBTTrapInfoNew(NaviTbtTrapInfo info) {
                trapBar = info.barGraphLevel;
            }
        }

        void init(long t0, boolean smooth) {
            setTime(t0);
            q.clear();
            tasks.clear();
            ticksPosted = 0;
            stepUps = 0;
            mismatches = 0;
            prevShownMeters = -1.0f;
            event = -1;
            side = -1;
            angle = -1;
            lastDisplay = 0;
            lastUnit = 0;
            running = false;
            cluster.remSent.clear();
            cluster.types.clear();
            cluster.laneCount = -1;
            cluster.laneFrames = 0;
            cluster.duringLaneSend = null;

            SystemProperties.clearForTest();
            SystemProperties.setForTest("persist.eg.ar_hud", "1");
            SystemProperties.setForTest("persist.eg.car_lanes", "1");
            LaneLogger.resetSwitchCachesForTest();
            TurnFormat.resetFlagCachesForTest();
            TurnFormat.setArHudFlagForTest(true);
            TurnFormat.setArSmoothFlagForTest(smooth);
            TurnFormat.onStatus(0);
            TurnFormat.resetTrapForTest();
            TurnFormat.resetTurnShownForTest();
            LaneLogger.resetLaneDedupe();
            TurnFormat.setSmoothHandlerForTest(handler, cluster);
            TurnFormat.onCarTrap(defaultTrap());
        }

        void setTime(long t) {
            now = t;
            TurnFormat.setMockNowForTest(t);
            LaneLogger.setMockNowForTest(t);
        }

        void advanceTo(long until) {
            while (!q.isEmpty() && q.peek()[0] <= until) {
                long[] item = q.poll();
                Runnable r = tasks.remove(item[1]);
                if (r == null) continue;
                setTime(item[0]);
                running = true;
                try {
                    r.run();
                } finally {
                    running = false;
                }
                checkInStep();
            }
            setTime(until);
        }

        /**
         * Another thread's car-lanes-rx (the car's frame) while GPM's callback thread or the cluster
         * handler is in a lane send: the receiver updates the car's state and posts its refresh; when
         * the handler is free (the send is on the callback thread) it runs that refresh meanwhile.
         */
        void carFrameDuringSend(byte[] frame) {
            LaneLogger.onCarFrameForTest(frame);
            LaneLogger.refreshCarAllLanesForTest();
            if (!running) advanceTo(now);
        }

        void warmValidateSpeed(long startT, int carKmh, float paceMps, int intervals) {
            long t = startT;
            int m = 1500;
            turn(4, 2, -1);
            for (int i = 0; i <= intervals; i++) {
                setTime(t);
                carSpeed(carKmh, true);
                dist(m, m * 1000, 0);
                advanceTo(t);
                t += 1000L;
                m -= Math.round(paceMps);
            }
            assertTrue("warmValidateSpeed validated unit", TurnFormat.isCarSpeedUnitOkForTest());
            prevShownMeters = -1.0f;
            stepUps = 0;
            ticksPosted = 0;
            mismatches = 0;
        }

        void status(int st) {
            TurnFormat.onStatus(st);
            TurnFormat.handleStatusReroute(handler, cluster, null, st);
            if (st != 1 && st != 3) {
                prevShownMeters = -1.0f;
            }
        }

        void turn(int ev, int sd, int ang) {
            if (ev >= 0 && ev < 32 && (ev != event || sd != side || ang != angle)) {
                prevShownMeters = -1.0f;
            }
            if (ev >= 0 && ev < 32) {
                event = ev;
                side = sd;
                angle = ang;
            }
            TurnFormat.onNextTurn(ev, sd, ang);
            if (ev >= 0 && ev < 32) {
                handler.post(new Runnable() {
                    @Override public void run() { dispatchUpdateTbt(); }
                });
            }
        }

        void rawManeuver(int type, int exit, int ang) {
            TurnFormat.onRawManeuver(type, exit, ang);
        }

        void dist(int meters, int disp, int unit) {
            lastDisplay = disp;
            lastUnit = unit;
            LaneLogger.logDist(meters, disp, unit);
            TurnFormat.onNextTurnDistance(meters, disp, unit);
            handler.post(new Runnable() {
                @Override public void run() { dispatchUpdateTbt(); }
            });
        }

        /** The phone's lanes, as GPM's sendLanes hands them over (on the callback thread). */
        void lanes(String laneHex) {
            int sc = scaleOf(lastUnit);
            float fb = sc == 3 ? (lastUnit == 6 ? lastDisplay / 1000.0f : lastDisplay) : lastDisplay / 1000.0f;
            LaneLogger.sendLanes(handler, cluster, laneHex, gpmLaneFrame(laneHex), fb, sc);
        }

        void carSpeed(int kmh, boolean valid) {
            TurnFormat.onVehicleSpeed(kmh, valid);
        }

        void carFrame(byte[] frame) {
            LaneLogger.onCarFrameForTest(frame);
            LaneLogger.refreshCarAllLanesForTest();
        }

        void carDistFeet(int feet) {
            LaneLogger.onCarDistForTest(new int[]{feet, 3, 0});
            LaneLogger.refreshCarAllLanesForTest();
        }

        void dispatchUpdateTbt() {
            if (TurnFormat.isRecalculatingShown()) return;
            int gpmType = side == 2 ? 67 : side == 1 ? 70 : 65;
            float gpmDir = side == 2 ? 90.0f : side == 1 ? 270.0f : 0.0f;
            int scale = scaleOf(lastUnit);
            float fb = scale == 3 ? (lastUnit == 6 ? lastDisplay / 1000.0f : lastDisplay) : lastDisplay / 1000.0f;
            TurnFormat.formatTBT(gpmType, 65535, gpmDir, fb, 0, 0, scale, 0, 0);
            TurnFormat.sendTBT(cluster, TurnFormat.getTbtDisplayType(), TurnFormat.getTbtSideStreet(),
                    TurnFormat.getTbtDirection(), TurnFormat.getTbtDistance(), 0, 0,
                    TurnFormat.getTbtScale(), TurnFormat.getTbtBar(), TurnFormat.getTbtBarErr());
            if (!TurnFormat.isHeld()) {
                float[] hd = TurnFormat.shownDisplay(fb, scale);
                LaneLogger.sendHudDistIfChanged(cluster, hd[0], (int) hd[1]);
                LaneLogger.onDistanceChanged(cluster, fb, scale);
            }
        }

        void checkInStep() {
            if (cluster.tbtType <= 0 || cluster.tbtType >= 64 || cluster.hudInt < 0) return;
            if (!TurnFormat.hasTurnCountdown() || TurnFormat.isHoldPending()) return;
            float hud = cluster.hudInt + cluster.hudTenths / 10.0f;
            if (Math.abs(hud - cluster.tbtDist) > 0.051f || cluster.hudUnit != cluster.tbtScale) {
                mismatches++;
            }
            if (cluster.laneCount > 0) {
                if (cluster.remDist < 0 || cluster.remDist == 65535) {
                    mismatches++;
                    return;
                }
                float rem = cluster.remDist + cluster.remTenths / 10.0f;
                if (LaneLogger.boxKindForTest() == LaneLogger.BOX_JUNCTION) {
                    float carM = LaneLogger.getLatestCarDistMeters();
                    if (carM >= 0.0f) {
                        float[] exp = TurnFormat.stockDistance(Math.round(carM), TurnFormat.imperial(scaleOf(lastUnit)));
                        if (Math.abs(rem - exp[0]) > 0.051f || cluster.remUnit != (int) exp[1]) {
                            mismatches++;
                        }
                    }
                } else if (Math.abs(rem - cluster.tbtDist) > 0.051f || cluster.remUnit != cluster.tbtScale) {
                    mismatches++;
                }
            }
        }
    }

    private static int[] defaultTrap() {
        return new int[]{0, 0, 3, 0, 0, 0, 0, 0, 25, 0, 1, 2, 9, 0, 0, 0, 0, 0, 0, 0, 2, 0};
    }

    private static byte[] sampleCarFrame() {
        byte[] f = new byte[43];
        f[0] = (byte) 0xf1;
        f[1] = 3;
        f[3] = 0x01; f[4] = 0x01; f[5] = 0x05;
        f[19] = 0x07; f[22] = 0x01; f[25] = 0x10; f[26] = 0x12;
        return f;
    }

    private static byte[] clearCarFrame() {
        return new byte[]{(byte) 0xf1, 0};
    }

    /** GPM's own frame for a lane string, as its sendLanes makes it: count, then status and three pieces each. */
    private static byte[] gpmLaneFrame(String laneHex) {
        byte[] f = new byte[81];
        f[0] = (byte) 0xf1;
        int n = LaneLogger.laneByte(laneHex, 0);
        if (n <= 0 || n > 8) return f;
        f[1] = (byte) n;
        for (int k = 0; k < n; k++) {
            f[3 + k] = (byte) LaneLogger.laneByte(laneHex, 2 + 8 * k);
            for (int j = 0; j < 3; j++) f[19 + 3 * k + j] = (byte) LaneLogger.laneByte(laneHex, 4 + 8 * k + 2 * j);
        }
        return f;
    }

    private static int scaleOf(int unit) {
        return (unit == 6 || unit == 3) ? 3 : (unit == 4 || unit == 2 ? 2 : (unit == 1 ? 1 : 0));
    }

    private static float toMeters(float d, int sc) {
        if (sc == 3) return d * 0.3048f;
        if (sc == 2) return d * 1609.34f;
        if (sc == 1) return d * 1000.0f;
        return d;
    }

    public static void main(String[] args) {
        // A North American unit, as the drives were recorded: GPM's start() gives TurnFormat
        // GPM's exit rule (the car navigation's exit cards)
        TurnFormat.setExitCards(164);
        // The lane box is behind its switch (aa_lanes); these tests are about it
        LaneLogger.setLaneBoxForTest(Boolean.TRUE);
        TurnFormat.setSpeedUnitDirForTest(new java.io.File("/proc/evergreen-speed-unit-cannot-write"));
        System.out.println("Running TbtReplayTest...");
        testCoarseApproachWithCarAllLanes();
        testOwnTurnPointApp();
        testOwnTurnPointClears();
        testBrakeToZeroAtStopLineAndRedLightSilence();
        testDelayedZeroSpeedStopLineRelease();
        testOneHzValidatedApproach();
        testUnvalidatedAndWrongUnitModes();
        testNoCountdownBlanksCarAllBox();
        testRerouteThenSameFrameLeavesRecalculating();
        testManeuverChangeKeepsGoogleLaneBox();
        testCarLanesDuringAppLaneSend();
        testGuidanceEndDuringLaneSend();
        testRepeatedStepIsNoRise();
        testStepsGiveNoPace();
        testPlaceholderLeavesCountdown();
        testEdgeGuardsAndLatch();
        testReplayAbrpRoundaboutsAndFork();
        testReplayAbrpRoundaboutCarryover();
        testReplayMapsRoundabouts();
        testReplayFreewayCards();
        testCountdownStartsOverKeepsView();
        System.out.println("PASS: TbtReplayTest.");
    }

    /**
     * Replays a coarse-step ~30 m approach with no-google-lanes (car-all),
     * verifying smooth interpolation, 0 step-ups, and 100% agreement between turn countdown,
     * HUD, and lane box across every callback and 250 ms tick.
     */
    /**
     * An app in steps whose feet show it counts to its own turn point (100 ft steps above 500 ft,
     * 10 ft steps under 100 ft): from the next turn on there is no stop-line offset, so its 100 ft
     * shows as 100 ft. One in 25 ft steps to 500 ft keeps the offset (its 100 ft shows as 10 ft).
     * The turn under way when it shows keeps what it started with. Past its turn point the app
     * counts back to it: the shown value stays at the turn, until the car is farther than a missed
     * turn's OWN_TURN_PAST_MAX_METERS from it.
     */
    private static void testOwnTurnPointApp() {
        for (int k = 0; k < 2; k++) {
            boolean own = k == 0;
            String who = own ? "own turn point: " : "25 ft steps: ";
            VirtualEnv env = new VirtualEnv();
            env.init(10000L, true);
            env.status(1);
            env.warmValidateSpeed(10000L, 20, 5.6f, 10);
            long t = 50000L;
            env.advanceTo(t);
            env.carSpeed(20, true);
            env.turn(4, 2, -1);
            int[][] first = {{805, 500, 4}, {644, 400, 4}, {483, 300, 4}, {322, 200, 4},
                    own ? new int[]{305, 1000000, 6} : new int[]{114, 375000, 6}, own ? new int[]{30, 100000, 6} : new int[]{30, 100000, 6}};
            t = feed(env, t, 5000L, first);
            assertTrue(who + "known only after the first turn's display started", own == TurnFormat.ownTurnForTest());
            assertEquals(who + "the first turn keeps the stop-line offset: 100 ft shows 10 ft", 10.0f, env.cluster.tbtDist);

            t += 5000L;
            env.advanceTo(t);
            env.turn(4, 1, -1);
            int[][] second = {{483, 300, 4}, {322, 200, 4},
                    own ? new int[]{305, 1000000, 6} : new int[]{114, 375000, 6}, {30, 100000, 6}};
            t = feed(env, t, 5000L, second);
            assertEquals(who + "the next turn at the app's 100 ft", own ? 100.0f : 10.0f, env.cluster.tbtDist);
            if (!own) continue;

            // At the turn, then past it: the app counts back up to its turn point behind; the shown
            // value stays at the turn
            int[][] past = {{12, 40000, 6}, {3, 10000, 6}, {12, 40000, 6}, {21, 70000, 6}, {30, 100000, 6}, {61, 200000, 6}};
            t = feed(env, t, 1000L, past);
            assertTrue(who + "past the turn the shown value stays at the turn, got " + env.cluster.tbtDist,
                    env.cluster.tbtScale == 3 && env.cluster.tbtDist <= 10.0f);
            // Farther than a turn point's count-back: a missed turn, the shown value goes back up
            int[][] missed = {{91, 300000, 6}, {122, 400000, 6}, {152, 500000, 6}, {183, 600000, 6}};
            t = feed(env, t, 1000L, missed);
            assertTrue(who + "a missed turn: the shown value goes back up, got " + env.cluster.tbtDist,
                    env.cluster.tbtScale == 3 && env.cluster.tbtDist >= 300.0f);
        }
        System.out.println("PASS: an app counting to its own turn point gets no stop-line offset from its next turn on.");
    }

    /**
     * The own-turn-point reading of the app clears with a reading in 25 ft steps (another app in
     * steps) or an exact app's readings: the stop-line offset is back from the next turn whose
     * display starts after that.
     */
    private static void testOwnTurnPointClears() {
        for (int k = 0; k < 2; k++) {
            boolean quarter = k == 0;
            String who = quarter ? "25 ft steps after: " : "exact after: ";
            VirtualEnv env = new VirtualEnv();
            env.init(10000L, true);
            env.status(1);
            env.warmValidateSpeed(10000L, 20, 5.6f, 10);
            long t = 50000L;
            env.advanceTo(t);
            env.carSpeed(20, true);
            env.turn(4, 2, -1);
            t = feed(env, t, 5000L, new int[][]{{483, 300, 4}, {322, 200, 4}, {305, 1000000, 6}, {30, 100000, 6}});
            assertTrue(who + "an own-turn-point app", TurnFormat.ownTurnForTest());

            t += 5000L;
            env.advanceTo(t);
            env.turn(4, 1, -1);
            if (quarter) {
                t = feed(env, t, 5000L, new int[][]{{483, 300, 4}, {322, 200, 4}, {137, 450000, 6}, {114, 375000, 6}, {30, 100000, 6}});
            } else {
                // Not on the display value: an exact app
                t = feed(env, t, 5000L, new int[][]{{470, 300, 4}, {301, 200, 4}, {140, 450000, 6}, {110, 350000, 6}, {33, 100000, 6}});
            }
            assertTrue(who + "cleared", !TurnFormat.ownTurnForTest());

            // The next turn has the stop-line offset again
            t += 5000L;
            env.advanceTo(t);
            env.turn(4, 2, -1);
            if (quarter) {
                t = feed(env, t, 5000L, new int[][]{{483, 300, 4}, {322, 200, 4}, {137, 450000, 6}, {30, 100000, 6}});
            } else {
                t = feed(env, t, 5000L, new int[][]{{470, 300, 4}, {301, 200, 4}, {140, 450000, 6}, {33, 100000, 6}});
            }
            assertTrue(who + "the next turn has the stop-line offset: the app's 100 ft shows 10 or 20 ft, got " + env.cluster.tbtDist,
                    env.cluster.tbtScale == 3 && env.cluster.tbtDist <= 20.0f);
        }
        System.out.println("PASS: an own-turn-point reading clears with readings in 25 ft steps or an exact app's.");
    }

    /** Each {metres, display, unit} reading every step ms from t, at 20 km/h; returns the last time. */
    private static long feed(VirtualEnv env, long t, long step, int[][] readings) {
        for (int[] d : readings) {
            t += step;
            env.advanceTo(t);
            env.carSpeed(20, true);
            env.dist(d[0], d[1], d[2]);
            env.advanceTo(t);
        }
        return t;
    }

    private static void testCoarseApproachWithCarAllLanes() {
        VirtualEnv env = new VirtualEnv();
        env.init(10000L, true);
        env.status(1);
        env.warmValidateSpeed(10000L, 36, 10.0f, 10);

        long base = 50000L;
        env.advanceTo(base);
        env.turn(4, 2, -1);
        env.dist(244, 800000, 6);
        env.advanceTo(base);
        env.carFrame(sampleCarFrame());
        env.carDistFeet(700);
        env.advanceTo(base);
        env.lanes("");

        // Relative-ms numeric schedule {dtMs, kind, a, b}
        // kind: 1=speed(kmh), 2=dist(m,dispE3), 3=carDist(ft), 4=lanes(""), 5=clearCarFrame
        int[][] events = {
            {350, 1, 12, 0},
            {368, 2, 213, 700000},
            {512, 3, 700, 0},
            {549, 1, 14, 0},
            {749, 1, 15, 0},
            {1031, 1, 16, 0},
            {1431, 1, 18, 0},
            {1631, 1, 19, 0},
            {2035, 1, 21, 0},
            {2233, 1, 22, 0},
            {2514, 1, 23, 0},
            {2914, 1, 25, 0},
            {3117, 1, 26, 0},
            {3205, 3, 650, 0},
            {3595, 1, 28, 0},
            {4196, 1, 29, 0},
            {4595, 1, 31, 0},
            {5162, 3, 600, 0},
            {5276, 1, 32, 0},
            {5311, 4, 0, 0},
            {5316, 2, 183, 600000},
            {5877, 1, 33, 0},
            {6960, 1, 35, 0},
            {7188, 3, 550, 0},
            {8396, 2, 152, 500000},
            {8439, 1, 36, 0},
            {8543, 3, 500, 0},
            {9937, 3, 450, 0},
            {11006, 1, 38, 0},
            {11217, 3, 400, 0},
            {11300, 2, 122, 400000},
            {13249, 3, 350, 0},
            {14054, 1, 36, 0},
            {14568, 2, 91, 300000},
            {14729, 3, 300, 0},
            {14853, 1, 35, 0},
            {15251, 3, 250, 0},
            {15333, 1, 33, 0},
            {15934, 1, 32, 0},
            {16415, 1, 31, 0},
            {17217, 1, 29, 0},
            {17271, 3, 200, 0},
            {17448, 2, 61, 200000},
            {18498, 1, 28, 0},
            {19144, 3, 150, 0},
            {20233, 2, 30, 100000},
            {21033, 3, 100, 0},
            {21745, 1, 26, 0},
            {22175, 2, 27, 90000},
            {22546, 1, 25, 0},
            {23028, 1, 23, 0},
            {23051, 3, 50, 0},
            {23233, 2, 18, 60000},
            {23428, 1, 22, 0},
            {23629, 1, 21, 0},
            {23828, 1, 19, 0},
            {24307, 1, 18, 0},
            {24474, 2, 15, 50000},
            {24507, 1, 16, 0},
            {24711, 1, 15, 0},
            {25074, 3, 40, 0},
            {25376, 2, 9, 30000},
            {25589, 1, 14, 0},
            {26190, 1, 15, 0},
            {26424, 3, 20, 0},
            {26590, 1, 16, 0},
            {27127, 5, 0, 0}
        };

        boolean sawMidApproachMatch = false;
        boolean sawRollingHoldMatch = false;
        boolean sawSlowDropZeroMatch = false;

        for (int[] ev : events) {
            long t = base + ev[0];
            env.advanceTo(t);
            switch (ev[1]) {
                case 1: env.carSpeed(ev[2], true); break;
                case 2: env.dist(ev[2], ev[3], 6); break;
                case 3: env.carDistFeet(ev[2]); break;
                case 4: env.lanes(""); break;
                case 5:
                    env.carFrame(clearCarFrame());
                    env.lanes("");
                    break;
            }
            env.advanceTo(t);
            if (ev[0] == 15333) {
                env.advanceTo(base + 15600L);
                // The car's junction is the turn: the lane box shows the turn's distance (the card's), smoothed below 200 ft
                assertEquals("coarse mid-approach: the turn's junction, its lanes with the turn's distance",
                        LaneLogger.BOX_TURN, LaneLogger.boxKindForTest());
                assertEquals("coarse mid-approach: lane box shows the card's distance", (int) env.cluster.tbtDist, env.cluster.remDist);
                assertTrue("coarse mid-approach: countdown smoothed below 200 ft", env.cluster.tbtDist <= 150.0f);
                sawMidApproachMatch = true;
            } else if (ev[0] == 21745) {
                // Car dist is 100 ft, speed 26 km/h -> countdown holds 10 ft, and so does the lane box
                assertEquals("coarse stop-line hold: countdown holds 10 ft", 10.0f, env.cluster.tbtDist);
                assertEquals("coarse stop-line hold: lane box holds the card's 10 ft", 10, env.cluster.remDist);
                sawRollingHoldMatch = true;
            } else if (ev[0] == 26590) {
                // After dipping to 14 km/h and re-accelerating to 16 km/h, 0 ft remains latched on cluster, HUD
                // and lane box
                assertEquals("coarse slow release: countdown latched 0 ft", 0.0f, env.cluster.tbtDist);
                assertEquals("coarse slow release: HUD latched 0 ft", 0, env.cluster.hudInt);
                assertEquals("coarse slow release: lane box latched 0 ft", 0, env.cluster.remDist);
                sawSlowDropZeroMatch = true;
            }
        }

        assertEquals("coarse 0 step-ups", 0, env.stepUps);
        assertEquals("coarse 0 cluster/HUD/lane-box mismatches", 0, env.mismatches);
        assertTrue("coarse ran smooth ticks", env.ticksPosted > 10);
        assertEquals("coarse cleared car-all lane box on 0-lane frame", 65535, env.cluster.remDist);
        assertTrue("coarse checkpoints observed", sawMidApproachMatch && sawRollingHoldMatch && sawSlowDropZeroMatch);

        // Next turn arrives cleanly
        env.advanceTo(base + 27215L);
        env.turn(19, 2, 0);
        env.dist(183, 600000, 6);
        env.advanceTo(base + 27220L);
        assertEquals("coarse next maneuver clears zero latch (600 ft)", 600.0f, env.cluster.tbtDist);
        System.out.println("PASS: Coarse approach replay with synchronized car-all lane box.");
    }

    /**
     * Stopping at a red light past the stop line (without new Google distance callbacks)
     * releases 10 ft -> 0 ft across cluster/HUD/lane box on the next tick, and keeps
     * 0 ticks across 10 s of silence at 0 km/h with minor GPS jitter.
     */
    private static void testBrakeToZeroAtStopLineAndRedLightSilence() {
        VirtualEnv env = new VirtualEnv();
        env.init(10000L, true);
        env.status(1);
        env.warmValidateSpeed(10000L, 36, 10.0f, 10);

        long base = 50000L;
        String google2 = "020207000001010000"; // phone-supplied lanes (mode=google)
        env.advanceTo(base);
        env.turn(4, 1, -1);
        env.carSpeed(20, true);
        env.dist(25, 82000, 6);
        env.advanceTo(base);
        env.lanes(google2);
        env.advanceTo(base);

        assertEquals("rolling >= 15 km/h holds 10 ft on cluster", 10.0f, env.cluster.tbtDist);
        assertEquals("rolling >= 15 km/h holds 10 ft on HUD", 10, env.cluster.hudInt);
        assertEquals("rolling >= 15 km/h holds 10 ft on lane box", 10, env.cluster.remDist);
        assertTrue("tick scheduled while moving at 10 ft", TurnFormat.isSmoothTicking());

        // Driver brakes to full stop; no further distance callbacks arrive
        env.advanceTo(base + 180L);
        env.carSpeed(0, true);
        env.advanceTo(base + 260L);
        assertEquals("stop tick releases 10 ft -> 0 ft on cluster", 0.0f, env.cluster.tbtDist);
        assertEquals("stop tick releases 10 ft -> 0 ft on HUD", 0, env.cluster.hudInt);
        assertEquals("stop tick releases 10 ft -> 0 ft on lane box", 0, env.cluster.remDist);
        assertTrue("stop tick stops rescheduling", !TurnFormat.isSmoothTicking());

        // 10 s silence at 0 km/h with minor GPS wander: zero spurious ticks
        env.ticksPosted = 0;
        env.advanceTo(base + 5000L);
        env.dist(24, 79000, 6);
        env.advanceTo(base + 10000L);
        assertEquals("0 km/h silence schedules 0 smooth ticks", 0, env.ticksPosted);
        assertEquals("stays 0 ft across red-light silence", 0.0f, env.cluster.tbtDist);

        // Re-accelerating on the same maneuver stays latched at 0 ft on cluster, HUD, and lane box
        env.carSpeed(20, true);
        env.dist(24, 79000, 6);
        env.advanceTo(base + 10100L);
        assertEquals("zero latch keeps 0 ft on cluster after re-acceleration", 0.0f, env.cluster.tbtDist);
        assertEquals("zero latch keeps 0 ft on HUD after re-acceleration", 0, env.cluster.hudInt);
        assertEquals("zero latch keeps 0 ft on lane box after re-acceleration", 0, env.cluster.remDist);
        assertEquals("0 mismatches during brake/stop", 0, env.mismatches);
        System.out.println("PASS: Stop-line brake release and red-light silence.");
    }

    /**
     * When a car holds 10 ft past the stop line and stops > 2 s after the last distance report
     * (after any smooth tick chain has expired, or when smoothing is inactive), onVehicleSpeed(0)
     * releases 10 ft -> 0 ft and latches 0 ft across cluster/HUD/lane box.
     */
    private static void testDelayedZeroSpeedStopLineRelease() {
        for (int mode = 0; mode < 2; mode++) {
            boolean smooth = (mode == 0);
            VirtualEnv env = new VirtualEnv();
            env.init(10000L, smooth);
            env.status(1);
            if (smooth) {
                env.warmValidateSpeed(10000L, 36, 10.0f, 10);
            }

            long base = 50000L;
            String google2 = "020207000001010000"; // phone-supplied lanes (mode=google)
            env.advanceTo(base);
            env.turn(4, 1, -1);
            env.carSpeed(20, true);
            env.dist(40, 131000, 6);
            env.advanceTo(base + 1000L);
            env.dist(27, 88587, 6);
            env.advanceTo(base + 1010L);
            env.lanes(google2);
            env.advanceTo(base + 1010L);

            assertEquals("delayed stop mode=" + mode + " holds 10 ft on cluster", 10.0f, env.cluster.tbtDist);
            assertEquals("delayed stop mode=" + mode + " holds 10 ft on HUD", 10, env.cluster.hudInt);
            assertEquals("delayed stop mode=" + mode + " holds 10 ft on lane box", 10, env.cluster.remDist);

            // > 2 s with no further distance reports: smooth tick chain is expired
            env.advanceTo(base + 3600L);
            assertTrue("delayed stop mode=" + mode + " has no active tick", !TurnFormat.isSmoothTicking());
            assertEquals("delayed stop mode=" + mode + " still shows 10 ft before stop", 10.0f, env.cluster.tbtDist);

            // Driver stops without any new distance report
            env.carSpeed(0, true);
            env.advanceTo(base + 3610L);
            assertEquals("delayed stop mode=" + mode + " releases cluster to 0 ft", 0.0f, env.cluster.tbtDist);
            assertEquals("delayed stop mode=" + mode + " releases HUD to 0 ft", 0, env.cluster.hudInt);
            assertEquals("delayed stop mode=" + mode + " releases lane box to 0 ft", 0, env.cluster.remDist);

            // Re-accelerating on the same maneuver must keep 0 ft latched
            env.carSpeed(20, true);
            env.dist(27, 88587, 6);
            env.advanceTo(base + 3700L);
            assertEquals("delayed stop mode=" + mode + " latches 0 ft across re-accel", 0.0f, env.cluster.tbtDist);
        }

        // Negative guard: braking to 0 km/h while still at real 10 ft after 2 s smoothing (42 - 10 = 32 m; 32 - 28 = 4 m -> 10 ft) stays 10 ft
        VirtualEnv env = new VirtualEnv();
        env.init(10000L, true);
        env.status(1);
        env.warmValidateSpeed(10000L, 36, 10.0f, 10);
        long base = 60000L;
        env.advanceTo(base);
        env.carFrame(sampleCarFrame());
        env.carDistFeet(10);
        env.turn(4, 2, -1);
        env.carSpeed(18, true);
        env.dist(42, 137795, 6);
        env.advanceTo(base + 2600L);
        assertEquals("real 10 ft before delayed stop", 10.0f, env.cluster.tbtDist);
        env.carSpeed(0, true);
        env.advanceTo(base + 2610L);
        assertEquals("real 10 ft stays 10 ft after delayed stop", 10.0f, env.cluster.tbtDist);
        System.out.println("PASS: Delayed onVehicleSpeed(0) stop-line release.");
    }

    /** 1 Hz Google-like street approach validates car speed and smooths cleanly with 0 step-ups. */
    private static void testOneHzValidatedApproach() {
        VirtualEnv env = new VirtualEnv();
        env.init(10000L, true);
        env.status(1);
        env.turn(4, 2, -1);

        long t = 20000L;
        int m = 600;
        for (int sec = 0; sec < 30; sec++) {
            env.advanceTo(t);
            env.carSpeed(54, true); // 15.0 m/s
            env.dist(m, m * 1000, 0);
            if (sec == 10) {
                assertTrue("1 Hz validates after 10 moving intervals", TurnFormat.isCarSpeedUnitOkForTest());
            }
            for (int q = 1; q <= 4; q++) {
                env.advanceTo(t + q * 250L - 1L);
            }
            t += 1000L;
            m -= 15;
            if (m < 40) break;
        }
        assertTrue("1 Hz approach ran smooth ticks", env.ticksPosted > 20);
        assertEquals("1 Hz approach 0 step-ups", 0, env.stepUps);
        assertEquals("1 Hz approach 0 mismatches", 0, env.mismatches);
        System.out.println("PASS: 1 Hz validated approach.");
    }

    /** Unvalidated or wrong-unit car speeds schedule 0 smooth ticks and never hold 10 ft when stopped. */
    private static void testUnvalidatedAndWrongUnitModes() {
        double[] scales = {0.0, 0.621371, 1.5, 2.0};
        for (double scale : scales) {
            VirtualEnv env = new VirtualEnv();
            env.init(10000L, true);
            env.status(1);
            env.turn(4, 2, -1);

            long t = 20000L;
            int m = 450;
            for (int sec = 0; sec < 20; sec++) {
                env.advanceTo(t);
                if (scale > 0.0) {
                    env.carSpeed((int) Math.round(72.0 * scale), true); // true speed is 20 m/s (72 km/h)
                }
                env.dist(m, m * 1000, 0);
                env.advanceTo(t + 999L);
                t += 1000L;
                m -= 20;
            }
            assertTrue("scale=" + scale + " never validates", !TurnFormat.isCarSpeedUnitOkForTest());
            assertEquals("scale=" + scale + " schedules 0 ticks", 0, env.ticksPosted);
            assertEquals("scale=" + scale + " has 0 step-ups", 0, env.stepUps);
            assertEquals("scale=" + scale + " has 0 mismatches", 0, env.mismatches);

            // Reaching stop line and stopping Google distance delta immediately drops to 0 ft
            env.advanceTo(t);
            if (scale > 0.0) env.carSpeed((int) Math.round(72.0 * scale), true);
            env.dist(25, 82000, 6);
            env.advanceTo(t + 1000L);
            env.dist(25, 82000, 6); // deltaM == 0 -> stopped
            env.advanceTo(t + 1000L);
            assertEquals("scale=" + scale + " releases to 0 ft when distance stops", 0.0f, env.cluster.tbtDist);
        }
        System.out.println("PASS: Unvalidated and wrong-unit speed modes.");
    }

    /**
     * When car-all lanes show for an earlier straight-through junction with no turn countdown
     * (before first turn, or during recalculating), the lane box blanks (65535, 15, 15) and
     * switches to the turn countdown once active.
     */
    private static void testNoCountdownBlanksCarAllBox() {
        VirtualEnv env = new VirtualEnv();
        env.init(10000L, false);
        env.status(0);
        env.advanceTo(11000L);
        env.carFrame(sampleCarFrame());
        env.carDistFeet(850);
        byte[] built = LaneLogger.buildLaneFrame("", new byte[]{(byte) 0xf1});
        assertTrue("car-all lanes built when idle", LaneLogger.hasLanes(built));
        LaneLogger.onLanesDispatched(env.cluster, true, 0.0f, 2);
        env.advanceTo(11000L);
        assertEquals("idle car-all blanks lane box dist", 65535, env.cluster.remDist);
        assertEquals("idle car-all blanks lane box unit", 15, env.cluster.remUnit);

        env.status(1);
        env.turn(19, 2, 0);
        env.dist(2575, 1600, 4);
        env.advanceTo(12000L);
        assertEquals("active turn populates car-all box with car junction 850 ft", 850, env.cluster.remDist);
        assertEquals("active turn car-all unit feet", 3, env.cluster.remUnit);
        assertEquals("active turn car-all tenths 0", 0, env.cluster.remTenths);

        env.status(3);
        env.advanceTo(13100L); // 1s reroute timer fires -> Recalculating...
        assertTrue("recalculating active", TurnFormat.isRecalculatingShown());
        assertEquals("recalculating blanks lane box dist", 65535, env.cluster.remDist);
        System.out.println("PASS: No-countdown blanking in car-all mode.");
    }

    /**
     * The reroute card (frame 10) goes to the cluster around sendTBT. Guidance that comes straight
     * back with the frame last sent before it must still be sent, not taken for a repeat, or the
     * cluster stays on Recalculating until the distance changes.
     */
    private static void testRerouteThenSameFrameLeavesRecalculating() {
        VirtualEnv env = new VirtualEnv();
        env.init(10000L, false);
        env.status(1);
        env.turn(4, 2, -1);
        env.dist(8000, 8000, 2); // far off: no countdown bar, before the card or after it
        env.advanceTo(11000L);
        env.status(3);
        env.advanceTo(11900L);
        env.dist(7900, 7900, 2); // a new distance just before the card: sent
        env.advanceTo(11950L);
        int guided = env.cluster.tbtType;
        float guidedDist = env.cluster.tbtDist;
        assertTrue("a guidance frame just before the reroute (sent: " + env.cluster.types + ")", guided > 0 && guided != 10);
        env.advanceTo(12050L); // 1 s reroute timer fires -> Recalculating
        assertEquals("the reroute card", 10, env.cluster.tbtType);
        env.status(1);
        env.turn(4, 2, -1);
        env.dist(7900, 7900, 2); // the same frame as just before the card, under a second later
        env.advanceTo(12150L);
        assertEquals("the same turn frame as before the card is sent again", guided, env.cluster.tbtType);
        assertEquals("with its distance", guidedDist, env.cluster.tbtDist);
        System.out.println("PASS: After the reroute card, the same frame is sent again.");
    }

    /**
     * Google Maps with its own lanes, the car-style format on: at a maneuver change the bridge sends
     * the new maneuver, then its lanes, and its distance a few ms later. The lane box keeps the old
     * maneuver's distance until the new one arrives, never blank (65535) in between; a reroute
     * still blanks it.
     */
    private static void testManeuverChangeKeepsGoogleLaneBox() {
        VirtualEnv env = new VirtualEnv();
        env.init(10000L, false);
        env.status(1);
        String lanesA = "050101000001010000010100000202000002020000";
        String lanesB = "03010100000101000002020000";

        // A right turn with Maps' five lanes: 302 m - 28 m = 274 m, 900 ft
        env.turn(4, 2, -1);
        env.lanes(lanesA);
        env.advanceTo(10002L);
        env.dist(302, 1000000, 6);
        env.advanceTo(10002L);
        assertEquals("first maneuver's lane box", 900, env.cluster.remDist);
        assertTrue("Maps' own lanes (not car-all)", !LaneLogger.isCarAllActiveForTest());
        List<Integer> sent = env.cluster.remSent;
        int from = sent.lastIndexOf(900);

        // A slight right next: maneuver, lanes, and 2 ms later its distance (272 - 28 = 244 m, 800 ft)
        env.advanceTo(15000L);
        env.turn(3, 2, -1);
        env.lanes(lanesB);
        env.advanceTo(15000L);
        env.advanceTo(15002L);
        env.dist(272, 800000, 6);
        env.advanceTo(15002L);
        List<Integer> seq = new ArrayList<Integer>(sent.subList(from, sent.size()));
        List<Integer> want = new ArrayList<Integer>();
        want.add(900);
        want.add(800);
        assertTrue("maneuver change: lane box " + want + ", sent " + seq, seq.equals(want));

        // A reroute blanks the box, even with a distance-first hold pending
        env.advanceTo(20000L);
        env.dist(500, 1600000, 6);
        env.advanceTo(20000L);
        env.status(3);
        env.advanceTo(21100L);
        assertTrue("recalculating active", TurnFormat.isRecalculatingShown());
        assertEquals("recalculating blanks the lane box", 65535, env.cluster.remDist);
        System.out.println("PASS: A maneuver change keeps Maps' lane box (no blank before the new distance).");
    }

    /** ABRP (no lanes of its own) on a right turn 0.5 mi away, its first lane callback sent. */
    private static VirtualEnv abrpTurn() {
        VirtualEnv env = new VirtualEnv();
        env.init(10000L, false);
        env.status(1);
        env.turn(4, 2, -1);
        env.dist(805, 500, 4);
        env.lanes("");
        env.advanceTo(10000L);
        assertEquals("ABRP: no lanes", 0, env.cluster.laneCount);
        return env;
    }

    /**
     * ABRP with the car's junction lanes: the car's lanes change while ABRP's lane callback is
     * sending the junction's lanes (the car-lanes-rx on its own thread, the binder call still
     * going). Every lane frame goes from the cluster handler, so the car's change is sent after it:
     * a clear ends with no lanes and a blank box, a new junction with its lanes, and both stay
     * so through ABRP's next callback.
     */
    private static void testCarLanesDuringAppLaneSend() {
        // The car clears the junction while ABRP's callback sends its lanes
        final VirtualEnv env = abrpTurn();
        env.setTime(11000L);
        env.carFrame(sampleCarFrame());
        env.carDistFeet(600);
        env.cluster.duringLaneSend = new Runnable() {
            @Override public void run() { env.carFrameDuringSend(clearCarFrame()); }
        };
        env.lanes("");
        env.advanceTo(11000L);
        assertTrue("the junction's lanes went", env.cluster.duringLaneSend == null);
        env.advanceTo(12000L);
        env.lanes("");
        env.advanceTo(12000L);
        assertEquals("car clear during ABRP's lane send: no lanes", 0, env.cluster.laneCount);
        assertEquals("car clear during ABRP's lane send: blank box", 65535, env.cluster.remDist);

        // A new junction while ABRP's callback sends the old one's lanes
        final VirtualEnv env2 = abrpTurn();
        final byte[] next = new byte[43];
        next[0] = (byte) 0xf1;
        next[1] = 2;
        next[3] = 0x01;
        next[4] = 0x01;
        next[19] = 0x01;
        next[22] = 0x03;
        env2.setTime(11000L);
        env2.carFrame(sampleCarFrame());
        env2.carDistFeet(600);
        env2.cluster.duringLaneSend = new Runnable() {
            @Override public void run() { env2.carFrameDuringSend(next); }
        };
        env2.lanes("");
        env2.advanceTo(11000L);
        assertTrue("the old junction's lanes went", env2.cluster.duringLaneSend == null);
        env2.advanceTo(12000L);
        env2.lanes("");
        env2.advanceTo(12000L);
        assertEquals("new junction during ABRP's lane send: its 2 lanes", 2, env2.cluster.laneCount);
        assertEquals("new junction: the junction's distance (600 ft)", 600, env2.cluster.remDist);
        System.out.println("PASS: The car's lanes changing during a phone lane send end right (one thread).");
    }

    /**
     * Guidance ends (GPM's callback thread: resetLaneDedupe, the box and the lanes blanked) while the
     * cluster handler is sending lanes: the lanes and the box end blank, whichever landed last.
     */
    private static void testGuidanceEndDuringLaneSend() {
        final VirtualEnv env = abrpTurn();
        env.setTime(11000L);
        env.cluster.duringLaneSend = new Runnable() {
            @Override public void run() {
                // releaseGuidance on the callback thread, its blanks landing before the lanes do
                LaneLogger.resetLaneDedupe();
                LaneLogger.clearRemainDis(env.cluster);
                env.cluster.updateLaneInfo(clearCarFrame());
                TurnFormat.onStatus(0);
            }
        };
        env.carFrame(sampleCarFrame());
        env.carDistFeet(600);
        env.advanceTo(11000L);
        assertTrue("the lanes went as guidance ended", env.cluster.duringLaneSend == null);
        assertEquals("guidance end during a lane send: no lanes", 0, env.cluster.laneCount);
        assertEquals("guidance end during a lane send: blank box", 65535, env.cluster.remDist);
        System.out.println("PASS: A lane send going as guidance ends is blanked after it.");
    }

    /**
     * An app that sends its displayed distance repeats a step while the car drives through it: the
     * shown distance and the bar count down inside the step and never go back up to its value, with
     * the app known as one in steps or not known yet, and no step edge seen for the turn. A distance
     * whose step lies above the shown one still lets it up, and an exact app's repeats too.
     */
    private static void testRepeatedStepIsNoRise() {
        int[][] steps = {{161, 100, 4}, {322, 200, 4}};
        for (int known = 0; known < 2; known++) {
            for (int[] step : steps) {
                String what = (known == 1 ? "app in steps" : "app not known yet") + ", " + step[0] + " m again: ";
                VirtualEnv env = new VirtualEnv();
                env.init(10000L, true);
                env.status(1);
                env.warmValidateSpeed(10000L, 36, 10.0f, 10);
                long t = 30000L;
                env.advanceTo(t);
                if (known == 1) {
                    env.turn(4, 1, -1);
                    int[][] far = {{1287, 800, 4}, {1127, 700, 4}, {966, 600, 4}};
                    for (int[] f : far) {
                        env.carSpeed(36, true);
                        env.dist(f[0], f[1], f[2]);
                        env.advanceTo(t += 1000L);
                    }
                }
                assertEquals(what + "the app's kind", known == 1 ? TurnFormat.APP_STEPS : TurnFormat.APP_UNKNOWN,
                        TurnFormat.appKindForTest());
                env.turn(4, 2, -1);
                env.stepUps = 0;
                int bar = Integer.MAX_VALUE, barUps = 0;
                for (int k = 0; k < 10; k++) {
                    env.carSpeed(43, true); // 12 m/s
                    env.dist(step[0], step[1], step[2]);
                    for (int q = 0; q < 4; q++) {
                        env.advanceTo(t += 250L);
                        if (env.cluster.tbtBar > bar) barUps++;
                        bar = env.cluster.tbtBar;
                    }
                }
                assertTrue(what + "the turn's display is on", env.cluster.tbtType == 13);
                assertEquals(what + "the distance never goes up", 0, env.stepUps);
                assertEquals(what + "the bar never goes up", 0, barUps);
                assertTrue(what + "the estimate stays inside the step",
                        TurnFormat.getLastSentEstimatedMeters() <= step[0] && TurnFormat.getLastSentEstimatedMeters() >= step[0] - 161);
            }
        }

        // An app in steps, feet: a value just above the shown distance isn't a rise, one a step above it is
        VirtualEnv env = new VirtualEnv();
        env.init(10000L, true);
        env.status(1);
        env.advanceTo(30000L);
        env.turn(4, 2, -1);
        env.dist(322, 200, 4);
        env.dist(161, 100, 4);
        assertEquals("two steps: an app in steps", TurnFormat.APP_STEPS, TurnFormat.appKindForTest());
        env.dist(107, 350000, 6);
        for (int k = 0; k < 4; k++) env.dist(122, 400000, 6);
        assertEquals("400 ft again and again, its step reaching below the shown distance, stays held", 107, TurnFormat.getLastSentEstimatedMeters());
        for (int k = 0; k < 2; k++) env.dist(137, 450000, 6);
        assertEquals("450 ft twice stays held", 107, TurnFormat.getLastSentEstimatedMeters());
        env.dist(137, 450000, 6);
        assertEquals("450 ft three times lets the shown distance up", 137, TurnFormat.getLastSentEstimatedMeters());

        // An exact app standing at a distance that happens to be its display value
        env = new VirtualEnv();
        env.init(10000L, true);
        env.status(1);
        env.advanceTo(30000L);
        env.turn(4, 2, -1);
        env.dist(300, 200, 4);
        env.dist(180, 100, 4);
        assertEquals("two exact metres: an exact app", TurnFormat.APP_EXACT, TurnFormat.appKindForTest());
        env.dist(148, 100, 4);
        for (int k = 0; k < 3; k++) env.dist(161, 100, 4);
        assertEquals("an exact app's distance lets the shown one up", 161, TurnFormat.getLastSentEstimatedMeters());
        System.out.println("PASS: a repeated display step is no rise.");
    }

    /** An app in steps (two wide steps for a far turn), the car's speed unit checked, at time t. */
    private static long stepsApp(VirtualEnv env) {
        env.init(10000L, true);
        env.status(1);
        env.warmValidateSpeed(10000L, 36, 10.0f, 10);
        long t = 30000L;
        env.advanceTo(t);
        env.turn(4, 1, -1);
        int[][] far = {{1287, 800, 4}, {1127, 700, 4}, {966, 600, 4}};
        for (int[] f : far) {
            env.carSpeed(36, true);
            env.dist(f[0], f[1], f[2]);
            env.advanceTo(t += 1000L);
        }
        assertEquals("an app in steps", TurnFormat.APP_STEPS, TurnFormat.appKindForTest());
        return t;
    }

    /**
     * A display step stands while the car drives through it, then drops at once. That is no pace: a
     * slight turn at freeway speed is shown as a freeway one, one at street speed isn't, and the
     * car's speed, right all along, keeps its checked unit.
     */
    private static void testStepsGiveNoPace() {
        for (int kmh = 54; kmh <= 108; kmh += 54) {
            VirtualEnv env = new VirtualEnv();
            long t = stepsApp(env);
            env.turn(3, 2, -1);
            float d = 2500.0f;
            for (int k = 0; k < 20; k++) {
                env.carSpeed(kmh, true);
                int n = (int) (d / 160.9344f);
                env.dist(Math.round(n * 160.9344f), n * 100, 4);
                env.advanceTo(t += 1000L);
                d -= kmh / 3.6f;
            }
            assertEquals("a slight turn at " + kmh + " km/h: its window", kmh > 80 ? 1770 : 483, TurnFormat.windowFor(3));
        }

        VirtualEnv env = new VirtualEnv();
        long t = stepsApp(env);
        // Turn after turn at 15 m/s: tenths of a mile, then feet
        for (int turn = 0; turn < 12; turn++) {
            env.turn(4, turn % 2 + 1, -1);
            for (float d = 900.0f; d > 5.0f; d -= 15.0f) {
                env.carSpeed(54, true);
                int n = (int) (d / 160.9344f), ft = (int) (d / 0.3048f / 25.0f) * 25;
                if (n > 0) env.dist(Math.round(n * 160.9344f), n * 100, 4);
                else env.dist(Math.round(ft * 0.3048f), ft * 1000, 6);
                env.advanceTo(t += 1000L);
            }
        }
        int[] spans = TurnFormat.revokeSpansForTest();
        assertEquals("the car's speed never reads too high against the steps", 0, spans[0]);
        assertEquals("nor too low", 0, spans[1]);
        assertTrue("its unit stays checked", TurnFormat.isCarSpeedUnitOkForTest());
        System.out.println("PASS: display steps give no pace.");
    }

    /**
     * An app in steps may send 0 m (a placeholder) for a turn before its distance. The turn's own
     * distance starts the countdown, however near it is; and while the placeholder is held in the
     * middle of a countdown, the bar stays where it is.
     */
    private static void testPlaceholderLeavesCountdown() {
        VirtualEnv env = new VirtualEnv();
        long t = stepsApp(env);
        env.turn(4, 2, -1);
        env.dist(0, 0, 6);
        assertTrue("0 m for a new turn is a placeholder", TurnFormat.placeholderForTest());
        env.advanceTo(t += 500L);
        env.carSpeed(18, true);
        env.dist(30, 100000, 6);
        assertEquals("the turn's own 100 ft starts the countdown", 30, TurnFormat.getLastSentEstimatedMeters());

        env = new VirtualEnv();
        t = stepsApp(env);
        env.turn(4, 2, -1);
        int[][] near = {{322, 200, 4}, {161, 100, 4}, {161, 100, 4}};
        for (int[] n : near) {
            env.carSpeed(36, true);
            env.dist(n[0], n[1], n[2]);
            env.advanceTo(t += 1000L);
        }
        int bar = TurnFormat.getTrapBarForTest();
        assertTrue("the bar is counting down (" + bar + ")", bar > 20);
        env.carSpeed(36, true);
        env.dist(0, 0, 6);
        assertTrue("0 m from here is a placeholder", TurnFormat.placeholderForTest());
        env.advanceTo(t += 1000L);
        assertEquals("the bar stays while it is held", bar, TurnFormat.getTrapBarForTest());
        System.out.println("PASS: a placeholder leaves the countdown.");
    }

    /**
     * Verifies upward-report tick clamp, 3-report drive-away release, late tick expiry,
     * orphan-tick duplicate-chain immunity, and inside-window sEffEvent latching.
     */
    private static void testEdgeGuardsAndLatch() {
        VirtualEnv env = new VirtualEnv();
        env.init(10000L, true);
        env.status(1);
        env.warmValidateSpeed(10000L, 36, 10.0f, 10);

        // Upward-report tick clamp + 3-report drive-away hold release
        long b = 40000L;
        env.advanceTo(b);
        env.turn(4, 2, -1);
        env.carSpeed(36, true);
        env.dist(300, 300000, 0);
        env.advanceTo(b + 500L);
        assertEquals("500ms smooth est -> 295", 295, TurnFormat.getLastSentEstimatedMeters());
        env.carSpeed(36, true);
        env.dist(302, 302000, 0); // <= +10 m upward report stays held at 295
        assertEquals("<=10m upward report keeps 295", 295, TurnFormat.getLastSentEstimatedMeters());
        env.advanceTo(b + 750L);
        assertEquals("upward-report tick clamp holds 295 (not 300)", 295, TurnFormat.getLastSentEstimatedMeters());

        for (int k = 0; k < 3; k++) {
            b += 1000L;
            env.advanceTo(b);
            env.dist(320 + k * 5, (320 + k * 5) * 1000, 0);
        }
        assertEquals("3 reports >10m above releases to 330", 330, TurnFormat.getLastSentEstimatedMeters());

        // Inside-window sEffEvent latch despite expired RAW_FRESH_MS on repeat same turn
        env.init(10000L, false);
        env.status(1);
        env.advanceTo(20000L);
        env.rawManeuver(22, -1, -1); // OFF_RAMP_SLIGHT_RIGHT
        env.turn(3, 2, -1);
        env.dist(1500, 1500, 2);
        env.advanceTo(20000L);
        assertEquals("inside window starts as exit (17)", 17, env.cluster.tbtType);
        env.advanceTo(22000L); // > 1500 ms RAW_FRESH_MS
        env.turn(3, 2, -1); // repeated callback for same maneuver
        env.dist(1400, 1400, 2);
        env.advanceTo(22000L);
        assertEquals("inside window stays latched as exit (17) past RAW_FRESH_MS", 17, env.cluster.tbtType);
        System.out.println("PASS: Edge guards and inside-window latch.");
    }

    /**
     * Replays ABRP roundabouts and a fork re-route:
     * - implausible 35/5/106 draws the neutral roundabout card (ROUNDABOUT_NO_EXIT, 96) and omits bogus Exit 5;
     * - entry-only 45 carrying stale 5/106 draws the same card and omits bogus Exit 5;
     * - fork 26 and left turn 7 carrying stale 5/106 never use carried exit/angle.
     */
    private static void testReplayAbrpRoundaboutsAndFork() {
        VirtualEnv env = new VirtualEnv();
        env.init(10000L, false);
        env.status(1);

        // Off-ramp right
        env.setTime(10000L);
        env.rawManeuver(24, -1, -1);
        TurnFormat.onNextTurn(8, 2, -1, -1);
        assertTrue("off-ramp road unchanged", "  Exit Road".equals(TurnFormat.formatRoadName("  Exit Road", 8, -1, -1)));
        TurnFormat.onNextTurnDistance(183, 600000, 6);
        TurnFormat.formatTBT(81, 65535, 30.0f, 600.0f, 3, 32);
        assertEquals("off-ramp right sends 17", 17, TurnFormat.getTbtDisplayType());

        // ABRP raw 35, exit 5, angle 106 (implausible: 106 < 60*4=240)
        env.setTime(20000L);
        env.rawManeuver(35, 5, 106);
        TurnFormat.onNextTurn(13, 1, 106, 5);
        assertTrue("implausible 35/5/106 omits Exit 5", "     ".equals(TurnFormat.formatRoadName("     ", 13, 106, 5)));
        int ic1 = TurnFormat.formatRoundabout(13, 1, 106);
        assertEquals("implausible 35/5/106 projection icon 65", 65, ic1);
        TurnFormat.onNextTurnDistance(483, 300, 4);
        TurnFormat.formatTBT(ic1, 65535, TurnFormat.getRoundaboutDir(), 0.3f, 2, 32);
        assertEquals("implausible 35/5/106 sends ROUNDABOUT_NO_EXIT, not 32/90", TurnFormat.ROUNDABOUT_NO_EXIT, TurnFormat.getTbtDisplayType());
        assertEquals("implausible 35/5/106 dir 0", 0.0f, TurnFormat.getTbtDirection());

        // ABRP entry-only raw 45 carrying stale 5/106
        env.setTime(54000L);
        env.rawManeuver(45, 5, 106);
        TurnFormat.onNextTurn(13, 3, 106, 5);
        assertTrue("entry-only 45 omits stale Exit 5", "  Northbound".equals(TurnFormat.formatRoadName("  Northbound", 13, 106, 5)));
        int ic2 = TurnFormat.formatRoundabout(13, 3, 106);
        assertEquals("entry-only 45 projection icon 65", 65, ic2);
        TurnFormat.onNextTurnDistance(244, 800000, 6);
        TurnFormat.formatTBT(ic2, 65535, TurnFormat.getRoundaboutDir(), 800.0f, 3, 32);
        assertEquals("entry-only 45 sends ROUNDABOUT_NO_EXIT", TurnFormat.ROUNDABOUT_NO_EXIT, TurnFormat.getTbtDisplayType());
        assertEquals("entry-only 45 dir 0", 0.0f, TurnFormat.getTbtDirection());

        // ABRP fork right raw 26 carrying stale 5/106
        env.setTime(91000L);
        env.rawManeuver(26, 5, 106);
        TurnFormat.onNextTurn(9, 2, -1, -1);
        assertTrue("fork 26 omits stale Exit 5", "    Branch B".equals(TurnFormat.formatRoadName("    Branch B", 9, -1, -1)));
        TurnFormat.onNextTurnDistance(805, 500, 4);
        TurnFormat.formatTBT(173, 65535, 0.0f, 0.5f, 2, 32);
        assertEquals("fork right sends 25", 25, TurnFormat.getTbtDisplayType());
        assertEquals("fork right dir 90", 90.0f, TurnFormat.getTbtDirection());

        // Re-route back to entry-only raw 45 with stale 5/106
        env.setTime(101000L);
        env.rawManeuver(45, 5, 106);
        TurnFormat.onNextTurn(13, 3, 106, 5);
        int ic3 = TurnFormat.formatRoundabout(13, 3, 106);
        assertEquals("re-route entry-only 45 icon 65", 65, ic3);
        TurnFormat.onNextTurnDistance(274, 900000, 6);
        TurnFormat.formatTBT(ic3, 65535, TurnFormat.getRoundaboutDir(), 900.0f, 3, 32);
        assertEquals("re-route entry-only 45 sends ROUNDABOUT_NO_EXIT", TurnFormat.ROUNDABOUT_NO_EXIT, TurnFormat.getTbtDisplayType());

        // Left turn raw 7 carrying stale 5/106
        env.setTime(119000L);
        env.rawManeuver(7, 5, 106);
        TurnFormat.onNextTurn(4, 1, -1, -1);
        assertTrue("left turn 7 road unchanged", "Ave C".equals(TurnFormat.formatRoadName("Ave C", 4, -1, -1)));
        TurnFormat.onNextTurnDistance(1287, 800, 4);
        TurnFormat.formatTBT(70, 65535, 270.0f, 0.8f, 2, 32);
        assertEquals("left turn outside window keeps 70", 70, TurnFormat.getTbtDisplayType());
        System.out.println("PASS: ABRP roundabouts and fork replay.");
    }

    /**
     * Replays an ABRP roundabout (plausible 3/231 kept, then entry-only 45 and
     * later non-roundabout steps ignore the carried 3/231).
     */
    private static void testReplayAbrpRoundaboutCarryover() {
        VirtualEnv env = new VirtualEnv();
        env.init(10000L, false);
        env.status(1);

        // ABRP plausible raw 35, exit 3, angle 231 -> kept (the exit at 309: card 107/315, and 3D 32 at
        // 315 on the grid 32 draws), road "Exit 3"
        env.setTime(20000L);
        env.rawManeuver(35, 3, 231);
        TurnFormat.onNextTurn(13, 1, 231, 3);
        assertTrue("plausible 3/231 blank road becomes Exit 3", "Exit 3".equals(TurnFormat.formatRoadName("     ", 13, 231, 3)));
        int ic1 = TurnFormat.formatRoundabout(13, 1, 231);
        assertEquals("plausible 3/231 keeps 107", 107, ic1);
        assertEquals("plausible 3/231 keeps dir 315", 315, TurnFormat.getRoundaboutDir());
        TurnFormat.onNextTurnDistance(9, 30000, 6);
        TurnFormat.formatTBT(ic1, 65535, (float) TurnFormat.getRoundaboutDir(), 30.0f, 3, 32);
        assertEquals("plausible 3/231 AR sends 32", 32, TurnFormat.getTbtDisplayType());
        assertEquals("plausible 3/231 AR exit at 315", 315.0f, TurnFormat.getTbtDirection());

        // ABRP entry-only raw 45 carrying stale 3/231 -> neutral 35, no stale Exit 3
        env.setTime(23000L);
        env.rawManeuver(45, 3, 231);
        TurnFormat.onNextTurn(13, 3, 231, 3);
        assertTrue("entry-only 45 drops stale Exit 3", "  Route D".equals(TurnFormat.formatRoadName("  Route D", 13, 231, 3)));
        int ic2 = TurnFormat.formatRoundabout(13, 3, 231);
        assertEquals("entry-only 45 ignores stale 3/231 -> 65", 65, ic2);
        TurnFormat.onNextTurnDistance(61, 200000, 6);
        TurnFormat.formatTBT(ic2, 65535, 0.0f, 200.0f, 3, 32);
        assertEquals("entry-only 45 sends ROUNDABOUT_NO_EXIT", TurnFormat.ROUNDABOUT_NO_EXIT, TurnFormat.getTbtDisplayType());

        // Fork left raw 25 carrying stale 3/231 -> fork left, road unchanged
        env.setTime(31000L);
        env.rawManeuver(25, 3, 231);
        TurnFormat.onNextTurn(9, 1, -1, -1);
        assertTrue("fork 25 road unchanged", "  Route E".equals(TurnFormat.formatRoadName("  Route E", 9, -1, -1)));
        TurnFormat.onNextTurnDistance(5150, 3200, 4);
        TurnFormat.formatTBT(174, 65535, 0.0f, 3.2f, 2, 32);
        assertEquals("distant fork left is the car's Y fork card", 145, TurnFormat.getTbtDisplayType());

        // Left turn raw 7 carrying stale 3/231 -> AR 13/270, road unchanged
        env.setTime(91000L);
        env.rawManeuver(7, 3, 231);
        TurnFormat.onNextTurn(4, 1, -1, -1);
        assertTrue("left turn 7 road unchanged", "Road F".equals(TurnFormat.formatRoadName("Road F", 4, -1, -1)));
        TurnFormat.onNextTurnDistance(213, 700000, 6);
        TurnFormat.formatTBT(70, 65535, 270.0f, 700.0f, 3, 32);
        assertEquals("left turn sends 13", 13, TurnFormat.getTbtDisplayType());
        assertEquals("left turn dir 270", 270.0f, TurnFormat.getTbtDirection());
        System.out.println("PASS: ABRP roundabout and carryover replay.");
    }

    /**
     * Replays Google Maps roundabouts (35/4/315 -> 46 exit -> 35/1/180 -> right turn):
     * verifies every Maps roundabout icon, direction, memory retention and exit-number road prefix.
     */
    private static void testReplayMapsRoundabouts() {
        VirtualEnv env = new VirtualEnv();
        env.init(10000L, false);
        env.status(1);

        // Maps 35, exit 4, angle 315 -> 104/225 -> AR 32/225, "Exit 4 · Street G"
        env.setTime(10000L);
        env.rawManeuver(35, 4, 315);
        TurnFormat.onNextTurn(13, 1, 315, 4);
        assertTrue("Maps 4/315 prefixes Exit 4", "Exit 4 \u00b7 Street G".equals(TurnFormat.formatRoadName("Street G", 13, 315, 4)));
        TurnFormat.setArHudFlagForTest(false);
        assertTrue("ar_hud off: Exit 4 still", "Exit 4 \u00b7 Street G".equals(TurnFormat.formatRoadName("Street G", 13, 315, 4)));
        assertTrue("ar_hud off: a blank name becomes Exit 4", "Exit 4".equals(TurnFormat.formatRoadName("     ", 13, 315, 4)));
        TurnFormat.setArHudFlagForTest(true);
        assertTrue("ar_hud on again: Exit 4", "Exit 4 \u00b7 Street G".equals(TurnFormat.formatRoadName("Street G", 13, 315, 4)));
        int ic1 = TurnFormat.formatRoundabout(13, 1, 315);
        assertEquals("Maps 4/315 icon 104", 104, ic1);
        assertEquals("Maps 4/315 dir 225", 225, TurnFormat.getRoundaboutDir());
        TurnFormat.onNextTurnDistance(347, 200, 5);
        TurnFormat.formatTBT(ic1, 65535, 225.0f, 0.2f, 2, 32);
        assertEquals("Maps 4/315 AR sends 32", 32, TurnFormat.getTbtDisplayType());
        assertEquals("Maps 4/315 AR dir 225", 225.0f, TurnFormat.getTbtDirection());

        // Maps 46 (ROUNDABOUT_EXIT, -1/-1) -> preserves 104/225 and "Exit 4 · Street G"
        env.setTime(35000L);
        env.rawManeuver(46, -1, -1);
        TurnFormat.onNextTurn(13, 2, -1, -1);
        assertTrue("Maps exit step keeps Exit 4", "Exit 4 \u00b7 Street G".equals(TurnFormat.formatRoadName("Street G", 13, -1, -1)));
        int ic2 = TurnFormat.formatRoundabout(13, 2, -1);
        assertEquals("Maps exit step keeps 104", 104, ic2);
        assertEquals("Maps exit step keeps dir 225", 225, TurnFormat.getRoundaboutDir());
        TurnFormat.onNextTurnDistance(30, 100000, 6);
        TurnFormat.formatTBT(ic2, 65535, 225.0f, 100.0f, 3, 32);
        assertEquals("Maps exit step AR keeps 32", 32, TurnFormat.getTbtDisplayType());
        assertEquals("Maps exit step AR keeps dir 225", 225.0f, TurnFormat.getTbtDirection());

        // Maps 35, exit 1, angle 180 -> 96/0 -> AR 32/0, "Exit 1 · Street G"
        env.setTime(47000L);
        env.rawManeuver(35, 1, 180);
        TurnFormat.onNextTurn(13, 1, 180, 1);
        assertTrue("Maps 1/180 prefixes Exit 1", "Exit 1 \u00b7 Street G".equals(TurnFormat.formatRoadName("Street G", 13, 180, 1)));
        int ic3 = TurnFormat.formatRoundabout(13, 1, 180);
        assertEquals("Maps 1/180 icon 96", 96, ic3);
        assertEquals("Maps 1/180 dir 0", 0, TurnFormat.getRoundaboutDir());
        TurnFormat.onNextTurnDistance(76, 250000, 6);
        TurnFormat.formatTBT(ic3, 65535, 0.0f, 250.0f, 3, 32);
        assertEquals("Maps 1/180 AR sends 32", 32, TurnFormat.getTbtDisplayType());
        assertEquals("Maps 1/180 AR dir 0", 0.0f, TurnFormat.getTbtDirection());

        // Maps right turn -> clears roundabout memory, road unchanged
        env.setTime(56000L);
        env.rawManeuver(8, -1, -1);
        TurnFormat.onNextTurn(4, 2, -1, -1);
        assertEquals("Turn clears roundabout memory", 0, TurnFormat.getRememberedRoundaboutIcon());
        assertTrue("Turn road unchanged", "Street H".equals(TurnFormat.formatRoadName("Street H", 4, -1, -1)));
        System.out.println("PASS: Maps roundabouts replay.");
    }

    /**
     * A fork whose countdown starts over (the app's distance jumps up for the same maneuver, as
     * ABRP does on a double fork) while the car passes a junction: the frame is held until the
     * app's next callback some seconds later, and smooth ticks run meanwhile. The ticks don't
     * judge the car's junction (only a turn frame does), and when the next frame comes the car is
     * already at it, so the fork's 3D view goes on without a flat card in between.
     */
    private static void testCountdownStartsOverKeepsView() {
        VirtualEnv env = new VirtualEnv();
        env.init(10000L, true);
        env.status(1);
        env.warmValidateSpeed(10000L, 61, 17.0f, 10);
        long t = 40000L;
        env.advanceTo(t);
        env.rawManeuver(25, -1, -1);
        env.turn(9, 1, -1);
        env.carSpeed(61, true);
        env.dist(805, 500, 4);
        env.advanceTo(t + 10L);
        assertEquals("the fork inside its window: 25", 25, env.cluster.tbtType);
        int[] m = {644, 483, 322, 152, 61, 30};
        for (int i = 0; i < m.length; i++) {
            t += 4000L;
            env.advanceTo(t);
            env.carSpeed(61, true);
            env.dist(m[i], m[i] * 1000, m[i] < 305 ? 6 : 4);
            if (i == 3) {
                // The car's junction 400 ft on, after the fork's 3D view started
                env.carFrame(sampleCarFrame());
                env.carDistFeet(400);
            }
        }
        env.advanceTo(t + 100L);
        int from = env.cluster.types.size();
        // The countdown starts over: 483 m, held until the app's next callback
        t += 600L;
        env.advanceTo(t);
        env.dist(483, 300, 4);
        int[] feet = {350, 300, 250, 200, 150, 100, 50};
        for (int i = 0; i < feet.length; i++) {
            env.advanceTo(t + 700L * (i + 1));
            env.carSpeed(61, true);
            env.carDistFeet(feet[i]);
        }
        // The app's next callback: the same fork, then (1 ms on) its new distance
        t += 6000L;
        env.advanceTo(t);
        env.turn(9, 1, -1);
        env.advanceTo(t);
        env.setTime(t + 1L);
        env.dist(322, 200, 4);
        env.advanceTo(t + 2000L);
        List<Integer> after = new ArrayList<Integer>(env.cluster.types.subList(from, env.cluster.types.size()));
        assertTrue("frames after the countdown started over", !after.isEmpty());
        for (int ty : after) {
            assertEquals("the countdown starting over keeps the 3D fork, sent " + after, 25, ty);
        }
        System.out.println("PASS: a countdown starting over keeps the 3D view (no flat card for a frame).");
    }

    /** One maneuver: its dump, the callback, and two distance reports 10 s apart (Google's pace). */
    private static void freewayStep(VirtualEnv env, long t, int raw, int event, int side, int m0, int m1) {
        env.setTime(t);
        env.rawManeuver(raw, -1, -1);
        TurnFormat.onNextTurn(event, side, -1, -1);
        TurnFormat.onNextTurnDistance(m0, m0, 0);
        env.setTime(t + 10000L);
        TurnFormat.onNextTurnDistance(m1, m1, 0);
    }

    /**
     * Replays a freeway trip at about 30 m/s (on-ramp, keep right, exit right, fork left, a slight
     * off-ramp left): before each maneuver's window the cluster gets the car's own flat card (GPM's
     * ramp card for the on-ramp) and the HUD list GPM's projection icon; inside the window the
     * car's 3D codes.
     */
    private static void testReplayFreewayCards() {
        VirtualEnv env = new VirtualEnv();
        env.init(10000L, false);
        env.status(1);

        // On-ramp right (ON_RAMP_NORMAL_RIGHT) from a street: the street window, 483 m
        env.setTime(10000L);
        env.rawManeuver(16, -1, -1);
        TurnFormat.onNextTurn(7, 2, -1, -1);
        TurnFormat.onNextTurnDistance(700, 700, 0);
        TurnFormat.formatTBT(173, 65535, 30.0f, 700.0f, 0, 32);
        assertEquals("on-ramp right at 700 m: GPM's ramp card", 173, TurnFormat.getTbtDisplayType());
        assertEquals("on-ramp right at 700 m: the HUD list's ramp icon", 173, TurnFormat.hudType(173));
        env.setTime(30000L);
        TurnFormat.onNextTurnDistance(400, 400, 0);
        TurnFormat.formatTBT(173, 65535, 30.0f, 400.0f, 0, 32);
        assertEquals("on-ramp right at 400 m: 13", 13, TurnFormat.getTbtDisplayType());
        assertEquals("on-ramp right at 400 m: at 45", 45.0f, TurnFormat.getTbtDirection());

        // Keep right at freeway speed: the freeway window, 1,770 m
        freewayStep(env, 60000L, 4, 3, 2, 2400, 2100);
        TurnFormat.formatTBT(66, 65535, 30.0f, 2100.0f, 0, 32);
        assertEquals("keep right at 2.1 km: the car's bear-right card", 147, TurnFormat.getTbtDisplayType());
        assertEquals("keep right at 2.1 km: the HUD list's slight-turn icon", 66, TurnFormat.hudType(66));
        env.setTime(83000L);
        TurnFormat.onNextTurnDistance(1700, 1700, 0);
        TurnFormat.formatTBT(66, 65535, 30.0f, 1700.0f, 0, 32);
        assertEquals("keep right at 1.7 km: 13", 13, TurnFormat.getTbtDisplayType());
        assertEquals("keep right at 1.7 km: straight on (a keep stays on its side; no lanes say it bends)", 0.0f, TurnFormat.getTbtDirection());

        // Exit right (OFF_RAMP_NORMAL_RIGHT)
        freewayStep(env, 150000L, 24, 8, 2, 2800, 2500);
        // GPM's own card on a North American unit (GPM's region rule)
        TurnFormat.formatTBT(164, 65535, 30.0f, 2500.0f, 0, 32);
        assertEquals("exit right at 2.5 km: the car's exit card", 164, TurnFormat.getTbtDisplayType());
        assertEquals("exit right at 2.5 km: the HUD list's exit icon", 164, TurnFormat.hudType(164));
        env.setTime(185000L);
        TurnFormat.onNextTurnDistance(1500, 1500, 0);
        TurnFormat.formatTBT(164, 65535, 30.0f, 1500.0f, 0, 32);
        assertEquals("exit right at 1.5 km: 17", 17, TurnFormat.getTbtDisplayType());

        // Fork left (FORK_LEFT)
        freewayStep(env, 250000L, 25, 9, 1, 2800, 2500);
        TurnFormat.formatTBT(174, 65535, 330.0f, 2500.0f, 0, 32);
        assertEquals("fork left at 2.5 km: the car's Y fork card", 145, TurnFormat.getTbtDisplayType());
        assertEquals("fork left at 2.5 km: the HUD list's fork icon", 174, TurnFormat.hudType(174));
        env.setTime(285000L);
        TurnFormat.onNextTurnDistance(1500, 1500, 0);
        TurnFormat.formatTBT(174, 65535, 330.0f, 1500.0f, 0, 32);
        assertEquals("fork left at 1.5 km: 25", 25, TurnFormat.getTbtDisplayType());
        assertEquals("fork left at 1.5 km: at 270", 270.0f, TurnFormat.getTbtDirection());

        // A slight off-ramp left (OFF_RAMP_SLIGHT_LEFT), a slight turn to the bridge
        freewayStep(env, 350000L, 21, 3, 1, 2800, 2500);
        TurnFormat.formatTBT(71, 65535, 330.0f, 2500.0f, 0, 32);
        assertEquals("slight off-ramp left at 2.5 km: the car's exit card", 165, TurnFormat.getTbtDisplayType());
        assertEquals("slight off-ramp left at 2.5 km: the HUD list's exit card", 165, TurnFormat.hudType(71));
        env.setTime(385000L);
        TurnFormat.onNextTurnDistance(1500, 1500, 0);
        TurnFormat.formatTBT(71, 65535, 330.0f, 1500.0f, 0, 32);
        assertEquals("slight off-ramp left at 1.5 km: 18", 18, TurnFormat.getTbtDisplayType());

        env.status(0);
        TurnFormat.setMockNowForTest(null);
        System.out.println("PASS: freeway cards replay.");
    }
}
