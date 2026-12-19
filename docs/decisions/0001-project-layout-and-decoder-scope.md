---
title: "0001. Project layout and the scope of the first decoder"
tags:
  - kwa
  - adr
---

# 0001. Project layout and the scope of the first decoder

## Context

The repository held only a README. Phase 0 of its roadmap asks for a Kotlin/Native CLI that loads a
module, rejects malformed binaries and prints exports, together with the project layout and CI.
Three things had to be settled before any code: how the project is built, how the code is split,
and how much of the binary format the first decoder covers.

The README already fixes the surroundings: the host toolchain is Kotlin/Native through the
`org.jetbrains.kotlin.multiplatform` Gradle plugin, development starts on macOS and Linux, and the
engine pipeline is decode → validate → instantiate → execute.

## Options

**Build.**

1. Gradle with the Kotlin Multiplatform plugin and the Gradle wrapper.
2. `konanc` driven by a script or a Makefile.

Option 2 has no dependency resolution, no incremental build and no test runner; each of those would
be written by hand.

**Code split.**

1. One module holding the engine and the CLI.
2. Two modules: a `runtime` library and a `cli` executable that depends on it.

**Decoder scope.**

1. Decode everything, instructions included, in one step.
2. Decode the module structure now and keep function bodies as bytes until the instruction decoder
   and the validator are written together.
3. Reuse the decoder of an existing Kotlin engine such as [Chasm](https://github.com/CharlieTap/chasm).

Option 3 would make the core of the runtime a third-party dependency, and the module model, the
error reporting and the later IR would have to follow that library's shapes. Option 1 puts the whole
of T01 into one change that is too large to review.

## Decision

**Build.** Gradle with the Kotlin Multiplatform plugin, started through the committed wrapper.
Targets are `macosArm64` and `linuxX64`. The build is configured once in the root
`build.gradle.kts`: both targets, warnings as errors, and `kotlin-test` for tests. `kotlin-test` is
the only library dependency. No linter is wired in yet.

**Code split.** Two Gradle modules.

- `runtime` is the engine as a library. It uses Kotlin's explicit API mode, so the embedding surface
  is deliberate from the first line, and all of its code is common Kotlin with no platform calls.
- `cli` is the `kwa` executable. Argument handling and output formatting are common code behind a
  small `CliIo` interface so they are tested without files; the POSIX file reading is the only
  platform code and has its own native tests.

Packages follow the pipeline: `kwa.module` for the module model, `kwa.binary` for the binary
format, `kwa.cli` for the tool. Later stages get their own packages next to these.

**Decoder scope.** Option 2: a hand-written decoder for the module structure of WebAssembly 2.0.

- It produces an immutable `Module` that mirrors the binary section by section.
- Function bodies stay as bytes; the decoder checks only their framing.
- Constant expressions are decoded now, because globals and segments cannot be represented without
  them, and are limited to the constant instructions of WebAssembly 2.0.
- Every failure is a `ModuleDecodeException` with a `DecodeError` kind and a byte offset. The kinds
  follow the "malformed" cases of the specification so the official tests can be mapped onto them.
- Features outside WebAssembly 2.0 are rejected rather than half-decoded.

**Test data.** Unit tests build their inputs byte by byte. One binary produced by `wasm-tools` is
committed together with its text source, so neither the build nor CI needs WebAssembly tooling.

## Consequences

- Building needs a JDK. Gradle, the Kotlin plugin and the Kotlin/Native compiler are downloaded by
  the wrapper and pinned in the repository (`gradle/wrapper/gradle-wrapper.properties`,
  `build.gradle.kts`).
- Adding a host target is one line in the root build file plus a CI job, as long as `runtime` stays
  free of platform code. Code that needs the platform (memory mapping, WASI) will need a place of
  its own, decided when it arrives.
- A decoded module is not a valid module. Until validation exists, callers must not trust indices;
  the CLI prints an unresolved export instead of failing.
- Rejecting a non-constant opcode in a constant expression as malformed differs from the
  specification, which makes it a validation error. This is corrected when the instruction decoder
  lands, and until then the affected official tests would report the wrong failure class.
- The module model is public API of `runtime` and will change as later stages need more from it.
  Nothing is published, so there is no compatibility promise yet.
- The executable keeps the `.kexe` suffix Kotlin/Native gives it. Packaging and naming of release
  artifacts are not decided here.
