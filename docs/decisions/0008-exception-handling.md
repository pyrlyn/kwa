---
title: "0008. Exception handling"
tags:
  - kwa
  - adr
---

# 0008. Exception handling

## Context

Task T10 asks for the exception-handling proposal: tags, `try_table`, `throw`, `throw_ref` and
`exnref`, imports and exports of tags, and a rule for Kotlin exceptions that host functions throw.
Kotlin/Wasm's `wasmWasi` target emits this encoding by default. Two questions of the README were
open: new proposal only or the legacy one too, and how to keep a bug in the host from turning into
an exception the guest catches.

Constraints:

- The interpreter keeps all frames of an invocation on one value stack with an explicit call stack
  (decisions 0003 and 0004). Its loop is sensitive to every new arm of its `when` (decision 0005).
- Every value is one 64-bit slot, so an `exnref` cannot be a Kotlin reference in a register.
- The guest is untrusted. It can create exceptions in an endless loop.
- Native code may not have Kotlin exceptions thrown through it (decision 0007).

## Options

**Finding the handler.**

1. A run-time stack of handlers, pushed by `try_table` and popped at its end and at every branch out
   of it. Simple, but every entry costs instructions, and every branch must know how many to pop.
2. **A side table per function**, searched by code position when something is thrown. Entering and
   leaving a `try_table` costs nothing. A throw costs a search per frame.
3. A Kotlin `try`/`catch` in the loop and a Kotlin exception per throw. Every guest frame that
   catches would need its own `execute` call, so guest recursion would use the native stack again.

**What an `exnref` is.**

1. An index into a list of the store that only grows, as `externref` handles work today. A guest that
   uses `catch_ref` in a loop would use up the memory of the host.
2. Reference counts. Every move, overwrite and frame exit of a register would need one, and
   registers have no types at run time.
3. **An index into a list whose unused entries are reused**, found by scanning the frames, tables and
   globals when the list has doubled. Registers have no types, so the scan is conservative.

**Kotlin exceptions from host functions.**

1. Every exception becomes one that `catch_all` catches, as JavaScript engines do. A defect in the
   host would be swallowed by the guest's `catch_all`.
2. **Only an explicit one does.** `GuestException` carries an exception with a tag; everything else
   stays the trap of kind `HostFunction` it is today.

**The legacy encoding** (`try`, `catch`, `rethrow`, `delegate`).

1. Support both, with a second set of instructions in the decoder, the validator and the compiler.
2. **Only the standard one.** The legacy encoding is not part of the WebAssembly specification, and
   Kotlin/Wasm can emit the standard one for its targets.

## Decision

Option 2 for the handler, 3 for `exnref`, 2 for the host and 2 for the encoding.

- `Compiler.kt` emits nothing for a `try_table` and records its clauses in
  `CompiledFunction.handlers`: a range of code positions, the tag, where to go on and the register for
  the first value. Operands below a label are in their own registers from the start of its block on, so
  a handler has nothing to restore.
- The interpreter searches the table of the running frame at the position of the throw and those of
  its callers at the position of their call. A `GuestException` exists only between interpreters: when
  an invocation has no frame left, it passes through the host function or the native code around it.
- Tags are objects of the store, compared by identity, and linked like functions: an import must have
  the same type and come from the same store.
- Traps and `HostExit` are not exceptions. No clause catches them, `catch_all` included.
- The decoder names the legacy encoding in its error, so that a user learns which compiler option is
  wrong instead of reading "illegal opcode".
- `return_call` and `return_call_indirect` are part of this change, because the official tests of
  `try_table` use them. They reuse the running frame, so a chain of tail calls takes constant space in
  the interpreter.
- AOT-compiled modules keep functions with exception instructions or tail calls in the interpreter,
  with a reason each, as other unsupported constructs do.
- The tests come from the proposal's repository, a second submodule, since the pinned `wg-2.0` tag of
  the specification has none.

## Consequences

- Modules without exceptions run the same register code as before; the interpreter's loop has one arm
  more, and `call_indirect` looks its callee up in a function of its own. The effect on speed has not
  been measured yet (see [[execution#Speed]] for how).
- A throw costs time proportional to the clauses of the frames it passes. That is the usual trade:
  exceptions are rare.
- A number in a register that equals an index keeps an unused exception alive until the register
  changes. The list may stay a little larger than needed; a live exception is never dropped.
- Code that throws in a hot loop is not compiled ahead of time. LLVM lowering of exceptions and
  `musttail` calls would be the next step.
- Modules built for the legacy encoding (`wasmJs` by default, older Emscripten output) do not load.
  If one has to run, the decoder can translate the encoding into `try_table`; that needs a new decision.
