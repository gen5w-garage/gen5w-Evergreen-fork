import com.google.android.projection.sink.navigation.TurnFormat;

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
        // 3 at 360).
        TurnFormat.resetRoundabout();
        TurnFormat.onRawManeuver(35, 3, 270);
        TurnFormat.onNextTurn(13, 1, 270, 3);
        assertEquals("loop: exit 3 at 270 is 105", 105, TurnFormat.formatRoundabout(13, 1, 270));
        TurnFormat.onRawManeuver(46, -1, -1);
        TurnFormat.onNextTurn(13, 2, -1, -1);
        assertEquals("loop: its exit step keeps 105", 105, TurnFormat.formatRoundabout(13, 2, -1));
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

        // 3b. Entry-only roundabouts (raw 30, 43, 45 and event 11), implausible exit guard.
        TurnFormat.setMockNowForTest(50000L);
        TurnFormat.onStatus(1);

        // Plausibility guard boundaries: exit n >= 2 requires angle >= 60*(n-1)
        assertTrue("exit 1 at 10 deg plausible", TurnFormat.isRoundaboutExitPlausible(1, 10));
        assertTrue("exit 2 at 60 deg plausible", TurnFormat.isRoundaboutExitPlausible(2, 60));
        assertTrue("exit 2 at 59 deg implausible", !TurnFormat.isRoundaboutExitPlausible(2, 59));
        assertTrue("exit 3 at 231 deg plausible", TurnFormat.isRoundaboutExitPlausible(3, 231));
        assertTrue("exit 4 at 315 deg plausible", TurnFormat.isRoundaboutExitPlausible(4, 315));
        assertTrue("exit 5 at 106 deg implausible", !TurnFormat.isRoundaboutExitPlausible(5, 106));

        // ABRP implausible 35/5/106 -> neutral icon 65
        TurnFormat.onRawManeuver(35, 5, 106);
        TurnFormat.onNextTurn(13, 1, 106, 5);
        int implIcon = TurnFormat.formatRoundabout(13, 1, 106);
        assertEquals("Implausible 5/106 returns neutral 65", 65, implIcon);
        assertEquals("Implausible 5/106 dir 0", 0, TurnFormat.getRoundaboutDir());
        assertEquals("Implausible 5/106 clears memory", 0, TurnFormat.getRememberedRoundaboutIcon());

        // Plausible ABRP 35/3/231 -> card 107/315
        TurnFormat.onRawManeuver(35, 3, 231);
        TurnFormat.onNextTurn(13, 1, 231, 3);
        int okIcon = TurnFormat.formatRoundabout(13, 1, 231);
        assertEquals("Plausible 3/231 returns 107", 107, okIcon);
        assertEquals("Plausible 3/231 dir 315", 315, TurnFormat.getRoundaboutDir());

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
        }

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

        testEmptyFrameAfterStart();
        testExactManeuver();
        testCarCards();
        testFerry();
        testRoundaboutExitGrid();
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
    }

    private static void testExactManeuver() {
        System.out.println("Testing the phone's exact maneuver where the bridge lost it...");
        TurnFormat.resetRoundabout();
        TurnFormat.onStatus(0);
        TurnFormat.onStatus(1);
        TurnFormat.setMockNowForTest(100000L);

        assertEquals("bridge: slight off-ramp right -> slight turn", 3, TurnFormat.bridgeEvent(22));
        assertEquals("bridge: exit-cw -> roundabout", 13, TurnFormat.bridgeEvent(44));
        assertEquals("bridge: ferry train right -> ferry", 16, TurnFormat.bridgeEvent(50));
        assertEquals("bridge: unknown type -> 0", 0, TurnFormat.bridgeEvent(60));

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

        TurnFormat.resetRoundabout();
        TurnFormat.setMockNowForTest(null);
        System.out.println("PASS: the phone's exact maneuver where the bridge lost it.");
    }

    /**
     * The turns-ahead rows: the exit card this unit takes, and GPM's ramp, fork and slight-turn icons.
     */
    private static void testCarCards() {
        System.out.println("Testing the turns-ahead rows' cards...");

        // Freeway exits: GPM on a North American unit sends the car navigation's exit cards (GPM's region rule)
        TurnFormat.setExitCards(164);
        assertEquals("the turns-ahead rows: the car navigation's exit card", 164, TurnFormat.getAheadType(8, 2));
        assertEquals("the turns-ahead rows: exit left", 165, TurnFormat.getAheadType(8, 1));
        assertEquals("the turns-ahead rows: exit with no side, a plain arrow", 163, TurnFormat.getAheadType(8, 0));
        // A unit outside GPM's exit rule (told at GPM's start, before any maneuver): GPM's
        // overpass pictures, as GPM sends there
        TurnFormat.setExitCards(81);
        assertEquals("GPM's exits: the turns-ahead rows keep 81", 81, TurnFormat.getAheadType(8, 2));
        assertEquals("GPM's exits: 82 left", 82, TurnFormat.getAheadType(8, 1));
        assertEquals("GPM's exits: 86 with no side", 86, TurnFormat.getAheadType(8, 0));
        TurnFormat.setExitCards(0);
        assertEquals("an unknown answer is GPM's exits", 81, TurnFormat.getAheadType(8, 2));
        TurnFormat.setExitCards(164);

        assertEquals("the turns-ahead rows keep GPM's ramp icon", 173, TurnFormat.getAheadType(7, 2));
        assertEquals("the turns-ahead rows keep GPM's fork icon", 174, TurnFormat.getAheadType(9, 1));
        assertEquals("the turns-ahead rows keep GPM's slight-turn icon", 66, TurnFormat.getAheadType(3, 2));
        System.out.println("PASS: the turns-ahead rows' cards.");
    }

    /**
     * Ferries: every Android Auto ferry type reaches GPM as FERRY_BOAT (16), which GPM shows as its
     * ferry card 176, as the car's own navigation does; the turns-ahead rows keep it.
     */
    private static void testFerry() {
        System.out.println("Testing ferries...");
        int[][] ferries = {
            // raw type, side
            {37, 0}, {38, 0}, {47, 1}, {48, 2}, {49, 1}, {50, 2},
        };
        for (int[] f : ferries) {
            assertEquals("ferry type " + f[0] + " reaches GPM as FERRY_BOAT", 16, TurnFormat.bridgeEvent(f[0]));
        }
        assertEquals("turns-ahead ferry boat: 176", 176, TurnFormat.getAheadType(16, 0));
        assertEquals("turns-ahead ferry train: 176", 176, TurnFormat.getAheadType(17, 2));
        System.out.println("PASS: ferries are 176 throughout.");
    }

    /**
     * A counter-clockwise roundabout's card and its 45-degree direction for every exit angle, as
     * before, and its exit step keeping the approach's card.
     */
    private static void testRoundaboutExitGrid() {
        System.out.println("Testing the roundabout cards for every exit angle...");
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
        }

        // The exit step keeps the approach's exit: Maps 35, exit 4 at 300 -> card 104 at 225
        t += 3000; TurnFormat.setMockNowForTest(t);
        TurnFormat.onRawManeuver(35, 4, 300);
        TurnFormat.onNextTurn(13, 1, 300, 4);
        int ic = TurnFormat.formatRoundabout(13, 1, 300);
        assertEquals("4/300: card 104", 104, ic);
        t += 3000; TurnFormat.setMockNowForTest(t);
        TurnFormat.onRawManeuver(46, -1, -1);
        TurnFormat.onNextTurn(13, 2, -1, -1);
        int ic2 = TurnFormat.formatRoundabout(13, 2, -1);
        assertEquals("the exit step keeps the card", 104, ic2);

        TurnFormat.onStatus(0);
        TurnFormat.setMockNowForTest(null);
        System.out.println("PASS: roundabout cards for every exit angle, as before.");
    }

    private static void testEmptyFrameAfterStart() {
        System.out.println("Testing the empty frame after a start...");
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
        System.out.println("PASS: the empty frame after a start.");
    }
}
