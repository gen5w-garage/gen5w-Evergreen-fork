#!/bin/sh
# Off-car test of the HUD build steps (src/hud/steps.sh, as src/hud/build.sh runs
# them) on a made-up app: no stock files needed. The app's code is in an odex and
# its base build is a delta from that code, as for the stock apps. Through lpatch
# odexdex and delta, baksmali, src/hud/patch_hud_smali.py, smali and
# tools/mkdelta.py: with no edits the base dex comes back byte for byte; a test edit
# and a compiled class land and nothing else changes; the new delta rebuilds the
# result from the app's code and from nothing else.
#   sh tools/test-hud-build.sh
# Needs cc, a JDK, python3 with tools/requirements.txt, ANDROID_HOME with
# platforms/android-19 and build-tools/34.0.0, and smali/baksmali 2.5.2 (SMALI_JAR,
# BAKSMALI_JAR; default Ubuntu's libsmali-java).
set -e
ROOT=$(cd "$(dirname "$0")/.." && pwd)
T=$(mktemp -d); trap 'rm -rf "$T"' EXIT
fail=0
check() { if [ "$2" = "$3" ]; then echo "ok    $1"; else echo "FAIL  $1: wanted [$2], got [$3]"; fail=1; fi; }
die() { echo "test-hud-build.sh: $*" >&2; exit 1; }
same() { if cmp -s "$1" "$2"; then echo same; else echo differs; fi; }

: "${ANDROID_HOME:?set ANDROID_HOME (platforms/android-19, build-tools/34.0.0)}"
SMALI_JAR=${SMALI_JAR:-/usr/share/java/smali.jar}
BAKSMALI_JAR=${BAKSMALI_JAR:-/usr/share/java/baksmali.jar}
AJAR=$ANDROID_HOME/platforms/android-19/android.jar
D8=$ANDROID_HOME/build-tools/34.0.0/d8
PYTHON=${PYTHON:-python3}
for f in "$AJAR" "$SMALI_JAR" "$BAKSMALI_JAR"; do [ -f "$f" ] || die "missing $f"; done
[ -x "$D8" ] || die "missing $D8"
LPATCH=$T/lpatch-host HUD=$T/hud WORK=$T/work G=$T/gen
cc -DHOST -O2 -o "$LPATCH" "$ROOT/tools/lpatch/lpatch.c"
# shellcheck source=src/hud/steps.sh
. "$ROOT/src/hud/steps.sh"

# The app's own code, and our class with the stub it compiles against
A=com/example/app
mkdir -p "$T/app/$A" "$HUD/app/src/$A" "$HUD/app/stubs/$A" "$WORK" "$G/classes"
cat > "$T/app/$A/Main.java" <<'EOF'
package com.example.app;

public class Main {
    private int runs;

    public void run() {
        runs++;
    }

    public int runs() {
        return runs;
    }

    public static String name() {
        return "app";
    }
}
EOF
cat > "$T/app/$A/Util.java" <<'EOF'
package com.example.app;

final class Util {
    static int twice(int n) {
        return n * 2;
    }
}
EOF
cat > "$HUD/app/src/$A/Hook.java" <<'EOF'
package com.example.app;

public final class Hook {
    public static int seen;

    public static void onRun(Main m) {
        seen = m.runs();
    }
}
EOF
cat > "$HUD/app/stubs/$A/Main.java" <<'EOF'
package com.example.app;

public class Main {
    public int runs() {
        return 0;
    }
}
EOF

# Its code dex in an odex, its base build (an edit of that code, assembled as
# build.sh assembles) and the base delta
javac -source 8 -target 8 -nowarn -Xlint:-options -bootclasspath "$AJAR" -d "$G/classes" "$T/app/$A/Main.java" "$T/app/$A/Util.java"
"$D8" --min-api 19 --lib "$AJAR" --output "$G" "$G/classes/$A/Main.class" "$G/classes/$A/Util.class"
mv "$G/classes.dex" "$G/code.dex"
"$PYTHON" - "$G/code.dex" "$G/App.odex" <<'EOF'
import struct, sys
code = open(sys.argv[1], 'rb').read()
deps = b'framework checksums'
hdr = struct.pack('<8I', 40, len(code), 40 + len(code), len(deps), 0, 0, 0, 0)
open(sys.argv[2], 'wb').write(b'dey\n036\0' + hdr + code + deps)
EOF
disassemble "$G/code.dex" "$G/base-src"
sed 's/const-string v0, "app"/const-string v0, "app, base build"/' "$G/base-src/$A/Main.smali" > "$G/Main.smali"
grep -q '"app, base build"' "$G/Main.smali" || die "the base build's edit did not apply"
mv "$G/Main.smali" "$G/base-src/$A/Main.smali"
assemble "$G/base-src" "$G/base.dex"
"$PYTHON" "$ROOT/tools/mkdelta.py" "$G/code.dex" "$G/base.dex" "$G/App.base.lpd" > /dev/null

