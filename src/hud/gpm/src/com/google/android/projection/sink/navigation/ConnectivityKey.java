package com.google.android.projection.sink.navigation;

import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.util.Log;
import com.google.android.projection.sink.d.d;

/**
 * The head unit's custom key, set to Phone Projection, around Android Auto. One short press starts
 * two things at once: when AA is connected, the car's mode manager sends GPM_CUSTOM_SHORTCUT, on
 * which GPM brings AA's screen forward when it is not in front; PhoneProjection also opens its
 * connectivity pop-over (WirelessAlertDialogActivity, popup_type 7-10, which only this key opens).
 *
 * A press counts when, at its key down, AA was not in front (GPM's own check, d.cd()). Two paths
 * close that pop-over with the broadcast PhoneProjection itself closes it with (WIRELESS_CLOSE,
 * plus one retry RETRY_MS later if it is still on top):
 *  1. AA already connected: GPM brings AA forward for that hardware-key shortcut, then the
 *     pop-over starts and resumes within WINDOW_MS of the key down.
 *  2. AA connecting: the key was pressed before AA finished connecting (no shortcut), so the
 *     pop-over stayed open; when AA's GAL session starts (GalConnectionSession.initializeGal), an
 *     open connectivity pop-over still on top is closed at once, and one starting around that
 *     handshake (before or within CONNECT_WINDOW_MS after initializeGal, while the session is
 *     still live) is closed when it resumes within WINDOW_MS of initializeGal. Closing before
 *     PhoneProjection's own late Connected close avoids a tap on the stale pop-over triggering
 *     connectivityConnectAnotherDevice() -> disconnectPP -> BYEBYE.
 *
 * A press that found AA in front, any other pop-up type (the same activity shows all of them; one
 * starting cancels both paths), a dismissed pop-over, and a missed step leave PhoneProjection's
 * pop-over as it is. Each key down starts a new press and drops what the last one left, a pending
 * retry included. No key or BACK is ever sent. Each decision is one line in the system log.
 */
public final class ConnectivityKey {
    /** KEYCODE_SHORTCUT_CUSTOM: the head unit's custom key. */
    static final int KEYCODE = 279;
    static final int ACTION_DOWN = 0;
    /** com.hkmc.mode.ModeConstants.ShortcutReason.HWKEY: the shortcut came from a hardware key. */
    static final int REASON_HWKEY = 3;
    static final String EXTRA_REASON = "com.hkmc.mode.EXTRA_SHORTCUT_REASON";
    static final String POPOVER_PACKAGE = "com.daudio.app.phoneprojection";
    static final String POPOVER_CLASS = "com.daudio.app.phoneprojection.wireless.popup.WirelessAlertDialogActivity";
    static final String EXTRA_POPUP_TYPE = "popup_type";
    /** The connectivity pop-over's types; the activity's other types are other pop-ups. */
    static final int FIRST_TYPE = 7, LAST_TYPE = 10;
    static final String ACTION_CLOSE = "com.daudio.app.PhoneProjection.WIRELESS_CLOSE";
    /** Key down (or session start) to the pop-over's resume; generous, since a miss is stock. */
    static final long WINDOW_MS = 3000;
    /** How long after initializeGal a new press's pop-over still counts as mid-connect. */
    static final long CONNECT_WINDOW_MS = WINDOW_MS;
    /** PhoneProjection takes the close on its main thread, which may still be drawing the pop-over. */
    static final long RETRY_MS = 800;

    private static final String TAG = "Leafia";

    static final int IDLE = 0, PRESSED = 1, FORWARD = 2, ARMED = 3, CLOSED = 4;
    static final int POPOVER_NONE = 0, POPOVER_STARTING = 1, POPOVER_RESUMED = 2, POPOVER_ARMED = 3;

    /** What the hooks need from the head unit; host tests put their own in. */
    interface Env {
        long now();

        boolean aaInFront(d utils);

        boolean popOverOnTop(d utils);

        void sendClose(Context context);

        void later(Runnable r, long delayMs);
    }

    static final class Device implements Env {
        private Handler mMain;

        @Override
        public long now() {
            return SystemClock.uptimeMillis();
        }

        /** Unknown counts as in front: the press is then left alone. */
        @Override
        public boolean aaInFront(d utils) {
            try {
                return utils.cd();
            } catch (Throwable t) {
                return true;
            }
        }

        @Override
        public boolean popOverOnTop(d utils) {
            try {
                return utils.o(POPOVER_CLASS);
            } catch (Throwable t) {
                return false;
            }
        }

