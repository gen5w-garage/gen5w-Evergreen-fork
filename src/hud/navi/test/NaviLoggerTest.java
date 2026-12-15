import android.os.SystemProperties;
import com.mnsoft.navi.d.LaneLogger;

public class NaviLoggerTest {
    private static void assertTrue(String msg, boolean cond) {
        if (!cond) {
            System.err.println("FAIL: " + msg);
            System.exit(1);
        }
    }

    private static void props(String... kv) {
        SystemProperties.clearForTest();
        for (int i = 0; i < kv.length; i += 2) SystemProperties.setForTest(kv[i], kv[i + 1]);
        LaneLogger.resetSwitchCachesForTest();
    }

    public static void main(String[] args) throws Exception {
        System.out.println("Running NaviLoggerTest...");
        try {
            testAllOff();
            testCompassAfterRoute();
            testSwitches();
            testTrapRepeatUnderDistTraffic();
            testTunnelToGpm();
            testAdasForward();
        } finally {
            props();
            LaneLogger.setAdasFwdForTest(false);
            LaneLogger.resetAdasForTest();
        }
        System.out.println("PASS: NaviLoggerTest.");
    }

    /**
     * Every switch unset: the hooks the navigation app calls send nothing to GPM (the trap frames,
     * the tunnel state, the car's lanes and distance) and don't start its sender, and the lane frame
     * dropped under phone guidance stays dropped (patch_smali_test.py). The car's compass, dropped
     * under phone guidance, goes to the car once when the route ends.
     */
    private static void testAllOff() throws Exception {
        props();
        LaneLogger.resetTunnelForTest();
        com.mnsoft.navi.util.NaviConfig.sProjectionRoute = true;
        int[] trap = new int[22];
        trap[8] = 35;
        int[] compass = new int[] {8, 0, 90, 0, 0, 0, 0, 0};
        int offered = LaneLogger.carLanesOfferedForTest();
        int sent = com.mnsoft.navi.d.a.sCompassSent;
        tick();
        com.mnsoft.navi.d.a.sendClusterData(1, trap, null, null, null);
        com.mnsoft.navi.d.a.sendClusterData(0, compass, null, null, null);
        LaneLogger.logTunnelEnterState(1);
        LaneLogger.sendCarLanesFrame(new byte[] {0, 2, 1, 1});
        LaneLogger.sendCarLanesDist(new int[] {120, 0, 1});
        route(false);
        LaneLogger.processCarLanesDistForTest(null, android.os.SystemClock.uptimeMillis() + 60000L);
        Thread.sleep(50);
        assertTrue("every switch off: no car lanes for GPM", LaneLogger.carLanesOfferedForTest() == offered);
        assertTrue("every switch off: no trap frame for GPM", LaneLogger.getTrapSendCountForTest() == 0);
        assertTrue("every switch off: no tunnel state for GPM", LaneLogger.tunnelSendCountForTest() == 0);
        assertTrue("every switch off: GPM's sender not started", !LaneLogger.carLanesSenderStartedForTest());
        waitFor(4000, () -> com.mnsoft.navi.d.a.sCompassSent == sent + 1 && !LaneLogger.compassThreadForTest());
        assertTrue("every switch off: the compass sent to the car once after the route", com.mnsoft.navi.d.a.sCompassSent == sent + 1
                && com.mnsoft.navi.d.a.sLastInts[2] == 90);
        assertTrue("every switch off: the compass thread ended", !LaneLogger.compassThreadForTest());
        System.out.println("PASS: every switch off: nothing goes to GPM, its sender doesn't start; the compass is sent again after the route.");
    }

