#!/usr/bin/env python3
"""Host tests for the navigation app's edits in src/hud/patch_hud_smali.py: every edit on its own
anchor, refused without it; the car-lanes hook inside the app's lane-frame drop (#42), refused
without it, and both of the base's lane drops kept. The base text is built from each edit's own
anchor, so no app code is kept here.

    python3 src/hud/navi/test/patch_smali_test.py
"""

import importlib.util
import re
import sys
import tempfile
from pathlib import Path

sys.dont_write_bytecode = True
HERE = Path(__file__).resolve().parent
_spec = importlib.util.spec_from_file_location("patch_hud_smali", HERE.parents[1] / "patch_hud_smali.py")
P = importlib.util.module_from_spec(_spec)
_spec.loader.exec_module(P)

EDITS = dict(P.NAVI_EDITS)
MARKERS = P.APPS["navi"][1]
WORK = Path(tempfile.mkdtemp(prefix="navi_patch_smali_test."))
NATIVE_CALL = "com/mnsoft/navi/NativeCall.smali"
LOGGER = "Lcom/mnsoft/navi/d/LaneLogger;->"
HEAD = ".class public Lcom/mnsoft/navi/NativeCall;\n.super Ljava/lang/Object;\n\n\n# direct methods\n"

def check(cond, msg):
    if not cond:
        raise SystemExit("FAIL: " + msg)


def method(sig, regs, body):
    return f"{sig}\n    .registers {regs}\n\n{body}"


def apply(text, edits):
    path = WORK / "NativeCall.smali"
    path.write_text(HEAD + text)
    try:
        P.apply_edits(path, NATIVE_CALL, edits, MARKERS)
    except SystemExit:
        return None
    return path.read_text()[len(HEAD):]


def insns(text):
    return [l.strip() for l in text.splitlines() if l.strip() and not l.strip().startswith("#")]


CLUSTER = "com/mnsoft/navi/d/a.smali"
SEND = ".method public static sendClusterData(I[I[D[Ljava/lang/String;[B)V"
# sendClusterData's start: under phone guidance (projectionRoute) the base mutes the lane frame
# (0x17ef) and lets the other frames through its own type checks
GUIDED = """\
    invoke-static {}, Lcom/mnsoft/navi/util/NaviConfig;->projectionRoute()Z

    move-result v0

    if-eqz v0, :cond_1f

"""
DROP = """\
    const/16 v0, 0x17ef

    if-ne p0, v0, :cond_b

    return-void

    :cond_b
"""
REST = """\
    const/16 v0, 0x1

    if-eq p0, v0, :cond_1f

    :cond_1f
    return-void
.end method
"""


def apply_cluster(text, edits):
    path = WORK / "a.smali"
    head = ".class public Lcom/mnsoft/navi/d/a;\n.super Ljava/lang/Object;\n\n\n# direct methods\n"
    path.write_text(head + text)
    try:
        P.apply_edits(path, CLUSTER, edits, MARKERS)
    except SystemExit:
        return None
    return path.read_text()[len(head):]


def test_lane_hook_in_the_drop():
    edits = EDITS[CLUSTER]
    out = apply_cluster(method(SEND, 18, GUIDED + DROP + REST), edits)
    check(out is not None, "sendClusterData: the edits fit a base that mutes the lane frame")
    b = insns(out)
    i = b.index("const/16 v0, 0x17ef")
    check(b[i + 1:i + 5] == ["if-ne p0, v0, :cond_b",
                             "invoke-static/range {p4 .. p4}, " + LOGGER + "sendCarLanesFrame([B)V",
                             "return-void", ":cond_b"],
          "the lane frame goes to LaneLogger inside the drop, before its return")
    check(b.index("if-eqz v0, :cond_1f") < i, "only under phone guidance")
    check(insns(out).count("return-void") == insns(GUIDED + DROP + REST).count("return-void"),
          "the frame stays muted: no return added or removed")
    # A base that doesn't mute the lane frame: the hook would be dead or misplaced, so the run stops
    check(apply_cluster(method(SEND, 18, GUIDED + REST), edits) is None,
          "sendClusterData: refused when the base doesn't drop the lane frame")
    print("PASS: the car's lane frame reaches LaneLogger inside the base's lane drop, under phone guidance only.")



PARSER = ".method public static sendClusterParser([BI)V"
NAVI_LOGGER_SRC = HERE.parents[0] / "src/com/mnsoft/navi/d/LaneLogger.java"


def body_of(src, name):
    """The text of LaneLogger's public static void <name>(...) method."""
    i = src.index("public static void " + name + "(")
    depth, j = 0, src.index("{", i)
    for k in range(j, len(src)):
        depth += {"{": 1, "}": -1}.get(src[k], 0)
        if depth == 0:
            return src[j:k + 1]
    raise SystemExit("FAIL: " + name + " has no end")


def test_lane_drops_kept():
    """Issue #42: under phone guidance the car navigation's lane frames never reach the cluster.
    Both of the base's drops stay as they are, and nothing of ours sends a lane frame."""
    # 1. sendClusterData's drop: covered by test_lane_hook_in_the_drop (the hook is inside it,
    # before its return-void). What runs there is a static void call that takes no result.
    src = NAVI_LOGGER_SRC.read_text()
    for name in ("sendCarLanesFrame",):
        b = body_of(src, name)
        check(b.lstrip("{").strip().startswith("try {") and "catch (Throwable" in b,
              f"{name}: all of it inside try/catch Throwable, so the drop's return-void is always reached")
    check(re.search(r"if \(frame == null \|\| !isCarLanesEnabled\(\)\) return;", body_of(src, "sendCarLanesFrame")),
          "sendCarLanesFrame: returns at once unless car_lanes is 1 (NaviLoggerTest: nothing for GPM while unset)")

    # 2. sendClusterParser's drop: no edit there, so it stays as it is
    e = [x for x in EDITS[NATIVE_CALL] if x.method == PARSER]
    check(not e, f"sendClusterParser: no edit (found {len(e)})")

    # 3. Nothing of ours sends a lane frame to the cluster: no edit calls updateLaneInfo, and the
    # navigation app's LaneLogger never does
    for rel, edits in P.NAVI_EDITS:
        for x in edits:
            added = x.new.replace(x.old or "", "")
            check("updateLaneInfo" not in added, f"{rel} {x.method}: our edit adds no updateLaneInfo")
    check("updateLaneInfo" not in src and "sendClusterParser\"" not in src,
          "the navigation app's LaneLogger never calls updateLaneInfo or sendClusterParser")
    sends = re.findall(r'getMethod\("sendClusterData"[^;]*?\.invoke\(null, ([^,]+),', src, re.S)
    check(sends == ["0"], f"its one sendClusterData call is type 0, the compass (found {sends})")
    print("PASS: #42: both lane drops under phone guidance kept; nothing of ours sends a lane frame to the cluster.")



def APPLY(rel, text, edits):
    return apply(text, edits)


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
    test_every_edit_on_its_anchor()
    test_lane_hook_in_the_drop()
    test_lane_drops_kept()
    print("PASS: navi patch_smali_test.")


main()
