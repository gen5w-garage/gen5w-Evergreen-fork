import android.os.SystemProperties;
import com.google.android.projection.service.GalConnectionSession;
import com.google.android.projection.sink.navigation.LaneLogger;
import com.google.android.projection.sink.navigation.MediaResume;
import java.io.File;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.List;

public class MediaResumeTest {
    static final int STOPPED = 1, PLAYING = 2, PAUSED = 3;

    private static void assertTrue(String msg, boolean cond) {
        if (!cond) {
            System.err.println("FAIL: " + msg);
            System.exit(1);
        }
    }

    private static void assertEquals(String msg, Object expected, Object actual) {
        if (!expected.equals(actual)) {
            System.err.println("FAIL: " + msg + " expected " + expected + " got " + actual);
            System.exit(1);
        }
    }

    /** A session that records the keys sent to it. */
    static class Session extends GalConnectionSession {
        final List<String> keys = new ArrayList<String>();

        @Override
        public void sendKeyEvent(int keyCode, int action, int metaState) {
            keys.add(keyCode + "/" + action + "/" + metaState);
        }
    }

    static class BrokenSession extends Session {
        @Override
        public void sendKeyEvent(int keyCode, int action, int metaState) {
            throw new IllegalStateException("gone");
        }
    }

    /** Fresh state with the switch on (persist.eg.aa_resume=1), then the given properties. */
    private static void reset(String... props) {
        SystemProperties.clearForTest();
        SystemProperties.setForTest("persist.eg.aa_resume", "1");
        for (int i = 0; i < props.length; i += 2) SystemProperties.setForTest(props[i], props[i + 1]);
        LaneLogger.resetSwitchCachesForTest();
        MediaResume.resetForTest();
    }

    private static Session start(long t, Session s) {
        MediaResume.setMockNowForTest(t);
        MediaResume.onSessionStart(s);
        return s;
    }

    private static Session start(long t) {
        return start(t, new Session());
    }

    private static void end(Session s, long t) {
        MediaResume.setMockNowForTest(t);
        MediaResume.onSessionEnd(s);
    }

    private static void status(Session s, int state) {
        MediaResume.onMediaStatus(s, state);
    }

    /** A session that starts at t0, plays, and ends at t1. */
    private static Session playingUntil(long t0, long t1) {
        Session s = start(t0);
        status(s, PLAYING);
        end(s, t1);
        return s;
    }

    private static void decided(String msg, String expected) {
        assertEquals(msg, expected, MediaResume.lastLineForTest());
    }

    private static void pressed(String msg, Session s) {
        assertEquals(msg + ": one MEDIA_PLAY press (126), down then up", "[126/0/0, 126/1/0]", s.keys.toString());
    }

    private static void notPressed(String msg, Session s) {
        assertTrue(msg + ": no key sent (got " + s.keys + ")", s.keys.isEmpty());
    }

    public static void main(String[] args) throws Exception {
        com.google.android.projection.sink.navigation.TurnFormat.setSpeedUnitDirForTest(new java.io.File("/proc/evergreen-speed-unit-cannot-write"));
        java.lang.reflect.Method aaDir = Class.forName("com.google.android.projection.sink.navigation.AaState")
            .getDeclaredMethod("setDirForTest", File.class);
        aaDir.setAccessible(true);
        aaDir.invoke(null, new File("/proc/evergreen-aa-state-cannot-write"));
        System.out.println("Running MediaResumeTest...");
        File dir = Files.createTempDirectory("mediaresume").toFile();
        File logs = new File(dir, "files/evergreen");
        LaneLogger.setLogDirForTest(logs);
        try {
            testFreshStart();
            testDropWhilePlaying();
            testWindowEdges();
            testNotPlayingAtDrop();
            testAlreadyPlaying();
            testSwitch();
            testTwoStatuses();
            testTwoDrops();
            testSessionWithoutStatus();
            testOtherSession();
            testPressFails();
            testSlept();
            testResumed();
            testSessionLines();
            testLog(logs);
        } finally {
            reset();
            MediaResume.setMockNowForTest(null);
            if (logs.listFiles() != null) for (File f : logs.listFiles()) f.delete();
            logs.delete();
            new File(dir, "files").delete();
            dir.delete();
        }
        System.out.println("PASS: MediaResumeTest.");
    }

