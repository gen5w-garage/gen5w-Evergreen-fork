#!/usr/bin/env python3
"""Host tests for GPM edits in src/hud/patch_hud_smali.py: each finds its one
instruction sequence, changes only what it means to, and stops the run on any
other shape. The base text is built from each edit's own anchor, so no app
code is kept here.

    python3 src/hud/gpm/test/patch_smali_test.py
"""

import contextlib
import importlib.util
import io
import re
import shutil
import sys
import tempfile
from pathlib import Path

sys.dont_write_bytecode = True
HERE = Path(__file__).resolve().parent
_spec = importlib.util.spec_from_file_location("patch_hud_smali", HERE.parents[1] / "patch_hud_smali.py")
P = importlib.util.module_from_spec(_spec)
_spec.loader.exec_module(P)

EDITS = dict(P.GPM_EDITS)
MARKERS = P.APPS["gpm"][1]
WORK = Path(tempfile.mkdtemp(prefix="patch_smali_test."))


def check(cond, msg):
    if not cond:
        raise SystemExit("FAIL: " + msg)


def one_edit(rel, needle):
    found = [e for e in EDITS.get(rel, []) if e.old is not None and needle in e.old]
    check(len(found) == 1, f"{rel}: one edit anchored on {needle!r} (found {len(found)})")
    return found[0]


def method(sig, body):
    return f"{sig}\n    .registers 16\n\n{body}" + ("" if body.endswith(".end method\n") else "\n    return-void\n.end method\n")


def apply(rel, text, edits=None):
    """The class text after the edits for rel (or only those given), or None when the run stops."""
    path = WORK / "Class.smali"
    path.write_text(".class public LTest;\n.super Ljava/lang/Object;\n\n\n# virtual methods\n" + text)
    try:
        P.apply_edits(path, rel, EDITS[rel] if edits is None else edits, MARKERS)
    except SystemExit:
        return None
    return path.read_text()[len(".class public LTest;\n.super Ljava/lang/Object;\n\n\n# virtual methods\n"):]


def changed_lines(before, after):
    a, b = before.splitlines(), after.splitlines()
    check(len(a) == len(b), "the edit replaces instructions in place (same line count)")
    return [(i, x, y) for i, (x, y) in enumerate(zip(a, b)) if x != y]


def insns_before(lines, i, n):
    """The n instructions before line i, nearest first (blank lines and comments skipped)."""
    found = []
    while len(found) < n:
        i -= 1
        s = lines[i].strip()
        if s and not s.startswith("#"):
            found.append(s)
    return found


def insn_after(lines, i):
    i += 1
    while lines[i].strip() == "" or lines[i].strip().startswith("#"):
        i += 1
    return lines[i].strip()


def refused(rel, text, why, edits=None):
    check(apply(rel, text, edits) is None, f"{rel}: refused when {why}")


AA_LINK_SRC = HERE.parents[0] / "src/com/google/android/projection/sink/navigation/AaLink.java"


def link_edit(rel, call):
    found = [e for e in EDITS.get(rel, []) if "AaLink;->" + call in e.new]
    check(len(found) == 1, f"{rel}: one edit calls AaLink.{call} (found {len(found)})")
    return found[0]


def inserted_only(before, after):
    """The instructions after has that before lacks, when before's lines are all kept, in order."""
    a, b = before.splitlines(), after.splitlines()
    added, k = [], 0
    for line in b:
        if k < len(a) and line == a[k]:
            k += 1
        else:
            added.append(line.strip())
    check(k == len(a), "nothing of GPM's is changed or removed")
    return [x for x in added if x and not x.startswith("#")]


def check_pass_through(name, rel, call, load, use, reg, wide, lead="", tail=""):
    """The edit puts GPM's value through AaLink.call and back, between load and use, and nothing else."""
    e = link_edit(rel, call)
    base = method(e.method, lead + e.old + tail)
    only = [e]  # the file's other edits are tested on their own
    out = apply(rel, base, only)
    check(out is not None, f"{name}: the stock shape is found")
    regs = f"{reg}, v{int(reg[1:]) + 1}" if wide else reg
    check(inserted_only(base, out) == [
        f"invoke-static {{{regs}}}, Lcom/google/android/projection/sink/navigation/AaLink;->{call}",
        ("move-result-wide " if wide else "move-result ") + reg],
        f"{name}: only the call and its move-result into {reg} are added")
    lines = [l.strip() for l in out.splitlines() if l.strip() and not l.strip().startswith("#")]
    k = lines.index(f"invoke-static {{{regs}}}, Lcom/google/android/projection/sink/navigation/AaLink;->{call}")
    check(lines[k - 1] == load and lines[k + 2] == use,
          f"{name}: right after {load!r}, right before {use!r}")
    check(lead in out and tail in out, f"{name}: the rest of the method is left alone")
    # AaLink gives GPM's value back unless the switch is 1 (AaLinkTest); its signature is the one called.
    jname, jdesc = call.split("(", 1)
    jtype = {"J": "long", "I": "int"}[jdesc[-1]]
    check(re.search(rf"public static {jtype} {jname}\({jtype} gpm\)", AA_LINK_SRC.read_text()) is not None,
          f"{name}: AaLink.{jname} takes and returns GPM's {jtype}")

    refused(rel, out, f"{name}: already patched", only)
    refused(rel, method(e.method, e.old.replace(load, load.replace(reg, "v9"))),
            f"{name}: the value is loaded into another register", only)
    refused(rel, method(e.method, e.old + "\n" + e.old), f"{name}: the anchor is there twice", only)
    refused(rel, method(e.method.replace("(", "Other(", 1), e.old), f"{name}: the method is missing", only)
    refused(rel, method(e.method, e.old) + method(e.method, e.old), f"{name}: the method is there twice", only)
    return e


GAL_RECEIVER = "com/google/android/projection/protocol/GalReceiver.smali"
# A made-up second assignment of the field after the edit's anchor: left as it is
OTHER_TIMEOUT = """
    :cond_1d5
    const-wide/16 v1, 0x1388

    iput-wide v1, p0, Lcom/google/android/projection/protocol/GalReceiver;->mPingTimeoutMs:J
"""


def test_ping_timeout():
    e = check_pass_through("ping timeout", GAL_RECEIVER, "pingTimeoutMs(J)J", "const-wide/16 v1, 0xbb8",
                           "iput-wide v1, p0, Lcom/google/android/projection/protocol/GalReceiver;->mPingTimeoutMs:J",
                           "v1", True, tail=OTHER_TIMEOUT)
    check("const/4 v2, 0x2" in e.old and "if-ne v1, v2, :cond_1d5" in e.old,
          "ping timeout: the branch taken when mGpmStartMode is 2 (wireless)")
    check(OTHER_TIMEOUT not in e.old, "ping timeout: another assignment of the field is not part of the edit")
    refused(GAL_RECEIVER, method(e.method, e.old.replace("const/4 v2, 0x2", "const/4 v2, 0x1")), "ping timeout: it is the wired branch", [e])
    refused(GAL_RECEIVER, method(e.method, e.old.replace("mPingTimeoutMs", "mOtherMs")), "ping timeout: the value goes elsewhere", [e])
    refused(GAL_RECEIVER, method(e.method, e.old.replace("0xbb8", "0x7d0")), "ping timeout: GPM's value differs", [e])
    print("PASS: wireless ping timeout through AaLink (GPM's 3000 ms unless aa_link), other assignments untouched, other shapes refused.")


CLUSTER_TYPE = "Lcom/google/android/projection/proto/Protos$NavigationStatusService$InstrumentClusterType;"


def test_nav_cluster_type():
    e = one_edit(GAL_RECEIVER, "InstrumentClusterType;->ENUM")
    nav_init = (f"    const/16 v2, 0x9\n\n    const/16 v5, 0x1f4\n\n{e.old}\n    const/16 v7, 0x1e0\n\n"
                "    invoke-virtual/range {v1 .. v9}, Lcom/google/android/projection/protocol/NavigationStatus;->init("
                f"IJIL{CLUSTER_TYPE[1:]}III)Z\n")
    out = apply(GAL_RECEIVER, method(e.method, nav_init), [e])
    check(out is not None, "nav cluster type: applies to the service's setup")
    lines = [l.strip() for l in out.splitlines() if l.strip()]
    i = lines.index("invoke-static {}, Lcom/google/android/projection/sink/navigation/LaneLogger;->navImageMode()Z")
    check(lines[i + 1:i + 4] == ["move-result v6", "if-eqz v6, :eg_nav_enum", f"sget-object v6, {CLUSTER_TYPE}->IMAGE:{CLUSTER_TYPE}"],
          "nav cluster type: IMAGE only when navImageMode says so")
    check(lines[i + 4:i + 8] == ["goto :eg_nav_type", ":eg_nav_enum", f"sget-object v6, {CLUSTER_TYPE}->ENUM:{CLUSTER_TYPE}", ":eg_nav_type"],
          "nav cluster type: otherwise GPM's ENUM, then on to the same setup call")
    check(lines[i + 8] == "const/16 v7, 0x1e0", "nav cluster type: the picture size that follows is untouched")
    refused(GAL_RECEIVER, method(e.method, nav_init.replace("sget-object v6,", "sget-object v5,")), "nav cluster type: another register", [e])
    refused(GAL_RECEIVER, method(e.method, nav_init.replace("->ENUM:", "->IMAGE:")), "nav cluster type: GPM already asks for pictures", [e])
    print("PASS: the navigation service asks for turn pictures only when navImageMode is true; GPM's ENUM otherwise.")


CONNECTION_HANDLER = "com/google/android/projection/service/GalReceiverService$ConnectionHandler.smali"
RECONNECT = "Lcom/google/android/projection/service/GalReceiverService;->access$6700(Lcom/google/android/projection/service/GalReceiverService;I)V"