# patch <edit set> <classes smali> <out tree>: the patcher's own main() on the base
# tree, with two edit sets of its own: none, and one edit calling our class
patch() {
    "$PYTHON" - "$ROOT/src/hud/patch_hud_smali.py" "$1" "$WORK/base-smali" "$2" "$3" > /dev/null <<'EOF'
import importlib.util, sys
sys.dont_write_bytecode = True
spec = importlib.util.spec_from_file_location("patch_hud_smali", sys.argv[1])
P = importlib.util.module_from_spec(spec)
spec.loader.exec_module(P)
HOOK = "Lcom/example/app/Hook;"
P.APPS["none"] = ([], ())
P.APPS["test"] = ([("com/example/app/Main.smali", [
    P.ins_before(".method public run()V", "    return-void\n",
                 "    invoke-static {p0}, " + HOOK + "->onRun(Lcom/example/app/Main;)V\n\n"),
])], (HOOK,))
sys.argv = sys.argv[1:]
sys.exit(P.main())
EOF
}

# build.sh's steps 1-3
code_dex "$G/App.odex" "$(md5 "$G/code.dex")" "$WORK/code.dex"
"$LPATCH" delta "$G/App.base.lpd" "$WORK/code.dex" "$WORK/base.dex" > /dev/null ||
    die "the base delta does not rebuild the base build from the code in the odex"
check "the base delta gives the base build" same "$(same "$G/base.dex" "$WORK/base.dex")"
disassemble "$WORK/base.dex" "$WORK/base-smali"
compile app

mkdir -p "$WORK/no-classes"
patch none "$WORK/no-classes" "$WORK/none-smali"
assemble "$WORK/none-smali" "$WORK/none.dex"
check "no edits: the base dex back byte for byte" same "$(same "$G/base.dex" "$WORK/none.dex")"

patch test "$WORK/java/app/smali" "$WORK/test-smali"
assemble "$WORK/test-smali" "$WORK/App.dex"
disassemble "$WORK/App.dex" "$WORK/App-smali"
check "the built app: the base plus the edited class and ours" \
    "Files base-smali/$A/Main.smali and App-smali/$A/Main.smali differ|Only in App-smali/$A: Hook.smali|" \
    "$(cd "$WORK" && LC_ALL=C diff -rq base-smali App-smali | LC_ALL=C sort | tr '\n' '|')"
check "the edit: one call into our class, nothing else" \
    ">     invoke-static {p0}, Lcom/example/app/Hook;->onRun(Lcom/example/app/Main;)V|" \
    "$(diff "$WORK/base-smali/$A/Main.smali" "$WORK/App-smali/$A/Main.smali" | grep -E '^[<>]' | grep -v -E '^> *$' | tr '\n' '|')"
check "our class: in the build as compiled" same "$(same "$WORK/java/app/smali/$A/Hook.smali" "$WORK/App-smali/$A/Hook.smali")"

# build.sh's step 5: the delta from the app's code
"$PYTHON" "$ROOT/tools/mkdelta.py" "$WORK/code.dex" "$WORK/App.dex" "$WORK/App.lpd" > /dev/null
"$LPATCH" delta "$WORK/App.lpd" "$WORK/code.dex" "$WORK/rebuilt.dex" > /dev/null || true
check "the delta rebuilds the built app from the code" same "$(same "$WORK/App.dex" "$WORK/rebuilt.dex")"
cp "$WORK/code.dex" "$WORK/other.dex"
"$PYTHON" -c "import sys; p=sys.argv[1]; b=bytearray(open(p,'rb').read()); b[200]^=1; open(p,'wb').write(b)" "$WORK/other.dex"
check "and refuses other code" "status=MISMATCH none" \
    "$("$LPATCH" delta "$WORK/App.lpd" "$WORK/other.dex" "$WORK/other-built.dex" | grep -o 'status=[A-Z]*') $([ -e "$WORK/other-built.dex" ] && echo written || echo none)"
[ $fail = 0 ]
