package android.os;

public final class SystemClock {
    private SystemClock() {}

    private static long sUptimeForTest = -1;

    /** For tests: uptimeMillis() returns this from now on; -1 for the wall clock again. */
    public static void setUptimeForTest(long ms) {
        sUptimeForTest = ms;
    }

    public static long uptimeMillis() {
        return sUptimeForTest >= 0 ? sUptimeForTest : System.currentTimeMillis();
    }

    public static long elapsedRealtime() {
        return System.currentTimeMillis();
    }
}
