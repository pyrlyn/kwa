# T23. Done

Pull request: (opened after this file; see the next commit)

## What was done

- `Opcodes.kt`: the register instruction set (operand counts, names, comparison numbering) and
  `disassemble` for tests and debugging.
- `Compiler.kt`: a one-pass translation from the validated stack code to register code. Locals,
  up to 64 distinct constants and every operand stack height are registers; `local.get` and
  constants emit nothing; a value still read from a local is copied out before the local is written;
  every value is in its own register at block, loop and `if` entry, `else` and `end`. Code after an
  unconditional branch is skipped.
- Fused instructions: register operands for every operator; an operator followed by
  `local.set`/`local.tee` writes the local; `i32.add_imm`/`i64.add_imm` for add/sub of a constant;
  compare-and-branch for the ten `i32` and ten `i64` comparisons and both `eqz` before `br_if` or
  `if`; `i32.load`, `i64.load`, `i32.load8_u`, `i32.store`, `i64.store`, `i32.store8` with register
  operands and a constant offset; `return_one`.
- `Interpreter.kt`: register frames on one value stack; a call passes the argument base as the
  callee's frame base; branches are jumps with moves, with no label stack at run time; the same
  `Trap` path.
- `WasmFunction.code` is a plain cached field instead of `lazy`, which is read on every call.
- `testdata/bench.wat` (`fib` and the counting loop) with smoke checks; docs: `docs/execution.md`
  (how it works, speed, limits), `docs/decisions/0004-register-bytecode.md`, a note in decision
  0003, the README.

## How it was checked

- `./gradlew check`: 200 unit tests pass on macOS arm64 (23 new in `RegisterCodeTest`).
- `scripts/smoke.sh` passes, with 2 new checks on `testdata/bench.wasm`.
- `scripts/spec.py`: 0 failures; the per-script output is identical to T01.3's. Execution: 25 241
  commands (21 453 `assert_return`, 2 354 `assert_trap`, 15 `assert_exhaustion`, 83
  `assert_unlinkable`, 34 `assert_uninstantiable`, 155 `action`, 21 `register`, 1 126 `module`).
- Speed on an M3 Max, hyperfine, mean of 10 runs, stack code → register code: counting loop
  (10^8 iterations) 4544 → 602 ms (7.6×), `fib(30)` 220 → 95 ms (2.3×), `fib(35)` 2409 → 1006 ms
  (2.4×), BLAKE3 322 → 105 ms (3.1×), JSON 715 → 230 ms (3.1×), cold start unchanged within noise.

## Left open

- The dispatch is one `when`; operand variants by kind (register, constant), memory and gas limits
  (the research's next step), fuel and epochs, `.cwasm`-style artifacts, AOT and WASI are separate
  tasks.
- Calls still cost about 34 ns each (`fib(35)`); a cheaper frame entry is the next thing to measure.
- Linux x86_64 was built and tested only in CI.
