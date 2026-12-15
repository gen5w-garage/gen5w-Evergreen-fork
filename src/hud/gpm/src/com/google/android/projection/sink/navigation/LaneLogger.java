package com.google.android.projection.sink.navigation;

import java.io.File;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.os.Handler;
import android.os.SystemClock;
import android.util.Log;
import com.hkmc.cluster.NavigationCluster;

public class LaneLogger {
    private static final String TAG = "Leafia";
    // Each switch is the property persist.eg.<name>, on when 1.
    private static volatile Method sPropGet = null;
    private static volatile boolean sPropLogged = false;
    private static final String PKG = "com.google.android.projection.sink";
    private static final char[] HEX_CHARS = "0123456789abcdef".toCharArray();

    // --- Lane direction model & state ---
    public static class LaneDir {
        public final int shape;
        public final boolean highlighted;
        public LaneDir(int shape, boolean highlighted) {
            this.shape = shape;
            this.highlighted = highlighted;
        }
    }

    private static volatile List<List<LaneDir>> sLastStepLanes = null;
    private static volatile String sLastSentFrameHex = null;
    private static final Object LANE_SEND_LOCK = new Object();
    private static final byte[] EMPTY_LANE_FRAME = new byte[81];
    static { EMPTY_LANE_FRAME[0] = (byte) 0xf1; }

    private static volatile boolean sLanesActive = false;
    private static volatile NavigationCluster sLastCluster = null;
    private static volatile float sLastFallbackDist = 0.0f;
    private static volatile int sLastFallbackUnit = 0;

    /**
     * The phone's lanes as they came (on GPM's callback thread): the lane string, GPM's frame for it,
     * the step's lanes from the navigation dump just before, and the guidance they belong to.
     */
    static final class PhoneLanes {
        final String hex;
        final byte[] stock;
        final List<List<LaneDir>> stepLanes;
        final int gen;
        /** Google's frame for these lanes, made once (buildGoogleLaneFrame) and kept for each rebuild. */
        volatile byte[] google;

        PhoneLanes(String hex, byte[] stock, List<List<LaneDir>> stepLanes, int gen) {
            this.hex = hex;
            this.stock = stock;
            this.stepLanes = stepLanes;
            this.gen = gen;
        }

        byte[] google() {
            byte[] g = google;
            if (g == null) google = g = buildGoogleLaneFrame(hex, stock, stepLanes);
            return g;
        }
    }

    /** The phone's last lanes, built again as the car's lanes and the turn change (refreshBox). */
    private static volatile PhoneLanes sLastPhoneLanes = null;
    /** One more at each end of guidance (resetLaneDedupe), so a lane send still going then is blanked after. */
    private static volatile int sLaneGen = 0;
    /** GPM's cluster handler as sendLanes passed it, for lanes before TurnFormat has it (the first status). */
    private static volatile Handler sLaneHandler = null;
    private static volatile int sLastRemainDist = -1;
    private static volatile int sLastRemainUnit = -1;
    private static volatile int sLastRemainTenths = -1;

    // --- Car lanes at turn ---
    private static volatile boolean sCarLanesFlagCache = false;
    private static volatile long sLastCarLanesCheckTime = 0;

    // --- The lane box (the car's own navigation's lane strip: the phone's lanes, each lane's arrow lit
    // or grey, and the distance box beside it): persist.eg.aa_lanes, or car_lanes, which shows the
    // car's lanes in it. Off, GPM's sendLanes runs as the base has it (patch_hud_smali.py branches
    // around it), and nothing here parses, builds or sends lanes or a distance. ---
    private static volatile boolean sLaneBoxCache = false;
    private static volatile long sLastLaneBoxCheckTime = Long.MIN_VALUE / 4;
    private static volatile Boolean sLaneBoxForTest = null;

    public static boolean isLaneBoxEnabled() {
        Boolean t = sLaneBoxForTest;
        if (t != null) return t.booleanValue();
        long now = SystemClock.uptimeMillis();
        if (now - sLastLaneBoxCheckTime > 2000 || now < sLastLaneBoxCheckTime) {
            sLastLaneBoxCheckTime = now;
            sLaneBoxCache = switchOn("aa_lanes") || switchOn("car_lanes");
        }
        return sLaneBoxCache;
    }

    /** For tests: the lane box on or off whatever the properties say (null: as they say). */
    public static void setLaneBoxForTest(Boolean on) {
        sLaneBoxForTest = on;
        sLastLaneBoxCheckTime = Long.MIN_VALUE / 4;
    }

    public static boolean isCarLanesEnabled() {
        long now = SystemClock.uptimeMillis();
        if (now - sLastCarLanesCheckTime > 2000) {
            sLastCarLanesCheckTime = now;
            sCarLanesFlagCache = switchOn("car_lanes");
        }
        return sCarLanesFlagCache;
    }

    /**
     * A car junction more than this before Google's turn is one on the way to it. On recorded drives
     * the car and the phone put the turn's own junction up to about 100 m apart, and junctions on
     * the way at least 160 m before the turn.
     */
    public static final float CAR_INTERSECTION_MARGIN_METERS = 150.0f;

    /** The car's junction against the turn: none (no junction, or not decided yet), before it, at it, or unsure (no claim). */
    public static final int VERDICT_NONE = 0, VERDICT_BEFORE = 1, VERDICT_TURN = 2, VERDICT_UNSURE = 3, VERDICT_PAST = 4;

    /**
     * Where a car junction carM metres on sits against Google's turn googleM metres on: before it
     * (more than CAR_INTERSECTION_MARGIN_METERS short of it), at it (within max(40 m, 25 % of
     * googleM), the distance match the car's lanes are coloured by), or neither (unsure). carFine:
     * the car's distance is in feet or metres. In tenths of a mile or km (from about 300 m) only
     * "before" can be told: a step is 161 m, so a junction 100 m off the turn can read as the turn's
     * own. Otherwise VERDICT_NONE: not yet.
     */
    public static int verdictFor(float googleM, float carM, boolean carFine) {
        float gap = googleM - carM;
        if (gap > CAR_INTERSECTION_MARGIN_METERS) return VERDICT_BEFORE;
        if (!carFine) return VERDICT_NONE;
        if (Math.abs(gap) <= Math.max(40.0f, 0.25f * googleM)) return VERDICT_TURN;
        return VERDICT_UNSURE;
    }

    private static final Object VERDICT_LOCK = new Object();
    private static long sVerdictKey = Long.MIN_VALUE;
    private static int sVerdict = VERDICT_NONE;

    /**
     * The current car junction's verdict (verdictFor), taken once per junction epoch (a new
     * junction on a 0-lane frame, or a rise in its distance) and maneuver (TurnFormat's count):
     * when the junction first has a frame with lanes and a distance, both under CAR_LANES_FRESH_MS
     * old, the turn's distance is known (tm: TurnFormat.turnMeters()), and the distances can tell
     * (verdictFor: in tenths only "before"). It holds for the rest of that epoch and maneuver,
     * however the two distances then drift. VERDICT_NONE while there is no junction or it can't be
     * taken yet.
     */
    static int junctionVerdict(int[] tm) {
        try {
            int gen = tm != null ? tm[1] : TurnFormat.maneuverGen();
            long key;
            float carM, googleM;
            boolean fine;
            // The junction's epoch, frame, distance and unit as one snapshot: onCarFrame and onCarDist
            // change them together under the same lock, so a new epoch is never judged on the old
            // junction's distance
            synchronized (VERDICT_LOCK) {
                byte[] car = sLatestCarFrame;
                if (car == null || car.length < 2 || (car[1] & 0xff) == 0) return VERDICT_NONE;
                key = ((long) sCarJunctionEpoch << 32) | (gen & 0xffffffffL);
                if (key == sVerdictKey) return sVerdict;
                long now = now();
                carM = sLatestCarDistMeters;
                fine = sLatestCarDistFine;
                if (tm == null || tm[0] < 0 || carM < 0 || now - sLatestCarFrameTime > CAR_LANES_FRESH_MS
                        || now - sLatestCarDistTime > CAR_LANES_FRESH_MS) {
                    return VERDICT_NONE;
                }
                googleM = tm[0];
                int v = verdictFor(googleM, carM, fine);
                if (v == VERDICT_NONE) return VERDICT_NONE;
                sVerdictKey = key;
                sVerdict = v;
            }
            return sVerdict;
        } catch (Throwable t) {
            return VERDICT_NONE;
        }
    }

    /**
     * The car's junction frame and distance both came within CAR_LANES_FRESH_MS: the junction an
     * app without lanes gets every piece lit for, which no verdict holds, goes when the car's
     * navigation stops sending without clearing it.
     */
    private static boolean carFresh() {
        long now = now();
        return now - sLatestCarFrameTime <= CAR_LANES_FRESH_MS && now - sLatestCarDistTime <= CAR_LANES_FRESH_MS;
    }

    /**
     * The verdict for an app that sends no lanes, on ranges: the app's distance to the turn as
     * [turnLo, turnHi] (one point when it is the app's own exact or fine reading: turnFine), and the
     * car's junction as [carLo, carHi] (one point in feet or metres: carFine). Before when the
     * junction is more than CAR_INTERSECTION_MARGIN_METERS short of the turn wherever the two fall;
     * at the turn as verdictFor, on two points only; past when it is more than that margin beyond
     * the turn; otherwise unsure (VERDICT_NONE while the car's distance is in tenths). On two points
     * this is verdictFor, but for past where verdictFor is unsure or not yet.
     */
    public static int rangeVerdictFor(float turnLo, float turnHi, boolean turnFine, float carLo, float carHi, boolean carFine) {
        if (turnLo - carHi > CAR_INTERSECTION_MARGIN_METERS) return VERDICT_BEFORE;
        if (turnFine && carFine && Math.abs(turnLo - carLo) <= Math.max(40.0f, 0.25f * turnLo)) return VERDICT_TURN;
        if (carLo - turnHi > CAR_INTERSECTION_MARGIN_METERS) return VERDICT_PAST;
        return carFine ? VERDICT_UNSURE : VERDICT_NONE;
    }

    private static long sRangeKey = Long.MIN_VALUE;
    private static int sRangeVerdict = VERDICT_NONE;

    /**
     * The current car junction's verdict for an app that sends no lanes (rangeVerdictFor): the app's
     * distance as TurnFormat.turnRange() gives it, the car's as a point in feet or metres and a step
     * either way in tenths. Before, at the turn and past hold for the junction's epoch and the
     * maneuver (tm[1], TurnFormat's count) as junctionVerdict's do, and so does unsure taken on two
     * points; unsure with either distance a range is taken again at each build, so a distance that
     * sharpens (a step edge, the app's fine reading) can still decide, while two readings a moment
     * apart can't turn an unsure junction into the turn.
     */
    static int rangeVerdict(int[] tm) {
        try {
            int gen = tm != null ? tm[1] : TurnFormat.maneuverGen();
            long key;
            synchronized (VERDICT_LOCK) {
                byte[] car = sLatestCarFrame;
                if (car == null || car.length < 2 || (car[1] & 0xff) == 0) return VERDICT_NONE;
                key = ((long) sCarJunctionEpoch << 32) | (gen & 0xffffffffL);
                if (key == sRangeKey) return sRangeVerdict;
            }
            float[] turn = tm != null ? TurnFormat.turnRange() : null;
            int v;
            float carM, carStep;
            boolean fine;
            synchronized (VERDICT_LOCK) {
                byte[] car = sLatestCarFrame;
                if (car == null || car.length < 2 || (car[1] & 0xff) == 0
                        || key != (((long) sCarJunctionEpoch << 32) | (gen & 0xffffffffL))) {
                    return VERDICT_NONE;
                }
                long now = now();
                carM = sLatestCarDistMeters;
                fine = sLatestCarDistFine;
                carStep = fine ? 0.0f : sLatestCarDistStep;
                if (turn == null || (int) turn[3] != gen || carM < 0 || now - sLatestCarFrameTime > CAR_LANES_FRESH_MS
                        || now - sLatestCarDistTime > CAR_LANES_FRESH_MS) {
                    v = VERDICT_NONE;
                } else {
                    v = rangeVerdictFor(turn[0], turn[1], turn[2] > 0.0f, carM - carStep, carM + carStep, fine);
                }
                if (v == VERDICT_BEFORE || v == VERDICT_TURN || v == VERDICT_PAST
                        || (v == VERDICT_UNSURE && fine && turn[2] > 0.0f)) {
                    sRangeKey = key;
                    sRangeVerdict = v;
                }
            }
            return v;
        } catch (Throwable t) {
            return VERDICT_NONE;
        }
    }

