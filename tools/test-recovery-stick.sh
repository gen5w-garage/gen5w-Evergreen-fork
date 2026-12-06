#!/bin/sh
# Runs kits/recovery/NEMESIS.sh against stub head-unit commands (nemesis, reboot,
# getprop) in a made-up root: not installed, installed, and a failed uninstall.
# usage: tools/test-recovery-stick.sh   (MOCK_SH=mksh to run it with the unit's shell)
set -u
ROOT=$(cd "$(dirname "$0")/.." && pwd)
SH=${MOCK_SH:-sh}
W=$(mktemp -d)
trap 'rm -rf "$W"' EXIT
bad=0

# run <case> <installed 0|1> <uninstall exit>: a fresh root and stick, the script with its paths moved into the root
run() {
    R="$W/$1"
    mkdir -p "$R/bin" "$R/data/nemesis/apps" "$R/stick"
    [ "$2" = 1 ] && mkdir -p "$R/data/nemesis/apps/wireless.carplay.aa"
    printf '#!/bin/sh\necho "nemesis $*" >> %s/calls\nexit %s\n' "$R" "$3" > "$R/bin/nemesis"
    printf '#!/bin/sh\necho reboot >> %s/calls\n' "$R" > "$R/bin/reboot"
    printf '#!/bin/sh\necho TEST.USA.0000\n' > "$R/bin/getprop"
    chmod 755 "$R/bin/"*
    sed -e "s|^export PATH=.*|export PATH=$R/bin:\$PATH|" \
        -e "s|/system/xbin/nemesis|$R/bin/nemesis|g" \
        -e "s|/data/nemesis|$R/data/nemesis|g" \
        "$ROOT/kits/recovery/NEMESIS.sh" > "$R/run.sh"
    (cd "$R/stick" && $SH "$R/run.sh" > "$R/out" 2>&1)
    echo $? > "$R/rc"
}
want() { # <case> <what> <test...>
    c=$1; w=$2; shift 2
    if "$@"; then echo "ok    $c: $w"; else echo "FAIL  $c: $w"; bad=1; fi
}

run absent 0 0
want absent "exits 0" [ "$(cat "$W/absent/rc")" = 0 ]
want absent "no uninstall, no restart" [ ! -s "$W/absent/calls" ]
want absent "says so on the stick" grep -q "not installed" "$W/absent/stick/evergreen-recovery.log"

run installed 1 0
want installed "uninstalls the package" grep -qx "nemesis uninstall wireless.carplay.aa" "$W/installed/calls"
want installed "then restarts" sh -c "tail -1 '$W/installed/calls' | grep -qx reboot"
want installed "log on the stick and on the unit" sh -c "[ -s '$W/installed/stick/evergreen-recovery.log' ] && [ -s '$W/installed/data/nemesis/evergreen-recovery.log' ]"

run failed 1 5
want failed "exits 1" [ "$(cat "$W/failed/rc")" = 1 ]
want failed "doesn't restart" sh -c "! grep -q reboot '$W/failed/calls'"
want failed "logs the exit code" grep -q "exit 5" "$W/failed/stick/evergreen-recovery.log"

exit $bad
