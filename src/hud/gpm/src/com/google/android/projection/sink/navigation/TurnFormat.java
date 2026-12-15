package com.google.android.projection.sink.navigation;

import android.os.SystemClock;
import com.hkmc.cluster.NavigationCluster;

/**
 * Format translation for Android Auto Turn-by-Turn navigation feeds to Hyundai/Kia Gen5W cluster and HUD.
 *
 * What the cluster's codes mean was first learned from these projects' notes, then checked on a
 * car; no code or text was taken from them (NOTICE.md):
 * - HMG-API wireless mod (Open-HMG/hmgapi-wireless-cp-aa: docs/cluster-turns.md, docs/ar-hud.md)
 * - hmg-seogaemo (seogaemo/hmg-seogaemo: .agents/cluster-lane-arrows.md)
 *
 * Key guarantees of the turn display:
 * 1. Never sends 0x40 (64, loading spinner) for unknown maneuvers, sideless turns, or roundabouts.
 * 2. ROUNDABOUT_ENTER_AND_EXIT selects 96-107 by angle (using 104 and 107 instead of unused 103 and 106).
 * 3. ROUNDABOUT_EXIT preserves entry icon and direction across exit maneuvers.
 * 4. Sideless forks display fork icon (172) instead of retaining stale maneuver icons.
 * 5. State resets cleanly on navigation lifecycle transitions; non-maneuver callbacks (>= 32) ignored.
 */
public final class TurnFormat {
    private static volatile int sRememberedRoundaboutIcon = 0;
    private static volatile int sRememberedRoundaboutDir = 0;
    private static volatile int sLastRoundaboutDir = 0;

    // Test time hook
    private static volatile Long sMockNow = null;

    private static volatile int sCurrentEvent = -1;
    private static volatile int sCurrentSide = -1;
    private static volatile int sCurrentAngle = -1;
    private static volatile int sCurrentTurnNumber = -1;

    // The phone's exact maneuver (the Car App Library's Maneuver.TYPE_*), from the navigation dump GPM
    // receives just before each maneuver callback; the bridge reduces it to an older event
    private static volatile int sRawType = -1, sRawExit = -1, sRawAngle = -1;
    private static volatile long sRawTime = Long.MIN_VALUE / 4;

    private TurnFormat() {}

    /** A turn frame other than GPM's empty one (type 0) has gone to the cluster since GPM started. */
    private static volatile boolean sTurnShown;
    /** For this long after the head unit starts, an empty frame with nothing to clear isn't sent. */
    public static final long START_WINDOW_MS = 10 * 60 * 1000L;

    /**
     * Sends a frame to the cluster, except GPM's empty frame (type 0) in the first minutes after a
     * start when no turn has been shown: there it would only replace the car's own idle display with
     * an empty one, which the cluster draws as a loading ring until Android Auto resumes guidance.
     * After a turn has been shown, the empty frame is sent as before, to clear it.
     */
    public static void sendTBT(NavigationCluster cluster, int displayType, int sideStreet, float direction, float distance,
            int distanceErr, int combiSideStreet, int scale, int bar, int barErr) {
        if (displayType != 0) {
            sTurnShown = true;
        } else if (!sTurnShown && now() < START_WINDOW_MS) {
            return;
        }
        cluster.updateTBTInfo(displayType, sideStreet, direction, distance, distanceErr, combiSideStreet, scale, bar, barErr);
    }

    private static void clearRouteState() {
        resetRoundabout();
        sCurrentEvent = -1;
        sCurrentTurnNumber = -1;
        sRawType = -1;
        sRawExit = -1;
        sRawAngle = -1;
        sRawTime = Long.MIN_VALUE / 4;
    }

    /** Disconnect / teardown: reset turn state. */
    public static synchronized void onDisconnect(NavigationCluster cluster) {
        try {
            clearRouteState();
        } catch (Throwable t) {
            // Never throw
        }
    }

    public static void resetTurnShownForTest() {
        sTurnShown = false;
    }

    private static long now() {
        if (sMockNow != null) {
            return sMockNow.longValue();
        }
        try {
            return SystemClock.uptimeMillis();
        } catch (Throwable t) {  
            return System.currentTimeMillis();
        }
    }

    /** How long the phone's maneuver from the dump stays with the next callback. */
    public static final long RAW_FRESH_MS = 1500;