    /** For tests: rangeVerdict on TurnFormat's current turn, or on tm. */
    public static int rangeVerdictForTest() {
        return rangeVerdict(TurnFormat.turnMeters());
    }

    public static int rangeVerdictForTest(int[] tm) {
        return rangeVerdict(tm);
    }

    /** For tests: the current junction's verdict, taken now if it can be. */
    public static int junctionVerdictForTest() {
        return junctionVerdict(TurnFormat.turnMeters());
    }

    /** For tests: the verdict against a given {Google's metres, maneuver count, display metres}. */
    public static int junctionVerdictForTest(int[] tm) {
        return junctionVerdict(tm);
    }

    public static boolean hasCarLanesActive() {
        byte[] carFrame = sLatestCarFrame;
        return carFrame != null && carFrame.length >= 2 && (carFrame[1] & 0xff) > 0;
    }

    public static float getLatestCarDistMeters() {
        return sLatestCarDistMeters;
    }

    public static int getCarJunctionEpoch() {
        return sCarJunctionEpoch;
    }

    /** A junction's verdict is taken while its lane frame and distance are this fresh; then it holds. */
    static final long CAR_LANES_FRESH_MS = 5000;

    private static volatile byte[] sLatestCarFrame = null;
    private static volatile long sLatestCarFrameTime = 0;
    private static volatile float sLatestCarDistMeters = -1f;
    private static volatile long sLatestCarDistTime = 0;
    /** The car's junction distance came in its fine steps (feet or metres), not tenths of a mile or km. */
    private static volatile boolean sLatestCarDistFine = false;
    /** The car's distance step when it is in tenths (of a mile or km), else 0. */
    private static volatile float sLatestCarDistStep = 0.0f;

    private static volatile boolean sCarAllActive = false;

    /** What the lane box's distance is: none (an empty box), a car junction's own, or the turn's (the card's). */
    public static final int BOX_EMPTY = 0, BOX_JUNCTION = 1, BOX_TURN = 2;
    private static volatile int sBoxKind = BOX_EMPTY;
    /** Google's lanes for the turn show from this far on (0.3 mi), or at the car's junction for the turn. */
    public static final int TURN_LANES_METERS = 483;
    /** Google's lanes showed for this maneuver (TurnFormat's count): they stay up to the window's exit margin past TURN_LANES_METERS. */
    private static volatile boolean sTurnLanesDue = false;
    private static volatile int sTurnLanesGen = Integer.MIN_VALUE;

    private static volatile BroadcastReceiver sCarLanesReceiver = null;
    private static volatile Context sAppContext = null;
    private static volatile Long sMockNow = null;

    private static long now() {
        Long m = sMockNow;
        return m != null ? m.longValue() : SystemClock.uptimeMillis();
    }

    public static void setMockNowForTest(Long nowMs) {
        sMockNow = nowMs;
    }

    /** A system property, or "" when it is unset or can't be read. The process's first read is logged once. */
    static String prop(String key) {
        String value = "";
        String failed = null;
        try {
            Method get = sPropGet;
            if (get == null) {
                get = Class.forName("android.os.SystemProperties").getMethod("get", String.class, String.class);
                sPropGet = get;
            }
            Object v = get.invoke(null, key, "");
            if (v != null) value = v.toString().trim();
        } catch (Throwable t) {
            failed = t.getClass().getSimpleName();
        }
        if (!sPropLogged) {
            sPropLogged = true;
            try {
                Log.i(TAG, failed == null ? "first property read: " + key + "=" + value
                        : "first property read failed: " + key + " (" + failed + ")");
            } catch (Throwable ignored) {}
        }
        return value;
    }

    /** Switch persist.eg.<name>: on when 1. */
    static boolean switchOn(String name) {
        return "1".equals(prop("persist.eg." + name));
    }

    /** <GPM's files folder>/evergreen (read-only path resolution without creating directories). */
    static File appEvergreenDir() {
        File files = null;
        try {
            Context c = sAppContext;
            if (c == null) c = currentApplication();
            if (c != null) files = c.getFilesDir();
        } catch (Throwable t) {}
        if (files == null) files = new File("/data/data/" + PKG + "/files");
        return new File(files, "evergreen");
    }

    private static Context currentApplication() {
        try {
            return (Context) Class.forName("android.app.ActivityThread").getMethod("currentApplication").invoke(null);
        } catch (Throwable t) {
            return null;
        }
    }

    // Testing hooks
    public static void resetSwitchCachesForTest() {
        sLastNightHoldCheckTime = Long.MIN_VALUE / 4;
        sLastCarLanesCheckTime = 0;
        sLastLaneBoxCheckTime = Long.MIN_VALUE / 4;
    }

    public static String bytesToHex(byte[] bytes, int start, int length) {
        if (bytes == null || start >= bytes.length) return "";
        int end = Math.min(start + length, bytes.length);
        char[] hex = new char[(end - start) * 2];
        for (int i = start; i < end; i++) {
            int v = bytes[i] & 0xFF;
            hex[(i - start) * 2] = HEX_CHARS[v >>> 4];
            hex[(i - start) * 2 + 1] = HEX_CHARS[v & 0x0F];
        }
        return new String(hex);
    }

    public static byte[] hexToBytes(String s) {
        if (s == null) return null;
        int len = s.length();
        byte[] data = new byte[len / 2];
        for (int i = 0; i < len; i += 2) {
            int h = Character.digit(s.charAt(i), 16);
            int l = Character.digit(s.charAt(i + 1), 16);
            if (h < 0 || l < 0) return null;
            data[i / 2] = (byte) ((h << 4) + l);
        }
        return data;
    }

    public static int laneByte(String s, int offset) {
        if (s == null || offset + 2 > s.length()) return -1;
        try {
            return Integer.parseInt(s.substring(offset, offset + 2), 16);
        } catch (Throwable t) {
            return -1;
        }
    }

    private static int readVarint(byte[] buf, int offset) {
        int val = 0;
        int shift = 0;
        int i = offset;
        while (i < buf.length) {
            byte b = buf[i++];
            val |= (b & 0x7F) << shift;
            shift += 7;
            if ((b & 0x80) == 0) break;
        }
        return val;
    }

    private static int skipVarint(byte[] buf, int offset) {
        int i = offset;
        while (i < buf.length) {
            byte b = buf[i++];
            if ((b & 0x80) == 0) break;
        }
        return i;
    }

    /**
     * The keys of the dump's destinations (field 2, each with its address in field 1), in order: a
     * hash of the address's bytes (never 0), 0 when an entry has none. Only whole entries count (a dump
     * can be cut short); the addresses are not kept.
     */
    static int[] destinationKeys(byte[] data) {
        List<Integer> keys = new ArrayList<Integer>();
        int idx = 0;
        while (idx < data.length) {
            int tag = readVarint(data, idx);
            idx = skipVarint(data, idx);
            int fn = tag >>> 3, wt = tag & 7;
            if (wt == 0) {
                idx = skipVarint(data, idx);
            } else if (wt == 2) {
                int len = readVarint(data, idx);
                idx = skipVarint(data, idx);
                if (len < 0 || len > data.length - idx) break;
                if (fn == 2) {
                    int key = 0, d = idx, end = idx + len;
                    while (d < end) {
                        int dtag = readVarint(data, d);
                        d = skipVarint(data, d);
                        int dwt = dtag & 7;
                        if (dwt == 0) {
                            d = skipVarint(data, d);
                        } else if (dwt == 2) {
                            int dlen = readVarint(data, d);
                            d = skipVarint(data, d);
                            if (dlen < 0 || dlen > end - d) break;
                            if ((dtag >>> 3) == 1) {
                                key = 1;
                                for (int i = d; i < d + dlen; i++) key = 31 * key + data[i];
                                if (key == 0) key = 1;
                            }
                            d += dlen;
                        } else if (dwt == 1) {
                            d += 8;
                        } else if (dwt == 5) {
                            d += 4;
                        } else {
                            break;
                        }
                    }
                    keys.add(key);
                }
                idx += len;
            } else if (wt == 1) {
                idx += 8;
            } else if (wt == 5) {
                idx += 4;
            } else {
                break;
            }
        }
        int[] out = new int[keys.size()];
        for (int i = 0; i < out.length; i++) out[i] = keys.get(i);
        return out;
    }

    // --- S Blob parsing (Event 33) ---
    public static void onNavDump(String navdump) {
        try {
            if (navdump == null || !navdump.startsWith("S ")) {
                return;
            }
            int firstSpace = navdump.indexOf(' ');
            int secondSpace = navdump.indexOf(' ', firstSpace + 1);
            if (secondSpace < 0) return;
            String hexStr = navdump.substring(secondSpace + 1).trim();
            byte[] data = hexToBytes(hexStr);
            if (data == null || data.length == 0) return;
            try {
                // a long message arrives cut: fewer bytes than its length says
                int declared = Integer.parseInt(navdump.substring(firstSpace + 1, secondSpace));
                TurnFormat.onDestinationKeys(destinationKeys(data), data.length < declared);
            } catch (Throwable t) {
                // the stop flag keeps its "1"
            }

            // Find field 1 (Step)
            int idx = 0;
            int stepStart = -1;
            int stepLen = -1;
            while (idx < data.length) {
                int tag = readVarint(data, idx);
                idx = skipVarint(data, idx);
                int fn = tag >>> 3;
                int wt = tag & 7;
                if (wt == 0) {
                    idx = skipVarint(data, idx);
                } else if (wt == 2) {
                    int len = readVarint(data, idx);
                    idx = skipVarint(data, idx);
                    if (fn == 1) {
                        stepStart = idx;
                        stepLen = len;
                        break;
                    }
                    idx += len;
                } else if (wt == 1) {
                    idx += 8;
                } else if (wt == 5) {
                    idx += 4;
                } else {
                    break;
                }
            }

            if (stepStart < 0 || stepLen <= 0) return;

            // Inside Step, scan for field 3 (Lane, repeated)
            idx = stepStart;
            int stepEnd = Math.min(stepStart + stepLen, data.length);
            List<List<LaneDir>> stepLanes = new ArrayList<List<LaneDir>>();
            int mType = -1, mExit = -1, mAngle = -1;
            String stepRoad = null, stepCue = null;

            while (idx < stepEnd) {
                int tag = readVarint(data, idx);
                idx = skipVarint(data, idx);
                int fn = tag >>> 3;
                int wt = tag & 7;
                if (wt == 0) {
                    idx = skipVarint(data, idx);
                } else if (wt == 2) {
                    int len = readVarint(data, idx);
                    idx = skipVarint(data, idx);
                    if (fn == 3) {
                        int lidx = idx;
                        int lend = Math.min(idx + len, stepEnd);
                        List<LaneDir> dirs = new ArrayList<LaneDir>();
                        while (lidx < lend) {
                            int ltag = readVarint(data, lidx);
                            lidx = skipVarint(data, lidx);
                            int lfn = ltag >>> 3;
                            int lwt = ltag & 7;
                            if (lwt == 0) {
                                lidx = skipVarint(data, lidx);
                            } else if (lwt == 2) {
                                int dlen = readVarint(data, lidx);
                                lidx = skipVarint(data, lidx);
                                if (lfn == 1) {
                                    int didx = lidx;
                                    int dend = Math.min(lidx + dlen, lend);
                                    int shape = 0;
                                    boolean hl = false;
                                    while (didx < dend) {
                                        int dtag = readVarint(data, didx);
                                        didx = skipVarint(data, didx);
                                        int dfn = dtag >>> 3;
                                        int dwt = dtag & 7;
                                        if (dwt == 0) {
                                            int v = readVarint(data, didx);
                                            didx = skipVarint(data, didx);
                                            if (dfn == 1) shape = v;
                                            else if (dfn == 2) hl = (v != 0);
                                        } else if (dwt == 2) {
                                            int skipL = readVarint(data, didx);
                                            didx = skipVarint(data, didx) + skipL;
                                        } else if (dwt == 1) {
                                            didx += 8;
                                        } else if (dwt == 5) {
                                            didx += 4;
                                        } else {
                                            break;
                                        }
                                    }
                                    dirs.add(new LaneDir(shape, hl));
                                }
                                lidx += dlen;
                            } else if (lwt == 1) {
                                lidx += 8;
                            } else if (lwt == 5) {
                                lidx += 4;
                            } else {
                                break;
                            }
                        }
                        stepLanes.add(dirs);
                    } else if (fn == 1) {
                        // The maneuver: 1 type (the Car App Library's Maneuver.TYPE_*), 2 roundabout exit
                        // number, 3 roundabout angle
                        int midx = idx, mend = Math.min(idx + len, stepEnd);
                        while (midx < mend) {
                            int mtag = readVarint(data, midx);
                            midx = skipVarint(data, midx);
                            int mfn = mtag >>> 3, mwt = mtag & 7;
                            if (mwt == 0) {
                                int v = readVarint(data, midx);
                                midx = skipVarint(data, midx);
                                if (mfn == 1) mType = v;
                                else if (mfn == 2) mExit = v;
                                else if (mfn == 3) mAngle = v;
                            } else if (mwt == 2) {
                                int skipM = readVarint(data, midx);
                                midx = skipVarint(data, midx) + skipM;
                            } else if (mwt == 1) {
                                midx += 8;
                            } else if (mwt == 5) {
                                midx += 4;
                            } else {
                                break;
                            }
                        }
                    } else if (fn == 2 && stepRoad == null) {
                        // The road: 1 its name
                        stepRoad = firstString(data, idx, Math.min(idx + len, stepEnd));
                    } else if (fn == 4 && stepCue == null) {
                        // The cue: 1 its lines (the instruction is the first)
                        stepCue = firstString(data, idx, Math.min(idx + len, stepEnd));
                    }
                    idx += len;
                } else if (wt == 1) {
                    idx += 8;
                } else if (wt == 5) {
                    idx += 4;
                } else {
                    break;
                }
            }

            TurnFormat.onStepText(stepRoad, stepCue);
            // The ways the step's lanes point, for the turn view's side roads (whatever the switches,
            // as its maneuver; none when the step has no lanes), with the step's maneuver type that
            // ties them to its callback
            int laneBits = 0;
            for (int i = 0; i < stepLanes.size(); i++) {
                List<LaneDir> lane = stepLanes.get(i);
                for (int j = 0; j < lane.size(); j++) laneBits |= TurnFormat.laneSideBit(lane.get(j).shape);
            }
            TurnFormat.onStepLanes(laneBits, mType);
            // The step's lanes are for the lane box only; the maneuver feeds TurnFormat whatever the switches
            sLastStepLanes = !stepLanes.isEmpty() && isLaneBoxEnabled() ? stepLanes : null;
            Set<String> lit = getGoogleHighlightedDirections(stepLanes);
            boolean slightOnly = lit != null && !lit.contains("S") && (lit.contains("sl") || lit.contains("sr"));
            TurnFormat.onRawManeuver(mType, mExit, mAngle, slightOnly);
        } catch (Throwable t) {
            // Never throw
        }
    }

