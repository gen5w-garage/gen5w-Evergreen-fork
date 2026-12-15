package com.google.android.projection.sink.navigation;

import android.content.Context;
import com.google.android.projection.sink.d.d;
import java.util.ArrayList;
import java.util.List;

/** When the custom key's connectivity pop-over is closed, and every case where it must stay. */
public class ConnectivityKeyTest {
    private static int sPassed;

    private static void check(String msg, boolean cond) {
        if (!cond) {
            System.err.println("FAIL: " + msg + " (last line: " + ConnectivityKey.lastLineForTest() + ")");
            System.exit(1);
        }
        sPassed++;
    }

    /** GPM's utilities, with AA in front and the pop-over on top as the test sets them. */
    static final class Utils extends d {
        boolean front;
        boolean onTop;
        boolean broken;

        @Override
        public boolean cd() {
            if (broken) throw new IllegalStateException("gone");
            return front;
        }

        @Override
        public boolean o(String className) {
            if (broken) throw new IllegalStateException("gone");
            return onTop && ConnectivityKey.POPOVER_CLASS.equals(className);
        }
    }

    /** A clock the test moves, a record of the closes, and the delayed retries, run by hand. */
    static final class Env implements ConnectivityKey.Env {
        private final ConnectivityKey.Device device = new ConnectivityKey.Device();
        long now = 0;
        int closes = 0;
        final List<Runnable> later = new ArrayList<Runnable>();
        final List<Long> delays = new ArrayList<Long>();

        @Override
        public long now() {
            return now;
        }

        @Override
        public boolean aaInFront(d utils) {
            return device.aaInFront(utils);
        }

        @Override
        public boolean popOverOnTop(d utils) {
            return device.popOverOnTop(utils);
        }

        @Override
        public void sendClose(Context context) {
            closes++;
        }

        @Override
        public void later(Runnable r, long delayMs) {
            later.add(r);
            delays.add(delayMs);
        }

        void runLater() {
            List<Runnable> due = new ArrayList<Runnable>(later);
            later.clear();
            for (Runnable r : due) r.run();
        }

        void runFirst() {
            later.remove(0).run();
        }
    }

    private static final String PP = ConnectivityKey.POPOVER_PACKAGE;
    private static final String POPOVER = ConnectivityKey.POPOVER_CLASS;
    private static final String AA_PKG = "com.google.android.projection.sink";
    private static final String AA = "com.google.android.projection.sink.ui.MainActivity";
    private static final int DOWN = 0, UP = 1, KEY = 279;

    private static Env sEnv;
    private static Utils sUtils;

    private static void reset(boolean front) {
        ConnectivityKey.resetForTest();
        sEnv = new Env();
        ConnectivityKey.setEnvForTest(sEnv);
        sUtils = new Utils();
        sUtils.front = front;
    }

    private static void at(long t) {
        sEnv.now = t;
    }

    private static void key(long t, int action) {
        at(t);
        ConnectivityKey.onKey(sUtils, action, KEY, 0);
    }

    private static void shortcut(long t) {
        at(t);
        ConnectivityKey.shortcut(ConnectivityKey.REASON_HWKEY);
    }

    private static void start(long t, int type) {
        at(t);
        ConnectivityKey.starting(type);
    }

    private static void resume(long t, String cls, String pkg) {
        at(t);
        ConnectivityKey.onActivityResume(null, cls, pkg);
    }

    private static void sessionStart(long t) {
        at(t);
        ConnectivityKey.onSessionStart(null, sUtils);
    }

    private static void sessionEnd(long t) {
        at(t);
        ConnectivityKey.onSessionEnd();
    }

    /** A press as the car makes it, AA-first order: down, up, shortcut, pop-over start, resume. */
    private static void press(long t0, int type) {
        key(t0, DOWN);
        key(t0 + 150, UP);
        shortcut(t0 + 170);
        start(t0 + 230, type);
        resume(t0 + 600, POPOVER, PP);
    }

