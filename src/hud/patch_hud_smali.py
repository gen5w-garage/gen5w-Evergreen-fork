#!/usr/bin/env python3
"""Apply Evergreen's HUD / turn-by-turn smali edits to a base smali tree.

usage: patch_hud_smali.py gpm|navi <base tree> <classes smali> <out tree>

  gpm   HKMC_GPM (Android Auto)
  navi  HKMC_Navi_ExSL (car navigation)

Neither has edits yet: with no edits and no classes, the out tree is the base
tree, and src/hud/build.sh gives back the base builds byte for byte.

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


# Each app's edits: (smali path in the tree, [edits]) per class, applied in order.
GPM_EDITS = []
NAVI_EDITS = []


# Each app's edits, and the classes of ours they may call (smali descriptors).
APPS = {
    "gpm": (GPM_EDITS, ()),
    "navi": (NAVI_EDITS, ()),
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
REFLECTED = {}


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
