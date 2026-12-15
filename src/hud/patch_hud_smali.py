#!/usr/bin/env python3
"""Apply Evergreen's HUD / turn-by-turn smali edits to a base smali tree.

usage: patch_hud_smali.py gpm|navi <base tree> <classes smali> <out tree>

  gpm   HKMC_GPM (Android Auto): the connection timing behind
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
        # Teardown (also stop below): stop the car lanes receiver.
        ins_after(".method public destroy()V",
"""\
    .registers 3
""",
"""\

    invoke-static {}, Lcom/google/android/projection/sink/navigation/LaneLogger;->stopCarLanes()V
"""),
        # Start the car lanes receiver.
        replace(".method public start()V",
"""\
    .registers 2

""",
"""\
    .registers 3

    iget-object v0, p0, Lcom/google/android/projection/sink/navigation/GpmNaviTBTManager;->mContext:Landroid/content/Context;

    invoke-static {v0}, Lcom/google/android/projection/sink/navigation/LaneLogger;->startCarLanes(Landroid/content/Context;)V

"""),
        ins_after(".method public stop()V",
"""\
    .registers 2
""",
"""\

    invoke-static {}, Lcom/google/android/projection/sink/navigation/LaneLogger;->stopCarLanes()V
"""),
    ]),
]


NAVI_EDITS = [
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
    "gpm": (GPM_EDITS, (GPM_PKG + "LaneLogger;", GPM_PKG + "MediaResume;",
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