    /** A message's first field 1 as UTF-8 text, between start and end of data; null without one. */
    static String firstString(byte[] data, int start, int end) {
        int i = start;
        while (i < end) {
            int tag = readVarint(data, i);
            i = skipVarint(data, i);
            int fn = tag >>> 3, wt = tag & 7;
            if (wt == 0) {
                i = skipVarint(data, i);
            } else if (wt == 2) {
                int len = readVarint(data, i);
                i = skipVarint(data, i);
                if (len < 0 || i + len > end) return null;
                if (fn == 1) {
                    try {
                        return new String(data, i, len, "UTF-8");
                    } catch (java.io.UnsupportedEncodingException e) {
                        return null;
                    }
                }
                i += len;
            } else if (wt == 1) {
                i += 8;
            } else if (wt == 5) {
                i += 4;
            } else {
                return null;
            }
        }
        return null;
    }

    // --- Google lane frame builder with 2-bit per piece encoding ---
    private static byte[] buildGoogleLaneFrame(String laneHex, byte[] stockFrame, List<List<LaneDir>> stepLanes) {
        try {
            if (laneHex == null || laneHex.length() < 2 || stockFrame == null || stockFrame.length < 81) {
                return stockFrame;
            }
            int numLanes = laneByte(laneHex, 0);
            if (numLanes <= 0 || numLanes > 8) {
                return stockFrame;
            }

            int[] nativeStatus = new int[numLanes];
            int[][] nativePcs = new int[numLanes][];
            for (int k = 0; k < numLanes; k++) {
                int st = laneByte(laneHex, 2 + k * 8);
                int p0 = laneByte(laneHex, 4 + k * 8);
                int p1 = laneByte(laneHex, 6 + k * 8);
                int p2 = laneByte(laneHex, 8 + k * 8);
                if (st < 0 || p0 < 0 || p1 < 0 || p2 < 0) {
                    return stockFrame;
                }
                nativeStatus[k] = st;
                int count = (p0 > 0 ? 1 : 0) + (p1 > 0 ? 1 : 0) + (p2 > 0 ? 1 : 0);
                int[] pcs = new int[count];
                int c = 0;
                if (p0 > 0) pcs[c++] = p0;
                if (p1 > 0) pcs[c++] = p1;
                if (p2 > 0) pcs[c++] = p2;
                nativePcs[k] = pcs;
            }

            boolean useS = false;
            if (stepLanes != null && stepLanes.size() == numLanes) {
                boolean matchDirs = true;
                for (int k = 0; k < numLanes; k++) {
                    if (stepLanes.get(k).size() != nativePcs[k].length) {
                        matchDirs = false;
                        break;
                    }
                }
                useS = matchDirs;
            }

            byte[] outFrame = new byte[81];
            outFrame[0] = (byte) 0xf1;
            outFrame[1] = (byte) numLanes;
            outFrame[2] = 0;

            if (useS) {
                boolean hasAnyHl = false;
                for (int k = 0; k < numLanes; k++) {
                    for (LaneDir d : stepLanes.get(k)) {
                        if (d.highlighted) {
                            hasAnyHl = true;
                            break;
                        }
                    }
                    if (hasAnyHl) break;
                }

                for (int k = 0; k < numLanes; k++) {
                    List<LaneDir> dirs = stepLanes.get(k);
                    int[] pcs = nativePcs[k];
                    if (dirs.size() == 1) {
                        int col = (!hasAnyHl || dirs.get(0).highlighted) ? 0x01 : 0x03;
                        outFrame[3 + k] = (byte) col;
                        outFrame[19 + 3 * k] = (byte) pcs[0];
                        outFrame[20 + 3 * k] = 0;
                        outFrame[21 + 3 * k] = 0;
                    } else if (dirs.size() == 2) {
                        int shape0 = dirs.get(0).shape;
                        int shape1 = dirs.get(1).shape;
                        if ((shape0 == 1 && shape1 == 5) || (shape0 == 5 && shape1 == 1)) {
                            LaneDir stDir = (shape0 == 1) ? dirs.get(0) : dirs.get(1);
                            LaneDir rtDir = (shape0 == 5) ? dirs.get(0) : dirs.get(1);
                            int stCol = (!hasAnyHl || stDir.highlighted) ? 0x01 : 0x03;
                            int rtCol = (!hasAnyHl || rtDir.highlighted) ? 0x01 : 0x03;
                            int status = stCol | (rtCol << 2);
                            outFrame[3 + k] = (byte) status;
                            outFrame[19 + 3 * k] = 0x10;
                            outFrame[20 + 3 * k] = 0x12;
                            outFrame[21 + 3 * k] = 0;
                        } else if ((shape0 == 1 && shape1 == 4) || (shape0 == 4 && shape1 == 1)) {
                            LaneDir stDir = (shape0 == 1) ? dirs.get(0) : dirs.get(1);
                            LaneDir ltDir = (shape0 == 4) ? dirs.get(0) : dirs.get(1);
                            int stCol = (!hasAnyHl || stDir.highlighted) ? 0x01 : 0x03;
                            int ltCol = (!hasAnyHl || ltDir.highlighted) ? 0x01 : 0x03;
                            int status = stCol | (ltCol << 2);
                            outFrame[3 + k] = (byte) status;
                            outFrame[19 + 3 * k] = 0x09;
                            outFrame[20 + 3 * k] = 0x0c;
                            outFrame[21 + 3 * k] = 0;
                        } else {
                            int hlCount = (dirs.get(0).highlighted ? 1 : 0) + (dirs.get(1).highlighted ? 1 : 0);
                            int chosenPiece;
                            int col;
                            if (hlCount == 1) {
                                int hlIdx = dirs.get(0).highlighted ? 0 : 1;
                                chosenPiece = pcs[hlIdx];
                                col = 0x01;
                            } else {
                                chosenPiece = pcs[0];
                                boolean anyHl = (hlCount > 0);
                                col = (!hasAnyHl || anyHl) ? 0x01 : 0x03;
                            }
                            outFrame[3 + k] = (byte) col;
                            outFrame[19 + 3 * k] = (byte) chosenPiece;
                            outFrame[20 + 3 * k] = 0;
                            outFrame[21 + 3 * k] = 0;
                        }
                    } else {
                        int hlCount = 0;
                        int hlIdx = -1;
                        for (int d = 0; d < dirs.size(); d++) {
                            if (dirs.get(d).highlighted) {
                                hlCount++;
                                hlIdx = d;
                            }
                        }
                        int chosenPiece;
                        int col;
                        if (hlCount == 1) {
                            chosenPiece = pcs[hlIdx];
                            col = 0x01;
                        } else {
                            chosenPiece = pcs[0];
                            boolean anyHl = (hlCount > 0);
                            col = (!hasAnyHl || anyHl) ? 0x01 : 0x03;
                        }
                        outFrame[3 + k] = (byte) col;
                        outFrame[19 + 3 * k] = (byte) chosenPiece;
                        outFrame[20 + 3 * k] = 0;
                        outFrame[21 + 3 * k] = 0;
                    }
                }
                return outFrame;
            } else {
                boolean hasAny02 = false;
                for (int k = 0; k < numLanes; k++) {
                    if (nativeStatus[k] == 2) {
                        hasAny02 = true;
                        break;
                    }
                }
                for (int k = 0; k < numLanes; k++) {
                    int col = hasAny02 ? ((nativeStatus[k] == 2) ? 0x01 : 0x03) : 0x01;
                    outFrame[3 + k] = (byte) col;
                    outFrame[19 + 3 * k] = (byte) (nativePcs[k].length > 0 ? nativePcs[k][0] : 0);
                    outFrame[20 + 3 * k] = 0;
                    outFrame[21 + 3 * k] = 0;
                }
                return outFrame;
            }
        } catch (Throwable t) {
            return stockFrame;
        }
    }

    // Directions per piece code:
    // {S}: 0x01, 0x09, 0x10, 0x1e, 0x0f, 0x25
    // {sl}: 0x08, 0x0d
    // {sr}: 0x02, 0x13, 0x21
    // {L}: 0x07, 0x0c
    // {R}: 0x03, 0x12, 0x20
    // {L, U}: 0x0a, 0x0e, 0x27, 0x38
    // Returns: 1 for white (01), 3 for grey (11), -1 for undecoded
    private static int colorCarPiece(int code, Set<String> H) {
        String dir = carPieceDir(code);
        if (dir == null) return -1; // undecoded
        return H.contains(dir) ? 0x01 : 0x03; // white : grey
    }

    /** The direction of one of the car's lane pieces (S, sl, sr, L, R, U), or null for a code not known. */
    static String carPieceDir(int code) {
        String dir;
        switch (code) {
            case 0x01: case 0x09: case 0x10: case 0x16: case 0x25: case 0x2a: case 0x2f:
                dir = "S";
                break;
            case 0x08: case 0x0d: case 0x0f: case 0x1d: case 0x1e: case 0x26: case 0x30:
                dir = "sl";
                break;
            case 0x02: case 0x13: case 0x15: case 0x17: case 0x21: case 0x2b: case 0x34:
                dir = "sr";
                break;
            case 0x06: case 0x07: case 0x0b: case 0x0c: case 0x0e: case 0x1b: case 0x1c: case 0x1f: case 0x27: case 0x28: case 0x31: case 0x32:
                dir = "L";
                break;
            case 0x03: case 0x04: case 0x11: case 0x12: case 0x14: case 0x18: case 0x19: case 0x20: case 0x2c: case 0x2d: case 0x35: case 0x36:
                dir = "R";
                break;
            case 0x05: case 0x0a: case 0x1a: case 0x22: case 0x23: case 0x24: case 0x29: case 0x2e: case 0x33: case 0x37: case 0x38: case 0x39:
                dir = "U";
                break;
            default:
                return null;
        }
        return dir;
    }

    /** One of the car's lane pieces that goes sharp left or sharp right (carPieceDir gives L or R). */
    private static boolean isSharpPiece(int code) {
        switch (code) {
            case 0x06: case 0x0b: case 0x1b: case 0x28: case 0x32: // sharp left
            case 0x04: case 0x11: case 0x19: case 0x2d: case 0x36: // sharp right
                return true;
            default:
                return false;
        }
    }

