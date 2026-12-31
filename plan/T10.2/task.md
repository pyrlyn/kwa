---
status: in progress
priority: P1
complexity: 4
readiness: 100%
agent: Claude
---

# T10.2. Execute exceptions

The rest of [issue #13](https://github.com/pyrlyn/kwa/issues/13) and
[T10](../../README.md#t10--exceptions), after the declarations of [T10.1](../T10.1/task.md): tag
imports and exports, `try_table`, `throw`, `throw_ref` and `exnref`, from the decoder to the
interpreter, and the rule for Kotlin exceptions from host functions. Done means that the official
tests of the proposal pass and that the question of the legacy encoding is decided.

1. Add the proposal's tests as a submodule and run them through `scripts/spec.py`.
2. Extend the module model, the decoder and the validator, each with unit tests for what it refuses.
3. Compile `try_table` to a side table and unwind in the interpreter; keep operands, locals, gas and
   interruption right. Bound the memory a guest can use through `exnref`.
4. Let host functions throw exceptions into the guest, and nothing else by accident.
5. Keep such functions in the interpreter when a module is compiled ahead of time.
6. Record the decision in [0008](../../docs/decisions/0008-exception-handling.md) and update the docs.
