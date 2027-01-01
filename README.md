> [!WARNING]
> **In development.** This project has no stable release yet.

<h1><picture><source media="(prefers-color-scheme: dark)" srcset="assets/logo-dark.svg"><img src="assets/logo.svg" width="32" height="32" align="absmiddle" alt=""></picture> KWA</h1>

KWA is a WebAssembly runtime written in Kotlin and compiled to native binaries with [Kotlin/Native](https://kotlinlang.org/docs/native-overview.html). The host is an LLVM-backed, self-contained Kotlin program. The guest is a WebAssembly module — including modules produced by [Kotlin/Wasm](https://kotlinlang.org/docs/wasm-overview.html).

KWA is not Kotlin/Wasm. Kotlin/Wasm compiles Kotlin *to* WebAssembly. KWA does the opposite: it *runs* WebAssembly, and it is built *on* Kotlin/Native. The historical Kotlin/Native `wasm32` code-generation target is also out of scope; that compile-to-Wasm path has been superseded by Kotlin/Wasm.

## Status

KWA meets the exit criteria of Phases 0 to 2 of the [roadmap](#phased-roadmap) and is working on Phase 3, host embedding: the Kotlin API, gas and memory limits exist, Kotlin/Wasm `wasmWasi` guests do not run yet. It decodes a WebAssembly 2.0 binary with exception handling and tail calls, rejects malformed input with a reason and a byte offset, validates the module against the specification's type system, and executes it with an interpreter over register bytecode with fused instructions: instantiation, linking, calls, tail calls, vectors (SIMD), memory, tables, globals, exceptions and traps, with an optional gas limit and memory cap per store. The decoder, the validator and the interpreter pass the official core tests, SIMD included, and those of the exception-handling proposal (50 290 executing commands plus the malformed and invalid modules). `kwa run` runs WASI preview 1 commands with host or in-memory directories, environment variables and arguments, and passes all 72 preview 1 tests of the official [WASI testsuite](https://github.com/WebAssembly/wasi-testsuite) ([docs/wasi.md](docs/wasi.md)); preview 2 and `wasi:http` wait for the Component Model (T20).

```sh
mise install                                      # JDK 21, Python, wasm-tools, wasmtime (mise.toml)
mise run build-macos                              # or build-linux: unit tests and the release executable
mise run smoke -- cli/build/bin/macosArm64/releaseExecutable/kwa.kexe
cli/build/bin/macosArm64/releaseExecutable/kwa.kexe inspect testdata/exports.wasm
cli/build/bin/macosArm64/releaseExecutable/kwa.kexe validate testdata/exports.wasm
cli/build/bin/macosArm64/releaseExecutable/kwa.kexe run testdata/run.wasm fac 20
```

Install [mise](https://mise.jdx.dev/), then `mise install` in the repository root. `mise run` lists
the tasks that wrap the Gradle and test commands; the scripts themselves are unchanged.
clang is the platform compiler (Xcode on macOS, the distribution's on Linux) and is not installed
by mise.

- [docs/Home.md](docs/Home.md) — the map of all documentation; `docs/` is an Obsidian vault.
- [docs/usage.md](docs/usage.md) — building, the `kwa` command, tests, limits.
- [docs/decoder.md](docs/decoder.md) — what the binary decoder accepts and how it reports malformed input.
- [docs/validation.md](docs/validation.md) — what the validator checks and how it reports invalid modules.
- [docs/execution.md](docs/execution.md) — the interpreter, the embedding API, traps and limits.
- [docs/decisions/](docs/decisions/) — architectural decision records.

## Goal and scope

The goal is a correct, embeddable, and eventually fast Wasm runtime that can:

- Load, validate, instantiate, and execute WebAssembly modules on a Kotlin/Native host.
- Provide WASI so guests can talk to the operating system without ad-hoc imports.
- Interoperate with the Kotlin/Native memory manager, including Wasm linear memory and, later, [WasmGC](https://github.com/WebAssembly/gc).
- Run the official [spec testsuite](https://github.com/WebAssembly/spec/tree/main/test) and the [WASI testsuite](https://github.com/WebAssembly/wasi-testsuite).
- Expose a clear host embedding API in Kotlin (and, where useful, a C ABI via Kotlin/Native cinterop).

Non-goals for the first milestones: a production JIT that matches Wasmtime, a browser embedding, or a Kotlin-to-Wasm compiler. Those may be revisited after the interpreter and a first AOT path are solid.

## Architecture overview

KWA sits between a guest module and the Kotlin/Native runtime that LLVM already lowers to a native binary:

```mermaid
flowchart TB
  subgraph Guest["Guest"]
    WASM[".wasm / .wat module"]
  end

  subgraph KWA["KWA runtime — Kotlin/Native"]
    FE["Decode and validate"]
    ENG["Execution engine<br/>interpreter, later AOT / JIT"]
    MEM["Linear memory, tables, globals"]
    STK["Value stack, locals, call stack"]
    WGC["WasmGC heap — guest references"]
    ABI["Host / guest ABI"]
    WASI["WASI preview 1, then 0.2+"]
  end

  subgraph Host["Kotlin/Native host"]
    KNGC["CMS garbage collector and allocator"]
    STDLIB["Kotlin stdlib and C interop"]
    LLVM["LLVM-generated native binary"]
  end

  WASM --> FE --> ENG
  ENG --> MEM
  ENG --> STK
  ENG --> WGC
  ENG --> ABI
  ABI --> WASI
  WGC -.->|"roots, barriers, lifetime"| KNGC
  MEM -.->|"host views or copies"| KNGC
  WASI --> STDLIB
  KNGC --> LLVM
  STDLIB --> LLVM
```

The intended layering:

1. **Frontend.** Decode the binary format (and, for tests, the text format), validate types and indices, and build an internal module representation.
2. **Instance.** Allocate memories, tables, and globals; resolve imports; run the start function; export functions to the host.
3. **Engine.** Execute validated code, first as an interpreter, later as AOT and optionally JIT. Traps, fuel, and resource limits live here.
4. **ABI and WASI.** Map guest calls onto Kotlin/Native and POSIX. Keep the core ISA independent of any one system interface.
5. **Host GC bridge.** Track every reference that crosses the guest/host boundary so the Kotlin/Native collector and, later, a WasmGC heap stay consistent.

Kotlin/Native already supplies the native backend: it lowers Kotlin IR to LLVM bitcode, runs module and LTO passes, and emits a standalone binary ([LLVM customization notes](https://kotlinlang.org/docs/native-llvm-passes.html)). KWA should stay a Kotlin library plus a small CLI, not a fork of `konanc`.

## WASI integration

[WASI](https://github.com/WebAssembly/WASI/) is the portable system interface for Wasm outside the browser. The versions that matter for KWA:

| Version | Also called | Shape | Status |
| --- | --- | --- | --- |
| WASI 0.1 | Preview 1 | Core-module imports under `wasi_snapshot_preview1`, defined in witx, POSIX-inspired, raw pointers into a single shared linear memory | Legacy, still the most widely implemented interface, and what Kotlin/Wasm supports today |
| WASI 0.2 | Preview 2 | [Component Model](https://github.com/WebAssembly/component-model) + [WIT](https://github.com/WebAssembly/component-model/blob/main/design/mvp/WIT.md) interfaces, richer types, virtualizable and language-agnostic | Stable; superseded by 0.3 but still widely targeted |
| WASI 0.3 | Preview 3 | Preview 2 plus native `async`, `future`, and `stream` in the Component Model | Current WASI release as of late 2026 |

Preview 1 is the right first target: the ABI is small, most runtimes and the [WASI testsuite](https://github.com/WebAssembly/wasi-testsuite) cover it, and [Kotlin/Wasm `wasmWasi` currently supports WASI 0.1](https://kotlinlang.org/docs/wasm-wasi.html), with 0.2 tracked in [KT-64568](https://youtrack.jetbrains.com/issue/KT-64568). Implement the preview 1 snapshot (`args`, `environ`, clocks, filesystem, random, and the usual fd operations) against Kotlin/Native POSIX and filesystem APIs, with explicit rights and a sandbox root.

Preview 2 and 0.3 come after the Component Model adapter (WIT parse, canonical ABI lift/lower, component instantiate). Host implementations of `wasi:cli`, `wasi:clocks`, `wasi:filesystem`, `wasi:io`, and `wasi:http` can then be written in Kotlin. Preview 3 is the natural fit for Kotlin coroutines once `future` and `stream` are in the ABI. See [WASI releases](https://wasi.dev/releases) for the current version matrix.

## Memory model

Core WebAssembly memory is a bounds-checked, byte-addressable **linear memory** whose size is measured in pages of 64 KiB ([W3C Wasm 2.0](https://www.w3.org/TR/wasm-core-2/), [runtime structure](https://webassembly.github.io/spec/core/exec/runtime.html)). A module may declare a minimum and optional maximum; `memory.grow` extends the memory in page units or returns `-1`. Loads and stores outside the current bound trap. The [multi-memory](https://github.com/WebAssembly/multi-memory) and [memory64](https://github.com/WebAssembly/memory64) proposals relax the “one i32-addressed memory” assumption and should be designed for, but they are not required for MVP.

KWA should treat linear memory as an explicit runtime resource, not as ordinary Kotlin `ByteArray` traffic on the hot path if that fights the Kotlin/Native allocator or introduces hidden copies. A practical design:

- Back each memory with a reserved address range that can grow up to the declared maximum without moving, if the host OS allows it; fall back to a relocatable buffer plus updated base pointers.
- Enforce bounds on every load, store, and host-function access.
- Expose a typed host view for WASI and embedding (read/write at a guest address, bounce buffers only when a Kotlin API requires a managed array).
- Support `shared` memories when threads land, with the atomic operators from the [threads proposal](https://github.com/WebAssembly/threads).

Tables, globals, and the operand stack are separate from linear memory. Locals and stack slots hold Wasm value types (`i32`, `i64`, `f32`, `f64`, and later `v128` and references). They must not be confused with Kotlin local variables, even when the interpreter itself is written in Kotlin.

## GC interop

There are three heaps in play, and they must not be treated as one:

1. **Wasm linear memory.** Unmanaged bytes. The guest owns the layout. The host may read and write it, but the Kotlin/Native GC should see only the backing allocation, not interior guest pointers, as managed objects.
2. **Kotlin/Native heap.** [Tracing CMS by default since Kotlin 2.4.0](https://kotlinlang.org/docs/native-binary-options.html), with a paged allocator and a shared heap visible from every thread ([memory manager docs](https://kotlinlang.org/docs/native-memory-manager.html)). Host objects, runtime metadata, decoded modules, and WASI state live here.
3. **WasmGC heap.** The [GC proposal](https://github.com/WebAssembly/gc) adds typed `struct` and `array` objects and `ref` values that are *not* linear-memory addresses. [Kotlin/Wasm requires WasmGC](https://kotlinlang.org/docs/wasm-configuration.html) and has used the current proposal since Kotlin 1.9.20. A runtime that wants to execute Kotlin/Wasm modules has to implement this heap, not only linear memory.

Interop rules to settle early:

- **No raw guest pointers into the KN heap.** A host object passed to the guest is an opaque `externref` (or a WasmGC wrapper) whose lifetime is rooted for as long as the guest can reach it.
- **Linear-memory views are borrowed.** Pin or copy when calling a Kotlin API that might relocate, then release the view. Do not store a raw pointer to a relocatable backing store across a safepoint if the implementation may move it.
- **WasmGC vs KN GC.** Two collectors need a shared root set and a story for cycles that cross the boundary. Options range from “WasmGC objects never hold KN refs” (simplest, copies at the edge) to a unified marking interface. The Component Model’s current canonical ABI still lowers many values through linear memory, which means extra copies for WasmGC languages; a GC-aware canonical ABI is still a pre-proposal ([component-model#525](https://github.com/WebAssembly/component-model/issues/525)), and Kotlin/Wasm maintainers have been part of that discussion.
- **Finalizers and weak refs.** WASI resources (file descriptors, polls) must close if a host handle is dropped. Weak refs in either heap must not resurrect the other heap’s objects unsafely.

MVP can run non-GC modules (C, Rust, Zig, and classic WASI command modules) with only linear memory and `externref`. WasmGC is a milestone of its own, and it is the gate for Kotlin/Wasm guests.

## Calling conventions and host/guest ABI

Core Wasm is a stack machine with a concrete function type: parameters and results are a sequence of value types, including [multi-value](https://github.com/WebAssembly/spec/blob/main/proposals/multi-value/Overview.md). There is no hidden platform register convention inside the module. The runtime defines how those values appear:

- **In the interpreter:** register frames (parameters, locals, constants and one register per operand stack height) on one value stack, plus a call stack of return positions and caller frames. A call passes the base of its argument registers, which becomes the callee's frame base. Direct `call` uses a known function index; `call_indirect` checks the table entry against the expected type and traps on mismatch or a null element.
- **At the host boundary:** a Kotlin function type for each import and export, with an explicit mapping of `i32`/`i64`/`f32`/`f64` to Kotlin primitives, and of references to a small set of handle types. Multi-value results should be first-class (a small value list or generated wrapper), not collapsed through side-effect memory unless the chosen ABI requires it.
- **WASI preview 1:** the classic core-module ABI — integers, buffer pointers, and lengths in linear memory, plus an implicit file-descriptor table. The host must bounds-check every pointer/length pair.
- **Component Model canonical ABI:** WIT types are lifted and lowered to core Wasm. Values that fit are passed as flat core parameters; larger values go through linear memory, and multiple results may use an out-pointer ([canonical ABI](https://component-model.bytecodealliance.org/advanced/canonical-abi.html)). This is the ABI for WASI 0.2+.

Traps (out-of-bounds, unreachable, divide by zero, indirect-call type errors, stack exhaustion) are not Kotlin exceptions until they cross a host call that chooses to turn them into one. The engine should have a single trap path that unwinds guest frames and reports a structured error. Kotlin exceptions thrown by a host function must be translated into a defined ABI: either a trap, a WASI `errno`, or, once implemented, a Wasm exception.

## Toolchain setup

KWA’s *host* toolchain is Kotlin/Native. KWA’s *guest* toolchain is whatever produces Wasm. Both need to be documented and tested, because the runtime has to run output from more than one compiler.

**Host: Kotlin/Native.** The Kotlin/Native compiler (`konanc` / the `org.jetbrains.kotlin.multiplatform` Gradle plugin with native targets) lowers Kotlin to LLVM bitcode and links a native executable or library for macOS, Linux, Windows (MinGW), Android NDK, and Apple mobile targets ([overview](https://kotlinlang.org/docs/native-overview.html)). Development can start on macOS and Linux hosts. C interop is the escape hatch for libc, `mmap`, and later for optional engines written in C or Zig. No new host language is required.

**Guest: Kotlin/Wasm, and everyone else.** Kotlin/Wasm is a separate compiler backend with two Gradle targets ([web overview](https://kotlinlang.org/docs/web-overview.html), [DSL reference](https://kotlinlang.org/docs/multiplatform/multiplatform-dsl-reference.html)):

- `wasmJs` — browsers and Node.js, JS interop, Compose Multiplatform on the web. Needs WasmGC and, by default, the *legacy* exception-handling proposal ([configuration](https://kotlinlang.org/docs/wasm-configuration.html)).
- `wasmWasi` — standalone runtimes. Supports [WASI 0.1 today](https://kotlinlang.org/docs/wasm-wasi.html); uses the *new* exception-handling proposal by default. Kotlin 2.4.20 added a `wasmtime()` execution environment in the Gradle plugin ([What's new in 2.4.20](https://kotlinlang.org/docs/whatsnew2420.html)), alongside the existing Node.js tasks. Deno and WasmEdge appear in the official template as custom tasks.

LLVM shows up twice, in different roles: Kotlin/Native uses LLVM to build *KWA itself*; some guests (Rust, C/C++, Zig) use LLVM (often via LLD’s Wasm backend or wasi-sdk) to build *modules that KWA runs*. KWA does not need to embed LLVM in the MVP interpreter. An LLVM-based AOT backend is an option later, similar to Wasmer’s LLVM compiler, and should be compared against a simpler native lowering first.

A practical developer setup: [mise](https://mise.jdx.dev/) with the versions in [`mise.toml`](mise.toml) (`mise install`, then `mise run` for the tasks), the official [spec](https://github.com/WebAssembly/spec) and [wasi-testsuite](https://github.com/WebAssembly/wasi-testsuite) checkouts, `wasm-tools` for inspect/validate/convert, and Wasmtime for differential tests. The pinned versions and the reason each tool is here are in [toolchain.md](toolchain.md). wasi-sdk, Rust `wasm32-wasip1`, and the [Kotlin/Wasm WASI template](https://github.com/Kotlin/kotlin-wasm-wasi-template) provide guest fixtures.

## Testing strategy

Correctness comes before speed. The test pyramid should be automated in CI from the first executable milestone.

- **Spec testsuite.** The official core tests live in [WebAssembly/spec](https://github.com/WebAssembly/spec) under `test/core` (`.wast`). [WebAssembly/testsuite](https://github.com/WebAssembly/testsuite) is a weekly amalgamated mirror, including proposal tests. KWA needs a `.wast` runner: parse (or convert via `wasm-tools`), instantiate, invoke, and match `assert_return`, `assert_trap`, `assert_invalid`, and `assert_malformed`. Gate CI on the MVP subset; widen the set as proposals land. Do not modify upstream tests to make them pass.
- **WASI tests.** Use [WebAssembly/wasi-testsuite](https://github.com/WebAssembly/wasi-testsuite) with a KWA adapter, the same way Wasmtime and WAMR already plug in. Start with preview 1; add 0.2/0.3 suites when those hosts exist. Keep an explicit skip/fail expectation file for known gaps.
- **Differential testing.** For exported functions on generated or corpus modules, compare KWA’s results and traps against a reference engine (Wasmtime is the default candidate; Wasmi or V8 are useful alternates). This is the approach used in [Wasmtime’s `differential` fuzz target](https://github.com/bytecodealliance/wasmtime/blob/main/fuzz/README.md).
- **Fuzzing.** Once the decoder and interpreter are stable, add structure-aware fuzzing (for example [wasm-smith](https://github.com/bytecodealliance/wasm-tools/tree/main/crates/wasm-smith) modules) against validate, instantiate, and execute. Oracles: “does not crash the host”, “matches the reference engine”, and “validated modules never hit an interpreter panic”. Run fuzzing out of process with resource limits.
- **Kotlin/Wasm fixtures.** A small suite of `wasmWasi` programs (hello, file I/O, and later exceptions and WasmGC) built with the official toolchain, so regressions in the guest compiler’s actual output are visible.
- **Unit tests in Kotlin.** Decoder edge cases, bounds checks, ABI lowering, and WASI path sandboxing are cheaper as in-process Kotlin/Native tests than as full `.wast` files.
- **CI.** The Python runners are syntax-checked first. Then Linux x86_64 is the gate; when it is green, macOS (Apple Silicon), Windows and SonarQube Cloud run in parallel. A pull request starts CI once, when it is opened or marked ready for review; a `/ci` comment runs it again. Linux and macOS run the unit tests, the smoke test, the official core tests (interpreted and AOT) and the WASI tests. The Windows job checks the mise tools and Python runners, then runs the native MinGW x64 interpreter and common WASI tests. Its Gradle XML must prove that the tests ran without skips. Windows embedders can use host clocks and system randomness; Windows CLI, host files and streams, and AOT are not supported. Expand, don’t shrink, the required set.

## Phased roadmap

Milestones are sequential for the critical path; later phases can overlap once tests are in CI.

| Phase | Milestone | Exit criteria |
| --- | --- | --- |
| 0 | Skeleton | Kotlin/Native CLI that loads a module, rejects malformed binaries, and prints exports. Project layout, CI, and a README that matches the code. |
| 1 | MVP interpreter | Integer and floating-point MVP (plus the post-MVP features the spec tests now treat as baseline: bulk memory, sign extension, non-trapping float-to-int, mutable globals, multi-value). Linear memory, globals, tables, direct and indirect calls, traps. Official `test/core` passing for that subset. |
| 2 | WASI preview 1 | Command-style modules run: args, env, clocks, stdin/stdout, a sandboxed filesystem, random. `wasi-testsuite` preview 1 green except for a documented skip list. |
| 3 | Host embedding | A stable Kotlin API to define imports, call exports, and read memory. Basic fuel/resource limits. First Kotlin/Wasm `wasmWasi` fixtures passing on KWA. |
| 4 | Exceptions and SIMD | New exception-handling proposal (`try_table` / typed exceptions) and `v128` SIMD, so modern `wasmWasi` output can run without downgrade flags. Relaxed SIMD can follow. |
| 5 | WasmGC and object model | WasmGC structs, arrays, and typed references. Kotlin/Native root-set integration. Enough of the object model, strings, and arrays to run non-trivial Kotlin/Wasm guests. |
| 6 | Threads and async | Shared memory, atomics, and a host thread model; then WASI 0.2/0.3 plus coroutine-friendly `future`/`stream` or an equivalent poll story. |
| 7 | AOT, debug, profile | Ahead-of-time native code, DWARF for guest functions, and a profiler story. JIT only if AOT and the interpreter still leave a gap that measurements justify. |
| 8 | Component Model | WIT, canonical ABI, and a first WASI 0.2 world. Treat as a separate product surface, not as a rewrite of the core engine. |

## Implementation task list

Ordered work items for a working Kotlin/Native WebAssembly runtime. Estimates are rough single-engineer weeks, not a calendar commitment; they should be revised after the first spike. Dependencies use the item ids below.

### T01 — Wasm target in the Kotlin/Native compiler

**Depends on:** none (start here) · **Estimate:** 6 weeks

Build the Wasm compilation and execution *target* as a Kotlin/Native library: binary (and later text) decode, validation to the official type system, and an internal IR the engines can lower. This is the foundation every later item hangs on. It is not a revival of Kotlin/Native’s old `wasm32` code-generation backend and not a fork of `konanc`. Include the module/instance model, types, imports and exports, and a first interpreter loop sufficient to run empty or trivial modules.

### T02 — Linear memory management

**Depends on:** T01 · **Estimate:** 3 weeks

Page-granularity memories (64 KiB pages), `memory.grow`, bounds-checked loads and stores, data-segment initialization, and a host view API that does not leak unchecked pointers. Plan for shared memories and multi-memory without implementing them in this item.

### T03 — Stack and locals

**Depends on:** T01 · **Estimate:** 3 weeks

Operand stack, activation frames, local get/set/tee, parameter passing, and configurable guest stack limits that trap rather than overflow the host stack. Keep Wasm value representation explicit and independent of Kotlin local layout.

### T04 — Direct and indirect calls

**Depends on:** T01, T03 · **Estimate:** 3 weeks

`call`, `call_indirect` (and, later, `return_call` / `return_call_indirect`), funcref tables, type checks, and host-function imports. Instantiation must resolve function imports and run the start function. This item also covers the first host/guest calling convention for MVP value types.

### T05 — WASI syscalls

**Depends on:** T02, T04 · **Estimate:** 5 weeks

Implement `wasi_snapshot_preview1` on Kotlin/Native: arguments and environment, clocks, random, stdio, and a rights-checked filesystem rooted at a sandbox directory. Plug into `wasi-testsuite`. Defer preview 2/0.3 and the Component Model to T20.

### T06 — GC integration

**Depends on:** T02, T07 · **Estimate:** 8 weeks

Bridge the Kotlin/Native CMS collector and the guest heaps: root `externref` handles, define what may be stored in linear memory versus the managed heap, and implement a WasmGC heap (or a clear subset) with barriers and a cross-heap root protocol. See [GC interop](#gc-interop). Kotlin/Wasm guests are blocked on this item.

### T07 — Object model

**Depends on:** T01 · **Estimate:** 4 weeks (overlaps T06)

Runtime representation of guest functions, instances, memories, tables, globals, and — once T06 lands — WasmGC structs and arrays. Includes type canonicalization / recursion groups as required by the GC and function-references proposals. T07 can start its non-GC part in parallel with T02–T04.

### T08 — Strings and arrays

**Depends on:** T02, T06, T07 · **Estimate:** 3 weeks

Guest and host string/array conversions without silent encoding bugs: UTF-8 in linear memory (WASI, Component Model), WasmGC arrays, and Kotlin `String` / array types (UTF-16 by default on Kotlin/Native, optional Latin-1). Bounce through well-tested codecs; do not treat linear memory as a Kotlin `String`.

### T09 — Coroutines and async

**Depends on:** T05, T04 · **Estimate:** 5 weeks

Map guest asynchrony onto Kotlin coroutines without blocking the host event loop. For preview 1 this is mostly a non-blocking host implementation of poll/clocks/fd I/O. For WASI 0.3 it becomes `future` and `stream` in the Component Model. Decide how a guest yield interacts with the KN GC safepoints and with fuel.

### T10 — Exceptions

**Depends on:** T04 · **Estimate:** 4 weeks

Implement the current [exception-handling proposal](https://github.com/WebAssembly/exception-handling) (`try_table`, typed exceptions, tag imports/exports) and a translation path for Kotlin exceptions thrown from host functions. The legacy encoding is not supported ([decision 0008](docs/decisions/0008-exception-handling.md)). `wasmWasi` defaults to the new proposal, so this is required for those guests ([Kotlin configuration](https://kotlinlang.org/docs/wasm-configuration.html)).

### T11 — SIMD

**Depends on:** T01, T03 · **Estimate:** 3 weeks

The 128-bit [SIMD proposal](https://github.com/WebAssembly/simd): `v128` values, lane operations, and alignment rules. Lower to Kotlin/Native primitives first (correctness), then to host SIMD via cinterop or compiler intrinsics if measurements warrant it. [Relaxed SIMD](https://github.com/WebAssembly/relaxed-simd) is a follow-up, because results may differ across hosts.

### T12 — Threads

**Depends on:** T02, T04, T05 · **Estimate:** 6 weeks

[Threads proposal](https://github.com/WebAssembly/threads): shared linear memory, atomics, `wait` / `notify`. Then a host story for actually spawning workers (the core proposal does not create threads by itself; `wasi-threads` or a custom embedder API does). Interact carefully with Kotlin/Native’s shared heap and CMS: guest atomics must not bypass host safepoints in an undefined way.

### T13 — Debug info

**Depends on:** T01, T03 · **Estimate:** 5 weeks

Consume and, for AOT, emit DWARF for Wasm according to the [tool conventions](https://github.com/WebAssembly/tool-conventions/blob/main/Debugging.md). Support source-location mapping, function names (`name` custom section), and enough local/stack inspection to step through guest code in LLDB or a small built-in debugger. Treat this as best-effort until the engine’s frame representation is stable — that is also Wasmtime’s current posture for native DWARF.

### T14 — Test suite and CI

**Depends on:** T01 (then grows with every later item) · **Estimate:** 3 weeks to stand up, ongoing

Wire unit tests, the official `.wast` core suite, `wasi-testsuite`, and a Wasmtime differential smoke test into CI on macOS (Apple Silicon) and Linux x86_64. Add fuzzing after T03–T04. Keep a machine-readable skip list. Upstream spec and Kotlin tests are never patched to pass. See [Testing strategy](#testing-strategy).

### Additional items

| ID | Item | Depends on | Estimate | Description |
| --- | --- | --- | --- | --- |
| T15 | Instantiation, linking, tables, globals | T01, T02, T04 | 3 weeks | Data/element segments, start function, multi-module linking, table grow/init/copy. Parts land naturally with T01–T04; this item tracks leftovers and tests. |
| T16 | Traps, fuel, resource limits | T03, T04 | 2 weeks | Structured traps, instruction or fuel metering, memory and table caps, and a hard host-stack guard. Needed before untrusted guests. |
| T17 | AOT compilation | T04, T14, T11 optional | 8 weeks | Lower validated IR to native code (via LLVM or a simpler emitter), with a cacheable object format and a fallback to the interpreter for unsupported opcodes. |
| T18 | JIT compilation | T17 | 8 weeks | Baseline or optimizing JIT for hot functions. Only start if AOT plus interpreter still miss a measured target. |
| T19 | Performance profiling | T04, T17 helpful | 3 weeks | Host profilers (Instruments, perf, sample) plus guest-aware stacks: how a sample in engine code maps back to a Wasm function. Instruction counters and a simple `--profile` report for the CLI. |
| T20 | Component Model and WIT | T05, T08 | 8 weeks | WIT parser or `wasm-tools` interop, canonical ABI lift/lower, component instantiate, and a first WASI 0.2 world. Prerequisite for preview 2/0.3 and cross-language composition. |
| T21 | Reference types and multi-memory | T02, T07 | 3 weeks | `externref` / `funcref` beyond the MVP subset, `table` of references, and more than one memory per module. |

## Open questions / research

These are investigative items, not committed design. Each should end in a short written recommendation before the related implementation task starts.

**Existing runtimes.** KWA should learn from, and test against, the current engines rather than invent a stack in a vacuum:

- [Wasmtime](https://wasmtime.dev/) (Bytecode Alliance, Rust, Cranelift; Winch as a fast baseline compiler). Broad proposal coverage: SIMD, tail calls, GC, and exception handling are Tier 1; threads are Tier 2 with known shared-memory gaps; native DWARF is best-effort ([proposal tiers](https://docs.wasmtime.dev/stability-wasm-proposals.html), [support tiers](https://docs.wasmtime.dev/stability-tiers.html)). Strong fuzzing story. The default differential-test oracle and the quality bar to compare against.
- [Wasmer](https://wasmer.io/) — multiple compilers (Singlepass, Cranelift, LLVM) plus engine backends such as V8. SIMD and threads vary by compiler; tail calls are listed for LLVM only; exceptions are complete on Cranelift/LLVM ([feature matrix](https://docs.wasmer.io/runtime/features)). Useful as a model for pluggable engines.
- [WAMR](https://github.com/bytecodealliance/wasm-micro-runtime) (bytecodealliance) — small interpreter and AOT/JIT, aimed at embedded and constrained hosts ([features](https://wamr.gitbook.io/document/wamr-in-practice/features)). A relevant size/complexity comparison if KWA ever cares about tiny binaries.
- [wasm3](https://github.com/wasm3/wasm3) — a compact interpreter. Good baseline for “how small and how simple can a correct interpreter be.” Not a feature leader (no fixed-width SIMD; threads are essentially atomics, not a full scheduler).
- [WasmEdge](https://wasmedge.org/) — interpreter and AOT, with a wide proposal matrix: SIMD, tail calls, GC, and exception handling on by default in recent versions; threads opt-in; Component Model still loader/validator-only ([proposals](https://wasmedge.org/docs/start/wasmedge/extensions/proposals/)). Also a supported Kotlin/Wasm WASI runner in the official template.

Research output: a comparison table (proposals, execution modes, embedding API, license, test infrastructure) and a decision on what KWA will *not* try to clone in the first year.

**Component Model and WIT.** Is the first production interface preview 1 only, with components as a later adapter, or should the embedding API look like components from the start? How much of canonical ABI should be written in Kotlin versus delegated to `wasm-tools` / a C library? Watch the WasmGC canonical-ABI work ([component-model#525](https://github.com/WebAssembly/component-model/issues/525)) before promising zero-copy component calls for Kotlin/Wasm guests.

**SIMD.** Interpreter correctness first, or early lowering to host SIMD? Which minimum host ISA (Apple Silicon NEON, x86_64 SSE2 vs AVX) is worth supporting in AOT? How to test relaxed SIMD without over-fitting to one CPU?

**Threads.** Shared-everything vs. “one store, many guests”? How do Kotlin/Native workers, CMS marking, and Wasm `memory.atomic.wait` interact? Is `wasi-threads` worth implementing, or is a custom embedder API enough until WASI 0.3 async lands?

**Exception handling.** Answered by [decision 0008](docs/decisions/0008-exception-handling.md): only the new proposal, and only an explicit `GuestException` of a host function can be caught by the guest. Open: should the decoder translate the legacy encoding if a guest that matters still uses it?

**Tail calls.** The [tail-call proposal](https://github.com/WebAssembly/tail-call) (`return_call`, `return_call_indirect`) is required for some language runtimes and is Tier 1 in Wasmtime. An interpreter can implement it without host-stack growth; an AOT path must not burn host frames per bounce. When does KWA guarantee O(1) tail-call stack use? The interpreter does since [decision 0008](docs/decisions/0008-exception-handling.md); functions with tail calls are not compiled ahead of time yet.

**DWARF and debugging.** Source maps vs. native DWARF vs. a Wasm-level debugger API (Wasmtime is splitting “native DWARF for LLDB” from a guest-debug instrumentation API). What is the minimum useful story for Kotlin/Wasm guests, whose toolchain may already emit DWARF or name sections?

**Performance profiling.** Which tools work on a Kotlin/Native binary today (Instruments signposts already exist for the KN GC; Linux perf; sampling profilers), and how do we annotate guest function names so profiles are readable? Is instruction-level fuel a good enough first profiler?

**AOT vs interpreter vs JIT.** Suggested default: a correct interpreter is mandatory (tests, fallback, tiny modules). AOT is the second engine, because Kotlin/Native deployments often look like ahead-of-time CLI or service binaries. A JIT is optional and must earn its complexity against measured AOT gaps. Winch/Cranelift (Wasmtime), Singlepass/LLVM (Wasmer), and WAMR’s AOT are the designs to study.

**Other open technical questions.**

- Fuel and deterministic limits for untrusted modules.
- 32-bit vs 64-bit memories; whether memory64 is in scope in the first year.
- Multi-module linking and whether the Component Model replaces ad-hoc static linking.
- How much of the official JS/HTML API tests (if any) matter for a native-only runtime.
- Compatibility policy: which Kotlin/Wasm compiler versions and WASI snapshots KWA claims to run.
- Whether a C embedding ABI is required, or Kotlin-only is enough for v1.

## References

- Kotlin/Native: [overview](https://kotlinlang.org/docs/native-overview.html), [memory manager](https://kotlinlang.org/docs/native-memory-manager.html), [binary options (GC)](https://kotlinlang.org/docs/native-binary-options.html), [LLVM passes](https://kotlinlang.org/docs/native-llvm-passes.html)
- Kotlin/Wasm: [overview](https://kotlinlang.org/docs/wasm-overview.html), [WASI tutorial](https://kotlinlang.org/docs/wasm-wasi.html), [configuration and proposals](https://kotlinlang.org/docs/wasm-configuration.html), [web targets](https://kotlinlang.org/docs/web-overview.html), [Gradle DSL](https://kotlinlang.org/docs/multiplatform/multiplatform-dsl-reference.html), [2.4.20 Wasmtime support](https://kotlinlang.org/docs/whatsnew2420.html), [KT-64568 (WASI 0.2)](https://youtrack.jetbrains.com/issue/KT-64568), [WASI template](https://github.com/Kotlin/kotlin-wasm-wasi-template)
- WebAssembly: [Wasm 2.0 (W3C)](https://www.w3.org/TR/wasm-core-2/), [living core spec / runtime](https://webassembly.github.io/spec/core/exec/runtime.html), [official tests](https://github.com/WebAssembly/spec/tree/main/test), [amalgamated testsuite](https://github.com/WebAssembly/testsuite), [GC](https://github.com/WebAssembly/gc), [SIMD](https://github.com/WebAssembly/simd), [threads](https://github.com/WebAssembly/threads), [exception handling](https://github.com/WebAssembly/exception-handling), [tail call](https://github.com/WebAssembly/tail-call), [debugging conventions](https://github.com/WebAssembly/tool-conventions/blob/main/Debugging.md)
- WASI and components: [WASI](https://github.com/WebAssembly/WASI/), [releases](https://wasi.dev/releases), [preview 1 (wasi-0.1 branch)](https://github.com/WebAssembly/WASI/tree/wasi-0.1), [wasi-testsuite](https://github.com/WebAssembly/wasi-testsuite), [canonical ABI](https://component-model.bytecodealliance.org/advanced/canonical-abi.html), [GC canonical ABI discussion](https://github.com/WebAssembly/component-model/issues/525)
- Runtimes: [Wasmtime proposals](https://docs.wasmtime.dev/stability-wasm-proposals.html), [Wasmtime fuzzing](https://github.com/bytecodealliance/wasmtime/blob/main/fuzz/README.md), [Wasmer features](https://docs.wasmer.io/runtime/features), [WAMR features](https://wamr.gitbook.io/document/wamr-in-practice/features), [wasm3](https://github.com/wasm3/wasm3), [WasmEdge proposals](https://wasmedge.org/docs/start/wasmedge/extensions/proposals/)
