# T01.2. Done

Pull request: https://github.com/pyrlyn/kwa/pull/4

## What was done

- Instruction model in `kwa.module` (`Instruction`, `BlockType`, `NumericOp`, `LoadOp`, `StoreOp`);
  function bodies and constant expressions are lists of instructions.
- Instruction decoder in `kwa.binary`: the MVP, sign extension, non-trapping float-to-int
  conversions, multi-value block types, bulk memory and reference types. Vector instructions are
  rejected until T11.
- Validator in `kwa.validation`: `validateModule` checks the module-level rules and types every
  function body with the algorithm of the specification's appendix.
- `kwa validate <file.wasm>...`.
- The official core tests as a submodule (`third_party/spec`, tag `wg-2.0`), run by
  `scripts/spec.py` with the skip list `testdata/spec-skip.txt`; CI runs them on both platforms.
- Docs: `docs/validation.md`, updates to `docs/usage.md` and `docs/decoder.md`,
  `docs/decisions/0002-instruction-model-validation-and-spec-tests.md`, the README status section.

## How it was checked

- `./gradlew check`: 132 unit tests pass on macOS arm64.
- `scripts/smoke.sh` passes against the linked release executable.
- `scripts/spec.py`: all 3439 checked commands pass (1477 `assert_invalid`, 719 binary
  `assert_malformed`, 1243 valid modules). The first run found one bug, an alignment exponent of 32
  or more reported as invalid instead of malformed; it is fixed and has a unit test.
- Mutation check by hand: 52 mutants of the validator's error kinds. One survived (a missing operand
  for a `br_table` target) and got a test.

## Left open

- Not run from the official tests: 581 `assert_malformed` commands on text-format modules (no text
  parser) and the 23998 commands that execute code (no interpreter yet); the 58 `simd/` scripts are
  skipped until T11.
- Linux x86_64 was built and tested only in CI.
