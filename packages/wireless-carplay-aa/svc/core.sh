#!/system/bin/sh
# Evergreen service wireless.carplay.aa/core: the core's side of the settings (bin/ctl.sh).
#
# - Publishes debug.eg.adas_log=0 at start unless it is set (the driver-assist map log is off; a
#   settings UI that sees it knows this core's ctl.sh takes "set adas_log").
# - Publishes eg.core.build (this package's BUILD stamp) at start, and eg.core.logs (the logs' sizes
#   in kB: tbt= navi= marks=) at start, every 30 s when they changed, and right after a mark or
#   Clear Logs.
# - Publishes eg.car.dist_unit (mi or km: GPM shows the cluster's distances in it) and eg.car.hud
#   (the head-up display's type, mode and turn-by-turn setting) from the car settings service's
#   read-only getters, at start and every 30 s, on firmware whose getters were checked.
# - Answers each request in eg.req.core in eg.res.core, as <verb>:<seq>:ok or :failed, or
#   :expired for one made more than 30 s before the service saw it (not done: the settings UI has
#   given up on it). A request carries the time it was made: <verb>[:<arg>]:<uptime>:<seq>.
#   mark:<category>:<uptime>:<seq> adds a line with the time and the category to the marks log,
#   and saves the recent system log and kernel log, scrubbed (scripts/scrub.sh), as
#   logs/captures/<n>-mark/ (the system log reaches back only a minute or so, so a mark made
#   right after something went wrong catches it; the last CAPTURE_KEEP are kept);
#   clear_logs:<uptime>:<seq> removes the turn-by-turn, navigation and driver-assist map logs and
#   the saved captures. The marks are kept on purpose: they are notes the owner made.
#
# Logs: /data/nemesis/evergreen/logs (root, 0700); GPM's and the navigation app's are in their own
# files folders. Output goes to NEMESIS's service log: nemesis log service wireless.carplay.aa/core
# mksh and toolbox only. CORE_PASSES=N stops after N passes (host sandbox test; unset = forever).

export PATH=/data/nemesis/bin:/sbin:/vendor/bin:/system/sbin:/system/bin:/system/xbin
. /data/nemesis/apps/wireless.carplay.aa/scripts/contract.sh
. /data/nemesis/apps/wireless.carplay.aa/scripts/scrub.sh

APPS=/data/nemesis/apps
BUILD_FILE=$APPS/wireless.carplay.aa/BUILD
DATA_DIR=/data/nemesis/evergreen
LOGS=$DATA_DIR/logs
MARKS=$LOGS/evergreen_marks.log
GPM_LOGS=/data/data/com.google.android.projection.sink/files/evergreen
NAVI_LOGS=/data/data/com.mnsoft.navi/files/evergreen
POLL_S=${CORE_POLL_S:-1}
CAPTURES=$LOGS/captures
CAPTURE_KEEP=8
LOGS_EVERY_S=${CORE_LOGS_S:-30}
# A request older than this (seconds) when the service sees it is answered expired
REQ_MAX_AGE_S=30
TAB="	"

log() {
    echo "$(date) $1"
}

# Seconds since boot, in NOW.
read_now() {
    NOW=
    read -r NOW _rn_rest 2>/dev/null < /proc/uptime
    NOW=${NOW%%.*}
    case "$NOW" in
        ""|*[!0-9]*) NOW=0 ;;
    esac
}

uptime_ms() {
    _um=
    read -r _um _um_rest 2>/dev/null < /proc/uptime
    case "$_um" in
        *.[0-9][0-9]) echo "${_um%%.*}${_um#*.}0" ;;
        *.[0-9]) echo "${_um%%.*}${_um#*.}00" ;;
        ""|*[!0-9]*) echo 0 ;;
        *) echo "${_um}000" ;;
    esac
}

# File size in bytes, from ls -l (toolbox and coreutils layouts); 0 if missing.
size_of() {
    [ -f "$1" ] || { echo 0; return; }
    # shellcheck disable=SC2046 # split ls -l into its fields
    set -- $(ls -l "$1" 2>/dev/null)
    _so=$4
    case "$_so" in
        ""|*[!0-9]*) _so=$5 ;;
    esac
    case "$_so" in
        ""|*[!0-9]*) _so=0 ;;
    esac
    echo "$_so"
}

# The files' total size in kB, rounded up (patterns that matched nothing count 0); 999999 at most,
# so eg.core.logs fits a property's 91 characters.
kb() {
    _kb=0
    for _kb_f in "$@"; do
        [ -f "$_kb_f" ] && _kb=$((_kb + $(size_of "$_kb_f")))
    done
    _kb=$(((_kb + 1023) / 1024))
    [ "$_kb" -le 999999 ] || _kb=999999
    echo "$_kb"
}