    /**
     * lit (carLanesToward's frame) with one arrow a side in the lanes that go both plainly and
     * sharply to it: plain or sharp turns share a direction (L, R), so both pieces are white there.
     * sharpL and sharpR: the kind to keep on that side, or null to leave its pieces alone. A lane
     * with only one of the two keeps it, whichever it is.
     */
    private static byte[] oneTurnPiece(byte[] lit, Boolean sharpL, Boolean sharpR) {
        if (lit == null || (sharpL == null && sharpR == null)) return lit;
        byte[] out = lit.clone();
        int n = out[1] & 0xff;
        for (int k = 0; k < n; k++) {
            int status = out[3 + k] & 0xff;
            for (int side = 0; side < 2; side++) {
                Boolean sharp = side == 0 ? sharpL : sharpR;
                if (sharp == null) continue;
                String dir = side == 0 ? "L" : "R";
                int keep = 0, drop = 0, i = 0;
                for (int j = 0; j < 3; j++) {
                    int code = out[19 + 3 * k + j] & 0xff;
                    if (code == 0) continue;
                    if (dir.equals(carPieceDir(code)) && ((status >> (2 * i)) & 3) == 0x01) {
                        if (isSharpPiece(code) == sharp.booleanValue()) keep++;
                        else drop |= 0x03 << (2 * i);
                    }
                    i++;
                }
                if (keep > 0) status |= drop;
            }
            out[3 + k] = (byte) status;
        }
        return out;
    }

    /**
     * Whether the app's highlighted turns to one side are sharp ones (shape sharp) or plain ones
     * (shape plain); null when it highlights both kinds, or neither.
     */
    private static Boolean highlightedSharp(List<List<LaneDir>> stepLanes, int plain, int sharp) {
        boolean p = false, s = false;
        for (List<LaneDir> lane : stepLanes) {
            for (LaneDir d : lane) {
                if (!d.highlighted) continue;
                if (d.shape == plain) p = true;
                if (d.shape == sharp) s = true;
            }
        }
        return p == s ? null : Boolean.valueOf(s);
    }

    /**
     * The car's lanes toward the app's highlighted directions h (carLanesToward), with the plain or
     * the sharp arrow of a lane that has both, as the app highlights it.
     */
    static byte[] carLanesTowardApp(byte[] carFrame, Set<String> h, List<List<LaneDir>> stepLanes) {
        try {
            return oneTurnPiece(carLanesToward(carFrame, h),
                    highlightedSharp(stepLanes, 4, 6), highlightedSharp(stepLanes, 5, 7));
        } catch (Throwable t) {
            return null;
        }
    }

    /** For tests: carLanesTowardApp with the app's own highlighted directions. */
    public static byte[] carLanesTowardAppForTest(byte[] carFrame, List<List<LaneDir>> stepLanes) {
        return carLanesTowardApp(carFrame, getGoogleHighlightedDirections(stepLanes), stepLanes);
    }

    /** The direction of one of the phone's lane shapes (S, sl, sr, L, R, U), or null for one not known. */
    static String phoneShapeDir(int shape) {
        switch (shape) {
            case 1: return "S";
            case 2: return "sl";
            case 3: return "sr";
            case 4:
            case 6: return "L";
            case 5:
            case 7: return "R";
            case 8:
            case 9: return "U";
            default: return null;
        }
    }

    private static Set<String> getGoogleHighlightedDirections(List<List<LaneDir>> stepLanes) {
        if (stepLanes == null || stepLanes.isEmpty()) return null;
        Set<String> set = new HashSet<String>();
        for (List<LaneDir> lane : stepLanes) {
            for (LaneDir d : lane) {
                if (d.highlighted) {
                    String dir = phoneShapeDir(d.shape);
                    if (dir != null) set.add(dir);
                }
            }
        }
        return set;
    }

    /**
     * The car's lanes coloured toward the app's highlighted directions (lit, carLanesToward's frame),
     * narrowed to the lanes the app picked: where the app highlights only some of the lanes going
     * that way (the middle of two straight lanes, say), the others go grey. Only when the two line
     * up: as many lanes, each lane sharing a direction with the app's lane in its place and going
     * the same of the highlighted directions as it (so both agree which lanes go the app's way), and
     * every lane the app picked lit already. Null where that doesn't hold or the app picked every
     * lit lane.
     */
    static byte[] carLanesPicked(byte[] lit, byte[] carFrame, List<List<LaneDir>> stepLanes) {
        try {
            if (lit == null || carFrame == null || stepLanes == null) return null;
            int n = carFrame[1] & 0xff;
            if (n <= 0 || n > 8 || stepLanes.size() != n || carFrame.length < 19 + 3 * n || lit.length < 19 + 3 * n) return null;
            Set<String> h = getGoogleHighlightedDirections(stepLanes);
            if (h == null || h.isEmpty()) return null;
            boolean[] picked = new boolean[n];
            int pickedCount = 0;
            for (int k = 0; k < n; k++) {
                Set<String> app = new HashSet<String>();
                for (LaneDir d : stepLanes.get(k)) {
                    String dir = phoneShapeDir(d.shape);
                    if (dir == null) return null;
                    app.add(dir);
                    if (d.highlighted) picked[k] = true;
                }
                Set<String> car = new HashSet<String>();
                for (int j = 0; j < 3; j++) {
                    int code = carFrame[19 + 3 * k + j] & 0xff;
                    if (code == 0) continue;
                    String dir = carPieceDir(code);
                    if (dir == null) return null;
                    car.add(dir);
                }
                Set<String> shared = new HashSet<String>(car);
                shared.retainAll(app);
                if (shared.isEmpty()) return null;
                Set<String> carH = new HashSet<String>(car), appH = new HashSet<String>(app);
                carH.retainAll(h);
                appH.retainAll(h);
                if (!carH.equals(appH)) return null;
                if (picked[k]) pickedCount++;
            }
            int litCount = 0;
            for (int k = 0; k < n; k++) {
                boolean white = laneHasWhite(lit, k);
                if (picked[k] && !white) return null;
                if (white) litCount++;
            }
            if (pickedCount == 0 || pickedCount >= litCount) return null;
            byte[] out = lit.clone();
            for (int k = 0; k < n; k++) {
                if (picked[k]) continue;
                int status = 0, i = 0;
                for (int j = 0; j < 3; j++) {
                    if ((out[19 + 3 * k + j] & 0xff) == 0) continue;
                    status |= 0x03 << (2 * i);
                    i++;
                }
                out[3 + k] = (byte) status;
            }
            return out;
        } catch (Throwable t) {
            return null;
        }
    }

    /** A lane of a frame has a white piece. */
    private static boolean laneHasWhite(byte[] frame, int k) {
        int st = frame[3 + k] & 0xff, i = 0;
        for (int j = 0; j < 3; j++) {
            if ((frame[19 + 3 * k + j] & 0xff) == 0) continue;
            if (((st >> (2 * i)) & 3) == 0x01) return true;
            i++;
        }
        return false;
    }

    /** For tests: carLanesPicked. */
    public static byte[] carLanesPickedForTest(byte[] lit, byte[] carFrame, List<List<LaneDir>> stepLanes) {
        return carLanesPicked(lit, carFrame, stepLanes);
    }

    /** The phone's lanes, built at once on the calling thread (sendLanes builds them on the cluster handler). */
    public static byte[] buildLaneFrame(String laneHex, byte[] stockFrame) {
        PhoneLanes in = new PhoneLanes(laneHex, stockFrame, sLastStepLanes, sLaneGen);
        sLastPhoneLanes = in;
        return build(in);
    }

    /**
     * Google's lanes for the turn are due: the display's metres (tm[2], tm: TurnFormat.turnMeters())
     * within TURN_LANES_METERS, or within the window's exit margin past it once they showed for
     * this maneuver, so a distance stepping back across 0.3 mi doesn't take them away for a report.
     */
    private static boolean turnLanesDue(int[] tm) {
        if (tm == null || tm[2] < 0) {
            sTurnLanesDue = false;
            return false;
        }
        if (tm[1] != sTurnLanesGen) {
            sTurnLanesGen = tm[1];
            sTurnLanesDue = false;
        }
        boolean due = tm[2] <= TURN_LANES_METERS
                || (sTurnLanesDue && tm[2] <= TURN_LANES_METERS + TurnFormat.WINDOW_EXIT_MARGIN_METERS);
        sTurnLanesDue = due;
        return due;
    }

    private static byte[] build(PhoneLanes in) {
        int[] tm = TurnFormat.turnMeters();
        int verdict = junctionVerdict(tm);
        int range = hasLanes(in.google()) ? VERDICT_NONE : rangeVerdict(tm);
        return build(in, tm, verdict, range, turnLanesDue(tm));
    }

    /**
     * The box waits for the turn display's next frame, keeping what it shows, while that display
     * holds its frame (a new maneuver before its distance, the next maneuver's distance first, the
     * placeholder after a reroute): the turn's lanes and distance stay with the card. A car junction
     * (shown, or now in the car's frame) is followed meanwhile, once the turn's distance is known.
     */
    private static boolean boxWaits() {
        if (!TurnFormat.isHoldPending()) return false;
        boolean junction = hasCarLanesActive() || sBoxKind == BOX_JUNCTION;
        return !junction || TurnFormat.turnMeters() == null;
    }

    /**
     * The lane box, like the car's own navigation near a turn: each car junction on the way shows
     * its lanes (straight on lit) with its own distance, the box is empty between them, and the
     * turn's lanes show from 0.3 mi or at the car's junction for the turn, with the card's distance.
     * In order:
     * 1. the car's junction is before the turn (verdict): its lanes, straight pieces lit and the rest
     *    grey (every piece lit if that can't be read), with its own distance;
     * 2. it is at the turn: with the app's lanes, the car's pieces coloured by the app's highlighted
     *    directions (the plain or the sharp arrow where a lane has both: carLanesTowardApp), only in
     *    the lanes the app picked where its lanes line up with the car's (carLanesPicked); without, the pieces going the maneuver's way (carLanesAtTurn), else every
     *    piece lit; with the turn's distance. If the colouring fails with the app's lanes, those;
     * 3. no claim (no car junction, unsure, or not decided yet): the app's lanes with the turn's
     *    distance once the turn is within 0.3 mi (turnLanesDue);
     * 4. otherwise the box is empty.
     * An app that sends no lanes, with a car junction, goes by the range verdict (range:
     * rangeVerdict) instead: before, its lanes with the straight pieces lit; at the turn, the pieces
     * going the maneuver's way lit (carLanesAtTurn); past the turn, an empty box; where the junction
     * can't be placed, or a verdict's direction has no piece (before with no straight piece, at the
     * turn with none going the maneuver's way), its lanes with no piece lit. The turn's lanes with
     * the turn's distance, the others with the junction's.
     * car_lanes off: no car lanes anywhere (1, 2 and the car's lanes skipped).
     */
    private static byte[] build(PhoneLanes in, int[] tm, int verdict, int range, boolean due) {
        byte[] googleFrame = in.google();
        try {
            byte[] carFrame = sLatestCarFrame;
            float carM = sLatestCarDistMeters;
            boolean appLanes = hasLanes(googleFrame);
            boolean car = carFrame != null && carFrame.length >= 2 && (carFrame[1] & 0xff) > 0 && carM >= 0;
            boolean carLanes = car && isCarLanesEnabled();
            Set<String> H = null;
            byte[] chosen = null;
            int box = BOX_EMPTY;
            String mode = "none";

            if (!appLanes && car) {
                // An app without lanes: the car's lanes by where its junction is against the turn
                if (carLanes && range == VERDICT_BEFORE) {
                    chosen = carLanesToward(carFrame, STRAIGHT);
                    if (chosen == null) {
                        chosen = carLanesUnlit(carFrame);
                    }
                    box = BOX_JUNCTION;
                    mode = "car-all";
                } else if (carLanes && range == VERDICT_TURN) {
                    chosen = carLanesAtTurn(carFrame, sLatestCarDistFine, TurnFormat.laneTurn());
                    if (chosen == null) {
                        chosen = carLanesUnlit(carFrame);
                    }
                    box = BOX_TURN;
                    mode = "car-all";
                } else if (range == VERDICT_PAST) {
                    // past the turn: an empty box
                } else if (carLanes && carFresh()) {
                    chosen = carLanesUnlit(carFrame);
                    box = BOX_JUNCTION;
                    mode = "car-all";
                }
            } else if (carLanes && verdict == VERDICT_BEFORE) {
                chosen = carLanesEverywhere(carFrame, true);
                box = BOX_JUNCTION;
                mode = "car-all";
            } else if (carLanes && verdict == VERDICT_TURN) {
                box = BOX_TURN;
                if (appLanes) {
                    H = getGoogleHighlightedDirections(in.stepLanes);
                    if (H != null && !H.isEmpty()) chosen = carLanesTowardApp(carFrame, H, in.stepLanes);
                    if (chosen != null) {
                        mode = "car";
                        byte[] picked = carLanesPicked(chosen, carFrame, in.stepLanes);
                        if (picked != null) {
                            chosen = picked;
                        }
                    } else {
                        chosen = googleFrame;
                        mode = "google";
                    }
                } else {
                    chosen = carLanesAtTurn(carFrame, sLatestCarDistFine, TurnFormat.laneTurn());
                    if (chosen == null) {
                        chosen = carLanesEverywhere(carFrame, false);
                    }
                    mode = "car-all";
                }
            } else {
                if (carLanes && !appLanes && carFresh()) {
                    chosen = carLanesEverywhere(carFrame, false);
                    box = BOX_JUNCTION;
                    mode = "car-all";
                } else if (appLanes && due) {
                    chosen = googleFrame;
                    box = BOX_TURN;
                    mode = "google";
                }
            }
            if (chosen == null) {
                chosen = EMPTY_LANE_FRAME.clone();
                box = BOX_EMPTY;
                mode = "none";
            }
            sCarAllActive = "car-all".equals(mode);
            sBoxKind = box;

            // In daylight the cluster's theme is white, so the lanes to use are blue there
            chosen = daylight(chosen);
            return chosen;
        } catch (Throwable t) {
            sCarAllActive = false;
            sBoxKind = BOX_EMPTY;
            return daylight(EMPTY_LANE_FRAME.clone());
        }
    }

