import android.os.Handler;
import android.os.Message;
import android.os.SystemProperties;
import com.google.android.projection.sink.navigation.LaneLogger;
import com.google.android.projection.sink.navigation.TurnFormat;
import com.hkmc.cluster.NavigationCluster;
import java.io.BufferedReader;
import java.io.File;
import java.io.FileOutputStream;
import java.io.FileReader;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.PriorityQueue;

/**
 * Recorded drives (test/fixtures/drive-replay.tsv) replayed through TurnFormat and LaneLogger in
 * virtual time: each recorded callback at its recorded time, GPM's cluster handler as a virtual
 * queue, and GPM's own turn frame (updateTBTInfo after each maneuver and distance) as GPM makes it.
 * Every turn frame and trap frame the cluster gets is kept and
 * checked:
 * - a turn's display starts as soon as it is inside its window (no flat card there, whatever car
 *   junction is ahead) and doesn't go back to the flat card for that maneuver;
 * - the bar (the trap frame's, which the cluster fills, and the turn frame's tenths) is full at
 *   each display start more than 30 m from the turn and never rises after it while the distance
 *   doesn't;
 * - a countdown that starts again for the same maneuver doesn't flash the flat card for a frame.
 * Each section's numbers (recorded and replayed) are printed before they are checked.
 */
public class DriveReplayTest {

    private static int failures = 0;

    private static void check(String msg, boolean cond) {
        if (!cond) {
            System.err.println("FAIL: " + msg);
            failures++;
        }
    }

    static final class Ev {
        final long t;
        final String kind;
        final String[] f;

        Ev(long t, String kind, String[] f) {
            this.t = t;
            this.kind = kind;
            this.f = f;
        }

        int i(int k) {
            return Integer.parseInt(f[k]);
        }
    }

    static final class Section {
        final String name;
        final List<Ev> evs = new ArrayList<Ev>();

        Section(String name) {
            this.name = name;
        }
    }

    /** A turn frame the cluster got: when, the maneuver it was for, what, and the state behind it. */
    static final class Frame {
        long t;
        int man, event, side, type, sideStreet, scale, googleM, bar, barErr;
        float dir, dist;
    }

    /** A trap frame the cluster got (it fills the blue bar from it). */
    static final class Trap {
        long t;
        int man, bar, googleM;
    }

    static final class Env {
        long now;
        long seq;
        final PriorityQueue<long[]> q = new PriorityQueue<long[]>(16, new Comparator<long[]>() {
            @Override
            public int compare(long[] a, long[] b) {
                if (a[0] != b[0]) return a[0] < b[0] ? -1 : 1;
                return a[1] < b[1] ? -1 : (a[1] > b[1] ? 1 : 0);
            }
        });
        final Map<Long, Runnable> tasks = new HashMap<Long, Runnable>();

        int event = -1, side = -1, angle = -1;
        int gpmType = 0;
        float gpmDir = 0.0f;
        int lastDisplay = 0, lastUnit = 0, lastMeters = -1;
        /** The maneuver as TurnFormat starts one afresh: a new event, side or angle, or a distance jump. */
        int man = 0;

        final List<Frame> frames = new ArrayList<Frame>();
        /** Every persist.eg.* switch unset (SwitchesOffReplayTest); else the switches the series is driven with. */
        boolean switchesOff = false;
        /** With switchesOff: GPM's own turn frame at each dispatch, as GPM would send it, and where the HUD distance differed from GPM's. */
        final List<String> gpmFrames = new ArrayList<String>();
        final List<String> hudChanged = new ArrayList<String>();
        /** Every send to the cluster, in order: {time, kind (see SEND_KINDS), payload}; and when guidance ended and car trap frames came. */
        final List<Object[]> sends = new ArrayList<Object[]>();
        final List<Long> guidanceEnds = new ArrayList<Long>();
        final List<Long> carTraps = new ArrayList<Long>();
        final List<Trap> traps = new ArrayList<Trap>();
        final List<int[]> recorded = new ArrayList<int[]>();

