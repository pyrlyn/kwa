---
title: "Binary decoder"
tags:
  - kwa
  - reference
---

# Binary decoder

The decoder is the first stage of the engine pipeline described in the
[README](../README.md#architecture-overview): decode → validate → instantiate → execute. It answers
one question: is this byte sequence a module? Whether the module is type-correct is the next stage,
[[validation]].

## What it does

```kotlin
import kwa.binary.ModuleDecodeException
import kwa.binary.decodeModule

val module =
    try {
        decodeModule(bytes)
    } catch (failure: ModuleDecodeException) {
        // failure.error: what is wrong; failure.offset: where; failure.message: both, as text
        return
    }
```

`decodeModule(bytes: ByteArray): Module` turns a module in the WebAssembly binary format into an
immutable `kwa.module.Module`. The result mirrors the binary: one list per section, in the terms of
the specification.

| Source | Content |
| --- | --- |
| `runtime/src/commonMain/kotlin/kwa/module/` | The module model: types, imports, exports, segments, instructions, `Module` |
| `runtime/src/commonMain/kotlin/kwa/binary/BinaryFormat.kt` | Every byte value of the format, as named constants |
| `runtime/src/commonMain/kotlin/kwa/binary/ByteReader.kt` | Bounds-checked cursor: LEB128, fixed-width values, names |
| `runtime/src/commonMain/kotlin/kwa/binary/ModuleDecoder.kt` | `decodeModule`: header, sections, cross-section checks |
| `runtime/src/commonMain/kotlin/kwa/binary/InstructionDecoder.kt` | Function bodies and constant expressions: opcodes and their immediates |
| `runtime/src/commonMain/kotlin/kwa/binary/ModuleDecodeException.kt` | `DecodeError` and the exception that carries it |

All of it is common Kotlin with no platform code, so it builds for every Kotlin/Native target the
project enables.

## What is decoded

The module structure of WebAssembly 2.0 plus exception tags, and the WebAssembly 2.0 instructions
without the vector (SIMD) ones, plus exception handling and tail calls:

| Section | Result in `Module` |
| --- | --- |
| Type | `types`: function types, with any number of results |
| Import | `imports`: functions, tables, memories, globals and tags |
| Function | `functions`: the type index of each defined function |
| Table | `tables`: `funcref`, `externref` or `exnref`, with limits |
| Memory | `memories`: limits in 64 KiB pages |
| Tag (13) | `tags`: exception tag declarations, each with a zero attribute and a function type index |
| Global | `globals`: type, mutability and the initializer expression |
| Export | `exports`: name, kind and index |
| Start | `start`: the function index, or `null` |
| Element | `elements`: all eight segment forms, normalized to a type, a mode and a list of expressions |
| Data count | `dataCount`: the declared number of data segments, or `null` |
| Code | `code`: local declarations and the instructions of each body |
| Data | `data`: active (default or explicit memory) and passive segments |
| Custom | `customSections`: name and raw content, in file order |

`Module.functionType`, `tableType`, `memoryType`, `globalType` and `tagType` look an index up in the matching
index space (imports first, then definitions) and return `null` when the index is out of range.
`Module.functionSpace`, `tableSpace`, `memorySpace`, `globalSpace` and `tagSpace` are those index
spaces as lists. The type of a tag is a function type whose parameters are what an exception carries.

### Instructions

A function body (`FunctionBody.instructions`) and a constant expression
(`ConstExpression.instructions`) are lists of `kwa.module.Instruction`, in the order of the binary.

- The list is flat. `block`, `loop`, `if` and `try_table` are instructions that open a block, `Instruction.Else`
  and `Instruction.End` are instructions that close one; nothing is nested. The `end` that closes the
  whole expression is not stored.
- Instructions that differ only in their operator share a class: `Instruction.Numeric(op)` with one
  of the 136 `NumericOp` values (comparisons, arithmetic, conversions, sign extension, saturating
  truncation), `Instruction.Load(op, align, offset)` and `Instruction.Store(op, align, offset)`.
  Each operator carries its mnemonic, opcode and operand and result types.
- Float constants keep their bit pattern (`F32Const.bits`, `F64Const.bits`), so a NaN payload
  survives decoding.
- A constant expression is decoded like any other expression. That it contains only constant
  instructions is a validation rule, not a rule of the binary format.

Supported: the MVP, sign extension, non-trapping float-to-int conversions (`0xFC 0`–`7`),
multi-value block types, bulk memory and reference types (`0xFC 8`–`17`, `ref.*`, `table.*`, typed
`select`), exception handling (`throw` `0x08`, `throw_ref` `0x0A`, `try_table` `0x1F` with its catch
clauses, `exnref` `0x69`) and tail calls (`return_call` `0x12`, `return_call_indirect` `0x13`).

### Left for later tasks

- **Validation** is a separate step: a decoded module can still be invalid, for example with an
  export that names a function that does not exist. See [[validation]].
- **Vector instructions.** The `v128` value type is decoded, but every instruction with the `0xFD`
  prefix is reported as `InvalidOpcode`. SIMD is task T11.
- **Custom sections.** They are kept but not interpreted, including the `name` section.
- **The legacy exception encoding.** `try`, `catch`, `rethrow`, `delegate` and `catch_all` (`0x06`,
  `0x07`, `0x09`, `0x18`, `0x19`) are reported as `InvalidOpcode` with a message that names the
  encoding, so that a module built for it is easy to tell from a broken one. Why:
  [[0008-exception-handling|decision 0008]].
- **Other newer features.** Shared memories (threads), 64-bit memories and tables, and the type
  forms and reference types of the GC proposal remain unsupported. The README
  [roadmap](../README.md#phased-roadmap) schedules them.

## Malformed input

The input is untrusted. Whatever the bytes are, `decodeModule` either returns a module or throws
`ModuleDecodeException`; a failure to do so is a bug.

- Every read is bounds-checked. A section is decoded through a reader limited to that section, so
  its content cannot run into the next one.
- A count (of vector elements, or of bytes) is compared with the bytes that are left before anything
  is allocated: every element takes at least one byte, so a larger count cannot be true.
- The decoder does not recurse, so nesting in the input cannot exhaust the stack. Blocks nested
  100 000 deep decode like any others.

`ModuleDecodeException.offset` is the position of the offending bytes from the start of the module.
`ModuleDecodeException.error` is one of:

| `DecodeError` | Meaning |
| --- | --- |
| `UnexpectedEnd` | The input, a section or a function body ends too early, or a count exceeds what is left |
| `BadMagic` | The first four bytes are not `\0asm` |
| `UnsupportedVersion` | The version field is not 1 |
| `InvalidSectionId` | Unknown section id |
| `SectionOutOfOrder` | A non-custom section is repeated or out of the required order |
| `SectionSizeMismatch` | A section has bytes left after its content |
| `IntegerTooLong` | A LEB128 integer uses more bytes than its type allows |
| `IntegerTooLarge` | The unused bits of the last LEB128 byte do not fit the type |
| `InvalidUtf8` | A name is not well-formed UTF-8 |
| `InvalidTypeForm` | A type-section entry is not a function type |
| `InvalidValueType`, `InvalidReferenceType` | Unknown type code |
| `InvalidLimits` | Unknown or unsupported limits flags |
| `InvalidMutability` | A global's mutability is neither `const` nor `var` |
| `InvalidExternalKind` | Unknown import or export kind |
| `InvalidElementKind` | An element kind other than `funcref` |
| `InvalidSegmentFlags` | Unknown element or data segment form |
| `FunctionCodeCountMismatch` | The function and code sections differ in length |
| `DataCountMismatch` | The data count section disagrees with the data section |
| `TooManyLocals` | A function declares more than 2^32 - 1 locals |
| `MissingEnd` | A function body or a constant expression ends before the `end` that closes it |
| `FunctionSizeMismatch` | A function body has bytes left after the `end` that closes it |
| `InvalidOpcode` | An unknown opcode, including those of features that are not supported yet |
| `InvalidCatchClause` | A catch clause of a `try_table` is of an unknown kind |
| `InvalidBlockType` | A block type that is neither empty, nor a value type, nor a type index |
| `ZeroByteExpected` | A byte the format reserves (after `memory.size`, `memory.grow`, `memory.init`, `memory.copy`, `memory.fill`) is not zero |
| `InvalidAlignment` | A load or store with an alignment exponent of 32 or more |
| `MisplacedElse` | An `else` outside an `if`, or a second `else` in one |
| `DataCountRequired` | `memory.init` or `data.drop` in a module without a data count section |

## Options

The decoder has no switches. Features are not gated: what the table above lists is always accepted,
and everything else is always rejected.

## Tests

```sh
./gradlew :runtime:allTests
```

- `ByteReaderTest` covers the primitives, including the boundary encodings of LEB128 (longest valid
  form, one byte too many, one bit too many) and overlong or truncated UTF-8.
- `ModuleDecoderTest` decodes every section in each of its well-formed forms and feeds every section
  malformed variants. Inputs are written byte by byte with the test-side encoder in
  `Wasm.kt`, which shares no code with the decoder, so each test states exactly which bytes it means
  and can express encodings no toolchain emits.
- `InstructionDecoderTest` decodes every opcode with its immediates and feeds the decoder the
  malformed encodings: unknown opcodes, bad block types, non-zero reserved bytes, misplaced `else`,
  missing `end`.
- One test decodes `testdata/exports.wasm`, a module produced by `wasm-tools`, to check the decoder
  against a real toolchain's output.
- The official core tests run through the linked executable with `scripts/spec.py`; see
  [[usage#Official core tests|usage.md]]. All 719 binary `assert_malformed` modules must be
  rejected by the decoder, and every other binary module must decode.

A new malformed-input rule comes with a test that fails without it.

## Limits

- A module is decoded from one `ByteArray`, so it cannot exceed 2 GiB, and it is copied piecewise
  into the model (data segments and custom sections are separate arrays).
- A decoded `Module` holds one object per vector element and one per instruction that has
  immediates; instructions without immediates are shared. The model is therefore several times
  larger than the binary. The count check bounds the number of elements by the input size, not by a
  configurable limit; the few implementation limits are applied by [[validation]].
- There is no streaming and no lazy decoding of function bodies.
- A decoded instruction does not remember its byte offset.