    /**
     * The bridge's event for each wire maneuver type 0-42 (low 5 bits of its table); 43-50 are remapped
     * first (43, 45 -> 30; 44, 46 -> 31; 47-50 -> 37), above 50 is 0.
     */
    private static final int[] BRIDGE_EVENT = {
        0, 14, 2, 3, 3, 3, 3, 4, 4, 5, 5, 6, 6, 3, 3, 7, 7, 7, 7, 7, 7, 3,
        3, 8, 8, 9, 9, 10, 10, 10, 13, 13, 13, 13, 13, 13, 14, 16, 16, 19, 19, 19, 19};

    public static int bridgeEvent(int type) {
        if (type == 43 || type == 45) type = 30;
        else if (type == 44 || type == 46) type = 31;
        else if (type >= 47 && type <= 50) type = 37;
        if (type < 0 || type >= BRIDGE_EVENT.length) return 0;
        return BRIDGE_EVENT[type];
    }

    /** The phone's maneuver from the navigation dump (-1 where absent). */
    public static synchronized void onRawManeuver(int type, int exit, int angle) {
        sRawType = type;
        sRawExit = exit;
        sRawAngle = angle;
        sRawTime = now();
    }

    /**
     * The phone's maneuver type for the bridge's event, when it's fresh and fits it (the same event,
     * or a slight turn from the bridge's English "keep/bear/stay/slight" override); else -1.
     */
    static int rawTypeFor(int event) {
        int t = sRawType;
        if (t < 0 || now() - sRawTime > RAW_FRESH_MS) return -1;
        int b = bridgeEvent(t);
        return (b == event || event == 3) ? t : -1;
    }

    /** Whether this unit takes the car navigation's exit cards (setExitCards); GPM's until told. */
    private static volatile boolean sExitCards = false;

    /**
     * Which exit cards this unit takes, from GPM's rule (leafiaNaExit: North American
     * units) for the right exit's GPM code, 0x51: 164 means the car navigation's exit cards.
     * GPM's start() tells it once.
     */
    public static void setExitCards(int rightExit) {
        sExitCards = rightExit == 164;
    }

    /**
     * An exit's card by side (2 right, 1 left, else none): the car navigation's 164, 165 and 163
     * (a plain arrow) where the unit takes them, else GPM's overpass pictures 81, 82 and 86.
     */
    static int exitCard(int side) {
        if (sExitCards) return side == 2 ? 164 : side == 1 ? 165 : 163;
        return side == 2 ? 81 : side == 1 ? 82 : 86;
    }

    /**
     * Clear remembered roundabout state on non-roundabout events, guidance release, or disconnect.
     */
    public static synchronized void resetRoundabout() {
        sRememberedRoundaboutIcon = 0;
        sRememberedRoundaboutDir = 0;
        sLastRoundaboutDir = 0;
    }

    /**
     * Inspect next-turn event to clear remembered roundabout when leaving roundabout sequence.
     * Events >= 32 (32=DESTINATION_NAME, 33=NAVDUMP, 34=Lanes, 64-67=AHEAD) are non-maneuver callbacks
     * arriving continuously during guidance; never reset on those.
     */
    public static synchronized void onNextTurn(int event, int side, int angle) {
        onNextTurn(event, side, angle, -1);
    }

    /** A maneuver callback with its roundabout exit number (turnNumber; -1 none). The arrival flag's stop index (event 32) is GPM's own. */
    public static synchronized void onNextTurn(int event, int side, int angle, int turnNumber) {
        try {
            if (event >= 32 || event < 0) {
                return;
            }

            boolean isRoundabout = (event == 11 || event == 12 || event == 13);
            sCurrentTurnNumber = isRoundabout ? turnNumber : -1;

            boolean changed = (event != sCurrentEvent || side != sCurrentSide || angle != sCurrentAngle);
            if (changed) {
                sCurrentEvent = event;
                sCurrentSide = side;
                sCurrentAngle = angle;

                // Android Auto maneuver events 0-19:
                // 11 = ROUNDABOUT_ENTER, 12 = ROUNDABOUT_EXIT, 13 = ROUNDABOUT_ENTER_AND_EXIT
                if (!isRoundabout) {
                    resetRoundabout();
                }
            }
        } catch (Throwable t) {  
            // Ignore
        }
    }

    /**
     * Inspect navigation status; clear remembered roundabout when not actively navigating or rerouting.
     */
    public static synchronized void onStatus(int status) {
        try {
            // Status 1 = navigating, 3 = rerouting
            if (status != 1 && status != 3) {
                clearRouteState();
            }
        } catch (Throwable t) {  
            // Ignore
        }
    }

    /** The counter-clockwise roundabout cards by exit direction, 0, 45 ... 315 (0 straight on, 90 right). */
    private static final int[] ROUNDABOUT_CARDS = {96, 97, 99, 100, 102, 104, 105, 107};