        final Handler handler = new Handler() {
            @Override
            public boolean post(Runnable r) {
                return postDelayed(r, 0L);
            }

            @Override
            public boolean postDelayed(Runnable r, long delayMillis) {
                if (r == null) return false;
                long id = seq++;
                q.add(new long[]{now + Math.max(0L, delayMillis), id});
                tasks.put(id, r);
                return true;
            }

            @Override
            public void removeCallbacks(Runnable r) {
                List<Long> drop = new ArrayList<Long>();
                for (Map.Entry<Long, Runnable> e : tasks.entrySet()) {
                    if (e.getValue() == r) drop.add(e.getKey());
                }
                for (Long id : drop) tasks.remove(id);
            }

            @Override
            public boolean sendMessage(Message m) {
                if (m != null && m.what == 3) {
                    return post(new Runnable() {
                        @Override public void run() { dispatch(); }
                    });
                }
                return true;
            }
        };

        final NavigationCluster cluster = new NavigationCluster() {
            @Override
            public void updateTBTInfo(int displayType, int sideStreet, float direction, float distance,
                    int distanceErr, int combiSideStreet, int scale, int barGraphLevel, int barGraphLevelErr) {
                sends.add(new Object[]{now, 0, displayType + "," + sideStreet + "," + direction + "," + distance + "," + distanceErr
                        + "," + combiSideStreet + "," + scale + "," + barGraphLevel + "," + barGraphLevelErr});
                Frame f = new Frame();
                f.t = now;
                f.man = man;
                f.event = event;
                f.side = side;
                f.type = displayType;
                f.sideStreet = sideStreet;
                f.dir = direction;
                f.dist = distance;
                f.scale = scale;
                f.googleM = lastMeters;
                f.bar = barGraphLevel;
                f.barErr = barGraphLevelErr;
                frames.add(f);
            }

            @Override
            public void updateTBTTrapInfoNew(NavigationCluster.NaviTbtTrapInfo info) {
                sends.add(new Object[]{now, 1, info.barGraphLevel + "," + info.speedLimit + "," + info.speedLimitUnit + "," + info.fixedSpeed});
                Trap tr = new Trap();
                tr.t = now;
                tr.man = man;
                tr.bar = info.barGraphLevel;
                tr.googleM = lastMeters;
                traps.add(tr);
            }

            @Override
            public void updateLaneInfo(byte[] laneInfo) {
                sends.add(new Object[]{now, 2, laneInfo == null ? "null" : hex(laneInfo, laneInfo.length)});
            }

            @Override
            public void updateRemainDis(int remainedDistance, int scaleUnit, int underDecimal, int tg) {
                sends.add(new Object[]{now, 3, remainedDistance + "," + scaleUnit + "," + underDecimal + "," + tg});
            }

            @Override
            public void updateTBTSubInfo2C(int d1, int t1, int u1, int d2, int t2, int u2, int d3, int t3, int u3) {
                sends.add(new Object[]{now, 4, d1 + "," + t1 + "," + u1 + "," + d2 + "," + t2 + "," + u2 + "," + d3 + "," + t3 + "," + u3});
            }
        };

        void init(File unitDir) {
            setTime(0L);
            SystemProperties.clearForTest();
            if (switchesOff) {
                SystemProperties.setForTest("eg.car.dist_unit", "mi");
                LaneLogger.resetSwitchCachesForTest();
                LaneLogger.setNightForTest(-1);
                TurnFormat.setSpeedUnitDirForTest(unitDir);
                TurnFormat.resetFlagCachesForTest();
                TurnFormat.onStatus(0);
                TurnFormat.resetTrapForTest();
                TurnFormat.resetTurnShownForTest();
                LaneLogger.resetLaneDedupe();
                TurnFormat.setSmoothHandlerForTest(handler, cluster);
                carTrap();
                return;
            }
            SystemProperties.setForTest("persist.eg.ar_hud", "1");
            SystemProperties.setForTest("eg.car.dist_unit", "mi");
            LaneLogger.resetSwitchCachesForTest();
            LaneLogger.setNightForTest(-1);
            TurnFormat.setSpeedUnitDirForTest(unitDir);
            TurnFormat.resetFlagCachesForTest();
            TurnFormat.setArHudFlagForTest(true);
            TurnFormat.setArSmoothFlagForTest(true);
            TurnFormat.onStatus(0);
            TurnFormat.resetTrapForTest();
            TurnFormat.resetTurnShownForTest();
            LaneLogger.resetLaneDedupe();
            TurnFormat.setSmoothHandlerForTest(handler, cluster);
            carTrap();
        }

