import android.os.SystemProperties;
import com.google.android.projection.sink.navigation.LaneLogger;

public class LaneLoggerTest {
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

    private static void assertEquals(String msg, String expected, String actual) {
        if (expected == null ? actual != null : !expected.equals(actual)) {
            System.err.println("FAIL: " + msg + " expected [" + expected + "] got [" + actual + "]");
            System.exit(1);
        }
    }

    private static void props(String... kv) {
        SystemProperties.clearForTest();
        for (int i = 0; i < kv.length; i += 2) SystemProperties.setForTest(kv[i], kv[i + 1]);
        LaneLogger.resetSwitchCachesForTest();
    }

    /** The switch is read at its first use, also in GPM's first 2 s after boot: unset is off. */
    private static void testNightHoldFirstRead() {
        try {
            props("persist.eg.night_hold", "1");
            assertTrue("night_hold 1: on", LaneLogger.isNightHoldEnabled());
            android.os.SystemClock.setUptimeForTest(1000L);
            props();
            assertTrue("night_hold unset, 1 s after boot: off", !LaneLogger.isNightHoldEnabled());
        } finally {
            android.os.SystemClock.setUptimeForTest(-1L);
        }
    }

    public static void main(String[] args) throws Exception {
        System.out.println("Running LaneLoggerTest...");
        try {
            testNightHoldFirstRead();
            testNightHold();
            testNightTickWithoutSession();
            testDensity();
        } finally {
            props();
        }
        System.out.println("PASS: LaneLoggerTest.");
    }


    /** GPM's driving sensors as the held night needs them: setNightMode from the car's light, and the send to the phone. */
    public static class FakeSensorsBase {
        public int sent, sentType;

        protected final void v(int type) {
            sent++;
            sentType = type;
        }
    }

    public static class FakeSensors extends FakeSensorsBase {
        public boolean illuminate = true, night;

        public final void setNightMode(int dim) {
            boolean raw = (dim == 0 || dim == 3) ? !illuminate : dim == 2;
            night = LaneLogger.nightFor(this, dim, raw);
        }


        /** The car's light at time t, as its listener hands it on. */
        void light(long t, boolean on) {
            LaneLogger.setMockNowForTest(t);
            illuminate = on;
            setNightMode(0);
        }
    }

    /** One re-check a second from 'from' to 'to', as the handler runs them. */
    private static void ticks(long from, long to) {
        for (long t = from; t <= to; t += 1000L) {
            LaneLogger.setMockNowForTest(t);
            LaneLogger.nightTickForTest();
        }
    }

    private static FakeSensors daySensors(long t) {
        LaneLogger.resetNightForTest();
        FakeSensors s = new FakeSensors();
        s.light(t, true);
        return s;
    }

    private static void theme(int mode, int night) {
        LaneLogger.setThemeForTest(new int[]{mode, night});
    }

    /** Sensors at day in a session (the re-check needs one), the car's theme as given. */
    private static FakeSensors themeSensors(long t, int mode, int night) {
        FakeSensors s = daySensors(t);
        LaneLogger.setInSessionForTest(Boolean.TRUE);
        theme(mode, night);
        return s;
    }

