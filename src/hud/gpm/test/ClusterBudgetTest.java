import java.io.File;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * The cluster message budget: every send to the cluster through the drive replay's spans
 * (DriveReplayTest's harness), by kind, per minute of replayed time, against the build before the
 * lane box sequence (BASELINE, measured with this harness on that build's sources). A kind may
 * send at most 10 % plus 2 a minute more than it did, but for the ceilings in CEILINGS, which the
 * lane box sequence needs. And no kind sends the same thing twice in a row but for the resends
 * named in keepAlive().
 *
 *   java ClusterBudgetTest test/fixtures [--measure]   (--measure: print the counts, check nothing)
 */
public class ClusterBudgetTest {

    /** The kinds of send our code makes (GPM's own CrossroadName, turn list and TBTSubInfo aren't in its path). */
    static final String[] KINDS = {"updateTBTInfo", "updateTBTTrapInfoNew", "updateLaneInfo", "updateRemainDis", "updateTBTSubInfo2C"};

    /** Each span's sends with the build before the lane box sequence, by kind (KINDS' order). */
    static final Map<String, int[]> BASELINE = new LinkedHashMap<String, int[]>();
    static {
        BASELINE.put("maps-exit-right", new int[]{184, 112, 7, 61, 57});
        BASELINE.put("maps-exit-left", new int[]{229, 138, 4, 52, 70});
        BASELINE.put("abrp-fork-left", new int[]{79, 104, 17, 95, 59});
        BASELINE.put("abrp-turn-left", new int[]{63, 79, 13, 82, 35});
        BASELINE.put("abrp-junctions-before-turn", new int[]{40, 51, 5, 34, 20});
        BASELINE.put("abrp-double-fork", new int[]{89, 120, 11, 45, 70});
        BASELINE.put("abrp-turn-right", new int[]{60, 99, 3, 13, 47});
        BASELINE.put("maps-fork-right", new int[]{114, 182, 6, 41, 82});
        BASELINE.put("maps-exit-left-junctions", new int[]{223, 270, 2, 59, 59});
        BASELINE.put("maps-exit-right-far", new int[]{267, 176, 11, 124, 92});
    }

    /**
     * Kinds the lane box sequence and the full bar send more of, with their own ceiling a minute in
     * every span (-1: the 10 % + 2 rule):
     * - updateTBTTrapInfoNew, 120: the bar now empties over the distance at its display's start
     *   (as little as 30 m) instead of a fixed 457 m or 1.77 km, so its 1 % steps, each a trap
     *   frame and at most one a smooth tick, come faster near a turn; measured at most 100 a minute
     *   (the build before: 72);
     * - updateRemainDis, 45: each car junction on the way shows its own distance counting down in
     *   the car's 50 ft steps (about 18 for a junction from 900 ft) and the box blanks after it;
     *   measured at most 38 a minute (the build before: 38).
     */
    static final double[] CEILINGS = {-1, 120, -1, 45, -1};

    /**
     * A span's own ceiling for a kind, over CEILINGS and the rule (-1: none):
     * - abrp-turn-right, updateTBTInfo 60: an app that counts to its own turn point has no
     *   stop-line offset, so in this short span (1.4 minutes, mostly the last 1000 ft of turns)
     *   its last 100 ft count down in the car's steps (50, 40, 30, 20, 10 ft) instead of standing
     *   at 10 ft; measured 55 a minute (with the stop-line offset: 49; the build before: 44),
     *   about what an exact app's spans send (up to 53).
     */
    static final Map<String, double[]> SPAN_CEILINGS = new LinkedHashMap<String, double[]>();
    static {
        SPAN_CEILINGS.put("abrp-turn-right", new double[]{60, -1, -1, -1, -1});
    }

    private static int failures = 0;

    private static void check(String msg, boolean cond) {
        if (!cond) {
            System.err.println("FAIL: " + msg);
            failures++;
        }
    }

    /**
     * The same send of a kind again on purpose (else a repeat is a failure):
     * - updateTBTInfo: an unchanged turn frame at most once a second (TurnFormat.sendTBT keeps the
     *   cluster's frame fresh as GPM's own updates do);
     * - updateTBTTrapInfoNew: an unchanged bar after TRAP_REFRESH_MS, or at once after the car
     *   navigation's own trap frame, which resets the bar (TurnFormat.onCarTrap);
     * - any kind across the end of guidance, which resets what was sent (the box and the lanes are
     *   blanked after it, as GPM's own blank may have gone in between).
     */
    static String keepAlive(int kind, long prevT, long t, DriveReplayTest.Env env) {
        for (long end : env.guidanceEnds) if (end >= prevT && end <= t) return "the end of guidance";
        if (kind == 0 && t - prevT >= 1000) return "an unchanged frame once a second";
        if (kind == 1 && (t - prevT >= 2000 || env.carTraps.contains(t))) return "the bar after 2 s or the car's own trap frame";
        return null;
    }

    public static void main(String[] args) throws Exception {
        // A North American unit, as the drives were recorded: GPM's start() gives TurnFormat
        // GPM's exit rule (the car navigation's exit cards)
        com.google.android.projection.sink.navigation.TurnFormat.setExitCards(164);
        // The lane box is behind its switch (aa_lanes); these tests are about it
        com.google.android.projection.sink.navigation.LaneLogger.setLaneBoxForTest(Boolean.TRUE);
        File dir = new File(args.length > 0 ? args[0] : "test/fixtures");
        boolean measure = args.length > 1 && "--measure".equals(args[1]);
        Map<String, DriveReplayTest.Section> sections = DriveReplayTest.load(new File(dir, "drive-replay.tsv"));
        File unitDir = new File(System.getProperty("java.io.tmpdir"), "cluster-budget-" + System.nanoTime());
        unitDir.mkdirs();
        java.io.FileOutputStream o = new java.io.FileOutputStream(new File(unitDir, "car-speed-unit-ok"));
        o.write("kmh\n".getBytes("UTF-8"));
        o.close();
        System.out.println("Running ClusterBudgetTest...");
        StringBuilder table = new StringBuilder("  span: minutes; per kind, sends a minute now (before)\n");
        int[] tot = new int[KINDS.length], totBase = new int[KINDS.length];
        Map<String, Integer> resends = new LinkedHashMap<String, Integer>();
        double totMin = 0;
        try {
            for (DriveReplayTest.Section s : sections.values()) {
                DriveReplayTest.Env env = DriveReplayTest.replay(s, unitDir);
                long end = s.evs.isEmpty() ? 0 : s.evs.get(s.evs.size() - 1).t + 3000L;
                double min = end / 60000.0;
                totMin += min;
                int[] n = new int[KINDS.length];
                Object[][] last = new Object[KINDS.length][];
                List<String> dups = new ArrayList<String>();
                for (Object[] send : env.sends) {
                    int k = (Integer) send[1];
                    n[k]++;
                    Object[] prev = last[k];
                    if (prev != null && prev[2].equals(send[2])) {
                        String why = keepAlive(k, (Long) prev[0], (Long) send[0], env);
                        if (why == null) dups.add(KINDS[k] + " " + send[2] + " at " + send[0] + " ms");
                        else resends.put(KINDS[k] + ": " + why, resends.containsKey(KINDS[k] + ": " + why) ? resends.get(KINDS[k] + ": " + why) + 1 : 1);
                    }
                    last[k] = send;
                }
                int[] base = BASELINE.get(s.name);
                table.append("  ").append(s.name).append(": ").append(String.format("%.2f", min));
                for (int k = 0; k < KINDS.length; k++) {
                    tot[k] += n[k];
                    if (base != null) totBase[k] += base[k];
                    double now = n[k] / min, before = base == null ? -1 : base[k] / min;
                    table.append("; ").append(KINDS[k]).append(String.format(" %.1f (%.1f)", now, before));
                    if (measure) continue;
                    check(s.name + ": " + KINDS[k] + " has a baseline", base != null);
                    if (base == null) continue;
                    double[] own = SPAN_CEILINGS.get(s.name);
                    double limit = own != null && own[k] >= 0 ? own[k] : CEILINGS[k] >= 0 ? CEILINGS[k] : before * 1.10 + 2.0;
                    check(String.format("%s: %s %.1f a minute, at most %.1f (before %.1f)", s.name, KINDS[k], now, limit, before), now <= limit);
                }
                table.append("\n");
                if (measure) {
                    StringBuilder b = new StringBuilder("        BASELINE.put(\"" + s.name + "\", new int[]{");
                    for (int k = 0; k < KINDS.length; k++) b.append(k > 0 ? ", " : "").append(n[k]);
                    System.out.println(b.append("});"));
                    for (String d : dups) System.out.println("    repeat: " + s.name + " " + d);
                } else {
                    check(s.name + ": no kind sends the same thing twice in a row " + (dups.size() > 3 ? dups.subList(0, 3) + "..." : dups), dups.isEmpty());
                }
            }
        } finally {
            new File(unitDir, "car-speed-unit-ok").delete();
            unitDir.delete();
        }
        table.append("  all spans: ").append(String.format("%.2f", totMin));
        for (int k = 0; k < KINDS.length; k++) {
            table.append("; ").append(KINDS[k]).append(String.format(" %.1f (%.1f)", tot[k] / totMin, totBase[k] / totMin));
        }
        System.out.println(table);
        System.out.println("  repeated sends on purpose: " + resends);
        if (failures > 0) {
            System.err.println(failures + " check(s) failed");
            System.exit(1);
        }
        System.out.println(measure ? "measured." : "PASS: ClusterBudgetTest.");
    }
}
