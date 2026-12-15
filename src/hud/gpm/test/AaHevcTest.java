package com.google.android.projection.sink.navigation;

import android.os.SystemProperties;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

/**
 * H.265 offered only with persist.eg.aa_hevc exactly 1 when GPM started, the library holding
 * "video/hevc" and the decoder test passed; GPM's own type otherwise, with the reason.
 */
public class AaHevcTest {
    private static int sPassed;

    private static void check(String msg, boolean cond) {
        if (!cond) {
            System.err.println("FAIL: " + msg);
            System.exit(1);
        }
        sPassed++;
    }

    /** A decoder test giving a fixed answer (null: passed), counting its runs; or throwing. */
    static class Fixed extends AaHevc.DecoderTest {
        final String why;
        final RuntimeException thrown;
        int runs;

        Fixed(String why) {
            this(why, null);
        }

        Fixed(String why, RuntimeException thrown) {
            this.why = why;
            this.thrown = thrown;
        }

        @Override
        String run() {
            runs++;
            if (thrown != null) throw thrown;
            return why;
        }
    }

    /** One that waits until let go, then passes. */
    static class Held extends AaHevc.DecoderTest {
        final CountDownLatch go = new CountDownLatch(1);
        volatile int runs;

        @Override
        String run() {
            runs++;
            try {
                go.await(10, TimeUnit.SECONDS);
            } catch (InterruptedException e) {}
            return null;
        }
    }

    private static File lib(File dir, String name, int size, int markAt) throws IOException {
        byte[] b = new byte[size];
        for (int i = 0; i < size; i++) b[i] = (byte) ("video/avc\0".charAt(i % 10));
        if (markAt >= 0) System.arraycopy(AaHevc.MARK, 0, b, markAt, AaHevc.MARK.length);
        File f = new File(dir, name);
        FileOutputStream out = new FileOutputStream(f);
        try {
            out.write(b);
        } finally {
            out.close();
        }
        return f;
    }

    private static void waitDone() throws InterruptedException {
        for (int i = 0; i < 500 && AaHevc.stateForTest() == AaHevc.RUNNING; i++) Thread.sleep(10);
    }

    /** The test run from GPM's service start, as on the car, until it is done. */
    private static void start(File library, AaHevc.DecoderTest decoder) throws InterruptedException {
        AaHevc.resetForTest(library, decoder);
        AaHevc.onServiceCreate();
        waitDone();
    }

    public static void main(String[] args) throws Exception {
        File dir = File.createTempFile("aahevc", "");
        dir.delete();
        dir.mkdirs();
        try {
            run(dir);
        } finally {
            for (File f : dir.listFiles()) f.delete();
            dir.delete();
        }
        System.out.println("AaHevcTest: " + sPassed + " checks passed");
    }

