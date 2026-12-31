package com.google.android.projection.sink.navigation;

import android.os.Handler;
import android.os.Message;
import android.os.SystemClock;
import com.hkmc.cluster.NavigationCluster;
import java.io.BufferedReader;
import java.io.File;
import java.io.FileOutputStream;
import java.io.FileReader;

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
 *
 * Key guarantees of the AR HUD format:
 * 1. Guarded behind persist.eg.ar_hud=1 (checked at most every 2 s). Off = the turn display above.
 * 2. AR HUD 3D chevrons mapped inside the car's own windows (0.3 mi, or 1.1 mi for exits and forks);
 *    before that, GPM's own output without its empty bar, with the car's own flat card where GPM's
 *    projection icon is another picture (see card()). Inside the window the display starts at
 *    once, whatever junctions the car's navigation shows on the way (the lane box shows those).
 * 3. Inside the window, the distance in the car's own steps (10 ft, 50 ft, 0.1 mi; m/km for metric)
 *    and the car's distance bar, full when the display starts and emptying steadily to the turn,
 *    moving in 1 % steps between Google's reports when smooth.
 * 4. mDisplayType retains projection icon for HUD turn list and turns-ahead cards.
 * 5. 1s reroute status 3 displays type 10 ("Recalculating..."), cleared on status 1 or next turn.
 */
public final class TurnFormat {
    private static volatile int sRememberedRoundaboutIcon = 0;
    private static volatile int sRememberedRoundaboutDir = 0;
    private static volatile int sRememberedRoundaboutExit = -1;
    private static volatile int sLastRoundaboutDir = 0;
    // The exit's direction for the 3D roundabout (32) on the grid it draws, beside the card's 45-degree
    // one (-1: none), for the last roundabout formatted and the one remembered for its exit step
    private static volatile int sLastRoundaboutExitDir = -1;
    private static volatile int sRememberedRoundaboutExitDir = -1;

    // AR HUD state
    private static volatile boolean sArHudFlagCache = false;
    private static volatile long sLastArHudCheckTime = 0;
    private static volatile Boolean sArSmoothForTest = null;

    /**
     * persist.eg.side_roads: where the 3D turn's other roads at the junction (SIDE on code 13) come
     * from. "off": none from the car's map, the slight turn's fixed picture kept; "lanes": the ways
     * the step's own lanes point; "map" (also unset or any other value): the car's map, as before
     * the switch; "both": the lanes where they give a picture, else the car's map.
     */
    public static final String SIDE_ROADS_PROP = "persist.eg.side_roads";
    public static final int SIDE_ROADS_OFF = 0, SIDE_ROADS_LANES = 1, SIDE_ROADS_MAP = 2, SIDE_ROADS_BOTH = 3;
    private static volatile int sSideRoadsCache = SIDE_ROADS_MAP;
    private static volatile long sLastSideRoadsCheckTime = Long.MIN_VALUE / 4;
    /** Where a code-13 frame's SIDE came from, as the turn log says it. */
    public static final String SIDE_FROM_LANES = "lanes", SIDE_FROM_MAP = "map", SIDE_FROM_FIXED = "fixed", SIDE_FROM_NONE = "none";

    // Smooth distance state
    private static volatile float sCurrentPace = -1.0f; // m/s, or -1 if invalid/none
    private static final long SMOOTH_MAX_AGE_MS = 2000L;
    private static final float ZERO_GATE_MPS = 15.0f / 3.6f; // 15 km/h

    private static volatile int sLastGoogleMeters = -1;
    private static volatile long sLastGoogleTime = 0;
    private static volatile int sLastSentEstimatedMeters = -1;
    private static float sEstMetersFloat = -1.0f;
    private static long sEstLastTickTime = 0;
    private static volatile boolean sZeroLatched = false;
    private static volatile Runnable sSmoothRunnable = null;
    private static volatile NavigationCluster sCluster = null;

    // Car speed from GPM VehicleInfoListener (m/s, -1 unknown), validated once against Google pace:
    // trusted after CAR_SPEED_VALIDATE_GOOD of the last CAR_SPEED_VALIDATE_WINDOW moving reports agree
    // with it within 0.70-1.30 (persisted across sessions and boots). Non-zero speed stays fresh up to
    // CAR_SPEED_FRESH_MS because the car reports speed only on change; 0 km/h stays authoritative.
    public static final long CAR_SPEED_FRESH_MS = 60000L;
    private static final long GOOGLE_PACE_FRESH_MS = 2000L;
    public static final int CAR_SPEED_VALIDATE_WINDOW = 10;
    static final int CAR_SPEED_VALIDATE_GOOD = 8;
    // A pace pair counts toward the unit check only while the car's speed last changed within this
    // long: a speed held through a silence agrees with any slow pace, whatever its scale.
    static final long CAR_SPEED_VALIDATE_FRESH_MS = 2000L;
    // Once trusted, the unit is checked over distance: in each span of REVOKE_SPAN_M of the nav's
    // countdown, the distance the car's speed covers against the distance counted down. When
    // REVOKE_SAME_SIDE of the last REVOKE_SPANS spans are off to the same side (beyond 0.70-1.30: a wrong
    // unit) it's dropped, its file deleted, and it has to validate again. A coarse feed's steps (ABRP's
    // 30 m) average out over a span; single pace pairs from it don't.
    static final int REVOKE_SPAN_M = 200;
    public static final int REVOKE_SPANS = 5;
    static final int REVOKE_SAME_SIDE = 4;
    // A gap longer than this between two nav reports ends the span being measured.
    private static final long REVOKE_PAIR_MAX_MS = 3000L;
    static final String SPEED_UNIT_FILE = "car-speed-unit-ok";
    private static volatile float sCarSpeedMps = -1.0f;
    private static volatile long sCarSpeedTime = 0;
    private static volatile int sCarSpeedHistory = 0; // last reports, newest in bit 0: 1 agreed
    private static volatile int sCarSpeedHistoryCount = 0;
    private static float sRevokeNavM, sRevokeCarM;       // the span being measured (under the class lock)
    private static int sRevokeHigh, sRevokeLow, sRevokeSpanCount; // last REVOKE_SPANS spans, newest in bit 0
    private static volatile boolean sCarSpeedUnitOk = false;
    private static volatile File sSpeedUnitDirForTest = null;
    private static volatile boolean sSpeedUnitLoaded = false;
    private static final Runnable STOP_LINE_RELEASE_RUNNABLE = new Runnable() {
        @Override
        public void run() {
            releaseStopLineHold();
        }
    };
    // Google above the shown value by more than this, for this many reports in a row (the car is
    // moving away from the turn without a reroute), lets the shown value go back up. A displayed step
    // counts by its low end (leastMetersLocked): the same value again while the car moves on is no rise
    static final int HOLD_RELEASE_METERS = 10;
    static final int HOLD_RELEASE_REPORTS = 3;
    private static volatile int sAboveShownReports = 0;
    // Street or freeway for the current turn, decided once when its display starts, so a speed change
    // mid-countdown can't add or remove the stop-line offset
    private static volatile boolean sKindDecided = false;

    // Active inside-window turn formatting context so smooth ticks update number, bar, HUD, and lane box together
    private static volatile boolean sSmoothTurnActive = false;
    private static volatile int sSmoothInputScale = 0;
    private static volatile int sSmoothDistErr = 0;
    private static volatile int sSmoothCombi = 0;
    private static volatile float sSmoothLastDist = -1.0f;
    private static volatile int sSmoothLastScale = -1;
    private static volatile int sSmoothLastBar = -1;

    // Test time hook
    private static volatile Long sMockNow = null;

    private static volatile int sCurrentEvent = -1;
    private static volatile int sCurrentSide = -1;
    private static volatile int sCurrentAngle = -1;
    private static volatile int sCurrentTurnNumber = -1;
    private static volatile int sMeters = -1;
    private static volatile int sDisplayDist = -1;
    private static volatile int sDisplayUnit = -1;

    // Output registers for updateTBTInfo
    private static volatile int sOutDisplayType = 65;
    private static volatile int sOutSideStreet = 65535;
    private static volatile float sOutDirection = 0.0f;
    private static volatile float sOutDistance = 0.0f;
    private static volatile int sOutScale = 0;
    private static volatile int sOutBar = 0;
    private static volatile int sOutBarErr = 0;
    private static volatile int sOutCombi = 0;
    /** Where sOutSideStreet came from (SIDE_FROM_*) on a code-13 frame of the car-style format; null otherwise. */
    private static volatile String sOutSideFrom = null;

    // The blue bar the cluster fills from the trap frame (0-100), and the car navigation's latest
    // trap frame, whose other fields (speed limit and the rest) are sent back unchanged with it
    private static volatile int sTrapBar = 0;
    // The current turn's bar empties over the freeway window, not the street one
    private static volatile boolean sBarFreeway = false;
    // Metres taken off Google's distance for the current turn, so it ends at the intersection's near side
    private static volatile int sNearSide = 0;
    private static volatile int[] sCarTrap = null;
    private static volatile long sCarTrapTime = 0;
    private static volatile long sCarTrapUp = 0;
    private static volatile int sLastTrapSent = -1;
    private static volatile long sLastTrapTime = 0;
    private static volatile boolean sTrapWaitLogged = false;

    // A frame not to send yet (why, and since when), set by formatTBT for sendTBT
    private static volatile String sHold = null;
    /**
     * The hold formatTBT decided for the frame it made last. sendTBT and isHeld go by it, so a
     * maneuver change on the callback thread between the two can't send a frame formatted as held.
     */
    private static volatile String sFrameHold = null;
    private static volatile long sHoldSince = 0;
    // Google raised the distance without a new maneuver yet: the next maneuver's distance came first
    private static volatile boolean sDistJump = false;
    // Speed from Google's reports, kept across maneuvers (m/s, -1 unknown), and latched window/freeway for current step
    private static volatile float sRecentSpeed = -1.0f;
    private static volatile int sLatchedWindow = 0;
    // The current turn's display is inside its window (formatTBT's last frame), for the exit margin
    private static volatile boolean sInWindow = false;
    private static volatile boolean sLatchedFreeway = false;
    /**
     * The current turn's display has started inside its window (a frame went to the 3D view or the
     * in-window card). Cleared with the maneuver (a new event, side or angle, a distance jump, the
     * end of guidance) and when the display leaves its window.
     */
    private static volatile boolean sWindowStarted = false;
    /**
     * The kind of maneuver and the side the 3D view started with (the app's, or what the car's map
     * made of them by then), for as long as sWindowStarted: one picture per turn. The map matching
     * the junction late, or losing it, doesn't make it another; a side it adds to a sideless one
     * does. -1: to be decided with the next frame (a reroute's turn can look like the old one's).
     */
    private static int sNearEvent = -1;
    private static int sNearPictureSide = 0;
    /**
     * The metres the bar empties over, latched when the display starts in its window: the distance
     * then (so the bar starts full), at most the normal span (the street or freeway window's) and at
     * least BAR_MIN_SPAN_METERS. 0 until a start: the fixed scale.
     */
    private static volatile int sBarSpanMeters = 0;
    /**
     * The maneuver the display follows, counted: one more for each new maneuver (a new event, side
     * or angle), distance jump and end of guidance, the same points that start the turn afresh.
     * LaneLogger takes one junction verdict per car junction and maneuver.
     */
    private static volatile int sManeuverGen = 0;

    // The phone's exact maneuver (the Car App Library's Maneuver.TYPE_*), from the navigation dump GPM
    // receives just before each maneuver callback; the bridge reduces it to an older event
    private static volatile int sRawType = -1, sRawExit = -1, sRawAngle = -1;
    private static volatile long sRawTime = Long.MIN_VALUE / 4;
    /** The maneuver the display follows (the bridge's event, or the exact one where it lost it), and the icon for it outside the window (0: GPM's). */
    private static volatile int sEffEvent = -1;
    private static volatile int sEffIcon = 0;
    /** The car's own flat card for it outside the window, where that differs from the projection icon (0: none); the HUD list keeps the icon. */
    private static volatile int sEffCard = 0;
    /** The phone's roundabout maneuver is a clockwise one (left-hand traffic), decided with sEffIcon. */
    private static volatile boolean sRoundaboutCw = false;
    /**
     * The phone sent the maneuver as a keep (KEEP_LEFT 3: 1, KEEP_RIGHT 4: 2; else 0): stay on that
     * side of the split. Decided with sEffEvent and kept up by each of the phone's steps while
     * the maneuver stays a slight turn, so a gap in its messages doesn't undo it.
     */
    private static volatile int sKeep = 0;
    /**
     * The step's own lanes for the side roads: the SIDE bits of every way any of the maneuver
     * shown's lanes' arrows point (laneSideBit; 0: none). The phone's navigation dump (the step: its
     * maneuver type and its lanes) comes just before the maneuver callback, the distance after it.
     * A dump's lanes wait (sStepLanesNext, with the dump's maneuver type and time) for the first
     * maneuver callback the dump's maneuver fits (stepLanesFit: its event and side, within
     * RAW_FRESH_MS); a callback it doesn't fit leaves them waiting, a later dump replaces them. A
     * callback that changes the maneuver drops the lanes it had and takes the dump's at once: the
     * step is new. So does one whose distance came first, jumping up (sDistJump): that confirmed it.
     * Any other callback is the same step's or the next one alike (the same event, side and angle),
     * which only its distance tells apart, so the dump's lanes go with that distance
     * (sStepLanesAccepted): a frame made before it is still the maneuver shown, with its lanes. A
     * distance takes no lanes of its own, so the outgoing maneuver's distances between the next
     * step's dump and its callback keep theirs. A distance jumping up with no callback since the
     * last distance (sStepLanesTaken: none took a dump's lanes) is a step not described yet: the
     * lanes go until its callback. Two steps alike with a distance rising no more than
     * DIST_JUMP_METERS stay one maneuver: the second's dump replaces the lanes at its distance, lanes
     * or none, as every dump comes with a callback. The lane box takes the same dump (LaneLogger's
     * sLastStepLanes, the latest when the phone's lanes come, after the callback).
     */
    private static int sStepLanes = 0;
    private static int sStepLanesAccepted = 0;
    private static boolean sStepLanesHasAccepted = false;
    private static boolean sStepLanesTaken = false;
    private static int sStepLanesNext = 0;
    private static int sStepLanesNextType = -1;
    private static long sStepLanesNextTime = Long.MIN_VALUE / 4;
    private static boolean sStepLanesWaiting = false;
    /** When the maneuver shown began (a new callback, or a new maneuver's distance rise). */
    private static volatile long sManeuverTime = Long.MIN_VALUE / 4;

    // Cluster probe (debug.eg.tbt_probe): see probe()
    private static volatile boolean sGuidanceActive = false;
    private static volatile int sProbeCode = -1, sProbeAngle = 0, sProbeSide = -1, sProbeCombi = -1;
    private static volatile String sProbeValue = "";
    private static volatile Runnable sProbePoller = null;

    // Driver-assist map feed (ADASIS V2.3 decoded by navi and forwarded over CAR_LANES)
    private static final int MAX_ADAS_NODES = 64;
    private static final int ADAS_MERGE_METERS = 25;
    private static final long ADAS_FRESH_MS = 5000L;
    private static final long ADAS_EXPIRY_MS = 60000L;
    /**
     * A latched junction stays latched while the phone's distance is within this of it (or the
     * search tolerance, where that is wider): the phone's point sits a steady few tens of metres
     * off the car's junction, and a latch dropped at the edge of the search tolerance flips the picture.
     */
    private static final int ADAS_LATCH_TOL_M = 80;
    /**
     * A horizon reset stops the feed's positions for a second or two, and the first one after it
     * counts no metres, so the odometer misses what the car drove meanwhile. From the last packet
     * before a reset until the odometer next advances, the car's speed carries the junctions kept
     * across the reset along instead, for at most this long.
     */
    private static final long ADAS_RESET_GAP_MAX_MS = 3000L;
    /**
     * The phone's distance unchanged while the car covers more than this, over more than
     * ADAS_STALE_DIST_MS, is a coarse distance (rounded to large steps, or reported rarely).
     */
    private static final int ADAS_STALE_DIST_M = 60;
    private static final long ADAS_STALE_DIST_MS = 2500L;
    /** A drop in the phone's distance of at most this between reports is a fine step. */
    private static final int ADAS_FINE_STEP_M = 100;
    private static final class AdasNode {
        boolean active;
        int horizonGen;
        int place;
        long lastSeenMs;
        boolean hasCont;
        int contDeg, contGridDeg, contFrc, contFow, contLanes, contBit;
        int branchCount;
        int branchMask;
        int legMask;
        int crossCount, crossLeftCount, crossRightCount;
        int leftCount, leftFow, leftLanes, leftProb;
        int rightCount, rightFow, rightLanes, rightProb;
        int divergeSide;
        void reset() {
            active = false; horizonGen = 0; place = 0; lastSeenMs = 0;
            hasCont = false; contDeg = 0; contGridDeg = 0; contFrc = 0; contFow = 0; contLanes = 0; contBit = 0;
            branchCount = 0; branchMask = 0; legMask = 0;
            crossCount = 0; crossLeftCount = 0; crossRightCount = 0;
            leftCount = 0; leftFow = 0; leftLanes = 0; leftProb = 0;
            rightCount = 0; rightFow = 0; rightLanes = 0; rightProb = 0;
            divergeSide = 0;
        }
        boolean hasDivergeOnSide(int side) {
            return side == 1 ? leftCount > 0 : (side == 2 ? rightCount > 0 : false);
        }
        boolean hasCrossOnSide(int side) {
            return side == 1 ? crossLeftCount > 0 : (side == 2 ? crossRightCount > 0 : crossCount > 0);
        }
        int divergeFowForSide(int side) {
            return side == 1 ? leftFow : (side == 2 ? rightFow : 0);
        }
        int divergeLanesForSide(int side) {
            return side == 1 ? leftLanes : (side == 2 ? rightLanes : 0);
        }
    }
    private static final AdasNode[] sAdasNodes = new AdasNode[MAX_ADAS_NODES];
    static {
        for (int i = 0; i < MAX_ADAS_NODES; i++) sAdasNodes[i] = new AdasNode();
    }
    private static int sAdasOdo = 0;
    private static int sAdasHorizonGen = 0;
    private static long sAdasPosTime = Long.MIN_VALUE / 4;
    private static int sAdasMatchedManGen = Integer.MIN_VALUE;
    private static int sAdasMatchedHorizonGen = 0;
    private static int sAdasMatchedPlace = Integer.MIN_VALUE;
    /** A reset has come and the odometer hasn't advanced since: when that gap began, the time and metres carried so far, and the metres the kept junctions have moved. */
    private static boolean sAdasGapOpen = false;
    private static long sAdasGapStart = 0;
    private static long sAdasGapTime = 0;
    private static float sAdasGapM = 0.0f;
    private static int sAdasGapShift = 0;
    /** This guidance has shown a coarse phone distance; each maneuver then needs a fine step before a junction is searched for. */
    private static boolean sAdasCoarseSeen = false;
    /** The current maneuver's distance has changed from a value that wasn't stale. */
    private static boolean sAdasDistFine = false;
    /** The phone's distance as last reported has gone stale, and the car's odometer when it was first reported. */
    private static boolean sAdasDistStale = false;
    private static int sAdasDistOdo = 0;
    private static long sAdasDistTime = 0;
    /** The latched junction was fitted, or has fitted again, with the distance moving finely. */
    private static boolean sAdasLatchFine = false;
    private static volatile Boolean sAdasClusterOverrideForTest = null;

    // The last turn frame sent, to drop repeats
    private static int sLastType = Integer.MIN_VALUE, sLastSide, sLastDistErr, sLastCombi, sLastScale, sLastBar, sLastBarErr;
    private static float sLastDir, sLastDist;
    private static long sLastFrameTime;

    // The car's distance unit, read like the switches (at most every 2 s)
    private static volatile long sLastSettingsCheckTime = Long.MIN_VALUE / 4;
    private static volatile String sCarUnit = "";

    // Recalculating state
    private static volatile boolean sRecalculatingShown = false;
    private static volatile Runnable sRerouteRunnable = null;
    private static volatile Handler sHandler = null;

    private TurnFormat() {}

    /** A turn frame other than GPM's empty one (type 0) has gone to the cluster since GPM started. */
    private static volatile boolean sTurnShown;
    /** For this long after the head unit starts, an empty frame with nothing to clear isn't sent. */
    public static final long START_WINDOW_MS = 10 * 60 * 1000L;

