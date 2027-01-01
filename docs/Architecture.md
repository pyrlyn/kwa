---
title: Architecture
tags:
  - kwa
  - architecture
---

# Architecture

This note describes the components that exist in the code today. The intended layering,
including the parts that are not built yet (WasmGC heap, host GC bridge, Component Model), is in
the README's [architecture overview](../README.md#architecture-overview); when the two disagree
about intent, the README wins.

## Pipeline

A module goes through four stages: decode, validate, instantiate, execute. Each stage may assume
what the previous one checked.

```mermaid
flowchart TB
  WASM[".wasm bytes"] --> DEC["kwa.binary<br/>decodeModule"]
  DEC --> MOD["kwa.module<br/>Module"]
  MOD --> VAL["kwa.validation<br/>validateModule"]
  VAL --> INST["kwa.execution<br/>Store.instantiate"]
  INST --> COMP["Compiler<br/>stack code to register code"]
  COMP --> INT["Interpreter"]
  VAL --> EMIT["kwa.execution.aot<br/>LlvmEmitter"]
  EMIT --> CLANG["clang<br/>shared library"]
  CLANG --> ART[".cwasm artifact"]
  ART --> LOAD["loadArtifact<br/>dlopen"]
  LOAD --> INST
  INST --> NAT["Native functions"]
  NAT -.->|"unsupported functions"| INT
  WASI["kwa.wasi<br/>Wasi host functions"] --> INST
  CLI["cli<br/>kwa command"] --> DEC
  CLI --> WASI
```

1. **Decode.** `decodeModule(bytes)` in `kwa.binary` turns bytes into a `kwa.module.Module`, or
   throws `ModuleDecodeException` with a reason and a byte offset. It checks the shape of the
   binary only. See [[decoder]].
2. **Validate.** `validateModule(module)` in `kwa.validation` checks indices and types, or throws
   `ModuleValidationException`. See [[validation]].
3. **Instantiate.** `Store.instantiate(module, imports)` in `kwa.execution` links imports through
   an `ImportResolver`, allocates tables, memories and globals, applies element and data
   segments and runs the start function. It does not validate again. A `Store` owns every
   function, table, memory and global instance; instances that link against each other share
   one store.
4. **Execute.** `ModuleInstance.invoke(name, arguments)` calls an export. The first call of a
   function translates its stack code into register code (`Compiler.kt`), which the
   `Interpreter` runs. See [[execution#How it works|how the interpreter works]].

## Execution engines

- **Interpreter.** Always present and the default. Register bytecode in a flat `IntArray`, fused
  instructions, all frames on one value stack with an explicit call stack, so guest recursion
  does not use the native stack. Reasons and alternatives: [[0003-interpreter]],
  [[0004-register-bytecode]], [[0005-operand-variants-and-limits]].
- **Native code.** Kotlin/Native cannot generate machine code at run time, so the AOT compiler
  writes LLVM IR, lets clang build a shared library, and the runtime loads it with `dlopen`.
  The artifact embeds the module, so loading decodes and validates it again and checks the
  header (format version, engine version, target triple, module hash). Functions the compiler
  does not support fall back to the interpreter one by one. Native code does not meter gas, so a
  store with a gas limit refuses precompiled code. See [[aot]] and [[0007-aot-compilation]].

## Traps and limits

Every trap is a Kotlin `Trap` exception with a `TrapKind`. A host function that throws a `Trap`
traps the guest; one that throws a `HostExit` stops the guest and reaches the caller of `invoke`
unchanged; one that throws a `GuestException` throws an exception the guest can catch; any other
exception becomes a trap of kind `HostFunction`. A guest's own exceptions are looked up in tables of
the compiled functions and reach Kotlin code only when no frame catches them; see
[[execution#Exceptions|exceptions]] and [[0008-exception-handling]]. After a trap the store and
its instances stay usable. `StoreLimits` gives a store a gas budget, a memory cap and a
table cap; see
[[execution#Limits for guests|limits for guests]].

## WASI

`kwa.wasi.Wasi` implements `wasi_snapshot_preview1` as host functions and hands them to
`instantiate` through `Wasi.imports(store, fallback)`. It owns the descriptor table. Every guest
pointer goes through a bounds-checked view of the guest memory, and path resolution is common
code, so the sandbox behaves the same for the in-memory file system and the host one. Clock,
random source, standard streams and file systems are interfaces with in-memory implementations
in common code and host implementations in native code. See [[wasi#How it works|how WASI works]]
and [[0006-wasi-preview1]].

## Source sets

Kotlin Multiplatform builds both modules for `macosArm64` and `linuxX64`. The runtime library
also targets `mingwX64` for an embeddable Windows interpreter. There is no JVM target.

| Source set | Holds |
| --- | --- |
| `commonMain` | Everything that does not touch the operating system: decoder, module model, validator, interpreter, LLVM emitter, artifact format, WASI calls, the in-memory file system, the CLI logic. |
| Runtime `posixMain` | Unix-only AOT (clang, `dlopen`, native bindings) and WASI host filesystem, clocks, random and streams. |
| Runtime `mingwX64Main` | Windows SDK clocks and randomness, plus explicit unsupported AOT operations. The interpreter and in-memory WASI stay common. |
| CLI `nativeMain` | POSIX I/O, WASI host integration and the CLI's `main`. |
| `macosMain`, `linuxMain` | The few calls whose C types differ between the two platforms (`HostStat.kt`), behind `internal expect` functions. |

The CLI keeps its logic in `commonMain` behind the `CliIo` and `WasiHost` interfaces, so the unit
tests run it without files; `Main.kt` in `nativeMain` supplies the POSIX implementations.

See [[Modules]] for the packages and their entry points.
