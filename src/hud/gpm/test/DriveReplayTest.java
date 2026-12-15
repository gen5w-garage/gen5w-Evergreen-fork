import android.os.Handler;
import android.os.SystemProperties;
import com.google.android.projection.sink.navigation.LaneLogger;
import com.google.android.projection.sink.navigation.TurnFormat;
import com.hkmc.cluster.NavigationCluster;
import java.io.BufferedReader;
import java.io.File;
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
 * Every send the cluster gets is kept (SwitchesOffReplayTest checks them).
 */
public class DriveReplayTest {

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

        int gpmType = 0;
        float gpmDir = 0.0f;
        int lastDisplay = 0, lastUnit = 0;

        /** Every persist.eg.* switch unset (SwitchesOffReplayTest). */
        boolean switchesOff = false;
        /** With switchesOff: GPM's own turn frame at each dispatch, as GPM would send it, and where the HUD distance differed from GPM's. */
        final List<String> gpmFrames = new ArrayList<String>();
        final List<String> hudChanged = new ArrayList<String>();
        /** Every send to the cluster, in order: {time, kind (see SEND_KINDS), payload}. */
        final List<Object[]> sends = new ArrayList<Object[]>();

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
        };

        final NavigationCluster cluster = new NavigationCluster() {
            @Override
            public void updateTBTInfo(int displayType, int sideStreet, float direction, float distance,
                    int distanceErr, int combiSideStreet, int scale, int barGraphLevel, int barGraphLevelErr) {
                sends.add(new Object[]{now, 0, displayType + "," + sideStreet + "," + direction + "," + distance + "," + distanceErr
                        + "," + combiSideStreet + "," + scale + "," + barGraphLevel + "," + barGraphLevelErr});
            }

            @Override
            public void updateTBTTrapInfoNew(NavigationCluster.NaviTbtTrapInfo info) {
                sends.add(new Object[]{now, 1, info.barGraphLevel + "," + info.speedLimit + "," + info.speedLimitUnit + "," + info.fixedSpeed});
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

        void init() {
            setTime(0L);
            SystemProperties.clearForTest();
            LaneLogger.resetSwitchCachesForTest();
            LaneLogger.setNightForTest(-1);
            TurnFormat.onStatus(0);
            TurnFormat.resetTurnShownForTest();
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

        /** GPM's updateTBTInfo: its own frame for the maneuver, through TurnFormat. */
        void dispatch() {
            int scale = scaleOf(lastUnit);
            float fb = lastDisplay / 1000.0f;
            if (switchesOff) gpmFrames.add(gpmType + ",65535," + gpmDir + "," + fb + ",0,0," + scale + ",0,0");
            TurnFormat.sendTBT(cluster, gpmType, 65535, gpmDir, fb, 0, 0, scale, 0, 0);
        }

        void apply(Ev e) {
            advanceTo(e.t);
            if ("turn".equals(e.kind)) {
                int ev = e.i(0), sd = e.i(1), ang = e.i(2), num = e.i(3);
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
                TurnFormat.onRawManeuver(e.i(0), e.i(1), e.i(2));
            } else if ("dist".equals(e.kind)) {
                lastDisplay = e.i(1);
                lastUnit = e.i(2);
                post();
            } else if ("night".equals(e.kind)) {
                LaneLogger.setNightForTest(e.i(0));
            } else if ("status".equals(e.kind)) {
                int st = e.i(0);
                TurnFormat.onStatus(st);
                if (st != 1 && st != 3) {
                    // GPM's releaseGuidance
                    TurnFormat.resetRoundabout();
                }
            }
        }
    }

    /** GPM's direction for its own card. */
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

    static Env replay(Section s, File unitDir, boolean switchesOff) {
        Env env = new Env();
        env.switchesOff = switchesOff;
        env.init();
        for (Ev e : s.evs) env.apply(e);
        long end = s.evs.isEmpty() ? 0 : s.evs.get(s.evs.size() - 1).t;
        env.advanceTo(end + 3000L);
        TurnFormat.setMockNowForTest(null);
        LaneLogger.setMockNowForTest(null);
        return env;
    }

    static String hex(byte[] f, int n) {
        StringBuilder b = new StringBuilder();
        for (int i = 0; i < Math.min(n, f.length); i++) b.append(String.format("%02x", f[i] & 0xff));
        return b.toString();
    }
}