    /**
     * Sends a frame to the cluster, except GPM's empty frame (type 0) in the first minutes after a
     * start when no turn has been shown: there it would only replace the car's own idle display with
     * an empty one, which the cluster draws as a loading ring until Android Auto resumes guidance.
     * After a turn has been shown, the empty frame is sent as before, to clear it. With ar_hud on, a
     * frame the same as the one sent less than a second before is left out too.
     */
    public static void sendTBT(NavigationCluster cluster, int displayType, int sideStreet, float direction, float distance,
            int distanceErr, int combiSideStreet, int scale, int bar, int barErr) {
        if (cluster != null) sCluster = cluster;
        boolean car = isArHudEnabled();
        if (displayType != 0) {
            sTurnShown = true;
        } else if (!sTurnShown && now() < START_WINDOW_MS) {
            LaneLogger.logSkippedEmptyFrame();
            return;
        }
        String hold = sFrameHold;
        if (hold != null && displayType != 0) {
            LaneLogger.logHeldFrame(hold, displayType, direction, distance, scale);
            return;
        }
        long n = now();
        boolean repeat = car && displayType == sLastType && sideStreet == sLastSide && direction == sLastDir && distance == sLastDist
                && distanceErr == sLastDistErr && combiSideStreet == sLastCombi && scale == sLastScale && bar == sLastBar
                && barErr == sLastBarErr && n - sLastFrameTime < 1000;
        if (!repeat) {
            sLastType = displayType; sLastSide = sideStreet; sLastDir = direction; sLastDist = distance; sLastDistErr = distanceErr;
            sLastCombi = combiSideStreet; sLastScale = scale; sLastBar = bar; sLastBarErr = barErr; sLastFrameTime = n;
            // Where its SIDE came from, for a frame as formatTBT made it (smooth ticks resend its SIDE)
            String sideFrom = sOutSideFrom;
            if (sideFrom != null && (displayType != sOutDisplayType || sideStreet != sOutSideStreet)) sideFrom = null;
            LaneLogger.logClusterTbtInfo(displayType, sideStreet, direction, distance, distanceErr, combiSideStreet, scale, bar, barErr, 0, sideFrom);
            if (sGuidanceActive && sProbeCode >= 0 && displayType == sProbeCode) {
                LaneLogger.logProbeFrame(displayType, Math.round(direction), sideStreet, combiSideStreet, distance, scale);
            }
            cluster.updateTBTInfo(displayType, sideStreet, direction, distance, distanceErr, combiSideStreet, scale, bar, barErr);
            LaneLogger.countSend(LaneLogger.SEND_TBT);
        }
        sendTrap(cluster, displayType == 0 ? 0 : sTrapBar, false);
    }

    /**
     * The blue bar, which the cluster fills from the trap frame, not the turn frame. Sent as the car
     * navigation's latest trap frame (speed limit, cameras and the rest unchanged) with only the bar
     * replaced; nothing is sent until one has arrived, so a speed limit is never blanked. Repeats are
     * dropped for 2 s. While the car-style format is off, a bar left on is cleared once.
     */
    public static void sendTrap(NavigationCluster cluster, int bar, boolean force) {
        try {
            if (cluster == null) return;
            NavigationCluster.NaviTbtTrapInfo info = null;
            int logBar = 0;
            String waitReason = null;
            synchronized (TurnFormat.class) {
                if (!isArHudEnabled()) {
                    if (sLastTrapSent <= 0) return;
                    bar = 0;
                }
                if (bar <= 0 && sLastTrapSent <= 0) return;
                int[] car = sCarTrap;
                if (car == null || car.length < 22 || (now() - sCarTrapTime > CAR_TRAP_FRESH_MS && (bar > 0 || sLastTrapSent <= 0))) {
                    if (!sTrapWaitLogged && bar > 0) {
                        sTrapWaitLogged = true;
                        waitReason = "no-car-trap";
                        logBar = bar;
                    }
                } else {
                    long n = now();
                    if (!force && bar == sLastTrapSent && n - sLastTrapTime < TRAP_REFRESH_MS) return;
                    sLastTrapSent = bar;
                    sLastTrapTime = n;
                    info = trapInfo(car, bar);
                    logBar = bar;
                }
            }
            if (waitReason != null) {
                LaneLogger.logClusterTrap(logBar, waitReason);
                return;
            }
            if (info != null) {
                cluster.updateTBTTrapInfoNew(info);
                LaneLogger.countSend(LaneLogger.SEND_TRAP);
                LaneLogger.logClusterTrap(logBar, force ? "car" : "sent");
            }
        } catch (Throwable t) {
            // Never throw
        }
    }

    /** The bar back to empty, at the end of guidance. */
    public static void clearTrap(NavigationCluster cluster) {
        NavigationCluster target;
        synchronized (TurnFormat.class) {
            sTrapBar = 0;
            target = cluster != null ? cluster : sCluster;
            if (sLastTrapSent <= 0) return;
            if (target == null) {
                sLastTrapSent = 0;
                return;
            }
        }
        sendTrap(target, 0, true);
    }

    private static void clearRouteState() {
        sLastType = Integer.MIN_VALUE;
        sStepRoad = null;
        sStepCue = null;
        sLineOut = null;
        sLineRoad = null;
        resetRoundabout();
        cancelSmooth();
        sRecalculatingShown = false;
        sMeters = -1;
        sCurrentEvent = -1;
        sCurrentTurnNumber = -1;
        sEffEvent = -1;
        sEffIcon = 0;
        sEffCard = 0;
        sRoundaboutCw = false;
        sKeep = 0;
        sRawType = -1;
        sRawExit = -1;
        sRawAngle = -1;
        sRawTime = Long.MIN_VALUE / 4;
        clearStepLanesLocked();
        sLatchedWindow = 0;
        sInWindow = false;
        sLatchedFreeway = false;
        sKindDecided = false;
        sAboveShownReports = 0;
        sWindowStarted = false;
        sBarSpanMeters = 0;
        sManeuverGen++;
        sBarFreeway = false;
        sNearSide = 0;
        sDistJump = false;
        sHold = null;
        sHoldSince = 0;
        sAdasMatchedManGen = Integer.MIN_VALUE;
        sAdasMatchedHorizonGen = 0;
        sAdasMatchedPlace = Integer.MIN_VALUE;
        sAdasCoarseSeen = false;
        sAdasDistFine = false;
        sAdasDistStale = false;
        clearReadingsLocked();
    }

    /** Disconnect / teardown: cancel timers, reset turn state, clear ADAS horizon and any bar left on the cluster. */
    public static synchronized void onDisconnect(NavigationCluster cluster) {
        try {
            if (sRerouteRunnable != null && sHandler != null) {
                sHandler.removeCallbacks(sRerouteRunnable);
            }
            if (sHandler != null) {
                sHandler.removeCallbacks(STOP_LINE_RELEASE_RUNNABLE);
            }
            sRerouteRunnable = null;
            sGuidanceActive = false;
            stopProbe();
            clearRouteState();
            clearAdasHorizonLocked();
            resetStopOrder();
            clearTrap(cluster);
        } catch (Throwable t) {
            // Never throw
        }
    }

    /** A trap frame from the car navigation (its int array), forwarded to GPM; it reset the bar, so ours goes back at once. */
    public static synchronized void onCarTrap(int[] a) {
        onCarTrap(a, 0);
    }

    public static synchronized void onCarTrap(int[] a, long up) {
        try {
            if (a == null || a.length < 22) return;
            if (up > 0 && up < sCarTrapUp) return;
            if (up > 0) sCarTrapUp = up;
            sCarTrap = a.clone();
            sCarTrapTime = now();
            sTrapWaitLogged = false;
            if (sLastTrapSent > 0 || sTrapBar > 0) sendTrap(sCluster, sTrapBar, true);
        } catch (Throwable t) {
            // Never throw
        }
    }

    /** How long a car trap frame stays usable: the car navigation repeats its latest every few seconds while a projected route runs. */
    public static final long CAR_TRAP_FRESH_MS = 20000;
    /** A bar value is resent at most this often when unchanged (the car navigation's own frames reset it). */
    public static final long TRAP_REFRESH_MS = 2000;

    /**
     * NaviTbtTrapInfo from the car navigation's trap array, as its own sender builds it: speeds sent as 15
     * are none (-1), the others are in tens; everything else is passed through. The bar is ours.
     */
    public static NavigationCluster.NaviTbtTrapInfo trapInfo(int[] a, int bar) {
        NavigationCluster.NaviTbtTrapInfo t = new NavigationCluster.NaviTbtTrapInfo();
        t.fixedSpeed = a[0] == 15 ? -1 : a[0] * 10;
        t.mobileSpeed = a[1] == 15 ? -1 : a[1] * 10;
        t.overSpeedAlarm = a[2];
        t.redlineSpeed = a[3] == 15 ? -1 : a[3] * 10;
        t.nonSpeed = a[4];
        t.warningZone = a[5];
        t.curveWarning = a[6];
        t.mergeWarning = a[7];
        t.speedLimit = a[8];
        t.busSpeed = a[9] == 15 ? -1 : a[9];
        t.speedLimitType = a[10];
        t.speedLimitUnit = a[11];
        t.speedInfoType = a[12];
        t.warningZone2 = a[13];
        t.warningZone3 = a[14];
        t.warningZone4 = a[15];
        t.displayTG = a[16];
        t.tollGate = a[17];
        t.tollGateCurrency = a[18];
        t.barGraphLevel = Math.max(0, Math.min(100, bar));
        t.displayCountry = a[20];
        t.cameraSafetyAlert = a[21];
        return t;
    }

    /** The car's last speed reading, m/s (-1: none), for AaState. */
    static float carSpeedMps() {
        return sCarSpeedMps;
    }