    /**
     * With the car's theme following hours or the sun, the night GPM reports to the phone
     * is the car's system night mode, at once and whatever the light sensor
     * says; a configuration change in a session sets it again and sends it if it changed. A fixed
     * theme, or one that can't be read: the light sensor and the hold.
     */
    private static void testNightTheme() throws Exception {
        props("persist.eg.night_hold", "1");
        final int SUN = LaneLogger.THEME_SUNRISE_SUNSET, HOURS = LaneLogger.THEME_SCHEDULED;
        final int DAY = LaneLogger.SYSTEM_DAY, NIGHT = LaneLogger.SYSTEM_NIGHT;

        // A morning drive after the car's sunrise: the phone stays day through a tunnel and the dark
        FakeSensors s = themeSensors(9600000L, SUN, DAY);
        LaneLogger.onTunnelState(true, 9600500L);
        s.light(9601000L, false);
        assertTrue("theme day, the light dark: the phone day", !s.night && s.sent == 0);
        assertEquals("theme day, the light dark: the lane colours day", 0, LaneLogger.nightForTest());
        LaneLogger.onTunnelState(false, 9640000L);
        ticks(9602000L, 9700000L);
        assertTrue("theme day: the phone day however long the dark lasts", !s.night && s.sent == 0);
        assertEquals("theme day: the lane colours day however long the dark lasts", 0, LaneLogger.nightForTest());

        // Sunset by the theme: a configuration change in a session, night set again and sent once
        s = themeSensors(9700500L, SUN, DAY);
        theme(SUN, NIGHT);
        LaneLogger.setMockNowForTest(9701000L);
        LaneLogger.nightRecheck();
        assertTrue("sunset: night, sent once as the night-mode sensor", s.night && s.sent == 1 && s.sentType == 10);
        assertEquals("sunset, the light still bright: the lane colours night", 1, LaneLogger.nightForTest());
        s.light(9702000L, true);
        assertTrue("theme night, the light bright: night", s.night);
        LaneLogger.nightRecheck();
        assertTrue("a configuration change that changes nothing: nothing sent", s.sent == 1);

        // Sunrise by the theme, the light bright: day, sent
        theme(SUN, DAY);
        LaneLogger.nightRecheck();
        assertTrue("sunrise: day, sent", !s.night && s.sent == 2);
        assertEquals("sunrise: the lane colours day", 0, LaneLogger.nightForTest());

        // Scheduled hours: the same
        theme(HOURS, NIGHT);
        LaneLogger.nightRecheck();
        assertTrue("scheduled hours, night: night, sent", s.night && s.sent == 3);
        theme(HOURS, DAY);
        s.light(9710000L, false);
        assertTrue("scheduled hours, day, the light dark: day", !s.night);

        // No session: a configuration change leaves the last session's sensors alone
        s = themeSensors(9750000L, SUN, DAY);
        LaneLogger.setInSessionForTest(Boolean.FALSE);
        theme(SUN, NIGHT);
        LaneLogger.nightRecheck();
        assertTrue("no session: nothing set or sent", !s.night && s.sent == 0);
        s.light(9751000L, true);
        assertTrue("no session, then the sensors' own call: the theme's night", s.night);

        // A fixed theme (always light, always dark): the light sensor and the hold, as before
        for (int fixed : new int[]{0, 1}) {
            s = themeSensors(9800000L + fixed * 100000L, fixed, fixed == 1 ? NIGHT : DAY);
            long t = 9801000L + fixed * 100000L;
            s.light(t, false);
            assertTrue("fixed theme " + fixed + ", the light dark: day at first (shade)", !s.night);
            ticks(t + 1000L, t + 15000L);
            assertTrue("fixed theme " + fixed + ", the light dark: night after 15 s", s.night);
            s.light(t + 20000L, true);
            assertTrue("fixed theme " + fixed + ", the light bright: day", !s.night);
        }

        // A night mode that can't be read (the system's automatic, 0): the light sensor
        s = themeSensors(10000000L, SUN, 0);
        s.light(10001000L, false);
        assertTrue("night mode unknown, the light dark: day at first (shade)", !s.night);
        ticks(10002000L, 10016000L);
        assertTrue("night mode unknown, the light dark: night after 15 s", s.night);

        // From the hold to the theme: a withheld night ends with the theme's day
        s = daySensors(10100000L);
        LaneLogger.setInSessionForTest(Boolean.TRUE);
        s.light(10101000L, false);
        theme(SUN, DAY);
        LaneLogger.nightRecheck();
        ticks(10102000L, 10130000L);
        assertTrue("withheld, then the theme: day, nothing sent", !s.night && s.sent == 0);
        assertEquals("withheld, then the theme: the lane colours day", 0, LaneLogger.nightForTest());

        // Night or day chosen by hand: as chosen, whatever the theme
        s = themeSensors(10200000L, SUN, NIGHT);
        LaneLogger.setMockNowForTest(10201000L);
        s.setNightMode(1);
        assertTrue("day by hand at night: day", !s.night);
        LaneLogger.nightRecheck();
        assertTrue("day by hand: a configuration change keeps it", !s.night && s.sent == 0);
        theme(SUN, DAY);
        s.setNightMode(2);
        assertTrue("night by hand by day: night", s.night);

        // night_hold off: the light sensor as before, and no re-check
        props("persist.eg.night_hold", "0");
        s = themeSensors(10300000L, SUN, DAY);
        s.light(10301000L, false);
        assertTrue("switched off, theme day, the light dark: night at once", s.night);
        theme(SUN, NIGHT);
        s.light(10302000L, true);
        LaneLogger.nightRecheck();
        assertTrue("switched off: the light's day, and nothing sent", !s.night && s.sent == 0);
        props("persist.eg.night_hold", "1");
        LaneLogger.resetNightForTest();
    }


