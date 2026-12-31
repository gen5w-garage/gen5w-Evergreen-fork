package com.mnsoft.navi.d;

import java.io.File;
import java.io.FileOutputStream;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.TimeUnit;
import android.content.Context;
import android.content.Intent;
import android.os.SystemClock;
import android.util.Log;

public class LaneLogger {
    private static final String TAG = "Leafia";
    // Each switch is the property persist.eg.<name>, on when 1. The package's install script sets
    // the user-facing ones from EVERGREEN-* markers on the install drive.
    private static volatile Method sPropGet = null;
    private static volatile boolean sPropLogged = false;
    // The log is in the app's own files folder (evergreen/, 0700): only its uid and root can read it.
    private static final String PKG = "com.mnsoft.navi";
    private static final String LOG_NAME = "evergreen_tbt_navi.log";
    private static volatile File sLogDirForTest = null;
    private static final String BUILD_HEADER = "EvergreenNaviLogger version=260903-option1-v3\n";
    private static final long MAX_SIZE = 4 * 1024 * 1024; // 4 MB
    private static final char[] HEX_CHARS = "0123456789abcdef".toCharArray();

    private static final int QUEUE_CAPACITY = 2048;
    private static final BlockingQueue<String> sQueue = new ArrayBlockingQueue<String>(QUEUE_CAPACITY);
    private static volatile int sDropCount = 0;
    private static volatile Thread sWorker = null;
    private static final Object sInitLock = new Object();

    private static volatile boolean sEnabledCache = false;
    private static volatile long sLastCheckTime = 0;
    private static volatile boolean sDetailedCache = false;
    private static volatile long sLastDetailedCheckTime = 0;

    private static volatile boolean sLastProjRoute = false;
    private static volatile boolean sProjRouteInitialized = false;