    /**
     * The compass after a route: the latest one kept, a route starting again before the resend holds
     * it, the route's end sends it once (not before), and with no route the frame goes straight out.
     */
    private static void testCompassAfterRoute() throws Exception {
        props();
        com.mnsoft.navi.util.NaviConfig.sProjectionRoute = false;
        tick();
        int sent = com.mnsoft.navi.d.a.sCompassSent;
        int resends = LaneLogger.compassSendsForTest();

        // Parked: the car's compass before the route, none during it; a second after its end, that one
        compass(45);
        assertTrue("no route: the car's compass goes out", com.mnsoft.navi.d.a.sCompassSent == sent + 1);
        route(true);
        Thread.sleep(300);
        tick();
        route(false);
        assertTrue("the resend waits a second", com.mnsoft.navi.d.a.sCompassSent == sent + 1 && LaneLogger.compassThreadForTest());
        waitFor(3000, () -> com.mnsoft.navi.d.a.sCompassSent == sent + 2 && !LaneLogger.compassThreadForTest());
        assertTrue("parked: the compass from before the route, sent once after it", com.mnsoft.navi.d.a.sCompassSent == sent + 2
                && com.mnsoft.navi.d.a.sLastInts[2] == 45 && LaneLogger.compassSendsForTest() == resends + 1);
        for (int k = 0; k < 4; k++) {
            tick();
            Thread.sleep(400);
        }
        assertTrue("the resend isn't sent again", com.mnsoft.navi.d.a.sCompassSent == sent + 2);

        // Moving: the compasses under the route are muted; the latest goes after it
        route(true);
        compass(68);
        compass(90);
        assertTrue("under the route: muted", com.mnsoft.navi.d.a.sCompassSent == sent + 2);
        route(false);
        waitFor(3000, () -> com.mnsoft.navi.d.a.sCompassSent == sent + 3 && !LaneLogger.compassThreadForTest());
        assertTrue("the latest muted compass, once", com.mnsoft.navi.d.a.sCompassSent == sent + 3
                && com.mnsoft.navi.d.a.sLastInts[2] == 90);

        // A route again within the second: nothing, not even into the mute; its own end sends it
        route(true);
        route(false);
        Thread.sleep(300);
        route(true);
        Thread.sleep(1500);
        tick();
        assertTrue("a route again within the second: nothing sent", com.mnsoft.navi.d.a.sCompassSent == sent + 3
                && LaneLogger.compassSendsForTest() == resends + 2 && !LaneLogger.compassThreadForTest());
        route(false);
        waitFor(3000, () -> com.mnsoft.navi.d.a.sCompassSent == sent + 4 && !LaneLogger.compassThreadForTest());
        assertTrue("then its end: sent", com.mnsoft.navi.d.a.sCompassSent == sent + 4);

        // A route that ends while a resend waits: still one resend after the last end
        route(true);
        route(false);
        Thread.sleep(300);
        route(true);
        Thread.sleep(500);
        route(false);
        waitFor(3500, () -> com.mnsoft.navi.d.a.sCompassSent == sent + 5 && !LaneLogger.compassThreadForTest());
        Thread.sleep(1500);
        assertTrue("two quick routes: one resend, after the second", com.mnsoft.navi.d.a.sCompassSent == sent + 5);
        System.out.println("PASS: the compass after a route: the one from before it (parked) or the latest muted one, once, a second after the end.");
    }

    /** One of the navigation app's frequent frames (type 2), which notices the route's start and end. */
    private static void tick() {
        com.mnsoft.navi.d.a.sendClusterData(2, new int[] {1}, null, null, null);
    }

    private static void route(boolean on) {
        com.mnsoft.navi.util.NaviConfig.sProjectionRoute = on;
        tick();
    }

    private static void compass(int heading) {
        com.mnsoft.navi.d.a.sendClusterData(0, new int[] {8, 0, heading, 0, 0, 0, 0, 0}, null, null, null);
    }

    private interface Cond {
        boolean ok();
    }

    private static void waitFor(long ms, Cond c) throws Exception {
        long end = System.currentTimeMillis() + ms;
        while (!c.ok() && System.currentTimeMillis() < end) Thread.sleep(20);
    }

    private static void testSwitches() throws Exception {
        // The car's lane frames and distance go to GPM only with car_lanes=1
        int n = LaneLogger.carLanesOfferedForTest();
        props();
        LaneLogger.sendCarLanesFrame(new byte[] {0, 2, 1, 1});
        LaneLogger.sendCarLanesDist(new int[] {120, 0, 1});
        assertTrue("car_lanes unset: nothing for GPM", LaneLogger.carLanesOfferedForTest() == n);
        props("persist.eg.car_lanes", "0");
        LaneLogger.sendCarLanesFrame(new byte[] {0, 2, 1, 1});
        assertTrue("car_lanes=0: nothing for GPM", LaneLogger.carLanesOfferedForTest() == n);
        props("persist.eg.car_lanes", "1");
        LaneLogger.sendCarLanesFrame(new byte[] {0, 2, 1, 1});
        LaneLogger.sendCarLanesDist(new int[] {120, 0, 1});
        assertTrue("car_lanes=1: frame and distance for GPM", LaneLogger.carLanesOfferedForTest() == n + 2);
        props();
        System.out.println("PASS: switches from persist.eg.*, on only at 1; the car's lanes go to GPM only with car_lanes.");
    }

