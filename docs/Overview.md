---
title: Overview
tags:
  - kwa
  - overview
---

# Overview

KWA is a WebAssembly runtime written in Kotlin and compiled to native binaries with
Kotlin/Native. It runs WebAssembly modules; it does not compile Kotlin to WebAssembly (that is
Kotlin/Wasm). It consists of a runtime library, which an embedder can depend on, and a small
command-line tool, `kwa`.

## Who it is for

- Kotlin/Native programs that want to load and call WebAssembly modules through a Kotlin API
  ([[execution#Embedding API|embedding API]], [[wasi#Embedding|WASI embedding]]).
- Anyone who wants to run a module or a WASI preview 1 command from the command line
  ([[usage#Commands|commands]]).

## What works today

- **Decoding.** WebAssembly 2.0 binaries without SIMD, plus exception handling and tail calls; malformed input is rejected with a reason
  and a byte offset. See [[decoder]].
- **Validation.** Modules are checked against the specification's type system. See
  [[validation]].
- **Execution.** An interpreter over register bytecode with fused instructions: instantiation,
  linking, calls, tail calls, memory, tables, globals, exceptions and traps, with an optional gas limit,
  memory cap and table cap per store. See [[execution]].
- **Ahead-of-time compilation.** `kwa compile` lowers a module to LLVM IR, builds a shared
  library with clang and writes a `.cwasm` artifact that `kwa run --allow-precompiled` loads.
  Functions the compiler does not support stay in the interpreter. See [[aot]].
- **WASI preview 1.** `kwa run` runs WASI commands with host or in-memory directories,
  environment variables and arguments. See [[wasi]].
- **Tests.** Unit tests, a smoke test of the built executable, the official WebAssembly core
  tests outside `simd/` (interpreted and compiled ahead of time), the official WASI preview 1
  tests and a guest program compared with wasmtime. See [[usage#Tests|tests]].

The CLI, AOT and all WASI host services run on Apple Silicon macOS and x86_64 Linux. On Windows x64
(MinGW) only the embeddable interpreter runs, with common WASI, the in-memory file system, and host
clocks and randomness; the CLI, host files and streams, and AOT are not available there.

## What is planned

The README's [phased roadmap](../README.md#phased-roadmap) and
[implementation task list](../README.md#implementation-task-list) hold the plan. Not implemented
yet, among others:

- SIMD (`v128`), task T11; `simd/` is the one entry of `testdata/spec-skip.txt`.
- WasmGC (T06, T07), threads (T12).
- The Component Model, WASI preview 2 and `wasi:http` (T20); the steps are in
  [[wasi#Preview 2, the Component Model and `wasi:http`|wasi.md]].
- A JIT (T18), debug information (T13) and profiling (T19).

Kotlin/Wasm guests need WasmGC, so they are not supported yet beyond what a plain preview 1 module
needs. Exceptions work in the encoding `wasmWasi` uses by default; the legacy encoding of `wasmJs` is
not supported ([[0008-exception-handling|decision 0008]]).

## Dependencies

The runtime library has no library dependencies; the only Gradle packages are the Kotlin
Multiplatform plugin and `kotlin-test` (see [toolchain.md](../toolchain.md)). KWA does not depend
on another pyrlyn project. The official test suites are Git submodules under `third_party/`.
