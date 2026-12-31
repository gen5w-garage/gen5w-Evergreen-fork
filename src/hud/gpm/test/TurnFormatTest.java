import com.google.android.projection.sink.navigation.LaneLogger;
import com.google.android.projection.sink.navigation.TurnFormat;
import java.io.File;
import java.io.FileOutputStream;
import java.nio.file.Files;

public class TurnFormatTest {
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
            System.err.println("FAIL: " + msg + " expected " + expected + " got " + actual);
            System.exit(1);
        }
    }

    private static void assertEquals(String msg, float expected, float actual) {
        if (Math.abs(expected - actual) > 0.01f) {
            System.err.println("FAIL: " + msg + " expected " + expected + " got " + actual);
            System.exit(1);
        }
    }

    public static void main(String[] args) throws Exception {
        // A North American unit, as the drives were recorded: GPM's start() gives TurnFormat
        // GPM's exit rule (the car navigation's exit cards)
        TurnFormat.setExitCards(164);
        // The lane box is behind its switch (aa_lanes); these tests are about it
        LaneLogger.setLaneBoxForTest(Boolean.TRUE);
        TurnFormat.setSpeedUnitDirForTest(new java.io.File("/proc/evergreen-speed-unit-cannot-write"));
        System.out.println("Running TurnFormatTest...");

        // 1. Boundary tests for getRoundaboutFromAngle: the card nearest the exit as seen on entering
        // (180 - angle), on the eight 45-degree directions; the edges fall half way between them
        int[][] boundaries = {
            // angle, expected icon, expected dir
            {180, 96, 0},
            {179, 96, 0},
            {158, 96, 0},
            {157, 97, 45},
            {135, 97, 45},
            {113, 97, 45},
            {112, 99, 90},
            {90, 99, 90},
            {68, 99, 90},
            {67, 100, 135},
            {45, 100, 135},
            {23, 100, 135},
            {22, 102, 180},
            {0, 102, 180},
            {360, 102, 180},
            {338, 102, 180},
            {337, 104, 225},
            {315, 104, 225},
            {293, 104, 225},
            {292, 105, 270},
            {270, 105, 270},
            {248, 105, 270},
            {247, 107, 315},
            {225, 107, 315},
            {203, 107, 315},
            {202, 96, 0},
            {181, 96, 0},
            {-1, 65, 0},
            {361, 65, 0}
        };

        for (int[] b : boundaries) {
            int a = b[0];
            int expIcon = b[1];
            int expDir = b[2];
            int[] res = TurnFormat.getRoundaboutFromAngle(a);
            assertEquals("Boundary icon for angle " + a, expIcon, res[0]);
            assertEquals("Boundary dir for angle " + a, expDir, res[1]);
        }
        System.out.println("PASS: All angle boundaries verified.");

        // 2. Roundabout sequencing and memory
        TurnFormat.resetRoundabout();
        assertEquals("Initial remembered icon", 0, TurnFormat.getRememberedRoundaboutIcon());

        // ROUNDABOUT_ENTER_AND_EXIT (13) at 90 deg -> 99 / 90
        int icon13 = TurnFormat.formatRoundabout(13, 2, 90);
        assertEquals("Enter_and_exit icon", 99, icon13);
        assertEquals("Enter_and_exit dir", 90, TurnFormat.getRoundaboutDir());
        assertEquals("Remembered icon after 13", 99, TurnFormat.getRememberedRoundaboutIcon());
        assertEquals("Remembered dir after 13", 90, TurnFormat.getRememberedRoundaboutDir());

        // ROUNDABOUT_EXIT (12) with side 3 (unknown) and angle -1 -> stays 99 / 90
        int icon12 = TurnFormat.formatRoundabout(12, 3, -1);
        assertEquals("Exit icon preserves remembered", 99, icon12);
        assertEquals("Exit dir preserves remembered", 90, TurnFormat.getRoundaboutDir());

        // Even with side LEFT (1) or RIGHT (2), exit icon must remain 99 (never 32/33/64)
        int icon12Left = TurnFormat.formatRoundabout(12, 1, -1);
        assertEquals("Exit icon preserves remembered with side LEFT", 99, icon12Left);
        int icon12Right = TurnFormat.formatRoundabout(12, 2, -1);
        assertEquals("Exit icon preserves remembered with side RIGHT", 99, icon12Right);

        // Reset
        TurnFormat.resetRoundabout();
        // ROUNDABOUT_EXIT with no prior entry and angle 90 -> evaluates angle table (99 / 90)
        int icon12Fresh = TurnFormat.formatRoundabout(12, 3, 90);
        assertEquals("Exit fresh with angle 90", 99, icon12Fresh);
        assertEquals("Exit fresh dir with angle 90", 90, TurnFormat.getRoundaboutDir());

        // Reset
        TurnFormat.resetRoundabout();
        // ROUNDABOUT_EXIT with no prior entry and no angle (-1) -> 65 / 0
        int icon12NoAngle = TurnFormat.formatRoundabout(12, 3, -1);
        assertEquals("Exit fresh with no angle", 65, icon12NoAngle);
        assertEquals("Exit fresh dir with no angle", 0, TurnFormat.getRoundaboutDir());

        // Roundabout sequence with an angle on approach (13 LEFT 225), followed by its exit step
        // as 13 RIGHT with no angle (never 12). The exit keeps 107 / 315 and the memory stays.
        TurnFormat.resetRoundabout();
        assertEquals("Approach 13 at 225: icon 107", 107, TurnFormat.formatRoundabout(13, 1, 225));
        assertEquals("Approach dir 315", 315, TurnFormat.getRoundaboutDir());
        TurnFormat.onRawManeuver(31, -1, -1);
        assertEquals("Exit step 13 without an angle keeps 107", 107, TurnFormat.formatRoundabout(13, 2, -1));
        assertEquals("Exit step keeps dir 315", 315, TurnFormat.getRoundaboutDir());
        assertEquals("Memory kept through the exit step", 107, TurnFormat.getRememberedRoundaboutIcon());
        assertEquals("Turns-ahead icon for the exit step keeps 107", 107, TurnFormat.getAheadType(13, 2, -1));
        // A second angle-less roundabout (32 with no exit number, not a ROUNDABOUT_EXIT) must not reuse 107
        TurnFormat.onRawManeuver(32, -1, -1);
        assertEquals("Angle-less second roundabout ahead is 65, not 107", 65, TurnFormat.getAheadType(13, 2, -1));
        assertEquals("Angle-less second roundabout drops old memory and returns 65", 65, TurnFormat.formatRoundabout(13, 2, -1));
        assertEquals("Memory cleared after angle-less non-exit roundabout", 0, TurnFormat.getRememberedRoundaboutIcon());
        TurnFormat.resetRoundabout();
        TurnFormat.onRawManeuver(31, -1, -1);
        assertEquals("13 without an angle and nothing remembered: 65", 65, TurnFormat.formatRoundabout(13, 2, -1));
        assertEquals("...turns-ahead 65", 65, TurnFormat.getAheadType(13, 2, -1));

        // Each approach replaces the memory, and its exit step keeps the new one: exit 3 at 270, its
        // exit step, a merge, then the same roundabout again by way of a U-turn round another (exit
        // 3 at 360). With ar_hud the road line names the exit through the exit step.
        TurnFormat.resetRoundabout();
        TurnFormat.setArHudFlagForTest(true);
        TurnFormat.onRawManeuver(35, 3, 270);
        TurnFormat.onNextTurn(13, 1, 270, 3);
        assertEquals("loop: exit 3 at 270 is 105", 105, TurnFormat.formatRoundabout(13, 1, 270));
        assertTrue("loop: the approach names exit 3", "Exit 3 \u00b7 Ramp".equals(TurnFormat.formatRoadName("Ramp", 13, 270, 3)));
        TurnFormat.onRawManeuver(46, -1, -1);
        TurnFormat.onNextTurn(13, 2, -1, -1);
        assertEquals("loop: its exit step keeps 105", 105, TurnFormat.formatRoundabout(13, 2, -1));
        assertTrue("loop: its exit step still names exit 3", "Exit 3 \u00b7 Ramp".equals(TurnFormat.formatRoadName("Ramp", 13, -1, -1)));
        TurnFormat.onRawManeuver(29, -1, -1);
        TurnFormat.onNextTurn(10, 1, -1, -1);
        assertEquals("loop: a merge forgets it", 0, TurnFormat.getRememberedRoundaboutIcon());
        TurnFormat.onRawManeuver(35, 3, 360);
        TurnFormat.onNextTurn(13, 1, 360, 3);
        assertEquals("loop: exit 3 at 360 is 102", 102, TurnFormat.formatRoundabout(13, 1, 360));
        TurnFormat.onRawManeuver(35, 3, 270);
        TurnFormat.onNextTurn(13, 1, 270, 3);
        assertEquals("loop: the next approach replaces it: 105", 105, TurnFormat.formatRoundabout(13, 1, 270));
        TurnFormat.onRawManeuver(46, -1, -1);
        TurnFormat.onNextTurn(13, 2, -1, -1);
        assertEquals("loop: and its exit step keeps 105, not 102", 105, TurnFormat.formatRoundabout(13, 2, -1));
        TurnFormat.setArHudFlagForTest(false);
        TurnFormat.resetRoundabout();

        // Every switch off, the road line names the exit too: through the exit step, not doubled on a
        // name that already starts "Exit ", alone on a blank name, and not on an entry-only step or for
        // an exit number the angle can't have
        TurnFormat.onRawManeuver(35, 3, 270);
        TurnFormat.onNextTurn(13, 1, 270, 3);
        assertTrue("off: the approach names exit 3", "Exit 3 \u00b7 Ramp".equals(TurnFormat.formatRoadName("Ramp", 13, 270, 3)));
        assertEquals("off: exit 3 at 270 is 105", 105, TurnFormat.formatRoundabout(13, 1, 270));
        TurnFormat.onRawManeuver(46, -1, -1);
        TurnFormat.onNextTurn(13, 2, -1, -1);
        assertTrue("off: its exit step still names exit 3", "Exit 3 \u00b7 Ramp".equals(TurnFormat.formatRoadName("Ramp", 13, -1, -1)));
        assertTrue("off: a blank name is the exit alone", "Exit 3".equals(TurnFormat.formatRoadName("   ", 13, -1, -1)));
        assertTrue("off: a name starting Exit isn't doubled", "Exit 12B".equals(TurnFormat.formatRoadName(" Exit 12B ", 13, -1, -1)));
        TurnFormat.onRawManeuver(29, -1, -1);
        TurnFormat.onNextTurn(10, 1, -1, -1);
        TurnFormat.onRawManeuver(45, 3, 231);
        TurnFormat.onNextTurn(13, 3, 231, 3);
        assertTrue("off: an entry-only step has no exit number", "Ramp".equals(TurnFormat.formatRoadName("Ramp", 13, 231, 3)));
        TurnFormat.onRawManeuver(35, 5, 106);
        TurnFormat.onNextTurn(13, 1, 106, 5);
        assertTrue("off: exit 5 at 106 doesn't fit, no number", "Ramp".equals(TurnFormat.formatRoadName("Ramp", 13, 106, 5)));
        TurnFormat.onRawManeuver(29, -1, -1);
        TurnFormat.onNextTurn(10, 1, -1, -1);
        TurnFormat.resetRoundabout();

        // 3. Lifecycle forgetting
        TurnFormat.formatRoundabout(13, 2, 90);
        assertEquals("Remembered before next turn", 99, TurnFormat.getRememberedRoundaboutIcon());
        // Non-roundabout event (e.g. 4 = TURN) resets
        TurnFormat.onNextTurn(4, 2, 90);
        assertEquals("Remembered after non-roundabout turn event", 0, TurnFormat.getRememberedRoundaboutIcon());

        TurnFormat.formatRoundabout(13, 2, 90);
        // Status 2 (arrived) resets
        TurnFormat.onStatus(2);
        assertEquals("Remembered after status 2", 0, TurnFormat.getRememberedRoundaboutIcon());

        // Status 3 (rerouting) does NOT reset
        TurnFormat.formatRoundabout(13, 2, 90);
        TurnFormat.onStatus(3);
        assertEquals("Remembered after status 3", 99, TurnFormat.getRememberedRoundaboutIcon());

        // Non-maneuver callbacks (>= 32) must NOT reset
        TurnFormat.formatRoundabout(13, 2, 90);
        TurnFormat.onNextTurn(32, -1, 0); // Destination name callback arriving every second
        TurnFormat.onNextTurn(33, -1, 0); // NAVDUMP
        TurnFormat.onNextTurn(34, -1, 0); // Lanes
        TurnFormat.onNextTurn(64, -1, 0); // Ahead
        TurnFormat.onNextTurn(67, -1, 0); // Ahead
        assertEquals("Remembered after non-maneuver callbacks", 99, TurnFormat.getRememberedRoundaboutIcon());
        int exitAfter32 = TurnFormat.formatRoundabout(12, 3, -1);
        assertEquals("Exit after callbacks preserves remembered 99", 99, exitAfter32);
        TurnFormat.onNextTurn(4, 2, 90); // Real turn 4 resets
        assertEquals("Remembered after turn 4 reset", 0, TurnFormat.getRememberedRoundaboutIcon());

        // 3b. Entry-only roundabouts (raw 30, 43, 45 and event 11), implausible exit guard,
        // road-name exit prefix, neutral PREPARE_ROUNDABOUT (35).
        TurnFormat.setMockNowForTest(50000L);
        TurnFormat.setArHudFlagForTest(true);
        TurnFormat.onStatus(1);

        // Plausibility guard boundaries: exit n >= 2 requires angle >= 60*(n-1)
        assertTrue("exit 1 at 10 deg plausible", TurnFormat.isRoundaboutExitPlausible(1, 10));
        assertTrue("exit 2 at 60 deg plausible", TurnFormat.isRoundaboutExitPlausible(2, 60));
        assertTrue("exit 2 at 59 deg implausible", !TurnFormat.isRoundaboutExitPlausible(2, 59));
        assertTrue("exit 3 at 231 deg plausible", TurnFormat.isRoundaboutExitPlausible(3, 231));
        assertTrue("exit 4 at 315 deg plausible", TurnFormat.isRoundaboutExitPlausible(4, 315));
        assertTrue("exit 5 at 106 deg implausible", !TurnFormat.isRoundaboutExitPlausible(5, 106));

        // ABRP implausible 35/5/106 -> neutral icon 65 (AR 35 PREPARE_ROUNDABOUT), no road prefix
        TurnFormat.onRawManeuver(35, 5, 106);
        TurnFormat.onNextTurn(13, 1, 106, 5);
        TurnFormat.onNextTurnDistance(200, 650, 3);
        int implIcon = TurnFormat.formatRoundabout(13, 1, 106);
        assertEquals("Implausible 5/106 returns neutral 65", 65, implIcon);
        assertEquals("Implausible 5/106 dir 0", 0, TurnFormat.getRoundaboutDir());
        assertEquals("Implausible 5/106 clears memory", 0, TurnFormat.getRememberedRoundaboutIcon());
        assertEquals("Implausible 5/106 leaves road unchanged", "Road A", TurnFormat.formatRoadName("Road A", 13, 106, 5));
        TurnFormat.formatTBT(implIcon, 65535, 0.0f, 650.0f, 3, 32);
        assertEquals("a roundabout with no believable exit: the roundabout card with a straight-through arrow (96)", 96, TurnFormat.ROUNDABOUT_NO_EXIT);
        assertEquals("... and its clockwise twin (192)", 192, TurnFormat.ROUNDABOUT_NO_EXIT_CW);
        assertEquals("Implausible roundabout inside AR window sends ROUNDABOUT_NO_EXIT", TurnFormat.ROUNDABOUT_NO_EXIT, TurnFormat.getTbtDisplayType());
        assertEquals("ROUNDABOUT_NO_EXIT dir 0", 0.0f, TurnFormat.getTbtDirection());
        assertEquals("ROUNDABOUT_NO_EXIT's side street: 0 for a 3D code, 65535 for a card",
                TurnFormat.ROUNDABOUT_NO_EXIT < 64 ? 0 : 65535, TurnFormat.getTbtSideStreet());

        // Plausible ABRP 35/3/231 -> card 107/315; AR 32 at 315 (the exit at 180 - 231 = 309 degrees,
        // front left, on the grid 32 draws); blank road becomes "Exit 3"
        TurnFormat.onRawManeuver(35, 3, 231);
        TurnFormat.onNextTurn(13, 1, 231, 3);
        TurnFormat.onNextTurnDistance(150, 500, 3);
        int okIcon = TurnFormat.formatRoundabout(13, 1, 231);
        assertEquals("Plausible 3/231 returns 107", 107, okIcon);
        assertEquals("Plausible 3/231 dir 315", 315, TurnFormat.getRoundaboutDir());
        assertTrue("Blank road gets Exit 3", "Exit 3".equals(TurnFormat.formatRoadName("     ", 13, 231, 3)));
        assertTrue("Named road gets Exit 3 · Road", "Exit 3 \u00b7 Oak St".equals(TurnFormat.formatRoadName("  Oak St  ", 13, 231, 3)));
        assertTrue("Already prefixed road not doubled", "Exit 3 Oak St".equals(TurnFormat.formatRoadName("Exit 3 Oak St", 13, 231, 3)));
        TurnFormat.formatTBT(okIcon, 65535, 315.0f, 500.0f, 3, 32);
        assertEquals("Plausible roundabout sends EXIT_ROUNDABOUT_TRS_RIGHT (32)", 32, TurnFormat.getTbtDisplayType());
        assertEquals("Plausible roundabout: the 3D exit at 315 (309 on the 22.5-degree grid)", 315.0f, TurnFormat.getTbtDirection());

        // Entry-only raw 30, 43, 45 must ignore carried angle & exit and clear memory
        int[] entryTypes = {30, 43, 45};
        for (int rt : entryTypes) {
            TurnFormat.onRawManeuver(35, 3, 231);
            TurnFormat.onNextTurn(13, 1, 231, 3);
            TurnFormat.formatRoundabout(13, 1, 231);
            TurnFormat.onRawManeuver(rt, 3, 231);
            TurnFormat.onNextTurn(13, 3, 231, 3);
            assertEquals("Entry-only raw " + rt + " returns 65", 65, TurnFormat.formatRoundabout(13, 3, 231));
            assertEquals("Entry-only raw " + rt + " clears memory", 0, TurnFormat.getRememberedRoundaboutIcon());
            assertTrue("Entry-only raw " + rt + " leaves road unchanged", "Route B".equals(TurnFormat.formatRoadName("Route B", 13, 231, 3)));
            TurnFormat.onNextTurnDistance(150, 500, 3);
            TurnFormat.formatTBT(65, 65535, 0.0f, 500.0f, 3, 32);
            int want = rt == 43 ? TurnFormat.ROUNDABOUT_NO_EXIT_CW : TurnFormat.ROUNDABOUT_NO_EXIT;
            assertEquals("Entry-only raw " + rt + " sends the roundabout card for its direction", want, TurnFormat.getTbtDisplayType());
            assertEquals("Entry-only raw " + rt + ": a card's side street", 65535, TurnFormat.getTbtSideStreet());
        }

        // The no-exit card follows the phone's roundabout direction: clockwise types 32, 33, 43, 44
        // give 192, counter-clockwise ones and a missing dump 96
        int[][] dirs = {
            // raw type (-1: no dump), card
            {32, 192}, {33, 192}, {43, 192}, {44, 192}, {34, 96}, {35, 96}, {45, 96}, {46, 96}, {-1, 96},
        };
        for (int[] d : dirs) {
            TurnFormat.onStatus(0);
            TurnFormat.onStatus(1);
            if (d[0] >= 0) TurnFormat.onRawManeuver(d[0], 5, 106);
            TurnFormat.onNextTurn(13, 1, 106, 5);
            int icon = TurnFormat.formatRoundabout(13, 1, 106);
            TurnFormat.onNextTurnDistance(200, 650, 3);
            TurnFormat.formatTBT(icon, 65535, 0.0f, 650.0f, 3, 32);
            assertEquals("no believable exit, raw " + d[0] + ": card", d[1], TurnFormat.getTbtDisplayType());
        }

        // Non-roundabout step with carried raw exit/angle never gets exit prefix
        TurnFormat.onRawManeuver(26, 5, 106);
        TurnFormat.onNextTurn(9, 2, -1, -1);
        assertTrue("Non-roundabout fork leaves road unchanged", "Route C".equals(TurnFormat.formatRoadName("Route C", 9, -1, -1)));

        // Turns-ahead rows: the row's own exit number against its angle, as the turn display does
        assertEquals("Ahead 5/106 (exit doesn't fit the angle): neutral 65", 65, TurnFormat.getAheadType(13, 1, 106, 5));
        assertEquals("Ahead 5/106: no direction", -1, TurnFormat.aheadDirection(13, 106, 5));
        assertEquals("Ahead exit step 12 at 5/106: neutral 65", 65, TurnFormat.getAheadType(12, 1, 106, 5));
        assertEquals("Ahead 3/231 fits: 107", 107, TurnFormat.getAheadType(13, 1, 231, 3));
        assertEquals("Ahead 3/231: its angle", 231, TurnFormat.aheadDirection(13, 231, 3));
        assertEquals("Ahead 2/59: neutral 65", 65, TurnFormat.getAheadType(13, 2, 59, 2));
        assertEquals("Ahead 2/60: 100", 100, TurnFormat.getAheadType(13, 2, 60, 2));
        assertEquals("Ahead 1/10: 102", 102, TurnFormat.getAheadType(13, 2, 10, 1));
        assertEquals("Ahead 106, no exit number (255): 99", 99, TurnFormat.getAheadType(13, 1, 106, 255));
        assertEquals("Ahead 106, no exit number (-1): 99", 99, TurnFormat.getAheadType(13, 1, 106, -1));
        assertEquals("Ahead 106, no exit number: its angle", 106, TurnFormat.aheadDirection(13, 106, 255));
        assertEquals("Ahead entry (11) carrying 5/106: neutral 65", 65, TurnFormat.getAheadType(11, 1, 106, 5));
        assertEquals("Ahead entry (11): no direction", -1, TurnFormat.aheadDirection(11, 106, 5));
        assertEquals("Ahead right turn: 67", 67, TurnFormat.getAheadType(4, 2, 90, 255));
        assertEquals("Ahead right turn: its angle", 90, TurnFormat.aheadDirection(4, 90, 255));
        assertEquals("Ahead without an angle: none", -1, TurnFormat.aheadDirection(13, -1, 5));

        TurnFormat.onStatus(0);
        TurnFormat.setMockNowForTest(null);
        TurnFormat.setArHudFlagForTest(false);
        TurnFormat.resetTrapForTest();

        System.out.println("PASS: Roundabout sequencing and memory verified.");

        // 4. Spinner (0x40 / 64) elimination exhaustive sweep
        int[] sides = {1, 2, 3, -1};
        int[] testAngles = {-1, 0, 30, 45, 90, 135, 180, 225, 270, 315, 360};
        for (int ev = 0; ev <= 25; ev++) {
            for (int s : sides) {
                for (int a : testAngles) {
                    int ahead = TurnFormat.getAheadType(ev, s, a);
                    assertTrue("Ahead type must never be 64: ev=" + ev + " s=" + s + " a=" + a, ahead != 64);
                    for (int x : new int[]{-1, 0, 1, 3, 5, 255}) {
                        assertTrue("Ahead type must never be 64: ev=" + ev + " s=" + s + " a=" + a + " exit=" + x,
                                TurnFormat.getAheadType(ev, s, a, x) != 64);
                    }

                    int rb = TurnFormat.formatRoundabout(ev, s, a);
                    assertTrue("Roundabout format must never be 64: ev=" + ev + " s=" + s + " a=" + a, rb != 64);
                    assertTrue("Roundabout format must never be 32: ev=" + ev + " s=" + s + " a=" + a, rb != 32);
                    assertTrue("Roundabout format must never be 33: ev=" + ev + " s=" + s + " a=" + a, rb != 33);
                }
            }
        }
        System.out.println("PASS: Spinner elimination sweep verified.");

        // ========================================================
        // 5. AR HUD 3D Format & Distance Windows
        // ========================================================
        System.out.println("Testing the AR HUD 3D format...");

        // (a) Flag disabled: the plain turn-by-turn output
        TurnFormat.setArHudFlagForTest(false);
        TurnFormat.onNextTurn(4, 2, 90); // Turn Right
        TurnFormat.onNextTurnDistance(200, 200, 3); // 200m
        TurnFormat.formatTBT(67, 65535, 90.0f, 200.0f, 3, 32);
        assertEquals("Flag off: displayType unchanged", 67, TurnFormat.getTbtDisplayType());
        assertEquals("Flag off: sideStreet unchanged", 65535, TurnFormat.getTbtSideStreet());
        assertEquals("Flag off: direction unchanged", 90.0f, TurnFormat.getTbtDirection());
        assertEquals("Flag off: distance unchanged", 200.0f, TurnFormat.getTbtDistance());
        assertEquals("Flag off: bar unchanged", 32, TurnFormat.getTbtBar());

        // (b) Flag enabled, the distance in the car's steps (smooth off)
        TurnFormat.setArHudFlagForTest(true);
        TurnFormat.setArSmoothFlagForTest(false);

        // Turn 4 (Right) at 200m (inside the 483m street window)
        TurnFormat.onNextTurn(4, 2, 90);
        TurnFormat.onNextTurnDistance(200, 200, 2); // Imperial
        TurnFormat.formatTBT(67, 65535, 90.0f, 0.12f, 2, 32);
        assertEquals("AR HUD Turn 4 R type", 13, TurnFormat.getTbtDisplayType());
        assertEquals("AR HUD Turn 4 R sideStreet (0 for < 64)", 0, TurnFormat.getTbtSideStreet());
        assertEquals("AR HUD Turn 4 R dir", 90.0f, TurnFormat.getTbtDirection());
        assertEquals("AR HUD Turn 4 R bar full where its display starts (172 m to the stop line)", 100, TurnFormat.getTbtBar());
        assertEquals("AR HUD Turn 4 R distance to the stop line in 50 ft steps (564 ft -> 550)", 550.0f, TurnFormat.getTbtDistance());
        assertEquals("AR HUD Turn 4 R scale (feet up to 900 ft)", 3, TurnFormat.getTbtScale());

        // Turn 4 (Right) at 100m: 72 m to the stop line, 236 ft -> 250
        TurnFormat.onNextTurnDistance(100, 100, 2);
        TurnFormat.formatTBT(67, 65535, 90.0f, 328.0f, 2, 32);
        assertEquals("AR HUD Turn 4 R 50 ft steps (236 ft to the stop line -> 250)", 250.0f, TurnFormat.getTbtDistance());
        assertEquals("AR HUD Turn 4 R scale (feet)", 3, TurnFormat.getTbtScale());
        assertEquals("AR HUD Turn 4 R bar over the 172 m it started at (round(72 * 10 / 172) = 4 steps)", 40, TurnFormat.getTbtBar());

        // Window edge tests, coming in on a new maneuver: 484m (outside) vs 483m (inside, 0.3 mi)
        TurnFormat.onNextTurn(4, 1, 270);
        TurnFormat.onNextTurn(4, 2, 90);
        TurnFormat.onNextTurnDistance(484, 484, 3);
        TurnFormat.formatTBT(67, 65535, 90.0f, 484.0f, 2, 32);
        assertEquals("AR HUD at 484m (outside): type unchanged", 67, TurnFormat.getTbtDisplayType());
        assertEquals("AR HUD at 484m (outside): sideStreet unchanged", 65535, TurnFormat.getTbtSideStreet());
        assertEquals("AR HUD at 484m (outside): no bar", 0, TurnFormat.getTbtBar());
        assertEquals("AR HUD at 484m (outside): the car's no-bar code", -1, TurnFormat.getTbtBarErr());
        assertEquals("AR HUD at 484m (outside): no trap bar", 0, TurnFormat.getTrapBarForTest());
        assertEquals("AR HUD at 484m (outside): distance in the car's steps (0.3 mi)", 0.3f, TurnFormat.getTbtDistance());
        assertEquals("AR HUD at 484m (outside): scale miles", 2, TurnFormat.getTbtScale());

        TurnFormat.onNextTurnDistance(483, 483, 3);
        TurnFormat.onNextTurn(4, 2, 90); // Google's repeat of the maneuver
        TurnFormat.formatTBT(67, 65535, 90.0f, 483.0f, 2, 32);
        assertEquals("AR HUD at 483m (inside)", 13, TurnFormat.getTbtDisplayType());
        assertEquals("AR HUD bar full at the window's start", 100, TurnFormat.getTbtBar());
        assertEquals("AR HUD at 483m in miles (0.3)", 0.3f, TurnFormat.getTbtDistance());
        assertEquals("AR HUD at 483m scale (miles)", 2, TurnFormat.getTbtScale());

        // Bar countdown checks: m=0 -> 10, m=30 -> 10, m=300 -> 70
        TurnFormat.onNextTurnDistance(0, 0, 3);
        TurnFormat.formatTBT(67, 65535, 90.0f, 0.0f, 3, 32);
        assertEquals("AR HUD bar at 0m", 10, TurnFormat.getTbtBar());

        TurnFormat.onNextTurnDistance(30, 30, 3);
        TurnFormat.formatTBT(67, 65535, 90.0f, 30.0f, 3, 32);
        assertEquals("AR HUD bar at 30m", 10, TurnFormat.getTbtBar());

        TurnFormat.onNextTurnDistance(300, 300, 3);
        TurnFormat.onNextTurn(4, 2, 90); // Google's repeat of the maneuver
        TurnFormat.formatTBT(67, 65535, 90.0f, 300.0f, 3, 32);
        assertEquals("AR HUD a distance jump starts the display afresh: full again at 300 m", 100, TurnFormat.getTbtBar());
        TurnFormat.onNextTurnDistance(200, 200, 3);
        TurnFormat.formatTBT(67, 65535, 90.0f, 200.0f, 3, 32);
        assertEquals("AR HUD bar at 200m with 28m stop offset over the 272 m it started at (round(1720/272) = 6 steps)",
                60, TurnFormat.getTbtBar());
        assertEquals("AR HUD bar error 0 inside the window", 0, TurnFormat.getTbtBarErr());
        assertEquals("AR HUD trap bar at 200m (smooth off: tenths)", 60, TurnFormat.getTrapBarForTest());

        // Exits and forks: 1,770m (1.1 mi)
        TurnFormat.onNextTurn(8, 2, 90); // OFF_RAMP Right
        TurnFormat.onNextTurnDistance(580, 580, 3);
        TurnFormat.formatTBT(81, 65535, 90.0f, 580.0f, 2, 32);
        assertEquals("AR HUD Ramp at 580m (inside the 1,770m window)", 17, TurnFormat.getTbtDisplayType());
        assertEquals("AR HUD Ramp sideStreet", 0, TurnFormat.getTbtSideStreet());
        assertEquals("AR HUD Ramp dir", 90.0f, TurnFormat.getTbtDirection());
        assertEquals("AR HUD Ramp bar full where its display starts (580 m)", 100, TurnFormat.getTbtBar());

        TurnFormat.onNextTurn(8, 1, 270); // OFF_RAMP Left
        TurnFormat.onNextTurnDistance(580, 580, 3);
        TurnFormat.formatTBT(82, 65535, 270.0f, 580.0f, 2, 32);
        assertEquals("AR HUD Ramp Left type", 18, TurnFormat.getTbtDisplayType());
        assertEquals("AR HUD Ramp Left dir", 270.0f, TurnFormat.getTbtDirection());

        // Coming in (the distance jumps back up first, so the display starts outside again): 1,771m vs 1,770m
        TurnFormat.onNextTurnDistance(1771, 1771, 3);
        TurnFormat.onNextTurn(8, 1, 270); // Google's repeat of the maneuver
        TurnFormat.formatTBT(81, 65535, 90.0f, 1771.0f, 2, 32);
        assertEquals("AR HUD Ramp (left exit) at 1,771m (outside): the car's left exit card", 165, TurnFormat.getTbtDisplayType());
        assertEquals("AR HUD Ramp at 1,771m (outside): no bar", 0, TurnFormat.getTbtBar());
        assertEquals("AR HUD Ramp at 1,771m (outside): no-bar code", -1, TurnFormat.getTbtBarErr());

        TurnFormat.onNextTurnDistance(1770, 1770, 3);
        TurnFormat.formatTBT(81, 65535, 90.0f, 1770.0f, 2, 32);
        assertEquals("AR HUD Ramp (left exit) at 1,770m (inside)", 18, TurnFormat.getTbtDisplayType());
        assertEquals("AR HUD Ramp at 1,770m in miles (1.1)", 1.1f, TurnFormat.getTbtDistance());

        // U_TURN (6): type 31
        TurnFormat.onNextTurn(6, 1, 270); // U-Turn Left
        TurnFormat.onNextTurnDistance(100, 100, 3);
        TurnFormat.formatTBT(72, 65535, 270.0f, 100.0f, 3, 32);
        assertEquals("AR HUD U-turn type", 31, TurnFormat.getTbtDisplayType());
        assertEquals("AR HUD U-turn dir", 270.0f, TurnFormat.getTbtDirection());

        // FORK (9): the car's fork arrow
        TurnFormat.onNextTurn(9, 2, 90);
        TurnFormat.onNextTurnDistance(100, 100, 3);
        TurnFormat.formatTBT(173, 65535, 90.0f, 100.0f, 3, 32);
        assertEquals("AR HUD Fork is the car's 25", 25, TurnFormat.getTbtDisplayType());
        assertEquals("AR HUD Fork sideStreet 0", 0, TurnFormat.getTbtSideStreet());

        // STRAIGHT (14) with side: the car's straight arrow
        TurnFormat.onNextTurn(14, 2, 90);
        TurnFormat.onNextTurnDistance(100, 100, 3);
        TurnFormat.formatTBT(65, 65535, 90.0f, 100.0f, 3, 32);
        assertEquals("AR HUD Straight with side is 13", 13, TurnFormat.getTbtDisplayType());

        // STRAIGHT (14) with no side: type 13 at 0
        TurnFormat.onNextTurn(14, 0, 0);
        TurnFormat.onNextTurnDistance(100, 100, 3);
        TurnFormat.formatTBT(65, 65535, 0.0f, 100.0f, 3, 32);
        assertEquals("AR HUD Straight no side type 13", 13, TurnFormat.getTbtDisplayType());
        assertEquals("AR HUD Straight no side dir 0", 0.0f, TurnFormat.getTbtDirection());

        // Roundabout (12/13): type 32 (or 33 if 192-203)
        TurnFormat.onNextTurn(13, 2, 90);
        TurnFormat.onNextTurnDistance(100, 100, 3);
        TurnFormat.formatTBT(99, 65535, 90.0f, 100.0f, 3, 32);
        assertEquals("AR HUD Roundabout type 32", 32, TurnFormat.getTbtDisplayType());
        assertEquals("AR HUD Roundabout dir 90", 90.0f, TurnFormat.getTbtDirection());

        // Destination: < 20m -> 3 (ARRIVED) with bar 0; >= 20m -> projection icon with bar 0
        TurnFormat.onNextTurn(19, 2, 90);
        TurnFormat.onNextTurnDistance(19, 19, 3);
        TurnFormat.formatTBT(113, 65535, 90.0f, 19.0f, 3, 32);
        assertEquals("Destination < 20m type 3 (ARRIVED)", 3, TurnFormat.getTbtDisplayType());
        assertEquals("Destination < 20m bar 0", 0, TurnFormat.getTbtBar());

        TurnFormat.onNextTurnDistance(20, 20, 3);
        TurnFormat.formatTBT(113, 65535, 90.0f, 20.0f, 3, 32);
        assertEquals("Destination >= 20m projection icon 113", 113, TurnFormat.getTbtDisplayType());
        assertEquals("Destination >= 20m bar 0", 0, TurnFormat.getTbtBar());

        // ========================================================
        // 6. AR turn side mapping and distance retention
        // ========================================================
        System.out.println("Testing the AR turn side mapping and distance retention...");

        // Side parameter mapping with angle = -1 (normal turns)
        TurnFormat.onNextTurn(4, 2, -1); // Turn Right, angle=-1
        TurnFormat.onNextTurnDistance(200, 200, 2);
        TurnFormat.formatTBT(67, 65535, 90.0f, 0.12f, 2, 32);
        assertEquals("Side mapping: Turn 4 Right (angle -1) maps to AR type 13", 13, TurnFormat.getTbtDisplayType());
        assertEquals("Side mapping: Turn 4 Right dir 90", 90.0f, TurnFormat.getTbtDirection());

        TurnFormat.onNextTurn(4, 1, -1); // Turn Left, angle=-1
        TurnFormat.onNextTurnDistance(200, 200, 2);
        TurnFormat.formatTBT(70, 65535, 270.0f, 0.12f, 2, 32);
        assertEquals("Side mapping: Turn 4 Left (angle -1) maps to AR type 13", 13, TurnFormat.getTbtDisplayType());
        assertEquals("Side mapping: Turn 4 Left dir 270", 270.0f, TurnFormat.getTbtDirection());

        TurnFormat.onNextTurn(3, 2, -1); // Slight Right, angle=-1
        TurnFormat.onNextTurnDistance(200, 200, 2);
        TurnFormat.formatTBT(66, 65535, 45.0f, 0.12f, 2, 32);
        assertEquals("Side mapping: Slight Right maps to AR type 13", 13, TurnFormat.getTbtDisplayType());
        assertEquals("Side mapping: Slight Right dir 45", 45.0f, TurnFormat.getTbtDirection());

        TurnFormat.onNextTurn(3, 1, -1); // Slight Left, angle=-1
        TurnFormat.onNextTurnDistance(200, 200, 2);
        TurnFormat.formatTBT(71, 65535, 315.0f, 0.12f, 2, 32);
        assertEquals("Side mapping: Slight Left maps to AR type 13", 13, TurnFormat.getTbtDisplayType());
        assertEquals("Side mapping: Slight Left dir 315", 315.0f, TurnFormat.getTbtDirection());

        TurnFormat.onNextTurn(5, 2, -1); // Sharp Right, angle=-1
        TurnFormat.onNextTurnDistance(200, 200, 2);
        TurnFormat.formatTBT(68, 65535, 135.0f, 0.12f, 2, 32);
        assertEquals("Side mapping: Sharp Right maps to AR type 13", 13, TurnFormat.getTbtDisplayType());
        assertEquals("Side mapping: Sharp Right dir 135", 135.0f, TurnFormat.getTbtDirection());

        TurnFormat.onNextTurn(5, 1, -1); // Sharp Left, angle=-1
        TurnFormat.onNextTurnDistance(200, 200, 2);
        TurnFormat.formatTBT(69, 65535, 225.0f, 0.12f, 2, 32);
        assertEquals("Side mapping: Sharp Left maps to AR type 13", 13, TurnFormat.getTbtDisplayType());
        assertEquals("Side mapping: Sharp Left dir 225", 225.0f, TurnFormat.getTbtDirection());

        // Repeat callbacks retain distance (no 1 Hz flicker)
        TurnFormat.onNextTurn(4, 2, -1); // Set maneuver: Turn Right
        TurnFormat.onNextTurnDistance(200, 200, 2); // 200m
        TurnFormat.formatTBT(67, 65535, 90.0f, 0.12f, 2, 32);
        assertEquals("Initial format is AR type 13", 13, TurnFormat.getTbtDisplayType());
        assertEquals("Initial bar is full (the display starts at 200 m)", 100, TurnFormat.getTbtBar());

        // AA 1s repeat callback for the SAME maneuver arrives
        TurnFormat.onNextTurn(4, 2, -1);
        // updateTBTInfo runs BEFORE onNextTurnDistance arrives
        TurnFormat.formatTBT(67, 65535, 90.0f, 0.12f, 2, 32);
        assertEquals("Distance retention: Repeat callback does NOT reset distance -> STILL AR type 13 (no flicker)", 13, TurnFormat.getTbtDisplayType());
        assertEquals("Distance retention: Bar retained at 100", 100, TurnFormat.getTbtBar());
        assertEquals("Distance retention: Distance retained (172 m to the stop line = 550 ft in 50 ft steps)", 550.0f, TurnFormat.getTbtDistance());

        // Now test maneuver CHANGE resets distance until fresh distance arrives
        TurnFormat.onNextTurn(4, 1, -1); // Change to Left Turn
        // updateTBTInfo runs BEFORE onNextTurnDistance arrives
        TurnFormat.formatTBT(70, 65535, 270.0f, 0.12f, 2, 32);
        // Distance reset to -1 means outside window (< 0), so defaults to input displayType 70
        assertEquals("Distance retention: Maneuver change resets distance -> defaults to projection type until dist arrives", 70, TurnFormat.getTbtDisplayType());

        // Fresh distance arrives for new maneuver
        TurnFormat.onNextTurnDistance(180, 180, 2);
        TurnFormat.formatTBT(70, 65535, 270.0f, 0.11f, 2, 32);
        assertEquals("Fresh distance restores AR format type 13", 13, TurnFormat.getTbtDisplayType());
        assertEquals("Fresh distance dir 270", 270.0f, TurnFormat.getTbtDirection());

        // Recalculating state check
        assertTrue("isRecalculatingShown initially false", !TurnFormat.isRecalculatingShown());

        // AR HUD on-ramps and NAME_CHANGE with side
        // 1. ON_RAMP (event 7) inside the 483m street window:
        TurnFormat.onNextTurn(7, 2, -1); // ON_RAMP Right
        TurnFormat.onNextTurnDistance(300, 300, 0); // 300m <= 483m
        TurnFormat.formatTBT(173, 65535, 45.0f, 300.0f, 0, 50);
        assertEquals("AR ramps: ON_RAMP Right maps to TURN 13", 13, TurnFormat.getTbtDisplayType());
        assertEquals("AR ramps: ON_RAMP Right dir 45.0", 45.0f, TurnFormat.getTbtDirection());
        assertEquals("AR ramps: ON_RAMP Right sideStreet 0", 0, TurnFormat.getTbtSideStreet());
        assertEquals("AR ramps: ON_RAMP bar full where its display starts (300 m)", 100, TurnFormat.getTbtBar());

        TurnFormat.onNextTurn(7, 1, -1); // ON_RAMP Left
        TurnFormat.onNextTurnDistance(200, 200, 0);
        TurnFormat.formatTBT(174, 65535, 315.0f, 200.0f, 0, 50);
        assertEquals("AR ramps: ON_RAMP Left maps to TURN 13", 13, TurnFormat.getTbtDisplayType());
        assertEquals("AR ramps: ON_RAMP Left dir 315.0", 315.0f, TurnFormat.getTbtDirection());

        TurnFormat.onNextTurn(7, 0, -1); // ON_RAMP no side
        TurnFormat.onNextTurnDistance(100, 100, 0);
        TurnFormat.formatTBT(172, 65535, 0.0f, 100.0f, 0, 50);
        assertEquals("AR ramps: ON_RAMP no side maps to TURN 13", 13, TurnFormat.getTbtDisplayType());
        assertEquals("AR ramps: ON_RAMP no side dir 0.0", 0.0f, TurnFormat.getTbtDirection());

        // ON_RAMP at 500m (outside the 483m window -> keeps input) at street speed
        TurnFormat.resetTrapForTest();
        TurnFormat.onNextTurn(7, 2, -1);
        TurnFormat.onNextTurnDistance(500, 500, 0);
        TurnFormat.formatTBT(173, 65535, 45.0f, 500.0f, 0, 50);
        assertEquals("AR ramps: ON_RAMP at 500m outside the 483m window keeps GPM's ramp card", 173, TurnFormat.getTbtDisplayType());

        // OFF_RAMP (event 8) inside the 1,770m window:
        TurnFormat.onNextTurn(8, 2, -1); // OFF_RAMP Right
        TurnFormat.onNextTurnDistance(500, 500, 0); // 500m <= 1,770m
        TurnFormat.formatTBT(81, 65535, 90.0f, 500.0f, 0, 50);
        assertEquals("AR ramps: OFF_RAMP at 500m inside the 1,770m window maps to 17", 17, TurnFormat.getTbtDisplayType());
        assertEquals("AR ramps: OFF_RAMP dir 90.0", 90.0f, TurnFormat.getTbtDirection());

        // NAME_CHANGE (event 2) with side -> the car's 13 to that side
        TurnFormat.onNextTurn(2, 2, -1); // NAME_CHANGE Right
        TurnFormat.onNextTurnDistance(200, 200, 0);
        TurnFormat.formatTBT(67, 65535, 90.0f, 200.0f, 0, 50);
        assertEquals("AR ramps: NAME_CHANGE with side 2 is 13", 13, TurnFormat.getTbtDisplayType());
        assertEquals("AR ramps: NAME_CHANGE with side 2 dir 90", 90.0f, TurnFormat.getTbtDirection());

        TurnFormat.onNextTurn(2, 1, -1); // NAME_CHANGE Left
        TurnFormat.onNextTurnDistance(200, 200, 0);
        TurnFormat.formatTBT(70, 65535, 270.0f, 200.0f, 0, 50);
        assertEquals("AR ramps: NAME_CHANGE with side 1 is 13", 13, TurnFormat.getTbtDisplayType());
        assertEquals("AR ramps: NAME_CHANGE with side 1 dir 270", 270.0f, TurnFormat.getTbtDirection());

        // NAME_CHANGE with no side -> 13 at 0
        TurnFormat.onNextTurn(2, 0, -1); // NAME_CHANGE no side
        TurnFormat.onNextTurnDistance(200, 200, 0);
        TurnFormat.formatTBT(65, 65535, 0.0f, 200.0f, 0, 50);
        assertEquals("AR ramps: NAME_CHANGE with no side maps to 13", 13, TurnFormat.getTbtDisplayType());
        assertEquals("AR ramps: NAME_CHANGE with no side dir 0", 0.0f, TurnFormat.getTbtDirection());

        // Forks and lane changes: always the car's own arrows

        // FORK (9) Right -> 25 at 90.0
        TurnFormat.onNextTurn(9, 2, -1);
        TurnFormat.onNextTurnDistance(300, 300, 0);
        TurnFormat.formatTBT(173, 65535, 90.0f, 300.0f, 0, 50);
        assertEquals("Forks: FORK Right maps to 25", 25, TurnFormat.getTbtDisplayType());
        assertEquals("Forks: FORK Right dir 90.0", 90.0f, TurnFormat.getTbtDirection());

        // FORK (9) Left -> 25 at 270.0
        TurnFormat.onNextTurn(9, 1, -1);
        TurnFormat.onNextTurnDistance(300, 300, 0);
        TurnFormat.formatTBT(174, 65535, 270.0f, 300.0f, 0, 50);
        assertEquals("Forks: FORK Left maps to 25", 25, TurnFormat.getTbtDisplayType());
        assertEquals("Forks: FORK Left dir 270.0", 270.0f, TurnFormat.getTbtDirection());

        // FORK (9) no side -> 25 at 0.0
        TurnFormat.onNextTurn(9, 0, -1);
        TurnFormat.onNextTurnDistance(300, 300, 0);
        TurnFormat.formatTBT(172, 65535, 0.0f, 300.0f, 0, 50);
        assertEquals("Forks: FORK no side maps to 25", 25, TurnFormat.getTbtDisplayType());
        assertEquals("Forks: FORK no side dir 0.0", 0.0f, TurnFormat.getTbtDirection());

        // MERGE (10) -> 13 at 0.0
        TurnFormat.onNextTurn(10, 0, -1);
        TurnFormat.onNextTurnDistance(300, 300, 0);
        TurnFormat.formatTBT(65, 65535, 0.0f, 300.0f, 0, 50);
        assertEquals("Forks: MERGE maps to 13", 13, TurnFormat.getTbtDisplayType());
        assertEquals("Forks: MERGE dir 0.0", 0.0f, TurnFormat.getTbtDirection());

        // STRAIGHT (14) with side -> 13 at 0.0
        TurnFormat.onNextTurn(14, 2, -1);
        TurnFormat.onNextTurnDistance(300, 300, 0);
        TurnFormat.formatTBT(65, 65535, 45.0f, 300.0f, 0, 50);
        assertEquals("Forks: STRAIGHT with side maps to 13", 13, TurnFormat.getTbtDisplayType());
        assertEquals("Forks: STRAIGHT with side dir 0.0", 0.0f, TurnFormat.getTbtDirection());

        // NAME_CHANGE (2) Right -> 13 at 90.0
        TurnFormat.onNextTurn(2, 2, -1);
        TurnFormat.onNextTurnDistance(300, 300, 0);
        TurnFormat.formatTBT(67, 65535, 90.0f, 300.0f, 0, 50);
        assertEquals("Forks: NAME_CHANGE Right maps to 13", 13, TurnFormat.getTbtDisplayType());
        assertEquals("Forks: NAME_CHANGE Right dir 90.0", 90.0f, TurnFormat.getTbtDirection());


        // --- EVERGREEN-AR-SMOOTH tests ---
        testSmoothDistance();
        testCarSpeedUnitWindow();
        testHoldReleaseAfterSustainedRise();
        testSlightTurnKindDecidedOnce();
        testCarSteps();
        testEmptyFrameAfterStart();
        testTrapFrame();
        testExactManeuver();
        testCarCards();
        testFerry();
        testProbe();
        testHolds();
        testWindowsAndUnits();
        testWindowExitMargin();
        testNearSide();
        testShownDistance();
        testIntersectionYield();
        testWindowStartStays();
        testBarStartsFull();
        testBarFullAfterRecalculating();
        testRoundaboutExitGrid();
        testSlightTurnSideStreets();
        testRepeatsDropped();
        testAdasFeedReplay();
        testAdasLatchAndCoarseDistance();
        testKeepIsTheSplit();
        testOnePicturePerTurn();
        testAdasRerouteAndUnmappedRoad();
        testAdasResetGap();
        testSideRoads();
        testStopOrder();

        System.out.println("PASS: AR side mapping, distance retention, ramps, forks and smooth distance verified.");
    }

    static class FakeCluster extends com.hkmc.cluster.NavigationCluster {
        int updateCount = 0;
        int lastDisplayType;
        int lastCombi;
        int lastSideStreet;
        float lastDirection;
        float lastDistance;
        int lastScale;
        int lastBar;

        int lastBarErr;
        int trapCount = 0;
        int lastTrapBar = -1;
        com.hkmc.cluster.NavigationCluster.NaviTbtTrapInfo lastTrap;
        int hudCount = 0;
        int lastHudUnit = -1;
        int lastHudTenths = -1;
        int lastHudDist = -1;
        int remainCount = 0;
        int lastRemainDist = -1;
        int lastRemainUnit = -1;
        int lastRemainTenths = -1;

        @Override
        public void updateTBTInfo(int displayType, int sideStreet, float direction, float distance, int distanceErr, int combiSideStreet, int scale, int barGraphLevel, int barGraphLevelErr) {
            updateCount++;
            lastDisplayType = displayType;
            lastCombi = combiSideStreet;
            lastSideStreet = sideStreet;
            lastDirection = direction;
            lastDistance = distance;
            lastScale = scale;
            lastBar = barGraphLevel;
            lastBarErr = barGraphLevelErr;
        }

        @Override
        public void updateTBTSubInfo2C(int d1, int t1, int u1, int d2, int t2, int u2, int d3, int t3, int u3) {
            hudCount++;
            lastHudUnit = d1;
            lastHudTenths = t1;
            lastHudDist = u1;
        }

        @Override
        public void updateRemainDis(int remained_distance, int scale_unit, int under_decimal, int nv_display_TG) {
            remainCount++;
            lastRemainDist = remained_distance;
            lastRemainUnit = scale_unit;
            lastRemainTenths = under_decimal;
        }

        @Override
        public void updateTBTTrapInfoNew(com.hkmc.cluster.NavigationCluster.NaviTbtTrapInfo info) {
            trapCount++;
            lastTrapBar = info.barGraphLevel;
            lastTrap = info;
        }
    }

    /** A car navigation trap frame as it sends it: speed limit 35 (mph), no cameras, bar 0. */
    static int[] carTrap() {
        return new int[]{0, 0, 3, 0, 0, 0, 0, 0, 35, 0, 1, 2, 9, 0, 0, 0, 0, 0, 0, 0, 2, 0};
    }

    static class FakeHandler extends android.os.Handler {
        Runnable lastRunnable = null;
        long lastDelay = -1;
        int postCount = 0;
        int removeCount = 0;

        @Override
        public boolean postDelayed(Runnable r, long delayMillis) {
            lastRunnable = r;
            lastDelay = delayMillis;
            postCount++;
            return true;
        }

        @Override
        public void removeCallbacks(Runnable r) {
            removeCount++;
            if (lastRunnable == r) {
                lastRunnable = null;
            }
        }

        public void advanceAndRun(long delayMs) {
            if (lastRunnable != null) {
                Runnable r = lastRunnable;
                lastRunnable = null;
                r.run();
            }
        }
    }

    private static float[] d(int meters) { return TurnFormat.stockDistance(meters, true); }

    private static void testCarSteps() {
        System.out.println("Testing the car's own distance steps, bar and windows...");
        // Distance: 10 ft steps under 50 ft, 50 ft steps to 900 ft, then 0.1 mi
        assertEquals("0 m -> 0 ft", 0.0f, d(0)[0]);
        assertEquals("13 m (43 ft) -> 40 ft", 40.0f, d(13)[0]);
        assertEquals("13 m scale ft", 3.0f, d(13)[1]);
        assertEquals("14 m (46 ft) -> 50 ft", 50.0f, d(14)[0]);
        assertEquals("155 m (509 ft) -> 500 ft", 500.0f, d(155)[0]);
        assertEquals("160 m (525 ft) -> 500 ft", 500.0f, d(160)[0]);
        assertEquals("276 m (906 ft) -> 900 ft", 900.0f, d(276)[0]);
        assertEquals("276 m scale ft", 3.0f, d(276)[1]);
        assertEquals("283 m (928 ft) -> 0.2 mi", 0.2f, d(283)[0]);
        assertEquals("283 m scale mi", 2.0f, d(283)[1]);
        assertEquals("483 m -> 0.3 mi", 0.3f, d(483)[0]);
        assertEquals("1770 m -> 1.1 mi", 1.1f, d(1770)[0]);
        assertEquals("metric 450 m stays 450 m", 450.0f, TurnFormat.stockDistance(450, false)[0]);
        assertEquals("metric 437 m -> 450 m (50 m steps)", 450.0f, TurnFormat.stockDistance(437, false)[0]);
        assertEquals("metric 87 m -> 90 m (10 m steps)", 90.0f, TurnFormat.stockDistance(87, false)[0]);
        assertEquals("metric 94 m -> 90 m", 90.0f, TurnFormat.stockDistance(94, false)[0]);
        assertEquals("metric 96 m -> 100 m", 100.0f, TurnFormat.stockDistance(96, false)[0]);
        assertEquals("metric 970 m -> 950 m", 950.0f, TurnFormat.stockDistance(970, false)[0]);
        assertEquals("metric 980 m -> 1.0 km", 1.0f, TurnFormat.stockDistance(980, false)[0]);
        assertEquals("metric 980 m scale km", 1.0f, TurnFormat.stockDistance(980, false)[1]);
        assertEquals("metric 1260 m -> 1.3 km", 1.3f, TurnFormat.stockDistance(1260, false)[0]);
        assertEquals("44 ft -> 40 ft", 40.0f, d(13)[0]);
        assertEquals("875 ft (266.7 m) -> 900 ft", 900.0f, d(267)[0]);
        assertEquals("925 ft (281.9 m) -> 0.2 mi", 0.2f, d(282)[0]);
        assertEquals("0.15 mi (241 m) -> 900 ft... no: 791 ft -> 800 ft", 800.0f, d(241)[0]);
        assertEquals("0.25 mi (402 m) -> 0.2 mi", 0.2f, d(402)[0]);

        // Bar: one step per 150 ft (45.72 m), lowest step 10, full 100
        assertEquals("bar 0 m", 10, TurnFormat.barFor(0, false));
        assertEquals("bar 69 m (225 ft)", 20, TurnFormat.barFor(69, false));
        assertEquals("bar 274 m (900 ft) = 6 steps, as the car", 60, TurnFormat.barFor(274, false));
        assertEquals("bar 483 m", 100, TurnFormat.barFor(483, false));
        assertEquals("bar 1770 m", 100, TurnFormat.barFor(1770, false));
        assertEquals("smooth bar 274 m (59.9 -> 60)", 60, TurnFormat.barFor(274, true));
        assertEquals("smooth bar 250 m (54.7 -> 55)", 55, TurnFormat.barFor(250, true));
        assertEquals("smooth bar 0 m", 1, TurnFormat.barFor(0, true));
        assertEquals("smooth bar 2000 m", 100, TurnFormat.barFor(2000, true));
        // In the freeway window the car's own navigation empties the bar over the whole 1.1 mi, a step per tenth
        assertEquals("freeway bar 1.1 mi", 100, TurnFormat.barFor(1770, false, true));
        assertEquals("freeway bar 1.0 mi", 90, TurnFormat.barFor(1609, false, true));
        assertEquals("freeway bar 0.9 mi", 80, TurnFormat.barFor(1448, false, true));
        assertEquals("freeway bar 0.6 mi", 50, TurnFormat.barFor(966, false, true));
        assertEquals("freeway bar 0.3 mi", 20, TurnFormat.barFor(483, false, true));
        assertEquals("freeway bar 900 ft: the last step to the exit", 10, TurnFormat.barFor(274, false, true));
        assertEquals("freeway bar 0 m", 10, TurnFormat.barFor(0, false, true));
        assertEquals("freeway bar past the window: full", 100, TurnFormat.barFor(3000, false, true));
        assertEquals("smooth freeway bar 0.6 mi (54.6 -> 55)", 55, TurnFormat.barFor(966, true, true));
        assertEquals("smooth freeway bar 0 m", 1, TurnFormat.barFor(0, true, true));
        assertEquals("street bar unchanged by the freeway form", TurnFormat.barFor(274, false), TurnFormat.barFor(274, false, false));


        // Windows: 1.1 mi for exits (8) and forks (9), 0.3 mi for everything else
        assertEquals("exit window", 1770, TurnFormat.windowFor(8));
        assertEquals("fork window", 1770, TurnFormat.windowFor(9));
        assertEquals("turn window", 483, TurnFormat.windowFor(4));
        assertEquals("roundabout window", 483, TurnFormat.windowFor(13));

        // Before the window: no bar (the car's no-bar code), the distance in the car's steps; AR off unchanged
        TurnFormat.setArHudFlagForTest(true);
        TurnFormat.setArSmoothFlagForTest(false);
        TurnFormat.resetTrapForTest();
        TurnFormat.onStatus(0); // a new route
        TurnFormat.onNextTurn(4, 2, 90);
        TurnFormat.onNextTurnDistance(1000, 1000, 2);
        TurnFormat.formatTBT(67, 65535, 90.0f, 0.6f, 2, 32);
        assertEquals("before the window: bar 0", 0, TurnFormat.getTbtBar());
        assertEquals("before the window: no-bar code", -1, TurnFormat.getTbtBarErr());
        assertEquals("before the window: GPM's type kept", 67, TurnFormat.getTbtDisplayType());
        assertEquals("before the window: 1000 m -> 0.6 mi", 0.6f, TurnFormat.getTbtDistance());
        TurnFormat.setArHudFlagForTest(false);
        TurnFormat.formatTBT(67, 65535, 90.0f, 0.6f, 2, 32);
        assertEquals("AR HUD off: bar 32 kept", 32, TurnFormat.getTbtBar());
        System.out.println("PASS: the car's own distance steps, bar and windows.");
    }


    private static void testTrapFrame() {
        System.out.println("Testing the bar through the trap frame...");
        TurnFormat.setArHudFlagForTest(true);
        TurnFormat.setArSmoothFlagForTest(false);
        TurnFormat.resetTrapForTest();
        TurnFormat.setMockNowForTest(1000L);
        FakeCluster c = new FakeCluster();

        // The car navigation's array, as its own sender turns it into fields
        int[] a = {15, 6, 3, 5, 1, 2, 3, 4, 65, 15, 1, 2, 9, 7, 8, 9, 10, 11, 12, 0, 2, 13};
        com.hkmc.cluster.NavigationCluster.NaviTbtTrapInfo t = TurnFormat.trapInfo(a, 55);
        assertEquals("fixed speed 15 -> none", -1, t.fixedSpeed);
        assertEquals("mobile speed in tens", 60, t.mobileSpeed);
        assertEquals("over-speed alarm passed", 3, t.overSpeedAlarm);
        assertEquals("redline speed in tens", 50, t.redlineSpeed);
        assertEquals("non-speed", 1, t.nonSpeed);
        assertEquals("warning zone", 2, t.warningZone);
        assertEquals("curve", 3, t.curveWarning);
        assertEquals("merge", 4, t.mergeWarning);
        assertEquals("speed limit passed unchanged", 65, t.speedLimit);
        assertEquals("bus speed 15 -> none", -1, t.busSpeed);
        assertEquals("speed limit type", 1, t.speedLimitType);
        assertEquals("speed limit unit", 2, t.speedLimitUnit);
        assertEquals("speed info type", 9, t.speedInfoType);
        assertEquals("zone 2", 7, t.warningZone2);
        assertEquals("zone 3", 8, t.warningZone3);
        assertEquals("zone 4", 9, t.warningZone4);
        assertEquals("display TG", 10, t.displayTG);
        assertEquals("toll gate", 11, t.tollGate);
        assertEquals("toll currency", 12, t.tollGateCurrency);
        assertEquals("the bar is ours", 55, t.barGraphLevel);
        assertEquals("display country", 2, t.displayCountry);
        assertEquals("camera alert", 13, t.cameraSafetyAlert);
        assertEquals("bar clamped to 100", 100, TurnFormat.trapInfo(a, 130).barGraphLevel);

        // Nothing goes until the car's frame is known: a speed limit is never blanked
        TurnFormat.sendTrap(c, 60, false);
        assertEquals("no car trap yet: nothing sent", 0, c.trapCount);
        TurnFormat.onCarTrap(carTrap());
        TurnFormat.sendTrap(c, 60, false);
        assertEquals("sent once the car's frame is known", 1, c.trapCount);
        assertEquals("with our bar", 60, c.lastTrapBar);
        assertEquals("and the car's speed limit", 35, c.lastTrap.speedLimit);

        // Repeats dropped for 2 s, then refreshed; a change goes at once
        TurnFormat.setMockNowForTest(1500L);
        TurnFormat.sendTrap(c, 60, false);
        assertEquals("same bar within 2 s: not resent", 1, c.trapCount);
        TurnFormat.sendTrap(c, 59, false);
        assertEquals("a new bar goes at once", 2, c.trapCount);
        TurnFormat.setMockNowForTest(3600L);
        TurnFormat.sendTrap(c, 59, false);
        assertEquals("same bar after 2 s: refreshed", 3, c.trapCount);

        // The car's own frame (bar 0) arrives: ours goes back at once, with its fields
        int[] newer = carTrap();
        newer[8] = 45;
        TurnFormat.setSmoothHandlerForTest(null, c);
        TurnFormat.formatTBT(67, 65535, 90.0f, 0.1f, 2, 32); // keeps the trap bar state
        TurnFormat.onCarTrap(newer);
        assertTrue("the car's frame is answered with ours", c.trapCount >= 4);
        assertEquals("with the car's new speed limit", 45, c.lastTrap.speedLimit);

        // A stale car frame isn't reused for non-zero bar, but an active bar still clears to 0
        TurnFormat.setMockNowForTest(3600L);
        TurnFormat.sendTrap(c, 40, false);
        assertEquals("active bar sent while car frame is fresh", 40, c.lastTrapBar);
        TurnFormat.setMockNowForTest(3600L + TurnFormat.CAR_TRAP_FRESH_MS + 1);
        int before = c.trapCount;
        TurnFormat.sendTrap(c, 50, false);
        assertEquals("stale car frame: nothing sent", before, c.trapCount);
        TurnFormat.clearTrap(c);
        assertEquals("stale car frame: active bar still clears to 0", 0, c.lastTrapBar);
        assertEquals("stale car frame: clear sent", before + 1, c.trapCount);

        // End of guidance clears the bar; with the format off, a bar left on is cleared once
        TurnFormat.setMockNowForTest(100000L);
        TurnFormat.onCarTrap(carTrap());
        TurnFormat.sendTrap(c, 40, false);
        TurnFormat.clearTrap(c);
        assertEquals("cleared to 0", 0, c.lastTrapBar);
        TurnFormat.sendTrap(c, 40, false);
        TurnFormat.setArHudFlagForTest(false);
        TurnFormat.sendTrap(c, 40, false);
        assertEquals("format off: cleared", 0, c.lastTrapBar);
        before = c.trapCount;
        TurnFormat.sendTrap(c, 40, false);
        assertEquals("format off: nothing more", before, c.trapCount);

        // Bar 0 is sent at most once to clear an active bar, never repeated every 2 s while idle
        TurnFormat.resetTrapForTest();
        TurnFormat.setArHudFlagForTest(true);
        TurnFormat.setMockNowForTest(105000L);
        TurnFormat.onCarTrap(carTrap());
        before = c.trapCount;
        TurnFormat.sendTrap(c, 0, false);
        assertEquals("idle bar 0: nothing sent", before, c.trapCount);
        TurnFormat.sendTrap(c, 35, false);
        assertEquals("active bar 35 sent", before + 1, c.trapCount);
        TurnFormat.sendTrap(c, 0, false);
        assertEquals("active bar clears to 0 once", before + 2, c.trapCount);
        assertEquals("cleared trap bar is 0", 0, c.lastTrapBar);
        TurnFormat.setMockNowForTest(108000L);
        TurnFormat.sendTrap(c, 0, false);
        assertEquals("bar 0 stays silent after TRAP_REFRESH_MS", before + 2, c.trapCount);

        // Out-of-order car trap frames (older up timestamp) are ignored
        int[] trapNew = carTrap();
        trapNew[8] = 55;
        int[] trapOld = carTrap();
        trapOld[8] = 25;
        TurnFormat.sendTrap(c, 30, false);
        TurnFormat.setSmoothHandlerForTest(null, c);
        TurnFormat.formatTBT(67, 65535, 90.0f, 0.1f, 2, 32);
        TurnFormat.onCarTrap(trapNew, 5000L);
        assertEquals("newer trap frame applied", 55, c.lastTrap.speedLimit);
        before = c.trapCount;
        TurnFormat.onCarTrap(trapOld, 4000L);
        assertEquals("older trap frame ignored", before, c.trapCount);
        assertEquals("newer speed limit kept", 55, c.lastTrap.speedLimit);

        // Disconnect clears the active bar and keeps subsequent car traps from re-sending it
        TurnFormat.setArHudFlagForTest(true);
        TurnFormat.onCarTrap(carTrap());
        TurnFormat.onStatus(1);
        TurnFormat.onNextTurn(4, 2, 90);
        TurnFormat.onNextTurnDistance(200, 200, 3);
        TurnFormat.formatTBT(67, 65535, 90.0f, 0.12f, 2, 32);
        TurnFormat.sendTBT(c, TurnFormat.getTbtDisplayType(), TurnFormat.getTbtSideStreet(), TurnFormat.getTbtDirection(),
                TurnFormat.getTbtDistance(), 0, 0, TurnFormat.getTbtScale(), TurnFormat.getTbtBar(), TurnFormat.getTbtBarErr());
        assertEquals("active bar before disconnect (full: the display starts at 200 m)", 100, c.lastTrapBar);
        TurnFormat.onDisconnect(c);
        assertEquals("disconnect clears trap bar", 0, c.lastTrapBar);
        before = c.trapCount;
        TurnFormat.onCarTrap(carTrap());
        assertEquals("car trap after disconnect does not re-send stale bar", before, c.trapCount);

        // "Recalculating..." clears the active bar and onCarTrap does not put it back
        FakeHandler rh = new FakeHandler();
        TurnFormat.setSmoothHandlerForTest(rh, c);
        TurnFormat.onStatus(1);
        TurnFormat.onNextTurn(4, 2, 90);
        TurnFormat.onNextTurnDistance(200, 200, 3);
        TurnFormat.formatTBT(67, 65535, 90.0f, 0.12f, 2, 32);
        TurnFormat.sendTBT(c, TurnFormat.getTbtDisplayType(), TurnFormat.getTbtSideStreet(), TurnFormat.getTbtDirection(),
                TurnFormat.getTbtDistance(), 0, 0, TurnFormat.getTbtScale(), TurnFormat.getTbtBar(), TurnFormat.getTbtBarErr());
        assertEquals("active bar before recalculating (full: the display starts at 200 m)", 100, c.lastTrapBar);
        TurnFormat.handleStatusReroute(rh, c, null, 3);
        rh.advanceAndRun(1000);
        assertTrue("recalculating shown", TurnFormat.isRecalculatingShown());
        assertEquals("recalculating clears trap bar", 0, c.lastTrapBar);
        before = c.trapCount;
        TurnFormat.onCarTrap(carTrap());
        assertEquals("car trap during recalculating does not re-send old bar", before, c.trapCount);

        TurnFormat.setMockNowForTest(null);
        System.out.println("PASS: the bar through the trap frame.");
    }

    private static void testExactManeuver() {
        System.out.println("Testing the phone's exact maneuver where the bridge lost it...");
        TurnFormat.setArHudFlagForTest(true);
        TurnFormat.setArSmoothFlagForTest(false);
        TurnFormat.resetTrapForTest();
        TurnFormat.resetRoundabout();
        TurnFormat.onStatus(0);
        TurnFormat.onStatus(1);
        TurnFormat.setMockNowForTest(100000L);

        assertEquals("bridge: slight off-ramp right -> slight turn", 3, TurnFormat.bridgeEvent(22));
        assertEquals("bridge: exit-cw -> roundabout", 13, TurnFormat.bridgeEvent(44));
        assertEquals("bridge: ferry train right -> ferry", 16, TurnFormat.bridgeEvent(50));
        assertEquals("bridge: unknown type -> 0", 0, TurnFormat.bridgeEvent(60));

        // OFF_RAMP_SLIGHT_RIGHT (22) reaches GPM as a slight turn right: shown as an exit
        TurnFormat.onRawManeuver(22, -1, -1);
        TurnFormat.onNextTurn(3, 2, -1);
        TurnFormat.onNextTurnDistance(1500, 1500, 2);
        TurnFormat.formatTBT(66, 65535, 30.0f, 0.9f, 2, 32);
        assertEquals("slight off-ramp: inside the freeway window, the car's right exit", 17, TurnFormat.getTbtDisplayType());
        assertEquals("slight off-ramp: HUD uses the exit card this unit takes, even inside the window", 164, TurnFormat.hudType(66));
        assertEquals("slight off-ramp: dir 90", 90.0f, TurnFormat.getTbtDirection());
        TurnFormat.setMockNowForTest(101000L);
        TurnFormat.onNextTurnDistance(2500, 2500, 2);
        TurnFormat.onNextTurn(3, 2, -1);
        TurnFormat.formatTBT(66, 65535, 30.0f, 1.6f, 2, 32);
        assertEquals("slight off-ramp before the window: the car's exit card, not the slight-turn one", 164, TurnFormat.getTbtDisplayType());
        assertEquals("slight off-ramp before the window: the HUD keeps the exit card", 164, TurnFormat.hudType(66));

        // A fork made a slight turn by the bridge's English "keep left" override: a fork again
        TurnFormat.setMockNowForTest(110000L);
        TurnFormat.onRawManeuver(25, -1, -1);
        TurnFormat.onNextTurn(3, 1, -1);
        TurnFormat.onNextTurnDistance(1000, 1000, 2);
        TurnFormat.formatTBT(71, 65535, 330.0f, 0.6f, 2, 32);
        assertEquals("overridden fork: the car's fork", 25, TurnFormat.getTbtDisplayType());
        assertEquals("overridden fork: left", 270.0f, TurnFormat.getTbtDirection());

        // A stale dump is ignored: the slight turn stays a slight turn
        TurnFormat.onStatus(0);
        TurnFormat.onStatus(1);
        TurnFormat.setMockNowForTest(120000L);
        TurnFormat.onRawManeuver(22, -1, -1);
        TurnFormat.setMockNowForTest(120000L + TurnFormat.RAW_FRESH_MS + 1);
        TurnFormat.onNextTurn(3, 1, -1);
        TurnFormat.onNextTurnDistance(300, 300, 2);
        TurnFormat.formatTBT(71, 65535, 330.0f, 0.2f, 2, 32);
        assertEquals("stale dump: slight turn", 13, TurnFormat.getTbtDisplayType());
        assertEquals("stale dump: slight dir", 315.0f, TurnFormat.getTbtDirection());

        // Once inside the window, a late raw maneuver cannot flip event kind or remove stop offset
        TurnFormat.onStatus(0);
        TurnFormat.onStatus(1);
        TurnFormat.setMockNowForTest(125000L);
        TurnFormat.onNextTurn(3, 2, -1); // street slight right
        TurnFormat.onNextTurnDistance(25, 82, 3);
        TurnFormat.formatTBT(66, 65535, 45.0f, 82.0f, 3, 10);
        float streetDistBefore = TurnFormat.getTbtDistance();
        assertEquals("street slight right at 25 m takes stop-line offset to 0 ft", 0.0f, streetDistBefore);
        TurnFormat.onRawManeuver(22, -1, -1); // OFF_RAMP_SLIGHT_RIGHT arrives mid-approach
        TurnFormat.onNextTurn(3, 2, -1);
        TurnFormat.formatTBT(66, 65535, 45.0f, 82.0f, 3, 10);
        assertEquals("latched event kind keeps street turn inside window", 13, TurnFormat.getTbtDisplayType());
        assertEquals("latched event kind keeps stop-line offset (no jump to 100 ft)", 0.0f, TurnFormat.getTbtDistance());

        // A dump that doesn't fit the bridge's event is ignored (an off-ramp type with a normal turn)
        TurnFormat.setMockNowForTest(130000L);
        TurnFormat.onRawManeuver(22, -1, -1);
        TurnFormat.onNextTurn(4, 2, -1);
        TurnFormat.onNextTurnDistance(300, 300, 2);
        TurnFormat.formatTBT(67, 65535, 90.0f, 0.2f, 2, 32);
        assertEquals("mismatched dump: the turn as the bridge said", 13, TurnFormat.getTbtDisplayType());
        assertEquals("mismatched dump: right", 90.0f, TurnFormat.getTbtDirection());

        // A roundabout with an exit number and no angle (type 34, exit 3): left, from a four-arm guess
        TurnFormat.setMockNowForTest(140000L);
        TurnFormat.resetRoundabout();
        TurnFormat.onRawManeuver(34, 3, -1);
        assertEquals("exit 3, no angle: icon for 270", 105, TurnFormat.formatRoundabout(13, 1, -1));
        assertEquals("exit 3: dir 270", 270, TurnFormat.getRoundaboutDir());
        TurnFormat.resetRoundabout();
        TurnFormat.onRawManeuver(34, 1, -1);
        assertEquals("exit 1, no angle: right", 99, TurnFormat.formatRoundabout(13, 1, -1));
        // ...and its exit step (ROUNDABOUT_EXIT, 31) keeps it
        TurnFormat.onRawManeuver(31, -1, -1);
        assertEquals("exit step after a number-only roundabout keeps it", 99, TurnFormat.formatRoundabout(13, 2, -1));

        TurnFormat.resetTrapForTest();
        TurnFormat.resetRoundabout();
        TurnFormat.setMockNowForTest(null);
        System.out.println("PASS: the phone's exact maneuver where the bridge lost it.");
    }

    private static void testHolds() {
        System.out.println("Testing frames held until Google's maneuver and distance agree...");
        TurnFormat.setArHudFlagForTest(true);
        TurnFormat.setArSmoothFlagForTest(false);
        TurnFormat.resetTrapForTest();
        TurnFormat.onStatus(0); // a new route
        TurnFormat.onStatus(1);
        TurnFormat.setMockNowForTest(5000L);
        FakeCluster c = new FakeCluster();

        // A left turn reached (0 m), then the next maneuver's distance comes before the maneuver
        TurnFormat.onNextTurn(4, 1, 270);
        TurnFormat.onNextTurnDistance(0, 0, 2);
        TurnFormat.formatTBT(70, 65535, 270.0f, 0.0f, 3, 32);
        TurnFormat.sendTBT(c, TurnFormat.getTbtDisplayType(), TurnFormat.getTbtSideStreet(), TurnFormat.getTbtDirection(),
                TurnFormat.getTbtDistance(), 0, 0, TurnFormat.getTbtScale(), TurnFormat.getTbtBar(), TurnFormat.getTbtBarErr());
        assertEquals("the turn at 0 ft is sent", 1, c.updateCount);
        TurnFormat.onNextTurn(4, 1, 270);            // Google's repeat
        TurnFormat.onNextTurnDistance(202, 100, 5);  // the next maneuver's distance, first
        assertTrue("distance-first triggers pending hold on callback thread", TurnFormat.isHoldPending());
        TurnFormat.formatTBT(70, 65535, 270.0f, 0.1f, 2, 32);
        assertEquals("held: distance before its maneuver", "distance-first", TurnFormat.getHoldForTest());
        assertTrue("isHeld true for HUD skip while held", TurnFormat.isHeld());
        TurnFormat.onNextTurn(4, 2, 90);             // the next maneuver arrives, between format and send
        TurnFormat.sendTBT(c, 13, 0, 270.0f, 650.0f, 0, 0, 3, 40, 0);
        assertEquals("the old arrow isn't sent with the new distance, even when the maneuver arrives before the send",
                1, c.updateCount);
        assertTrue("isHeld still true for that frame's HUD skip", TurnFormat.isHeld());
        assertTrue("await-distance still holds after maneuver change before distance", TurnFormat.isHoldPending());
        TurnFormat.onNextTurnDistance(388, 200, 5);
        TurnFormat.formatTBT(67, 65535, 90.0f, 0.2f, 2, 32);
        assertTrue("released when the maneuver arrives", TurnFormat.getHoldForTest() == null);
        assertTrue("isHeld false after release", !TurnFormat.isHeld());
        assertTrue("isHoldPending false after release", !TurnFormat.isHoldPending());
        assertEquals("the new maneuver", 13, TurnFormat.getTbtDisplayType());
        assertEquals("to the right", 90.0f, TurnFormat.getTbtDirection());

        // A new maneuver before any distance: held (the cluster keeps what it shows)
        TurnFormat.setMockNowForTest(8000L);
        TurnFormat.onNextTurn(4, 1, 270);
        TurnFormat.formatTBT(70, 65535, 270.0f, 0.2f, 2, 32);
        assertEquals("held: no distance yet", "await-distance", TurnFormat.getHoldForTest());
        TurnFormat.onNextTurnDistance(300, 300, 2);
        TurnFormat.formatTBT(70, 65535, 270.0f, 0.2f, 2, 32);
        assertTrue("released with the distance", TurnFormat.getHoldForTest() == null);

        // After a reroute, Google's placeholder "straight, 0 m": held
        TurnFormat.setMockNowForTest(12000L);
        TurnFormat.onNextTurn(14, 3, -1);
        TurnFormat.onNextTurnDistance(0, 0, 6);
        TurnFormat.formatTBT(65, 65535, 0.0f, 0.0f, 3, 32);
        assertEquals("held: straight at 0 m", "straight-0", TurnFormat.getHoldForTest());
        // ...but not forever
        TurnFormat.setMockNowForTest(12000L + TurnFormat.HOLD_MAX_MS + 1);
        TurnFormat.formatTBT(65, 65535, 0.0f, 0.0f, 3, 32);
        assertTrue("a held frame goes after the limit", TurnFormat.getHoldForTest() == null);

        // Holds only with the car-style format
        TurnFormat.setArHudFlagForTest(false);
        TurnFormat.onNextTurn(4, 2, 90);
        TurnFormat.formatTBT(67, 65535, 90.0f, 0.2f, 2, 32);
        assertTrue("no hold with the format off", TurnFormat.getHoldForTest() == null);
        TurnFormat.setMockNowForTest(null);
        System.out.println("PASS: frames held until Google's maneuver and distance agree.");
    }

    /** A turn's distance ends at the intersection's near side, where the car's own navigation ends it. */
    private static void testNearSide() {
        System.out.println("Testing the turn distance to the intersection's near side...");
        TurnFormat.resetTrapForTest();
        TurnFormat.resetFlagCachesForTest();
        android.os.SystemProperties.setForTest("eg.car.dist_unit", "mi");
        TurnFormat.setArHudFlagForTest(true);
        TurnFormat.setArSmoothFlagForTest(false);
        TurnFormat.onStatus(0);
        TurnFormat.onStatus(1);
        // Stopped at the stop line: Google still says 28 m (car nav reads 30-50 ft), so offset 28 -> 0 ft when slow
        TurnFormat.onNextTurn(4, 2, 90);
        TurnFormat.onNextTurnDistance(28, 28, 2);
        TurnFormat.formatTBT(67, 65535, 90.0f, 0.0f, 2, 32);
        assertEquals("turn at the stop line: 0 m left, 0 ft", 0.0f, TurnFormat.getTbtDistance());
        assertEquals("turn at the stop line: in feet", 3, TurnFormat.getTbtScale());
        assertEquals("turn at the stop line: the bar's last step", 10, TurnFormat.getTbtBar());
        assertEquals("the lane box and HUD show the same number", 0.0f, TurnFormat.shownDistance(0.0f, 2));
        assertEquals("the lane box and HUD in the same unit", 3, TurnFormat.shownUnit(2));
        // Just before the stop line: Google 45 m -> 17 m left (56 ft -> 50 ft)
        TurnFormat.onNextTurnDistance(45, 45, 2);
        TurnFormat.formatTBT(67, 65535, 90.0f, 0.0f, 2, 32);
        assertEquals("before the stop line: 50 ft", 50.0f, TurnFormat.getTbtDistance());
        // A slight turn and a sharp turn on a street: the same correction
        TurnFormat.onNextTurn(3, 2, 45);
        TurnFormat.onNextTurnDistance(45, 45, 2);
        TurnFormat.formatTBT(66, 65535, 45.0f, 0.0f, 2, 32);
        assertEquals("slight turn on a street: 17 m (56 ft), 50 ft", 50.0f, TurnFormat.getTbtDistance());
        TurnFormat.onNextTurn(5, 1, 135);
        TurnFormat.onNextTurnDistance(45, 45, 2);
        TurnFormat.formatTBT(69, 65535, 225.0f, 0.0f, 2, 32);
        assertEquals("sharp turn: 17 m (56 ft), 50 ft", 50.0f, TurnFormat.getTbtDistance());
        // Bar also takes the 28 m stop-line offset: 75 m - 28 m = 47 m -> 150 ft and bar = 10
        TurnFormat.onNextTurn(4, 2, 90);
        TurnFormat.onNextTurnDistance(75, 75, 2);
        TurnFormat.formatTBT(67, 65535, 90.0f, 0.2f, 2, 32);
        assertEquals("75 m near-side display is 150 ft", 150.0f, TurnFormat.getTbtDistance());
        assertEquals("75 m: the bar starts full", 100, TurnFormat.getTbtBar());
        TurnFormat.onNextTurnDistance(51, 51, 2);
        TurnFormat.formatTBT(67, 65535, 90.0f, 0.0f, 2, 32);
        assertEquals("51 m bar uses the same 28 m stop offset (23 of 47 m -> 50; 70 without it)", 50, TurnFormat.getTbtBar());
        // Rolling speed >= 15 km/h holds 10 ft instead of 0 ft (requires validated car speed), and < 15 km/h latches 0 ft until maneuver change
        TurnFormat.onNextTurn(4, 1, 270);
        long nearEnd = feedReports(29000L, 300, 5.5f, 20, 11); // validate 20 km/h (5.56 m/s) over 10 moving intervals
        assertTrue("car speed validated at 20 km/h", TurnFormat.isCarSpeedUnitOkForTest());
        TurnFormat.setMockNowForTest(nearEnd);
        TurnFormat.onVehicleSpeed(20, true); // 20 km/h >= 15 km/h
        TurnFormat.onNextTurnDistance(25, 82, 3);
        TurnFormat.formatTBT(70, 65535, 270.0f, 0.0f, 2, 32);
        assertEquals("rolling >= 15 km/h holds 10 ft", 10.0f, TurnFormat.getTbtDistance());
        assertEquals("rolling >= 15 km/h HUD/lane also holds 10 ft", 10.0f, TurnFormat.shownDistance(0.0f, 2));
        TurnFormat.onVehicleSpeed(10, true); // 10 km/h < 15 km/h
        TurnFormat.formatTBT(70, 65535, 270.0f, 0.0f, 2, 32);
        assertEquals("slowing < 15 km/h shows 0 ft", 0.0f, TurnFormat.getTbtDistance());
        TurnFormat.onVehicleSpeed(25, true); // accelerates again on same maneuver -> latched at 0 ft!
        TurnFormat.formatTBT(70, 65535, 270.0f, 0.0f, 2, 32);
        assertEquals("once 0 ft shown, stays latched 0 ft until maneuver changes", 0.0f, TurnFormat.getTbtDistance());

        // Zero speed stays valid across long red-light stops (> 2 s) and invalid reading clears prior speed
        TurnFormat.onNextTurn(4, 2, 90);
        TurnFormat.setMockNowForTest(50000L);
        TurnFormat.onVehicleSpeed(20, true);
        TurnFormat.onNextTurnDistance(25, 82, 3);
        TurnFormat.formatTBT(67, 65535, 90.0f, 82.0f, 3, 10);
        assertEquals("rolling >= 15 km/h holds 10 ft before stop", 10.0f, TurnFormat.getTbtDistance());
        TurnFormat.onVehicleSpeed(0, true);
        TurnFormat.setMockNowForTest(65000L); // 15 s stopped at red light, no further 0 km/h callbacks
        TurnFormat.formatTBT(67, 65535, 90.0f, 82.0f, 3, 10);
        assertEquals("car 0 km/h remains valid after 15 s stop -> 0 ft", 0.0f, TurnFormat.getTbtDistance());

        // Unlatched fresh maneuver while stopped silently at 0 km/h past CAR_SPEED_FRESH_MS beats delayed Google pace
        TurnFormat.onNextTurn(4, 1, 270);
        TurnFormat.setMockNowForTest(66000L);
        TurnFormat.onVehicleSpeed(0, true);
        TurnFormat.setMockNowForTest(66000L + TurnFormat.CAR_SPEED_FRESH_MS + 4000L); // > 60 s silent stop at 0 km/h
        TurnFormat.onNextTurnDistance(35, 115, 3);
        TurnFormat.setMockNowForTest(66000L + TurnFormat.CAR_SPEED_FRESH_MS + 5000L);
        TurnFormat.onNextTurnDistance(25, 82, 3); // 10 m/s Google catch-up, car still silent at 0 km/h
        TurnFormat.formatTBT(70, 65535, 270.0f, 82.0f, 3, 10);
        assertEquals("persistent car 0 km/h beats delayed Google closing pace -> stays 0 ft", 0.0f, TurnFormat.getTbtDistance());

        TurnFormat.onNextTurn(4, 2, 90);
        TurnFormat.setMockNowForTest(140000L);
        TurnFormat.onVehicleSpeed(0, true);
        TurnFormat.onVehicleSpeed(0, false); // invalid reading clears prior 0 km/h
        TurnFormat.onNextTurnDistance(40, 131, 3);
        TurnFormat.setMockNowForTest(141000L);
        TurnFormat.onNextTurnDistance(25, 82, 3); // closing 15 m/s >= 15 km/h
        TurnFormat.formatTBT(67, 65535, 90.0f, 82.0f, 3, 10);
        assertEquals("invalid speed cleared prior 0 km/h so fresh 15 m/s pace holds 10 ft", 10.0f, TurnFormat.getTbtDistance());

        // Without validated car speed: holds 10 ft only while Google distance is fresh and closing >= 15 km/h;
        // stops holding as soon as distance stops changing or goes stale (never lingers on sRecentSpeed EMA)
        TurnFormat.resetTrapForTest();
        TurnFormat.onStatus(1);
        TurnFormat.onNextTurn(4, 2, 90);
        TurnFormat.setMockNowForTest(100000L);
        TurnFormat.onNextTurnDistance(40, 131, 3);
        TurnFormat.setMockNowForTest(101000L);
        TurnFormat.onNextTurnDistance(32, 105, 3); // 8 m/s
        TurnFormat.setMockNowForTest(102000L);
        TurnFormat.onNextTurnDistance(24, 79, 3); // 8 m/s, adj=0 -> fresh closing pace holds 10 ft
        TurnFormat.formatTBT(67, 65535, 90.0f, 79.0f, 3, 10);
        assertEquals("unvalidated: fresh closing Google pace holds 10 ft", 10.0f, TurnFormat.getTbtDistance());
        TurnFormat.setMockNowForTest(103000L);
        TurnFormat.onNextTurnDistance(24, 79, 3); // deltaM=0 (stopped); EMA sRecentSpeed still 5.6 m/s >= 4.17!
        TurnFormat.formatTBT(67, 65535, 90.0f, 79.0f, 3, 10);
        assertEquals("unvalidated: stopped Google distance releases to 0 ft immediately despite EMA", 0.0f, TurnFormat.getTbtDistance());

        TurnFormat.onNextTurn(4, 1, 270);
        TurnFormat.setMockNowForTest(110000L);
        TurnFormat.onNextTurnDistance(40, 131, 3);
        TurnFormat.setMockNowForTest(111000L);
        TurnFormat.onNextTurnDistance(25, 82, 3); // 15 m/s -> holds 10 ft
        TurnFormat.formatTBT(70, 65535, 270.0f, 82.0f, 3, 10);
        assertEquals("unvalidated: holds 10 ft while fresh", 10.0f, TurnFormat.getTbtDistance());
        TurnFormat.setMockNowForTest(113500L); // 2.5 s with no Google distance report
        TurnFormat.formatTBT(70, 65535, 270.0f, 82.0f, 3, 10);
        assertEquals("unvalidated: stale Google report releases 10 ft to 0 ft", 0.0f, TurnFormat.getTbtDistance());
        // The stop line: 28 m before a street turn
        TurnFormat.onNextTurn(4, 2, 90);
        TurnFormat.onNextTurnDistance(68, 68, 2);
        TurnFormat.formatTBT(67, 65535, 90.0f, 0.0f, 2, 32);
        assertEquals("street turn: 68 - 28 = 40 m -> 150 ft", 150.0f, TurnFormat.getTbtDistance());
        // An exit keeps Google's distance (the car marks exits elsewhere)
        TurnFormat.onNextTurn(8, 2, -1);
        TurnFormat.onNextTurnDistance(30, 30, 2);
        TurnFormat.formatTBT(81, 65535, 90.0f, 0.0f, 2, 32);
        assertEquals("exit: Google's 30 m, 100 ft", 100.0f, TurnFormat.getTbtDistance());
        // So does a roundabout
        TurnFormat.onNextTurn(13, 2, 90);
        TurnFormat.onNextTurnDistance(30, 30, 2);
        TurnFormat.formatTBT(195, 65535, 90.0f, 0.0f, 2, 32);
        assertEquals("roundabout: Google's 30 m, 100 ft", 100.0f, TurnFormat.getTbtDistance());
        // A slight turn at freeway speed (the freeway window) keeps Google's distance
        TurnFormat.resetTrapForTest();
        TurnFormat.onStatus(1);
        TurnFormat.onNextTurn(3, 2, 45);
        long t = 50000L;
        TurnFormat.setMockNowForTest(t);
        TurnFormat.onNextTurnDistance(1500, 1500, 2);
        for (int i = 0; i < 6; i++) {
            t += 1000; TurnFormat.setMockNowForTest(t);
            TurnFormat.onNextTurnDistance(1500 - 30 * (i + 1), 1500 - 30 * (i + 1), 2);
        }
        TurnFormat.formatTBT(66, 65535, 45.0f, 0.0f, 2, 32);
        assertEquals("slight turn at freeway speed: in the freeway window", 13, TurnFormat.getTbtDisplayType());
        assertEquals("slight turn at freeway speed: Google's 1,320 m, 0.8 mi", 0.8f, TurnFormat.getTbtDistance());
        // A ramp at street speed counts to the stop line like a turn
        TurnFormat.resetTrapForTest();
        TurnFormat.onStatus(1);
        t += 10000; TurnFormat.setMockNowForTest(t);
        TurnFormat.onNextTurn(7, 2, -1);
        TurnFormat.onNextTurnDistance(120, 120, 2);
        for (int i = 0; i < 4; i++) {
            t += 1000; TurnFormat.setMockNowForTest(t);
            TurnFormat.onNextTurnDistance(120 - 13 * (i + 1), 120 - 13 * (i + 1), 2);
        }
        TurnFormat.formatTBT(66, 65535, 45.0f, 0.0f, 2, 32);
        assertEquals("ramp at street speed: 68 - 28 = 40 m, 150 ft", 150.0f, TurnFormat.getTbtDistance());
        // So does a slight turn the phone types as an on-ramp
        TurnFormat.resetTrapForTest();
        TurnFormat.onStatus(1);
        t += 10000; TurnFormat.setMockNowForTest(t);
        TurnFormat.onRawManeuver(13, -1, -1);
        TurnFormat.onNextTurn(3, 1, 315);
        TurnFormat.onNextTurnDistance(120, 120, 2);
        for (int i = 0; i < 4; i++) {
            t += 1000; TurnFormat.setMockNowForTest(t);
            TurnFormat.onNextTurnDistance(120 - 13 * (i + 1), 120 - 13 * (i + 1), 2);
        }
        TurnFormat.formatTBT(66, 65535, 315.0f, 0.0f, 2, 32);
        assertEquals("on-ramp slight left at street speed: 68 - 28 = 40 m, 150 ft", 150.0f, TurnFormat.getTbtDistance());
        // A ramp at freeway speed keeps Google's distance
        TurnFormat.resetTrapForTest();
        TurnFormat.onStatus(1);
        t += 10000; TurnFormat.setMockNowForTest(t);
        TurnFormat.onNextTurn(7, 2, -1);
        TurnFormat.onNextTurnDistance(248, 248, 2);
        for (int i = 0; i < 6; i++) {
            t += 1000; TurnFormat.setMockNowForTest(t);
            TurnFormat.onNextTurnDistance(248 - 30 * (i + 1), 248 - 30 * (i + 1), 2);
        }
        TurnFormat.formatTBT(66, 65535, 45.0f, 0.0f, 2, 32);
        assertEquals("ramp at freeway speed: Google's 68 m, 200 ft", 200.0f, TurnFormat.getTbtDistance());
        TurnFormat.setMockNowForTest(null);
    }

    /** One maneuver's frame at a distance (metres, a second after the last), smooth off: the type formatTBT sends. */
    /** The cluster's frame for one maneuver (event, side, GPM's icon) at a distance, after a fresh start. */
    /** A navigation state dump ("S <len> <hex>") with a step and these destinations (null: no address). */
    private static String stopDump(String... addrs) {
        java.io.ByteArrayOutputStream b = new java.io.ByteArrayOutputStream();
        b.write(0x0a); b.write(2); b.write(0x08); b.write(1);          // field 1, the step
        for (String a : addrs) {
            byte[] e = a == null ? new byte[] {0x12, 0} : null;             // an entry with only a station
            if (a != null) {
                byte[] s = a.getBytes();
                e = new byte[s.length + 2];
                e[0] = 0x0a; e[1] = (byte) s.length;
                System.arraycopy(s, 0, e, 2, s.length);
            }
            b.write(0x12); b.write(e.length);
            b.write(e, 0, e.length);
        }
        return dumpOf(b.toByteArray(), -1);
    }

    private static String dumpOf(byte[] d, int cutTo) {
        int n = cutTo < 0 ? d.length : cutTo;
        StringBuilder h = new StringBuilder();
        for (int i = 0; i < n; i++) h.append(String.format("%02x", d[i] & 0xff));
        return "S " + d.length + " " + h;
    }

    /** The trip's stop order from the phone's destinations, and the second stop's "2" flag. */
    private static void testStopOrder() {
        System.out.println("Testing the trip's stop order and the second stop's flag...");
        TurnFormat.setArHudFlagForTest(true);
        TurnFormat.resetStopOrder();
        int logs = TurnFormat.stopLogsForTest();
        LaneLogger.onNavDump(stopDump("stop one", "stop two", "home"));
        assertEquals("a new trip: the next stop is the first", 1, TurnFormat.stopOrder());
        assertEquals("the first stop keeps the 1 flag (right)", 116, TurnFormat.stopFlag(116));
        LaneLogger.onNavDump(stopDump("stop one", "stop two", "home"));
        assertEquals("the same list again: still the first", 1, TurnFormat.stopOrder());
        assertEquals("the start said once, the same list not", logs + 1, TurnFormat.stopLogsForTest());
        LaneLogger.onNavDump(stopDump("stop two", "home"));
        assertEquals("the first stop left the list and the second moved up: the second stop", 2, TurnFormat.stopOrder());
        assertEquals("the second stop's flag, centre", 118, TurnFormat.stopFlag(115));
        assertEquals("the second stop's flag, right", 119, TurnFormat.stopFlag(116));
        assertEquals("the second stop's flag, left", 120, TurnFormat.stopFlag(117));
        assertEquals("a destination's flag is unchanged", 113, TurnFormat.stopFlag(113));
        assertEquals("a turn is unchanged", 67, TurnFormat.stopFlag(67));
        assertEquals("a 3D code is unchanged", 13, TurnFormat.stopFlag(13));
        TurnFormat.setArHudFlagForTest(false);
        assertEquals("with the car-style format off, GPM's own 1 flag", 116, TurnFormat.stopFlag(116));
        TurnFormat.setArHudFlagForTest(true);
        LaneLogger.onNavDump(stopDump("stop two", "home"));
        assertEquals("the same list again: still the second", 2, TurnFormat.stopOrder());
        LaneLogger.onNavDump("S 3 0a01");
        assertEquals("a dump with no destinations changes nothing", 2, TurnFormat.stopOrder());
        LaneLogger.onNavDump("S 9 zz");
        LaneLogger.onNavDump("S");
        LaneLogger.onNavDump(null);
        assertEquals("malformed dumps change nothing", 2, TurnFormat.stopOrder());
        // a stop added after the next one can't be told from a new trip that starts at the same stop
        LaneLogger.onNavDump(stopDump("stop two", "stop three", "home"));
        assertEquals("a stop added after the next one: 1, GPM's own flag", 1, TurnFormat.stopOrder());
        // three stops on the way: the third is 3, which keeps GPM's 1 flag
        TurnFormat.resetStopOrder();
        LaneLogger.onNavDump(stopDump("stop one", "stop two", "stop three", "home"));
        LaneLogger.onNavDump(stopDump("stop two", "stop three", "home"));
        LaneLogger.onNavDump(stopDump("stop three", "home"));
        assertEquals("the second passed: the third", 3, TurnFormat.stopOrder());
        assertEquals("the third stop keeps the 1 flag (the car has no 3)", 116, TurnFormat.stopFlag(116));
        LaneLogger.onNavDump(stopDump("elsewhere", "home"));
        assertEquals("a list whose first entry was not next in the last: a new trip", 1, TurnFormat.stopOrder());
        // the stops reordered on the phone: the second now first is not a passed stop
        TurnFormat.resetStopOrder();
        LaneLogger.onNavDump(stopDump("stop one", "stop two", "home"));
        LaneLogger.onNavDump(stopDump("stop two", "stop one", "home"));
        assertEquals("the stops reordered: 1", 1, TurnFormat.stopOrder());
        assertEquals("the stops reordered: GPM's 1 flag", 116, TurnFormat.stopFlag(116));
        // the first gone and a stop added at the same time: not taken as passed
        TurnFormat.resetStopOrder();
        LaneLogger.onNavDump(stopDump("stop one", "stop two", "home"));
        LaneLogger.onNavDump(stopDump("stop two", "stop three", "home"));
        assertEquals("the first gone and another added: 1", 1, TurnFormat.stopOrder());
        // entries without an address can't be told apart: start again
        LaneLogger.onNavDump(stopDump(null, "stop two", "home"));
        LaneLogger.onNavDump(stopDump("stop two", "home"));
        assertEquals("the stop that went had no address: the first", 1, TurnFormat.stopOrder());
        // the first entry without an address, the same list over and over: said once, not on every dump
        logs = TurnFormat.stopLogsForTest();
        LaneLogger.onNavDump(stopDump(null, "home"));
        LaneLogger.onNavDump(stopDump(null, "home"));
        LaneLogger.onNavDump(stopDump(null, "home"));
        assertEquals("a list starting without an address, repeated: said once", logs + 1, TurnFormat.stopLogsForTest());
        assertEquals("a list starting without an address: 1", 1, TurnFormat.stopOrder());

        // The end of guidance starts again at 1: a cancelled trip's order doesn't reach the next trip
        // (nor another app's, which sends no list), even one that starts at the old second stop
        TurnFormat.resetStopOrder();
        TurnFormat.onStatus(1);
        LaneLogger.onNavDump(stopDump("stop one", "stop two", "home"));
        LaneLogger.onNavDump(stopDump("stop two", "home"));
        assertEquals("guiding, the first passed: 2", 2, TurnFormat.stopOrder());
        logs = TurnFormat.stopLogsForTest();
        TurnFormat.onStatus(2);
        assertEquals("guidance ended: 1", 1, TurnFormat.stopOrder());
        assertEquals("guidance ended: GPM's 1 flag", 117, TurnFormat.stopFlag(117));
        TurnFormat.onStatus(2);
        assertEquals("guidance ended: said once", logs + 1, TurnFormat.stopLogsForTest());
        TurnFormat.onStatus(1);
        LaneLogger.onNavDump("S 3 0a01");
        assertEquals("another app's guidance, dumps without a list: 1", 1, TurnFormat.stopOrder());
        assertEquals("another app's stop: GPM's 1 flag", 116, TurnFormat.stopFlag(116));
        LaneLogger.onNavDump(stopDump("stop two", "stop three", "home"));
        assertEquals("a new trip that starts at the old second stop: 1", 1, TurnFormat.stopOrder());
        TurnFormat.onStatus(2);
        TurnFormat.onStatus(1);
        LaneLogger.onNavDump(stopDump("stop two", "home"));
        assertEquals("a new trip with the old trip's last stops: 1", 1, TurnFormat.stopOrder());
        TurnFormat.onStatus(3);
        LaneLogger.onNavDump(stopDump("home"));
        assertEquals("rerouting is still guiding: the stop passed counts", 2, TurnFormat.stopOrder());
        TurnFormat.onStatus(2);
        TurnFormat.resetStopOrder();
        TurnFormat.onStatus(1);
        LaneLogger.onNavDump(stopDump("stop one", "stop two", "home"));
        LaneLogger.onNavDump(stopDump("stop two", "home"));
        // a dump cut short keeps the whole entries before the cut
        TurnFormat.resetStopOrder();
        LaneLogger.onNavDump(stopDump("stop one", "stop two", "home"));
        String full = stopDump("stop two", "home");
        int n = Integer.parseInt(full.split(" ")[1]);
        byte[] whole = LaneLogger.hexToBytes(full.split(" ")[2]);
        LaneLogger.onNavDump(dumpOf(whole, n - 3));
        assertEquals("a dump cut inside its last entry: the whole ones count", 2, TurnFormat.stopOrder());
        LaneLogger.onNavDump(full);
        assertEquals("then the whole list: the same, still 2", 2, TurnFormat.stopOrder());
        // cut lists compared as far as both are known
        TurnFormat.resetStopOrder();
        String three = stopDump("stop one", "stop two", "stop three", "home");
        byte[] b3 = LaneLogger.hexToBytes(three.split(" ")[2]);
        LaneLogger.onNavDump(dumpOf(b3, Integer.parseInt(three.split(" ")[1]) - 3));
        assertEquals("a cut first list: 1", 1, TurnFormat.stopOrder());
        LaneLogger.onNavDump(three);
        assertEquals("then the same list whole: no change", 1, TurnFormat.stopOrder());
        String rest = stopDump("stop two", "stop three", "home");
        byte[] br = LaneLogger.hexToBytes(rest.split(" ")[2]);
        LaneLogger.onNavDump(dumpOf(br, Integer.parseInt(rest.split(" ")[1]) - 3));
        assertEquals("the first passed, the new list cut: 2", 2, TurnFormat.stopOrder());
        TurnFormat.resetStopOrder();
        LaneLogger.onNavDump(three);
        String swapped = stopDump("stop two", "stop one", "stop three", "home");
        byte[] bs = LaneLogger.hexToBytes(swapped.split(" ")[2]);
        LaneLogger.onNavDump(dumpOf(bs, Integer.parseInt(swapped.split(" ")[1]) - 3));
        assertEquals("reordered, the new list cut: 1", 1, TurnFormat.stopOrder());
        // a new session starts again at 1, even with the list the last one ended on
        TurnFormat.onDisconnect(null);
        LaneLogger.onNavDump(stopDump("stop two", "home"));
        assertEquals("after a disconnect: the first again", 1, TurnFormat.stopOrder());
        assertEquals("after a disconnect: the 1 flag", 117, TurnFormat.stopFlag(117));

        // The flag goes out as GPM gives it: the main display outside and inside the window, the arrival
        // under 20 m, and the HUD list the same way as for the first stop's flag
        long[] t = {900000L};
        TurnFormat.setArHudFlagForTest(true);
        assertEquals("the second stop's flag outside the window", 119, cardAt(t, 42, 19, 2, 800, 119));
        TurnFormat.onNextTurnDistance(100, 100, 3);
        TurnFormat.formatTBT(119, 65535, 90.0f, 100.0f, 3, 32);
        assertEquals("the second stop's flag at 100 m", 119, TurnFormat.getTbtDisplayType());
        TurnFormat.onNextTurnDistance(19, 19, 3);
        TurnFormat.formatTBT(119, 65535, 90.0f, 19.0f, 3, 32);
        assertEquals("the second stop under 20 m: arrived", 3, TurnFormat.getTbtDisplayType());
        // the HUD list takes a stop's flag as GPM gives it, the second stop's as the first's
        assertEquals("the HUD list: the first stop's flag", 116, TurnFormat.hudType(116));
        assertEquals("the HUD list: the second stop's flag", 119, TurnFormat.hudType(119));
        TurnFormat.resetStopOrder();
        System.out.println("PASS: the trip's stop order, the second stop's 2 flag, and the flag through to the cluster.");
    }

    private static int cardAt(long[] t, int rawType, int event, int side, int meters, int gpmType) {
        TurnFormat.onStatus(0);
        TurnFormat.onStatus(1);
        t[0] += 10000;
        TurnFormat.setMockNowForTest(t[0]);
        if (rawType >= 0) TurnFormat.onRawManeuver(rawType, -1, -1);
        TurnFormat.onNextTurn(event, side, -1);
        return frameAt(t, meters, gpmType);
    }

    /**
     * Outside its window a maneuver shows the car's own flat card where GPM's projection icon is
     * another picture; inside the window the 3D codes stay, and the HUD list keeps the icon.
     */
    private static void testCarCards() {
        System.out.println("Testing the car's own flat cards outside the window...");
        TurnFormat.resetTrapForTest();
        TurnFormat.resetFlagCachesForTest();
        android.os.SystemProperties.clearForTest();
        TurnFormat.setArHudFlagForTest(true);
        TurnFormat.setArSmoothFlagForTest(false);
        long[] t = {200000L};

        // Freeway exits (OFF_RAMP, and the phone's off-ramp types the bridge made slight turns)
        // GPM on a North American unit sends the car navigation's exit cards (GPM's region rule)
        assertEquals("exit right outside the window: the car's exit card", 164, cardAt(t, -1, 8, 2, 2500, 164));
        assertEquals("exit right: the HUD list keeps GPM's icon", 164, TurnFormat.hudType(164));
        assertEquals("exit right inside the window: the car's 17", 17, frameAt(t, 1500, 164));
        assertEquals("exit left outside the window", 165, cardAt(t, -1, 8, 1, 2500, 165));
        assertEquals("exit left inside the window: 18", 18, frameAt(t, 1500, 165));
        assertEquals("exit with no side keeps GPM's card, 163 (a plain arrow)", 163, cardAt(t, -1, 8, 0, 2500, 163));
        assertEquals("exit with no side inside the window: GPM's 163 still", 163, frameAt(t, 1500, 163));
        // A unit outside GPM's exit rule (told at GPM's start, before any maneuver): GPM's
        // overpass pictures, as GPM sends there, on the card and for the HUD
        TurnFormat.setExitCards(81);
        assertEquals("GPM's exits: exit right outside the window keeps 81", 81, cardAt(t, -1, 8, 2, 2500, 81));
        assertEquals("GPM's exits: exit left keeps 82", 82, cardAt(t, -1, 8, 1, 2500, 82));
        assertEquals("GPM's exits: a slight off-ramp outside the window is 81", 81, cardAt(t, 22, 3, 2, 2500, 66));
        assertEquals("GPM's exits: the HUD gets 81 for it", 81, TurnFormat.hudType(66));
        TurnFormat.setExitCards(164);
        assertEquals("the car navigation's exits: a slight off-ramp is 164 again", 164, cardAt(t, 22, 3, 2, 2500, 66));
        assertEquals("the car navigation's exits: the HUD gets 164 for it", 164, TurnFormat.hudType(66));
        assertEquals("OFF_RAMP_NORMAL_RIGHT outside", 164, cardAt(t, 24, 8, 2, 2500, 164));
        assertEquals("OFF_RAMP_SLIGHT_RIGHT (a slight turn to the bridge) outside", 164, cardAt(t, 22, 3, 2, 2500, 66));
        assertEquals("OFF_RAMP_SLIGHT_RIGHT: the HUD list's exit card", 164, TurnFormat.hudType(66));
        assertEquals("OFF_RAMP_SLIGHT_LEFT outside", 165, cardAt(t, 21, 3, 1, 2500, 71));
        assertEquals("OFF_RAMP_SLIGHT_LEFT: the HUD list's exit card", 165, TurnFormat.hudType(71));
        assertEquals("the turns-ahead rows: the car navigation's exit card", 164, TurnFormat.getAheadType(8, 2));
        assertEquals("the turns-ahead rows: exit left", 165, TurnFormat.getAheadType(8, 1));
        assertEquals("the turns-ahead rows: exit with no side, a plain arrow", 163, TurnFormat.getAheadType(8, 0));
        TurnFormat.setExitCards(81);
        assertEquals("GPM's exits: the turns-ahead rows keep 81", 81, TurnFormat.getAheadType(8, 2));
        assertEquals("GPM's exits: 82 left", 82, TurnFormat.getAheadType(8, 1));
        assertEquals("GPM's exits: 86 with no side", 86, TurnFormat.getAheadType(8, 0));
        TurnFormat.setExitCards(0);
        assertEquals("an unknown answer is GPM's exits", 81, TurnFormat.getAheadType(8, 2));
        TurnFormat.setExitCards(164);

        // On-ramps keep GPM's ramp cards 173/174 (this cluster draws the entrance cards 161/162 as
        // a loading ring); the phone's slight on-ramps the bridge made slight turns get them too
        assertEquals("on-ramp right outside the window: GPM's ramp right", 173, cardAt(t, 16, 7, 2, 800, 173));
        assertEquals("on-ramp right: the HUD list keeps GPM's icon", 173, TurnFormat.hudType(173));
        assertEquals("on-ramp right inside the window: 13", 13, frameAt(t, 300, 173));
        assertEquals("on-ramp right inside the window: at 45", 45.0f, TurnFormat.getTbtDirection());
        assertEquals("on-ramp left outside: GPM's ramp left", 174, cardAt(t, 15, 7, 1, 800, 174));
        assertEquals("on-ramp left inside the window: at 315", 315.0f, frameDirAt(t, 300, 174));
        assertEquals("on-ramp with no side keeps GPM's icon", 172, cardAt(t, -1, 7, 0, 800, 172));
        assertEquals("ON_RAMP_SLIGHT_RIGHT (a slight turn to the bridge) outside: a ramp right", 173, cardAt(t, 14, 3, 2, 800, 66));
        assertEquals("ON_RAMP_SLIGHT_RIGHT: the HUD list's ramp icon", 173, TurnFormat.hudType(66));
        assertEquals("ON_RAMP_SLIGHT_LEFT outside: a ramp left", 174, cardAt(t, 13, 3, 1, 800, 71));
        assertEquals("ON_RAMP_SLIGHT_LEFT: the HUD list's ramp icon", 174, TurnFormat.hudType(71));
        assertEquals("the turns-ahead rows keep GPM's ramp icon", 173, TurnFormat.getAheadType(7, 2));

        // Forks (FORK, and the phone's forks the bridge's "keep" override made slight turns)
        assertEquals("fork right outside the window: the car's Y fork, right branch", 144, cardAt(t, 26, 9, 2, 2500, 173));
        assertEquals("fork right: the HUD list keeps GPM's icon", 173, TurnFormat.hudType(173));
        assertEquals("fork right inside the window: 25", 25, frameAt(t, 1500, 173));
        assertEquals("fork left outside", 145, cardAt(t, 25, 9, 1, 2500, 174));
        assertEquals("fork left inside the window: 25", 25, frameAt(t, 1500, 174));
        assertEquals("fork with no side keeps GPM's fork icon", 172, cardAt(t, -1, 9, 0, 2500, 172));
        assertEquals("FORK_LEFT made a slight turn outside", 145, cardAt(t, 25, 3, 1, 2500, 71));
        assertEquals("FORK_LEFT made a slight turn: the HUD list's fork icon", 174, TurnFormat.hudType(71));
        assertEquals("FORK_RIGHT made a slight turn outside", 144, cardAt(t, 26, 3, 2, 2500, 66));
        assertEquals("the turns-ahead rows keep GPM's fork icon", 174, TurnFormat.getAheadType(9, 1));

        // Keeps: the phone's KEEP_RIGHT/KEEP_LEFT (slight turns to the bridge); slight turns stay.
        // Inside the window a keep is the split with its side lit, as a fork: never the straight arrow
        assertEquals("keep right outside the window: the car's bear-right card", 147, cardAt(t, 4, 3, 2, 800, 66));
        assertEquals("keep right: the HUD list keeps GPM's icon", 66, TurnFormat.hudType(66));
        assertEquals("keep right: the lanes are told it's a keep right", 2, TurnFormat.laneTurnForTest()[5]);
        assertEquals("keep right inside the window: the split", 25, frameAt(t, 300, 66));
        assertEquals("keep right inside the window: its right side", 90.0f, TurnFormat.getTbtDirection());
        assertEquals("keep left outside", 149, cardAt(t, 3, 3, 1, 800, 71));
        assertEquals("keep left: the lanes are told it's a keep left", 1, TurnFormat.laneTurnForTest()[5]);
        assertEquals("keep left inside the window: the split", 25, frameAt(t, 300, 71));
        assertEquals("keep left inside the window: its left side", 270.0f, TurnFormat.getTbtDirection());
        assertEquals("TURN_SLIGHT_LEFT outside keeps 71", 71, cardAt(t, 5, 3, 1, 800, 71));
        assertEquals("TURN_SLIGHT_LEFT: not a keep for the lanes", 0, TurnFormat.laneTurnForTest()[5]);
        assertEquals("TURN_SLIGHT_LEFT inside the window: at 315, as before", 315.0f, frameDirAt(t, 300, 71));
        assertEquals("TURN_SLIGHT_RIGHT inside the window: at 45, as before", 45.0f, slightDirAt(t, 6, 2, 66));
        assertEquals("ON_RAMP_SLIGHT_RIGHT inside the window: at 45, as before", 45.0f, slightDirAt(t, 14, 2, 66));
        cardAt(t, 21, 3, 1, 2500, 71);
        assertEquals("OFF_RAMP_SLIGHT_LEFT: not a keep", 0, TurnFormat.keepForTest());
        assertEquals("a slight turn with no dump keeps 66", 66, cardAt(t, -1, 3, 2, 800, 66));
        assertEquals("a slight turn with no dump: not a keep for the lanes", 0, TurnFormat.laneTurnForTest()[5]);
        assertEquals("a slight turn with no dump inside the window: at 45, as before", 45.0f, frameDirAt(t, 300, 66));
        assertEquals("a keep right with a left side: not a keep, at 315", 315.0f, slightDirAt(t, 4, 1, 71));

        // The phone's step after the callback (the order varies) still makes it a keep
        TurnFormat.onStatus(0);
        TurnFormat.onStatus(1);
        t[0] += 10000;
        TurnFormat.setMockNowForTest(t[0]);
        TurnFormat.onNextTurn(3, 1, -1);
        TurnFormat.onRawManeuver(3, -1, -1);
        assertEquals("keep left after the callback: the split's left side", 270.0f, frameDirAt(t, 300, 71));
        assertEquals("keep left after the callback: no other road", 0, TurnFormat.getTbtSideStreet());
        // ...and the next step to the other side doesn't undo it before its own callback
        TurnFormat.onRawManeuver(6, -1, -1);
        assertEquals("the next maneuver's step to the right: the keep left holds", 1, TurnFormat.keepForTest());
        TurnFormat.onNextTurn(3, 2, -1);
        assertEquals("its callback: a slight right, not a keep", 0, TurnFormat.keepForTest());
        assertEquals("the slight right inside the window: at 45", 45.0f, frameDirAt(t, 300, 66));
        // A keep step long after the slight right began is the next maneuver's, before its distance:
        // the slight right's last frames stay at 45
        t[0] += 2000;
        TurnFormat.setMockNowForTest(t[0]);
        TurnFormat.onRawManeuver(4, -1, -1);
        assertEquals("a keep right step 3 s into a slight right: not a keep", 0, TurnFormat.keepForTest());
        assertEquals("the slight right's last frame: still at 45", 45.0f, frameDirAt(t, 6, 66));
        TurnFormat.onNextTurn(4, 2, -1);
        assertEquals("a turn after it: no keep", 0, TurnFormat.keepForTest());

        // A keep whose first frame inside the window went out before its step came: the split from then on
        TurnFormat.onStatus(0);
        TurnFormat.onStatus(1);
        t[0] += 10000;
        TurnFormat.setMockNowForTest(t[0]);
        TurnFormat.onNextTurn(3, 2, -1);
        assertEquals("a slight right inside the window, no step yet: at 45", 45.0f, frameDirAt(t, 300, 66));
        TurnFormat.onRawManeuver(4, -1, -1);
        assertEquals("its step says keep right: the split", 25, frameAt(t, 292, 66));
        assertEquals("its step says keep right: the right side", 90.0f, TurnFormat.getTbtDirection());

        // The next maneuver's step (an exit to the same side) a frame before its distance: the keep
        // stays the split to the end; the distance rise and the callback make it the exit
        TurnFormat.onStatus(0);
        TurnFormat.onStatus(1);
        t[0] += 10000;
        TurnFormat.setMockNowForTest(t[0]);
        TurnFormat.onRawManeuver(4, -1, -1);
        TurnFormat.onNextTurn(3, 2, -1);
        assertEquals("keep right at 100 m: the split's right side", 90.0f, frameDirAt(t, 100, 66));
        assertEquals("keep right at 10 m: the split's right side", 90.0f, frameDirAt(t, 10, 66));
        TurnFormat.onRawManeuver(22, -1, -1);
        TurnFormat.onNextTurn(3, 2, -1);
        assertEquals("the exit's step with the keep's distance: still the split", 90.0f, frameDirAt(t, 6, 66));
        t[0] += 1000;
        TurnFormat.setMockNowForTest(t[0]);
        TurnFormat.onRawManeuver(22, -1, -1);
        TurnFormat.onNextTurnDistance(1800, 1800, 0);
        TurnFormat.onRawManeuver(22, -1, -1);
        TurnFormat.onNextTurn(3, 2, -1);
        assertEquals("the exit's distance and callback: not a keep", 0, TurnFormat.keepForTest());
        TurnFormat.onStatus(0);
        TurnFormat.onStatus(1);
        t[0] += 10000;
        TurnFormat.setMockNowForTest(t[0]);
        TurnFormat.onRawManeuver(4, -1, -1);
        TurnFormat.setMockNowForTest(t[0] + TurnFormat.RAW_FRESH_MS + 1);
        TurnFormat.onNextTurn(3, 2, -1);
        t[0] += TurnFormat.RAW_FRESH_MS + 1;
        assertEquals("a stale keep right is a slight turn", 66, frameAt(t, 800, 66));

        // The phone repeats the dump and the callback every second: the card holds while outside
        TurnFormat.onStatus(0);
        TurnFormat.onStatus(1);
        for (int k = 0; k < 6; k++) {
            t[0] += 1000;
            TurnFormat.setMockNowForTest(t[0]);
            TurnFormat.onRawManeuver(4, -1, -1);
            TurnFormat.onNextTurn(3, 2, -1);
            TurnFormat.onNextTurnDistance(1000 - 20 * k, 1000 - 20 * k, 0);
            TurnFormat.formatTBT(66, 65535, 45.0f, 1000 - 20 * k, 0, 32);
            assertEquals("keep right, repeat " + k + ": the card holds", 147, TurnFormat.getTbtDisplayType());
        }
        assertEquals("the turns-ahead rows keep GPM's slight-turn icon", 66, TurnFormat.getAheadType(3, 2));

        // Other maneuvers keep GPM's icon outside the window
        assertEquals("a right turn outside keeps 67", 67, cardAt(t, 8, 4, 2, 800, 67));
        assertEquals("a slight right outside keeps 66", 66, cardAt(t, 6, 3, 2, 800, 66));
        assertEquals("a destination outside keeps its flag", 113, cardAt(t, 42, 19, 2, 800, 113));

        // With the car-style format off, GPM's own icons go out unchanged
        TurnFormat.onStatus(0);
        TurnFormat.onStatus(1);
        TurnFormat.setArHudFlagForTest(false);
        TurnFormat.onNextTurn(8, 2, -1);
        TurnFormat.onNextTurnDistance(2500, 2500, 0);
        TurnFormat.formatTBT(81, 65535, 90.0f, 2500.0f, 0, 32);
        assertEquals("format off: GPM's exit icon", 81, TurnFormat.getTbtDisplayType());

        TurnFormat.onStatus(0);
        TurnFormat.setMockNowForTest(null);
        TurnFormat.resetTrapForTest();
        TurnFormat.setArHudFlagForTest(true);
        System.out.println("PASS: the car's own flat cards outside the window.");
    }

    /**
     * Ferries: every Android Auto ferry type reaches GPM as FERRY_BOAT (16), which GPM shows as its
     * ferry card 176, as the car's own navigation does (it has no 3D ferry view). The card stays
     * 176 outside and inside the window, on the HUD list and in the turns-ahead rows.
     */
    private static void testFerry() {
        System.out.println("Testing ferries...");
        TurnFormat.resetTrapForTest();
        TurnFormat.resetFlagCachesForTest();
        android.os.SystemProperties.clearForTest();
        TurnFormat.setArHudFlagForTest(true);
        TurnFormat.setArSmoothFlagForTest(false);
        long[] t = {300000L};
        int[][] ferries = {
            // raw type, side
            {37, 0}, {38, 0}, {47, 1}, {48, 2}, {49, 1}, {50, 2},
        };
        for (int[] f : ferries) {
            assertEquals("ferry type " + f[0] + " reaches GPM as FERRY_BOAT", 16, TurnFormat.bridgeEvent(f[0]));
            assertEquals("ferry type " + f[0] + " outside the window: 176", 176, cardAt(t, f[0], 16, f[1], 800, 176));
            assertEquals("ferry type " + f[0] + " outside: a card's side street", 65535, TurnFormat.getTbtSideStreet());
            assertEquals("ferry type " + f[0] + ": the HUD list's 176", 176, TurnFormat.hudType(176));
            assertEquals("ferry type " + f[0] + " inside the window: still 176", 176, frameAt(t, 300, 176));
            assertEquals("ferry type " + f[0] + " inside: a card's side street", 65535, TurnFormat.getTbtSideStreet());
            assertEquals("ferry type " + f[0] + " at the terminal: still 176", 176, frameAt(t, 10, 176));
        }
        assertEquals("turns-ahead ferry boat: 176", 176, TurnFormat.getAheadType(16, 0));
        assertEquals("turns-ahead ferry train: 176", 176, TurnFormat.getAheadType(17, 2));
        TurnFormat.onStatus(0);
        TurnFormat.setMockNowForTest(null);
        TurnFormat.resetTrapForTest();
        System.out.println("PASS: ferries are 176 throughout.");
    }

    /** A cluster handler that keeps what it is given: the delayed runnables and the messages. */
    static class RecordingHandler extends android.os.Handler {
        final java.util.List<Runnable> delayed = new java.util.ArrayList<Runnable>();
        final java.util.List<Long> delays = new java.util.ArrayList<Long>();
        int resends = 0;

        @Override
        public boolean post(Runnable r) {
            delayed.add(r);
            delays.add(0L);
            return true;
        }

        @Override
        public boolean postDelayed(Runnable r, long delayMillis) {
            delayed.add(r);
            delays.add(delayMillis);
            return true;
        }

        @Override
        public void removeCallbacks(Runnable r) {
            int i;
            while ((i = delayed.indexOf(r)) >= 0) {
                delayed.remove(i);
                delays.remove(i);
            }
        }

        @Override
        public boolean sendMessage(android.os.Message m) {
            if (m != null && m.what == 3) resends++;
            return true;
        }

        /** Runs what is pending (the poller re-posts itself for the next round). */
        void runPending() {
            java.util.List<Runnable> now = new java.util.ArrayList<Runnable>(delayed);
            delayed.clear();
            delays.clear();
            for (Runnable r : now) r.run();
        }
    }

    /** One frame as GPM's updateTBTInfo makes it: format, then send. */
    private static void sendFrame(FakeCluster c, int gpmType, float dir, int meters) {
        sendFrame(c, gpmType, dir, meters, 0);
    }

    /** As GPM's updateTBTInfo: GPM's combined side street in, TurnFormat's (getTbtCombi) out. */
    private static void sendFrame(FakeCluster c, int gpmType, float dir, int meters, int gpmCombi) {
        TurnFormat.onNextTurnDistance(meters, meters, 0);
        TurnFormat.formatTBT(gpmType, 65535, dir, meters, 0, gpmCombi, 0, 32);
        TurnFormat.sendTBT(c, TurnFormat.getTbtDisplayType(), TurnFormat.getTbtSideStreet(), TurnFormat.getTbtDirection(),
                TurnFormat.getTbtDistance(), 0, TurnFormat.getTbtCombi(), TurnFormat.getTbtScale(), TurnFormat.getTbtBar(),
                TurnFormat.getTbtBarErr());
    }

    /**
     * The cluster probe (debug.eg.tbt_probe): unset or empty, nothing changes; set while guidance
     * is active, every frame and the HUD's current row carry exactly its code and angle at the
     * real distance, and a change of the switch re-sends the frame at the next poll.
     */
    private static void testProbe() {
        System.out.println("Testing the cluster probe...");
        TurnFormat.resetTrapForTest();
        TurnFormat.resetFlagCachesForTest();
        android.os.SystemProperties.clearForTest();
        TurnFormat.setArHudFlagForTest(true);
        TurnFormat.setArSmoothFlagForTest(false);
        long t = 400000L;
        TurnFormat.setMockNowForTest(t);
        FakeCluster c = new FakeCluster();
        RecordingHandler h = new RecordingHandler();

        assertTrue("probe value: empty is off", TurnFormat.parseProbe("") == null && TurnFormat.parseProbe(null) == null);
        assertTrue("probe value: not a number is off", TurnFormat.parseProbe("abc") == null && TurnFormat.parseProbe("12:x") == null);
        assertTrue("probe value: above 255 is off", TurnFormat.parseProbe("256") == null && TurnFormat.parseProbe("-1") == null);
        assertEquals("probe value: code alone", 178, TurnFormat.parseProbe(" 178 ")[0]);
        assertEquals("probe value: code alone, angle 0", 0, TurnFormat.parseProbe("178")[1]);
        assertEquals("probe value: code and angle", 270, TurnFormat.parseProbe("19:270")[1]);
        assertEquals("probe value: the angle mod 360", 90, TurnFormat.parseProbe("19:-270")[1]);
        assertTrue("probe value: code and angle leave side and combi unset",
                java.util.Arrays.equals(new int[]{19, 270, -1, -1}, TurnFormat.parseProbe("19:270")));
        assertTrue("probe value: three fields, the side streets",
                java.util.Arrays.equals(new int[]{13, 90, 2065, -1}, TurnFormat.parseProbe("13:90:2065")));
        assertTrue("probe value: four fields, the combined side street",
                java.util.Arrays.equals(new int[]{13, 90, 2065, 3}, TurnFormat.parseProbe(" 13 : 90 : 2065 : 3 ")));
        assertTrue("probe value: the side street's bounds", TurnFormat.parseProbe("13:90:0") != null
                && TurnFormat.parseProbe("13:90:65535")[2] == 65535 && TurnFormat.parseProbe("13:90:65536") == null
                && TurnFormat.parseProbe("13:90:-1") == null);
        assertTrue("probe value: the combined side street's bounds", TurnFormat.parseProbe("13:90:0:0") != null
                && TurnFormat.parseProbe("13:90:0:4")[3] == 4 && TurnFormat.parseProbe("13:90:0:5") == null
                && TurnFormat.parseProbe("13:90:0:-1") == null);
        assertTrue("probe value: five fields, empty fields and words are off", TurnFormat.parseProbe("13:90:1:0:0") == null
                && TurnFormat.parseProbe("13:90::0") == null && TurnFormat.parseProbe("13::") == null
                && TurnFormat.parseProbe("13:90:x") == null && TurnFormat.parseProbe("13:90:1:y") == null);
        assertEquals("probe value written back: code and angle", "19:270", TurnFormat.probeText(TurnFormat.parseProbe("19:-90")));
        assertEquals("probe value written back: all four", "13:337:16386:0", TurnFormat.probeText(TurnFormat.parseProbe("13:337:16386:0")));
        assertEquals("probe value written back: three", "13:90:2065", TurnFormat.probeText(TurnFormat.parseProbe("13:450:2065")));

        // Unset: the poller runs while guidance is active, re-sends nothing, and the frames are as without it
        TurnFormat.onStatus(1);
        TurnFormat.handleStatusReroute(h, c, null, 1);
        TurnFormat.onRawManeuver(24, -1, -1);
        TurnFormat.onNextTurn(8, 2, -1);
        for (int k = 0; k < 4; k++) h.runPending();
        assertEquals("unset: no re-send", 0, h.resends);
        assertEquals("unset: the poller keeps polling every 500 ms", 1, h.delayed.size());
        assertEquals("unset: at 500 ms", 500L, (long) h.delays.get(0));
        t += 1000; TurnFormat.setMockNowForTest(t);
        sendFrame(c, 81, 30.0f, 2500);
        assertEquals("unset: the exit card as ever", 164, c.lastDisplayType);
        sendFrame(c, 81, 30.0f, 2400, 2);
        assertEquals("unset: GPM's combined side street passes", 2, c.lastCombi);
        assertEquals("unset: nothing written back", "", android.os.SystemProperties.get(TurnFormat.PROBE_SEEN_PROP, ""));
        assertEquals("unset: the HUD list's icon as ever", 81, TurnFormat.hudType(81));
        android.os.SystemProperties.setForTest(TurnFormat.PROBE_PROP, "");
        h.runPending();
        assertEquals("empty: still no re-send", 0, h.resends);
        t += 1000; TurnFormat.setMockNowForTest(t);
        sendFrame(c, 81, 30.0f, 1500);
        assertEquals("empty: the 3D exit inside the window as ever", 17, c.lastDisplayType);

        // Set: re-sent at the next poll, then every frame carries the code, inside or outside the window
        android.os.SystemProperties.setForTest(TurnFormat.PROBE_PROP, "178");
        h.runPending();
        assertEquals("set: one re-send at the next poll", 1, h.resends);
        t += 1000; TurnFormat.setMockNowForTest(t);
        sendFrame(c, 81, 30.0f, 1400);
        assertEquals("probe 178: the code", 178, c.lastDisplayType);
        assertEquals("probe 178: a card's side street", 65535, c.lastSideStreet);
        assertEquals("probe 178: angle 0", 0.0f, c.lastDirection);
        assertEquals("probe 178: the real distance (1,400 m, 1.4 km)", 1.4f, c.lastDistance);
        assertEquals("probe 178: the HUD list's current row", 178, TurnFormat.hudType(81));
        h.runPending();
        assertEquals("unchanged: no more re-sends", 1, h.resends);
        android.os.SystemProperties.setForTest(TurnFormat.PROBE_PROP, "19:270");
        h.runPending();
        assertEquals("changed: re-sent", 2, h.resends);
        t += 1000; TurnFormat.setMockNowForTest(t);
        TurnFormat.onNextTurn(4, 1, -1);
        sendFrame(c, 70, 270.0f, 800);
        assertEquals("probe 19:270 outside a left turn's window: the code", 19, c.lastDisplayType);
        assertEquals("probe 19:270: its angle", 270.0f, c.lastDirection);
        assertEquals("probe 19:270: a 3D code's side street", 0, c.lastSideStreet);
        assertEquals("probe 19:270: the HUD list's current row", 19, TurnFormat.hudType(70));
        assertEquals("probe 19:270: written back", "19:270", android.os.SystemProperties.get(TurnFormat.PROBE_SEEN_PROP, ""));

        // Side streets: the given bits replace the usual side street, and the combined side street GPM's
        android.os.SystemProperties.setForTest(TurnFormat.PROBE_PROP, "13:90:2065:3");
        h.runPending();
        assertEquals("side streets: re-sent", 3, h.resends);
        assertEquals("side streets: written back as parsed", "13:90:2065:3", android.os.SystemProperties.get(TurnFormat.PROBE_SEEN_PROP, ""));
        t += 1000; TurnFormat.setMockNowForTest(t);
        sendFrame(c, 70, 270.0f, 780, 0);
        assertEquals("probe 13:90:2065:3: the code", 13, c.lastDisplayType);
        assertEquals("probe 13:90:2065:3: the angle", 90.0f, c.lastDirection);
        assertEquals("probe 13:90:2065:3: the side streets", 2065, c.lastSideStreet);
        assertEquals("probe 13:90:2065:3: the combined side street", 3, c.lastCombi);
        android.os.SystemProperties.setForTest(TurnFormat.PROBE_PROP, "164:0:0");
        h.runPending();
        t += 1000; TurnFormat.setMockNowForTest(t);
        sendFrame(c, 70, 270.0f, 760, 2);
        assertEquals("probe 164:0:0: a card with side street 0, as given", 0, c.lastSideStreet);
        assertEquals("probe 164:0:0: no combi given, GPM's passes", 2, c.lastCombi);
        android.os.SystemProperties.setForTest(TurnFormat.PROBE_PROP, "13:90:70000");
        h.runPending();
        assertEquals("a side street out of range: written back as off", "off", android.os.SystemProperties.get(TurnFormat.PROBE_SEEN_PROP, ""));
        t += 1000; TurnFormat.setMockNowForTest(t);
        sendFrame(c, 70, 270.0f, 740, 0);
        assertEquals("a side street out of range: the probe is off, GPM's card", 70, c.lastDisplayType);
        assertEquals("a side street out of range: the card's own side street", 65535, c.lastSideStreet);
        android.os.SystemProperties.setForTest(TurnFormat.PROBE_PROP, "19:270");
        h.runPending();
        assertEquals("each change re-sent once", 6, h.resends);

        // Moving: the probe reads as unset (re-sent, the real frame back); stopped, it is back
        TurnFormat.onVehicleSpeed(30, true);
        h.runPending();
        assertEquals("moving: re-sent without the probe", 7, h.resends);
        assertEquals("moving: nothing written back", "", android.os.SystemProperties.get(TurnFormat.PROBE_SEEN_PROP, ""));
        t += 1000; TurnFormat.setMockNowForTest(t);
        sendFrame(c, 70, 270.0f, 720);
        assertEquals("moving: GPM's left turn card", 70, c.lastDisplayType);
        assertEquals("moving: the HUD list's icon", 70, TurnFormat.hudType(70));
        TurnFormat.onVehicleSpeed(0, true);
        h.runPending();
        assertEquals("stopped: re-sent with the probe", 8, h.resends);
        t += 1000; TurnFormat.setMockNowForTest(t);
        sendFrame(c, 70, 270.0f, 710);
        assertEquals("stopped: the probe's code again", 19, c.lastDisplayType);
        TurnFormat.onVehicleSpeed(0, false);
        h.runPending();
        assertEquals("speed unknown: the probe stays", 8, h.resends);

        // Off again: re-sent, and the real frame is back
        android.os.SystemProperties.setForTest(TurnFormat.PROBE_PROP, null);
        h.runPending();
        assertEquals("off: re-sent", 9, h.resends);
        t += 1000; TurnFormat.setMockNowForTest(t);
        sendFrame(c, 70, 270.0f, 700);
        assertEquals("off: GPM's left turn card back", 70, c.lastDisplayType);
        assertEquals("off: the HUD list's icon back", 70, TurnFormat.hudType(70));

        // Guidance over: the poller stops and the probe no longer applies
        android.os.SystemProperties.setForTest(TurnFormat.PROBE_PROP, "178");
        h.runPending();
        TurnFormat.onStatus(2);
        assertEquals("guidance over: the poller is gone", 0, h.delayed.size());
        TurnFormat.formatTBT(0, 65535, 0.0f, 0.0f, 0, 0);
        assertEquals("guidance over: GPM's clear frame as ever", 0, TurnFormat.getTbtDisplayType());
        assertEquals("guidance over: the HUD list as ever", 81, TurnFormat.hudType(81));

        android.os.SystemProperties.clearForTest();
        TurnFormat.onStatus(0);
        TurnFormat.setMockNowForTest(null);
        TurnFormat.resetTrapForTest();
        System.out.println("PASS: the cluster probe.");
    }

    /** The 3D direction inside the window for a slight turn with the phone's type (rawType). */
    private static float slightDirAt(long[] t, int rawType, int side, int gpmType) {
        cardAt(t, rawType, 3, side, 800, gpmType);
        return frameDirAt(t, 300, gpmType);
    }

    private static float frameDirAt(long[] t, int meters, int gpmType) {
        frameAt(t, meters, gpmType);
        return TurnFormat.getTbtDirection();
    }

    private static int frameAt(long[] t, int meters, int gpmType) {
        t[0] += 1000;
        TurnFormat.setMockNowForTest(t[0]);
        TurnFormat.onNextTurnDistance(meters, meters, 0);
        TurnFormat.formatTBT(gpmType, 65535, 90.0f, meters, 0, 32);
        return TurnFormat.getTbtDisplayType();
    }

    private static void testWindowExitMargin() {
        System.out.println("Testing the margin before a turn's display leaves its window...");
        TurnFormat.resetTrapForTest();
        TurnFormat.resetFlagCachesForTest();
        android.os.SystemProperties.clearForTest();
        TurnFormat.setArHudFlagForTest(true);
        TurnFormat.setArSmoothFlagForTest(false);
        TurnFormat.onStatus(1);
        long[] t = {100000L};

        // A right turn (street window 483 m): in at 483, back up across the edge stays in to 533
        TurnFormat.setMockNowForTest(t[0]);
        TurnFormat.onNextTurn(4, 2, -1);
        assertEquals("street: outside at 600 m", 67, frameAt(t, 600, 67));
        assertEquals("street: in at 483 m", 13, frameAt(t, 483, 67));
        assertEquals("street: back up to 515 m stays in", 13, frameAt(t, 515, 67));
        assertEquals("street: 533 m, the margin's edge, stays in", 13, frameAt(t, 533, 67));
        assertEquals("street: 534 m is past the margin", 67, frameAt(t, 534, 67));
        assertEquals("street: coming back, 520 m is still outside", 67, frameAt(t, 520, 67));
        assertEquals("street: in again at 483 m", 13, frameAt(t, 483, 67));

        // A new maneuver starts outside: the margin is only for a display already in
        TurnFormat.onNextTurn(4, 1, -1);
        assertEquals("new maneuver at 520 m: outside", 70, frameAt(t, 520, 70));

        // An exit (freeway window 1770 m): in at 1770, back up stays in to 1820
        TurnFormat.onNextTurn(8, 2, -1);
        assertEquals("freeway: outside at 1900 m, the car's exit card", 164, frameAt(t, 1900, 81));
        assertEquals("freeway: in at 1770 m", 17, frameAt(t, 1770, 81));
        assertEquals("freeway: back up to 1805 m stays in", 17, frameAt(t, 1805, 81));
        assertEquals("freeway: 1820 m stays in", 17, frameAt(t, 1820, 81));
        assertEquals("freeway: 1821 m is past the margin", 164, frameAt(t, 1821, 81));
        assertEquals("freeway: coming back, 1790 m is still outside", 164, frameAt(t, 1790, 81));
        assertEquals("freeway: in again at 1770 m", 17, frameAt(t, 1770, 81));
        TurnFormat.onStatus(0);
        TurnFormat.setMockNowForTest(null);
        TurnFormat.setArHudFlagForTest(false);
        TurnFormat.resetTrapForTest();
    }

    private static void testWindowsAndUnits() {
        System.out.println("Testing start distances, freeway keep-left/right and the car's units...");
        TurnFormat.resetTrapForTest();
        TurnFormat.resetFlagCachesForTest();
        android.os.SystemProperties.clearForTest();
        assertEquals("street: like the car", 483, TurnFormat.windowFor(4));
        assertEquals("freeway: like the car", 1770, TurnFormat.windowFor(8));
        assertEquals("slight turn at street speed: street window", 483, TurnFormat.windowFor(3));

        // At freeway speed a slight turn or ramp is a keep-left/right: the freeway window
        TurnFormat.setArHudFlagForTest(true);
        TurnFormat.setMockNowForTest(1000L);
        TurnFormat.onNextTurn(3, 2, 45);
        TurnFormat.onNextTurnDistance(3000, 3000, 2);
        TurnFormat.setMockNowForTest(2000L);
        TurnFormat.onNextTurnDistance(2970, 2970, 2); // 30 m/s
        assertEquals("slight turn at freeway speed", 1770, TurnFormat.windowFor(3));
        assertEquals("ramp at freeway speed", 1770, TurnFormat.windowFor(7));
        assertEquals("a turn stays a street turn", 483, TurnFormat.windowFor(4));

        // Noisy speed reports around 50 mph: smoothed before entry, latched once inside the freeway window
        TurnFormat.resetTrapForTest();
        TurnFormat.onStatus(1);
        TurnFormat.onNextTurn(3, 2, -1);
        long t = 10000L;
        TurnFormat.setMockNowForTest(t);
        TurnFormat.onNextTurnDistance(1796, 1796, 2);
        t += 1000; TurnFormat.setMockNowForTest(t);
        TurnFormat.onNextTurnDistance(1768, 1768, 2); // 28 m/s -> enters 1,770 m window
        TurnFormat.formatTBT(66, 65535, 0.0f, 1.1f, 2, 32);
        assertEquals("entered freeway window as car-style keep-right", 13, TurnFormat.getTbtDisplayType());
        int m = 1768;
        float[] noisyPaces = {19.9f, 23.5f, 21.6f, 23.7f, 20.1f, 23.3f, 16.5f, 22.8f, 20.8f};
        for (float p : noisyPaces) {
            t += 1000; TurnFormat.setMockNowForTest(t);
            m -= Math.round(p);
            TurnFormat.onNextTurnDistance(m, m, 2);
            TurnFormat.formatTBT(66, 65535, 0.0f, 1.0f, 2, 32);
            assertEquals("keep-right stays inside latched window despite noisy pace " + p, 13, TurnFormat.getTbtDisplayType());
        }
        // Slowing to street pace through the junction, still latched
        while (m > 20) {
            t += 1000; TurnFormat.setMockNowForTest(t);
            m -= 10;
            TurnFormat.onNextTurnDistance(m, m, 2);
        }
        TurnFormat.formatTBT(66, 65535, 0.0f, 0.0f, 2, 32);
        assertEquals("keep-right still latched at the junction", 13, TurnFormat.getTbtDisplayType());
        // The next maneuver is the same keep-right and its distance comes first: the latch doesn't
        // carry over, so at street pace it starts outside the street window
        t += 1000; TurnFormat.setMockNowForTest(t);
        TurnFormat.onNextTurnDistance(1200, 1200, 2);
        TurnFormat.onNextTurn(3, 2, -1);
        t += 1000; TurnFormat.setMockNowForTest(t);
        TurnFormat.onNextTurnDistance(1190, 1190, 2);
        TurnFormat.formatTBT(66, 65535, 0.0f, 0.7f, 2, 32);
        assertEquals("the next matching keep-right starts outside its street window", 66, TurnFormat.getTbtDisplayType());

        // New maneuver clears the latched window
        TurnFormat.onNextTurn(4, 2, -1);
        TurnFormat.onNextTurnDistance(1000, 1000, 2);
        TurnFormat.formatTBT(67, 65535, 90.0f, 0.6f, 2, 32);
        assertEquals("new maneuver starts outside its street window", 67, TurnFormat.getTbtDisplayType());

        // The car's own start distances, whatever the old window settings say
        android.os.SystemProperties.setForTest("persist.eg.tbt_win_st", "805");
        android.os.SystemProperties.setForTest("persist.eg.tbt_win_fw", "2414");
        TurnFormat.resetFlagCachesForTest();
        assertEquals("street: the car's 0.3 mi", 483, TurnFormat.windowFor(4));
        assertEquals("freeway: the car's 1.1 mi", 1770, TurnFormat.windowFor(8));

        // Units: the car's own, else Google's
        android.os.SystemProperties.clearForTest();
        TurnFormat.resetFlagCachesForTest();
        assertTrue("no car unit: Google's ft", TurnFormat.imperial(3));
        assertTrue("no car unit: Google's m", !TurnFormat.imperial(0));
        android.os.SystemProperties.setForTest("eg.car.dist_unit", "mi");
        TurnFormat.resetFlagCachesForTest();
        assertTrue("car in miles over Google's m", TurnFormat.imperial(0));
        android.os.SystemProperties.setForTest("eg.car.dist_unit", "km");
        TurnFormat.resetFlagCachesForTest();
        assertTrue("car in km over Google's ft", !TurnFormat.imperial(3));
        android.os.SystemProperties.clearForTest();
        TurnFormat.resetFlagCachesForTest();
        TurnFormat.setArHudFlagForTest(true);
        TurnFormat.resetTrapForTest();
        TurnFormat.setMockNowForTest(null);
        System.out.println("PASS: start distances, freeway keep-left/right and the car's units.");
    }

    private static void testShownDistance() {
        System.out.println("Testing one distance for the turn display, the lane box and the HUD...");
        TurnFormat.setArHudFlagForTest(true);
        TurnFormat.resetTrapForTest();
        TurnFormat.onStatus(1);
        TurnFormat.onNextTurn(4, 2, 90);
        TurnFormat.onNextTurnDistance(160, 524, 3);   // GPM's own exact feet would be 524; 160 - 28 = 132 m -> 450 ft
        TurnFormat.formatTBT(67, 65535, 90.0f, 524.0f, 3, 32);
        assertEquals("turn display: 450 ft", 450.0f, TurnFormat.getTbtDistance());
        assertEquals("lane box and HUD: the same 450 ft", 450.0f, TurnFormat.shownDistance(524.0f, 3));
        assertEquals("in feet", 3, TurnFormat.shownUnit(3));
        TurnFormat.setArHudFlagForTest(false);
        assertEquals("format off: GPM's own", 524.0f, TurnFormat.shownDistance(524.0f, 3));
        System.out.println("PASS: one distance for the turn display, the lane box and the HUD.");
    }

    private static void testIntersectionYield() {
        System.out.println("Testing that the turn display never waits for a car-navigation junction...");
        TurnFormat.resetTrapForTest();
        TurnFormat.resetFlagCachesForTest();
        LaneLogger.resetLaneDedupe();
        TurnFormat.setArHudFlagForTest(true);
        TurnFormat.setArSmoothFlagForTest(false);
        TurnFormat.onStatus(0);
        TurnFormat.onStatus(1);
        TurnFormat.setMockNowForTest(10000L);
        LaneLogger.setMockNowForTest(10000L);

        // Google turn right in 320 m (inside the 483 m street window), the car's junction in 122 m
        TurnFormat.onNextTurn(4, 2, 90);
        TurnFormat.onNextTurnDistance(320, 1050, 3);
        byte[] car = new byte[81];
        car[0] = (byte) 0xf1;
        car[1] = 2;
        car[3] = 0x01;
        car[4] = 0x01;
        car[19] = 0x01;
        car[22] = 0x03;
        LaneLogger.onCarFrameForTest(car);
        LaneLogger.onCarDistForTest(new int[]{400, 3, 0}); // ~122 m < 320 m

        TurnFormat.formatTBT(67, 65535, 90.0f, 1050.0f, 3, 32);
        assertEquals("a car junction 200 m before the turn: the 3D turn at once", 13, TurnFormat.getTbtDisplayType());
        assertTrue("... with its bar", TurnFormat.getTbtBar() > 0);
        assertEquals("... and no bar error", 0, TurnFormat.getTbtBarErr());
        float[] shown = TurnFormat.shownDisplay(1050.0f, 3);
        assertEquals("the shown distance is the turn's (320 - 28 m, 0.2 mi)", 0.2f, shown[0]);
        assertEquals("... in miles", 2.0f, shown[1]);

        // Stopped > 5 s at the junction, then the car clears it: 3D throughout
        TurnFormat.setMockNowForTest(16500L);
        LaneLogger.setMockNowForTest(16500L);
        TurnFormat.onNextTurnDistance(315, 1033, 3);
        TurnFormat.formatTBT(67, 65535, 90.0f, 1033.0f, 3, 32);
        assertEquals("a pause at the junction: still 3D", 13, TurnFormat.getTbtDisplayType());
        LaneLogger.onCarFrameForTest(new byte[]{(byte) 0xf1, 0});
        TurnFormat.onNextTurnDistance(200, 656, 3);
        TurnFormat.formatTBT(67, 65535, 90.0f, 656.0f, 3, 32);
        assertEquals("the junction cleared: still 3D", 13, TurnFormat.getTbtDisplayType());

        // A new maneuver with a junction well before it: its display starts at once too
        LaneLogger.onCarFrameForTest(car);
        LaneLogger.onCarDistForTest(new int[]{91, 0, 0});
        TurnFormat.onNextTurn(4, 1, 270);
        TurnFormat.onNextTurnDistance(298, 978, 3);
        TurnFormat.formatTBT(67, 65535, 270.0f, 978.0f, 3, 32);
        assertEquals("a new maneuver, a junction 207 m before it: 3D at once", 13, TurnFormat.getTbtDisplayType());
        TurnFormat.onNextTurn(9, 2, -1);
        TurnFormat.onNextTurnDistance(1600, 5249, 3);
        TurnFormat.formatTBT(173, 65535, 0.0f, 1.0f, 2, 32);
        assertEquals("a fork 1600 m on, a junction 1500 m before it: the 3D fork at once", 25, TurnFormat.getTbtDisplayType());

        // E4: latched freeway mode survives a speed dip
        LaneLogger.resetLaneDedupe();
        TurnFormat.onStatus(0);
        android.os.SystemProperties.setForTest("eg.car.dist_unit", "mi");
        TurnFormat.resetFlagCachesForTest();
        TurnFormat.setArHudFlagForTest(true);
        TurnFormat.resetTrapForTest();
        TurnFormat.onStatus(1);
        TurnFormat.setMockNowForTest(30000L);
        TurnFormat.onNextTurn(3, 2, 45);
        TurnFormat.onNextTurnDistance(600, 1968, 3);
        TurnFormat.setMockNowForTest(34000L);
        TurnFormat.onNextTurnDistance(480, 1575, 3); // 30 m/s -> freeway latched
        TurnFormat.formatTBT(66, 65535, 45.0f, 0.3f, 2, 32);
        assertTrue("enters freeway AR at 480 m", TurnFormat.getTbtDisplayType() < 64);
        TurnFormat.setMockNowForTest(36000L);
        TurnFormat.onNextTurnDistance(470, 1542, 3); // 5 m/s
        TurnFormat.setMockNowForTest(38000L);
        TurnFormat.onNextTurnDistance(460, 1509, 3); // 5 m/s
        TurnFormat.setMockNowForTest(40000L);
        TurnFormat.onNextTurnDistance(450, 1476, 3); // 5 m/s -> sRecentSpeed < 22.4 m/s
        TurnFormat.setMockNowForTest(42000L);
        TurnFormat.onNextTurnDistance(200, 656, 3);
        TurnFormat.formatTBT(66, 65535, 45.0f, 656.0f, 3, 32);
        assertEquals("latched freeway skips street -28 m stop offset (650 ft vs 550 ft)", 650.0f, TurnFormat.getTbtDistance());
        assertEquals("latched freeway bar over the span it started with (200*10/480 -> 40)", 40, TurnFormat.getTbtBar());
        android.os.SystemProperties.clearForTest();
        TurnFormat.resetFlagCachesForTest();

        TurnFormat.setMockNowForTest(null);
        LaneLogger.setMockNowForTest(null);
        LaneLogger.resetLaneDedupe();
        TurnFormat.resetTrapForTest();
        System.out.println("PASS: the turn display never waits for a car junction.");
    }

    private static byte[] laneFrame(int lanes) {
        byte[] car = new byte[81];
        car[0] = (byte) 0xf1;
        car[1] = (byte) lanes;
        for (int k = 0; k < lanes; k++) {
            car[3 + k] = 0x01;
            car[19 + 3 * k] = 0x01;
        }
        return car;
    }

    private static final byte[] NO_LANES = {(byte) 0xf1, 0};

    /**
     * A turn's display starts as soon as it is inside its window, whatever car junction is ahead,
     * and stays; a new maneuver, a distance jump, leaving the window and the end of guidance start
     * it afresh (windowStarted, which the bar's span is latched by).
     */
    private static void testWindowStartStays() {
        System.out.println("Testing that a turn's display starts at once in its window and stays...");
        TurnFormat.resetTrapForTest();
        TurnFormat.resetFlagCachesForTest();
        android.os.SystemProperties.clearForTest();
        LaneLogger.resetLaneDedupe();
        TurnFormat.setArHudFlagForTest(true);
        TurnFormat.setArSmoothFlagForTest(false);
        TurnFormat.onStatus(0);
        TurnFormat.onStatus(1);
        long t = 500000L;
        TurnFormat.setMockNowForTest(t);
        LaneLogger.setMockNowForTest(t);
        FakeCluster c = new FakeCluster();

        // A right turn in 320 m with the car's junction in 122 m: the 3D turn at once
        TurnFormat.onNextTurn(4, 2, -1);
        LaneLogger.onCarFrameForTest(laneFrame(2));
        LaneLogger.onCarDistForTest(new int[]{400, 3, 0});
        sendFrame(c, 67, 90.0f, 600);
        assertEquals("outside the window: the flat card", 67, c.lastDisplayType);
        assertTrue("outside: not started", !TurnFormat.windowStarted());
        sendFrame(c, 67, 90.0f, 320);
        assertEquals("inside, a car junction ahead: the 3D turn", 13, c.lastDisplayType);
        assertTrue("started", TurnFormat.windowStarted());

        // Another car junction now, well before the turn: the 3D turn stays, with its bar and its distance
        LaneLogger.onCarFrameForTest(NO_LANES);
        LaneLogger.onCarFrameForTest(laneFrame(3));
        LaneLogger.onCarDistForTest(new int[]{150, 3, 0});
        for (int m = 240; m >= 160; m -= 20) {
            sendFrame(c, 67, 90.0f, m);
            assertEquals("a car junction after the start (" + m + " m): still 3D", 13, c.lastDisplayType);
            assertTrue("... with its bar", c.lastBar > 0 && c.lastBarErr == 0);
        }
        float[] shown = TurnFormat.shownDisplay(160.0f, 0);
        assertEquals("the shown distance is the turn's (160 - 28 m, 150 m)", 150.0f, shown[0]);

        // A new maneuver starts afresh
        t += 2000; TurnFormat.setMockNowForTest(t); LaneLogger.setMockNowForTest(t);
        TurnFormat.onNextTurn(4, 1, -1);
        assertTrue("a new maneuver: not started", !TurnFormat.windowStarted());
        sendFrame(c, 70, 270.0f, 400);
        assertEquals("then the 3D turn at once", 13, c.lastDisplayType);
        assertTrue("started again", TurnFormat.windowStarted());

        // A distance jump (the next maneuver's distance first) starts afresh too, after its hold
        sendFrame(c, 70, 270.0f, 470);
        assertEquals("a jump: held", "distance-first", TurnFormat.getHoldForTest());
        assertTrue("a jump: not started", !TurnFormat.windowStarted());
        t += TurnFormat.HOLD_MAX_MS + 100; TurnFormat.setMockNowForTest(t); LaneLogger.setMockNowForTest(t);
        sendFrame(c, 70, 270.0f, 465);
        assertEquals("after a jump's hold: 3D", 13, c.lastDisplayType);
        assertTrue("started after the jump", TurnFormat.windowStarted());

        // Leaving the window (past its margin) starts afresh
        sendFrame(c, 70, 270.0f, 500);
        sendFrame(c, 70, 270.0f, 535);
        assertEquals("past the window's margin (483 + 50 m): the flat card", 70, c.lastDisplayType);
        assertTrue("outside: not started", !TurnFormat.windowStarted());
        sendFrame(c, 70, 270.0f, 480);
        assertEquals("back inside: 3D", 13, c.lastDisplayType);

        // The end of guidance clears it
        assertTrue("started before the end", TurnFormat.windowStarted());
        TurnFormat.onStatus(0);
        assertTrue("the end of guidance clears it", !TurnFormat.windowStarted());
        TurnFormat.onStatus(1);

        // A fork with the car 15 m or 40 m from a junction: 3D at once either way
        t += 2000; TurnFormat.setMockNowForTest(t); LaneLogger.setMockNowForTest(t);
        TurnFormat.onNextTurn(9, 1, -1);
        LaneLogger.onCarFrameForTest(NO_LANES);
        LaneLogger.onCarFrameForTest(laneFrame(3));
        LaneLogger.onCarDistForTest(new int[]{50, 3, 0}); // 15 m
        sendFrame(c, 174, 0.0f, 480);
        assertEquals("a fork 480 m on, the car 15 m from a junction: the 3D fork at once", 25, c.lastDisplayType);
        TurnFormat.onNextTurn(9, 2, -1);
        LaneLogger.onCarFrameForTest(NO_LANES);
        LaneLogger.onCarFrameForTest(laneFrame(3));
        LaneLogger.onCarDistForTest(new int[]{130, 3, 0}); // 40 m
        sendFrame(c, 173, 0.0f, 480);
        assertEquals("the car 40 m from a junction 440 m before the fork: the 3D fork at once", 25, c.lastDisplayType);

        TurnFormat.setMockNowForTest(null);
        LaneLogger.setMockNowForTest(null);
        LaneLogger.resetLaneDedupe();
        TurnFormat.resetTrapForTest();
        System.out.println("PASS: a turn's display starts at once in its window and stays.");
    }

    /**
     * The bar is full where the display starts and empties steadily to the turn: its span is the
     * distance at the start (at most the normal span, at least 30 m), rounded in tenths and in
     * 1 % steps, at most full if the distance rises; a new start (a new maneuver, a jump, leaving
     * the window) latches it again. Unlatched, the fixed scale.
     */
    private static void testBarStartsFull() {
        System.out.println("Testing that the bar starts full...");
        TurnFormat.resetTrapForTest();
        TurnFormat.resetFlagCachesForTest();
        android.os.SystemProperties.clearForTest();
        LaneLogger.resetLaneDedupe();
        TurnFormat.setArHudFlagForTest(true);
        TurnFormat.setArSmoothFlagForTest(true);
        TurnFormat.onStatus(0);
        TurnFormat.onStatus(1);
        long t = 700000L;
        TurnFormat.setMockNowForTest(t);
        FakeCluster c = new FakeCluster();

        // A right turn whose countdown starts inside the window, 300 m on (272 m to the stop line)
        TurnFormat.onNextTurn(4, 2, -1);
        sendFrame(c, 67, 90.0f, 300);
        assertEquals("starts at 300 m: tenths full", 100, c.lastBar);
        assertEquals("... the trap bar full", 100, TurnFormat.getTrapBarForTest());
        sendFrame(c, 67, 90.0f, 136); // 108 of 272 m
        assertEquals("136 m: round(1080 / 272) = 4 tenths", 40, c.lastBar);
        assertEquals("... and round(10800 / 272) = 40 %", 40, TurnFormat.getTrapBarForTest());
        sendFrame(c, 67, 90.0f, 150); // up 14 m (not a jump)
        assertEquals("up 14 m: 122 of 272 m, 4 tenths", 40, c.lastBar);
        sendFrame(c, 67, 90.0f, 320); // a jump: held until the maneuver comes again
        TurnFormat.onNextTurn(4, 2, -1);
        sendFrame(c, 67, 90.0f, 320);
        assertEquals("a jump (+170 m) starts afresh: full again", 100, c.lastBar);
        sendFrame(c, 67, 90.0f, 330); // up 10 m after the start
        assertTrue("the distance up after the start: at most full", c.lastBar == 100 && TurnFormat.getTrapBarForTest() == 100);

        // A freeway exit at the window's start: full (it truncated to 90 before), then steadily down
        TurnFormat.onNextTurn(8, 2, -1);
        sendFrame(c, 81, 90.0f, 1770);
        assertEquals("an exit at 1,770 m: full", 100, c.lastBar);
        assertEquals("... the trap bar full", 100, TurnFormat.getTrapBarForTest());
        sendFrame(c, 81, 90.0f, 885);
        assertEquals("half way: 50", 50, c.lastBar);
        // An exit whose countdown starts inside its window, 1,100 m on
        TurnFormat.onNextTurn(8, 1, -1);
        sendFrame(c, 82, 270.0f, 1100);
        assertEquals("an exit starting at 1,100 m: full", 100, c.lastBar);
        sendFrame(c, 82, 270.0f, 550);
        assertEquals("... half way, 550 m: 50 (over 1,100 m, not the 1,770 m window)", 50, c.lastBar);
        assertEquals("... 50 %", 50, TurnFormat.getTrapBarForTest());

        // Starting at the turn: the 30 m floor
        TurnFormat.onNextTurn(4, 1, -1);
        sendFrame(c, 70, 270.0f, 40); // 12 m to the stop line
        assertEquals("starting 12 m from the stop line: over 30 m, 40 %", 40, TurnFormat.getTrapBarForTest());
        assertEquals("... 4 tenths", 40, c.lastBar);
        sendFrame(c, 70, 270.0f, 28);
        assertEquals("at the stop line: the floor, 10", 10, c.lastBar);
        assertEquals("... 1 %", 1, TurnFormat.getTrapBarForTest());

        // Google's straight 0 m placeholder after a reroute: its frame goes after the hold at the
        // 30 m floor (the bar's floor at 0 m), and the real distance starts the turn afresh, full
        TurnFormat.onNextTurn(14, 0, -1);
        sendFrame(c, 65, 0.0f, 0);
        assertEquals("straight 0 m: held", "straight-0", TurnFormat.getHoldForTest());
        t += TurnFormat.HOLD_MAX_MS + 100;
        TurnFormat.setMockNowForTest(t);
        sendFrame(c, 65, 0.0f, 0);
        assertEquals("the hold expired: the frame at 0 m, the bar at its floor", 10, c.lastBar);
        sendFrame(c, 65, 0.0f, 400);
        assertEquals("the real distance (a jump): full", 100, c.lastBar);

        // Unlatched: the fixed scale
        assertEquals("no span: the street step scale (272 m -> 6 steps)", TurnFormat.barFor(272, false, false), TurnFormat.barFor(272, false, false, 0));
        assertEquals("no span: the freeway window, truncated (1,770 m -> 100; 1,700 m -> 90)", 90, TurnFormat.barFor(1700, false, true, 0));
        assertEquals("a span: rounded (1,700 of 1,770 m -> 100)", 100, TurnFormat.barFor(1700, false, true, 1770));

        TurnFormat.setMockNowForTest(null);
        TurnFormat.setArSmoothFlagForTest(false);
        TurnFormat.resetTrapForTest();
        System.out.println("PASS: the bar starts full and empties steadily to the turn.");
    }

    /** "Recalculating..." ends the turn's display: when guidance comes back on the same turn, it starts afresh, its bar full. */
    private static void testBarFullAfterRecalculating() {
        System.out.println("Testing the bar after Recalculating...");
        TurnFormat.resetTrapForTest();
        TurnFormat.resetFlagCachesForTest();
        android.os.SystemProperties.clearForTest();
        LaneLogger.resetLaneDedupe();
        TurnFormat.setArHudFlagForTest(true);
        TurnFormat.setArSmoothFlagForTest(false);
        TurnFormat.onStatus(0);
        TurnFormat.onStatus(1);
        TurnFormat.setMockNowForTest(800000L);
        FakeCluster c = new FakeCluster();
        FakeHandler h = new FakeHandler();
        TurnFormat.setSmoothHandlerForTest(h, c);
        TurnFormat.onNextTurn(4, 2, -1);
        sendFrame(c, 67, 90.0f, 300);
        assertEquals("starts full", 100, c.lastBar);
        sendFrame(c, 67, 90.0f, 150);
        assertEquals("150 m: 122 of 272 m, 4 tenths", 40, c.lastBar);
        TurnFormat.onStatus(3);
        TurnFormat.handleStatusReroute(h, c, null, 3);
        h.advanceAndRun(1000);
        assertTrue("Recalculating... shows", TurnFormat.isRecalculatingShown());
        assertTrue("... and the turn's display has ended", !TurnFormat.windowStarted());
        TurnFormat.onStatus(1);
        TurnFormat.handleStatusReroute(h, c, null, 1);
        TurnFormat.onNextTurn(4, 2, -1); // the same turn again
        sendFrame(c, 67, 90.0f, 140);
        assertEquals("guidance back on the same turn: the 3D view again", 13, c.lastDisplayType);
        assertEquals("... starting full", 100, c.lastBar);
        assertEquals("... the trap bar full", 100, TurnFormat.getTrapBarForTest());
        TurnFormat.setSmoothHandlerForTest(null, null);
        TurnFormat.setMockNowForTest(null);
        TurnFormat.resetTrapForTest();
        System.out.println("PASS: after Recalculating..., the turn's display starts afresh with its bar full.");
    }

    /** The exit directions code 32 draws, as filmed. */
    private static final int[] FILMED_32 = {0, 22, 45, 68, 90, 112, 135, 158, 180, 202, 225, 248, 270, 292, 315, 338};

    private static boolean filmed32(float d) {
        for (int v : FILMED_32) if (d == (float) v) return true;
        return false;
    }

    private static float circleErr(float a, float b) {
        float e = Math.abs(((a - b) % 360.0f + 360.0f) % 360.0f);
        return e > 180.0f ? 360.0f - e : e;
    }

    /**
     * Inside the window a counter-clockwise roundabout sends 32 with the phone's exit angle on the
     * 22.5-degree grid the cluster draws (whole degrees, as filmed), never another value; the
     * flat card's 45-degree direction is within 23 degrees of it, and missing or implausible
     * angles keep their roundabout cards.
     */
    private static void testRoundaboutExitGrid() {
        System.out.println("Testing the 3D roundabout's exit on the 22.5-degree grid...");
        for (int d = -720; d < 720; d++) {
            int q = TurnFormat.roundaboutExitDir(d);
            assertTrue("grid: " + d + " -> " + q + " is a filmed value", filmed32(q));
            assertTrue("grid: " + d + " -> " + q + " within 11.25 degrees", circleErr(q, d) <= 11.25f);
        }
        for (int v : FILMED_32) assertEquals("grid: a filmed value maps to itself", v, TurnFormat.roundaboutExitDir(v));
        assertEquals("no angle: none", -1, TurnFormat.roundaboutExitDirForAngle(-1));
        assertEquals("above 360: none", -1, TurnFormat.roundaboutExitDirForAngle(361));

        TurnFormat.resetTrapForTest();
        TurnFormat.resetFlagCachesForTest();
        android.os.SystemProperties.clearForTest();
        TurnFormat.setArHudFlagForTest(true);
        TurnFormat.setArSmoothFlagForTest(false);
        TurnFormat.onStatus(0);
        TurnFormat.onStatus(1);
        long t = 600000L;
        for (int a = 0; a <= 360; a++) {
            t += 3000;
            TurnFormat.setMockNowForTest(t);
            TurnFormat.onNextTurn(13, 2, a, -1);
            int icon = TurnFormat.formatRoundabout(13, 2, a);
            int cardDir = TurnFormat.getRoundaboutDir();
            int[] card = TurnFormat.getRoundaboutFromAngle(a);
            assertEquals("angle " + a + ": the card as before", card[0], icon);
            assertEquals("angle " + a + ": the card's direction as before", card[1], cardDir);
            TurnFormat.onNextTurnDistance(900, 900, 0);
            TurnFormat.formatTBT(icon, 65535, cardDir, 900.0f, 0, 32);
            assertEquals("angle " + a + " outside the window: the card", icon, TurnFormat.getTbtDisplayType());
            assertEquals("angle " + a + " outside the window: its direction", (float) cardDir, TurnFormat.getTbtDirection());
            TurnFormat.onNextTurnDistance(150, 150, 0);
            TurnFormat.formatTBT(icon, 65535, cardDir, 150.0f, 0, 32);
            float out = TurnFormat.getTbtDirection();
            assertEquals("angle " + a + " inside the window: 32", 32, TurnFormat.getTbtDisplayType());
            assertTrue("angle " + a + " inside the window: " + out + " is a filmed value", filmed32(out));
            assertTrue("angle " + a + " inside the window: " + out + " within 11.25 degrees of the exit (" + (180 - a) + ")",
                    circleErr(out, 180 - a) <= 11.25f);
            assertTrue("angle " + a + ": the card (" + cardDir + ") and the 3D exit (" + out + ") agree within 23 degrees",
                    circleErr(out, cardDir) <= 23.0f);
            if (a % 45 == 0) {
                assertEquals("angle " + a + ": a multiple of 45 is today's direction", (float) cardDir, out);
            }
        }

        // The exit step keeps the approach's exit: Maps 35, exit 4 at 300 -> 248 (card 104 at 225)
        t += 3000; TurnFormat.setMockNowForTest(t);
        TurnFormat.onRawManeuver(35, 4, 300);
        TurnFormat.onNextTurn(13, 1, 300, 4);
        int ic = TurnFormat.formatRoundabout(13, 1, 300);
        assertEquals("4/300: card 104", 104, ic);
        TurnFormat.onNextTurnDistance(150, 150, 0);
        TurnFormat.formatTBT(ic, 65535, TurnFormat.getRoundaboutDir(), 150.0f, 0, 32);
        assertEquals("4/300 inside: the exit at 248 (180 - 300 = 240)", 248.0f, TurnFormat.getTbtDirection());
        t += 3000; TurnFormat.setMockNowForTest(t);
        TurnFormat.onRawManeuver(46, -1, -1);
        TurnFormat.onNextTurn(13, 2, -1, -1);
        int ic2 = TurnFormat.formatRoundabout(13, 2, -1);
        assertEquals("the exit step keeps the card", 104, ic2);
        TurnFormat.onNextTurnDistance(40, 40, 0);
        TurnFormat.formatTBT(ic2, 65535, TurnFormat.getRoundaboutDir(), 40.0f, 0, 32);
        assertEquals("the exit step keeps 248", 248.0f, TurnFormat.getTbtDirection());

        // An exit number with no angle (34, exit 2): straight on, 0, as before
        t += 3000; TurnFormat.setMockNowForTest(t);
        TurnFormat.onRawManeuver(34, 2, -1);
        TurnFormat.onNextTurn(13, 1, -1, 2);
        int ic3 = TurnFormat.formatRoundabout(13, 1, -1);
        TurnFormat.onNextTurnDistance(150, 150, 0);
        TurnFormat.formatTBT(ic3, 65535, TurnFormat.getRoundaboutDir(), 150.0f, 0, 32);
        assertEquals("exit 2 with no angle: 32", 32, TurnFormat.getTbtDisplayType());
        assertEquals("exit 2 with no angle: straight on", 0.0f, TurnFormat.getTbtDirection());

        // No believable exit: the roundabout cards as before (96; 192 for a clockwise one)
        t += 3000; TurnFormat.setMockNowForTest(t);
        TurnFormat.onRawManeuver(35, 5, 106);
        TurnFormat.onNextTurn(13, 1, 106, 5);
        int ic4 = TurnFormat.formatRoundabout(13, 1, 106);
        TurnFormat.onNextTurnDistance(150, 150, 0);
        TurnFormat.formatTBT(ic4, 65535, TurnFormat.getRoundaboutDir(), 150.0f, 0, 32);
        assertEquals("implausible exit/angle: 96", TurnFormat.ROUNDABOUT_NO_EXIT, TurnFormat.getTbtDisplayType());
        assertEquals("implausible exit/angle: 0", 0.0f, TurnFormat.getTbtDirection());
        t += 3000; TurnFormat.setMockNowForTest(t);
        TurnFormat.onRawManeuver(-1, -1, -1);
        TurnFormat.onNextTurn(13, 2, -1, -1);
        int ic5 = TurnFormat.formatRoundabout(13, 2, -1);
        TurnFormat.onNextTurnDistance(150, 150, 0);
        TurnFormat.formatTBT(ic5, 65535, TurnFormat.getRoundaboutDir(), 150.0f, 0, 32);
        assertEquals("no angle: 96", TurnFormat.ROUNDABOUT_NO_EXIT, TurnFormat.getTbtDisplayType());
        t += 3000; TurnFormat.setMockNowForTest(t);
        TurnFormat.onRawManeuver(43, -1, -1);
        TurnFormat.onNextTurn(13, 1, -1, -1);
        int ic6 = TurnFormat.formatRoundabout(13, 1, -1);
        TurnFormat.onNextTurnDistance(150, 150, 0);
        TurnFormat.formatTBT(ic6, 65535, TurnFormat.getRoundaboutDir(), 150.0f, 0, 32);
        assertEquals("a clockwise entry: 192", TurnFormat.ROUNDABOUT_NO_EXIT_CW, TurnFormat.getTbtDisplayType());

        // A clockwise roundabout with an angle keeps its 45-degree direction (only 90/270 filmed for 33)
        t += 3000; TurnFormat.setMockNowForTest(t);
        TurnFormat.onRawManeuver(33, 2, 100);
        TurnFormat.onNextTurn(13, 1, 100, 2);
        int ic7 = TurnFormat.formatRoundabout(13, 1, 100);
        TurnFormat.onNextTurnDistance(150, 150, 0);
        TurnFormat.formatTBT(ic7, 65535, TurnFormat.getRoundaboutDir(), 150.0f, 0, 32);
        assertEquals("clockwise with an angle: the card's direction as before", (float) TurnFormat.getRoundaboutDir(), TurnFormat.getTbtDirection());

        TurnFormat.onStatus(0);
        TurnFormat.setMockNowForTest(null);
        TurnFormat.resetTrapForTest();
        System.out.println("PASS: the 3D roundabout's exit on the filmed grid, cards and fallbacks as before.");
    }

    /**
     * Inside the window a slight turn draws the road going on straight with the arrow bearing off
     * it: side streets 5 (right) and 8193 (left). The phone's keep is the split (25), with
     * no side streets of its own. A plain turn and an on-ramp keep 0, cards
     * 65535, and the probe's side streets still win.
     */
    private static void testSlightTurnSideStreets() {
        System.out.println("Testing the slight turn's side streets...");
        TurnFormat.resetTrapForTest();
        TurnFormat.resetFlagCachesForTest();
        android.os.SystemProperties.clearForTest();
        TurnFormat.setArHudFlagForTest(true);
        TurnFormat.setArSmoothFlagForTest(false);
        TurnFormat.onStatus(0);
        TurnFormat.onStatus(1);
        long t = 700000L;
        TurnFormat.setMockNowForTest(t);
        FakeCluster c = new FakeCluster();

        TurnFormat.onNextTurn(3, 2, -1);
        sendFrame(c, 66, 45.0f, 900);
        assertEquals("slight right outside the window: the card's 65535", 65535, c.lastSideStreet);
        sendFrame(c, 66, 45.0f, 400);
        assertEquals("slight right inside: 13", 13, c.lastDisplayType);
        assertEquals("slight right inside: at 45", 45.0f, c.lastDirection);
        assertEquals("slight right inside: straight on and 45 (5)", 5, c.lastSideStreet);
        assertEquals("the constant", 5, TurnFormat.SLIGHT_SIDE_STREET_RIGHT);

        t += 3000; TurnFormat.setMockNowForTest(t);
        TurnFormat.onNextTurn(3, 1, -1);
        sendFrame(c, 71, 315.0f, 400);
        assertEquals("slight left inside: at 315", 315.0f, c.lastDirection);
        assertEquals("slight left inside: straight on and 315 (8193)", 8193, c.lastSideStreet);
        assertEquals("the constant", 8193, TurnFormat.SLIGHT_SIDE_STREET_LEFT);

        // The phone's keep right (KEEP_RIGHT, 4) is a slight turn to the bridge: the split, its
        // right side lit
        t += 3000; TurnFormat.setMockNowForTest(t);
        TurnFormat.onRawManeuver(4, -1, -1);
        TurnFormat.onNextTurn(3, 2, -1);
        sendFrame(c, 66, 45.0f, 400);
        assertEquals("keep right inside: the split", 25, c.lastDisplayType);
        assertEquals("keep right inside: its right side", 90.0f, c.lastDirection);
        assertEquals("keep right inside: no side streets", 0, c.lastSideStreet);
        assertEquals("keep right inside: no source", null, TurnFormat.getTbtSideFrom());
        // ... and the keep left (KEEP_LEFT, 3)
        t += 3000; TurnFormat.setMockNowForTest(t);
        TurnFormat.onRawManeuver(3, -1, -1);
        TurnFormat.onNextTurn(3, 1, -1);
        sendFrame(c, 71, 315.0f, 400);
        assertEquals("keep left inside: the split", 25, c.lastDisplayType);
        assertEquals("keep left inside: its left side", 270.0f, c.lastDirection);
        assertEquals("keep left inside: no side streets", 0, c.lastSideStreet);

        // A plain turn: the bare arrow
        t += 3000; TurnFormat.setMockNowForTest(t);
        TurnFormat.onRawManeuver(-1, -1, -1);
        TurnFormat.onNextTurn(4, 2, -1);
        sendFrame(c, 67, 90.0f, 400);
        assertEquals("a right turn inside: 13", 13, c.lastDisplayType);
        assertEquals("a right turn inside: 0", 0, c.lastSideStreet);
        // An on-ramp (13 at 45 too): 0
        t += 3000; TurnFormat.setMockNowForTest(t);
        TurnFormat.onRawManeuver(16, -1, -1);
        TurnFormat.onNextTurn(7, 2, -1);
        sendFrame(c, 173, 30.0f, 400);
        assertEquals("an on-ramp inside: 13 at 45", 45.0f, c.lastDirection);
        assertEquals("an on-ramp inside: 0", 0, c.lastSideStreet);
        // A slight off-ramp the bridge made a slight turn: the exit 17, 0
        t += 3000; TurnFormat.setMockNowForTest(t);
        TurnFormat.onRawManeuver(22, -1, -1);
        TurnFormat.onNextTurn(3, 2, -1);
        sendFrame(c, 66, 45.0f, 400);
        assertEquals("a slight off-ramp inside: 17", 17, c.lastDisplayType);
        assertEquals("a slight off-ramp inside: 0", 0, c.lastSideStreet);

        // The probe's side streets win
        RecordingHandler h = new RecordingHandler();
        t += 3000; TurnFormat.setMockNowForTest(t);
        TurnFormat.onRawManeuver(-1, -1, -1);
        TurnFormat.onNextTurn(3, 1, -1);
        TurnFormat.handleStatusReroute(h, c, null, 1);
        sendFrame(c, 71, 315.0f, 400);
        assertEquals("a slight left before the probe: 8193", 8193, c.lastSideStreet);
        android.os.SystemProperties.setForTest(TurnFormat.PROBE_PROP, "13:315:0");
        h.runPending();
        sendFrame(c, 71, 315.0f, 395);
        assertEquals("the probe 13:315:0 on a slight turn: its side streets", 0, c.lastSideStreet);
        android.os.SystemProperties.setForTest(TurnFormat.PROBE_PROP, "");
        h.runPending();
        sendFrame(c, 71, 315.0f, 390);
        assertEquals("the probe off: 8193 again", 8193, c.lastSideStreet);

        TurnFormat.onStatus(0);
        android.os.SystemProperties.clearForTest();
        TurnFormat.setMockNowForTest(null);
        TurnFormat.resetTrapForTest();
        System.out.println("PASS: slight turns draw the road going on (5, 8193); turns, ramps and cards as before.");
    }

    private static void testRepeatsDropped() {
        System.out.println("Testing repeated turn frames dropped...");
        TurnFormat.setArHudFlagForTest(false);
        TurnFormat.resetTrapForTest();
        TurnFormat.resetTurnShownForTest();
        TurnFormat.setMockNowForTest(TurnFormat.START_WINDOW_MS + 1000L);
        FakeCluster off = new FakeCluster();
        TurnFormat.sendTBT(off, 13, 0, 90.0f, 500.0f, 0, 0, 3, 40, 0);
        TurnFormat.sendTBT(off, 13, 0, 90.0f, 500.0f, 0, 0, 3, 40, 0);
        assertEquals("ar_hud off: every frame goes, as GPM sends it", 2, off.updateCount);

        TurnFormat.setArHudFlagForTest(true);
        TurnFormat.resetTrapForTest();
        TurnFormat.setMockNowForTest(TurnFormat.START_WINDOW_MS + 1000L);
        FakeCluster c = new FakeCluster();
        TurnFormat.sendTBT(c, 13, 0, 90.0f, 500.0f, 0, 0, 3, 40, 0);
        TurnFormat.sendTBT(c, 13, 0, 90.0f, 500.0f, 0, 0, 3, 40, 0);
        assertEquals("the same frame within 1 s goes once", 1, c.updateCount);
        TurnFormat.sendTBT(c, 13, 0, 90.0f, 450.0f, 0, 0, 3, 40, 0);
        assertEquals("a changed frame goes", 2, c.updateCount);
        TurnFormat.setMockNowForTest(TurnFormat.START_WINDOW_MS + 2100L);
        TurnFormat.sendTBT(c, 13, 0, 90.0f, 450.0f, 0, 0, 3, 40, 0);
        assertEquals("the same frame after 1 s is refreshed", 3, c.updateCount);
        TurnFormat.setMockNowForTest(null);
        TurnFormat.setArHudFlagForTest(false);
        System.out.println("PASS: repeated turn frames dropped.");
    }

    private static void testEmptyFrameAfterStart() {
        System.out.println("Testing the empty frame after a start...");
        TurnFormat.setArHudFlagForTest(false);
        TurnFormat.resetTrapForTest();
        FakeCluster stock = new FakeCluster();
        TurnFormat.resetTurnShownForTest();
        TurnFormat.setMockNowForTest(60000L);
        TurnFormat.sendTBT(stock, 0, 0, 0.0f, 0.0f, -1, 0, 0, 0, -1);
        assertEquals("ar_hud off too: no turn shown yet, GPM's empty frame isn't sent", 0, stock.updateCount);

        TurnFormat.setArHudFlagForTest(true);
        TurnFormat.resetTrapForTest();
        FakeCluster c = new FakeCluster();
        TurnFormat.resetTurnShownForTest();
        TurnFormat.setMockNowForTest(60000L);   // a minute after the head unit started
        TurnFormat.sendTBT(c, 0, 0, 0.0f, 0.0f, -1, 0, 0, 0, -1);
        assertEquals("no turn shown yet: GPM's empty frame isn't sent", 0, c.updateCount);
        TurnFormat.sendTBT(c, 13, 0, 90.0f, 0.3f, 0, 0, 2, 100, 0);
        assertEquals("a turn is sent", 1, c.updateCount);
        TurnFormat.sendTBT(c, 0, 0, 0.0f, 0.0f, -1, 0, 0, 0, -1);
        assertEquals("after a turn, the empty frame clears it", 2, c.updateCount);
        assertEquals("the clear is the empty frame", 0, c.lastDisplayType);

        FakeCluster late = new FakeCluster();
        TurnFormat.resetTurnShownForTest();
        TurnFormat.setMockNowForTest(TurnFormat.START_WINDOW_MS + 1);
        TurnFormat.sendTBT(late, 0, 0, 0.0f, 0.0f, -1, 0, 0, 0, -1);
        assertEquals("long after the start, the empty frame is sent as before", 1, late.updateCount);
        TurnFormat.setMockNowForTest(null);
        TurnFormat.setArHudFlagForTest(false);
        System.out.println("PASS: the empty frame after a start.");
    }

    /** Reports for one maneuver at a steady pace (m/s), the car reporting carKmh, one a second from t0. */
    private static long feedReports(long t0, int meters, float pace, int carKmh, int count) {
        long t = t0;
        float m = meters;
        for (int k = 0; k < count; k++) {
            TurnFormat.setMockNowForTest(t);
            if (carKmh >= 0) TurnFormat.onVehicleSpeed(carKmh, true);
            TurnFormat.onNextTurnDistance(Math.round(m), Math.round(m), 0);
            t += 1000L;
            m -= pace;
        }
        return t;
    }

    private static void testCarSpeedUnitWindow() {
        System.out.println("Testing the car-speed unit check (8 of the last 10)...");
        TurnFormat.setArHudFlagForTest(true);
        TurnFormat.setArSmoothFlagForTest(true);
        TurnFormat.resetTrapForTest();
        TurnFormat.setSmoothHandlerForTest(new FakeHandler(), new FakeCluster());

        // Right unit: the car's 72 km/h is Google's 20 m/s; trusted after 10 moving reports, not before
        TurnFormat.onNextTurn(4, 1, 270);
        feedReports(100000L, 900, 20.0f, 72, 10);
        assertTrue("Nine agreeing paces aren't enough", !TurnFormat.isCarSpeedUnitOkForTest());
        feedReports(110000L, 700, 20.0f, 72, 1);
        assertTrue("Ten agreeing paces trust the car's speed", TurnFormat.isCarSpeedUnitOkForTest());

        // Wrong unit (mph read as km/h: 45 for 72), with Google's pace agreeing now and then: never trusted
        TurnFormat.resetTrapForTest();
        TurnFormat.onNextTurn(4, 1, 270);
        long t = 200000L;
        int m = 2000;
        for (int k = 0; k < 60; k++) {
            float pace = (k % 4 == 0) ? 12.5f : 20.0f; // every 4th second Google's pace dips to match
            t = feedReports(t, m, pace, 45, 1);
            m -= Math.round(pace);
        }
        assertTrue("A wrong unit isn't trusted after 60 reports", !TurnFormat.isCarSpeedUnitOkForTest());

        // ar_hud off and the car's map off: nothing uses the car's speed, so it isn't checked and its
        // file is neither written nor deleted
        java.io.File dir = new java.io.File(System.getProperty("java.io.tmpdir"), "speed-unit-" + System.nanoTime());
        dir.mkdirs();
        java.io.File unitFile = new java.io.File(dir, "car-speed-unit-ok");
        try {
            TurnFormat.setSpeedUnitDirForTest(dir);
            TurnFormat.setArHudFlagForTest(false);
            TurnFormat.setAdasEnabledForTest(Boolean.FALSE);
            TurnFormat.resetTrapForTest();
            TurnFormat.onNextTurn(4, 1, 270);
            feedReports(300000L, 900, 20.0f, 72, 20);
            assertTrue("switches off: twenty agreeing paces don't check the unit", !TurnFormat.isCarSpeedUnitOkForTest());
            assertTrue("switches off: no file written", !unitFile.exists());

            TurnFormat.setArHudFlagForTest(true);
            TurnFormat.resetTrapForTest();
            TurnFormat.onNextTurn(4, 1, 270);
            feedReports(400000L, 900, 20.0f, 72, 11);
            assertTrue("ar_hud on: trusted", TurnFormat.isCarSpeedUnitOkForTest());
            assertTrue("ar_hud on: its file written", unitFile.isFile());

            // Trusted, then a wrong unit with the switches off: neither dropped nor the file deleted
            TurnFormat.setArHudFlagForTest(false);
            TurnFormat.onNextTurn(4, 1, 270);
            feedReports(500000L, 2000, 20.0f, 45, 60);
            assertTrue("switches off: a wrong unit leaves the trust", TurnFormat.isCarSpeedUnitOkForTest());
            assertTrue("switches off: a wrong unit leaves the file", unitFile.isFile());
            // The same with ar_hud on drops both (so the check above can fail)
            TurnFormat.setArHudFlagForTest(true);
            TurnFormat.onNextTurn(4, 1, 270);
            feedReports(600000L, 2000, 20.0f, 45, 60);
            assertTrue("ar_hud on: a wrong unit drops the trust", !TurnFormat.isCarSpeedUnitOkForTest());
            assertTrue("ar_hud on: and deletes the file", !unitFile.exists());
        } finally {
            unitFile.delete();
            dir.delete();
            TurnFormat.setSpeedUnitDirForTest(new java.io.File("/proc/evergreen-speed-unit-cannot-write"));
            TurnFormat.setAdasEnabledForTest(null);
            TurnFormat.setArHudFlagForTest(true);
        }
        TurnFormat.resetTrapForTest();
        TurnFormat.setMockNowForTest(null);
    }

    private static void testHoldReleaseAfterSustainedRise() {
        System.out.println("Testing the upward hold release...");
        TurnFormat.setArHudFlagForTest(true);
        TurnFormat.setArSmoothFlagForTest(true);
        TurnFormat.resetTrapForTest();
        TurnFormat.setSmoothHandlerForTest(new FakeHandler(), new FakeCluster());
        TurnFormat.onNextTurn(4, 1, 270);
        feedReports(300000L, 120, 10.0f, -1, 3); // 120, 110, 100
        assertEquals("Shown follows Google down", 100, TurnFormat.getLastSentEstimatedMeters());

        // Small rises (a stop, GPS wander) stay held
        feedReports(303000L, 108, 0.0f, -1, 4);
        assertEquals("A rise of 8 m stays held", 100, TurnFormat.getLastSentEstimatedMeters());

        // Driving away from the turn without a reroute: 115, 125, 135 (more than 10 m above, three reports)
        feedReports(307000L, 115, -10.0f, -1, 2);
        assertEquals("Two reports above don't release the hold", 100, TurnFormat.getLastSentEstimatedMeters());
        feedReports(309000L, 135, 0.0f, -1, 1);
        assertEquals("The third report above releases it", 135, TurnFormat.getLastSentEstimatedMeters());

        // A single high report between normal ones doesn't count up
        feedReports(310000L, 130, 5.0f, -1, 1);
        feedReports(311000L, 150, 0.0f, -1, 1);
        feedReports(312000L, 128, 0.0f, -1, 1);
        feedReports(313000L, 150, 0.0f, -1, 2);
        assertEquals("Interrupted rises restart the count", 128, TurnFormat.getLastSentEstimatedMeters());
        TurnFormat.resetTrapForTest();
        TurnFormat.setMockNowForTest(null);
    }

    private static void testSlightTurnKindDecidedOnce() {
        System.out.println("Testing street/freeway decided once per turn...");
        TurnFormat.setArHudFlagForTest(true);
        TurnFormat.setArSmoothFlagForTest(false);
        TurnFormat.resetTrapForTest();
        LaneLogger.resetLaneDedupe();
        TurnFormat.setSmoothHandlerForTest(new FakeHandler(), new FakeCluster());
        TurnFormat.onStatus(1);
        TurnFormat.setMockNowForTest(400000L);
        TurnFormat.onCarTrap(carTrap());

        // A slight right (event 3) at street speed: the display starts as a street turn, with the stop-line offset
        TurnFormat.onNextTurn(3, 2, 30);
        feedReports(400000L, 160, 15.0f, -1, 3); // 160, 145, 130 at 15 m/s
        TurnFormat.formatTBT(67, 65535, 30.0f, 130.0f, 0, 80);
        float before = TurnFormat.getTbtDistance();

        // Speed climbs past 50 mph mid-countdown: the turn stays a street turn (no step up when the offset would drop)
        feedReports(403000L, 105, 25.0f, -1, 3); // 105, 80, 55 at 25 m/s
        TurnFormat.formatTBT(67, 65535, 30.0f, 55.0f, 0, 80);
        float after = TurnFormat.getTbtDistance();
        assertTrue("Distance only counts down (" + before + " -> " + after + ")", after <= before);
        float[] shownStreet = TurnFormat.shownDisplay(55.0f, 0);
        assertEquals("Still shown with the stop-line offset: 55 m - 28 m -> the street step", shownStreet[0], after);

        // The next turn is decided afresh
        TurnFormat.onNextTurn(4, 2, 90);
        feedReports(406000L, 120, 25.0f, -1, 2);
        TurnFormat.formatTBT(67, 65535, 90.0f, 95.0f, 0, 80);
        assertTrue("A new turn starts a new decision", TurnFormat.getTbtDistance() >= 0.0f);
        TurnFormat.resetTrapForTest();
        TurnFormat.setMockNowForTest(null);
    }

    static class QueueHandler extends android.os.Handler {
        final java.util.List<Runnable> q = new java.util.ArrayList<Runnable>();
        @Override public boolean postDelayed(Runnable r, long delayMillis) { q.add(r); return true; }
        @Override public void removeCallbacks(Runnable r) { q.remove(r); }
    }

    /** The app's lanes (one straight lane), as GPM's sendLanes hands them over, so the lane box has lanes to show. */
    private static void appLanes() {
        byte[] stock = new byte[81];
        stock[0] = (byte) 0xf1;
        LaneLogger.buildLaneFrame("0101010000", stock);
    }

    private static void testSmoothDistance() throws Exception {
        System.out.println("Testing smooth bar, stepped number (EVERGREEN-AR-SMOOTH)...");

        TurnFormat.setArHudFlagForTest(true);
        TurnFormat.setArSmoothFlagForTest(true);
        TurnFormat.resetTrapForTest();
        LaneLogger.resetLaneDedupe();
        FakeCluster cluster = new FakeCluster();
        FakeHandler handler = new FakeHandler();
        TurnFormat.setSmoothHandlerForTest(handler, cluster);
        TurnFormat.onStatus(1);
        TurnFormat.setMockNowForTest(500L);
        TurnFormat.onCarTrap(carTrap()); // the car navigation's speed-limit frame has arrived

        // 1. Google's pace alone and unvalidated car speed must NOT schedule smooth ticks
        TurnFormat.onNextTurn(4, 2, 90); // Turn Right
        TurnFormat.setMockNowForTest(1000L);
        TurnFormat.onVehicleSpeed(36, true); // unvalidated car speed before any Google pace
        TurnFormat.onNextTurnDistance(400, 400, 0);
        TurnFormat.formatTBT(67, 65535, 90.0f, 400.0f, 0, 80);
        appLanes();
        LaneLogger.onLanesDispatched(cluster, true, 400.0f, 0);
        assertTrue("First distance report has no pace", TurnFormat.getCurrentPace() < 0);
        assertTrue("Unvalidated car speed is not yet trusted", !TurnFormat.isCarSpeedUnitOkForTest());
        assertEquals("First report with unvalidated car speed schedules no tick", 0, handler.postCount);

        // Second report at t = 2000L (no car speed / unvalidated): pace computed, STILL no tick without validated car speed
        TurnFormat.setMockNowForTest(2000L);
        TurnFormat.onNextTurnDistance(370, 370, 0);
        TurnFormat.formatTBT(67, 65535, 90.0f, 370.0f, 0, 80);
        assertEquals("Pace is 30 m/s", 30.0f, TurnFormat.getCurrentPace());
        assertEquals("Google pace alone schedules no smooth tick", 0, handler.postCount);
        assertTrue("No tick queued on Google pace alone", handler.lastRunnable == null);

        // Unvalidated car speed agreeing within 30% on one interval still does not extrapolate
        TurnFormat.setMockNowForTest(2100L);
        TurnFormat.onVehicleSpeed(108, true); // 30 m/s, but only 1 interval so unvalidated
        TurnFormat.setMockNowForTest(3000L);
        TurnFormat.onNextTurnDistance(340, 340, 0);
        assertTrue("1 interval does not validate car speed", !TurnFormat.isCarSpeedUnitOkForTest());
        assertEquals("Unvalidated agreeing car speed schedules no tick", 0, handler.postCount);

        // Validate true car speed (108 km/h = 30.0 m/s across 10 moving intervals), then test 250 ms cadence from 400 -> 370
        TurnFormat.resetTrapForTest();
        TurnFormat.onStatus(1);
        TurnFormat.onNextTurn(4, 2, 90);
        long valEnd = feedReports(10000L, 1200, 30.0f, 108, 11); // 11 reports = 10 moving intervals at 108 km/h
        assertTrue("Car speed validated after 10 moving reports", TurnFormat.isCarSpeedUnitOkForTest());
        TurnFormat.onNextTurn(4, 1, 270);
        handler.postCount = 0;
        handler.lastRunnable = null;
        TurnFormat.setMockNowForTest(valEnd);
        TurnFormat.onCarTrap(carTrap());
        TurnFormat.onVehicleSpeed(108, true);
        TurnFormat.onNextTurnDistance(370, 370, 0);
        TurnFormat.formatTBT(70, 65535, 270.0f, 370.0f, 0, 80);
        LaneLogger.onDistanceChanged(cluster, 370.0f, 0);
        LaneLogger.logClusterTbtSubInfo2C(0, 0, 350, 0, 0, 0, 0, 0, 0);
        cluster.updateCount = 0;
        cluster.hudCount = 0;
        cluster.remainCount = 0;
        assertEquals("Delay is 250ms", 250L, handler.lastDelay);
        assertEquals("Post count is 1", 1, handler.postCount);

        // 2. Cadence and extrapolation: bar (1 %) and number/HUD/lane box count down together on change (with 28 m stop offset).
        // The display started at 370 m (342 m to the stop line): the bar empties over those 342 m
        // Tick 1 (t = +250ms): 370 - 30.000024*0.25 = 362.50 -> 363m, adj = 335m (350m unchanged, bar 98)
        long t0 = valEnd;
        TurnFormat.setMockNowForTest(t0 + 250L);
        handler.advanceAndRun(250);
        assertEquals("Tick 1 estimate", 363, TurnFormat.getLastSentEstimatedMeters());
        assertEquals("Tick 1 unchanged 350 m sends no turn frame", 0, cluster.updateCount);
        assertEquals("Tick 1 unchanged 350 m sends no HUD dist", 0, cluster.hudCount);
        assertEquals("Tick 1 unchanged 350 m sends no lane remain", 0, cluster.remainCount);
        assertEquals("Tick 1 bar (335 of 342 m: round(97.95) = 98)", 98, cluster.lastTrapBar);
        assertEquals("Next delay is 250ms", 250L, handler.lastDelay);

        // Tick 2 (t = +500ms): est = 355m, adj = 327m (350m, bar 96)
        TurnFormat.setMockNowForTest(t0 + 500L);
        handler.advanceAndRun(250);
        assertEquals("Tick 2 estimate", 355, TurnFormat.getLastSentEstimatedMeters());
        assertEquals("Tick 2 unchanged number & barTenths skips turn frame", 0, cluster.updateCount);
        assertEquals("Tick 2 unchanged 350 m still skips HUD", 0, cluster.hudCount);
        assertEquals("Tick 2 bar", 96, cluster.lastTrapBar);

        // Tick 3 (t = +750ms): est = 348m, adj = 320m -> 300 m! (number + bar tenths 100 -> 90 + HUD + lane box update together)
        TurnFormat.setMockNowForTest(t0 + 750L);
        handler.advanceAndRun(250);
        assertEquals("Tick 3 estimate", 348, TurnFormat.getLastSentEstimatedMeters());
        assertEquals("Tick 3 bar", 94, cluster.lastTrapBar);
        assertEquals("Tick 3 turn distance steps to 300 m", 300.0f, cluster.lastDistance);
        assertEquals("Tick 3 HUD distance steps to 300 m", 300, cluster.lastHudDist);
        assertEquals("Tick 3 lane box steps to 300 m", 300, cluster.lastRemainDist);
        assertEquals("Tick 3 sent turn frame once", 1, cluster.updateCount);
        assertEquals("Tick 3 sent HUD once on change", 1, cluster.hudCount);
        assertEquals("Tick 3 sent lane box once on change", 1, cluster.remainCount);

        // Tick 4 (t = +1000ms): est = 340m -> adj = 312m
        TurnFormat.setMockNowForTest(t0 + 1000L);
        handler.advanceAndRun(250);
        assertEquals("Tick 4 estimate", 340, TurnFormat.getLastSentEstimatedMeters());
        assertEquals("Tick 4 bar", 91, cluster.lastTrapBar);

        // Tick 5 (t = +1250ms): est = 333m -> adj = 305m
        TurnFormat.setMockNowForTest(t0 + 1250L);
        handler.advanceAndRun(250);
        assertEquals("Tick 5 estimate", 333, TurnFormat.getLastSentEstimatedMeters());
        assertEquals("Tick 5 bar", 89, cluster.lastTrapBar);

        // Tick 6 (t = +1500ms): est = 325m -> adj = 297m (barTenths still 90)
        TurnFormat.setMockNowForTest(t0 + 1500L);
        handler.advanceAndRun(250);
        assertEquals("Tick 6 estimate", 325, TurnFormat.getLastSentEstimatedMeters());
        assertEquals("Tick 6 bar", 87, cluster.lastTrapBar);
        assertEquals("Tick 6 sends no turn frame (300 m, bar tenths 90)", 1, cluster.updateCount);

        // Tick 7 (t = +1750ms): est = 318m -> adj = 290m (barTenths 90 -> 80)
        TurnFormat.setMockNowForTest(t0 + 1750L);
        handler.advanceAndRun(250);
        assertEquals("Tick 7 estimate", 318, TurnFormat.getLastSentEstimatedMeters());
        assertEquals("Tick 7 bar", 85, cluster.lastTrapBar);
        assertEquals("Tick 7 sends turn frame when bar tenths step to 80", 2, cluster.updateCount);

        // Tick 8 (t = +2000ms): est = 310m -> adj = 282m (Final tick at 2.0 s cap, keep car speed fresh)
        TurnFormat.setMockNowForTest(t0 + 2000L);
        TurnFormat.onVehicleSpeed(108, true);
        handler.advanceAndRun(250);
        assertEquals("Tick 8 estimate", 310, TurnFormat.getLastSentEstimatedMeters());
        assertEquals("Tick 8 bar", 82, cluster.lastTrapBar);
        assertEquals("The trap frame keeps the car's speed limit", 35, cluster.lastTrap.speedLimit);
        assertTrue("Ticking stops after 2 s cap", handler.lastRunnable == null);

        // Past 2 s cap (t = +2500ms): formatTBT and shownDisplay must not extrapolate or mutate state
        TurnFormat.setMockNowForTest(t0 + 2500L);
        TurnFormat.formatTBT(70, 65535, 270.0f, 370.0f, 0, 80);
        assertEquals("Past 2 s cap holds 310 m", 310, TurnFormat.getLastSentEstimatedMeters());
        float[] roPair = TurnFormat.shownDisplay(370.0f, 0);
        assertEquals("Read-only shownDisplay matches cluster dist", TurnFormat.getTbtDistance(), roPair[0]);
        assertEquals("Read-only shownDisplay does not mutate est", 310, TurnFormat.getLastSentEstimatedMeters());

        // Late tick regression: a tick fired past ageMs > 2000 ms returns early without decrementing est
        long capT = t0 + 3000L;
        TurnFormat.setMockNowForTest(capT);
        TurnFormat.onVehicleSpeed(108, true);
        TurnFormat.onNextTurnDistance(290, 290, 0);
        assertTrue("Tick posted while report is fresh", handler.lastRunnable != null);
        TurnFormat.setMockNowForTest(capT + 2500L);
        TurnFormat.onVehicleSpeed(108, true);
        handler.advanceAndRun(2500);
        assertEquals("Late tick past 2 s age does not decrement estimate", 290, TurnFormat.getLastSentEstimatedMeters());
        assertTrue("Late tick past 2 s age does not reschedule", handler.lastRunnable == null);

        // 3. Resync on each report: holds upward drift until a > 40 m next-maneuver jump, clamps ticks, and drops cleanly
        long rBase = capT + 3000L;
        TurnFormat.setMockNowForTest(rBase);
        TurnFormat.onVehicleSpeed(36, true); // 10 m/s
        TurnFormat.onNextTurnDistance(295, 295, 0); // +5 m
        assertEquals("<= 40 m upward report does not raise shown estimate", 290, TurnFormat.getLastSentEstimatedMeters());
        TurnFormat.setMockNowForTest(rBase + 250L);
        handler.advanceAndRun(250);
        assertEquals("Tick after <= 40 m upward report stays clamped to last shown 290 (not 293)", 290, TurnFormat.getLastSentEstimatedMeters());
        TurnFormat.setMockNowForTest(rBase + 500L);
        TurnFormat.onNextTurnDistance(300, 300, 0); // +10 m
        assertEquals("+10 m report still does not raise shown estimate", 290, TurnFormat.getLastSentEstimatedMeters());
        TurnFormat.onNextTurnDistance(315, 315, 0); // +25 m above 290 (not a >40m maneuver jump)
        assertEquals("post-stall +25 m rise holds shown estimate at 290", 290, TurnFormat.getLastSentEstimatedMeters());
        TurnFormat.setMockNowForTest(rBase + 1000L);
        TurnFormat.onNextTurnDistance(275, 275, 0);
        assertEquals("Lower report resyncs estimate down to 275", 275, TurnFormat.getLastSentEstimatedMeters());
        TurnFormat.setMockNowForTest(rBase + 1500L);
        TurnFormat.onNextTurnDistance(360, 360, 0); // +85 m > 40 m DIST_JUMP_METERS
        assertEquals("> 40 m next-maneuver jump raises shown estimate to 360", 360, TurnFormat.getLastSentEstimatedMeters());
        TurnFormat.onNextTurn(4, 2, 90);
        TurnFormat.onNextTurnDistance(25, 82, 3); // zero-latch check on distance jump without maneuver change
        TurnFormat.onVehicleSpeed(0, true);
        TurnFormat.formatTBT(67, 65535, 90.0f, 82.0f, 3, 10);
        assertEquals("stopped past stop line latches 0 ft", 0.0f, TurnFormat.getTbtDistance());
        TurnFormat.onNextTurnDistance(200, 656, 3); // next right turn's distance arrives before maneuver (>40 m jump)
        TurnFormat.onNextTurn(4, 2, 90); // repeated right turn (same event/side/angle)
        TurnFormat.formatTBT(67, 65535, 90.0f, 656.0f, 3, 10);
        assertTrue("distance jump clears sZeroLatched for following same-kind turn", TurnFormat.getTbtDistance() > 0.0f);

        // 3b. Validated car speed (km/h) drives immediate countdown on a new maneuver and stops at 0 speed
        TurnFormat.onNextTurn(4, 1, 270);
        long bBase = rBase + 10000L;
        TurnFormat.setMockNowForTest(bBase);
        TurnFormat.onVehicleSpeed(36, true); // 36 km/h = 10.0 m/s
        TurnFormat.onNextTurnDistance(100, 328, 3);
        TurnFormat.formatTBT(70, 65535, 270.0f, 328.0f, 3, 20);
        appLanes();
        LaneLogger.onLanesDispatched(cluster, true, 328.0f, 3);
        assertTrue("First report with validated car speed schedules tick immediately", handler.lastRunnable != null);
        // 100 - 28 = 72 m = 236 ft -> 250 ft
        assertEquals("Start imperial distance 250 ft", 250.0f, TurnFormat.getTbtDistance());
        TurnFormat.setMockNowForTest(bBase + 250L);
        handler.advanceAndRun(250); // est 98 (70 m = 230 ft -> 250 ft)
        assertEquals("250 ms at 10 m/s -> 98 m", 98, TurnFormat.getLastSentEstimatedMeters());
        TurnFormat.setMockNowForTest(bBase + 750L);
        handler.advanceAndRun(500); // est 93 (65 m = 213 ft -> 200 ft!)
        assertEquals("750 ms at 10 m/s -> 93 m", 93, TurnFormat.getLastSentEstimatedMeters());
        assertEquals("Imperial turn steps to 200 ft", 200.0f, cluster.lastDistance);
        assertEquals("Imperial HUD steps to 200 ft", 200, cluster.lastHudDist);
        assertEquals("Imperial lane box steps to 200 ft", 200, cluster.lastRemainDist);
        // Car stops: speed 0 freezes countdown and stops rescheduling
        TurnFormat.setMockNowForTest(bBase + 800L);
        TurnFormat.onVehicleSpeed(0, true);
        TurnFormat.setMockNowForTest(bBase + 1000L);
        handler.advanceAndRun(250);
        assertEquals("Zero car speed stops countdown at 93 m", 93, TurnFormat.getLastSentEstimatedMeters());
        assertTrue("Zero car speed stops rescheduling", handler.lastRunnable == null);
        TurnFormat.setMockNowForTest(bBase + 1500L);
        TurnFormat.formatTBT(70, 65535, 270.0f, 328.0f, 3, 20);
        assertEquals("Zero car speed holds 200 ft in formatTBT", 200.0f, TurnFormat.getTbtDistance());

        // Braking to 0 km/h past the stop line while holding 10 ft releases 10 ft -> 0 ft on cluster/HUD/lane box without a new distance callback
        TurnFormat.onNextTurn(4, 2, 90);
        TurnFormat.setMockNowForTest(bBase + 2000L);
        TurnFormat.onVehicleSpeed(36, true); // validated car speed, 10 m/s
        TurnFormat.onNextTurnDistance(26, 85, 3); // 26 - 28 = 0 m -> holds 10 ft
        TurnFormat.formatTBT(67, 65535, 90.0f, 85.0f, 3, 10);
        TurnFormat.sendTBT(cluster, TurnFormat.getTbtDisplayType(), TurnFormat.getTbtSideStreet(), TurnFormat.getTbtDirection(),
                TurnFormat.getTbtDistance(), 0, 0, TurnFormat.getTbtScale(), TurnFormat.getTbtBar(), TurnFormat.getTbtBarErr());
        LaneLogger.sendHudDistIfChanged(cluster, TurnFormat.getTbtDistance(), TurnFormat.getTbtScale());
        appLanes();
        LaneLogger.onLanesDispatched(cluster, true, 85.0f, 3);
        assertEquals("Holding 10 ft on cluster before stop", 10.0f, cluster.lastDistance);
        assertEquals("Holding 10 ft on HUD before stop", 10, cluster.lastHudDist);
        assertEquals("Holding 10 ft on lane box before stop", 10, cluster.lastRemainDist);
        assertTrue("Smooth tick scheduled while holding 10 ft at 36 km/h", handler.lastRunnable != null);
        TurnFormat.setMockNowForTest(bBase + 2200L);
        TurnFormat.onVehicleSpeed(0, true);
        TurnFormat.setMockNowForTest(bBase + 2250L);
        handler.advanceAndRun(250);
        assertEquals("Zero speed releases 10 ft -> 0 ft on cluster", 0.0f, cluster.lastDistance);
        assertEquals("Zero speed releases 10 ft -> 0 ft on HUD", 0, cluster.lastHudDist);
        assertEquals("Zero speed releases 10 ft -> 0 ft on lane box", 0, cluster.lastRemainDist);
        assertTrue("Zero speed stops rescheduling after 0 ft release", handler.lastRunnable == null);
        // After stop-line release, re-accelerating >= 15 km/h on the same maneuver must stay latched at 0 ft
        TurnFormat.setMockNowForTest(bBase + 2500L);
        TurnFormat.onVehicleSpeed(20, true);
        TurnFormat.formatTBT(67, 65535, 90.0f, 85.0f, 3, 10);
        assertEquals("Stop-line release latches 0 ft across re-acceleration", 0.0f, TurnFormat.getTbtDistance());
        assertEquals("Stop-line release latches HUD/box at 0 ft across re-acceleration", 0.0f, TurnFormat.shownDistance(85.0f, 3));

        // Delayed stop (> 2 s after last report, no smooth tick running): onVehicleSpeed(0) triggers release and latches 0 ft
        TurnFormat.onNextTurn(5, 2, 135);
        TurnFormat.setMockNowForTest(bBase + 3000L);
        TurnFormat.onVehicleSpeed(22, true);
        TurnFormat.onNextTurnDistance(26, 85, 3); // holds 10 ft while moving
        TurnFormat.formatTBT(68, 65535, 135.0f, 85.0f, 3, 10);
        TurnFormat.sendTBT(cluster, TurnFormat.getTbtDisplayType(), TurnFormat.getTbtSideStreet(), TurnFormat.getTbtDirection(),
                TurnFormat.getTbtDistance(), 0, 0, TurnFormat.getTbtScale(), TurnFormat.getTbtBar(), TurnFormat.getTbtBarErr());
        LaneLogger.sendHudDistIfChanged(cluster, TurnFormat.getTbtDistance(), TurnFormat.getTbtScale());
        appLanes();
        LaneLogger.onLanesDispatched(cluster, true, 85.0f, 3);
        assertEquals("Holding 10 ft before delayed stop", 10.0f, cluster.lastDistance);
        TurnFormat.setMockNowForTest(bBase + 5600L); // > 2 s after report; tick chain would be expired
        handler.lastRunnable = null;
        TurnFormat.onVehicleSpeed(0, true);
        assertEquals("Delayed stop triggers 10 ft -> 0 ft release on cluster", 0.0f, cluster.lastDistance);
        assertEquals("Delayed stop triggers 10 ft -> 0 ft release on HUD", 0, cluster.lastHudDist);
        assertEquals("Delayed stop triggers 10 ft -> 0 ft release on lane box", 0, cluster.lastRemainDist);
        TurnFormat.onVehicleSpeed(22, true);
        TurnFormat.formatTBT(68, 65535, 135.0f, 85.0f, 3, 10);
        assertEquals("Delayed stop release latches 0 ft on re-acceleration", 0.0f, TurnFormat.getTbtDistance());

        // Long red-light silence at car speed 0 (> 60 s) with minor GPS jitter must NOT schedule smooth ticks
        TurnFormat.setMockNowForTest(bBase + 5700L);
        TurnFormat.onVehicleSpeed(0, true);
        TurnFormat.setMockNowForTest(bBase + 5700L + TurnFormat.CAR_SPEED_FRESH_MS + 5000L); // > 60 s after onVehicleSpeed(0, true)
        handler.postCount = 0;
        TurnFormat.onNextTurnDistance(25, 82, 3);
        assertEquals("No smooth tick scheduled after > 60 s at 0 km/h", 0, handler.postCount);
        assertTrue("Handler has no tick after > 60 s at 0 km/h", handler.lastRunnable == null);

        // Negative guard: braking to 0 km/h at 32 m (32 - 28 = 4 m = 13 ft -> 10 ft real distance) keeps 10 ft, not 0 ft
        TurnFormat.onNextTurn(4, 1, 270);
        TurnFormat.setMockNowForTest(bBase + 72000L);
        TurnFormat.onVehicleSpeed(36, true);
        TurnFormat.onNextTurnDistance(32, 105, 3);
        TurnFormat.formatTBT(70, 65535, 270.0f, 105.0f, 3, 10);
        TurnFormat.sendTBT(cluster, TurnFormat.getTbtDisplayType(), TurnFormat.getTbtSideStreet(), TurnFormat.getTbtDirection(),
                TurnFormat.getTbtDistance(), 0, 0, TurnFormat.getTbtScale(), TurnFormat.getTbtBar(), TurnFormat.getTbtBarErr());
        assertEquals("Real 10 ft (32 m - 28 m = 4 m) on cluster", 10.0f, cluster.lastDistance);
        TurnFormat.setMockNowForTest(bBase + 72200L);
        TurnFormat.onVehicleSpeed(0, true);
        TurnFormat.setMockNowForTest(bBase + 72250L);
        handler.advanceAndRun(250);
        assertEquals("Real 10 ft stays 10 ft when stopped", 10.0f, cluster.lastDistance);
        assertTrue("Real 10 ft does not reschedule when stopped", handler.lastRunnable == null);

        // 3c. Change-only car speed stays fresh across steady-speed silences up to CAR_SPEED_FRESH_MS (60 s),
        // then freezes countdown above 60 s without falling back to Google's pace
        TurnFormat.onNextTurn(4, 2, 90);
        long sBase = bBase + 80000L;
        TurnFormat.setMockNowForTest(sBase);
        TurnFormat.onVehicleSpeed(72, true); // 20 m/s
        TurnFormat.onNextTurnDistance(300, 300, 0);
        TurnFormat.setMockNowForTest(sBase + 1000L);
        TurnFormat.onVehicleSpeed(72, true);
        TurnFormat.onNextTurnDistance(280, 280, 0); // car speed last updated at sBase + 1000
        TurnFormat.setMockNowForTest(sBase + 1000L + 10000L); // 10 s steady speed silence (< 60 s)
        TurnFormat.onNextTurnDistance(260, 260, 0);
        assertTrue("10 s steady-speed silence remains fresh and schedules tick", handler.lastRunnable != null);
        TurnFormat.setMockNowForTest(sBase + 1000L + TurnFormat.CAR_SPEED_FRESH_MS); // exact 60 s boundary
        handler.lastRunnable = null;
        TurnFormat.onNextTurnDistance(240, 240, 0);
        assertTrue("Exact 60 s boundary remains fresh and schedules tick", handler.lastRunnable != null);
        TurnFormat.setMockNowForTest(sBase + 1000L + TurnFormat.CAR_SPEED_FRESH_MS + 1L); // > 60 s
        handler.lastRunnable = null;
        TurnFormat.onNextTurnDistance(225, 225, 0); // fresh Google report, car speed stale (> 60 s)!
        assertTrue("Stale car speed (> 60 s) schedules no tick even with Google pace", handler.lastRunnable == null);
        assertEquals("Stale car speed (> 60 s) keeps exact 225 m", 225, TurnFormat.getLastSentEstimatedMeters());

        // 3c-persist. Validated car speed unit persists across session/boot resets; failed validation and bad files never persist
        File persistDir = Files.createTempDirectory("tbt-speed-unit").toFile();
        try {
            TurnFormat.setSpeedUnitDirForTest(persistDir);
            TurnFormat.resetTrapForTest();
            TurnFormat.onStatus(1);
            TurnFormat.onNextTurn(4, 1, 270);
            File marker = new File(persistDir, "car-speed-unit-ok");

            // Bad / non-kmh marker file must not bypass validation
            FileOutputStream badOut = new FileOutputStream(marker);
            badOut.write("mph\n".getBytes("UTF-8"));
            badOut.close();
            assertTrue("Non-kmh marker does not validate unit", !TurnFormat.isCarSpeedUnitOkForTest());
            marker.delete();

            // Wrong-unit speeds never validate and never write marker file
            long pBase = 50000L;
            for (int k = 0; k < 15; k++) {
                TurnFormat.setMockNowForTest(pBase + k * 1000L);
                TurnFormat.onVehicleSpeed(45, true); // mph-scale wrong unit vs 20 m/s
                TurnFormat.onNextTurnDistance(450 - k * 20, 450 - k * 20, 0);
            }
            assertTrue("Wrong unit never validates", !TurnFormat.isCarSpeedUnitOkForTest());
            assertTrue("Wrong unit writes no marker file", !marker.exists());

            // A speed held through steady-speed silences (10 s gaps) doesn't count toward the check:
            // held, it agrees with any slow pace whatever its scale. Nothing validates, nothing is written.
            TurnFormat.resetTrapForTest();
            TurnFormat.onStatus(1);
            TurnFormat.onNextTurn(4, 2, 90);
            long sGapT = 70000L;
            int sGapM = 2500;
            TurnFormat.setMockNowForTest(sGapT);
            TurnFormat.onVehicleSpeed(72, true); // set once, then silent across 10 s intervals
            for (int k = 0; k < TurnFormat.CAR_SPEED_VALIDATE_WINDOW + 1; k++) {
                TurnFormat.setMockNowForTest(sGapT);
                if (k == 6) TurnFormat.onVehicleSpeed(72, true);
                TurnFormat.onNextTurnDistance(sGapM, sGapM, 0);
                sGapT += 10000L;
                sGapM -= 200;
            }
            assertTrue("A speed held through > 2 s silences doesn't validate", !TurnFormat.isCarSpeedUnitOkForTest());
            assertTrue("and writes no marker file", !marker.exists());

            // Seven of ten agreeing (one short) writes nothing
            TurnFormat.resetTrapForTest();
            TurnFormat.onStatus(1);
            TurnFormat.onNextTurn(4, 2, 90);
            for (int k = 0; k < TurnFormat.CAR_SPEED_VALIDATE_WINDOW + 1; k++) {
                TurnFormat.setMockNowForTest(120000L + k * 1000L);
                TurnFormat.onVehicleSpeed(k >= 1 && k <= 3 ? 45 : 72, true); // pairs 1-3 disagree
                TurnFormat.onNextTurnDistance(2000 - k * 20, 2000 - k * 20, 0);
            }
            assertTrue("Seven of ten agreeing doesn't validate", !TurnFormat.isCarSpeedUnitOkForTest());
            assertTrue("Seven of ten agreeing writes no marker file", !marker.exists());

            // A fresh speed with each report validates and persists the marker, 0600 in a 0700 folder
            TurnFormat.resetTrapForTest();
            TurnFormat.onStatus(1);
            TurnFormat.onNextTurn(4, 2, 90);
            feedReports(140000L, 2500, 20.0f, 72, TurnFormat.CAR_SPEED_VALIDATE_WINDOW + 1);
            assertTrue("Ten fresh agreeing paces validate", TurnFormat.isCarSpeedUnitOkForTest());
            assertTrue("Validated speed unit persists marker file", marker.isFile());
            String saved = new String(Files.readAllBytes(marker.toPath()), "UTF-8").trim();
            assertEquals("Persisted marker content", "kmh", saved);
            assertEquals("Marker file is 0600", "rw-------",
                java.nio.file.attribute.PosixFilePermissions.toString(Files.getPosixFilePermissions(marker.toPath())));
            assertEquals("Its folder is 0700", "rwx------",
                java.nio.file.attribute.PosixFilePermissions.toString(Files.getPosixFilePermissions(persistDir.toPath())));

            // Simulated reboot clears RAM state; the first moving report loads the marker itself
            TurnFormat.resetTrapForTest();
            assertTrue("Reboot: not trusted until something reads the marker", !TurnFormat.carSpeedUnitOkNoLoadForTest());
            TurnFormat.onStatus(1);
            TurnFormat.onNextTurn(4, 2, 90);
            handler.lastRunnable = null;
            TurnFormat.setMockNowForTest(200000L);
            TurnFormat.onVehicleSpeed(54, true); // 15 m/s
            TurnFormat.onNextTurnDistance(300, 300, 0);
            assertTrue("The first moving report after a reboot loads the persisted unit", TurnFormat.carSpeedUnitOkNoLoadForTest());
            assertTrue("Persisted unit schedules smooth tick on first moving report after reboot", handler.lastRunnable != null);

            // Once trusted, the unit is checked over 200 m spans: a car speed 0.625x the countdown's pace
            // (45 km/h against 20 m/s) is low in every span; four of the last five low spans drop the unit
            TurnFormat.resetTrapForTest();
            TurnFormat.onStatus(1);
            TurnFormat.onNextTurn(4, 2, 90);
            long tr = feedReports(220000L, 3000, 20.0f, 45, 1 + 4 * 10); // 4 spans of 200 m
            assertTrue("Four low 200 m spans are not yet five", TurnFormat.carSpeedUnitOkNoLoadForTest() && marker.isFile());
            tr = feedReports(tr, 3000 - 41 * 20, 20.0f, 45, 10);           // the fifth
            assertTrue("Five low spans drop a persisted unit", !TurnFormat.carSpeedUnitOkNoLoadForTest());
            assertTrue("and delete its marker file", !marker.exists());
            TurnFormat.resetTrapForTest();
            assertTrue("A dropped unit stays dropped after a reboot", !TurnFormat.isCarSpeedUnitOkForTest());
            TurnFormat.onStatus(1);
            TurnFormat.onNextTurn(4, 2, 90);
            feedReports(300000L, 2500, 20.0f, 72, TurnFormat.CAR_SPEED_VALIDATE_WINDOW + 1);
            assertTrue("It validates again from fresh agreeing paces", TurnFormat.isCarSpeedUnitOkForTest() && marker.isFile());

            // Three low spans of five (two agreeing) keep it; a fourth low one drops it
            tr = feedReports(311000L, 2280, 20.0f, 72, 10);              // one agreeing span
            tr = feedReports(tr, 2080, 20.0f, 45, 30);                   // three low
            tr = feedReports(tr, 1480, 20.0f, 72, 10);                   // one agreeing
            assertTrue("Three low spans of five keep the unit", TurnFormat.carSpeedUnitOkNoLoadForTest() && marker.isFile());
            tr = feedReports(tr, 1280, 20.0f, 45, 10);                   // low, low, low, agree, low
            assertTrue("Four low spans of five drop it", !TurnFormat.carSpeedUnitOkNoLoadForTest() && !marker.exists());


            // A coarse feed (30 m steps every 2 s, holding in between, at 15 m/s) averages out over a span:
            // its single pace pairs read 30 m/s, but the unit is kept
            TurnFormat.resetTrapForTest();
            TurnFormat.onStatus(1);
            TurnFormat.onNextTurn(4, 2, 90);
            feedReports(400000L, 2500, 20.0f, 72, TurnFormat.CAR_SPEED_VALIDATE_WINDOW + 1);
            assertTrue("Validated once more", TurnFormat.carSpeedUnitOkNoLoadForTest() && marker.isFile());
            int coarse = 2200;
            for (int k = 0; k < 120; k++) {
                TurnFormat.setMockNowForTest(412000L + k * 1000L);
                if (k % 5 == 0) TurnFormat.onVehicleSpeed(54, true);   // 15 m/s, reported now and then
                if (k % 2 == 1) coarse -= 30;
                TurnFormat.onNextTurnDistance(coarse, coarse, 0);
            }
            assertTrue("A coarse feed's steps keep the unit", TurnFormat.carSpeedUnitOkNoLoadForTest() && marker.isFile());
            // A car speed 18 % above the countdown's pace (72 km/h against 17 m/s) is within the band: kept
            feedReports(540000L, 2000, 17.0f, 72, 1 + 6 * 12);
            assertTrue("A speed 18 % off over six spans keeps the unit", TurnFormat.carSpeedUnitOkNoLoadForTest() && marker.isFile());
            int[] spans = TurnFormat.revokeSpansForTest();
            assertTrue("and its spans all read in band", spans[0] == 0 && spans[1] == 0 && spans[2] == TurnFormat.REVOKE_SPANS);

            // Without a reset, a dropped unit validates again with its span history cleared: two low
            // spans after it aren't enough
            TurnFormat.resetTrapForTest();
            TurnFormat.onStatus(1);
            TurnFormat.onNextTurn(4, 2, 90);
            long tr2 = feedReports(1000000L, 2500, 20.0f, 72, TurnFormat.CAR_SPEED_VALIDATE_WINDOW + 1);
            tr2 = feedReports(tr2, 2280, 20.0f, 45, 50);                  // five low spans: dropped
            assertTrue("Dropped before validating again", !TurnFormat.carSpeedUnitOkNoLoadForTest());
            tr2 = feedReports(tr2 + 20000L, 2500, 20.0f, 72, TurnFormat.CAR_SPEED_VALIDATE_WINDOW + 1);
            assertTrue("A dropped unit validates again", TurnFormat.carSpeedUnitOkNoLoadForTest() && marker.isFile());
            tr2 = feedReports(tr2, 2280, 20.0f, 45, 10);                  // one low span right away
            assertTrue("Its old low spans were cleared on the drop", TurnFormat.carSpeedUnitOkNoLoadForTest() && marker.isFile());

            // Too high drops it too: the car's 72 km/h (20 m/s) against a 12 m/s countdown
            TurnFormat.resetTrapForTest();
            TurnFormat.onStatus(1);
            TurnFormat.onNextTurn(4, 2, 90);
            feedReports(1200000L, 2500, 20.0f, 72, TurnFormat.CAR_SPEED_VALIDATE_WINDOW + 1);
            assertTrue("Validated before the high spans", TurnFormat.carSpeedUnitOkNoLoadForTest());
            // (the saved unit loads at once, so the validating run's 200 m is an agreeing span)
            long th = feedReports(1211000L, 2280, 12.0f, 72, 1 + 3 * 17);
            assertTrue("An agreeing span and three high ones keep it", TurnFormat.carSpeedUnitOkNoLoadForTest());
            feedReports(th, 2280 - 52 * 12, 12.0f, 72, 18);
            assertTrue("A fourth high span of five drops it", !TurnFormat.carSpeedUnitOkNoLoadForTest() && !marker.exists());

            // Off to both sides doesn't count as one side: three high spans and a low one keep it
            TurnFormat.resetTrapForTest();
            TurnFormat.onStatus(1);
            TurnFormat.onNextTurn(4, 2, 90);
            feedReports(1400000L, 3000, 20.0f, 72, TurnFormat.CAR_SPEED_VALIDATE_WINDOW + 1);
            assertTrue("Validated before the mixed spans", TurnFormat.carSpeedUnitOkNoLoadForTest() && marker.isFile());
            long tm = feedReports(1411000L, 2780, 12.0f, 72, 51);         // three high
            tm = feedReports(tm, 2780 - 51 * 12, 20.0f, 45, 22);         // then a low one (after the join span)
            int[] mixed = TurnFormat.revokeSpansForTest();
            assertTrue("Mixed sides keep the unit, each counted on its own side (" + mixed[0] + " high, " + mixed[1] + " low)",
                TurnFormat.carSpeedUnitOkNoLoadForTest() && marker.isFile() && mixed[0] == 3 && mixed[1] >= 1 && mixed[1] < mixed[0]);

            // Unwritable directory validates in memory without throwing
            TurnFormat.setSpeedUnitDirForTest(new File("/proc/evergreen-speed-unit-cannot-write"));
            TurnFormat.resetTrapForTest();
            TurnFormat.onStatus(1);
            TurnFormat.onNextTurn(4, 1, 270);
            feedReports(210000L, 1200, 20.0f, 72, TurnFormat.CAR_SPEED_VALIDATE_WINDOW + 1);
            assertTrue("Unwritable persistence directory still validates in memory", TurnFormat.isCarSpeedUnitOkForTest());
        } finally {
            TurnFormat.setSpeedUnitDirForTest(new java.io.File("/proc/evergreen-speed-unit-cannot-write"));
            File[] leftover = persistDir.listFiles();
            if (leftover != null) {
                for (File lf : leftover) lf.delete();
            }
            persistDir.delete();
        }

        // 3c2. Wrong-unit car speed never validates and never extrapolates even when one interval agrees
        TurnFormat.resetTrapForTest();
        TurnFormat.onStatus(1);
        TurnFormat.onNextTurn(4, 1, 270);
        long wBase = 100000L;
        for (int k = 0; k < 15; k++) {
            TurnFormat.setMockNowForTest(wBase + k * 1000L);
            TurnFormat.onVehicleSpeed(108, true); // 30 m/s vs 20 m/s -> 1.5x wrong unit
            TurnFormat.onNextTurnDistance(450 - k * 20, 450 - k * 20, 0);
        }
        TurnFormat.setMockNowForTest(wBase + 15000L);
        TurnFormat.onVehicleSpeed(72, true); // momentarily matches pace on one report, still wrong history
        TurnFormat.onNextTurnDistance(150, 150, 0);
        assertTrue("1.5x wrong car speed never validates", !TurnFormat.isCarSpeedUnitOkForTest());
        assertTrue("Unvalidated wrong-unit car speed schedules no tick", handler.lastRunnable == null);

        // 3c3. Validate 72 km/h (20 m/s), then resist a Google post-stall pace spike
        TurnFormat.resetTrapForTest();
        TurnFormat.onStatus(1);
        TurnFormat.setMockNowForTest(500L);
        TurnFormat.onCarTrap(carTrap());
        TurnFormat.onNextTurn(4, 1, 270);
        long vt = 20000L;
        int vm = 500;
        for (int k = 0; k < TurnFormat.CAR_SPEED_VALIDATE_WINDOW + 1; k++) {
            TurnFormat.setMockNowForTest(vt);
            TurnFormat.onVehicleSpeed(72, true); // 20.0 m/s
            TurnFormat.onNextTurnDistance(vm, vm, 0);
            vt += 1000L;
            vm -= 20;
        }
        assertTrue("True 72 km/h unit validates", TurnFormat.isCarSpeedUnitOkForTest());
        TurnFormat.setMockNowForTest(vt);
        TurnFormat.onVehicleSpeed(72, true); // 20.0 m/s
        TurnFormat.onNextTurnDistance(vm - 40, vm - 40, 0); // 60 m delta in 1 s -> pace 60 m/s!
        TurnFormat.setMockNowForTest(vt + 250L);
        handler.advanceAndRun(250); // Should subtract ~5 m (car 20 m/s * 0.25s), NOT 15 m (Google 60 m/s)
        assertEquals("Validated car speed resists Google post-stall spike (240 - 5 = 235)", vm - 40 - 5, TurnFormat.getLastSentEstimatedMeters());

        // 3d. Outside-window: cluster, HUD, and lane box all agree (no fractional truncation drift)
        TurnFormat.onNextTurn(4, 1, 270);
        TurnFormat.setMockNowForTest(19000L);
        TurnFormat.onNextTurnDistance(1550, 5085, 3);
        TurnFormat.formatTBT(70, 65535, 270.0f, 1.0f, 2, 32);
        assertEquals("Outside window cluster 1.0 mi", 1.0f, TurnFormat.getTbtDistance());
        assertEquals("Outside window HUD/lane matches cluster 1.0 mi", 1.0f, TurnFormat.shownDistance(1.0f, 2));
        LaneLogger.resetLaneDedupe();

        // 4. Non-increasing and clamped to >= 0 (with validated fresh car speed)
        TurnFormat.onNextTurn(4, 2, 90);
        TurnFormat.setMockNowForTest(vt + 5000L);
        TurnFormat.onVehicleSpeed(108, true); // 30 m/s
        TurnFormat.onNextTurnDistance(20, 20, 0);
        TurnFormat.formatTBT(67, 65535, 90.0f, 20.0f, 0, 10);
        TurnFormat.setMockNowForTest(vt + 6000L); // age 1.0s -> 20 - 30*1.0 = -10 -> 0m
        TurnFormat.onVehicleSpeed(108, true);
        handler.advanceAndRun(250);
        assertEquals("Estimated meters clamped to 0", 0, TurnFormat.getLastSentEstimatedMeters());
        assertEquals("Smooth bar reaches lowest point (1%) at 0 m", 1, cluster.lastTrapBar);

        // 5. Stop on maneuver change
        TurnFormat.onNextTurn(4, 2, 90);
        TurnFormat.setMockNowForTest(vt + 10000L);
        TurnFormat.onVehicleSpeed(72, true);
        TurnFormat.onNextTurnDistance(280, 280, 0);
        assertTrue("Tick scheduled before maneuver change", handler.lastRunnable != null);
        TurnFormat.onNextTurn(3, 1, 45); // SLIGHT_LEFT
        assertTrue("Tick cancelled on maneuver change", handler.lastRunnable == null);
        assertTrue("Pace reset on maneuver change", TurnFormat.getCurrentPace() < 0);

        // 6. Stop on status != 1
        TurnFormat.onNextTurn(4, 2, 90);
        TurnFormat.setMockNowForTest(vt + 15000L);
        TurnFormat.onVehicleSpeed(72, true);
        TurnFormat.onNextTurnDistance(280, 280, 0);
        assertTrue("Tick scheduled before status 3", handler.lastRunnable != null);
        TurnFormat.onStatus(3); // Rerouting
        assertTrue("Tick cancelled on status 3", handler.lastRunnable == null);

        // 7. No ticks outside AR window (e.g. 550m > 483m)
        TurnFormat.onStatus(1);
        TurnFormat.onNextTurn(4, 2, 90);
        TurnFormat.setMockNowForTest(vt + 20000L);
        TurnFormat.onVehicleSpeed(72, true);
        TurnFormat.onNextTurnDistance(550, 550, 0);
        assertTrue("No ticks scheduled outside AR window", handler.lastRunnable == null);

        // 8. Flags off
        TurnFormat.setArSmoothFlagForTest(false);
        TurnFormat.onNextTurn(4, 2, 90);
        TurnFormat.setMockNowForTest(vt + 25000L);
        TurnFormat.onVehicleSpeed(72, true);
        TurnFormat.onNextTurnDistance(280, 280, 0);
        assertTrue("No ticks when AR-SMOOTH off", handler.lastRunnable == null);

        TurnFormat.setArSmoothFlagForTest(true);
        TurnFormat.setArHudFlagForTest(false);
        TurnFormat.onNextTurn(4, 2, 90);
        TurnFormat.setMockNowForTest(vt + 30000L);
        TurnFormat.onVehicleSpeed(72, true);
        TurnFormat.onNextTurnDistance(280, 280, 0);
        assertTrue("No ticks when AR-HUD off", handler.lastRunnable == null);

        // 9. Mid-tick maneuver callback at 950ms uses smoothed estimate, not raw Google report. A tick
        // before the display's first frame leaves the bar alone; the frame starts it full
        TurnFormat.setArHudFlagForTest(true);
        TurnFormat.setArSmoothFlagForTest(true);
        TurnFormat.onStatus(1);
        TurnFormat.onNextTurn(4, 1, 270);
        long mt = vt + 40000L;
        TurnFormat.setMockNowForTest(mt);
        TurnFormat.onCarTrap(carTrap()); // the car navigation repeats its frame every few seconds
        TurnFormat.onVehicleSpeed(72, true); // 20.0 m/s
        TurnFormat.onNextTurnDistance(280, 280, 0);
        int before = cluster.lastTrapBar;

        TurnFormat.setMockNowForTest(mt + 250L); // 250ms tick: 275m - 28m = 247m, no frame yet
        handler.advanceAndRun(250);
        assertEquals("Tick at 250ms before the display's first frame: the bar left alone", before, cluster.lastTrapBar);

        TurnFormat.setMockNowForTest(mt + 300L); // the frame: the display starts 247 m from the stop line
        TurnFormat.formatTBT(70, 0, 270.0f, 280.0f, 0, 0);
        assertEquals("The display starts with the bar full", 100, TurnFormat.getTrapBarForTest());
        assertEquals("... in the turn frame's tenths too", 100, TurnFormat.getTbtBar());

        TurnFormat.setMockNowForTest(mt + 500L); // 500ms tick: 270m - 28m = 242m
        handler.advanceAndRun(250);
        assertEquals("Tick at 500ms bar (242 of 247 m: round(97.98) = 98)", 98, cluster.lastTrapBar);

        TurnFormat.setMockNowForTest(mt + 750L); // 750ms tick: 265m - 28m = 237m
        handler.advanceAndRun(250);
        assertEquals("Tick at 750ms bar (237 of 247 m: round(95.95) = 96)", 96, cluster.lastTrapBar);
        int tick750Bar = cluster.lastTrapBar;

        // Maneuver callback at 950ms reads current monotonic tick estimate without mutating (265 m -> adj 237 m)
        TurnFormat.setMockNowForTest(mt + 950L);
        TurnFormat.formatTBT(70, 0, 270.0f, 280.0f, 0, 0);
        assertTrue("Trap bar at 950ms maneuver callback (" + TurnFormat.getTrapBarForTest() +
            ") must not exceed the 750ms tick's (" + tick750Bar + ")",
            TurnFormat.getTrapBarForTest() <= tick750Bar);
        assertEquals("Trap bar at 950ms follows latest tick estimate (237 m -> 96)", 96, TurnFormat.getTrapBarForTest());
        assertEquals("The turn frame's bar is in tenths (237 of 247 m -> 100)", 100, TurnFormat.getTbtBar());
        assertEquals("Number at 950ms matches tick estimate in car steps (237 m -> 250 m)", 250.0f, TurnFormat.getTbtDistance());

        // 10. Status != 1 && != 3 clears effective icon so a later outside-window frame cannot reuse it
        TurnFormat.setMockNowForTest(mt + 10000L);
        TurnFormat.onStatus(1);
        TurnFormat.onRawManeuver(22, -1, -1); // OFF_RAMP_SLIGHT_RIGHT -> effIcon 81, card 164
        TurnFormat.onNextTurn(3, 2, -1);
        TurnFormat.onStatus(2); // arrived / stopped
        TurnFormat.formatTBT(67, 0, 0.0f, 3000.0f, 0, 0);
        assertEquals("After status 2, outside-window frame keeps its own icon 67 instead of stale card 164 or effIcon 81",
            67, TurnFormat.getTbtDisplayType());

        // 11. With ar_hud off, GPM's bar and barErr pass through unchanged (e.g. bar=254, barErr=-2)
        TurnFormat.setArHudFlagForTest(false);
        TurnFormat.formatTBT(67, 0, 0.0f, 300.0f, 0, 0, 0, 254, -2);
        assertEquals("AR-HUD off keeps bar 254", 254, TurnFormat.getTbtBar());
        assertEquals("AR-HUD off keeps barErr -2", -2, TurnFormat.getTbtBarErr());
        TurnFormat.setArHudFlagForTest(true);
        TurnFormat.onStatus(1);
        TurnFormat.onNextTurn(4, 2, 90);
        TurnFormat.onNextTurnDistance(200, 200, 0);
        TurnFormat.formatTBT(67, 0, 0.0f, 200.0f, 0, 0, 0, 254, -2);
        assertEquals("AR-HUD on inside window clears incoming barErr -2 to 0", 0, TurnFormat.getTbtBarErr());

        // 12. Duplicate tick chain regression: already-dequeued runnable superseded by a report must not reschedule
        TurnFormat.setArHudFlagForTest(true);
        TurnFormat.setArSmoothFlagForTest(true);
        QueueHandler qh = new QueueHandler();
        TurnFormat.setSmoothHandlerForTest(qh, cluster);
        TurnFormat.onStatus(1);
        long ot = mt + 20000L;
        TurnFormat.setMockNowForTest(ot);
        TurnFormat.onVehicleSpeed(72, true); // already validated above
        TurnFormat.onNextTurn(4, 2, -1);
        TurnFormat.onNextTurnDistance(285, 0, 6);
        assertEquals("One tick queued before orphan race", 1, qh.q.size());
        java.util.List<Runnable> orphans = new java.util.ArrayList<Runnable>();
        for (int rep = 0; rep < 3; rep++) {
            Runnable taken = qh.q.remove(0); // looper dequeued it before onNextTurnDistance arrived
            orphans.add(taken);
            ot += 250L;
            TurnFormat.setMockNowForTest(ot);
            TurnFormat.onVehicleSpeed(72, true);
            TurnFormat.onNextTurnDistance(285 - 5 * (rep + 1), 0, 6); // cancels superseded ref (absent) and posts replacement
            taken.run(); // already-dequeued runnable runs -> must exit early without re-posting
            assertEquals("Orphan tick race " + (rep + 1) + " keeps single active chain", 1, qh.q.size());
        }
        TurnFormat.onNextTurn(3, 1, -1); // maneuver change cancels the single active runnable
        assertEquals("Maneuver change leaves 0 queued ticks", 0, qh.q.size());
        for (Runnable r : orphans) r.run();
        assertEquals("Running dequeued orphans after cancel keeps 0 queued ticks", 0, qh.q.size());

        // Cleanup
        TurnFormat.setMockNowForTest(null);
        TurnFormat.setArHudFlagForTest(false);
        TurnFormat.setArSmoothFlagForTest(false);
        TurnFormat.cancelSmooth();
        System.out.println("PASS: Smooth Distance (EVERGREEN-AR-SMOOTH) test suite passed.");
    }

    private static int[] adasPacket(int odo, int gen, int[]... stubs) {
        int[] p = new int[7 + stubs.length * 7];
        p[0] = odo;
        p[1] = 10;
        p[2] = 1;
        p[3] = 1;
        p[4] = 2;
        p[5] = gen;
        p[6] = stubs.length;
        for (int i = 0; i < stubs.length; i++) {
            System.arraycopy(stubs[i], 0, p, 7 + i * 7, 7);
        }
        return p;
    }

    private static int[] stub(int place, int ahead, int subPath, int relProb, int angleByte, int frc, int fow, int lanes) {
        return new int[]{place, ahead, subPath, relProb, angleByte, (frc << 4) | fow, lanes};
    }

    private static File resolveAdasFixture() {
        File f = new File("test/fixtures/adas-replay.tsv");
        if (f.isFile()) return f;
        f = new File("src/hud/gpm/test/fixtures/adas-replay.tsv");
        assertTrue("missing adas-replay.tsv fixture", f.isFile());
        return f;
    }

    private static byte[] decodeHexBytes(String hex) {
        byte[] b = new byte[hex.length() / 2];
        for (int i = 0; i < b.length; i++) {
            b[i] = (byte) Integer.parseInt(hex.substring(2 * i, 2 * i + 2), 16);
        }
        return b;
    }

    /** Replay each section of adas-replay.tsv through a V2.3 decoder into TurnFormat. */
    private static void replayRecordedAdasSections() throws Exception {
        java.io.BufferedReader br = new java.io.BufferedReader(new java.io.FileReader(resolveAdasFixture()));
        String line;
        String section = null;
        int odo = 0, lastPosOff = 0, posFrc = 0, posFow = 0, posLanes = 0, hGen = 1;
        int[][] stubBuf = new int[16][7];
        int stubCount = 0;
        long baseTime = 2000000L;
        int curEvent = -1, curSide = -1;
        int rampCrossingMatches = 0;
        int freewayForkMatchCount = 0;
        int freewayExitCardCount = 0;
        int freewayExitOptionACount = 0;
        int freewayCrossingMatches = 0;
        int streetZeroSideChecks = 0;
        int coarseUnlatchedChecks = 0, coarseFineMatches = 0;

        while ((line = br.readLine()) != null) {
            line = line.trim();
            if (line.length() == 0 || line.startsWith("#")) continue;
            String[] p = line.split("\\s+");
            if ("section".equals(p[0])) {
                section = p[1];
                baseTime += 50000L;
                odo = 0; lastPosOff = 0; posFrc = 0; posFow = 0; posLanes = 0; hGen = 1;
                stubCount = 0; curEvent = -1; curSide = -1;
                TurnFormat.setMockNowForTest(baseTime);
                TurnFormat.resetTrapForTest();
                TurnFormat.setArHudFlagForTest(true);
                TurnFormat.setAdasEnabledForTest(true);
                TurnFormat.onStatus(1);
                continue;
            }
            if (section == null) continue;
            long nowMs = baseTime + Long.parseLong(p[0]);
            TurnFormat.setMockNowForTest(nowMs);
            String kind = p[1];
            if ("adas".equals(kind)) {
                int typ = Integer.parseInt(p[2]);
                byte[] b = decodeHexBytes(p[3]);
                if (typ == 0x31) {
                    int posOff = (b[0] & 0xff) | ((b[1] & 0x1f) << 8);
                    int posPath = ((b[1] >> 5) & 0x07) | ((b[2] & 0x03) << 3);
                    if (posPath == 8) {
                        if (stubCount > 0) {
                            int[] pkt = new int[7 + stubCount * 7];
                            pkt[0] = odo; pkt[1] = lastPosOff; pkt[2] = posFrc; pkt[3] = posFow; pkt[4] = posLanes;
                            pkt[5] = hGen; pkt[6] = stubCount;
                            for (int i = 0; i < stubCount; i++) System.arraycopy(stubBuf[i], 0, pkt, 7 + i * 7, 7);
                            TurnFormat.onAdasPacket(pkt, nowMs);
                            stubCount = 0;
                        }
                        odo += posOff;
                        lastPosOff = posOff;
                        posFrc = (b[5] >> 3) & 0x07;
                        posFow = ((b[5] >> 6) & 0x03) | ((b[6] & 0x03) << 2);
                        posLanes = (b[6] >> 2) & 0x0f;
                        int[] pkt = new int[]{odo, lastPosOff, posFrc, posFow, posLanes, hGen, 0};
                        TurnFormat.onAdasPacket(pkt, nowMs);
                    }
                } else if (typ == 0x32) {
                    int segPath = ((b[1] >> 5) & 0x07) | ((b[2] & 0x07) << 3);
                    if (segPath == 0) {
                        hGen++;
                        stubCount = 0;
                        int[] pkt = new int[]{odo, lastPosOff, posFrc, posFow, posLanes, hGen, 0};
                        TurnFormat.onAdasPacket(pkt, nowMs);
                    }
                } else if (typ == 0x33) {
                    int stubPath = ((b[1] >> 5) & 0x07) | ((b[2] & 0x07) << 3);
                    if (stubPath == 8 && stubCount < 16) {
                        int off = (b[0] & 0xff) | ((b[1] & 0x1f) << 8);
                        int subPath = ((b[2] >> 5) & 0x07) | ((b[3] & 0x07) << 3);
                        int relProb = (b[3] >> 3) & 0x1f;
                        int frc = b[4] & 0x07;
                        int turnAngle = b[5] & 0xff;
                        int fow = b[6] & 0x0f;
                        int lanes = (b[6] >> 4) & 0x0f;
                        stubBuf[stubCount][0] = odo - lastPosOff + off;
                        stubBuf[stubCount][1] = off - lastPosOff;
                        stubBuf[stubCount][2] = subPath;
                        stubBuf[stubCount][3] = relProb;
                        stubBuf[stubCount][4] = turnAngle;
                        stubBuf[stubCount][5] = (frc << 4) | fow;
                        stubBuf[stubCount][6] = lanes;
                        stubCount++;
                    }
                }
            } else if ("status".equals(kind)) {
                TurnFormat.onStatus(Integer.parseInt(p[2]));
            } else if ("speed".equals(kind)) {
                TurnFormat.onVehicleSpeed(Integer.parseInt(p[2]), Integer.parseInt(p[3]) == 1);
            } else if ("nav".equals(kind)) {
                TurnFormat.onRawManeuver(Integer.parseInt(p[2]), Integer.parseInt(p[3]), Integer.parseInt(p[4]));
            } else if ("turn".equals(kind)) {
                curEvent = Integer.parseInt(p[2]);
                curSide = Integer.parseInt(p[3]);
                TurnFormat.onNextTurn(curEvent, curSide, Integer.parseInt(p[4]));
            } else if ("dist".equals(kind)) {
                if (stubCount > 0) {
                    int[] pkt = new int[7 + stubCount * 7];
                    pkt[0] = odo; pkt[1] = lastPosOff; pkt[2] = posFrc; pkt[3] = posFow; pkt[4] = posLanes;
                    pkt[5] = hGen; pkt[6] = stubCount;
                    for (int i = 0; i < stubCount; i++) System.arraycopy(stubBuf[i], 0, pkt, 7 + i * 7, 7);
                    TurnFormat.onAdasPacket(pkt, nowMs);
                    stubCount = 0;
                }
                int meters = Integer.parseInt(p[2]);
                int disp = Integer.parseInt(p[3]);
                int unit = Integer.parseInt(p[4]);
                TurnFormat.onNextTurnDistance(meters, disp, unit);
                if (curEvent < 0) continue;
                int dt = curEvent == 14 ? 65 : (curEvent == 8 ? (curSide == 2 ? 81 : 82) : (curSide == 2 ? 67 : 70));
                int scale = unit == 6 ? 3 : 2;
                float distArg = scale == 3 ? (disp / 1000.0f) : (disp / 1000.0f);
                TurnFormat.formatTBT(dt, 0, 0.0f, distArg, scale, 0);
                int outType = TurnFormat.getTbtDisplayType();
                float outDir = TurnFormat.getTbtDirection();
                int outSide = TurnFormat.getTbtSideStreet();
                // Never guess exits/forks for ordinary street turns with no branches
                if ("ramp-crossing-and-streets".equals(section)) {
                    if (curEvent == 4 && curSide == 2 && meters >= 100 && meters <= 145 && outSide == 0x0811) {
                        assertEquals("ramp crossing renders 13 @ 90", 13, outType);
                        assertEquals("ramp crossing dir 90", 90.0f, outDir);
                        rampCrossingMatches++;
                    } else if ((curEvent == 4 || curEvent == 5) && meters > 180) {
                        assertEquals("ordinary street turn keeps SIDE=0", 0, outSide);
                        streetZeroSideChecks++;
                    }
                    if (curEvent == 14) {
                        assertTrue("crossing never produces diverge card 146/148", outType != 146 && outType != 148);
                    }
                } else if ("freeway-fork-exit-and-crossing".equals(section)) {
                    if (curEvent == 14 && meters >= 200 && meters <= 280 && outSide == 0x0003) {
                        assertEquals("straight at freeway fork renders 13 @ 0", 13, outType);
                        assertEquals("straight at freeway fork dir 0", 0.0f, outDir);
                        freewayForkMatchCount++;
                    } else if (curEvent == 8 && curSide == 2 && meters > 1770) {
                        assertEquals("off-ramp R outside window -> card 164", 164, outType);
                        freewayExitCardCount++;
                    } else if (curEvent == 8 && curSide == 2 && meters <= 1770 && meters >= 1000) {
                        assertEquals("off-ramp R inside Option A -> 17", 17, outType);
                        assertEquals("off-ramp R inside Option A dir 90", 90.0f, outDir);
                        freewayExitOptionACount++;
                    } else if (curEvent == 4 && curSide == 2 && meters >= 110 && meters <= 145 && outSide == 0x0811) {
                        assertEquals("freeway exit crossing renders 13 @ 90", 13, outType);
                        freewayCrossingMatches++;
                    }
                } else if ("coarse-distance-forks".equals(section)) {
                    // A phone distance in 0.1 mi steps above 0.2 mi, then in 100 ft steps
                    if ((curEvent == 9 || curEvent == 8) && curSide == 1 && unit == 4) {
                        assertTrue("coarse steps fit no junction at " + meters, !TurnFormat.adasLatchedForTest());
                        coarseUnlatchedChecks++;
                    } else if ((curEvent == 9 || curEvent == 8) && curSide == 1 && meters <= 244 && meters >= 30) {
                        assertTrue("fine steps fit the junction at " + meters, TurnFormat.adasLatchedForTest());
                        assertEquals("fork or exit left at " + meters, curEvent == 9 ? 25 : 18, outType);
                        assertEquals("fork or exit left dir 270 at " + meters, 270.0f, outDir);
                        coarseFineMatches++;
                    }
                }
            }
        }
        br.close();
        assertTrue("ramp-crossing section saw 0x0811 crossing", rampCrossingMatches > 0);
        assertTrue("ramp-crossing section checked street turns keep SIDE=0", streetZeroSideChecks > 0);
        assertTrue("freeway section saw STRAIGHT diverge at fork", freewayForkMatchCount > 0);
        assertTrue("freeway section saw OFF_RAMP R card 164 before window", freewayExitCardCount > 0);
        assertTrue("freeway section saw OFF_RAMP R Option A 17 in window", freewayExitOptionACount > 0);
        assertTrue("freeway section saw 0x0811 crossing after exit", freewayCrossingMatches > 0);
        assertTrue("coarse section checked its coarse steps", coarseUnlatchedChecks >= 40);
        assertTrue("coarse section saw the junctions fitted in fine steps", coarseFineMatches >= 15);
    }

    /** A slight right at distance m with the car's odometer at odo: the frame's type. */
    private static int slightRightAt(long t, int odo, int gen, int m) {
        TurnFormat.setMockNowForTest(t);
        TurnFormat.onAdasPacket(adasPacket(odo, gen), t);
        TurnFormat.onNextTurnDistance(m, m, 5);
        TurnFormat.formatTBT(66, 0, 0.0f, m, 3, 0);
        return TurnFormat.getTbtDisplayType();
    }

    private static long adasStart(long t) {
        TurnFormat.setMockNowForTest(t);
        TurnFormat.resetTrapForTest();
        TurnFormat.setArHudFlagForTest(true);
        TurnFormat.setAdasEnabledForTest(true);
        TurnFormat.onStatus(2);
        TurnFormat.onStatus(1);
        TurnFormat.onVehicleSpeed(100, true);
        return t;
    }

    /**
     * A latched junction stays latched while the phone's distance is within 80 m of it, so the
     * picture doesn't flip at the edge of the search tolerance; and a phone distance that stands
     * still while the car moves (rounded to coarse steps) fits no junction until it moves finely.
     */
    /**
     * After a reroute the junction match starts again from the phone's new distance, and a turn
     * where the car's map has no junction (a road it lacks) gets exactly the pictures it gets
     * without the feed.
     */
    private static void testAdasRerouteAndUnmappedRoad() throws Exception {
        System.out.println("Testing the junction match after a reroute and where the car's map has no junction...");
        long t = adasStart(9000000L);
        TurnFormat.onAdasPacket(adasPacket(1000, 41,
                stub(1300, 300, 8, 21, 0, 1, 1, 4),
                stub(1300, 300, 9, 9, 8, 1, 5, 1)), t);
        TurnFormat.onNextTurn(3, 2, -1);
        assertEquals("before the reroute: the car's exit", 17, slightRightAt(t, 1000, 41, 300));
        assertTrue("before the reroute: latched", TurnFormat.adasLatchedForTest());

        // The phone reroutes; its new route's slight right is 600 m on, where the car's horizon has
        // no junction (the old one is 280 m ahead, then passed): nothing fits
        TurnFormat.onStatus(3);
        TurnFormat.onStatus(1);
        TurnFormat.onNextTurn(3, 2, -1);
        for (int m = 600; m >= 300; m -= 20) {
            int type = slightRightAt(t + 1000L + (600 - m) * 50L, 1020 + 600 - m, 41, m);
            assertTrue("after the reroute, " + m + " m to the new turn: not latched", !TurnFormat.adasLatchedForTest());
            assertTrue("after the reroute, " + m + " m: never the old junction's exit", type != 17);
        }

        // The car's horizon now has the new route's junction: the match starts again
        long t2 = t + 20000L;
        TurnFormat.onAdasPacket(adasPacket(1320, 42,
                stub(1600, 280, 8, 21, 0, 1, 1, 4),
                stub(1600, 280, 9, 9, 8, 1, 5, 1)), t2);
        slightRightAt(t2, 1320, 42, 280);
        slightRightAt(t2 + 1000L, 1340, 42, 260);
        assertTrue("the new route's junction: latched", TurnFormat.adasLatchedForTest());
        assertEquals("the new route's junction: the slight right it started with stays", 13, slightRightAt(t2 + 2000L, 1360, 42, 240));

        // The phone reroutes onto the same kind of maneuver 50 m past the old junction: within the
        // latch's 80 m, not the match's 40 m, and its distance not jumping up by more than 40 m. The
        // old junction doesn't carry over, before it, as the car passes it, or after
        long t3 = adasStart(t2 + 30000L);
        TurnFormat.onAdasPacket(adasPacket(1000, 44,
                stub(1300, 300, 8, 21, 0, 1, 1, 4),
                stub(1300, 300, 9, 9, 8, 1, 5, 1)), t3);
        TurnFormat.onNextTurn(3, 2, -1);
        assertEquals("the old route: the car's exit", 17, slightRightAt(t3, 1000, 44, 300));
        assertTrue("the old route: latched", TurnFormat.adasLatchedForTest());
        TurnFormat.onStatus(3);
        TurnFormat.onStatus(1);
        TurnFormat.onNextTurn(3, 2, -1);
        for (int odo = 1020; odo <= 1320; odo += 10) {
            int m = 1350 - odo;
            int type = slightRightAt(t3 + 1000L + (odo - 1020) * 50L, odo, 44, m);
            assertTrue("rerouted 50 m past the old junction, " + m + " m: not latched", !TurnFormat.adasLatchedForTest());
            assertTrue("rerouted 50 m past the old junction, " + m + " m: never its exit", type != 17);
        }

        // A turn where the car's map has nothing near (junctions 300 m before and 400 m after it):
        // the same pictures, metre by metre, as with the feed off
        int[] off = unmappedTurn(t2 + 60000L, false);
        int[] on = unmappedTurn(t2 + 120000L, true);
        for (int k = 0; k < on.length; k++) {
            assertEquals("no junction of the car's map at the turn, " + (500 - k * 20) + " m: as without the feed", off[k], on[k]);
        }
        assertEquals("no junction of the car's map at the turn, near: the phone's own slight right", 13, on[on.length - 1]);
        System.out.println("PASS: junction match after a reroute and on a road the car's map lacks");
    }

    private static int[] unmappedTurn(long t, boolean feed) {
        adasStart(t);
        TurnFormat.setAdasEnabledForTest(feed);
        TurnFormat.onAdasPacket(adasPacket(5000, 43,
                stub(5200, 200, 8, 21, 0, 1, 1, 4),
                stub(5200, 200, 9, 9, 8, 1, 5, 1),
                stub(5900, 900, 8, 21, 0, 1, 1, 4),
                stub(5900, 900, 9, 9, 8, 1, 5, 1)), t);
        TurnFormat.onNextTurn(3, 2, -1);
        int[] types = new int[25];
        for (int k = 0; k < types.length; k++) {
            int m = 500 - k * 20;
            types[k] = slightRightAt(t + k * 1000L, 5000 + 500 - m, 43, m);
            assertTrue("no junction at the turn, " + m + " m: not latched", !TurnFormat.adasLatchedForTest());
        }
        TurnFormat.setAdasEnabledForTest(true);
        return types;
    }

    private static void testAdasLatchAndCoarseDistance() throws Exception {
        System.out.println("Testing the junction latch's tolerance and coarse phone distances...");
        // The car's exit 45 m before the phone's point: fits at 900 m (tolerance 45), and stays
        long t = adasStart(3000000L);
        TurnFormat.onAdasPacket(adasPacket(1000, 31,
                stub(1855, 855, 8, 21, 0, 1, 1, 4),
                stub(1855, 855, 9, 9, 8, 1, 5, 1)), t);
        TurnFormat.onNextTurn(3, 2, -1);
        slightRightAt(t, 1000, 31, 900);
        assertTrue("45 m off at 900 m: latched", TurnFormat.adasLatchedForTest());
        for (int m = 880; m >= 20; m -= 20) {
            t += 1000L;
            int type = slightRightAt(t, 1900 - m, 31, m);
            assertTrue("45 m off: still latched at " + m, TurnFormat.adasLatchedForTest());
            if (m <= 400) assertEquals("45 m off: the exit's picture at " + m, 17, type);
        }
        // The phone's distance runs away from the junction: more than 80 m off lets it go
        t = adasStart(t + 20000L);
        TurnFormat.onAdasPacket(adasPacket(1000, 32,
                stub(1300, 300, 8, 21, 0, 1, 1, 4),
                stub(1300, 300, 9, 9, 8, 1, 5, 1)), t);
        TurnFormat.onNextTurn(3, 2, -1);
        assertEquals("fits at 300 m: the exit", 17, slightRightAt(t, 1000, 32, 300));
        assertEquals("80 m off: still the exit", 17, slightRightAt(t + 1000L, 1100, 32, 280));
        assertEquals("81 m off: let go, the picture it started with stays", 17, slightRightAt(t + 2000L, 1101, 32, 280));
        assertTrue("81 m off: not latched", !TurnFormat.adasLatchedForTest());

        // A phone distance in 161 m steps: it stands at 1609 while the car covers 70 m
        t = adasStart(t + 20000L);
        TurnFormat.onAdasPacket(adasPacket(2000, 33,
                stub(3600, 1600, 8, 21, 0, 1, 1, 4),
                stub(3600, 1600, 9, 9, 8, 1, 5, 1)), t);
        TurnFormat.onNextTurn(3, 2, -1);
        slightRightAt(t, 2000, 33, 1609);
        assertTrue("first report: fits", TurnFormat.adasLatchedForTest());
        slightRightAt(t + 3000L, 2030, 33, 1609);
        assertTrue("the same distance 30 m and 3 s on: still fits", TurnFormat.adasLatchedForTest());
        slightRightAt(t + 3100L, 2030, 33, 1609);
        slightRightAt(t + 5000L, 2070, 33, 1609);
        assertTrue("the same distance 70 m and 5 s on: coarse, let go", !TurnFormat.adasLatchedForTest());
        slightRightAt(t + 8000L, 2161, 33, 1448);
        assertTrue("the next step: no junction searched for", !TurnFormat.adasLatchedForTest());
        slightRightAt(t + 9000L, 2180, 33, 1448);
        assertTrue("within a step: none", !TurnFormat.adasLatchedForTest());
        // steps that are never repeated, each 161 m and several seconds after the last
        slightRightAt(t + 20000L, 2795, 33, 805);
        slightRightAt(t + 27000L, 2956, 33, 644);
        assertTrue("a step with no repeat: none", !TurnFormat.adasLatchedForTest());
        slightRightAt(t + 34000L, 3117, 33, 483);
        assertEquals("the last coarse step, 322 m: the phone's own slight right", 13, slightRightAt(t + 41000L, 3278, 33, 322));
        // The junction fits from here on; the slight right it started with stays the picture
        assertEquals("322 m to 305 m a second later, a fine step: the slight right stays", 13, slightRightAt(t + 42000L, 3295, 33, 305));
        assertTrue("322 m to 305 m: fits", TurnFormat.adasLatchedForTest());
        assertEquals("305 m to 274 m: stays", 13, slightRightAt(t + 43000L, 3326, 33, 274));
        assertTrue("305 m to 274 m: fits", TurnFormat.adasLatchedForTest());
        // The next maneuver of this guidance starts unproven: its first report fits nothing
        TurnFormat.onAdasPacket(adasPacket(3700, 33,
                stub(4000, 300, 8, 21, 0, 1, 1, 4),
                stub(4000, 300, 9, 9, 8, 1, 5, 1)), t + 50000L);
        TurnFormat.onNextTurn(8, 2, -1);
        slightRightAt(t + 50000L, 3700, 33, 300);
        assertTrue("next maneuver, first report: none", !TurnFormat.adasLatchedForTest());
        slightRightAt(t + 51000L, 3720, 33, 280);
        assertTrue("next maneuver, a fine step: fits", TurnFormat.adasLatchedForTest());
        // A large drop is not a fine step, though it came soon after the report before it
        TurnFormat.onAdasPacket(adasPacket(4100, 33,
                stub(4270, 170, 8, 21, 0, 1, 1, 4),
                stub(4270, 170, 9, 9, 8, 1, 5, 1)), t + 60000L);
        TurnFormat.onNextTurn(3, 2, -1);
        slightRightAt(t + 60000L, 4100, 33, 300);
        slightRightAt(t + 61000L, 4120, 33, 150);
        assertTrue("a 150 m drop: not a fine step, none fitted", !TurnFormat.adasLatchedForTest());
        slightRightAt(t + 62000L, 4130, 33, 140);
        assertTrue("then 10 m: fine, fits", TurnFormat.adasLatchedForTest());
        // A new guidance starts clean
        t = adasStart(t + 80000L);
        TurnFormat.onAdasPacket(adasPacket(5000, 34,
                stub(5300, 300, 8, 21, 0, 1, 1, 4),
                stub(5300, 300, 9, 9, 8, 1, 5, 1)), t);
        TurnFormat.onNextTurn(3, 2, -1);
        assertEquals("new guidance, first report: the exit", 17, slightRightAt(t, 5000, 34, 300));
        // Two seconds between reports at speed (70 m) is not coarse
        slightRightAt(t + 2000L, 5070, 34, 230);
        assertEquals("70 m in 2 s: still the exit", 17, slightRightAt(t + 4000L, 5140, 34, 160));
        // A late report (100 m and 4 s on) doesn't let go of a junction fitted in fine steps
        assertEquals("a late report: still the exit", 17, slightRightAt(t + 8000L, 5240, 34, 60));
        assertTrue("a late report: still latched", TurnFormat.adasLatchedForTest());
        // A stopped car's unchanged distance is not coarse
        for (int k = 9; k <= 19; k++) slightRightAt(t + 1000L * k, 5240, 34, 60);
        assertTrue("stopped: still latched", TurnFormat.adasLatchedForTest());
        // Reports 80 m and 4 s apart, none repeated: coarse too
        t = adasStart(t + 100000L);
        TurnFormat.onAdasPacket(adasPacket(9000, 36,
                stub(9400, 400, 8, 21, 0, 1, 1, 4),
                stub(9400, 400, 9, 9, 8, 1, 5, 1)), t);
        TurnFormat.onNextTurn(3, 2, -1);
        slightRightAt(t, 9000, 36, 400);
        assertTrue("first report: fits", TurnFormat.adasLatchedForTest());
        slightRightAt(t + 4000L, 9080, 36, 320);
        assertTrue("80 m and 4 s on with nothing between: coarse, let go", !TurnFormat.adasLatchedForTest());
        slightRightAt(t + 8000L, 9160, 36, 240);
        assertTrue("and again: none", !TurnFormat.adasLatchedForTest());
        // The feed starting during a guidance, with the car parked and its odometer wherever it is:
        // that is no distance covered
        t = adasStart(t + 200000L);
        TurnFormat.onVehicleSpeed(0, true);
        TurnFormat.onNextTurn(3, 2, -1);
        TurnFormat.onNextTurnDistance(300, 300, 5);
        TurnFormat.setMockNowForTest(t + 3000L);
        TurnFormat.onNextTurnDistance(300, 300, 5);
        TurnFormat.onAdasPacket(adasPacket(53000, 35,
                stub(53300, 300, 8, 21, 0, 1, 1, 4),
                stub(53300, 300, 9, 9, 8, 1, 5, 1)), t + 3000L);
        slightRightAt(t + 6000L, 53000, 35, 300);
        assertTrue("the feed's first odometer: fits, not a coarse distance", TurnFormat.adasLatchedForTest());
        slightRightAt(t + 7000L, 53010, 35, 290);
        assertTrue("and a fine step on: still fits", TurnFormat.adasLatchedForTest());
        TurnFormat.setAdasEnabledForTest(false);
        TurnFormat.setMockNowForTest(null);
        System.out.println("PASS: the junction latch's tolerance and coarse phone distances.");
    }

    /**
     * The phone's keep left or right is the split with its side lit from the window's start to the
     * junction, also when the car's map makes the junction an exit mid-countdown. Going straight
     * stays the straight arrow.
     */
    private static void testKeepIsTheSplit() throws Exception {
        System.out.println("Testing the picture of a keep...");
        long t = adasStart(4100000L);
        for (int side = 1; side <= 2; side++) {
            TurnFormat.onStatus(0);
            TurnFormat.onStatus(1);
            t += 100000L;
            TurnFormat.setMockNowForTest(t);
            TurnFormat.onVehicleSpeed(65, true);
            TurnFormat.onRawManeuver(side == 2 ? 4 : 3, -1, -1);
            TurnFormat.onNextTurn(3, side, -1);
            int icon = side == 2 ? 66 : 71;
            for (int m = 300; m >= 12; m -= 18) {
                t += 1000L;
                if (side == 2 && m == 156) {
                    TurnFormat.setMockNowForTest(t);
                    TurnFormat.onAdasPacket(adasPacket(2000 - m, 37,
                            stub(2000, m, 8, 21, 0, 1, 1, 4),
                            stub(2000, m, 9, 9, 8, 1, 5, 1)), t);
                }
                TurnFormat.onVehicleSpeed(65, true);
                TurnFormat.setMockNowForTest(t);
                if (side == 2) slightRightAt(t, 2000 - m, 37, m);
                else {
                    TurnFormat.onNextTurnDistance(m, m, 0);
                    TurnFormat.formatTBT(icon, 65535, 315.0f, m, 0, 32);
                }
                assertEquals("keep, side " + side + " at " + m + ": the split", 25, TurnFormat.getTbtDisplayType());
                assertEquals("keep, side " + side + " at " + m + ": its side", side == 2 ? 90.0f : 270.0f, TurnFormat.getTbtDirection());
                if (side == 2 && m <= 156) assertTrue("the map's exit is matched at " + m, TurnFormat.adasLatchedForTest());
            }
        }
        TurnFormat.onStatus(0);
        TurnFormat.onStatus(1);
        t += 100000L;
        TurnFormat.setMockNowForTest(t);
        TurnFormat.onRawManeuver(36, -1, -1);
        TurnFormat.onNextTurn(14, 3, -1);
        TurnFormat.onNextTurnDistance(300, 300, 0);
        TurnFormat.formatTBT(65, 65535, 0.0f, 300.0f, 0, 32);
        assertEquals("the phone's straight: 13", 13, TurnFormat.getTbtDisplayType());
        assertEquals("the phone's straight: straight on", 0.0f, TurnFormat.getTbtDirection());
        TurnFormat.setAdasEnabledForTest(false);
        TurnFormat.setMockNowForTest(null);
        System.out.println("PASS: a keep is the split with its side lit, all the way.");
    }

    /**
     * A slight turn the car's map calls an exit, matched as its display starts or halfway: one
     * picture from start to junction (what it was at the start), and a bar with the stop-line
     * offset throughout, so a report's frame and the ticks after it agree and it only empties.
     */
    private static void testOnePicturePerTurn() throws Exception {
        System.out.println("Testing one picture per turn, and its bar, when the car's map makes a slight turn an exit...");
        long t = adasStart(3900000L);
        TurnFormat.setArSmoothFlagForTest(true);
        TurnFormat.setSmoothHandlerForTest(new QueueHandler(), new FakeCluster());
        int[] mapAt = {156, 300};
        for (int c = 0; c < mapAt.length; c++) {
            TurnFormat.onStatus(2);
            TurnFormat.onStatus(1);
            t += 100000L;
            TurnFormat.setMockNowForTest(t);
            TurnFormat.onCarTrap(carTrap());
            TurnFormat.onVehicleSpeed(65, true);
            TurnFormat.onNextTurn(3, 2, -1);
            int last = 101;
            int matched = 0;
            for (int m = 300; m >= 48; m -= 18) {
                String at = "the map at " + mapAt[c] + ", " + m + ": ";
                t += 1000L;
                if (m == mapAt[c]) {
                    TurnFormat.setMockNowForTest(t);
                    TurnFormat.onAdasPacket(adasPacket(2000 - m, 37 + c,
                            stub(2000, m, 8, 21, 0, 1, 1, 4),
                            stub(2000, m, 9, 9, 8, 1, 5, 1)), t);
                }
                TurnFormat.onVehicleSpeed(65, true);
                assertEquals(at + "the picture it started with", c == 0 ? 13 : 17, slightRightAt(t, 2000 - m, 37 + c, m));
                if (TurnFormat.adasLatchedForTest()) matched++;
                int bar = TurnFormat.getTrapBarForTest();
                assertTrue(at + "a report's bar only empties (" + last + " -> " + bar + ")", bar <= last);
                last = bar;
                for (int k = 1; k <= 3; k++) {
                    TurnFormat.setMockNowForTest(t + 250L * k);
                    TurnFormat.handleSmoothTick();
                    bar = TurnFormat.getTrapBarForTest();
                    assertTrue(at + "a tick's bar only empties (" + last + " -> " + bar + ")", bar <= last);
                    assertTrue(at + "a tick empties it by the metres driven (" + last + " -> " + bar + ")", last - bar <= 4);
                    last = bar;
                }
            }
            assertTrue("the map at " + mapAt[c] + ": the exit was matched", matched >= 5);
        }
        // Two slight rights in a row with nothing between them but the distance: the first an
        // exit by the map, the second, where the map has no junction, not
        TurnFormat.onStatus(2);
        TurnFormat.onStatus(1);
        t += 100000L;
        TurnFormat.setMockNowForTest(t);
        TurnFormat.onVehicleSpeed(65, true);
        TurnFormat.onAdasPacket(adasPacket(1000, 40,
                stub(1100, 100, 8, 21, 0, 1, 1, 4),
                stub(1100, 100, 9, 9, 8, 1, 5, 1)), t);
        TurnFormat.onNextTurn(3, 2, -1);
        for (int m = 100; m >= 20; m -= 20) {
            assertEquals("the first slight right, " + m + ": the map's exit", 17, slightRightAt(t + (100 - m) * 50L, 1100 - m, 40, m));
        }
        for (int m = 300; m >= 240; m -= 20) {
            TurnFormat.onNextTurn(3, 2, -1);
            int type = slightRightAt(t + 5000L + (300 - m) * 50L, 1400 - m, 40, m);
            // (the distance that jumped up waits for the next call: the first is still the flat card)
            if (m < 300) assertEquals("the next slight right, " + m + ": its own picture", 13, type);
            else assertTrue("the next slight right, 300: not the last one's exit", type != 17);
        }
        // A fork with no side (the phone's 3, or 0), the map adding it halfway: the side is taken,
        // once; the map losing the junction, or calling it the other side, doesn't change it
        int[] sideless = {3, 0};
        for (int c = 0; c < sideless.length; c++) {
            String at = "a fork with side " + sideless[c] + ": ";
            int gen = 41 + 2 * c;
            TurnFormat.onStatus(2);
            TurnFormat.onStatus(1);
            t += 100000L;
            TurnFormat.setMockNowForTest(t);
            TurnFormat.onVehicleSpeed(65, true);
            TurnFormat.onNextTurn(9, sideless[c], -1);
            assertEquals(at + "25", 25, slightRightAt(t, 1700, gen, 300));
            assertEquals(at + "no side yet", 0.0f, TurnFormat.getTbtDirection());
            t += 1000L;
            TurnFormat.setMockNowForTest(t);
            TurnFormat.onAdasPacket(adasPacket(1718, gen,
                    stub(2000, 282, 8, 21, 0, 1, 1, 4),
                    stub(2000, 282, 9, 9, 8, 1, 3, 2)), t);
            assertEquals(at + "the map's side, 25", 25, slightRightAt(t, 1718, gen, 282));
            assertEquals(at + "the map's side: right", 90.0f, TurnFormat.getTbtDirection());
            // the feed pauses for 6 s: no junction
            t += 6000L;
            TurnFormat.setMockNowForTest(t);
            TurnFormat.onNextTurnDistance(182, 182, 5);
            TurnFormat.formatTBT(66, 0, 0.0f, 182.0f, 3, 0);
            assertEquals(at + "the junction lost, 25", 25, TurnFormat.getTbtDisplayType());
            assertEquals(at + "the junction lost: still right", 90.0f, TurnFormat.getTbtDirection());
            // it comes back with the split's other road on the left
            t += 1000L;
            TurnFormat.setMockNowForTest(t);
            TurnFormat.onAdasPacket(adasPacket(1836, gen + 1,
                    stub(2000, 164, 8, 21, 0, 1, 1, 4),
                    stub(2000, 164, 9, 9, 247, 1, 3, 2)), t);
            slightRightAt(t, 1836, gen + 1, 164);
            t += 500L;
            slightRightAt(t, 1846, gen + 1, 154);
            assertTrue(at + "the junction is matched again", TurnFormat.adasLatchedForTest());
            assertEquals(at + "the other side: still right", 90.0f, TurnFormat.getTbtDirection());
        }
        TurnFormat.resetTrapForTest();
        TurnFormat.setAdasEnabledForTest(false);
        TurnFormat.setMockNowForTest(null);
        System.out.println("PASS: one picture per turn, its bar only emptying.");
    }

    /**
     * An exit latched 45 m beyond the phone's point, driven up to at 25 m/s until the phone says
     * 300 m (345 m ahead by the odometer, then 1600): the time of that last odometer advance.
     */
    private static long gapApproach(long t, int gen, boolean speedTrusted) {
        t = adasStart(t);
        if (speedTrusted) {
            TurnFormat.onNextTurn(4, 1, 270);
            t = feedReports(t, 3000, 25.0f, 90, TurnFormat.CAR_SPEED_VALIDATE_WINDOW + 1);
        }
        TurnFormat.setMockNowForTest(t);
        TurnFormat.onVehicleSpeed(90, true);
        TurnFormat.onAdasPacket(adasPacket(1000, gen,
                stub(1945, 945, 8, 21, 0, 1, 1, 4),
                stub(1945, 945, 9, 9, 8, 1, 5, 1)), t);
        TurnFormat.onNextTurn(3, 2, -1);
        slightRightAt(t, 1000, gen, 900);
        for (int m = 875; m >= 300; m -= 25) {
            t += 1000L;
            slightRightAt(t, 1900 - m, gen, m);
        }
        assertEquals("the approach: latched 345 m ahead", 345, TurnFormat.adasLatchedAheadForTest());
        return t;
    }

    private static void adasResetAt(long t, int odo, int gen) {
        TurnFormat.setMockNowForTest(t);
        TurnFormat.onAdasPacket(adasPacket(odo, gen), t);
    }

    /**
     * A horizon reset leaves the odometer standing for a second or two and its first position
     * counts nothing: the junction kept across it is carried along at the car's speed meanwhile,
     * so it stays where it is; only then, only with a speed, for a bounded time from the last
     * packet before the reset, and without moving the new horizon's junctions.
     */
    private static void testAdasResetGap() throws Exception {
        System.out.println("Testing the odometer's gap at a horizon reset...");
        // 1.5 s at 25 m/s: 38 m the odometer never counts
        long t = gapApproach(4000000L, 41, true);
        adasResetAt(t + 500L, 1600, 42);
        assertEquals("1.5 s of silence: still the exit", 17, slightRightAt(t + 1500L, 1600, 42, 262));
        assertEquals("1.5 s at 25 m/s: 38 m nearer", 307, TurnFormat.adasLatchedAheadForTest());
        assertEquals("the odometer advances again: still the exit", 17, slightRightAt(t + 2000L, 1612, 42, 250));
        assertEquals("its own 12 m are not counted twice", 295, TurnFormat.adasLatchedAheadForTest());
        assertEquals("and on", 17, slightRightAt(t + 2500L, 1625, 42, 237));
        assertEquals("from there the odometer alone", 282, TurnFormat.adasLatchedAheadForTest());

        // Standing still adds nothing
        t = gapApproach(t + 100000L, 43, true);
        TurnFormat.onVehicleSpeed(0, true);
        adasResetAt(t + 500L, 1600, 44);
        slightRightAt(t + 1500L, 1600, 44, 300);
        assertEquals("stopped through the reset: where it was", 345, TurnFormat.adasLatchedAheadForTest());
        slightRightAt(t + 5000L, 1600, 44, 300);
        assertEquals("and stays", 345, TurnFormat.adasLatchedAheadForTest());

        // A speed that isn't trusted adds nothing
        t = gapApproach(t + 100000L, 45, false);
        adasResetAt(t + 500L, 1600, 46);
        slightRightAt(t + 1500L, 1600, 46, 270);
        assertEquals("no trusted speed: where it was", 345, TurnFormat.adasLatchedAheadForTest());

        // No reset: the odometer's word stands, however long it was silent
        t = gapApproach(t + 100000L, 47, true);
        slightRightAt(t + 1500L, 1600, 47, 270);
        assertEquals("no reset: where it was", 345, TurnFormat.adasLatchedAheadForTest());

        // The silence is bridged for 3 s at most
        t = gapApproach(t + 100000L, 48, true);
        adasResetAt(t + 500L, 1600, 49);
        slightRightAt(t + 2500L, 1600, 49, 240);
        assertEquals("2.5 s: 63 m", 282, TurnFormat.adasLatchedAheadForTest());
        slightRightAt(t + 4000L, 1600, 49, 200);
        assertEquals("4 s: the 75 m of 3 s", 270, TurnFormat.adasLatchedAheadForTest());

        // A position with its own metres straight after the reset: nothing was lost, nothing added
        t = gapApproach(t + 100000L, 50, true);
        adasResetAt(t + 250L, 1600, 51);
        slightRightAt(t + 500L, 1613, 51, 287);
        assertEquals("13 m counted in 0.5 s: only those", 332, TurnFormat.adasLatchedAheadForTest());

        // The reset's packet brings the last position's metres itself: the gap starts there
        t = gapApproach(t + 100000L, 57, true);
        adasResetAt(t + 500L, 1612, 58);
        slightRightAt(t + 1500L, 1612, 58, 262);
        assertEquals("1 s since the reset's own advance: 25 m nearer", 308, TurnFormat.adasLatchedAheadForTest());
        slightRightAt(t + 2000L, 1625, 58, 250);
        assertEquals("the odometer advances again: 50 m in the 2 s", 295, TurnFormat.adasLatchedAheadForTest());

        // Stopped for a while before the reset, then pulling away: only the time since the last
        // packet before the reset counts, not the time stood
        t = gapApproach(t + 100000L, 59, true);
        TurnFormat.onVehicleSpeed(0, true);
        for (int k = 1; k <= 10; k++) slightRightAt(t + 1000L * k, 1600, 59, 300);
        adasResetAt(t + 10500L, 1600, 60);
        TurnFormat.setMockNowForTest(t + 10600L);
        TurnFormat.onVehicleSpeed(18, true);
        slightRightAt(t + 11500L, 1600, 60, 296);
        assertEquals("5 m/s, 1.5 s after the last packet before the reset: 8 m", 337, TurnFormat.adasLatchedAheadForTest());

        // A second reset before the odometer advances: one gap, from before the first
        t = gapApproach(t + 100000L, 52, true);
        adasResetAt(t + 500L, 1600, 53);
        slightRightAt(t + 900L, 1600, 53, 277);
        assertEquals("0.9 s after the last packet: 23 m nearer", 322, TurnFormat.adasLatchedAheadForTest());
        adasResetAt(t + 1000L, 1600, 54);
        assertEquals("two resets in 1.5 s: still the exit", 17, slightRightAt(t + 1500L, 1600, 54, 262));
        assertEquals("two resets in 1.5 s: 38 m nearer", 307, TurnFormat.adasLatchedAheadForTest());
        slightRightAt(t + 4000L, 1600, 54, 200);
        assertEquals("and the 3 s are counted once, from before the first", 270, TurnFormat.adasLatchedAheadForTest());

        // The new horizon's own junction comes with a fresh offset: it takes over where it is
        // and is not moved
        t = gapApproach(t + 100000L, 55, true);
        adasResetAt(t + 500L, 1600, 56);
        TurnFormat.setMockNowForTest(t + 1500L);
        TurnFormat.onAdasPacket(adasPacket(1600, 56,
                stub(1897, 297, 8, 21, 0, 1, 1, 4),
                stub(1897, 297, 9, 9, 8, 1, 5, 1)), t + 1500L);
        assertEquals("the new horizon's exit, 10 m short of the kept one", 17, slightRightAt(t + 1500L, 1600, 56, 262));
        assertEquals("the new one, as the feed places it", 297, TurnFormat.adasLatchedAheadForTest());
        slightRightAt(t + 3000L, 1600, 56, 225);
        assertEquals("the odometer still silent: the new one unmoved", 297, TurnFormat.adasLatchedAheadForTest());
        slightRightAt(t + 3500L, 1612, 56, 212);
        assertEquals("the odometer advances: the new one unmoved", 285, TurnFormat.adasLatchedAheadForTest());
        TurnFormat.setAdasEnabledForTest(false);
        TurnFormat.setMockNowForTest(null);
        System.out.println("PASS: the odometer's gap at a horizon reset.");
    }

    private static void testAdasFeedReplay() throws Exception {
        long t = 900000L;
        TurnFormat.setMockNowForTest(t);
        TurnFormat.resetTrapForTest();
        TurnFormat.setArHudFlagForTest(true);
        TurnFormat.setAdasEnabledForTest(true);
        TurnFormat.onStatus(1);

        // 1. Grid snapping & SIDE bits
        assertEquals("6 deg branch snaps to 22 deg grid", 22, TurnFormat.snapGrid225(6, true));
        assertEquals("11 deg branch snaps to 22 deg grid", 22, TurnFormat.snapGrid225(11, true));
        assertEquals("340 deg branch snaps to 338 deg grid", 338, TurnFormat.snapGrid225(340, true));
        assertEquals("86 deg snaps to 90 deg grid", 90, TurnFormat.snapGrid225(86, true));
        assertEquals("270 deg bit", 0x0800, TurnFormat.sideBitForGridAngle(270));
        assertEquals("90 deg bit", 0x0010, TurnFormat.sideBitForGridAngle(90));
        assertEquals("0 deg bit", 0x0001, TurnFormat.sideBitForGridAngle(0));
        assertEquals("338 deg bit", 0x4000, TurnFormat.sideBitForGridAngle(338));

        // 2. Left exit (340 deg = byte 242, fow=5, 1 lane off 2) at 1987 m ahead
        TurnFormat.onAdasPacket(adasPacket(1000, 1,
                stub(2987, 1987, 8, 21, 0, 1, 5, 2),
                stub(2987, 1987, 9, 9, 242, 1, 5, 1)), t);
        // Phone's SLIGHT_TURN L -> promoted to EXIT_LEFT (18) inside freeway window; card 165 outside Option A (once inside slight-turn window? No: before 483 m street window it does NOT promote!)
        TurnFormat.onNextTurn(8, 1, -1); // OFF_RAMP L
        TurnFormat.onNextTurnDistance(1987, 12, 2);
        TurnFormat.formatTBT(82, 0, 0.0f, 1.2f, 2, 0);
        assertEquals("left exit outside window card 165", 165, TurnFormat.getTbtDisplayType());
        TurnFormat.onAdasPacket(adasPacket(1500, 1), t + 500L);
        TurnFormat.onNextTurnDistance(1487, 9, 2);
        TurnFormat.formatTBT(82, 0, 0.0f, 0.9f, 2, 0);
        assertEquals("left exit Option A inside window -> 18", 18, TurnFormat.getTbtDisplayType());
        assertEquals("left exit Option A dir -> 270", 270.0f, TurnFormat.getTbtDirection());

        // 3. Freeway fork (fow=3, 2 lanes + 2 lanes, 356 deg + 6 deg) at 260 m
        t += 2000L;
        TurnFormat.setMockNowForTest(t);
        TurnFormat.onAdasPacket(adasPacket(3210, 2,
                stub(3470, 260, 8, 21, 253, 1, 3, 2),
                stub(3456, 246, 9, 9, 4, 1, 3, 2)), t);
        TurnFormat.onNextTurn(14, 3, -1);
        TurnFormat.onNextTurnDistance(260, 200, 5);
        TurnFormat.formatTBT(65, 0, 0.0f, 200.0f, 3, 0);
        assertEquals("STRAIGHT at fork -> 13 @ 0", 13, TurnFormat.getTbtDisplayType());
        assertEquals("STRAIGHT at fork -> dir 0", 0.0f, TurnFormat.getTbtDirection());
        assertEquals("STRAIGHT at fork -> SIDE 0x0003", 0x0003, TurnFormat.getTbtSideStreet());
        // Taking slight right at fork within its window promotes to Fork (25 @ 90 in Option A)
        TurnFormat.onNextTurn(3, 2, -1);
        TurnFormat.onNextTurnDistance(260, 200, 5);
        TurnFormat.formatTBT(66, 0, 0.0f, 200.0f, 3, 0);
        assertEquals("fork inside Option A -> 25", 25, TurnFormat.getTbtDisplayType());
        assertEquals("fork inside Option A dir -> 90", 90.0f, TurnFormat.getTbtDirection());
        // FORK R at distant 1900 m renders card 144 before window
        TurnFormat.onAdasPacket(adasPacket(1556, 3,
                stub(3470, 1914, 8, 21, 253, 1, 3, 2),
                stub(3456, 1900, 9, 9, 4, 1, 3, 2)), t + 100L);
        TurnFormat.onNextTurn(9, 2, -1);
        TurnFormat.onNextTurnDistance(1900, 12, 2);
        TurnFormat.formatTBT(78, 0, 0.0f, 1.2f, 2, 0);
        assertEquals("fork outside window -> card 144", 144, TurnFormat.getTbtDisplayType());

        // 4. Freeway OFF_RAMP R (11 deg = byte 8, fow=5, 1 lane off 5) -> card 164 / Option A 17
        t += 2000L;
        TurnFormat.setMockNowForTest(t);
        TurnFormat.onAdasPacket(adasPacket(7195, 4,
                stub(9163, 1968, 8, 21, 252, 1, 1, 5),
                stub(9163, 1968, 9, 9, 8, 1, 5, 1)), t);
        TurnFormat.onNextTurn(8, 2, -1);
        TurnFormat.onNextTurnDistance(2005, 12, 2);
        TurnFormat.formatTBT(81, 0, 0.0f, 1.2f, 2, 0);
        assertEquals("off-ramp R outside window -> card 164", 164, TurnFormat.getTbtDisplayType());
        TurnFormat.onAdasPacket(adasPacket(8000, 4), t + 500L);
        TurnFormat.onNextTurnDistance(1163, 7, 2);
        TurnFormat.formatTBT(81, 0, 0.0f, 0.7f, 2, 0);
        assertEquals("off-ramp R inside Option A -> 17", 17, TurnFormat.getTbtDisplayType());

        // 5. Blocker: phone side must match branch side (no opposite-side promotion/demotion)
        t += 2000L;
        TurnFormat.setMockNowForTest(t);
        TurnFormat.onAdasPacket(adasPacket(1000, 5,
                stub(1200, 200, 8, 21, 0, 1, 1, 4),
                stub(1200, 200, 9, 9, 8, 1, 5, 1)), t); // right-only fow=5 exit
        TurnFormat.onNextTurn(9, 1, -1); // phone says FORK L
        TurnFormat.onNextTurnDistance(200, 200, 5);
        TurnFormat.formatTBT(77, 0, 0.0f, 200.0f, 3, 0);
        assertEquals("FORK L past right-only fow=5 stays FORK 25", 25, TurnFormat.getTbtDisplayType());
        assertEquals("FORK L past right-only fow=5 keeps left 270", 270.0f, TurnFormat.getTbtDirection());
        TurnFormat.onAdasPacket(adasPacket(1000, 6,
                stub(1200, 200, 8, 21, 0, 1, 1, 4),
                stub(1200, 200, 9, 9, 242, 1, 3, 2)), t + 100L); // left-only fow=3 branch
        TurnFormat.onNextTurn(8, 2, -1); // phone says OFF_RAMP R
        TurnFormat.onNextTurnDistance(200, 200, 5);
        TurnFormat.formatTBT(81, 0, 0.0f, 200.0f, 3, 0);
        assertEquals("OFF_RAMP R past left-only fow=3 stays EXIT 17", 17, TurnFormat.getTbtDisplayType());
        assertEquals("OFF_RAMP R past left-only fow=3 keeps right 90", 90.0f, TurnFormat.getTbtDirection());

        // 6. Mutant-killer checks:
        // M1 (freshness) + packet-gap pool clear + onStatus(2) route end
        t += 2000L;
        TurnFormat.setMockNowForTest(t);
        TurnFormat.onAdasPacket(adasPacket(5000, 7,
                stub(5140, 140, 8, 21, 1, 4, 1, 2),
                stub(5134, 134, 9, 4, 61, 4, 1, 2),
                stub(5128, 128, 9, 4, 192, 4, 1, 2)), t);
        TurnFormat.onNextTurn(4, 2, -1);
        TurnFormat.onNextTurnDistance(134, 450, 3);
        TurnFormat.formatTBT(67, 0, 0.0f, 450.0f, 3, 0);
        assertEquals("fresh 4-way crossing sets SIDE 0x0811", 0x0811, TurnFormat.getTbtSideStreet());
        TurnFormat.setMockNowForTest(t + 6000L);
        TurnFormat.formatTBT(67, 0, 0.0f, 450.0f, 3, 0);
        assertEquals("stale >5s ADAS clears SIDE=0 (kills no-freshness)", 0, TurnFormat.getTbtSideStreet());
        // Packet after 10 min gap with same horizon gen does not revive old node
        t += 600000L;
        TurnFormat.setMockNowForTest(t);
        TurnFormat.onAdasPacket(adasPacket(5000, 7), t);
        TurnFormat.formatTBT(67, 0, 0.0f, 450.0f, 3, 0);
        assertEquals("10-min gap packet clears old horizon pool", 0, TurnFormat.getTbtSideStreet());
        // onStatus(2) clears horizon
        t += 1000L;
        TurnFormat.setMockNowForTest(t);
        TurnFormat.onAdasPacket(adasPacket(5000, 8,
                stub(5134, 134, 8, 21, 0, 4, 1, 2),
                stub(5134, 134, 9, 4, 61, 4, 1, 2)), t);
        TurnFormat.onStatus(2);
        TurnFormat.onStatus(1);
        TurnFormat.onNextTurn(4, 2, -1);
        TurnFormat.onNextTurnDistance(134, 450, 3);
        TurnFormat.formatTBT(67, 0, 0.0f, 450.0f, 3, 0);
        assertEquals("route end status=2 clears ADAS horizon", 0, TurnFormat.getTbtSideStreet());

        // M2 (tol-400) & uniqueness: 200 m offset doesn't match at 150 m; two nodes 50 m apart don't match
        t += 2000L;
        TurnFormat.setMockNowForTest(t);
        TurnFormat.onAdasPacket(adasPacket(1000, 9,
                stub(1350, 350, 8, 21, 0, 4, 1, 2),
                stub(1350, 350, 9, 4, 61, 4, 1, 2)), t);
        TurnFormat.onNextTurn(4, 2, -1);
        TurnFormat.onNextTurnDistance(150, 500, 3);
        TurnFormat.formatTBT(67, 0, 0.0f, 500.0f, 3, 0);
        assertEquals("200m offset does not match at 150m (kills tol-400)", 0, TurnFormat.getTbtSideStreet());
        TurnFormat.onVehicleSpeed(100, true);
        TurnFormat.onAdasPacket(adasPacket(1670, 10,
                stub(1950, 280, 8, 21, 0, 1, 1, 4),
                stub(1950, 280, 9, 9, 8, 1, 3, 2),
                stub(2000, 330, 8, 21, 0, 1, 1, 4),
                stub(2000, 330, 9, 9, 8, 1, 5, 1)), t + 100L);
        TurnFormat.onNextTurn(3, 2, -1);
        TurnFormat.onNextTurnDistance(300, 300, 5);
        TurnFormat.formatTBT(66, 0, 0.0f, 300.0f, 3, 0);
        assertEquals("ambiguous 280m vs 330m nodes at 300m keeps SLIGHT R 13 (kills M9)", 13, TurnFormat.getTbtDisplayType());
        TurnFormat.onAdasPacket(adasPacket(1705, 10), t + 200L);
        TurnFormat.onNextTurnDistance(295, 295, 5);
        TurnFormat.formatTBT(66, 0, 0.0f, 295.0f, 3, 0);
        assertTrue("disambiguated +295m exit node: matched", TurnFormat.adasLatchedForTest());
        assertEquals("disambiguated +295m exit node: the slight right it started with stays", 13, TurnFormat.getTbtDisplayType());

        // M3 (relProb==0) & ~180 deg behind stub ignored
        t += 2000L;
        TurnFormat.setMockNowForTest(t);
        TurnFormat.onAdasPacket(adasPacket(1000, 11,
                stub(1150, 150, 8, 21, 0, 4, 1, 2),
                stub(1150, 150, 9, 0, 61, 4, 5, 1),
                stub(1150, 150, 9, 8, 128, 4, 1, 1)), t);
        TurnFormat.onNextTurn(4, 2, -1);
        TurnFormat.onNextTurnDistance(150, 500, 3);
        TurnFormat.formatTBT(67, 0, 0.0f, 500.0f, 3, 0);
        assertEquals("relProb=0 & 180-deg stub ignored (SIDE=0, kills M3)", 0, TurnFormat.getTbtSideStreet());

        // M5 & M6: latch by maneuver+horizon gen, shrinking tolerance, and behind-car pruning
        t += 2000L;
        TurnFormat.setMockNowForTest(t);
        TurnFormat.onAdasPacket(adasPacket(0, 12,
                stub(1905, 1905, 8, 21, 0, 1, 1, 4),
                stub(1905, 1905, 9, 4, 61, 1, 1, 2)), t);
        TurnFormat.onNextTurn(4, 2, -1);
        TurnFormat.onNextTurnDistance(2000, 12, 2); // diff = 95 <= tol=100 -> latches
        TurnFormat.formatTBT(67, 0, 0.0f, 1.2f, 2, 0);
        // Shrink distance to 300 m (node still 95 m off at 395 m ahead; tol=40 m -> MUST unlatch)
        TurnFormat.onAdasPacket(adasPacket(1510, 12), t + 500L);
        TurnFormat.onNextTurnDistance(300, 1000, 3);
        TurnFormat.formatTBT(67, 0, 0.0f, 1000.0f, 3, 0);
        assertEquals("95m off node unlatches at 300m (tol=40) -> SIDE=0", 0, TurnFormat.getTbtSideStreet());
        // M5 kill: latch on node A at 200 m, then add ambiguous node B at 230 m and change maneuver gen -> new manGen must unlatch and see ambiguity
        t += 2000L;
        TurnFormat.setMockNowForTest(t);
        TurnFormat.onAdasPacket(adasPacket(1000, 15,
                stub(1200, 200, 8, 21, 0, 4, 1, 2),
                stub(1200, 200, 9, 4, 61, 4, 1, 2)), t);
        TurnFormat.onNextTurn(4, 2, -1);
        TurnFormat.onNextTurnDistance(200, 650, 3);
        TurnFormat.formatTBT(67, 0, 0.0f, 650.0f, 3, 0);
        assertEquals("manGen 1 latched to node A -> SIDE 0x0011", 0x0011, TurnFormat.getTbtSideStreet());
        TurnFormat.onAdasPacket(adasPacket(1000, 15,
                stub(1230, 230, 8, 21, 0, 4, 1, 2),
                stub(1230, 230, 9, 4, 192, 4, 1, 2)), t + 100L);
        TurnFormat.onNextTurn(3, 2, -1); // bumps sManeuverGen
        TurnFormat.onNextTurn(4, 2, -1);
        TurnFormat.onNextTurnDistance(200, 650, 3);
        TurnFormat.formatTBT(67, 0, 0.0f, 650.0f, 3, 0);
        assertEquals("new manGen must not reuse old latch across ambiguity (kills M5)", 0, TurnFormat.getTbtSideStreet());
        // M6 kill: old passed node must be pruned (< odo - 40) so filling 64 nodes never evicts an older upcoming node ahead
        t += 2000L;
        TurnFormat.setMockNowForTest(t);
        TurnFormat.onAdasPacket(adasPacket(0, 16,
                stub(1200, 1200, 8, 21, 0, 4, 1, 2),
                stub(1200, 1200, 9, 4, 61, 4, 1, 2)), t); // oldest node A at 1200 (lastSeen = t)
        TurnFormat.onAdasPacket(adasPacket(0, 16,
                stub(1000, 1000, 8, 21, 0, 4, 1, 2),
                stub(1000, 1000, 9, 4, 61, 4, 1, 2)), t + 100L); // newer node B at 1000 (lastSeen = t+100)
        // Drive past B (odo=1050 > 1000+40 -> B pruned), while adding 63 distant nodes so total active is 64 (would evict A without prune!)
        TurnFormat.onAdasPacket(adasPacket(1050, 16), t + 200L);
        for (int k = 0; k < 63; k++) {
            int pPlace = 2000 + k * 50;
            TurnFormat.onAdasPacket(adasPacket(1050, 16,
                    stub(pPlace, pPlace - 1050, 8, 21, 0, 4, 1, 2),
                    stub(pPlace, pPlace - 1050, 9, 4, 61, 4, 1, 2)), t + 300L + k);
        }
        TurnFormat.onNextTurn(4, 2, -1);
        TurnFormat.onNextTurnDistance(150, 500, 3);
        TurnFormat.formatTBT(67, 0, 0.0f, 500.0f, 3, 0);
        assertEquals("passed node pruned frees slot so valid node A survives (kills M6)", 0x0011, TurnFormat.getTbtSideStreet());

        // Crossing vs diverge (#4): STRAIGHT approaching 4-way crossing does NOT draw card 146 or 148
        t += 2000L;
        TurnFormat.setMockNowForTest(t);
        TurnFormat.onAdasPacket(adasPacket(1000, 13,
                stub(1600, 600, 8, 21, 0, 4, 1, 2),
                stub(1600, 600, 9, 4, 61, 4, 1, 2),
                stub(1600, 600, 9, 4, 192, 4, 1, 2)), t);
        TurnFormat.onNextTurn(14, 3, -1); // STRAIGHT outside 483m window
        TurnFormat.onNextTurnDistance(600, 4, 2);
        TurnFormat.formatTBT(65, 0, 0.0f, 0.4f, 2, 0);
        assertEquals("STRAIGHT before 4-way crossing keeps 65 (not 146/148)", 65, TurnFormat.getTbtDisplayType());

        // No promotion before base window (#5): slight R at 1000m (street speed) with fow=5 node stays 66 across 6s gap & return
        t += 20000L;
        TurnFormat.setMockNowForTest(t);
        TurnFormat.resetTrapForTest();
        TurnFormat.setArHudFlagForTest(true);
        TurnFormat.setAdasEnabledForTest(true);
        TurnFormat.onStatus(1);
        TurnFormat.onAdasPacket(adasPacket(1000, 14,
                stub(2000, 1000, 8, 21, 0, 1, 1, 4),
                stub(2000, 1000, 9, 9, 8, 1, 5, 1)), t);
        TurnFormat.onNextTurn(3, 2, -1);
        TurnFormat.onNextTurnDistance(1000, 6, 2);
        TurnFormat.formatTBT(66, 0, 0.0f, 0.6f, 2, 0);
        assertEquals("slight R at 1000m (street speed) stays card 66", 66, TurnFormat.getTbtDisplayType());
        TurnFormat.setMockNowForTest(t + 6000L);
        TurnFormat.formatTBT(66, 0, 0.0f, 0.6f, 2, 0);
        assertEquals("slight R at 1000m across 6s gap stays card 66", 66, TurnFormat.getTbtDisplayType());
        TurnFormat.onAdasPacket(adasPacket(1010, 14), t + 6000L);
        TurnFormat.formatTBT(66, 0, 0.0f, 0.6f, 2, 0);
        assertEquals("slight R at 1000m when packets return stays card 66", 66, TurnFormat.getTbtDisplayType());

        // N2a/N2b: a 6s packet pause inside the window doesn't change the picture, nor do the packets coming back
        t += 20000L;
        TurnFormat.setMockNowForTest(t);
        TurnFormat.resetTrapForTest();
        TurnFormat.setArHudFlagForTest(true);
        TurnFormat.setAdasEnabledForTest(true);
        TurnFormat.onStatus(1);
        TurnFormat.onVehicleSpeed(100, true);
        TurnFormat.onAdasPacket(adasPacket(1000, 17,
                stub(1400, 400, 8, 21, 0, 1, 1, 4),
                stub(1400, 400, 9, 9, 8, 1, 5, 1)), t);
        TurnFormat.onNextTurn(3, 2, -1);
        TurnFormat.onNextTurnDistance(400, 400, 5);
        TurnFormat.formatTBT(66, 0, 0.0f, 400.0f, 3, 0);
        assertEquals("promoted slight R at 400m -> 17", 17, TurnFormat.getTbtDisplayType());
        TurnFormat.setMockNowForTest(t + 6000L);
        TurnFormat.onNextTurnDistance(211, 211, 5);
        TurnFormat.formatTBT(66, 0, 0.0f, 211.0f, 3, 0);
        assertEquals("stale >5s pauses ADAS: the picture it started with stays", 17, TurnFormat.getTbtDisplayType());
        TurnFormat.setMockNowForTest(t + 6500L);
        TurnFormat.onAdasPacket(adasPacket(1203, 17), t + 6500L);
        TurnFormat.onNextTurnDistance(197, 197, 5);
        TurnFormat.formatTBT(66, 0, 0.0f, 197.0f, 3, 0);
        assertEquals("POS packets back after the 6s gap: still 17", 17, TurnFormat.getTbtDisplayType());

        // N2c: continuous-odo horizon reset preserves latched node while stubs rebuild
        t += 1000L;
        TurnFormat.setMockNowForTest(t);
        TurnFormat.onAdasPacket(adasPacket(1220, 18), t);
        TurnFormat.onNextTurnDistance(180, 180, 5);
        TurnFormat.formatTBT(66, 0, 0.0f, 180.0f, 3, 0);
        assertEquals("latched 17 survives continuous horizon reset", 17, TurnFormat.getTbtDisplayType());
        TurnFormat.onAdasPacket(adasPacket(1260, 18,
                stub(1400, 140, 8, 21, 0, 1, 1, 4),
                stub(1400, 140, 9, 9, 8, 1, 5, 1)), t + 500L);
        TurnFormat.onNextTurnDistance(140, 140, 5);
        TurnFormat.formatTBT(66, 0, 0.0f, 140.0f, 3, 0);
        assertEquals("re-sent stubs continue seamlessly on 17", 17, TurnFormat.getTbtDisplayType());

        // N3/N3c: latched exit node 32 m before Google maneuver stays latched down to m=0 (no pre-gore flip)
        t += 20000L;
        TurnFormat.setMockNowForTest(t);
        TurnFormat.resetTrapForTest();
        TurnFormat.setArHudFlagForTest(true);
        TurnFormat.setAdasEnabledForTest(true);
        TurnFormat.onStatus(1);
        TurnFormat.onVehicleSpeed(100, true);
        TurnFormat.onAdasPacket(adasPacket(1000, 19,
                stub(1168, 168, 8, 21, 0, 1, 1, 4),
                stub(1168, 168, 9, 9, 8, 1, 5, 1)), t);
        TurnFormat.onNextTurn(8, 2, -1);
        for (int m = 200; m >= 0; m -= 20) {
            t += 50;
            TurnFormat.setMockNowForTest(t);
            TurnFormat.onAdasPacket(adasPacket(1200 - m, 19), t);
            TurnFormat.onNextTurnDistance(m, m, 5);
            TurnFormat.formatTBT(81, 0, 0.0f, m, 3, 0);
            assertEquals("exit node -32m short stays 17 at m=" + m, 17, TurnFormat.getTbtDisplayType());
        }

        // N1 (ang=0), J, J2, and M10 (-25 unlatched exclusion)
        t += 20000L;
        TurnFormat.setMockNowForTest(t);
        TurnFormat.resetTrapForTest();
        TurnFormat.setArHudFlagForTest(true);
        TurnFormat.setAdasEnabledForTest(true);
        TurnFormat.onStatus(1);
        TurnFormat.onVehicleSpeed(40, true);
        // ang=0 collinear branch ignored -> STRAIGHT SIDE=0
        TurnFormat.onAdasPacket(adasPacket(1000, 20,
                stub(1300, 300, 8, 21, 0, 1, 1, 4),
                stub(1300, 300, 9, 9, 0, 1, 5, 1)), t);
        TurnFormat.onNextTurn(14, 3, -1);
        TurnFormat.onNextTurnDistance(300, 300, 5);
        TurnFormat.formatTBT(65, 0, 0.0f, 300.0f, 3, 0);
        assertEquals("0-deg branch stub ignored -> STRAIGHT SIDE=0", 0, TurnFormat.getTbtSideStreet());
        // J: TURN L at node with only right cross street -> SIDE=0
        TurnFormat.onAdasPacket(adasPacket(5000, 21,
                stub(5134, 134, 8, 21, 1, 4, 1, 2),
                stub(5134, 134, 9, 4, 61, 4, 1, 2)), t + 100L);
        TurnFormat.onNextTurn(4, 1, -1);
        TurnFormat.onNextTurnDistance(134, 134, 5);
        TurnFormat.formatTBT(70, 0, 0.0f, 134.0f, 3, 0);
        assertEquals("TURN L ignores right-only cross street", 0, TurnFormat.getTbtSideStreet());
        // J2: street TURN R at 11-deg freeway exit stub -> SIDE=0
        TurnFormat.onAdasPacket(adasPacket(5000, 22,
                stub(5134, 134, 8, 21, 0, 1, 1, 4),
                stub(5134, 134, 9, 9, 8, 1, 5, 1)), t + 200L);
        TurnFormat.onNextTurn(4, 2, -1);
        TurnFormat.onNextTurnDistance(134, 134, 5);
        TurnFormat.formatTBT(67, 0, 0.0f, 134.0f, 3, 0);
        assertEquals("street TURN R ignores 11-deg exit stub", 0, TurnFormat.getTbtSideStreet());
        // M10 killer: unlatched search excludes passed node at ahead=-27 (< -25), matching far node at +23
        TurnFormat.onVehicleSpeed(100, true);
        TurnFormat.onAdasPacket(adasPacket(1977, 23,
                stub(1950, -27, 8, 21, 0, 1, 1, 4),
                stub(1950, -27, 9, 9, 8, 1, 3, 2),
                stub(2000, 23, 8, 21, 0, 1, 1, 4),
                stub(2000, 23, 9, 9, 8, 1, 5, 1)), t + 300L);
        TurnFormat.onNextTurn(3, 2, -1);
        TurnFormat.onNextTurnDistance(0, 0, 5);
        TurnFormat.formatTBT(66, 0, 0.0f, 0.0f, 3, 0);
        assertEquals("unlatched -27m node excluded so +23m exit node matches (kills M10)", 17, TurnFormat.getTbtDisplayType());

        // Real recorded guided-drive ADAS replay sections
        replayRecordedAdasSections();

        TurnFormat.resetTrapForTest();
        TurnFormat.setMockNowForTest(null);
        TurnFormat.setArHudFlagForTest(false);
        System.out.println("PASS: ADAS recorded replay and all mutant-killer edge checks verified.");
    }

    // --- persist.eg.side_roads: the 3D turn's other roads from the car's map, the step's lanes, both, or neither ---

    /** The phone's maneuver types (the Car App Library's Maneuver.TYPE_*) the tests' dumps carry. */
    static final int SLIGHT_LEFT = 5, SLIGHT_RIGHT = 6, TURN_LEFT = 7, TURN_RIGHT = 8, U_TURN_LEFT = 11,
            ON_RAMP_RIGHT = 16;

    /**
     * The phone's navigation dump ("S <len> <hex>") of a step (with an empty road) of the maneuver
     * type given (-1: none) whose lanes point the given ways (the phone's shapes, per lane); none:
     * a step without lanes.
     */
    static String laneDump(int type, int[]... lanes) {
        StringBuilder step = new StringBuilder(type < 0 ? "" : String.format("0a0208%02x", type)).append("1200");
        for (int[] lane : lanes) {
            StringBuilder l = new StringBuilder();
            for (int shape : lane) l.append("0a04").append(String.format("08%02x", shape)).append("1000");
            step.append("1a").append(String.format("%02x", l.length() / 2)).append(l);
        }
        String body = "0a" + String.format("%02x", step.length() / 2) + step;
        return "S " + (body.length() / 2) + " " + body;
    }

    /** persist.eg.side_roads (null: unset), read at once. */
    private static void sideRoads(String v) {
        android.os.SystemProperties.setForTest(TurnFormat.SIDE_ROADS_PROP, v);
        TurnFormat.resetFlagCachesForTest();
        TurnFormat.setArHudFlagForTest(true);
    }

    /** One update's distance and GPM's frame for the maneuver shown (type at dir): the frame's SIDE. */
    private static int sideAt(int gpmType, float dir, int meters) {
        TurnFormat.onNextTurnDistance(meters, meters, 0);
        TurnFormat.formatTBT(gpmType, 65535, dir, meters, 0, 0, 0, 32);
        return TurnFormat.getTbtSideStreet();
    }

    /** The car's map: a crossroads 134 m on (straight on, a road to the right and one to the left: 0x0811). */
    private static void crossAhead(long t, int gen) {
        TurnFormat.setMockNowForTest(t);
        TurnFormat.onAdasPacket(adasPacket(5000, gen,
                stub(5140, 140, 8, 21, 1, 4, 1, 2),
                stub(5134, 134, 9, 4, 61, 4, 1, 2),
                stub(5128, 128, 9, 4, 192, 4, 1, 2)), t);
    }

    /**
     * Each choice of the switch: map (also unset or another value) is the picture as before it;
     * off draws no junction from the car's map and keeps the slight turn's fixed picture; lanes
     * draws a road for every way the step's lanes point (straight 0, slight 45, turn 90, sharp 135
     * each side, no U-turn), with two roads or more and the arrow's own way among them, else what
     * off draws; both takes the lanes' picture where there is one, else the map's. The lanes must
     * be the step's own, and off leaves the car's exits and forks as they were.
     */
    private static void testSideRoads() throws Exception {
        System.out.println("Testing the side roads switch...");
        // The step's lanes reach the turn view whatever the lane box's switches
        LaneLogger.setLaneBoxForTest(Boolean.FALSE);
        android.os.SystemProperties.clearForTest();
        long t = 15000000L;
        TurnFormat.setMockNowForTest(t);
        TurnFormat.resetTrapForTest();
        TurnFormat.setArHudFlagForTest(true);
        TurnFormat.setAdasEnabledForTest(true);
        TurnFormat.onStatus(0);
        TurnFormat.onStatus(1);
        TurnFormat.onVehicleSpeed(100, true);

        // The switch's values: anything but off, lanes and both is map
        assertEquals("unset: map", TurnFormat.SIDE_ROADS_MAP, TurnFormat.sideRoadsFor(""));
        assertEquals("off", TurnFormat.SIDE_ROADS_OFF, TurnFormat.sideRoadsFor("off"));
        assertEquals("lanes", TurnFormat.SIDE_ROADS_LANES, TurnFormat.sideRoadsFor("lanes"));
        assertEquals("map", TurnFormat.SIDE_ROADS_MAP, TurnFormat.sideRoadsFor("map"));
        assertEquals("both", TurnFormat.SIDE_ROADS_BOTH, TurnFormat.sideRoadsFor("both"));
        for (String other : new String[]{"1", "0", "Both", "LANES", "on", "lanes,map"}) {
            assertEquals("'" + other + "': map", TurnFormat.SIDE_ROADS_MAP, TurnFormat.sideRoadsFor(other));
        }

        // The lanes' ways on the turn view's grid
        assertEquals("straight", 1, TurnFormat.laneSideBit(1));
        assertEquals("slight right 45", 4, TurnFormat.laneSideBit(3));
        assertEquals("right 90", 16, TurnFormat.laneSideBit(5));
        assertEquals("sharp right 135", 64, TurnFormat.laneSideBit(7));
        assertEquals("sharp left 225", 512, TurnFormat.laneSideBit(6));
        assertEquals("left 270 (bit 11)", 2048, TurnFormat.laneSideBit(4));
        assertEquals("slight left 315", 8192, TurnFormat.laneSideBit(2));
        assertEquals("U-turn left: no road", 0, TurnFormat.laneSideBit(8));
        assertEquals("U-turn right: no road", 0, TurnFormat.laneSideBit(9));
        assertEquals("unknown shape: no road", 0, TurnFormat.laneSideBit(0));

        // 1. A right turn at a crossroads the car's map matched (0x0811), its lanes straight and right (17)
        String[] modes = {null, "map", "off", "lanes", "both", "Both", "1"};
        int[] want = {0x0811, 0x0811, 0, 17, 17, 0x0811, 0x0811};
        String[] from = {"map", "map", "none", "lanes", "lanes", "map", "map"};
        for (int k = 0; k < modes.length; k++) {
            sideRoads(modes[k]);
            t += 2000L;
            crossAhead(t, 30 + k);
            LaneLogger.onNavDump(laneDump(TURN_RIGHT, new int[]{1}, new int[]{1, 5}));
            TurnFormat.onNextTurn(4, k % 2 == 0 ? 2 : 1, -1);
            TurnFormat.onNextTurn(4, 2, -1);
            TurnFormat.onNextTurnDistance(134, 450, 3);
            TurnFormat.formatTBT(67, 0, 0.0f, 450.0f, 3, 0);
            String m = "crossroads, side_roads=" + modes[k];
            assertEquals(m + ": 13", 13, TurnFormat.getTbtDisplayType());
            assertEquals(m + ": at 90", 90.0f, TurnFormat.getTbtDirection());
            assertEquals(m + ": SIDE", want[k], TurnFormat.getTbtSideStreet());
            assertEquals(m + ": from", from[k], TurnFormat.getTbtSideFrom());
        }

        // The same turn, lanes left, straight and right: both draws the lanes' cross (the map's too)
        sideRoads("both");
        t += 2000L;
        crossAhead(t, 40);
        LaneLogger.onNavDump(laneDump(TURN_RIGHT, new int[]{4}, new int[]{1}, new int[]{1, 5}));
        TurnFormat.onNextTurn(4, 1, -1);
        TurnFormat.onNextTurn(4, 2, -1);
        TurnFormat.onNextTurnDistance(134, 450, 3);
        TurnFormat.formatTBT(67, 0, 0.0f, 450.0f, 3, 0);
        assertEquals("lanes left, straight, right: the cross 2065", 2065, TurnFormat.getTbtSideStreet());
        assertEquals("... from the lanes", "lanes", TurnFormat.getTbtSideFrom());
        // A step without lanes: both is the map's, lanes and off draw none
        String[] noLanes = {"both", "lanes", "off", "map"};
        int[] noLanesWant = {0x0811, 0, 0, 0x0811};
        for (int k = 0; k < noLanes.length; k++) {
            sideRoads(noLanes[k]);
            t += 2000L;
            crossAhead(t, 41 + k);
            LaneLogger.onNavDump(laneDump(TURN_RIGHT));
            TurnFormat.onNextTurn(4, 1, -1);
            TurnFormat.onNextTurn(4, 2, -1);
            TurnFormat.onNextTurnDistance(134, 450, 3);
            TurnFormat.formatTBT(67, 0, 0.0f, 450.0f, 3, 0);
            assertEquals("no lanes, side_roads=" + noLanes[k], noLanesWant[k], TurnFormat.getTbtSideStreet());
        }

        // The phone's keep left at that crossroads, its lanes slight left and straight, straight:
        // the split's left side whatever the switch, with no side streets
        String[] keepModes = {null, "map", "off", "lanes", "both"};
        for (int k = 0; k < keepModes.length; k++) {
            sideRoads(keepModes[k]);
            t += 2000L;
            crossAhead(t, 50 + k);
            LaneLogger.onNavDump(laneDump(3, new int[]{2, 1}, new int[]{1}));
            TurnFormat.onRawManeuver(3, -1, -1);
            TurnFormat.onNextTurn(4, 2, -1);
            TurnFormat.onNextTurn(3, 1, -1);
            TurnFormat.onNextTurnDistance(134, 450, 3);
            TurnFormat.formatTBT(71, 0, 315.0f, 450.0f, 3, 0);
            String m = "keep left, side_roads=" + keepModes[k];
            assertEquals(m + ": the split", 25, TurnFormat.getTbtDisplayType());
            assertEquals(m + ": its left side", 270.0f, TurnFormat.getTbtDirection());
            assertEquals(m + ": no side streets", 0, TurnFormat.getTbtSideStreet());
            assertEquals(m + ": from", null, TurnFormat.getTbtSideFrom());
        }
        // A slight left there (not a keep) still gets its roads: the map's cross under map
        sideRoads("map");
        t += 2000L;
        crossAhead(t, 56);
        LaneLogger.onNavDump(laneDump(SLIGHT_LEFT, new int[]{2, 1}, new int[]{1}));
        TurnFormat.onRawManeuver(5, -1, -1);
        TurnFormat.onNextTurn(4, 2, -1);
        TurnFormat.onNextTurn(3, 1, -1);
        TurnFormat.onNextTurnDistance(134, 450, 3);
        TurnFormat.formatTBT(71, 0, 315.0f, 450.0f, 3, 0);
        assertEquals("slight left at the crossroads: at 315", 315.0f, TurnFormat.getTbtDirection());
        assertEquals("slight left at the crossroads: the map's cross", 0x0811, TurnFormat.getTbtSideStreet());
        TurnFormat.onRawManeuver(-1, -1, -1);

        // 2. Without the car's map: pictures from the lanes' ways, and the slight turn's fixed one
        TurnFormat.setAdasEnabledForTest(false);
        sideRoads("lanes");
        int[][][] steps = {
            {{4}, {1}, {5}},        // right turn, lanes left, straight, right
            {{4}, {5}},             // right turn, a T
            {{7}, {5}},             // right turn, sharp right and right
            {{6, 4}, {1}},          // left turn, sharp left and left, straight
            {{1}, {1, 3}},          // slight right, straight and slight right
            {{2}, {1}},             // slight left, slight left and straight
        };
        int[][] turn = {{4, 2, 67}, {4, 2, 67}, {4, 2, 67}, {4, 1, 70}, {3, 2, 66}, {3, 1, 71}};
        int[] stepType = {TURN_RIGHT, TURN_RIGHT, TURN_RIGHT, TURN_LEFT, SLIGHT_RIGHT, SLIGHT_LEFT};
        float[] dir = {90.0f, 90.0f, 90.0f, 270.0f, 45.0f, 315.0f};
        int[] pic = {2065, 2064, 80, 2561, 5, 8193};
        for (int k = 0; k < steps.length; k++) {
            t += 3000L;
            TurnFormat.setMockNowForTest(t);
            LaneLogger.onNavDump(laneDump(stepType[k], steps[k]));
            TurnFormat.onNextTurn(turn[k][0], turn[k][1], k);
            assertEquals("lanes " + k + ": SIDE", pic[k], sideAt(turn[k][2], dir[k], 300));
            assertEquals("lanes " + k + ": from the lanes", "lanes", TurnFormat.getTbtSideFrom());
            assertEquals("lanes " + k + ": the phone's arrow", dir[k], TurnFormat.getTbtDirection());
        }
        // The fixed slight-turn picture without the switch is the same as straight + slight right
        sideRoads(null);
        t += 3000L;
        TurnFormat.setMockNowForTest(t);
        LaneLogger.onNavDump(laneDump(SLIGHT_RIGHT, new int[]{1}, new int[]{1, 3}));
        TurnFormat.onNextTurn(3, 2, 10);
        assertEquals("unset, slight right: the fixed 5", 5, sideAt(66, 45.0f, 300));
        assertEquals("... fixed", "fixed", TurnFormat.getTbtSideFrom());

        // 3. The arrow's own way must be among the lanes' ways
        sideRoads("lanes");
        // An on-ramp drawn at 45, its lanes right and straight: no lanes picture, and none to fall back to
        t += 3000L;
        TurnFormat.setMockNowForTest(t);
        LaneLogger.onNavDump(laneDump(ON_RAMP_RIGHT, new int[]{1}, new int[]{5}));
        TurnFormat.onRawManeuver(16, -1, -1);
        TurnFormat.onNextTurn(7, 2, -1);
        assertEquals("on-ramp at 45, lanes at 90 and 0: no lanes picture", 0, sideAt(173, 30.0f, 300));
        assertEquals("... at 45", 45.0f, TurnFormat.getTbtDirection());
        assertEquals("... none", "none", TurnFormat.getTbtSideFrom());
        sideRoads("both");
        assertEquals("both, the same on-ramp: as without the switch (no map: 0)", 0, sideAt(173, 30.0f, 299));
        // ... its lanes straight and slight right: the picture
        sideRoads("lanes");
        t += 3000L;
        TurnFormat.setMockNowForTest(t);
        LaneLogger.onNavDump(laneDump(ON_RAMP_RIGHT, new int[]{1}, new int[]{3}));
        TurnFormat.onRawManeuver(-1, -1, -1);
        TurnFormat.onNextTurn(7, 2, 1);
        assertEquals("on-ramp at 45, lanes at 45 and 0: 5", 5, sideAt(173, 30.0f, 300));
        assertEquals("... lanes", "lanes", TurnFormat.getTbtSideFrom());
        // A right turn whose lanes point straight and slight right: no picture (the arrow stays at 90)
        t += 3000L;
        TurnFormat.setMockNowForTest(t);
        LaneLogger.onNavDump(laneDump(TURN_RIGHT, new int[]{1}, new int[]{3}));
        TurnFormat.onNextTurn(4, 2, -1);
        assertEquals("right turn, lanes at 0 and 45: no lanes picture", 0, sideAt(67, 90.0f, 300));
        assertEquals("... the arrow stays the phone's", 90.0f, TurnFormat.getTbtDirection());
        // A slight right whose lanes point straight and right: no picture, the fixed one instead
        t += 3000L;
        TurnFormat.setMockNowForTest(t);
        LaneLogger.onNavDump(laneDump(SLIGHT_RIGHT, new int[]{1}, new int[]{5}));
        TurnFormat.onNextTurn(3, 2, -1);
        assertEquals("slight right, lanes at 0 and 90: the fixed 5", 5, sideAt(66, 45.0f, 300));
        assertEquals("... fixed", "fixed", TurnFormat.getTbtSideFrom());

        // 4. U-turn arrows add no road; one road is no picture
        t += 3000L;
        TurnFormat.setMockNowForTest(t);
        LaneLogger.onNavDump(laneDump(TURN_LEFT, new int[]{8, 4}, new int[]{1}));
        TurnFormat.onNextTurn(4, 1, -1);
        assertEquals("left turn, lanes U-turn and left, straight: 2049", 2049, sideAt(70, 270.0f, 300));
        t += 3000L;
        TurnFormat.setMockNowForTest(t);
        LaneLogger.onNavDump(laneDump(TURN_LEFT, new int[]{8}, new int[]{4}));
        TurnFormat.onNextTurn(4, 1, 1);
        assertEquals("left turn, lanes U-turn, left: one road, no picture", 0, sideAt(70, 270.0f, 300));
        t += 3000L;
        TurnFormat.setMockNowForTest(t);
        LaneLogger.onNavDump(laneDump(TURN_RIGHT, new int[]{5}, new int[]{5}));
        TurnFormat.onNextTurn(4, 2, -1);
        assertEquals("right turn, two lanes both right: one road, no picture", 0, sideAt(67, 90.0f, 300));
        assertEquals("... none", "none", TurnFormat.getTbtSideFrom());

        // 5. The step's own lanes. A right turn with lanes straight and right
        t += 3000L;
        TurnFormat.setMockNowForTest(t);
        LaneLogger.onNavDump(laneDump(TURN_RIGHT, new int[]{1}, new int[]{1, 5}));
        TurnFormat.onNextTurn(4, 2, 2);
        assertEquals("the right turn's lanes: 17", 17, sideAt(67, 90.0f, 300));
        // The next step's dump (a left turn, no lanes) comes before its callback: a frame made in
        // between is the right turn's, with its lanes
        t += 1000L;
        TurnFormat.setMockNowForTest(t);
        LaneLogger.onNavDump(laneDump(TURN_LEFT));
        TurnFormat.formatTBT(67, 65535, 90.0f, 20, 0, 0, 0, 32);
        assertEquals("a frame before the next callback: still the right turn's 17", 17, TurnFormat.getTbtSideStreet());
        TurnFormat.onNextTurn(4, 1, -1);
        assertEquals("the left turn, no lanes: none (never the last step's)", 0, sideAt(70, 270.0f, 400));
        // The next left turn's dump (left and straight) and callback, the same as the last one's:
        // only its distance jumping up starts it, and its lanes go with it
        t += 1000L;
        TurnFormat.setMockNowForTest(t);
        TurnFormat.onNextTurnDistance(15, 15, 0);
        t += 1000L;
        TurnFormat.setMockNowForTest(t);
        LaneLogger.onNavDump(laneDump(TURN_LEFT, new int[]{4}, new int[]{1}));
        TurnFormat.onNextTurn(4, 1, -1);
        TurnFormat.onNextTurnDistance(600, 600, 0);
        assertEquals("the distance jumps first: the frame is held", "distance-first",
                formatHeld(70, 270.0f, 600));
        t += 1000L;
        TurnFormat.setMockNowForTest(t);
        LaneLogger.onNavDump(laneDump(TURN_LEFT, new int[]{4}, new int[]{1}));
        TurnFormat.onNextTurn(4, 1, -1);
        assertEquals("the second left turn: its own lanes, 2049", 2049, sideAt(70, 270.0f, 300));
        // A new maneuver with no dump before it (a left turn again, its lanes would fit): none, not
        // the last step's lanes, at its first distance or after
        t += 3000L;
        TurnFormat.setMockNowForTest(t);
        TurnFormat.onNextTurn(4, 1, 5);
        assertEquals("a left turn without a dump: none", 0, sideAt(70, 270.0f, 300));
        assertEquals("... nor at its next distance", 0, sideAt(70, 270.0f, 280));
        // A right turn with lanes (and its next dump, for its next distance), a left turn and then a
        // right turn like the first, neither with a dump: none on the third (a change drops the
        // lanes, taken or for a distance, so they never come back with a maneuver alike)
        t += 3000L;
        TurnFormat.setMockNowForTest(t);
        LaneLogger.onNavDump(laneDump(TURN_RIGHT, new int[]{4}, new int[]{1}, new int[]{5}));
        TurnFormat.onNextTurn(4, 2, 13);
        assertEquals("a right turn: 2065", 2065, sideAt(67, 90.0f, 300));
        t += 3000L;
        TurnFormat.setMockNowForTest(t);
        LaneLogger.onNavDump(laneDump(TURN_RIGHT, new int[]{1}, new int[]{1, 5}));
        TurnFormat.onNextTurn(4, 2, 13);
        TurnFormat.onNextTurn(4, 1, 13);
        TurnFormat.onNextTurn(4, 2, 13);
        assertEquals("a right turn like it after a left turn, no dumps: none", 0, sideAt(67, 90.0f, 290));
        // A dump that came after its callback waits for the next callback (the next update's): the
        // distance and frame before it have none
        t += 1000L;
        TurnFormat.setMockNowForTest(t);
        TurnFormat.onNextTurn(4, 2, 6);
        LaneLogger.onNavDump(laneDump(TURN_RIGHT, new int[]{4}, new int[]{1}, new int[]{5}));
        assertEquals("a dump after the callback: none at its distance", 0, sideAt(67, 90.0f, 300));
        TurnFormat.onNextTurn(4, 2, 6);
        assertEquals("... its lanes from the next callback, 2065", 2065, sideAt(67, 90.0f, 290));
        // A dump just before guidance ends is gone with it; one after the end goes with the new route's first step
        t += 3000L;
        TurnFormat.setMockNowForTest(t);
        LaneLogger.onNavDump(laneDump(TURN_RIGHT, new int[]{4}, new int[]{1}, new int[]{5}));
        TurnFormat.onStatus(2);
        TurnFormat.onStatus(1);
        TurnFormat.onNextTurn(4, 2, -1);
        assertEquals("a dump before the end of guidance: none for the new route", 0, sideAt(67, 90.0f, 300));
        t += 3000L;
        TurnFormat.setMockNowForTest(t);
        TurnFormat.onStatus(2);
        LaneLogger.onNavDump(laneDump(TURN_RIGHT, new int[]{4}, new int[]{1}, new int[]{5}));
        TurnFormat.onStatus(1);
        TurnFormat.onNextTurn(4, 2, -1);
        assertEquals("a dump before the new route's status: its first step's, 2065", 2065, sideAt(67, 90.0f, 300));

        // 5b. The lanes go with the maneuver their dump describes, whatever comes between the dump
        // and its callback. A right turn, its lanes straight and right, at 20 m
        sideRoads("lanes");
        t += 3000L;
        TurnFormat.setMockNowForTest(t);
        LaneLogger.onNavDump(laneDump(TURN_RIGHT, new int[]{1}, new int[]{1, 5}));
        TurnFormat.onNextTurn(4, 2, 7);
        assertEquals("the right turn: 17", 17, sideAt(67, 90.0f, 20));
        // The next step's dump (a left turn, lanes left and straight), then its distance (up: a
        // jump) before its callback: held; then its callback, a new maneuver, with those lanes
        t += 1000L;
        TurnFormat.setMockNowForTest(t);
        LaneLogger.onNavDump(laneDump(TURN_LEFT, new int[]{4}, new int[]{1}));
        TurnFormat.onNextTurnDistance(600, 600, 0);
        assertEquals("the next step's distance first: held", "distance-first", formatHeld(67, 90.0f, 600));
        TurnFormat.onNextTurn(4, 1, -1);
        assertEquals("then its callback: the left turn's own lanes, 2049", 2049, sideAt(70, 270.0f, 450));
        // The next step's dump (a right turn, lanes left and straight, right), then the left turn's
        // own distance (down) and frame before that step's callback: still the left turn's lanes;
        // then the callback, a new maneuver, with the right turn's
        t += 1000L;
        TurnFormat.setMockNowForTest(t);
        LaneLogger.onNavDump(laneDump(TURN_RIGHT, new int[]{4, 1}, new int[]{5}));
        assertEquals("the left turn's distance after the next step's dump: its own 2049", 2049, sideAt(70, 270.0f, 400));
        TurnFormat.onNextTurn(4, 2, -1);
        assertEquals("the right turn's callback: its own lanes, 2065", 2065, sideAt(67, 90.0f, 380));
        // Two right turns alike: the second's dump and callback, then its distance jumping up. A
        // frame made at the callback is still the first's, with its lanes; the distance brings the
        // second's (straight and right: 17)
        t += 3000L;
        TurnFormat.setMockNowForTest(t);
        LaneLogger.onNavDump(laneDump(TURN_RIGHT, new int[]{4}, new int[]{1}, new int[]{5}));
        TurnFormat.onNextTurn(4, 2, 14);
        assertEquals("the first right turn at 20 m: 2065", 2065, sideAt(67, 90.0f, 20));
        t += 1000L;
        TurnFormat.setMockNowForTest(t);
        LaneLogger.onNavDump(laneDump(TURN_RIGHT, new int[]{1}, new int[]{1, 5}));
        TurnFormat.onNextTurn(4, 2, 14);
        TurnFormat.formatTBT(67, 65535, 90.0f, 20, 0, 0, 0, 32);
        assertEquals("a frame at the second's callback: still the first's 2065", 2065, TurnFormat.getTbtSideStreet());
        TurnFormat.onNextTurnDistance(400, 400, 0);
        TurnFormat.onNextTurn(4, 2, 14);
        assertEquals("the second's distance: its own 17", 17, sideAt(67, 90.0f, 390));
        // A third alike, its distance first (jumping up): held, and no lanes until its callback,
        // which takes its dump's at once
        assertEquals("the second at 20 m: 17", 17, sideAt(67, 90.0f, 20));
        t += 1000L;
        TurnFormat.setMockNowForTest(t);
        TurnFormat.onNextTurnDistance(450, 450, 0);
        assertEquals("the third's distance first: held", "distance-first", formatHeld(67, 90.0f, 450));
        LaneLogger.onNavDump(laneDump(TURN_RIGHT, new int[]{4}, new int[]{1}, new int[]{5}));
        TurnFormat.onNextTurn(4, 2, 14);
        TurnFormat.formatTBT(67, 65535, 90.0f, 450, 0, 0, 0, 32);
        assertEquals("its callback: its own 2065 at once", 2065, TurnFormat.getTbtSideStreet());
        // A dump the callback doesn't fit (a left turn's, a right turn's callback): none
        t += 3000L;
        TurnFormat.setMockNowForTest(t);
        LaneLogger.onNavDump(laneDump(TURN_LEFT, new int[]{4}, new int[]{1}, new int[]{5}));
        TurnFormat.onNextTurn(4, 2, 8);
        assertEquals("a left turn's dump, a right turn's callback: none", 0, sideAt(67, 90.0f, 300));
        // ... nor one older than RAW_FRESH_MS at the callback
        t += 3000L;
        TurnFormat.setMockNowForTest(t);
        LaneLogger.onNavDump(laneDump(TURN_RIGHT, new int[]{4}, new int[]{1}, new int[]{5}));
        t += TurnFormat.RAW_FRESH_MS + 100L;
        TurnFormat.setMockNowForTest(t);
        TurnFormat.onNextTurn(4, 2, 9);
        assertEquals("a dump too old for its callback: none", 0, sideAt(67, 90.0f, 300));
        // A distance jumping up with no callback since the last distance (a step not described yet):
        // no lanes until its dump and callback
        t += 3000L;
        TurnFormat.setMockNowForTest(t);
        LaneLogger.onNavDump(laneDump(TURN_RIGHT, new int[]{4}, new int[]{1}, new int[]{5}));
        TurnFormat.onNextTurn(4, 2, 10);
        assertEquals("a right turn: 2065", 2065, sideAt(67, 90.0f, 30));
        t += 1000L;
        TurnFormat.setMockNowForTest(t);
        TurnFormat.onNextTurnDistance(420, 420, 0);
        TurnFormat.onNextTurn(4, 2, 10);
        assertEquals("a distance jump, then a callback without a dump: none", 0, sideAt(67, 90.0f, 410));
        LaneLogger.onNavDump(laneDump(TURN_RIGHT, new int[]{1}, new int[]{1, 5}));
        TurnFormat.onNextTurn(4, 2, 10);
        assertEquals("... its dump and callback: 17", 17, sideAt(67, 90.0f, 400));
        // Rerouting: the step's lanes go (taken, or a dump's for the next distance), as the car's map
        // junction matched does; the new route's come with its next dump and callback
        t += 3000L;
        TurnFormat.setMockNowForTest(t);
        LaneLogger.onNavDump(laneDump(TURN_RIGHT, new int[]{4}, new int[]{1}, new int[]{5}));
        TurnFormat.onNextTurn(4, 2, 11);
        assertEquals("before the reroute: 2065", 2065, sideAt(67, 90.0f, 300));
        LaneLogger.onNavDump(laneDump(TURN_RIGHT, new int[]{1}, new int[]{1, 5}));
        TurnFormat.onNextTurn(4, 2, 11);
        TurnFormat.onStatus(3);
        TurnFormat.onStatus(1);
        assertEquals("after the reroute, the same maneuver: none", 0, sideAt(67, 90.0f, 290));
        LaneLogger.onNavDump(laneDump(TURN_RIGHT, new int[]{1}, new int[]{1, 5}));
        TurnFormat.onNextTurn(4, 2, 11);
        assertEquals("... the new route's dump and callback: 17", 17, sideAt(67, 90.0f, 280));
        // Two left turns alike, the second's distance up by no more than DIST_JUMP_METERS: one
        // maneuver to the turn view, but each dump replaces the lanes at its distance, lanes or none
        t += 3000L;
        TurnFormat.setMockNowForTest(t);
        LaneLogger.onNavDump(laneDump(TURN_LEFT, new int[]{4}, new int[]{1}));
        TurnFormat.onNextTurn(4, 1, 12);
        assertEquals("the first left turn: 2049", 2049, sideAt(70, 270.0f, 30));
        t += 1000L;
        TurnFormat.setMockNowForTest(t);
        LaneLogger.onNavDump(laneDump(TURN_LEFT));
        TurnFormat.onNextTurn(4, 1, 12);
        assertEquals("the second, without lanes, 30 m on: none", 0, sideAt(70, 270.0f, 60));
        t += 1000L;
        TurnFormat.setMockNowForTest(t);
        LaneLogger.onNavDump(laneDump(TURN_LEFT, new int[]{6, 4}, new int[]{4}, new int[]{1}));
        TurnFormat.onNextTurn(4, 1, 12);
        assertEquals("... its next dump's lanes: 2561", 2561, sideAt(70, 270.0f, 55));

        // The switch is read at most every 2 s
        sideRoads("lanes");
        TurnFormat.setMockNowForTest(t);
        TurnFormat.sideRoads();
        android.os.SystemProperties.setForTest(TurnFormat.SIDE_ROADS_PROP, "off");
        TurnFormat.setMockNowForTest(t + 1000L);
        assertEquals("1 s after a read: the value read then", TurnFormat.SIDE_ROADS_LANES, TurnFormat.sideRoads());
        TurnFormat.setMockNowForTest(t + 2100L);
        assertEquals("2.1 s after: the new value", TurnFormat.SIDE_ROADS_OFF, TurnFormat.sideRoads());
        t += 3000L;

        // Outside code 13 nothing changes: a U-turn (31) has the bare side street of its code
        sideRoads("lanes");
        TurnFormat.setMockNowForTest(t);
        LaneLogger.onNavDump(laneDump(U_TURN_LEFT, new int[]{8, 4}, new int[]{1}));
        TurnFormat.onNextTurn(6, 1, -1);
        assertEquals("U-turn (31): 0", 0, sideAt(72, 180.0f, 300));
        assertEquals("... 31", 31, TurnFormat.getTbtDisplayType());
        assertEquals("... no source", null, TurnFormat.getTbtSideFrom());
        // ar_hud off: GPM's frame, nothing of ours
        TurnFormat.setArHudFlagForTest(false);
        t += 3000L;
        TurnFormat.setMockNowForTest(t);
        LaneLogger.onNavDump(laneDump(TURN_RIGHT, new int[]{4}, new int[]{1}, new int[]{5}));
        TurnFormat.onNextTurn(4, 2, -1);
        assertEquals("ar_hud off: GPM's side street", 65535, sideAt(67, 90.0f, 300));
        assertEquals("ar_hud off: GPM's type", 67, TurnFormat.getTbtDisplayType());
        assertEquals("... no source", null, TurnFormat.getTbtSideFrom());
        TurnFormat.setArHudFlagForTest(true);

        // 6. Off keeps the car's exits and forks (only SIDE changes): a slight right where the
        // car's map has a freeway exit to the right is its exit 17, latched, as with map
        TurnFormat.setAdasEnabledForTest(true);
        for (String mode : new String[]{"map", "off", "lanes"}) {
            sideRoads(mode);
            t = adasStart(t + 100000L);
            TurnFormat.onAdasPacket(adasPacket(1000, 61,
                    stub(1300, 300, 8, 21, 0, 1, 1, 4),
                    stub(1300, 300, 9, 9, 8, 1, 5, 1)), t);
            LaneLogger.onNavDump(laneDump(SLIGHT_RIGHT, new int[]{1}, new int[]{3}));
            TurnFormat.onNextTurn(3, 2, -1);
            assertEquals(mode + ": the car's exit", 17, slightRightAt(t, 1000, 61, 300));
            assertTrue(mode + ": latched", TurnFormat.adasLatchedForTest());
            assertEquals(mode + ": the exit at 280 m", 17, slightRightAt(t + 1000L, 1020, 61, 280));
            assertTrue(mode + ": still latched", TurnFormat.adasLatchedForTest());
            assertEquals(mode + ": the exit at 90", 90.0f, TurnFormat.getTbtDirection());
        }
        // ... and its fork: straight on at the fork is 13 at 0 with the map's branches (3), none with off;
        // the slight right there is the fork 25 at 90 either way; outside the window the fork's card 144
        int[] straightSide = new int[2];
        String[] forkModes = {"map", "off"};
        for (int k = 0; k < 2; k++) {
            sideRoads(forkModes[k]);
            t = adasStart(t + 100000L);
            TurnFormat.onAdasPacket(adasPacket(3210, 62 + k,
                    stub(3470, 260, 8, 21, 253, 1, 3, 2),
                    stub(3456, 246, 9, 9, 4, 1, 3, 2)), t);
            TurnFormat.onNextTurn(14, 3, -1);
            TurnFormat.onNextTurnDistance(260, 200, 5);
            TurnFormat.formatTBT(65, 0, 0.0f, 200.0f, 3, 0);
            assertEquals(forkModes[k] + ": straight at the fork, 13", 13, TurnFormat.getTbtDisplayType());
            assertEquals(forkModes[k] + ": at 0", 0.0f, TurnFormat.getTbtDirection());
            straightSide[k] = TurnFormat.getTbtSideStreet();
            TurnFormat.onNextTurn(3, 2, -1);
            TurnFormat.onNextTurnDistance(260, 200, 5);
            TurnFormat.formatTBT(66, 0, 0.0f, 200.0f, 3, 0);
            assertEquals(forkModes[k] + ": the fork 25", 25, TurnFormat.getTbtDisplayType());
            assertEquals(forkModes[k] + ": at 90", 90.0f, TurnFormat.getTbtDirection());
            TurnFormat.onAdasPacket(adasPacket(1556, 64 + k,
                    stub(3470, 1914, 8, 21, 253, 1, 3, 2),
                    stub(3456, 1900, 9, 9, 4, 1, 3, 2)), t + 100L);
            TurnFormat.onNextTurn(9, 2, -1);
            TurnFormat.onNextTurnDistance(1900, 12, 2);
            TurnFormat.formatTBT(78, 0, 0.0f, 1.2f, 2, 0);
            assertEquals(forkModes[k] + ": the fork's card outside the window", 144, TurnFormat.getTbtDisplayType());
        }
        assertEquals("map: straight at the fork, the branches 3", 3, straightSide[0]);
        assertEquals("off: straight at the fork, no branches", 0, straightSide[1]);

        sideRoads(null);
        TurnFormat.onStatus(0);
        TurnFormat.setAdasEnabledForTest(false);
        TurnFormat.resetTrapForTest();
        TurnFormat.setMockNowForTest(null);
        TurnFormat.setArHudFlagForTest(false);
        android.os.SystemProperties.clearForTest();
        LaneLogger.setLaneBoxForTest(Boolean.TRUE);
        System.out.println("PASS: side roads: map as before, off, the step's own lanes (the arrow's way among them), both.");
    }

    /** GPM's frame for the maneuver shown: the hold that kept it back, or null. */
    private static String formatHeld(int gpmType, float dir, int meters) {
        TurnFormat.formatTBT(gpmType, 65535, dir, meters, 0, 0, 0, 32);
        return TurnFormat.getHoldForTest();
    }
}
