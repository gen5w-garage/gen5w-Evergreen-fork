#!/usr/bin/env python3
"""Apply Evergreen's HUD / turn-by-turn smali edits to a base smali tree.

usage: patch_hud_smali.py gpm|navi <base tree> <classes smali> <out tree>
       patch_hud_smali.py check-names <GPM tree>   (only the check of the names sent;
                                                    run on the EV tree, built from ours)

  gpm   HKMC_GPM (Android Auto): AR HUD turn format, roundabout icons, no
        spinner (type 65) fallback, ahead icons with angle, car lane layout
        at matching junctions, smooth distance, the
        turn-by-turn / cluster logger, the connection timing behind
        persist.eg.aa_link (AaLink: for wireless sessions an 8 s ping
        timeout and a 1 s wait before a reconnect after a connection
        error, up to 6 unacknowledged video frames), H.265 video offered
        behind persist.eg.aa_hevc (AaHevc: once the library and a decoder
        test at GPM's start say it can be decoded), music back after a
        dropped session (MediaResume), and the custom key's connectivity
        pop-over closed when GPM brought AA forward for that press
        (ConnectivityKey).
  navi  HKMC_Navi_ExSL (car navigation): its own logger for the cluster
        calls, and the lane frame (0x17ef) and remaining distance it still
        mutes under phone guidance handed to that logger, which passes the
        car's lane layout on to GPM; and, logged only while debug.eg.adas_log
        is 1, the driver-assist map feed (NativeCall's sendClusterADAS*).

<base tree> is `baksmali d --api 18` of the turn-by-turn dex the patch set
held before this work (src/hud/build.sh makes it; see notes/hud-build.md).
<classes smali> is our compiled Java (src/hud/<app>/src, built by
src/hud/build.sh). <out tree> is recreated from <base tree> on every run, so
re-running is safe. The EV build is this gpm tree plus
ev/tools/patch_gpm_smali.py, unchanged.

Every edit is anchored inside one method: the `.method` line must occur
exactly once in the class, and the anchor text exactly once in that method.
A method we replace or wrap whole is checked by the sha256 of its base text,
so no base code is copied here. A failed check stops the run, as does a class we
install that already exists, a call into our classes that names a method they
don't have, a method or field of the app's own classes that an edit names and
the base doesn't have, a call left to an app method an edit took out, or a call
from our classes into the app's own classes that the base doesn't have (each
would only fail on the car).
"""

import hashlib
import re
import shutil
import sys
from pathlib import Path


class Edit:
    def __init__(self, method, old, new, sha256=None, rename=None):
        self.method, self.old, self.new, self.sha256, self.rename = method, old, new, sha256, rename


def ins_before(method, anchor, text):
    return Edit(method, anchor, text + anchor)


def ins_after(method, anchor, text):
    return Edit(method, anchor, anchor + text)


def replace(method, old, new):
    return Edit(method, old, new)


def replace_method(method, sha256, new):
    """Replace the whole method (base text must hash to sha256) with new."""
    return Edit(method, None, new, sha256)


def wrap_method(method, sha256, rename, new):
    """Keep the base method (its text must hash to sha256) as the .method line
    rename, and put new (the method taking its name, which may call it) ahead."""
    return Edit(method, None, new, sha256, rename)


GPM_PKG = "Lcom/google/android/projection/sink/navigation/"
NAVI_PKG = "Lcom/mnsoft/navi/d/"

# Connection timing (AaLink, switch aa_link): each hook passes GPM's own value
# through AaLink, which gives it back unchanged unless the switch is 1. Each
# inserts one call and its move-result after the instruction that loads the
# value; nothing of GPM's is changed or removed.
AA_LINK = "Lcom/google/android/projection/sink/navigation/AaLink;"

# GalReceiver.init: a wireless session's ping timeout (start mode 2) into
# mPingTimeoutMs. PeriodicPingChecker ends the session when an answer is that
# late. The wired branch (start mode 1) is not touched.
PING_WIRELESS = ("""\
    const/4 v2, 0x2

    if-ne v1, v2, :cond_1d5

    const-wide/16 v1, 0xbb8
""", """
    iput-wide v1, p0, Lcom/google/android/projection/protocol/GalReceiver;->mPingTimeoutMs:J
""")

# ConnectionHandler.handleMessage, after a wireless connection error: the wait
# passed to sendWifiReconnectMessage before it tries again.
WIFI_RETRY = ("""\
    const-string v4, "Connection Error - retry Wireless connection"

    invoke-static {v0, v4}, Lcom/google/android/projection/sink/c/k;->d(Ljava/lang/String;Ljava/lang/String;)V

    iget-object v0, p0, Lcom/google/android/projection/service/GalReceiverService$ConnectionHandler;->this$0:Lcom/google/android/projection/service/GalReceiverService;

    const/16 v4, 0xbb8
""", """
    # invokes: Lcom/google/android/projection/service/GalReceiverService;->sendWifiReconnectMessage(I)V
    invoke-static {v0, v4}, Lcom/google/android/projection/service/GalReceiverService;->access$6700(Lcom/google/android/projection/service/GalReceiverService;I)V
""")

# VideoSink.init: how many video frames may wait for the phone's acknowledgement.
MAX_UNACKED = ("""\
    const/4 v0, 0x4
""", """
    invoke-virtual {p0, v0}, Lcom/google/android/projection/protocol/VideoSink;->nativeSetMaxUnackedFrames(I)V
""")


def pass_through(method, anchor, call, wide=False):
    """Between the two halves of anchor: GPM's value (v<n>, or the pair from
    v<n>) through call, back into the same register."""
    load, use = anchor
    reg = load.split()[-2].rstrip(",")
    regs = f"{reg}, v{int(reg[1:]) + 1}" if wide else reg
    return replace(method, load + use, load + f"""
    invoke-static {{{regs}}}, {AA_LINK}->{call}

    move-result{"-wide" if wide else ""} {reg}
""" + use)


