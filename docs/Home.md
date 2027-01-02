---
title: KWA documentation
tags:
  - kwa
  - moc
---

# KWA documentation

KWA is a WebAssembly runtime written in Kotlin and compiled to native binaries with Kotlin/Native.
This note is the map of the vault. The root [README](../README.md) stays the source of truth for
the intended architecture, the phased roadmap and the implementation task list.

## Start here

- [[Overview]]: what KWA is, what works today and what is planned.
- [[Architecture]]: the components as built and how a module flows through them.
- [[Modules]]: the Gradle modules and Kotlin packages, with their entry points.
- [[remaining-work|Remaining work]]: what is left, by priority, with links to issues and task cards.

## Build and use

- [[usage]]: requirements, building, the `kwa` commands, exit statuses, tests, fixtures and
  limits. It is both the build guide and the usage guide.
  - [[usage#Build|Build]] and [[usage#Tests|Tests]]
  - [[usage#Commands|Commands]]

## How each stage works

- [[decoder]]: what the binary decoder accepts and how it reports malformed input.
- [[validation]]: what the validator checks and how it reports invalid modules.
- [[execution]]: the interpreter, the embedding API, traps, gas and memory limits, speed.
- [[aot]]: ahead-of-time compilation to native code and the `.cwasm` artifact.
- [[wasi]]: WASI preview 1, the sandbox, the file systems and the embedding API.

## Decisions

- [[0001-project-layout-and-decoder-scope|0001. Project layout and the scope of the first decoder]]
- [[0002-instruction-model-validation-and-spec-tests|0002. Instruction model, validation and the official tests]]
- [[0003-interpreter|0003. The interpreter]]
- [[0004-register-bytecode|0004. Register bytecode with fused instructions]]
- [[0005-operand-variants-and-limits|0005. Constant operand forms, gas and a memory cap]]
- [[0006-wasi-preview1|0006. WASI preview 1]]
- [[0007-aot-compilation|0007. Ahead-of-time compilation through LLVM IR and a loadable library]]
- [[0008-exception-handling|0008. Exception handling]]
- [[0009-table-cap|0009. One table cap per store, and limits that native code cannot keep]]
- [[0010-simd|0010. Vectors as two halves in two arrays]]

## Research

- [[RESEARCH]]: wasmtime, Wasmer, wasm3 and WasmEdge compared with KWA.

## Root files

These stay plain GitHub Markdown and are not notes of the vault.

- [README.md](../README.md): goal and scope, intended architecture, phased roadmap, task list,
  open questions.
- [AGENTS.md](../AGENTS.md): how work is done in this repository.
- [roadmap.md](../roadmap.md): approved tasks nobody has started.
- [plan/](../plan/README.md): one folder per claimed task, with `task.md` and `done.md`.
- [ideas.md](../ideas.md): ideas that are not approved yet.
- [toolchain.md](../toolchain.md): the programs and packages the project uses, with versions.
