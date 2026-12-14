#!/system/bin/sh
# Evergreen service wireless.carplay.aa/hotspot-firewall: lets wireless CarPlay
# through the stock firewall on cars that have one.
#
# Some cars (the US Ioniq 6) run a whitelist firewall (init service iptrules, about
# 6 s after power-on): policy DROP, and WLIST_IN sends each interface to its own
# chain. The hotspot (wlan0) only gets DNS, DHCP and Bonjour; the CarPlay ports are
# open only on ncm0 (wired CarPlay). So an iPhone finds the car over the hotspot,
# then its connection is dropped; an Android phone gets the hotspot's details over
# Bluetooth, joins, and its connection to the head unit is dropped the same way.
#
# On such a car (chain WLIST_IN present) this puts its own chain EVG_HOTSPOT first in
# INPUT, for packets coming in on wlan0 from the hotspot's own addresses only
# (192.168.0.0/24, and link-local fe80::/10 for IPv6, which iPhones use for CarPlay),
# accepting the same ports the stock firewall opens for wired CarPlay (either way,
# as the stock rules do, but TCP from one of those source ports only when it isn't a
# new connection), the port wireless Android Auto's phone connects to, replies to
# connections the head unit itself opened (as the stock rules accept them on the wired
# link), and, for IPv6, ICMPv6 (neighbour discovery). Nothing else
# changes. The rules live in memory only: they are gone after a restart, and the
# stock firewall can load or reload after this starts, so they are checked every
# POLL_S seconds and put back when missing. Uninstall (scripts/preun.sh) takes them
# out with "hotspot-firewall.sh remove". On cars without the whitelist it does nothing:
# it looks for it every POLL_S seconds for the first SETTLE_S seconds after it starts
# (power-on, or a restart of the service while the stock firewall may be reloading),
# then every IDLE_S seconds, in case it loads later; each look is one iptables and
# one ip6tables. Once a whitelist has been seen it keeps to POLL_S, even through a pass
# that misses it while the stock firewall reloads.
# The jump goes in only over a whole chain: a rule iptables refuses (it can, while another
# program changes the table) is tried once more at once, and if it is still refused the chain
# comes out again and the next pass builds it anew. After PARTIAL_AFTER such passes in a row the
# jump goes in over the rules iptables took, so an iptables that refuses one rule for good still
# opens the other ports; the missing ones are then put in on the next pass and every IDLE_S
# seconds after, without taking the chain out.
# Output goes to NEMESIS's service log: nemesis log service wireless.carplay.aa/hotspot-firewall
# FW_PASSES=N stops after N passes (host sandbox test; unset = forever).

export PATH=/data/nemesis/bin:/sbin:/vendor/bin:/system/sbin:/system/bin:/system/xbin

POLL_S=${FW_POLL_S:-10}
SETTLE_S=${FW_SETTLE_S:-180}
IDLE_S=${FW_IDLE_S:-300}
PARTIAL_AFTER=3
CHAIN=EVG_HOTSPOT
# CarPlay: the ports the stock firewall opens for wired CarPlay. Android Auto: 40515,
# the port GPM tells the phone to connect to (WirelessExplorer, WifiData.setPort).
# 7000 stays last: present() checks the chain's last rule, and its TCP reply rule.
PORTS="40515 5000:5001 5020 6000:6003 6011 6020 6030 7000"

log() {
    echo "$(date) $1"
}

# ipt <4|6> args...: iptables or ip6tables, quiet
ipt() {
    local _v=$1; shift
    if [ "$_v" = 6 ]; then ip6tables "$@" >/dev/null 2>&1; else iptables "$@" >/dev/null 2>&1; fi
}

src() {
    if [ "$1" = 6 ]; then echo fe80::/10; else echo 192.168.0.0/24; fi
}

# whitelist <4|6>: the stock whitelist firewall is loaded (and so the tool is there)
whitelist() {
    ipt "$1" -S WLIST_IN
}

# jumped <4|6>: our jump is in INPUT
jumped() {
    ipt "$1" -C INPUT -i wlan0 -s "$(src "$1")" -j $CHAIN
}

# present <4|6>: our jump, the last TCP reply rule and the last rule of our chain are in place
# (an iptables that refused ! --syn would leave the TCP reply rules out, and that shows here)
present() {
    jumped "$1" || return 1
    ipt "$1" -C $CHAIN -p tcp -m tcp --sport 7000 ! --syn -j ACCEPT || return 1
    ipt "$1" -C $CHAIN -p udp -m udp --sport 7000 -j ACCEPT
}

# replied <4|6>: the rule for replies to the head unit's own connections is in our chain
replied() {
    ipt "$1" -C $CHAIN -m state --state ESTABLISHED,RELATED -j ACCEPT
}

# drop <4|6>: take our jump(s) and chain out
drop() {
    local _n=0
    while ipt "$1" -D INPUT -i wlan0 -s "$(src "$1")" -j $CHAIN; do
        _n=$((_n + 1)); [ "$_n" -ge 20 ] && break
    done
    ipt "$1" -F $CHAIN
    ipt "$1" -X $CHAIN
}

# add <4|6> rule...: the rule appended to our chain, tried once more if refused
add() {
    local _v=$1; shift
    ipt "$_v" -A $CHAIN "$@" || ipt "$_v" -A $CHAIN "$@"
}

# has <4|6> rule...: the rule is in our chain, or goes in now
has() {
    local _v=$1; shift
    ipt "$_v" -C $CHAIN "$@" || add "$_v" "$@"
}

