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
        sLastFeedCheckTime = Long.MIN_VALUE / 4;
    }

    // --- What goes to GPM, only while the GPM feature that uses it is on: the tunnel state for day
    // and night (night_hold). With it off, nothing goes to GPM and no thread is started for it. Checked at
    // most every 2 s.
    private static volatile boolean sNightFeedCache = false;
    private static volatile long sLastFeedCheckTime = Long.MIN_VALUE / 4;

    private static void refreshFeedSwitches() {
        long now = SystemClock.uptimeMillis();
        if (now - sLastFeedCheckTime <= 2000 && now >= sLastFeedCheckTime) return;
        sLastFeedCheckTime = now;
        sNightFeedCache = switchOn("night_hold");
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
    }

    private static void dispatchCarLanesItem(Context ctx, CarLanesItem item, long now) {
        if ("tunnel".equals(item.kind)) {
            sTunnelSent = now;
            sTunnelSendCount++;
        }
        if (ctx == null) {
            return;
        }
        Intent intent = new Intent("com.evergreen.CAR_LANES");
        intent.setPackage("com.google.android.projection.sink");
        intent.putExtra("kind", item.kind);
        if ("tunnel".equals(item.kind) && item.dist != null) {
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

    public static void processCarLanesDistForTest(int[] dist, long now) {
        processCarLanesStep(null, new CarLanesItem("dist", null, dist, now), now);
    }

    /** For tests: whether the thread that sends to GPM was ever started. */
    public static boolean carLanesSenderStartedForTest() {
        return sCarLanesSenderThread != null;
    }
}
