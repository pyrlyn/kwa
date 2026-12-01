#!/bin/sh
# End-to-end check of WASI preview 1 with a real Rust program: testdata/wasi/guest.wasm, built from
# testdata/wasi/guest (see its Cargo.toml). The guest reads arguments, environment, standard input
# and files in a preopened directory, writes and renames files, tries to leave the sandbox and
# exits with a chosen status. Its output must match testdata/wasi/guest.expected, which was written
# by `wasmtime run`; with a second argument, the same run under that wasmtime is compared too.
#
# usage: scripts/wasi-guests.sh <path-to-kwa> [path-to-wasmtime]
#        scripts/wasi-guests.sh --build     rebuild guest.wasm (needs Rust and wasm32-wasip1)
set -eu

EXIT_OK=0
EXIT_USAGE=2
GUEST_EXIT=3

root=$(CDPATH='' cd -- "$(dirname -- "$0")/.." && pwd)
guest="$root/testdata/wasi/guest.wasm"
expected="$root/testdata/wasi/guest.expected"

if [ "${1:-}" = "--build" ]; then
    target="$root/testdata/wasi/guest/target"
    cargo build --manifest-path "$root/testdata/wasi/guest/Cargo.toml" --release --target wasm32-wasip1 \
        --target-dir "$target"
    cp "$target/wasm32-wasip1/release/kwa-wasi-guest.wasm" "$guest"
    exit "$EXIT_OK"
fi
if [ "$#" -lt 1 ] || [ "$#" -gt 2 ]; then
    echo "usage: $0 <path-to-kwa> [path-to-wasmtime] | --build" >&2
    exit "$EXIT_USAGE"
fi

work=$(mktemp -d)
trap 'rm -rf "$work"' EXIT
failures=0

# run <engine-name> <command...>: runs the guest with one fixed setup, leaves $work/<name>.{out,err,status}
run() {
    name=$1
    shift
    rm -rf "$work/$name.dir"
    mkdir -p "$work/$name.dir/data"
    printf 'one two\nthree\n' >"$work/$name.dir/data/input.txt"
    echo "not for the guest" >"$work/$name.dir/outside.txt"
    status=0
    echo "hi there" | "$@" >"$work/$name.out" 2>"$work/$name.err" || status=$?
    echo "$status" >"$work/$name.status"
    # The guest removes what it creates; anything left over is a bug.
    leftover=$(cd "$work/$name.dir/data" && ls)
    if [ "$leftover" != "input.txt" ]; then
        echo "FAIL: $name left files behind: $leftover" >&2
        failures=$((failures + 1))
    fi
}

run kwa "$1" run --dir "$work/kwa.dir/data::/data" --env GREETING=hello --env X=1 \
    "$guest" -- /data a b --exit "$GUEST_EXIT"
if [ "$(cat "$work/kwa.status")" -ne "$GUEST_EXIT" ]; then
    echo "FAIL: kwa exited with $(cat "$work/kwa.status"), expected $GUEST_EXIT" >&2
    sed 's/^/    /' "$work/kwa.err" >&2
    failures=$((failures + 1))
fi
diff -u "$expected" "$work/kwa.out" >&2 || failures=$((failures + 1))

# The same guest with an in-memory copy of the directory: nothing changes on disk.
run memdir "$1" run --memdir "$work/memdir.dir/data::/data" --env GREETING=hello --env X=1 \
    "$guest" -- /data a b --exit "$GUEST_EXIT"
diff -u "$expected" "$work/memdir.out" >&2 || failures=$((failures + 1))

if [ "$#" -eq 2 ]; then
    run wasmtime "$2" run --dir "$work/wasmtime.dir/data::/data" --env GREETING=hello --env X=1 \
        "$guest" /data a b --exit "$GUEST_EXIT"
    for stream in out err status; do
        if ! diff -u "$work/wasmtime.$stream" "$work/kwa.$stream" >&2; then
            echo "FAIL: std$stream differs from wasmtime" >&2
            failures=$((failures + 1))
        fi
    done
fi

if [ "$failures" -ne 0 ]; then
    echo "wasi-guests: $failures failure(s)" >&2
    exit 1
fi
echo "wasi-guests: ok"