# Each app's edits: (smali path in the tree, [edits]) per class, applied in order.
GPM_EDITS = [
    # A wireless session's ping timeout (aa_link: 8 s; GPM's 3 s). Wired is
    # left alone.
    ("com/google/android/projection/protocol/GalReceiver.smali", [
        pass_through(".method public init(Lcom/google/android/projection/protocol/VideoSink$ProjectionListener;Lcom/google/android/projection/protocol/AudioSink$AudioListener;Lcom/google/android/projection/protocol/GalReceiver$AudioFocusListener;Lcom/google/android/projection/protocol/PhoneStatus$PhoneStatusListener;Lcom/google/android/projection/protocol/NavigationStatus$NavigationStatusListener;Landroid/content/Context;Lcom/google/android/projection/protocol/GalReceiver$ByeByeHandler;Lcom/google/android/projection/protocol/MediaPlaybackStatus$MediaPlaybackStatusListener;[ILcom/google/android/projection/protocol/GalReceiver$UserSwitchListener;Ljava/lang/String;ILcom/google/android/projection/protocol/GalReceiver$AppMessageListener;)V",
                     PING_WIRELESS, "pingTimeoutMs(J)J", wide=True),
        # The navigation service the phone is told about: symbols (ENUM, GPM's) unless
        # debug.eg.nav_image=1 asks for turn pictures (IMAGE) for this session.
        replace(".method public init(Lcom/google/android/projection/protocol/VideoSink$ProjectionListener;Lcom/google/android/projection/protocol/AudioSink$AudioListener;Lcom/google/android/projection/protocol/GalReceiver$AudioFocusListener;Lcom/google/android/projection/protocol/PhoneStatus$PhoneStatusListener;Lcom/google/android/projection/protocol/NavigationStatus$NavigationStatusListener;Landroid/content/Context;Lcom/google/android/projection/protocol/GalReceiver$ByeByeHandler;Lcom/google/android/projection/protocol/MediaPlaybackStatus$MediaPlaybackStatusListener;[ILcom/google/android/projection/protocol/GalReceiver$UserSwitchListener;Ljava/lang/String;ILcom/google/android/projection/protocol/GalReceiver$AppMessageListener;)V",
"""\
    sget-object v6, Lcom/google/android/projection/proto/Protos$NavigationStatusService$InstrumentClusterType;->ENUM:Lcom/google/android/projection/proto/Protos$NavigationStatusService$InstrumentClusterType;
""",
"""\
    invoke-static {}, Lcom/google/android/projection/sink/navigation/LaneLogger;->navImageMode()Z

    move-result v6

    if-eqz v6, :eg_nav_enum

    sget-object v6, Lcom/google/android/projection/proto/Protos$NavigationStatusService$InstrumentClusterType;->IMAGE:Lcom/google/android/projection/proto/Protos$NavigationStatusService$InstrumentClusterType;

    goto :eg_nav_type

    :eg_nav_enum
    sget-object v6, Lcom/google/android/projection/proto/Protos$NavigationStatusService$InstrumentClusterType;->ENUM:Lcom/google/android/projection/proto/Protos$NavigationStatusService$InstrumentClusterType;

    :eg_nav_type
"""),
        # The protocol version asked of the phone for this session (debug.eg.gal_version, parked
        # tests): written for the library's version request, or removed, before the link starts.
        ins_after(".method public start()V",
"""\
    .registers 4
""",
"""\

    invoke-static {}, Lcom/google/android/projection/sink/navigation/LaneLogger;->galVersionForSession()V
"""),
    ]),
    # GPM's service, created at boot: AaHevc's test starts (aa_hevc on only).
    ("com/google/android/projection/service/GalReceiverService.smali", [
        ins_after(".method public final onCreate()V",
"""\
    invoke-super {p0}, Lcom/hkmc/app/HKMCService;->onCreate()V
""",
"""\

    invoke-static {}, Lcom/google/android/projection/sink/navigation/AaHevc;->onServiceCreate()V
"""),
    ]),
    # The wait before the next try after a wireless connection error (aa_link:
    # 1 s; GPM's 3 s). The other caller (no wait) is left alone.
    ("com/google/android/projection/service/GalReceiverService$ConnectionHandler.smali", [
        pass_through(".method public handleMessage(Landroid/os/Message;)V", WIFI_RETRY, "retryMs(I)I"),
    ]),
    # Music back after a drop (MediaResume) and pre-AA custom-key pop-over close
    # (ConnectivityKey): each session's start and end, and the playback state of
    # each media status GPM takes.
    ("com/google/android/projection/service/GalConnectionSession.smali", [
        ins_after(".method public final initializeGal()V",
"""\
    .registers 4
""",
"""\

    invoke-static {p0}, Lcom/google/android/projection/sink/navigation/MediaResume;->onSessionStart(Ljava/lang/Object;)V
"""),
        ins_before(".method public final initializeGal()V",
"""\
    invoke-direct {p0}, Lcom/google/android/projection/service/GalConnectionSession;->initGal()V
""",
"""\
    iget-object v0, p0, Lcom/google/android/projection/service/GalConnectionSession;->mContext:Landroid/content/Context;

    iget-object v1, p0, Lcom/google/android/projection/service/GalConnectionSession;->mUtils:Lcom/google/android/projection/sink/d/d;

    invoke-static {v0, v1}, Lcom/google/android/projection/sink/navigation/ConnectivityKey;->onSessionStart(Landroid/content/Context;Lcom/google/android/projection/sink/d/d;)V

"""),
        ins_after(".method public final finalizeGal(Z)V",
"""\
    .registers 7
""",
"""\

    invoke-static {p0}, Lcom/google/android/projection/sink/navigation/MediaResume;->onSessionEnd(Ljava/lang/Object;)V
"""),
        ins_before(".method public final finalizeGal(Z)V",
"""\
    invoke-direct {p0}, Lcom/google/android/projection/service/GalConnectionSession;->setEnableKeyEvent()V
""",
"""\
    invoke-static {}, Lcom/google/android/projection/sink/navigation/ConnectivityKey;->onSessionEnd()V

"""),
    ]),
    ("com/google/android/projection/service/GalConnectionSession$3.smali", [
        ins_before(".method public onMediaStatus(ILjava/lang/String;IZZZ)V",
"""\
    iget-object v7, p0, Lcom/google/android/projection/service/GalConnectionSession$3;->mediaStatusLock:Ljava/lang/Object;
""",
"""\
    iget-object v0, p0, Lcom/google/android/projection/service/GalConnectionSession$3;->this$0:Lcom/google/android/projection/service/GalConnectionSession;

    invoke-static {v0, p1}, Lcom/google/android/projection/sink/navigation/MediaResume;->onMediaStatus(Ljava/lang/Object;I)V

"""),
    ]),
    # The custom key's connectivity pop-over, closed when the press found AA
    # not in front and GPM brought it forward (ConnectivityKey): every key
    # event with GPM's utilities (for its AA-in-front check), the shortcut
    # just before GPM starts AA's screen, and every activity start and resume.
    ("com/google/android/projection/service/GalReceiverService$6.smali", [
        ins_after(".method public onAllKeyForService(IIIIIIIZ)V",
"""\
    .registers 14
""",
"""\

    iget-object v0, p0, Lcom/google/android/projection/service/GalReceiverService$6;->this$0:Lcom/google/android/projection/service/GalReceiverService;

    invoke-static {v0}, Lcom/google/android/projection/service/GalReceiverService;->access$600(Lcom/google/android/projection/service/GalReceiverService;)Lcom/google/android/projection/sink/d/d;

    move-result-object v0

    invoke-static {v0, p1, p4, p7}, Lcom/google/android/projection/sink/navigation/ConnectivityKey;->onKey(Lcom/google/android/projection/sink/d/d;III)V
"""),
    ]),
    ("com/google/android/projection/service/GalReceiverService$13.smali", [
        ins_before(".method public onReceive(Landroid/content/Context;Landroid/content/Intent;)V",
"""\
    # invokes: Lcom/google/android/projection/service/GalReceiverService;->startMainActivity(I)V
    invoke-static {v1, v0}, Lcom/google/android/projection/service/GalReceiverService;->access$10100(Lcom/google/android/projection/service/GalReceiverService;I)V
""",
"""\
    invoke-static {p2}, Lcom/google/android/projection/sink/navigation/ConnectivityKey;->onShortcut(Landroid/content/Intent;)V

"""),
    ]),
    ("com/google/android/projection/service/GalReceiverService$3.smali", [
        ins_after(".method public onActivityStarting(Landroid/content/Intent;)V",
"""\
    .registers 6
""",
"""\

    invoke-static {p1}, Lcom/google/android/projection/sink/navigation/ConnectivityKey;->onActivityStarting(Landroid/content/Intent;)V
"""),
        ins_after(".method public onActivityResume(Ljava/lang/String;Ljava/lang/String;)V",
"""\
    .registers 12
""",
"""\

    iget-object v2, p0, Lcom/google/android/projection/service/GalReceiverService$3;->this$0:Lcom/google/android/projection/service/GalReceiverService;

    invoke-static {v2, p1, p2}, Lcom/google/android/projection/sink/navigation/ConnectivityKey;->onActivityResume(Landroid/content/Context;Ljava/lang/String;Ljava/lang/String;)V
"""),
    ]),
    # The AA library's navigation callbacks, logged raw before GPM handles them.
    ("com/google/android/projection/protocol/NavigationStatus.smali", [
        ins_after(".method public navigationNextTurnCallback(Ljava/lang/String;II[BII)V",
"""\
    .registers 14
""",
"""\

    invoke-static/range {p1 .. p6}, Lcom/google/android/projection/sink/navigation/LaneLogger;->logRawTurn(Ljava/lang/String;II[BII)V
"""),
        ins_after(".method public navigationNextTurnDistanceCallback(IIII)V",
"""\
    .registers 6
""",
"""\

    invoke-static {p1, p2, p3, p4}, Lcom/google/android/projection/sink/navigation/LaneLogger;->logRawDist(IIII)V
"""),
        ins_after(".method public navigationStatusCallback(I)V",
"""\
    .registers 3
""",
"""\

    invoke-static {p1}, Lcom/google/android/projection/sink/navigation/LaneLogger;->logRawStatus(I)V
"""),
    ]),
    ("com/google/android/projection/protocol/SensorSource.smali", [
        # Night mode reported to the phone (and any override), logged.
        ins_before(".method public reportNightModeData(Z)V",
"""\

    if-eqz v0, :cond_a
""",
"""\

    invoke-static {p1, v0}, Lcom/google/android/projection/sink/navigation/LaneLogger;->logReportNightModeData(ZLjava/lang/Object;)V
"""),
    ]),
    ("com/google/android/projection/protocol/VideoSink.smali", [
        # Video frames that may wait for the phone's acknowledgement (aa_link:
        # 6; GPM's 4), logged.
        pass_through(".method public init(IJ)Z", MAX_UNACKED, "maxUnackedFrames(I)I"),
        ins_after(".method public init(IJ)Z",
"""\
    invoke-virtual {p0, v0}, Lcom/google/android/projection/protocol/VideoSink;->nativeSetMaxUnackedFrames(I)V
""",
"""\

    invoke-static {v0}, Lcom/google/android/projection/sink/navigation/LaneLogger;->logVideoSinkInit(I)V
"""),
        # The video codec type offered (aa_hevc: 7, H.265, once this boot's test
        # passed; GPM's 3, H.264), and the one the phone's Setup chose, logged.
        replace(".method public setCodecType(Lcom/google/android/projection/proto/Protos$MediaCodecType;)V",
"""\
    move-result v0

    invoke-virtual {p0, v0}, Lcom/google/android/projection/protocol/VideoSink;->nativeSetCodecType(I)V
""",
"""\
    move-result v0

    invoke-static {v0}, Lcom/google/android/projection/sink/navigation/AaHevc;->codecType(I)I

    move-result v0

    invoke-virtual {p0, v0}, Lcom/google/android/projection/protocol/VideoSink;->nativeSetCodecType(I)V
"""),
        ins_before(".method public setupCallback(I)I",
"""\
    iget-object v0, p0, Lcom/google/android/projection/protocol/VideoSink;->mProjectionListener:Lcom/google/android/projection/protocol/VideoSink$ProjectionListener;
""",
"""\
    invoke-static {p1}, Lcom/google/android/projection/sink/navigation/AaHevc;->onSetup(I)V

"""),
        # AA density override: persist.eg.aa_dpi (100-320) scales the density
        # GPM offers the phone (p3).
        ins_after(".method public nearestVideoConfiguration(IIIIII)V",
"""\
    .registers 16
""",
"""\

    invoke-static {p1, p2, p3}, Lcom/google/android/projection/sink/navigation/LaneLogger;->overrideDensity(III)I

    move-result p3
"""),
    ]),
    # Car vehicle speed (b/i) and day/night (b/j, b/l), logged; car speed also feeds
    # TurnFormat's smooth distance countdown.
    ("com/google/android/projection/sink/b/i.smali", [
        ins_after(".method public final onVehicleSpeedChanged(I)V",
"""\
    move-result v0
""",
"""\

    invoke-static {p1, v0}, Lcom/google/android/projection/sink/navigation/LaneLogger;->logCarSpeed(IZ)V

    invoke-static {p1, v0}, Lcom/google/android/projection/sink/navigation/TurnFormat;->onVehicleSpeed(IZ)V
"""),
    ]),
    ("com/google/android/projection/sink/b/j.smali", [
        ins_after(".method public final onDimChanged(I)V",
"""\
    .registers 5
""",
"""\

    invoke-static {p1}, Lcom/google/android/projection/sink/navigation/LaneLogger;->logDimChanged(I)V
"""),
        ins_after(".method public final onIlluminateStatusChanged(Z)V",
"""\
    .registers 5
""",
"""\

    iget-object v0, p0, Lcom/google/android/projection/sink/b/j;->gW:Lcom/google/android/projection/sink/b/l;

    invoke-static {v0}, Lcom/google/android/projection/sink/b/l;->a(Lcom/google/android/projection/sink/b/l;)Lcom/hkmc/setup/VideoSetupManager;

    move-result-object v0

    invoke-virtual {v0}, Lcom/hkmc/setup/VideoSetupManager;->getDim()I

    move-result v0

    invoke-static {p1, v0}, Lcom/google/android/projection/sink/navigation/LaneLogger;->logIlluminateStatusChanged(ZI)V
"""),
    ]),
    ("com/google/android/projection/sink/b/l.smali", [
        ins_before(".method public final setNightMode(I)V",
"""\
    return-void
""",
"""\
    iget-boolean v0, p0, Lcom/google/android/projection/sink/b/l;->nZ:Z

    invoke-static {p0, p1, v0}, Lcom/google/android/projection/sink/navigation/LaneLogger;->nightFor(Ljava/lang/Object;IZ)Z

    move-result v0

    iput-boolean v0, p0, Lcom/google/android/projection/sink/b/l;->nZ:Z

    invoke-static {p1, v0}, Lcom/google/android/projection/sink/navigation/LaneLogger;->logSetNightMode(IZ)V

"""),
    ]),
    # The cluster handler: on the arrival message (6), the street name and
    # the speed-camera line are sent with the destination's type, as for a turn.
    ("com/google/android/projection/sink/navigation/a.smali", [
        # The arrival message (6): with ar_hud, the destination's street line too
        # (updateTPCrossroadName with mRoad), as for a turn; then the base's own
        # (the destination's flag from access$1200, then the turn info). v0 holds
        # the manager, as the base's next call needs it.
        ins_after(".method public final handleMessage(Landroid/os/Message;)V",
"""\
    :pswitch_bc
    iget-object v0, p0, Lcom/google/android/projection/sink/navigation/a;->ei:Lcom/google/android/projection/sink/navigation/GpmNaviTBTManager;
""",
"""\

    invoke-static {}, Lcom/google/android/projection/sink/navigation/TurnFormat;->isArHudEnabled()Z

    move-result v1

    if-eqz v1, :cond_arrival_road

    invoke-static {v0}, Lcom/google/android/projection/sink/navigation/GpmNaviTBTManager;->access$200(Lcom/google/android/projection/sink/navigation/GpmNaviTBTManager;)Ljava/lang/String;

    move-result-object v1

    invoke-static {v0, v1}, Lcom/google/android/projection/sink/navigation/GpmNaviTBTManager;->access$600(Lcom/google/android/projection/sink/navigation/GpmNaviTBTManager;Ljava/lang/String;)V

    :cond_arrival_road
"""),
    ]),
    # The turn-by-turn manager. Every cluster call is logged first
    # (LaneLogger.logCluster*, logResponse*, logUpdate*).
    ("com/google/android/projection/sink/navigation/GpmNaviTBTManager.smali", [
        # No spinner: the clear/unknown icon is 65 with direction 0 (64 shows a
        # loading spinner on the cluster). Same in setTurnDisplayType below.
        # (The base's setUnknownDisplayType has the same 64, but nothing calls it.)
        replace(".method static synthetic access$1300(Lcom/google/android/projection/sink/navigation/GpmNaviTBTManager;)V",
"""\
    const/16 v0, 0x40

""",
"""\
    const/16 v0, 0x41

"""),
        ins_before(".method static synthetic access$1300(Lcom/google/android/projection/sink/navigation/GpmNaviTBTManager;)V",
"""\
    return-void
""",
"""\
    const/4 v0, 0x0

    iput v0, p0, Lcom/google/android/projection/sink/navigation/GpmNaviTBTManager;->mDirection:I

"""),
        # Turns-ahead icon from TurnFormat.getAheadType, which also takes the
        # row's angle and exit number (65 if it throws); the old two-argument
        # form stays as a wrapper. Callers pass mAheadAng and mAheadExit
        # (sendClusterAhead, sendHudList).
        replace_method(".method private aheadType(II)I", "626f5553d55e73c9f42e7e2e675bdcc2dc481432239333d1713d521f79ce1074",
"""\
.method private aheadType(IIII)I
    .registers 6

    :try_start_0
    invoke-static {p1, p2, p3, p4}, Lcom/google/android/projection/sink/navigation/TurnFormat;->getAheadType(IIII)I

    move-result v0
    :try_end_0
    .catchall {:try_start_0 .. :try_end_0} :catchall_0

    return v0

    :catchall_0
    move-exception v0

    const/16 v0, 0x41

    return v0
.end method

.method private aheadType(II)I
    .registers 4

    const/4 v0, -0x1

    invoke-direct {p0, p1, p2, v0, v0}, Lcom/google/android/projection/sink/navigation/GpmNaviTBTManager;->aheadType(IIII)I

    move-result v0

    return v0
.end method
"""),
        ins_before(".method private clearHudExtras()V",
"""\
    invoke-virtual/range {v0 .. v9}, Lcom/hkmc/cluster/NavigationCluster;->updateTBTSubInfo2C(IIIIIIIII)V
""",
"""\
    invoke-static/range {v1 .. v9}, Lcom/google/android/projection/sink/navigation/LaneLogger;->logClusterTbtSubInfo2C(IIIIIIIII)V

"""),
        ins_before(".method private clearHudExtras()V",
"""\
    invoke-virtual {v0, v1}, Lcom/hkmc/cluster/NavigationCluster;->updateLaneInfo([B)V
""",
"""\
    invoke-static {v1}, Lcom/google/android/projection/sink/navigation/LaneLogger;->logClusterLaneInfo([B)V

"""),
        # End of guidance: reset lane dedupe, roundabout memory and smoothing,
        # and clear the lane distance box.
        ins_after(".method private releaseGuidance()V",
"""\
    .registers 12
""",
"""\

    invoke-static {}, Lcom/google/android/projection/sink/navigation/LaneLogger;->resetLaneDedupe()V

    invoke-static {}, Lcom/google/android/projection/sink/navigation/TurnFormat;->resetRoundabout()V

    invoke-static {}, Lcom/google/android/projection/sink/navigation/TurnFormat;->cancelSmooth()V
"""),
        ins_after(".method private releaseGuidance()V",
"""\
    if-eqz v0, :cond_2c
""",
"""\

    invoke-static {v0}, Lcom/google/android/projection/sink/navigation/LaneLogger;->clearRemainDis(Lcom/hkmc/cluster/NavigationCluster;)V

    invoke-static {v0}, Lcom/google/android/projection/sink/navigation/TurnFormat;->clearTrap(Lcom/hkmc/cluster/NavigationCluster;)V
"""),
        ins_before(".method private releaseGuidance()V",
"""\
    invoke-virtual/range {v0 .. v9}, Lcom/hkmc/cluster/NavigationCluster;->updateTBTInfo(IIFFIIIII)V
""",
"""\
    invoke-static/range {v1 .. v9}, Lcom/google/android/projection/sink/navigation/LaneLogger;->logClusterTbtInfo(IIFFIIIII)V

"""),
        ins_before(".method private releaseGuidance()V",
"""\
    invoke-virtual/range {v0 .. v10}, Lcom/hkmc/cluster/NavigationCluster;->updateTBTSubInfo(FIIIIIIFII)V
""",
"""\
    invoke-static/range {v1 .. v10}, Lcom/google/android/projection/sink/navigation/LaneLogger;->logClusterTbtSubInfo(FIIIIIIFII)V

"""),
        # GPM's list picker (leafiaAheadType: the main card's code, the loading ring
        # where it has none) is replaced by ours, which has a card for every row; its exit
        # cards still follow GPM's rule (TurnFormat.exitCard, from leafiaNaExit).
        replace(".method private sendClusterAhead(I)V",
"""\
    invoke-direct {p0, v0, v7, v1}, Lcom/google/android/projection/sink/navigation/GpmNaviTBTManager;->leafiaAheadType(III)I

""",
"""\
    iget-object v8, p0, Lcom/google/android/projection/sink/navigation/GpmNaviTBTManager;->mAheadAng:[I

    aget v8, v8, v1

    iget-object v9, p0, Lcom/google/android/projection/sink/navigation/GpmNaviTBTManager;->mAheadExit:[I

    aget v9, v9, v1

    invoke-direct {p0, v0, v7, v8, v9}, Lcom/google/android/projection/sink/navigation/GpmNaviTBTManager;->aheadType(IIII)I

"""),
        replace(".method private sendClusterAhead(I)V",
"""\
    iget-object v0, p0, Lcom/google/android/projection/sink/navigation/GpmNaviTBTManager;->mAheadAng:[I

    aget v0, v0, v1

""",
"""\
    iget-object v0, p0, Lcom/google/android/projection/sink/navigation/GpmNaviTBTManager;->mAheadEv:[I

    aget v0, v0, v1

    invoke-static {v0, v8, v9}, Lcom/google/android/projection/sink/navigation/TurnFormat;->aheadDirection(III)I

    move-result v0

"""),
        # The turn list's names, at most two lines (NameLines), as every name GPM sends.
        ins_before(".method private sendClusterAhead(I)V",
"""\
    iput-object v13, v12, Lcom/hkmc/cluster/NavigationCluster$TurnList;->name:Ljava/lang/String;
""",
"""\
    invoke-static {v13}, Lcom/google/android/projection/sink/navigation/NameLines;->atMostTwo(Ljava/lang/String;)Ljava/lang/String;

    move-result-object v13

"""),
        ins_before(".method private sendClusterAhead(I)V",
"""\
    invoke-virtual {v0, v3}, Lcom/hkmc/cluster/NavigationCluster;->updateTPTurnList([Lcom/hkmc/cluster/NavigationCluster$TurnList;)V
""",
"""\
    invoke-static {v3}, Lcom/google/android/projection/sink/navigation/LaneLogger;->logClusterTurnList(Ljava/lang/Object;)V

"""),
        replace(".method private sendClusterAhead(I)V",
"""\
    invoke-direct {p0, v2, v5, v1}, Lcom/google/android/projection/sink/navigation/GpmNaviTBTManager;->leafiaAheadType(III)I

""",
"""\
    iget-object v7, p0, Lcom/google/android/projection/sink/navigation/GpmNaviTBTManager;->mAheadAng:[I

    aget v7, v7, v1

    iget-object v8, p0, Lcom/google/android/projection/sink/navigation/GpmNaviTBTManager;->mAheadExit:[I

    aget v8, v8, v1

    invoke-direct {p0, v2, v5, v7, v8}, Lcom/google/android/projection/sink/navigation/GpmNaviTBTManager;->aheadType(IIII)I

"""),
        ins_before(".method private sendDestName()V",
"""\
    invoke-virtual {v1, v2}, Lcom/hkmc/cluster/NavigationCluster;->updateTPFlexibleDestinationName(Lcom/hkmc/cluster/NavigationCluster$DestinationName;)V
""",
"""\
    invoke-static {v2}, Lcom/google/android/projection/sink/navigation/LaneLogger;->logClusterDestName(Ljava/lang/Object;)V

"""),
        ins_after(".method private sendHudBlank()V",
"""\
    aput-byte v2, v0, v3

""",
"""\
    invoke-static {v0}, Lcom/google/android/projection/sink/navigation/LaneLogger;->logClusterTurnListNew([B)V

"""),
        # The HUD distance reads shownDisplay once atomically so distance and unit never tear.
        ins_after(".method private sendHudDist()V",
"""\
    :cond_15
""",
"""\

    invoke-static {v1, v4}, Lcom/google/android/projection/sink/navigation/TurnFormat;->shownDisplay(FI)[F

    move-result-object v2

    const/4 v3, 0x0

    aget v1, v2, v3

    const/4 v3, 0x1

    aget v3, v2, v3

    float-to-int v4, v3
"""),
        ins_before(".method private sendHudDist()V",
"""\
    invoke-virtual/range {v0 .. v9}, Lcom/hkmc/cluster/NavigationCluster;->updateTBTSubInfo2C(IIIIIIIII)V
""",
"""\
    invoke-static/range {v1 .. v9}, Lcom/google/android/projection/sink/navigation/LaneLogger;->logClusterTbtSubInfo2C(IIIIIIIII)V

"""),
        ins_after(".method private sendHudList()V",
"""\
    :cond_c
""",
"""\
    invoke-static {v1}, Lcom/google/android/projection/sink/navigation/TurnFormat;->hudType(I)I

    move-result v1

"""),
        # The turns-ahead maneuver's angle and exit number go to aheadType too. v1 holds
        # the current turn type (from hudType) until the frame is built, so the array index
        # uses v6 and the exit v7, which sendHudList sets later before reading them.
        replace(".method private sendHudList()V",
"""\
    invoke-direct {p0, v3, v4, v5}, Lcom/google/android/projection/sink/navigation/GpmNaviTBTManager;->leafiaAheadType(III)I

""",
"""\
    iget-object v5, p0, Lcom/google/android/projection/sink/navigation/GpmNaviTBTManager;->mAheadAng:[I

    const/4 v6, 0x0

    aget v5, v5, v6

    iget-object v7, p0, Lcom/google/android/projection/sink/navigation/GpmNaviTBTManager;->mAheadExit:[I

    aget v7, v7, v6

    invoke-direct {p0, v3, v4, v5, v7}, Lcom/google/android/projection/sink/navigation/GpmNaviTBTManager;->aheadType(IIII)I

"""),
        ins_before(".method private sendHudList()V",
"""\
    invoke-virtual {v0, v7}, Lcom/hkmc/cluster/NavigationCluster;->updateTPTurnListNew([B)V
""",
"""\
    invoke-static {v7}, Lcom/google/android/projection/sink/navigation/LaneLogger;->logClusterTurnListNew([B)V

"""),
        # Lanes, behind the lane box switch (LaneLogger.isLaneBoxEnabled: aa_lanes
        # or car_lanes). On, GPM's frame goes to LaneLogger.sendLanes with the
        # cluster handler, GPM's distance and unit, in place of updateLaneInfo, and
        # the lane-string check is skipped: on that handler, in order with the
        # car's lane updates, LaneLogger builds the frame (taking the car
        # navigation's lane layout at a matching junction), drops repeats, sends
        # and logs it, and the lane distance box follows. Off, the base's own
        # check and updateLaneInfo run, unchanged. Rejected lanes are logged.
        ins_before(".method private sendLanes(Ljava/lang/String;)V",
"""\
    iget-object v0, p0, Lcom/google/android/projection/sink/navigation/GpmNaviTBTManager;->mLaneKey:Ljava/lang/String;

    if-eqz v0, :cond_f
""",
"""\
    invoke-static {}, Lcom/google/android/projection/sink/navigation/LaneLogger;->isLaneBoxEnabled()Z

    move-result v0

    if-nez v0, :cond_f

"""),
        ins_after(".method private sendLanes(Ljava/lang/String;)V",
"""\
    :cond_28
""",
"""\
    invoke-static {p1}, Lcom/google/android/projection/sink/navigation/LaneLogger;->logRejectedLanes(Ljava/lang/String;)V

"""),
        replace(".method private sendLanes(Ljava/lang/String;)V",
"""\
    invoke-virtual {v0, v2}, Lcom/hkmc/cluster/NavigationCluster;->updateLaneInfo([B)V
""",
"""\
    invoke-static {}, Lcom/google/android/projection/sink/navigation/LaneLogger;->isLaneBoxEnabled()Z

    move-result v3

    if-eqz v3, :cond_lanes_base

    iget-object v3, p0, Lcom/google/android/projection/sink/navigation/GpmNaviTBTManager;->mClusterHandler:Lcom/google/android/projection/sink/navigation/a;

    move-object v4, v0

    move-object v5, p1

    move-object v6, v2

    iget v7, p0, Lcom/google/android/projection/sink/navigation/GpmNaviTBTManager;->mChangedDistance:F

    iget v8, p0, Lcom/google/android/projection/sink/navigation/GpmNaviTBTManager;->mUnit:I

    invoke-static/range {v3 .. v8}, Lcom/google/android/projection/sink/navigation/LaneLogger;->sendLanes(Landroid/os/Handler;Lcom/hkmc/cluster/NavigationCluster;Ljava/lang/String;[BFI)V

    goto :goto_lanes_sent

    :cond_lanes_base
    invoke-virtual {v0, v2}, Lcom/hkmc/cluster/NavigationCluster;->updateLaneInfo([B)V

    :goto_lanes_sent
"""),
        # The destination: the arrival message (6) and a DESTINATION turn both
        # go to setDestinationDisplayType (the flag on its side of the road,
        # 113/114, or 112) instead of the base's plain type 3, with the
        # street name and the speed-camera line refreshed as for a turn.
        replace(".method static synthetic access$1200(Lcom/google/android/projection/sink/navigation/GpmNaviTBTManager;)V",
"""\
    const/4 v0, 0x3

    iput v0, p0, Lcom/google/android/projection/sink/navigation/GpmNaviTBTManager;->mDisplayType:I
""",
"""\
    invoke-direct {p0}, Lcom/google/android/projection/sink/navigation/GpmNaviTBTManager;->setDestinationDisplayType()V
"""),
        ins_before(".method private setTurnDisplayType(II)V",
"""\
    sget-object v0, Lcom/google/android/projection/proto/Protos$NavigationNextTurnEvent$NextTurnEnum;->STRAIGHT:Lcom/google/android/projection/proto/Protos$NavigationNextTurnEvent$NextTurnEnum;
""",
"""\
    sget-object v0, Lcom/google/android/projection/proto/Protos$NavigationNextTurnEvent$NextTurnEnum;->DESTINATION:Lcom/google/android/projection/proto/Protos$NavigationNextTurnEvent$NextTurnEnum;

    invoke-virtual {v0}, Lcom/google/android/projection/proto/Protos$NavigationNextTurnEvent$NextTurnEnum;->getNumber()I

    move-result v0

    if-ne p1, v0, :cond_not_destination

    invoke-direct {p0}, Lcom/google/android/projection/sink/navigation/GpmNaviTBTManager;->setDestinationDisplayType()V

    return-void

    :cond_not_destination
"""),
        # A stop on the way (mEstPoint 1): the car's own table draws 116 (0x74)
        # with the flag on the right of the road and 117 (0x75) with it on the
        # left, as for the destination's 113/114. The base's method has them the
        # other way round; nothing called it before the edits above. The right
        # side's branch (to :cond_14 when not right) and the left side's (to
        # :cond_1f) each get the other number.
        replace(".method private setDestinationDisplayType()V",
"""\
    if-ne v2, v1, :cond_14

    const/16 v0, 0x75
""",
"""\
    if-ne v2, v1, :cond_14

    const/16 v0, 0x74
"""),
        replace(".method private setDestinationDisplayType()V",
"""\
    if-ne v2, v1, :cond_1f

    const/16 v0, 0x74
""",
"""\
    if-ne v2, v1, :cond_1f

    const/16 v0, 0x75
"""),
        # The trip's second stop on the way gets the car's "2" flag (118-120) in place of
        # the "1" (115-117), when the phone's list of destinations shows the first one
        # passed (TurnFormat.stopFlag; any other type goes through unchanged).
        ins_before(".method private setDestinationDisplayType()V",
"""\
    iput v0, p0, Lcom/google/android/projection/sink/navigation/GpmNaviTBTManager;->mDisplayType:I
""",
"""\
    invoke-static {v0}, Lcom/google/android/projection/sink/navigation/TurnFormat;->stopFlag(I)I

    move-result v0

"""),
        # A fork with no side shows the fork icon (0xac), then goes on as the
        # base's own sideless fork does (the direction set at :goto_77). The base
        # sets the ramp card in leafiaRamp0, which setRampDisplayType calls.
        replace(".method private leafiaRamp0(II)V",
"""\
    if-ne p2, v0, :cond_77

""",
"""\
    if-ne p2, v0, :cond_fork_center

"""),
        ins_after(".method private leafiaRamp0(II)V",
"""\
    goto :goto_77
""",
"""\

    :cond_fork_center
    const/16 v0, 0xac

    iput v0, p0, Lcom/google/android/projection/sink/navigation/GpmNaviTBTManager;->mDisplayType:I

    goto :goto_77
"""),
        # Roundabouts: an entry and exit with its exit angle, or the exit step
        # with neither angle nor exit number, gets its icon and direction from
        # TurnFormat (by exit angle, kept across exit callbacks; 65/0 if it
        # throws). A lone entry (11), an exit (12), and an entry and exit with
        # an exit number but no angle keep the base method, kept whole as
        # setRoundAboutDisplayTypeBase (exit guessed from the number, a lone
        # entry shown as entry and exit, an exit with no side to the right, the
        # 3D roundabout's direction from the exit angle on a 45-degree grid).
        wrap_method(".method private setRoundAboutDisplayType(III)V", "300328aea7e457aeda6e85067d3cc65bac971ce5d60ab910a0332922b58ad013",
                    ".method private setRoundAboutDisplayTypeBase(III)V",
"""\
.method private setRoundAboutDisplayType(III)V
    .registers 6

    const/16 v0, 0xd

    if-ne p1, v0, :cond_rb_base

    if-gez p3, :cond_rb_turnformat

    iget v0, p0, Lcom/google/android/projection/sink/navigation/GpmNaviTBTManager;->mTurnNumber:I

    if-lez v0, :cond_rb_turnformat

    :cond_rb_base
    invoke-direct {p0, p1, p2, p3}, Lcom/google/android/projection/sink/navigation/GpmNaviTBTManager;->setRoundAboutDisplayTypeBase(III)V

    return-void

    :cond_rb_turnformat
    :try_start_0
    invoke-static {p1, p2, p3}, Lcom/google/android/projection/sink/navigation/TurnFormat;->formatRoundabout(III)I

    move-result v0

    iput v0, p0, Lcom/google/android/projection/sink/navigation/GpmNaviTBTManager;->mDisplayType:I

    invoke-static {}, Lcom/google/android/projection/sink/navigation/TurnFormat;->getRoundaboutDir()I

    move-result v0

    iput v0, p0, Lcom/google/android/projection/sink/navigation/GpmNaviTBTManager;->mDirection:I
    :try_end_0
    .catchall {:try_start_0 .. :try_end_0} :catchall_0

    :goto_0
    return-void

    :catchall_0
    move-exception v0

    const/16 v1, 0x41

    iput v1, p0, Lcom/google/android/projection/sink/navigation/GpmNaviTBTManager;->mDisplayType:I

    const/4 v1, 0x0

    iput v1, p0, Lcom/google/android/projection/sink/navigation/GpmNaviTBTManager;->mDirection:I

    goto :goto_0
.end method
"""),
        replace(".method private setTurnDisplayType(II)V",
"""\
    const/16 v2, 0x40

""",
"""\
    const/16 v2, 0x41

"""),
        # Hold the turn display while "Recalculating..." is shown; TurnFormat
        # rewrites the turn info (AR HUD format, smooth distance) before it is
        # sent.
        ins_before(".method private updateTBTInfo()V",
"""\
    invoke-direct {p0}, Lcom/google/android/projection/sink/navigation/GpmNaviTBTManager;->claimCluster()V
""",
"""\
    invoke-static {}, Lcom/google/android/projection/sink/navigation/TurnFormat;->isRecalculatingShown()Z

    move-result v0

    if-eqz v0, :cond_skip_recalc

    return-void

    :cond_skip_recalc
"""),
        replace(".method private updateTBTInfo()V",
"""\
    invoke-virtual/range {v0 .. v9}, Lcom/hkmc/cluster/NavigationCluster;->updateTBTInfo(IIFFIIIII)V
""",
"""\
    invoke-static/range {v1 .. v9}, Lcom/google/android/projection/sink/navigation/TurnFormat;->formatTBT(IIFFIIIII)V

    invoke-static {}, Lcom/google/android/projection/sink/navigation/TurnFormat;->getTbtDisplayType()I

    move-result v1

    invoke-static {}, Lcom/google/android/projection/sink/navigation/TurnFormat;->getTbtSideStreet()I

    move-result v2

    invoke-static {}, Lcom/google/android/projection/sink/navigation/TurnFormat;->getTbtDirection()F

    move-result v3

    invoke-static {}, Lcom/google/android/projection/sink/navigation/TurnFormat;->getTbtDistance()F

    move-result v4

    invoke-static {}, Lcom/google/android/projection/sink/navigation/TurnFormat;->getTbtScale()I

    move-result v7

    invoke-static {}, Lcom/google/android/projection/sink/navigation/TurnFormat;->getTbtBar()I

    move-result v8

    invoke-static {}, Lcom/google/android/projection/sink/navigation/TurnFormat;->getTbtBarErr()I

    move-result v9

    invoke-static {}, Lcom/google/android/projection/sink/navigation/TurnFormat;->getTbtCombi()I

    move-result v6

    invoke-static/range {v0 .. v9}, Lcom/google/android/projection/sink/navigation/TurnFormat;->sendTBT(Lcom/hkmc/cluster/NavigationCluster;IIFFIIIII)V

    invoke-static {}, Lcom/google/android/projection/sink/navigation/TurnFormat;->isHeld()Z

    move-result v0

    if-nez v0, :cond_ea
"""),
        ins_after(".method private updateTBTInfo()V",
"""\
    invoke-direct {p0}, Lcom/google/android/projection/sink/navigation/GpmNaviTBTManager;->sendHudDist()V
""",
"""\

    iget-object v0, p0, Lcom/google/android/projection/sink/navigation/GpmNaviTBTManager;->mClusterService:Lcom/hkmc/cluster/NavigationCluster;

    iget v1, p0, Lcom/google/android/projection/sink/navigation/GpmNaviTBTManager;->mChangedDistance:F

    iget v2, p0, Lcom/google/android/projection/sink/navigation/GpmNaviTBTManager;->mUnit:I

    invoke-static {v0, v1, v2}, Lcom/google/android/projection/sink/navigation/LaneLogger;->onDistanceChanged(Lcom/hkmc/cluster/NavigationCluster;FI)V
"""),
        ins_after(".method private updateTPCrossroadName(Ljava/lang/String;)V",
"""\
    iput-object p1, v0, Lcom/hkmc/cluster/NavigationCluster$CrossroadName;->name:Ljava/lang/String;
""",
"""\

    invoke-static {v0}, Lcom/google/android/projection/sink/navigation/LaneLogger;->logClusterCrossroadName(Ljava/lang/Object;)V
"""),
        ins_after(".method private updateTPFlexibleDestinationName(Ljava/lang/String;)V",
"""\
    iput-object p1, v0, Lcom/hkmc/cluster/NavigationCluster$DestinationName;->name:Ljava/lang/String;

""",
"""\
    invoke-static {v0}, Lcom/google/android/projection/sink/navigation/LaneLogger;->logClusterDestName(Ljava/lang/Object;)V

"""),
        # Teardown (also stop below): stop the car lanes receiver and clear any
        # bar and maneuver state left for the cluster.
        ins_after(".method public destroy()V",
"""\
    .registers 3
""",
"""\

    invoke-static {}, Lcom/google/android/projection/sink/navigation/LaneLogger;->stopCarLanes()V

    iget-object v0, p0, Lcom/google/android/projection/sink/navigation/GpmNaviTBTManager;->mClusterService:Lcom/hkmc/cluster/NavigationCluster;

    invoke-static {v0}, Lcom/google/android/projection/sink/navigation/TurnFormat;->onDisconnect(Lcom/hkmc/cluster/NavigationCluster;)V
"""),
        # Callbacks from the phone, logged on entry.
        ins_after(".method public onAhead(ILjava/lang/String;III)V",
"""\
    .registers 8
""",
"""\

    invoke-static/range {p1 .. p5}, Lcom/google/android/projection/sink/navigation/LaneLogger;->logAhead(ILjava/lang/String;III)V
"""),
        ins_after(".method public onAheadDist(IIII)V",
"""\
    .registers 7
""",
"""\

    invoke-static {p1, p2, p3, p4}, Lcom/google/android/projection/sink/navigation/LaneLogger;->logAheadDist(IIII)V
"""),
        ins_after(".method public onAheadEnd(I)V",
"""\
    .registers 4
""",
"""\

    invoke-static {p1}, Lcom/google/android/projection/sink/navigation/LaneLogger;->logAheadEnd(I)V
"""),
        # Each maneuver is logged and handed to TurnFormat (roundabout memory,
        # AR window); NAVDUMP is logged too.
        ins_after(".method public onNextTurn(Ljava/lang/String;IIII)V",
"""\
    invoke-static {v0, p1}, Landroid/util/Log;->d(Ljava/lang/String;Ljava/lang/String;)I
""",
"""\

    invoke-static {p1}, Lcom/google/android/projection/sink/navigation/LaneLogger;->onNavDump(Ljava/lang/String;)V
"""),
        ins_before(".method public onNextTurn(Ljava/lang/String;IIII)V",
"""\
    const/16 v0, 0x20
""",
"""\
    invoke-static {p3, p2, p4, p5}, Lcom/google/android/projection/sink/navigation/LaneLogger;->logTurn(IIII)V

    invoke-static {p3, p2, p4, p5}, Lcom/google/android/projection/sink/navigation/TurnFormat;->onNextTurn(IIII)V

"""),
        ins_before(".method public onNextTurn(Ljava/lang/String;IIII)V",
"""\
    iput-object p1, p0, Lcom/google/android/projection/sink/navigation/GpmNaviTBTManager;->mRoad:Ljava/lang/String;
""",
"""\
    invoke-static {p1, p3, p4, p5}, Lcom/google/android/projection/sink/navigation/TurnFormat;->formatRoadName(Ljava/lang/String;III)Ljava/lang/String;

    move-result-object p1

"""),
        # Distance: logged and handed to TurnFormat (smoothing); lane box updated
        # on mClusterHandler inside updateTBTInfo.
        ins_after(".method public onNextTurnDistance(III)V",
"""\
    .registers 6
""",
"""\

    invoke-static {p1, p2, p3}, Lcom/google/android/projection/sink/navigation/LaneLogger;->logDist(III)V

    invoke-static {p1, p2, p3}, Lcom/google/android/projection/sink/navigation/TurnFormat;->onNextTurnDistance(III)V
"""),
        # Status: logged; TurnFormat tracks it and shows "Recalculating..."
        # on a reroute.
        ins_after(".method public onStatus(I)V",
"""\
    .registers 4
""",
"""\

    invoke-static {p1}, Lcom/google/android/projection/sink/navigation/LaneLogger;->logStatus(I)V

    invoke-static {p1}, Lcom/google/android/projection/sink/navigation/TurnFormat;->onStatus(I)V

    iget-object v0, p0, Lcom/google/android/projection/sink/navigation/GpmNaviTBTManager;->mClusterHandler:Lcom/google/android/projection/sink/navigation/a;

    iget-object v1, p0, Lcom/google/android/projection/sink/navigation/GpmNaviTBTManager;->mClusterService:Lcom/hkmc/cluster/NavigationCluster;

    invoke-static {v0, v1, p0, p1}, Lcom/google/android/projection/sink/navigation/TurnFormat;->handleStatusReroute(Landroid/os/Handler;Lcom/hkmc/cluster/NavigationCluster;Ljava/lang/Object;I)V
"""),
        # onNextTurn(event=32) is the only writer of mEstPoint (1 for a stop on the
        # way, 0 for the destination). onTrip always packs est=0 with bit 0x800 set
        # and would fight onNextTurn(32) every second, the arrival flag flickering
        # between the stop's and the destination's: its write is always skipped
        # (v0 is 0 at its branch).
        replace(".method public onTrip(III)V",
"""\
    and-int/lit16 v0, p3, 0x800

    if-eqz v0, :cond_e
""",
"""\
    and-int/lit16 v0, p3, 0x800

    const/4 v0, 0x0

    if-eqz v0, :cond_e
"""),
        ins_after(".method public onTrip(III)V",
"""\
    .registers 6
""",
"""\

    invoke-static {p1, p2, p3}, Lcom/google/android/projection/sink/navigation/LaneLogger;->logTrip(III)V
"""),
        ins_before(".method public resendDest()I",
"""\
    invoke-virtual/range {v0 .. v10}, Lcom/hkmc/cluster/NavigationCluster;->updateTBTSubInfo(FIIIIIIFII)V
""",
"""\
    invoke-static/range {v1 .. v10}, Lcom/google/android/projection/sink/navigation/LaneLogger;->logClusterTbtSubInfo(FIIIIIIFII)V

"""),
        ins_before(".method public responseNaviAliveStatus(Z)V",
"""\
    invoke-virtual {v0, p1}, Lcom/hkmc/cluster/NavigationCluster;->responseNaviAliveStatus(Z)V
""",
"""\
    invoke-static {p1}, Lcom/google/android/projection/sink/navigation/LaneLogger;->logResponseNaviAliveStatus(Z)V

"""),
        # Start the car lanes receiver. First, which exit cards this unit takes:
        # GPM's rule (leafiaNaExit) for the right exit's code, told to TurnFormat.
        replace(".method public start()V",
"""\
    .registers 2

""",
"""\
    .registers 3

    const/16 v0, 0x51

    invoke-static {v0}, Lcom/google/android/projection/sink/navigation/GpmNaviTBTManager;->leafiaNaExit(I)I

    move-result v0

    invoke-static {v0}, Lcom/google/android/projection/sink/navigation/TurnFormat;->setExitCards(I)V

    iget-object v0, p0, Lcom/google/android/projection/sink/navigation/GpmNaviTBTManager;->mContext:Landroid/content/Context;

    invoke-static {v0}, Lcom/google/android/projection/sink/navigation/LaneLogger;->startCarLanes(Landroid/content/Context;)V

"""),
        ins_after(".method public stop()V",
"""\
    .registers 2
""",
"""\

    invoke-static {}, Lcom/google/android/projection/sink/navigation/LaneLogger;->stopCarLanes()V

    iget-object v0, p0, Lcom/google/android/projection/sink/navigation/GpmNaviTBTManager;->mClusterService:Lcom/hkmc/cluster/NavigationCluster;

    invoke-static {v0}, Lcom/google/android/projection/sink/navigation/TurnFormat;->onDisconnect(Lcom/hkmc/cluster/NavigationCluster;)V
"""),
        ins_after(".method public updateOperationStatus(Z)V",
"""\
    .registers 4
""",
"""\

    invoke-static {p1}, Lcom/google/android/projection/sink/navigation/LaneLogger;->logUpdateOperationStatus(Z)V
"""),
        ins_before(".method public updateTBTSubInfo()V",
"""\
    invoke-virtual/range {v0 .. v10}, Lcom/hkmc/cluster/NavigationCluster;->updateTBTSubInfo(FIIIIIIFII)V
""",
"""\
    invoke-static/range {v1 .. v10}, Lcom/google/android/projection/sink/navigation/LaneLogger;->logClusterTbtSubInfo(FIIIIIIFII)V

"""),
        # The method grew: goto/16, as smali would widen the branch anyway.
        replace(".method public updateTBTSubInfo()V",
"""\
    goto :goto_34
.end method
""",
"""\
    goto/16 :goto_34
.end method
"""),
        # The name probe (NameProbe): the road name for the cluster and the HUD list and the
        # destination name go through it, which gives them back unless the probe is on.
        ins_after(".method private updateTPCrossroadName(Ljava/lang/String;)V",
"""\
    .registers 4
""",
"""\

    invoke-static {p0, p1}, Lcom/google/android/projection/sink/navigation/NameProbe;->road(Ljava/lang/Object;Ljava/lang/String;)Ljava/lang/String;

    move-result-object p1
"""),
        ins_after(".method private updateTPFlexibleDestinationName(Ljava/lang/String;)V",
"""\
    .registers 4
""",
"""\

    invoke-static {p0, p1}, Lcom/google/android/projection/sink/navigation/NameProbe;->dest(Ljava/lang/Object;Ljava/lang/String;)Ljava/lang/String;

    move-result-object p1
"""),
        ins_before(".method private sendDestName()V",
"""\
    iput-object v0, v2, Lcom/hkmc/cluster/NavigationCluster$DestinationName;->name:Ljava/lang/String;
""",
"""\
    invoke-static {p0, v0}, Lcom/google/android/projection/sink/navigation/NameProbe;->dest(Ljava/lang/Object;Ljava/lang/String;)Ljava/lang/String;

    move-result-object v0

"""),
        ins_after(".method private sendHudList()V",
"""\
    iget-object v3, p0, Lcom/google/android/projection/sink/navigation/GpmNaviTBTManager;->mRoad:Ljava/lang/String;

    if-nez v3, :cond_36

    const-string v3, ""

    :cond_36
""",
"""\
    invoke-static {v3}, Lcom/google/android/projection/sink/navigation/NameProbe;->hud(Ljava/lang/String;)Ljava/lang/String;

    move-result-object v3

"""),
    ]),
]