    private static void testTrapRepeatUnderDistTraffic() {
        props("persist.eg.ar_hud", "1");
        com.mnsoft.navi.util.NaviConfig.sProjectionRoute = true;
        int[] trap = new int[22];
        trap[8] = 35;
        // From the clock and a minute ahead: the live sender's checks use the clock, so it never
        // finds this trap due while the test runs.
        long base = android.os.SystemClock.uptimeMillis() + 60000L;
        LaneLogger.setLastTrapForTest(trap, base);
        for (long t = base + 600L; t < base + 5000L; t += 600L) {
            LaneLogger.processCarLanesDistForTest(new int[]{300, 3, 0}, t);
        }
        assertTrue("trap not repeated before 5 s", LaneLogger.getTrapSendCountForTest() == 0);
        LaneLogger.processCarLanesDistForTest(new int[]{250, 3, 0}, base + 5000L);
        assertTrue("trap repeated at 5 s despite continuous distance traffic", LaneLogger.getTrapSendCountForTest() == 1);
        props();
        LaneLogger.processCarLanesDistForTest(new int[]{200, 3, 0}, base + 11000L);
        assertTrue("ar_hud turned off: not repeated", LaneLogger.getTrapSendCountForTest() == 1);
        LaneLogger.noteClusterData(1, trap);
        LaneLogger.processCarLanesDistForTest(new int[]{150, 3, 0}, base + 17000L);
        assertTrue("ar_hud off: a new trap frame is not kept for GPM", LaneLogger.getTrapSendCountForTest() == 1);
        com.mnsoft.navi.util.NaviConfig.sProjectionRoute = false;
        LaneLogger.setLastTrapForTest(null, 0);
        System.out.println("PASS: 5 s trap repeat fires even under continuous distance traffic.");
    }

    private static boolean tunnelSends(int want) throws Exception {
        for (int i = 0; i < 300 && LaneLogger.tunnelSendCountForTest() < want; i++) Thread.sleep(10);
        return LaneLogger.tunnelSendCountForTest() == want;
    }

    /**
     * The engine's tunnel state goes to GPM: each change once (not the first "not in a tunnel"),
     * and "in a tunnel" again every 5 s while it lasts; only with night_hold.
     */
    private static void testTunnelToGpm() throws Exception {
        props("persist.eg.night_hold", "1");
        LaneLogger.resetTunnelForTest();
        long up = android.os.SystemClock.uptimeMillis();
        LaneLogger.logTunnelEnterState(0);
        Thread.sleep(50);
        assertTrue("not in a tunnel at start: nothing sent", LaneLogger.tunnelSendCountForTest() == 0);
        LaneLogger.logTunnelEnterState(1);
        assertTrue("into a tunnel: sent once", tunnelSends(1));
        LaneLogger.logTunnelEnterState(1);
        LaneLogger.processCarLanesDistForTest(new int[]{300, 3, 0}, up + 2000L);
        Thread.sleep(50);
        assertTrue("still in it, 2 s on: not sent again", LaneLogger.tunnelSendCountForTest() == 1);
        LaneLogger.processCarLanesDistForTest(new int[]{300, 3, 0}, up + 60000L);
        assertTrue("still in it, 5 s on: repeated", LaneLogger.tunnelSendCountForTest() == 2);
        LaneLogger.logTunnelEnterState(0);
        assertTrue("out of it: sent once", tunnelSends(3));
        LaneLogger.processCarLanesDistForTest(new int[]{300, 3, 0}, up + 120000L);
        Thread.sleep(50);
        assertTrue("out of it: not repeated", LaneLogger.tunnelSendCountForTest() == 3);
        props();
        LaneLogger.logTunnelEnterState(1);
        LaneLogger.processCarLanesDistForTest(new int[]{300, 3, 0}, up + 180000L);
        Thread.sleep(50);
        assertTrue("night_hold off: into a tunnel sends nothing", LaneLogger.tunnelSendCountForTest() == 3);
        LaneLogger.resetTunnelForTest();
        System.out.println("PASS: the tunnel state goes to GPM on each change and every 5 s in one.");
    }

