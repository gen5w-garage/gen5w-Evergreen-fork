package com.google.android.projection.sink.navigation;

import java.io.File;
import java.io.FileOutputStream;

/**
 * The core's AA capture reads this: one line in GPM's files/evergreen/aa-state, rewritten at each
 * session's start and end while the logger is on (tbt_log at 1), as for the logs.
 *   start\t<uptime ms>
 *   end\t<uptime ms>\tlength=<ms>\tkmh=<car speed, whole km/h>\tage=<ms since that reading>
 * kmh and age are -1 when there's no reading. The core's service reads the line each second and
 * saves the system log when a session ended under way or after less than a minute. Written to a
 * temporary file and renamed, so the service never reads half a line; never throws.
 */
public final class AaState {
    static final String FILE = "aa-state";
    private static final String DIR = "/data/data/com.google.android.projection.sink/files/evergreen";
    private static volatile File sDirForTest;

    private AaState() {}

    static void setDirForTest(File dir) {
        sDirForTest = dir;
    }

    static void started(long nowMs) {
        if (!LaneLogger.isEnabled()) return;
        write("start\t" + nowMs);
    }

    static void ended(long nowMs, long lengthMs) {
        if (!LaneLogger.isEnabled()) return;
        float mps = TurnFormat.carSpeedMps();
        long at = TurnFormat.carSpeedTime();
        long kmh = -1, age = -1;
        if (mps >= 0.0f && at > 0 && nowMs >= at) {
            kmh = Math.round(mps * 3.6f);
            age = nowMs - at;
        }
        write("end\t" + nowMs + "\tlength=" + lengthMs + "\tkmh=" + kmh + "\tage=" + age);
    }

    private static void write(String line) {
        try {
            File dir = sDirForTest != null ? sDirForTest : new File(DIR);
            if (!dir.isDirectory() && !dir.mkdirs()) return;
            File tmp = new File(dir, FILE + ".tmp");
            FileOutputStream out = new FileOutputStream(tmp);
            try {
                out.write((line + "\n").getBytes("UTF-8"));
            } finally {
                out.close();
            }
            tmp.setReadable(false, false);
            tmp.setReadable(true, true);
            if (!tmp.renameTo(new File(dir, FILE))) tmp.delete();
        } catch (Throwable t) {
            // Never throw into the receiver
        }
    }
}
