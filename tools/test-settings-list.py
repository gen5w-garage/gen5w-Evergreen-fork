#!/usr/bin/env python3
"""Checks the package's settings list for NEMESIS Manager (NEMESIS.data, [settings] and [setting.N])
and the scripts that keep it in step with bin/ctl.sh:

 - the list keeps NEMESIS's limits, and the file the 16383 bytes an older NEMESIS reads of it;
 - with nothing stored, read= prints each setting's default as the list has it;
 - every default, choice, end of a range and value beside it goes through changed= into the
   property and comes back from read= as the same text;
 - where the package has a Tilepad page (tilepad.properties), the page and the list have the same
   settings, defaults, choices and ranges.

The scripts run on stand-ins for the head unit's commands (tools/toolbox-stubs.sh).

    tools/test-settings-list.py [shell]     (default sh)
"""
import glob
import os
import re
import shutil
import subprocess
import sys
import tempfile

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
SHELL = shutil.which(sys.argv[1] if len(sys.argv) > 1 else "sh")
DATA = [p for d in ("ev/packages", "packages") for p in glob.glob(os.path.join(ROOT, d, "*", "NEMESIS.data"))
        if "[settings]" in open(p, encoding="utf-8").read()]
if len(DATA) != 1:
    sys.exit("FAIL  one NEMESIS.data with [settings] expected, found %d" % len(DATA))
PKG = os.path.dirname(DATA[0])
failed = 0


def ok(what, passed, detail=""):
    global failed
    if not passed:
        failed += 1
        print("FAIL  %s%s" % (what, ": " + str(detail) if detail else ""))
    return passed


# --- the list ---------------------------------------------------------------------------------
raw = open(DATA[0], "rb").read()
sections, cur = {}, None
for line in raw.decode("utf-8").splitlines():
    if not line or line[0] in "#;":
        continue
    m = re.fullmatch(r"\[(.+)\]", line)
    if m:
        ok("section %s is there once" % m[1], m[1] not in sections)
        cur = sections.setdefault(m[1], {})
        continue
    k, _, v = line.partition("=")
    ok("%s: %s is there once" % (line, k), k not in cur)
    ok("%s is under 1000 bytes" % k, len(line.encode()) < 1000)
    cur[k] = v
ok("NEMESIS.data is at most 16383 bytes", len(raw) <= 16383, len(raw))
ident = sections["nemesis"]["id"].strip('"')
TYPES = "checkbox choice slider number color heading button page".split()
FIELDS = set("key type title summary default page show-if applies choices min max step unit run confirm button".split())
settings = [sections[s] for s in sections if s.startswith("setting.")]
byKey = {s["key"]: s for s in settings if "key" in s}
ok("each key is there once", len(byKey) == sum("key" in s for s in settings))
for n, s in enumerate(settings):
    name = s.get("key", "heading %d" % n)
    ok(name + ": sections run from 0", "setting.%d" % n in sections)
    ok(name + ": type", s.get("type") in TYPES, s.get("type"))
    ok(name + ": fields", set(s) <= FIELDS, set(s) - FIELDS)
    ok(name + ": key", s["type"] == "heading" or re.fullmatch(r"[A-Za-z0-9_-]{1,32}", name))
    ok(name + ": title of at most 64", 0 < len(s.get("title", "")) <= 64)
    ok(name + ": summary of at most 256", len(s.get("summary", "")) <= 256)
    ok(name + ": at most 32 choices", len(s.get("choices", "").split("|")) <= 32)
    ok(name + ": page", "page" not in s or byKey.get(s["page"], {}).get("type") == "page")
    ok(name + ": script is in the package", "run" not in s or os.path.isfile(os.path.join(PKG, s["run"])))
    if "show-if" in s:
        on, want = re.fullmatch(r"([^!=]+)!?=(.+)", s["show-if"]).groups()
        other = byKey.get(on, {})
        takes = ["0", "1"] if other.get("type") == "checkbox" else [c.split(":")[0] for c in other.get("choices", "").split("|")]
        ok(name + ": show-if names a setting and its values", set(want.split("|")) <= set(takes), s["show-if"])


