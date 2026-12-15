import com.google.android.projection.sink.navigation.LaneLogger;
import com.google.android.projection.sink.navigation.TurnFormat;
import java.io.File;
import java.lang.management.ManagementFactory;
import java.util.Arrays;
import java.util.Map;

/**
 * Work budgets on GPM's hot paths, on the host JVM (run with C1 only, -XX:TieredStopAtLevel=1:
 * no escape analysis or dead-allocation removal, so what the code allocates is what is counted, as
 * on Dalvik):
 * - the lane box rebuild (LaneLogger's refreshBox, on every car lane frame or distance and every
 *   turn frame or smooth tick) through every drive replay span: bytes per call at most
 *   BOX_BYTES_PER_CALL (about twice what it measured), and a generous median time per call;
 * - a junction's verdict once taken (both kinds), and the bar, on their steady paths: no allocation.
 *
 *   java -XX:TieredStopAtLevel=1 PerfBudgetTest test/fixtures
 */
public class PerfBudgetTest {

    /** About twice the measured mean (897 bytes a call through the replay). */
    static final long BOX_BYTES_PER_CALL = 1800;
    /** A smoke ceiling only: the host is far faster than the head unit. */
    static final long BOX_MEDIAN_NS = 2000000;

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

    // The box rebuild's probes (on the replay's one thread)
    static long calls, bytes, startBytes, startNs;
    static final long[] NS = new long[400000];