NAVI_EDITS = [
    ("com/mnsoft/navi/d/a.smali", [
        # Every cluster frame is logged. Under phone guidance the base mutes
        # the lane frame (0x17ef); it stays muted but goes to LaneLogger first,
        # which passes the car's lane layout to GPM; its trap frames (speed
        # limit) go to GPM too, which sends them back with its distance bar.
        ins_after(".method public static sendClusterData(I[I[D[Ljava/lang/String;[B)V",
"""\
    .registers 18
""",
"""\

    invoke-static/range {p0 .. p4}, Lcom/mnsoft/navi/d/LaneLogger;->logSendClusterData(I[I[D[Ljava/lang/String;[B)V

    invoke-static/range {p0 .. p1}, Lcom/mnsoft/navi/d/LaneLogger;->noteClusterData(I[I)V
"""),
        replace(".method public static sendClusterData(I[I[D[Ljava/lang/String;[B)V",
"""\
    const/16 v0, 0x17ef

    if-ne p0, v0, :cond_b

    return-void

    :cond_b
""",
"""\
    const/16 v0, 0x17ef

    if-ne p0, v0, :cond_b

    invoke-static/range {p4 .. p4}, Lcom/mnsoft/navi/d/LaneLogger;->sendCarLanesFrame([B)V

    invoke-static/range {p4 .. p4}, Lcom/mnsoft/navi/d/LaneLogger;->logDroppedLane([B)V

    return-void

    :cond_b
"""),
    ]),
    ("com/mnsoft/navi/message/a.smali", [
        # Cluster messages are logged; under phone guidance the remaining
        # distance stays muted but goes to LaneLogger as well.
        ins_after(".method public static b(I[I[D[Ljava/lang/String;)V",
"""\
    .registers 15
""",
"""\

    invoke-static {p0, p1, p2, p3}, Lcom/mnsoft/navi/d/LaneLogger;->logNaviMessageB(I[I[D[Ljava/lang/String;)V
"""),
        replace(".method public static b(I[I[D[Ljava/lang/String;)V",
"""\
    :pswitch_71
    invoke-static {}, Lcom/mnsoft/navi/util/NaviConfig;->projectionRoute()Z

    move-result v0

    if-nez v0, :cond_3
""",
"""\
    :pswitch_71
    invoke-static {}, Lcom/mnsoft/navi/util/NaviConfig;->projectionRoute()Z

    move-result v0

    if-nez v0, :cond_dist_drop
"""),
        ins_after(".method public static b(I[I[D[Ljava/lang/String;)V",
"""\
    invoke-virtual {v0, v1, v2, v3, v4}, Lcom/hkmc/cluster/NavigationCluster;->updateRemainDis(IIII)V
""",
"""\

    goto/16 :goto_3

    :cond_dist_drop
    invoke-static {p1}, Lcom/mnsoft/navi/d/LaneLogger;->sendCarLanesDist([I)V
"""),
        # updateSTD_NAVI_PE_00_Info and updateTPLaneInfo, logged.
        ins_before(".method public static r([B)V",
"""\
    sget-object v0, Lcom/mnsoft/navi/message/a;->bs:Lcom/hkmc/cluster/NavigationCluster;
""",
"""\
    invoke-static/range {v1 .. v6}, Lcom/mnsoft/navi/d/LaneLogger;->logUpdateSTD_NAVI_PE_00_Info(IIIIII)V

"""),
        ins_before(".method public static v([B)V",
"""\
    sget-object v1, Lcom/mnsoft/navi/message/a;->bs:Lcom/hkmc/cluster/NavigationCluster;
""",
"""\
    invoke-static {v2}, Lcom/mnsoft/navi/d/LaneLogger;->logLaneInformation(Ljava/lang/Object;)V

"""),
    ]),
    # Cluster status calls, logged with a call-site tag.
    ("com/mnsoft/navi/NativeCall.smali", [
        ins_after(".method public static retCommonStatus(IIILjava/lang/String;)I",
"""\
    :sswitch_9df
""",
"""\
    invoke-static {p1}, Lcom/mnsoft/navi/d/LaneLogger;->logTunnelEnterState(I)V

"""),
        ins_after(".method public static retCommonStatus(IIILjava/lang/String;)I",
"""\
    if-nez v0, :cond_2b

""",
"""\
    const-string v0, "NativeCall:20039"

    invoke-static {p1, v0}, Lcom/mnsoft/navi/d/LaneLogger;->logNaviOperationStatus(ILjava/lang/String;)V

"""),
        ins_after(".method public static retCommonStatus(IIILjava/lang/String;)I",
"""\
    :cond_135c
""",
"""\
    const-string v0, "NativeCall:20072"

    invoke-static {p1, v0}, Lcom/mnsoft/navi/d/LaneLogger;->logNaviOperationStatus(ILjava/lang/String;)V

"""),
        ins_after(".method public static retCommonStatus(IIILjava/lang/String;)I",
"""\
    if-nez v0, :cond_139c
""",
"""\

    const-string v0, "NativeCall:20119"

    invoke-static {v6, v0}, Lcom/mnsoft/navi/d/LaneLogger;->logNaviOperationStatus(ILjava/lang/String;)V
"""),
        ins_after(".method public static sendClusterParser([BI)V",
"""\
    .registers 5
""",
"""\

    invoke-static {p0, p1}, Lcom/mnsoft/navi/d/LaneLogger;->logSendClusterParser([BI)V
"""),
        # The driver-assist map feed, logged only (debug.eg.adas_log): each of the three
        # entries hands its arguments to LaneLogger first thing, which copies them into a
        # preallocated ring and returns (a static call with no result: every register,
        # argument and the method's own code as they were).
        ins_after(".method public static sendClusterADASUnited(I[I[D[Ljava/lang/String;[B)V",
"""\
    .registers 8
""",
"""\

    invoke-static/range {p0 .. p4}, Lcom/mnsoft/navi/d/LaneLogger;->tapAdasUnited(I[I[D[Ljava/lang/String;[B)V
"""),
        ins_after(".method public static sendClusterADAS20(I[I[D[Ljava/lang/String;)V",
"""\
    .registers 6
""",
"""\

    invoke-static {p0, p1, p2, p3}, Lcom/mnsoft/navi/d/LaneLogger;->tapAdas20(I[I[D[Ljava/lang/String;)V
"""),
        ins_after(".method public static sendClusterADASParser([BI)V",
"""\
    .registers 4
""",
"""\

    invoke-static {p0, p1}, Lcom/mnsoft/navi/d/LaneLogger;->tapAdasParser([BI)V
"""),
        ins_before(".method public static updateDistanceUnit(I)V",
"""\
    invoke-static {}, Lcom/mnsoft/navi/message/a;->al()Lcom/hkmc/cluster/NavigationCluster;
""",
"""\
    invoke-static {p0}, Lcom/mnsoft/navi/d/LaneLogger;->logNaviDistanceUnit(I)V

"""),
        ins_before(".method public static updateDistanceUnitNew(I)V",
"""\
    invoke-static {}, Lcom/mnsoft/navi/message/a;->al()Lcom/hkmc/cluster/NavigationCluster;
""",
"""\
    invoke-static {p0}, Lcom/mnsoft/navi/d/LaneLogger;->logNaviDistanceUnitNew(I)V

"""),
    ]),
    # Day/night status sent to the cluster: read the flag, log it, then send
    # it (the cluster lookup moves after the log; same calls otherwise).
    ("com/mnsoft/navi/u.smali", [
        replace(".method private H(I)V",
"""\
    invoke-static {}, Lcom/mnsoft/navi/ab;->gW()Lcom/hkmc/cluster/NavigationCluster;

    move-result-object v0

    invoke-static {}, Lcom/mnsoft/navi/util/NaviConfig;->dZ()Z

    move-result v1
""",
"""\
    invoke-static {}, Lcom/mnsoft/navi/util/NaviConfig;->dZ()Z

    move-result v1

    const-string v0, "u:456"

    invoke-static {v1, v0}, Lcom/mnsoft/navi/d/LaneLogger;->logResponseNaviDayNightStatus(ZLjava/lang/String;)V

    invoke-static {}, Lcom/mnsoft/navi/ab;->gW()Lcom/hkmc/cluster/NavigationCluster;

    move-result-object v0
"""),
        replace(".method private be()I",
"""\
    invoke-static {}, Lcom/mnsoft/navi/ab;->gW()Lcom/hkmc/cluster/NavigationCluster;

    move-result-object v1

    invoke-static {}, Lcom/mnsoft/navi/util/NaviConfig;->dZ()Z

    move-result v2
""",
"""\
    invoke-static {}, Lcom/mnsoft/navi/util/NaviConfig;->dZ()Z

    move-result v2

    const-string v1, "u:3924"

    invoke-static {v2, v1}, Lcom/mnsoft/navi/d/LaneLogger;->logResponseNaviDayNightStatus(ZLjava/lang/String;)V

    invoke-static {}, Lcom/mnsoft/navi/ab;->gW()Lcom/hkmc/cluster/NavigationCluster;

    move-result-object v1
"""),
    ]),
    # Night flag and the operation status calls, logged (call-site tags).
    ("com/mnsoft/navi/util/NaviConfig.smali", [
        ins_after(".method public static ab(Z)V",
"""\
    .registers 1
""",
"""\

    invoke-static {p0}, Lcom/mnsoft/navi/d/LaneLogger;->logNaviConfigNightFlag(Z)V
"""),
        replace(".method public static ad(I)V",
"""\
    packed-switch p0, :pswitch_data_b8

    invoke-static {}, Lcom/mnsoft/navi/ab;->gW()Lcom/hkmc/cluster/NavigationCluster;

    move-result-object v0

    const/4 v1, 0x3
""",
"""\
    packed-switch p0, :pswitch_data_b8

    const/4 v1, 0x3

    const-string v0, "NaviConfig:2878"

    invoke-static {v1, v0}, Lcom/mnsoft/navi/d/LaneLogger;->logNaviOperationStatus(ILjava/lang/String;)V

    invoke-static {}, Lcom/mnsoft/navi/ab;->gW()Lcom/hkmc/cluster/NavigationCluster;

    move-result-object v0
"""),
        replace(".method public static ad(I)V",
"""\
    :pswitch_3c
    invoke-static {}, Lcom/mnsoft/navi/ab;->gW()Lcom/hkmc/cluster/NavigationCluster;
""",
"""\
    :pswitch_3c
    const-string v0, "NaviConfig:2899"

    invoke-static {v3, v0}, Lcom/mnsoft/navi/d/LaneLogger;->logNaviOperationStatus(ILjava/lang/String;)V

    invoke-static {}, Lcom/mnsoft/navi/ab;->gW()Lcom/hkmc/cluster/NavigationCluster;
"""),
        ins_after(".method public static ad(I)V",
"""\
    :cond_71
""",
"""\
    const-string v0, "NaviConfig:2952"

    invoke-static {v5, v0}, Lcom/mnsoft/navi/d/LaneLogger;->logNaviOperationStatus(ILjava/lang/String;)V

"""),
        ins_after(".method public static ad(I)V",
"""\
    if-nez v0, :cond_9d

""",
"""\
    const-string v0, "NaviConfig:2977"

    invoke-static {v3, v0}, Lcom/mnsoft/navi/d/LaneLogger;->logNaviOperationStatus(ILjava/lang/String;)V

"""),
        ins_after(".method public static ad(I)V",
"""\
    :cond_9d
""",
"""\
    const-string v0, "NaviConfig:2996"

    invoke-static {v6, v0}, Lcom/mnsoft/navi/d/LaneLogger;->logNaviOperationStatus(ILjava/lang/String;)V

"""),
    ]),
    # Cluster listener callbacks, logged on entry.
    ("com/mnsoft/navi/y.smali", [
        ins_after(".method public onHandleCANStatusCheck(Z)V",
"""\
    .registers 8
""",
"""\

    invoke-static {p1}, Lcom/mnsoft/navi/d/LaneLogger;->logOnHandleCANStatusCheck(Z)V
"""),
        ins_after(".method public onHandleNaviAliveStatus()V",
"""\
    .registers 3
""",
"""\

    invoke-static {}, Lcom/mnsoft/navi/d/LaneLogger;->logOnHandleNaviAliveStatus()V
"""),
        ins_after(".method public onHandleNaviDayNightStatus()V",
"""\
    .registers 3
""",
"""\

    invoke-static {}, Lcom/mnsoft/navi/d/LaneLogger;->logOnHandleNaviDayNightStatus()V
"""),
        # Day/night status: logged before it is sent (as in u.H).
        replace(".method public onHandleNaviDayNightStatus()V",
"""\
    invoke-static {}, Lcom/mnsoft/navi/ab;->gW()Lcom/hkmc/cluster/NavigationCluster;

    move-result-object v0

    invoke-static {}, Lcom/mnsoft/navi/util/NaviConfig;->dZ()Z

    move-result v1
""",
"""\
    invoke-static {}, Lcom/mnsoft/navi/util/NaviConfig;->dZ()Z

    move-result v1

    const-string v0, "y:586"

    invoke-static {v1, v0}, Lcom/mnsoft/navi/d/LaneLogger;->logResponseNaviDayNightStatus(ZLjava/lang/String;)V

    invoke-static {}, Lcom/mnsoft/navi/ab;->gW()Lcom/hkmc/cluster/NavigationCluster;

    move-result-object v0
"""),
        ins_after(".method public onHandleNaviSCCSync()V",
"""\
    .registers 4
""",
"""\

    invoke-static {}, Lcom/mnsoft/navi/d/LaneLogger;->logOnHandleNaviSCCSync()V
"""),
    ]),
]


