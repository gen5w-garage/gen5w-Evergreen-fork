# Process budgets for a package's service loops, off the car. Sourced by tools/test-perf.sh.
#
# A service loop on the head unit polls: each pass runs some programs, then sleeps. Every program
# started costs a fork and an exec on a slow CPU, and a Java VM start (app_process, or am, pm,
# settings and the other framework commands, which are app_process scripts on Android 4.4)
# costs about half a second of CPU. These functions count what each pass starts, with the same
# stand-ins the repository's tests already use, and compare the steady state with a budget.
#
#   perf_instrument <dir>           every executable in <dir> logs each run, then runs as before
#   perf_external_sleep <file>      puts a sleep function at the top of the script: it runs the
#                                   counted sleep (mksh on the host has sleep built in; the car's
#                                   R43 doesn't), moves the clock in $PERF_UPTIME on, and ends the
#                                   service once the run has its passes
#   perf_run <label> <passes> <program> [args...]
#                                   runs the program (a shell running a service script; give the
#                                   PATH with env) until it has slept <passes> times, then stops it;
#                                   passes 0 runs a one-shot script to its end (use perf_first)
#   perf_check <label> <max-procs-per-pass> <max-vm-per-pass> [<max-mean-procs>]
#                                   ok/FAIL for the steady passes (all but the first, which does
#                                   one-time work such as a firmware check); the optional mean
#                                   catches periodic work that comes round more often
#   perf_first <label> <max-procs> <max-vm>
#                                   ok/FAIL for the first pass alone, or the whole run if it never
#                                   slept: one-time work, e.g. a service that starts a resident
#                                   daemon (its test double ends the run with: : > "$PERF_LOG.done")
#   perf_report <label>             the worst steady pass's programs, by count
#
# Settings (environment):
#   PERF_DIR        working folder (required; the test's temporary folder)
#   PERF_VM_CMDS    extra command names that stand for a VM start, e.g. a helper's test double
#   PERF_SLEEP      only `sleep <PERF_SLEEP>` ends a pass (default: any sleep)
#   PERF_TIMEOUT_S  give up on a run after this many seconds (default 60)
#   PERF_UPTIME     the sandbox's /proc/uptime stand-in, moved on by each sleep (optional)
#
# A pass is the work between two sleeps; the sleep that ends it counts as one of its programs, as
# it is one on the car. Shell builtins and functions aren't programs and aren't
# counted; `$(...)` forks a subshell without starting a program and isn't counted either. Each
# test double counts as one program, as the real command would. A VM is counted by the program's
# own name, so a double for nemesis or sh -c must run the command it's given (through the counted
# stand-ins) for the VM inside to count.

# Framework commands that are app_process scripts on Android 4.4: each run starts a VM.
PERF_VM_BASE="app_process dalvikvm am pm settings monkey input uiautomator bmgr ime content wm svc media appops requestsync"

perf_instrument() {
    _pi_dir=$1
    [ -d "$_pi_dir" ] || { echo "perf_instrument: no folder $_pi_dir" >&2; return 1; }
    mkdir -p "$_pi_dir/.perf-real"
    for _pi_f in "$_pi_dir"/*; do
        [ -f "$_pi_f" ] && [ -x "$_pi_f" ] || continue
        _pi_n=${_pi_f##*/}
        [ -e "$_pi_dir/.perf-real/$_pi_n" ] && continue
        mv "$_pi_f" "$_pi_dir/.perf-real/$_pi_n"
        if [ "$_pi_n" = sleep ]; then
            PERF_SLEEP_BIN=$_pi_f
            cat > "$_pi_f" <<EOF
#!/bin/sh
# perf-lib: a sleep ends a pass (with PERF_SLEEP, only that sleep) and returns at once.
if [ -z "\${PERF_SLEEP:-}" ] || [ "\$*" = "\${PERF_SLEEP:-}" ]; then
    echo "--pass-- sleep \$*" >> "\$PERF_LOG"
    _n=0
    [ -f "\$PERF_LOG.passes" ] && read -r _n < "\$PERF_LOG.passes"
    _n=\$((_n + 1))
    echo "\$_n" > "\$PERF_LOG.passes"
    # Enough passes: say so; perf_run then stops the service. With perf_external_sleep's sleep
    # function in front, that function says so, once it has moved the clock on: perf_run stopping
    # the service in between would lose the last pass's seconds.
    if [ "\$_n" -ge "\${PERF_PASSES:-5}" ]; then
        if [ -n "\${PERF_SLEEP_FN:-}" ]; then : > "\$PERF_LOG.full"; else : > "\$PERF_LOG.done"; fi
    fi
    exit 0
