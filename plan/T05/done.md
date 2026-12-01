# T05. Done

Pull request: https://github.com/pyrlyn/kwa/pull/9

## What was done

- `runtime/src/commonMain/kotlin/kwa/wasi/`: all 46 `wasi_snapshot_preview1` functions (the list is
  in `docs/wasi.md`), the descriptor table with rights, guest memory access with bounds checks, the
  sandbox (`resolvePath`), `MemoryFileSystem`, and the in-memory clock, random source and streams.
- `runtime/src/nativeMain/kotlin/kwa/wasi/`: `HostFileSystem` (POSIX, `O_NOFOLLOW`, positioned I/O),
  host clock, `/dev/urandom`, standard streams; `macosMain`/`linuxMain` for the calls the Linux
  bindings lack.
- Engine: `HostExit`, which a host function throws to stop the guest without a trap.
- CLI: `kwa run [--gas] [--max-memory] [--dir HOST[::GUEST]] [--memdir [HOST::]GUEST] [--env K=V]
  file.wasm [-- args]` runs `_start`; the export form still works and may use WASI.
- Tests: 75 new unit tests (`kwa.wasi.*`, `HostExitTest`, `WasiRunTest`); WAT guests in the smoke
  test; a Rust guest (`testdata/wasi/guest`) with `scripts/wasi-guests.sh`; the official
  wasi-testsuite as the submodule `third_party/wasi-testsuite` with `scripts/wasi.py`; CI steps for
  both, against Wasmtime 50.0.1.
- Three bugs found by the official tests and fixed, each covered by a unit test: `path_link` with a
  trailing slash returned the wrong errno, `path_symlink` accepted absolute targets, and on Linux
  symbolic-link times lost their nanoseconds (`lutimes`; now `utimensat` through `syscall`, found by
  CI's `rust/symlink_filestat`).
- Sandbox escapes return `perm` instead of `notcapable`, found by comparing the Rust guest with
  Wasmtime (decision 0006).
- Docs: `docs/wasi.md`, `docs/usage.md`, `docs/execution.md`, the README status,
  `docs/decisions/0006-wasi-preview1.md`, `roadmap.md`.

## How it was checked

- `./gradlew check`: 263 runtime and 38 CLI unit tests pass on macOS arm64.
- `scripts/smoke.sh`: ok, with five new WASI checks.
- `scripts/spec.py`: 0 failures (unchanged).
- `scripts/wasi.py --reference wasmtime`: 72 passed, 0 failed, 0 skipped, 0 differences.
- `scripts/wasi-guests.sh <kwa> wasmtime`: standard output, standard error and exit status are
  identical to `wasmtime run`, with `--dir` and with `--memdir`.

## Left open

- Preview 2, the Component Model and `wasi:http` (T20; the steps are in `docs/wasi.md`).
- `openat`-based host resolution to close the check-then-open window.
- Real readiness in `poll_oneoff` and non-blocking standard input (T09).