# Each app's edits, and the classes of ours they may call (smali descriptors).
APPS = {
    "gpm": (GPM_EDITS, (GPM_PKG + "LaneLogger;", GPM_PKG + "TurnFormat;", GPM_PKG + "MediaResume;",
                        GPM_PKG + "ConnectivityKey;", GPM_PKG + "AaLink;", GPM_PKG + "NameProbe;", GPM_PKG + "NameLines;",
                        GPM_PKG + "AaHevc;")),
    "navi": (NAVI_EDITS, (NAVI_PKG + "LaneLogger;",)),
}

CALL = re.compile(r"(L[\w/$]+;)->([\w$<>]+)(\([^)]*\)\S+)")


def method_span(text, sig):
    starts = [m.start() for m in re.finditer("^" + re.escape(sig) + "$", text, re.M)]
    if len(starts) != 1:
        raise SystemExit(f"FATAL: '{sig}' found {len(starts)} times (want 1)")
    end = text.find("\n.end method\n", starts[0])
    if end < 0:
        raise SystemExit(f"FATAL: no .end method after '{sig}'")
    return starts[0], end + len("\n.end method\n")


def apply_edits(path, rel, edits, markers):
    text = path.read_text()
    for mark in markers:
        if mark in text:
            raise SystemExit(f"FATAL: {rel} already calls {mark} (already patched?)")
    for n, e in enumerate(edits, 1):
        start, end = method_span(text, e.method)
        body = text[start:end]
        if e.sha256 is not None:
            got = hashlib.sha256(body.encode()).hexdigest()
            if got != e.sha256:
                raise SystemExit(f"FATAL: {rel} {e.method}: base method differs "
                                 f"(sha256 {got}, want {e.sha256})")
            body = e.new if e.rename is None else e.new + "\n" + e.rename + body[len(e.method):]
        else:
            count = body.count(e.old)
            if count != 1:
                raise SystemExit(f"FATAL: {rel} {e.method}: anchor {n} found "
                                 f"{count} times (want 1):\n{e.old}")
            body = body.replace(e.old, e.new)
        text = text[:start] + body + text[end:]
    path.write_text(text)