        /** The car navigation repeats its latest trap frame every 5 s while a phone guides. */
        void carTrap() {
            carTraps.add(now);
            TurnFormat.onCarTrap(new int[]{0, 0, 3, 0, 0, 0, 0, 0, 25, 0, 1, 2, 9, 0, 0, 0, 0, 0, 0, 0, 2, 0});
            handler.postDelayed(new Runnable() {
                @Override public void run() { carTrap(); }
            }, 5000L);
        }

        void setTime(long t) {
            now = t;
            TurnFormat.setMockNowForTest(t);
            LaneLogger.setMockNowForTest(t);
        }

        void advanceTo(long until) {
            while (!q.isEmpty() && q.peek()[0] <= until) {
                long[] item = q.poll();
                Runnable r = tasks.remove(item[1]);
                if (r == null) continue;
                setTime(item[0]);
                r.run();
            }
            setTime(until);
        }

        void post() {
            handler.post(new Runnable() {
                @Override public void run() { dispatch(); }
            });
        }

        /** GPM's updateTBTInfo: its own frame for the maneuver, through TurnFormat, then the HUD distance. */
        void dispatch() {
            if (TurnFormat.isRecalculatingShown()) return;
            int scale = scaleOf(lastUnit);
            float fb = lastDisplay / 1000.0f;
            if (switchesOff) gpmFrames.add(gpmType + ",65535," + gpmDir + "," + fb + ",0,0," + scale + ",0,0");
            TurnFormat.formatTBT(gpmType, 65535, gpmDir, fb, 0, 0, scale, 0, 0);
            TurnFormat.sendTBT(cluster, TurnFormat.getTbtDisplayType(), TurnFormat.getTbtSideStreet(),
                    TurnFormat.getTbtDirection(), TurnFormat.getTbtDistance(), 0, TurnFormat.getTbtCombi(),
                    TurnFormat.getTbtScale(), TurnFormat.getTbtBar(), TurnFormat.getTbtBarErr());
            if (!TurnFormat.isHeld()) {
                float[] hd = TurnFormat.shownDisplay(fb, scale);
                if (switchesOff && (hd[0] != fb || (int) hd[1] != scale)) hudChanged.add(fb + "/" + scale + " -> " + hd[0] + "/" + hd[1] + " at " + now);
                LaneLogger.sendHudDistIfChanged(cluster, hd[0], (int) hd[1]);
            }
        }

        void apply(Ev e) {
            advanceTo(e.t);
            if ("turn".equals(e.kind)) {
                int ev = e.i(0), sd = e.i(1), ang = e.i(2), num = e.i(3);
                if (ev != event || sd != side || ang != angle) {
                    man++;
                    lastMeters = -1;
                }
                event = ev;
                side = sd;
                angle = ang;
                TurnFormat.onNextTurn(ev, sd, ang, num);
                if (ev == 11 || ev == 12 || ev == 13) {
                    gpmType = TurnFormat.formatRoundabout(ev, sd, ang);
                    gpmDir = TurnFormat.getRoundaboutDir();
                } else {
                    gpmType = TurnFormat.getAheadType(ev, sd, ang, num);
                    gpmDir = gpmDirection(ev, sd);
                }
                post();
            } else if ("nav".equals(e.kind)) {
                TurnFormat.onRawManeuver(e.i(0), e.i(1), e.i(2), e.f.length > 3 && "1".equals(e.f[3]));
            } else if ("dist".equals(e.kind)) {
                int m = e.i(0);
                if (lastMeters >= 0 && m > lastMeters + 40) man++;
                lastMeters = m;
                lastDisplay = e.i(1);
                lastUnit = e.i(2);
                TurnFormat.onNextTurnDistance(m, lastDisplay, lastUnit);
                post();
            } else if ("speed".equals(e.kind)) {
                TurnFormat.onVehicleSpeed(e.i(0), e.i(1) == 1);
            } else if ("night".equals(e.kind)) {
                LaneLogger.setNightForTest(e.i(0));
            } else if ("status".equals(e.kind)) {
                int st = e.i(0);
                TurnFormat.onStatus(st);
                TurnFormat.handleStatusReroute(handler, cluster, null, st);
                if (st != 1 && st != 3) {
                    guidanceEnds.add(now);
                    // GPM's releaseGuidance
                    LaneLogger.resetLaneDedupe();
                    TurnFormat.resetRoundabout();
                    TurnFormat.cancelSmooth();
                    TurnFormat.clearTrap(cluster);
                    event = side = angle = -1;
                    lastMeters = -1;
                    man++;
                }
            } else if ("rec".equals(e.kind)) {
                recorded.add(new int[]{(int) e.t, e.i(0)});
            }
        }
    }