fi
echo "sleep \$*" >> "\$PERF_LOG"
exec "$_pi_dir/.perf-real/sleep" "\$@"
EOF
        else
            cat > "$_pi_f" <<EOF
#!/bin/sh
echo "$_pi_n \$*" >> "\$PERF_LOG"
exec "$_pi_dir/.perf-real/$_pi_n" "\$@"
EOF
        fi
        chmod +x "$_pi_f"
    done
    return 0
}

# Puts a sleep function at the top of the script (a function comes before mksh's builtin sleep).
# Each sleep runs the counted sleep (which ends a pass); moves the sandbox clock on by its seconds
# when PERF_UPTIME names the sandbox's uptime file, so work a service times by /proc/uptime comes
# round as it would; and once the run has its passes, ends the service, so a run has exactly the
# passes asked for.
perf_external_sleep() {
    [ -n "${PERF_SLEEP_BIN:-}" ] || { echo "perf_external_sleep: perf_instrument a folder with sleep first" >&2; return 1; }
    {
        cat <<EOF
sleep() {
    # The sandbox gone (the test ended, or was cut off with this service still running): end here,
    # rather than loop without a sleep, writing an error each pass into an output nobody reads.
    [ -x "$PERF_SLEEP_BIN" ] || exit 0
    PERF_SLEEP_FN=1 "$PERF_SLEEP_BIN" "\$@"
    if [ -n "\${PERF_UPTIME:-}" ] && [ -f "\$PERF_UPTIME" ]; then
        read -r _perf_u _perf_r < "\$PERF_UPTIME"
        _perf_u=\${_perf_u%%.*}
        echo "\$((_perf_u + \${1%%.*})).00 \${_perf_r:-0}" > "\$PERF_UPTIME"
    fi
    if [ -f "\$PERF_LOG.full" ]; then : > "\$PERF_LOG.done"; exit 0; fi
    [ ! -f "\$PERF_LOG.done" ] || exit 0
}
EOF
        cat "$1"
    } > "$1.perf" && mv "$1.perf" "$1"
}

# perf_run <label> <passes> <program> [args...]: the run's log is $PERF_DIR/<label>.log.
perf_run() {
    _pr_label=$1 _pr_passes=$2
    shift 2
    [ -n "${PERF_DIR:-}" ] || { echo "perf_run: set PERF_DIR" >&2; return 1; }
    PERF_LOG="$PERF_DIR/$_pr_label.log"
    rm -f "$PERF_LOG" "$PERF_LOG.passes" "$PERF_LOG.done" "$PERF_LOG.full"
    : > "$PERF_LOG"
    # exec: the background job is the program itself, so stopping it stops the service.
    (
        PERF_PASSES=$_pr_passes
        export PERF_LOG PERF_PASSES
        exec "$@"
    ) > "$PERF_DIR/$_pr_label.out" 2>&1 &
    _pr_pid=$!
    _pr_t=0
    _pr_max=$(( ${PERF_TIMEOUT_S:-60} * 10 ))
    while [ ! -f "$PERF_LOG.done" ] && kill -0 "$_pr_pid" 2>/dev/null && [ "$_pr_t" -lt "$_pr_max" ]; do
        sleep 0.1
        _pr_t=$((_pr_t + 1))
    done
    # A partial pass after the last sleep isn't counted.
    kill -9 "$_pr_pid" 2>/dev/null || true
    wait "$_pr_pid" 2>/dev/null || true
    # passes 0: a one-shot script, run to its end.
    if [ "$_pr_passes" -gt 0 ] && [ ! -f "$PERF_LOG.done" ]; then
        echo "note  perf: $_pr_label ended before $_pr_passes passes (it slept $(cat "$PERF_LOG.passes" 2>/dev/null || echo 0) times)"
    fi
    return 0
}