    public static boolean isEnabled() {
        long now = SystemClock.uptimeMillis();
        if (now - sLastCheckTime > 2000) {
            sLastCheckTime = now;
            sEnabledCache = switchOn("tbt_log");
            refreshAdasSwitch();
        }
        return sEnabledCache;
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

    /** persist.eg.detailed_logs: destination, street and crossroad names go in the log only when 1. */
    static boolean isDetailed() {
        long now = SystemClock.uptimeMillis();
        if (now - sLastDetailedCheckTime > 2000) {
            sLastDetailedCheckTime = now;
            sDetailedCache = "1".equals(prop("persist.eg.detailed_logs"));
        }
        return sDetailedCache;
    }

    /** A name as logged: itself with detailed logs, else only its length ("<n chars>"). */
    static String name(String s) {
        if (s == null || s.length() == 0) return "";
        return isDetailed() ? s : "<" + s.codePointCount(0, s.length()) + " chars>";
    }

    /** Values that may be positions, as logged: themselves with detailed logs, else only how many ("<n values>"). */
    static String positions(double[] arr) {
        if (arr == null) return "null";
        return isDetailed() ? formatDoubles(arr) : "<" + arr.length + " values>";
    }

    /** Bytes that may carry text, as logged: hex (at most max bytes) with detailed logs, else only their length ("<n bytes>"). */
    static String payload(byte[] b, int max) {
        if (b == null) return "null";
        return isDetailed() ? bytesToHex(b, 0, Math.min(b.length, max)) : "<" + b.length + " bytes>";
    }

    /** <the app's files folder>/evergreen, created 0700 if need be. */
    private static File logDir() {
        File dir = sLogDirForTest;
        if (dir == null) {
            File files = null;
            try {
                Context c = getNaviContext();
                if (c == null) c = currentApplication();
                if (c != null) files = c.getFilesDir();
            } catch (Throwable t) {}
            if (files == null) files = new File("/data/data/" + PKG + "/files");
            dir = new File(files, "evergreen");
        }
        if (!dir.isDirectory()) dir.mkdirs();
        dir.setReadable(false, false);
        dir.setWritable(false, false);
        dir.setExecutable(false, false);
        dir.setReadable(true, true);
        dir.setWritable(true, true);
        dir.setExecutable(true, true);
        return dir;
    }

    private static Context currentApplication() {
        try {
            return (Context) Class.forName("android.app.ActivityThread").getMethod("currentApplication").invoke(null);
        } catch (Throwable t) {
            return null;
        }
    }

    // Testing hooks
    public static void setLogDirForTest(File dir) {
        sLogDirForTest = dir;
    }

    public static void resetSwitchCachesForTest() {
        sLastCheckTime = 0;
        sLastDetailedCheckTime = 0;
        sLastAdasCheckTime = Long.MIN_VALUE / 4;
        sLastCarLanesCheckTime = Long.MIN_VALUE / 4;
        sLastFeedCheckTime = Long.MIN_VALUE / 4;
    }

    // --- What else goes to GPM, each only while the GPM feature that uses it is on: the trap frames
    // for the 3D view's distance bar (ar_hud), the tunnel state for day and night (night_hold). With
    // them off, as with car_lanes off, nothing goes to GPM and no thread is started for it. Checked at
    // most every 2 s.
    private static volatile boolean sBarFeedCache = false;
    private static volatile boolean sNightFeedCache = false;
    private static volatile long sLastFeedCheckTime = Long.MIN_VALUE / 4;

    private static void refreshFeedSwitches() {
        long now = SystemClock.uptimeMillis();
        if (now - sLastFeedCheckTime <= 2000 && now >= sLastFeedCheckTime) return;
        sLastFeedCheckTime = now;
        sBarFeedCache = switchOn("ar_hud");
        sNightFeedCache = switchOn("night_hold");
    }

    /** ar_hud: the trap frames go to GPM. */
    static boolean isBarFeedEnabled() {
        refreshFeedSwitches();
        return sBarFeedCache;
    }

    /** night_hold: the tunnel state goes to GPM. */
    static boolean isTunnelFeedEnabled() {
        refreshFeedSwitches();
        return sNightFeedCache;
    }

    // --- The driver-assist map feed (NativeCall's sendClusterADAS*): forwarding + optional log ---
    // Cluster forwarding (0x31-0x33) runs whenever persist.eg.ar_hud=1. Detailed file logging is off unless debug.eg.adas_log is 1 (not persistent: a
    // restart clears it). The navigation engine's callback threads only copy each message into a ring
    // allocated here once (fixed slots, at most ADAS_SLOT_BYTES each, the cap taken before the copy);
    // the logger thread drains it (and writes evergreen_adas_navi.log when debug.eg.adas_log=1).
    static final int ADAS_SLOTS = 256;
    static final int ADAS_SLOT_BYTES = 64;
    static final long ADAS_DRAIN_MS = 200;
    static final long ADAS_STAT_MS = 10000;
    static final long ADAS_MAX_SIZE = 4 * 1024 * 1024;
    private static final String ADAS_LOG_NAME = "evergreen_adas_navi.log";
    /** Which NativeCall method a message came through. */
    static final int ADAS_UNITED = 1, ADAS_20 = 2, ADAS_PARSER = 3;
    private static final Object ADAS_LOCK = new Object();
    private static final byte[] sAdasBytes = new byte[ADAS_SLOTS * ADAS_SLOT_BYTES];
    private static final int[] sAdasMethod = new int[ADAS_SLOTS];
    private static final int[] sAdasType = new int[ADAS_SLOTS];
    /** The payload's own length (bytes; ints x 4), and how many of them the slot holds. */
    private static final int[] sAdasLen = new int[ADAS_SLOTS];
    private static final int[] sAdasCopied = new int[ADAS_SLOTS];
    /** The payload is the ints (4 bytes each, big-endian), not bytes. */
    private static final boolean[] sAdasInts = new boolean[ADAS_SLOTS];
    /** How many doubles and strings came with it (their values, which may be positions or text, are not kept). */
    private static final int[] sAdasDoubles = new int[ADAS_SLOTS];
    private static final int[] sAdasStrings = new int[ADAS_SLOTS];
    private static final long[] sAdasUp = new long[ADAS_SLOTS];
    // Under ADAS_LOCK: the oldest slot and how many are filled; what came, didn't fit, was cut
    private static int sAdasHead = 0, sAdasCount = 0, sAdasMaxCount = 0;
    private static long sAdasSeen = 0, sAdasDropped = 0, sAdasCut = 0;
    /** The time adasPut took on its callers' threads (ns): in all, and the longest since the last adas-stat. */
    private static long sAdasNs = 0, sAdasNsMax = 0;
    private static volatile boolean sAdasOn = false;
    private static volatile boolean sAdasLogOn = false;
    private static volatile boolean sAdasFwdOn = false;
    private static volatile boolean sAdasOnForTest = false;
    private static volatile boolean sAdasFwdForTest = false;
    private static volatile long sLastAdasCheckTime = Long.MIN_VALUE / 4;

    /** debug.eg.adas_log, and ar_hud for the forwarding. */
    private static void refreshAdasSwitch() {
        long now = SystemClock.uptimeMillis();
        if (now - sLastAdasCheckTime <= 2000 && !sAdasOnForTest && !sAdasFwdForTest) return;
        sLastAdasCheckTime = now;
        boolean logOn = sAdasOnForTest || "1".equals(prop("debug.eg.adas_log"));
        boolean fwdOn = sAdasFwdForTest || switchOn("ar_hud");
        boolean on = logOn || fwdOn;
        sAdasLogOn = logOn;
        sAdasFwdOn = fwdOn;
        sAdasOn = on;
        if (on) ensureWorker();
    }

    /** NativeCall.sendClusterADASUnited, at its start: type 0x31-0x3d carry bytes, 0x17eb ints. */
    public static void tapAdasUnited(int type, int[] ints, double[] doubles, String[] strings, byte[] bytes) {
        if (!sAdasOn) return;
        if (!sAdasLogOn && (type < 0x31 || type > 0x33 || bytes == null || bytes.length < 8)) return;
        adasPut(ADAS_UNITED, type, bytes, ints, doubles, strings);
    }

    /** NativeCall.sendClusterADAS20, at its start: ints, doubles and strings. */
    public static void tapAdas20(int type, int[] ints, double[] doubles, String[] strings) {
        if (!sAdasLogOn) return;
        adasPut(ADAS_20, type, null, ints, doubles, strings);
    }

    /** NativeCall.sendClusterADASParser, at its start: bytes. */
    public static void tapAdasParser(byte[] bytes, int type) {
        if (!sAdasLogOn) return;
        adasPut(ADAS_PARSER, type, bytes, null, null, null);
    }

    /**
     * One message into the ring, on the caller's thread: no allocation, no I/O, nothing changed in
     * the arguments, nothing thrown. The bytes (or else the ints) up to ADAS_SLOT_BYTES are copied;
     * a full ring counts the message as dropped.
     */
    static void adasPut(int method, int type, byte[] bytes, int[] ints, double[] doubles, String[] strings) {
        try {
            long t0 = System.nanoTime();
            long up = SystemClock.uptimeMillis();
            synchronized (ADAS_LOCK) {
                sAdasSeen++;
                if (sAdasCount >= ADAS_SLOTS) {
                    sAdasDropped++;
                    adasTimed(t0);
                    return;
                }
                int slot = (sAdasHead + sAdasCount) % ADAS_SLOTS;
                int off = slot * ADAS_SLOT_BYTES;
                int len = 0, n = 0;
                boolean asInts = false;
                if (bytes != null) {
                    len = bytes.length;
                    n = Math.min(len, ADAS_SLOT_BYTES);
                    System.arraycopy(bytes, 0, sAdasBytes, off, n);
                } else if (ints != null) {
                    asInts = true;
                    len = ints.length * 4;
                    int k = Math.min(ints.length, ADAS_SLOT_BYTES / 4);
                    for (int i = 0; i < k; i++) {
                        int v = ints[i];
                        sAdasBytes[off + 4 * i] = (byte) (v >>> 24);
                        sAdasBytes[off + 4 * i + 1] = (byte) (v >>> 16);
                        sAdasBytes[off + 4 * i + 2] = (byte) (v >>> 8);
                        sAdasBytes[off + 4 * i + 3] = (byte) v;
                    }
                    n = k * 4;
                }
                if (n < len) sAdasCut++;
                sAdasMethod[slot] = method;
                sAdasType[slot] = type;
                sAdasLen[slot] = len;
                sAdasCopied[slot] = n;
                sAdasInts[slot] = asInts;
                sAdasDoubles[slot] = doubles != null ? doubles.length : -1;
                sAdasStrings[slot] = strings != null ? strings.length : -1;
                sAdasUp[slot] = up;
                sAdasCount++;
                if (sAdasCount > sAdasMaxCount) sAdasMaxCount = sAdasCount;
                adasTimed(t0);
            }
        } catch (Throwable t) {
            // Never throw into the navigation engine
        }
    }

    /** Under ADAS_LOCK: adasPut's time since t0 into its counts. */
    private static void adasTimed(long t0) {
        long dt = System.nanoTime() - t0;
        sAdasNs += dt;
        if (dt > sAdasNsMax) sAdasNsMax = dt;
    }

    // The logger thread's side (only it touches these)
    private static final byte[] sDrainBytes = new byte[ADAS_SLOT_BYTES];
    private static final java.util.Map<Long, String> sAdasLast = new java.util.HashMap<Long, String>();
    private static final java.util.Map<Long, Integer> sAdasRepeats = new java.util.HashMap<Long, Integer>();
    private static FileOutputStream sAdasFos = null;
    private static File sAdasFile = null;
    private static long sAdasLogged = 0, sAdasRepeated = 0, sAdasLastStat = 0;

    // Decoded horizon state forwarded to GPM (only the logger thread updates these)
    private static final int ADAS_BATCH_MAX_STUBS = 16;
    private static final int[] sFwdStubBuf = new int[ADAS_BATCH_MAX_STUBS * 7];
    private static int sAdasOdo = 0;
    private static int sAdasLastPosOffset = 0;
    private static int sAdasPosFrc = 0;
    private static int sAdasPosFow = 0;
    private static int sAdasPosLanes = 0;
    private static int sAdasHorizonGen = 1;
    private static long sAdasLastFwdDropped = 0;
    private static long sLastAdasPosFwdMs = 0;
    private static volatile int[] sLastAdasFwdPacketForTest = null;

    private static final Object ADAS_DRAIN_LOCK = new Object();
    private static volatile boolean sAdasDrainPausedForTest = false;

    /**
     * Each pass of the logger thread: the switch read again (at most every 2 s), so switching it
     * off takes effect and closes the file without waiting for one of the navigation app's
     * hooks, then the ring drained.
     */
    private static void adasTick() {
        refreshAdasSwitch();
        if (!sAdasDrainPausedForTest) drainAdas();
    }

    /** On the logger thread: the ring's messages into the ADAS file and/or GPM forward queue. */
    static void drainAdas() {
        synchronized (ADAS_DRAIN_LOCK) {
            drainAdasLocked();
        }
    }

    private static void drainAdasLocked() {
        try {
            int method, type, len, n, doubles, strings;
            boolean asInts;
            long up;
            int stubCount = 0;
            boolean horizonReset = false;
            boolean posUpdated = false;
            long lastUp = 0;
            long curDropped;
            synchronized (ADAS_LOCK) {
                curDropped = sAdasDropped;
            }
            if (curDropped != sAdasLastFwdDropped) {
                sAdasLastFwdDropped = curDropped;
                sAdasHorizonGen++;
                if (sAdasHorizonGen <= 0) sAdasHorizonGen = 1;
                sAdasOdo = 0;
                sAdasLastPosOffset = 0;
                horizonReset = true;
                if (isEnabled()) {
                    enqueue(prefix("adas-drop") + "dropped=" + curDropped + "\tgen=" + sAdasHorizonGen + "\n");
                }
            }
            while (true) {
                synchronized (ADAS_LOCK) {
                    if (sAdasCount == 0) break;
                    int slot = sAdasHead;
                    method = sAdasMethod[slot];
                    type = sAdasType[slot];
                    len = sAdasLen[slot];
                    n = sAdasCopied[slot];
                    asInts = sAdasInts[slot];
                    doubles = sAdasDoubles[slot];
                    strings = sAdasStrings[slot];
                    up = sAdasUp[slot];
                    System.arraycopy(sAdasBytes, slot * ADAS_SLOT_BYTES, sDrainBytes, 0, n);
                    sAdasHead = (sAdasHead + 1) % ADAS_SLOTS;
                    sAdasCount--;
                }
                lastUp = up;
                if (sAdasLogOn) {
                    String hex = bytesToHex(sDrainBytes, 0, n);
                    Long key = Long.valueOf(((long) method << 32) | (type & 0xffffffffL));
                    String body = len + "\t" + (asInts ? "i" : "b") + "\t" + hex
                            + (doubles >= 0 || strings >= 0 ? "\t<" + Math.max(0, doubles) + " values>\t<" + Math.max(0, strings) + " strings>" : "");
                    if (body.equals(sAdasLast.get(key))) {
                        Integer r = sAdasRepeats.get(key);
                        sAdasRepeats.put(key, r == null ? 1 : r + 1);
                        sAdasRepeated++;
                    } else {
                        Integer r = sAdasRepeats.remove(key);
                        sAdasLast.put(key, body);
                        writeAdas(System.currentTimeMillis() + "\t" + up + "\tadas-rx\t" + method + "\t" + type + "\t" + body
                                + (r != null ? "\tprev-repeats=" + r : "") + "\n");
                        sAdasLogged++;
                    }
                }
                if (sAdasFwdOn && method == ADAS_UNITED && !asInts && n >= 8) {
                    if (type == 0x31) {
                        int posOff = (sDrainBytes[0] & 0xff) | ((sDrainBytes[1] & 0x1f) << 8);
                        int posPath = ((sDrainBytes[1] >> 5) & 0x07) | ((sDrainBytes[2] & 0x03) << 3);
                        if (posPath == 8) {
                            sAdasOdo += posOff;
                            sAdasLastPosOffset = posOff;
                            sAdasPosFrc = (sDrainBytes[5] >> 3) & 0x07;
                            sAdasPosFow = ((sDrainBytes[5] >> 6) & 0x03) | ((sDrainBytes[6] & 0x03) << 2);
                            sAdasPosLanes = (sDrainBytes[6] >> 2) & 0x0f;
                            posUpdated = true;
                        }
                    } else if (type == 0x32) {
                        int segPath = ((sDrainBytes[1] >> 5) & 0x07) | ((sDrainBytes[2] & 0x07) << 3);
                        if (segPath == 0) {
                            sAdasHorizonGen++;
                            if (sAdasHorizonGen <= 0) sAdasHorizonGen = 1;
                            horizonReset = true;
                            stubCount = 0;
                        }
                    } else if (type == 0x33) {
                        int stubPath = ((sDrainBytes[1] >> 5) & 0x07) | ((sDrainBytes[2] & 0x07) << 3);
                        if (stubPath == 8 && stubCount < ADAS_BATCH_MAX_STUBS) {
                            int off = (sDrainBytes[0] & 0xff) | ((sDrainBytes[1] & 0x1f) << 8);
                            int subPath = ((sDrainBytes[2] >> 5) & 0x07) | ((sDrainBytes[3] & 0x07) << 3);
                            int relProb = (sDrainBytes[3] >> 3) & 0x1f;
                            int frc = sDrainBytes[4] & 0x07;
                            int turnAngle = sDrainBytes[5] & 0xff;
                            int fow = sDrainBytes[6] & 0x0f;
                            int lanes = (sDrainBytes[6] >> 4) & 0x0f;
                            int place = sAdasOdo - sAdasLastPosOffset + off;
                            int ahead = off - sAdasLastPosOffset;
                            int base = stubCount * 7;
                            sFwdStubBuf[base] = place;
                            sFwdStubBuf[base + 1] = ahead;
                            sFwdStubBuf[base + 2] = subPath;
                            sFwdStubBuf[base + 3] = relProb;
                            sFwdStubBuf[base + 4] = turnAngle;
                            sFwdStubBuf[base + 5] = (frc << 4) | fow;
                            sFwdStubBuf[base + 6] = lanes;
                            stubCount++;
                        }
                    }
                }
            }
            long now = SystemClock.uptimeMillis();
            if (sAdasFwdOn && (stubCount > 0 || horizonReset || (posUpdated && now - sLastAdasPosFwdMs >= 500))) {
                sLastAdasPosFwdMs = now;
                if (projectionRouteNow() || sAdasFwdForTest) {
                    int[] packet = new int[7 + stubCount * 7];
                    packet[0] = sAdasOdo;
                    packet[1] = sAdasLastPosOffset;
                    packet[2] = sAdasPosFrc;
                    packet[3] = sAdasPosFow;
                    packet[4] = sAdasPosLanes;
                    packet[5] = sAdasHorizonGen;
                    packet[6] = stubCount;
                    if (stubCount > 0) {
                        System.arraycopy(sFwdStubBuf, 0, packet, 7, stubCount * 7);
                    }
                    sLastAdasFwdPacketForTest = packet;
                    ensureCarLanesSender();
                    CarLanesItem item = new CarLanesItem("adas", null, packet, lastUp > 0 ? lastUp : now);
                    if (!sCarLanesQueue.offer(item)) {
                        sCarLanesQueue.poll();
                        sCarLanesQueue.offer(item);
                    }
                }
            }
            if (sAdasLogOn && now - sAdasLastStat >= ADAS_STAT_MS) {
                sAdasLastStat = now;
                long seen, dropped, cut, ns, nsMax;
                int max;
                synchronized (ADAS_LOCK) {
                    seen = sAdasSeen;
                    dropped = sAdasDropped;
                    cut = sAdasCut;
                    max = sAdasMaxCount;
                    sAdasMaxCount = sAdasCount;
                    ns = sAdasNs;
                    nsMax = sAdasNsMax;
                    sAdasNsMax = 0;
                }
                writeAdas(System.currentTimeMillis() + "\t" + now + "\tadas-stat\tseen=" + seen + "\tlogged=" + sAdasLogged
                        + "\trepeats=" + sAdasRepeated + "\tdropped=" + dropped + "\tcut=" + cut + "\tring-max=" + max
                        + "\tput-ns=" + ns + "\tput-ns-max=" + nsMax + "\n");
            }
            if (sAdasFos != null) sAdasFos.flush();
            if (!sAdasLogOn && sAdasFos != null) {
                try { sAdasFos.close(); } catch (Throwable ignored) {}
                sAdasFos = null;
            }
        } catch (Throwable t) {
            if (sAdasFos != null) {
                try { sAdasFos.close(); } catch (Throwable ignored) {}
                sAdasFos = null;
            }
        }
    }

    private static void writeAdas(String line) throws java.io.IOException {
        if (sAdasFile != null && sAdasFile.exists() && sAdasFile.length() > ADAS_MAX_SIZE) {
            if (sAdasFos != null) {
                try { sAdasFos.close(); } catch (Throwable ignored) {}
                sAdasFos = null;
            }
            rotateLogs(sAdasFile);
        }
        if (sAdasFos == null || sAdasFile == null || !sAdasFile.exists()) {
            if (sAdasFos != null) {
                try { sAdasFos.close(); } catch (Throwable ignored) {}
            }
            sAdasFile = new File(logDir(), ADAS_LOG_NAME);
            sAdasFos = openLog(sAdasFile);
        }
        sAdasFos.write(line.getBytes("UTF-8"));
    }

    /** For tests: one pass of the logger thread's ADAS side (the switch, then the ring), run here. */
    public static void adasTickForTest() {
        boolean paused = sAdasDrainPausedForTest;
        sAdasDrainPausedForTest = false;
        try {
            adasTick();
        } finally {
            sAdasDrainPausedForTest = paused;
        }
    }

    /** For tests: the ADAS file is open, and the log switch as last read. */
    public static boolean[] adasStateForTest() {
        synchronized (ADAS_DRAIN_LOCK) {
            return new boolean[]{sAdasFos != null, sAdasLogOn};
        }
    }

    /** For tests: drain the ring now (as the logger thread does); paused, the logger thread leaves it to the test. */
    public static void drainAdasForTest(boolean pauseWorker) {
        sAdasDrainPausedForTest = pauseWorker;
        drainAdas();
    }

    /** For tests: the switch as if debug.eg.adas_log were set (true) or as the property says (false). */
    public static void setAdasForTest(boolean on) {
        sAdasOnForTest = on;
        sLastAdasCheckTime = Long.MIN_VALUE / 4;
        refreshAdasSwitch();
    }

    /** For tests: enable or disable cluster ADAS forwarding directly. */
    public static void setAdasFwdForTest(boolean on) {
        sAdasFwdForTest = on;
        sLastAdasCheckTime = Long.MIN_VALUE / 4;
        refreshAdasSwitch();
    }

    /** For tests: the last ADAS packet formatted for GPM forwarding, or null. */
    public static int[] adasFwdPacketForTest() {
        return sLastAdasFwdPacketForTest;
    }

    /** For tests: the ring emptied and its counts back to 0, the drain's memory and file closed. */
    public static void resetAdasForTest() {
        synchronized (ADAS_DRAIN_LOCK) {
            resetAdasLocked();
        }
    }

    private static void resetAdasLocked() {
        synchronized (ADAS_LOCK) {
            sAdasHead = 0;
            sAdasCount = 0;
            sAdasMaxCount = 0;
            sAdasSeen = 0;
            sAdasDropped = 0;
            sAdasCut = 0;
            sAdasNs = 0;
            sAdasNsMax = 0;
        }
        sAdasLast.clear();
        sAdasRepeats.clear();
        sAdasLogged = 0;
        sAdasRepeated = 0;
        sAdasLastStat = 0;
        sAdasOdo = 0;
        sAdasLastPosOffset = 0;
        sAdasPosFrc = 0;
        sAdasPosFow = 0;
        sAdasPosLanes = 0;
        sAdasHorizonGen = 1;
        sAdasLastFwdDropped = 0;
        sLastAdasPosFwdMs = 0;
        sLastAdasFwdPacketForTest = null;
        if (sAdasFos != null) {
            try { sAdasFos.close(); } catch (Throwable ignored) {}
            sAdasFos = null;
        }
        sAdasFile = null;
    }

    /** For tests: {in the ring, seen, dropped, cut}. */
    public static long[] adasCountsForTest() {
        synchronized (ADAS_LOCK) {
            return new long[]{sAdasCount, sAdasSeen, sAdasDropped, sAdasCut};
        }
    }

    private static boolean checkProjRoute() {
        boolean isProj = false;
        try {
            isProj = com.mnsoft.navi.util.NaviConfig.projectionRoute();
        } catch (Throwable ignored) {}
        if (!sProjRouteInitialized || isProj != sLastProjRoute) {
            sProjRouteInitialized = true;
            sLastProjRoute = isProj;
            enqueue(prefix("projection-route") + (isProj ? "true" : "false") + "\n");
        }
        return isProj;
    }

    private static void ensureWorker() {
        if (sWorker != null && sWorker.isAlive()) {
            return;
        }
        synchronized (sInitLock) {
            if (sWorker == null || !sWorker.isAlive()) {
                sWorker = new Thread(new Runnable() {
                    @Override
                    public void run() {
                        workerLoop();
                    }
                }, "EvergreenNaviLogger");
                sWorker.setDaemon(true);
                sWorker.start();
            }
        }
    }

    private static void enqueue(String line) {
        try {
            if (!isEnabled()) {
                return;
            }
            ensureWorker();
            if (!sQueue.offer(line)) {
                sDropCount++;
            }
        } catch (Throwable t) {
            // Never throw
        }
    }

    private static void rotateLogs(File logFile) {
        try {
            String path = logFile.getPath();
            for (int i = 2; i >= 1; i--) {
                File src = new File(path + "." + i);
                if (src.exists()) {
                    File dst = new File(path + "." + (i + 1));
                    if (dst.exists()) dst.delete();
                    src.renameTo(dst);
                }
            }
            File r1 = new File(path + ".1");
            if (r1.exists()) r1.delete();
            logFile.renameTo(r1);
        } catch (Throwable t) {
        }
    }

    private static FileOutputStream openLog(File logFile) throws java.io.IOException {
        boolean isNew = !logFile.exists() || logFile.length() == 0;
        FileOutputStream fos = new FileOutputStream(logFile, true);
        if (isNew) {
            String header = System.currentTimeMillis() + "\t" + SystemClock.uptimeMillis() + "\theader\t" + BUILD_HEADER;
            fos.write(header.getBytes("UTF-8"));
        }
        return fos;
    }

    private static void workerLoop() {
        FileOutputStream fos = null;
        File logFile = null;
        long lastFlush = System.currentTimeMillis();
        long lastSeen = lastFlush;

        while (true) {
            try {
                String line = sQueue.poll(sAdasOn ? ADAS_DRAIN_MS : 1000, TimeUnit.MILLISECONDS);
                adasTick();

                // A log removed while open (Clear Logs) starts again as a new file.
                long nowMs = System.currentTimeMillis();
                if (fos != null && nowMs - lastSeen > 1000) {
                    lastSeen = nowMs;
                    if (!logFile.exists()) {
                        try { fos.close(); } catch (Throwable ignored) {}
                        fos = null;
                    }
                }

                if (sDropCount > 0) {
                    int drops = sDropCount;
                    sDropCount = 0;
                    String dropMsg = System.currentTimeMillis() + "\t" + SystemClock.uptimeMillis() + "\tqueue-drops\t" + drops + "\n";
                    if (fos == null) {
                        logFile = new File(logDir(), LOG_NAME);
                        fos = openLog(logFile);
                    }
                    fos.write(dropMsg.getBytes("UTF-8"));
                }

                if (line != null) {
                    if (logFile != null && logFile.exists() && logFile.length() > MAX_SIZE) {
                        if (fos != null) {
                            try { fos.close(); } catch (Throwable ignored) {}
                            fos = null;
                        }
                        rotateLogs(logFile);
                    }

                    if (fos == null) {
                        logFile = new File(logDir(), LOG_NAME);
                        fos = openLog(logFile);
                    }

                    fos.write(line.getBytes("UTF-8"));

                    long now = System.currentTimeMillis();
                    if (now - lastFlush > 1000) {
                        fos.flush();
                        lastFlush = now;
                    }
                } else {
                    if (fos != null) {
                        fos.flush();
                        lastFlush = System.currentTimeMillis();
                    }
                    if (!isEnabled()) {
                        if (fos != null) {
                            try { fos.close(); } catch (Throwable ignored) {}
                            fos = null;
                        }
                    }
                }
            } catch (Throwable t) {
                if (fos != null) {
                    try { fos.close(); } catch (Throwable ignored) {}
                    fos = null;
                }
                try {
                    Thread.sleep(1000);
                } catch (InterruptedException ignored) {}
            }
        }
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

    private static String prefix(String kind) {
        return System.currentTimeMillis() + "\t" + SystemClock.uptimeMillis() + "\t" + kind + "\t";
    }

    public static void logDroppedLane(byte[] frame) {
        try {
            if (!isEnabled()) return;
            String fHex = (frame != null) ? bytesToHex(frame, 0, frame.length) : "";
            enqueue(prefix("navlane") + fHex + "\n");
        } catch (Throwable t) {}
    }

    private static String formatInts(int[] arr) {
        if (arr == null) return "null";
        StringBuilder sb = new StringBuilder();
        sb.append("[");
        for (int i = 0; i < arr.length; i++) {
            if (i > 0) sb.append(",");
            sb.append(arr[i]);
        }
        sb.append("]");
        return sb.toString();
    }

    private static String formatDoubles(double[] arr) {
        if (arr == null) return "null";
        StringBuilder sb = new StringBuilder();
        sb.append("[");
        for (int i = 0; i < arr.length; i++) {
            if (i > 0) sb.append(",");
            sb.append(arr[i]);
        }
        sb.append("]");
        return sb.toString();
    }

    private static String formatStrings(String[] arr) {
        if (arr == null) return "null";
        StringBuilder sb = new StringBuilder();
        sb.append("[");
        for (int i = 0; i < arr.length; i++) {
            if (i > 0) sb.append(",");
            sb.append(name(arr[i]));
        }
        sb.append("]");
        return sb.toString();
    }

    public static void logSendClusterData(int type, int[] iArr, double[] dArr, String[] sArr, byte[] bArr) {
        try {
            if (!isEnabled()) return;
            boolean isProj = checkProjRoute();

            String action = "fwd";
            if (isProj) {
                if (type == 0x17ef) {
                    action = "drop";
                } else if ((type <= 4 && type != 1 && type != 4) || (type >= 100 && type <= 102)) {
                    action = "drop";
                }
            }

            String iStr = formatInts(iArr);
            String dStr = positions(dArr);
            String sStr = formatStrings(sArr);
            String bHex = payload(bArr, Integer.MAX_VALUE);

            enqueue(prefix("sendClusterData") + type + "\t" + action + "\t" + iStr + "\t" + dStr + "\t" + sStr + "\t" + bHex + "\n");
        } catch (Throwable t) {}
    }

    public static void logNaviMessageB(int type, int[] iArr, double[] dArr, String[] sArr) {
        try {
            if (!isEnabled()) return;
            boolean isProj = checkProjRoute();

            String action = "fwd";
            if (isProj && (type == 0x17e6 || type == 0x17ea)) {
                action = "drop";
            }

            String iStr = formatInts(iArr);
            String dStr = positions(dArr);
            String sStr = formatStrings(sArr);

            enqueue(prefix("navi-msgB") + type + "\t" + action + "\t" + iStr + "\t" + dStr + "\t" + sStr + "\n");
        } catch (Throwable t) {}
    }

    public static void logSendClusterParser(byte[] bArr, int type) {
        try {
            if (!isEnabled()) return;
            boolean isProj = checkProjRoute();

            String action = "fwd";
            if (isProj) {
                if (type >= 0x4b && type <= 0x4f && type != 0x4b && type != 0x4f) {
                    action = "drop";
                } else if (type == 0xf0 || type == 0xf4 || type == 0xf5) {
                    action = "drop";
                }
            }

            int len = (bArr != null) ? bArr.length : 0;
            String bHex = payload(bArr, 1024);

            enqueue(prefix("navi-parser") + type + "\t" + action + "\t" + len + "\t" + bHex + "\n");
        } catch (Throwable t) {}
    }

    public static void logLaneInformation(Object obj) {
        try {
            if (!isEnabled()) return;
            if (obj == null) {
                enqueue(prefix("navi-tp-lane") + "null\n");
                return;
            }
            Class<?> cls = obj.getClass();
            int numLanes = cls.getField("numLanes").getInt(obj);
            byte[] directionInfo = (byte[]) cls.getField("directionInfo").get(obj);
            byte[] recommendedDirectionInfo = (byte[]) cls.getField("recommendedDirectionInfo").get(obj);
            byte possibleLaneInfo = cls.getField("possibleLaneInfo").getByte(obj);
            int leftPocket = cls.getField("leftPocketLane").getInt(obj);
            int rightPocket = cls.getField("rightPocketLane").getInt(obj);
            byte overpass = cls.getField("overpassInfo").getByte(obj);
            byte underpass = cls.getField("underpassInfo").getByte(obj);
            byte busOnly = cls.getField("busOnlyPassInfo").getByte(obj);

            String dirHex = (directionInfo != null) ? bytesToHex(directionInfo, 0, directionInfo.length) : "";
            String recHex = (recommendedDirectionInfo != null) ? bytesToHex(recommendedDirectionInfo, 0, recommendedDirectionInfo.length) : "";

            enqueue(prefix("navi-tp-lane") + numLanes + "\t" + dirHex + "\t" + recHex + "\t" + (possibleLaneInfo & 0xFF) + "\t" + leftPocket + "\t" + rightPocket + "\t" + (overpass & 0xFF) + "\t" + (underpass & 0xFF) + "\t" + (busOnly & 0xFF) + "\n");
        } catch (Throwable t) {}
    }

    public static void logNaviCluster(String call, String args) {
        try {
            if (!isEnabled()) return;
            enqueue(prefix("navi-cluster") + call + "\t" + (args != null ? args : "") + "\n");
        } catch (Throwable t) {}
    }

    public static void logNaviOperationStatus(int status, String tag) {
        try {
            if (!isEnabled()) return;
            String t = (tag != null) ? tag : "";
            logNaviCluster("updateOperationStatus", status + "\t" + t);
        } catch (Throwable t) {}
    }

    public static void logNaviOperationStatus(int status) {
        logNaviOperationStatus(status, "");
    }

    public static void logResponseNaviDayNightStatus(boolean isDay, String tag) {
        try {
            if (!isEnabled()) return;
            String t = (tag != null) ? tag : "";
            logNaviCluster("responseNaviDayNightStatus", isDay + "\t" + t);
        } catch (Throwable t) {}
    }

    public static void logResponseNaviDayNightStatus(boolean isDay) {
        logResponseNaviDayNightStatus(isDay, "");
    }

    public static void logUpdateSTD_NAVI_PE_00_Info(int p1, int p2, int p3, int p4, int p5, int p6) {
        try {
            if (!isEnabled()) return;
            enqueue(prefix("navi-pe00") + p1 + "\t" + p2 + "\t" + p3 + "\t" + p4 + "\t" + p5 + "\t" + p6 + "\n");
        } catch (Throwable t) {}
    }

    public static void logOnHandleCANStatusCheck(boolean status) {
        try {
            if (!isEnabled()) return;
            enqueue(prefix("cluster-req") + "onHandleCANStatusCheck\t" + status + "\n");
        } catch (Throwable t) {}
    }

    public static void logOnHandleNaviAliveStatus() {
        try {
            if (!isEnabled()) return;
            enqueue(prefix("cluster-req") + "onHandleNaviAliveStatus\n");
        } catch (Throwable t) {}
    }

    public static void logOnHandleNaviDayNightStatus() {
        try {
            if (!isEnabled()) return;
            enqueue(prefix("cluster-req") + "onHandleNaviDayNightStatus\n");
        } catch (Throwable t) {}
    }

    public static void logOnHandleNaviSCCSync() {
        try {
            if (!isEnabled()) return;
            enqueue(prefix("cluster-req") + "onHandleNaviSCCSync\n");
        } catch (Throwable t) {}
    }

    public static void logNaviDistanceUnit(int unit) {
        try {
            if (!isEnabled()) return;
            logNaviCluster("updateDistanceUnit", Integer.toString(unit));
        } catch (Throwable t) {}
    }

    public static void logNaviDistanceUnitNew(int unit) {
        try {
            if (!isEnabled()) return;
            logNaviCluster("updateDistanceUnitNew", Integer.toString(unit));
        } catch (Throwable t) {}
    }

    public static void logNaviConfigNightFlag(boolean isNight) {
        try {
            if (!isEnabled()) return;
            enqueue(prefix("navi-night-flag") + isNight + "\n");
        } catch (Throwable t) {}
    }

    public static void logTunnelEnterState(int state) {
        try {
            noteTunnelState(state);
            if (!isEnabled()) return;
            enqueue(prefix("navi-tunnel-state") + state + "\n");
        } catch (Throwable t) {}
    }

    // --- Car Lanes Broadcast Sender ---
    private static class CarLanesItem {
        final String kind;
        final byte[] frame;
        final int[] dist;
        final long up;

        CarLanesItem(String kind, byte[] frame, int[] dist, long up) {
            this.kind = kind;
            this.frame = frame;
            this.dist = dist;
            this.up = up;
        }
    }

    private static final BlockingQueue<CarLanesItem> sCarLanesQueue = new ArrayBlockingQueue<CarLanesItem>(16);
    private static volatile Thread sCarLanesSenderThread = null;
    private static final Object sCarLanesLock = new Object();

    private static Context getNaviContext() {
        try {
            Field f = com.mnsoft.navi.util.NaviConfig.class.getDeclaredField("hl");
            f.setAccessible(true);
            Context ctx = (Context) f.get(null);
            if (ctx != null) return ctx;
        } catch (Throwable ignored) {}
        try {
            return com.mnsoft.navi.util.NaviConfig.dT();
        } catch (Throwable ignored) {}
        return null;
    }

    private static void ensureCarLanesSender() {
        if (sCarLanesSenderThread != null && sCarLanesSenderThread.isAlive()) {
            return;
        }
        synchronized (sCarLanesLock) {
            if (sCarLanesSenderThread == null || !sCarLanesSenderThread.isAlive()) {
                sCarLanesSenderThread = new Thread(new Runnable() {
                    @Override
                    public void run() {
                        carLanesSenderLoop();
                    }
                }, "EvergreenCarLanesSender");
                sCarLanesSenderThread.setDaemon(true);
                sCarLanesSenderThread.start();
            }
        }
    }

    private static void carLanesSenderLoop() {
        while (true) {
            try {
                CarLanesItem item = sCarLanesQueue.poll(1000, TimeUnit.MILLISECONDS);
                refreshAdasSwitch();
                long now = SystemClock.uptimeMillis();
                processCarLanesStep(getNaviContext(), item, now);
            } catch (Throwable t) {
                // Keep loop alive, never throw
            }
        }
    }

    static void processCarLanesStep(Context ctx, CarLanesItem item, long now) {
        if (item != null) {
            dispatchCarLanesItem(ctx, item, now);
        }
        if (sTunnelState == 1 && now - sTunnelSent >= TUNNEL_REPEAT_MS && isTunnelFeedEnabled()) {
            dispatchCarLanesItem(ctx, new CarLanesItem("tunnel", null, new int[]{1}, now), now);
        }
        int[] last = sLastTrap;
        if (last != null && now - sLastTrapSent >= TRAP_REPEAT_MS && projectionRouteNow() && isBarFeedEnabled()) {
            dispatchCarLanesItem(ctx, new CarLanesItem("trap", null, last, now), now);
        }
    }

    private static void dispatchCarLanesItem(Context ctx, CarLanesItem item, long now) {
        if ("trap".equals(item.kind)) {
            sLastTrapSent = now;
            sTrapSendCount++;
        } else if ("tunnel".equals(item.kind)) {
            sTunnelSent = now;
            sTunnelSendCount++;
        }
        if (ctx == null) {
            return;
        }
        Intent intent = new Intent("com.evergreen.CAR_LANES");
        intent.setPackage("com.google.android.projection.sink");
        intent.putExtra("kind", item.kind);
        if ("frame".equals(item.kind) && item.frame != null) {
            intent.putExtra("frame", item.frame);
        } else if ("dist".equals(item.kind) && item.dist != null) {
            intent.putExtra("dist", item.dist);
        } else if ("trap".equals(item.kind) && item.dist != null) {
            intent.putExtra("trap", item.dist);
        } else if ("adas".equals(item.kind) && item.dist != null) {
            intent.putExtra("adas", item.dist);
        } else if ("tunnel".equals(item.kind) && item.dist != null) {
            intent.putExtra("tunnel", item.dist);
        }
        intent.putExtra("up", item.up);
        ctx.sendBroadcast(intent, "com.hkmc.permission.BROADCASTRECEIVER");
    }

    // --- Whether the car is in a tunnel, for GPM's day/night ---
    private static volatile int sTunnelState = -1;
    private static volatile long sTunnelSent = 0;
    private static volatile int sTunnelSendCount = 0;
    /** While the car is in a tunnel, that is repeated this often: GPM lets a state it hasn't heard again lapse. */
    static final long TUNNEL_REPEAT_MS = 5000;

    /** The engine's tunnel state (1 in a tunnel). Each change goes to GPM. */
    static void noteTunnelState(int state) {
        if (!isTunnelFeedEnabled()) {
            sTunnelState = -1;
            return;
        }
        int in = state == 1 ? 1 : 0;
        if (in == sTunnelState) return;
        boolean first = sTunnelState < 0;
        sTunnelState = in;
        if (first && in == 0) return;
        ensureCarLanesSender();
        CarLanesItem item = new CarLanesItem("tunnel", null, new int[]{in}, SystemClock.uptimeMillis());
        if (!sCarLanesQueue.offer(item)) {
            sCarLanesQueue.poll();
            sCarLanesQueue.offer(item);
        }
    }

    public static int tunnelSendCountForTest() { return sTunnelSendCount; }

    public static void resetTunnelForTest() {
        sTunnelState = -1;
        sTunnelSent = 0;
        sTunnelSendCount = 0;
        sCarLanesQueue.clear();
    }

    // --- The car's trap frames (speed limit, cameras), for GPM to send back with its distance bar ---
    private static volatile int[] sLastTrap = null;
    private static volatile long sLastTrapSent = 0;
    private static volatile int sTrapSendCount = 0;
    /** While a projected route runs, the latest trap frame is repeated this often, so GPM always has a current one. */
    static final long TRAP_REPEAT_MS = 5000;

    public static void setLastTrapForTest(int[] trap, long lastSentMs) {
        sLastTrap = trap;
        sLastTrapSent = lastSentMs;
        sTrapSendCount = 0;
    }

    public static int getTrapSendCountForTest() {
        return sTrapSendCount;
    }

    public static void processCarLanesDistForTest(int[] dist, long now) {
        processCarLanesStep(null, new CarLanesItem("dist", null, dist, now), now);
    }

    // --- The car's compass, shown again when a projected route ends ---
    // Under phone guidance the navigation app's compass frames (type 0, display type 8) are muted,
    // and once the route ends the car sends one only when the heading moves to another 22.5-degree
    // step: parked, never. The latest compass the app sent or had muted is kept, and the first frame
    // after a projected route ends (the app sends one about every second) starts a thread that, a
    // second after the latest such end, sends it once, unless a route has started again. The thread
    // then ends.
    private static final Object COMPASS_LOCK = new Object();
    private static volatile int[] sLastCompass = null;
    private static volatile boolean sCompassProj = false;
    private static Thread sCompassThread = null;
    /** When the latest projected route ended (uptime ms). */
    private static volatile long sCompassEndAt = 0;
    private static volatile int sCompassSends = 0;
    /** After a projected route ends, the compass is sent again this much later (after GPM's empty frame). */
    static final long COMPASS_RESEND_MS = 1000;

    /**
     * sendClusterData's frames, at its start: the compass kept (above), the route's end noticed. With
     * ar_hud, the trap frame (type 1, its int array) goes to GPM as well.
     */
    public static void noteClusterData(int type, int[] ints) {
        try {
            boolean proj = projectionRouteNow();
            if (sCompassProj && !proj) {
                sCompassEndAt = SystemClock.uptimeMillis();
                startCompassResend();
            }
            sCompassProj = proj;
            if (type == 0 && ints != null && ints.length >= 8 && ints[0] == 8) {
                int[] c = new int[ints.length];
                System.arraycopy(ints, 0, c, 0, ints.length);
                sLastCompass = c;
                return;
            }
            if (!isBarFeedEnabled()) {
                sLastTrap = null;
                return;
            }
            if (type != 1 || ints == null || ints.length < 22) return;
            int[] copy = new int[ints.length];
            System.arraycopy(ints, 0, copy, 0, ints.length);
            sLastTrap = copy;
            ensureCarLanesSender();
            sCarLanesQueue.offer(new CarLanesItem("trap", null, copy, SystemClock.uptimeMillis()));
        } catch (Throwable t) {
            // Never throw
        }
    }

    private static void startCompassResend() {
        synchronized (COMPASS_LOCK) {
            if (sCompassThread != null || sLastCompass == null) return;
            sCompassThread = new Thread(new Runnable() {
                @Override
                public void run() {
                    resendCompass();
                }
            }, "EvergreenCompass");
            sCompassThread.setDaemon(true);
            sCompassThread.start();
        }
    }

    /**
     * A second after the latest route end: the kept compass, once, unless a route has started again.
     * A route that ends after the wait is over gets a resend of its own.
     */
    private static void resendCompass() {
        long end = 0;
        try {
            while (true) {
                end = sCompassEndAt;
                long wait = end + COMPASS_RESEND_MS - SystemClock.uptimeMillis();
                if (wait <= 0) break;
                Thread.sleep(wait);
            }
            int[] c = sLastCompass;
            if (c != null && !projectionRouteNow()) {
                Class.forName("com.mnsoft.navi.d.a")
                        .getMethod("sendClusterData", int.class, int[].class, double[].class, String[].class, byte[].class)
                        .invoke(null, 0, c.clone(), null, null, null);
                sCompassSends++;
                enqueue(prefix("compass-resend") + c[2] + "\n");
            }
        } catch (Throwable t) {
            // Never throw
        } finally {
            boolean again;
            synchronized (COMPASS_LOCK) {
                sCompassThread = null;
                again = sCompassEndAt != end;
            }
            if (again) startCompassResend();
        }
    }

    public static int compassSendsForTest() {
        return sCompassSends;
    }

    public static boolean compassThreadForTest() {
        synchronized (COMPASS_LOCK) {
            return sCompassThread != null;
        }
    }

    private static boolean projectionRouteNow() {
        try {
            return com.mnsoft.navi.util.NaviConfig.projectionRoute();
        } catch (Throwable t) {
            return false;
        }
    }

    // --- The car's lane frames and distance, for GPM's car lanes (persist.eg.car_lanes=1 only) ---
    private static volatile boolean sCarLanesCache = false;
    private static volatile long sLastCarLanesCheckTime = Long.MIN_VALUE / 4;
    private static volatile int sCarLanesOffered = 0;

    /** persist.eg.car_lanes: checked at most every 2 s; off, nothing goes to GPM. */
    static boolean isCarLanesEnabled() {
        long now = SystemClock.uptimeMillis();
        if (now - sLastCarLanesCheckTime > 2000 || now < sLastCarLanesCheckTime) {
            sLastCarLanesCheckTime = now;
            sCarLanesCache = switchOn("car_lanes");
        }
        return sCarLanesCache;
    }

    public static int carLanesOfferedForTest() {
        return sCarLanesOffered;
    }

    /** For tests: whether the thread that sends to GPM was ever started. */
    public static boolean carLanesSenderStartedForTest() {
        return sCarLanesSenderThread != null;
    }

    public static void sendCarLanesFrame(byte[] frame) {
        try {
            if (frame == null || !isCarLanesEnabled()) return;
            sCarLanesOffered++;
            byte[] copy = new byte[frame.length];
            System.arraycopy(frame, 0, copy, 0, frame.length);
            ensureCarLanesSender();
            sCarLanesQueue.offer(new CarLanesItem("frame", copy, null, SystemClock.uptimeMillis()));
        } catch (Throwable t) {
            // Never throw
        }
    }

    public static void sendCarLanesDist(int[] distArray) {
        try {
            if (distArray == null || distArray.length < 3 || !isCarLanesEnabled()) return;
            sCarLanesOffered++;
            int[] dist = new int[]{distArray[0], distArray[1], distArray[2]};
            ensureCarLanesSender();
            sCarLanesQueue.offer(new CarLanesItem("dist", null, dist, SystemClock.uptimeMillis()));
        } catch (Throwable t) {
            // Never throw
        }
    }
}