    /** GPM's direction for its own card (the replay's flat cards; inside the window TurnFormat sets its own). */
    static float gpmDirection(int event, int side) {
        boolean r = side == 2, l = side == 1;
        switch (event) {
            case 7: case 8: return r ? 30.0f : l ? 330.0f : 0.0f;
            case 3: return r ? 45.0f : l ? 315.0f : 0.0f;
            case 4: case 2: return r ? 90.0f : l ? 270.0f : 0.0f;
            case 5: return r ? 135.0f : l ? 225.0f : 0.0f;
            default: return 0.0f;
        }
    }

    /** AA's display units: 1 m, 2/3 km, 4/5 mi, 6 ft, 7 yd; GPM's scale 0 m, 1 km, 2 mi, 3 ft, 4 yd. */
    static int scaleOf(int unit) {
        switch (unit) {
            case 2: case 3: return 1;
            case 4: case 5: return 2;
            case 6: return 3;
            case 7: return 4;
            default: return 0;
        }
    }

    static Map<String, Section> load(File f) throws Exception {
        Map<String, Section> out = new LinkedHashMap<String, Section>();
        BufferedReader r = new BufferedReader(new FileReader(f));
        try {
            Section cur = null;
            String line;
            while ((line = r.readLine()) != null) {
                if (line.length() == 0 || line.startsWith("#")) continue;
                String[] p = line.split(" ");
                if ("section".equals(p[0])) {
                    cur = new Section(p[1]);
                    out.put(cur.name, cur);
                    continue;
                }
                String[] fields = new String[p.length - 2];
                System.arraycopy(p, 2, fields, 0, fields.length);
                cur.evs.add(new Ev(Long.parseLong(p[0]), p[1], fields));
            }
        } finally {
            r.close();
        }
        return out;
    }

    static Env replay(Section s, File unitDir) {
        return replay(s, unitDir, false);
    }

    static Env replay(Section s, File unitDir, boolean switchesOff) {
        Env env = new Env();
        env.switchesOff = switchesOff;
        env.init(unitDir);
        for (Ev e : s.evs) env.apply(e);
        long end = s.evs.isEmpty() ? 0 : s.evs.get(s.evs.size() - 1).t;
        env.advanceTo(end + 3000L);
        TurnFormat.setMockNowForTest(null);
        LaneLogger.setMockNowForTest(null);
        return env;
    }

    static boolean inWindowCode(int type) {
        return type > 0 && type < 64 && type != 10;
    }

    /**
     * In-window code -> flat card -> in-window code within one maneuver (as TurnFormat starts one
     * afresh). For the recorded frames the maneuver is taken from the fixture's own callbacks.
     */
    static int flips(List<Frame> frames) {
        int n = 0, man = Integer.MIN_VALUE;
        boolean shown = false, flat = false;
        for (Frame f : frames) {
            if (f.man != man) {
                man = f.man;
                shown = false;
                flat = false;
            }
            if (inWindowCode(f.type)) {
                if (shown && flat) n++;
                shown = true;
                flat = false;
            } else if (f.type >= 64 && shown) {
                flat = true;
            }
        }
        return n;
    }

    /** The recorded frames as Frames, each tagged with the maneuver the fixture's callbacks were in then. */
    static List<Frame> recordedFrames(Section s) {
        List<Frame> out = new ArrayList<Frame>();
        int event = -1, side = -1, angle = -1, meters = -1, man = 0;
        for (Ev e : s.evs) {
            if ("turn".equals(e.kind)) {
                if (e.i(0) != event || e.i(1) != side || e.i(2) != angle) {
                    man++;
                    meters = -1;
                }
                event = e.i(0);
                side = e.i(1);
                angle = e.i(2);
            } else if ("dist".equals(e.kind)) {
                if (meters >= 0 && e.i(0) > meters + 40) man++;
                meters = e.i(0);
            } else if ("status".equals(e.kind) && e.i(0) != 1 && e.i(0) != 3) {
                man++;
            } else if ("rec".equals(e.kind)) {
                Frame f = new Frame();
                f.t = e.t;
                f.man = man;
                f.event = event;
                f.side = side;
                f.type = e.i(0);
                out.add(f);
            }
        }
        return out;
    }