# perf_passes <label>: one line per complete pass, "<procs> <vms>", in order.
perf_passes() {
    awk -v vm=" $PERF_VM_BASE ${PERF_VM_CMDS:-} " '
        /^--pass--/ { print procs + 1, vms + 0; procs = 0; vms = 0; next }
        { procs++; if (index(vm, " " $1 " ") > 0) vms++ }' "$PERF_DIR/$1.log"
}

perf_check() {
    _pc_label=$1 _pc_max_p=$2 _pc_max_v=$3 _pc_max_mean=${4:-}
    _pc_lines=$(perf_passes "$_pc_label")
    _pc_n=$(printf '%s\n' "$_pc_lines" | grep -c .) || true
    if [ "$_pc_n" -lt 2 ]; then
        echo "FAIL  perf: $_pc_label: only $_pc_n complete pass(es); nothing steady to measure"
        return 1
    fi
    _pc_worst=$(printf '%s\n' "$_pc_lines" | awk 'NR > 1 { if ($1 > p) p = $1; if ($2 > v) v = $2 } END { print p + 0, v + 0 }')
    _pc_p=${_pc_worst% *} _pc_v=${_pc_worst#* }
    _pc_first=$(printf '%s\n' "$_pc_lines" | awk 'NR == 1 { print $1 }')
    # The mean over the steady passes: periodic work that comes round more often raises it even
    # when the worst pass stays the same.
    _pc_mean=$(printf '%s\n' "$_pc_lines" | awk 'NR > 1 { t += $1; n++ } END { printf "%.2f", t / n }')
    _pc_mean_ok=1
    if [ -n "$_pc_max_mean" ]; then
        _pc_mean_ok=$(awk -v m="$_pc_mean" -v x="$_pc_max_mean" 'BEGIN { print (m <= x) ? 1 : 0 }')
    fi
    _pc_said="at most $_pc_p programs ($_pc_max_p allowed), mean $_pc_mean${_pc_max_mean:+ ($_pc_max_mean allowed)}, and $_pc_v VM ($_pc_max_v allowed)"
    if [ "$_pc_p" -le "$_pc_max_p" ] && [ "$_pc_v" -le "$_pc_max_v" ] && [ "$_pc_mean_ok" = 1 ]; then
        echo "ok    perf: $_pc_label: steady passes start $_pc_said; first pass $_pc_first"
        return 0
    fi
    echo "FAIL  perf: $_pc_label: steady passes start $_pc_said"
    perf_report "$_pc_label"
    return 1
}

perf_first() {
    _pf_label=$1 _pf_max_p=$2 _pf_max_v=$3
    _pf=$(awk -v vm=" $PERF_VM_BASE ${PERF_VM_CMDS:-} " '
        /^--pass--/ { slept = 1; exit }
        { procs++; if (index(vm, " " $1 " ") > 0) vms++ }
        END { print procs + slept, vms + 0 }' "$PERF_DIR/$_pf_label.log")
    _pf_p=${_pf% *} _pf_v=${_pf#* }
    if [ "$_pf_p" -le "$_pf_max_p" ] && [ "$_pf_v" -le "$_pf_max_v" ]; then
        echo "ok    perf: $_pf_label: first pass starts $_pf_p programs ($_pf_max_p allowed) and $_pf_v VM ($_pf_max_v allowed)"
        return 0
    fi
    echo "FAIL  perf: $_pf_label: first pass starts $_pf_p programs ($_pf_max_p allowed) and $_pf_v VM ($_pf_max_v allowed)"
    awk '/^--pass--/ { exit } { c[$1]++ } END { for (k in c) printf "        %3d  %s\n", c[k], k }' "$PERF_DIR/$_pf_label.log"
    return 1
}

# perf_report <label>: the worst steady pass's programs, by count (to see what to cut).
perf_report() {
    awk '
        /^--pass--/ {
            n++
            if (n > 1 && cnt > best) { best = cnt; out = ""; for (k in c) out = out sprintf("        %3d  %s\n", c[k], k) }
            split("", c); cnt = 0; next
        }
        { c[$1]++; cnt++ }
        END { printf "      worst steady pass: %d programs and its sleep\n%s", best, out }' "$PERF_DIR/$1.log"
}
