---
title: "0007. Ahead-of-time compilation through LLVM IR and a loadable library"
tags:
  - kwa
  - adr
---

# 0007. Ahead-of-time compilation through LLVM IR and a loadable library

## Context

Task T17 asks for ahead-of-time compilation: compile a module once to native code, save it as an
artifact, and later load and run it without interpreting it, as `wasmtime compile` and
`wasmtime run --allow-precompiled` do. The interpreter's register code (decisions 0004 and 0005)
is 2× behind Wasmtime's Pulley interpreter on calls and 10–100× behind native code.

Constraints:

- KWA is Kotlin/Native. It has no run-time code generation: no way to write machine code into
  executable memory and call it short of writing an assembler, an encoder and a register allocator
  per target in Kotlin.
- No new library dependencies, nothing installed beyond what the build machines already have
  (Xcode's clang on macOS, the distribution's clang on the CI Linux runner, and the LLVM that
  Kotlin/Native itself downloads into `~/.konan`).
- Unsupported functions must keep working, in the interpreter.
- The official core tests must stay at 0 failures in the interpreter.

## Options

**Code generator.**

1. **Own machine-code emitter** (a baseline compiler like Winch or wasm3's AOT): two instruction
   encoders (AArch64, x86-64), register allocation, relocations, a Mach-O and an ELF writer or an
   executable-memory loader (which on macOS also needs `MAP_JIT` and signing rules). Many weeks of
   work and a large surface for miscompilations before it beats an interpreter.
2. **Emit C and compile it with clang** (wasm2c). Simple, but C has undefined behaviour in exactly
   the places Wasm has none (shifts, signed overflow, float-to-int conversion, NaN bits), so every
   operator needs a guarded helper, and the compiler still has to be present.
3. **Emit LLVM IR as text and compile it with clang.** LLVM IR has Wasm's semantics nearly
   one-to-one: wrapping arithmetic, `fshl`/`fshr` for rotations, `roundeven`, `fptosi.sat`, explicit bit casts. The text format needs no library and LLVM does
   the optimization (`-O2`). It needs clang at compile time only.
4. **Link against libLLVM** through cinterop. A new native dependency, and the C API is large;
   rejected under the no-new-dependencies rule.

**Input to the emitter.**

1. The interpreter's register code: already lowered, but shaped for dispatch (fused instructions,
   constant pools, stubs) and would tie the AOT compiler to the interpreter's encoding.
2. **The validated structured instruction lists** of the decoder: block structure intact, which
   maps directly onto LLVM basic blocks.

**Loading.** Kotlin/Native can call C functions through pointers (`CFunction`), and POSIX `dlopen`
is available in `platform.posix`. A shared library inside the artifact, written to a file and
opened with `dlopen`, needs nothing else.

**Traps.** Native code cannot throw a Kotlin exception, and unwinding through C frames is not
supported. Either `setjmp`/`longjmp` (not exposed by Kotlin/Native, unsafe across Kotlin frames) or
**a trap code in a context slot that every caller checks after a call**.

## Decision

- Lower every function the emitter supports from the validated instruction list to LLVM IR text
  (`LlvmEmitter`), build a shared library with `clang --target=<triple> -O2 -shared -fPIC`, and
  pack it with a header and the module into one artifact. Load it with `dlopen(RTLD_NOW |
  RTLD_LOCAL)` and bind `kwa_entry_<index>` symbols to the instance's functions.
- The ABI: a per-instance context of 64-bit slots (memory base, byte size and pages, globals,
  trap code, callbacks, stack limit and budget, a reference to the binding), entry points that take
  and return 64-bit slots, `kwa_abi_version` in the library. Calls to imports, to interpreted
  functions, `call_indirect` and `memory.grow` are callbacks into Kotlin (`staticCFunction`), so
  linking, tables, the store's limits and host functions stay in one place.
- Traps are codes in the context, checked after every call; failures in callbacks are held and
  rethrown by the outermost entry. Calls are `notail` and every function checks
  `llvm.frameaddress` against a stack limit, so recursion traps with `call stack exhausted`.
- A function that uses something the emitter does not support (references, tables, passive data
  segments, several results) stays in the interpreter. Both directions of calls between native and
  interpreted functions work.
- The header holds the format/ABI version, the engine version, the target triple and the SHA-256 of
  the module; a mismatch in any of them refuses the artifact before anything is loaded.
- The library file is deleted right after `dlopen`. A content-addressed cache of library files was
  tried and dropped: macOS caches its signature check by content, so the cache saved nothing.

## Consequences

- Native code for the MVP numeric subset with LLVM's optimizer: on the benchmarks of
  [[aot#Speed|docs/aot.md]] it runs at the speed of Wasmtime's Cranelift code, or faster where
  LLVM optimizes more.
- `kwa compile` needs clang. Running an artifact does not.
- An artifact is tied to one engine version and one target. Any change to the ABI or the layout
  must bump `AOT_ABI_VERSION`.
- Native code does not meter gas: a store with gas refuses precompiled code. Adding metering means
  emitting the same per-run charges as decision 0005 does.
- `call_indirect` costs a callback; inlining the table check into native code is the next step for
  indirect-heavy code.
- Libraries are never unloaded.
- The official core tests also run with every module compiled (`scripts/spec.py --aot`), which keeps
  the emitter honest against the same oracle as the interpreter.