    /**
     * The flat roundabout card and its direction for the phone's exit angle (0-360 degrees of travel
     * round a counter-clockwise roundabout): the card whose exit is nearest the exit as seen on
     * entering, 180 - angle (0 straight on, 90 right, 180 back, 270 left). A multiple of 45 maps exactly.
     * 104 and 107 rather than 103 and 106, which draw the same exit on the cluster filmed.
     * {65, 0} outside 0-360.
     */
    public static int[] getRoundaboutFromAngle(int a) {
        if (a < 0 || a > 360) return new int[]{65, 0};
        int d = ((180 - a) % 360 + 360) % 360;
        // The nearest multiple of 45: a whole degree is never exactly half way between two
        int i = ((d + 22) / 45) % 8;
        return new int[]{ROUNDABOUT_CARDS[i], i * 45};
    }

    private static boolean isRawRoundaboutExit() {
        int t = rawTypeFor(13);
        return t == 31 || t == 44 || t == 46;
    }

    /** Raw Car App Library entry-only roundabout types (no exit of their own). */
    private static boolean isRawRoundaboutEntry() {
        int t = rawTypeFor(13);
        return t == 30 || t == 43 || t == 45;
    }

    /**
     * Plausibility guard for roundabout exit number vs swept exit angle:
     * exit n >= 2 with angle < 60*(n-1) deg (e.g. exit 5 at 106 deg) is rejected. It takes the
     * angle as travel round the ring, at least 60 degrees an exit.
     */
    public static boolean isRoundaboutExitPlausible(int exitNum, int angle) {
        if (exitNum < 2 || angle < 0) return true;
        return angle >= 60 * (exitNum - 1);
    }

    private static int currentRoundaboutExitNumber(int turnNumber) {
        int t = rawTypeFor(13);
        if (t == 30 || t == 43 || t == 45) return -1;
        if (t >= 0 && sRawExit >= 1) return sRawExit;
        return turnNumber >= 1 ? turnNumber : -1;
    }

    /**
     * Formats next-turn display for roundabout maneuvers.
     */
    public static synchronized int formatRoundabout(int event, int side, int angle) {
        try {
            int icon = 65;
            int dir = 0;

            // Entry-only roundabout steps (event 11 or raw 30/43/45) carry no exit of their own:
            // ignore any carried angle and exit number and do not reuse a previous exit.
            if (event == 11 || isRawRoundaboutEntry()) {
                sRememberedRoundaboutIcon = 0;
                sRememberedRoundaboutDir = 0;
                sLastRoundaboutDir = 0;
                return 65;
            }

            int exitNum = currentRoundaboutExitNumber(sCurrentTurnNumber);
            if (event == 13 && angle < 0) {
                // An exit number without an angle (ROUNDABOUT_ENTER_AND_EXIT_CW/CCW, types 32 and 34): the
                // exit's direction guessed from the number on a four-arm roundabout, counterclockwise
                // (90 right, 180 straight, 270 left)
                int t = rawTypeFor(13);
                if ((t == 32 || t == 34) && sRawExit >= 1) {
                    angle = Math.min(90 * sRawExit, 315);
                }
            }
            if (event == 13) { // ROUNDABOUT_ENTER_AND_EXIT
                if (angle < 0 && sRememberedRoundaboutIcon > 0 && isRawRoundaboutExit()) {
                    // The exit step of the roundabout just entered: Google's ROUNDABOUT_EXIT reaches GPM as
                    // 13 with no angle, not 12, so it keeps the exit shown for the approach
                    icon = sRememberedRoundaboutIcon;
                    dir = sRememberedRoundaboutDir;
                    sLastRoundaboutDir = dir;
                    return icon;
                }
                if (angle >= 0 && !isRoundaboutExitPlausible(exitNum, angle)) {
                    sRememberedRoundaboutIcon = 0;
                    sRememberedRoundaboutDir = 0;
                    sLastRoundaboutDir = 0;
                    return 65;
                }
                int[] pair = getRoundaboutFromAngle(angle);
                icon = pair[0];
                dir = pair[1];
                if (icon != 65) {
                    sRememberedRoundaboutIcon = icon;
                    sRememberedRoundaboutDir = dir;
                } else {
                    sRememberedRoundaboutIcon = 0;
                    sRememberedRoundaboutDir = 0;
                }
            } else if (event == 12) { // ROUNDABOUT_EXIT
                if (sRememberedRoundaboutIcon > 0) {
                    icon = sRememberedRoundaboutIcon;
                    dir = sRememberedRoundaboutDir;
                } else if (angle >= 0 && isRoundaboutExitPlausible(exitNum, angle)) {
                    int[] pair = getRoundaboutFromAngle(angle);
                    icon = pair[0];
                    dir = pair[1];
                } else {
                    icon = 65;
                    dir = 0;
                }
            } else {
                icon = 65;
                dir = 0;
            }

            sLastRoundaboutDir = dir;
            return icon;
        } catch (Throwable t) {  
            sLastRoundaboutDir = 0;
            return 65;
        }
    }