    private static void testFreshStart() {
        reset();
        Session s = start(1000);
        status(s, PAUSED);
        decided("first session since GPM started", "skipped:fresh\tgap=-1\tend_state=-1\tstate=3");
        notPressed("fresh start", s);
        System.out.println("PASS: no press on a fresh start.");
    }

    private static void testDropWhilePlaying() {
        reset();
        playingUntil(0, 600000);
        Session s = start(610000);
        status(s, PAUSED);
        decided("dropped while playing, back in 10 s, paused", "sent\tgap=10000\tend_state=2\tstate=3");
        pressed("dropped while playing", s);

        reset();
        playingUntil(0, 600000);
        s = start(601000);
        status(s, STOPPED);
        decided("back stopped", "sent\tgap=1000\tend_state=2\tstate=1");
        pressed("back stopped", s);
        System.out.println("PASS: one press after a drop while playing.");
    }

    private static void testWindowEdges() {
        reset();
        playingUntil(0, 1000);
        Session s = start(121000);
        status(s, PAUSED);
        decided("back 120 s after the drop", "sent\tgap=120000\tend_state=2\tstate=3");
        pressed("120 s", s);

        reset();
        playingUntil(0, 1000);
        s = start(121001);
        status(s, PAUSED);
        decided("back 120.001 s after the drop", "skipped:late\tgap=120001\tend_state=2\tstate=3");
        notPressed("after 120 s", s);

        reset();
        playingUntil(0, 1000);
        s = start(1000);
        status(s, PAUSED);
        decided("back at once", "sent\tgap=0\tend_state=2\tstate=3");
        pressed("at once", s);
        System.out.println("PASS: within 120 s of the drop, not after.");
    }

    private static void testNotPlayingAtDrop() {
        reset();
        Session a = start(0);
        status(a, PLAYING);
        status(a, PAUSED);
        end(a, 30000);
        Session b = start(35000);
        status(b, PAUSED);
        decided("paused before the drop", "skipped:not-playing-at-drop\tgap=5000\tend_state=3\tstate=3");
        notPressed("paused before the drop", b);

        reset();
        a = start(0);
        status(a, PLAYING);
        status(a, STOPPED);
        end(a, 30000);
        b = start(31000);
        status(b, STOPPED);
        decided("stopped before the drop", "skipped:not-playing-at-drop\tgap=1000\tend_state=1\tstate=1");
        notPressed("stopped before the drop", b);
        System.out.println("PASS: no press after a pause or stop before the drop.");
    }

    private static void testAlreadyPlaying() {
        reset();
        playingUntil(0, 1000);
        Session s = start(4000);
        status(s, PLAYING);
        decided("already playing", "skipped:playing\tgap=3000\tend_state=2\tstate=2");
        int n = MediaResume.linesForTest();
        status(s, PAUSED);
        notPressed("already playing, then paused in the same session", s);
        assertEquals("one decision per session", n, MediaResume.linesForTest());
        System.out.println("PASS: no press when the phone already plays.");
    }

    private static void testSwitch() {
        reset("persist.eg.aa_resume", "0");
        playingUntil(0, 1000);
        Session s = start(2000);
        status(s, PAUSED);
        decided("aa_resume=0", "skipped:off\tgap=1000\tend_state=2\tstate=3");
        notPressed("aa_resume=0", s);

        reset("persist.eg.aa_resume", "1");
        playingUntil(0, 1000);
        s = start(2000);
        status(s, PAUSED);
        decided("aa_resume=1", "sent\tgap=1000\tend_state=2\tstate=3");
        pressed("aa_resume=1", s);

        reset("persist.eg.aa_resume", "");
        playingUntil(0, 1000);
        s = start(2000);
        status(s, PAUSED);
        decided("aa_resume empty", "skipped:off\tgap=1000\tend_state=2\tstate=3");
        notPressed("aa_resume empty counts as unset (off)", s);

        reset();
        SystemProperties.clearForTest();
        LaneLogger.resetSwitchCachesForTest();
        playingUntil(0, 1000);
        s = start(2000);
        status(s, PAUSED);
        notPressed("aa_resume unset: off", s);
        System.out.println("PASS: persist.eg.aa_resume: on only at 1.");
    }

