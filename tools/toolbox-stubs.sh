# Sourced by the off-car test suites and the mock head unit (tools/mock/install-test.sh).
#
#   make_toolbox <dir> [command ...]
#
# Puts stand-ins for the Android 4.4 toolbox commands the package scripts use in <dir> (all of
# them, or the commands named). Each takes the options the head unit's toolbox prints in its usage
# and fails as it does otherwise. Put nothing else on the scripts' PATH, so a script that calls
# grep, sed, awk, printf, cut, tail or sort fails here as it would on the car. With TOOLBOX_REFUSED
# set to a file, each call the head unit would refuse, or take differently from what the script
# means, is also added to it, so a test sees one even when the script throws its errors away.
#
#   mv <source...> <destination>   no options: "-f" is a source like any other, and fails
#                                  ("failed on '-f' - ..."); rename only, the first failure ends it;
#                                  with TOOLBOX_MOUNTS set (folders, each its own mount, separated
#                                  by spaces), a move from one mount to another fails ("Cross-device
#                                  link") and is refused, as on the unit
#   rm [-rR] [-f] <target>         options before the first target only; -f skips a missing target
#                                  and goes on after a failure (rc 1); without it the first failure
#                                  ends it (rc 255); no target is a usage error
#   cp [-R [-H|-L|-P]] [-f|-i] [-alNpv] src target    (and -r); anything else: usage, rc 1
#   ln [-s] <target> <name>        only "-s", only first: "-sf" is a target; an existing name fails
#   chmod [-R] <MODE> <FILE>       octal modes only ("Bad mode"); -R only first; rc 10
#   mkdir [-p] <target>            -p only first; another option is refused here (the unit would
#                                  make a folder of that name)
#   rmdir <directory>              no options: "-p" is a folder like any other, and fails
#   cat, date, sleep, touch, uptime: no options; ls: -l only
#
# The unit's rm warns about an option it doesn't know and goes on; here that is refused, so the
# call shows. All the stand-ins run in one file system: a move from /data to /system, which fails
# on the unit (rename only), is caught only with TOOLBOX_MOUNTS.
make_toolbox() {
    _tb_dir=$1
    shift
    [ $# -gt 0 ] || set -- cat chmod cp date ln ls mkdir mv rm rmdir sleep touch uptime
    mkdir -p "$_tb_dir"
    for _tb in "$@"; do
        _tb_host=$(_tb_host "$_tb") || { echo "make_toolbox: no host $_tb" >&2; return 1; }
        case "$_tb" in
            mv | rm | cp | ln | chmod | mkdir | rmdir)
                {
                    echo '#!/bin/sh'
                    echo "# Android 4.4 toolbox $_tb, as the head unit's (tools/toolbox-stubs.sh)."
                    echo "H=$_tb_host"
                    # shellcheck disable=SC2016 # written into the stand-in as it is
                    echo 'refuse() { [ -n "${TOOLBOX_REFUSED:-}" ] && [ -z "${_rf:-}" ] && _rf=1 && echo "'"$_tb"' $A" >> "$TOOLBOX_REFUSED"; return 0; }'
                    # shellcheck disable=SC2016
                    echo 'A=$*'
                    "_tb_$_tb"
                } > "$_tb_dir/$_tb"
                ;;
            *)
                case "$_tb" in
                    ls) _tb_ok='-l' ;;
                    *) _tb_ok='' ;;
                esac
                cat > "$_tb_dir/$_tb" << EOF
#!/bin/sh
# Android 4.4 toolbox $_tb: takes no options${_tb_ok:+ but $_tb_ok}.
for _a in "\$@"; do
    case "\$_a" in
        -*)
            case " $_tb_ok " in
                *" \$_a "*) ;;
                *)
                    [ -z "\${TOOLBOX_REFUSED:-}" ] || echo "$_tb \$*" >> "\$TOOLBOX_REFUSED"
                    echo "$_tb: \$_a: No such file or directory" >&2
                    exit 255
                    ;;
            esac
            ;;
    esac
done
exec $_tb_host "\$@"
EOF
                ;;
        esac
        chmod +x "$_tb_dir/$_tb"
    done
}

# _tb_host <name>: the host's own program, by path: `command -v` names mksh's builtin cat and
# sleep, and a stand-in that runs "cat" would run itself.
_tb_host() {
    _tb_old_ifs=$IFS
    IFS=:
    for _tb_d in /usr/bin /bin $PATH; do
        if [ -x "$_tb_d/$1" ]; then
            IFS=$_tb_old_ifs
            echo "$_tb_d/$1"
            return 0
        fi
    done
    IFS=$_tb_old_ifs
    return 1
}

