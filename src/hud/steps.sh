# The build steps of src/hud/build.sh, sourced by it and by tools/test-hud-build.sh,
# which runs them on a made-up app. The caller defines die and sets SMALI_JAR,
# BAKSMALI_JAR, LPATCH, AJAR, D8, HUD and WORK.

smali() { java -jar "$SMALI_JAR" "$@"; }
baksmali() { java -jar "$BAKSMALI_JAR" "$@"; }
md5() { md5sum "$1" | cut -d' ' -f1; }

code_dex() { # <stock odex> <code md5> <out>
    "$LPATCH" odexdex "$1" "$3" > /dev/null || die "no dex in $1"
    [ "$(md5 "$3")" = "$2" ] || die "$1 does not hold the code the universal patch needs ($2)"
}

disassemble() { # <dex> <tree>
    rm -rf "$2"
    baksmali d --api 18 "$1" -o "$2"
}

# One thread: with more, smali writes a different (equivalent) dex each run.
assemble() { # <tree> <dex>
    smali a -j 1 --api 18 -o "$2" "$1"
}

compile() { # <app>; sources in $HUD/<app>/src, stubs in $HUD/<app>/stubs; none: no classes
    J=$WORK/java/$1
    mkdir -p "$J/smali"
    [ -d "$HUD/$1/src" ] || return 0
    mkdir -p "$J/stubs" "$J/classes" "$J/dex"
    (cd "$HUD/$1/stubs" && find . -name '*.java' | sort > "$J/stubs.list")
    (cd "$HUD/$1/src" && find . -name '*.java' | sort > "$J/src.list")
    (cd "$HUD/$1/stubs" && javac -encoding UTF-8 -source 8 -target 8 -nowarn -Xlint:-options \
        -bootclasspath "$AJAR" -d "$J/stubs" @"$J/stubs.list")
    (cd "$HUD/$1/src" && javac -encoding UTF-8 -source 8 -target 8 -nowarn -Xlint:-options \
        -bootclasspath "$AJAR" -cp "$J/stubs" -d "$J/classes" @"$J/src.list")
    # shellcheck disable=SC2046 # one class file per word; their names have no spaces
    (cd "$J/classes" && find . -name '*.class' | sort > "$J/classes.list" &&
        "$D8" --min-api 19 --lib "$AJAR" --output "$J/dex" $(cat "$J/classes.list"))
    baksmali d "$J/dex/classes.dex" -o "$J/smali"
    while read -r c; do
        c=${c#./}
        [ -f "$J/smali/${c%.class}.smali" ] || die "$c compiled but not dexed"
    done < "$J/classes.list"
}
