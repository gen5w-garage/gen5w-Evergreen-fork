package com.google.android.projection.sink.navigation;

/**
 * Android Auto's connection timing, behind persist.eg.aa_link (on when 1). GPM passes in its
 * own value and uses what comes back; off, or on any error, that is its own value unchanged.
 * On: a wireless session's ping timeout is 8 s (GPM's is 3 s: the session ends when the phone's
 * answer to a ping is that late, so a stall of the Wi-Fi link longer than that drops it), the
 * next try after a wireless connection error comes after 1 s (GPM waits 3 s), and up to 6 video
 * frames may wait for the phone's acknowledgement (GPM allows 4). Read when GPM uses the value:
 * the ping timeout and the frames as a session starts, the wait at each error.
 */
public final class AaLink {
    static final long PING_TIMEOUT_MS = 8000;
    static final int RETRY_MS = 1000;
    static final int MAX_UNACKED_FRAMES = 6;

    private AaLink() {}

    static boolean isOn() {
        return LaneLogger.switchOn("aa_link");
    }

    /** A wireless session's ping timeout in ms, given GPM's. */
    public static long pingTimeoutMs(long gpm) {
        try {
            return isOn() ? PING_TIMEOUT_MS : gpm;
        } catch (Throwable t) {
            return gpm;
        }
    }

    /** The wait in ms before the next try after a wireless connection error, given GPM's. */
    public static int retryMs(int gpm) {
        try {
            return isOn() ? RETRY_MS : gpm;
        } catch (Throwable t) {
            return gpm;
        }
    }

    /** How many video frames may wait for the phone's acknowledgement, given GPM's. */
    public static int maxUnackedFrames(int gpm) {
        try {
            return isOn() ? MAX_UNACKED_FRAMES : gpm;
        } catch (Throwable t) {
            return gpm;
        }
    }
}