# The stand-ins' bodies (after H=<host program>, refuse and A). They run only shell builtins and
# host programs by path, so a test that counts programs counts each call once. LC_ALL=C: the
# host's error text ends in strerror's words, which become the unit's message.
_tb_mv() {
    cat << 'EOF'
if [ $# -lt 2 ]; then
    refuse
    echo "USAGE: mv <source...> <destination>" >&2
    exit 255
fi
for _a in "$@"; do
    case "$_a" in -*) refuse; break ;; esac
done
# mnt <path>: the mount (the longest of TOOLBOX_MOUNTS, else /) the folder holding <path> is on;
# ? if that folder isn't there
mnt() {
    case "$1" in /*) _p=$1 ;; *) _p=$PWD/$1 ;; esac
    _p=${_p%/*}
    _p=$(cd "${_p:-/}" 2> /dev/null && pwd -P) || { echo "?"; return 0; }
    _b=/
    for _m in ${TOOLBOX_MOUNTS:-}; do
        case "$_p/" in "$_m"/*) [ ${#_m} -gt ${#_b} ] && _b=$_m ;; esac
    done
    echo "$_b"
}
for _d in "$@"; do :; done
_dir=0
[ -d "$_d" ] && _dir=1
while [ $# -gt 1 ]; do
    _s=$1
    shift
    _t=$_d
    if [ $_dir = 1 ]; then
        case "$_t" in */) ;; *) _t=$_t/ ;; esac
        _t=$_t${_s##*/}
    fi
    # rename(2) checks that both folders are on one mount before it looks for the name
    _ms=$(mnt "$_s") _mt=$(mnt "$_t")
    if [ "$_ms" != "?" ] && [ "$_mt" != "?" ] && [ "$_ms" != "$_mt" ]; then
        refuse
        echo "failed on '$_s' - Cross-device link" >&2
        exit 255
    fi
    if [ ! -e "$_s" ] && [ ! -L "$_s" ]; then
        echo "failed on '$_s' - No such file or directory" >&2
        exit 255
    fi
    _e=$(LC_ALL=C "$H" -f -T -- "$_s" "$_t" 2>&1) || {
        echo "failed on '$_s' - ${_e##*: }" >&2
        exit 255
    }
done
exit 0
EOF
}

_tb_rm() {
    cat << 'EOF'
usage() {
    echo "Usage: rm [-rR] [-f] <target>" >&2
    exit 255
}
[ $# -gt 0 ] || { refuse; usage; }
_f=0 _r=0
while [ $# -gt 0 ]; do
    case "$1" in
        --) shift; break ;;
        -) break ;;
        -*)
            _o=${1#-}
            while [ -n "$_o" ]; do
                _c=${_o%"${_o#?}"}
                _o=${_o#?}
                case "$_c" in
                    f) _f=1 ;;
                    r | R) _r=1 ;;
                    *) refuse; echo "rm: unknown option -- $_c" >&2; usage ;;
                esac
            done
            shift
            ;;
        *) break ;;
    esac
done
[ $# -gt 0 ] || { refuse; usage; }
_rc=0
for _t in "$@"; do
    case "$_t" in -*) refuse ;; esac
    if [ ! -e "$_t" ] && [ ! -L "$_t" ]; then
        [ $_f = 1 ] && continue
        echo "rm failed for $_t, No such file or directory" >&2
        exit 255
    fi
    if [ $_r = 0 ] && [ -d "$_t" ] && [ ! -L "$_t" ]; then
        _e="Is a directory"
    elif [ $_r = 1 ] && _e=$(LC_ALL=C "$H" -rf -- "$_t" 2>&1); then
        continue
    elif [ $_r = 0 ] && _e=$(LC_ALL=C "$H" -f -- "$_t" 2>&1); then
        continue
    fi
    echo "rm failed for $_t, ${_e##*: }" >&2
    [ $_f = 1 ] || exit 255
    _rc=1
done
exit $_rc
EOF
}

_tb_cp() {
    cat << 'EOF'
usage() {
    echo "usage: cp [-R [-H | -L | -P]] [-f | -i] [-alNpv] src target" >&2
    echo "       cp [-R [-H | -L | -P]] [-f | -i] [-alNpv] src1 ... srcN directory" >&2
    exit 1
}
_opts=""
while [ $# -gt 0 ]; do
    case "$1" in
        --) shift; break ;;
        -) break ;;
        -*)
            _o=${1#-}
            while [ -n "$_o" ]; do
                _c=${_o%"${_o#?}"}
                _o=${_o#?}
                case "$_c" in
                    # -N (file flags) means nothing here; -i asks only on a terminal
                    N | i) ;;
                    H | L | P | R | f | a | l | p | r | v) _opts="$_opts -$_c" ;;
                    *) refuse; echo "cp: unknown option -- $_c" >&2; usage ;;
                esac
            done
            shift
            ;;
        *) break ;;
    esac
