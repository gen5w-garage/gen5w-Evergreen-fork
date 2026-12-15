package com.google.android.projection.sink.navigation;

import android.os.SystemProperties;

/** The connection timing: GPM's own values unless persist.eg.aa_link is exactly 1. */
public class AaLinkTest {
    private static int sPassed;

    private static void check(String msg, boolean cond) {
        if (!cond) {
            System.err.println("FAIL: " + msg);
            System.exit(1);
        }
        sPassed++;
    }

    /** GPM's values in the stock build, and two others to show they pass through as they are. */
    private static final long[] PINGS = {3000, 0, 12345};
    private static final int[] RETRIES = {3000, 0, 777};
    private static final int[] FRAMES = {4, 1, 9};

    private static void allStock(String state) {
        for (long p : PINGS) check(state + ": ping timeout " + p + " kept", AaLink.pingTimeoutMs(p) == p);
        for (int r : RETRIES) check(state + ": retry wait " + r + " kept", AaLink.retryMs(r) == r);
        for (int f : FRAMES) check(state + ": frames " + f + " kept", AaLink.maxUnackedFrames(f) == f);
    }

    public static void main(String[] args) {
        SystemProperties.clearForTest();
        allStock("unset");
        for (String v : new String[] {"", "0", "2", "true", "on", "yes", "01", "1x"}) {
            SystemProperties.setForTest("persist.eg.aa_link", v);
            allStock("aa_link='" + v + "'");
        }
        // Another switch on doesn't turn this one on.
        SystemProperties.clearForTest();
        for (String s : new String[] {"ar_hud", "aa_lanes", "car_lanes", "night_hold", "aa_resume", "tbt_log", "detailed_logs"}) {
            SystemProperties.setForTest("persist.eg." + s, "1");
        }
        allStock("every other switch on");

        SystemProperties.clearForTest();
        SystemProperties.setForTest("persist.eg.aa_link", "1");
        for (long p : PINGS) check("on: ping timeout 8 s", AaLink.pingTimeoutMs(p) == 8000);
        for (int r : RETRIES) check("on: retry after 1 s", AaLink.retryMs(r) == 1000);
        for (int f : FRAMES) check("on: 6 frames", AaLink.maxUnackedFrames(f) == 6);
        // A value with spaces around it reads as the property's trimmed value, as on the car.
        SystemProperties.setForTest("persist.eg.aa_link", " 1 ");
        check("on with spaces: ping timeout 8 s", AaLink.pingTimeoutMs(3000) == 8000);

        // Turned off again: GPM's own at the next read (the next session, the next error).
        SystemProperties.setForTest("persist.eg.aa_link", "0");
        allStock("turned off again");

        SystemProperties.clearForTest();
        System.out.println("AaLinkTest: " + sPassed + " checks passed");
    }
}