def test_reconnect_wait():
    # The same constant feeding something else stays.
    lead = """\
    const/16 v4, 0xbb8

    invoke-static {v0, v4}, Lcom/google/android/projection/service/GalReceiverService;->access$1800(Lcom/google/android/projection/service/GalReceiverService;I)V

"""
    e = check_pass_through("reconnect wait", CONNECTION_HANDLER, "retryMs(I)I", "const/16 v4, 0xbb8",
                           "invoke-static {v0, v4}, " + RECONNECT, "v4", False, lead=lead)
    check('"Connection Error - retry Wireless connection"' in e.old, "reconnect wait: after the wireless connection error")
    refused(CONNECTION_HANDLER, method(e.method, e.old.replace("retry Wireless connection", "retry USB connection")),
            "reconnect wait: it is not the wireless error", [e])
    refused(CONNECTION_HANDLER, method(e.method, e.old.replace("access$6700", "access$6600")), "reconnect wait: the value goes elsewhere", [e])
    refused(CONNECTION_HANDLER, method(e.method, e.old.replace("0xbb8", "0x7d0")), "reconnect wait: GPM's value differs", [e])

    # The other caller (after an emergency call, no wait) and the method itself stay stock.
    for rel, edits in P.GPM_EDITS:
        check(rel != "com/google/android/projection/service/GalReceiverService$8.smali",
              "no edit in GalReceiverService$8 (its reconnect has no wait)")
        for x in edits:
            check("sendWifiReconnectMessage" not in x.method, "sendWifiReconnectMessage itself is not edited")
            check(x is e or RECONNECT not in (x.old or "") + x.new, "no other sendWifiReconnectMessage call is edited")
    print("PASS: wireless reconnect wait through AaLink (GPM's 3000 ms unless aa_link), other callers unchanged.")


VIDEO_SINK = "com/google/android/projection/protocol/VideoSink.smali"


def test_unacked_frames():
    e = check_pass_through("unacked frames", VIDEO_SINK, "maxUnackedFrames(I)I", "const/4 v0, 0x4",
                           "invoke-virtual {p0, v0}, Lcom/google/android/projection/protocol/VideoSink;->nativeSetMaxUnackedFrames(I)V",
                           "v0", False)
    refused(VIDEO_SINK, method(e.method, e.old.replace("nativeSetMaxUnackedFrames", "nativeSetOther")),
            "unacked frames: the value goes elsewhere", [e])
    refused(VIDEO_SINK, method(e.method, e.old.replace("0x4", "0x3")), "unacked frames: GPM's value differs", [e])
    # No other edit in VideoSink.init changes a value: the logger only reads v0 after the call.
    for x in EDITS[VIDEO_SINK]:
        if x is not e and x.method == e.method:
            check(x.new.startswith(x.old) and "move-result" not in x.new, "unacked frames: the other edit only adds a log call")
    print("PASS: unacknowledged video frames through AaLink (GPM's 4 unless aa_link), other shapes refused.")


AA_HEVC = "Lcom/google/android/projection/sink/navigation/AaHevc;->"
AA_HEVC_SRC = HERE.parents[0] / "src/com/google/android/projection/sink/navigation/AaHevc.java"
GAL_SERVICE = "com/google/android/projection/service/GalReceiverService.smali"


def test_aa_hevc_hooks():
    """The codec type offered goes through AaHevc.codecType (GPM's 3 unless aa_hevc and its test
    say 7), the phone's choice to AaHevc.onSetup, and the test starts with GPM's service."""
    src = AA_HEVC_SRC.read_text()
    getnum = "invoke-virtual {p1}, Lcom/google/android/projection/proto/Protos$MediaCodecType;->getNumber()I"
    native = "invoke-virtual {p0, v0}, Lcom/google/android/projection/protocol/VideoSink;->nativeSetCodecType(I)V"
    e = hook(VIDEO_SINK, AA_HEVC + "codecType(I)I")
    check(e.method == ".method public setCodecType(Lcom/google/android/projection/proto/Protos$MediaCodecType;)V",
          "codecType: in VideoSink.setCodecType")
    base = method(e.method, f"    {getnum}\n\n" + e.old)
    out = apply(VIDEO_SINK, base, [e])
    check(out is not None, "codecType: the stock shape is found")
    check(inserted_only(base, out) == ["invoke-static {v0}, " + AA_HEVC + "codecType(I)I", "move-result v0"],
          "codecType: only the call and its move-result into v0 are added")
    lines = insns(out)
    k = lines.index("invoke-static {v0}, " + AA_HEVC + "codecType(I)I")
    check(lines[k - 2:k] == [getnum, "move-result v0"] and lines[k + 1:k + 3] == ["move-result v0", native],
          "codecType: between GPM's type (getNumber) and nativeSetCodecType, the same register")
    check(re.search(r"public static int codecType\(int gpm\)", src) is not None,
          "codecType: AaHevc.codecType takes and returns GPM's int")
    refused(VIDEO_SINK, out, "codecType: already patched", [e])
    refused(VIDEO_SINK, method(e.method, e.old.replace("move-result v0", "move-result v1")),
            "codecType: the type is in another register", [e])
    refused(VIDEO_SINK, method(e.method, e.old.replace("nativeSetCodecType", "nativeSetOther")),
            "codecType: the type goes elsewhere", [e])
    refused(VIDEO_SINK, method(e.method.replace("(", "Other(", 1), e.old), "codecType: the method is missing", [e])

    e = hook(VIDEO_SINK, AA_HEVC + "onSetup(I)V")
    check(e.method == ".method public setupCallback(I)I", "onSetup: in VideoSink.setupCallback")
    base = (f"{e.method}\n    .registers 3\n\n{e.old}\n    invoke-interface {{v0}}, "
            "Lcom/google/android/projection/protocol/VideoSink$ProjectionListener;->onPreparedVideo()V\n\n"
            "    const/4 v0, 0x0\n\n    return v0\n.end method\n")
    out = apply(VIDEO_SINK, base, [e])
    check(out is not None, "onSetup: the stock shape is found")
    check(inserted_only(base, out) == ["invoke-static {p1}, " + AA_HEVC + "onSetup(I)V"], "onSetup: only the call is added")
    check(insns(out)[2] == "invoke-static {p1}, " + AA_HEVC + "onSetup(I)V",
          "onSetup: first thing in the method, with the Setup's type (p1)")
    check(re.search(r"public static void onSetup\(int type\)", src) is not None, "onSetup: AaHevc.onSetup(int)")

    e = hook(GAL_SERVICE, AA_HEVC + "onServiceCreate()V")
    check(e.method == ".method public final onCreate()V", "onServiceCreate: in GalReceiverService.onCreate")
    base = method(e.method, e.old + "\n    sget-object v0, Lcom/google/android/projection/service/GalReceiverService;->TAG:Ljava/lang/String;\n")
    out = apply(GAL_SERVICE, base, [e])
    check(out is not None, "onServiceCreate: the stock shape is found")
    lines = insns(out)
    k = lines.index("invoke-static {}, " + AA_HEVC + "onServiceCreate()V")
    check(lines[k - 1] == e.old.strip() and inserted_only(base, out) == ["invoke-static {}, " + AA_HEVC + "onServiceCreate()V"],
          "onServiceCreate: right after the service's super.onCreate, nothing else")
    check(re.search(r"public static void onServiceCreate\(\)", src) is not None, "onServiceCreate: AaHevc.onServiceCreate()")
    refused(GAL_SERVICE, method(e.method, "    nop\n"), "onServiceCreate: super.onCreate is not there", [e])
    check(AA_HEVC[:-2] in MARKERS, "AaHevc is one of our classes")
    print("PASS: AaHevc: the codec type offered through codecType (GPM's 3 unless aa_hevc), the Setup's type logged, the test at the service's start.")


SESSION = "com/google/android/projection/service/GalConnectionSession.smali"
MEDIA_LISTENER = "com/google/android/projection/service/GalConnectionSession$3.smali"
RESUME = "Lcom/google/android/projection/sink/navigation/MediaResume;->"


def hook(rel, call):
    found = [e for e in EDITS.get(rel, []) if call in e.new]
    check(len(found) == 1, f"{rel}: one edit calls {call} (found {len(found)})")
    return found[0]


def test_media_resume_hooks():
    for call, sig in (("onSessionStart(Ljava/lang/Object;)V", ".method public final initializeGal()V"),
                      ("onSessionEnd(Ljava/lang/Object;)V", ".method public final finalizeGal(Z)V")):
        e = hook(SESSION, RESUME + call)
        check(e.method == sig, f"{call}: in {sig}")
        out = apply(SESSION, f"{sig}\n{e.old}\n    return-void\n.end method\n", [e])
        check(out is not None, f"{call}: the stock shape is found")
        lines = [l.strip() for l in out.splitlines() if l.strip()]
        check(lines[1].startswith(".registers") and lines[2] == "invoke-static {p0}, " + RESUME + call,
              f"{call}: first thing in the method, with the session")
        refused(SESSION, f"{sig}\n    .registers 9\n\n    return-void\n.end method\n", f"{call}: the registers differ", [e])

    e = hook(MEDIA_LISTENER, RESUME + "onMediaStatus(Ljava/lang/Object;I)V")
    check(e.method == ".method public onMediaStatus(ILjava/lang/String;IZZZ)V", "onMediaStatus: in the listener")
    base = method(e.method, "    :cond_73\n" + e.old + "\n    monitor-enter v7\n")
    out = apply(MEDIA_LISTENER, base)
    check(out is not None, "onMediaStatus: the stock shape is found")
    lines = [l.strip() for l in out.splitlines() if l.strip()]
    i = lines.index(":cond_73")
    check(lines[i + 1:i + 4] == [
        "iget-object v0, p0, Lcom/google/android/projection/service/GalConnectionSession$3;->this$0:"
        "Lcom/google/android/projection/service/GalConnectionSession;",
        "invoke-static {v0, p1}, " + RESUME + "onMediaStatus(Ljava/lang/Object;I)V",
        e.old.strip()],
          "onMediaStatus: the session and the state (p1), where GPM takes the status, before its lock")
    refused(MEDIA_LISTENER, method(e.method, "    :cond_73\n    monitor-enter v7\n"), "onMediaStatus: the lock is not there")
    check(GPM_PKG_RESUME in MARKERS, "MediaResume is one of our classes")
    print("PASS: MediaResume hooks at session start, end and each media status.")


GPM_PKG_RESUME = RESUME[:-2]

