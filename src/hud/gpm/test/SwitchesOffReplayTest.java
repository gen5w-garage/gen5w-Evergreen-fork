import java.io.File;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * The drive replay's spans (DriveReplayTest's harness) with every persist.eg.* switch unset, as most
 * cars run. Our code then sends only what GPM sends:
 * - each turn frame is GPM's own for that update, unchanged, none dropped and none added (GPM's
 *   icon for the maneuver is the symbol fixes', TurnFormat.getAheadType and formatRoundabout), but
 *   GPM's empty frames before the first turn shown (the replay is within minutes of a start:
 *   TurnFormat.sendTBT);
 * - the HUD distance is GPM's own;
 * - nothing of ours sends a lane frame, a lane distance or a trap frame (the bar), though the
 *   replay still hands TurnFormat the car's trap frames.
 *
 *   java SwitchesOffReplayTest test/fixtures
 */
public class SwitchesOffReplayTest {

    private static int failures = 0;

    private static void check(String msg, boolean cond) {
        if (!cond) {
            System.err.println("FAIL: " + msg);
            failures++;
        }
    }

    private static String first(List<String> l) {
        return l.isEmpty() ? "" : " (first: " + l.get(0) + (l.size() > 1 ? ", and " + (l.size() - 1) + " more" : "") + ")";
    }

    public static void main(String[] args) throws Exception {
        // A North American unit, as the drives were recorded: GPM's start() gives TurnFormat
        // GPM's exit rule (the car navigation's exit cards)
        com.google.android.projection.sink.navigation.TurnFormat.setExitCards(164);
        File dir = new File(args.length > 0 ? args[0] : "test/fixtures");
        Map<String, DriveReplayTest.Section> sections = DriveReplayTest.load(new File(dir, "drive-replay.tsv"));
        File unitDir = new File(System.getProperty("java.io.tmpdir"), "switches-off-" + System.nanoTime());
        unitDir.mkdirs();
        System.out.println("Running SwitchesOffReplayTest...");
        int spans = 0, frames = 0;
        try {
            for (DriveReplayTest.Section s : sections.values()) {
                DriveReplayTest.Env env = DriveReplayTest.replay(s, unitDir, true);
                spans++;
                List<String> sent = new ArrayList<String>();
                int[] n = new int[5];
                for (Object[] send : env.sends) {
                    int k = (Integer) send[1];
                    n[k]++;
                    if (k == 0) sent.add((String) send[2]);
                }
                frames += sent.size();
                // GPM's empty frames (type 0) before its first turn aren't sent
                List<String> expect = new ArrayList<String>();
                boolean shown = false;
                for (String f : env.gpmFrames) {
                    if (!f.startsWith("0,")) shown = true;
                    if (shown) expect.add(f);
                }
                check(s.name + ": GPM's own frames were replayed", !env.gpmFrames.isEmpty());
                int same = 0;
                while (same < sent.size() && same < expect.size() && sent.get(same).equals(expect.get(same))) same++;
                check(s.name + ": the turn frames are GPM's own, in order (" + sent.size() + " sent, " + expect.size()
                        + " from GPM; first difference at " + same + ": "
                        + (same < sent.size() ? sent.get(same) : "-") + " for " + (same < expect.size() ? expect.get(same) : "-") + ")",
                        same == sent.size() && same == expect.size());
                check(s.name + ": no lane frame from our code (" + n[2] + ")", n[2] == 0);
                check(s.name + ": no lane distance (" + n[3] + ")", n[3] == 0);
                check(s.name + ": no trap frame (" + n[1] + ")", n[1] == 0);
                check(s.name + ": the HUD distance is GPM's own" + first(env.hudChanged), env.hudChanged.isEmpty());
                check(s.name + ": the car's unit file isn't written", !new File(unitDir, "car-speed-unit-ok").exists());
            }
        } finally {
            new File(unitDir, "car-speed-unit-ok").delete();
            unitDir.delete();
        }
        check("the spans were replayed", spans > 0);
        if (failures > 0) {
            System.err.println(failures + " check(s) failed");
            System.exit(1);
        }
        System.out.println("PASS: every switch unset, " + spans + " recorded drives: GPM's own " + frames
                + " turn frames and HUD distance, and no lanes, lane distance or bar of ours.");
    }
}
