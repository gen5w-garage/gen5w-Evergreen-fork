package com.google.android.projection.sink.navigation;

import android.media.MediaCodec;
import android.media.MediaFormat;
import android.util.Log;

import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;

/**
 * H.265 video from the phone, behind persist.eg.aa_hevc (on when 1). GPM offers the phone H.264
 * (codec type 3); with the switch on, and once this boot's test has passed, it offers H.265 (7)
 * instead, and the phone's Setup says which it chose.
 *
 * The test runs once per GPM process (GPM's service is created at boot), on a thread of its own,
 * and only when the switch is on then: the Android Auto library must take H.265 (it holds the
 * text "video/hevc", which only the library's H.265 patch adds; with any other library an offer of
 * 7 would leave the phone's Setup unparsed and no video), and a video/hevc decoder must be made and
 * configured for 1920x1080, then released. Any failure, or a test not finished when a session
 * starts, keeps 3; why is logged. A switch turned on later takes effect from the next restart.
 *
 * Logged (logcat, and the turn-by-turn log when it is on): the test's result, the type offered at
 * each session start (with the reason when it is 3 with the switch on), and the phone's choice.
 */
public final class AaHevc {
    static final int H264 = 3;
    static final int H265 = 7;
    static final String MIME = "video/hevc";
    static final int NOT_RUN = 0, RUNNING = 1, PASSED = 2, FAILED = 3;
    private static final String TAG = "Leafia";
    /** What only the H.265 library holds: the decoder type it asks for, as a C string. */
    static final byte[] MARK = {'v', 'i', 'd', 'e', 'o', '/', 'h', 'e', 'v', 'c', 0};

    static File sLibrary = new File("/system/lib/libautoreceiver_infobank.so");
    static DecoderTest sDecoderTest = new DecoderTest();
    private static volatile int sState = NOT_RUN;
    private static volatile String sWhy = "not run";

    private AaHevc() {}

    /** The decoder half of the test: null when it passed, else why not. */
    static class DecoderTest {
        String run() {
            MediaCodec codec = null;
            try {
                codec = MediaCodec.createDecoderByType(MIME);
                if (codec == null) return "no video/hevc decoder";
                codec.configure(MediaFormat.createVideoFormat(MIME, 1920, 1080), null, null, 0);
                return null;
            } catch (Throwable t) {
                return "decoder: " + describe(t);
            } finally {
                if (codec != null) {
                    try {
                        codec.release();
                    } catch (Throwable t) {}
                }
            }
        }
    }

    static boolean isOn() {
        return LaneLogger.switchOn("aa_hevc");
    }

    /** GalReceiverService.onCreate: with the switch on, the test starts on its own thread (once). */
    public static void onServiceCreate() {
        try {
            if (!isOn()) return;
            synchronized (AaHevc.class) {
                if (sState != NOT_RUN) return;
                sState = RUNNING;
            }
            Thread t = new Thread(new Runnable() {
                @Override
                public void run() {
                    test();
                }
            }, "aa-hevc-test");
            t.setDaemon(true);
            t.start();
        } catch (Throwable t) {
            finish(describe(t));
        }
    }

    /** The test: the library, then the decoder. */
    static void test() {
        boolean takesHevc;
        try {
            takesHevc = libraryTakesHevc(sLibrary);
        } catch (Throwable t) {
            finish("library: " + describe(t));
            return;
        }
        if (!takesHevc) {
            finish("the AA library takes H.264 only");
            return;
        }
        String why;
        try {
            why = sDecoderTest.run();
        } catch (Throwable t) {
            why = "decoder: " + describe(t);
        }
        finish(why);
    }

    private static void finish(String why) {
        sWhy = why == null ? "passed" : why;
        sState = why == null ? PASSED : FAILED;
        log("test " + (why == null ? "passed" : "failed: " + why));
    }

    /** Whether the file holds MARK (read in pieces; a match may span two). */
    static boolean libraryTakesHevc(File lib) throws IOException {
        InputStream in = new FileInputStream(lib);
        try {
            byte[] buf = new byte[65536 + MARK.length];
            int have = 0;
            while (true) {
                int n = in.read(buf, have, buf.length - have);
                if (n < 0) return false;
                have += n;
                for (int i = 0; i + MARK.length <= have; i++) {
                    int k = 0;
                    while (k < MARK.length && buf[i + k] == MARK[k]) k++;
                    if (k == MARK.length) return true;
                }
                int keep = Math.min(have, MARK.length - 1);
                System.arraycopy(buf, have - keep, buf, 0, keep);
                have = keep;
            }
        } finally {
            in.close();
        }
    }

    /** VideoSink.setCodecType: the codec type offered this session, given GPM's (3). */
    public static int codecType(int gpm) {
        try {
            int type = gpm;
            String why = "";
            if (gpm == H264 && isOn()) {
                int s = sState;
                if (s == PASSED) type = H265;
                else why = " (" + (s == RUNNING ? "test not finished"
                        : s == NOT_RUN ? "not tested: the switch was off when GPM started" : "test failed: " + sWhy) + ")";
            }
            log("offer " + type + why);
            return type;
        } catch (Throwable t) {
            return gpm;
        }
    }

    /** VideoSink.setupCallback: the codec type the phone's Setup chose. */
    public static void onSetup(int type) {
        log("setup " + type);
    }

    static String describe(Throwable t) {
        String m = t.getMessage();
        return t.getClass().getSimpleName() + (m == null ? "" : " " + m);
    }

    private static void log(String what) {
        try {
            Log.i(TAG, "aa-hevc " + what);
        } catch (Throwable t) {}
        LaneLogger.logAaHevc(what);
    }

    static int stateForTest() {
        return sState;
    }

    static String whyForTest() {
        return sWhy;
    }

    static void resetForTest(File library, DecoderTest decoder) {
        sLibrary = library;
        sDecoderTest = decoder;
        sState = NOT_RUN;
        sWhy = "not run";
    }
}