KEY = "Lcom/google/android/projection/sink/navigation/ConnectivityKey;->"
KEY_LISTENER = "com/google/android/projection/service/GalReceiverService$6.smali"
SHORTCUT_RECEIVER = "com/google/android/projection/service/GalReceiverService$13.smali"
ACTIVITY_LISTENER = "com/google/android/projection/service/GalReceiverService$3.smali"
GRS = "Lcom/google/android/projection/service/GalReceiverService;"
START_AA = ("invoke-static {v1, v0}, " + GRS + "->access$10100(" + GRS + "I)V")
KEY_HOOKS = {
    "onKey(Lcom/google/android/projection/sink/d/d;III)V":
        (KEY_LISTENER, ".method public onAllKeyForService(IIIIIIIZ)V"),
    "onShortcut(Landroid/content/Intent;)V":
        (SHORTCUT_RECEIVER, ".method public onReceive(Landroid/content/Context;Landroid/content/Intent;)V"),
    "onActivityStarting(Landroid/content/Intent;)V":
        (ACTIVITY_LISTENER, ".method public onActivityStarting(Landroid/content/Intent;)V"),
    "onActivityResume(Landroid/content/Context;Ljava/lang/String;Ljava/lang/String;)V":
        (ACTIVITY_LISTENER, ".method public onActivityResume(Ljava/lang/String;Ljava/lang/String;)V"),
    "onSessionStart(Landroid/content/Context;Lcom/google/android/projection/sink/d/d;)V":
        (SESSION, ".method public final initializeGal()V"),
    "onSessionEnd()V":
        (SESSION, ".method public final finalizeGal(Z)V"),
}


def insns(text):
    return [l.strip() for l in text.splitlines() if l.strip() and not l.strip().startswith("#")]


def test_connectivity_key_hooks():
    calls = [(rel, e, c) for rel, edits in P.GPM_EDITS for e in edits
             for c in re.findall(re.escape(KEY) + r"([\w$]+\([^)]*\)\S+)", e.new)]
    check(sorted(c for _, _, c in calls) == sorted(KEY_HOOKS),
          f"ConnectivityKey: each hook is called by exactly one edit (got {sorted(c for _, _, c in calls)})")
    check(GPM_PKG_KEY in MARKERS, "ConnectivityKey is one of our classes, so its calls are checked")
    for rel, e, call in calls:
        want_rel, want_sig = KEY_HOOKS[call]
        check((rel, e.method) == (want_rel, want_sig), f"{call}: in {want_rel} {want_sig}")
        check(e.new.count(KEY) == 1, f"{call}: the edit adds one call")

    # Key listener: first thing in the method, before any of its returns; GPM's utilities from the
    # stock getter, then action (p1), keyCode (p4) and repeatCount (p7). Writes only v0, which the
    # method sets before reading.
    sig = KEY_HOOKS["onKey(Lcom/google/android/projection/sink/d/d;III)V"][1]
    e = hook(KEY_LISTENER, KEY + "onKey(Lcom/google/android/projection/sink/d/d;III)V")
    body = "    const/4 v2, 0x0\n\n    const/4 v1, 0x1\n\n    iget-object v0, p0, Lcom/google/android/projection/service/GalReceiverService$6;->this$0:" + GRS + "\n"
    base = f"{sig}\n    .registers 14\n\n{body}\n    return-void\n.end method\n"
    out = apply(KEY_LISTENER, base)
    check(out is not None, "onKey: the stock shape is found")
    lines = insns(out)
    check(lines[2:6] == [
        "iget-object v0, p0, Lcom/google/android/projection/service/GalReceiverService$6;->this$0:" + GRS,
        "invoke-static {v0}, " + GRS + "->access$600(" + GRS + ")Lcom/google/android/projection/sink/d/d;",
        "move-result-object v0",
        "invoke-static {v0, p1, p4, p7}, " + KEY + "onKey(Lcom/google/android/projection/sink/d/d;III)V"],
          f"onKey: first in the method, with the utilities, action, keyCode and repeatCount (got {lines[2:6]})")
    check(lines[6] == "const/4 v2, 0x0" and out.count(KEY) == 1, "onKey: then the stock code, once")
    check({written(i) for i in insns(e.new)} - {None} == {"v0"}, "onKey: writes only v0")
    refused(KEY_LISTENER, out, "onKey: already patched")
    refused(KEY_LISTENER, base.replace(".registers 14", ".registers 15"), "onKey: the registers differ")
    refused(KEY_LISTENER, base + base, "onKey: the method is there twice")

    # Shortcut receiver: just before GPM starts AA's screen, with the intent (p2); writes nothing.
    sig = KEY_HOOKS["onShortcut(Landroid/content/Intent;)V"][1]
    e = hook(SHORTCUT_RECEIVER, KEY + "onShortcut(Landroid/content/Intent;)V")
    lead = ("    :cond_242\n    iget-object v1, p0, Lcom/google/android/projection/service/GalReceiverService$13;->this$0:"
            + GRS + "\n\n")
    tail = "\n    goto/16 :goto_a\n\n    :cond_249\n    invoke-virtual {v1}, Lcom/hkmc/mode/ModeManager;->isRearViewOn()Z\n"
    base = method(sig, lead + e.old + tail)
    out = apply(SHORTCUT_RECEIVER, base)
    check(out is not None, "onShortcut: the stock shape is found")
    lines = insns(out)
    i = lines.index(START_AA)
    check(lines[i - 1] == "invoke-static {p2}, " + KEY + "onShortcut(Landroid/content/Intent;)V"
          and lines[i - 2].startswith("iget-object v1, p0,") and out.count(KEY) == 1,
          "onShortcut: once, right before startMainActivity, after its this$0")
    check({written(x) for x in insns(e.new)} == {None}, "onShortcut: writes no register")
    check(":cond_249" in out and out.index(KEY) < out.index(":cond_249"),
          "onShortcut: not on the already-in-front path")
    refused(SHORTCUT_RECEIVER, out, "onShortcut: already patched")
    refused(SHORTCUT_RECEIVER, method(sig, lead + tail), "onShortcut: startMainActivity is not there")
    refused(SHORTCUT_RECEIVER, method(sig, lead + e.old + e.old + tail), "onShortcut: startMainActivity is there twice")
    refused(SHORTCUT_RECEIVER, method(sig, lead + e.old.replace("{v1, v0}", "{v2, v0}") + tail),
            "onShortcut: the call has other registers")

    # Activity listener: first thing in onActivityStarting (the intent, p1) and in onActivityResume
    # (this$0 as the context, the class name p1 and the package name p2; writes only v2, which the
    # method sets before reading).
    starting = KEY_HOOKS["onActivityStarting(Landroid/content/Intent;)V"][1]
    resume = KEY_HOOKS["onActivityResume(Landroid/content/Context;Ljava/lang/String;Ljava/lang/String;)V"][1]
    s_body = ("    iget-object v0, p0, Lcom/google/android/projection/service/GalReceiverService$3;->this$0:" + GRS
              + "\n\n    invoke-virtual {v0}, " + GRS + "->isGpmNotActivated()Z\n")
    r_body = ("    const/4 v8, 0x6\n\n    const/4 v0, 0x0\n\n    iget-object v2, p0, "
              "Lcom/google/android/projection/service/GalReceiverService$3;->this$0:" + GRS + "\n")
    base = (f"{resume}\n    .registers 12\n\n{r_body}\n    return-void\n.end method\n\n"
            f"{starting}\n    .registers 6\n\n{s_body}\n    return-void\n.end method\n")
    out = apply(ACTIVITY_LISTENER, base)
    check(out is not None, "activity listener: the stock shapes are found")
    check(out.count(KEY) == 2, "activity listener: two calls in all")
    r_out, s_out = out.split(starting)
    lines = insns(s_out)
    check(lines[1] == "invoke-static {p1}, " + KEY + "onActivityStarting(Landroid/content/Intent;)V"
          and lines[2].startswith("iget-object v0, p0,"), "onActivityStarting: first, with the intent, before its checks")
    lines = insns(r_out)
    check(lines[2:4] == [
        "iget-object v2, p0, Lcom/google/android/projection/service/GalReceiverService$3;->this$0:" + GRS,
        "invoke-static {v2, p1, p2}, " + KEY
        + "onActivityResume(Landroid/content/Context;Ljava/lang/String;Ljava/lang/String;)V"]
          and lines[4] == "const/4 v8, 0x6", "onActivityResume: first, with this$0, the class and package names")
    e = hook(ACTIVITY_LISTENER, KEY + "onActivityResume(Landroid/content/Context;Ljava/lang/String;Ljava/lang/String;)V")
    check({written(i) for i in insns(e.new)} - {None} == {"v2"}, "onActivityResume: writes only v2")
    refused(ACTIVITY_LISTENER, out, "activity listener: already patched")
    refused(ACTIVITY_LISTENER, base.replace(".registers 6", ".registers 7"), "onActivityStarting: the registers differ")
    refused(ACTIVITY_LISTENER, base.replace(".registers 12", ".registers 13"), "onActivityResume: the registers differ")
    refused(ACTIVITY_LISTENER, base.replace(starting, starting.replace("Starting", "Started")),
            "onActivityStarting is missing")

    # Session start/end hooks in GalConnectionSession, alongside MediaResume's hooks.
    init_sig = KEY_HOOKS["onSessionStart(Landroid/content/Context;Lcom/google/android/projection/sink/d/d;)V"][1]
    fin_sig = KEY_HOOKS["onSessionEnd()V"][1]
    gcs = "Lcom/google/android/projection/service/GalConnectionSession;"
    init_anchor = f"    invoke-direct {{p0}}, {gcs}->initGal()V\n"
    fin_anchor = f"    invoke-direct {{p0}}, {gcs}->setEnableKeyEvent()V\n"
    sess_base = (
        f"{init_sig}\n    .registers 4\n\n    invoke-static {{v0, v1}}, Lcom/google/android/projection/sink/c/k;->d(Ljava/lang/String;Ljava/lang/String;)V\n\n"
        f"{init_anchor}\n    return-void\n.end method\n\n"
        f"{fin_sig}\n    .registers 7\n\n    const/4 v1, 0x1\n\n    const/4 v2, 0x0\n\n"
        f"{fin_anchor}\n    return-void\n.end method\n"
    )
    sess_out = apply(SESSION, sess_base)
    check(sess_out is not None, "session hooks: stock shape is found with MediaResume and ConnectivityKey together")
    check(sess_out.count(KEY) == 2 and sess_out.count(RESUME) == 2,
          "session hooks: two ConnectivityKey calls and two MediaResume calls")
    init_out, fin_out = sess_out.split(fin_sig)
    i_lines = insns(init_out)
    idx = i_lines.index(init_anchor.strip())
    check(i_lines[idx - 3:idx] == [
        f"iget-object v0, p0, {gcs}->mContext:Landroid/content/Context;",
        f"iget-object v1, p0, {gcs}->mUtils:Lcom/google/android/projection/sink/d/d;",
        "invoke-static {v0, v1}, " + KEY + "onSessionStart(Landroid/content/Context;Lcom/google/android/projection/sink/d/d;)V",
    ], f"onSessionStart: right before initGal with mContext and mUtils (got {i_lines[idx - 3:idx]})")
    e_start = hook(SESSION, KEY + "onSessionStart(Landroid/content/Context;Lcom/google/android/projection/sink/d/d;)V")
    check({written(i) for i in insns(e_start.new)} - {None} == {"v0", "v1"}, "onSessionStart: writes only dead v0, v1")
    f_lines = insns(fin_out)
    f_idx = f_lines.index(fin_anchor.strip())
    check(f_lines[f_idx - 1] == "invoke-static {}, " + KEY + "onSessionEnd()V",
          f"onSessionEnd: right before setEnableKeyEvent (got {f_lines[f_idx - 1]})")
    e_end = hook(SESSION, KEY + "onSessionEnd()V")
    check({written(i) for i in insns(e_end.new)} == {None}, "onSessionEnd: writes no register")
    refused(SESSION, sess_out, "session hooks: already patched")
    refused(SESSION, sess_base.replace("->initGal()V", "->initOther()V"), "onSessionStart: initGal missing")
    refused(SESSION, sess_base.replace("->setEnableKeyEvent()V", "->setOther()V"), "onSessionEnd: setEnableKeyEvent missing")
    print("PASS: ConnectivityKey hooks, each once: key events, the shortcut before AA starts, activity starts and resumes, and session start/end.")