    /** GPM's night mode as the car last set it (setNightMode): 1 night, 0 day, -1 not set yet. */
    private static volatile int sNight = -1;

    /**
     * frame as it shows in daylight: each piece coloured white (a direction to use) is blue instead,
     * since the cluster's day theme is white. Grey stays grey. At night, or before the car has said
     * which it is, frame is unchanged.
     */
    public static byte[] daylight(byte[] frame) {
        try {
            if (sNight != 0 || frame == null || frame.length < 3) return frame;
            int n = frame[1] & 0xff;
            if (n <= 0 || n > 8 || frame.length < 3 + n) return frame;
            byte[] out = frame.clone();
            for (int k = 0; k < n; k++) {
                int st = out[3 + k] & 0xff, blue = 0;
                for (int i = 0; i < 4; i++) {
                    int col = (st >> (2 * i)) & 0x03;
                    blue |= (col == 0x01 ? 0x02 : col) << (2 * i);
                }
                out[3 + k] = (byte) blue;
            }
            return out;
        } catch (Throwable t) {
            return frame;
        }
    }

    /** For tests: the night mode the car last set (1 night, 0 day, -1 not set). */
    public static void setNightForTest(int night) { sNight = night; }

    /**
     * The car's lane frame for a junction Google gives no lanes for. With straightThrough, straight
     * pieces are white and the rest grey (each piece coloured as for Google's highlighted directions,
     * with only straight highlighted); if a piece can't be decoded or nothing would be white, or without
     * straightThrough, every piece is white. Null for a frame that can't be read.
     */
    public static byte[] carLanesEverywhere(byte[] carFrame, boolean straightThrough) {
        try {
            int n = carFrame[1] & 0xff;
            if (n <= 0 || n > 8 || carFrame.length < 19 + 3 * n) return null;
            byte[] white = new byte[81];
            white[0] = (byte) 0xf1;
            white[1] = (byte) n;
            for (int k = 0; k < n; k++) {
                int wStatus = 0, i = 0;
                for (int j = 0; j < 3; j++) {
                    int code = carFrame[19 + 3 * k + j] & 0xff;
                    white[19 + 3 * k + j] = (byte) code;
                    if (code == 0) continue;
                    wStatus |= (0x01 << (2 * i));
                    i++;
                }
                white[3 + k] = (byte) wStatus;
            }
            byte[] coloured = null;
            if (straightThrough) {
                Set<String> straight = new HashSet<String>();
                straight.add("S");
                coloured = carLanesToward(carFrame, straight);
            }
            return coloured != null ? coloured : white;
        } catch (Throwable t) {
            return null;
        }
    }

    private static final Set<String> STRAIGHT = java.util.Collections.singleton("S");

    /** The car's lane frame with every piece grey: its lanes, none of them to use. Null for a frame that can't be read. */
    static byte[] carLanesUnlit(byte[] carFrame) {
        try {
            int n = carFrame[1] & 0xff;
            if (n <= 0 || n > 8 || carFrame.length < 19 + 3 * n) return null;
            byte[] out = new byte[81];
            out[0] = (byte) 0xf1;
            out[1] = (byte) n;
            for (int k = 0; k < n; k++) {
                int status = 0, i = 0;
                for (int j = 0; j < 3; j++) {
                    int code = carFrame[19 + 3 * k + j] & 0xff;
                    out[19 + 3 * k + j] = (byte) code;
                    if (code == 0) continue;
                    status |= 0x03 << (2 * i);
                    i++;
                }
                out[3 + k] = (byte) status;
            }
            return out;
        } catch (Throwable t) {
            return null;
        }
    }

    /** For tests: carLanesToward. */
    public static byte[] carLanesTowardForTest(byte[] carFrame, Set<String> dirs) {
        return carLanesToward(carFrame, dirs);
    }

    /**
     * The car's lane frame with each piece going one of dirs white and the others grey (as for
     * Google's highlighted directions); null for a frame that can't be read, a piece that can't be
     * decoded, or no piece going that way.
     */
    static byte[] carLanesToward(byte[] carFrame, Set<String> dirs) {
        try {
            int n = carFrame[1] & 0xff;
            if (n <= 0 || n > 8 || carFrame.length < 19 + 3 * n) return null;
            byte[] out = new byte[81];
            out[0] = (byte) 0xf1;
            out[1] = (byte) n;
            boolean anyWhite = false;
            for (int k = 0; k < n; k++) {
                int status = 0, i = 0;
                for (int j = 0; j < 3; j++) {
                    int code = carFrame[19 + 3 * k + j] & 0xff;
                    out[19 + 3 * k + j] = (byte) code;
                    if (code == 0) continue;
                    int col = colorCarPiece(code, dirs);
                    if (col < 0) return null;
                    if (col == 0x01) anyWhite = true;
                    status |= (col << (2 * i));
                    i++;
                }
                out[3 + k] = (byte) status;
            }
            return anyWhite ? out : null;
        } catch (Throwable t) {
            return null;
        }
    }

    /**
     * The car's lane directions for the app's maneuver at its own junction, most specific first
     * (the first that some piece goes is used): a turn or sharp turn R or L; a slight turn, keep,
     * ramp or fork sr or sl, then R or L; a U-turn U; straight on, a name change or a merge with
     * no side S. Null for anything else (roundabouts, other maneuvers, no side): no guidance.
     */
    public static String[] turnDirections(int event, int side) {
        boolean right = side == 2, left = side == 1;
        switch (event) {
            case 4: // TURN
            case 5: // SHARP_TURN
                return right ? new String[]{"R"} : left ? new String[]{"L"} : null;
            case 3: // SLIGHT_TURN, and the phone's keeps
            case 7: // ON_RAMP
            case 8: // OFF_RAMP
            case 9: // FORK
                return right ? new String[]{"sr", "R"} : left ? new String[]{"sl", "L"} : null;
            case 6: // U_TURN
                return new String[]{"U"};
            case 2: // NAME_CHANGE
            case 10: // MERGE
            case 14: // STRAIGHT
                return (right || left) ? null : new String[]{"S"};
            default:
                return null;
        }
    }

    /**
     * Lane guidance from the car's own lanes at the turn, for an app that sends none (the junction's
     * verdict says it is the turn's): the pieces going the maneuver's way white and the rest grey.
     * carFine: the car's distance is in feet or metres; in tenths of a mile or km (from about 300 m)
     * the verdict can't tell the turn's junction from one 100 m off it, so no guidance yet. turn is
     * TurnFormat.laneTurn() ({event, side, ...}, or null while the maneuver's distance isn't known).
     * Null (every piece lit instead) for a maneuver with no direction to give, or no piece going its
     * way: a wrong lane is worse than none.
     */
    public static byte[] carLanesAtTurn(byte[] carFrame, boolean carFine, int[] turn) {
        try {
            if (carFrame == null || turn == null || !carFine) return null;
            if (turn.length > 5 && turn[5] != 0) return carLanesForKeep(carFrame, turn[5] == 1);
            String[] dirs = turnDirections(turn[0], turn[1]);
            if (dirs == null) return null;
            Boolean sharp = Boolean.valueOf(turn[0] == 5); // SHARP_TURN: the sharp arrow, else the plain one
            for (String d : dirs) {
                Set<String> h = new HashSet<String>();
                h.add(d);
                byte[] out = oneTurnPiece(carLanesToward(carFrame, h), sharp, sharp);
                if (out != null) return out;
            }
            return null;
        } catch (Throwable t) {
            return null;
        }
    }

    /**
     * The car's lanes for the phone's keep (stay on that side, often straight on): the pieces slight
     * to that side white; else the straight pieces, of the lanes that don't also go the other way
     * when some lane is like that; never a turn, sharp turn or U-turn. Null as carLanesToward.
     */
    static byte[] carLanesForKeep(byte[] carFrame, boolean left) {
        try {
            Set<String> slight = new HashSet<String>();
            slight.add(left ? "sl" : "sr");
            byte[] out = carLanesToward(carFrame, slight);
            if (out != null) return out;
            Set<String> straight = new HashSet<String>();
            straight.add("S");
            out = carLanesToward(carFrame, straight);
            if (out == null) return null;
            int n = out[1] & 0xff;
            boolean[] other = new boolean[n];
            boolean[] hasS = new boolean[n];
            boolean clean = false;
            for (int k = 0; k < n; k++) {
                for (int j = 0; j < 3; j++) {
                    String d = carPieceDir(out[19 + 3 * k + j] & 0xff);
                    if (d == null) continue;
                    if ("S".equals(d)) hasS[k] = true;
                    if (left ? ("sr".equals(d) || "R".equals(d)) : ("sl".equals(d) || "L".equals(d))) other[k] = true;
                }
                if (hasS[k] && !other[k]) clean = true;
            }
            if (!clean) return out;
            for (int k = 0; k < n; k++) {
                if (!other[k]) continue;
                int status = 0, i = 0;
                for (int j = 0; j < 3; j++) {
                    if ((out[19 + 3 * k + j] & 0xff) == 0) continue;
                    status |= 0x03 << (2 * i);
                    i++;
                }
                out[3 + k] = (byte) status;
            }
            return out;
        } catch (Throwable t) {
            return null;
        }
    }

    /** For tests: carLanesForKeep. */
    public static byte[] carLanesForKeepForTest(byte[] carFrame, boolean left) {
        return carLanesForKeep(carFrame, left);
    }

    public static boolean hasLanes(byte[] frame) {
        return frame != null && frame.length >= 2 && (frame[1] & 0xff) > 0;
    }

    public static boolean shouldSendFrame(byte[] finalFrame) {
        try {
            if (finalFrame == null) return false;
            String hex = bytesToHex(finalFrame, 0, Math.min(43, finalFrame.length));
            synchronized (LANE_SEND_LOCK) {
                if (hex.equals(sLastSentFrameHex)) {
                    return false;
                }
                sLastSentFrameHex = hex;
            }
            return true;
        } catch (Throwable t) {
            return true;
        }
    }

    // --- Lane frames and the distance box (updateLaneInfo, updateRemainDis) ---
    // Both are sent on GPM's cluster handler only, in the order the phone's and the car's events
    // came, so a send can't overtake another; locks cover state tracking only (never held across
    // binder calls). The one exception is the end of guidance, on GPM's callback thread
    // (releaseGuidance: resetLaneDedupe, clearRemainDis, then GPM blanks the lanes): a send still
    // going then is blanked after it (sLaneGen).
    private static final Object REMAIN_LOCK = new Object();
    /** GPM sent the box a distance since it last sent it blank (under REMAIN_LOCK). */
    private static boolean sRemainDrawn = false;
    private static final Object HUD_LOCK = new Object();

    /** r on the cluster handler: TurnFormat's (GPM's, from the first status), else the one sendLanes brought; at once without either. */
    private static void post(Runnable r) {
        Handler h = TurnFormat.clusterHandler();
        if (h == null) h = sLaneHandler;
        if (h != null) h.post(r);
        else r.run();
    }

    /** The box blank whatever it showed: after a send that guidance ended under. */
    private static void forceBlankRemainDis(NavigationCluster cluster) {
        synchronized (REMAIN_LOCK) {
            sLastRemainDist = -1;
            sLastRemainUnit = -1;
            sLastRemainTenths = -1;
        }
        sendBlankRemainDis(cluster);
    }

