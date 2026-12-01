---
status: in progress
priority: P1
complexity: 4
readiness: 100%
agent: Grok Bot
---

# T23. Register bytecode with fused instructions

Not in the README's task list; it takes the next free id (T22 is the runtime research). The research
in `docs/RESEARCH.md` (T22, pull request #6) ranks "a faster interpreter" first among what KWA needs:
the stack interpreter of T01.3 is 4.6–6.2× behind Wasmtime's Pulley. Its first step is register-based
bytecode with superinstructions, as in Wasmi 0.32 and Pulley. This task is that step only; the later
ones (operand variants and limits after wasm3, `.cwasm`-style artifacts, pooling, fuel and epochs,
AOT, WASI) are separate tasks.

Depends on T01.3 (the interpreter, pull request #5), which is not merged yet: the branch is based on
`t01.3-interpreter` and its pull request targets that branch until #5 is merged.

Done means:

- Function bodies compile to register code: locals, constants and operand stack heights are
  registers resolved at compile time; instructions name their operand registers.
- Fused instructions for the hot patterns: operators on registers, an operator followed by
  `local.set`/`local.tee`, add/sub of a constant, compare (and `eqz`) followed by `br_if`/`if`,
  loads and stores with a constant offset, `return` of one register.
- The same API and the single trap path; the official core tests still pass (25 241 executing
  commands, 0 failures).
- Unit tests for the translation and every fused instruction, with edge cases: block results,
  branches with values, unreachable code, multi-value.
- Before and after numbers on an M3 Max (counting loop, `fib`), in the docs and the pull request.
- Docs: `docs/execution.md`, a decision record.

Check: `./gradlew check`, `scripts/smoke.sh` and `scripts/spec.py` pass locally and in CI.

## Execution plan

1. Opcode table (`Opcodes.kt`) with operand counts, names and a disassembler for tests.
2. One-pass compiler with a compile-time model of the operand stack: which register holds each
   value; values read from locals copied out before the local is written; everything in its own
   register at merge points.
3. Fusions: `local.set` into the producer, immediates for add/sub, compare-and-branch for `br_if` and
   `if`, specialized loads and stores.
4. Interpreter over register frames: calls pass the argument base as the callee's frame; branches
   are jumps with moves; no label stack.
5. `RegisterCodeTest`: exact code of small functions and behaviour of every fused form; the
   existing tests and the official tests unchanged.
6. Measure before and after with hyperfine; `testdata/bench.wat` for the loop and `fib`.
7. Docs: `docs/execution.md`, `docs/decisions/0004-register-bytecode.md`, the README.
