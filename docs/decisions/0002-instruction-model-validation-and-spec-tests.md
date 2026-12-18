---
title: "0002. Instruction model, validation and the official tests"
tags:
  - kwa
  - adr
---

# 0002. Instruction model, validation and the official tests

## Context

After [[0001-project-layout-and-decoder-scope|0001]] the decoder kept function bodies as bytes and
nothing was validated. Task T01.2 adds instruction decoding and validation. Four things had to be
settled: how instructions are represented, where the line between "malformed" and "invalid" runs, how
the validator treats its input, and how the result is checked against the specification.

## Options

**Instruction representation.**

1. A flat list per body, as in the binary: `block`, `else` and `end` are ordinary elements.
2. A tree, as in the specification's abstract syntax: a block holds its instructions.
3. No representation: validate straight from the bytes and decode again when executing.

A tree makes the decoder and every consumer either recursive, which lets a hostile module exhaust
the native stack, or carry an explicit stack to avoid that. Option 3 is the cheapest in memory, but
ties the validator to the byte format and gives the later IR builder nothing to start from.

**One class per instruction, or operators as data.**

1. One class or object for each of the ~200 instructions.
2. A class per *shape*: instructions that differ only in the operator share a class and name the
   operator with an enum that carries its opcode and types.

**Checking against the specification.**

1. Hand-written unit tests only.
2. The official core tests (`WebAssembly/spec`, `test/core/*.wast`), converted to binary modules
   with an existing tool.
3. The official tests, read by a `.wast` parser of our own.

The scripts are written in the text format with test-only commands on top. Option 3 means writing a
text-format parser, a README task of its own scale, before a single test runs.

**Getting the official tests.**

1. A git submodule pinned to a tag.
2. A copy of the test directory in this repository.
3. A download in CI.

## Decision

**Representation.** A flat `List<Instruction>` per function body and per constant expression
(option 1), with operators as data (option 2): `Instruction.Numeric(op: NumericOp)`,
`Instruction.Load(op: LoadOp, …)`, `Instruction.Store(op: StoreOp, …)`, and one class for each
instruction with its own shape of immediates. The `end` that closes the expression is implied.

The decoder checks only what the *binary format* requires of the instruction stream: known opcodes,
well-formed immediates, reserved bytes, `else` only inside an `if`, and an `end` for every block.
The validator and the decoder are both iterative.

**Malformed or invalid.** The decoder reports what the specification's binary chapter rejects, the
validator what its validation chapter rejects, and the official tests arbitrate. Two consequences:

- A constant expression is decoded like any expression; that it is constant is a validation rule.
  This removes the `UnsupportedConstInstruction` error and the deviation recorded in 0001.
- An alignment exponent of 32 or more is malformed, while one that merely exceeds the access width
  is invalid, because that is what the official tests expect.

**The validator's input.** `validateModule` takes a `Module` and trusts nothing about it, including
the things a decoded module is guaranteed to have (balanced blocks, one body per function). `Module`
is a public type, so a validated module must be safe whoever built it. Such violations are reported
as `InvalidStructure`.

The validator implements the algorithm of the specification's appendix. It adds three guards the
specification leaves to implementations:

- a function type has at most 1000 parameters and 1000 results, the limits of the
  [JavaScript embedding](https://webassembly.github.io/spec/js-api/#limits);
- the operand stack of a function is at most 2^20 values during validation;
- local declarations are kept as groups and searched, never expanded.

**Checking.** Unit tests for every rule, and the official tests through an existing tool (option 2):
`scripts/spec.py` converts each script with `wasm-tools json-from-wast` and feeds the binary modules
to `kwa validate`, comparing the class of the answer (valid, invalid, malformed) with what the
script's command expects. The script is Python 3 with the standard library only.

The tests come in as a submodule (option 1), `third_party/spec`, pinned to the `wg-2.0` tag: the
commit of the WebAssembly 2.0 specification, which is the feature set KWA currently targets.
Scripts that cannot pass yet are listed with a reason in `testdata/spec-skip.txt`; upstream files
are not edited.

`kwa validate` exists as a command because the test runner needs it, and because "is this module
valid, and if not, why" is useful by itself.

## Consequences

- A decoded module is several times larger than its binary: one object per instruction that has
  immediates. If that becomes a problem, the later IR can be built from the bytes directly; the
  instruction model is not a persistent format.
- Instructions do not carry byte offsets, so a validation error names a function and an instruction
  number. Mapping it back to the file needs a disassembler that counts the same way.
- Consumers of a body deal with block structure themselves, with a stack, as the validator does.
  The interpreter of T01.3 will want precomputed branch targets; that belongs to its IR.
- Running the official tests needs Python 3 and `wasm-tools` on the machine, and the submodule
  checked out. The build and the unit tests still need neither.
- The test results depend on the `wasm-tools` version, which converts the scripts. CI pins it;
  bumping it or the submodule can surface new failures, which is the point of pinning both.
- Moving the submodule to a newer tag of the specification brings in tests for features KWA does not
  have. They go into the skip file by directory or script until their task arrives.
- Two kinds of official tests are not run: `assert_malformed` on text-format modules (581 commands),
  which needs a text parser, and everything that executes code, which needs the interpreter. The
  runner counts both, so the gap stays visible.
- The implementation limits reject a few modules the specification allows. They are reported as
  `ImplementationLimit`, never as a typing error.