    private static void sendBlankRemainDis(NavigationCluster cluster) {
        boolean send = false;
        synchronized (REMAIN_LOCK) {
            if (sLastRemainDist != 65535 || sLastRemainUnit != 15 || sLastRemainTenths != 15) {
                sLastRemainDist = 65535;
                sLastRemainUnit = 15;
                sLastRemainTenths = 15;
                send = true;
            }
            sRemainDrawn = false;
        }
        if (send) {
            if (cluster != null) {
                cluster.updateRemainDis(65535, 15, 15, 0);
            }
        }
    }

    public static boolean isCarAllActiveForTest() {
        return sCarAllActive;
    }

    /** For tests: whose distance the lane box shows (BOX_EMPTY, BOX_JUNCTION or BOX_TURN). */
    public static int boxKindForTest() {
        return sBoxKind;
    }

    /**
     * The lane box's distance, as the lanes built last say (sBoxKind). A car junction's lanes: the
     * junction's own distance, blank without a turn countdown. The turn's lanes: the turn display's,
     * blank while "Recalculating..." shows; unchanged while the turn display holds its frame (a new
     * maneuver before its distance, which the bridge sends a few ms after the maneuver's lanes, or
     * the next maneuver's distance first), so a maneuver change never blanks it in between; blank
     * without a countdown. Else blank. gen: the guidance this is for (sLaneGen when its event came).
     */
    private static void dispatchLaneBoxDistance(NavigationCluster cluster, float currentDist, int currentUnit, int gen) {
        int kind = sBoxKind;
        if (kind == BOX_EMPTY) {
            sendBlankRemainDis(cluster);
            return;
        }
        if (kind == BOX_JUNCTION) {
            float carM = sLatestCarDistMeters;
            if (TurnFormat.hasTurnCountdown() && carM >= 0.0f && hasCarLanesActive()) {
                boolean imp = TurnFormat.imperial(currentUnit);
                float[] carShown = TurnFormat.stockDistance(Math.round(carM), imp);
                updateRemainDisIfChanged(cluster, carShown[0], (int) carShown[1], gen);
            } else {
                sendBlankRemainDis(cluster);
            }
            return;
        }
        if (TurnFormat.isRecalculatingShown()) {
            sendBlankRemainDis(cluster);
            return;
        }
        if (TurnFormat.isHoldPending()) return;
        if (!TurnFormat.hasTurnCountdown()) {
            sendBlankRemainDis(cluster);
            return;
        }
        float[] shown = TurnFormat.shownDisplay(currentDist, currentUnit);
        updateRemainDisIfChanged(cluster, shown[0], (int) shown[1], gen);
    }

    /**
     * The phone's lanes (GPM's sendLanes, on its callback thread, with the frame GPM made of them, GPM's
     * distance and unit): noted at once, in order with the maneuver and distance callbacks around them,
     * then built, sent if changed and followed by the box on the cluster handler, in order with the
     * car's lane updates. handler: GPM's cluster handler.
     */
    public static void sendLanes(Handler handler, final NavigationCluster cluster, String laneHex, byte[] stockFrame,
            final float dist, final int unit) {
        try {
            if (!isLaneBoxEnabled()) return;
            if (handler != null) sLaneHandler = handler;
            final PhoneLanes in = new PhoneLanes(laneHex, stockFrame, sLastStepLanes, sLaneGen);
            post(new Runnable() {
                @Override
                public void run() {
                    sendPhoneLanes(cluster, in, dist, unit);
                }
            });
        } catch (Throwable t) {}
    }

    /**
     * The phone's lanes on the cluster handler: built (the car's lanes as they are now), sent if
     * changed, then the box. While the turn display holds its frame (boxWaits) they wait for its
     * next frame (onDistanceChanged), so they're judged with it.
     */
    private static void sendPhoneLanes(NavigationCluster cluster, PhoneLanes in, float dist, int unit) {
        try {
            if (cluster == null || in.gen != sLaneGen) return;
            sLastPhoneLanes = in;
            sLastCluster = cluster;
            sLastFallbackDist = dist;
            sLastFallbackUnit = unit;
            if (boxWaits()) return;
            refreshBox(cluster, dist, unit, true);
        } catch (Throwable t) {}
    }

    /**
     * One lane frame to the cluster. False when guidance ended while it went: the lanes and the box
     * are blanked after it, since GPM's own blank may have gone first.
     */
    private static boolean sendLaneFrame(NavigationCluster cluster, String laneHex, byte[] frame, int gen) {
        cluster.updateLaneInfo(frame);
        if (gen == sLaneGen) return true;
        synchronized (LANE_SEND_LOCK) {
            sLastSentFrameHex = null;
        }
        byte[] blank = EMPTY_LANE_FRAME.clone();
        cluster.updateLaneInfo(blank);
        forceBlankRemainDis(cluster);
        return false;
    }

    /** The box after a lane frame went (on the cluster handler): blank without lanes, else its distance. */
    private static void laneBox(NavigationCluster cluster, boolean hasLanes, float dist, int unit, int gen) {
        sLastCluster = cluster;
        sLastFallbackDist = dist;
        sLastFallbackUnit = unit;
        sLanesActive = hasLanes;
        if (!hasLanes) {
            sendBlankRemainDis(cluster);
        } else {
            dispatchLaneBoxDistance(cluster, dist, unit, gen);
        }
    }

    /** The box after a lane frame went, as sendLanes does it: on the cluster handler. */
    public static void onLanesDispatched(final NavigationCluster cluster, final boolean hasLanes,
            final float currentDist, final int currentUnit) {
        try {
            if (cluster != null) {
                sLastCluster = cluster;
                sLastFallbackDist = currentDist;
                sLastFallbackUnit = currentUnit;
            }
            sLanesActive = hasLanes;
            final int gen = sLaneGen;
            post(new Runnable() {
                @Override
                public void run() {
                    try {
                        laneBox(cluster, hasLanes, currentDist, currentUnit, gen);
                    } catch (Throwable t) {}
                }
            });
        } catch (Throwable t) {}
    }

    /**
     * A turn frame or smooth tick went (on the cluster handler: updateTBTInfo, smooth ticks): the
     * box is built again if what it depends on changed (refreshBox), else its distance follows
     * while lanes show.
     */
    public static void onDistanceChanged(NavigationCluster cluster, float currentDist, int currentUnit) {
        try {
            if (cluster != null) {
                sLastCluster = cluster;
                sLastFallbackDist = currentDist;
                sLastFallbackUnit = currentUnit;
            }
            if (cluster == null || !isLaneBoxEnabled()) return;
            if (TurnFormat.hasTurnCountdown()) {
                refreshBox(cluster, currentDist, currentUnit, false);
            } else if (sLanesActive) {
                dispatchLaneBoxDistance(cluster, currentDist, currentUnit, sLaneGen);
            }
        } catch (Throwable t) {}
    }

    private static volatile Runnable sBoxProbeBeginForTest = null, sBoxProbeEndForTest = null;

    /** For tests: run begin and end around each box rebuild (refreshBox) on its own thread. */
    public static void setBoxProbeForTest(Runnable begin, Runnable end) {
        sBoxProbeBeginForTest = begin;
        sBoxProbeEndForTest = end;
    }

    // What the lanes were last built from (refreshBox builds again only when one changes)
    private static PhoneLanes sKeyIn = null;
    private static byte[] sKeyCar = null;
    private static long sKeyVerdict = Long.MIN_VALUE;
    private static int sKeyTurn = Integer.MIN_VALUE, sKeyNight = Integer.MIN_VALUE, sKeyFlags = -1;

    /**
     * On the cluster handler: the phone's last lanes (none yet: an empty string) built again with
     * the car's lanes and the turn as they are now, when one of the things the build depends on
     * changed (the lanes, the car's frame, the junction's verdict, the maneuver, whether the turn's
     * lanes are due, the car's distance unit, day or night, the switches) or force; sent if the
     * frame changed, then the box (the junction's distance counting down, or the turn's). So a car
     * junction appears, changes and clears at once, the box empties between junctions, and the
     * turn's lanes come at 0.3 mi without waiting for the phone's next callback. While the turn
     * display holds its frame (boxWaits) nothing is built but a car junction's: the next frame does it.
     */
    private static void refreshBox(NavigationCluster cluster, float dist, int unit, boolean force) {
        Runnable probe = sBoxProbeBeginForTest;
        if (probe != null) probe.run();
        try {
            refreshBoxTimed(cluster, dist, unit, force);
        } finally {
            probe = sBoxProbeEndForTest;
            if (probe != null) probe.run();
        }
    }

    private static void refreshBoxTimed(NavigationCluster cluster, float dist, int unit, boolean force) {
        PhoneLanes in = sLastPhoneLanes;
        if (in == null) {
            in = new PhoneLanes("", EMPTY_LANE_FRAME.clone(), null, sLaneGen);
            sLastPhoneLanes = in;
        }
        if (in.gen != sLaneGen) return;
        if (boxWaits()) {
            // The turn display holds its frame: the lanes stay with it
            if (sLanesActive) dispatchLaneBoxDistance(cluster, dist, unit, in.gen);
            return;
        }
        int[] tm = TurnFormat.turnMeters();
        int verdict = junctionVerdict(tm);
        int range = hasLanes(in.google()) ? VERDICT_NONE : rangeVerdict(tm);
        boolean due = turnLanesDue(tm);
        int[] turn = TurnFormat.laneTurn();
        byte[] car = sLatestCarFrame;
        long vKey;
        synchronized (VERDICT_LOCK) {
            vKey = verdict == VERDICT_NONE ? Long.MIN_VALUE : sVerdictKey;
        }
        int turnKey = tm == null ? Integer.MIN_VALUE : (tm[1] << 1) | (turn != null ? 1 : 0);
        int flags = (due ? 1 : 0) | (sLatestCarDistFine ? 2 : 0) | (isCarLanesEnabled() ? 4 : 0)
                | (sLatestCarDistMeters >= 0 ? 16 : 0) | (carFresh() ? 32 : 0) | (verdict << 6) | (range << 9);
        boolean same = !force && in == sKeyIn && car == sKeyCar && vKey == sKeyVerdict && turnKey == sKeyTurn
                && sNight == sKeyNight && flags == sKeyFlags;
        if (same) {
            if (sLanesActive) dispatchLaneBoxDistance(cluster, dist, unit, in.gen);
            return;
        }
        sKeyIn = in;
        sKeyCar = car;
        sKeyVerdict = vKey;
        sKeyTurn = turnKey;
        sKeyNight = sNight;
        sKeyFlags = flags;
        byte[] built = build(in, tm, verdict, range, due);
        if (shouldSendFrame(built)) {
            if (sendLaneFrame(cluster, in.hex, built, in.gen)) {
                laneBox(cluster, hasLanes(built), dist, unit, in.gen);
            }
        } else if (sLanesActive) {
            dispatchLaneBoxDistance(cluster, dist, unit, in.gen);
        }
    }

    /** A car-lanes-rx frame or distance while a turn counts down: the box on the cluster handler (refreshBox). */
    private static void maybeRefreshCarAllLanes() {
        try {
            if (!isLaneBoxEnabled() || !TurnFormat.hasTurnCountdown() || sLastCluster == null) return;
            post(new Runnable() {
                @Override
                public void run() {
                    try {
                        NavigationCluster cluster = sLastCluster;
                        if (cluster == null || !TurnFormat.hasTurnCountdown()) return;
                        refreshBox(cluster, sLastFallbackDist, sLastFallbackUnit, false);
                    } catch (Throwable t) {}
                }
            });
        } catch (Throwable t) {}
    }

    public static void refreshCarAllLanesForTest() {
        maybeRefreshCarAllLanes();
    }

    /**
     * The end of guidance: the box blanked if GPM drew a distance in it since it last blanked it,
     * whatever the switch says now. GPM's releaseGuidance runs on every phone status but 1 and 3,
     * and the car navigation draws in the same box, so a box GPM didn't draw is left alone.
     */
    public static void clearRemainDis(NavigationCluster cluster) {
        try {
            sLanesActive = false;
            boolean drawn;
            synchronized (REMAIN_LOCK) {
                drawn = sRemainDrawn;
            }
            if (drawn) forceBlankRemainDis(cluster);
        } catch (Throwable t) {}
    }