def choices(s):
    return [c.split(":", 1)[0] for c in s["choices"].split("|")]


def values(s):
    if s["type"] == "checkbox":
        return ["0", "1"]
    if "choices" in s:
        return choices(s)
    out = [s["min"], s["max"], s["default"]]
    if s.get("step") == "0.1":
        out += ["%g" % (float(s["min"]) + 0.5), "%g" % (float(s["max"]) - 0.5)]
    return out


owned = [s for s in settings if "default" in s]
for s in owned:
    ok(s["key"] + ": the default is one of its values",
       s["default"] in values(s) if "choices" in s or s["type"] == "checkbox"
       else float(s["min"]) <= float(s["default"]) <= float(s["max"]))

# --- the scripts ------------------------------------------------------------------------------
T = tempfile.mkdtemp()
try:
    app = "%s/data/nemesis/apps/%s" % (T, ident)
    for d in ("bin", "scripts", "svc"):
        if os.path.isdir(os.path.join(PKG, d)):
            shutil.copytree(os.path.join(PKG, d), os.path.join(app, d))
    shutil.copy(DATA[0], app)
    for d in ("props", "nemesis", "data/property", "data/nemesis/evergreen/logs", "sdcard"):
        os.makedirs(os.path.join(T, d), exist_ok=True)
    subprocess.check_call([SHELL, "-c", '. "$1"; make_toolbox "$2/tb"', "x", ROOT + "/tools/toolbox-stubs.sh", T])
    os.path.lexists(T + "/tb/sh") or os.symlink(SHELL, T + "/tb/sh")

    def tool(name, body):
        with open(T + "/tb/" + name, "w") as f:
            f.write("#!/bin/sh\n" + body.replace("@T@", T))
        os.chmod(T + "/tb/" + name, 0o755)
    tool("getprop", '/bin/cat "@T@/props/$1" 2>/dev/null || echo\n')
    tool("setprop", '[ ${#1} -le 31 ] && [ ${#2} -le 91 ] && echo "$2" > "@T@/props/$1"\n')
    # nemesis setting get|set [--quiet] <package> <key> [<value>]: only saves, as inside changed=.
    tool("nemesis", '[ "$1" = setting ] || exit 1\n_op=$2; shift 2; [ "$1" != --quiet ] || shift\n'
         '[ "$1" = "%s" ] || exit 1\ncase $_op in get) /bin/cat "@T@/nemesis/$2" ;; set) echo "$3" > "@T@/nemesis/$2" ;; esac\n' % ident)
    for d, _, files in os.walk(app):
        for f in files:
            p = os.path.join(d, f)
            if f.endswith(".sh"):
                t = open(p, encoding="utf-8").read()
                t = re.sub(r"/data/(nemesis|property|local)\b", T + r"/data/\1", t).replace("/sdcard", T + "/sdcard")
                t = re.sub(r"(?m)^export PATH=.*", 'export PATH="%s/tb"' % T, t)
                open(p, "w", encoding="utf-8").write(t)

    env = {"PATH": T + "/tb", "NEMESIS_PACKAGE": ident, "EVERGREEN_ENV_RC": "/dev/null", "BOOTCLASSPATH": "x", "ANDROID_ROOT": "x"}

    def script(which, *args):
        r = subprocess.run([SHELL, sections["settings"][which], *args], cwd=app, env=env, text=True,
                           stdout=subprocess.PIPE, stderr=subprocess.STDOUT, timeout=60)
        return r.returncode, r.stdout

    def read():
        rc, out = script("read")
        ok("read= ends with 0", rc == 0, out)
        lines = [l.partition("=")[::2] for l in out.splitlines()]
        ok("read= prints the list's settings and no others", sorted(k for k, _ in lines) == sorted(s["key"] for s in owned),
           set(k for k, _ in lines) ^ set(s["key"] for s in owned))
        return dict(lines)

    def store(k, v):
        with open(T + "/nemesis/" + k, "w") as f:
            f.write(v + "\n")

    def saved(k):
        return open(T + "/nemesis/" + k).read().strip()

    def fresh():
        for f in glob.glob(T + "/props/*"):
            os.remove(f)
        for s in owned:
            store(s["key"], s["default"])

    fresh()
    now = read()
    for s in owned:
        ok(s["key"] + ": nothing stored reads as the default", now.get(s["key"]) == s["default"], now.get(s["key"]))
    # One value of each at a time, all read back together; the speeds, which move each other, alone.
    sent = 0
    rounds = [[(s, v)] for s in owned if s["type"] == "slider" for v in values(s)]
    rest = [[(s, v) for v in values(s)] for s in owned if s["type"] != "slider"]
    rounds += [[r[i] for r in rest if i < len(r)] for i in range(max(map(len, rest)))]
    for these in rounds:
        fresh()
        for s, v in these:
            store(s["key"], v)
            rc, out = script("changed", s["key"], v)
            ok("%s=%s is taken" % (s["key"], v), rc == 0, out)
            sent += 1
        got = read()
        for s, v in these:
            k = s["key"]
            # A value the package moves is moved in NEMESIS's copy too.
            ok("%s=%s reads back as NEMESIS has it" % (k, v), got.get(k) == saved(k), (got.get(k), saved(k)))
            if s["type"] != "slider":
                ok("%s=%s is stored as it is" % (k, v), got.get(k) == v, got.get(k))
    # NEMESIS's Reset: every default is saved first, then told one by one.
    for end in ("min", "max"):
        fresh()
        for s in owned:
            script("changed", s["key"], s[end] if end in s else values(s)[-1])
        was = read()
        for s in owned:
            store(s["key"], s["default"])
        for s in owned:
            if was.get(s["key"]) != s["default"]:
                script("changed", s["key"], s["default"])
        now = read()
        ok("a Reset from every %s gives the defaults" % end, all(now[s["key"]] == s["default"] for s in owned),
           {s["key"]: now[s["key"]] for s in owned if now[s["key"]] != s["default"]})
    fresh()
    k = owned[0]["key"]
    rc, out = script("changed", k, "no such value")
    ok("a refused value fails, with a line to show", rc != 0 and len(out.splitlines()) == 1, (rc, out))
    ok("a refused value changes nothing", read().get(k) == owned[0]["default"])
