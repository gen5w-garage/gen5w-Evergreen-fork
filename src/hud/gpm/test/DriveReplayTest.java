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
 * Every turn frame, trap frame, lane frame and lane-box distance the cluster gets is kept and
 * checked:
 * - a turn's display starts as soon as it is inside its window (no flat card there, whatever car
 *   junction is ahead) and doesn't go back to the flat card for that maneuver;
 * - the lane box: a car junction's lanes (straight on lit) only while the junction is before the
 *   turn (the replay's own verdict, taken as LaneLogger takes it), with the junction's distance;
 *   an empty box between junctions; the turn's lanes from 0.3 mi or at the car's junction for
 *   the turn, with the card's distance; a junction's colouring the same through its epoch (for an
 *   app without lanes, the step from no piece lit to a verdict once the distances can tell, and
 *   the old step from every piece lit to the turn's, are counted apart);
 * - the bar (the trap frame's, which the cluster fills, and the turn frame's tenths) is full at
 *   each display start more than 30 m from the turn and never rises after it while the distance
 *   doesn't;
 * - a countdown that starts again for the same maneuver doesn't flash the flat card for a frame;
 * - with an app that sends no lanes, the car's lanes give lane guidance at the app's own turn
 *   where they have a piece going its way, and nowhere else.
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
        boolean carLanes;
    }

    /** A trap frame the cluster got (it fills the blue bar from it). */
    static final class Trap {
        long t;
        int man, bar, googleM;
    }

    /**
     * The cluster's lane box as it stood when a callback came: its lanes and distance, the turn
     * frame's distance, and the car's junction as the replay itself follows it (its epoch, which
     * starts on a 0-lane frame or a rise in the car's distance and ends with the maneuver, and the
     * verdict taken when it first had a frame and a distance against Google's metres).
     */
    static final class Sample {
        long t;
        int man, googleM;
        byte[] lane, car;
        float carM;
        int boxDist, boxUnit, boxTenths;
        float frameDist;
        int frameScale;
        long key;
        String verdict;
    }

    /** A lane box sent and replaced within this many ms: the cluster never shows it. */
    static final long REPLACED_MS = 5L;

    static final class LaneOut {
        long t;
        int man;
        byte[] frame;
        byte[] car;
        float carM;
        int googleM, event, side;
        long key;
        String verdict;
    }

    static final class Box {
        long t;
        int man;
        int dist, unit, tenths;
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
        byte[] carFrame = null;
        float carM = -1.0f;
        long carFrameT = Long.MIN_VALUE / 4, carMT = Long.MIN_VALUE / 4;
        /** The car's junction epoch as the replay follows it, and the verdict for (epoch, maneuver). */
        int epoch = 0;
        long verdictKey = Long.MIN_VALUE;
        String verdict = null;
        byte[] curLane = null;
        int boxDist = 65535, boxUnit = 15, boxTenths = 15;
        float frameDist = -1.0f;
        int frameScale = -1;

        final List<Frame> frames = new ArrayList<Frame>();
        /** Every persist.eg.* switch unset (SwitchesOffReplayTest); else the switches the series is driven with. */
        boolean switchesOff = false;
        /** ar_hud on, the lane box off (no aa_lanes, no car_lanes): SwitchesOffReplayTest. */
        boolean arOnly = false;
        /** With switchesOff: the logger on (tbt_log at 1), every other switch unset. */
        boolean logsOn = false;
        /** With switchesOff: GPM's own turn frame at each dispatch, as GPM would send it, and where the HUD distance differed from GPM's. */
        final List<String> gpmFrames = new ArrayList<String>();
        final List<String> hudChanged = new ArrayList<String>();
        /** Every send to the cluster, in order: {time, kind (see SEND_KINDS), payload}; and when guidance ended and car trap frames came. */
        final List<Object[]> sends = new ArrayList<Object[]>();
        final List<Long> guidanceEnds = new ArrayList<Long>();
        final List<Long> carTraps = new ArrayList<Long>();
        final List<Trap> traps = new ArrayList<Trap>();
        final List<Sample> samples = new ArrayList<Sample>();
        final List<LaneOut> lanes = new ArrayList<LaneOut>();
        final List<Box> boxes = new ArrayList<Box>();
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
                f.carLanes = LaneLogger.hasCarLanesActive();
                frames.add(f);
                frameDist = distance;
                frameScale = scale;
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
                LaneOut l = new LaneOut();
                l.t = now;
                l.man = man;
                l.frame = laneInfo == null ? null : laneInfo.clone();
                l.car = carFrame;
                l.carM = carM;
                l.googleM = lastMeters;
                l.event = event;
                l.side = side;
                l.key = key();
                l.verdict = verdict;
                lanes.add(l);
                curLane = l.frame;
            }

            @Override
            public void updateRemainDis(int remainedDistance, int scaleUnit, int underDecimal, int tg) {
                sends.add(new Object[]{now, 3, remainedDistance + "," + scaleUnit + "," + underDecimal + "," + tg});
                Box b = new Box();
                b.t = now;
                b.man = man;
                b.dist = remainedDistance;
                b.unit = scaleUnit;
                b.tenths = underDecimal;
                boxes.add(b);
                boxDist = remainedDistance;
                boxUnit = scaleUnit;
                boxTenths = underDecimal;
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
                if (logsOn) {
                    SystemProperties.setForTest("persist.eg.tbt_log", "1");
                }
                LaneLogger.resetSwitchCachesForTest();
                LaneLogger.setLaneBoxForTest(null);
                LaneLogger.setNightForTest(-1);
                TurnFormat.setSpeedUnitDirForTest(unitDir);
                TurnFormat.setAdasEnabledForTest(null);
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
            if (arOnly) {
                LaneLogger.setLaneBoxForTest(null);
            } else {
                SystemProperties.setForTest("persist.eg.car_lanes", "1");
            }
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

        long key() {
            return ((long) epoch << 32) | (man & 0xffffffffL);
        }

        /**
         * The verdict for the car's junction against the turn, decided once per (epoch, maneuver)
         * when the junction has a frame and a distance (both under 5 s old) and Google's metres
         * are known: before (g - carM > 150 m), turn (within max(40 m, 25 % of g)), else unsure.
         */
        void decide() {
            if (carFrame == null || carM < 0 || lastMeters < 0 || now - carFrameT > 5000L || now - carMT > 5000L) return;
            long k = key();
            if (k == verdictKey) return;
            verdictKey = k;
            float gap = lastMeters - carM;
            verdict = gap > 150.0f ? "before" : Math.abs(gap) <= Math.max(40.0f, 0.25f * lastMeters) ? "turn" : "unsure";
        }

        void sample() {
            if (event < 0) return;
            Sample sm = new Sample();
            sm.t = now;
            sm.man = man;
            sm.googleM = lastMeters;
            sm.lane = curLane;
            sm.car = carFrame;
            sm.carM = carM;
            sm.boxDist = boxDist;
            sm.boxUnit = boxUnit;
            sm.boxTenths = boxTenths;
            sm.frameDist = frameDist;
            sm.frameScale = frameScale;
            sm.key = key();
            sm.verdict = key() == verdictKey ? verdict : null;
            samples.add(sm);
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

        /** GPM's updateTBTInfo: its own frame for the maneuver, through TurnFormat, then the HUD distance and the box. */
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
                LaneLogger.onDistanceChanged(cluster, fb, scale);
            }
        }

        void apply(Ev e) {
            advanceTo(e.t);
            sample();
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
                LaneLogger.logDist(m, lastDisplay, lastUnit);
                TurnFormat.onNextTurnDistance(m, lastDisplay, lastUnit);
                post();
            } else if ("lanes".equals(e.kind)) {
                String hex = "-".equals(e.f[0]) ? "" : e.f[0];
                int scale = scaleOf(lastUnit);
                LaneLogger.sendLanes(handler, cluster, hex, gpmLaneFrame(hex), lastDisplay / 1000.0f, scale);
            } else if ("carframe".equals(e.kind)) {
                byte[] f = LaneLogger.hexToBytes(e.f[0]);
                byte[] was = carFrame;
                carFrame = (f != null && f.length >= 2 && (f[1] & 0xff) > 0) ? f : null;
                if ((was == null) != (carFrame == null)) epoch++;
                if (carFrame == null) carM = -1.0f;
                else carFrameT = now;
                LaneLogger.onCarFrameForTest(f);
                LaneLogger.refreshCarAllLanesForTest();
            } else if ("cardist".equals(e.kind)) {
                LaneLogger.onCarDistForTest(new int[]{e.i(0), e.i(1), e.i(2)});
                float m = carMeters(e.i(0), e.i(1), e.i(2));
                // A rise is the next junction (more than 30 m, or any once the car was within 15 m of
                // the last); a blank distance (the car clears a junction's distance just before its
                // 0-lane frame) ends this one
                if ((carM >= 0 && m > carM && (m > carM + 30.0f || carM <= 15.0f)) || (carM >= 0 && m < 0)) epoch++;
                carM = m;
                carMT = now;
                if (carFrame != null) carFrameT = now;
                LaneLogger.refreshCarAllLanesForTest();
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
                    LaneLogger.clearRemainDis(cluster);
                    TurnFormat.clearTrap(cluster);
                    event = side = angle = -1;
                    lastMeters = -1;
                    man++;
                }
            } else if ("rec".equals(e.kind)) {
                recorded.add(new int[]{(int) e.t, e.i(0)});
            }
            decide();
        }
    }

    /** The car's junction distance in metres: feet (3), tenths of a mile (2) or km (1), metres (0). */
    static float carMeters(int n, int unit, int tenths) {
        switch (unit) {
            case 3: return n * 0.3048f;
            case 2: return (n + tenths / 10.0f) * 1609.34f;
            case 1: return (n + tenths / 10.0f) * 1000.0f;
            case 0: return n;
            default: return -1.0f;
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

    /** GPM's own frame for a lane string, as its sendLanes makes it: count, then status and three pieces each. */
    static byte[] gpmLaneFrame(String laneHex) {
        byte[] f = new byte[81];
        f[0] = (byte) 0xf1;
        int n = LaneLogger.laneByte(laneHex, 0);
        if (n <= 0 || n > 8) return f;
        f[1] = (byte) n;
        for (int k = 0; k < n; k++) {
            f[3 + k] = (byte) LaneLogger.laneByte(laneHex, 2 + 8 * k);
            for (int j = 0; j < 3; j++) f[19 + 3 * k + j] = (byte) LaneLogger.laneByte(laneHex, 4 + 8 * k + 2 * j);
        }
        return f;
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
        return replay(s, unitDir, switchesOff, false);
    }

    static Env replay(Section s, File unitDir, boolean switchesOff, boolean arOnly) {
        return replay(s, unitDir, switchesOff, arOnly, false);
    }

    static Env replay(Section s, File unitDir, boolean switchesOff, boolean arOnly, boolean logsOn) {
        Env env = new Env();
        env.switchesOff = switchesOff;
        env.arOnly = arOnly;
        env.logsOn = logsOn;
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

    static boolean samePieces(byte[] a, byte[] b) {
        if (a == null || b == null || (a[1] & 0xff) != (b[1] & 0xff)) return false;
        int n = a[1] & 0xff;
        for (int k = 0; k < n; k++) {
            for (int j = 0; j < 3; j++) {
                if (a[19 + 3 * k + j] != b[19 + 3 * k + j]) return false;
            }
        }
        return true;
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
        // The lane box is behind its switch (aa_lanes); these tests are about it
        LaneLogger.setLaneBoxForTest(Boolean.TRUE);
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
            Map<String, Measures> measures = new LinkedHashMap<String, Measures>();
            for (Map.Entry<String, Env> e : envs.entrySet()) {
                Measures m = measure(e.getKey(), e.getValue());
                measures.put(e.getKey(), m);
                add(total, m);
            }
            print("all sections", total);
            check("no flat card inside the window (" + total.flatInWindow + ")", total.flatInWindow == 0);
            check("the box empty between junctions (" + total.betweenShown + " of " + total.betweenSamples + " shown)",
                    total.betweenShown == 0 && total.betweenSamples > 0);
            check("junction lanes only while the junction is before the turn (" + total.junctionNotBefore + " not)",
                    total.junctionNotBefore == 0 && total.junctionSamples > 0);
            check("junction lanes with the junction's own distance (" + total.junctionBoxOther + " other)", total.junctionBoxOther == 0);
            check("the turn's lanes only from 0.3 mi or at the car's junction for the turn (" + total.turnFar + " not)",
                    total.turnFar == 0 && total.turnSamples > 0);
            check("the turn's lanes with the card's distance (" + total.turnBoxOther + " other)", total.turnBoxOther == 0);
            check("a junction's colouring never changes within its epoch (" + total.epochsChanged + ")", total.epochsChanged == 0);
            check("the bar full at each display start more than 30 m from the turn (" + total.startsLowFar + " not)",
                    total.startsLowFar == 0 && total.starts > 0);
            check("the bar never rises after a start while the distance doesn't (" + (total.barRises - total.barRisesUp) + ")",
                    total.barRises == total.barRisesUp);
            Measures left = measures.get("maps-exit-left-junctions");
            check("Maps' exit with junctions inside its window: their lanes, then the exit's",
                    left.junctionSamples > 0 && left.turnSamples > 0);
            checkExit(sections.get("maps-exit-right"), envs.get("maps-exit-right"), 8, 2, 17, 164);
            checkCountdownStartsOver(envs.get("abrp-double-fork"));
            checkTurnGuidance(envs, "abrp-junctions-before-turn", "abrp-double-fork", "abrp-turn-right");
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
        int betweenSamples, betweenShown, junctionSamples, junctionNotBefore, junctionBoxOther;
        int turnSamples, turnFar, turnBoxOther, epochsShown, epochsChanged, epochsAllToTurn, epochsNoneToDecided, replaced;
        final List<String> lowStarts = new ArrayList<String>();
        /** The epochs whose colouring changed: their classes, epoch and maneuver. */
        final List<String> changes = new ArrayList<String>();
    }

    /** The window a maneuver's display starts in, as far as the replay can tell (exits and forks 1.1 mi, else 0.3 mi). */
    static int windowOf(int event) {
        return event == 8 || event == 9 ? 1770 : 483;
    }

    /** Lanes shown: a frame with at least one lane. */
    static boolean shown(byte[] f) {
        return f != null && f.length >= 2 && (f[1] & 0xff) > 0;
    }

    /** The box shows box (its dist, unit, tenths) = the distance d in scale. */
    static boolean boxIs(int dist, int unit, int tenths, float d, int scale) {
        if (dist == 65535 || unit != scale) return false;
        return Math.abs(dist + tenths / 10.0f - d) < 0.051f;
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
        // The lane box as it stood at each callback
        for (Sample sm : env.samples) {
            if (sm.googleM < 0) continue;
            boolean lanes = shown(sm.lane);
            boolean carPieces = lanes && sm.car != null && samePieces(sm.lane, sm.car);
            String label = carPieces ? labelOfFrame(sm.lane) : lanes ? "app" : "none";
            if (sm.car == null && sm.googleM > 483 + 50) {
                m.betweenSamples++;
                if (lanes || sm.boxDist != 65535) m.betweenShown++;
            }
            if ("straight".equals(label)) {
                m.junctionSamples++;
                if (!"before".equals(sm.verdict) && !"turn".equals(sm.verdict)) m.junctionNotBefore++;
                if ("before".equals(sm.verdict) && sm.carM >= 0) {
                    float[] want = TurnFormat.stockDistance(Math.round(sm.carM), sm.frameScale == 2 || sm.frameScale == 3);
                    if (!boxIs(sm.boxDist, sm.boxUnit, sm.boxTenths, want[0], (int) want[1])) m.junctionBoxOther++;
                }
            } else if ("app".equals(label) || ("turn".equals(label) && carPieces)) {
                m.turnSamples++;
                boolean atTurn = "turn".equals(sm.verdict);
                if (sm.googleM > 483 + 50 && !atTurn) m.turnFar++;
                if (!boxIs(sm.boxDist, sm.boxUnit, sm.boxTenths, sm.frameDist, sm.frameScale)) m.turnBoxOther++;
            }
        }
        // A junction's colouring within its epoch (straight, turn, all, none; or the app's lanes over
        // it), in the order it showed
        java.util.Map<Long, List<String>> classes = new LinkedHashMap<Long, List<String>>();
        for (int i = 0; i < env.lanes.size(); i++) {
            LaneOut l = env.lanes.get(i);
            // a box replaced within REPLACED_MS is never on screen: the car's distance and its next
            // junction's frame a moment apart, the first box built on the last junction's frame
            if (i + 1 < env.lanes.size() && env.lanes.get(i + 1).t - l.t < REPLACED_MS) {
                m.replaced++;
                continue;
            }
            if (l.car == null || !shown(l.frame)) continue;
            String c = samePieces(l.frame, l.car) ? labelOfFrame(l.frame) : "app";
            List<String> seq = classes.get(l.key);
            if (seq == null) classes.put(l.key, seq = new ArrayList<String>());
            if (seq.isEmpty() || !seq.get(seq.size() - 1).equals(c)) seq.add(c);
        }
        for (Map.Entry<Long, List<String>> e : classes.entrySet()) {
            List<String> seq = e.getValue();
            m.epochsShown++;
            if (seq.size() > 1) {
                java.util.Set<String> set = new java.util.TreeSet<String>(seq);
                if (set.size() == 2 && set.contains("all") && set.contains("turn")) m.epochsAllToTurn++;
                else if (seq.size() == 2 && "none".equals(seq.get(0)) && !"all".equals(seq.get(1)) && !"app".equals(seq.get(1))) m.epochsNoneToDecided++;
                else m.epochsChanged++;
                m.changes.add(seq + "@" + (e.getKey() >>> 32) + "/" + (e.getKey() & 0xffffffffL));
            }
        }
        System.out.println("  " + name + ": flat cards inside the window " + m.flatInWindow
                + "; display starts " + m.starts + ", bar full at start " + m.startsFull + " (trap " + m.startsTrapFull
                + ", near the turn " + m.startsNear + ") " + m.lowStarts + ", bar rises " + m.barRises + " (distance up " + m.barRisesUp + ")");
        System.out.println("  " + name + ": lane box: between junctions " + m.betweenShown + " of " + m.betweenSamples
                + " shown; junction lanes " + m.junctionSamples + " (not before " + m.junctionNotBefore + ", box not the junction's "
                + m.junctionBoxOther + "); the turn's lanes " + m.turnSamples + " (beyond 483 m with no turn junction " + m.turnFar
                + ", box not the card's " + m.turnBoxOther + "); epochs shown " + m.epochsShown + ", colouring changed "
                + m.epochsChanged + " (all lit to guidance " + m.epochsAllToTurn + ", none lit to a verdict " + m.epochsNoneToDecided + "; replaced within "
                + REPLACED_MS + " ms " + m.replaced + ") " + m.changes);
        return m;
    }

    static void add(Measures t, Measures m) {
        t.flatInWindow += m.flatInWindow; t.starts += m.starts; t.startsFull += m.startsFull; t.startsTrapFull += m.startsTrapFull;
        t.startsNear += m.startsNear; t.startsLowFar += m.startsLowFar; t.barRises += m.barRises; t.barRisesUp += m.barRisesUp;
        t.betweenSamples += m.betweenSamples; t.betweenShown += m.betweenShown; t.junctionSamples += m.junctionSamples;
        t.junctionNotBefore += m.junctionNotBefore; t.junctionBoxOther += m.junctionBoxOther; t.turnSamples += m.turnSamples;
        t.turnFar += m.turnFar; t.turnBoxOther += m.turnBoxOther; t.epochsShown += m.epochsShown;
        t.epochsChanged += m.epochsChanged; t.epochsAllToTurn += m.epochsAllToTurn; t.epochsNoneToDecided += m.epochsNoneToDecided; t.replaced += m.replaced;
    }

    static void print(String name, Measures m) {
        System.out.println("  " + name + ": flat cards inside the window " + m.flatInWindow + "; display starts " + m.starts
                + ", bar full at start " + m.startsFull + " (trap " + m.startsTrapFull + ", near the turn " + m.startsNear
                + "), bar rises " + m.barRises + " (distance up " + m.barRisesUp + ")");
        System.out.println("  " + name + ": lane box: between junctions " + m.betweenShown + " of " + m.betweenSamples
                + " shown; junction lanes " + m.junctionSamples + " (not before " + m.junctionNotBefore + ", box not the junction's "
                + m.junctionBoxOther + "); the turn's lanes " + m.turnSamples + " (beyond 483 m with no turn junction " + m.turnFar
                + ", box not the card's " + m.turnBoxOther + "); epochs shown " + m.epochsShown + ", colouring changed "
                + m.epochsChanged + " (all lit to guidance " + m.epochsAllToTurn + ", none lit to a verdict " + m.epochsNoneToDecided + "; replaced within "
                + REPLACED_MS + " ms " + m.replaced + ")");
    }

    /** labelOf for a frame of the car's pieces: every piece highlighted, none, straight on only, or a turn's. */
    static String labelOfFrame(byte[] f) {
        if (allHighlighted(f)) return "all";
        if (noneHighlighted(f)) return "none";
        if (highlightedOnly(f, "S")) return "straight";
        return "turn";
    }

    static void checkNoFlips(String name, Env env) {
        check(name + ": no in-window -> flat -> in-window within a maneuver (replayed " + flips(env.frames) + ")", flips(env.frames) == 0);
    }

    /**
     * The exit: its 3D view starts at 1.1 mi with the car's junction ahead (no flat card in the
     * window) and keeps it through the junctions after it, with the maneuver's own lanes and
     * distance in the box.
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
        System.out.println("  " + name + ": the 3D exit " + code + " starts at " + start.googleM + " m with a car junction "
                + (start.carLanes ? "ahead" : "none") + "; flat " + card + " frames inside the window before it " + flatInside);
        check(name + ": the 3D exit starts at the window, with the car's junction ahead", start.googleM >= 1700 && start.carLanes);
        check(name + ": no flat " + card + " inside the window (" + flatInside + ")", flatInside == 0);

        // Car junctions after the start: the exit stays 3D
        int later = 0, flat = 0;
        long end = Long.MAX_VALUE;
        for (int i = first; i < env.frames.size(); i++) {
            Frame f = env.frames.get(i);
            if (f.man != man) {
                end = f.t;
                break;
            }
            if (f.carLanes) later++;
            if (f.type >= 64) flat++;
        }
        System.out.println("  " + name + ": after the start: " + later + " frames with a car junction showing, " + flat + " flat");
        check(name + ": a car junction shows after the start", later > 0);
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

    /**
     * ABRP sends no lanes: the car's lanes give lane guidance at its own turns where they have a
     * piece going its way, and nowhere else. Printed per car junction (each lane frame the car
     * sends): how its lanes showed, with the maneuver and the two distances. A junction coloured
     * for the turn at one moment and as one to go straight through at another was a guess.
     */
    /**
     * How ABRP's car junctions show (their label sequences). Where the build before the range verdict
     * lit every piece (a junction it couldn't place, or ABRP's turn at a junction with no piece going
     * its way), none is lit.
     */
    static final String[] ABRP_JUNCTIONS = {
        "abrp-junctions-before-turn 0e,0a|01|10,12: straight",
        "abrp-junctions-before-turn 09,0a|01|02: straight",
        "abrp-junctions-before-turn 09,0a|01: straight",
        "abrp-double-fork 01|16,17|02: none",
        "abrp-double-fork 08|01|01: none straight",
        "abrp-double-fork 01|16,17|02: none straight",
        "abrp-turn-right 09,0c|10,12: turn",
    };

    static void checkTurnGuidance(Map<String, Env> envs, String... names) {
        int guided = 0, guidedWrong = 0, both = 0;
        List<String> seqs = new ArrayList<String>();
        StringBuilder seq = null;
        System.out.println("  ABRP's car junctions and how their lanes showed (event/side, car m / app m):");
        for (String name : names) {
            Env env = envs.get(name);
            byte[] curCar = null;
            StringBuilder row = null;
            String lastLabel = null;
            boolean turn = false, straight = false;
            List<LaneOut> lanes = new ArrayList<LaneOut>(env.lanes);
            lanes.add(null);
            for (LaneOut l : lanes) {
                boolean end = l == null;
                if (!end && (l.frame == null || (l.frame[1] & 0xff) == 0)) continue;
                if (end || l.car != curCar) {
                    if (row != null) {
                        System.out.println(row);
                        if (turn && straight) both++;
                        seqs.add(seq.toString());
                    }
                    if (end) break;
                    curCar = l.car;
                    lastLabel = null;
                    turn = straight = false;
                    row = new StringBuilder("    " + name + " " + (curCar == null ? "-" : piecesOf(curCar)) + ":");
                    seq = new StringBuilder(name + " " + (curCar == null ? "-" : piecesOf(curCar)) + ":");
                }
                String label = labelOf(l);
                if ("turn".equals(label)) {
                    turn = true;
                    guided++;
                    if (!guidanceFits(l)) guidedWrong++;
                } else if ("straight".equals(label)) {
                    straight = true;
                }
                if (!label.equals(lastLabel)) {
                    row.append(" ").append(label).append("(").append(l.event).append("/").append(l.side).append(", ")
                            .append(Math.round(l.carM)).append("/").append(l.googleM).append(")");
                    seq.append(" ").append(label);
                    lastLabel = label;
                }
            }
        }
        check("ABRP: lane guidance at its own turn where the car's lanes have its direction (" + guided + " frames)", guided > 0);
        check("ABRP: guidance only where the junction is the turn and a piece goes its way (" + guidedWrong + " not)", guidedWrong == 0);
        check("ABRP: no car junction coloured both for the turn and to go straight through (" + both + ")", both == 0);
        check("ABRP: its car junctions show as before " + seqs, seqs.equals(java.util.Arrays.asList(ABRP_JUNCTIONS)));
    }

    static String hex(byte[] f, int n) {
        StringBuilder b = new StringBuilder();
        for (int i = 0; i < Math.min(n, f.length); i++) b.append(String.format("%02x", f[i] & 0xff));
        return b.toString();
    }

    /** Every piece of a lane frame in its status's highlighted colour (white at night, blue by day). */
    static boolean allHighlighted(byte[] f) {
        int n = f[1] & 0xff;
        for (int k = 0; k < n; k++) {
            int st = f[3 + k] & 0xff, i = 0;
            for (int j = 0; j < 3; j++) {
                if (f[19 + 3 * k + j] == 0) continue;
                int col = (st >> (2 * i)) & 3;
                if (col != 1 && col != 2) return false;
                i++;
            }
        }
        return true;
    }

    /** No piece of a lane frame highlighted: its lanes, none of them to use. */
    static boolean noneHighlighted(byte[] f) {
        int n = f[1] & 0xff;
        for (int k = 0; k < n; k++) {
            int st = f[3 + k] & 0xff;
            for (int i = 0; i < 3; i++) {
                int col = (st >> (2 * i)) & 3;
                if (col == 1 || col == 2) return false;
            }
        }
        return true;
    }

    /** The car's pieces, lane by lane. */
    static String piecesOf(byte[] car) {
        StringBuilder b = new StringBuilder();
        int n = car[1] & 0xff;
        for (int k = 0; k < n; k++) {
            if (k > 0) b.append('|');
            for (int j = 0; j < 3; j++) {
                int c = car[19 + 3 * k + j] & 0xff;
                if (c != 0) b.append(j > 0 ? "," : "").append(String.format("%02x", c));
            }
        }
        return b.toString();
    }

    /** How a car-lane frame was coloured: every piece highlighted, straight on only, or a turn's. */
    static String labelOf(LaneOut l) {
        if (l.car == null || !samePieces(l.frame, l.car)) return "app";
        if (allHighlighted(l.frame)) return "all";
        if (noneHighlighted(l.frame)) return "none";
        if (highlightedOnly(l.frame, "S")) return "straight";
        return "turn";
    }

    /** Every highlighted piece goes dir, and every piece going dir is highlighted. */
    static boolean highlightedOnly(byte[] f, String dir) {
        int n = f[1] & 0xff;
        for (int k = 0; k < n; k++) {
            int st = f[3 + k] & 0xff, i = 0;
            for (int j = 0; j < 3; j++) {
                int code = f[19 + 3 * k + j] & 0xff;
                if (code == 0) continue;
                int col = (st >> (2 * i)) & 3;
                boolean hl = col == 1 || col == 2;
                if (hl != dir.equals(dirOf(code))) return false;
                i++;
            }
        }
        return true;
    }

    /** A guided frame: at the app's own junction, its maneuver one with a direction, its highlighted pieces going that way. */
    static boolean guidanceFits(LaneOut l) {
        if (l.googleM < 0 || l.carM < 0) return false;
        if (Math.abs(l.carM - l.googleM) > Math.max(40.0f, 0.25f * l.googleM)) return false;
        String want;
        switch (l.event) {
            case 4: case 5: want = l.side == 2 ? "R" : l.side == 1 ? "L" : null; break;
            case 3: case 7: case 8: case 9: want = l.side == 2 ? "sr" : l.side == 1 ? "sl" : null; break;
            case 6: want = "U"; break;
            default: want = "S"; break;
        }
        if (want == null) return false;
        if (highlightedOnly(l.frame, want)) return true;
        String alt = "sr".equals(want) ? "R" : "sl".equals(want) ? "L" : null;
        return alt != null && highlightedOnly(l.frame, alt);
    }

    /** The direction a car piece goes (as LaneLogger decodes them), or "?". */
    static String dirOf(int code) {
        switch (code) {
            case 0x01: case 0x09: case 0x10: case 0x16: case 0x25: case 0x2a: case 0x2f: return "S";
            case 0x08: case 0x0d: case 0x0f: case 0x1d: case 0x1e: case 0x26: case 0x30: return "sl";
            case 0x02: case 0x13: case 0x15: case 0x17: case 0x21: case 0x2b: case 0x34: return "sr";
            case 0x06: case 0x07: case 0x0b: case 0x0c: case 0x0e: case 0x1b: case 0x1c: case 0x1f: case 0x27: case 0x28:
            case 0x31: case 0x32: return "L";
            case 0x03: case 0x04: case 0x11: case 0x12: case 0x14: case 0x18: case 0x19: case 0x20: case 0x2c: case 0x2d:
            case 0x35: case 0x36: return "R";
            case 0x05: case 0x0a: case 0x1a: case 0x33: case 0x38: return "U";
            default: return "?";
        }
    }
}
