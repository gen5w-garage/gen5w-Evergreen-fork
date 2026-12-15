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

    /** 100,000 calls of the tap in batches of 1,000, the ring drained (not counted) before each: the bytes the taps allocated. */
    static long taps(byte[] bytes) {
        long total = 0;
        for (int batch = 0; batch < 100; batch++) {
            LaneLogger.resetAdasForTest();
            long b0 = BEAN.getCurrentThreadAllocatedBytes();
            for (int i = 0; i < 1000; i++) {
                LaneLogger.tapAdasUnited(0x33, null, null, null, bytes);
            }
            total += BEAN.getCurrentThreadAllocatedBytes() - b0;
        }
        return total;
    }

    public static void main(String[] args) throws Exception {
        System.out.println("Running NaviPerfTest...");
        BEAN.setThreadAllocatedMemoryEnabled(true);
        byte[] bytes = new byte[100]; // longer than a slot: cut too
        LaneLogger.drainAdasForTest(true); // the logger thread leaves the ring alone
        LaneLogger.setAdasFwdForTest(true);
        for (int i = 0; i < 5; i++) taps(bytes); // warm-up (class loading, the JIT)
        long on = taps(bytes);
        long[] c = LaneLogger.adasCountsForTest();
        System.out.println("  switch on: " + on + " bytes over 100000 calls (the ring full and dropping in each batch: last batch " + c[1] + " seen, " + c[2] + " dropped)");
        assertTrue("switch on: the ring filled and then dropped", c[0] == 256 && c[2] == 1000 - 256);
        assertTrue("switch on: no allocation on the caller's thread (" + on + " bytes over 100000 calls)", on == 0);
        LaneLogger.setAdasFwdForTest(false);
        LaneLogger.resetAdasForTest();
        for (int i = 0; i < 5; i++) taps(bytes);
        long off = taps(bytes);
        System.out.println("  switch off: " + off + " bytes over 100000 calls");
        assertTrue("switch off: nothing kept", LaneLogger.adasCountsForTest()[1] == 0);
        assertTrue("switch off: no allocation (" + off + " bytes over 100000 calls)", off == 0);
        LaneLogger.drainAdasForTest(false);
        System.out.println("PASS: NaviPerfTest.");
    }
}
