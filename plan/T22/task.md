---
status: in review
priority: P2
complexity: 2
readiness: 100%
agent: Grok Bot
---

# T22. Runtime research: wasmtime, Wasmer, wasm3 and WasmEdge

Not in the README's task list; requested by the creator on 2026-12-01.

Why: to know which production runtime to measure KWA against on servers and on phones or embedded
devices, how far KWA is from them, and which of their designs to borrow.

Done means:

- `docs/RESEARCH.md` compares the four runtimes on server performance (throughput and latency on
  fib, BLAKE3, JSON parsing, HTTP) and on embedded footprint (binary size, memory, cold start), with
  sources, dates and versions.
- It names exactly one runtime for servers and one for phones and embedded devices, with reasons.
- It compares both with KWA on the same axes plus SIMD, WASI, AOT/JIT and DWARF, says whether KWA's
  level is enough, and lists the work needed and the designs to borrow.

Plan:

1. Read the current published benchmarks and the official docs of each runtime.
2. Measure locally with whatever runtimes are already installed (nothing is installed), with
   import-free guests so KWA can run them too.
3. Write the page; no code changes. A benchmark framework is a separate task.
