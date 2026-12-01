---
status: in review
priority: P0
complexity: 5
readiness: 100%
agent: Grok Bot
---

# T05. WASI preview 1

The README's [T05](../../README.md#t05--wasi-syscalls), step 5 of the plan in `docs/RESEARCH.md`.

Why: without WASI no ordinary program runs; it is the gate for servers, phones and the zbmk HTTP
guest (which needs preview 2 and `wasi:http` on top, task T20).

Done means:

- `wasi_snapshot_preview1`: arguments and environment, clocks, random, the standard streams,
  `fd_read`/`fd_write`/`fd_seek`/`fd_close`, preopened directories with `path_open`, `fd_readdir`
  and `fd_filestat_*`, `proc_exit`, `sched_yield`, a basic `poll_oneoff`, and a capability sandbox.
- Host directories and an in-memory file system; capturable standard streams for embedding.
- `kwa run --dir host::guest --memdir guest --env K=V file.wasm -- args`.
- Unit tests for every call, end-to-end tests with small guests (WAT and Rust), the official
  wasi-testsuite, and a comparison with `wasmtime run`.
- Docs: `docs/wasi.md`, `docs/usage.md`, the README status, a decision record, and the path to
  preview 2 and `wasi:http`.

Plan:

1. ABI constants, guest memory access, descriptor table and the calls, tested in memory.
2. Common path resolution (the sandbox) over a file-system interface; memory and host backends.
3. CLI options and command mode; `HostExit` in the engine for `proc_exit`.
4. wasi-testsuite as a pinned submodule and `scripts/wasi.py`, with Wasmtime as a reference.
5. A Rust guest compared with Wasmtime; WAT guests in the smoke test; CI steps; docs.
