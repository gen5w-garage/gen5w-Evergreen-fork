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
