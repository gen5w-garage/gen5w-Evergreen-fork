#!/usr/bin/env python3
"""Check the package's NEMESIS.data against the rules NEMESIS 1.16 enforces
(an install with these wrong is refused), and that its os= list covers every
car in patches/cars, so the Package Store shows supported cars as compatible.

    tools/check-descriptor.py [NEMESIS.data] [patches/cars]
"""
import fnmatch
import os
import re
import sys

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
desc = sys.argv[1] if len(sys.argv) > 1 else os.path.join(ROOT, "packages/wireless-carplay-aa/NEMESIS.data")
cars = sys.argv[2] if len(sys.argv) > 2 else os.path.join(ROOT, "patches/cars")

kv, section = {}, ""
for line in open(desc, encoding="utf-8"):
    line = line.strip()
    if not line or line[0] in "#;":
        continue
    if line.startswith("["):
        section = line.strip("[]")
        continue
    if section == "nemesis" and "=" in line:
        k, v = line.split("=", 1)
        v = v.strip()
        if len(v) >= 2 and v[0] == '"' and v[-1] == '"':
            v = v[1:-1]
        kv[k.strip()] = v

dotted = re.compile(r"\d+(\.\d+)*")
errs = []
if not dotted.fullmatch(kv.get("version", "")):
    errs.append("version must be dotted numbers")
if not dotted.fullmatch(kv.get("package-version", "")):
    errs.append("package-version must be dotted numbers, got %r" % kv.get("package-version"))
if len(kv.get("short-desc", "")) > 64:
    errs.append("short-desc is over 64 characters")
if len(kv.get("detailed-desc", "")) > 256:
    errs.append("detailed-desc is over 256 characters")
# NEMESIS keeps os= and models= in 256-byte fields and refuses the whole package
# ("os is too long") when a value doesn't fit (native/meta.c set_field)
for k in ("os", "models"):
    if len(kv.get(k, "").encode("utf-8")) > 255:
        errs.append("%s= is %d characters; NEMESIS takes at most 255" % (k, len(kv[k].encode("utf-8"))))
# What's new line: NEMESIS 1.17.3 refuses one over 64 characters; older ones ignore it
if len(kv.get("changelog", "")) > 64:
    errs.append("changelog is over 64 characters")
# icon: NEMESIS 1.17 reads it whatever the descriptor version (native/meta.c), 1.16
# ignores it; a relative path inside the package, a PNG or JPEG of at most 256 KiB
fav = kv.get("favicon", "")
if fav:
    path = os.path.join(os.path.dirname(desc), fav)
    if fav.startswith("/") or ".." in fav or "\\" in fav:
        errs.append("favicon must be a path inside the package: %s" % fav)
    elif not os.path.isfile(path):
        errs.append("favicon file is missing: %s" % fav)
    elif os.path.getsize(path) > 256 * 1024:
        errs.append("favicon is %d bytes; NEMESIS takes at most 262144" % os.path.getsize(path))
    else:
        with open(path, "rb") as f:
            head = f.read(8)
        if head != b"\x89PNG\r\n\x1a\n" and head[:3] != b"\xff\xd8\xff":
            errs.append("favicon is not a PNG or JPEG: %s" % fav)
pid = kv.get("id", "")
if not re.fullmatch(r"[A-Za-z0-9][A-Za-z0-9._-]{0,63}", pid) or ".." in pid:
    errs.append("bad id %r" % pid)

os_items = [i.strip() for i in kv.get("os", "any").split(",") if i.strip()]
if "any" not in os_items:
    for line in open(cars, encoding="utf-8"):
        line = line.strip()
        if not line or line.startswith("#"):
            continue
        prefix = line.split()[0]
        if prefix.endswith("."):
            # the item's leading fields must match the prefix's: at most three, since an
            # item's fourth is the date and a prefix's the firmware line (V015)
            n = min(prefix.count("."), 3)
            lead = ".".join(prefix.split(".")[:n]) + "."
            ok = any(fnmatch.fnmatchcase(lead, ".".join(i.split(".")[:n]) + ".") for i in os_items)
        else:
            ok = any(fnmatch.fnmatchcase(prefix, i) for i in os_items)
        if not ok:
            errs.append("os= has no entry for %s (patches/cars)" % prefix)

if errs:
    sys.exit("NEMESIS.data: " + "; ".join(errs))
print("NEMESIS.data ok: %s %s" % (pid, kv["package-version"]))
