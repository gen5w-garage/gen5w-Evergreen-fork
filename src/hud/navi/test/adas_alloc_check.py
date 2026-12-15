#!/usr/bin/env python3
"""The driver-assist feed's tap runs on the navigation engine's callback threads: its path there
(the three tap methods and adasPut) must allocate nothing and call only what can't. Reads
`javap -c -p` of LaneLogger and fails on new, newarray, anewarray, multianewarray or
invokedynamic in that path, or a call outside the list below.

    python3 src/hud/navi/test/adas_alloc_check.py <javap output>
"""
import re
import sys

PATH = ("tapAdasUnited", "tapAdas20", "tapAdasParser", "adasPut", "adasTimed")
ALLOWED_CALLS = {
    "com/mnsoft/navi/d/LaneLogger.adasPut",
    "java/lang/Math.min",
    "java/lang/System.arraycopy",
    "android/os/SystemClock.uptimeMillis",
    "java/lang/System.nanoTime",
    "com/mnsoft/navi/d/LaneLogger.adasTimed",
}
ALLOC = re.compile(r"\b(new|newarray|anewarray|multianewarray|invokedynamic)\b")
CALL = re.compile(r"\binvoke\w+\s+#\d+\s+//\s+(?:Interface)?Method\s+([\w/$]+\.)?([\w$<>]+):")


def methods(text):
    """{name: code lines} for each method in the javap output."""
    out, cur = {}, None
    for line in text.splitlines():
        m = re.match(r"^  (?:[\w$<>\[\].]+ )+([\w$<>]+)\(.*\);$", line)
        if m:
            cur = m.group(1)
            out.setdefault(cur, [])
            continue
        if cur is not None:
            out[cur].append(line)
    return out


def main(path):
    found = methods(open(path).read())
    bad = []
    for name in PATH:
        if name not in found:
            bad.append(f"{name}: not in the class")
            continue
        for line in found[name]:
            if ALLOC.search(line.split("//")[0]):
                bad.append(f"{name}: allocates: {line.strip()}")
            m = CALL.search(line)
            if m:
                target = (m.group(1) or "com/mnsoft/navi/d/LaneLogger.") + m.group(2)
                if target not in ALLOWED_CALLS:
                    bad.append(f"{name}: calls {target}")
    if bad:
        raise SystemExit("FAIL: the tap's caller-thread path:\n  " + "\n  ".join(bad))
    print("PASS: the driver-assist feed's tap allocates nothing on the caller's thread.")


main(*sys.argv[1:])