    /**
     * The end of guidance (releaseGuidance, on GPM's callback thread), before it blanks the box and
     * the lanes. The lanes and the box stop being active before sLaneGen moves on, so a send on the
     * cluster handler either sees them stopped or is blanked after it.
     */
    public static void resetLaneDedupe() {
        try {
            sLanesActive = false;
            sLastPhoneLanes = null;
            sLaneGen++;
            synchronized (LANE_SEND_LOCK) {
                sLastSentFrameHex = null;
            }
            sLastCluster = null;
            sCarAllActive = false;
            resetBoxState();
            synchronized (REMAIN_LOCK) {
                sLastRemainDist = -1;
                sLastRemainUnit = -1;
                sLastRemainTenths = -1;
            }
            sLatestCarFrame = null;
            sLatestCarDistMeters = -1f;
            sCarJunctionEpoch = 0;
            sLastStepLanes = null;
            sLastHudUnit = -1;
            sLastHudTenths = -1;
            sLastHudInt = -1;
        } catch (Throwable t) {}
    }

    /** The verdict, the box's kind, the turn lanes' gate and refreshBox's key, back to none. */
    private static void resetBoxState() {
        synchronized (VERDICT_LOCK) {
            sVerdictKey = Long.MIN_VALUE;
            sVerdict = VERDICT_NONE;
            sRangeKey = Long.MIN_VALUE;
            sRangeVerdict = VERDICT_NONE;
        }
        sBoxKind = BOX_EMPTY;
        sTurnLanesDue = false;
        sTurnLanesGen = Integer.MIN_VALUE;
        sKeyIn = null;
        sKeyCar = null;
        sKeyVerdict = Long.MIN_VALUE;
        sKeyTurn = Integer.MIN_VALUE;
        sKeyNight = Integer.MIN_VALUE;
        sKeyFlags = -1;
    }

    private static volatile int sLastHudUnit = -1;
    private static volatile int sLastHudTenths = -1;
    private static volatile int sLastHudInt = -1;

    /** Sends the HUD distance (updateTBTSubInfo2C) when its displayed int/tenths/unit change. */
    public static void sendHudDistIfChanged(NavigationCluster cluster, float dist, int unit) {
        try {
            if (cluster == null || dist < 0.0f || unit < 0 || unit > 4) return;
            int intPart = Math.min(0xfff, (int) dist);
            int tenths = 0;
            if (unit == 1 || unit == 2) {
                tenths = Math.round((dist - (float) intPart) * 10.0f);
                if (tenths < 0) tenths = 0;
                if (tenths > 9) tenths = 9;
            }
            if (unit != sLastHudUnit || tenths != sLastHudTenths || intPart != sLastHudInt) {
                synchronized (HUD_LOCK) {
                    if (unit == sLastHudUnit && tenths == sLastHudTenths && intPart == sLastHudInt) return;
                    sLastHudUnit = unit;
                    sLastHudTenths = tenths;
                    sLastHudInt = intPart;
                }
                logClusterTbtSubInfo2C(unit, tenths, intPart, 0, 0, 0, 0, 0, 0);
                cluster.updateTBTSubInfo2C(unit, tenths, intPart, 0, 0, 0, 0, 0, 0);
            }
        } catch (Throwable t) {}
    }

    /** The box's distance, sent if it changed; blanked after it when guidance ended (gen moved on) while it went. */
    private static void updateRemainDisIfChanged(NavigationCluster cluster, float dist, int unit, int gen) {
        try {
            if (cluster == null || dist < 0) return;
            int intPart;
            int tenths;
            if (unit == 2 || unit == 1) { // miles or km
                intPart = (int) dist;
                tenths = (int) Math.round((dist - (float) intPart) * 10.0f);
                if (tenths >= 10) {
                    intPart += 1;
                    tenths = 0;
                }
            } else { // feet (3), meters (0), yards (4)
                intPart = Math.round(dist);
                tenths = 0;
            }

            boolean send = false;
            synchronized (REMAIN_LOCK) {
                if (intPart != sLastRemainDist || unit != sLastRemainUnit || tenths != sLastRemainTenths) {
                    sLastRemainDist = intPart;
                    sLastRemainUnit = unit;
                    sLastRemainTenths = tenths;
                    send = true;
                }
            }
            if (send) {
                synchronized (REMAIN_LOCK) {
                    sRemainDrawn = true;
                }
                cluster.updateRemainDis(intPart, unit, tenths, 0);
                if (gen != sLaneGen) forceBlankRemainDis(cluster);
            }
        } catch (Throwable t) {}
    }

    private static volatile int sCarJunctionEpoch = 0;

    /**
     * A rise in the car's junction distance starts the next junction when it is more than this,
     * or when the car was within JUNCTION_PASSED_METERS of the junction: a smaller rise further
     * out (a step back, the unit changing from tenths to feet) is the same junction. On the
     * recorded drives 222 of 224 rises came as the car passed a junction (the smallest 9 m, the
     * next junction's frame with it); the other two were 76 m and 107 m.
     */
    static final float JUNCTION_RISE_METERS = 30.0f;
    static final float JUNCTION_PASSED_METERS = 15.0f;
    /** For tests: run between the epoch's change and the rest of the junction's state, under the lock. */
    static volatile Runnable sEpochHookForTest = null;

    static void onCarFrame(byte[] frame, long now) {
        if (frame == null || frame.length < 2) return;
        synchronized (VERDICT_LOCK) {
            if (frame[1] == 0) {
                if (sLatestCarFrame != null) sCarJunctionEpoch++;
                sLatestCarFrame = null;
                sLatestCarDistMeters = -1f;
                sLatestCarDistTime = 0;
            } else {
                if (sLatestCarFrame == null) sCarJunctionEpoch++;
                sLatestCarFrame = frame;
                sLatestCarFrameTime = now;
            }
        }
    }

    static void onCarDist(int[] dist, long now) {
        if (dist == null || dist.length < 3) return;
        float carMeters = -1f;
        int intPart = dist[0];
        int unit = dist[1];
        int tenths = dist[2];
        if (unit == 3) {
            carMeters = intPart * 0.3048f;
        } else if (unit == 2) {
            carMeters = (intPart + tenths / 10.0f) * 1609.34f;
        } else if (unit == 1) {
            carMeters = (intPart + tenths / 10.0f) * 1000.0f;
        } else if (unit == 0) {
            carMeters = intPart;
        }
        synchronized (VERDICT_LOCK) {
            float prev = sLatestCarDistMeters;
            if (prev >= 0 && carMeters > prev
                    && (carMeters > prev + JUNCTION_RISE_METERS || prev <= JUNCTION_PASSED_METERS)) {
                sCarJunctionEpoch++;
                Runnable hook = sEpochHookForTest;
                if (hook != null) hook.run();
            }
            sLatestCarDistMeters = carMeters;
            sLatestCarDistFine = unit == 3 || unit == 0;
            sLatestCarDistStep = unit == 2 ? 160.9344f : unit == 1 ? 100.0f : 0.0f;
            sLatestCarDistTime = now;
            if (sLatestCarFrame != null) {
                sLatestCarFrameTime = now;
            }
        }
    }

    /** For tests: run r between a new junction's epoch and its distance (under the lock that keeps them together). */
    public static void setEpochHookForTest(Runnable r) {
        sEpochHookForTest = r;
    }

    public static void onCarFrameForTest(byte[] frame) {
        onCarFrame(frame, now());
    }

    public static void onCarDistForTest(int[] dist) {
        onCarDist(dist, now());
    }

    // --- Car Lanes Receiver ---
    public static class CarLanesReceiver extends BroadcastReceiver {
        @Override
        public void onReceive(Context context, Intent intent) {
            try {
                if (intent == null) return;
                String action = intent.getAction();
                if (!"com.evergreen.CAR_LANES".equals(action)) return;
                String kind = intent.getStringExtra("kind");
                long up = intent.getLongExtra("up", 0);
                long now = SystemClock.uptimeMillis();
                if ("frame".equals(kind)) {
                    byte[] frame = intent.getByteArrayExtra("frame");
                    if (frame != null && frame.length >= 2) {
                        onCarFrame(frame, now);
                        maybeRefreshCarAllLanes();
                    }
                } else if ("trap".equals(kind)) {
                    int[] trap = intent.getIntArrayExtra("trap");
                    if (trap != null) {
                        TurnFormat.onCarTrap(trap, up);
                    }
                } else if ("dist".equals(kind)) {
                    int[] dist = intent.getIntArrayExtra("dist");
                    if (dist != null && dist.length >= 3) {
                        onCarDist(dist, now);
                        maybeRefreshCarAllLanes();
                    }
                } else if ("tunnel".equals(kind)) {
                    int[] tunnel = intent.getIntArrayExtra("tunnel");
                    if (tunnel != null && tunnel.length >= 1) {
                        onTunnelState(tunnel[0] == 1, now);
                    }
                } else if ("adas".equals(kind)) {
                    int[] adas = intent.getIntArrayExtra("adas");
                    if (adas != null && adas.length >= 7) {
                        TurnFormat.onAdasPacket(adas, now);
                    }
                }
            } catch (Throwable t) {
                // Never throw
            }
        }
    }

    public static synchronized void startCarLanes(Context ctx) {
        try {
            if (ctx == null) return;
            Context appCtx = ctx.getApplicationContext() != null ? ctx.getApplicationContext() : ctx;
            sAppContext = appCtx;
            if (sCarLanesReceiver == null) {
                CarLanesReceiver receiver = new CarLanesReceiver();
                IntentFilter filter = new IntentFilter("com.evergreen.CAR_LANES");
                appCtx.registerReceiver(receiver, filter, "com.hkmc.permission.BROADCASTRECEIVER", null);
                sCarLanesReceiver = receiver;
            }
        } catch (Throwable t) {}
    }

    public static synchronized void stopCarLanes() {
        try {
            if (sCarLanesReceiver != null && sAppContext != null) {
                sAppContext.unregisterReceiver(sCarLanesReceiver);
            }
        } catch (Throwable t) {
        } finally {
            sCarLanesReceiver = null;
            sLastCluster = null;
            sLastPhoneLanes = null;
            sLatestCarFrame = null;
            sLatestCarDistMeters = -1f;
            sCarAllActive = false;
            resetBoxState();
            sLastStepLanes = null;
        }
    }

    /** GPM's own HUD distance as it sends it: sendHudDistIfChanged then sends only a different one. */
    public static void logClusterTbtSubInfo2C(int d1, int t1, int u1, int d2, int t2, int u2, int d3, int t3, int u3) {
        try {
            synchronized (HUD_LOCK) {
                sLastHudUnit = d1;
                sLastHudTenths = t1;
                sLastHudInt = u1;
            }
        } catch (Throwable t) {}
    }

    // --- Day/night for the phone and the lane colours, kept to the cluster's ---
    //
    // In automatic dimming GPM's night mode follows the car's light sensor, which goes dark in a
    // tunnel and under a bridge or trees, while the car's screens follow its theme. The theme is
    // chosen in the car's settings: always light, always dark, scheduled hours, or sunrise to
    // sunset. In the last two the car's theme service sets the system night mode at each change,
    // which this car's Android applies outside car mode too. With night_hold on, in automatic
    // dimming, the night GPM reports to the phone and the lane colours follow is the system night
    // mode while the theme follows hours or the sun, at once and whatever the light sensor says; a
    // change of it is a configuration change, on which GPM (in a session) sets its night mode again
    // and sends it to the phone if it changed. With a fixed theme, or a theme or night mode that
    // can't be read, the light sensor, held: a turn to night is withheld while the car is in a
    // tunnel and for a while after it, and otherwise until it has lasted. A turn to day, and a night
    // or day chosen by hand, pass at once.

    /** A turn to night outside a tunnel passes once it has lasted this long. */
    static final long NIGHT_SHADE_MS = 15000L;
    /** After a tunnel, a night that began in it is withheld this long at most. */
    static final long NIGHT_TUNNEL_EXIT_MS = 60000L;
    /** A tunnel the navigation app hasn't repeated for this long is over (it repeats every 5 s). */
    static final long NIGHT_TUNNEL_STALE_MS = 15000L;
    /** A tunnel withholds night this long at most. */
    static final long NIGHT_TUNNEL_MAX_MS = 600000L;
    /** A night that began up to this long before the tunnel was reported counts as begun in it. */
    static final long NIGHT_TUNNEL_LEAD_MS = 2000L;
    static final long NIGHT_TICK_MS = 1000L;