        /** As PhoneProjection's own WirelessPhoneProjectionService.dr(): a bare intent, no permission. */
        @Override
        public void sendClose(Context context) {
            context.sendBroadcast(new Intent(ACTION_CLOSE));
        }

        @Override
        public synchronized void later(Runnable r, long delayMs) {
            if (mMain == null) mMain = new Handler(Looper.getMainLooper());
            mMain.postDelayed(r, delayMs);
        }
    }

    private static Env sEnv = new Device();
    private static int sPress = 0;
    private static long sPressAt = 0;
    private static d sUtils = null;
    private static int sState = IDLE;
    private static int sPopOver = POPOVER_NONE;
    private static boolean sHasSession = false;
    private static long sSessionAt = 0;
    private static volatile String sLastLine = null;

    private ConnectivityKey() {}

    static boolean isPopOver(String packageName, String className) {
        return POPOVER_PACKAGE.equals(packageName) && POPOVER_CLASS.equals(className);
    }

    /** GalReceiverService's key listener, for every key event. */
    public static void onKey(d utils, int action, int keyCode, int repeatCount) {
        try {
            if (keyCode != KEYCODE || action != ACTION_DOWN || repeatCount != 0) return;
            boolean front = sEnv.aaInFront(utils);
            long now = sEnv.now();
            synchronized (ConnectivityKey.class) {
                sPress++;
                sPressAt = now;
                sUtils = utils;
                sState = front ? IDLE : PRESSED;
                sPopOver = POPOVER_NONE;
            }
            log("press\taa_front=" + (front ? 1 : 0));
        } catch (Throwable t) {
            // Never throw into the key listener
        }
    }

    /** GPM_CUSTOM_SHORTCUT, as GPM is about to bring AA forward. */
    public static void onShortcut(Intent intent) {
        try {
            shortcut(intent == null ? -1 : intent.getIntExtra(EXTRA_REASON, -1));
        } catch (Throwable t) {
            // Never throw into the receiver
        }
    }

    static void shortcut(int reason) {
        long now = sEnv.now();
        String line;
        synchronized (ConnectivityKey.class) {
            if (sState != PRESSED) return;
            if (reason != REASON_HWKEY) {
                line = "forward\tskipped:reason=" + reason;
            } else {
                line = "forward\tafter=" + (now - sPressAt);
                sState = FORWARD;
            }
        }
        log(line);
    }

    /** Every activity start on the unit; only the pop-over's are looked at. */
    public static void onActivityStarting(Intent intent) {
        try {
            ComponentName c = intent == null ? null : intent.getComponent();
            if (c == null || !isPopOver(c.getPackageName(), c.getClassName())) return;
            starting(intent.getIntExtra(EXTRA_POPUP_TYPE, -1));
        } catch (Throwable t) {
            // Never throw into the activity listener
        }
    }

    static void starting(int popupType) {
        long now = sEnv.now();
        String line;
        synchronized (ConnectivityKey.class) {
            long after = now - sPressAt;
            boolean connectivity = popupType >= FIRST_TYPE && popupType <= LAST_TYPE;
            if (sState == FORWARD && connectivity) {
                sState = ARMED;
                sPopOver = POPOVER_NONE;
                line = "popover\ttype=" + popupType + "\tarmed\tafter=" + after;
            } else if (sState == PRESSED && connectivity) {
                sState = IDLE;
                long sinceSession = now - sSessionAt;
                boolean connecting = sHasSession && sinceSession >= 0 && sinceSession <= CONNECT_WINDOW_MS;
                sPopOver = connecting ? POPOVER_ARMED : POPOVER_STARTING;
                line = "popover\ttype=" + popupType
                        + (connecting ? "\tarmed-connect" : "\topen")
                        + "\tafter=" + after;
            } else if (sState != IDLE) {
                line = "popover\ttype=" + popupType + "\tcancelled\tstate=" + sState + "\tafter=" + after;
                sState = IDLE;
                sPopOver = POPOVER_NONE;
            } else {
                sPopOver = POPOVER_NONE;
                line = "popover\ttype=" + popupType;
            }
        }
        log(line);
    }

