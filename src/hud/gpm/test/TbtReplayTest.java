import com.google.android.projection.sink.navigation.LaneLogger;
import com.google.android.projection.sink.navigation.TurnFormat;

/**
 * Virtual-time replay verification of TurnFormat: recorded roundabouts.
 */
public class TbtReplayTest {

    private static void assertEquals(String msg, int expected, int actual) {
        if (expected != actual) {
            System.err.println("FAIL: " + msg + " expected " + expected + " got " + actual);
            System.exit(1);
        }
    }

    static final class VirtualEnv {
        long now;

        void init(long t0) {
            setTime(t0);
            TurnFormat.onStatus(0);
        }

        void setTime(long t) {
            now = t;
            TurnFormat.setMockNowForTest(t);
            LaneLogger.setMockNowForTest(t);
        }

        void status(int st) {
            TurnFormat.onStatus(st);
        }

        void rawManeuver(int type, int exit, int ang) {
            TurnFormat.onRawManeuver(type, exit, ang);
        }
    }

    public static void main(String[] args) {
        // A North American unit, as the drives were recorded: GPM's start() gives TurnFormat
        // GPM's exit rule (the car navigation's exit cards)
        TurnFormat.setExitCards(164);
        System.out.println("Running TbtReplayTest...");
        testReplayAbrpRoundaboutsAndFork();
        testReplayAbrpRoundaboutCarryover();
        testReplayMapsRoundabouts();
        System.out.println("PASS: TbtReplayTest.");
    }

    /**
     * Replays ABRP roundabouts and a re-route:
     * - implausible 35/5/106 gets the neutral icon 65;
     * - entry-only 45 carrying stale 5/106 gets the same.
     */
    private static void testReplayAbrpRoundaboutsAndFork() {
        VirtualEnv env = new VirtualEnv();
        env.init(10000L);
        env.status(1);

        // ABRP raw 35, exit 5, angle 106 (implausible: 106 < 60*4=240)
        env.setTime(20000L);
        env.rawManeuver(35, 5, 106);
        TurnFormat.onNextTurn(13, 1, 106, 5);
        int ic1 = TurnFormat.formatRoundabout(13, 1, 106);
        assertEquals("implausible 35/5/106 projection icon 65", 65, ic1);

        // ABRP entry-only raw 45 carrying stale 5/106
        env.setTime(54000L);
        env.rawManeuver(45, 5, 106);
        TurnFormat.onNextTurn(13, 3, 106, 5);
        int ic2 = TurnFormat.formatRoundabout(13, 3, 106);
        assertEquals("entry-only 45 projection icon 65", 65, ic2);

        // Re-route back to entry-only raw 45 with stale 5/106
        env.setTime(101000L);
        env.rawManeuver(45, 5, 106);
        TurnFormat.onNextTurn(13, 3, 106, 5);
        int ic3 = TurnFormat.formatRoundabout(13, 3, 106);
        assertEquals("re-route entry-only 45 icon 65", 65, ic3);
        System.out.println("PASS: ABRP roundabouts and fork replay.");
    }

    /**
     * Replays an ABRP roundabout (plausible 3/231 kept, then entry-only 45 ignores
     * the carried 3/231).
     */
    private static void testReplayAbrpRoundaboutCarryover() {
        VirtualEnv env = new VirtualEnv();
        env.init(10000L);
        env.status(1);

        // ABRP plausible raw 35, exit 3, angle 231 -> kept (the exit at 309: card 107/315)
        env.setTime(20000L);
        env.rawManeuver(35, 3, 231);
        TurnFormat.onNextTurn(13, 1, 231, 3);
        int ic1 = TurnFormat.formatRoundabout(13, 1, 231);
        assertEquals("plausible 3/231 keeps 107", 107, ic1);
        assertEquals("plausible 3/231 keeps dir 315", 315, TurnFormat.getRoundaboutDir());

        // ABRP entry-only raw 45 carrying stale 3/231 -> neutral 65
        env.setTime(23000L);
        env.rawManeuver(45, 3, 231);
        TurnFormat.onNextTurn(13, 3, 231, 3);
        int ic2 = TurnFormat.formatRoundabout(13, 3, 231);
        assertEquals("entry-only 45 ignores stale 3/231 -> 65", 65, ic2);
        System.out.println("PASS: ABRP roundabout and carryover replay.");
    }

    /**
     * Replays Google Maps roundabouts (35/4/315 -> 46 exit -> 35/1/180 -> right turn):
     * verifies every Maps roundabout icon, direction and memory retention.
     */
    private static void testReplayMapsRoundabouts() {
        VirtualEnv env = new VirtualEnv();
        env.init(10000L);
        env.status(1);

        // Maps 35, exit 4, angle 315 -> 104/225
        env.setTime(10000L);
        env.rawManeuver(35, 4, 315);
        TurnFormat.onNextTurn(13, 1, 315, 4);
        int ic1 = TurnFormat.formatRoundabout(13, 1, 315);
        assertEquals("Maps 4/315 icon 104", 104, ic1);
        assertEquals("Maps 4/315 dir 225", 225, TurnFormat.getRoundaboutDir());

        // Maps 46 (ROUNDABOUT_EXIT, -1/-1) -> preserves 104/225
        env.setTime(35000L);
        env.rawManeuver(46, -1, -1);
        TurnFormat.onNextTurn(13, 2, -1, -1);
        int ic2 = TurnFormat.formatRoundabout(13, 2, -1);
        assertEquals("Maps exit step keeps 104", 104, ic2);
        assertEquals("Maps exit step keeps dir 225", 225, TurnFormat.getRoundaboutDir());

        // Maps 35, exit 1, angle 180 -> 96/0
        env.setTime(47000L);
        env.rawManeuver(35, 1, 180);
        TurnFormat.onNextTurn(13, 1, 180, 1);
        int ic3 = TurnFormat.formatRoundabout(13, 1, 180);
        assertEquals("Maps 1/180 icon 96", 96, ic3);
        assertEquals("Maps 1/180 dir 0", 0, TurnFormat.getRoundaboutDir());

        // Maps right turn -> clears roundabout memory
        env.setTime(56000L);
        env.rawManeuver(8, -1, -1);
        TurnFormat.onNextTurn(4, 2, -1, -1);
        assertEquals("Turn clears roundabout memory", 0, TurnFormat.getRememberedRoundaboutIcon());
        System.out.println("PASS: Maps roundabouts replay.");
    }
}