GPM_PKG_KEY = KEY[:-2]


def test_app_calls():
    root = WORK / "tree"
    ours, out = root / "ours", root / "out"
    (ours / "com/example").mkdir(parents=True)
    (out / "app").mkdir(parents=True)
    (ours / "com/example/Ours.smali").write_text("""\
.class public Lcom/example/Ours;
.super Ljava/lang/Object;

.method static press(Ljava/lang/Object;)V
    .registers 4
    invoke-direct {p0}, Ljava/lang/Object;-><init>()V
    check-cast p0, Lapp/Session;
    invoke-virtual {p0, v0, v1, v2}, Lapp/Session;->send(III)V
    invoke-virtual {v3}, Landroid/os/Handler;->post(Ljava/lang/Runnable;)Z
    invoke-static {}, Lcom/example/Ours;->other()V
    return-void
.end method
""")
    session = out / "app/Session.smali"

    def passes():
        try:
            P.check_app_calls(out, ours)
        except SystemExit:
            return False
        return True

    session.write_text(".class public final Lapp/Session;\n.super Ljava/lang/Object;\n\n"
                       ".method public final send(III)V\n    .registers 4\n    return-void\n.end method\n")
    check(passes(), "app calls: a method the app class has")
    session.write_text(".class public final Lapp/Session;\n.super Ljava/lang/Object;\n\n"
                       ".method public final send(II)V\n    .registers 3\n    return-void\n.end method\n")
    check(not passes(), "app calls: refused when the app class lacks it")
    session.write_text(".class public final Lapp/Session;\n.super Lapp/Base;\n")
    (out / "app/Base.smali").write_text(".class public Lapp/Base;\n.super Ljava/lang/Object;\n\n"
                                        ".method public declared-synchronized send(III)V\n    .registers 4\n"
                                        "    return-void\n.end method\n")
    check(passes(), "app calls: a method its superclass has")
    (out / "app/Base.smali").write_text(".class public Lapp/Base;\n.super Landroid/os/Handler;\n")
    check(passes(), "app calls: a framework superclass is taken as having it")
    (out / "app/Base.smali").write_text(".class public Lapp/Base;\n.super Ljava/lang/Object;\n")
    check(not passes(), "app calls: java.lang.Object has only its own methods")
    shutil.rmtree(root)
    print("PASS: calls from our classes into the app's own classes are checked against the base.")


def test_reflected_names():
    """What our classes look up by name at run time must be in the tree."""
    root = Path(tempfile.mkdtemp(prefix="reflected.", dir=WORK))
    b = root / "com/google/android/projection/sink/b"
    proto = root / "com/google/android/projection/protocol"
    b.mkdir(parents=True)
    proto.mkdir(parents=True)

    nav = root / "com/google/android/projection/sink/navigation"
    nav.mkdir(parents=True)

    def write(night="setNightMode(I)V", send="v(I)V", field="SENSOR_TYPE_NIGHT_MODE:I",
              road="updateTPCrossroadName(Ljava/lang/String;)V",
              dest="updateTPFlexibleDestinationName(Ljava/lang/String;)V"):
        (nav / "GpmNaviTBTManager.smali").write_text(
            ".class public Lcom/google/android/projection/sink/navigation/GpmNaviTBTManager;\n.super Ljava/lang/Object;\n\n"
            f".method private {road}\n    .registers 4\n    return-void\n.end method\n\n"
            f".method private {dest}\n    .registers 4\n    return-void\n.end method\n")
        (b / "l.smali").write_text(".class public Lcom/google/android/projection/sink/b/l;\n"
                                   ".super Lcom/google/android/projection/sink/b/k;\n\n"
                                   f".method public final {night}\n    .registers 2\n    return-void\n.end method\n")
        (b / "k.smali").write_text(".class public abstract Lcom/google/android/projection/sink/b/k;\n"
                                   ".super Ljava/lang/Object;\n\n"
                                   f".method protected final {send}\n    .registers 2\n    return-void\n.end method\n")
        (proto / "SensorSource.smali").write_text(
            ".class public Lcom/google/android/projection/protocol/SensorSource;\n.super Ljava/lang/Object;\n\n"
            f".field public static {field}\n")

    def passes():
        try:
            P.check_reflected(root, "gpm")
        except SystemExit:
            return False
        return True

    write()
    check(passes(), "reflected names: all there")
    write(night="setNightMode(Z)V")
    check(not passes(), "reflected names: refused without setNightMode(int)")
    write(send="w(I)V")
    check(not passes(), "reflected names: refused without the superclass's send")
    write(field="SENSOR_TYPE_NIGHT:I")
    check(not passes(), "reflected names: refused without the sensor type field")
    write(road="updateTPCrossroadName(Ljava/lang/Object;)V")
    check(not passes(), "reflected names: refused without the road name sender the name probe calls")
    write(dest="updateTPDestinationName(Ljava/lang/String;)V")
    check(not passes(), "reflected names: refused without the destination name sender the name probe calls")
    write()
    P.check_reflected(root, "navi")
    print("PASS: the names our classes look up at run time are checked against the base.")


TBT_MANAGER = "com/google/android/projection/sink/navigation/GpmNaviTBTManager.smali"


def written(insn):
    """The register an instruction writes, for the kinds the edits use, else None."""
    op, _, args = insn.partition(" ")
    if op.startswith(("const", "iget", "aget", "move", "sget", "add-", "sub-", "mul-", "int-to-", "new-array",
                      "new-instance", "array-length")):
        return args.split(",")[0].strip()
    return None


def test_hud_list_ahead():
    found = [e for e in EDITS.get(TBT_MANAGER, []) if e.method == ".method private sendHudList()V"
             and e.old is not None and "leafiaAheadType(III)I" in e.old]
    check(len(found) == 1, f"turns-ahead edit: one in sendHudList, in place of the base's leafiaAheadType (found {len(found)})")
    e = found[0]
    insns = [l.strip() for l in e.new.splitlines() if l.strip() and not l.strip().startswith("#")]
    regs = {written(i) for i in insns} - {None}
    check("v1" not in regs, f"turns-ahead edit: never writes v1, the current turn type from hudType (writes {sorted(regs)})")
    check(regs <= {"v5", "v6", "v7"},
          f"turns-ahead edit: writes only the angle (v5), a scratch index (v6) and the exit (v7) (writes {sorted(regs)})")
    check(insns[-1].startswith("invoke-direct {p0, v3, v4, v5, v7}") and insns[-1].endswith("aheadType(IIII)I"),
          "turns-ahead edit: aheadType gets the event, the side, the angle and the exit number")
    check(any(i.endswith("mAheadExit:[I") for i in insns), "turns-ahead edit: the exit number is the row's own (mAheadExit)")
    print("PASS: the turns-ahead edit in sendHudList keeps the current turn type.")


def test_exit_cards_at_start():
    # start(): GPM's exit rule (leafiaNaExit) is asked once for the right exit's code, 0x51,
    # and its answer goes to TurnFormat, so our exit cards follow the same rule as the base's.
    found = [e for e in EDITS.get(TBT_MANAGER, []) if e.method == ".method public start()V" and e.new is not None
             and "setExitCards(I)V" in e.new]
    check(len(found) == 1, f"start(): one edit tells TurnFormat the exit cards (found {len(found)})")
    insns = [l.strip() for l in found[0].new.splitlines() if l.strip()]
    i = insns.index("const/16 v0, 0x51")
    check(insns[i + 1] == "invoke-static {v0}, Lcom/google/android/projection/sink/navigation/GpmNaviTBTManager;->leafiaNaExit(I)I"
          and insns[i + 2] == "move-result v0"
          and insns[i + 3] == "invoke-static {v0}, Lcom/google/android/projection/sink/navigation/TurnFormat;->setExitCards(I)V",
          "start(): leafiaNaExit(0x51)'s answer goes to TurnFormat.setExitCards")
    print("PASS: the exit cards follow GPM's rule, asked at start().")


