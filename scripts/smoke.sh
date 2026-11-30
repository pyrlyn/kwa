#!/bin/sh
# End-to-end check of a built `kwa` executable: the unit tests never run the linked binary,
# so a broken entry point or file reader would otherwise go unnoticed.
#
# usage: scripts/smoke.sh <path-to-kwa>
set -eu

EXIT_OK=0
EXIT_FAILURE=1
EXIT_USAGE=2

if [ "$#" -ne 1 ]; then
    echo "usage: $0 <path-to-kwa>" >&2
    exit "$EXIT_USAGE"
fi

kwa=$1
root=$(CDPATH='' cd -- "$(dirname -- "$0")/.." && pwd)
work=$(mktemp -d)
trap 'rm -rf "$work"' EXIT

failures=0

fail() {
    echo "FAIL: $1" >&2
    failures=$((failures + 1))
}

# run <name> <expected exit status> <arguments...>; leaves the streams in $work/<name>.{out,err}
run() {
    name=$1
    expected=$2
    shift 2
    status=0
    "$kwa" "$@" >"$work/$name.out" 2>"$work/$name.err" || status=$?
    if [ "$status" -ne "$expected" ]; then
        fail "$name: exit status $status, expected $expected"
        sed 's/^/    /' "$work/$name.err" >&2
    fi
}

# expect_in <name> <stream: out|err> <text>
expect_in() {
    grep -qF -- "$3" "$work/$1.$2" || fail "$1: std$2 does not contain: $3"
}

# expect_empty <name> <stream: out|err>
expect_empty() {
    [ ! -s "$work/$1.$2" ] || fail "$1: std$2 is not empty"
}

run inspect "$EXIT_OK" inspect "$root/testdata/exports.wasm"
diff -u "$root/testdata/exports.inspect.txt" "$work/inspect.out" >&2 || fail "inspect: output differs from the fixture"
expect_empty inspect err

run help "$EXIT_OK" help
expect_in help out "usage: kwa"
expect_empty help err

run no-arguments "$EXIT_USAGE"
expect_in no-arguments err "usage: kwa"
expect_empty no-arguments out

run missing-file "$EXIT_FAILURE" inspect "$work/does-not-exist.wasm"
expect_in missing-file err "cannot open"
expect_empty missing-file out

# The text source of the fixture: a readable file that is not a binary module.
run not-a-module "$EXIT_FAILURE" inspect "$root/testdata/exports.wat"
expect_in not-a-module err "malformed module: magic header not detected"
expect_empty not-a-module out

# Cut inside a section, so the declared section size no longer fits.
TRUNCATED_BYTES=100
head -c "$TRUNCATED_BYTES" "$root/testdata/exports.wasm" >"$work/truncated.wasm"
run truncated "$EXIT_FAILURE" inspect "$work/truncated.wasm"
expect_in truncated err "malformed module: unexpected end"
expect_empty truncated out

run validate "$EXIT_OK" validate "$root/testdata/exports.wasm"
expect_in validate out "testdata/exports.wasm: valid"
expect_empty validate err

run validate-invalid "$EXIT_FAILURE" validate "$root/testdata/invalid.wasm"
expect_in validate-invalid err "invalid module: function 0"
expect_empty validate-invalid out

# One bad file fails the run and the good ones are still reported.
run validate-mixed "$EXIT_FAILURE" validate "$root/testdata/exports.wat" "$root/testdata/exports.wasm"
expect_in validate-mixed err "malformed module: magic header not detected"
expect_in validate-mixed out "testdata/exports.wasm: valid"

if [ "$failures" -ne 0 ]; then
    echo "smoke: $failures check(s) failed" >&2
    exit "$EXIT_FAILURE"
fi
echo "smoke: ok"
