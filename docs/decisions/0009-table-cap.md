---
title: "0009. One table cap per store, and limits that native code cannot keep"
tags:
  - kwa
  - adr
---

# 0009. One table cap per store, and limits that native code cannot keep

## Context

Decision 0005 gave a store gas and a memory cap and left table caps to T16. A guest could still make
the host allocate 10 000 000 elements (80 MB) for each table, and a module may declare many tables.
Native code (decision 0007) neither counts gas nor checks for interruption.

## Options

**Table cap.**

1. **A cap per table**, like the cap per memory. A module may declare thousands of tables, so it
   bounds nothing by itself; a second limit on the number of tables would be needed.
2. **A cap on all tables of a store together.** One number bounds the memory that tables take.

**Native code in a store with gas or interruption.**

1. **Generate the checks**: a counter or a flag read at every loop header and function entry of the
   LLVM IR. It costs speed in every build, or needs a second artifact for limited stores.
2. **Refuse native code** in such a store.

## Decision

- Option 2 for the table cap: `StoreLimits(maxTableElements)` and `kwa run --max-table-elements`. The
  store counts the elements when a table is created and when it grows. Nothing is given back,
  because a store keeps its instances until it is dropped.
- Option 2 for native code, which `instantiate` already did: a limit that is set holds, or the call
  fails. The caps on memory and tables need no refusal, as both kinds of growth go through the store.

## Consequences

- The memory cap stays per memory. That is enough while a module has one memory; multi-memory (T21)
  has to revisit it.
- An untrusted guest that must be stoppable runs in the interpreter. Metered or interruptible native
  code is a later step, and would replace the refusal.