    private static void testAdasForward() throws Exception {
        com.mnsoft.navi.util.NaviConfig.sProjectionRoute = false;
        props("persist.eg.ar_hud", "1");
        com.mnsoft.navi.d.a.sendClusterData(2, null, null, null, null);
        LaneLogger.drainAdasForTest(true);
        LaneLogger.resetAdasForTest();

        // Two POS (posPath=8: off=13 then off=20 -> odo=33), plus POS with posPath=9 (must be ignored),
        // SEG segPath=8 (non-reset), then SEG segPath=0 reset, and STUB (relProb=9, frc=1, fow=5, lanes=2, ang=8).
        byte[] pos13 = new byte[]{0x0d, 0x00, 0x01, 0x40, (byte) 0xc0, 0x49, (byte) 0x90, (byte) 0xad};
        byte[] pos20 = new byte[]{0x14, 0x00, 0x01, 0x40, (byte) 0xc0, 0x49, (byte) 0x90, (byte) 0xad};
        byte[] posOtherPath = new byte[]{0x32, 0x20, 0x01, 0x40, (byte) 0xc0, 0x49, (byte) 0x90, (byte) 0xad};
        byte[] segPath8 = new byte[]{0x00, 0x00, 0x01, 0x00, 0x00, 0x00, 0x00, 0x00};
        byte[] segPath0 = new byte[]{0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00};
        byte[] stubExit = new byte[]{(byte) 0xbd, 0x07, 0x21, 0x49, 0x01, 0x08, 0x25, 0x00};

        // Accumulate odometer even while projectionRoute is false; non-reset SEG does not bump horizonGen
        LaneLogger.tapAdasUnited(0x31, null, null, null, pos13);
        LaneLogger.tapAdasUnited(0x31, null, null, null, posOtherPath);
        LaneLogger.tapAdasUnited(0x32, null, null, null, segPath8);
        LaneLogger.drainAdasForTest(true);
        assertTrue("no packet sent while projectionRoute=false", LaneLogger.adasFwdPacketForTest() == null);

        // Turn projectionRoute on: segPath=8 + stub must keep gen=1 (kills N1 segPath==8 mutant)
        com.mnsoft.navi.util.NaviConfig.sProjectionRoute = true;
        LaneLogger.tapAdasUnited(0x31, null, null, null, pos20);
        LaneLogger.tapAdasUnited(0x32, null, null, null, segPath8);
        LaneLogger.tapAdasUnited(0x33, null, null, null, stubExit);
        LaneLogger.drainAdasForTest(true);
        int[] pkt = LaneLogger.adasFwdPacketForTest();
        assertTrue("segPath=8 keeps initial gen=1 and accumulates POS=8 (13+20=33)",
                pkt != null && pkt[0] == 33 && pkt[1] == 20 && pkt[5] == 1 && pkt[6] == 1);

        // Now send SEG segPath=0 reset + STUB: gen must bump 1 -> 2
        LaneLogger.tapAdasUnited(0x32, null, null, null, segPath0);
        LaneLogger.tapAdasUnited(0x33, null, null, null, stubExit);
        // Non-map types (0x34 PROSHORT) are skipped
        LaneLogger.tapAdasUnited(0x34, null, null, null, pos13);
        assertTrue("fwd only keeps 0x31-0x33 only", LaneLogger.adasCountsForTest()[1] == 8);
        LaneLogger.drainAdasForTest(true);
        pkt = LaneLogger.adasFwdPacketForTest();
        assertTrue("segPath=0 bumps gen=2",
                pkt != null && pkt.length == 14 && pkt[0] == 33 && pkt[1] == 20 && pkt[5] == 2 && pkt[6] == 1);
        assertTrue("fwd decoded stub place/ahead/sub/rp/ang/frcFow/lanes",
                pkt[7] == 1994 && pkt[8] == 1961 && pkt[9] == 9 && pkt[10] == 9 && pkt[11] == 8 && pkt[12] == ((1 << 4) | 5) && pkt[13] == 2);

        // Ring drop bumps horizon generation, resets odometer
        for (int i = 0; i < 260; i++) LaneLogger.tapAdasUnited(0x31, null, null, null, pos13);
        LaneLogger.drainAdasForTest(true);
        pkt = LaneLogger.adasFwdPacketForTest();
        assertTrue("ring drop bumps gen > 2 and restarts odo cleanly", pkt != null && pkt[5] > 2);

        com.mnsoft.navi.util.NaviConfig.sProjectionRoute = false;
        props();
        com.mnsoft.navi.d.a.sendClusterData(2, null, null, null, null);
        LaneLogger.drainAdasForTest(false);
        System.out.println("PASS: ADAS forward decoding, filtering, horizon gen & drop recovery verified.");
    }
}
