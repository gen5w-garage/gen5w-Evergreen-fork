import android.os.SystemProperties;
import com.mnsoft.navi.d.LaneLogger;
import java.io.File;
import java.io.FileOutputStream;
import java.nio.file.Files;
import java.nio.file.attribute.PosixFilePermissions;

public class NaviLoggerTest {
    private static File sTmp;

    private static void assertTrue(String msg, boolean cond) {
        if (!cond) {
            System.err.println("FAIL: " + msg);
            System.exit(1);
        }
    }

    private static String read(File f) throws Exception {
        return f.exists() ? new String(Files.readAllBytes(f.toPath()), "UTF-8") : "";
    }

    private static void props(String... kv) {
        SystemProperties.clearForTest();
        for (int i = 0; i < kv.length; i += 2) SystemProperties.setForTest(kv[i], kv[i + 1]);
        LaneLogger.resetSwitchCachesForTest();
    }

    public static void main(String[] args) throws Exception {
        System.out.println("Running NaviLoggerTest...");
        sTmp = File.createTempFile("hudtest", "");
        sTmp.delete();
        sTmp.mkdirs();
        File logs = new File(sTmp, "files/evergreen");
        LaneLogger.setLogDirForTest(logs);
        try {
            testAllOff();
            testCompassAfterRoute();
            testSwitches();
            testTrapRepeatUnderDistTraffic();
            testTunnelToGpm();
            testLogs(logs);
            testAdasTap(logs);
            testAdasForward(logs);
        } finally {
            props();
            LaneLogger.setAdasForTest(false);
            LaneLogger.setAdasFwdForTest(false);
            LaneLogger.resetAdasForTest();
            for (File f : logs.listFiles()) f.delete();
            logs.delete();
            new File(sTmp, "files").delete();
            for (File f : sTmp.listFiles()) f.delete();
            sTmp.delete();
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
        LaneLogger.logDroppedLane(new byte[] {0, 2, 1, 1});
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
        props("persist.eg.tbt_log", "1");
        assertTrue("tbt_log=1: logging", LaneLogger.isEnabled());
        props("persist.eg.tbt_log", "0");
        assertTrue("tbt_log=0: not logging", !LaneLogger.isEnabled());
        props();
        assertTrue("nothing set: not logging", !LaneLogger.isEnabled());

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
     * with or without the log, and "in a tunnel" again every 5 s while it lasts; only with night_hold.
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

    /**
     * The driver-assist map feed's tap: off until debug.eg.adas_log is 1; then each message is
     * copied into the ring (the bytes, else the ints; doubles and strings only counted), the
     * arguments untouched, at most ADAS_SLOT_BYTES of it, a full ring counted as dropped, nothing
     * thrown; the logger thread writes it to its own file in hex, a type's repeat counted.
     */
    private static void testAdasTap(File logs) throws Exception {
        File adas = new File(logs, "evergreen_adas_navi.log");
        props();
        LaneLogger.drainAdasForTest(true); // the logger thread leaves the ring to the test
        LaneLogger.resetAdasForTest();
        byte[] stub = {0x33, 0x01, 0x02, (byte) 0xff, 0x10, 0x00, 0x7f, (byte) 0x80};
        byte[] stubCopy = stub.clone();
        int[] ints = {0x17eb, 1, -2};
        int[] intsCopy = ints.clone();
        double[] doubles = {37.5, -122.25};
        String[] strings = {"Main Street"};

        // Off (nothing set): nothing kept
        LaneLogger.tapAdasUnited(0x33, null, null, null, stub);
        LaneLogger.tapAdasParser(stub, 0x6a);
        assertTrue("off: nothing in the ring", LaneLogger.adasCountsForTest()[1] == 0);
        props("debug.eg.adas_log", "0");
        LaneLogger.isEnabled();
        LaneLogger.tapAdasUnited(0x33, null, null, null, stub);
        assertTrue("debug.eg.adas_log=0: nothing in the ring", LaneLogger.adasCountsForTest()[1] == 0);

        // On: copied, the arguments untouched
        props("debug.eg.adas_log", "1");
        LaneLogger.isEnabled();
        LaneLogger.tapAdasUnited(0x33, null, null, null, stub);
        LaneLogger.tapAdasUnited(0x17eb, ints, null, null, null);
        LaneLogger.tapAdas20(0x17d5, ints, doubles, strings);
        LaneLogger.tapAdasParser(stub, 0x6a);
        assertTrue("on: four messages in the ring", LaneLogger.adasCountsForTest()[0] == 4);
        assertTrue("the bytes untouched", java.util.Arrays.equals(stub, stubCopy));
        assertTrue("the ints untouched", java.util.Arrays.equals(ints, intsCopy));
        assertTrue("the doubles and strings untouched", doubles[0] == 37.5 && doubles[1] == -122.25 && "Main Street".equals(strings[0]));
        stub[0] = 0x00; // the caller reuses its buffer: the ring holds its own copy

        // The cap before the copy: 100 bytes, 64 kept, the length 100
        byte[] big = new byte[100];
        for (int i = 0; i < big.length; i++) big[i] = (byte) i;
        LaneLogger.tapAdasUnited(0x34, null, null, null, big);
        assertTrue("a long message cut at the slot's size", LaneLogger.adasCountsForTest()[3] == 1);

        // Nothing thrown: null and empty arguments
        LaneLogger.tapAdasUnited(0x35, null, null, null, null);
        LaneLogger.tapAdasParser(new byte[0], 0x6b);
        LaneLogger.tapAdas20(0x17d4, null, null, null);
        assertTrue("null and empty arguments: kept as such", LaneLogger.adasCountsForTest()[0] == 8);

        // Repeats: the same message of a type again is counted, not written; a different one is
        LaneLogger.tapAdasParser(new byte[]{1, 2, 3}, 0x6c);
        LaneLogger.tapAdasParser(new byte[]{1, 2, 3}, 0x6c);
        LaneLogger.tapAdasParser(new byte[]{1, 2, 3}, 0x6c);
        LaneLogger.tapAdasParser(new byte[]{1, 2, 4}, 0x6c);
        LaneLogger.drainAdasForTest(true);
        assertTrue("drained: the ring empty", LaneLogger.adasCountsForTest()[0] == 0);
        String text = read(adas);
        assertTrue("its own file, with the header", text.contains("\theader\tEvergreenNaviLogger"));
        assertTrue("bytes in hex, from the copy made at the call", text.contains("\tadas-rx\t1\t51\t8\tb\t330102ff10007f80\n"));
        assertTrue("ints as 4 bytes each", text.contains("\tadas-rx\t1\t6123\t12\ti\t000017eb00000001fffffffe\n"));
        assertTrue("doubles and strings only counted", text.contains("\tadas-rx\t2\t6101\t12\ti\t000017eb00000001fffffffe\t<2 values>\t<1 strings>\n")
                && !text.contains("37.5") && !text.contains("Main"));
        assertTrue("the parser's bytes", text.contains("\tadas-rx\t3\t106\t8\tb\t330102ff10007f80\n"));
        StringBuilder first64 = new StringBuilder();
        for (int i = 0; i < 64; i++) first64.append(String.format("%02x", i));
        assertTrue("cut: its length 100, its first 64 bytes", text.contains("\tadas-rx\t1\t52\t100\tb\t" + first64 + "\n"));
        assertTrue("null: length 0", text.contains("\tadas-rx\t1\t53\t0\tb\t\n") && text.contains("\tadas-rx\t3\t107\t0\tb\t\n"));
        assertTrue("a repeat counted, not written", text.split("\tadas-rx\t3\t108\t3\tb\t010203").length == 2
                && text.contains("\tadas-rx\t3\t108\t3\tb\t010204\tprev-repeats=2\n"));
        assertTrue("a stat line", text.contains("\tadas-stat\tseen=12\tlogged=10\trepeats=2\tdropped=0\tcut=1\tring-max=12\tput-ns="));
        java.util.regex.Matcher pm = java.util.regex.Pattern.compile("\tput-ns=(\\d+)\tput-ns-max=(\\d+)\n").matcher(text);
        assertTrue("the stat line: adasPut's time on its callers' threads, in all and the longest",
                pm.find() && Long.parseLong(pm.group(1)) > 0 && Long.parseLong(pm.group(2)) > 0
                && Long.parseLong(pm.group(2)) <= Long.parseLong(pm.group(1)));

        // A full ring: the rest dropped and counted, nothing thrown
        LaneLogger.resetAdasForTest();
        for (int i = 0; i < 300; i++) LaneLogger.tapAdasParser(new byte[]{(byte) i}, 0x6d);
        long[] c = LaneLogger.adasCountsForTest();
        assertTrue("a full ring: 256 kept, 44 dropped", c[0] == 256 && c[1] == 300 && c[2] == 44);
        LaneLogger.drainAdasForTest(true);
        assertTrue("drained after a full ring", LaneLogger.adasCountsForTest()[0] == 0);

        // Off by the logger thread's own pass: the switch read again and the file closed, no hook needed
        LaneLogger.tapAdasParser(new byte[]{9}, 0x6e);
        LaneLogger.drainAdasForTest(true);
        boolean[] st = LaneLogger.adasStateForTest();
        assertTrue("on: the file open", st[0] && st[1]);
        SystemProperties.setForTest("debug.eg.adas_log", "0");
        LaneLogger.resetSwitchCachesForTest(); // as if 2 s had passed
        LaneLogger.adasTickForTest();
        st = LaneLogger.adasStateForTest();
        assertTrue("debug.eg.adas_log=0, the logger thread's pass alone: off, the file closed", !st[0] && !st[1]);
        LaneLogger.tapAdasParser(new byte[]{9}, 0x6e);
        assertTrue("... and nothing more kept", LaneLogger.adasCountsForTest()[0] == 0);

        // Off again: nothing more kept
        props("debug.eg.adas_log", "");
        LaneLogger.resetSwitchCachesForTest();
        LaneLogger.setAdasForTest(false);
        LaneLogger.resetAdasForTest();
        LaneLogger.tapAdasParser(stub, 0x6a);
        assertTrue("off again: nothing in the ring", LaneLogger.adasCountsForTest()[1] == 0);
        LaneLogger.drainAdasForTest(false);
        System.out.println("PASS: the driver-assist map feed tap: off by default, a copy into the ring, cap, drops, repeats, its own file.");
    }

    private static void testAdasForward(File logs) throws Exception {
        com.mnsoft.navi.util.NaviConfig.sProjectionRoute = false;
        props("persist.eg.ar_hud", "1", "persist.eg.tbt_log", "1");
        LaneLogger.isEnabled();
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
        // Non-map types (0x34 PROSHORT) and tapAdas20/Parser are skipped when only forwarding is on (no log file created)
        LaneLogger.tapAdasUnited(0x34, null, null, null, pos13);
        LaneLogger.tapAdas20(0x17d5, new int[]{1}, null, null);
        LaneLogger.tapAdasParser(pos13, 0x6a);
        assertTrue("fwd only keeps 0x31-0x33 only", LaneLogger.adasCountsForTest()[1] == 8);
        LaneLogger.drainAdasForTest(true);
        pkt = LaneLogger.adasFwdPacketForTest();
        assertTrue("segPath=0 bumps gen=2",
                pkt != null && pkt.length == 14 && pkt[0] == 33 && pkt[1] == 20 && pkt[5] == 2 && pkt[6] == 1);
        assertTrue("fwd decoded stub place/ahead/sub/rp/ang/frcFow/lanes",
                pkt[7] == 1994 && pkt[8] == 1961 && pkt[9] == 9 && pkt[10] == 9 && pkt[11] == 8 && pkt[12] == ((1 << 4) | 5) && pkt[13] == 2);
        assertTrue("fwd without debug.eg.adas_log opens no file", !LaneLogger.adasStateForTest()[0]);

        // Ring drop bumps horizon generation, resets odometer, and logs adas-drop to navi log
        for (int i = 0; i < 260; i++) LaneLogger.tapAdasUnited(0x31, null, null, null, pos13);
        LaneLogger.drainAdasForTest(true);
        pkt = LaneLogger.adasFwdPacketForTest();
        assertTrue("ring drop bumps gen > 2 and restarts odo cleanly", pkt != null && pkt[5] > 2);
        Thread.sleep(2500);
        String tbtText = read(new File(logs, "evergreen_tbt_navi.log"));
        assertTrue("ring drop logged as adas-drop", tbtText.contains("\tadas-drop\tdropped="));

        com.mnsoft.navi.util.NaviConfig.sProjectionRoute = false;
        props();
        LaneLogger.isEnabled();
        LaneLogger.drainAdasForTest(false);
        System.out.println("PASS: ADAS forward decoding, filtering, horizon gen & drop recovery verified.");
    }

    private static void testLogs(File logs) throws Exception {
        File log = new File(logs, "evergreen_tbt_navi.log");
        props("persist.eg.tbt_log", "1");
        byte[] text3 = "Elm".getBytes("UTF-8");
        LaneLogger.logSendClusterData(6123, new int[] {1, 2}, new double[] {37.5, -122.25}, new String[] {"Main Street", null, ""}, null);
        LaneLogger.logSendClusterData(6124, new int[] {4}, null, null, text3);
        LaneLogger.logNaviMessageB(6118, new int[] {3}, new double[] {37.5}, new String[] {"Home"});
        LaneLogger.logSendClusterParser(text3, 0x10);
        LaneLogger.logSendClusterParser(null, 0x11);
        Thread.sleep(2500);
        String text = read(log);
        assertTrue("log: in the app's files folder, with its header", text.contains("\theader\tEvergreenNaviLogger"));
        assertTrue("log: folder is 0700",
                "rwx------".equals(PosixFilePermissions.toString(Files.getPosixFilePermissions(logs.toPath()))));
        assertTrue("log: numbers as they are, each string and the positions as their length",
                text.contains("\tsendClusterData\t6123\tfwd\t[1,2]\t<2 values>\t[<11 chars>,,]\tnull\n"));
        assertTrue("log: the byte payload as its length", text.contains("\tsendClusterData\t6124\tfwd\t[4]\tnull\tnull\t<3 bytes>\n"));
        assertTrue("log: message strings and positions as their length", text.contains("\tnavi-msgB\t6118\tfwd\t[3]\t<1 values>\t[<4 chars>]\n"));
        assertTrue("log: a parser frame as its length", text.contains("\tnavi-parser\t16\tfwd\t3\t<3 bytes>\n")
                && text.contains("\tnavi-parser\t17\tfwd\t0\tnull\n"));
        // (each line starts with millisecond times, so the longitude is looked for with its decimals)
        assertTrue("log: no name, position or payload in it", !text.contains("Main") && !text.contains("Home")
                && !text.contains("37.5") && !text.contains("122.25") && !text.contains("456c6d"));

        props("persist.eg.tbt_log", "1", "persist.eg.detailed_logs", "1");
        LaneLogger.logNaviMessageB(6118, new int[] {3}, new double[] {37.5}, new String[] {"Home"});
        LaneLogger.logSendClusterData(6124, new int[] {4}, null, null, text3);
        LaneLogger.logSendClusterParser(text3, 0x10);
        Thread.sleep(2500);
        text = read(log);
        assertTrue("detailed_logs=1: names and positions as they are", text.contains("\tnavi-msgB\t6118\tfwd\t[3]\t[37.5]\t[Home]\n"));
        assertTrue("detailed_logs=1: payloads in hex", text.contains("\tsendClusterData\t6124\tfwd\t[4]\tnull\tnull\t456c6d\n")
                && text.contains("\tnavi-parser\t16\tfwd\t3\t456c6d\n"));

        props("persist.eg.tbt_log", "1");
        log.delete();
        Thread.sleep(2500);
        LaneLogger.logNaviMessageB(6119, null, null, null);
        Thread.sleep(2500);
        text = read(log);
        assertTrue("removed while open: a new log, with its header", text.contains("\theader\t")
                && text.contains("\tnavi-msgB\t6119\t") && !text.contains("\tnavi-msgB\t6118\t"));
        System.out.println("PASS: logs in the app's own folder; names, positions and text payloads only with detailed_logs.");
    }
}
