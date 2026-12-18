#!/system/bin/sh
# The scrub for logs the core saves (the system and kernel logs saved with a mark): hardware and
# network addresses keep only their last part, network names become <ssid>, and lines about keys,
# passwords and location are left out. Sourced (scrub reads stdin, writes stdout), or run as
# `scrub.sh scrub` for a test. mksh and toolbox only.

H='[0-9A-Fa-f]'
MAC="$H$H:$H$H:$H$H:$H$H:$H$H:$H$H"
D='[0-9]'

# mksh's echo expands backslashes; print -r writes the line as it is.
if [ -n "${KSH_VERSION:-}" ]; then
    out() { print -r -- "$1"; }
else
    out() { echo "$1"; }
fi

mask_mac() {
    _r=$l; _o=
    while :; do
        case $_r in *$MAC*) ;; *) break ;; esac
        _p=${_r%%$MAC*}
        _r=${_r#"$_p"}
        _r=${_r#$H$H:$H$H:$H$H:$H$H:$H$H:}
        _o=$_o$_p'**:**:**:**:**:'${_r%"${_r#??}"}
        _r=${_r#??}
    done
    l=$_o$_r
}

# A dotted quad keeps its last number: the first three become "*".
mask_ip() {
    _r=$l; _o=
    while :; do
        case $_r in *$D.$D*) ;; *) break ;; esac
        _p=${_r%%$D.$D*}
        _t=${_r#"$_p"}
        case $_p in *$D) _t=${_p#"${_p%?}"}$_t; _p=${_p%?} ;; esac
        case $_p in *$D) _t=${_p#"${_p%?}"}$_t; _p=${_p%?} ;; esac
        _a=$_t; _n=0
        while [ $_n -lt 3 ]; do
            case $_a in
                $D.*) _a=${_a#?.} ;;
                $D$D.*) _a=${_a#??.} ;;
                $D$D$D.*) _a=${_a#???.} ;;
                *) break ;;
            esac
            _n=$((_n + 1))
        done
        case $_a in $D*) ;; *) _n=0 ;; esac
        if [ $_n = 3 ]; then
            _o=$_o$_p'*.*.*.'
            _r=$_a
        else
            _o=$_o$_p${_t%"${_t#?}"}
            _r=${_t#?}
        fi
    done
    l=$_o$_r
}

# On a line that mentions an SSID, quoted text becomes <ssid>, and so does an unquoted value after
# "ssid=", "SSID:" or "SSID=", to the end of the line. A BSSID is an address, left to mask_mac.
mask_ssid() {
    _r=$l; _o=
    while :; do
        case $_r in *[\"\']*) ;; *) break ;; esac
        _p=${_r%%[\"\']*}
        _r=${_r#"$_p"}
        _q=${_r%"${_r#?}"}
        _r=${_r#?}
        case $_r in
            *"$_q"*) _o=$_o$_p$_q'<ssid>'$_q; _r=${_r#*"$_q"} ;;
            *) _o=$_o$_p$_q'<ssid>'; _r= ;;
        esac
    done
    _r=$_o$_r; _o=
    while :; do
        case $_r in *[Ss][Ss][Ii][Dd][=:]*) ;; *) break ;; esac
        _p=${_r%%[Ss][Ss][Ii][Dd][=:]*}
        _r=${_r#"$_p"}
        _o=$_o$_p${_r%"${_r#?????}"}
        _r=${_r#?????}
        case $_p in *[Bb]) continue ;; esac
        case $_r in " "*) _o="$_o "; _r=${_r# } ;; esac
        case $_r in
            ''|[\"\']*|'<ssid>'*) ;;
            *) _o=$_o'<ssid>'; _r= ;;
        esac
    done
    l=$_o$_r
}

# Lines about keys and passwords, and about location, are left out; the rest have their addresses
# and network names masked.
scrub() {
    while IFS= read -r l || [ -n "$l" ]; do
        case $l in
            *[Pp][Aa][Ss][Ss][Pp][Hh][Rr][Aa][Ss][Ee]*|*[Pp][Ss][Kk]*|*[Pp][Aa][Ss][Ss][Ww][Oo][Rr][Dd]*|\
            *[Pp][Rr][Ee][Ss][Hh][Aa][Rr][Ee][Dd][Kk][Ee][Yy]*|*[Ww][Ee][Pp][Kk][Ee][Yy]*|\
            *Location*|*GPS*|*Gps*|*gps*|*NMEA*|*[Ll]atitude*|*[Ll]ongitude*|*[Ll]at=*|*[Ll]on=*|\
            *'$'G[A-Z][A-Z][A-Z][A-Z],*)
                l=; continue ;;
        esac
        case $l in *[Ss][Ss][Ii][Dd]*) mask_ssid ;; esac
        case $l in *$MAC*) mask_mac ;; esac
        case $l in *$D.$D*.$D*.$D*) mask_ip ;; esac
        out "$l"
        l=
    done
}

if [ "${1:-}" = scrub ]; then
    scrub
    exit 0
fi
