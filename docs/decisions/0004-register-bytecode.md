---
title: "0004. Register bytecode with fused instructions"
tags:
  - kwa
  - adr
---

# 0004. Register bytecode with fused instructions

Decision [[0005-operand-variants-and-limits|0005]] adds constant operand forms, gas and a memory
cap to this instruction set; the rest stands.

## Context

Decision 0003 chose a flat `IntArray` of stack instructions for the interpreter and left a
register IR for later ("faster, but a much larger compiler"). The runtime research of T22
(`docs/RESEARCH.md`, pull request #6) measured that interpreter 4.6–6.2× behind Wasmtime's Pulley
interpreter and put "a faster interpreter" first among what KWA needs, naming a register IR with
superinstructions, as in Wasmi 0.32 and Pulley, as the step most likely to close the gap. In the
stack code every `local.get`, constant, `local.set`, `block` and
`end` is a dispatch of its own, every operator moves the stack pointer, and branches walk a runtime
label stack.

Constraints: Kotlin/Native only, no new dependencies, the same embedding API and the same single
trap path, and the official core tests must keep passing (25 241 executing commands).

## Options

1. **Keep the stack code, add superinstructions** for frequent sequences (`local.get; local.get;
   i32.add`). Small change, but each pattern is a new opcode with stack effects, and the label
   stack, the stack pointer and the `local.set` copies stay.
2. **Register code translated in one pass from the stack code** (Wasmi's approach). Operand stack
   heights are static after validation, so each height gets a register; `local.get` and constants
   are tracked at compile time and read in place; control flow is resolved to jumps with moves.
   The fusions of option 1 come almost for free, because operands are already registers.
3. **A register allocator over an SSA form** (Cranelift-style, as Pulley gets from Cranelift).
   Fewer moves, but a compiler several times larger, and it is what an AOT backend (T17) would
   build anyway.

**Dispatch** stays one `when` over the opcode. wasm3's threaded tail calls and computed goto have no
counterpart in Kotlin/Native, and a function-pointer table per opcode would add a call per
instruction.

## Decision

Option 2.

- Register layout of a frame: parameters, other locals, the function's constants (at most
  `MAX_CONSTANT_REGISTERS`, 64, copied in on entry), then one register per operand stack height.
  The frame size is known at compile time.
- The compiler models the operand stack as "which register holds this value". A value read from a
  local stays a reference to that local until the local is written; before that write, the value is
  copied to its own register. At block, loop and `if` entry and at `else` and `end`, every value is
  in its own register, so all paths into a label agree on where values are. This is what makes the
  translation one pass with no fix-ups beyond branch targets.
- Fused forms: every operator takes register operands; an operator followed by `local.set` or
  `local.tee` writes the local; `i32.add`/`i32.sub` and fitting `i64.add`/`i64.sub` of a constant
  take an immediate; every integer comparison and `eqz` followed by `br_if` or `if` becomes one
  compare-and-branch; the common loads and stores take the address register and the constant
  offset; a single result returns from any register.
- Branches carry values by moves into the target's result registers. There is no label stack at
  run time. Code after an unconditional branch is not compiled.
- Calls pass the base of the consecutive argument registers, which becomes the callee's frame base,
  so arguments are not copied; results come back at the same place.
- The instruction set is internal; `disassemble` prints it for tests and debugging.

## Consequences

- On an M3 Max the counting loop is 7.6× faster (12 Wasm instructions become 4 register
  instructions), `fib` 2.3–2.4×, BLAKE3 and JSON 3.1×; KWA is 1.3–1.9× behind Pulley instead of
  4.1–5.2×. Numbers in [[execution#Speed|execution.md]].
- The official core tests pass unchanged (25 241 executing commands, 0 failures).
- The compiler is larger: one pass with a compile-time stack model, about 1 200 lines with the
  opcode table, against 400. The code has no `local.get`, constant, `block`, `loop` or `end`
  instructions, but up to four operands per instruction.
- Frames are larger than the live values need: one register per stack height, plus the constants.
  A function with many distinct constants loads the ones past 64 with `const` instead.
- Values that a write to their local forces into their own register, and the result moves at merge
  points, are extra moves an SSA allocator (option 3) would avoid. If profiles show them, T17's IR
  is the place to fix them, and this code can be generated from it.
- The next interpreter steps of the research (operand variants for registers vs. constants,
  memory and gas limits, fuel) build on this instruction set rather than on the stack code.
