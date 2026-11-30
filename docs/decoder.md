# Binary decoder

The decoder is the first stage of the engine pipeline described in the
[README](../README.md#architecture-overview): decode → validate → instantiate → execute. Today it
is the only stage that exists.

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
| `runtime/src/commonMain/kotlin/kwa/module/` | The module model: types, imports, exports, segments, `Module` |
| `runtime/src/commonMain/kotlin/kwa/binary/BinaryFormat.kt` | Every byte value of the format, as named constants |
| `runtime/src/commonMain/kotlin/kwa/binary/ByteReader.kt` | Bounds-checked cursor: LEB128, fixed-width values, names |
| `runtime/src/commonMain/kotlin/kwa/binary/ModuleDecoder.kt` | `decodeModule`: header, sections, cross-section checks |
| `runtime/src/commonMain/kotlin/kwa/binary/ModuleDecodeException.kt` | `DecodeError` and the exception that carries it |

All of it is common Kotlin with no platform code, so it builds for every Kotlin/Native target the
project enables.

## What is decoded

The module structure of WebAssembly 2.0:

| Section | Result in `Module` |
| --- | --- |
| Type | `types`: function types, with any number of results |
| Import | `imports`: functions, tables, memories and globals |
| Function | `functions`: the type index of each defined function |
| Table | `tables`: `funcref` or `externref`, with limits |
| Memory | `memories`: limits in 64 KiB pages |
| Global | `globals`: type, mutability and the initializer |
| Export | `exports`: name, kind and index |
| Start | `start`: the function index, or `null` |
| Element | `elements`: all eight segment forms, normalized to a type, a mode and a list of expressions |
| Data count | `dataCount`: the declared number of data segments, or `null` |
| Code | `code`: local declarations and the instruction bytes of each body |
| Data | `data`: active (default or explicit memory) and passive segments |
| Custom | `customSections`: name and raw content, in file order |

`Module.functionType`, `tableType`, `memoryType` and `globalType` look an index up in the matching
index space (imports first, then definitions) and return `null` when the index is out of range.

### Left for later tasks

- **Instructions.** A function body is kept as bytes (`FunctionBody.code`); the decoder only checks
  that it ends with `end`. Decoding instructions is the next subtask of T01.
- **Constant expressions.** Only `i32.const`, `i64.const`, `f32.const`, `f64.const`, `global.get`,
  `ref.null` and `ref.func` are accepted. Any other opcode is reported as
  `UnsupportedConstInstruction`. The specification calls that a validation error, not a malformed
  binary; the distinction is restored when instruction decoding lands.
- **Validation.** Indices, types and limits are not checked against each other. A decoded module can
  still be invalid, for example with an export that names a function that does not exist.
- **Custom sections.** They are kept but not interpreted, including the `name` section.
- **Newer features.** Anything outside WebAssembly 2.0 is reported as malformed: shared memories
  (threads), 64-bit memories and tables, the tag section (exception handling), and the type forms and
  reference types of the GC proposal. The README [roadmap](../README.md#phased-roadmap) schedules them.

## Malformed input

The input is untrusted. Whatever the bytes are, `decodeModule` either returns a module or throws
`ModuleDecodeException`; a failure to do so is a bug.

- Every read is bounds-checked. A section is decoded through a reader limited to that section, so
  its content cannot run into the next one.
- A count (of vector elements, or of bytes) is compared with the bytes that are left before anything
  is allocated: every element takes at least one byte, so a larger count cannot be true.
- The decoder does not recurse, so nesting in the input cannot exhaust the stack.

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
| `UnsupportedConstInstruction` | See *Constant expressions* above |
| `FunctionCodeCountMismatch` | The function and code sections differ in length |
| `DataCountMismatch` | The data count section disagrees with the data section |
| `TooManyLocals` | A function declares more than 2^32 - 1 locals |
| `MissingEnd` | A function body does not finish with `end` |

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
- One test decodes `testdata/exports.wasm`, a module produced by `wasm-tools`, to check the decoder
  against a real toolchain's output.

A new malformed-input rule comes with a test that fails without it.

## Limits

- A module is decoded from one `ByteArray`, so it cannot exceed 2 GiB, and it is copied piecewise
  into the model (data segments, bodies and custom sections are separate arrays).
- A decoded `Module` holds one object per vector element. The count check bounds the number of
  elements by the input size, not by a configurable limit; implementation limits (maximum numbers of
  functions, locals, and so on) arrive with validation.
- There is no streaming and no lazy decoding of function bodies.