finally:
    shutil.rmtree(T)

# --- the Tilepad page -------------------------------------------------------------------------
page = os.path.join(PKG, "tilepad.properties")
if os.path.isfile(page):
    p = dict(l.split("=", 1) for l in open(page, encoding="utf-8").read().splitlines() if "=" in l and l[0] != "#")
    seen = {}
    for prop in [k for k in p if re.fullmatch(r"control\.\d+\.prop", k)]:
        c, key = prop[:-4], p[prop].replace("persist.eg.", "")
        seen.setdefault(key, []).append(c)
        s = byKey.get(key)
        if not ok("%s, on the Tilepad page, is in the list" % key, s):
            continue
        if c + "default" in p:
            ok(key + ": the page's default is the list's", p[c + "default"] == s["default"].lstrip("#"), p[c + "default"])
        if s["type"] in ("slider", "number"):
            for end in ("min", "max"):
                if c + end in p:
                    ok("%s: the page's %s is the list's" % (key, end), float(p[c + end]) == float(s[end]), p[c + end])
    for s in owned:
        k = s["key"]
        if not ok("%s, in the list, is on the Tilepad page" % k, k in seen) or s["type"] != "choice":
            continue
        there = [p[o].split("|")[0] for c in seen[k] for o in p if re.fullmatch(re.escape(c) + r"option\.\d+", o)]
        if there:
            ok(k + ": the page's choices are the list's", set(there) == set(choices(s)), set(there) ^ set(choices(s)))

print("%s settings list: %d settings, %d values sent and read back, %d bytes" % (ident, len(owned), sent, len(raw)))
print("FAILED (%d)" % failed if failed else "PASS settings list")
sys.exit(1 if failed else 0)
