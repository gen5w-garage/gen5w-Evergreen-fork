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
            testTunnelToGpm();
        } finally {
            props();
        }
        System.out.println("PASS: NaviLoggerTest.");
    }

    /**
     * Every switch unset: the hooks the navigation app calls send nothing to GPM (the tunnel
     * state) and don't start its sender, and the lane frame
     * dropped under phone guidance stays dropped (patch_smali_test.py).
     */
    private static void testAllOff() throws Exception {
        props();
        LaneLogger.resetTunnelForTest();
        LaneLogger.logTunnelEnterState(1);
        LaneLogger.processCarLanesDistForTest(null, android.os.SystemClock.uptimeMillis() + 60000L);
        Thread.sleep(50);
        assertTrue("every switch off: no tunnel state for GPM", LaneLogger.tunnelSendCountForTest() == 0);
        assertTrue("every switch off: GPM's sender not started", !LaneLogger.carLanesSenderStartedForTest());
        System.out.println("PASS: every switch off: nothing goes to GPM, its sender doesn't start.");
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
}
