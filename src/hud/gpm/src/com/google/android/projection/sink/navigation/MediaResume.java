package com.google.android.projection.sink.navigation;

import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.view.KeyEvent;
import com.google.android.projection.service.GalConnectionSession;

/**
 * Music back after a dropped session. When a session ends while the phone's last reported
 * playback state is playing and the next session begins within WINDOW_MS of that end, the next
 * session's first media status decides: if it is not playing, one MEDIA_PLAY press (down, then
 * up) goes to that session, posted to the main thread, where steering-wheel keys are forwarded
 * from. Each session decides once, at its first media status, and that uses up the drop, so a
 * drop gets at most one press. A session that ends before any media status leaves the drop as
 * it was. A head unit that slept between the drop and the next session (the car was turned off)
 * makes it a fresh start. persist.eg.aa_resume: on when 1. Each decision is one line in
 * the log, and so is the phone reporting playing after a press. Each session's start (with the
 * time since the previous one ended) and end is a line too.
 */
public final class MediaResume {
    static final long WINDOW_MS = 120 * 1000;
    /** Protos.MediaPlaybackStatus.State.PLAYING, as onMediaStatus passes it. */
    static final int PLAYING = 2;
    /** Sleep longer than this between a drop and the next session means the car was turned off. */
    static final long SLEEP_MS = 2000;
    /** A playing status this soon after a press is logged as the press working. */
    static final long RESUMED_MS = 15 * 1000;
    private static final long NONE = Long.MIN_VALUE;

    private static Object sSession = null;
    private static long sSessionStart = 0;
    private static long sSessionAsleep = 0;
    private static boolean sDecided = false;
    private static int sState = -1;
    private static long sStateAsleep = 0;
    private static long sPressedAt = NONE;

    private static long sDropAt = NONE;
    private static int sDropState = -1;
    private static long sDropAsleep = 0;
    private static long sEndAt = NONE;
    private static long sEndAsleep = 0;

    private static Handler sMain = null;
    private static volatile Long sMockNow = null;
    private static volatile long sMockAsleep = 0;
    private static volatile String sLastLine = null;
    private static volatile int sLines = 0;
    private static volatile String sLastSessionLine = null;

    private MediaResume() {}

    private static long now() {
        Long m = sMockNow;
        return m != null ? m.longValue() : SystemClock.elapsedRealtime();
    }

    /** Time spent asleep since boot: the realtime clock counts sleep, the uptime clock doesn't. */
    private static long asleep() {
        Long m = sMockNow;
        return m != null ? sMockAsleep : SystemClock.elapsedRealtime() - SystemClock.uptimeMillis();
    }

    static boolean isEnabled() {
        String v = LaneLogger.prop("persist.eg.aa_resume");
        return "1".equals(v);
    }

    /** A session is up: from its initializeGal to its finalizeGal. */
    static boolean inSession() {
        synchronized (MediaResume.class) {
            return sSession != null;
        }
    }

    public static void onSessionStart(Object session) {
        try {
            String line;
            synchronized (MediaResume.class) {
                if (session == null || session == sSession) return;
                sSession = session;
                sSessionStart = now();
                sSessionAsleep = asleep();
                sDecided = false;
                sState = -1;
                sStateAsleep = sSessionAsleep;
                sPressedAt = NONE;
                boolean ended = sEndAt != NONE;
                line = "start\tgap=" + (ended ? sSessionStart - sEndAt : -1)
                        + "\tslept=" + (ended ? sSessionAsleep - sEndAsleep : -1);
            }
            AaState.started(now());
            logSession(line);
        } catch (Throwable t) {
            // Never throw into the receiver
        }
    }

    public static void onSessionEnd(Object session) {
        try {
            String line;
            long length;
            synchronized (MediaResume.class) {
                if (session == null || session != sSession) return;
                sEndAt = now();
                sEndAsleep = asleep();
                if (sDecided) {
                    sDropAt = sEndAt;
                    sDropState = sState;
                    sDropAsleep = sStateAsleep;
                }
                sSession = null;
                length = sEndAt - sSessionStart;
                line = "end\tlength=" + length + "\tstate=" + sState;
            }
            AaState.ended(now(), length);
            logSession(line);
        } catch (Throwable t) {
            // Never throw into the receiver
        }
    }