def check_calls(out, edit_sets, markers):
    """Every call our edits add into our classes must exist there."""
    missing = set()
    for _, edits in edit_sets:
        for e in edits:
            for cls, name, desc in CALL.findall(e.new):
                if cls not in markers:
                    continue
                smali = (out / (cls[1:-1] + ".smali")).read_text()
                if not re.search(r"^\.method .*\b" + re.escape(name + desc) + "$",
                                 smali, re.M):
                    missing.add(f"{cls}->{name}{desc}")
    if missing:
        raise SystemExit("FATAL: edits call methods our classes lack:\n  "
                         + "\n  ".join(sorted(missing)))


FIELD = re.compile(r"(L[\w/$]+;)->([\w$]+):(\[*(?:L[\w/$]+;|[ZBSCIJFD]))")


def check_base_refs(out, edit_sets, markers):
    """Every method and field of the app's own classes that our edits name must
    be in the tree (an anchor can match while a name it relies on moved)."""
    missing = set()
    for _, edits in edit_sets:
        for e in edits:
            for cls, name, desc in CALL.findall(e.new):
                if cls not in markers and (out / (cls[1:-1] + ".smali")).exists() \
                        and not declares(out, cls, name + desc):
                    missing.add(f"{cls}->{name}{desc}")
            for cls, name, typ in FIELD.findall(e.new):
                if cls not in markers and (out / (cls[1:-1] + ".smali")).exists() \
                        and not field_declared(out, cls, name + ":" + typ):
                    missing.add(f"{cls}->{name}:{typ}")
    if missing:
        raise SystemExit("FATAL: edits name app methods or fields the base lacks:\n  "
                         + "\n  ".join(sorted(missing)))


