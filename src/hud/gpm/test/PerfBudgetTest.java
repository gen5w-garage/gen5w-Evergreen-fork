import com.google.android.projection.sink.navigation.TurnFormat;
import java.lang.management.ManagementFactory;

/**
 * Work budgets on GPM's hot paths, on the host JVM (run with C1 only, -XX:TieredStopAtLevel=1:
 * no escape analysis or dead-allocation removal, so what the code allocates is what is counted, as
 * on Dalvik):
 * - the bar, on its steady path: no allocation.
 *
 *   java -XX:TieredStopAtLevel=1 PerfBudgetTest
 */
public class PerfBudgetTest {

    private static int failures = 0;

    private static void check(String msg, boolean cond) {
        if (!cond) {
            System.err.println("FAIL: " + msg);
            failures++;
        }
    }

    static final com.sun.management.ThreadMXBean BEAN = (com.sun.management.ThreadMXBean) ManagementFactory.getThreadMXBean();

    static long allocated() {
        return BEAN.getCurrentThreadAllocatedBytes();
    }

    public static void main(String[] args) throws Exception {
        System.out.println("Running PerfBudgetTest...");
        BEAN.setThreadAllocatedMemoryEnabled(true);
        // The bar: with a span, and on the fixed scale (its settings read at most every 2 s)
        int sum = 0;
        for (int i = 0; i < 100000; i++) sum += TurnFormat.barFor(i % 1800, (i & 1) == 0, (i & 2) == 0, 300) + TurnFormat.barFor(i % 1800, true, false, 0);
        long b0 = allocated();
        for (int i = 0; i < 100000; i++) sum += TurnFormat.barFor(i % 1800, (i & 1) == 0, (i & 2) == 0, 300) + TurnFormat.barFor(i % 1800, true, false, 0);
        long bb = allocated() - b0;
        System.out.println("  barFor: " + bb + " bytes over 200000 calls (" + (sum > 0) + ")");
        check("barFor: no allocation (" + bb + " bytes over 200000 calls)", bb == 0);
        if (failures > 0) {
            System.err.println(failures + " check(s) failed");
            System.exit(1);
        }
        System.out.println("PASS: PerfBudgetTest.");
    }
}