    /** Dusk held as in testNightHold, but the session has ended: the tick sends nothing to it. */
    private static void testNightTickWithoutSession() throws Exception {
        System.out.println("Testing that a held night isn't sent once the session has ended...");
        props("persist.eg.night_hold", "1");
        FakeSensors s = daySensors(1700000L);
        LaneLogger.setInSessionForTest(Boolean.FALSE);
        s.light(4000000L, false);
        ticks(4001000L, 4030000L);
        assertEquals("no session: nothing sent to it", 0, s.sent);
        LaneLogger.setInSessionForTest(null);
        System.out.println("PASS: no session, no held night sent.");
    }
    /**
     * The phone's night follows the cluster's theme: not the dark of a tunnel
     * or of shade, but a night that lasts. Times are from recorded drives (ms).
     */
    private static void testNightHold() throws Exception {
        System.out.println("Testing day/night kept to the cluster's through tunnels and shade...");
        // In a session throughout (daySensors resets that): the held night goes to it
        props("persist.eg.night_hold", "1");

        // A tunnel: reported, dark 0.7 s later, left 72 s on, light again 24 s after that
        FakeSensors s = daySensors(1700000L);
        LaneLogger.setInSessionForTest(Boolean.TRUE);
        LaneLogger.onTunnelState(true, 1793972L);
        s.light(1794712L, false);
        assertTrue("tunnel: the phone stays day", !s.night);
        assertEquals("tunnel: the lane colours stay day", 0, LaneLogger.nightForTest());
        for (long t = 1795000L; t < 1865000L; t += 1000L) {
            if ((t - 1795000L) % 5000L == 0) LaneLogger.onTunnelState(true, t);
            LaneLogger.setMockNowForTest(t);
            LaneLogger.nightTickForTest();
            assertTrue("tunnel: still day at " + t, !s.night && s.sent == 0);
        }
        LaneLogger.onTunnelState(false, 1865878L);
        ticks(1866000L, 1889000L);
        assertTrue("after the tunnel, still dark: day until the car's light is back", !s.night && s.sent == 0);
        s.light(1890024L, true);
        assertTrue("light back: day", !s.night);
        assertEquals("light back: day for the lanes", 0, LaneLogger.nightForTest());

        // A second tunnel, light again 2.8 s after it
        LaneLogger.onTunnelState(true, 2038176L);
        s.light(2039221L, false);
        for (long t = 2040000L; t <= 2080000L; t += 1000L) {
            if (t % 5000L == 0) LaneLogger.onTunnelState(true, t);
            ticks(t, t);
        }
        LaneLogger.onTunnelState(false, 2080935L);
        ticks(2081000L, 2083000L);
        s.light(2083739L, true);
        assertTrue("second tunnel: never night", !s.night && s.sent == 0);

        // Shade: dark for 10.5 s, 9.5 s and 7.6 s
        long[][] shade = {{2385971L, 2396435L}, {2413098L, 2422548L}, {3313608L, 3321226L}};
        for (long[] f : shade) {
            s.light(f[0], false);
            assertTrue("shade: day at first", !s.night);
            ticks(f[0] + 1000L, f[1]);
            assertTrue("shade: day throughout", !s.night && s.sent == 0);
            s.light(f[1], true);
            assertTrue("shade over: day", !s.night);
        }

        // Dusk: dark and staying dark is night after 15 s, set again and sent to the phone once
        s.light(4000000L, false);
        ticks(4001000L, 4014000L);
        assertTrue("dusk: day for the first 14 s", !s.night && s.sent == 0);
        ticks(4015000L, 4015000L);
        assertTrue("dusk: night at 15 s", s.night);
        assertEquals("dusk: night for the lanes", 1, LaneLogger.nightForTest());
        assertEquals("dusk: sent to the phone once", 1, s.sent);
        assertEquals("dusk: as the night-mode sensor", 10, s.sentType);
        ticks(4016000L, 4030000L);
        assertEquals("dusk: not sent again", 1, s.sent);
        s.light(4031000L, false);
        assertTrue("night, and the car says dark again: night stays", s.night);
        assertEquals("night stays for the lanes", 1, LaneLogger.nightForTest());
        // and day at once when the light is back
        s.light(4040000L, true);
        assertTrue("dawn: day at once", !s.night);
        assertEquals("dawn: day for the lanes", 0, LaneLogger.nightForTest());

        // Dusk falls in a tunnel: night 60 s after it at the latest
        s = daySensors(5000000L);
        LaneLogger.setInSessionForTest(Boolean.TRUE);
        LaneLogger.onTunnelState(true, 5010000L);
        s.light(5011000L, false);
        LaneLogger.onTunnelState(false, 5030000L);
        ticks(5031000L, 5089000L);
        assertTrue("dark in a tunnel and after: day for 59 s after it", !s.night);
        ticks(5090000L, 5090000L);
        assertTrue("dark in a tunnel and after: night at 60 s", s.night && s.sent == 1);

        // Dark that began well before the tunnel isn't the tunnel's: only the tunnel itself withholds it
        s = daySensors(6000000L);
        LaneLogger.setInSessionForTest(Boolean.TRUE);
        s.light(6010000L, false);
        LaneLogger.onTunnelState(true, 6020000L);
        ticks(6011000L, 6026000L);
        assertTrue("dark before a tunnel: day in it", !s.night);
        LaneLogger.onTunnelState(false, 6027000L);
        ticks(6027000L, 6027000L);
        assertTrue("dark before a tunnel: night once out of it, 15 s having passed", s.night);

        // A tunnel never reported over (the navigation app stopped): it lapses 15 s after its last report, and the car's own night passes
        s = daySensors(7000000L);
        LaneLogger.setInSessionForTest(Boolean.TRUE);
        LaneLogger.onTunnelState(true, 7010000L);
        s.light(7011000L, false);
        ticks(7012000L, 7025000L);
        assertTrue("tunnel not repeated: day while it may still be one", !s.night);
        ticks(7026000L, 7026000L);
        assertTrue("tunnel not repeated: then the car's own night", s.night && s.sent == 1);

        // A tunnel longer than 10 minutes: night from then
        s = daySensors(8000000L);
        LaneLogger.setInSessionForTest(Boolean.TRUE);
        LaneLogger.onTunnelState(true, 8010000L);
        s.light(8011000L, false);
        for (long t = 8012000L; t <= 8610000L; t += 1000L) {
            if (t % 5000L == 0) LaneLogger.onTunnelState(true, t);
            LaneLogger.setMockNowForTest(t);
            LaneLogger.nightTickForTest();
        }
        assertTrue("long tunnel: day for 10 minutes", !s.night);
        ticks(8611000L, 8611000L);
        assertTrue("long tunnel: then night", s.night);

        // The first value from a session's sensors passes as it is (a start at night is night at once)
        LaneLogger.resetNightForTest();
        s = new FakeSensors();
        s.light(9000000L, false);
        assertTrue("start in the dark: night at once", s.night);
        FakeSensors s2 = new FakeSensors();
        s.light(9001000L, true);
        s2.light(9002000L, false);
        assertTrue("another session's sensors, dark: night at once", s2.night);

        // Night or day chosen by hand passes at once, in a tunnel too
        s = daySensors(9100000L);
        LaneLogger.setInSessionForTest(Boolean.TRUE);
        LaneLogger.onTunnelState(true, 9101000L);
        LaneLogger.setMockNowForTest(9102000L);
        s.setNightMode(2);
        assertTrue("night by hand: night", s.night);
        s.setNightMode(1);
        assertTrue("day by hand: day", !s.night);
        LaneLogger.onTunnelState(false, 9103000L);

        // persist.eg.night_hold=0 or unset: the car's own, as before
        props("persist.eg.night_hold", "0");
        s = daySensors(9200000L);
        LaneLogger.setInSessionForTest(Boolean.TRUE);
        s.light(9201000L, false);
        assertTrue("switched off: night at once", s.night);
        props();
        s = daySensors(9250000L);
        LaneLogger.setInSessionForTest(Boolean.TRUE);
        s.light(9251000L, false);
        assertTrue("unset: night at once", s.night);
        props("persist.eg.night_hold", "1");

        // Sensors without the send we know: nothing withheld, since it couldn't be let go again
        LaneLogger.resetNightForTest();
        Object other = new Object();
        LaneLogger.setMockNowForTest(9300000L);
        assertTrue("unknown sensors: day", !LaneLogger.nightFor(other, 0, false));
        assertTrue("unknown sensors: night at once", LaneLogger.nightFor(other, 0, true));

        testNightTheme();
        props();
        LaneLogger.resetNightForTest();
        LaneLogger.setMockNowForTest(null);
        System.out.println("PASS: day/night kept to the cluster's.");
        LaneLogger.setInSessionForTest(null);
    }