    /**
     * A flat card between two frames of the same in-window code for the same event and side within
     * windowMs, whatever starts the maneuver again in between (a countdown starting over).
     */
    static int blips(List<Frame> frames, long windowMs) {
        int n = 0;
        for (int i = 0; i < frames.size(); i++) {
            Frame a = frames.get(i);
            if (!inWindowCode(a.type)) continue;
            int j = i + 1;
            boolean flat = false;
            while (j < frames.size() && frames.get(j).type >= 64 && frames.get(j).t - a.t <= windowMs) {
                flat = true;
                j++;
            }
            if (flat && j < frames.size()) {
                Frame b = frames.get(j);
                if (b.type == a.type && b.event == a.event && b.side == a.side && b.t - a.t <= windowMs) n++;
            }
        }
        return n;
    }

    static int firstIndex(List<Frame> frames, int man, int type) {
        for (int i = 0; i < frames.size(); i++) {
            if (frames.get(i).man == man && frames.get(i).type == type) return i;
        }
        return -1;
    }

    /** The maneuver id of the first frame with this code, or -1. */
    static int manOf(List<Frame> frames, int type) {
        for (Frame f : frames) if (f.type == type) return f.man;
        return -1;
    }

    public static void main(String[] args) throws Exception {
        // A North American unit, as the drives were recorded: GPM's start() gives TurnFormat
        // GPM's exit rule (the car navigation's exit cards)
        TurnFormat.setExitCards(164);
        File dir = new File(args.length > 0 ? args[0] : "test/fixtures");
        Map<String, Section> sections = load(new File(dir, "drive-replay.tsv"));
        File unitDir = new File(System.getProperty("java.io.tmpdir"), "drive-replay-" + System.nanoTime());
        unitDir.mkdirs();
        FileOutputStream o = new FileOutputStream(new File(unitDir, "car-speed-unit-ok"));
        o.write("kmh\n".getBytes("UTF-8"));
        o.close();
        try {
            System.out.println("Running DriveReplayTest...");
            Map<String, Env> envs = new LinkedHashMap<String, Env>();
            for (Section s : sections.values()) {
                Env env = replay(s, unitDir);
                envs.put(s.name, env);
                printSends(s.name, env.sends);
                List<Frame> rec = recordedFrames(s);
                System.out.println("  " + s.name + ": " + s.evs.size() + " callbacks; in-window -> flat -> in-window within a maneuver: recorded "
                        + flips(rec) + ", replayed " + flips(env.frames) + "; a flat card between two frames of the same 3D view (15 s): recorded "
                        + blips(rec, 15000L) + ", replayed " + blips(env.frames, 15000L));
            }
            for (Map.Entry<String, Env> e : envs.entrySet()) checkNoFlips(e.getKey(), e.getValue());
            Measures total = new Measures();
            for (Map.Entry<String, Env> e : envs.entrySet()) {
                Measures m = measure(e.getKey(), e.getValue());
                add(total, m);
            }
            print("all sections", total);
            check("no flat card inside the window (" + total.flatInWindow + ")", total.flatInWindow == 0);
            check("the bar full at each display start more than 30 m from the turn (" + total.startsLowFar + " not)",
                    total.startsLowFar == 0 && total.starts > 0);
            check("the bar never rises after a start while the distance doesn't (" + (total.barRises - total.barRisesUp) + ")",
                    total.barRises == total.barRisesUp);
            checkExit(sections.get("maps-exit-right"), envs.get("maps-exit-right"), 8, 2, 17, 164);
            checkCountdownStartsOver(envs.get("abrp-double-fork"));
        } finally {
            new File(unitDir, "car-speed-unit-ok").delete();
            unitDir.delete();
        }
        if (failures > 0) {
            System.err.println(failures + " check(s) failed");
            System.exit(1);
        }
        System.out.println("PASS: DriveReplayTest.");
    }

