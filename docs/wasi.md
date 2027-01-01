---
title: "WASI preview 1"
tags:
  - kwa
  - reference
---

# WASI preview 1

KWA implements [WASI preview 1](https://github.com/WebAssembly/WASI/blob/main/legacy/preview1/docs.md),
the `wasi_snapshot_preview1` imports of a core module. Programs built for `wasm32-wasip1` (Rust,
C with wasi-sdk, AssemblyScript, Kotlin/Wasm `wasmWasi`) run with `kwa run` and can be embedded
through `kwa.wasi.Wasi`. The design and the alternatives are in
[[0006-wasi-preview1|decision 0006]]; preview 2 and `wasi:http` are
[[#Preview 2, the Component Model and `wasi:http`|further down]].

## Running a program

```console
$ kwa run --dir ./data::/data --env GREETING=hello guest.wasm -- /data a b
```

- Without an export name, or with `--` after the file, the module is a WASI *command*: KWA
  instantiates it, calls `_start`, and exits with the status the guest passes to `proc_exit`
  (0 if `_start` returns). Everything after `--` is the guest's `argv[1..]`; `argv[0]` is the module
  path as given.
- With an export name the module is called as before (`kwa run file.wasm add 1 2`), and it may
  still import WASI: its exported `memory`, if there is one, is bound, so the calls work.
- `--dir HOST[::GUEST]` preopens the host directory `HOST` under the name `GUEST` (`HOST` alone
  uses the same name for both, as in Wasmtime). Preopens get descriptors 3, 4, … in the order given.
- `--memdir [HOST::]GUEST` preopens an in-memory directory: empty, or a copy of the host directory
  `HOST` taken at start. The guest can read and write it freely; nothing reaches the disk, and
  everything is discarded at exit.
- `--env KEY=VALUE` adds an environment variable; the guest sees no other variable of the host.
- `--gas`, `--max-memory` and `--max-table-elements` apply to WASI programs too ([[usage#`kwa run`|usage]]).

A usage error (a bad option, a missing host directory) exits with 2, a module that does not link
or has no `_start` with 1, a trap with 1, and otherwise the guest's own status. The guest's standard
streams are KWA's; nothing of KWA's own is written to standard output. A command that exports no
`memory` still runs; a WASI call that takes a pointer then returns `fault`.

WASI is off unless a guest imports it: a module without `wasi_snapshot_preview1` imports runs
exactly as before, and nothing is given to a guest that `--dir`, `--memdir` and `--env` do not name.
There is no switch to turn the imports off: a module that should not reach WASI must not import
it, and an embedder that does not want WASI simply does not pass `Wasi.imports` when instantiating.

## Embedding

```kotlin
val stdout = CapturedOutput()
val files = MemoryFileSystem().apply { writeFile("input.txt", "one two\n".encodeToByteArray()) }
val wasi = Wasi(
    WasiConfig(
        clock = HostClock,                 // or ManualClock() for reproducible tests
        random = HostRandom,               // or SeededRandom(seed)
        arguments = listOf("guest", "a"),
        environment = listOf("K=V"),
        stdin = WasiInput.of("hi\n".encodeToByteArray()),
        stdout = stdout,
        stderr = WasiOutput.DISCARD,
        preopens = listOf(Preopen("/data", files), Preopen("/host", HostFileSystem("/srv/data"))),
    ),
)
val store = Store()
val instance = store.instantiate(module, wasi.imports(store))
val status = wasi.start(instance)          // runs _start; proc_exit's status, 0 if it returns
println(stdout.text())
```

- `imports(store, fallback)` resolves `wasi_snapshot_preview1` and passes every other module to
  `fallback`, so WASI can sit next to the embedder's own host functions.
- `start` runs a command; `initialize` runs a reactor's `_initialize`; `bind(instance)` or
  `bind(memory)` attaches the memory without running anything, for reactors whose exports are
  called directly. `proc_exit` inside an export surfaces as `WasiExit(code)`, a `HostExit` that the
  engine passes through untouched instead of turning it into a trap.
- Everything the guest sees goes through interfaces: `WasiClock`, `WasiRandom`, `WasiInput`,
  `WasiOutput` and `WasiFileSystem`. The common code has the in-memory versions (`ManualClock`,
  `SeededRandom`, `CapturedOutput`, `MemoryFileSystem`); the native code has the host ones
  (`HostClock`, `HostRandom`, `HostStdin`, `HostOutput.STANDARD_OUTPUT`, `HostFileSystem`). Windows
  provides its own `HostClock` and `HostRandom` alongside common WASI interfaces and the
  in-memory implementations; it does not yet expose the host filesystem or streams.
- `MemoryFileSystem` also has `createDirectories`, `writeFile`, `readFile`, `symlink`, `listNames`
  and `copyFrom(other)` for setting up and checking a guest's files.

### Windows host clock and random adapters

On Windows 10 or later, embedders can pass `WasiConfig(clock = HostClock, random = HostRandom)`
without opening any directories. Realtime uses precise UTC FILETIME converted to Unix-epoch
nanoseconds. Monotonic time uses the Windows performance counter and reports its tick interval rounded up
to nanoseconds. Process and thread clocks report the sum of their kernel and user times.
UTC and CPU timestamps use FILETIME's 100 ns unit; hardware precision and CPU accounting
cadence are Windows-managed.
Positive relative waits use a private waitable timer and do not change system timer settings.

`HostRandom` writes directly into the requested slice using CNG's system-preferred RNG. A CNG
or timer failure returns WASI `io` instead of silently substituting a weaker source or fake wait.

## How it works

- `kwa.wasi.Wasi` owns the descriptor table: 0, 1 and 2 are the standard streams, then the
  preopens, then whatever the guest opens (the lowest free number, as POSIX does).
- `WasiCalls` holds the 46 functions. Each one reads its arguments, checks the descriptor's rights,
  does the work and returns an errno; a `WasiException` anywhere becomes its errno. Every guest
  pointer and length goes through `GuestMemory`, which returns `fault` for anything out of bounds,
  before any byte is written.
- Path resolution (`resolvePath`) is common code, so the sandbox is the same for both file
  systems. A path is split into components and walked from the directory descriptor: `.` is
  skipped, `..` pops a component and fails if there is none left, and every symbolic link along the
  way is read and expanded by KWA itself (at most 40 expansions, then `loop`). An absolute path or
  an absolute link target fails. The file system below only ever sees a path relative to its own
  root that never leaves it.
- `HostFileSystem` maps such a path onto `root/<components>` and uses POSIX calls; the last
  component is opened with `O_NOFOLLOW`, directory listings are sorted by name, and reads and
  writes are positioned (`pread`/`pwrite`), with the file offset kept by KWA.
- Calls whose C types differ in width between platforms (`mkdir` takes a `mode_t`, 16 bits on
  macOS and 32 bits on Linux) go through `internal expect` helpers such as `hostMakeDirectory`,
  implemented in `macosMain` and `linuxMain`. That keeps the shared `posixMain` metadata
  compiling (`./gradlew :runtime:compileNativeMainKotlinMetadata`, part of `./gradlew check`), so a
  consumer can depend on KWA from its own shared native source set.
- Rights follow Wasmtime: a file is readable or writable when the rights asked for in `path_open`
  include a reading or a writing right, each new descriptor gets the rights asked for masked by its
  directory's inheriting rights, and `fd_fdstat_set_rights` can only remove rights.

## Supported calls

All 46 functions of `wasi_snapshot_preview1` are provided, so every preview 1 module links.

| Group | Calls | Notes |
| --- | --- | --- |
| Arguments and environment | `args_get`, `args_sizes_get`, `environ_get`, `environ_sizes_get` | From `--` and `--env`, or `WasiConfig`. |
| Clocks | `clock_time_get`, `clock_res_get` | All four clocks (`clock_gettime` on the host); a `WasiClock` without one returns `notsup`. |
| Random | `random_get` | `/dev/urandom` on the host. |
| Descriptors | `fd_close`, `fd_renumber`, `fd_fdstat_get`, `fd_fdstat_set_flags`, `fd_fdstat_set_rights` | `append` and the sync flags only on files; `nonblock` is accepted. |
| Reading and writing | `fd_read`, `fd_write`, `fd_pread`, `fd_pwrite`, `fd_seek`, `fd_tell` | Standard streams and files; `append` writes at the end. |
| File metadata | `fd_filestat_get`, `fd_filestat_set_size`, `fd_filestat_set_times`, `fd_advise`, `fd_allocate`, `fd_sync`, `fd_datasync` | `fd_advise` checks its arguments and does nothing; `fd_allocate` grows the file. |
| Preopens | `fd_prestat_get`, `fd_prestat_dir_name` | One per `--dir` or `--memdir`. |
| Directories | `fd_readdir`, `path_create_directory`, `path_remove_directory` | Entries sorted by name, with `.` and `..`; the cookie is the entry index. |
| Paths | `path_open`, `path_filestat_get`, `path_filestat_set_times`, `path_link`, `path_readlink`, `path_rename`, `path_symlink`, `path_unlink_file` | All through the sandbox above. |
| Process | `proc_exit`, `proc_raise`, `sched_yield` | `proc_raise` returns `nosys`; `sched_yield` returns at once. |
| Polling | `poll_oneoff` | See below. |
| Sockets | `sock_accept`, `sock_recv`, `sock_send`, `sock_shutdown` | Present so modules link; return `notsock` (`badf` for an unknown descriptor). |

`poll_oneoff`: file and directory descriptors and the standard streams are reported ready at once
(a file's `fd_read` event carries the bytes left to read); clock subscriptions, relative or absolute,
sleep the thread until the earliest deadline when nothing else is ready.

## Tests

- Unit tests, in-process, with a hand-built guest memory and `MemoryFileSystem`:
  `runtime/src/commonTest/kotlin/kwa/wasi/` (`WasiCallsTest` for every non-file call,
  `WasiFilesTest` for descriptors and paths, `SandboxTest` for escapes and links,
  `MemoryFileSystemTest`, and `WasiCommandTest`, which runs a hand-assembled module).
  `runtime/src/posixTest/kotlin/kwa/wasi/HostFileSystemTest.kt` runs the same kind of checks on a
  real scratch directory under `build/`. `cli/src/commonTest/kotlin/kwa/cli/WasiRunTest.kt` covers
  the `kwa run` options. All run with `./gradlew check`.
- `scripts/smoke.sh` runs `testdata/wasi/hello.wasm` and `testdata/wasi/copy.wasm` (built from the
  `.wat` files next to them) with `--dir` and `--memdir`.
- `scripts/wasi-guests.sh <kwa> [wasmtime]` runs `testdata/wasi/guest.wasm`, a small Rust program
  (`testdata/wasi/guest`), on a host directory and on an in-memory copy, and compares its output
  with `testdata/wasi/guest.expected`, written by `wasmtime run`. With a wasmtime path it also runs
  Wasmtime and compares standard output, standard error and the exit status.
  `scripts/wasi-guests.sh --build` rebuilds the guest (it needs Rust's `wasm32-wasip1` target).
- `scripts/wasi.py <kwa> [--reference wasmtime] [name...]` runs the official
  [wasi-testsuite](https://github.com/WebAssembly/wasi-testsuite) preview 1 tests (the
  `prod/testsuite-base` branch, pinned as the submodule `third_party/wasi-testsuite`; run
  `git submodule update --init` once). Each test runs as
  `kwa run --env K=V --dir <root>::/ test.wasm -- args` and must give the expected exit status and
  output. `--reference` runs each test under Wasmtime too and lists where the two engines disagree.
  `testdata/wasi-skip.txt` lists deliberate skips with a reason; it is empty today, and an entry
  that matches no test fails a full run.

CI runs all of these on macOS arm64 and Linux x86_64, with Wasmtime 50.0.1 as the reference.
Today: 72 of 72 official tests pass (C, Rust and AssemblyScript), with 0 differences from Wasmtime,
and the Rust guest's output is identical to Wasmtime's.

## Limits

- Preview 1 only. No sockets, no signals, no threads (`wasi-threads`).
- `poll_oneoff` never waits for a descriptor: standard input is reported ready and the following
  `fd_read` blocks. There is no non-blocking I/O.
- A sandbox escape (an absolute path, `..` past the directory, an absolute symbolic link) returns
  `perm`, as Wasmtime does, not `notcapable`; missing rights return `notcapable`.
- The host file system is resolved component by component and then opened by its full path, so
  another process that replaces a directory inside the sandbox by a symbolic link between those two
  steps can redirect one call outside it. Guests alone cannot do this. Closing the gap needs
  `openat`-style resolution (`O_NOFOLLOW` at every step) and is left for later.
- `MemoryFileSystem` keeps each file in one array, so a file is at most about 2 GiB; times come
  from the clock it is given (0 when none is).
- The Windows runtime supports host clocks and system randomness. Host files, standard streams
  and the CLI remain unsupported. The common code already has the check that a Windows file system
  needs for each path component (`checkWindowsName`: no `\`, `:` or device names, no dot or space at
  the end); nothing calls it yet.

## Preview 2, the Component Model and `wasi:http`

Preview 2 (WASI 0.2) is not an extension of preview 1: its programs are *components*, not core
modules, and their interfaces are defined in WIT and passed through the canonical ABI. A
`wasi:http/proxy` guest built with `cargo component` (the zbmk HTTP load-test guest) needs, in this
order:

1. **Component binary format** (T20): decode a component, its nested core modules, instances,
   aliases, imports and exports, and validate them.
2. **Canonical ABI** (T20, T08): lift and lower WIT values (strings, lists, records, variants,
   options, results, flags, resources with own/borrow handles) across `cabi_realloc` and
   `cabi_post_*`; strings in UTF-8 as preview 1 already does.
3. **Resources and `wasi:io`**: handle tables per component instance, `pollable`, `input-stream`,
   `output-stream` and `error`. Preview 1's `poll_oneoff` logic moves here.
4. **The `wasi:cli` command world**: `environment`, `exit`, `stdin`/`stdout`/`stderr`, terminals,
   `wasi:clocks`, `wasi:random` and `wasi:filesystem`. The preview 1 code of this page maps almost
   one to one onto them (descriptor table → resources, `resolvePath` → `open-at`), so it is reused,
   not rewritten.
5. **`wasi:http`**: `types` (fields, requests, responses, bodies as streams) and
   `incoming-handler`, plus an HTTP/1.1 server in Kotlin/Native that calls the guest's `handle`
   per request (`kwa serve`, like `wasmtime serve`). For a load test it needs one instance per
   request or a pool of them, which is where instantiation speed matters.
6. **Tests**: the `wasm32-wasip2` half of wasi-testsuite and Wasmtime as the reference, as for
   preview 1.

Running preview 1 modules inside a component (the `wasi_snapshot_preview1` adapter) is not needed:
KWA runs preview 1 modules directly. This plan belongs to task T20 (Component Model and WIT,
[roadmap](../roadmap.md)); `wasi:http` and `kwa serve` may become a task of their own when T20 is
split.

### Descriptor lifetime for embedders

Close a `Wasi` instance after the final guest call (for example, use `Wasi(config).use { … }`).
This releases any still-open guest files and owned directory descriptors; it does not close streams
or preopens supplied by the host. Closing is idempotent and the instance cannot be used again.
`start` and `initialize` do not close the instance, so the embedder can still inspect or use it
until it explicitly closes it.

An internal optional directory-provider hook lets an opened directory own an independently scoped
view. A guest close releases that view; renumbering transfers it without reopening its name, and
releases any displaced descriptor. The owned view sees itself as its root, including the synthetic
parent entry in a directory listing. The existing POSIX and in-memory providers still use their
existing path-based behavior. This does not add a Windows filesystem provider.