def field_declared(out, cls, field):
    """cls or a superclass has field. Classes outside the tree are the
    framework's: taken as having it, but java.lang.Object has no fields."""
    while cls:
        path = out / (cls[1:-1] + ".smali")
        if not path.exists():
            return cls != "Ljava/lang/Object;"
        text = path.read_text()
        if re.search(r"^\.field (?:[\w-]+ )*" + re.escape(field) + r"(?: = .*)?$", text, re.M):
            return True
        sup = re.search(r"^\.super (L[^;]+;)$", text, re.M)
        cls = sup.group(1) if sup else None
    return False


OBJECT_METHODS = ("<init>()", "clone()", "equals(", "finalize()", "getClass()",
                  "hashCode()", "notify()", "notifyAll()", "toString()", "wait(")


def declares(out, cls, sig):
    """cls or a superclass has method sig. Classes outside the tree are the
    framework's: taken as having it, but for java.lang.Object only its own."""
    while cls:
        path = out / (cls[1:-1] + ".smali")
        if not path.exists():
            return cls != "Ljava/lang/Object;" or sig.startswith(OBJECT_METHODS)
        text = path.read_text()
        if re.search(r"^\.method (?:[\w-]+ )*" + re.escape(sig) + "$", text, re.M):
            return True
        sup = re.search(r"^\.super (L[^;]+;)$", text, re.M)
        cls = sup.group(1) if sup else None
    return False