    /**
     * Every send the cluster got in a section, as a count and a digest, so a change can show which
     * sections it leaves exactly as they were; with -Dreplay.dump=DIR, also each send, one a line,
     * in DIR/<section>.tsv (time, kind: 0 turn, 1 trap, 2 lanes, 3 lane box distance, 4 HUD list).
     */
    static void printSends(String name, List<Object[]> sends) throws Exception {
        java.security.MessageDigest md = java.security.MessageDigest.getInstance("SHA-1");
        StringBuilder all = new StringBuilder();
        for (Object[] x : sends) all.append(x[0]).append('\t').append(x[1]).append('\t').append(x[2]).append('\n');
        byte[] h = md.digest(all.toString().getBytes("UTF-8"));
        System.out.println("  " + name + ": " + sends.size() + " cluster sends, digest " + hex(h, 6));
        String dump = System.getProperty("replay.dump");
        if (dump != null) {
            File d = new File(dump);
            d.mkdirs();
            FileOutputStream o = new FileOutputStream(new File(d, name + ".tsv"));
            o.write(all.toString().getBytes("UTF-8"));
            o.close();
        }
    }

    /** What the replay measures in a section; printed before it's checked. */
    static final class Measures {
        int flatInWindow, starts, startsFull, startsTrapFull, startsNear, startsLowFar, barRises, barRisesUp;
        final List<String> lowStarts = new ArrayList<String>();
    }

    /** The window a maneuver's display starts in, as far as the replay can tell (exits and forks 1.1 mi, else 0.3 mi). */
    static int windowOf(int event) {
        return event == 8 || event == 9 ? 1770 : 483;
    }

    static Measures measure(String name, Env env) {
        Measures m = new Measures();
        // The flat card inside the window, for maneuvers whose display shows a 3D view there
        java.util.Set<Integer> threeD = new java.util.HashSet<Integer>();
        for (Frame f : env.frames) if (inWindowCode(f.type) && f.event != 19) threeD.add(f.man);
        for (Frame f : env.frames) {
            if (threeD.contains(f.man) && f.type >= 64 && f.event != 19 && f.googleM >= 0
                    && f.googleM <= windowOf(f.event) - 30) m.flatInWindow++;
        }
        // The bar at each display start, and whether it falls from there
        int man = Integer.MIN_VALUE;
        Frame start = null;
        int lastTrap = -1, lastM = -1;
        int ti = 0;
        for (Frame f : env.frames) {
            if (f.man != man) {
                man = f.man;
                start = null;
            }
            if (start != null || !inWindowCode(f.type) || f.barErr != 0 || f.event == 19) continue;
            start = f;
            m.starts++;
            int trap = -1;
            for (Trap tr : env.traps) {
                if (tr.t >= f.t && tr.man == f.man) {
                    trap = tr.bar;
                    break;
                }
            }
            // Within the 30 m floor of the bar's span (street turns and ramps count from the stop line, 28 m short)
            boolean near = f.googleM >= 0 && f.googleM < 30 + (f.event >= 3 && f.event <= 7 ? 28 : 0);
            if (near) m.startsNear++;
            if (f.bar == 100) m.startsFull++;
            if (trap == 100) m.startsTrapFull++;
            if ((f.bar != 100 || trap != 100) && m.lowStarts.size() < 12) {
                m.lowStarts.add(f.bar + "/" + trap + "@" + f.googleM);
            }
            if (!near && (f.bar != 100 || trap != 100)) m.startsLowFar++;
        }
        java.util.Map<Integer, Long> startT = new java.util.HashMap<Integer, Long>();
        man = Integer.MIN_VALUE;
        for (Frame f : env.frames) {
            if (inWindowCode(f.type) && f.barErr == 0 && f.event != 19 && !startT.containsKey(f.man)) startT.put(f.man, f.t);
        }
        man = Integer.MIN_VALUE;
        for (Trap tr : env.traps) {
            Long st = startT.get(tr.man);
            if (tr.man != man) {
                man = tr.man;
                lastTrap = -1;
                lastM = -1;
            }
            if (st == null || tr.t < st || tr.bar <= 0) continue;
            if (lastTrap >= 0 && tr.bar > lastTrap) {
                m.barRises++;
                if (lastM >= 0 && tr.googleM > lastM) m.barRisesUp++;
            }
            lastTrap = tr.bar;
            lastM = tr.googleM;
        }
        System.out.println("  " + name + ": flat cards inside the window " + m.flatInWindow
                + "; display starts " + m.starts + ", bar full at start " + m.startsFull + " (trap " + m.startsTrapFull
                + ", near the turn " + m.startsNear + ") " + m.lowStarts + ", bar rises " + m.barRises + " (distance up " + m.barRisesUp + ")");
        return m;
    }

