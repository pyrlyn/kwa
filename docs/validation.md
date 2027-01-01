---
title: "Validation"
tags:
  - kwa
  - reference
---

# Validation

Validation is the second stage of the engine pipeline described in the
[README](../README.md#architecture-overview): decode → validate → instantiate → execute. The
[[decoder]] answers "is this a module?"; the validator answers "is it type-correct?". Later
stages will run only validated modules, so they may assume what the validator checked: every index
points at something, and every instruction finds the operands it expects.

## What it does

```kotlin
import kwa.binary.decodeModule
import kwa.validation.ModuleValidationException
import kwa.validation.validateModule

val module = decodeModule(bytes)
try {
    validateModule(module)
} catch (failure: ModuleValidationException) {
    // failure.error: which rule is broken; failure.message: where and why, as text
    return
}
```

`validateModule(module: Module)` checks a module against the validation rules of WebAssembly 2.0 and
throws `ModuleValidationException` at the first rule it breaks. It returns nothing and changes
nothing: a module that passes is used as it is.

| Source | Content |
| --- | --- |
| `runtime/src/commonMain/kotlin/kwa/validation/ModuleValidator.kt` | `validateModule` and the module-level rules |
| `runtime/src/commonMain/kotlin/kwa/validation/FunctionValidator.kt` | Type checking of one function body |
| `runtime/src/commonMain/kotlin/kwa/validation/ModuleValidationException.kt` | `ValidationError` and the exception that carries it |

From the command line, `kwa validate <file.wasm>...` decodes and validates files; see
[[usage#`kwa validate`|usage.md]].

## What is checked

The feature set is the one the decoder accepts: the MVP with sign extension, non-trapping
float-to-int conversions, multi-value, bulk memory, reference types, exception handling and tail
calls.

**Module level** (`ModuleValidator`):

- Every type, function, table, memory, global and tag index used by an import, a function, an export, the
  start function or a segment exists.
- Limits have a minimum that does not exceed the maximum; a memory has at most 65536 pages (4 GiB);
  there is at most one memory, imported or defined.
- A tag, imported or defined, has an existing function type without results.
- Export names are unique. The start function has the type `[] -> []`.
- Global initializers and segment offsets are constant expressions of the right type: only
  `*.const`, `ref.null`, `ref.func` and `global.get` of an imported immutable global.
- Element segment items are constant expressions of the segment's reference type, and an active
  segment's table holds that type.
- `ref.func` in a function body may only name a function that is *declared*: mentioned in an element
  segment, a global initializer or an export.

**Function bodies** (`FunctionValidator`) are checked with the algorithm of the
[specification's appendix](https://webassembly.github.io/spec/core/appendix/algorithm.html): one pass
over the instructions with a stack of operand types and a stack of control frames.

- Each instruction pops the operand types it needs and pushes the types it produces.
- A block, loop or `if` opens a frame with the types it takes and leaves; `end` checks that exactly
  the promised results are on the stack. An `if` without `else` must leave what it takes.
- A branch must find the types its target label expects: the results of a block, the parameters of a
  loop.
- After `unreachable`, `br`, `br_table`, `return`, `throw`, `throw_ref` or a tail call the rest of the block is unreachable code. It is
  still checked, with the stack treated as holding any type that is asked for, as the specification
  requires.
- Locals, memory alignments (at most the width of the access), `select` (numeric operands unless
  annotated with a reference type), `call_indirect` (a `funcref` table and an existing type) and the
  table and bulk-memory instructions follow the specification's rules.
- `throw` takes the parameters of its tag. A `try_table` is a block; the label of each of its catch
  clauses counts from outside it and must expect exactly what the clause leaves: the parameters of
  its tag (none for `catch_all`), then an `exnref` for the `_ref` forms.
- `return_call` and `return_call_indirect` take what the call takes, and the callee must return what
  the function itself returns.

## Invalid modules

`ModuleValidationException.error` is one of:

| `ValidationError` | Meaning |
| --- | --- |
| `TypeMismatch` | An operand, a result or a constant expression has another type than its context requires |
| `UnknownType`, `UnknownFunction`, `UnknownTable`, `UnknownMemory`, `UnknownGlobal`, `UnknownTag`, `UnknownLocal`, `UnknownLabel`, `UnknownElementSegment`, `UnknownDataSegment` | An index that points at nothing |
| `InvalidLimits` | A minimum above its maximum |
| `MemoryTooLarge` | A memory of more than 65536 pages |
| `MultipleMemories` | More than one memory |
| `ImmutableGlobal` | `global.set` on a global that is not mutable |
| `ConstantExpressionRequired` | An initializer or an offset uses an instruction or a global that is not constant |
| `UndeclaredFunctionReference` | `ref.func` in a body names a function that is not declared |
| `AlignmentTooLarge` | A load or store asks for an alignment above the width of its access |
| `DuplicateExportName` | Two exports share a name |
| `InvalidStartFunction` | The start function takes parameters or returns results |
| `InvalidResultArity` | A `select` annotated with other than exactly one type |
| `InvalidStructure` | The module breaks a rule the binary format already enforces (see below) |
| `ImplementationLimit` | The module is valid, but beyond a limit of this implementation (see *Limits*) |

The message names the place and the rule, for example
`function 3, instruction 12: type mismatch: expected i32, found i64` or
`global 1: constant expression required`. Function and instruction numbers count from zero;
functions are numbered in the function index space, imports first. Export names and other strings
from the module are never copied into a message.

`InvalidStructure` cannot come from a decoded module: the decoder already rejects unbalanced blocks, a
function without a body or a table of numbers. `Module` is a public type that any code can build, so
the validator checks these rules again instead of trusting its input.

## Untrusted input

The module is untrusted, and so is its size.

- The validator does not recurse: nesting depth in the module costs heap, not stack.
- Local declarations are never expanded. A function may declare 2^32 - 1 locals in a few bytes; the
  validator keeps the groups and finds a local's type by binary search.
- The work per instruction is bounded by the implementation limits below, so the time to validate a
  module grows with its size and not faster.

## Options

The validator has no switches. Features are not gated: what is listed above is always accepted, and
everything else is always rejected, either here or already by the decoder.

## Tests

```sh
./gradlew :runtime:allTests
```

- `ModuleValidatorTest` and `FunctionValidatorTest` build modules as objects with the helpers in
  `Modules.kt`, one rule per test, with valid modules next to the invalid ones so that a test cannot
  pass because everything is rejected.
- `ExceptionValidationTest` does the same for tags, exception handling and tail calls.
- The official core tests run through the linked executable with `scripts/spec.py`; see
  [[usage#Official core tests|usage.md]]. They are the main check that the validator accepts
  exactly the valid modules: 1494 `assert_invalid` modules must be rejected by the validator, and
  1382 valid modules must pass.

A new rule, or a bug fix, comes with a unit test that fails without it.

## Limits

- Implementation limits, reported as `ImplementationLimit`: a function type has at most 1000
  parameters and 1000 results (the limits browsers use), and the operand stack of a function may not
  grow beyond 2^20 values during validation.
- Validation stops at the first error; it does not collect several.
- Errors in a function body are located by instruction number, not by byte offset: the module model
  does not keep offsets.
- SIMD is not supported. The `v128` value type is accepted in types, but every vector instruction is
  rejected by the decoder, so no function can do anything with such a value. SIMD is task T11.
- Threads, 64-bit memories, multiple memories and GC remain unsupported. The README
  [roadmap](../README.md#phased-roadmap) schedules them.