    /** When that reading came (uptime ms; 0: none), for AaState. */
    static long carSpeedTime() {
        return sCarSpeedTime;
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

    public static boolean isArHudEnabled() {
        long n = now();
        if (n - sLastArHudCheckTime > 2000) {
            sLastArHudCheckTime = n;
            sArHudFlagCache = LaneLogger.switchOn("ar_hud");
        }
        return sArHudFlagCache;
    }

    /** persist.eg.side_roads (SIDE_ROADS_*), read at most every 2 s like the other switches. */
    public static int sideRoads() {
        long n = now();
        if (n - sLastSideRoadsCheckTime > 2000 || n < sLastSideRoadsCheckTime) {
            sLastSideRoadsCheckTime = n;
            sSideRoadsCache = sideRoadsFor(LaneLogger.prop(SIDE_ROADS_PROP));
        }
        return sSideRoadsCache;
    }

    /** The switch's value as GPM reads it: off, lanes or both; anything else (unset too) is map. */
    public static int sideRoadsFor(String v) {
        if ("off".equals(v)) return SIDE_ROADS_OFF;
        if ("lanes".equals(v)) return SIDE_ROADS_LANES;
        if ("both".equals(v)) return SIDE_ROADS_BOTH;
        return SIDE_ROADS_MAP;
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

    /**
     * The phone's maneuver from the navigation dump (-1 where absent). Its step comes as its own
     * callback just before and just after each maneuver callback, so a new maneuver's may come after
     * it: in the maneuver's first moments (RAW_FRESH_MS) a keep to the side of a slight turn
     * shown makes it a keep (sKeep). Later steps don't: the next maneuver's comes before its
     * distance, while this one is still shown; and a keep's picture, once drawn, stays.
     */
    public static synchronized void onRawManeuver(int type, int exit, int angle) {
        sRawType = type;
        sRawExit = exit;
        sRawAngle = angle;
        sRawTime = now();
        int keep = sCurrentEvent == 3 && sEffEvent == 3 ? keepFor(type, sCurrentSide) : 0;
        if (keep != 0 && sKeep == 0 && now() - sManeuverTime <= RAW_FRESH_MS) {
            sKeep = keep;
        }
    }

    /**
     * The step's lanes from the navigation dump (each dump, with lanes or without): the SIDE bits
     * of every way they point (laneSideBit, all lanes, recommended or not), and the step's maneuver
     * type (-1 where absent). They wait for the callback of the maneuver they fit (see sStepLanes).
     */
    public static synchronized void onStepLanes(int sideBits, int rawType) {
        sStepLanesNext = sideBits;
        sStepLanesNextType = rawType;
        sStepLanesNextTime = now();
        sStepLanesWaiting = true;
    }

    /** No step lanes, taken or waiting. */
    private static void clearStepLanesLocked() {
        dropStepLanesLocked();
        sStepLanesNext = 0;
        sStepLanesNextType = -1;
        sStepLanesNextTime = Long.MIN_VALUE / 4;
        sStepLanesWaiting = false;
    }

    /** The lanes taken and accepted go (those waiting stay). */
    private static void dropStepLanesLocked() {
        sStepLanes = 0;
        sStepLanesAccepted = 0;
        sStepLanesHasAccepted = false;
        sStepLanesTaken = false;
    }

    /**
     * A maneuver callback (after its change, if any): the lanes waiting go with it when their
     * dump's maneuver fits it, at once for a new step (changed, or its distance came first: afterJump),
     * else with its distance (see sStepLanes).
     */
    private static void takeStepLanesLocked(int event, int side, boolean changed, boolean afterJump) {
        if (changed) dropStepLanesLocked();
        if (!sStepLanesWaiting) return;
        if (now() - sStepLanesNextTime > RAW_FRESH_MS) {
            sStepLanesWaiting = false;
            return;
        }
        if (!stepLanesFit(sStepLanesNextType, event, side)) return;
        sStepLanesWaiting = false;
        sStepLanesTaken = true;
        if (changed || afterJump) {
            sStepLanes = sStepLanesNext;
            sStepLanesHasAccepted = false;
        } else {
            sStepLanesAccepted = sStepLanesNext;
            sStepLanesHasAccepted = true;
        }
    }

    /**
     * Whether a dump's maneuver type is the callback's maneuver: the bridge's event for it (or a
     * slight turn, which the bridge's English override makes of others, as rawTypeFor), and its
     * side where the type has one.
     */
    static boolean stepLanesFit(int rawType, int event, int side) {
        if (rawType < 0 || (bridgeEvent(rawType) != event && event != 3)) return false;
        int typeSide = rawTypeSide(rawType);
        return typeSide == 0 || typeSide == side;
    }

    /**
     * The side of the phone's maneuver type: 1 left, 2 right (the left and right pairs from
     * KEEP_LEFT 3 to MERGE_RIGHT 28, odd left, and DESTINATION_LEFT 41, DESTINATION_RIGHT 42); else 0.
     */
    static int rawTypeSide(int rawType) {
        if (rawType >= 3 && rawType <= 28) return rawType % 2 == 1 ? 1 : 2;
        if (rawType == 41) return 1;
        if (rawType == 42) return 2;
        return 0;
    }

    /**
     * The SIDE bit for a way a lane's arrow points (the phone's lane shape): straight 0, slight
     * right 45, right 90, sharp right 135, sharp left 225, left 270, slight left 315 on the turn
     * view's grid; a U-turn (8, 9), or a shape not known, adds no road.
     */
    public static int laneSideBit(int shape) {
        switch (shape) {
            case 1: return sideBitForGridAngle(0);
            case 3: return sideBitForGridAngle(45);
            case 5: return sideBitForGridAngle(90);
            case 7: return sideBitForGridAngle(135);
            case 6: return sideBitForGridAngle(225);
            case 4: return sideBitForGridAngle(270);
            case 2: return sideBitForGridAngle(315);
            default: return 0;
        }
    }

    /**
     * The lanes' picture for a code-13 frame whose arrow points dir: the step's lanes (sStepLanes,
     * the maneuver shown's) when they give two roads or more and one of them is the arrow's own way
     * on the 22.5-degree grid (a lane pointing elsewhere would draw a road beside the arrow that the
     * junction lacks); else 0. The arrow stays the phone's.
     */
    private static int lanesSideLocked(float dir) {
        int lanes = sStepLanes;
        if (Integer.bitCount(lanes) < 2) return 0;
        return (lanes & sideBitForGridAngle(Math.round(dir))) != 0 ? lanes : 0;
    }

    /**
     * The switch applied to a code-13 frame's SIDE inside the window, over the car's map's
     * (sOutSideStreet and sOutSideFrom as formatFrame made them, the picture before the switch):
     * map keeps it; both takes the lanes' picture where there is one; off, and lanes without a
     * picture, draw no junction from the car's map: the slight turn's fixed picture (event 3 to a
     * side, as with no junction matched), else none. Only SIDE changes.
     */
    private static void applySideRoadsLocked(int event, int side, float dir) {
        int mode = sideRoads();
        if (mode == SIDE_ROADS_MAP) return;
        int lanes = mode == SIDE_ROADS_OFF ? 0 : lanesSideLocked(dir);
        if (lanes != 0) {
            sOutSideStreet = lanes;
            sOutSideFrom = SIDE_FROM_LANES;
        } else if (mode != SIDE_ROADS_BOTH) {
            if (event == 3 && (side == 1 || side == 2)) {
                sOutSideStreet = side == 2 ? SLIGHT_SIDE_STREET_RIGHT : SLIGHT_SIDE_STREET_LEFT;
                sOutSideFrom = SIDE_FROM_FIXED;
            } else {
                sOutSideStreet = 0;
                sOutSideFrom = SIDE_FROM_NONE;
            }
        }
    }

    /**
     * The keep for the phone's type and the side shown: 1 for its KEEP_LEFT (3) to the left, 2
     * for KEEP_RIGHT (4) to the right, else 0.
     */
    static int keepFor(int rawType, int side) {
        int k = rawType == 3 ? 1 : rawType == 4 ? 2 : 0;
        return k == side ? k : 0;
    }

    /**
     * The split drawn for the maneuver shown when it is the phone's keep: 1 left, 2 right, 0 none.
     * A keep always shows the fork with its side lit, whatever the car's map calls the junction:
     * drawn straight on it can't be told from going straight, and a bend reads as a turn.
     */
    private static int keepSplitLocked(int event, int side) {
        return event == 3 && sKeep == side ? sKeep : 0;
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

    /**
     * Where the bridge lost the maneuver: the event and outside-window icon to use instead.
     * {event, icon}; icon 0 keeps GPM's.
     */
    static int[] effective(int event, int side) {
        int t = rawTypeFor(event);
        boolean right = side == 2;
        switch (t) {
            case 21: case 22: // OFF_RAMP_SLIGHT_LEFT/RIGHT: an exit, not a slight turn
                return new int[]{8, exitCard(t == 22 ? 2 : 1)};
            case 23: case 24: // OFF_RAMP_NORMAL, made a slight turn by the English override
                return event == 3 ? new int[]{8, exitCard(t == 24 ? 2 : 1)} : new int[]{event, 0};
            case 25: case 26: // FORK, made a slight turn by the English override
                return event == 3 ? new int[]{9, t == 26 ? 173 : 174} : new int[]{event, 0};
            case 13: case 14: // ON_RAMP_SLIGHT_LEFT/RIGHT: a ramp, not a slight turn
                return new int[]{7, t == 14 ? 173 : 174};
            default:
                return new int[]{event, 0};
        }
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
     * The flat card the car's own navigation sends for a maneuver (by the event the display
     * follows, its side and the phone's exact type, -1 if none) outside the window, where GPM's
     * projection icon is another picture; 0 keeps the icon. From the head unit's table of its own
     * icons to cluster codes: a freeway exit is exitCard's (164 right or 165 left where the unit
     * takes them, else GPM's 81/82, the overpass side-road pictures); a Y fork is 144 (take the right branch) or 145
     * (left), where GPM sends its ramp-or-fork 173/174; the phone's keep right or left is 147 or
     * 149 (bear that way, the other road straight on), where GPM sends its slight-turn 66/71. A
     * slight turn keeps 66/71. An on-ramp keeps GPM's 173/174 (a ramp to that side): this
     * cluster draws the car's freeway entrance cards 161/162 as a loading ring only.
     */
    static int card(int event, int side, int rawType) {
        boolean right = side == 2, left = side == 1;
        switch (event) {
            case 8: // OFF_RAMP
                return right || left ? exitCard(side) : 0;
            case 9: // FORK
                return right ? 144 : left ? 145 : 0;
            case 3: // SLIGHT_TURN: only the phone's KEEP_RIGHT (4) and KEEP_LEFT (3)
                return rawType == 4 ? 147 : rawType == 3 ? 149 : 0;
            default:
                return 0;
        }
    }

    /**
     * The probe's switch: "CODE", "CODE:ANGLE" (degrees), "CODE:ANGLE:SIDE" or
     * "CODE:ANGLE:SIDE:COMBI"; empty or unset is off. Not persist: a restart clears it.
     */
    public static final String PROBE_PROP = "debug.eg.tbt_probe";
    /** What GPM made of the switch, for the host to read back: the value as parsed, "off" for one it refused, empty when unset. */
    public static final String PROBE_SEEN_PROP = "debug.eg.tbt_probe_seen";
    /** While guidance is active the probe's switch is read this often, and a change re-sends the frame. */
    public static final long PROBE_POLL_MS = 500;

    /**
     * {code, angle, side, combi} for a probe value, or null (off). code 0-255; angle in degrees
     * (taken mod 360; 0 when absent); side the side-street bits 0-65535 (-1 when absent: the
     * usual side street for the code); combi the combined side street 0-4, which the cluster
     * service takes (-1 when absent: the frame's own). Anything else is off.
     */
    public static int[] parseProbe(String v) {
        try {
            if (v == null) return null;
            v = v.trim();
            if (v.length() == 0) return null;
            String[] f = v.split(":", -1);
            if (f.length > 4) return null;
            int[] p = {Integer.parseInt(f[0].trim()), 0, -1, -1};
            if (f.length > 1) p[1] = Integer.parseInt(f[1].trim());
            if (f.length > 2) p[2] = Integer.parseInt(f[2].trim());
            if (f.length > 3) p[3] = Integer.parseInt(f[3].trim());
            if (p[0] < 0 || p[0] > 255) return null;
            if (f.length > 2 && (p[2] < 0 || p[2] > 65535)) return null;
            if (f.length > 3 && (p[3] < 0 || p[3] > 4)) return null;
            p[1] = ((p[1] % 360) + 360) % 360;
            return p;
        } catch (Throwable t) {
            return null;
        }
    }

    /** A parsed probe value written back: "CODE:ANGLE", then ":SIDE" and ":COMBI" when given. */
    public static String probeText(int[] p) {
        StringBuilder b = new StringBuilder().append(p[0]).append(':').append(p[1]);
        if (p[2] >= 0) b.append(':').append(p[2]);
        if (p[2] >= 0 && p[3] >= 0) b.append(':').append(p[3]);
        return b.toString();
    }

    /**
     * The cluster probe, for filming what the cluster and HUD draw for each code while parked:
     * while guidance is active and debug.eg.tbt_probe holds a code, every turn frame and the HUD
     * list's current row carry exactly that code (and angle, and side streets when given), at the
     * real distance, whatever the window. Unset or empty, nothing changes. The switch is read
     * every PROBE_POLL_MS on the cluster handler; a change is written back to
     * PROBE_SEEN_PROP and asks GPM to re-send its last frame (the handler's message 3, as after a
     * reroute), so it shows within a second without a new phone event. While the car is known to
     * be moving (its speed above 0) the probes read as unset, so they never stand in for a real
     * arrow, lane or name on the road; stopped again, they come back at the next read. The name
     * probe (NameProbe) is read here too.
     */
    static synchronized void probe(Handler handler, Runnable poller) {
        try {
            if (poller != sProbePoller || !sGuidanceActive) return;
            LaneLogger.laneProbe();
            boolean names = NameProbe.poll();
            String v = probesHeld() ? "" : LaneLogger.prop(PROBE_PROP);
            if (!v.equals(sProbeValue)) {
                sProbeValue = v;
                int[] p = parseProbe(v);
                sProbeCode = p != null ? p[0] : -1;
                sProbeAngle = p != null ? p[1] : 0;
                sProbeSide = p != null ? p[2] : -1;
                sProbeCombi = p != null ? p[3] : -1;
                LaneLogger.logProbe(v, sProbeCode, sProbeAngle, sProbeSide, sProbeCombi);
                LaneLogger.setProp(PROBE_SEEN_PROP, p != null ? probeText(p) : v.length() == 0 ? "" : "off");
                Message m = Message.obtain();
                m.what = 3;
                handler.sendMessage(m);
            } else if (names) {
                // The HUD list carries the road name: the frame again, as for the cluster probe
                Message m = Message.obtain();
                m.what = 3;
                handler.sendMessage(m);
            }
            handler.postDelayed(poller, PROBE_POLL_MS);
        } catch (Throwable t) {
            // Never throw
        }
    }

    /** The probes are held while the car is known to be moving. */
    static boolean probesHeld() {
        return sCarSpeedMps > 0.0f;
    }

    private static synchronized void startProbe(final Handler handler) {
        if (sProbePoller != null) return;
        Runnable r = new Runnable() {
            @Override
            public void run() {
                probe(handler, this);
            }
        };
        sProbePoller = r;
        handler.post(r);
    }

    private static synchronized void stopProbe() {
        Runnable r = sProbePoller;
        sProbePoller = null;
        try {
            if (r != null && sHandler != null) sHandler.removeCallbacks(r);
        } catch (Throwable t) {
            // Never throw
        }
        LaneLogger.stopLaneProbe();
        NameProbe.stop();
        sProbeValue = "";
        sProbeCode = -1;
        sProbeAngle = 0;
        sProbeSide = -1;
        sProbeCombi = -1;
    }

    /** Forks, merges and lane changes always use the car's own arrows with the car-style format. */
    public static boolean isArForksEnabled() {
        return isArHudEnabled();
    }

    /** The driver-assist junction feed in the turn view: with ar_hud. */
    public static boolean isAdasClusterEnabled() {
        Boolean ov = sAdasClusterOverrideForTest;
        if (ov != null) return ov.booleanValue();
        return isArHudEnabled();
    }

    /** For tests: whether the maneuver is latched to a car junction. */
    public static synchronized boolean adasLatchedForTest() {
        return sAdasMatchedManGen == sManeuverGen && sAdasMatchedPlace != Integer.MIN_VALUE;
    }

    /** For tests: the latched junction's distance ahead by the car's odometer (Integer.MIN_VALUE: none). */
    public static synchronized int adasLatchedAheadForTest() {
        return adasLatchedForTest() ? sAdasMatchedPlace - sAdasOdo : Integer.MIN_VALUE;
    }

    private static void clearAdasHorizonLocked() {
        sAdasOdo = 0;
        sAdasPosTime = Long.MIN_VALUE / 4;
        sAdasMatchedManGen = Integer.MIN_VALUE;
        sAdasMatchedHorizonGen = 0;
        sAdasMatchedPlace = Integer.MIN_VALUE;
        sAdasGapOpen = false;
        for (int i = 0; i < MAX_ADAS_NODES; i++) sAdasNodes[i].reset();
    }

    /** The junctions kept from before a reset, and a latch on one, m metres nearer. */
    private static void shiftKeptAdasNodesLocked(int m) {
        if (m == 0) return;
        for (int i = 0; i < MAX_ADAS_NODES; i++) {
            AdasNode n = sAdasNodes[i];
            if (n.active && n.horizonGen != sAdasHorizonGen) n.place -= m;
        }
        if (sAdasMatchedPlace != Integer.MIN_VALUE && sAdasMatchedHorizonGen != sAdasHorizonGen) sAdasMatchedPlace -= m;
    }

    /** While a reset's gap is open: the metres at the car's speed since they were last taken, onto the kept junctions. */
    private static void bridgeAdasGapLocked(long nowMs) {
        if (!sAdasGapOpen) return;
        long end = Math.min(nowMs, sAdasGapStart + ADAS_RESET_GAP_MAX_MS);
        if (end <= sAdasGapTime) return;
        float v = effectiveSpeedMps(nowMs);
        if (v > 0.0f) sAdasGapM += v * (end - sAdasGapTime) / 1000.0f;
        sAdasGapTime = end;
        int shift = Math.round(sAdasGapM);
        shiftKeptAdasNodesLocked(shift - sAdasGapShift);
        sAdasGapShift = shift;
    }

    /** The odometer advances again: the metres it counted itself are taken back off the gap's. */
    private static void closeAdasGapLocked(int counted, long nowMs) {
        if (!sAdasGapOpen) return;
        bridgeAdasGapLocked(nowMs);
        shiftKeptAdasNodesLocked(Math.max(0, sAdasGapShift - counted) - sAdasGapShift);
        sAdasGapOpen = false;
    }

    /** Clockwise degrees (0..359) to nearest 22.5-degree cluster grid; non-zero branches avoid collapsing to 0. */
    public static int snapGrid225(int degCw, boolean isBranch) {
        int d = ((degCw % 360) + 360) % 360;
        int g = roundaboutExitDir(d);
        if (isBranch && g == 0 && d != 0) {
            return d <= 180 ? 22 : 338;
        }
        return g;
    }

    /** Cluster SIDE bit for a 22.5-degree grid direction from ROUNDABOUT_EXIT_DIRS (0 if 180). */
    public static int sideBitForGridAngle(int gridDeg) {
        int d = roundaboutExitDir(gridDeg);
        for (int i = 0; i < ROUNDABOUT_EXIT_DIRS.length; i++) {
            if (ROUNDABOUT_EXIT_DIRS[i] == d) {
                if (i == 0) return 1;
                if (i <= 7) return 1 << i;
                if (i == 8) return 0; // 180 draws nothing
                return 1 << (i - 1);
            }
        }
        return 0;
    }

    public static synchronized void onAdasPacket(int[] adas) {
        onAdasPacket(adas, now());
    }

    public static synchronized void onAdasPacket(int[] adas, long nowMs) {
        if (adas == null || adas.length < 7) return;
        int odo = adas[0];
        int gen = adas[5];
        int count = adas[6];
        if (gen <= 0 || sAdasHorizonGen <= 0 || odo < sAdasOdo
                || (sAdasPosTime > 0 && nowMs - sAdasPosTime > ADAS_EXPIRY_MS)) {
            clearAdasHorizonLocked();
            sAdasHorizonGen = gen;
        }
        if (odo > sAdasOdo) closeAdasGapLocked(odo - sAdasOdo, nowMs);
        if (gen != sAdasHorizonGen) {
            // Preserve the actively latched node across a continuous-odometer horizon reset
            // so the cluster does not blink mid-approach while the engine rebuilds stubs.
            for (int i = 0; i < MAX_ADAS_NODES; i++) {
                AdasNode n = sAdasNodes[i];
                boolean keepLatched = sAdasMatchedManGen == sManeuverGen
                        && sAdasMatchedHorizonGen > 0
                        && sAdasMatchedPlace != Integer.MIN_VALUE
                        && n.active && n.branchCount > 0 && n.horizonGen == sAdasMatchedHorizonGen
                        && Math.abs(n.place - sAdasMatchedPlace) <= ADAS_MERGE_METERS;
                if (!keepLatched) n.reset();
            }
            sAdasHorizonGen = gen;
            if (!sAdasGapOpen && sAdasPosTime > 0) {
                sAdasGapOpen = true;
                sAdasGapStart = odo > sAdasOdo ? nowMs : sAdasPosTime;
                sAdasGapTime = sAdasGapStart;
                sAdasGapM = 0.0f;
                sAdasGapShift = 0;
            }
        }
        // The first position of a feed, or of a new odometer: how far the car has come since the
        // phone's last distance starts here
        if (sAdasPosTime <= 0) sAdasDistOdo = odo;
        sAdasOdo = odo;
        sAdasPosTime = nowMs;
        // Prune nodes well behind the vehicle
        for (int i = 0; i < MAX_ADAS_NODES; i++) {
            AdasNode n = sAdasNodes[i];
            if (n.active && n.place < odo - 40) n.reset();
        }
        if (adas.length < 7 + count * 7) count = (adas.length - 7) / 7;
        for (int s = 0; s < count; s++) {
            int b = 7 + s * 7;
            int place = adas[b];
            int subPath = adas[b + 2];
            int relProb = adas[b + 3];
            int angByte = adas[b + 4] & 0xff;
            int frc = (adas[b + 5] >> 4) & 0x0f;
            int fow = adas[b + 5] & 0x0f;
            int lanes = adas[b + 6];
            if (subPath != 8 && relProb == 0) continue; // joining/merging behind
            int degCw = Math.round(angByte * 360.0f / 256.0f) % 360;
            int grid = snapGrid225(degCw, subPath != 8);
            int bit = sideBitForGridAngle(grid);
            if (subPath != 8 && (bit == 0 || bit == 1)) continue; // 0 deg or ~180 deg behind draws nothing

            int slot = -1;
            int bestDist = ADAS_MERGE_METERS + 1;
            for (int i = 0; i < MAX_ADAS_NODES; i++) {
                AdasNode cand = sAdasNodes[i];
                if (!cand.active || cand.horizonGen != gen) continue;
                int dist = Math.abs(cand.place - place);
                if (dist < bestDist) {
                    bestDist = dist;
                    slot = i;
                }
            }
            if (slot < 0) {
                int oldest = -1;
                for (int i = 0; i < MAX_ADAS_NODES; i++) {
                    if (!sAdasNodes[i].active) { slot = i; break; }
                    if (sAdasNodes[i].horizonGen != gen
                            && sAdasMatchedManGen == sManeuverGen
                            && sAdasMatchedPlace != Integer.MIN_VALUE
                            && Math.abs(sAdasNodes[i].place - sAdasMatchedPlace) <= ADAS_MERGE_METERS) {
                        continue;
                    }
                    if (oldest < 0 || sAdasNodes[i].lastSeenMs < sAdasNodes[oldest].lastSeenMs) oldest = i;
                }
                if (slot < 0) slot = oldest >= 0 ? oldest : 0;
                sAdasNodes[slot].reset();
                sAdasNodes[slot].active = true;
                sAdasNodes[slot].horizonGen = gen;
                sAdasNodes[slot].place = place;
            }
            AdasNode node = sAdasNodes[slot];
            node.lastSeenMs = nowMs;
            if (subPath == 8) {
                node.place = place;
                node.hasCont = true;
                node.contDeg = degCw;
                node.contGridDeg = grid;
                node.contFrc = frc;
                node.contFow = fow;
                node.contLanes = lanes;
                node.contBit = bit;
            } else {
                if ((node.branchMask & bit) == 0) {
                    node.branchCount++;
                    node.branchMask |= bit;
                }
                if (degCw > 0 && degCw <= 60) {
                    node.rightCount++;
                    if (relProb >= node.rightProb) {
                        node.rightProb = relProb;
                        node.rightFow = fow;
                        node.rightLanes = lanes;
                    }
                } else if (degCw >= 300 && degCw < 360) {
                    node.leftCount++;
                    if (relProb >= node.leftProb) {
                        node.leftProb = relProb;
                        node.leftFow = fow;
                        node.leftLanes = lanes;
                    }
                } else {
                    node.crossCount++;
                    if (degCw > 60 && degCw < 180) {
                        node.crossRightCount++;
                    } else if (degCw > 180 && degCw < 300) {
                        node.crossLeftCount++;
                    }
                }
                if (node.crossCount == 0 && node.rightCount > 0 && node.leftCount == 0) {
                    node.divergeSide = 2;
                } else if (node.crossCount == 0 && node.leftCount > 0 && node.rightCount == 0) {
                    node.divergeSide = 1;
                } else {
                    node.divergeSide = 0;
                }
            }
            node.legMask = node.contBit | node.branchMask;
        }
    }

    private static AdasNode matchAdasNodeLocked(int googleM, int manGen, int baseEvent) {
        if (!isAdasClusterEnabled() || googleM < 0 || sAdasPosTime <= 0 || now() - sAdasPosTime > ADAS_FRESH_MS) {
            return null;
        }
        bridgeAdasGapLocked(now());
        int tol = Math.max(40, Math.round(0.05f * googleM));
        int latchTol = Math.max(tol, ADAS_LATCH_TOL_M);
        if (sAdasMatchedManGen == manGen && sAdasMatchedPlace != Integer.MIN_VALUE) {
            AdasNode fallback = null;
            for (int i = 0; i < MAX_ADAS_NODES; i++) {
                AdasNode n = sAdasNodes[i];
                if (!n.active || n.branchCount == 0 || Math.abs(n.place - sAdasMatchedPlace) > ADAS_MERGE_METERS) {
                    continue;
                }
                if (n.horizonGen == sAdasHorizonGen) {
                    int ahead = n.place - sAdasOdo;
                    if (ahead >= -40 && Math.abs(ahead - googleM) <= latchTol) {
                        sAdasMatchedPlace = n.place;
                        sAdasMatchedHorizonGen = sAdasHorizonGen;
                        if (sAdasDistFine && Math.abs(ahead - googleM) <= tol) sAdasLatchFine = true;
                        return n;
                    }
                } else if (n.horizonGen == sAdasMatchedHorizonGen && fallback == null) {
                    fallback = n;
                }
            }
            if (fallback != null) {
                int ahead = fallback.place - sAdasOdo;
                if (ahead >= -40 && Math.abs(ahead - googleM) <= latchTol) {
                    sAdasMatchedPlace = fallback.place;
                    return fallback;
                }
            }
            sAdasMatchedManGen = Integer.MIN_VALUE;
            sAdasMatchedHorizonGen = 0;
            sAdasMatchedPlace = Integer.MIN_VALUE;
        }
        if (baseEvent == 14 && googleM == 0) {
            return null;
        }
        if (sAdasCoarseSeen && !sAdasDistFine) {
            return null;
        }
        int fitSlot = -1;
        int fitCount = 0;
        for (int i = 0; i < MAX_ADAS_NODES; i++) {
            AdasNode n = sAdasNodes[i];
            if (!n.active || n.branchCount == 0 || n.horizonGen != sAdasHorizonGen) continue;
            int ahead = n.place - sAdasOdo;
            if (ahead < -25) continue;
            if (Math.abs(ahead - googleM) <= tol) {
                fitSlot = i;
                fitCount++;
            }
        }
        if (fitCount == 1 && fitSlot >= 0) {
            sAdasLatchFine = sAdasDistFine;
            sAdasMatchedManGen = manGen;
            sAdasMatchedHorizonGen = sAdasHorizonGen;
            sAdasMatchedPlace = sAdasNodes[fitSlot].place;
            return sAdasNodes[fitSlot];
        }
        return null;
    }

    private static int adasEffectiveEvent(int event, int side, AdasNode node, boolean baseInside, boolean baseFreeway) {
        if (node == null || !node.hasDivergeOnSide(side)) return event;
        int fow = node.divergeFowForSide(side);
        int dLanes = node.divergeLanesForSide(side);
        if (event == 8 || event == 9 || (event == 3 && baseInside && (baseFreeway || node.contFrc == 1))) {
            if (fow == 5) return 8;
            if (fow == 3 || (fow == 1 && dLanes >= 2 && node.contLanes >= 2)) return 9;
        }
        return event;
    }

    private static int adasEffectiveSide(int event, int side, AdasNode node) {
        if (side == 1 || side == 2) return side;
        if (node != null && node.divergeSide > 0 && (event == 8 || event == 9)) {
            return node.divergeSide;
        }
        return side;
    }

    /** The car's distance unit (eg.car.dist_unit). */
    private static void readSettings() {
        long n = now();
        if (n - sLastSettingsCheckTime <= 2000) return;
        sLastSettingsCheckTime = n;
        String u = LaneLogger.prop("eg.car.dist_unit");
        sCarUnit = u == null ? "" : u;
    }

    /** GPM's cluster handler (from the first status), or null: LaneLogger sends lanes and the lane box on it. */
    static Handler clusterHandler() {
        return sHandler;
    }

    /** Imperial distances: the car's own unit when it's known, else Google's (scale 2 mi, 3 ft, 4 yd). */
    public static boolean imperial(int googleScale) {
        readSettings();
        if ("mi".equals(sCarUnit)) return true;
        if ("km".equals(sCarUnit)) return false;
        return googleScale == 2 || googleScale == 3 || googleScale == 4;
    }

    /** With ar_hud: the 3D view's distance and bar counted down between the phone's updates. */
    public static boolean isArSmoothEnabled() {
        if (!isArHudEnabled()) {
            return false;
        }
        Boolean ov = sArSmoothForTest;
        return ov == null || ov.booleanValue();
    }

    // The trip's stops, from the phone's list of destinations (the navigation state dump): which
    // stop on the way the next one is, 1 the first. The car's own navigation numbers its stops on
    // the way, and the cluster draws a "1" flag (115-117) and a "2" flag (118-120). It moves on
    // only on evidence: the list lost its first entry (one with an address) and is otherwise the
    // same. Any other change (a new list, stops reordered or added), the end of guidance and a
    // new session start again at 1, GPM's own flag. A long list can arrive cut (its first entries
    // only): then only the entries both lists have are compared.
    private static int[] sStopKeys = null;
    private static boolean sStopCut = false;
    private static int sStopOrder = 1;
    private static int sStopLogs = 0;

    /** The whole list of destinations' keys (address hashes, 0 none), next first. */
    public static void onDestinationKeys(int[] keys) {
        onDestinationKeys(keys, false);
    }

    /**
     * The destinations' keys (address hashes, 0 none), next first; cut: only the list's first
     * entries. An empty list changes nothing.
     */
    public static synchronized void onDestinationKeys(int[] keys, boolean cut) {
        if (keys == null || keys.length == 0) return;
        int[] was = sStopKeys;
        String how;
        if (was == null) {
            sStopOrder = 1;
            how = "start";
        } else if (follows(keys, cut, 0, was, sStopCut)) {
            // the same list: keep the fuller one
            if (!cut || (sStopCut && keys.length > was.length)) {
                sStopKeys = keys.clone();
                sStopCut = cut;
            }
            return;
        } else if (was[0] != 0 && keys[0] != 0 && was.length >= 2 && follows(keys, cut, 1, was, sStopCut)) {
            sStopOrder++;
            how = "passed";
        } else {
            sStopOrder = 1;
            how = "new";
        }
        sStopKeys = keys.clone();
        sStopCut = cut;
        logStopOrder(keys.length, how);
    }

    /**
     * keys is was from its entry at, as far as both are known: the entries both have are the same,
     * and their lengths agree with what each one's cut leaves out.
     */
    private static boolean follows(int[] keys, boolean keysCut, int at, int[] was, boolean wasCut) {
        int rest = was.length - at;
        if (!keysCut && !wasCut && keys.length != rest) return false;
        if (!keysCut && wasCut && keys.length < rest) return false;
        if (keysCut && !wasCut && keys.length > rest) return false;
        int n = Math.min(keys.length, rest);
        if (n < 1) return false;
        for (int i = 0; i < n; i++) {
            if (keys[i] != was[i + at]) return false;
        }
        return true;
    }

    private static void logStopOrder(int destinations, String how) {
        sStopLogs++;
        LaneLogger.logStopOrder(destinations, sStopOrder, how);
    }

    /** Guidance ended: the next list starts again at 1 (said when there was one). */
    private static synchronized void endStopOrder() {
        int[] was = sStopKeys;
        resetStopOrder();
        if (was != null) logStopOrder(was.length, "ended");
    }

    /** The stop on the way the next one is (1 the first). */
    public static synchronized int stopOrder() {
        return sStopOrder;
    }

    /** How many stop-order lines have been logged (tests). */
    public static synchronized int stopLogsForTest() {
        return sStopLogs;
    }

    public static synchronized void resetStopOrder() {
        sStopKeys = null;
        sStopCut = false;
        sStopOrder = 1;
    }

    /**
     * GPM's flag for a stop on the way (115 centre, 116 right, 117 left: "1") as the trip's second
     * stop's "2" flag (118, 119, 120) when that is the stop and the car-style format (ar_hud) is on;
     * any other type unchanged.
     */
    public static int stopFlag(int type) {
        try {
            if (type >= 115 && type <= 117 && stopOrder() == 2 && isArHudEnabled()) return type + 3;
        } catch (Throwable t) {
            // keep GPM's flag
        }
        return type;
    }

    /**
     * Clear remembered roundabout state on non-roundabout events, guidance release, or disconnect.
     */
    public static synchronized void resetRoundabout() {
        sRememberedRoundaboutIcon = 0;
        sRememberedRoundaboutDir = 0;
        sRememberedRoundaboutExit = -1;
        sLastRoundaboutDir = 0;
        sRememberedRoundaboutExitDir = -1;
        sLastRoundaboutExitDir = -1;
    }

    /**
     * Cancels any pending smooth distance tick runnable and resets pacing state.
     */
    public static synchronized void cancelSmooth() {
        try {
            if (sSmoothRunnable != null && sHandler != null) {
                sHandler.removeCallbacks(sSmoothRunnable);
            }
            if (sHandler != null) {
                sHandler.removeCallbacks(STOP_LINE_RELEASE_RUNNABLE);
            }
        } catch (Throwable t) {}
        sSmoothRunnable = null;
        sCurrentPace = -1.0f;
        sLastGoogleMeters = -1;
        sLastGoogleTime = 0;
        sLastSentEstimatedMeters = -1;
        sEstMetersFloat = -1.0f;
        sEstLastTickTime = 0;
        sZeroLatched = false;
        sSmoothTurnActive = false;
        sSmoothInputScale = 0;
        sSmoothDistErr = 0;
        sSmoothCombi = 0;
        sSmoothLastDist = -1.0f;
        sSmoothLastScale = -1;
        sSmoothLastBar = -1;
    }

    private static File speedUnitDir() {
        File d = sSpeedUnitDirForTest;
        return d != null ? d : LaneLogger.appEvergreenDir();
    }

    private static synchronized void ensureSpeedUnitLoaded() {
        if (sSpeedUnitLoaded) return;
        sSpeedUnitLoaded = true;
        if (sCarSpeedUnitOk) return;
        BufferedReader reader = null;
        try {
            File dir = speedUnitDir();
            if (dir == null) return;
            File f = new File(dir, SPEED_UNIT_FILE);
            if (!f.isFile()) return;
            reader = new BufferedReader(new FileReader(f));
            String line = reader.readLine();
            if (line != null && "kmh".equals(line.trim())) {
                sCarSpeedUnitOk = true;
            }
        } catch (Throwable t) {
            // Never throw
        } finally {
            if (reader != null) {
                try { reader.close(); } catch (Throwable t) {}
            }
        }
    }

    private static void saveCarSpeedUnitOk() {
        File tmp = null;
        FileOutputStream out = null;
        try {
            File dir = speedUnitDir();
            if (dir == null) return;
            if (!dir.isDirectory() && !dir.mkdirs()) return;
            dir.setReadable(false, false);
            dir.setWritable(false, false);
            dir.setExecutable(false, false);
            dir.setReadable(true, true);
            dir.setWritable(true, true);
            dir.setExecutable(true, true);
            tmp = new File(dir, SPEED_UNIT_FILE + ".tmp");
            out = new FileOutputStream(tmp);
            out.write("kmh\n".getBytes("UTF-8"));
            out.close();
            out = null;
            tmp.setReadable(false, false);
            tmp.setWritable(false, false);
            tmp.setReadable(true, true);
            tmp.setWritable(true, true);
            if (!tmp.renameTo(new File(dir, SPEED_UNIT_FILE))) {
                tmp.delete();
            }
            tmp = null;
        } catch (Throwable t) {
            // Never throw
        } finally {
            if (out != null) {
                try { out.close(); } catch (Throwable t) {}
            }
            if (tmp != null) {
                try { tmp.delete(); } catch (Throwable t) {}
            }
        }
    }

    /** One nav report pair into the distance check of a trusted unit (see REVOKE_SPAN_M). */
    private static void checkUnitOverDistance(int deltaM, long deltaMs, long n) {
        if (!sCarSpeedUnitOk || deltaM < 0 || deltaMs > REVOKE_PAIR_MAX_MS || sCarSpeedTime <= 0
                || n - sCarSpeedTime > CAR_SPEED_FRESH_MS || sCarSpeedMps < 2.0f) {
            sRevokeNavM = 0; sRevokeCarM = 0;
            return;
        }
        sRevokeNavM += deltaM;
        sRevokeCarM += sCarSpeedMps * deltaMs / 1000.0f;
        if (sRevokeNavM < REVOKE_SPAN_M) return;
        float ratio = sRevokeCarM / sRevokeNavM;
        sRevokeNavM = 0; sRevokeCarM = 0;
        int window = (1 << REVOKE_SPANS) - 1;
        sRevokeHigh = ((sRevokeHigh << 1) | (ratio > 1.30f ? 1 : 0)) & window;
        sRevokeLow = ((sRevokeLow << 1) | (ratio < 0.70f ? 1 : 0)) & window;
        if (sRevokeSpanCount < REVOKE_SPANS) sRevokeSpanCount++;
        if (sRevokeSpanCount >= REVOKE_SPANS
                && (Integer.bitCount(sRevokeHigh) >= REVOKE_SAME_SIDE || Integer.bitCount(sRevokeLow) >= REVOKE_SAME_SIDE)) {
            sCarSpeedUnitOk = false;
            sCarSpeedHistory = 0;
            sCarSpeedHistoryCount = 0;
            sRevokeHigh = 0; sRevokeLow = 0; sRevokeSpanCount = 0;
            deleteCarSpeedUnitFile();
        }
    }

    private static void deleteCarSpeedUnitFile() {
        try {
            File dir = speedUnitDir();
            if (dir != null) new File(dir, SPEED_UNIT_FILE).delete();
        } catch (Throwable t) {
            // Never throw
        }
    }

    /** Car speed from GPM's VehicleInfoListener (km/h per SensorSource.convertSpeedUnit), lock-free. */
    public static void onVehicleSpeed(int rawSpeed, boolean valid) {
        travelOnSpeed(valid && rawSpeed >= 0 && rawSpeed <= 350 ? rawSpeed * 0.277778f : -1.0f, now());
        if (!valid) {
            sCarSpeedMps = -1.0f;
            sCarSpeedTime = 0;
            return;
        }
        if (rawSpeed < 0 || rawSpeed > 350) return;
        sCarSpeedMps = rawSpeed * 0.277778f;
        sCarSpeedTime = now();
        if (rawSpeed == 0 && sSmoothTurnActive && !sZeroLatched
                && sSmoothLastScale == 3 && sSmoothLastDist == 10.0f && sCluster != null) {
            try {
                Handler h = sHandler;
                if (h != null) {
                    h.post(STOP_LINE_RELEASE_RUNNABLE);
                }
            } catch (Throwable t) {
                // Never throw
            }
        }
    }

    private static float effectiveSpeedMps(long nowMs) {
        ensureSpeedUnitLoaded();
        long t = sCarSpeedTime;
        float car = sCarSpeedMps;
        if (t > 0 && nowMs - t >= 0 && car >= 0.0f) {
            if (car == 0.0f) return 0.0f; // change-only callback stays silent while stopped
            if (nowMs - t <= CAR_SPEED_FRESH_MS && sCarSpeedUnitOk) return car;
        }
        return -1.0f;
    }

    private static float gateSpeedMpsLocked(long nowMs) {
        float v = effectiveSpeedMps(nowMs);
        if (v >= 0.0f) return v;
        if (sLastGoogleTime <= 0 || nowMs - sLastGoogleTime < 0
                || nowMs - sLastGoogleTime > GOOGLE_PACE_FRESH_MS) {
            return 0.0f;
        }
        if (sCurrentPace < ZERO_GATE_MPS) {
            return 0.0f;
        }
        return sRecentSpeed;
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

            // The maneuver Google's raised distance belongs to has now arrived (or was repeated)
            boolean afterJump = sDistJump;
            sDistJump = false;

            boolean isRoundabout = (event == 11 || event == 12 || event == 13);
            sCurrentTurnNumber = isRoundabout ? turnNumber : -1;

            boolean changed = (event != sCurrentEvent || side != sCurrentSide || angle != sCurrentAngle);
            if (changed || !sKindDecided) {
                int[] eff = effective(event, side);
                sEffEvent = eff[0];
                sEffIcon = eff[1];
                sEffCard = card(eff[0], side, rawTypeFor(event));
                sRoundaboutCw = isClockwiseRoundabout(rawTypeFor(event));
                sKeep = eff[0] == 3 ? keepFor(rawTypeFor(event), side) : 0;
            }
            if (changed) {
                sCurrentEvent = event;
                sCurrentSide = side;
                sCurrentAngle = angle;
                sMeters = -1; // Reset distance for new maneuver until fresh distance arrives
                sLatchedWindow = 0;
                sInWindow = false;
                sLatchedFreeway = false;
                sKindDecided = false;
                sWindowStarted = false;
                sBarSpanMeters = 0;
                sManeuverGen++;
                sManeuverTime = now();
                sBarFreeway = false;
                sNearSide = 0;
                sZeroLatched = false;
                sHold = null;
                sHoldSince = 0;

                // Cancel smooth distance ticks on maneuver change
                cancelSmooth();

                // Cancel any pending reroute runnable
                if (sRerouteRunnable != null && sHandler != null) {
                    sHandler.removeCallbacks(sRerouteRunnable);
                    sRerouteRunnable = null;
                }
                sRecalculatingShown = false;

                // Android Auto maneuver events 0-19 (the bridge's, not sEffEvent: a roundabout stays one):
                // 11 = ROUNDABOUT_ENTER, 12 = ROUNDABOUT_EXIT, 13 = ROUNDABOUT_ENTER_AND_EXIT
                if (!isRoundabout) {
                    resetRoundabout();
                }
            }
            takeStepLanesLocked(event, side, changed, afterJump);
        } catch (Throwable t) {  
            // Ignore
        }
    }

    /**
     * Record Android Auto maneuver distance metrics.
     */
    public static synchronized void onNextTurnDistance(int meters, int displayDist, int displayUnit) {
        try {
            // Up by more than a junction's worth for the same maneuver: the next maneuver's distance
            // came before the maneuver itself, so the old arrow isn't shown with it. Not when it ends
            // the placeholder a maneuver began with (notePlaceholderLocked): its callback came first,
            // so that is its own distance. A placeholder mid-maneuver (a reroute) may be followed by
            // the next maneuver's distance before its callback, and still waits.
            boolean distJump = sMeters >= 0 && meters > sMeters + DIST_JUMP_METERS;
            if (distJump) {
                boolean endsFirstPlaceholder = sPhActive && sPhGen == sManeuverGen && sMeters == sPhMeters
                        && sFirstGen == sManeuverGen && sFirstPlaceholder && !sFirstMoved;
                if (!endsFirstPlaceholder) sDistJump = true;
                sRevokeNavM = 0;
                sRevokeCarM = 0;
                sLatchedWindow = 0;
                sInWindow = false;
                sLatchedFreeway = false;
                sKindDecided = false;
                sWindowStarted = false;
                sBarSpanMeters = 0;
                sManeuverGen++;
                sManeuverTime = now();
                sZeroLatched = false;
                // Only this update's dump and callback describe the step this distance is for
                if (!sStepLanesTaken) dropStepLanesLocked();
            }
            if (distJump || sMeters < 0) {
                sAdasDistFine = false;
                sAdasDistStale = false;
                sAdasDistOdo = sAdasOdo;
                sAdasDistTime = now();
            } else {
                if (!sAdasDistStale && sAdasOdo - sAdasDistOdo > ADAS_STALE_DIST_M
                        && now() - sAdasDistTime > ADAS_STALE_DIST_MS) {
                    // The car has moved on and the phone's distance hadn't: it is rounded to coarse
                    // steps or comes rarely, and a junction it fitted before a fine step may not be the phone's
                    sAdasDistStale = true;
                    sAdasCoarseSeen = true;
                    sAdasDistFine = false;
                    if (!sAdasLatchFine) {
                        sAdasMatchedManGen = Integer.MIN_VALUE;
                        sAdasMatchedHorizonGen = 0;
                        sAdasMatchedPlace = Integer.MIN_VALUE;
                    }
                }
                if (meters != sMeters) {
                    if (!sAdasDistStale && meters < sMeters && sMeters - meters <= ADAS_FINE_STEP_M) sAdasDistFine = true;
                    sAdasDistStale = false;
                    sAdasDistOdo = sAdasOdo;
                    sAdasDistTime = now();
                }
            }
            boolean afterPlaceholder = placeholderLocked();
            sMeters = meters;
            sDisplayDist = displayDist;
            sDisplayUnit = displayUnit;
            if (sStepLanesHasAccepted) {
                // The lanes its callback took: this distance's step's
                sStepLanes = sStepLanesAccepted;
                sStepLanesHasAccepted = false;
            }
            sStepLanesTaken = false;
            noteReadingLocked(meters, displayDist, displayUnit);

            long n = now();

            // Compute pace if this is a subsequent report of the same maneuver
            if (sLastGoogleMeters >= 0 && sLastGoogleTime > 0) {
                int deltaM = sLastGoogleMeters - meters;
                long deltaT_ms = n - sLastGoogleTime;
                if (deltaT_ms > 0 && wideStepLocked(meters, displayDist, displayUnit)) {
                    // A wide display step stands, then drops at once: it measures neither the car's pace
                    // nor (part of a span) the distance its speed unit is checked over
                    sCurrentPace = -1.0f;
                    sRevokeNavM = 0;
                    sRevokeCarM = 0;
                } else if (deltaT_ms > 0) {
                    float pace = ((float) deltaM) / ((float) deltaT_ms / 1000.0f);
                    if (pace >= 0.0f && pace <= 70.0f) {
                        sCurrentPace = pace;
                        sRecentSpeed = sRecentSpeed < 0.0f ? pace : (sRecentSpeed * 0.7f + pace * 0.3f);
                        // The car's speed unit is checked (and its file written or deleted) only for
                        // what uses that speed: the AR distance and the car's map
                        boolean useCarSpeed = isArHudEnabled() || isAdasClusterEnabled();
                        if (useCarSpeed) ensureSpeedUnitLoaded();
                        if (useCarSpeed && sCarSpeedTime > 0 && n - sCarSpeedTime >= 0
                                && n - sCarSpeedTime <= CAR_SPEED_VALIDATE_FRESH_MS
                                && sCarSpeedMps >= 2.0f && pace >= 2.0f) {
                            float ratio = sCarSpeedMps / pace;
                            boolean agrees = ratio >= 0.70f && ratio <= 1.30f;
                            int window = (1 << CAR_SPEED_VALIDATE_WINDOW) - 1;
                            sCarSpeedHistory = ((sCarSpeedHistory << 1) | (agrees ? 1 : 0)) & window;
                            if (sCarSpeedHistoryCount < CAR_SPEED_VALIDATE_WINDOW) sCarSpeedHistoryCount++;
                            if (sCarSpeedHistoryCount >= CAR_SPEED_VALIDATE_WINDOW) {
                                int good = Integer.bitCount(sCarSpeedHistory);
                                if (!sCarSpeedUnitOk && good >= CAR_SPEED_VALIDATE_GOOD) {
                                    sCarSpeedUnitOk = true;
                                    sSpeedUnitLoaded = true;
                                    saveCarSpeedUnitOk();
                                }
                            }
                        }
                        if (useCarSpeed) checkUnitOverDistance(deltaM, deltaT_ms, n);
                    } else {
                        sCurrentPace = -1.0f;
                    }
                }
            }

            // Estimate restarts from Google's report; shown distance only rises on a >40 m next-maneuver jump or maneuver change.
            // A display-step app's value between its steps restarts it where the steps put the turn
            sLastGoogleMeters = meters;
            sLastGoogleTime = n;
            float stepsEst = stepsEstimateLocked();
            int base = Float.isNaN(stepsEst) ? meters : Math.round(stepsEst);
            sEstMetersFloat = Float.isNaN(stepsEst) ? (float) meters : stepsEst;
            sEstLastTickTime = n;
            // (nor does a placeholder's: the first real distance after one starts the countdown)
            if (sLastSentEstimatedMeters < 0 || base < sLastSentEstimatedMeters || distJump
                    || (afterPlaceholder && !placeholderLocked())) {
                sLastSentEstimatedMeters = base;
                sAboveShownReports = 0;
            } else if (Math.min(base, leastMetersLocked(meters, displayDist, displayUnit)) > sLastSentEstimatedMeters + HOLD_RELEASE_METERS
                    && !pastOwnTurnPointLocked(base)) {
                if (++sAboveShownReports >= HOLD_RELEASE_REPORTS) {
                    sLastSentEstimatedMeters = base;
                    sAboveShownReports = 0;
                }
            } else {
                sAboveShownReports = 0;
            }

            // Cancel any previously scheduled smooth tick
            if (sSmoothRunnable != null && sHandler != null) {
                sHandler.removeCallbacks(sSmoothRunnable);
                sSmoothRunnable = null;
            }

            int window = windowFor(sCurrentEvent >= 0 && sEffEvent >= 0 ? sEffEvent : sCurrentEvent);
            float speed = effectiveSpeedMps(n);

            // Inside the AR window with positive speed and smooth enabled:
            if (isArHudEnabled() && isArSmoothEnabled() && speed > 0.0f && inWindow(meters, window) && !sRecalculatingShown) {
                scheduleSmoothTick(250);
            }
        } catch (Throwable t) {  
            // Ignore
        }
    }

    private static void scheduleSmoothTick(long delayMs) {
        if (sHandler == null) return;
        final Runnable r = new Runnable() {
            @Override
            public void run() {
                handleSmoothTick(this);
            }
        };
        sSmoothRunnable = r;
        sHandler.postDelayed(r, delayMs);
    }

    /**
     * Handles 250ms periodic smooth distance tick: integrates distance per tick up to ~2 s
     * (stopping at 0 speed) and updates number, bar, HUD and lane box together outside locks.
     */
    public static void handleSmoothTick() {
        handleSmoothTick(null);
    }

    private static void releaseStopLineHold() {
        NavigationCluster clusterToSend = null;
        int sendDispType = 0, sendSideStreet = 0, sendDistErr = 0, sendCombi = 0, sendBar = 0, sendBarErr = 0;
        float sendDir = 0.0f;

        try {
            synchronized (TurnFormat.class) {
                if (!isArHudEnabled() || sRecalculatingShown) {
                    return;
                }
                long n = now();
                if (effectiveSpeedMps(n) != 0.0f) {
                    return;
                }
                if (sLastGoogleMeters >= 0 && sLastGoogleTime > 0
                        && sSmoothTurnActive && !sZeroLatched && sSmoothLastScale == 3
                        && sSmoothLastDist == 10.0f && sOutDisplayType > 0 && sOutDisplayType < 64
                        && sFrameHold == null && sOutBarErr == 0 && sCluster != null) {
                    int event = sCurrentEvent >= 0 && sEffEvent >= 0 ? sEffEvent : sCurrentEvent;
                    boolean freeway = freewayFor(event);
                    boolean streetTurn = stopLineTurn(event, freeway);
                    if (event != 19 && streetTurn) {
                        float[] shown = shownDisplayLocked(sOutDistance, sSmoothInputScale);
                        if (shown[1] == 3.0f && shown[0] == 0.0f) {
                            sZeroLatched = true;
                            sOutDistance = 0.0f;
                            sOutScale = 3;
                            sSmoothLastDist = 0.0f;
                            sSmoothLastScale = 3;
                            if (sSmoothRunnable != null && sHandler != null) {
                                sHandler.removeCallbacks(sSmoothRunnable);
                            }
                            sSmoothRunnable = null;
                            clusterToSend = sCluster;
                            sendDispType = sOutDisplayType;
                            sendSideStreet = sOutSideStreet;
                            sendDir = sOutDirection;
                            sendDistErr = sSmoothDistErr;
                            sendCombi = sSmoothCombi;
                            sendBar = sOutBar;
                            sendBarErr = sOutBarErr;
                        }
                    }
                }
            }
            if (clusterToSend != null) {
                sendTBT(clusterToSend, sendDispType, sendSideStreet, sendDir,
                        0.0f, sendDistErr, sendCombi, 3, sendBar, sendBarErr);
                LaneLogger.sendHudDistIfChanged(clusterToSend, 0.0f, 3);
                LaneLogger.onDistanceChanged(clusterToSend, 0.0f, 3);
            }
        } catch (Throwable t) {
            // Never throw
        }
    }

    private static void handleSmoothTick(Runnable caller) {
        NavigationCluster clusterToSend = null;
        boolean sendTurn = false;
        boolean sendTrapOnly = false;
        boolean sendExtras = false;
        boolean checkStopLineRelease = false;
        int sendDispType = 0, sendSideStreet = 0, sendDistErr = 0, sendCombi = 0, sendScale = 0, sendBar = 0, sendBarErr = 0, sendTrapBar = 0;
        float sendDir = 0.0f, sendDist = 0.0f;

        try {
            synchronized (TurnFormat.class) {
                if (caller != null && caller != sSmoothRunnable) {
                    return;
                }
                sSmoothRunnable = null;

                if (!isArHudEnabled() || !isArSmoothEnabled() || sRecalculatingShown) {
                    return;
                }

                long n = now();
                float speed = effectiveSpeedMps(n);
                if (speed <= 0.0f || sLastGoogleMeters < 0 || sLastGoogleTime <= 0) {
                    sEstLastTickTime = n;
                    checkStopLineRelease = (speed == 0.0f);
                } else {
                    long ageMs = n - sLastGoogleTime;
                    if (ageMs < 0) ageMs = 0;

                    // Stop extrapolating after ~2 s
                    if (ageMs > SMOOTH_MAX_AGE_MS) {
                        return;
                    }

                    long dtMs = sEstLastTickTime > 0 ? (n - sEstLastTickTime) : ageMs;
                    if (dtMs < 0) dtMs = 0;
                    float stepsEst = stepsEstimateLocked();
                    if (!Float.isNaN(stepsEst)) {
                        sEstMetersFloat = stepsEst;
                    } else {
                        if (sEstMetersFloat < 0.0f) sEstMetersFloat = (float) sLastGoogleMeters;
                        sEstMetersFloat -= speed * ((float) dtMs / 1000.0f);
                    }
                    if (sEstMetersFloat < 0.0f) sEstMetersFloat = 0.0f;
                    sEstLastTickTime = n;

                    int estMeters = Math.round(sEstMetersFloat);

                    // Clamp to [0, last shown]; destination (19) doesn't smooth-tick turn output so keep shownDisplay aligned
                    int event = sCurrentEvent >= 0 && sEffEvent >= 0 ? sEffEvent : sCurrentEvent;
                    if (event == 19) {
                        return;
                    }
                    if (sLastSentEstimatedMeters >= 0 && estMeters > sLastSentEstimatedMeters) {
                        estMeters = sLastSentEstimatedMeters;
                    }
                    if (estMeters < 0) {
                        estMeters = 0;
                    }
                    sLastSentEstimatedMeters = estMeters;

                    // Only once the display has started in its window (its bar's span latched): before
                    // that the bar is left alone, so it never shows part full ahead of its start
                    // Nor while a placeholder is held: the cluster keeps what it shows
                    if (sOutBarErr == 0 && sBarSpanMeters > 0 && !"placeholder".equals(sFrameHold)) {
                        boolean freeway = freewayFor(event);
                        boolean streetTurn = stopLineTurn(event, freeway);
                        sNearSide = stopLineOffset(streetTurn);
                        int adj = Math.max(0, estMeters - sNearSide);

                        int newTrapBar = barFor(adj, true, sBarFreeway, sBarSpanMeters);
                        sTrapBar = newTrapBar;
                        sendTrapBar = newTrapBar;

                        if (sSmoothTurnActive && sOutDisplayType > 0 && sOutDisplayType < 64 && sFrameHold == null) {
                            float[] shown = shownDisplayLocked(sOutDistance, sSmoothInputScale);
                            float newDist = shown[0];
                            int newScale = (int) shown[1];
                            int newBar = barFor(adj, false, sBarFreeway, sBarSpanMeters);

                            if (streetTurn && newScale == 3 && newDist == 0.0f) {
                                sZeroLatched = true;
                            }

                            sOutDistance = newDist;
                            sOutScale = newScale;
                            sOutBar = newBar;

                            clusterToSend = sCluster;
                            sendDist = newDist;
                            sendScale = newScale;
                            if (clusterToSend != null) {
                                sendExtras = true;
                                if (newDist != sSmoothLastDist || newScale != sSmoothLastScale || newBar != sSmoothLastBar) {
                                    sSmoothLastDist = newDist;
                                    sSmoothLastScale = newScale;
                                    sSmoothLastBar = newBar;
                                    sendTurn = true;
                                    sendDispType = sOutDisplayType;
                                    sendSideStreet = sOutSideStreet;
                                    sendDir = sOutDirection;
                                    sendDistErr = sSmoothDistErr;
                                    sendCombi = sSmoothCombi;
                                    sendBar = newBar;
                                    sendBarErr = sOutBarErr;
                                } else if (newTrapBar != sLastTrapSent) {
                                    sendTrapOnly = true;
                                }
                            }
                        } else if (sCluster != null && newTrapBar != sLastTrapSent) {
                            clusterToSend = sCluster;
                            sendTrapOnly = true;
                        }
                    }

                    // If next tick is within ~2 s window, reschedule in 250 ms
                    if (ageMs + 250 <= SMOOTH_MAX_AGE_MS) {
                        scheduleSmoothTick(250);
                    }
                }
            }

            if (checkStopLineRelease) {
                releaseStopLineHold();
                return;
            }
            if (sendTurn) {
                sendTBT(clusterToSend, sendDispType, sendSideStreet, sendDir,
                        sendDist, sendDistErr, sendCombi, sendScale, sendBar, sendBarErr);
            } else if (sendTrapOnly) {
                sendTrap(clusterToSend, sendTrapBar, false);
            }
            if (sendExtras) {
                LaneLogger.sendHudDistIfChanged(clusterToSend, sendDist, sendScale);
                LaneLogger.onDistanceChanged(clusterToSend, sendDist, sendScale);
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
            sGuidanceActive = status == 1 || status == 3;
            if (status != 1 && status != 3) {
                stopProbe();
                clearRouteState();
                clearAdasHorizonLocked();
                endStopOrder();
                // Not guiding: the bar is left alone (the car's own guidance sets its own)
                if (sLastTrapSent > 0) clearTrap(sCluster);
                sTrapBar = 0;
            } else if (status != 1) {
                cancelSmooth();
                // Rerouting: the junction matched for the old route isn't kept for the new one,
                // even when its next maneuver is the same kind at nearly the same distance
                sAdasMatchedManGen = Integer.MIN_VALUE;
                sAdasMatchedHorizonGen = 0;
                sAdasMatchedPlace = Integer.MIN_VALUE;
                sAdasLatchFine = false;
                // ... nor its picture
                sNearEvent = -1;
                // ... nor the step's lanes: the new route's come with its next dump and callback
                clearStepLanesLocked();
            }
        } catch (Throwable t) {  
            // Ignore
        }
    }

    /**
     * Handles reroute "Recalculating..." timer and dispatch.
     * If status 3 (rerouting) lasts > 1s, sends type 10 to cluster.
     */
    public static synchronized void handleStatusReroute(final Handler handler, final NavigationCluster cluster, final Object manager, int status) {
        try {
            sHandler = handler;
            sCluster = cluster;
            if (sGuidanceActive && handler != null) startProbe(handler);
            if (!isArHudEnabled() || handler == null || cluster == null) {
                return;
            }
            if (status == 3) { // REROUTING
                cancelSmooth();
                if (sRerouteRunnable != null) {
                    handler.removeCallbacks(sRerouteRunnable);
                }
                sRerouteRunnable = new Runnable() {
                    @Override
                    public void run() {
                        try {
                            cluster.updateTBTInfo(10, 65535, 0.0f, 0.0f, -3, 0, 15, 0, -1);
                            LaneLogger.countSend(LaneLogger.SEND_TBT);
                            synchronized (TurnFormat.class) {
                                sRecalculatingShown = true;
                                // The turn's display starts afresh, its bar full, when guidance comes back
                                sWindowStarted = false;
                                sBarSpanMeters = 0;
                                // The cluster shows this card now: no frame after it is a repeat
                                sLastType = Integer.MIN_VALUE;
                            }
                            clearTrap(cluster);
                            LaneLogger.onDistanceChanged(cluster, -1.0f, 0);
                            if (LaneLogger.isEnabled()) {
                                LaneLogger.logClusterTbtInfo(10, 65535, 0.0f, 0.0f, -3, 0, 15, 0, -1);
                            }
                        } catch (Throwable t) {  }
                    }
                };
                handler.postDelayed(sRerouteRunnable, 1000);
            } else {
                if (sRerouteRunnable != null) {
                    handler.removeCallbacks(sRerouteRunnable);
                    sRerouteRunnable = null;
                }
                if (status == 1 && sRecalculatingShown) {
                    sRecalculatingShown = false;
                    // Trigger resend of current turn
                    Message msg = Message.obtain();
                    msg.what = 3;
                    handler.sendMessage(msg);
                }
            }
        } catch (Throwable t) {  
            // Never throw
        }
    }

    public static boolean isRecalculatingShown() {
        return sRecalculatingShown;
    }

    /** The counter-clockwise roundabout cards by exit direction, 0, 45 ... 315 (0 straight on, 90 right). */
    private static final int[] ROUNDABOUT_CARDS = {96, 97, 99, 100, 102, 104, 105, 107};

    /**
     * The flat roundabout card and its direction for the phone's exit angle (0-360 degrees of travel
     * round a counter-clockwise roundabout): the card whose exit is nearest the exit as seen on
     * entering, 180 - angle (0 straight on, 90 right, 180 back, 270 left), so it is never more than
     * 23 degrees from the 3D view's (roundaboutExitDirForAngle). A multiple of 45 maps exactly.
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

    /**
     * The exit directions the 3D roundabout (32) draws an exit at (filmed on this cluster): the
     * 22.5-degree grid in whole degrees, which the cluster service sends in 7.5-degree steps. Any
     * other direction draws a bare ring with no exit.
     */
    static final int[] ROUNDABOUT_EXIT_DIRS = {0, 22, 45, 68, 90, 112, 135, 158, 180, 202, 225, 248, 270, 292, 315, 338};

    /** dir (degrees) to the nearest of ROUNDABOUT_EXIT_DIRS round the circle; a tie goes to the first. */
    public static int roundaboutExitDir(int dir) {
        int d = ((dir % 360) + 360) % 360;
        int best = ROUNDABOUT_EXIT_DIRS[0], bestErr = 360;
        for (int v : ROUNDABOUT_EXIT_DIRS) {
            int e = Math.abs(d - v);
            if (e > 180) e = 360 - e;
            if (e < bestErr) {
                bestErr = e;
                best = v;
            }
        }
        return best;
    }

    /**
     * The 3D roundabout's exit direction for the phone's exit angle (0-360 degrees, swept
     * counter-clockwise from the entry): the exit as seen on entering (0 straight on, 90 right,
     * 180 back, 270 left), the same as getRoundaboutFromAngle's at multiples of 45, on the grid 32
     * draws. -1 outside 0-360. Google Maps' angles are multiples of 45; other apps' can be any
     * whole degree.
     */
    public static int roundaboutExitDirForAngle(int angle) {
        if (angle < 0 || angle > 360) return -1;
        return roundaboutExitDir(180 - angle);
    }

    /** The phone's clockwise roundabout types: ENTER_AND_EXIT_CW (32, 33 with angle), ENTER_CW (43), EXIT_CW (44). */
    static boolean isClockwiseRoundabout(int rawType) {
        return rawType == 32 || rawType == 33 || rawType == 43 || rawType == 44;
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

    /** The current step's road name and instruction (its first cue line), from the step block (LaneLogger.onNavDump). */
    private static String sStepRoad, sStepCue;
    /** The road-name line formatRoadName gave last, and the step's road name when that line is the step's text. */
    private static String sLineOut, sLineRoad;

    /** The step block's road name and instruction; null for one it lacks. */
    public static synchronized void onStepText(String road, String cue) {
        sStepRoad = road;
        sStepCue = cue;
    }

    /**
     * A turn's road-name line with the road name first (NameLines.roadFirst), when the turn's text is
     * the current step's instruction: the turn events built from a step block carry it. Not for a
     * roundabout step that would get two lines, where the exit number goes in front of line 1.
     */
    private static String roadFirstLocked(String road, int event) {
        if (!stepTextLocked(road, event)) return road;
        String first = NameLines.roadFirst(road, sStepRoad);
        if ((event == 12 || event == 13) && first.indexOf('\n') >= 0) return road;
        return first;
    }

    /** Whether a turn's text is the current step's instruction (a turn event built from the step block). */
    private static boolean stepTextLocked(String road, int event) {
        return road != null && sStepCue != null && event >= 0 && event <= 19 && road.equals(sStepCue);
    }

    /**
     * The step's road name when line is the road-name line formatRoadName gave last and that turn's
     * text was the step's instruction, else null: where the cluster's line may break
     * (NameLines.forCluster, from NameProbe.road).
     */
    public static synchronized String stepRoadIn(String line) {
        return line != null && line.equals(sLineOut) ? sLineRoad : null;
    }

    /**
     * The road-name line: the road name first (roadFirstLocked), then a believable roundabout exit
     * number in front (e.g. "Exit 3 \u00b7 <road>", or "Exit 3" when the road name is blank), since
     * updateTBTInfo has no exit field. Leaves non-roundabout steps, entry-only roundabout steps
     * (raw 30/43/45), and implausible exit/angle pairs without a number. The line and, when the
     * turn's text is the step's instruction, the step's road name are kept for stepRoadIn.
     */
    public static synchronized String formatRoadName(String road, int event, int angle, int turnNumber) {
        sLineRoad = stepTextLocked(road, event) ? sStepRoad : null;
        sLineOut = roadLineLocked(road, event, angle, turnNumber);
        return sLineOut;
    }

    private static String roadLineLocked(String road, int event, int angle, int turnNumber) {
        try {
            road = roadFirstLocked(road, event);
            if (event != 12 && event != 13) return road;
            if (isRawRoundaboutEntry()) {
                sRememberedRoundaboutExit = -1;
                return road;
            }
            int exitNum = -1;
            if (event == 12 || (angle < 0 && isRawRoundaboutExit())) {
                exitNum = sRememberedRoundaboutExit;
            } else {
                int n = currentRoundaboutExitNumber(turnNumber);
                if (n >= 1 && n <= 19) {
                    if (angle < 0 || isRoundaboutExitPlausible(n, angle)) {
                        exitNum = n;
                        sRememberedRoundaboutExit = n;
                    } else {
                        sRememberedRoundaboutExit = -1;
                    }
                }
            }
            // Whatever the switches: the card's angle can be far from the exit taken, and the number isn't
            if (exitNum < 1) return road;
            String trimmed = (road == null) ? "" : road.trim();
            if (trimmed.length() == 0) {
                return "Exit " + exitNum;
            }
            if (trimmed.length() >= 5 && trimmed.regionMatches(true, 0, "Exit ", 0, 5)) {
                return trimmed;
            }
            return "Exit " + exitNum + " \u00b7 " + trimmed;
        } catch (Throwable t) {
            return road;
        }
    }

    /**
     * Formats next-turn display for roundabout maneuvers.
     */
    public static synchronized int formatRoundabout(int event, int side, int angle) {
        try {
            int icon = 65;
            int dir = 0;
            int exitDir = -1;

            // Entry-only roundabout steps (event 11 or raw 30/43/45) carry no exit of their own:
            // ignore any carried angle and exit number and do not reuse a previous exit.
            if (event == 11 || isRawRoundaboutEntry()) {
                sRememberedRoundaboutIcon = 0;
                sRememberedRoundaboutDir = 0;
                sRememberedRoundaboutExit = -1;
                sRememberedRoundaboutExitDir = -1;
                sLastRoundaboutDir = 0;
                sLastRoundaboutExitDir = -1;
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
                    sLastRoundaboutExitDir = sRememberedRoundaboutExitDir;
                    return icon;
                }
                if (angle >= 0 && !isRoundaboutExitPlausible(exitNum, angle)) {
                    sRememberedRoundaboutIcon = 0;
                    sRememberedRoundaboutDir = 0;
                    sRememberedRoundaboutExit = -1;
                    sRememberedRoundaboutExitDir = -1;
                    sLastRoundaboutDir = 0;
                    sLastRoundaboutExitDir = -1;
                    return 65;
                }
                int[] pair = getRoundaboutFromAngle(angle);
                icon = pair[0];
                dir = pair[1];
                if (icon != 65) {
                    exitDir = roundaboutExitDirForAngle(angle);
                    sRememberedRoundaboutIcon = icon;
                    sRememberedRoundaboutDir = dir;
                    sRememberedRoundaboutExitDir = exitDir;
                    if (exitNum >= 1 && exitNum <= 19) sRememberedRoundaboutExit = exitNum;
                } else {
                    sRememberedRoundaboutIcon = 0;
                    sRememberedRoundaboutDir = 0;
                    sRememberedRoundaboutExit = -1;
                    sRememberedRoundaboutExitDir = -1;
                }
            } else if (event == 12) { // ROUNDABOUT_EXIT
                if (sRememberedRoundaboutIcon > 0) {
                    icon = sRememberedRoundaboutIcon;
                    dir = sRememberedRoundaboutDir;
                    exitDir = sRememberedRoundaboutExitDir;
                } else if (angle >= 0 && isRoundaboutExitPlausible(exitNum, angle)) {
                    int[] pair = getRoundaboutFromAngle(angle);
                    icon = pair[0];
                    dir = pair[1];
                    if (icon != 65) exitDir = roundaboutExitDirForAngle(angle);
                } else {
                    icon = 65;
                    dir = 0;
                }
            } else {
                icon = 65;
                dir = 0;
            }

            sLastRoundaboutDir = dir;
            sLastRoundaboutExitDir = exitDir;
            return icon;
        } catch (Throwable t) {  
            sLastRoundaboutDir = 0;
            sLastRoundaboutExitDir = -1;
            return 65;
        }
    }

    public static int getRoundaboutDir() {
        return sLastRoundaboutDir;
    }

    /**
     * A turns-ahead row's roundabout angle is believed: it isn't an entry (event 11, no exit of its
     * own), and its exit number (the row's own; outside 1-19 is none) fits the angle as in
     * formatTBT (exit n >= 2 needs at least 60*(n-1) degrees). A row has no exact maneuver type of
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

    /**
     * Inside the window, a roundabout with no believable exit (an entry-only step, an exit number
     * that doesn't fit the angle, no angle) gets the roundabout card with a straight-through arrow,
     * not a straight-on exit 32/0: 96 for a counter-clockwise roundabout, 192 (ROUNDABOUT_NO_EXIT_CW)
     * when the phone's maneuver is a clockwise one. PREPARE_ROUNDABOUT (35) draws only a loading
     * ring on this cluster, and blanks its top navigation line.
     */
    public static final int ROUNDABOUT_NO_EXIT = 96;
    public static final int ROUNDABOUT_NO_EXIT_CW = 192;

    /**
     * The side streets of a slight turn's 3D arrow (13 at 45 or 315) inside the window: bit 0 the
     * road going on straight, and the turn's own leg (bit 2, 45 degrees right; bit 13, 315 degrees).
     * The cluster then draws the road continuing with the arrow bearing off it. A plain turn keeps 0
     * (the bare arrow): the phone doesn't say what the other roads are.
     */
    public static final int SLIGHT_SIDE_STREET_RIGHT = 0x0005;
    public static final int SLIGHT_SIDE_STREET_LEFT = 0x2001;

    /** Where the AR display starts by default (like the car's own navigation: 1.1 mi for exits and forks, 0.3 mi otherwise) and custom minimums. */
    static final int WINDOW_STREET = 483, WINDOW_FREEWAY = 1770;
    /** Once inside its window, a turn's display stays until the distance is more than this beyond the window's start. */
    static final int WINDOW_EXIT_MARGIN_METERS = 50;

    /**
     * m (metres) is inside the turn's window: up to window on the way in, and once the display is
     * inside, up to WINDOW_EXIT_MARGIN_METERS beyond it, so a distance stepping back up across the
     * start (a phone that rounds to 0.1 mi reports 0.3 mi as exactly the street window) doesn't put
     * the 2D display back for a report. Past the margin it's outside, and comes back in at window.
     */
    private static boolean inWindow(int m, int window) {
        if (m < 0) return false;
        return m <= window || (sInWindow && m <= window + WINDOW_EXIT_MARGIN_METERS);
    }
    /**
     * Google measures a turn to about the middle of the intersection; the car's navigation reads
     * 30–50 ft at the stop line: a 28 m offset on street turns.
     */
    static final int TURN_NEAR_SIDE_METERS = 28;

    /** A displayed distance in feet (thousandths) in the steps of an app that counts to its own turn point (sOwnTurn). */
    static boolean ownTurnSteps(int displayDist, int displayUnit) {
        if (displayUnit != 6 || displayDist <= 0) return false;
        if (displayDist > 500000) return displayDist % 100000 == 0;
        return displayDist < 100000 && displayDist % 10000 == 0 && displayDist % 25000 != 0;
    }

    /** A displayed distance in feet (thousandths) in 25 ft steps (25, 75, 125... up to 500 ft): not an own-turn-point app. */
    static boolean quarterSteps(int displayDist, int displayUnit) {
        return displayUnit == 6 && displayDist > 0 && displayDist <= 500000 && displayDist % 50000 == 25000;
    }

    /**
     * The stop-line offset of a turn: TURN_NEAR_SIDE_METERS on street turns, none for an app that
     * counts to its own turn point (latched with the turn's kind once its display started).
     */
    private static int stopLineOffset(boolean streetTurn) {
        return streetTurn && !ownTurnLocked() ? TURN_NEAR_SIDE_METERS : 0;
    }

    /** The turn's app counts to its own turn point (latched with the turn's kind once its display started). */
    private static boolean ownTurnLocked() {
        return sKindDecided ? sLatchedOwnTurn : (sOwnTurn && sAppKind == APP_STEPS);
    }

    /** Within this of its own turn point, an app that counts to it has the car at the turn. */
    static final int OWN_TURN_REACHED_METERS = 15;
    /**
     * Past its turn point such an app counts back to it, as far as about 60 m before its next turn;
     * farther than this the car has missed the turn, and the shown value may go back up.
     */
    static final int OWN_TURN_PAST_MAX_METERS = 90;

    /**
     * The turn's app counts to its own turn point and has had the car at it: past the point it
     * counts the distance back to it until its next turn, so the shown value stays down (the hold
     * isn't released) while that distance (meters) is within OWN_TURN_PAST_MAX_METERS.
     */
    private static boolean pastOwnTurnPointLocked(int meters) {
        return ownTurnLocked() && sLastSentEstimatedMeters >= 0 && sLastSentEstimatedMeters <= OWN_TURN_REACHED_METERS
                && meters <= OWN_TURN_PAST_MAX_METERS;
    }

    /** For tests: the guidance's app counts to its own turn point. */
    public static synchronized boolean ownTurnForTest() {
        return sOwnTurn;
    }

    /**
     * The maneuvers measured to the stop line: turns, sharp turns, U-turns, slight turns and ramps
     * that aren't shown as freeway ones (a slight turn or ramp is a freeway one only at speed).
     */
    static boolean stopLineTurn(int event, boolean freeway) {
        return !freeway && event >= 3 && event <= 7;
    }

    /** Google's distance for the current turn as the car measures it (unchanged where no correction applies). */
    static int nearSide(int meters) {
        int off = sNearSide;
        return (meters < 0 || off <= 0) ? meters : Math.max(0, meters - off);
    }
    /** The car's own navigation moves its distance bar one step (of ten) per 150 ft (full over ~457.2 m): the fixed scale. */
    private static final float BAR_STEP_METERS = 45.72f;
    private static final float BAR_FULL_METERS = BAR_STEP_METERS * 10.0f;
    /** A turn frame's "no bar": the error code the car's own navigation sends for it. */
    static final int NO_BAR_ERR = -1;
    /** At or above this speed a slight turn or ramp is a freeway keep-left/right, shown from the freeway distance. */
    static final float FREEWAY_SPEED = 22.4f; // 50 mph
    /** A rise in Google's distance larger than this, for the same maneuver, is the next maneuver's distance arriving first. */
    static final int DIST_JUMP_METERS = 40;
    /** A held frame is sent anyway after this long. */
    public static final long HOLD_MAX_MS = 1500;

    private static boolean isFreewayEvent(int event) {
        return event == 8 || event == 9 || ((event == 3 || event == 7) && turnSpeedMps() >= FREEWAY_SPEED);
    }

    /** The speed that makes a slight turn or ramp a freeway one: the countdown's pace, or the car's for an app in steps (its steps give no pace). */
    private static float turnSpeedMps() {
        float car = sAppKind == APP_STEPS ? effectiveSpeedMps(now()) : -1.0f;
        return car >= 0.0f ? car : sRecentSpeed;
    }

    /**
     * Freeway for the current turn. Exits and forks always are; a slight turn or ramp (freeway only at
     * speed) keeps what was decided when its display started, so a speed change mid-countdown can't
     * add or remove the stop-line offset.
     */
    private static boolean freewayFor(int event) {
        if (event == 8 || event == 9) return true;
        return sKindDecided ? sLatchedFreeway : (isFreewayEvent(event) || sLatchedFreeway);
    }

    /**
     * Where a turn's display starts: the car's own distances (1.1 mi for exits, forks and keep-left/right
     * at freeway speed; 0.3 mi otherwise).
     */
    public static int windowFor(int event) {
        int base = freewayFor(event) ? WINDOW_FREEWAY : WINDOW_STREET;
        return sLatchedWindow > base ? sLatchedWindow : base;
    }

    /** The distance bar of a turn in the street window, 1..100 (10..100 in tenths, 1..100 when smooth). */
    public static int barFor(int meters, boolean smooth) {
        return barFor(meters, smooth, false);
    }

    /**
     * The distance bar. In the street window the car's own navigation moves it one step per 150 ft;
     * in the freeway window it empties over the freeway window. Smooth steps go 1..100 so the bar
     * keeps draining to the stop line.
     */
    public static int barFor(int meters, boolean smooth, boolean freeway) {
        if (freeway) {
            float fw = WINDOW_FREEWAY;
            if (smooth) return Math.max(1, Math.min(100, Math.round(meters * 100f / fw)));
            return Math.max(1, Math.min(10, (int) (meters * 10f / fw))) * 10;
        }
        float step = BAR_STEP_METERS;
        if (smooth) return Math.max(1, Math.min(100, Math.round(meters * 10f / step)));
        return Math.max(1, Math.min(10, Math.round(meters / step))) * 10;
    }

    /** The shortest span a bar empties over, so a display that starts at the turn still counts down. */
    static final int BAR_MIN_SPAN_METERS = 30;

    /**
     * The span latched when a display starts adj metres from the turn: adj, at most the normal span
     * (457 m on streets, the freeway window on freeways) and at least BAR_MIN_SPAN_METERS.
     */
    static int barSpanFor(int adj, boolean freeway) {
        float normal = freeway ? WINDOW_FREEWAY : BAR_FULL_METERS;
        return Math.max(BAR_MIN_SPAN_METERS, Math.min(Math.round(normal), adj));
    }

    /**
     * The bar over the span latched at the display's start (span > 0): full at the start, emptying
     * steadily to the turn, rounded (1..100 when smooth, 10..100 in tenths) and at most full if the
     * distance rises after the start. Without a span, the fixed scale (barFor above).
     */
    public static int barFor(int meters, boolean smooth, boolean freeway, int span) {
        if (span <= 0) return barFor(meters, smooth, freeway);
        if (smooth) return Math.max(1, Math.min(100, Math.round(meters * 100f / span)));
        return Math.max(1, Math.min(10, Math.round(meters * 10f / span))) * 10;
    }

    /**
     * The distance as the car's own navigation shows it, {distance, scale}: imperial in 10 ft steps
     * under 50 ft, 50 ft steps to 900 ft, then 0.1 mi (at least 0.2); metric in 10 m steps under
     * 100 m, 50 m steps under 1 km, then 0.1 km (at least 1.0).
     */
    public static float[] stockDistance(int meters, boolean imperial) {
        if (imperial) {
            float feet = meters * 3.28084f;
            if (feet < 45f) return new float[]{Math.round(feet / 10f) * 10f, 3};
            int feet50 = Math.round(feet / 50f) * 50;
            if (feet50 <= 900) return new float[]{feet50, 3};
            return new float[]{Math.max(0.2f, Math.round(meters / 160.934f) / 10f), 2};
        }
        if (meters < 95) return new float[]{Math.round(meters / 10f) * 10f, 0};
        int m50 = Math.round(meters / 50f) * 50;
        if (m50 < 1000) return new float[]{m50, 0};
        return new float[]{Math.max(1.0f, Math.round(meters / 100f) / 10f), 1};
    }

    /** Pure read of current distance in metres (no state mutation). */
    private static int displayMetersLocked() {
        int m = sMeters;
        if (m < 0 || !isArSmoothEnabled() || sLastSentEstimatedMeters < 0) return m;
        return sLastSentEstimatedMeters;
    }

    /**
     * Single synchronized source for shown {distance, scale} across both formatTBT branches, the smooth tick,
     * HUD (sendHudDist) and the lane box. Never mutates display state.
     */
    public static synchronized float[] shownDisplay(float fallbackDistance, int fallbackScale) {
        return shownDisplayLocked(fallbackDistance, fallbackScale);
    }

    private static float[] shownDisplayLocked(float fallbackDistance, int fallbackScale) {
        if (!isArHudEnabled() || sMeters < 0) {
            return new float[]{fallbackDistance, (float) fallbackScale};
        }
        int m = displayMetersLocked();
        int event = sCurrentEvent >= 0 && sEffEvent >= 0 ? sEffEvent : sCurrentEvent;
        int window = windowFor(event);
        boolean imp = imperial(fallbackScale);
        if (!inWindow(m, window)) {
            // A display-step app's card shows its own value, as its display does
            return stockDistance(Float.isNaN(stepsEstimateLocked()) ? m : sMeters, imp);
        }
        boolean freeway = freewayFor(event);
        boolean streetTurn = stopLineTurn(event, freeway);
        int offset = stopLineOffset(streetTurn);
        int adj = Math.max(0, m - offset);
        float[] shown = stockDistance(adj, imp);
        if (streetTurn && !sZeroLatched && shown[1] == 3.0f && shown[0] == 0.0f) {
            float v = gateSpeedMpsLocked(now());
            if (v >= ZERO_GATE_MPS) {
                shown[0] = 10.0f;
            }
        }
        return shown;
    }

    public static synchronized void formatTBT(int displayType, int sideStreet, float direction, float distance, int scale, int bar) {
        formatTBT(displayType, sideStreet, direction, distance, 0, 0, scale, bar);
    }

    public static synchronized void formatTBT(int displayType, int sideStreet, float direction, float distance, int distanceErr, int combiSideStreet, int scale, int bar) {
        formatTBT(displayType, sideStreet, direction, distance, distanceErr, combiSideStreet, scale, bar, bar == 254 ? -2 : 0);
    }

    /**
     * Formats updateTBTInfo arguments for AR HUD 3D display.
     */
    public static synchronized void formatTBT(int displayType, int sideStreet, float direction, float distance, int distanceErr, int combiSideStreet, int scale, int bar, int barErr) {
        formatFrame(displayType, sideStreet, direction, distance, distanceErr, combiSideStreet, scale, bar, barErr);
        sOutCombi = combiSideStreet;
        if (sGuidanceActive && sProbeCode >= 0) {
            // The probe's code, angle and side streets, at the real distance; never held back
            sOutDisplayType = sProbeCode;
            sOutDirection = sProbeAngle;
            sOutSideStreet = sProbeSide >= 0 ? sProbeSide : sProbeCode < 64 ? 0 : 65535;
            sOutSideFrom = null;
            if (sProbeCombi >= 0) {
                sOutCombi = sProbeCombi;
                sSmoothCombi = sProbeCombi;
            }
            sHold = null;
            sFrameHold = null;
        }
    }

    private static void formatFrame(int displayType, int sideStreet, float direction, float distance, int distanceErr, int combiSideStreet, int scale, int bar, int barErr) {
        // Defaults to input values
        sOutDisplayType = displayType;
        sOutSideStreet = sideStreet;
        sOutSideFrom = null;
        sOutDirection = direction;
        sOutDistance = distance;
        sOutScale = scale;
        sOutBar = bar;
        sOutBarErr = barErr;
        sHold = null;
        sFrameHold = null;

        try {
            if (!isArHudEnabled()) {
                sTrapBar = 0;
                sHoldSince = 0;
                sSmoothTurnActive = false;
                sWindowStarted = false;
                sBarSpanMeters = 0;
                return;
            }

            int m = displayMetersLocked();
            int baseEvent = sCurrentEvent >= 0 && sEffEvent >= 0 ? sEffEvent : sCurrentEvent;
            int baseSide = sCurrentSide;
            int baseWindow = windowFor(baseEvent);
            boolean baseFreeway = freewayFor(baseEvent);
            boolean baseInside = inWindow(m, baseWindow);
            AdasNode adasNode = matchAdasNodeLocked(m, sManeuverGen, baseEvent);
            int event = adasEffectiveEvent(baseEvent, baseSide, adasNode, baseInside, baseFreeway);
            boolean held = baseInside && sWindowStarted && sNearEvent >= 0;
            if (held) event = sNearEvent;
            int side = adasEffectiveSide(event, baseSide, adasNode);
            if (held) {
                if (sNearPictureSide != 1 && sNearPictureSide != 2) sNearPictureSide = side;
                side = sNearPictureSide;
            }

            int window = baseInside ? windowFor(event) : baseWindow;
            boolean freeway = freewayFor(event);

            // Frames not to show yet: a new maneuver before its distance; the next maneuver's distance
            // before the maneuver (it would show with the old arrow); Google's "straight, 0 m" placeholder
            // after a reroute; a step app's placeholder distance (notePlaceholderLocked). The cluster
            // keeps what it shows; after HOLD_MAX_MS (PLACEHOLDER_HOLD_MAX_MS) the frame goes anyway.
            String hold = null;
            if (event >= 0 && sMeters < 0) {
                hold = "await-distance";
            } else if (sDistJump) {
                hold = "distance-first";
            } else if (event == 14 && sMeters == 0) {
                hold = "straight-0";
            } else if (placeholderLocked()) {
                hold = "placeholder";
            }
            if (hold != null) {
                long n = now();
                if (sHoldSince == 0) sHoldSince = n;
                if (n - sHoldSince < ("placeholder".equals(hold) ? PLACEHOLDER_HOLD_MAX_MS : HOLD_MAX_MS)) {
                    sHold = hold;
                    sFrameHold = hold;
                    sSmoothTurnActive = false;
                    return;
                }
            } else {
                sHoldSince = 0;
            }

            // Before the turn's window: a flat card (the car's own where GPM's icon is another
            // picture), distance in the car's steps, no bar. Inside it the display starts at once.
            boolean inside = baseInside && inWindow(m, window);
            sInWindow = inside;
            if (!inside) {
                sWindowStarted = false;
                sBarSpanMeters = 0;
            }
            if (!inside) {
                if (adasNode != null && adasNode.branchCount > 0) {
                    if (event == 8 && (side == 1 || side == 2) && adasNode.hasDivergeOnSide(side)) {
                        sOutDisplayType = exitCard(side);
                    } else if (event == 9 && (side == 1 || side == 2) && adasNode.hasDivergeOnSide(side)) {
                        sOutDisplayType = (side == 2) ? 144 : 145;
                    } else if (event == 14 && (adasNode.divergeSide == 1 || adasNode.divergeSide == 2)) {
                        sOutDisplayType = (adasNode.divergeSide == 2) ? 146 : 148;
                    } else if (sCurrentEvent >= 0 && displayType >= 64) {
                        if (sEffCard > 0) sOutDisplayType = sEffCard;
                        else if (sEffIcon > 0) sOutDisplayType = sEffIcon;
                    }
                } else if (sCurrentEvent >= 0 && displayType >= 64) {
                    if (sEffCard > 0) sOutDisplayType = sEffCard;
                    else if (sEffIcon > 0) sOutDisplayType = sEffIcon;
                }
                sNearSide = 0;
                sOutBar = 0;
                sOutBarErr = NO_BAR_ERR;
                sTrapBar = 0;
                sSmoothTurnActive = false;
                float[] ahead = shownDisplayLocked(distance, scale);
                sOutDistance = ahead[0];
                sOutScale = (int) ahead[1];
                return;
            }

            // Inside the turn's window: latch this maneuver's window and freeway mode so speed dips don't drop it out
            boolean starting = !sWindowStarted;
            sWindowStarted = true;
            if (!held) {
                sNearEvent = event;
                sNearPictureSide = side;
            }
            if (window > sLatchedWindow) {
                sLatchedWindow = window;
            }
            if (!sKindDecided) {
                sLatchedFreeway = freeway;
                sLatchedOwnTurn = sOwnTurn && sAppKind == APP_STEPS;
                sKindDecided = true;
            }
            freeway = sLatchedFreeway;
            // By the app's own maneuver, as the ticks and the number have it: the car's map making it a
            // fork mid-countdown must not drop the stop-line offset from the bar alone
            boolean streetTurn = stopLineTurn(baseEvent, freeway);
            sNearSide = stopLineOffset(streetTurn);
            int adj = Math.max(0, m - sNearSide);

            // The turn frame's bar is in tenths (all it carries); the cluster fills it from the trap frame.
            // It starts full: its span is the distance at the start
            sBarFreeway = freeway;
            if (starting) sBarSpanMeters = barSpanFor(adj, freeway);
            sOutBar = barFor(adj, false, sBarFreeway, sBarSpanMeters);
            sOutBarErr = 0;
            sTrapBar = barFor(adj, isArSmoothEnabled(), sBarFreeway, sBarSpanMeters);

            // Number, bar, HUD and lane box follow the unified display value (28 m street stop-line offset + 15 km/h 0 ft gate).
            float[] shown = shownDisplayLocked(distance, scale);
            sOutDistance = shown[0];
            sOutScale = (int) shown[1];
            if (streetTurn && sOutScale == 3 && sOutDistance == 0.0f) {
                sZeroLatched = true;
            }
            sSmoothTurnActive = true;
            sSmoothInputScale = scale;
            sSmoothDistErr = distanceErr;
            sSmoothCombi = combiSideStreet;
            sSmoothLastDist = sOutDistance;
            sSmoothLastScale = sOutScale;
            sSmoothLastBar = sOutBar;

            // Maneuver type & direction mapping inside window:
            int outType = displayType;
            float outDir = direction;

            int keep = keepSplitLocked(baseEvent, baseSide);
            switch (keep != 0 ? 9 : event) {
                case 14: // STRAIGHT
                    if (isArForksEnabled()) {
                        outType = 13;
                        outDir = 0.0f;
                    } else if (side == 1 || side == 2) {
                        outType = displayType;
                        outDir = direction;
                    } else {
                        outType = 13;
                        outDir = 0.0f;
                    }
                    break;
                case 10: // MERGE
                    if (isArForksEnabled()) {
                        outType = 13;
                        outDir = 0.0f;
                    } else {
                        outType = displayType;
                        outDir = direction;
                    }
                    break;
                case 2: // NAME_CHANGE
                    if (isArForksEnabled()) {
                        outType = 13;
                        if (side == 2) {
                            outDir = 90.0f;
                        } else if (side == 1) {
                            outDir = 270.0f;
                        } else {
                            outDir = 0.0f;
                        }
                    } else if (side == 1 || side == 2) {
                        outType = displayType;
                        outDir = direction;
                    } else {
                        outType = 13;
                        outDir = 0.0f;
                    }
                    break;
                case 3: // SLIGHT_TURN
                    if (side == 2) {
                        outType = 13;
                        outDir = 45.0f;
                    } else if (side == 1) {
                        outType = 13;
                        outDir = 315.0f;
                    } else {
                        outType = displayType;
                        outDir = direction;
                    }
                    break;
                case 4: // TURN
                    if (side == 2) {
                        outType = 13;
                        outDir = 90.0f;
                    } else if (side == 1) {
                        outType = 13;
                        outDir = 270.0f;
                    } else {
                        outType = displayType;
                        outDir = direction;
                    }
                    break;
                case 5: // SHARP_TURN
                    if (side == 2) {
                        outType = 13;
                        outDir = 135.0f;
                    } else if (side == 1) {
                        outType = 13;
                        outDir = 225.0f;
                    } else {
                        outType = displayType;
                        outDir = direction;
                    }
                    break;
                case 6: // U_TURN
                    outType = 31;
                    if (side == 2) {
                        outDir = 90.0f;
                    } else {
                        outDir = 270.0f; // US default left
                    }
                    break;
                case 9: // FORK, and the phone's keep
                    if (isArForksEnabled()) {
                        outType = 25;
                        if (side == 2) {
                            outDir = 90.0f;
                        } else if (side == 1) {
                            outDir = 270.0f;
                        } else {
                            outDir = 0.0f;
                        }
                    } else {
                        outType = displayType;
                        outDir = direction;
                    }
                    break;
                case 7: // ON_RAMP
                    outType = 13;
                    if (side == 2) {
                        outDir = 45.0f;
                    } else if (side == 1) {
                        outDir = 315.0f;
                    } else {
                        outDir = 0.0f;
                    }
                    break;
                case 8: // OFF_RAMP
                    if (side == 2) {
                        outType = 17;
                        outDir = 90.0f;
                    } else if (side == 1) {
                        outType = 18;
                        outDir = 270.0f;
                    } else {
                        outType = displayType;
                        outDir = direction;
                    }
                    break;
                case 11: // ROUNDABOUT_ENTER
                case 12: // ROUNDABOUT_EXIT
                case 13: // ROUNDABOUT_ENTER_AND_EXIT
                    if (displayType >= 192 && displayType <= 203) {
                        outType = 33; // EXIT_ROUNDABOUT_TRS_LEFT (CW)
                        outDir = direction;
                    } else if (displayType >= 96 && displayType <= 107) {
                        outType = 32; // EXIT_ROUNDABOUT_TRS_RIGHT (CCW)
                        // The exit at the phone's angle on the 22.5-degree grid 32 draws, where the
                        // card's 45-degree direction is the one formatRoundabout gave with it
                        int exitDir = sLastRoundaboutExitDir;
                        outDir = (exitDir >= 0 && !sRoundaboutCw && direction == sLastRoundaboutDir)
                                ? exitDir : direction;
                    } else {
                        // No valid exit direction (entry-only 30/43/45, implausible exit/angle, or missing angle)
                        outType = sRoundaboutCw ? ROUNDABOUT_NO_EXIT_CW : ROUNDABOUT_NO_EXIT;
                        outDir = 0.0f;
                    }
                    break;
                case 19: // DESTINATION
                    if (m < 20) {
                        outType = 3; // ARRIVED
                        outDir = 0.0f;
                    } else {
                        outType = displayType;
                        outDir = direction;
                    }
                    sOutBar = 0;
                    sOutBarErr = NO_BAR_ERR;
                    sTrapBar = 0;
                    break;
                default:
                    outType = displayType;
                    outDir = direction;
                    break;
            }

            sOutDisplayType = outType;
            sOutDirection = outDir;
            sOutSideStreet = (outType < 64) ? 0 : 65535;
            sOutSideFrom = outType == 13 ? SIDE_FROM_NONE : null;
            if (adasNode != null && adasNode.branchCount > 0) {
                if (sOutDisplayType == 13 && (event == 2 || event == 14)) {
                    sOutSideStreet = adasNode.legMask;
                    sOutSideFrom = SIDE_FROM_MAP;
                } else if (sOutDisplayType == 13 && (event == 4 || event == 5)) {
                    if (adasNode.hasCrossOnSide(side)) {
                        sOutSideStreet = adasNode.legMask;
                        sOutSideFrom = SIDE_FROM_MAP;
                    }
                } else if (sOutDisplayType == 13 && event == 3) {
                    if (adasNode.hasDivergeOnSide(side) || adasNode.hasCrossOnSide(side)) {
                        sOutSideStreet = adasNode.legMask;
                        sOutSideFrom = SIDE_FROM_MAP;
                    } else if (side == 1 || side == 2) {
                        sOutSideStreet = side == 2 ? SLIGHT_SIDE_STREET_RIGHT : SLIGHT_SIDE_STREET_LEFT;
                        sOutSideFrom = SIDE_FROM_FIXED;
                    }
                }
            } else if (event == 3 && outType == 13 && (side == 1 || side == 2)) {
                // A slight turn: the road it leaves drawn going on straight,
                // the turn's own leg beside it (bits 0 and 2 right, 0 and 13 left; as the car's exit view 17)
                sOutSideStreet = side == 2 ? SLIGHT_SIDE_STREET_RIGHT : SLIGHT_SIDE_STREET_LEFT;
                sOutSideFrom = SIDE_FROM_FIXED;
            }
            // persist.eg.side_roads over the picture above (the car's map's): code 13 only
            if (outType == 13) applySideRoadsLocked(event, side, outDir);
        } catch (Throwable t) {
            sOutDisplayType = displayType;
            sOutSideStreet = sideStreet;
            sOutSideFrom = null;
            sOutDirection = direction;
            sOutDistance = distance;
            sOutScale = scale;
            sOutBar = bar;
            sOutBarErr = barErr;
            sHold = null;
            sFrameHold = null;
        }
    }

    /**
     * The distance as the turn display shows it, for the lane box and the HUD, so all three show the
     * same number in the same unit; GPM's own while the car-style format is off or no distance is known.
     */
    public static float shownDistance(float gpmDistance, int gpmUnit) {
        try {
            return shownDisplay(gpmDistance, gpmUnit)[0];
        } catch (Throwable t) {
            return gpmDistance;
        }
    }

    /** The unit (scale: 0 m, 1 km, 2 mi, 3 ft) to go with {@link #shownDistance}. */
    public static int shownUnit(int gpmUnit) {
        try {
            return (int) shownDisplay(0.0f, gpmUnit)[1];
        } catch (Throwable t) {
            return gpmUnit;
        }
    }

    public static int getTbtBarErr() { return sOutBarErr; }
    /** The frame's combined side street: GPM's own, or the probe's. */
    public static int getTbtCombi() { return sOutCombi; }
    public static boolean isHeld() { return sFrameHold != null; }
    /** True while a turn distance countdown is actively shown on the cluster (not idle, cleared, or recalculating). */
    public static synchronized boolean hasTurnCountdown() {
        return sCurrentEvent >= 0 && sMeters >= 0 && !sRecalculatingShown;
    }

    /** The current turn's display has started inside its window. */
    public static boolean windowStarted() {
        return sWindowStarted;
    }

    /** Guidance is active (status 1 or 3): LaneLogger's perf-stat lines are written only then. */
    static boolean guidanceActive() {
        return sGuidanceActive;
    }

    /** The maneuver's count (see sManeuverGen), read without the lock. */
    static int maneuverGen() {
        return sManeuverGen;
    }

    /**
     * What the car's junction is judged against, read at once: {Google's metres, the maneuver's
     * count, the display's metres}. Unlike laneTurn() it's known while the next maneuver's distance
     * has come before the maneuver (a distance jump starts a new count, so a verdict on it is the
     * new maneuver's). Null with no distance yet, Google's "straight, 0 m" placeholder after a
     * reroute, or "Recalculating..." showing.
     */
    static synchronized int[] turnMeters() {
        int event = sCurrentEvent >= 0 && sEffEvent >= 0 ? sEffEvent : sCurrentEvent;
        if (sCurrentEvent < 0 || sMeters < 0 || sRecalculatingShown || (event == 14 && sMeters == 0)) return null;
        return new int[]{sMeters, sManeuverGen, displayMetersLocked()};
    }

    /**
     * The maneuver the car's lanes are judged against and may be coloured for, read at once:
     * {event the display follows, side, Google's metres, the maneuver's count (sManeuverGen),
     * the display's metres, the phone's keep (sKeep: 1 left, 2 right, 0 none)}; null while that
     * distance isn't the maneuver's (a new maneuver before its distance, the next maneuver's
     * distance first) or "Recalculating..." shows.
     */
    static synchronized int[] laneTurn() {
        if (sCurrentEvent < 0 || sMeters < 0 || sDistJump || sRecalculatingShown) return null;
        int event = sEffEvent >= 0 ? sEffEvent : sCurrentEvent;
        return new int[]{event, sCurrentSide, sMeters, sManeuverGen, displayMetersLocked(), event == 3 ? sKeep : 0};
    }
    // --- The app's distance to the turn as a range (LaneLogger.rangeVerdict, for an app without lanes) ---
    //
    // An app may send, as its metres, the distance it displays: a step of 0.1 mi is 161 m. Its value
    // covers a range then, and which one depends on how the app rounds (down, to the nearest, or up).
    // A step down seen right after the reading before it (a step edge) places the turn better: the car's
    // speed carries it on from there. Where in a step the app's value drops is learned from the app
    // itself: from a step edge and the same turn's next fine reading.

    /** A display step wider than this makes the app's distance a range (tenths of a mile or km, not feet). */
    static final float COARSE_STEP_M = 50.0f;
    /** A step down counts as a step edge when the reading before it came at most this long before. */
    static final long EDGE_BRACKET_MS = 2500L;
    /** What a step edge's distance may be off by, besides what the car went between the two readings. */
    static final float EDGE_TOL_M = 15.0f;
    /** And per metre the car's speed carries it on (the speed reads a few per cent off). */
    static final float EDGE_TOL_PER_M = 0.05f;
    /** Two learned roundings (shares of a step) agree within this. */
    static final float ROUNDING_AGREE = 0.25f;
    /**
     * The rounding the countdown starts from until the app's own is learned, which takes two agreeing
     * step edges that a drive may never give. The roundings learned on recorded drives were mostly
     * 0.84-0.95. An app that rounds to the nearest or up reads long by the difference (at most this
     * share of a step) until its own is learned; the range (turnRange) waits for the app's own.
     */
    static final float ROUNDING_START = 0.85f;

    private static final Object TRAVEL_LOCK = new Object();
    /** The distance driven, from the car's speed (it reports a change only), and its count of breaks. */
    private static double sTravelM = 0.0;
    private static float sTravelSpeed = -1.0f;
    private static long sTravelTime = 0;
    private static int sTravelBreak = 0;

    /** The app's last reading: its display value, unit, time, maneuver and whether it was a range. */
    private static int sReadDisp = -1, sReadUnit = -1, sReadGen = Integer.MIN_VALUE, sReadMeters = -1;
    private static long sReadTime = 0;
    private static boolean sReadCoarse = false;
    /** The maneuver's first distance holds nothing until the distance changes if it was 0 or the last maneuver's. */
    private static int sFirstGen = Integer.MIN_VALUE, sFirstMeters = -1;
    private static boolean sFirstPlaceholder = false, sFirstMoved = false;
    /** The last step edge: the maneuver, the value it stepped down to (display and metres), the step, travel then. */
    private static int sEdgeGen = Integer.MIN_VALUE, sEdgeDisp = -1, sEdgeUnit = -1, sEdgeBreak = 0;
    private static float sEdgeX = 0.0f, sEdgeStep = 0.0f, sEdgeSlack = 0.0f;
    private static double sEdgeTravel = 0.0;
    private static boolean sEdgeTaught = false;
    /** The app's last two roundings learned (where in a step its value drops: 0 up, 0.5 nearest, 1 down). */
    private static float sRoundingA = Float.NaN, sRoundingB = Float.NaN;

    // What the app sends as its metres, for the guidance: its displayed distance (a display-step app,
    // whose distance is a range) or exact metres. Only readings in miles tell (units 4 and 5, the ones
    // measured; an app in other units stays unknown), and neither a placeholder nor a repeat of the
    // last value counts, nor a value off the display's own step. Exact once EXACT_READINGS such
    // readings weren't the display value (and then for the rest of the guidance); in steps once
    // STEPS_READINGS were and none wasn't yet; unknown before.
    // An exact app's value lands on the display value now and then (within 2 m of a 161 m step): a
    // reading that isn't takes it out of "in steps" at once.
    public static final int APP_UNKNOWN = 0, APP_STEPS = 1, APP_EXACT = 2;
    /** Readings not on the display value it takes to call the app exact. */
    static final int EXACT_READINGS = 2;
    /** Readings on the display value, each a different value, it takes to call the app in steps. */
    static final int STEPS_READINGS = 2;
    private static volatile int sAppKind = APP_UNKNOWN;
    private static int sStepReadings = 0, sExactReadings = 0, sKindMeters = -1;

    // An app in steps that counts to its own turn point (sOwnTurn): its feet come in 100 ft steps
    // above 500 ft, or 10 ft steps under 100 ft (20, 30, 40...), where the others count in 25 ft
    // steps to 500 ft. Its turns get no stop-line offset, so the cluster shows its own numbers
    // (its 100 ft is 100 ft, not 10 ft). Kept for the guidance while the app is in steps, cleared by
    // an exact reading or one in 25 ft steps; each turn takes it when its display starts
    // (sLatchedOwnTurn, with its kind), so the number never jumps up mid-countdown.
    private static volatile boolean sOwnTurn = false;
    private static volatile boolean sLatchedOwnTurn = false;

    // A placeholder distance from an app in steps: at a new maneuver, 0 m, or the last maneuver's
    // last distance when that was within PLACEHOLDER_NEAR_M (the turn just made); within a
    // maneuver, 0 m from farther than the car can have gone since the last reading. The frame
    // waits for a real distance (hold "placeholder", at most PLACEHOLDER_HOLD_MAX_MS from the start
    // of the hold) and the cluster keeps what it shows. An exact app, or one not known yet, never.
    static final float PLACEHOLDER_NEAR_M = 50.0f;
    /** A drop to 0 m counts as a placeholder when the last reading less the car's travel since is more than this. */
    static final float PLACEHOLDER_DROP_M = 50.0f;
    public static final long PLACEHOLDER_HOLD_MAX_MS = 2500;
    private static volatile boolean sPhActive = false;
    private static volatile int sPhGen = Integer.MIN_VALUE, sPhMeters = -1;
    private static double sReadTravel = Double.NaN;
    /** The distance driven when the app's reading last changed, and the count of gaps in it then: one it repeats isn't new. */
    private static double sChangeTravel = Double.NaN;
    private static int sChangeBreak = 0;

    static void travelOnSpeed(float mps, long now) {
        synchronized (TRAVEL_LOCK) {
            long dt = now - sTravelTime;
            if (sTravelSpeed >= 0.0f && dt >= 0 && dt <= CAR_SPEED_FRESH_MS) {
                sTravelM += sTravelSpeed * dt / 1000.0;
            } else {
                sTravelBreak++;
            }
            if (mps < 0.0f) sTravelBreak++;
            sTravelSpeed = mps;
            sTravelTime = now;
        }
    }

    /** For LaneLogger: the distance driven by now (travelNow), and the count of gaps in it (travelBreak). */
    static double travel() {
        return travelNow(now());
    }

    static int travelGaps() {
        return travelBreak();
    }

    /** The distance driven by now, or NaN while the car's speed isn't known (or its unit isn't checked). */
    private static double travelNow(long now) {
        ensureSpeedUnitLoaded();
        if (!sCarSpeedUnitOk) return Double.NaN;
        synchronized (TRAVEL_LOCK) {
            long dt = now - sTravelTime;
            if (sTravelSpeed < 0.0f || dt < 0 || dt > CAR_SPEED_FRESH_MS) return Double.NaN;
            return sTravelM + sTravelSpeed * dt / 1000.0;
        }
    }

    private static float travelSpeed() {
        synchronized (TRAVEL_LOCK) {
            return Math.max(0.0f, sTravelSpeed);
        }
    }

    private static int travelBreak() {
        synchronized (TRAVEL_LOCK) {
            return sTravelBreak;
        }
    }

    /** A display value (displayDist: thousandths of displayUnit, Android Auto's units) in metres; NaN for an unknown unit. */
    static float displayToMeters(int displayDist, int displayUnit) {
        switch (displayUnit) {
            case 1: return displayDist / 1000.0f;
            case 2:
            case 3: return displayDist;
            case 4:
            case 5: return displayDist * 1.609344f;
            case 6: return displayDist * 0.0003048f;
            case 7: return displayDist * 0.0009144f;
            default: return Float.NaN;
        }
    }

    /** The display's step at a value, in metres: a tenth of a mile or km, a whole one from 10, feet or yards by 50 or 100. */
    static float displayStep(int displayDist, int displayUnit) {
        switch (displayUnit) {
            case 1: return displayDist % 100000 == 0 ? 100.0f : displayDist % 50000 == 0 ? 50.0f : 10.0f;
            case 2:
            case 3: return displayDist >= 10000 ? 1000.0f : 100.0f;
            case 4:
            case 5: return displayDist >= 10000 ? 1609.344f : 160.9344f;
            case 6: return displayDist % 100000 == 0 ? 30.48f : 15.24f;
            case 7: return displayDist % 100000 == 0 ? 91.44f : 45.72f;
            default: return Float.NaN;
        }
    }

    /** The app's metres are its display value, in steps wider than COARSE_STEP_M. */
    static boolean coarseReading(int meters, int displayDist, int displayUnit) {
        float x = displayToMeters(displayDist, displayUnit);
        return displayDist > 0 && !Float.isNaN(x) && Math.abs(meters - x) <= 2.0f
                && displayStep(displayDist, displayUnit) > COARSE_STEP_M;
    }

    /** The app's learned rounding: its last two, when they agree; NaN until then. */
    static float learnedRounding() {
        float a = sRoundingA, b = sRoundingB;
        if (Float.isNaN(a) || Float.isNaN(b) || Math.abs(a - b) > ROUNDING_AGREE) return Float.NaN;
        return (a + b) / 2.0f;
    }

    /** The countdown's rounding: ROUNDING_START until the app's last two are learned, then learnedRounding. */
    static float countdownRounding() {
        if (Float.isNaN(sRoundingA) || Float.isNaN(sRoundingB)) return ROUNDING_START;
        return learnedRounding();
    }

    private static void clearReadingsLocked() {
        sReadDisp = -1;
        sReadUnit = -1;
        sReadGen = Integer.MIN_VALUE;
        sReadMeters = -1;
        sReadCoarse = false;
        sFirstGen = Integer.MIN_VALUE;
        sFirstPlaceholder = false;
        sEdgeGen = Integer.MIN_VALUE;
        sRoundingA = Float.NaN;
        sRoundingB = Float.NaN;
        sAppKind = APP_UNKNOWN;
        sStepReadings = 0;
        sExactReadings = 0;
        sKindMeters = -1;
        sOwnTurn = false;
        sLatchedOwnTurn = false;
        sPhActive = false;
        sPhGen = Integer.MIN_VALUE;
        sPhMeters = -1;
        sReadTravel = Double.NaN;
        sChangeTravel = Double.NaN;
    }

    /** One reading toward the app's kind (sAppKind): only a reading in wide steps that is neither a placeholder nor a repeat. */
    private static void noteAppKindLocked(int meters, int displayDist, int displayUnit, boolean coarse, boolean placeholder) {
        if (sAppKind == APP_EXACT || placeholder || meters <= 0 || displayDist <= 0 || meters == sKindMeters) return;
        // Only miles in tenths tell (units 4 and 5): a displayed value sits on its step (tenths, or whole
        // miles from 10); one off it was never displayed
        if (displayUnit != 4 && displayUnit != 5) return;
        if (displayDist % (displayDist >= 10000 ? 1000 : 100) != 0) return;
        sKindMeters = meters;
        if (coarse) {
            sStepReadings++;
        } else {
            sExactReadings++;
        }
        int was = sAppKind;
        if (sExactReadings >= EXACT_READINGS) {
            sAppKind = APP_EXACT;
        } else if (sStepReadings >= STEPS_READINGS && sExactReadings == 0) {
            sAppKind = APP_STEPS;
        } else {
            sAppKind = APP_UNKNOWN;
        }
        if (sAppKind != was) {
            LaneLogger.logAppKind(sAppKind == APP_STEPS ? "steps" : sAppKind == APP_EXACT ? "exact" : "unknown",
                    sStepReadings, sExactReadings);
        }
    }

    /** The reading (sRead* still the last one's) toward a placeholder (sPhActive); see PLACEHOLDER_NEAR_M. */
    private static void notePlaceholderLocked(int meters, int gen, long now) {
        if (sPhActive && (gen != sPhGen || meters != sPhMeters)) sPhActive = false;
        if (sAppKind != APP_STEPS) return;
        boolean ph;
        if (gen != sReadGen) {
            ph = meters == 0 || (sReadMeters >= 0 && meters == sReadMeters && sReadMeters <= PLACEHOLDER_NEAR_M);
        } else if (meters == 0 && sReadMeters > 0) {
            double travel = travelNow(now);
            double gone = Double.isNaN(travel) || Double.isNaN(sReadTravel) ? 0.0 : Math.max(0.0, travel - sReadTravel);
            ph = sReadMeters - gone > PLACEHOLDER_DROP_M;
        } else {
            ph = false;
        }
        if (ph) {
            sPhActive = true;
            sPhGen = gen;
            sPhMeters = meters;
        }
    }

    /**
     * A display-step app's distance between its steps (APP_STEPS, a coarse reading): after a step
     * edge to the value it shows, where the turn was at the edge (the value plus the countdown's
     * part of a step, countdownRounding) less the car's travel since; never below where the value
     * would have dropped. NaN otherwise (and while the app's last two roundings disagree): the app's
     * value then stands, as its display does.
     */
    private static float stepsEstimateLocked() {
        if (sAppKind != APP_STEPS || sMeters < 0 || !coarseReading(sMeters, sDisplayDist, sDisplayUnit)) return Float.NaN;
        if (sEdgeGen != sManeuverGen || sEdgeDisp != sDisplayDist || sEdgeUnit != sDisplayUnit) return Float.NaN;
        float f = countdownRounding();
        if (Float.isNaN(f)) return Float.NaN;
        double travel = travelNow(now());
        if (Double.isNaN(travel) || travelBreak() != sEdgeBreak) return Float.NaN;
        float d = (float) Math.max(0.0, travel - sEdgeTravel);
        return Math.max(Math.max(0.0f, sEdgeX + (f - 1.0f) * sEdgeStep), sEdgeX + f * sEdgeStep - d);
    }

    /**
     * The nearest the turn can be at a reading, whichever way the app rounds: its metres, or a step
     * less when they are its displayed value (an app in steps; one not known yet only in wide steps).
     */
    private static int leastMetersLocked(int meters, int displayDist, int displayUnit) {
        if (sAppKind == APP_EXACT || displayDist <= 0) return meters;
        float x = displayToMeters(displayDist, displayUnit);
        float step = displayStep(displayDist, displayUnit);
        if (Float.isNaN(x) || Float.isNaN(step) || Math.abs(meters - x) > 2.0f) return meters;
        if (sAppKind != APP_STEPS && step <= COARSE_STEP_M) return meters;
        return Math.max(0, Math.round(meters - step));
    }

    /** A reading the app displays in wide steps (coarseReading), on one of them: from an app in steps, or one not known yet. */
    private static boolean wideStepLocked(int meters, int displayDist, int displayUnit) {
        return sAppKind != APP_EXACT && coarseReading(meters, displayDist, displayUnit)
                && displayDist % (displayDist >= 10000 ? 1000 : 100) == 0;
    }

    /** For tests: stepsEstimateLocked. */
    public static synchronized float stepsEstimateForTest() {
        return stepsEstimateLocked();
    }

    /** For tests: a placeholder distance is being held for. */
    public static synchronized boolean placeholderForTest() {
        return placeholderLocked();
    }

    /** The distance now is a placeholder (notePlaceholderLocked), not the turn's own. */
    private static boolean placeholderLocked() {
        return sPhActive && sPhGen == sManeuverGen && sMeters == sPhMeters;
    }

    /** The app sends its displayed distance as its metres, in steps (sAppKind): its placeholders are held. */
    public static boolean appInSteps() {
        return sAppKind == APP_STEPS;
    }

    /** For tests: the app's kind, APP_UNKNOWN, APP_STEPS or APP_EXACT. */
    public static int appKindForTest() {
        return sAppKind;
    }

    /**
     * The app's reading as onNextTurnDistance took it (sManeuverGen already the reading's): the
     * maneuver's placeholder, a step edge, and the rounding a step edge and the same turn's next fine
     * reading show.
     */
    private static void noteReadingLocked(int meters, int displayDist, int displayUnit) {
        long now = now();
        int gen = sManeuverGen;
        boolean coarse = coarseReading(meters, displayDist, displayUnit);
        if (gen != sFirstGen) {
            sFirstGen = gen;
            sFirstMeters = meters;
            sFirstPlaceholder = meters == 0 || (sReadMeters >= 0 && meters == sReadMeters);
            sFirstMoved = false;
        } else if (meters != sFirstMeters) {
            sFirstMoved = true;
        }
        boolean placeholder = sFirstPlaceholder && !sFirstMoved;
        noteAppKindLocked(meters, displayDist, displayUnit, coarse, placeholder);
        if (sAppKind == APP_EXACT) {
            sOwnTurn = false;
        } else if (sAppKind == APP_STEPS && !placeholder
                && Math.abs(meters - displayToMeters(displayDist, displayUnit)) <= 2.0f) {
            if (ownTurnSteps(displayDist, displayUnit)) sOwnTurn = true;
            else if (quarterSteps(displayDist, displayUnit)) sOwnTurn = false;
        }
        notePlaceholderLocked(meters, gen, now);
        if (coarse && !placeholder && sReadCoarse && gen == sReadGen && displayUnit == sReadUnit
                && now - sReadTime <= EDGE_BRACKET_MS) {
            float x = displayToMeters(displayDist, displayUnit);
            float step = displayStep(displayDist, displayUnit);
            float prev = displayToMeters(sReadDisp, sReadUnit);
            double travel = travelNow(now);
            if (Math.abs(prev - x - step) < 1.0f && !Double.isNaN(travel)) {
                sEdgeGen = gen;
                sEdgeDisp = displayDist;
                sEdgeUnit = displayUnit;
                sEdgeX = x;
                sEdgeStep = step;
                sEdgeTravel = travel;
                sEdgeBreak = travelBreak();
                sEdgeSlack = travelSpeed() * (now - sReadTime) / 1000.0f;
                sEdgeTaught = false;
            }
        } else if (!coarse && !placeholder && meters > 0 && sEdgeGen == gen && !sEdgeTaught) {
            sEdgeTaught = true;
            double travel = travelNow(now);
            if (!Double.isNaN(travel) && travelBreak() == sEdgeBreak) {
                // Where in the step the value dropped (read up to the edge's slack and a fine step late); a turn
                // other than the edge's (a step or more off) teaches nothing
                float atEdge = (float) (meters + (travel - sEdgeTravel)) - sEdgeX;
                if (atEdge >= -(sEdgeSlack + EDGE_TOL_M) && atEdge <= sEdgeStep + EDGE_TOL_M) {
                    sRoundingA = sRoundingB;
                    sRoundingB = Math.max(0.0f, Math.min(1.0f, atEdge / sEdgeStep));
                }
            }
        }
        sReadDisp = displayDist;
        sReadUnit = displayUnit;
        if (gen != sReadGen || meters != sReadMeters) {
            // The gaps first: one that opens in between then leaves the travel untold, not a wrong one
            sChangeBreak = travelBreak();
            sChangeTravel = travelNow(now);
        }
        sReadGen = gen;
        sReadMeters = meters;
        sReadTime = now;
        sReadCoarse = coarse;
        sReadTravel = travelNow(now);
    }

    /** The distance driven since the app's reading last changed, or NaN when it can't be told. */
    private static float sinceReadingLocked() {
        if (sReadGen != sManeuverGen || sReadMeters != sMeters || Double.isNaN(sChangeTravel)) return Float.NaN;
        double travel = travelNow(now());
        if (Double.isNaN(travel) || travelBreak() != sChangeBreak) return Float.NaN;
        return (float) Math.max(0.0, travel - sChangeTravel);
    }

    /**
     * The app's distance to the turn, read at once: {low, high, 1 when it is the app's own exact or
     * fine reading (low = high = its metres) else 0, the maneuver's count, where the turn
     * is now as one point, NaN when it can't be told: a fine reading less the car's travel since, or
     * after a step edge the countdown's (stepsEstimateLocked) once the app's own rounding is
     * learned}. A display-step distance X (step s) is [X - s, X + s], whichever way the app rounds; after a step edge to X, the car's
     * travel since then narrows it (to a step's width, or to about EDGE_TOL_M once the app's rounding
     * is learned). Null when turnMeters() is, and while the maneuver's first distance is a
     * placeholder (0, or the last maneuver's) that hasn't changed yet.
     */
    static synchronized float[] turnRange() {
        int event = sCurrentEvent >= 0 && sEffEvent >= 0 ? sEffEvent : sCurrentEvent;
        if (sCurrentEvent < 0 || sMeters < 0 || sRecalculatingShown || (event == 14 && sMeters == 0)) return null;
        if (sFirstGen == sManeuverGen && sFirstPlaceholder && !sFirstMoved) return null;
        float m = sMeters;
        if (!coarseReading(sMeters, sDisplayDist, sDisplayUnit)) {
            return new float[]{m, m, 1.0f, sManeuverGen, m - sinceReadingLocked()};
        }
        float x = displayToMeters(sDisplayDist, sDisplayUnit);
        float step = displayStep(sDisplayDist, sDisplayUnit);
        float lo = x - step, hi = x + step;
        if (sEdgeGen == sManeuverGen && sEdgeDisp == sDisplayDist && sEdgeUnit == sDisplayUnit) {
            double travel = travelNow(now());
            if (!Double.isNaN(travel) && travelBreak() == sEdgeBreak) {
                float d = (float) Math.max(0.0, travel - sEdgeTravel);
                float f = learnedRounding();
                float fLo = Float.isNaN(f) ? 0.0f : f, fHi = Float.isNaN(f) ? 1.0f : f;
                float tol = EDGE_TOL_M + EDGE_TOL_PER_M * d;
                float eLo = x + fLo * step - sEdgeSlack - tol - d, eHi = x + fHi * step + tol - d;
                if (eLo <= hi && eHi >= lo) {
                    lo = Math.max(lo, eLo);
                    hi = Math.min(hi, eHi);
                }
            }
        }
        float point = Float.isNaN(learnedRounding()) ? Float.NaN : stepsEstimateLocked();
        return new float[]{lo, hi, 0.0f, sManeuverGen, point};
    }

    /** For tests: turnRange, the app's learned rounding (learnedRounding), and a fresh start for the travel. */
    public static float[] turnRangeForTest() {
        return turnRange();
    }

    public static float learnedRoundingForTest() {
        return learnedRounding();
    }

    public static float roundingStartForTest() {
        return ROUNDING_START;
    }

    public static void resetTravelForTest() {
        synchronized (TRAVEL_LOCK) {
            sTravelM = 0.0;
            sTravelSpeed = -1.0f;
            sTravelTime = 0;
            sTravelBreak = 0;
        }
    }

    public static boolean isHoldPending() {
        if (!isArHudEnabled()) return false;
        if (sHold != null) return true;
        boolean placeholder = sPhActive && sPhGen == sManeuverGen && sMeters == sPhMeters;
        if (sHoldSince > 0 && now() - sHoldSince >= (placeholder ? PLACEHOLDER_HOLD_MAX_MS : HOLD_MAX_MS)) return false;
        int event = sCurrentEvent >= 0 && sEffEvent >= 0 ? sEffEvent : sCurrentEvent;
        return sDistJump || (event >= 0 && sMeters < 0) || (event == 14 && sMeters == 0) || placeholder;
    }
    public static int hudType(int gpmDisplayType) {
        if (sGuidanceActive && sProbeCode >= 0) return sProbeCode;
        if (!isArHudEnabled() || sCurrentEvent < 0 || sEffIcon <= 0) return gpmDisplayType;
        return sEffIcon;
    }
    public static String getHoldForTest() { return sHold; }
    public static int getTrapBarForTest() { return sTrapBar; }

    public static int getTbtDisplayType() { return sOutDisplayType; }
    public static int getTbtSideStreet() { return sOutSideStreet; }
    /** Where the last frame's SIDE came from (SIDE_FROM_*), on a code-13 frame of the car-style format; else null. */
    public static String getTbtSideFrom() { return sOutSideFrom; }
    public static float getTbtDirection() { return sOutDirection; }
    public static float getTbtDistance() { return sOutDistance; }
    public static boolean isCarSpeedUnitOkForTest() {
        ensureSpeedUnitLoaded();
        return sCarSpeedUnitOk;
    }
    /** The distance check's last spans: { too high, too low, spans counted } (tests). */
    public static synchronized int[] revokeSpansForTest() {
        return new int[] { Integer.bitCount(sRevokeHigh), Integer.bitCount(sRevokeLow), sRevokeSpanCount };
    }
    /** The unit check's state as it stands, without loading the file (tests). */
    public static boolean carSpeedUnitOkNoLoadForTest() {
        return sCarSpeedUnitOk;
    }
    public static synchronized void setSpeedUnitDirForTest(File dir) {
        sSpeedUnitDirForTest = dir;
        sSpeedUnitLoaded = false;
    }
    public static int getTbtScale() { return sOutScale; }
    public static int getTbtBar() { return sOutBar; }

    // Testing accessors
    public static int getRememberedRoundaboutIcon() {
        return sRememberedRoundaboutIcon;
    }

    public static int getRememberedRoundaboutDir() {
        return sRememberedRoundaboutDir;
    }

    public static void setArHudFlagForTest(boolean enabled) {
        sArHudFlagCache = enabled;
        sLastArHudCheckTime = Long.MAX_VALUE / 4;
    }

    public static int rawTypeForTest(int event) {
        return rawTypeFor(event);
    }

    public static int keepForTest() {
        return sKeep;
    }

    public static int[] laneTurnForTest() {
        return laneTurn();
    }

    public static void setArSmoothFlagForTest(boolean enabled) {
        sArSmoothForTest = enabled;
    }

    public static void setAdasEnabledForTest(Boolean enabled) {
        sAdasClusterOverrideForTest = enabled;
    }

    public static void resetFlagCachesForTest() {
        sLastArHudCheckTime = Long.MIN_VALUE / 4;
        sLastSettingsCheckTime = Long.MIN_VALUE / 4;
        sLastSideRoadsCheckTime = Long.MIN_VALUE / 4;
        sArSmoothForTest = null;
    }

    /** Clears the trap, hold and repeat state between tests. */
    public static synchronized void resetTrapForTest() {
        sAppKind = APP_UNKNOWN;
        sStepReadings = 0;
        sExactReadings = 0;
        sKindMeters = -1;
        sOwnTurn = false;
        sLatchedOwnTurn = false;
        sPhActive = false;
        sPhGen = Integer.MIN_VALUE;
        sPhMeters = -1;
        sCarTrap = null;
        sCarTrapTime = 0;
        sCarTrapUp = 0;
        sLastTrapSent = -1;
        sLastTrapTime = 0;
        sTrapBar = 0;
        sTrapWaitLogged = false;
        sHold = null;
        sFrameHold = null;
        sHoldSince = 0;
        sDistJump = false;
        sRecentSpeed = -1.0f;
        sLatchedWindow = 0;
        sInWindow = false;
        sLatchedFreeway = false;
        sKindDecided = false;
        sAboveShownReports = 0;
        sWindowStarted = false;
        sBarSpanMeters = 0;
        sBarFreeway = false;
        sNearSide = 0;
        sRememberedRoundaboutIcon = 0;
        sRememberedRoundaboutDir = 0;
        sRememberedRoundaboutExit = -1;
        sLastRoundaboutDir = 0;
        sRememberedRoundaboutExitDir = -1;
        sLastRoundaboutExitDir = -1;
        sCurrentTurnNumber = -1;
        sRawType = -1;
        sRawExit = -1;
        sRawAngle = -1;
        sRawTime = Long.MIN_VALUE / 4;
        sEffEvent = -1;
        sEffIcon = 0;
        sEffCard = 0;
        sRoundaboutCw = false;
        sKeep = 0;
        sLastType = Integer.MIN_VALUE;
        sLastFrameTime = 0;
        sCarSpeedMps = -1.0f;
        sCarSpeedTime = 0;
        sCarSpeedHistory = 0;
        sRevokeNavM = 0; sRevokeCarM = 0;
        sRevokeHigh = 0; sRevokeLow = 0; sRevokeSpanCount = 0;
        sCarSpeedHistoryCount = 0;
        sCarSpeedUnitOk = false;
        sSpeedUnitLoaded = false;
        sEstMetersFloat = -1.0f;
        sEstLastTickTime = 0;
        sZeroLatched = false;
        sSmoothTurnActive = false;
        sSmoothInputScale = 0;
        sSmoothDistErr = 0;
        sSmoothCombi = 0;
        sSmoothLastDist = -1.0f;
        sSmoothLastScale = -1;
        sSmoothLastBar = -1;
        clearAdasHorizonLocked();
        sAdasClusterOverrideForTest = null;
    }

    public static void setMockNowForTest(Long nowMs) {
        sMockNow = nowMs;
    }

    public static void setSmoothHandlerForTest(Handler handler, NavigationCluster cluster) {
        sHandler = handler;
        sCluster = cluster;
    }

    public static float getCurrentPace() {
        return sCurrentPace;
    }

    public static int getLastSentEstimatedMeters() {
        return sLastSentEstimatedMeters;
    }

    public static boolean isSmoothTicking() {
        return sSmoothRunnable != null;
    }

    public static Runnable getSmoothRunnableForTest() {
        return sSmoothRunnable;
    }
}
