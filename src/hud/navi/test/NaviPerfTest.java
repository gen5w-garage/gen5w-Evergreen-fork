import com.mnsoft.navi.d.LaneLogger;
import java.lang.management.ManagementFactory;

/**
 * The driver-assist feed's tap on the navigation engine's callback threads, on the host JVM (run
 * with C1 only, -XX:TieredStopAtLevel=1: no escape analysis or dead-allocation removal, so what the
 * code allocates is what is counted, as on Dalvik): no
 * allocation over 100,000 calls with its switch on (the ring filling, then full and dropping)
 * and off.
 *
 *   java -XX:TieredStopAtLevel=1 NaviPerfTest
 */
public class NaviPerfTest {

    static final com.sun.management.ThreadMXBean BEAN = (com.sun.management.ThreadMXBean) ManagementFactory.getThreadMXBean();

    private static void assertTrue(String msg, boolean cond) {
        if (!cond) {
            System.err.println("FAIL: " + msg);
            System.exit(1);
        }
    }

    /** 100,000 calls of each tap in batches of 1,000, the ring drained (not counted) before each: the bytes the taps allocated. */
    static long taps(byte[] bytes, int[] ints, double[] doubles, String[] strings) {
        long total = 0;
        for (int batch = 0; batch < 100; batch++) {
            LaneLogger.resetAdasForTest();
            long b0 = BEAN.getCurrentThreadAllocatedBytes();
            for (int i = 0; i < 1000; i++) {
                switch (i % 3) {
                    case 0: LaneLogger.tapAdasUnited(0x33, null, null, null, bytes); break;
                    case 1: LaneLogger.tapAdas20(0x17d5, ints, doubles, strings); break;
                    default: LaneLogger.tapAdasParser(bytes, 0x6a); break;
                }
            }
            total += BEAN.getCurrentThreadAllocatedBytes() - b0;
        }
        return total;
    }

    public static void main(String[] args) throws Exception {
        System.out.println("Running NaviPerfTest...");
        BEAN.setThreadAllocatedMemoryEnabled(true);
        byte[] bytes = new byte[100]; // longer than a slot: cut too
        int[] ints = {1, 2, 3, 4, 5, 6, 7, 8};
        double[] doubles = {1.0, 2.0};
        String[] strings = {"x"};
        LaneLogger.drainAdasForTest(true); // the logger thread leaves the ring alone
        LaneLogger.setAdasForTest(true);
        for (int i = 0; i < 5; i++) taps(bytes, ints, doubles, strings); // warm-up (class loading, the JIT)
        long on = taps(bytes, ints, doubles, strings);
        long[] c = LaneLogger.adasCountsForTest();
        System.out.println("  switch on: " + on + " bytes over 100000 calls (the ring full and dropping in each batch: last batch " + c[1] + " seen, " + c[2] + " dropped)");
        assertTrue("switch on: the ring filled and then dropped", c[0] == 256 && c[2] == 1000 - 256);
        assertTrue("switch on: no allocation on the caller's thread (" + on + " bytes over 100000 calls)", on == 0);
        LaneLogger.setAdasForTest(false);
        LaneLogger.resetAdasForTest();
        for (int i = 0; i < 5; i++) taps(bytes, ints, doubles, strings);
        long off = taps(bytes, ints, doubles, strings);
        System.out.println("  switch off: " + off + " bytes over 100000 calls");
        assertTrue("switch off: nothing kept", LaneLogger.adasCountsForTest()[1] == 0);
        assertTrue("switch off: no allocation (" + off + " bytes over 100000 calls)", off == 0);
        LaneLogger.drainAdasForTest(false);
        System.out.println("PASS: NaviPerfTest.");
    }
}
