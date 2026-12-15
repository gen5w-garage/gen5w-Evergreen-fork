package com.mnsoft.navi.d;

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
    // Each switch is the property persist.eg.<name>, on when 1.
    private static volatile Method sPropGet = null;
    private static volatile boolean sPropLogged = false;

    private static volatile Thread sWorker = null;
    private static final Object sInitLock = new Object();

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

    // Testing hooks
    public static void resetSwitchCachesForTest() {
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

    // --- The driver-assist map feed (NativeCall's sendClusterADASUnited): forwarding ---
    // Cluster forwarding (0x31-0x33) runs whenever persist.eg.ar_hud=1. The navigation engine's
    // callback threads only copy each message into a ring
    // allocated here once (fixed slots, at most ADAS_SLOT_BYTES each, the cap taken before the copy);
    // the logger thread drains it.
    static final int ADAS_SLOTS = 256;
    static final int ADAS_SLOT_BYTES = 64;
    static final long ADAS_DRAIN_MS = 200;
    /** Which NativeCall method a message came through. */
    static final int ADAS_UNITED = 1;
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
    private static int sAdasHead = 0, sAdasCount = 0;
    private static long sAdasSeen = 0, sAdasDropped = 0, sAdasCut = 0;
    private static volatile boolean sAdasOn = false;
    private static volatile boolean sAdasFwdOn = false;
    private static volatile boolean sAdasFwdForTest = false;
    private static volatile long sLastAdasCheckTime = Long.MIN_VALUE / 4;

    /** ar_hud, for the forwarding. */
    private static void refreshAdasSwitch() {
        long now = SystemClock.uptimeMillis();
        if (now - sLastAdasCheckTime <= 2000 && !sAdasFwdForTest) return;
        sLastAdasCheckTime = now;
        boolean fwdOn = sAdasFwdForTest || switchOn("ar_hud");
        boolean on = fwdOn;
        sAdasFwdOn = fwdOn;
        sAdasOn = on;
        if (on) ensureWorker();
    }

    /** NativeCall.sendClusterADASUnited, at its start: type 0x31-0x3d carry bytes, 0x17eb ints. */
    public static void tapAdasUnited(int type, int[] ints, double[] doubles, String[] strings, byte[] bytes) {
        if (!sAdasOn) return;
        if (type < 0x31 || type > 0x33 || bytes == null || bytes.length < 8) return;
        adasPut(ADAS_UNITED, type, bytes, ints, doubles, strings);
    }

    /**
     * One message into the ring, on the caller's thread: no allocation, no I/O, nothing changed in
     * the arguments, nothing thrown. The bytes (or else the ints) up to ADAS_SLOT_BYTES are copied;
     * a full ring counts the message as dropped.
     */
    static void adasPut(int method, int type, byte[] bytes, int[] ints, double[] doubles, String[] strings) {
        try {
            long up = SystemClock.uptimeMillis();
            synchronized (ADAS_LOCK) {
                sAdasSeen++;
                if (sAdasCount >= ADAS_SLOTS) {
                    sAdasDropped++;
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
            }
        } catch (Throwable t) {
            // Never throw into the navigation engine
        }
    }

    // The logger thread's side (only it touches these)
    private static final byte[] sDrainBytes = new byte[ADAS_SLOT_BYTES];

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
     * off takes effect without waiting for one of the navigation app's
     * hooks, then the ring drained.
     */
    private static void adasTick() {
        refreshAdasSwitch();
        if (!sAdasDrainPausedForTest) drainAdas();
    }

    /** On the logger thread: the ring's messages into the GPM forward queue. */
    static void drainAdas() {
        synchronized (ADAS_DRAIN_LOCK) {
            drainAdasLocked();
        }
    }

    private static void drainAdasLocked() {
        try {
            int method, type, n;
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
            }
            while (true) {
                synchronized (ADAS_LOCK) {
                    if (sAdasCount == 0) break;
                    int slot = sAdasHead;
                    method = sAdasMethod[slot];
                    type = sAdasType[slot];
                    n = sAdasCopied[slot];
                    asInts = sAdasInts[slot];
                    up = sAdasUp[slot];
                    System.arraycopy(sAdasBytes, slot * ADAS_SLOT_BYTES, sDrainBytes, 0, n);
                    sAdasHead = (sAdasHead + 1) % ADAS_SLOTS;
                    sAdasCount--;
                }
                lastUp = up;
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
        } catch (Throwable t) {
            // Never throw
        }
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

    /** For tests: drain the ring now (as the logger thread does); paused, the logger thread leaves it to the test. */
    public static void drainAdasForTest(boolean pauseWorker) {
        sAdasDrainPausedForTest = pauseWorker;
        drainAdas();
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

    /** For tests: the ring emptied and its counts back to 0, the drain's memory cleared. */
    public static void resetAdasForTest() {
        synchronized (ADAS_DRAIN_LOCK) {
            resetAdasLocked();
        }
    }

    private static void resetAdasLocked() {
        synchronized (ADAS_LOCK) {
            sAdasHead = 0;
            sAdasCount = 0;
            sAdasSeen = 0;
            sAdasDropped = 0;
            sAdasCut = 0;
        }
        sAdasOdo = 0;
        sAdasLastPosOffset = 0;
        sAdasPosFrc = 0;
        sAdasPosFow = 0;
        sAdasPosLanes = 0;
        sAdasHorizonGen = 1;
        sAdasLastFwdDropped = 0;
        sLastAdasPosFwdMs = 0;
        sLastAdasFwdPacketForTest = null;
    }

    /** For tests: {in the ring, seen, dropped, cut}. */
    public static long[] adasCountsForTest() {
        synchronized (ADAS_LOCK) {
            return new long[]{sAdasCount, sAdasSeen, sAdasDropped, sAdasCut};
        }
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

    private static void workerLoop() {
        while (true) {
            try {
                Thread.sleep(sAdasOn ? ADAS_DRAIN_MS : 1000);
                adasTick();
            } catch (Throwable t) {
                try {
                    Thread.sleep(1000);
                } catch (InterruptedException ignored) {}
            }
        }
    }

    /** NativeCall.retCommonStatus, the engine's tunnel state (noteTunnelState). */
    public static void logTunnelEnterState(int state) {
        try {
            noteTunnelState(state);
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
            // The driver-assist forwarding's switch (ar_hud), read again at most every 2 s
            refreshAdasSwitch();
        } catch (Throwable t) {
            // Never throw
        }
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