# fill <4|6> [new]: every rule of our chain put in (new: an empty chain, so no look first);
# 1 if one is still missing
fill() {
    local _v=$1 _put=has _p _x _y _bad=""
    [ "$2" = new ] && _put=add
    if [ "$_v" = 6 ]; then $_put 6 -p icmpv6 -j ACCEPT || _bad=1; fi
    # replies to connections the head unit itself opened: a phone's reset from a port that
    # isn't in the list would otherwise be dropped, and the unit would wait out its timeout.
    # An iptables without the state match leaves this rule out (replied() says so); the
    # ports below don't depend on it.
    $_put "$_v" -m state --state ESTABLISHED,RELATED -j ACCEPT
    for _x in dport sport; do
        for _p in tcp udp; do
            for _y in $PORTS; do
                if [ "$_x" = sport ] && [ "$_p" = tcp ]; then
                    # replies only: a new connection from one of these source ports would
                    # otherwise reach every port on the head unit
                    $_put "$_v" -p tcp -m tcp --sport "$_y" ! --syn -j ACCEPT || _bad=1
                else
                    $_put "$_v" -p $_p -m $_p --$_x "$_y" -j ACCEPT || _bad=1
                fi
            done
        done
    done
    [ -z "$_bad" ]
}

# apply <4|6> [partial]: our chain, filled first, then the jump to it. A rule refused (twice) on
# the way fails it (1): without partial the chain comes out again, so no jump is left over a
# chain with a port missing; with partial the jump goes in over the rules that were taken.
apply() {
    local _v=$1 _part=$2 _ok=1
    drop "$_v"
    ipt "$_v" -N $CHAIN || return 1
    fill "$_v" new || _ok=""
    if [ -z "$_ok" ] && [ -z "$_part" ]; then
        drop "$_v"
        return 1
    fi
    ipt "$_v" -I INPUT 1 -i wlan0 -s "$(src "$_v")" -j $CHAIN || return 1
    [ -n "$_ok" ]
}

if [ "$1" = remove ]; then
    for v in 4 6; do drop $v; done
    exit 0
fi

log "hotspot-firewall started"
STATE4=""; STATE6=""
FAILS4=0; FAILS6=0; SAID4=""; SAID6=""
# the passes between two fills of a partial chain: IDLE_S / POLL_S (30), whatever the settings
FILL_EVERY=30
case "$POLL_S/$IDLE_S" in
    */|/*|*[!0-9/]*) ;;
    *) [ "$POLL_S" -ge 1 ] && FILL_EVERY=$((IDLE_S / POLL_S)) ;;
esac
[ "$FILL_EVERY" -ge 1 ] || FILL_EVERY=1
seen=""
started=0
read -r started _ < /proc/uptime 2>/dev/null || true
started=${started%%.*}
while true; do
    for v in 4 6; do
        if whitelist $v; then
            seen=1
            if [ "$v" = 4 ]; then n=$FAILS4 said=$SAID4; else n=$FAILS6 said=$SAID6; fi
            if [ "$n" -gt "$PARTIAL_AFTER" ] && jumped $v; then
                # the jump over the rules iptables took: the rest put in on the next pass and
                # every IDLE_S after, the chain and the jump left as they are
                if [ $(((n - PARTIAL_AFTER - 1) % FILL_EVERY)) = 0 ] && fill $v; then
                    n=0; said=""
                    log "IPv$v: the rest of the hotspot rules are in now"
                else
                    n=$((n + 1))
                fi
            elif ! present $v; then
                part=""
                [ "$n" -ge "$PARTIAL_AFTER" ] && part=1
                if apply $v $part && present $v; then
                    n=0; said=""
                    log "IPv$v: stock whitelist firewall found, CarPlay ports opened on the hotspot"
                    replied $v || log "IPv$v: this iptables has no state match: replies to the head unit's own connections stay closed"
                else
                    n=$((n + 1))
                    if [ -z "$part" ]; then
                        log "IPv$v: could not put the hotspot rules in (will try again)"
                    elif jumped $v; then
                        [ "$said" = 1 ] || log "IPv$v: iptables refused hotspot rules $PARTIAL_AFTER passes in a row: the ones it took are in, so some ports may stay closed (the rest tried again)"
                        said=1
                    elif [ -z "$said" ]; then
                        said=0
                        log "IPv$v: iptables refused hotspot rules $PARTIAL_AFTER passes in a row, and the jump to them: none in (will try again)"
                    fi
                fi
            fi
            if [ "$v" = 4 ]; then FAILS4=$n SAID4=$said; else FAILS6=$n SAID6=$said; fi
            s=on
        else
            s=off
        fi
        if [ "$v" = 4 ]; then
            [ "$s" = off ] && [ "$STATE4" != off ] && log "IPv4: no stock whitelist firewall: nothing to do"
            STATE4=$s
        else
            [ "$s" = off ] && [ "$STATE6" != off ] && log "IPv6: no stock whitelist firewall: nothing to do"
            STATE6=$s
        fi
    done
    if [ -n "$FW_PASSES" ]; then
        FW_PASSES=$((FW_PASSES - 1))
        [ "$FW_PASSES" -le 0 ] && exit 0
    fi
    if [ -n "$seen" ]; then
        sleep "$POLL_S"
    else
        up=0
        read -r up _ < /proc/uptime 2>/dev/null || true
        up=${up%%.*}
        if [ $((${up:-0} - ${started:-0})) -lt "$SETTLE_S" ]; then sleep "$POLL_S"; else sleep "$IDLE_S"; fi
    fi
done