METHOD_LINE = re.compile(r"^\.method (?:[\w-]+ )*([\w$<>]+\([^)]*\)\S+)$", re.M)


def check_removed_methods(base, out, edit_sets):
    """A method our edits take out of an app class (or give another signature) must be called
    nowhere in the tree: the assembler takes a call to a missing method, and only the car would
    show it."""
    gone = []
    for rel, _ in edit_sets:
        cls = "L" + rel[:-len(".smali")] + ";"
        before = set(METHOD_LINE.findall((base / rel).read_text()))
        after = set(METHOD_LINE.findall((out / rel).read_text()))
        gone += [cls + "->" + sig for sig in sorted(before - after)]
    if not gone:
        return
    left = []
    for smali in sorted(out.rglob("*.smali")):
        text = smali.read_text()
        left += [f"{smali.relative_to(out)}: {ref}" for ref in gone if ref in text]
    if left:
        raise SystemExit("FATAL: calls left to methods the edits took out:\n  " + "\n  ".join(left))


def check_app_calls(out, classes):
    """Every method of the app's own classes that our classes call must be in
    the tree (a stub that drifted would be a NoSuchMethodError on the car)."""
    ours = {"L" + p.relative_to(classes).with_suffix("").as_posix() + ";"
            for p in classes.rglob("*.smali")}
    missing = set()
    for smali in sorted(classes.rglob("*.smali")):
        for cls, name, desc in CALL.findall(smali.read_text()):
            if cls not in ours and not declares(out, cls, name + desc):
                missing.add(f"{cls}->{name}{desc}")
    if missing:
        raise SystemExit("FATAL: our classes call app methods the base lacks:\n  "
                         + "\n  ".join(sorted(missing)))


