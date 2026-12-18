---
title: "0005. Constant operand forms, gas and a memory cap"
tags:
  - kwa
  - adr
---

# 0005. Constant operand forms, gas and a memory cap

## Context

The runtime research (T22, `docs/RESEARCH.md`) lists the interpreter steps after register code
(decision 0004): wasm3's operand variants, and wasm3's resource caps for small devices, a
linear-memory limit below 64 KiB and gas metering in the interpreter loop. wasm3 has every
operation in variants for an operand in a machine register, on the stack, or an immediate, which
removes most of its stack traffic. KWA had no way to stop a guest that loops forever, and no
memory limit below the implementation's 2 GiB.

Constraints: Kotlin/Native only, no new dependencies, the official core tests unchanged (25 241
executing commands, 0 failures), and an unlimited store that does not pay for limits it does not
use.

## Options

**Operand variants.**

1. **wasm3's three variants** (register, stack slot, immediate) for every operator.
2. **Only the immediate variant.** In KWA's register code every operand is a frame register: the
   compiler already resolved "on the stack" and "in a local" to a register number (decision 0004),
   so wasm3's register and stack-slot variants are the same instruction here. What is left is a
   constant operand stored in the code.
3. **None**, since constants already live in registers of their own.

**Gas.**

1. **A check per instruction.** Exact, but a decrement and a branch on every dispatch.
2. **A charge per straight-line run** (wasm3, and Wasmtime's fuel): one `gas n` instruction where a
   run of code starts, charging the whole run.
3. **Wall-clock or epoch interruption** (Wasmtime's epochs): cheap, but not deterministic, and it
   needs a second thread or a timer.

**Memory cap.** A cap per store in bytes, applied when a memory is created and when it grows; or a
cap in pages only. wasm3 lets a memory be smaller than a page, for devices with little RAM.

## Decision

- **Option 2 for operand variants.** Immediate forms for `mul`, `and`, `or`, `xor`, `shl`,
  `shr_s` and `shr_u` (beside the existing `add_imm`), for the twenty integer comparisons, for
  compare-and-branch, and for `i32.store` and `i64.store` of a constant. An `i64` constant takes
  the form only when it fits 32 bits, sign-extended. A constant on the left of a commutative
  operator swaps the operands, and on the left of a comparison swaps the comparison (`lt` ↔ `gt`,
  `le` ↔ `ge`). Shift amounts are masked when compiled.
- **Option 2 for gas**, compiled in only for a store with a gas limit, so unmetered code has no
  `gas` at all. A run starts at the function entry, at every loop header, at every label a branch
  reaches and after every conditional branch; its amount is the number of Wasm instructions in it.
  Gas below zero traps with `TrapKind.OutOfGas` (`out of gas`) and leaves zero; `Store.gas` refills.
- **A cap in bytes per store**, `StoreLimits(maxMemoryBytes, gas)`, with sub-page memories: a cap
  below 64 KiB still lets a one-page memory exist with only that many bytes, as wasm3 does.
  `memory.grow` past the cap returns -1; a memory that starts larger fails with
  `resource limit exceeded`.
- `kwa run --gas <n> --max-memory <bytes>` expose both on the command line.

## Consequences

- The unit tests, `scripts/smoke.sh` and the official core tests pass; the official tests also pass
  with gas metering on (a temporary build with `Long.MAX_VALUE` gas in `kwa script`), which is how
  a stale write after a code-array growth in the metered compiler was found and fixed.
- **The immediate forms are not faster.** On an M3 Max they are 0–6 % slower than decision 0004's
  code (numbers in [[execution#Constant operand forms and gas (T24)|execution.md]]). A constant
  was already a register, read from the frame like any operand, so an immediate read from the code
  saves nothing. Each case added to the interpreter's one `when` changed the code layout of the
  whole loop: nine placements of the new cases moved the counting loop, which executes none of
  them, between 581 and 711 ms. wasm3 gains from its variants because its operands otherwise go
  through a memory stack; KWA's register code had already taken that gain. The forms are kept in
  this pull request as the measured answer to the research's question, and as the encoding a
  dispatch without one big `when` (T17's generated code, or a per-opcode handler table if
  Kotlin/Native gets guaranteed tail calls) would use. Constants past the 64 register limit do not
  get them: they are loaded by `const` as before. If the slowdown matters more, turning the forms
  off is a change to the compiler alone; the reviewer decides.
- Gas costs nothing when off. When on, it costs 0–36 %: the counting loop gets two `gas` per
  iteration on top of 4 instructions; BLAKE3's long runs hardly notice.
- Gas can overcharge but never undercharge: a run left early by a branch, a `return` or a trap has
  paid for all of it. It counts Wasm instructions, not their cost; a `memory.fill` of a gigabyte
  costs one. A cost table per instruction would be a change to the counting in the compiler only.
- Gas is per store, shared by all its instances and invocations. Time limits, table caps and
  epoch interruption stay with T16.
