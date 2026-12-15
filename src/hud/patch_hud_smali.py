#!/usr/bin/env python3
"""Apply Evergreen's HUD / turn-by-turn smali edits to a base smali tree.

usage: patch_hud_smali.py gpm|navi <base tree> <classes smali> <out tree>

  gpm   HKMC_GPM (Android Auto): roundabout icons, no
        spinner (type 65) fallback, ahead icons with angle,
        the connection timing behind
        persist.eg.aa_link (AaLink: for wireless sessions an 8 s ping
        timeout and a 1 s wait before a reconnect after a connection
        error, up to 6 unacknowledged video frames), music back after a
        dropped session (MediaResume), and the custom key's connectivity
        pop-over closed when GPM brought AA forward for that press
        (ConnectivityKey).
  navi  HKMC_Navi_ExSL (car navigation)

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
    ("com/google/android/projection/protocol/VideoSink.smali", [
        # Video frames that may wait for the phone's acknowledgement (aa_link:
        # 6; GPM's 4).
        pass_through(".method public init(IJ)Z", MAX_UNACKED, "maxUnackedFrames(I)I"),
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
    # Day/night (b/l) goes through LaneLogger.nightFor.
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

"""),
    ]),
    # The turn-by-turn manager.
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
        # End of guidance: reset roundabout memory.
        ins_after(".method private releaseGuidance()V",
"""\
    .registers 12
""",
"""\

    invoke-static {}, Lcom/google/android/projection/sink/navigation/TurnFormat;->resetRoundabout()V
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
        # The turns-ahead maneuver's angle and exit number go to aheadType too. v1 holds
        # the current turn type until the frame is built, so the array index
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
        # The destination: the arrival message (6) and a DESTINATION turn both
        # go to setDestinationDisplayType (the flag on its side of the road,
        # 113/114, or 112) instead of the base's plain type 3.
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
        # The turn frame goes to the cluster through TurnFormat.sendTBT.
        replace(".method private updateTBTInfo()V",
"""\
    invoke-virtual/range {v0 .. v9}, Lcom/hkmc/cluster/NavigationCluster;->updateTBTInfo(IIFFIIIII)V
""",
"""\
    invoke-static/range {v0 .. v9}, Lcom/google/android/projection/sink/navigation/TurnFormat;->sendTBT(Lcom/hkmc/cluster/NavigationCluster;IIFFIIIII)V
"""),
        # Teardown (also stop below): stop the car lanes receiver and clear any
        # maneuver state left for the cluster.
        ins_after(".method public destroy()V",
"""\
    .registers 3
""",
"""\

    invoke-static {}, Lcom/google/android/projection/sink/navigation/LaneLogger;->stopCarLanes()V

    iget-object v0, p0, Lcom/google/android/projection/sink/navigation/GpmNaviTBTManager;->mClusterService:Lcom/hkmc/cluster/NavigationCluster;

    invoke-static {v0}, Lcom/google/android/projection/sink/navigation/TurnFormat;->onDisconnect(Lcom/hkmc/cluster/NavigationCluster;)V
"""),
        # Each maneuver is handed to TurnFormat (roundabout memory); NAVDUMP to
        # LaneLogger.onNavDump.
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
    invoke-static {p3, p2, p4, p5}, Lcom/google/android/projection/sink/navigation/TurnFormat;->onNextTurn(IIII)V

"""),
        # Status: TurnFormat tracks it.
        ins_after(".method public onStatus(I)V",
"""\
    .registers 4
""",
"""\

    invoke-static {p1}, Lcom/google/android/projection/sink/navigation/TurnFormat;->onStatus(I)V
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
    ]),
]


NAVI_EDITS = [
    ("com/mnsoft/navi/d/a.smali", [
        # sendClusterData's frames, at its start: the compass kept and a route's end
        # noticed, for the compass resend.
        ins_after(".method public static sendClusterData(I[I[D[Ljava/lang/String;[B)V",
"""\
    .registers 18
""",
"""\

    invoke-static/range {p0 .. p1}, Lcom/mnsoft/navi/d/LaneLogger;->noteClusterData(I[I)V
"""),
    ]),
    # The engine's tunnel state (to GPM, for day and night).
    ("com/mnsoft/navi/NativeCall.smali", [
        ins_after(".method public static retCommonStatus(IIILjava/lang/String;)I",
"""\
    :sswitch_9df
""",
"""\
    invoke-static {p1}, Lcom/mnsoft/navi/d/LaneLogger;->logTunnelEnterState(I)V

"""),
    ]),
]


# Each app's edits, and the classes of ours they may call (smali descriptors).
APPS = {
    "gpm": (GPM_EDITS, (GPM_PKG + "LaneLogger;", GPM_PKG + "TurnFormat;", GPM_PKG + "MediaResume;",
                        GPM_PKG + "ConnectivityKey;", GPM_PKG + "AaLink;")),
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
             ("Lcom/google/android/projection/sink/b/l;", "v(I)V")],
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


def main():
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
    return 0


if __name__ == "__main__":
    sys.exit(main())