# What our classes reach in the app's own by name at run time (reflection), which the call check
# above can't see: (class, method) and (class, field).
REFLECTED = {
    "gpm": ([("Lcom/google/android/projection/sink/b/l;", "setNightMode(I)V"),
             ("Lcom/google/android/projection/sink/b/l;", "v(I)V"),
             (GPM_PKG + "GpmNaviTBTManager;", "updateTPCrossroadName(Ljava/lang/String;)V"),
             (GPM_PKG + "GpmNaviTBTManager;", "updateTPFlexibleDestinationName(Ljava/lang/String;)V")],
            [("Lcom/google/android/projection/protocol/SensorSource;", "SENSOR_TYPE_NIGHT_MODE:I")]),
}


def check_reflected(out, app):
    """Every method and field our classes look up by name must be in the tree
    (a miss would only switch the feature off on the car, without a word)."""
    methods, fields = REFLECTED.get(app, ([], []))
    missing = [f"{cls}->{sig}" for cls, sig in methods
               if not (out / (cls[1:-1] + ".smali")).exists() or not declares(out, cls, sig)]
    for cls, field in fields:
        path = out / (cls[1:-1] + ".smali")
        if not path.exists() or not re.search(r"^\.field (?:[\w-]+ )*" + re.escape(field) + r"(?: = .*)?$",
                                              path.read_text(), re.M):
            missing.append(f"{cls}->{field}")
    if missing:
        raise SystemExit("FATAL: our classes look up names the base lacks:\n  "
                         + "\n  ".join(sorted(missing)))


# Text the cluster and the HUD show: the String fields GPM writes into the cluster's frames, and
# the HUD list's bytes. Each comes straight out of NameLines (itself, or NameProbe's hooks, which
# end in it), so no name has more than two lines; the turn list's exit number is not a name.
NAME_GUARDS = tuple(GPM_PKG + g for g in (
    "NameLines;->atMostTwo(Ljava/lang/String;)Ljava/lang/String;",
    "NameProbe;->road(Ljava/lang/Object;Ljava/lang/String;)Ljava/lang/String;",
    "NameProbe;->dest(Ljava/lang/Object;Ljava/lang/String;)Ljava/lang/String;",
    "NameProbe;->hud(Ljava/lang/String;)Ljava/lang/String;"))
NOT_NAMES = ("Lcom/hkmc/cluster/NavigationCluster$TurnList;->exitNumber:Ljava/lang/String;",)
CLUSTER_TEXT = re.compile(r"^ *iput-object ([vp]\d+), [vp]\d+, (Lcom/hkmc/cluster/[\w/$]+;->\w+:Ljava/lang/String;)$", re.M)
HUD_BYTES = re.compile(r"^ *invoke-virtual \{([vp]\d+), [vp]\d+\}, Ljava/lang/String;->getBytes\(Ljava/lang/String;\)\[B$", re.M)
# The road name, the destination name (two senders), the turn list's names, the HUD list.
NAME_SENDS = 5
READS_ONLY = ("if-", "iput", "sput", "aput", "invoke", "return", "throw", "monitor-", "fill-array-data",
              "packed-switch", "sparse-switch", "check-cast")


def name_source(lines, i, reg):
    """The instruction that last set reg before line i (scanning back in the method), and the one
    before it: (insn, previous insn), or None."""
    for j in range(i - 1, -1, -1):
        insn = lines[j].strip()
        if insn.startswith(".method "):
            return None
        if not insn or insn.startswith((".", ":", "#")):
            continue
        op, _, args = insn.partition(" ")
        if op.startswith(READS_ONLY) or args.split(",")[0].strip() != reg:
            continue
        for k in range(j - 1, -1, -1):
            prev = lines[k].strip()
            if prev and not prev.startswith((".", ":", "#")):
                return insn, prev
        return insn, ""
    return None


def check_names(out):
    """Every name GPM sends to the cluster or the HUD comes out of NameLines, and there are
    NAME_SENDS of them: a new text path stops the build until it is guarded and counted."""
    sends, bad = 0, []
    for smali in sorted(out.rglob("*.smali")):
        text = smali.read_text(errors="replace")
        if "Lcom/hkmc/cluster/" not in text:
            continue
        lines = text.splitlines()
        starts = {}
        pos = 0
        for n, line in enumerate(lines):
            starts[pos] = n
            pos += len(line) + 1
        found = [(m, m.group(2)) for m in CLUSTER_TEXT.finditer(text) if m.group(2) not in NOT_NAMES]
        if "Lcom/hkmc/cluster/NavigationCluster;->updateTPTurnListNew" in text:
            found += [(m, "the HUD list's bytes") for m in HUD_BYTES.finditer(text)]
        for m, what in found:
            i = starts[text.rfind("\n", 0, m.start()) + 1]
            src = name_source(lines, i, m.group(1))
            ok = (src is not None and src[0] == "move-result-object " + m.group(1)
                  and src[1].startswith("invoke-static ") and src[1].endswith(NAME_GUARDS))
            sends += 1
            if not ok:
                bad.append(f"{smali.relative_to(out)}:{i + 1} {what}")
    if bad:
        raise SystemExit("FATAL: names sent without NameLines (at most two lines):\n  " + "\n  ".join(bad))
    if sends != NAME_SENDS:
        raise SystemExit(f"FATAL: {sends} name sends to the cluster and the HUD, NAME_SENDS is {NAME_SENDS}: "
                         "guard and count a new one")
    print(f"names: {sends} sends, each through NameLines")


def main():
    if len(sys.argv) == 3 and sys.argv[1] == "check-names":
        check_names(Path(sys.argv[2]).resolve())
        return 0
    if len(sys.argv) != 5 or sys.argv[1] not in APPS:
        raise SystemExit(__doc__)
    edit_sets, markers = APPS[sys.argv[1]]
    base, classes, out = (Path(p).resolve() for p in sys.argv[2:5])
    if out == base or base in out.parents or out in base.parents:
        raise SystemExit("FATAL: <out tree> must be separate from <base tree>")
    if out.exists():
        shutil.rmtree(out)
    shutil.copytree(base, out)

    installed = 0
    for smali in sorted(classes.rglob("*.smali")):
        dst = out / smali.relative_to(classes)
        if dst.exists():
            raise SystemExit(f"FATAL: {dst.relative_to(out)} is already in the base tree")
        dst.parent.mkdir(parents=True, exist_ok=True)
        shutil.copy2(smali, dst)
        installed += 1
    for mark in markers:
        if not (out / (mark[1:-1] + ".smali")).exists():
            raise SystemExit(f"FATAL: {mark} not among the compiled classes")
    print(f"installed {installed} compiled classes")

    for rel, edits in edit_sets:
        apply_edits(out / rel, rel, edits, markers)
        print(f"patched {rel}: {len(edits)} edits")
    check_calls(out, edit_sets, markers)
    check_base_refs(out, edit_sets, markers)
    check_removed_methods(base, out, edit_sets)
    check_app_calls(out, classes)
    check_reflected(out, sys.argv[1])
    if sys.argv[1] == "gpm":
        check_names(out)
    return 0


if __name__ == "__main__":
    sys.exit(main())