    private static void testTwoStatuses() {
        reset();
        playingUntil(0, 1000);
        Session s = start(5000);
        status(s, PAUSED);
        int n = MediaResume.linesForTest();
        status(s, PAUSED);
        status(s, STOPPED);
        pressed("three statuses in the new session", s);
        assertEquals("three statuses: one decision", n, MediaResume.linesForTest());
        System.out.println("PASS: one press however many statuses the session sends.");
    }

    private static void testTwoDrops() {
        reset();
        playingUntil(0, 1000);
        int n = MediaResume.linesForTest();
        Session b = start(5000);
        status(b, PAUSED);
        pressed("first drop", b);
        status(b, PLAYING);
        decided("first drop's press worked", "resumed\tafter=0");
        end(b, 60000);
        Session c = start(64000);
        status(c, PAUSED);
        decided("second drop while playing again", "sent\tgap=4000\tend_state=2\tstate=3");
        pressed("second drop", c);
        pressed("first session's press not repeated", b);

        // The press didn't bring the music back before the next drop: no press again.
        end(c, 70000);
        Session d = start(72000);
        status(d, PAUSED);
        decided("third drop, still paused", "skipped:not-playing-at-drop\tgap=2000\tend_state=3\tstate=3");
        notPressed("third drop", d);
        assertEquals("three sessions, three decisions and one resume", n + 4, MediaResume.linesForTest());
        System.out.println("PASS: two drops in a row, one press each; none after a press that didn't help.");
    }

    private static void testSessionWithoutStatus() {
        reset();
        playingUntil(0, 1000);
        Session b = start(3000);
        end(b, 20000);
        Session c = start(61000);
        status(c, PAUSED);
        decided("a session with no status in between", "sent\tgap=60000\tend_state=2\tstate=3");
        pressed("after a session with no status", c);
        notPressed("the session with no status", b);

        reset();
        playingUntil(0, 1000);
        b = start(3000);
        end(b, 100000);
        c = start(130000);
        status(c, PAUSED);
        decided("120 s from the playing session's end, not the empty one's", "skipped:late\tgap=129000\tend_state=2\tstate=3");
        notPressed("late after a session with no status", c);
        System.out.println("PASS: a session that ends before any status leaves the drop as it was.");
    }

    private static void testOtherSession() {
        reset();
        Session a = start(0);
        status(a, PLAYING);
        Session b = start(1000);
        status(a, PAUSED);
        end(a, 2000);
        status(b, PAUSED);
        decided("an older session's status and end are ignored", "skipped:fresh\tgap=-1\tend_state=-1\tstate=3");
        notPressed("older session", a);
        notPressed("newer session", b);

        reset();
        playingUntil(0, 1000);
        Session s = start(2000);
        MediaResume.onSessionStart(s);
        MediaResume.setMockNowForTest(150000L);
        MediaResume.onSessionStart(s);
        status(s, PAUSED);
        decided("a session started twice keeps its first start", "sent\tgap=1000\tend_state=2\tstate=3");
        System.out.println("PASS: only the current session counts.");
    }

    private static void testPressFails() {
        reset();
        playingUntil(0, 1000);
        int n = MediaResume.linesForTest();
        Session s = start(2000, new BrokenSession());
        status(s, PAUSED);
        decided("a press that throws", "send-failed:IllegalStateException");
        assertEquals("decision and failure logged", n + 2, MediaResume.linesForTest());
        System.out.println("PASS: a failed press is logged, never thrown.");
    }

    private static void testSlept() {
        reset();
        playingUntil(0, 1000);
        MediaResume.setMockAsleepForTest(60000);
        Session s = start(70000);
        status(s, PAUSED);
        decided("the car was off between the drop and the next session",
                "skipped:slept\tgap=69000\tend_state=2\tstate=3");
        notPressed("slept", s);

        reset();
        playingUntil(0, 1000);
        MediaResume.setMockAsleepForTest(2000);
        s = start(9000);
        status(s, PAUSED);
        decided("a short sleep", "sent\tgap=8000\tend_state=2\tstate=3");
        pressed("a short sleep", s);

        reset();
        Session old = start(0);
        status(old, PLAYING);
        MediaResume.setMockAsleepForTest(60000);
        end(old, 61000);
        s = start(63000);
        status(s, PAUSED);
        decided("a session that outlived the sleep and ended after it",
                "skipped:slept\tgap=2000\tend_state=2\tstate=3");
        notPressed("ended after the sleep", s);
        System.out.println("PASS: no press when the car was off between sessions.");
    }

