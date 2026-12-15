#!/bin/sh
# Process budgets for the package's services (packages/wireless-carplay-aa/svc;
# tools/perf-lib.sh), under the toolbox stand-ins: what each pass of wifi-client-warn.sh (60 s),
# evlog-offload.sh (20 s) and hotspot-firewall.sh (10 s on a car with the stock whitelist
# firewall, 5 minutes without) starts.
#   sh tools/test-perf.sh [sh|mksh]
set -e
SH=$(command -v "${1:-sh}") || { echo "no shell: ${1:-sh}"; exit 1; }
ROOT=$(cd "$(dirname "$0")/.." && pwd)
PKG=$ROOT/packages/wireless-carplay-aa
T=$(mktemp -d)
trap '[ -n "${PERF_KEEP:-}" ] && cp -r "$T/perf" "$PERF_KEEP"; rm -rf "$T"' EXIT
fail=0

A=$T/apps/wireless.carplay.aa
GPM=$T/data/data/com.google.android.projection.sink/files
mkdir -p "$A/svc" "$GPM" "$T/props" "$T/proc" "$T/perf"
echo "1000.00 900.00" > "$T/proc/uptime"
export STUB_DIR="$T"

. "$ROOT/tools/toolbox-stubs.sh"
. "$ROOT/tools/perf-lib.sh"
make_toolbox "$T/tb"

# Android's own commands, made of shell builtins only, so each counts as the one program it is on
# the car.
cat << 'EOF' > "$T/tb/getprop"
#!/bin/sh
[ -f "$STUB_DIR/props/$1" ] && IFS= read -r _v < "$STUB_DIR/props/$1" && echo "$_v"
exit 0
EOF
cat << 'EOF' > "$T/tb/setprop"
#!/bin/sh
echo "$2" > "$STUB_DIR/props/$1"
EOF
# settings get global wifi_on: the value in $STUB_DIR/wifi_on.
cat << 'EOF' > "$T/tb/settings"
#!/bin/sh
[ "$1 $2 $3" = "get global wifi_on" ] && [ -f "$STUB_DIR/wifi_on" ] || exit 1
IFS= read -r _v < "$STUB_DIR/wifi_on" && echo "$_v"
EOF
cat << 'EOF' > "$T/tb/am"
#!/bin/sh
exit 0
EOF
# iptables and ip6tables: with $STUB_DIR/whitelist, the stock whitelist firewall is loaded and the
# hotspot rules are in place (every -S and -C answers yes); without it, there is no whitelist.
cat << 'EOF' > "$T/tb/iptables"
#!/bin/sh
[ -f "$STUB_DIR/whitelist" ]
EOF
cp "$T/tb/iptables" "$T/tb/ip6tables"
chmod +x "$T/tb/getprop" "$T/tb/setprop" "$T/tb/settings" "$T/tb/am" "$T/tb/iptables" "$T/tb/ip6tables"

# The service's sleep moves the sandbox clock ($T/proc/uptime, which hotspot-firewall.sh reads for
# its first minutes) on by its seconds, then runs the counted toolbox sleep, which ends the pass
# (this does what perf_external_sleep does). Once perf_run has its passes the service stops there,
# so every run has exactly that many.
cat << 'EOF' > "$T/tick.sh"
sleep() {
    # The sandbox gone (this test cut off with the service still running): end here, rather than
    # loop without a sleep (perf_external_sleep does the same).
    [ -x "$STUB_DIR/tb/sleep" ] || exit 0
    read -r _ck_now _ck_rest < "$STUB_DIR/proc/uptime"
    echo "$((${_ck_now%%.*} + ${1%%.*})).00 0.00" > "$STUB_DIR/proc/uptime"
    "$STUB_DIR/tb/sleep" "$@"
    [ ! -f "$PERF_LOG.done" ] || exit 0
}
EOF
rw() {
    sed -e "s|/data/nemesis/apps|$T/apps|g" \
        -e "s|/data/nemesis/backup/|$T/data/nemesis/backup/|g" \
        -e "s|/data/data/|$T/data/data/|g" \
        -e "s|/storage/|$T/storage/|g" \
        -e "s|/mnt/media_rw/|$T/mnt/media_rw/|g" \
        -e "s|/proc/uptime|$T/proc/uptime|g" \
        -e "s|^export PATH=.*|export PATH=$T/tb|" \
        "$PKG/$1"
}
for _s in wifi-client-warn evlog-offload hotspot-firewall; do
    { cat "$T/tick.sh"; rw "svc/$_s.sh"; } > "$A/svc/$_s.sh"
done

# Every program the services start is counted: the toolbox and Android's commands.
perf_instrument "$T/tb"
# Programs the head unit doesn't have: a call to one is recorded, and fails this test.
make_tripwires "$T/tb"
TOOLBOX_REFUSED="$T/refused"
export TOOLBOX_REFUSED
: > "$TOOLBOX_REFUSED"
export PERF_DIR="$T/perf" PERF_TIMEOUT_S=60
run() {
    _label=$1 _passes=$2
    perf_run "$_label" "$_passes" env PATH="$T/tb" "$SH" "$A/svc/$3.sh"
}

# wifi-client-warn.sh: the client off and no opt-in marker; the client on and opted in (part 1's
# marker, from LEAFIA-WIFI-CLIENT at install).
echo 0 > "$T/wifi_on"
run warn-off 5 wifi-client-warn
# settings get global wifi_on (a VM) once a pass, each 60 s: the warning's one read
perf_check warn-off 2 1 || fail=1
echo 1 > "$T/wifi_on"
OPTIN=$T/data/nemesis/backup/wireless.projection/wifi_client
mkdir -p "${OPTIN%/*}"
: > "$OPTIN"
run warn-optin 5 wifi-client-warn
rm -f "$OPTIN"
# opted in: the markers are tested first and Android isn't asked
perf_check warn-optin 1 0 || fail=1

# evlog-offload.sh: EV logs on the head unit, no USB drive with the folder.
mkdir -p "$GPM/evlog"
echo "t_s,soc_half_pct" > "$GPM/evlog/egmp-NEEV-20261104-001.csv"
run evlog 4 evlog-offload
perf_check evlog 1 0 || fail=1

# hotspot-firewall.sh: a car without the stock whitelist firewall, past its first minutes (one
# iptables and one ip6tables, then the sleep, every 5 minutes); a car with it, the rules in place
# (for each version, the whitelist and the three rules of ours checked: the jump, the last TCP reply
# rule and the last rule; then the sleep, every 10 s).
run fw-none 4 hotspot-firewall
perf_check fw-none 3 0 || fail=1
: > "$T/whitelist"
run fw-whitelist 4 hotspot-firewall
rm -f "$T/whitelist"
perf_check fw-whitelist 9 0 || fail=1

if [ -s "$T/refused" ]; then
    echo "FAIL  toolbox: the scripts called programs, or options, the head unit doesn't have:"
    sort -u "$T/refused" | sed 's/^/        /'
    fail=1
else
    echo "ok    toolbox: the scripts called only the head unit's programs and options"
fi

echo "service perf ($SH): $([ $fail = 0 ] && echo PASS || echo FAIL)"
exit $fail
