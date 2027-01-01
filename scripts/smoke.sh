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

run run-fac "$EXIT_OK" run "$root/testdata/run.wasm" fac 20
expect_in run-fac out "2432902008176640000"
expect_empty run-fac err

# Multi-value results, one per line, in order.
run run-swap "$EXIT_OK" run "$root/testdata/run.wasm" swap 1.5 2.5
printf '2.5\n1.5\n' | diff -u - "$work/run-swap.out" >&2 || fail "run-swap: output differs"

# The data segment wrote "kwa" at address 0.
run run-byte "$EXIT_OK" run "$root/testdata/run.wasm" byte 1
expect_in run-byte out "119"

run run-trap "$EXIT_FAILURE" run "$root/testdata/run.wasm" div 7 0
expect_in run-trap err "trap: integer divide by zero"
expect_empty run-trap out

run run-out-of-bounds "$EXIT_FAILURE" run "$root/testdata/run.wasm" byte 65536
expect_in run-out-of-bounds err "trap: out of bounds memory access"

run run-exhaustion "$EXIT_FAILURE" run "$root/testdata/run.wasm" fac 1000000
expect_in run-exhaustion err "trap: call stack exhausted"

# Exceptions (docs/execution.md#exceptions): one the module catches, and one that nobody does.
run run-caught "$EXIT_OK" run "$root/testdata/exceptions.wasm" outer -4
expect_in run-caught out "-3"
run run-uncaught "$EXIT_FAILURE" run "$root/testdata/exceptions.wasm" double -4
expect_in run-uncaught err "uncaught exception: -4"
expect_empty run-uncaught out

# `run` provides only the WASI imports.
run run-unlinkable "$EXIT_FAILURE" run "$root/testdata/exports.wasm" add 1 2
expect_in run-unlinkable err "cannot link: unknown import: env.log"

run run-bad-argument "$EXIT_USAGE" run "$root/testdata/run.wasm" fac x
expect_in run-bad-argument err "is not a i64"

# The benchmark fixture of docs/execution.md#speed, with small inputs: fused compare-and-branch,
# calls and the counting loop of the register code.
run bench-fib "$EXIT_OK" run "$root/testdata/bench.wasm" fib 20
expect_in bench-fib out "6765"
run bench-loop "$EXIT_OK" run "$root/testdata/bench.wasm" loop 1000
expect_in bench-loop out "500500"

# Limits (decision 0005): gas runs out in a long loop and suffices for a short call; a memory
# capped below one page keeps its first bytes and traps past the cap.
run gas-out "$EXIT_FAILURE" run --gas 100000 "$root/testdata/bench.wasm" loop 1000000
expect_in gas-out err "trap: out of gas"
run gas-enough "$EXIT_OK" run --gas 100000000 "$root/testdata/bench.wasm" fib 20
expect_in gas-enough out "6765"
run memory-capped "$EXIT_OK" run --max-memory 100 "$root/testdata/run.wasm" byte 1
expect_in memory-capped out "119"
run memory-past-cap "$EXIT_FAILURE" run --max-memory 100 "$root/testdata/run.wasm" byte 100
expect_in memory-past-cap err "trap: out of bounds memory access"

# A WASI command: _start runs, the status comes from proc_exit (here argc, the program included).
HELLO_ARGC=3
run wasi-hello "$HELLO_ARGC" run "$root/testdata/wasi/hello.wasm" -- a b
printf 'hello, wasi\n' | diff -u - "$work/wasi-hello.out" >&2 || fail "wasi-hello: output differs"
expect_empty wasi-hello err

# A host directory: the guest copies in.txt to standard output and to copy.txt.
mkdir "$work/dir"
echo "smoke text" >"$work/dir/in.txt"
run wasi-dir "$EXIT_OK" run --dir "$work/dir::/data" "$root/testdata/wasi/copy.wasm"
expect_in wasi-dir out "smoke text"
cmp -s "$work/dir/in.txt" "$work/dir/copy.txt" || fail "wasi-dir: copy.txt differs from in.txt"