def test_cluster_ahead_exit():
    # sendClusterAhead: each row's (and the HUD's next) icon gets the row's exit number, and the card's
    # direction comes from TurnFormat.aheadDirection, so an angle the exit doesn't fit gives none.
    edits = [e for e in EDITS.get(TBT_MANAGER, []) if e.method == ".method private sendClusterAhead(I)V"
             and e.old is not None and ("leafiaAheadType(III)I" in e.old or "mAheadAng" in e.old)]
    check(len(edits) == 3, f"sendClusterAhead: three turns-ahead edits (found {len(edits)})")
    calls = [l.strip() for e in edits for l in e.new.splitlines() if "aheadType(" in l]
    check(sorted(calls) == sorted([
        "invoke-direct {p0, v0, v7, v8, v9}, Lcom/google/android/projection/sink/navigation/GpmNaviTBTManager;->aheadType(IIII)I",
        "invoke-direct {p0, v2, v5, v7, v8}, Lcom/google/android/projection/sink/navigation/GpmNaviTBTManager;->aheadType(IIII)I",
    ]), f"sendClusterAhead: aheadType gets each row's angle and exit ({calls})")
    for e in edits:
        if "aheadType(" in e.new:
            check("mAheadExit:[I" in e.new, "sendClusterAhead: the exit number is the row's own (mAheadExit)")
    direction = [e for e in edits if "aheadType(" not in e.new]
    check(len(direction) == 1 and "TurnFormat;->aheadDirection(III)I" in direction[0].new
          and "invoke-static {v0, v8, v9}" in direction[0].new,
          "sendClusterAhead: the card's direction from aheadDirection(event, angle, exit)")
    print("PASS: the turns-ahead rows get their own exit number, the card its direction from TurnFormat.")


VEHICLE_SPEED_LISTENER = "com/google/android/projection/sink/b/i.smali"
CAR_SPEED_LOG = "Lcom/google/android/projection/sink/navigation/LaneLogger;->logCarSpeed(IZ)V"
CAR_SPEED_FMT = "Lcom/google/android/projection/sink/navigation/TurnFormat;->onVehicleSpeed(IZ)V"


def test_vehicle_speed():
    e = hook(VEHICLE_SPEED_LISTENER, CAR_SPEED_LOG)
    check(CAR_SPEED_FMT in e.new, "onVehicleSpeedChanged: also feeds TurnFormat.onVehicleSpeed")
    body = """\
    invoke-static {p1}, Lcom/google/android/projection/sink/d/d;->ao(I)Z

    move-result v0

    if-eqz v0, :cond_c

    iget-object v0, p0, Lcom/google/android/projection/sink/b/i;->gW:Lcom/google/android/projection/sink/b/l;

    int-to-double v1, p1

    invoke-static {v0, v1, v2}, Lcom/google/android/projection/sink/b/l;->a(Lcom/google/android/projection/sink/b/l;D)D

    :cond_c
"""
    base = method(e.method, body)
    out = apply(VEHICLE_SPEED_LISTENER, base)
    check(out is not None, "onVehicleSpeedChanged: stock shape is found")
    lines = [l.strip() for l in out.splitlines() if l.strip()]
    i = lines.index("move-result v0")
    check(lines[i + 1:i + 4] == [
        "invoke-static {p1, v0}, " + CAR_SPEED_LOG,
        "invoke-static {p1, v0}, " + CAR_SPEED_FMT,
        "if-eqz v0, :cond_c",
    ], "onVehicleSpeedChanged: logs and records car speed right after ao(p1) before branching on v0")
    refused(VEHICLE_SPEED_LISTENER, method(e.method, body.replace("move-result v0", "move-result v1")),
            "onVehicleSpeedChanged: validity register changed")
    print("PASS: onVehicleSpeedChanged logs and forwards raw car speed and validity.")


def test_lane_box_handler_only():
    # onNextTurnDistance (AA callback thread) must NOT call LaneLogger.onDistanceChanged directly;
    # updateTBTInfo (handler thread) calls it right after sendHudDist().
    for e in EDITS.get(TBT_MANAGER, []):
        if e.method == ".method public onNextTurnDistance(III)V":
            check("onDistanceChanged" not in e.new, "onNextTurnDistance must not send lane box on callback thread")
    found = [e for e in EDITS.get(TBT_MANAGER, []) if e.method == ".method private updateTBTInfo()V"
             and e.old is not None and "sendHudDist()V" in e.old and "onDistanceChanged" in e.new]
    check(len(found) == 1, f"updateTBTInfo: calls LaneLogger.onDistanceChanged after sendHudDist (found {len(found)})")
    print("PASS: lane box sends go through updateTBTInfo on the handler thread, not onNextTurnDistance.")


SEND_LANES = ".method private sendLanes(Ljava/lang/String;)V"
LANES_TO_LOGGER = ("invoke-static/range {v3 .. v8}, Lcom/google/android/projection/sink/navigation/LaneLogger;"
                   "->sendLanes(Landroid/os/Handler;Lcom/hkmc/cluster/NavigationCluster;Ljava/lang/String;[BFI)V")


def test_send_lanes_on_handler():
    # GPM's sendLanes (AA callback thread), with the lane box on: no lane frame sent there, no
    # lane-string check; its frame, the cluster handler, GPM's distance and unit go to
    # LaneLogger.sendLanes, which sends on that handler. Off: the base's own check and send.
    edits = [e for e in EDITS.get(TBT_MANAGER, []) if e.method == SEND_LANES]
    mgr = "Lcom/google/android/projection/sink/navigation/GpmNaviTBTManager;"
    base = f"""\
{SEND_LANES}
    .registers 12

    iget-object v0, p0, {mgr}->mLaneKey:Ljava/lang/String;

    if-eqz v0, :cond_f

    invoke-virtual {{v0, p1}}, Ljava/lang/String;->equals(Ljava/lang/Object;)Z

    move-result v1

    if-eqz v1, :cond_f

    return-void

    :cond_f
    iget-object v0, p0, {mgr}->mClusterService:Lcom/hkmc/cluster/NavigationCluster;

    :cond_28
    return-void

    :cond_29
    invoke-virtual {{v0, v2}}, Lcom/hkmc/cluster/NavigationCluster;->updateLaneInfo([B)V

    iput-object p1, p0, {mgr}->mLaneKey:Ljava/lang/String;

    return-void
.end method
"""
    out = apply(TBT_MANAGER, base, edits)
    check(out is not None, "sendLanes: the stock shape is found")
    added = inserted_only(base, out)
    check("updateLaneInfo" not in "".join(added) and out.count("updateLaneInfo") == 1,
          "sendLanes: the base's one updateLaneInfo, kept; none added")
    lines = [l.strip() for l in out.splitlines() if l.strip()]
    gate = "invoke-static {}, Lcom/google/android/projection/sink/navigation/LaneLogger;->isLaneBoxEnabled()Z"
    k = lines.index(f"iget-object v0, p0, {mgr}->mLaneKey:Ljava/lang/String;")
    check(lines[k - 3:k] == [gate, "move-result v0", "if-nez v0, :cond_f"],
          "sendLanes: the lane box on skips the base's lane-string check (to :cond_f, after it)")
    check(lines[k + 1:k + 7] == ["if-eqz v0, :cond_f", "invoke-virtual {v0, p1}, Ljava/lang/String;->equals(Ljava/lang/Object;)Z",
                                 "move-result v1", "if-eqz v1, :cond_f", "return-void", ":cond_f"],
          "sendLanes: off, the base's check as it was")
    i = lines.index(LANES_TO_LOGGER)
    check(lines[i - 9:i] == [
        gate, "move-result v3", "if-eqz v3, :cond_lanes_base",
        f"iget-object v3, p0, {mgr}->mClusterHandler:Lcom/google/android/projection/sink/navigation/a;",
        "move-object v4, v0",
        "move-object v5, p1",
        "move-object v6, v2",
        f"iget v7, p0, {mgr}->mChangedDistance:F",
        f"iget v8, p0, {mgr}->mUnit:I",
    ], "sendLanes: on, the cluster handler, the cluster, the lane string, GPM's frame, distance and unit, in order")
    check(lines[i + 1:i + 7] == ["goto :goto_lanes_sent", ":cond_lanes_base",
                                 "invoke-virtual {v0, v2}, Lcom/hkmc/cluster/NavigationCluster;->updateLaneInfo([B)V",
                                 ":goto_lanes_sent", f"iput-object p1, p0, {mgr}->mLaneKey:Ljava/lang/String;", "return-void"],
          "sendLanes: off, the base's own send; then only the stock bookkeeping (v3-v8 not read again)")
    check(lines[lines.index(":cond_28") + 1].endswith("LaneLogger;->logRejectedLanes(Ljava/lang/String;)V"),
          "sendLanes: rejected lanes are logged")
    refused(TBT_MANAGER, base.replace("invoke-virtual {v0, v2}", "invoke-virtual {v0, v3}"),
            "sendLanes: the frame is in another register", edits)
    refused(TBT_MANAGER, base.replace("    if-eqz v0, :cond_f\n\n    invoke-virtual {v0, p1}", "    if-eqz v0, :cond_e\n\n    invoke-virtual {v0, p1}"),
            "sendLanes: the lane-string check jumps elsewhere", edits)
    print("PASS: sendLanes: the lane box on hands the phone's lanes to LaneLogger; off, the base's own check and send.")


def test_sideless_fork():
    # A fork with no side: the fork icon (0xac), then the base's own sideless path (:goto_77, where
    # it sets the direction), never the code after the edit's anchor (the ferry check). The base
    # sets the ramp card in leafiaRamp0, which setRampDisplayType calls.
    mgr = "Lcom/google/android/projection/sink/navigation/GpmNaviTBTManager;"
    sig = ".method private leafiaRamp0(II)V"
    edits = [e for e in EDITS.get(TBT_MANAGER, []) if e.method == sig]
    check(len(edits) == 2, f"leafiaRamp0: two edits (found {len(edits)})")
    base = f"""\
{sig}
    .registers 16

    if-ne p2, v0, :cond_77

    const/16 v0, 0xae

    iput v0, p0, {mgr}->mDisplayType:I

    goto :goto_77

    :cond_87
    const/16 v0, 0xb0

    iput v0, p0, {mgr}->mDisplayType:I

    goto :goto_19

    :cond_77
    :goto_77
    iput v1, p0, {mgr}->mDirection:I

    :goto_19
    return-void
.end method
"""
    out = apply(TBT_MANAGER, base, edits)
    check(out is not None, "leafiaRamp0: the base's shape is found")
    lines = insns(out) if "insns" in globals() else [l.strip() for l in out.splitlines() if l.strip()]
    check("if-ne p2, v0, :cond_fork_center" in lines, "sideless fork: to the fork icon")
    k = lines.index(":cond_fork_center")
    check(lines[k + 1:k + 4] == ["const/16 v0, 0xac", f"iput v0, p0, {mgr}->mDisplayType:I", "goto :goto_77"],
          "sideless fork: 0xac, then the base's sideless path (the direction set there)")
    check(lines[k - 1] == "goto :goto_77", "sideless fork: placed after the base's own goto, so nothing falls into it")
    print("PASS: a sideless fork shows 0xac and goes on as the base's sideless fork.")


