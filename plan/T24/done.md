# T24. Done

Pull request: https://github.com/pyrlyn/kwa/pull/8

## What was done

- Constant operand forms (wasm3's "immediate" variants; its register and stack-slot variants
  coincide in KWA's register code): `mul`, `and`, `or`, `xor`, `shl`, `shr_s`, `shr_u` of a constant
  for `i32` and `i64`, the twenty integer comparisons and the twenty compare-and-branch forms with a
  constant, `i32.store`/`i64.store` of a constant. A constant on the left swaps the operands or the
  comparison; shift amounts are masked when compiled; an `i64` constant must fit 32 bits.
- Gas: `StoreLimits(gas = n)` compiles `gas` at the start of every straight-line run; running out
  traps with `out of gas` (`TrapKind.OutOfGas`) and leaves zero; `Store.gas` reads and refills.
  Unmetered stores get no `gas` instructions.
- Memory cap: `StoreLimits(maxMemoryBytes = n)`; a larger initial memory fails with
  `resource limit exceeded`, `memory.grow` past the cap returns -1, and a cap below one page gives
  a one-page memory with fewer bytes, as in wasm3.
- `kwa run --gas <n> --max-memory <bytes>`.
- Two bugs found and fixed, each with a regression test: the `else` label of a metered function was
  written into the old code array when emitting its `gas` grew the array (found by running the
  official tests with metering on); a fused compare-and-branch charged one instruction instead of
  two.
- Docs: `docs/execution.md` (forms, gas, limits for guests, speed), `docs/usage.md`,
  `docs/decisions/0005-operand-variants-and-limits.md`, notes in decision 0004 and the README;
  `plan/README.md` now names `T25` as the first free id.

## How it was checked

- `./gradlew check`: 226 unit tests pass on macOS arm64 (11 in `OperandVariantsTest`, 11 in
  `LimitsTest`, 4 more in `RunTest`).
- `scripts/smoke.sh` passes, with 4 new checks for `--gas` and `--max-memory`.
- `scripts/spec.py`: 25 241 executing commands, 0 failures, per-script output identical to T23's;
  also 0 failures with a temporary build that runs every script with gas metering on.
- Speed on an M3 Max, hyperfine `-N -w 2 -r 10`, T23 → T24 (T24 with gas; Pulley): counting loop
  599 → 637 ms (864; 714), `fib(30)` 95 → 95 ms (103; 52), `fib(35)` 1005 → 1055 ms (1169; 537),
  BLAKE3 105 → 111 ms (110; 55), JSON 238 → 248 ms (261; 162). The constant forms make nothing
  faster; see decision 0005.

## Left open

- Whether to keep the constant forms, given they are 0–6 % slower under the current dispatch;
  turning them off is a compiler-only change.
- Gas counts instructions, not their cost (`memory.fill` costs one); time limits, epochs and table
  caps stay with T16.
- Linux x86_64 was built and tested only in CI.
