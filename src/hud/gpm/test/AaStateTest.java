package com.google.android.projection.sink.navigation;

import android.os.SystemProperties;
import com.google.android.projection.service.GalConnectionSession;
import java.io.File;
import java.nio.file.Files;

/** The aa-state line the core's AA capture reads: written at each session's start and end. */
public class AaStateTest {
    private static int sPassed;

    private static void check(String msg, boolean cond) {
        if (!cond) {
            System.err.println("FAIL: " + msg);
            System.exit(1);
        }
        sPassed++;
    }

    private static String read(File dir) throws Exception {
        return new String(Files.readAllBytes(new File(dir, AaState.FILE).toPath()), "UTF-8");
    }

    public static void main(String[] args) throws Exception {
        File dir = Files.createTempDirectory("aastate").toFile();
        File sub = new File(dir, "evergreen");
        AaState.setDirForTest(sub);
        SystemProperties.clearForTest();
        LaneLogger.resetSwitchCachesForTest();
        MediaResume.resetForTest();
        TurnFormat.resetTrapForTest();

        // The logger off (tbt_log unset or 0): no file, no folder
        GalConnectionSession off = new GalConnectionSession();
        MediaResume.setMockNowForTest(500L);
        MediaResume.onSessionStart(off);
        MediaResume.onSessionEnd(off);
        check("loggers off: nothing written", !sub.exists());
        SystemProperties.setForTest("persist.eg.tbt_log", "0");
        LaneLogger.resetSwitchCachesForTest();
        AaState.started(600L);
        check("tbt_log=0: nothing written", !sub.exists());

        // tbt_log=1: a session's start and end, through MediaResume, with no speed reading yet: the
        // folder is made and the lines written
        SystemProperties.setForTest("persist.eg.tbt_log", "1");
        LaneLogger.resetSwitchCachesForTest();
        MediaResume.resetForTest();
        GalConnectionSession s = new GalConnectionSession();
        MediaResume.setMockNowForTest(1000L);
        MediaResume.onSessionStart(s);
        check("start: the line, with the time", read(sub).equals("start\t1000\n"));
        MediaResume.setMockNowForTest(7668L);
        MediaResume.onSessionEnd(s);
        check("end, no speed reading: length, and -1 for the speed and its age",
            read(sub).equals("end\t7668\tlength=6668\tkmh=-1\tage=-1\n"));
        check("written by rename: no temporary file left", !new File(sub, AaState.FILE + ".tmp").exists());

        // With the car's speed: its whole km/h and how old the reading is.
        TurnFormat.setMockNowForTest(900000L);
        TurnFormat.onVehicleSpeed(42, true);
        AaState.ended(900800L, 600000L);
        check("end under way: 42 km/h, read 800 ms before",
            read(sub).equals("end\t900800\tlength=600000\tkmh=42\tage=800\n"));
        // A reading after the end (a clock mixup) isn't used.
        AaState.ended(899000L, 600000L);
        check("a reading newer than the end isn't used", read(sub).endsWith("kmh=-1\tage=-1\n"));

        // A folder that can't be made: nothing thrown.
        AaState.setDirForTest(new File("/proc/aastate-cannot"));
        AaState.started(1L);
        check("no folder: nothing thrown", true);
        AaState.setDirForTest(sub);

        // Off again (lane_log isn't read): the last line stays as it was
        SystemProperties.clearForTest();
        SystemProperties.setForTest("persist.eg.tbt_log", "1");
        LaneLogger.resetSwitchCachesForTest();
        AaState.started(2000L);
        check("tbt_log=1: written", read(sub).equals("start\t2000\n"));
        SystemProperties.clearForTest();
        SystemProperties.setForTest("persist.eg.lane_log", "1");
        LaneLogger.resetSwitchCachesForTest();
        AaState.started(2500L);
        check("lane_log=1 alone: the file left as it was", read(sub).equals("start\t2000\n"));
        SystemProperties.clearForTest();
        LaneLogger.resetSwitchCachesForTest();
        AaState.started(3000L);
        check("off again: the file left as it was", read(sub).equals("start\t2000\n"));

        System.out.println("AaStateTest: " + sPassed + " passed");
    }
}