    public static void main(String[] args) throws Exception {
        // A North American unit, as the drives were recorded: GPM's start() gives TurnFormat
        // GPM's exit rule (the car navigation's exit cards)
        TurnFormat.setExitCards(164);
        // The lane box is behind its switch (aa_lanes); these tests are about it
        LaneLogger.setLaneBoxForTest(Boolean.TRUE);
        System.out.println("Running PerfBudgetTest...");
        BEAN.setThreadAllocatedMemoryEnabled(true);
        File dir = new File(args.length > 0 ? args[0] : "test/fixtures");
        Map<String, DriveReplayTest.Section> sections = DriveReplayTest.load(new File(dir, "drive-replay.tsv"));
        File unitDir = new File(System.getProperty("java.io.tmpdir"), "perf-budget-" + System.nanoTime());
        unitDir.mkdirs();
        java.io.FileOutputStream o = new java.io.FileOutputStream(new File(unitDir, "car-speed-unit-ok"));
        o.write("kmh\n".getBytes("UTF-8"));
        o.close();
        try {
            // The probes' own cost, to take off
            Runnable begin = new Runnable() {
                @Override public void run() { startNs = System.nanoTime(); startBytes = allocated(); }
            };
            Runnable end = new Runnable() {
                @Override public void run() {
                    long b = allocated() - startBytes;
                    long ns = System.nanoTime() - startNs;
                    if (calls < NS.length) NS[(int) calls] = ns;
                    calls++;
                    bytes += b;
                }
            };
            for (int i = 0; i < 20000; i++) { begin.run(); end.run(); }
            calls = 0;
            bytes = 0;
            for (int i = 0; i < 20000; i++) { begin.run(); end.run(); }
            long overhead = bytes;
            check("the probes allocate nothing themselves (" + overhead + " bytes)", overhead == 0);

            // Warm-up: every span once without the probes, then measured
            for (DriveReplayTest.Section s : sections.values()) DriveReplayTest.replay(s, unitDir);
            calls = 0;
            bytes = 0;
            LaneLogger.setBoxProbeForTest(begin, end);
            for (DriveReplayTest.Section s : sections.values()) DriveReplayTest.replay(s, unitDir);
            LaneLogger.setBoxProbeForTest(null, null);
            long n = Math.min(calls, NS.length);
            long[] ns = Arrays.copyOf(NS, (int) n);
            Arrays.sort(ns);
            long median = ns.length == 0 ? 0 : ns[ns.length / 2];
            long p99 = ns.length == 0 ? 0 : ns[(int) Math.min(ns.length - 1, ns.length * 99L / 100)];
            long perCall = calls == 0 ? 0 : bytes / calls;
            System.out.println("  box rebuild: " + calls + " calls through the replay, " + perCall + " bytes a call (ceiling "
                    + BOX_BYTES_PER_CALL + "), median " + median + " ns, 99th percentile " + p99 + " ns, longest " + (ns.length == 0 ? 0 : ns[ns.length - 1]) + " ns");
            check("the box rebuild ran", calls > 1000);
            check("the box rebuild: at most " + BOX_BYTES_PER_CALL + " bytes a call (" + perCall + ")", perCall <= BOX_BYTES_PER_CALL);
            check("the box rebuild: a median under " + BOX_MEDIAN_NS + " ns (" + median + ")", median <= BOX_MEDIAN_NS);

            // A junction's verdict once taken: its steady path
            TurnFormat.setMockNowForTest(5000L);
            LaneLogger.setMockNowForTest(5000L);
            TurnFormat.onStatus(0);
            TurnFormat.onStatus(1);
            LaneLogger.resetLaneDedupe();
            byte[] car = new byte[81];
            car[0] = (byte) 0xf1;
            car[1] = 1;
            car[3] = 0x01;
            car[19] = 0x01;
            LaneLogger.onCarFrameForTest(car);
            LaneLogger.onCarDistForTest(new int[]{300, 3, 0});
            int[] tm = {1000, 7, 1000};
            int v = LaneLogger.junctionVerdictForTest(tm);
            check("a verdict taken (before the turn)", v == LaneLogger.VERDICT_BEFORE);
            for (int i = 0; i < 100000; i++) LaneLogger.junctionVerdictForTest(tm);
            long b0 = allocated();
            int same = 0;
            for (int i = 0; i < 100000; i++) if (LaneLogger.junctionVerdictForTest(tm) == v) same++;
            long vb = allocated() - b0;
            System.out.println("  junctionVerdict, once taken: " + vb + " bytes over 100000 calls");
            check("junctionVerdict once taken: the same verdict", same == 100000);
            check("junctionVerdict once taken: no allocation (" + vb + " bytes over 100000 calls)", vb == 0);

            // The same for an app without lanes (rangeVerdict): its turn 1,000 m on, the junction 91 m on
            TurnFormat.onStatus(1);
            TurnFormat.onNextTurn(4, 2, -1);
            TurnFormat.onNextTurnDistance(1000, 1000, 1);
            int rv = LaneLogger.rangeVerdictForTest();
            int[] tmr = null; // once taken, the verdict is read by the junction and the maneuver's count alone
            check("a range verdict taken (before the turn)", rv == LaneLogger.VERDICT_BEFORE);
            for (int i = 0; i < 100000; i++) LaneLogger.rangeVerdictForTest(tmr);
            b0 = allocated();
            same = 0;
            for (int i = 0; i < 100000; i++) if (LaneLogger.rangeVerdictForTest(tmr) == rv) same++;
            long rb = allocated() - b0;
            System.out.println("  rangeVerdict, once taken: " + rb + " bytes over 100000 calls");
            check("rangeVerdict once taken: the same verdict", same == 100000);
            check("rangeVerdict once taken: no allocation (" + rb + " bytes over 100000 calls)", rb == 0);
            TurnFormat.onStatus(0);

            // The bar: with a span, and on the fixed scale (its settings read at most every 2 s)
            int sum = 0;
            for (int i = 0; i < 100000; i++) sum += TurnFormat.barFor(i % 1800, (i & 1) == 0, (i & 2) == 0, 300) + TurnFormat.barFor(i % 1800, true, false, 0);
            b0 = allocated();
            for (int i = 0; i < 100000; i++) sum += TurnFormat.barFor(i % 1800, (i & 1) == 0, (i & 2) == 0, 300) + TurnFormat.barFor(i % 1800, true, false, 0);
            long bb = allocated() - b0;
            System.out.println("  barFor: " + bb + " bytes over 200000 calls (" + (sum > 0) + ")");
            check("barFor: no allocation (" + bb + " bytes over 200000 calls)", bb == 0);
            TurnFormat.setMockNowForTest(null);
            LaneLogger.setMockNowForTest(null);
            LaneLogger.resetLaneDedupe();
        } finally {
            new File(unitDir, "car-speed-unit-ok").delete();
            unitDir.delete();
        }
        if (failures > 0) {
            System.err.println(failures + " check(s) failed");
            System.exit(1);
        }
        System.out.println("PASS: PerfBudgetTest.");
    }
}
