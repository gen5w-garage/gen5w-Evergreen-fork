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
 *   replay still hands LaneLogger the phone's lanes and TurnFormat the car's trap frames, its
 *   junction frames and distances.
 * With the logger on (tbt_log) and every other switch unset: the log is written, and
 * the cluster gets exactly what it gets with every switch unset.
 * And with ar_hud on but the lane box off: no lane frame or lane distance, and the
 * same turn frames, bar and HUD distance as with the box on.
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

    private static List<String> ofKind(DriveReplayTest.Env env, int kind) {
        List<String> l = new ArrayList<String>();
        for (Object[] send : env.sends) if ((Integer) send[1] == kind) l.add(send[0] + " " + send[2]);
        return l;
    }

    private static String firstDiff(List<String> a, List<String> b) {
        int i = 0;
        while (i < a.size() && i < b.size() && a.get(i).equals(b.get(i))) i++;
        return i == a.size() && i == b.size() ? null
                : "at " + i + " of " + a.size() + "/" + b.size() + ": " + (i < a.size() ? a.get(i) : "-") + " vs " + (i < b.size() ? b.get(i) : "-");
    }

    private static void writeUnit(File dir) throws Exception {
        java.io.FileOutputStream o = new java.io.FileOutputStream(new File(dir, "car-speed-unit-ok"));
        o.write("kmh\n".getBytes("UTF-8"));
        o.close();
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
        int spans = 0, frames = 0, arSpans = 0, logSpans = 0;
        File logDir = new File(unitDir, "logs");
        com.google.android.projection.sink.navigation.LaneLogger.setLogDirForTest(logDir);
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

                // The loggers on, every other switch unset: the same sends of every kind
                List<List<String>> offSends = new ArrayList<List<String>>();
                for (int k = 0; k < 5; k++) offSends.add(ofKind(env, k));
                DriveReplayTest.Env logs = DriveReplayTest.replay(s, unitDir, true, false, true);
                String[] kinds = {"turn frames", "bar", "lane frames", "lane distance", "HUD distance"};
                for (int k = 0; k < 5; k++) {
                    String d = firstDiff(offSends.get(k), ofKind(logs, k));
                    check(s.name + ": loggers on, the same " + kinds[k] + " as with every switch unset" + (d == null ? "" : " (" + d + ")"), d == null);
                }
                check(s.name + ": loggers on, the car's unit file isn't written", !new File(unitDir, "car-speed-unit-ok").exists());
                logSpans++;

                // ar_hud on, the lane box off, against the box on (car_lanes); both with the car's
                // speed unit trusted from the start, as ClusterBudgetTest
                // (taken before the next replay, whose start clears the bar on this one's cluster)
                writeUnit(unitDir);
                DriveReplayTest.Env box = DriveReplayTest.replay(s, unitDir, false, false);
                List<List<String>> boxSends = new ArrayList<List<String>>();
                for (int k = 0; k < 5; k++) boxSends.add(ofKind(box, k));
                writeUnit(unitDir);
                DriveReplayTest.Env ar = DriveReplayTest.replay(s, unitDir, false, true);
                check(s.name + ": with the box, lane frames (so the checks below compare something)", !boxSends.get(2).isEmpty());
                check(s.name + ": ar_hud only, no lane frame (" + ofKind(ar, 2).size() + ")", ofKind(ar, 2).isEmpty());
                check(s.name + ": ar_hud only, no lane distance (" + ofKind(ar, 3).size() + ")", ofKind(ar, 3).isEmpty());
                String[] names = {"turn frames", "bar", "", "", "HUD distance"};
                for (int k : new int[]{0, 1, 4}) {
                    String d = firstDiff(boxSends.get(k), ofKind(ar, k));
                    check(s.name + ": ar_hud only, the same " + names[k] + " as with the box" + (d == null ? "" : " (" + d + ")"), d == null);
                }
                arSpans++;
                new File(unitDir, "car-speed-unit-ok").delete();
            }
            // The log was written (so the comparison above had the loggers running); the writer is
            // a thread, so it gets a moment
            File log = null;
            for (int i = 0; i < 50; i++) {
                File[] fs = logDir.listFiles();
                if (fs != null) for (File f : fs) if (f.length() > 0) log = f;
                if (log != null) break;
                Thread.sleep(100);
            }
            check("loggers on: a log was written", log != null);
        } finally {
            com.google.android.projection.sink.navigation.LaneLogger.setLogDirForTest(null);
            File[] fs = logDir.listFiles();
            if (fs != null) for (File f : fs) f.delete();
            logDir.delete();
            new File(unitDir, "car-speed-unit-ok").delete();
            unitDir.delete();
        }
        check("the spans were replayed", spans > 0);
        if (failures > 0) {
            System.err.println(failures + " check(s) failed");
            System.exit(1);
        }
        System.out.println("PASS: every switch unset, " + spans + " recorded drives: GPM's own " + frames
                + " turn frames and HUD distance, and no lanes, lane distance or bar of ours; the loggers on, "
                + logSpans + " drives the same; ar_hud alone, "
                + arSpans + " drives as with the lane box, without its lanes and distance.");
    }
}