    public static void onMediaStatus(Object session, int state) {
        try {
            String decision;
            String line;
            synchronized (MediaResume.class) {
                if (session == null || session != sSession) return;
                sState = state;
                sStateAsleep = asleep();
                if (sDecided) {
                    if (sPressedAt == NONE || state != PLAYING) return;
                    long after = now() - sPressedAt;
                    sPressedAt = NONE;
                    if (after > RESUMED_MS) return;
                    decision = "resumed";
                    line = "resumed\tafter=" + after;
                } else {
                    sDecided = true;
                    boolean drop = sDropAt != NONE;
                    decision = decide(state);
                    line = decision + "\tgap=" + (drop ? sSessionStart - sDropAt : -1)
                            + "\tend_state=" + (drop ? sDropState : -1) + "\tstate=" + state;
                    sDropAt = NONE;
                    if ("sent".equals(decision)) sPressedAt = now();
                }
            }
            log(line);
            if ("sent".equals(decision)) press(session);
        } catch (Throwable t) {
            // Never throw into the receiver's callback
        }
    }

    private static String decide(int state) {
        if (!isEnabled()) return "skipped:off";
        if (sDropAt == NONE) return "skipped:fresh";
        if (sDropState != PLAYING) return "skipped:not-playing-at-drop";
        if (sSessionAsleep - sDropAsleep > SLEEP_MS) return "skipped:slept";
        if (sSessionStart - sDropAt > WINDOW_MS) return "skipped:late";
        if (state == PLAYING) return "skipped:playing";
        return "sent";
    }

    private static void press(final Object session) {
        try {
            mainHandler().post(new Runnable() {
                @Override
                public void run() {
                    try {
                        GalConnectionSession s = (GalConnectionSession) session;
                        s.sendKeyEvent(KeyEvent.KEYCODE_MEDIA_PLAY, KeyEvent.ACTION_DOWN, 0);
                        s.sendKeyEvent(KeyEvent.KEYCODE_MEDIA_PLAY, KeyEvent.ACTION_UP, 0);
                    } catch (Throwable t) {
                        log("send-failed:" + t.getClass().getSimpleName());
                    }
                }
            });
        } catch (Throwable t) {
            log("send-failed:" + t.getClass().getSimpleName());
        }
    }

    private static synchronized Handler mainHandler() {
        if (sMain == null) sMain = new Handler(Looper.getMainLooper());
        return sMain;
    }

    private static synchronized void log(String line) {
        sLastLine = line;
        sLines++;
        LaneLogger.logMediaResume(line);
    }

    private static void logSession(String line) {
        sLastSessionLine = line;
        LaneLogger.logAaSession(line);
    }

    // Testing hooks
    public static void setMockNowForTest(Long nowMs) {
        sMockNow = nowMs;
    }

    /** Time asleep since boot while the clock is mocked. */
    public static void setMockAsleepForTest(long asleepMs) {
        sMockAsleep = asleepMs;
    }

    public static synchronized void resetForTest() {
        sSession = null;
        sSessionStart = 0;
        sSessionAsleep = 0;
        sDecided = false;
        sState = -1;
        sStateAsleep = 0;
        sPressedAt = NONE;
        sDropAt = NONE;
        sDropState = -1;
        sDropAsleep = 0;
        sEndAt = NONE;
        sEndAsleep = 0;
        sMockAsleep = 0;
        sLastLine = null;
        sLines = 0;
        sLastSessionLine = null;
    }

    public static String lastLineForTest() {
        return sLastLine;
    }

    public static int linesForTest() {
        return sLines;
    }

    public static String lastSessionLineForTest() {
        return sLastSessionLine;
    }
}