    static void add(Measures t, Measures m) {
        t.flatInWindow += m.flatInWindow; t.starts += m.starts; t.startsFull += m.startsFull; t.startsTrapFull += m.startsTrapFull;
        t.startsNear += m.startsNear; t.startsLowFar += m.startsLowFar; t.barRises += m.barRises; t.barRisesUp += m.barRisesUp;
    }

    static void print(String name, Measures m) {
        System.out.println("  " + name + ": flat cards inside the window " + m.flatInWindow + "; display starts " + m.starts
                + ", bar full at start " + m.startsFull + " (trap " + m.startsTrapFull + ", near the turn " + m.startsNear
                + "), bar rises " + m.barRises + " (distance up " + m.barRisesUp + ")");
    }

    static void checkNoFlips(String name, Env env) {
        check(name + ": no in-window -> flat -> in-window within a maneuver (replayed " + flips(env.frames) + ")", flips(env.frames) == 0);
    }

    /**
     * The exit: its 3D view starts at 1.1 mi (no flat card in the
     * window) and keeps it.
     */
    static void checkExit(Section s, Env env, int event, int side, int code, int card) {
        String name = s.name;
        int man = -1;
        for (Frame f : env.frames) {
            if (f.event == event && f.side == side && f.type == code) {
                man = f.man;
                break;
            }
        }
        check(name + ": the 3D exit " + code + " shows", man >= 0);
        if (man < 0) return;
        int first = firstIndex(env.frames, man, code);
        Frame start = env.frames.get(first);
        int flatInside = 0;
        for (int i = 0; i < first; i++) {
            Frame f = env.frames.get(i);
            if (f.man == man && f.type == card && f.googleM >= 0 && f.googleM <= 1770) flatInside++;
        }
        System.out.println("  " + name + ": the 3D exit " + code + " starts at " + start.googleM + " m"
                + "; flat " + card + " frames inside the window before it " + flatInside);
        check(name + ": the 3D exit starts at the window", start.googleM >= 1700);
        check(name + ": no flat " + card + " inside the window (" + flatInside + ")", flatInside == 0);

        // After the start: the exit stays 3D
        int flat = 0;
        long end = Long.MAX_VALUE;
        for (int i = first; i < env.frames.size(); i++) {
            Frame f = env.frames.get(i);
            if (f.man != man) {
                end = f.t;
                break;
            }
            if (f.type >= 64) flat++;
        }
        System.out.println("  " + name + ": after the start: " + flat + " flat");
        check(name + ": no flat card after the 3D exit started (" + flat + ")", flat == 0);
    }

    /**
     * ABRP's double fork: its countdown starts over (a distance jump on the same maneuver) while
     * the car passes its first junction; the fork stays 3D throughout.
     */
    static void checkCountdownStartsOver(Env env) {
        String name = "abrp-double-fork";
        // The double fork: its countdown starts over (a distance jump on the same maneuver) while
        // the car passes its first junction; the fork stays 3D throughout
        int forkFlat = 0, forkShown = 0;
        boolean seen = false;
        for (Frame f : env.frames) {
            if (f.event != 9) {
                if (seen) break;
                continue;
            }
            if (inWindowCode(f.type)) {
                seen = true;
                forkShown++;
            } else if (seen && f.type >= 64) {
                forkFlat++;
            }
        }
        System.out.println("  " + name + ": the double fork: " + forkShown + " 3D frames, " + forkFlat + " flat after the first");
        check(name + ": the fork's 3D view shows", forkShown > 0);
        check(name + ": no flat card in the fork once its 3D view showed (" + forkFlat + ")", forkFlat == 0);
        int b = blips(env.frames, 15000L);
        check(name + ": no flat-card blip where a countdown starts over (" + b + ")", b == 0);
    }

    static String hex(byte[] f, int n) {
        StringBuilder b = new StringBuilder();
        for (int i = 0; i < Math.min(n, f.length); i++) b.append(String.format("%02x", f[i] & 0xff));
        return b.toString();
    }
}