def test_ontrip_no_estpoint_and_road_name():
    trip_edits = [e for e in EDITS.get(TBT_MANAGER, []) if e.method == ".method public onTrip(III)V"]
    check(len(trip_edits) == 2, f"onTrip: two edits (logTrip + skip the mEstPoint write), got {len(trip_edits)}")
    skip = [e for e in trip_edits if e.old is not None and "0x800" in e.old]
    check(len(skip) == 1, "onTrip: one edit on the 0x800 branch")
    e = skip[0]
    write = "iput v0, p0, Lcom/google/android/projection/sink/navigation/GpmNaviTBTManager;->mEstPoint:I"
    # The anchor, then a made-up write of mEstPoint the branch skips, then the rest
    base_trip = f"""\
.method public onTrip(III)V
    .registers 6
{e.old}
    const/4 v0, 0x1

    {write}

    :cond_e
    and-int/lit16 v0, p3, 0xff

    return-void
.end method
"""
    out_trip = apply(TBT_MANAGER, base_trip, trip_edits)
    check(out_trip is not None, "onTrip: applies to a method with its anchors")
    lines = [l.strip() for l in out_trip.splitlines() if l.strip()]
    k = lines.index("and-int/lit16 v0, p3, 0x800")
    check(lines[k + 1:k + 3] == ["const/4 v0, 0x0", "if-eqz v0, :cond_e"],
          "onTrip: v0 is 0 at the branch, so the mEstPoint write is always skipped")
    kept = apply(TBT_MANAGER, base_trip, [x for x in trip_edits if x is not e])
    kl = [l.strip() for l in kept.splitlines() if l.strip()] if kept else []
    check(kept is not None and "const/4 v0, 0x0" not in kl, "onTrip: without that edit the branch tests the bit, so the check above can fail")
    check("LaneLogger;->logTrip(III)V" in out_trip, "onTrip: keeps logTrip")
    check(write in out_trip and "and-int/lit16 v0, p3, 0xff" in out_trip, "onTrip: the rest of the method is left as it is")
    writers = [x.method for x in EDITS.get(TBT_MANAGER, []) if "mEstPoint" in x.new]
    check(not writers, f"no edit writes mEstPoint: GPM's onNextTurn(32) sets it, onStatus resets it ({writers})")
    refused(TBT_MANAGER, base_trip.replace("0x800", "0x400"), "onTrip bit mask differs", trip_edits)

    road_edits = [e for e in EDITS.get(TBT_MANAGER, [])
                  if e.method == ".method public onNextTurn(Ljava/lang/String;IIII)V"
                  and e.old is not None and "mRoad:Ljava/lang/String;" in e.old]
    check(len(road_edits) == 1, f"onNextTurn: one edit formatting mRoad (found {len(road_edits)})")
    check("TurnFormat;->formatRoadName(Ljava/lang/String;III)Ljava/lang/String;" in road_edits[0].new,
          "onNextTurn: formats mRoad with TurnFormat.formatRoadName")
    turn_edits = [e for e in EDITS.get(TBT_MANAGER, [])
                  if e.method == ".method public onNextTurn(Ljava/lang/String;IIII)V"
                  and e.old is not None and "const/16 v0, 0x20" in e.old]
    check(len(turn_edits) == 1 and "TurnFormat;->onNextTurn(IIII)V" in turn_edits[0].new,
          "onNextTurn: forwards all 4 turn args (incl. turnNumber/estPoint) to TurnFormat.onNextTurn")
    print("PASS: onTrip preserves mEstPoint from onNextTurn(32) and onNextTurn formats mRoad.")


FLAG_METHOD = ".method private setDestinationDisplayType()V"
TURN_SIDE = "Lcom/google/android/projection/proto/Protos$NavigationNextTurnEvent$TurnSide;"


def side_number(name):
    return f"""\
    sget-object v1, {TURN_SIDE}->{name}:{TURN_SIDE}

    invoke-virtual {{v1}}, {TURN_SIDE}->getNumber()I

    move-result v1

"""


def flag_by_side(text):
    """{(block, side): type}: the constant each side's comparison falls through to. The first
    right and left checks are the waypoint block (mEstPoint 1), the next two the destination's."""
    lines = [l.strip() for l in text.splitlines() if l.strip()]
    pairs = []
    for i, l in enumerate(lines):
        m = re.search(r"->(RIGHT|LEFT):", l)
        if m:
            const = next(k for k in lines[i + 1:] if k.startswith("const/16 v0, "))
            pairs.append((m.group(1), int(const.split()[-1], 16)))
    blocks = ["waypoint"] * 2 + ["destination"] * 2
    return {(b, s): v for b, (s, v) in zip(blocks, pairs)} if len(pairs) == 4 else {}


def test_waypoint_flag_sides():
    edits = [e for e in EDITS.get(TBT_MANAGER, []) if e.method == FLAG_METHOD]
    check(len(edits) == 3, f"setDestinationDisplayType: three edits, the right side's, the left's and the stop flag (found {len(edits)})")
    mgr = "Lcom/google/android/projection/sink/navigation/GpmNaviTBTManager;"
    # Built around the edits' own anchors: the waypoint block's right and left checks, its centre
    # flag, then the destination block.
    base = method(FLAG_METHOD, f"""\
    const/16 v0, 0x70

    iget v1, p0, {mgr}->mEstPoint:I

    const/4 v2, 0x1

    if-ne v1, v2, :cond_22

""" + side_number("RIGHT") + f"""\
    iget v2, p0, {mgr}->mTurnSide:I

""" + edits[0].old + """
    goto :goto_39

    :cond_14
""" + side_number("LEFT") + edits[1].old + """
    goto :goto_39

    :cond_1f
    const/16 v0, 0x73

    goto :goto_39

    :cond_22
""" + side_number("RIGHT") + f"""\
    iget v2, p0, {mgr}->mTurnSide:I

    if-ne v2, v1, :cond_2f

    const/16 v0, 0x71

    goto :goto_39

    :cond_2f
""" + side_number("LEFT") + f"""\
    if-ne v2, v1, :cond_39

    const/16 v0, 0x72

    :cond_39
    :goto_39
    iput v0, p0, {mgr}->mDisplayType:I

    const/4 v0, 0x0

    iput v0, p0, {mgr}->mDirection:I
""")
    stock = flag_by_side(base)
    check(stock == {("waypoint", "RIGHT"): 0x75, ("waypoint", "LEFT"): 0x74,
                    ("destination", "RIGHT"): 0x71, ("destination", "LEFT"): 0x72},
          f"setDestinationDisplayType: the stock shape sends 117 for a stop on the right ({stock})")
    out = apply(TBT_MANAGER, base, edits)
    check(out is not None, "setDestinationDisplayType: the stock shape is found")
    got = flag_by_side(out)
    check(got == {("waypoint", "RIGHT"): 0x74, ("waypoint", "LEFT"): 0x75,
                  ("destination", "RIGHT"): 0x71, ("destination", "LEFT"): 0x72},
          f"setDestinationDisplayType: a stop on the right is 116, on the left 117; destinations unchanged ({got})")
    flag_call = ("    invoke-static {v0}, Lcom/google/android/projection/sink/navigation/TurnFormat;->stopFlag(I)I\n\n"
                 "    move-result v0\n\n")
    check(out.count(flag_call + f"    iput v0, p0, {mgr}->mDisplayType:I") == 1 and out.count("stopFlag") == 1,
          "setDestinationDisplayType: every flag goes through TurnFormat.stopFlag once, just before it is stored")
    changed = [(x.strip(), y.strip()) for _, x, y in changed_lines(base, out.replace(flag_call, ""))]
    check(changed == [("const/16 v0, 0x75", "const/16 v0, 0x74"), ("const/16 v0, 0x74", "const/16 v0, 0x75")],
          f"setDestinationDisplayType: only the two waypoint constants change ({changed})")
    refused(TBT_MANAGER, base.replace(":cond_1f", ":cond_20"), "setDestinationDisplayType has another branch shape", edits)
    refused(TBT_MANAGER, base.replace("const/16 v0, 0x74", "const/16 v0, 0x76"),
            "setDestinationDisplayType's waypoint constants differ", edits)
    print("PASS: setDestinationDisplayType: a stop on the right is 116, on the left 117 (the car's table); the second stop's flag from TurnFormat.stopFlag.")


def test_frame_from_turnformat():
    # updateTBTInfo sends TurnFormat's frame: every register of the cluster call from its getters,
    # the combined side street (v6) included, so the probe's can reach the cluster
    edits = [e for e in EDITS.get(TBT_MANAGER, []) if e.method == ".method private updateTBTInfo()V"
             and e.old is not None and "updateTBTInfo(IIFFIIIII)V" in e.old]
    check(len(edits) == 1, f"updateTBTInfo: one edit replacing the cluster call (found {len(edits)})")
    lines = [l.strip() for l in edits[0].new.splitlines() if l.strip()]
    send = lines.index("invoke-static/range {v0 .. v9}, Lcom/google/android/projection/sink/navigation/TurnFormat;"
                       "->sendTBT(Lcom/hkmc/cluster/NavigationCluster;IIFFIIIII)V")
    got = {}
    for a, b in zip(lines[:send], lines[1:send]):
        m = re.match(r"invoke-static \{\}, Lcom/google/android/projection/sink/navigation/TurnFormat;->(getTbt\w+)\(\)[IF]$", a)
        if m and b.startswith("move-result v"):
            got[m.group(1)] = b.split()[-1]
    want = {"getTbtDisplayType": "v1", "getTbtSideStreet": "v2", "getTbtDirection": "v3", "getTbtDistance": "v4",
            "getTbtCombi": "v6", "getTbtScale": "v7", "getTbtBar": "v8", "getTbtBarErr": "v9"}
    check(got == want, f"updateTBTInfo: the frame's registers from TurnFormat's getters ({got})")
    print("PASS: updateTBTInfo sends TurnFormat's frame, the combined side street included.")