    private static void run(File dir) throws Exception {
        File with = lib(dir, "with.so", 200000, 65536 - 4);       // across the first piece's end
        File without = lib(dir, "without.so", 200000, -1);
        File missing = new File(dir, "missing.so");

        // Off (unset, or anything but 1 when GPM starts): no test, GPM's own type.
        SystemProperties.clearForTest();
        for (String v : new String[] {null, "", "0", "2", "true", "on", "01", "1x"}) {
            if (v != null) SystemProperties.setForTest("persist.eg.aa_hevc", v);
            Fixed pass = new Fixed(null);
            start(with, pass);
            check("aa_hevc='" + v + "': no test", AaHevc.stateForTest() == AaHevc.NOT_RUN && pass.runs == 0);
            check("aa_hevc='" + v + "': 3 offered", AaHevc.codecType(3) == 3);
            check("aa_hevc='" + v + "': other types as they are", AaHevc.codecType(1) == 1 && AaHevc.codecType(7) == 7);
        }
        // Another switch on doesn't turn this one on.
        SystemProperties.clearForTest();
        for (String s : new String[] {"aa_link", "aa_lanes", "aa_resume", "tbt_log", "detailed_logs", "aa_ev"}) {
            SystemProperties.setForTest("persist.eg." + s, "1");
        }
        Fixed pass = new Fixed(null);
        start(with, pass);
        check("every other switch on: no test, 3 offered", pass.runs == 0 && AaHevc.codecType(3) == 3);

        // On, the library takes H.265 and the decoder test passes: 7 for GPM's 3, once tested.
        SystemProperties.clearForTest();
        SystemProperties.setForTest("persist.eg.aa_hevc", "1");
        pass = new Fixed(null);
        start(with, pass);
        check("on: the test passed", AaHevc.stateForTest() == AaHevc.PASSED && pass.runs == 1);
        check("on: 7 offered for GPM's 3", AaHevc.codecType(3) == 7);
        check("on: other types as they are", AaHevc.codecType(1) == 1 && AaHevc.codecType(2) == 2);
        AaHevc.onServiceCreate();
        waitDone();
        check("on: the test runs once per process", pass.runs == 1 && AaHevc.codecType(3) == 7);
        SystemProperties.setForTest("persist.eg.aa_hevc", " 1 ");
        check("on with spaces: 7", AaHevc.codecType(3) == 7);
        SystemProperties.setForTest("persist.eg.aa_hevc", "0");
        check("turned off after a passed test: 3 at the next session", AaHevc.codecType(3) == 3);
        SystemProperties.setForTest("persist.eg.aa_hevc", "1");
        check("and on again: 7", AaHevc.codecType(3) == 7);

        // The mark anywhere in the file: first byte, last bytes, inside a piece.
        for (int at : new int[] {0, 200000 - AaHevc.MARK.length, 1000, 65536 + AaHevc.MARK.length - 1, 131072 - 3}) {
            pass = new Fixed(null);
            start(lib(dir, "at" + at + ".so", 200000, at), pass);
            check("the mark at " + at + ": passed", AaHevc.stateForTest() == AaHevc.PASSED && AaHevc.codecType(3) == 7);
        }
        // The mark cut short (no NUL) is not the mark.
        File cut = lib(dir, "cut.so", 200000, -1);
        byte[] partial = new byte[AaHevc.MARK.length - 1];
        System.arraycopy(AaHevc.MARK, 0, partial, 0, partial.length);
        FileOutputStream app = new FileOutputStream(cut, true);
        app.write(partial);
        app.close();
        pass = new Fixed(null);
        start(cut, pass);
        check("\"video/hevc\" without its NUL at the end: H.264 only", AaHevc.stateForTest() == AaHevc.FAILED && pass.runs == 0);

        // A library without the H.265 patch: 3, the decoder not even tried.
        pass = new Fixed(null);
        start(without, pass);
        check("library without video/hevc: failed, decoder not tried", AaHevc.stateForTest() == AaHevc.FAILED && pass.runs == 0);
        check("library without video/hevc: why", AaHevc.whyForTest().equals("the AA library takes H.264 only"));
        check("library without video/hevc: 3 offered", AaHevc.codecType(3) == 3);
        pass = new Fixed(null);
        start(missing, pass);
        check("no library file: failed, why", AaHevc.stateForTest() == AaHevc.FAILED && pass.runs == 0
                && AaHevc.whyForTest().startsWith("library: FileNotFoundException"));
        check("no library file: 3 offered", AaHevc.codecType(3) == 3);

        // The decoder test fails, or throws: 3, and why.
        Fixed fails = new Fixed("decoder: IllegalStateException");
        start(with, fails);
        check("decoder fails: 3, why kept", AaHevc.stateForTest() == AaHevc.FAILED && AaHevc.codecType(3) == 3
                && AaHevc.whyForTest().equals("decoder: IllegalStateException"));
        AaHevc.onServiceCreate();
        waitDone();
        check("decoder fails: not tried again in this process", fails.runs == 1 && AaHevc.codecType(3) == 3);
        start(with, new Fixed(null, new IllegalArgumentException("no such codec")));
        check("decoder test throws: caught, 3", AaHevc.stateForTest() == AaHevc.FAILED && AaHevc.codecType(3) == 3
                && AaHevc.whyForTest().equals("decoder: IllegalArgumentException no such codec"));
        // The real decoder test, here where android.jar's MediaCodec only throws: caught, 3.
        start(with, new AaHevc.DecoderTest());
        check("the real decoder test without a decoder: failed (" + AaHevc.whyForTest() + "), 3",
                AaHevc.stateForTest() == AaHevc.FAILED && AaHevc.codecType(3) == 3
                && AaHevc.whyForTest().startsWith("decoder: RuntimeException"));

        // A session before the test is done: 3 then, 7 once it has passed; nothing waits.
        Held held = new Held();
        AaHevc.resetForTest(with, held);
        AaHevc.onServiceCreate();
        check("test not finished: running", AaHevc.stateForTest() == AaHevc.RUNNING);
        AaHevc.onServiceCreate();
        long t0 = System.nanoTime();
        check("test not finished: 3 offered", AaHevc.codecType(3) == 3);
        check("test not finished: the offer doesn't wait", System.nanoTime() - t0 < 500_000_000L);
        held.go.countDown();
        waitDone();
        check("test finished: 7 offered", AaHevc.stateForTest() == AaHevc.PASSED && AaHevc.codecType(3) == 7);
        Thread.sleep(50);
        check("a second start while it ran: one test", held.runs == 1);

        // Switched on after GPM started: no test then, so 3 (and no test started by a session).
        SystemProperties.setForTest("persist.eg.aa_hevc", "0");
        pass = new Fixed(null);
        start(with, pass);
        SystemProperties.setForTest("persist.eg.aa_hevc", "1");
        check("switched on after start: 3, no test", AaHevc.codecType(3) == 3 && AaHevc.codecType(3) == 3
                && pass.runs == 0 && AaHevc.stateForTest() == AaHevc.NOT_RUN);

        // The phone's choice is only logged.
        AaHevc.onSetup(7);
        AaHevc.onSetup(3);
        check("onSetup only logs", true);
        SystemProperties.clearForTest();
    }
}
