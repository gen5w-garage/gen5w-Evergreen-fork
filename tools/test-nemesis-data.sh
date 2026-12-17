#!/bin/sh
# Every NEMESIS.data in the repo must load in NEMESIS: its manager keeps os= and models= in
# 256-byte fields and refuses a package whose value is 256 characters or longer
# ("os is too long"), so the package wouldn't install at all.
# Also unit-tests tools/check-descriptor.py at the 255/256-byte boundary.
#   sh tools/test-nemesis-data.sh
cd "$(dirname "$0")/.." || exit 1
fail=0
for f in $(git ls-files '*NEMESIS.data'); do
    for key in os models; do
        v=$(sed -n "s/^$key=//p" "$f" | head -n 1)
        v=${v#\"}; v=${v%\"}
        if [ ${#v} -ge 256 ]; then
            echo "FAIL  $f: $key is ${#v} characters (NEMESIS's limit is 255)"
            fail=1
        else
            echo "ok    $f: $key ${#v} characters"
        fi
    done
done

# Unit-test tools/check-descriptor.py itself (255 bytes passes; 256 bytes fails for os= and models=).
T=$(mktemp -d)
trap 'rm -rf "$T"' EXIT
: > "$T/cars"
write_desc() {
    cat > "$T/NEMESIS.data" << EOF
[nemesis]
version=1.1
id=test.pkg
name=Test
type=application
package-version=1.0
short-desc="Short"
detailed-desc="Detailed"
os="$1"
models="$2"
EOF
}
if python3 tools/check-descriptor.py >/dev/null 2>&1; then
    echo "ok    check-descriptor.py passes on repo NEMESIS.data"
else
    echo "FAIL  check-descriptor.py failed on repo NEMESIS.data"
    fail=1
fi
_ok255=$(python3 -c 'print("A"*255)')
_bad256=$(python3 -c 'print("A"*256)')
write_desc "$_ok255" "any"
if python3 tools/check-descriptor.py "$T/NEMESIS.data" "$T/cars" >/dev/null 2>&1; then
    echo "ok    check-descriptor.py accepts 255-byte os="
else
    echo "FAIL  check-descriptor.py rejected 255-byte os="
    fail=1
fi
write_desc "$_bad256" "any"
if ! python3 tools/check-descriptor.py "$T/NEMESIS.data" "$T/cars" >/dev/null 2>&1; then
    echo "ok    check-descriptor.py rejects 256-byte os="
else
    echo "FAIL  check-descriptor.py accepted 256-byte os="
    fail=1
fi
write_desc "any" "$_ok255"
if python3 tools/check-descriptor.py "$T/NEMESIS.data" "$T/cars" >/dev/null 2>&1; then
    echo "ok    check-descriptor.py accepts 255-byte models="
else
    echo "FAIL  check-descriptor.py rejected 255-byte models="
    fail=1
fi
write_desc "any" "$_bad256"
if ! python3 tools/check-descriptor.py "$T/NEMESIS.data" "$T/cars" >/dev/null 2>&1; then
    echo "ok    check-descriptor.py rejects 256-byte models="
else
    echo "FAIL  check-descriptor.py accepted 256-byte models="
    fail=1
fi
exit $fail