# The same in memory: the copy stays inside kwa.
rm "$work/dir/copy.txt"
run wasi-memdir "$EXIT_OK" run --memdir "$work/dir::/data" "$root/testdata/wasi/copy.wasm"
expect_in wasi-memdir out "smoke text"
[ ! -e "$work/dir/copy.txt" ] || fail "wasi-memdir: the guest wrote to the host directory"

run wasi-no-start "$EXIT_FAILURE" run "$root/testdata/run.wasm"
expect_in wasi-no-start err "_start"

run wasi-bad-env "$EXIT_USAGE" run --env NOVALUE "$root/testdata/wasi/hello.wasm"
expect_in wasi-bad-env err "KEY=VALUE"

# Ahead-of-time compilation (docs/aot.md), which needs clang: compile the fixture of `kwa run`
# (its multi-value function stays in the interpreter), run the native code, and check that traps,
# the memory cap, a module passed as an artifact and gas are reported.
run aot-compile "$EXIT_OK" compile "$root/testdata/run.wasm" -o "$work/run.cwasm"
expect_in aot-compile out "3 of 4 functions compiled to native code"
expect_in aot-compile out "func 2: interpreter: more than one result"
run aot-fac "$EXIT_OK" run --allow-precompiled "$work/run.cwasm" fac 20
expect_in aot-fac out "2432902008176640000"
run aot-swap "$EXIT_OK" run --allow-precompiled "$work/run.cwasm" swap 1.5 2.5
printf '2.5\n1.5\n' | diff -u - "$work/aot-swap.out" >&2 || fail "aot-swap: output differs"
run aot-trap "$EXIT_FAILURE" run --allow-precompiled "$work/run.cwasm" div 7 0
expect_in aot-trap err "trap: integer divide by zero"
run aot-past-cap "$EXIT_FAILURE" run --allow-precompiled --max-memory 100 "$work/run.cwasm" byte 100
expect_in aot-past-cap err "trap: out of bounds memory access"
run aot-exhaustion "$EXIT_FAILURE" run --allow-precompiled "$work/run.cwasm" fac 1000000
expect_in aot-exhaustion err "trap: call stack exhausted"
run aot-not-an-artifact "$EXIT_FAILURE" run --allow-precompiled "$root/testdata/run.wasm" fac 1
expect_in aot-not-an-artifact err "malformed artifact"
run aot-gas "$EXIT_USAGE" run --allow-precompiled --gas 100 "$work/run.cwasm" fac 1
expect_in aot-gas err "native code does not meter gas"

# Functions with exception instructions stay in the interpreter, also between native frames.
run aot-exceptions-compile "$EXIT_OK" compile "$root/testdata/exceptions.wasm" -o "$work/exceptions.cwasm"
expect_in aot-exceptions-compile out "2 of 4 functions compiled to native code"
expect_in aot-exceptions-compile out "func 0: interpreter: exception instructions"
run aot-caught "$EXIT_OK" run --allow-precompiled "$work/exceptions.cwasm" outer -4
expect_in aot-caught out "-3"
run aot-uncaught "$EXIT_FAILURE" run --allow-precompiled "$work/exceptions.cwasm" double -4
expect_in aot-uncaught err "uncaught exception: -4"

# WASI commands as native code: the imports go through the callbacks, proc_exit crosses native frames.
run aot-wasi-compile "$EXIT_OK" compile "$root/testdata/wasi/hello.wasm" -o "$work/hello.cwasm"
run aot-wasi-hello "$HELLO_ARGC" run --allow-precompiled "$work/hello.cwasm" -- a b
printf 'hello, wasi\n' | diff -u - "$work/aot-wasi-hello.out" >&2 || fail "aot-wasi-hello: output differs"
run aot-wasi-copy-compile "$EXIT_OK" compile "$root/testdata/wasi/copy.wasm" -o "$work/copy.cwasm"
run aot-wasi-memdir "$EXIT_OK" run --allow-precompiled --memdir "$work/dir::/data" "$work/copy.cwasm"
expect_in aot-wasi-memdir out "smoke text"

if [ "$failures" -ne 0 ]; then
    echo "smoke: $failures check(s) failed" >&2
    exit "$EXIT_FAILURE"
fi
echo "smoke: ok"