    private static void testResumed() {
        reset();
        playingUntil(0, 1000);
        Session s = start(9000);
        status(s, PAUSED);
        int n = MediaResume.linesForTest();
        MediaResume.setMockNowForTest(10000L);
        status(s, STOPPED);
        assertEquals("not playing yet: no line", n, MediaResume.linesForTest());
        MediaResume.setMockNowForTest(12000L);
        status(s, PLAYING);
        decided("playing after the press", "resumed\tafter=3000");
        status(s, PAUSED);
        status(s, PLAYING);
        assertEquals("only the first playing status after the press", n + 1, MediaResume.linesForTest());

        reset();
        playingUntil(0, 1000);
        s = start(9000);
        status(s, PAUSED);
        n = MediaResume.linesForTest();
        MediaResume.setMockNowForTest(9000L + 15001);
        status(s, PLAYING);
        assertEquals("playing long after the press isn't the press", n, MediaResume.linesForTest());

        reset();
        s = start(1000);
        status(s, PAUSED);
        n = MediaResume.linesForTest();
        status(s, PLAYING);
        assertEquals("no press, no resumed line", n, MediaResume.linesForTest());
        System.out.println("PASS: the phone playing after a press is one line.");
    }

    private static void testSessionLines() {
        reset();
        Session s = start(1000);
        assertEquals("first start", "start\tgap=-1\tslept=-1", MediaResume.lastSessionLineForTest());
        status(s, PLAYING);
        end(s, 61000);
        assertEquals("end", "end\tlength=60000\tstate=2", MediaResume.lastSessionLineForTest());
        MediaResume.setMockAsleepForTest(500);
        Session t = start(68500);
        assertEquals("next start", "start\tgap=7500\tslept=500", MediaResume.lastSessionLineForTest());
        end(t, 69000);
        assertEquals("end before any status", "end\tlength=500\tstate=-1", MediaResume.lastSessionLineForTest());
        String before = MediaResume.lastSessionLineForTest();
        end(t, 70000);
        start(70000, (Session) null);
        assertEquals("a second end or a null session: no line", before, MediaResume.lastSessionLineForTest());
        System.out.println("PASS: each session's start and end is a line.");
    }

    private static void testLog(File logs) throws Exception {
        File log = new File(logs, "evergreen_tbt_aa.log");
        reset("persist.eg.tbt_log", "1");
        playingUntil(0, 1000);
        Session s = start(9000);
        status(s, PAUSED);
        MediaResume.setMockNowForTest(12000L);
        status(s, PLAYING);
        Session t = start(500000);
        status(t, PLAYING);
        Thread.sleep(2500);
        String text = log.exists() ? new String(Files.readAllBytes(log.toPath()), "UTF-8") : "";
        assertTrue("log: sent", text.contains("\tmedia-resume\tsent\tgap=8000\tend_state=2\tstate=3\n"));
        assertTrue("log: skipped", text.contains("\tmedia-resume\tskipped:fresh\tgap=-1\tend_state=-1\tstate=2\n"));
        assertTrue("log: resumed", text.contains("\tmedia-resume\tresumed\tafter=3000\n"));
        assertTrue("log: session start", text.contains("\taa-session\tstart\tgap=8000\tslept=0\n"));
        assertTrue("log: session end", text.contains("\taa-session\tend\tlength=1000\tstate=2\n"));
        int n = 0;
        for (String line : text.split("\n")) {
            if (!line.contains("\tmedia-resume\t")) continue;
            n++;
            assertTrue("log: numbers and short reasons only: " + line,
                    line.matches("\\d+\t\\d+\tmedia-resume\t(sent|resumed|skipped:[a-z-]+)(\t[a-z_]+=-?\\d+)+"));
        }
        assertEquals("log: one line per decision and one for the resume", 4, n);
        n = 0;
        for (String line : text.split("\n")) {
            if (!line.contains("\taa-session\t")) continue;
            n++;
            assertTrue("log: session lines are numbers only: " + line,
                    line.matches("\\d+\t\\d+\taa-session\t(start|end)(\t[a-z_]+=-?\\d+)+"));
        }
        assertEquals("log: three starts and one end", 4, n);
        System.out.println("PASS: each decision is one line in the log.");
    }
}
