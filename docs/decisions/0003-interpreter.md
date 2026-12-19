---
title: "0003. The interpreter"
tags:
  - kwa
  - adr
---

# 0003. The interpreter

The code representation chosen here (option 2, stack code) was replaced by register code in
[[0004-register-bytecode|decision 0004]]; the rest stands.

## Context

T01.3 closes T01 with the first execution engine. The README asks for an interpreter first (AOT
and JIT later, tasks T17 and T18) that passes the official core tests, and for a single trap path.
The decoded instruction model (decision 0002) is a list of objects with nested `block`/`end`
markers, written for the validator, not for execution.

Constraints: Kotlin/Native only, no new dependencies, every target the build has (macOS arm64,
Linux x86_64), and code that later engines can reuse (the instance model, traps, the host API).

## Options

**Code representation**

1. Interpret the decoded `Instruction` objects directly. No compile step, but every instruction is a
   type check on a sealed hierarchy, and each branch has to find its `end` by scanning or through a
   side table keyed by position.
2. Compile each function body once into a flat `IntArray` of opcodes and immediates with branch
   targets resolved. One extra pass, compact code, and dispatch on an `Int`.
3. A register-based IR (as wasm3 or Wasmtime's Pulley do). Faster, but a much larger compiler, and
   it would be rewritten anyway once AOT arrives.

**Values**

1. One typed `Value` object per stack slot: simple, but every operation allocates.
2. Untyped 64-bit `Long` slots, with references as indices into the store. No allocation, free
   reinterpretations, NaN payloads preserved by construction.

**Calls**

1. Recursive: each guest call is a Kotlin call. Simple, but guest recursion depth is bounded by the
   native stack, and running out of it crashes the process.
2. An explicit call stack inside one loop. Guest depth is a counted, configurable limit.

**Memory**

1. A Kotlin `ByteArray`, copied on growth. Safe, portable, bounded by the array size (2 GiB).
2. A reserved native address range (`mmap`) that grows in place, as the README's memory model
   suggests. Faster growth and room for 4 GiB, but platform code and manual lifetime management.

## Decision

Option 2 for the code (flat `IntArray`, compiled lazily on the first call), untyped `Long` slots,
an explicit call stack, and a `ByteArray` memory.

- Branches use a runtime label stack (height, arity, continuation). The compiler bounds the operand
  and label depth of each function from its instructions, so stacks are grown once per call and the
  loop never checks their capacity on a push.
- A function's own body has a label whose continuation is the final `return`, so a branch to it and
  `return` share one path.
- Traps are one exception type, `Trap`, with a `TrapKind` whose message is the official tests'
  wording. Link failures are `LinkException`.
- The store is the unit of sharing: function addresses and extern handles index into it.
- `kwa script` executes the official tests' commands in one process per script; `scripts/spec.py`
  writes the script from the JSON that `wasm-tools json-from-wast` produces (decision 0002), so no
  JSON parser is needed in Kotlin.

## Consequences

- All 23 998 executing commands of the `wg-2.0` core tests outside `simd/` pass, together with the
  1 126 module instantiations (25 241 commands in total).
- A memory holds at most 32 767 pages (just under 2 GiB) instead of 65 536. A module that asks for
  more at instantiation fails with `resource limit exceeded`; `memory.grow` returns -1, which the
  specification allows. Moving to a reserved address range (task T02) lifts this.
- `memory.grow` copies the memory. Fine for tests and small guests; T02 replaces it.
- No fuel or timeouts yet (task T16): an endless guest loop never returns.
- The interpreter is single-threaded and the store is not thread-safe (threads are task T12).
- The `IntArray` code and the slot layout are internal and may change freely; AOT (T17) will start
  from the decoded instructions or from this IR, whichever is simpler then.
