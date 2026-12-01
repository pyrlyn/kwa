---
status: in progress
priority: P1
complexity: 3
readiness: 100%
agent: Grok Bot
---

# T24. Constant operand forms, gas and a memory cap

Not in the README's task list; it takes the next free id. The second interpreter step of the runtime
research (`docs/RESEARCH.md`, T22): wasm3-style instruction variants by operand kind (register,
stack slot, constant), and wasm3's resource caps, a linear-memory limit (also below 64 KiB) and gas
metering. It covers part of T16 (traps, fuel, resource limits); time limits and table caps stay
there.

Depends on T23 (register code, pull request #7), which is not merged yet: the branch is based on
`t23-register-bytecode` and its pull request targets that branch.

Done means:

- Operand variants: every operand is already a register in T23's code, so wasm3's register and
  stack-slot forms coincide; add the constant (immediate) forms for the integer operators,
  comparisons, compare-and-branch and stores of a constant, with a constant on either side.
- `StoreLimits(maxMemoryBytes, gas)` for a `Store`: a memory cap (sub-page memories included) and
  gas metering with an `out of gas` trap and refill. Unlimited stores unchanged and unmetered.
- `kwa run --gas` and `--max-memory`.
- The official core tests still pass (25 241 executing commands, 0 failures), also with metering on.
- Unit tests for every new form and for the limits; smoke checks.
- Before and after numbers on an M3 Max (counting loop, `fib(30)`, `fib(35)`, BLAKE3, JSON) with
  Pulley for comparison, in the docs and the pull request.
- Docs: `docs/execution.md`, `docs/usage.md`, a decision record.

Check: `./gradlew check`, `scripts/smoke.sh` and `scripts/spec.py` pass locally and in CI.

## Execution plan

1. Opcodes for the constant forms and `gas`, appended after T23's; names, operand counts, negation
   of the new compare-and-branch forms.
2. Compiler: constant forms where an operand is a constant register that fits; swapped operands
   and comparisons for a constant on the left; masked shift amounts; `gas` at the start of every
   straight-line run when the store meters.
3. Interpreter: the new forms (the frequent ones in the main `when`, the rest in `other`), `gas`.
4. `StoreLimits`, `Store.gas`, `TrapKind.OutOfGas`, the memory cap in `MemoryInstance`.
5. CLI options; tests (`OperandVariantsTest`, `LimitsTest`, `RunTest`, smoke).
6. Run the official tests with and without metering; measure with hyperfine against T23 and Pulley.
7. Docs and decision 0005.