publish_build() {
    _pb=
    [ -f "$BUILD_FILE" ] && read -r _pb 2>/dev/null < "$BUILD_FILE"
    [ -n "$_pb" ] || _pb=unknown
    [ ${#_pb} -le 91 ] || _pb=${_pb%% *}
    setprop eg.core.build "$_pb" 2>/dev/null
}

# eg.core.logs, when it changed. Each size counts the log's rotated files.
LAST_LOGS=
publish_logs() {
    _pl="tbt=$(kb "$GPM_LOGS"/evergreen_tbt_aa.log*)"
    _pl="$_pl navi=$(kb "$NAVI_LOGS"/evergreen_tbt_navi.log*)"
    _pl="$_pl marks=$(kb "$MARKS"*)"
    [ "$_pl" = "$LAST_LOGS" ] && return 0
    setprop eg.core.logs "$_pl" 2>/dev/null && LAST_LOGS=$_pl
}

# Saves the recent system log and kernel log, scrubbed, with a summary, as
# logs/captures/<n>-<reason>/ (n counts up: the clock can read 2015 early in a boot), in the
# background, and keeps the last CAPTURE_KEEP: any with a number that far back or more goes. Only
# its "saved" line goes to the service's log (fd 3).
capture() {
    # The number is taken here, before the saving goes to the background, so two saves started
    # together don't take the same one. Root only: the folders by chmod, the files by the umask.
    mkdir -p "$CAPTURES" 2>/dev/null && chmod 700 "$CAPTURES" 2>/dev/null
    _cn=0
    [ -f "$CAPTURES/seq" ] && read -r _cn 2>/dev/null < "$CAPTURES/seq"
    case "$_cn" in ""|*[!0-9]*) _cn=0 ;; esac
    _cn=$((_cn + 1))
    echo "$_cn" > "$CAPTURES/seq" 2>/dev/null
    _cd=$CAPTURES/$_cn-$1
    mkdir "$_cd" 2>/dev/null || return 0
    chmod 700 "$_cd" 2>/dev/null
    (
        umask 077
        {
            echo "reason=$1"
            echo "detail=$2"
            echo "date=$(date '+%Y-%m-%d %H:%M:%S')"
            echo "uptime_ms=$(uptime_ms)"
        } > "$_cd/summary.txt"
        logcat -d -v threadtime -b main -b system -b events 2>&1 | scrub > "$_cd/logcat.txt"
        dmesg 2>&1 | scrub > "$_cd/dmesg.txt"
        for _co in "$CAPTURES"/*-*; do
            _cq=${_co##*/}
            _cq=${_cq%%-*}
            case "$_cq" in
                ""|*[!0-9]*) continue ;;
            esac
            [ "$_cq" -le $((_cn - CAPTURE_KEEP)) ] && [ -d "$_co" ] && rm -r "$_co"
        done
        log "saved ${_cd##*/}: $2" >&3
    ) 3>&1 < /dev/null > /dev/null 2>&1 &
}

mark() {
    eg_word_in "$1" "$EG_MARKS" || return 1
    mkdir -p "$LOGS" 2>/dev/null
    echo "$(date '+%Y-%m-%d %H:%M:%S')$TAB$(uptime_ms)$TAB$1" >> "$MARKS" 2>/dev/null || return 1
    log "mark: $1"
}