done
[ $# -ge 2 ] || { refuse; usage; }
for _a in "$@"; do
    case "$_a" in -*) refuse; break ;; esac
done
# shellcheck disable=SC2086 # one word per option
exec "$H" $_opts -- "$@"
EOF
}

_tb_ln() {
    cat << 'EOF'
usage() {
    echo "ln [-s] <target> <name>" >&2
    exit 255
}
[ $# -gt 0 ] || { refuse; usage; }
_s=""
if [ "$1" = -s ]; then
    _s=-s
    shift
fi
[ $# -ge 2 ] || { refuse; usage; }
# anything after <name> is ignored, and an option anywhere else is a file name
[ $# = 2 ] || refuse
case "$1" in -*) refuse ;; esac
case "$2" in -*) refuse ;; esac
# shellcheck disable=SC2086 # -s or nothing
_e=$(LC_ALL=C "$H" $_s -T -- "$1" "$2" 2>&1) || {
    echo "link failed ${_e##*: }" >&2
    exit 255
}
exit 0
EOF
}

_tb_chmod() {
    cat << 'EOF'
usage() {
    echo "Usage: chmod [-R] <MODE> <FILE>" >&2
    exit 10
}
[ $# -ge 2 ] || { refuse; usage; }
_R=""
if [ "$1" = -R ]; then
    _R=-R
    shift
    [ $# -ge 2 ] || { refuse; usage; }
fi
case "$1" in
    '' | *[!0-7]*) refuse; echo "Bad mode" >&2; exit 10 ;;
esac
_m=$1
shift
for _f in "$@"; do
    case "$_f" in -*) refuse ;; esac
    # shellcheck disable=SC2086 # -R or nothing
    _e=$(LC_ALL=C "$H" $_R -- "$_m" "$_f" 2>&1) || {
        echo "Unable to chmod $_f: ${_e##*: }" >&2
        exit 10
    }
done
exit 0
EOF
}

_tb_mkdir() {
    cat << 'EOF'
usage() {
    echo "mkdir [-p] <target>" >&2
    exit 255
}
[ $# -gt 0 ] || { refuse; usage; }
_p=""
if [ "$1" = -p ]; then
    _p=-p
    shift
    [ $# -gt 0 ] || { refuse; usage; }
fi
for _d in "$@"; do
    case "$_d" in -*) refuse; usage ;; esac
    # shellcheck disable=SC2086 # -p or nothing
    _e=$(LC_ALL=C "$H" $_p -- "$_d" 2>&1) || {
        echo "mkdir failed for $_d, ${_e##*: }" >&2
        exit 255
    }
done
exit 0
EOF
}

_tb_rmdir() {
    cat << 'EOF'
[ $# -gt 0 ] || { refuse; echo "rmdir <directory>" >&2; exit 255; }
for _d in "$@"; do
    case "$_d" in -*) refuse ;; esac
    _e=$(LC_ALL=C "$H" -- "$_d" 2>&1) || {
        echo "rmdir failed for $_d, ${_e##*: }" >&2
        exit 255
    }
done
exit 0
EOF
}

#   make_tripwires <dir> [command ...]
#
# Puts stand-ins in <dir> for common programs the head unit doesn't have (no busybox, no toybox),
# or only the commands named: each says "not found" and fails, as on the car, and with
# TOOLBOX_REFUSED set to a file adds its call to it, so a test sees it even when the script throws
# its errors away. For the scripts' PATH only (a run under `env PATH=...`): the harness's own grep
# and sed would find them too. After perf_instrument, so they aren't counted as programs. A
# script's `command -v sed` finds a tripwire; and printf is a program in mksh but a builtin in
# bash and dash, where no tripwire sees it.
make_tripwires() {
    _tw_dir=$1
    shift
    [ $# -gt 0 ] || set -- awk basename cut dirname expr find grep head md5sum od printf readlink \
        sed seq sha1sum sha256sum sort stat tail tee timeout tr uniq wc xargs
    mkdir -p "$_tw_dir"
    for _tw in "$@"; do
        # A test double of the same name stays.
        [ -e "$_tw_dir/$_tw" ] && continue
        cat > "$_tw_dir/$_tw" << EOF2
#!/bin/sh
# Not on the head unit: fails as there.
[ -z "\${TOOLBOX_REFUSED:-}" ] || echo "$_tw \$*" >> "\$TOOLBOX_REFUSED"
echo "$_tw: not found" >&2
exit 127
EOF2
        chmod +x "$_tw_dir/$_tw"
    done
}