    public static void main(String[] args) {
        // AA not in front: the pop-over is closed when it resumes, once; the retry finds it gone.
        reset(false);
        press(1000, 8);
        check("not in front: one close at the pop-over's resume", sEnv.closes == 1);
        check("not in front: one retry scheduled", sEnv.later.size() == 1);
        check("not in front: the retry waits RETRY_MS", sEnv.delays.get(0) == ConnectivityKey.RETRY_MS);
        check("not in front: the close is logged", "close\tsent\tafter=600".equals(ConnectivityKey.lastLineForTest()));
        resume(1650, POPOVER, PP);
        check("not in front: the pop-over resuming again sends nothing more", sEnv.closes == 1);
        sUtils.onTop = false;
        sEnv.runLater();
        check("retry: the pop-over is gone, nothing more sent", sEnv.closes == 1);
        check("retry: then the press is done", ConnectivityKey.stateForTest() == ConnectivityKey.IDLE);
        resume(1700, POPOVER, PP);
        check("after the press: another resume of the pop-over sends nothing", sEnv.closes == 1);
        check("after the press: nothing scheduled", sEnv.later.isEmpty());

        // Every connectivity type closes.
        for (int type = ConnectivityKey.FIRST_TYPE; type <= ConnectivityKey.LAST_TYPE; type++) {
            reset(false);
            press(1000, type);
            check("type " + type + ": closed", sEnv.closes == 1);
        }

        // The close was lost: the retry sends it once more, and only once.
        reset(false);
        press(1000, 8);
        sUtils.onTop = true;
        sEnv.runLater();
        check("lost close: sent again when the pop-over is still on top", sEnv.closes == 2);
        check("lost close: no third try scheduled", sEnv.later.isEmpty());
        check("lost close: logged", "close\tsent-again".equals(ConnectivityKey.lastLineForTest()));
        resume(2000, POPOVER, PP);
        check("lost close: no more for this press", sEnv.closes == 2);

        // AA in front at key down: never closes, whatever follows.
        reset(true);
        press(1000, 8);
        check("in front: no close", sEnv.closes == 0);
        check("in front: nothing scheduled", sEnv.later.isEmpty());
        check("in front: logged as such", ConnectivityKey.lastLineForTest().startsWith("popover\ttype=8"));
        reset(true);
        key(1000, DOWN);
        sUtils.front = false;
        shortcut(1170);
        start(1230, 8);
        resume(1600, POPOVER, PP);
        check("in front at key down, not later: still no close", sEnv.closes == 0);

        // GPM's check fails: counted as in front.
        reset(false);
        sUtils.broken = true;
        press(1000, 8);
        check("front check throws: no close", sEnv.closes == 0);
        reset(false);
        ConnectivityKey.setEnvForTest(null);
        check("front check: no utilities counts as in front", new ConnectivityKey.Device().aaInFront(null));
        check("on-top check: no utilities counts as gone", !new ConnectivityKey.Device().popOverOnTop(null));
        ConnectivityKey.setEnvForTest(sEnv);

        // Other pop-up types of the same activity never close.
        for (int type : new int[] {-1, 0, 1, 2, 5, 6, 11, 12, 13, 21}) {
            reset(false);
            press(1000, type);
            check("type " + type + ": no close", sEnv.closes == 0);
        }
        // Another type starting after the arm cancels it (the same activity, now showing that one).
        reset(false);
        key(1000, DOWN);
        shortcut(1170);
        start(1230, 8);
        start(1300, 2);
        resume(1600, POPOVER, PP);
        check("another type after the arm: no close", sEnv.closes == 0);
        // ... and after the close, the retry leaves it alone.
        reset(false);
        press(1000, 8);
        start(1700, 2);
        sUtils.onTop = true;
        sEnv.runLater();
        check("another type after the close: no retry", sEnv.closes == 1);

        // Only the pop-over's resume sends.
        reset(false);
        key(1000, DOWN);
        shortcut(1170);
        start(1230, 8);
        resume(1300, AA, AA_PKG);
        resume(1350, POPOVER, "other.package");
        resume(1360, "other.Activity", PP);
        check("other activities' resumes: no close", sEnv.closes == 0);
        resume(1600, POPOVER, PP);
        check("then the pop-over's resume: closed", sEnv.closes == 1);
        check("pop-over identity", ConnectivityKey.isPopOver(PP, POPOVER)
                && !ConnectivityKey.isPopOver(null, POPOVER) && !ConnectivityKey.isPopOver(PP, null));

        // Outside the window (a late shortcut is caught at the pop-over's start, which follows it).
        reset(false);
        key(1000, DOWN);
        shortcut(1000 + ConnectivityKey.WINDOW_MS + 1);
        start(4100, 8);
        resume(4200, POPOVER, PP);
        check("late shortcut: no close", sEnv.closes == 0);
        reset(false);
        key(1000, DOWN);
        shortcut(1170);
        start(1000 + ConnectivityKey.WINDOW_MS + 1, 8);
        resume(4200, POPOVER, PP);
        check("late pop-over start: no close (its resume comes later still)", sEnv.closes == 0);
        reset(false);
        key(1000, DOWN);
        shortcut(1170);
        start(1230, 8);
        resume(1000 + ConnectivityKey.WINDOW_MS + 1, POPOVER, PP);
        check("late resume: no close", sEnv.closes == 0);
        check("late resume: logged", ConnectivityKey.lastLineForTest().startsWith("close\tskipped:late="));
        reset(false);
        key(1000, DOWN);
        shortcut(1000 + ConnectivityKey.WINDOW_MS);
        start(1000 + ConnectivityKey.WINDOW_MS, 8);
        resume(1000 + ConnectivityKey.WINDOW_MS, POPOVER, PP);
        check("all at the window's edge: closed", sEnv.closes == 1);

        // A repeated shortcut in one press changes nothing.
        reset(false);
        key(1000, DOWN);
        shortcut(1170);
        start(1230, 8);
        shortcut(1300);
        resume(1600, POPOVER, PP);
        check("repeated shortcut: still one close", sEnv.closes == 1);

        // One close per press: a second start and resume in the same press do nothing.
        reset(false);
        press(1000, 8);
        start(1700, 8);
        resume(1900, POPOVER, PP);
        check("second pop-over in one press: no second close", sEnv.closes == 1);
        sEnv.runLater();
        check("second pop-over in one press: no retry either", sEnv.closes == 1);

        // A press with no pop-over (a long press, or PhoneProjection busy) does nothing, and the
        // next press, made with AA in front, keeps its pop-over.
        reset(false);
        key(1000, DOWN);
        shortcut(1900);
        resume(2000, AA, AA_PKG);
        check("no pop-over: nothing sent", sEnv.closes == 0 && sEnv.later.isEmpty());
        sUtils.front = true;
        key(2500, DOWN);
        key(2600, UP);
        start(2660, 8);
        resume(3000, POPOVER, PP);
        check("next press, AA in front: its pop-over stays", sEnv.closes == 0);

        // Two presses: the first closes its pop-over; the second (AA now in front) starts before the
        // first's retry runs, which then must not touch the second's pop-over.
        reset(false);
        press(1000, 8);
        sUtils.front = true;
        key(1700, DOWN);
        key(1800, UP);
        start(1860, 8);
        resume(2100, POPOVER, PP);
        sUtils.onTop = true;
        sEnv.runLater();
        check("second press: the first's retry leaves its pop-over", sEnv.closes == 1);

        // Two presses, both with AA not in front, each closing its own pop-over: the first's retry,
        // run after the second closed, leaves the second's state alone; the second's own retry acts.
        reset(false);
        press(1000, 8);
        press(1500, 8);
        check("two closing presses: one close each", sEnv.closes == 2 && sEnv.later.size() == 2);
        sUtils.onTop = true;
        sEnv.runFirst();
        check("two closing presses: the first's retry does nothing",
                sEnv.closes == 2 && ConnectivityKey.stateForTest() == ConnectivityKey.CLOSED);
        sEnv.runFirst();
        check("two closing presses: the second's retry sends", sEnv.closes == 3
                && ConnectivityKey.stateForTest() == ConnectivityKey.IDLE);

        // Pop-over before the shortcut (the other order): left to stock.
        reset(false);
        key(1000, DOWN);
        start(1140, 8);
        shortcut(1180);
        resume(1500, POPOVER, PP);
        check("pop-over first: no close", sEnv.closes == 0);

        // A shortcut that isn't from the hardware key (no reason, or another) never arms.
        for (int reason : new int[] {-1, 0, 6, 0x12, 0x13}) {
            reset(false);
            key(1000, DOWN);
            at(1170);
            ConnectivityKey.shortcut(reason);
            start(1230, 8);
            resume(1600, POPOVER, PP);
            check("shortcut reason " + reason + ": no close", sEnv.closes == 0);
        }
        // No shortcut at all (a call, the camera, nothing brought forward): no close.
        reset(false);
        key(1000, DOWN);
        start(1230, 8);
        resume(1600, POPOVER, PP);
        check("no shortcut: no close", sEnv.closes == 0);

        // Only the first key down of 279 starts a press, and only its check of AA in front counts:
        // its key up and repeats (here with AA in front by then) don't reset it, and other keys
        // don't start one.
        reset(false);
        key(1000, DOWN);
        sUtils.front = true;
        at(1100);
        ConnectivityKey.onKey(sUtils, DOWN, KEY, 1);
        key(1150, UP);
        shortcut(1170);
        at(1200);
        ConnectivityKey.onKey(sUtils, DOWN, 0x126, 0);
        ConnectivityKey.onKey(sUtils, UP, 0x126, 0);
        start(1230, 8);
        resume(1600, POPOVER, PP);
        check("up, repeat and other keys: the press stands", sEnv.closes == 1);
        reset(false);
        at(1000);
        ConnectivityKey.onKey(sUtils, DOWN, 0x126, 0);
        shortcut(1170);
        start(1230, 8);
        resume(1600, POPOVER, PP);
        check("another key: no press", sEnv.closes == 0);

        // Pre-AA press (before AA connects, so no shortcut arrives): pop-over opens and stays while
        // AA is absent, then closes as soon as AA's GAL session starts (even well past WINDOW_MS
        // from the key press), avoiding a tap on the stale pop-over dropping AA.
        reset(false);
        // First early press before PhoneProjection is ready produces no pop-over.
        key(1000, DOWN);
        key(1120, UP);
        // Second press opens the connectivity pop-over (no shortcut because AA isn't connected).
        key(7300, DOWN);
        key(7660, UP);
        start(7750, 8);
        resume(8300, POPOVER, PP);
        check("pre-AA press: pop-over stays open while AA is not connecting", sEnv.closes == 0);
        check("pre-AA press: tracked as resumed", ConnectivityKey.popOverStateForTest() == ConnectivityKey.POPOVER_RESUMED);
        sUtils.onTop = true;
        sessionStart(10530);
        check("pre-AA press: session start closes the open pop-over", sEnv.closes == 1);
        check("pre-AA press: one retry scheduled", sEnv.later.size() == 1);
        check("pre-AA press: retry waits RETRY_MS", sEnv.delays.get(0) == ConnectivityKey.RETRY_MS);
        check("pre-AA press: logged", "close\tsent\tsession".equals(ConnectivityKey.lastLineForTest()));
        sUtils.onTop = false;
        sEnv.runLater();
        check("pre-AA press: retry finds it gone", sEnv.closes == 1 && ConnectivityKey.stateForTest() == ConnectivityKey.IDLE);

        // Lost session-start close: retry sends once more, and only once.
        reset(false);
        key(1000, DOWN);
        start(1450, 8);
        resume(2000, POPOVER, PP);
        sUtils.onTop = true;
        sessionStart(4230);
        check("pre-AA lost close: first close sent", sEnv.closes == 1);
        sEnv.runLater();
        check("pre-AA lost close: retry sends once more", sEnv.closes == 2 && sEnv.later.isEmpty());
        check("pre-AA lost close: logged", "close\tsent-again".equals(ConnectivityKey.lastLineForTest()));

        // Every connectivity pop-over type (7-10) closes on session start.
        for (int type = ConnectivityKey.FIRST_TYPE; type <= ConnectivityKey.LAST_TYPE; type++) {
            reset(false);
            key(1000, DOWN);
            start(1400, type);
            resume(1800, POPOVER, PP);
            sUtils.onTop = true;
            sessionStart(6000);
            check("pre-AA type " + type + ": closed on session start", sEnv.closes == 1);
        }

        // Session starts between pop-over start and pop-over resume (before receiver is ready):
        // armed and closed as soon as the pop-over resumes, even if another activity resumes first.
        reset(false);
        key(1000, DOWN);
        start(1400, 8);
        sessionStart(1450);
        check("session before resume: armed, nothing sent yet", sEnv.closes == 0
                && ConnectivityKey.popOverStateForTest() == ConnectivityKey.POPOVER_ARMED);
        resume(1500, AA, AA_PKG);
        check("session before resume: unrelated resume doesn't disarm",
                ConnectivityKey.popOverStateForTest() == ConnectivityKey.POPOVER_ARMED);
        resume(1700, POPOVER, PP);
        check("session before resume: closed on pop-over resume", sEnv.closes == 1);
        check("session before resume: logged", "close\tsent\tsession\tafter=250".equals(ConnectivityKey.lastLineForTest()));
        check("session before resume: retry scheduled", sEnv.later.size() == 1);

        // Session starts before a late resume past WINDOW_MS: skipped, not closed.
        reset(false);
        key(1000, DOWN);
        start(1400, 8);
        sessionStart(1450);
        resume(1450 + ConnectivityKey.WINDOW_MS + 1, POPOVER, PP);
        check("session before late resume: no close", sEnv.closes == 0);
        check("session before late resume: logged", ConnectivityKey.lastLineForTest().startsWith("close\tskipped:late="));

        // Key pressed right after initializeGal() while AA is still mid-handshake (no shortcut yet):
        // closed when the pop-over resumes.
        reset(false);
        sessionStart(1000);
        key(1200, DOWN);
        start(1350, 8);
        resume(1600, POPOVER, PP);
        check("press during connect handshake: closed on resume", sEnv.closes == 1);
        check("press during connect handshake: logged", "close\tsent\tsession\tafter=600".equals(ConnectivityKey.lastLineForTest()));

        // Key pressed well after initializeGal() (past CONNECT_WINDOW_MS) with no shortcut: stock
        // (stays POPOVER_STARTING -> POPOVER_RESUMED, NOT armed-connect / skipped:late).
        reset(false);
        sessionStart(1000);
        key(1000 + ConnectivityKey.CONNECT_WINDOW_MS + 1, DOWN);
        start(1000 + ConnectivityKey.CONNECT_WINDOW_MS + 100, 8);
        check("press after connect window: stays open, not armed",
                ConnectivityKey.popOverStateForTest() == ConnectivityKey.POPOVER_STARTING);
        resume(1000 + ConnectivityKey.CONNECT_WINDOW_MS + 400, POPOVER, PP);
        check("press after connect window with no shortcut: no close", sEnv.closes == 0
                && ConnectivityKey.popOverStateForTest() == ConnectivityKey.POPOVER_RESUMED);

        // Stale retry from a prior press does not interfere with a session-start close's retry.
        reset(false);
        press(1000, 8);
        key(1700, DOWN);
        start(1850, 8);
        resume(2000, POPOVER, PP);
        sUtils.onTop = true;
        sessionStart(2500);
        check("stale retry vs session close: two closes, two pending retries",
                sEnv.closes == 2 && sEnv.later.size() == 2);
        sEnv.runFirst();
        check("stale retry vs session close: prior press retry ignored",
                sEnv.closes == 2 && ConnectivityKey.stateForTest() == ConnectivityKey.CLOSED);
        sEnv.runFirst();
        check("stale retry vs session close: session close retry acts",
                sEnv.closes == 3 && ConnectivityKey.stateForTest() == ConnectivityKey.IDLE);

        // Session ended before a press or before an armed pop-over resumes: no close.
        reset(false);
        sessionStart(1000);
        sessionEnd(1100);
        key(1200, DOWN);
        start(1350, 8);
        resume(1600, POPOVER, PP);
        check("session ended before press: no close", sEnv.closes == 0);
        reset(false);
        key(1000, DOWN);
        start(1400, 8);
        sessionStart(1450);
        sessionEnd(1500);
        resume(1700, POPOVER, PP);
        check("session ended before armed pop-over resumes: no close", sEnv.closes == 0);

        // Pop-over opened with AA already in front is NEVER closed by session start (or mid-connect).
        reset(true);
        key(1000, DOWN);
        start(1200, 8);
        resume(1500, POPOVER, PP);
        sUtils.onTop = true;
        sessionStart(2000);
        check("AA in front: session start leaves pop-over alone", sEnv.closes == 0);
        reset(true);
        sessionStart(1000);
        key(1200, DOWN);
        start(1350, 8);
        resume(1600, POPOVER, PP);
        check("AA in front during connect window: pop-over stays", sEnv.closes == 0);

        // Non-connectivity pop-up types (including INIT_POPUP=30) never close on session start,
        // and starting one clears a previously open connectivity pop-over.
        for (int type : new int[] {-1, 0, 2, 6, 11, 21, 30}) {
            reset(false);
            key(1000, DOWN);
            start(1200, type);
            resume(1500, POPOVER, PP);
            sUtils.onTop = true;
            sessionStart(2000);
            check("non-connectivity type " + type + ": session start no close", sEnv.closes == 0);
        }
        reset(false);
        key(1000, DOWN);
        start(1200, 8);
        resume(1500, POPOVER, PP);
        start(1800, 30);
        sUtils.onTop = true;
        sessionStart(2000);
        check("connectivity pop-over replaced by INIT_POPUP: session start no close", sEnv.closes == 0);

        // Pop-over dismissed before session start (another activity resumed, or no longer on top):
        // zero stray closes.
        reset(false);
        key(1000, DOWN);
        start(1200, 8);
        resume(1500, POPOVER, PP);
        resume(1800, "com.android.launcher3.view.Launcher", "com.android.launcher3");
        sUtils.onTop = true;
        sessionStart(2500);
        check("pop-over dismissed to launcher: no stray close", sEnv.closes == 0);
        reset(false);
        key(1000, DOWN);
        start(1200, 8);
        resume(1500, POPOVER, PP);
        sUtils.onTop = false;
        sessionStart(2500);
        check("pop-over not on top at session start: no stray close", sEnv.closes == 0);
        check("pop-over not on top: logged", "session\tgone".equals(ConnectivityKey.lastLineForTest()));

        // After session start closes the pre-AA pop-over, a new press with AA in front cancels the
        // pending retry so the user's new pop-over is never touched.
        reset(false);
        key(1000, DOWN);
        start(1200, 8);
        resume(1500, POPOVER, PP);
        sUtils.onTop = true;
        sessionStart(2500);
        sUtils.front = true;
        key(2700, DOWN);
        start(2850, 8);
        resume(3000, POPOVER, PP);
        sUtils.onTop = true;
        sEnv.runLater();
        check("press with AA in front after session close: retry cancelled", sEnv.closes == 1);

        // The hooks never throw: null arguments, and on the device's own side (here the send fails,
        // with no context, after a real press, shortcut and pop-over).
        reset(false);
        boolean quiet;
        try {
            ConnectivityKey.onShortcut(null);
            ConnectivityKey.onActivityStarting(null);
            ConnectivityKey.onActivityResume(null, null, null);
            ConnectivityKey.onKey(null, DOWN, KEY, 0);
            ConnectivityKey.onSessionStart(null, null);
            ConnectivityKey.onSessionEnd();
            ConnectivityKey.setEnvForTest(null);
            ConnectivityKey.onKey(sUtils, DOWN, KEY, 0);
            ConnectivityKey.shortcut(ConnectivityKey.REASON_HWKEY);
            ConnectivityKey.starting(8);
            check("device side: armed", ConnectivityKey.stateForTest() == ConnectivityKey.ARMED);
            ConnectivityKey.onActivityResume(null, POPOVER, PP);
            ConnectivityKey.onKey(sUtils, DOWN, KEY, 0);
            ConnectivityKey.starting(8);
            ConnectivityKey.onActivityResume(null, POPOVER, PP);
            ConnectivityKey.onSessionStart(null, null);
            ConnectivityKey.onSessionEnd();
            quiet = true;
        } catch (Throwable t) {
            quiet = false;
        }
        check("hooks: nothing thrown, a failed send included", quiet);
        ConnectivityKey.setEnvForTest(null);

        System.out.println("ConnectivityKeyTest: " + sPassed + " passed");
    }
}
