---
title: "0006. WASI preview 1"
tags:
  - kwa
  - adr
---

# 0006. WASI preview 1

## Context

T05 adds `wasi_snapshot_preview1` so that ordinary `wasm32-wasip1` programs run (step 5 of
`docs/RESEARCH.md`). The creator asked for host directories and also an in-memory file system,
capturable standard streams for embedding and tests, a capability sandbox, the CLI form
`kwa run --dir host::guest --env K=V file.wasm -- args`, the official wasi-testsuite and a
comparison with `wasmtime run`. Constraints: Kotlin/Native only, no new libraries, macOS arm64 and
Linux x86_64 (whose POSIX bindings lack `AT_FDCWD`, `utimensat`, `linkat` and `UTIME_*`).

## Options

**Where the sandbox lives**

1. In each file-system backend, with `openat` and `O_NOFOLLOW` at every step on the host (as
   Wasmtime's `cap-std` does). Race-free on the host, but every backend repeats the path rules.
2. In common code over a small `WasiFileSystem` interface of whole relative paths: one
   implementation of `.`, `..`, symbolic links and their limits for every backend, testable in
   memory. On the host there is a window between the check and the open.

**The file offset**

1. The host descriptor's own offset (`read`, `lseek`).
2. Kept by KWA per WASI descriptor, with positioned reads and writes in the backend. The same for
   memory and host files, and `fd_renumber` and `append` need no host support.

**Unimplemented calls**

1. Leave them out, so modules that import sockets or `proc_raise` fail to link.
2. Provide all 46, with the errno a guest expects for "not available".

**Sandbox errors**

1. `notcapable` for every escape, as preview 1's documentation suggests.
2. `perm`, as Wasmtime returns. Rust's standard library maps `notcapable` to "uncategorized
   error" but `perm` to "permission denied", and the official tests accept both.

**The official tests**

1. Vendor the compiled test binaries into `testdata/`.
2. A git submodule pinned to a commit of the `prod/testsuite-base` branch, which already contains
   the compiled tests, as `third_party/spec` is for the core tests.

## Decision

- Sandbox option 2: `resolvePath` in common code, `HostFileSystem` and `MemoryFileSystem` behind
  `WasiFileSystem`. The host race is documented in `docs/wasi.md` and left for later.
- Offset option 2. Calls option 2: sockets return `notsock` (`badf` for an unknown descriptor),
  `proc_raise` returns `nosys`.
- Sandbox errors option 2 (`perm`), so that `kwa run` and `wasmtime run` print the same messages;
  missing rights still return `notcapable`.
- Tests option 2. The submodule is test data, not a library; the Rust guest of
  `testdata/wasi/guest` has no dependencies and is committed as source and as a 110 KB binary.
- Rights follow Wasmtime: readability and writability come from the requested rights, new
  descriptors are masked by the directory's inheriting rights, rights can only be dropped.
- `poll_oneoff` reports descriptors ready at once and sleeps for clocks; real readiness waits for
  T09.
- `proc_exit` throws `WasiExit`, a `HostExit`: a new engine exception that host functions may throw
  to stop the guest without it becoming a trap.
- CLI: `kwa run file.wasm` without an export, or with `--`, now runs `_start`; before, it was a
  usage error. With an export the old behaviour is kept, WASI imports included.

## Consequences

- The 72 preview 1 tests of wasi-testsuite (C, Rust, AssemblyScript) pass with no skip, and CI
  checks them on both targets against Wasmtime 50.0.1, which CI installs with the pinned
  `bytecodealliance/actions` (the same action repository as for `wasm-tools`).
- Embedders can run a guest entirely in memory (`MemoryFileSystem`, `CapturedOutput`,
  `WasiInput.of`, `ManualClock`, `SeededRandom`), which the unit tests use.
- The host check-then-open window means that another process able to write inside a preopened
  directory can redirect one call outside it; a guest alone cannot. Moving the host walk to
  `openat` later changes only `HostFileSystem`.
- Preview 2 needs the Component Model first (T20); the preview 1 descriptor table, sandbox and
  backends are meant to be reused by `wasi:filesystem` and `wasi:cli` (see `docs/wasi.md`).