    private static void testDensity() throws Exception {
        props("persist.eg.aa_dpi", "200");
        assertEquals("aa_dpi=200 scales 240 to 200", 200, LaneLogger.overrideDensity(1920, 720, 240));
        assertEquals("aa_dpi=200 scales 160 to 133", 133, LaneLogger.overrideDensity(1280, 480, 160));
        props("persist.eg.aa_dpi", "99");
        assertEquals("aa_dpi below 100: the car's own", 240, LaneLogger.overrideDensity(1920, 720, 240));
        props("persist.eg.aa_dpi", "321");
        assertEquals("aa_dpi above 320: the car's own", 240, LaneLogger.overrideDensity(1920, 720, 240));
        props("persist.eg.aa_dpi", "x");
        assertEquals("aa_dpi not a number: the car's own", 240, LaneLogger.overrideDensity(1920, 720, 240));
        props();
        assertEquals("aa_dpi unset: the car's own", 240, LaneLogger.overrideDensity(1920, 720, 240));
        props("persist.eg.aa_dpi", "300");
        assertEquals("aa_dpi=300 scales 240 to 300", 300, LaneLogger.overrideDensity(1920, 720, 240));
        props("persist.eg.aa_dpi", "240");
        assertEquals("aa_dpi=240 (the car's own): no override", 160, LaneLogger.overrideDensity(1280, 480, 160));
        props();
        assertEquals("nothing set: the car's own", 240, LaneLogger.overrideDensity(1920, 720, 240));
        System.out.println("PASS: AA density from persist.eg.aa_dpi.");
    }
}