    private static final Object NIGHT_LOCK = new Object();
    /** The car's own night (1), day (0), or not said (-1), and since when a withheld night has lasted. */
    private static int sNightRaw = -1;
    private static long sNightRawSince = 0;
    private static boolean sNightWithheld = false;
    private static boolean sTunnelIn = false;
    private static long sTunnelEnterMs = Long.MIN_VALUE / 4, sTunnelSeenMs = Long.MIN_VALUE / 4,
            sTunnelExitMs = Long.MIN_VALUE / 4;
    /** GPM's driving sensors (the object setNightMode is called on) and its dimming mode, for the re-check. */
    private static Object sNightOwner = null;
    private static int sNightDim = 0;
    private static Method sNightSet = null, sNightSend = null;
    private static int sNightSensorType = 0;
    private static Class<?> sNightOwnerClass = null;
    private static boolean sNightOwnerOk = false;
    private static Handler sNightHandler = null;
    private static boolean sNightTickPosted = false;
    private static final Runnable NIGHT_TICK = new Runnable() {
        @Override public void run() { nightTick(); }
    };

    /** The theme service's modes that follow a schedule: scheduled hours, sunrise to sunset. */
    public static final int THEME_SCHEDULED = 2, THEME_SUNRISE_SUNSET = 3;
    /** The system night mode's day and night (UiModeManager.MODE_NIGHT_NO, MODE_NIGHT_YES). */
    public static final int SYSTEM_DAY = 1, SYSTEM_NIGHT = 2;
    private static java.lang.reflect.Constructor<?> sThemeNew = null;
    private static Method sThemeGetMode = null;
    private static boolean sThemeReceiverOn = false;
    /** For tests: {theme mode, system night mode} in place of the car's; null for the car's. */
    private static volatile int[] sThemeForTest = null;
    /** For tests: a session up or not; null for MediaResume's. */
    private static volatile Boolean sInSessionForTest = null;

    private static volatile boolean sNightHoldCache = false;
    private static volatile long sLastNightHoldCheckTime = Long.MIN_VALUE / 4;

    /** persist.eg.night_hold: on when 1. */
    public static boolean isNightHoldEnabled() {
        long n = SystemClock.uptimeMillis();
        if (n - sLastNightHoldCheckTime > 2000 || n < sLastNightHoldCheckTime) {
            sLastNightHoldCheckTime = n;
            sNightHoldCache = "1".equals(prop("persist.eg.night_hold"));
        }
        return sNightHoldCache;
    }

    /** How to set the night mode again and send it to the phone, found once per class of owner. */
    private static boolean nightOwnerOkLocked(Object owner) {
        if (owner == null) return false;
        Class<?> c = owner.getClass();
        if (c == sNightOwnerClass) return sNightOwnerOk;
        sNightOwnerClass = c;
        sNightOwnerOk = false;
        try {
            Method set = c.getMethod("setNightMode", int.class);
            set.setAccessible(true);
            Method send = null;
            for (Class<?> k = c; k != null && send == null; k = k.getSuperclass()) {
                try { send = k.getDeclaredMethod("v", int.class); } catch (NoSuchMethodException e) {}
            }
            if (send == null) return false;
            send.setAccessible(true);
            int type = Class.forName("com.google.android.projection.protocol.SensorSource")
                    .getField("SENSOR_TYPE_NIGHT_MODE").getInt(null);
            sNightSet = set;
            sNightSend = send;
            sNightSensorType = type;
            sNightOwnerOk = true;
        } catch (Throwable t) {
            sNightOwnerOk = false;
        }
        return sNightOwnerOk;
    }

    /** The car's night by its theme: 1 night, 0 day; -1 for a fixed theme, or one that can't be read. */
    static int themeNight() {
        int mode, night;
        int[] t = sThemeForTest;
        if (t != null) {
            mode = t[0];
            night = t[1];
        } else {
            try {
                Context c = sAppContext != null ? sAppContext : currentApplication();
                if (c == null) return -1;
                if (sThemeGetMode == null) {
                    Class<?> k = Class.forName("com.hkmc.theme.ThemeScheduleManger");
                    sThemeNew = k.getConstructor(Context.class);
                    sThemeGetMode = k.getMethod("getMode");
                }
                // A new manager each time: one made before the service was up never reaches it
                mode = ((Integer) sThemeGetMode.invoke(sThemeNew.newInstance(c))).intValue();
                if (mode != THEME_SCHEDULED && mode != THEME_SUNRISE_SUNSET) return -1;
                android.app.UiModeManager ui =
                        (android.app.UiModeManager) c.getSystemService(Context.UI_MODE_SERVICE);
                if (ui == null) return -1;
                night = ui.getNightMode();
            } catch (Throwable e) {
                return -1;
            }
        }
        if (mode != THEME_SCHEDULED && mode != THEME_SUNRISE_SUNSET) return -1;
        return night == SYSTEM_NIGHT ? 1 : night == SYSTEM_DAY ? 0 : -1;
    }

    /** The configuration-change receiver for nightRecheck, registered once in GPM's process. */
    private static void themeReceiver() {
        try {
            Context c = sAppContext != null ? sAppContext : currentApplication();
            if (c == null) return;
            synchronized (NIGHT_LOCK) {
                if (sThemeReceiverOn) return;
                sThemeReceiverOn = true;
            }
            c.registerReceiver(new BroadcastReceiver() {
                @Override
                public void onReceive(Context context, Intent intent) {
                    nightRecheck();
                }
            }, new IntentFilter(Intent.ACTION_CONFIGURATION_CHANGED));
        } catch (Throwable t) {}
    }

    /**
     * On a configuration change (the system night mode's among them), with night_hold on, in
     * automatic dimming and while a session is up: GPM sets its night mode again, and sends it to
     * the phone if it changed. Between sessions the last session's sensors are left alone; the next
     * session's own first value comes through nightFor.
     */
    public static void nightRecheck() {
        try {
            Object owner;
            int dim, before, type;
            Method set, send;
            synchronized (NIGHT_LOCK) {
                owner = sNightOwner; dim = sNightDim; set = sNightSet; send = sNightSend; type = sNightSensorType;
                before = sNight;
            }
            if (owner == null || set == null || send == null || !(dim == 0 || dim == 3) || !isNightHoldEnabled()) return;
            Boolean t = sInSessionForTest;
            if (!(t != null ? t.booleanValue() : MediaResume.inSession())) return;
            set.invoke(owner, dim);
            if (sNight != before) send.invoke(owner, type);
        } catch (Throwable t) {}
    }

    /** For tests: the car's theme mode and system night mode (null: the car's own). */
    public static void setThemeForTest(int[] modeAndNight) { sThemeForTest = modeAndNight; }

    /** For tests: a session up or not (null: MediaResume's). */
    public static void setInSessionForTest(Boolean on) { sInSessionForTest = on; }


    /** Why a turn to night is still withheld at now, or null when it passes. */
    private static String nightHoldReasonLocked(long now) {
        if (sTunnelIn && now - sTunnelSeenMs > NIGHT_TUNNEL_STALE_MS) {
            sTunnelIn = false;
            sTunnelExitMs = sTunnelSeenMs;
        }
        boolean capped = now - sTunnelEnterMs > NIGHT_TUNNEL_MAX_MS;
        if (sTunnelIn && !capped) return "tunnel";
        if (!sTunnelIn && !capped && sNightRawSince >= sTunnelEnterMs - NIGHT_TUNNEL_LEAD_MS
                && sNightRawSince <= sTunnelExitMs && now - sTunnelExitMs < NIGHT_TUNNEL_EXIT_MS) {
            return "tunnel-exit";
        }
        if (now - sNightRawSince < NIGHT_SHADE_MS) return "shade";
        return null;
    }

    /**
     * The night mode GPM keeps and reports for the car's own (rawNight) in dimming mode dim: called
     * from setNightMode with what it computed, and the result replaces it. Also what daylight() follows.
     */
    public static boolean nightFor(Object owner, int dim, boolean rawNight) {
        try {
            boolean out;
            boolean receiver = false;
            synchronized (NIGHT_LOCK) {
                long now = now();
                int before = sNight;
                boolean wasWithheld = sNightWithheld;
                boolean sameOwner = owner == sNightOwner;
                sNightOwner = owner;
                sNightDim = dim;
                sNightRaw = rawNight ? 1 : 0;
                boolean auto = dim == 0 || dim == 3;
                boolean hold = isNightHoldEnabled();
                int theme = auto && hold ? themeNight() : -1;
                if (hold && nightOwnerOkLocked(owner)) receiver = !sThemeReceiverOn;
                if (theme >= 0) {
                    // The car's theme: at once, whatever the light sensor says
                    out = theme == 1;
                    sNightWithheld = false;
                // Withheld only from a day this same owner reported; a first value passes as it is
                } else if (!rawNight || !auto || !sameOwner || before != 0 || !hold
                        || !nightOwnerOkLocked(owner)) {
                    out = rawNight;
                    sNightWithheld = false;
                } else {
                    if (!wasWithheld) sNightRawSince = now;
                    String reason = nightHoldReasonLocked(now);
                    sNightWithheld = reason != null;
                    out = reason == null;
                }
                // The phone and the lane colours alike
                sNight = out ? 1 : 0;
                if (sNightWithheld) {
                    postNightTickLocked();
                }
            }
            if (receiver) themeReceiver();
            return out;
        } catch (Throwable t) {
            sNight = rawNight ? 1 : 0;
            return rawNight;
        }
    }

    private static void postNightTickLocked() {
        try {
            if (sNightTickPosted) return;
            if (sNightHandler == null) sNightHandler = new Handler(android.os.Looper.getMainLooper());
            sNightTickPosted = sNightHandler.postDelayed(NIGHT_TICK, NIGHT_TICK_MS);
        } catch (Throwable t) {}
    }

    /**
     * While a night is withheld, once a second: when its reason has ended, GPM sets its night mode
     * again (which comes back through nightFor) and sends it to the phone.
     */
    public static void nightTickForTest() { nightTick(); }

    static void nightTick() {
        try {
            Object owner;
            int dim;
            Method set, send;
            int type;
            synchronized (NIGHT_LOCK) {
                sNightTickPosted = false;
                if (!sNightWithheld) return;
                if (nightHoldReasonLocked(now()) != null && isNightHoldEnabled()) {
                    postNightTickLocked();
                    return;
                }
                owner = sNightOwner; dim = sNightDim; set = sNightSet; send = sNightSend; type = sNightSensorType;
            }
            if (owner == null || set == null || send == null) return;
            // As nightRecheck: nothing goes to a session that has ended
            Boolean t = sInSessionForTest;
            if (!(t != null ? t.booleanValue() : MediaResume.inSession())) return;
            set.invoke(owner, dim);
            send.invoke(owner, type);
        } catch (Throwable t) {}
    }

    /** The navigation app's tunnel state (in a tunnel or not), each change and every 5 s in one. */
    public static void onTunnelState(boolean in, long now) {
        try {
            synchronized (NIGHT_LOCK) {
                if (in) {
                    if (!sTunnelIn) sTunnelEnterMs = now;
                    sTunnelIn = true;
                    sTunnelSeenMs = now;
                } else if (sTunnelIn) {
                    sTunnelIn = false;
                    sTunnelExitMs = now;
                }
            }
        } catch (Throwable t) {}
    }

    /** For tests: everything about the held night as at start. */
    public static void resetNightForTest() {
        synchronized (NIGHT_LOCK) {
            sNight = -1; sNightRaw = -1; sNightRawSince = 0; sNightWithheld = false;
            sTunnelIn = false;
            sTunnelEnterMs = sTunnelSeenMs = sTunnelExitMs = Long.MIN_VALUE / 4;
            sNightOwner = null; sNightOwnerClass = null; sNightOwnerOk = false; sNightTickPosted = false;
            sLastNightHoldCheckTime = Long.MIN_VALUE / 4;
            sThemeForTest = null;
            sInSessionForTest = null;
        }
    }

    /** For tests: the night daylight() follows (1 night, 0 day, -1 not set). */
    public static int nightForTest() { return sNight; }

    /** The density GPM offers the phone, scaled by persist.eg.aa_dpi (100-320; 240, the car's own, is no override). */
    public static int overrideDensity(int width, int height, int density) {
        try {
            String line = prop("persist.eg.aa_dpi");
            if (line.length() > 0) {
                int d = Integer.parseInt(line.trim());
                if (d == 240) return density;
                if (d >= 100 && d <= 320) {
                    int newDensity = Math.round(((float) density * (float) d) / 240.0f);
                    return newDensity;
                }
            }
        } catch (Throwable t) {
        }
        return density;
    }

    /** The file's first line, or null if it is missing or empty. */
    private static String firstLine(File f) {
        java.io.BufferedReader reader = null;
        try {
            if (!f.exists()) return null;
            reader = new java.io.BufferedReader(new java.io.FileReader(f));
            return reader.readLine();
        } catch (Throwable t) {
            return null;
        } finally {
            if (reader != null) {
                try { reader.close(); } catch (Throwable t) {}
            }
        }
    }
}
