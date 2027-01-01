---
title: "Runtime research: wasmtime, Wasmer, wasm3 and WasmEdge against KWA"
tags:
  - kwa
  - research
---

# Runtime research: wasmtime, Wasmer, wasm3 and WasmEdge against KWA

Task [T22](../plan/T22/task.md). This page compares four production WebAssembly runtimes on two
axes, server performance and embedded or mobile footprint, picks one runtime per axis, and then
measures KWA against both picks. It ends with what KWA needs and which designs to borrow.

Status of the data: published numbers were read on 2026-12-01 (the sources and their dates are in
[[#Sources|Sources]]). Local numbers were measured on 2026-12-01 on the creator's Mac. **The KWA
numbers come from the interpreter of [pull request #5](https://github.com/pyrlyn/kwa/pull/5)
(T01.3, commit `8aadbef`), which is not merged yet**; `main` at the time of writing cannot execute
modules.

## Contents

- [[#The candidates|The candidates]]
- [[#Axis 1: server performance|Axis 1: server performance]]
- [[#Axis 2: embedded and mobile|Axis 2: embedded and mobile]]
- [[#Local measurements|Local measurements]]
- [[#Recommendation|Recommendation]]
- [[#KWA against the two picks|KWA against the two picks]]
- [[#What KWA needs|What KWA needs]]
- [[#What to borrow|What to borrow]]
- [[#How Wasmtime is typically used|How Wasmtime is typically used]]
- [[#Sources|Sources]]

## The candidates

Latest releases on 2026-12-01, read from the GitHub release pages.

| Runtime | Latest release | Language | Execution engines |
| --- | --- | --- | --- |
| [Wasmtime](https://github.com/bytecodealliance/wasmtime) | v51.0.0 (2026-11-20) | Rust | Cranelift (optimizing JIT or AOT `.cwasm`), Winch (baseline compiler), Pulley (portable interpreter) |
| [Wasmer](https://github.com/wasmerio/wasmer) | v7.5.0 (2026-10-01) | Rust | Singlepass, Cranelift, LLVM compilers; V8 and browser engines through the Wasm C API |
| [wasm3](https://github.com/wasm3/wasm3) | v0.9.1-beta.1 (2026-09-10) | C | M3 interpreter only |
| [WasmEdge](https://github.com/WasmEdge/WasmEdge) | 0.18.1 (2026-10-22) | C++ | Interpreter (the default), LLVM JIT, lazy JIT, LLVM AOT |

wasm3's README still announces a "minimal maintenance phase" (its author's house was destroyed in
the Russian invasion of Ukraine), but the project merged atomics and exception-handling work in
September 2026 and cut a beta release.

## Axis 1: server performance

What matters on a server: steady-state throughput of hot code, the latency of a request (which for
a fresh instance per request is instantiation plus execution), and how many instances run at once.

### Steady-state throughput

| Source (date) | Workload, host | Result |
| --- | --- | --- |
| Frank Denis, libsodium benchmarks (2026-06-23) | 60+ libsodium crypto kernels, Ryzen AI 9 HX 470 at 2 GHz, Linux | Slowdown against native, plain Wasm: WasmEdge 0.17.0 AOT 1.74×, Wasmer 7.1.0 2.08×, Wasmtime 46.0.0 2.41×. With the `wide_arithmetic` proposal: Wasmer 1.33×, Wasmtime 1.46× (WasmEdge could not run that build). Wasmtime got faster every year (2.67× → 2.54× → 2.41×). |
| wasm.fyi leaderboard (2026-11-24) | 145 workloads, Ryzen 7 7800X3D | Mean time: Wasmer LLVM 343 µs, WasmEdge JIT 354 µs, Wasmtime Cranelift 372 µs, Wasmer Cranelift 375 µs. The fastest native-code engines are within about 10 % of each other. |
| wasmruntime.com (2026-01-15) | Synthetic suite, GCP c3-standard-8, Ubuntu 24.04 | Execution: Wasmtime 10.4 ms, Wasmer 12.1 ms, WasmEdge 15.3 ms, wasm3 45.2 ms. |
| wasm3 docs, CoreMark 1.0 (2019–2020, kept as history) | i5-8250U | wasm3 4.0× slower than Wasmtime 0.8 and 7.6× slower than Wasmer LLVM. |
| Wasmtime Pulley docs (current) | — | Pulley, Wasmtime's interpreter, is expected to be about 10× slower than Cranelift. |

The fib, BLAKE3 and JSON workloads asked for are not published as one comparable set for all four
runtimes, so they were measured locally (see [[#Local measurements|Local measurements]]); only
Wasmtime was installed.

Reading: with an optimizing compiler, Wasmer LLVM, WasmEdge AOT and Wasmtime Cranelift land within
10–30 % of each other, and which one leads depends on the suite. wasm3, an interpreter, is 4–10×
behind all of them.

### Latency, instantiation and HTTP

| Source (date) | Result |
| --- | --- |
| wasmruntime.com (2026-01-15) | Cold start (load and instantiate): wasm3 2.1 ms, Wasmtime 5.2 ms, Wasmer 6.8 ms, WasmEdge 8.1 ms. |
| Wasmtime issue #8034 (2024-02-29) | `wasmtime serve` (WASI HTTP) with a hello-world handler: 5.5k requests/s by default, 236k requests/s with `-O pooling-allocator` (Alex Crichton's machine). On a 4-core laptop: 6.0k → 35.0k → 45.5k requests/s with pooling, explicit bounds checks and no copy-on-write. |
| Wasmtime PR #2900 (instantiation benchmarks) | Pooling allocator: 3.2 µs for an empty module, 5.3 µs with a small memory, 26.9 µs for a Rust WASI program. |
| Wasmtime docs, "Fast instantiation" | Pre-instantiation (`InstancePre`), the pooling allocator and copy-on-write heap images are the documented path to microsecond-scale instance creation. |

Only Wasmtime ships a standard WASI HTTP server (`wasmtime serve`, WASI 0.2 `wasi:http`) together
with published per-request numbers. Wasmer serves HTTP through WASIX, its own POSIX-like extension
of WASI; WasmEdge through its socket and plugin extensions. Neither publishes a comparable
requests-per-second figure.

### Server-side features

| | Wasmtime | Wasmer | WasmEdge | wasm3 |
| --- | --- | --- | --- | --- |
| Compile once, run many | `.cwasm`, `Engine::precompile_module` | `wasmer compile`, module serialization | `wasmedge compile` (must pass `--run-mode=aot`, otherwise the interpreter runs) | — |
| Fast per-request instances | Pooling allocator, CoW images | — documented | — documented | Cheap by design (interpreter) |
| Interruption and metering | Fuel, epoch interruption | Metering middleware | `--time-limit`, `--gas-limit` | Gas metering |
| System interface | WASI 0.1, 0.2 (components), `wasi:http` | WASI 0.1, WASIX | WASI 0.1, sockets, plugins (WASI-NN…) | WASI 0.1 (many apps) |
| SIMD | Yes | Yes | Yes | No |

## Axis 2: embedded and mobile

What matters on a phone or a device: code size, resident memory, time to the first result, and
whether the engine needs writable-then-executable memory, which iOS forbids to apps and many
microcontrollers do not have.

| | wasm3 | Wasmtime | Wasmer | WasmEdge |
| --- | --- | --- | --- | --- |
| Smallest published footprint | ~64 KiB code, ~10 KiB RAM (README) | 698 KiB `libwasmtime.so` without a compiler, about 400 KiB for the `min-platform` example; Wasefire runs it with Pulley in 256 KiB RAM and ~300 KiB flash (docs, numbers of 2024-12-12) | No published minimal build; the macOS CLI archive is 286 MB because it bundles LLVM | Android aarch64 release archive 1.2 MB (interpreter only) |
| Works without JIT (iOS, MCUs) | Yes, always an interpreter | Yes, with Pulley (`pulley64`) or precompiled `.cwasm` where executable mappings are allowed | iOS only through the V8 engine backend (interpreted there); its own compilers do not run on iOS | Interpreter only; AOT does not load on iOS or Android (issue #2621) |
| Cold start | 2.1 ms (fastest of the four, wasmruntime.com) | 5.2 ms; less with `.cwasm` | 6.8 ms | 8.1 ms |
| Microcontrollers | ESP32, nRF52, RP2040, Teensy, STM32… (Hardware.md) | Custom `no_std` targets, nightly Rust, no WASI | No | RTOS listed, no published footprint |
| Execution speed | Interpreter, 4–10× behind JIT | Pulley ≈ 10× behind Cranelift | depends on backend | Interpreter by default |

## Local measurements

Host: Apple M3 Max, macOS 27.0.1, other work idle (load average about 4). Installed runtimes:
Wasmtime 50.0.1 (from mise) and KWA (PR #5 release executable). **Wasmer, wasm3 and WasmEdge are
not installed and were skipped**: nothing was installed for this research.

Guests, without imports so every engine can run them, including KWA, which has no WASI yet:

- `fib(n)`: recursive Fibonacci in hand-written WAT; `fib(35)` makes 29.9 million calls.
- `blake3(1000)`: Zig 0.17.1 `std.crypto.hash.Blake3` over a 1 KiB buffer, 1000 times, each digest
  fed back into the buffer.
- `json(1000)`: Zig `std.json` parses a 587-byte API-style document into a tree 1000 times and
  walks it.
- `noop()`: returns at once; the wall time of a whole process run on it is the cold start.

The Zig module (60 KiB) was built for `wasm32-freestanding` with the Wasm 2.0 feature set and
without SIMD. All engines returned the same checksums. Every cell is a full process run:
[hyperfine](https://github.com/sharkdp/hyperfine) `-N`, 2 warm-up runs, 20 timed runs (5 for
`fib(35)`); peak RSS from `/usr/bin/time -l`. The measurement driver and guest sources were kept
outside the repository: a benchmark framework is a separate task.

Engine variants:

- `wasmtime` — Cranelift, compiling on every run, cache off (`-C cache=n`).
- `wasmtime .cwasm` — the module compiled ahead of time with `wasmtime compile`.
- `wasmtime pulley` — the Pulley interpreter (`--target pulley64`).
- `kwa` — `kwa run`.

Median wall time in milliseconds (p95 in parentheses):

| Workload | wasmtime | wasmtime .cwasm | wasmtime pulley | kwa |
| --- | --- | --- | --- | --- |
| cold start, 102-byte fib module | 6.7 (9.1) | 5.3 (6.0) | 6.0 (6.8) | 4.7 (5.2) |
| cold start, 60 KiB Zig module | 13.5 (14.9) | 5.3 (6.2) | 13.8 (17.3) | 7.0 (7.8) |
| fib(20) | 6.4 (8.1) | 5.7 (6.4) | 6.4 (7.1) | 8.2 (9.6) |
| fib(25) | 6.7 (7.3) | 6.4 (7.7) | 10.8 (13.1) | 26.3 (28.4) |
| fib(30) | 9.7 (11.0) | 9.8 (11.0) | 54.3 (59.2) | 226 (246) |
| fib(35) | 44.8 (46.4) | 47.2 (48.5) | 538 (570) | 2437 (2489) |
| blake3, 1000 × 1 KiB | 14.4 (15.1) | 7.1 (8.8) | 64.6 (69.5) | 321 (342) |
| json, 1000 parses | 18.7 (20.9) | 11.3 (13.2) | 167 (179) | 709 (769) |

Throughput, with the cold start of the same module subtracted:

| Workload | wasmtime .cwasm | wasmtime pulley | kwa | kwa vs Pulley | kwa vs Cranelift |
| --- | --- | --- | --- | --- | --- |
| fib(35), million calls/s | 713 | 56 | 12.3 | 4.6× slower | 58× slower |
| blake3, MiB/s | ~540 | 19 | 3.1 | 6.2× slower | ~170× slower |
| json, parses/s | 167 000 | 6 500 | 1 420 | 4.6× slower | 117× slower |

The `.cwasm` BLAKE3 figure is approximate: after the 5.3 ms start-up only 1.8 ms of compute is left.

CPU time (user plus system) tracks the wall time for every interpreter run. Cranelift without the
cache spends 35–40 ms of CPU on the Zig module's start-up on several threads, which is why its
cold start is 13.5 ms of wall time.

Footprint:

| | wasmtime CLI | kwa CLI |
| --- | --- | --- |
| Executable | 56.8 MB, 39.6 MB stripped (includes Cranelift, Winch, Pulley, WASI, `serve`) | 1.75 MB, 1.38 MB stripped |
| Peak RSS, fib module | 14.8 MB (9.5 MB with `.cwasm`, 15.0 MB with Pulley) | 7.8 MB |
| Peak RSS, Zig module | 31.1–31.8 MB (9.6 MB with `.cwasm`, 34.0–34.9 MB with Pulley) | 9.1 MB (noop), 10.8 MB (blake3), 16.7 MB (json) |

The CLI sizes are not the embedding sizes: Wasmtime's documented minimal embedding is 0.4–1.2 MB,
and wasm3's is about 64 KiB of code.

## Recommendation

**Servers: Wasmtime.** Its Cranelift code is within about 10 % of the fastest engine on broad suites
and closes most of the remaining gap on crypto with `wide_arithmetic`, and it is the only one of
the four with a documented path to tens of thousands of fresh instances per second (pooling
allocator, copy-on-write images, `wasmtime serve`) on standard WASI 0.2. Wasmer LLVM is a few
percent faster on some suites but compiles slowly and builds its server story on the non-standard
WASIX; WasmEdge is fast only when explicitly switched to AOT.

**Phones and embedded devices: wasm3.** It is the smallest (about 64 KiB of code and 10 KiB of RAM),
starts fastest (2.1 ms against 5.2–8.1 ms for the others), and as a pure interpreter it needs no
executable memory, so the same engine runs on iOS, Android and microcontrollers. Its risks are the
minimal-maintenance status, no SIMD and 4–10× slower execution; if those matter more than size,
the runner-up is Wasmtime with Pulley (0.4–1.2 MB, full feature set, about 10× behind Cranelift).

## KWA against the two picks

| | Wasmtime (server pick) | wasm3 (mobile pick) | KWA today (PR #5) |
| --- | --- | --- | --- |
| Engine | Cranelift JIT or AOT; Winch; Pulley | M3 threaded interpreter | Interpreter over a flat `IntArray` of opcodes and immediates, `Long` value slots |
| Hot-code speed | Reference (fib(35) in 40 ms of compute) | ~4–10× behind JIT (published) | 58–170× behind Cranelift, 4.6–6.2× behind Pulley (measured) |
| Cold start | 5.3 ms (`.cwasm`) – 13.5 ms (local) | 2.1 ms (published) | 4.7–7.0 ms (local): already level with Wasmtime |
| Executable | 39.6 MB CLI, 0.4–1.2 MB minimal embedding | ~64 KiB code | 1.38 MB stripped CLI with the Kotlin/Native runtime |
| Peak RSS | 9.5–35 MB (local) | ~10 KiB minimum (published) | 7.8–16.7 MB (local) |
| Memory limit | 4 GiB (wasm32), memory64 | Configurable, also below 64 KiB | ~2 GiB: a `ByteArray` holds fewer than 2^31 bytes |
| SIMD | Yes | No | Yes, without host SIMD (T11) |
| WASI | 0.1, 0.2, `wasi:http` | 0.1 | No (T05) |
| AOT / JIT | Both | Neither | Neither (T17, T18) |
| DWARF | Transforms guest DWARF for LLDB/GDB (`-D debug-info`) | Name section only | None (T13) |
| Fuel / interruption | Fuel, epochs | Gas metering | None (T16) |
| Runs without JIT (iOS) | Pulley | Yes | Yes |
| Spec conformance | Full test suite | Passes the spec test suite | All 50 050 executing commands of the 2.0 suite, SIMD included |

**Is the current level enough?** For correctness, yes: the 2.0 core suite passes, and
cold start and memory are already in Wasmtime's range. For the two target uses, no:

- **Servers.** 58–170× behind Cranelift rules KWA out for compute-bound requests until it has a
  compiler, and without WASI and `wasi:http` it cannot serve a request at all.
- **Phones.** On iOS the fair opponents are interpreters (wasm3, Pulley). KWA is 4.6–6× behind
  Pulley, its binary is 20× larger than wasm3's, and it lacks WASI. It does not reach
  microcontrollers: the Kotlin/Native runtime and GC alone exceed their RAM.

## What KWA needs

In order of impact on the two axes; the task ids are the README's.

1. **A faster interpreter** (new task, before T17). Goal: Pulley's speed, which is 4.6–6× from where
   KWA is. See the first three ideas under [[#What to borrow|What to borrow]].
2. **WASI 0.1 (T05)**, then 0.2 and `wasi:http` (T20): without them neither a server nor a phone app
   can use KWA for anything but pure functions.
3. **Fuel and limits (T16)**: a server cannot run untrusted guests without interruption.
4. **AOT (T17)** for the server axis: the only way to close a 58–170× gap. The `.cwasm` model
   (compile once, map at start-up) also keeps cold start low.
5. **SIMD (T11)**: BLAKE3, JSON and image code compiled with `simd128` is common. It runs now, lane by lane;
   host SIMD and AOT are left.
6. **Memory beyond 2 GiB**: a linear memory backed by native memory (Kotlin/Native `nativeHeap` or
   `mmap`) instead of a `ByteArray`, which also allows guard pages instead of a bounds check on every
   access.
7. **DWARF (T13)**, once there is native code to map it to.
8. **Footprint**: measure what the Kotlin/Native runtime costs in a minimal library build (no CLI,
   no `Foundation`), to know how far below 1 MB KWA can go.

## What to borrow

- **wasm3's M3 design.** Each Wasm function is compiled to a sequence of pointers to small C
  operations that end in a tail call to the next one, so dispatch is one indirect jump with no
  central `switch`. The top of the operand stack lives in two machine registers (`_r0` and `_fp0`),
  and every operation exists in variants for "operand in register", "on the stack" and
  "immediate", which removes most stack traffic. Kotlin/Native gives no guaranteed tail calls, so
  the dispatch part does not carry over directly, but the operand specialization does: emit
  `i32.add local, local -> local` style instructions instead of the stack sequence
  `local.get; local.get; i32.add; local.set`.
- **Register-based bytecode (Wasmi 0.32, Pulley).** Wasmi's switch to register-based bytecode made it
  up to 5× faster; Pulley's bytecode is produced by Cranelift and is also register-based, with
  macro-instructions for common sequences. KWA's interpreter is a stack machine with a `when`
  loop; Wasmi's authors note that exactly this loop-switch dispatch is weak on Apple silicon. A
  register IR with superinstructions is the step most likely to give the 4–6×.
- **Lazy compilation and translation (Wasmi).** KWA already compiles a function on its first call;
  also deferring validation of unused functions (as an option) would cut the 7 ms cold start of the
  60 KiB module.
- **Wasmtime's `.cwasm` artifacts.** A precompiled-module file with a hash of the engine
  configuration, mapped at start-up: the format to copy for T17 and for caching KWA's own bytecode.
- **Wasmtime's pooling allocator and copy-on-write images** for the server: instances taken from a
  preallocated pool, data segments mapped copy-on-write instead of copied.
- **Wasmtime's fuel and epoch interruption** for T16: fuel is exact and costly, epochs are cheap and
  coarse; offer both.
- **Wasmtime's Winch** as the model for a baseline compiler if T17 or T18 needs a fast-to-compile tier
  before an optimizing one.
- **wasm3's resource caps** for small devices: a linear-memory limit below 64 KiB and gas metering
  in the interpreter loop.

## How Wasmtime is typically used

Wasmtime is most often embedded as a function-call runtime, not run as a long-lived server. The
host process (a serverless platform, a plugin host, a database UDF engine, a proxy filter) loads a
precompiled module, creates a fresh instance for one request, calls an export, reads the result and
throws the instance away. The sandbox, not the process, is the unit of isolation, so untrusted code
runs on demand with its own memory and limits and leaves nothing behind.

That pattern is why Wasmtime invests in fast instantiation (precompiled `.cwasm` artifacts, the
pooling allocator with copy-on-write memory) and in per-call limits (fuel and epoch interruption)
rather than in steady-state server throughput alone. For KWA it means the call path matters as much
as the interpreter loop: instantiate, call one function, return a value and drop the store should
be cheap and measured on its own (cold start in zbmk).

## Sources

Read on 2026-12-01. Version numbers are those each source used.

- Frank Denis, [Performance of WebAssembly runtimes in 2026](https://00f.net/2026/06/23/webassembly-runtimes-2026/),
  2026-06-23 — Wasmtime 46.0.0, Wasmer 7.1.0, WasmEdge 0.17.0.
- [wasm.fyi leaderboard](https://wasm.fyi/), updated 2026-11-24.
- [wasmRuntime.com benchmarks](https://wasmruntime.com/en/benchmarks), 2026-01-15.
- wasm3: [README](https://github.com/wasm3/wasm3), [Hardware.md](https://github.com/wasm3/wasm3/blob/main/docs/Hardware.md),
  [Performance.md](https://github.com/wasm3/wasm3/blob/main/docs/Performance.md) (2019–2020 numbers),
  [Interpreter.md](https://github.com/wasm3/wasm3/blob/main/docs/Interpreter.md) (the M3 design),
  release v0.9.1-beta.1 (2026-09-10).
- Wasmtime: [Building a minimal embedding](https://docs.wasmtime.dev/examples-minimal.html) (sizes of
  2024-12-12), [Pulley](https://github.com/bytecodealliance/wasmtime/blob/main/docs/examples-pulley.md),
  [Platform support](https://docs.wasmtime.dev/stability-platform-support.html),
  [Fast instantiation](https://docs.wasmtime.dev/examples-fast-instantiation.html),
  [issue #8034](https://github.com/bytecodealliance/wasmtime/issues/8034) (`wasmtime serve`
  throughput, 2024), [PR #2900](https://github.com/bytecodealliance/wasmtime/pull/2900)
  (instantiation benchmarks), [issue #12251](https://github.com/bytecodealliance/wasmtime/issues/12251)
  (Pulley on iOS, 2026-01-07), release v51.0.0 (2026-11-20).
- Wasmer: [runtime features and backends](https://docs.wasmer.io/runtime/features/) (2026-11-13),
  [`wasmer run`](https://docs.wasmer.io/runtime/cli/) (7.3.0 help),
  [Wasmer 5.0](https://wasmer.io/posts/introducing-wasmer-v5) (2024-10-29, iOS backends),
  [Wasmer 6.0](https://wasmer.io/posts/announcing-wasmer-6-closer-to-native-speeds) (2025-04-25),
  release v7.5.0 (2026-10-01).
- WasmEdge: [CLI and run modes](https://wasmedge.org/docs/start/build-and-run/cli/),
  [Android APK embedding](https://github.com/wasmedge/docs/blob/main/docs/contribute/source/os/android/apk.md),
  [issue #2621](https://github.com/WasmEdge/WasmEdge/issues/2621) (AOT on iOS and Android),
  release 0.18.1 (2026-10-22).
- Wasmi, [Wasmi's new execution engine](https://wasmi-labs.github.io/blog/posts/wasmi-v0.32/),
  2024-05-28.
- KWA: [pull request #5](https://github.com/pyrlyn/kwa/pull/5) and its `docs/execution.md`.