HANDLER = "com/google/android/projection/sink/navigation/a.smali"
MGR = "Lcom/google/android/projection/sink/navigation/GpmNaviTBTManager;"


def test_destination_reached():
    # The arrival message and a DESTINATION turn reach setDestinationDisplayType (whose flag sides
    # the test above checks); the base's access$1200 only set the plain type 3
    acc = ".method static synthetic access$1200(" + MGR + ")V"
    e = [x for x in EDITS[TBT_MANAGER] if x.method == acc]
    check(len(e) == 1, f"access$1200: one edit (found {len(e)})")
    out = apply(TBT_MANAGER, method(acc, e[0].old), e)
    check(out is not None and insns(out)[2:] == ["invoke-direct {p0}, " + MGR + "->setDestinationDisplayType()V", "return-void", ".end method"],
          "access$1200 calls setDestinationDisplayType instead of setting type 3")
    turn = ".method private setTurnDisplayType(II)V"
    e = [x for x in EDITS[TBT_MANAGER] if x.method == turn and x.old is not None and "->STRAIGHT:" in x.old]
    check(len(e) == 1, f"setTurnDisplayType: one DESTINATION edit (found {len(e)})")
    out = apply(TBT_MANAGER, method(turn, e[0].old), e)
    b = insns(out)
    i = b.index("invoke-direct {p0}, " + MGR + "->setDestinationDisplayType()V")
    check(b[i - 1] == "if-ne p1, v0, :cond_not_destination" and b[i + 1:i + 3] == ["return-void", ":cond_not_destination"]
          and "->DESTINATION:" in b[i - 4], "setTurnDisplayType: a DESTINATION turn goes to setDestinationDisplayType first")
    h = EDITS[HANDLER]
    check(len(h) == 1, f"handleMessage: one edit (found {len(h)})")
    sig = ".method public final handleMessage(Landroid/os/Message;)V"
    # The anchor, then the base's own calls (made up here from GPM's accessor names)
    body = h[0].old + f"""
    invoke-static {{v0}}, {MGR}->access$1200({MGR})V

    goto/16 :goto_b
"""
    out = apply(HANDLER, method(sig, body), h)
    b = insns(out)
    calls = [l.split("->")[1] for l in b if l.startswith("invoke-")]
    check(calls == ["isArHudEnabled()Z", "access$200(" + MGR + ")Ljava/lang/String;", "access$600(" + MGR + "Ljava/lang/String;)V",
                    "access$1200(" + MGR + ")V"],
          f"handleMessage 6: with ar_hud the street line, then the base's calls ({calls})")
    k = b.index("if-eqz v1, :cond_arrival_road")
    check(b[k + 1:k + 5] == ["invoke-static {v0}, " + MGR + "->access$200(" + MGR + ")Ljava/lang/String;", "move-result-object v1",
                             "invoke-static {v0, v1}, " + MGR + "->access$600(" + MGR + "Ljava/lang/String;)V", ":cond_arrival_road"]
          and b[k + 5] == "invoke-static {v0}, " + MGR + "->access$1200(" + MGR + ")V",
          "handleMessage 6: ar_hud off skips only the street line; v0 (the manager) is left for the base's call")
    check(not any("updateTBTTrapInfo" in l for l in b), "handleMessage 6: nothing else added")
    refused(HANDLER, method(sig, body.replace(":pswitch_bc", ":pswitch_bd")), "the arrival case has another label", h)
    print("PASS: the arrival message and a DESTINATION turn reach setDestinationDisplayType.")


def test_roundabout_dispatch():
    # The base roundabout method is kept whole under another name; ours decides which inputs it takes
    sig = ".method private setRoundAboutDisplayType(III)V"
    e = [x for x in EDITS[TBT_MANAGER] if x.method == sig]
    check(len(e) == 1 and e[0].rename == ".method private setRoundAboutDisplayTypeBase(III)V",
          "setRoundAboutDisplayType: one edit keeping the base as setRoundAboutDisplayTypeBase")
    base = method(sig, "    const/16 v0, 0x60\n\n    iput v0, p0, " + MGR + "->mDisplayType:I\n")
    import hashlib
    trial = P.Edit(sig, None, e[0].new, hashlib.sha256(base.encode()).hexdigest(), e[0].rename)
    out = apply(TBT_MANAGER, base, [trial])
    check(out is not None, "setRoundAboutDisplayType: wrapped when the base hashes as expected")
    check(e[0].rename + base[len(sig):] in out, "the base method is kept whole under its new name")
    ours = insns(out[:out.index(e[0].rename)])
    check(ours[2:9] == ["const/16 v0, 0xd", "if-ne p1, v0, :cond_rb_base", "if-gez p3, :cond_rb_turnformat",
                        "iget v0, p0, " + MGR + "->mTurnNumber:I", "if-lez v0, :cond_rb_turnformat",
                        ":cond_rb_base", "invoke-direct {p0, p1, p2, p3}, " + MGR + "->setRoundAboutDisplayTypeBase(III)V"],
          "events other than 13, and 13 with an exit number but no angle, go to the base method")
    check(ours[9:12] == ["return-void", ":cond_rb_turnformat", ":try_start_0"] and
          any("TurnFormat;->formatRoundabout(III)I" in l for l in ours), "the rest go to TurnFormat")
    refused(TBT_MANAGER, base.replace("0x60", "0x61"), "the base roundabout method differs", e)
    print("PASS: roundabouts: TurnFormat for an entry and exit with its angle or with neither; the base method for the rest.")


NAME_PROBE = "Lcom/google/android/projection/sink/navigation/NameProbe;->"


def test_name_probe_hooks():
    """The road name (cluster and HUD list) and the destination name go through NameProbe, which
    gives back what it gets unless the probe is on: each hook takes the name's own register and
    puts the result back in it before the name is used."""
    road_sig = ".method private updateTPCrossroadName(Ljava/lang/String;)V"
    dest_sig = ".method private updateTPFlexibleDestinationName(Ljava/lang/String;)V"
    for call, sig in (("road(Ljava/lang/Object;Ljava/lang/String;)Ljava/lang/String;", road_sig),
                      ("dest(Ljava/lang/Object;Ljava/lang/String;)Ljava/lang/String;", dest_sig)):
        found = [e for e in EDITS[TBT_MANAGER] if NAME_PROBE + call in e.new and e.method == sig]
        check(len(found) == 1, f"{sig}: one edit calls NameProbe.{call}")
        e = found[0]
        body = "    .registers 4\n\n    new-instance v0, Lcom/hkmc/cluster/NavigationCluster$CrossroadName;\n"
        out = apply(TBT_MANAGER, f"{sig}\n{body}\n    return-void\n.end method\n", [e])
        check(out is not None, f"{sig}: the stock shape is found")
        lines = [l.strip() for l in out.splitlines() if l.strip()]
        check(lines[1] == ".registers 4" and lines[2] == "invoke-static {p0, p1}, " + NAME_PROBE + call
              and lines[3] == "move-result-object p1" and lines[4].startswith("new-instance v0"),
              f"{sig}: first thing in the method, the name (p1) replaced by what NameProbe gives")
        refused(TBT_MANAGER, f"{sig}\n    .registers 5\n\n    return-void\n.end method\n",
                f"{sig}: the registers differ", [e])

    send = ".method private sendDestName()V"
    found = [e for e in EDITS[TBT_MANAGER] if e.method == send and NAME_PROBE in e.new]
    check(len(found) == 1, "sendDestName: one edit calls NameProbe")
    e = found[0]
    lead = "    iget-object v0, p0, Lcom/google/android/projection/sink/navigation/GpmNaviTBTManager;->mDestName:Ljava/lang/String;\n\n"
    out = apply(TBT_MANAGER, method(send, lead + e.old), [e])
    check(out is not None, "sendDestName: the stock shape is found")
    lines = [l.strip() for l in out.splitlines() if l.strip()]
    i = lines.index("invoke-static {p0, v0}, " + NAME_PROBE + "dest(Ljava/lang/Object;Ljava/lang/String;)Ljava/lang/String;")
    check(lines[i + 1] == "move-result-object v0" and lines[i + 2].startswith("iput-object v0, v2, Lcom/hkmc/cluster/NavigationCluster$DestinationName;->name:"),
          "sendDestName: mDestName (v0) through NameProbe just before it goes into the DestinationName")
    refused(TBT_MANAGER, method(send, e.old.replace("iput-object v0, v2", "iput-object v1, v2")),
            "sendDestName: the name is in another register", [e])

    hud = ".method private sendHudList()V"
    found = [e for e in EDITS[TBT_MANAGER] if e.method == hud and NAME_PROBE in e.new]
    check(len(found) == 1, "sendHudList: one edit calls NameProbe")
    e = found[0]
    tail = "    iget v4, p0, Lcom/google/android/projection/sink/navigation/GpmNaviTBTManager;->mHudType:I\n"
    out = apply(TBT_MANAGER, method(hud, e.old + tail), [e])
    check(out is not None, "sendHudList: the stock shape is found")
    lines = [l.strip() for l in out.splitlines() if l.strip()]
    i = lines.index(":cond_36")
    check(lines[i - 3].endswith("->mRoad:Ljava/lang/String;") and lines[i - 3].startswith("iget-object v3,")
          and lines[i + 1] == "invoke-static {v3}, " + NAME_PROBE + "hud(Ljava/lang/String;)Ljava/lang/String;"
          and lines[i + 2] == "move-result-object v3" and lines[i + 3].startswith("iget v4, p0"),
          "sendHudList: mRoad (v3, never null there) through NameProbe before the frame is built from it")
    refused(TBT_MANAGER, method(hud, e.old.replace("->mRoad:", "->mDestName:") + tail),
            "sendHudList: v3 is not the road name", [e])
    print("PASS: the road and destination names go through NameProbe, each in its own register.")


NAME_LINES = "Lcom/google/android/projection/sink/navigation/NameLines;->atMostTwo(Ljava/lang/String;)Ljava/lang/String;"
TURN_NAME = "iput-object v13, v12, Lcom/hkmc/cluster/NavigationCluster$TurnList;->name:Ljava/lang/String;"