    public static int getRoundaboutDir() {
        return sLastRoundaboutDir;
    }

    /**
     * A turns-ahead row's roundabout angle is believed: it isn't an entry (event 11, no exit of its
     * own), and its exit number (the row's own; outside 1-19 is none) fits the angle as in
     * formatRoundabout (exit n >= 2 needs at least 60*(n-1) degrees). A row has no exact maneuver type of
     * its own: the navigation dump carries the current step's only.
     */
    private static boolean aheadAngleBelieved(int event, int angle, int exit) {
        if (event == 11 || angle < 0) return false;
        return exit < 1 || exit > 19 || isRoundaboutExitPlausible(exit, angle);
    }

    /**
     * Resolves the turns-ahead icon (HUD list and cluster card) from the row's maneuver, side, exit
     * angle and exit number (-1 or 255: none). A roundabout entry, or an exit angle the exit number
     * doesn't fit (carried over from another step, e.g. exit 5 at 106 degrees), gets the neutral 65.
     * Guaranteed to never return 0x40 (64).
     */
    public static int getAheadType(int event, int side, int angle, int exit) {
        try {
            if (event == 11) {
                return 65;
            }
            if (event == 12 || event == 13) {
                if (angle >= 0) {
                    return aheadAngleBelieved(event, angle, exit) ? getRoundaboutFromAngle(angle)[0] : 65;
                }
                // Only an exit step keeps the exit shown for the roundabout just entered
                if ((event == 12 || (event == 13 && isRawRoundaboutExit())) && sRememberedRoundaboutIcon > 0) {
                    return sRememberedRoundaboutIcon;
                }
                return 65;
            }

            switch (event) {
                case 14: // STRAIGHT
                case 10: // MERGE
                    return 65;
                case 3: // SLIGHT_TURN
                    if (side == 2) return 66; // RIGHT
                    if (side == 1) return 71; // LEFT
                    return 65;
                case 4: // TURN
                case 2: // NAME_CHANGE
                    if (side == 2) return 67; // RIGHT
                    if (side == 1) return 70; // LEFT
                    return 65;
                case 5: // SHARP_TURN
                    if (side == 2) return 68; // RIGHT
                    if (side == 1) return 69; // LEFT
                    return 65;
                case 6: // U_TURN
                    if (side == 2) return 73; // RIGHT
                    return 72; // LEFT or UNSPECIFIED default to left (US traffic)
                case 7: // ON_RAMP
                case 9: // FORK
                    if (side == 2) return 173; // RIGHT
                    if (side == 1) return 174; // LEFT
                    return 172; // Sideless fork or ramp
                case 8: // OFF_RAMP
                    return exitCard(side); // the exit card this unit takes, by side
                case 16: // FERRY_BOAT
                case 17: // FERRY_TRAIN
                    return 176;
                case 19: // DESTINATION
                    if (side == 2) return 113; // RIGHT
                    if (side == 1) return 114; // LEFT
                    return 112; // Straight
                default:
                    return 65;
            }
        } catch (Throwable t) {  
            return 65;
        }
    }

    public static int getAheadType(int event, int side, int angle) {
        return getAheadType(event, side, angle, -1);
    }

    public static int getAheadType(int event, int side) {
        return getAheadType(event, side, -1, -1);
    }

    /**
     * A turns-ahead row's direction (the cluster card's TurnList.direction): its angle, or -1 (none)
     * for a roundabout whose angle getAheadType doesn't believe.
     */
    public static int aheadDirection(int event, int angle, int exit) {
        if ((event == 11 || event == 12 || event == 13) && angle >= 0 && !aheadAngleBelieved(event, angle, exit)) {
            return -1;
        }
        return angle;
    }

    // Testing accessors
    public static int getRememberedRoundaboutIcon() {
        return sRememberedRoundaboutIcon;
    }

    public static int getRememberedRoundaboutDir() {
        return sRememberedRoundaboutDir;
    }

    public static int rawTypeForTest(int event) {
        return rawTypeFor(event);
    }

    public static void setMockNowForTest(Long nowMs) {
        sMockNow = nowMs;
    }
}
