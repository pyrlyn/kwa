---
status: in progress
priority: P0
complexity: 4
readiness: 100%
agent: Claude Code / claude-fable-5-2
---

# T01.2. Instruction decoding and validation

The second part of [T01](../T01/task.md). T01.1 keeps function bodies as bytes and checks nothing
beyond the shape of the binary. This task decodes instructions and validates a module against the
type system of the specification, so that a module the runtime accepts is one it can safely execute.

Scope: the instruction set the README's Phase 1 calls the baseline — the MVP plus sign extension,
non-trapping float-to-int conversions, multi-value, bulk memory and reference types. SIMD
instructions stay unsupported until T11.

Done means:

- `decodeModule` decodes every function body and constant expression into instructions and reports
  malformed instruction encodings.
- `validateModule` accepts exactly the valid modules of that feature set.
- `kwa validate <file.wasm>...` decodes and validates files.
- The official core tests (`WebAssembly/spec`, pinned as a submodule) run through a script: every
  binary `assert_malformed` is rejected by the decoder, every `assert_invalid` by the validator, and
  every other binary module is accepted. Tests that cannot pass yet are listed in a skip file with a
  reason; upstream tests are not edited.
- CI runs the unit tests and the spec script on macOS arm64 and Linux x86_64.
- Docs describe the validator, the command, how to run the spec tests, and the limits.

Check: `./gradlew check`, `scripts/smoke.sh` and `scripts/spec.py` pass locally and in CI.

## Execution plan

1. Add `WebAssembly/spec` at tag `wg-2.0` as a shallow submodule in `third_party/spec`.
2. Instruction model in `kwa.module` (`Instruction`, `BlockType`, operator enums); `FunctionBody` and
   `ConstExpression` hold instructions.
3. Tests first, then the instruction decoder in `kwa.binary`: opcodes, immediates, block nesting,
   reserved bytes, the data count rule.
4. Tests first, then the validator in `kwa.validation`: module-level rules, constant expressions,
   and the stack-typing algorithm of the specification's appendix for function bodies.
5. `kwa validate` in the CLI, with tests; extend `scripts/smoke.sh`.
6. `scripts/spec.py`: convert `.wast` with `wasm-tools json-from-wast`, run `kwa validate`, compare
   with the expectations, honour `testdata/spec-skip.txt`.
7. CI: check out the submodule, install `wasm-tools`, run the spec script.
8. Docs: `docs/validation.md`, updates to `docs/usage.md` and `docs/decoder.md`, a decision record
   for the instruction model and the spec test setup, the README status section, `toolchain.md`.