def test_name_lines():
    """The turn list's names go through NameLines just before they go into the row, and the
    build's census (check_names) finds every name sent to the cluster or the HUD coming out of
    NameLines or NameProbe's hooks, and their number."""
    ahead = ".method private sendClusterAhead(I)V"
    found = [e for e in EDITS[TBT_MANAGER] if e.method == ahead and NAME_LINES in e.new]
    check(len(found) == 1, "sendClusterAhead: one edit calls NameLines")
    e = found[0]
    lead = ("    aget-object v13, v0, v1\n\n    if-nez v13, :cond_5a\n\n    const-string v13, \"\"\n\n    :cond_5a\n")
    out = apply(TBT_MANAGER, method(ahead, lead + e.old), [e])
    check(out is not None, "sendClusterAhead: the stock shape is found")
    lines = [l.strip() for l in out.splitlines() if l.strip()]
    i = lines.index(":cond_5a")
    check(lines[i + 1] == "invoke-static {v13}, " + NAME_LINES and lines[i + 2] == "move-result-object v13"
          and lines[i + 3] == TURN_NAME,
          "sendClusterAhead: the row's name (v13) through NameLines after the branch joins, just before the row takes it")
    refused(TBT_MANAGER, method(ahead, lead + e.old.replace("iput-object v13, v12", "iput-object v14, v12")),
            "sendClusterAhead: the name is in another register", [e])

    root = WORK / "names"
    cls = root / "com/google/android/projection/sink/navigation"
    def tree(body, hud=False):
        if root.exists():
            shutil.rmtree(root)
        cls.mkdir(parents=True)
        sends = "    invoke-virtual {v1, v0}, Lcom/hkmc/cluster/NavigationCluster;->updateTPTurnListNew([B)V\n" if hud else ""
        (cls / "M.smali").write_text(".class public LM;\n.super Ljava/lang/Object;\n\n"
                                     ".method private send(Ljava/lang/String;)V\n    .registers 6\n\n" + body + sends
                                     + "    return-void\n.end method\n")
    def census(body, hud=False, count=None):
        tree(body, hud)
        saved = P.NAME_SENDS
        P.NAME_SENDS = saved if count is None else count
        try:
            with contextlib.redirect_stdout(io.StringIO()):
                P.check_names(root)
        except SystemExit:
            return False
        finally:
            P.NAME_SENDS = saved
        return True
    guard = lambda reg: f"    invoke-static {{{reg}}}, {NAME_LINES}\n\n    move-result-object {reg}\n\n"
    road = "    invoke-static {p0, p1}, Lcom/google/android/projection/sink/navigation/NameProbe;->road(Ljava/lang/Object;Ljava/lang/String;)Ljava/lang/String;\n\n    move-result-object p1\n\n"
    put = lambda reg, field="Lcom/hkmc/cluster/NavigationCluster$CrossroadName;->name": f"    iput-object {reg}, v0, {field}:Ljava/lang/String;\n\n"
    hud_bytes = '    const-string v5, "UTF-16LE"\n\n    invoke-virtual {v3, v5}, Ljava/lang/String;->getBytes(Ljava/lang/String;)[B\n\n'
    check(census(road + "    new-instance v0, LX;\n\n" + put("p1"), count=1), "census: a name from NameProbe's hook passes")
    check(census("    move-object v13, p1\n\n" + guard("v13") + put("v13", "Lcom/hkmc/cluster/NavigationCluster$TurnList;->name"), count=1),
          "census: a name from NameLines passes")
    check(census("    iget-object v3, p0, LM;->mRoad:Ljava/lang/String;\n\n" + guard("v3") + hud_bytes, hud=True, count=1),
          "census: the HUD list's bytes from a guarded name pass")
    check(not census(put("p1"), count=1), "census: a name straight from the app is refused")
    check(not census(road + "    move-object p1, p2\n\n" + put("p1"), count=1), "census: a name set again after the guard is refused")
    check(not census("    iget-object v3, p0, LM;->mRoad:Ljava/lang/String;\n\n" + hud_bytes, hud=True, count=1),
          "census: the HUD list's bytes from an unguarded name are refused")
    check(census(put("v2", "Lcom/hkmc/cluster/NavigationCluster$TurnList;->exitNumber"), count=0),
          "census: the exit number is not a name")
    check(not census(road + put("p1"), count=2), "census: a count other than NAME_SENDS is refused")
    shutil.rmtree(root)
    print("PASS: the turn list's names through NameLines; every name sent is guarded and counted.")


def test_base_refs():
    root = WORK / "refs"
    (root / "app").mkdir(parents=True)
    (root / "app/M.smali").write_text(".class public Lapp/M;\n.super Ljava/lang/Object;\n\n"
                                      ".field private mTurnNumber:I\n\n"
                                      ".method private go()V\n    .registers 1\n    return-void\n.end method\n")
    sets = lambda text: [("x", [P.Edit("m", "a", text)])]
    def passes(text):
        try:
            P.check_base_refs(root, sets(text), MARKERS)
        except SystemExit:
            return False
        return True
    check(passes("    iget v0, p0, Lapp/M;->mTurnNumber:I\n    invoke-direct {p0}, Lapp/M;->go()V\n"),
          "base refs: a field and a method the app class has")
    check(not passes("    iget v0, p0, Lapp/M;->mTurnNumbr:I\n"), "base refs: refused for a field the base lacks")
    check(not passes("    iget-object v0, p0, Lapp/M;->mTurnNumber:Ljava/lang/String;\n"), "base refs: refused for a field of another type")
    check(not passes("    invoke-direct {p0}, Lapp/M;->go(I)V\n"), "base refs: refused for a method the base lacks")
    check(passes("    invoke-virtual {v0}, Landroid/os/Handler;->getLooper()Landroid/os/Looper;\n"),
          "base refs: framework classes are not in the tree and are left alone")
    shutil.rmtree(root)
    print("PASS: the app methods and fields our edits name are checked against the base.")



def test_removed_methods():
    root = WORK / "removed"
    base, out = root / "base", root / "out"
    m = lambda *meths: (".class public Lapp/M;\n.super Ljava/lang/Object;\n\n"
                        + "".join(f".method private {x}\n    .registers 1\n    return-void\n.end method\n\n" for x in meths))
    caller = (".class public Lapp/C;\n.super Ljava/lang/Object;\n\n.method static c(Lapp/M;)V\n    .registers 1\n"
              "    invoke-direct {p0}, Lapp/M;->go(I)V\n    return-void\n.end method\n")
    def passes(before, after, others=""):
        if root.exists():
            shutil.rmtree(root)
        for t, text in ((base, before), (out, after)):
            (t / "app").mkdir(parents=True)
            (t / "app/M.smali").write_text(text)
            if others:
                (t / "app/C.smali").write_text(others)
        try:
            P.check_removed_methods(base, out, [("app/M.smali", [])])
        except SystemExit:
            return False
        return True
    check(passes(m("go(I)V", "stay()V"), m("go(I)V", "stay()V"), caller), "removed methods: nothing taken out passes")
    check(passes(m("go(I)V", "stay()V"), m("stay()V")), "removed methods: one taken out and called nowhere passes")
    check(not passes(m("go(I)V"), m("go(II)V"), caller), "removed methods: a call left to a method given another signature is refused")
    check(not passes(m("go(I)V", "stay()V"), m("stay()V"), caller), "removed methods: a call left to a method taken out is refused")
    shutil.rmtree(root)
    print("PASS: no call is left to an app method an edit took out.")


def APPLY(rel, text, edits):
    return apply(rel, text, edits)


def check_case(cond, msg):
    check(cond, msg)


def anchor_cases():
    """(rel, edit, base, expected, broken) for every edit: base is a method made of the edit's own
    anchor and nothing else of the app's; expected is base with the anchor turned into the edit's
    new text; broken is base with the anchor's last line made a nop. None for a whole-method edit
    (sha256), checked against any other text."""
    for rel, edits in EDITS.items():
        for e in edits:
            if e.sha256 is not None:
                yield rel, e, None, None, None
                continue
            regs = "" if ".registers" in e.old else "    .registers 16\n\n"
            base = f"{e.method}\n{regs}{e.old}.end method\n"
            lines = e.old.rstrip("\n").split("\n")
            k = max(i for i, l in enumerate(lines) if l.strip())
            lines[k] = "    nop"
            broken = f"{e.method}\n{regs}" + "\n".join(lines) + "\n.end method\n"
            yield rel, e, base, base.replace(e.old, e.new, 1), broken


def test_every_edit_on_its_anchor():
    n = whole = 0
    for rel, e, base, expected, broken in anchor_cases():
        n += 1
        if base is None:
            whole += 1
            other = f"{e.method}\n    .registers 16\n\n    nop\n\n    return-void\n.end method\n"
            check_case(APPLY(rel, other, [e]) is None, f"{rel} {e.method}: a whole-method edit refuses another method")
            continue
        check_case(base.count(e.old) == 1, f"{rel} {e.method}: its anchor once in the method built from it")
        check_case(APPLY(rel, base, [e]) == expected, f"{rel} {e.method}: the anchor becomes the edit's text, nothing else changes")
        check_case(APPLY(rel, broken, [e]) is None, f"{rel} {e.method}: refused when the anchor's last line differs")
    print(f"PASS: every edit ({n}, {whole} of them whole methods) applied alone to its own anchor, and refused without it.")


def main():
    try:
        test_every_edit_on_its_anchor()
        test_ping_timeout()
        test_nav_cluster_type()
        test_reconnect_wait()
        test_unacked_frames()
        test_aa_hevc_hooks()
        test_media_resume_hooks()
        test_connectivity_key_hooks()
        test_app_calls()
        test_reflected_names()
        test_hud_list_ahead()
        test_exit_cards_at_start()
        test_cluster_ahead_exit()
        test_vehicle_speed()
        test_lane_box_handler_only()
        test_send_lanes_on_handler()
        test_sideless_fork()
        test_ontrip_no_estpoint_and_road_name()
        test_waypoint_flag_sides()
        test_frame_from_turnformat()
        test_destination_reached()
        test_roundabout_dispatch()
        test_name_probe_hooks()
        test_name_lines()
        test_base_refs()
        test_removed_methods()
    finally:
        shutil.rmtree(WORK)
    print("PASS: patch_smali_test.")


if __name__ == "__main__":
    main()