# The turn-by-turn, navigation and driver-assist map logs (GPM and the navigation app start a new
# file when theirs goes), and the captures (their count goes on). The marks stay, on purpose.
clear_logs() {
    rm -f "$GPM_LOGS"/evergreen_tbt_aa.log* "$NAVI_LOGS"/evergreen_tbt_navi.log* \
        "$NAVI_LOGS"/evergreen_adas_navi.log* 2>/dev/null
    for _cl in "$CAPTURES"/*-*; do
        [ -d "$_cl" ] && rm -r "$_cl" 2>/dev/null
    done
    for _cl in "$GPM_LOGS"/evergreen_tbt_aa.log* "$NAVI_LOGS"/evergreen_tbt_navi.log* \
        "$NAVI_LOGS"/evergreen_adas_navi.log* "$CAPTURES"/*-*; do
        [ -e "$_cl" ] && { log "clear logs: could not remove $_cl"; return 1; }
    done
    log "cleared the logs (the marks are kept)"
}

# The request in eg.req.core, once: one already answered (this service restarted since) is left.
LAST_REQ=
handle_request() {
    _rq=$(getprop eg.req.core 2>/dev/null)
    [ -n "$_rq" ] && [ "$_rq" != "$LAST_REQ" ] || return 0
    LAST_REQ=$_rq
    _seq=${_rq##*:}
    case "$_seq" in
        ""|0?*|*[!0-9]*|?????????*)
            log "request without a number, left: $_rq"
            return 0
            ;;
    esac
    _rest=${_rq%:*}
    _made=${_rest##*:}
    _body=${_rest%:*}
    case "$_rest" in
        *:*) ;;
        *) _made='' _body=$_rest ;;
    esac
    _verb=${_body%%:*}
    _arg=
    [ "$_body" = "$_verb" ] || _arg=${_body#*:}
    case "$(getprop eg.res.core 2>/dev/null)" in
        "$_verb:$_seq:"*) return 0 ;;
    esac
    read_now
    _res=failed
    case "$_made" in
        ""|0?*|*[!0-9]*|??????????*)
            log "request $_rq: no time it was made"
            ;;
        *)
            if [ "$_made" -gt "$NOW" ] || [ $((NOW - _made)) -gt "$REQ_MAX_AGE_S" ]; then
                _res=expired
                log "request $_rq expired (made at ${_made}s, seen at ${NOW}s): not done"
            else
                case "$_verb" in
                    mark) mark "$_arg" && _res=ok && capture "mark" "mark $_arg" ;;
                    clear_logs) [ -z "$_arg" ] && clear_logs && _res=ok ;;
                esac
            fi
            ;;
    esac
    [ "$_res" = failed ] && log "request $_rq failed"
    setprop eg.res.core "$_verb:$_seq:$_res" 2>/dev/null
    case "$_verb" in
        mark|clear_logs) publish_logs ;;
    esac
    return 0
}

# The car settings service's read-only getters this firmware's numbers were read for (getHUD_Type,
# getHUD_ModeStatus, getHUD_TurnbyTurn, getDistanceSpeedUnit); 1 elsewhere, where nothing is read.
car_codes() {
    case "$(getprop ro.build.product 2>/dev/null)" in
        *.V016.010.260903) CODE_HUD_TYPE=308 CODE_HUD_MODE=310 CODE_HUD_TBT=314 CODE_DIST_UNIT=490 ;;
        *) return 1 ;;
    esac
}

# The int getter $1 of the car settings service, in USM_VALUE; 1 (and empty) when it can't be read.
usm_get() {
    USM_VALUE=
    _ug=$(service call com.hkmc.micom.usm "$1" 2>/dev/null)
    _ug_ok='Parcel(00000000 '
    case "$_ug" in
        *"$_ug_ok"[0-9a-f][0-9a-f][0-9a-f][0-9a-f][0-9a-f][0-9a-f][0-9a-f][0-9a-f]*) ;;
        *) return 1 ;;
    esac
    _ug=${_ug#*"$_ug_ok"}
    _ug=${_ug%"${_ug#????????}"}
    USM_VALUE=$((16#$_ug))
}

# What the settings UI shows about the car: eg.car.hud = <HUD type>:<mode>:<turn-by-turn on the HUD>
# (empty fields when unreadable) and eg.car.dist_unit = mi or km. Not published where car_codes has no
# numbers.
LAST_CAR=
publish_car() {
    car_codes || return 0
    _pc_t='' _pc_m='' _pc_b='' _pc_u=''
    usm_get "$CODE_HUD_TYPE" && _pc_t=$USM_VALUE
    usm_get "$CODE_HUD_MODE" && _pc_m=$USM_VALUE
    usm_get "$CODE_HUD_TBT" && _pc_b=$USM_VALUE
    if usm_get "$CODE_DIST_UNIT"; then
        case "$USM_VALUE" in
            1) _pc_u=mi ;;
            0) _pc_u=km ;;
        esac
    fi
    _pc="$_pc_t:$_pc_m:$_pc_b $_pc_u"
    [ "$_pc" = "$LAST_CAR" ] && return 0
    setprop eg.car.hud "$_pc_t:$_pc_m:$_pc_b" 2>/dev/null
    setprop eg.car.dist_unit "$_pc_u" 2>/dev/null
    LAST_CAR=$_pc
}

# Every 30 s (and at start): the log sizes and the car's HUD and units.
every_30s() {
    publish_logs
    publish_car
}

log "core service started"
mkdir -p "$LOGS" 2>/dev/null
chmod 700 "$DATA_DIR" "$LOGS" 2>/dev/null
publish_build
[ -n "$(getprop "$EG_ADAS_LOG" 2>/dev/null)" ] || setprop "$EG_ADAS_LOG" 0 2>/dev/null
read_now
LAST_PASS=$NOW
every_30s
while true; do
    handle_request
    read_now
    if [ $((NOW - LAST_PASS)) -ge "$LOGS_EVERY_S" ]; then
        LAST_PASS=$NOW
        every_30s
    fi
    if [ -n "$CORE_PASSES" ]; then
        CORE_PASSES=$((CORE_PASSES - 1))
        [ "$CORE_PASSES" -le 0 ] && exit 0
    fi
    sleep "$POLL_S"
done