    /** Every activity resume on the unit; the close goes when an armed pop-over resumes. */
    public static void onActivityResume(Context context, String className, String packageName) {
        try {
            if (!isPopOver(packageName, className)) {
                synchronized (ConnectivityKey.class) {
                    if (sPopOver == POPOVER_RESUMED) sPopOver = POPOVER_NONE;
                }
                return;
            }
            final int press;
            final d utils;
            String logLine;
            boolean send = false;
            long now = sEnv.now();
            synchronized (ConnectivityKey.class) {
                if (sState == ARMED) {
                    long after = now - sPressAt;
                    if (after > WINDOW_MS) {
                        sState = IDLE;
                        press = -1;
                        logLine = "close\tskipped:late=" + after;
                    } else {
                        sState = CLOSED;
                        press = sPress;
                        send = true;
                        logLine = "close\tsent\tafter=" + after;
                    }
                    utils = sUtils;
                } else if (sPopOver == POPOVER_ARMED) {
                    long after = now - sSessionAt;
                    sPopOver = POPOVER_NONE;
                    if (after < 0 || after > WINDOW_MS) {
                        press = -1;
                        logLine = "close\tskipped:late=" + after;
                    } else {
                        sPress++;
                        sState = CLOSED;
                        press = sPress;
                        send = true;
                        logLine = "close\tsent\tsession\tafter=" + after;
                    }
                    utils = sUtils;
                } else {
                    if (sPopOver == POPOVER_STARTING) sPopOver = POPOVER_RESUMED;
                    return;
                }
            }
            if (!send) {
                log(logLine);
                return;
            }
            sendAndRetry(context, utils, press, logLine);
        } catch (Throwable t) {
            // Never throw into the activity listener
        }
    }

    /** GalConnectionSession.initializeGal: AA is connecting; close an open pre-AA pop-over. */
    public static void onSessionStart(Context context, d utils) {
        try {
            final int press;
            final d checkUtils;
            boolean armed = false;
            long now = sEnv.now();
            synchronized (ConnectivityKey.class) {
                sHasSession = true;
                sSessionAt = now;
                if (sPopOver == POPOVER_STARTING) {
                    sPopOver = POPOVER_ARMED;
                    armed = true;
                    checkUtils = null;
                } else if (sPopOver == POPOVER_RESUMED) {
                    checkUtils = utils != null ? utils : sUtils;
                } else {
                    return;
                }
            }
            if (armed) {
                log("session\tarmed");
                return;
            }
            boolean onTop = sEnv.popOverOnTop(checkUtils);
            synchronized (ConnectivityKey.class) {
                if (sPopOver != POPOVER_RESUMED) return;
                sPopOver = POPOVER_NONE;
                if (!onTop) {
                    press = -1;
                } else {
                    sPress++;
                    sState = CLOSED;
                    sUtils = checkUtils;
                    press = sPress;
                }
            }
            if (press < 0) {
                log("session\tgone");
                return;
            }
            sendAndRetry(context, checkUtils, press, "close\tsent\tsession");
        } catch (Throwable t) {
            // Never throw into the session
        }
    }

    /** GalConnectionSession.finalizeGal: the AA session ended. */
    public static void onSessionEnd() {
        try {
            synchronized (ConnectivityKey.class) {
                sHasSession = false;
                if (sPopOver == POPOVER_ARMED) sPopOver = POPOVER_NONE;
            }
        } catch (Throwable t) {
            // Never throw into the session
        }
    }

    private static void sendAndRetry(final Context context, final d utils, final int press, String logLine) {
        sEnv.sendClose(context);
        log(logLine);
        sEnv.later(new Runnable() {
            @Override
            public void run() {
                retry(context, utils, press);
            }
        }, RETRY_MS);
    }

    static void retry(Context context, d utils, int press) {
        try {
            boolean onTop = sEnv.popOverOnTop(utils);
            synchronized (ConnectivityKey.class) {
                if (press != sPress || sState != CLOSED) return;
                sState = IDLE;
            }
            if (onTop) sEnv.sendClose(context);
            log(onTop ? "close\tsent-again" : "close\tgone");
        } catch (Throwable t) {
            // Never throw on the main thread
        }
    }

    private static void log(String line) {
        sLastLine = line;
        try {
            Log.i(TAG, "connectivity-key\t" + line);
        } catch (Throwable t) {
            // No system log off the car
        }
    }

    // Testing hooks
    static synchronized void setEnvForTest(Env env) {
        sEnv = env != null ? env : new Device();
    }

    static synchronized void resetForTest() {
        sPress = 0;
        sPressAt = 0;
        sUtils = null;
        sState = IDLE;
        sPopOver = POPOVER_NONE;
        sHasSession = false;
        sSessionAt = 0;
        sLastLine = null;
    }

    static synchronized int stateForTest() {
        return sState;
    }

    static synchronized int popOverStateForTest() {
        return sPopOver;
    }

    static String lastLineForTest() {
        return sLastLine;
    }
}
