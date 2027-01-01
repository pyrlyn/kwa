---
title: "Execution"
tags:
  - kwa
  - reference
---

# Execution

KWA executes a validated module with an interpreter written in Kotlin, or, for an artifact
compiled ahead of time, with native code that falls back to the interpreter function by function
([[aot]]). This page covers the embedding API, how the interpreter works, how to run and
test it, its speed and its limits. The
design is recorded in [[0003-interpreter|decision 0003]] (the engine),
[[0004-register-bytecode|decision 0004]] (its register code) and
[[0005-operand-variants-and-limits|decision 0005]] (constant operand forms, gas and the
memory cap), [[0008-exception-handling|decision 0008]] (exceptions) and [[0010-simd|decision 0010]]
(vectors).

## What runs

The whole WebAssembly 2.0 instruction set, plus exception handling and tail calls — the set the [[validation|validator]]
accepts:

- control flow: `unreachable`, `nop`, `block`, `loop`, `if`/`else`, `br`, `br_if`, `br_table`,
  `return`, `call`, `call_indirect`, with multi-value block types;
- exceptions: `try_table`, `throw`, `throw_ref`, with tags imported and exported; see
  [[#Exceptions]];
- tail calls: `return_call`, `return_call_indirect`, which take no stack however long the chain is;
- locals, globals, `drop`, `select` (typed and untyped);
- every numeric operator of `i32`, `i64`, `f32` and `f64`, sign extension, and the trapping and the
  saturating float-to-integer conversions;
- linear memory: every load and store, `memory.size`, `memory.grow`, and the bulk instructions
  `memory.init`, `data.drop`, `memory.copy`, `memory.fill`;
- reference types and tables: `ref.null`, `ref.is_null`, `ref.func`, `table.get`, `table.set`,
  `table.size`, `table.grow`, `table.fill`, `table.copy`, `table.init`, `elem.drop`;
- SIMD: every `v128` instruction of the 2.0 specification, not the relaxed ones
  ([[#Vectors|Vectors]]);
- instantiation: imports checked against their types, globals, tables and memories allocated,
  active element and data segments applied, declarative segments dropped, the start function run.

## Vectors

A `v128` value lives in one register like any other value. Its low 64 bits are in the value stack
and its high 64 bits at the same position of a second array, which exists only once a function
that handles vectors has run ([[0010-simd|decision 0010]]). The host sees `Value.V128(low, high)`,
with lane 0 in the low bits of `low`; `kwa run` prints it as `v128 i64x2 0x<low> 0x<high>` and does
not take one as an argument.

The operators are written lane by lane in Kotlin, in `execution/Vectors.kt`. They are correct but
not fast: guests get the results of SIMD code, not its speed. The AOT compiler leaves every
function with a vector to the interpreter. There is nothing to switch on.

Vectors can be the values of an exception and the arguments of a tail call like any other value, in
guests and in `Store.exception` and `ExceptionInstance.arguments`.

## Embedding API

Package `kwa.execution`:

```kotlin
val module = decodeModule(bytes).also { validateModule(it) }
val store = Store()
val log = store.hostFunction(FunctionType(listOf(ValueType.I32), emptyList())) { args ->
    println(args.single())
    emptyList()
}
val instance = store.instantiate(module) { from, name -> if (from == "env" && name == "log") log else null }
val results: List<Value> = instance.invoke("add", listOf(Value.I32(2), Value.I32(3)))
```

| Type | Role |
| --- | --- |
| `Store` | Owns every function, table, memory and global instance. Instances that link against each other share one store. Only `interrupt()` is thread-safe. |
| `Store(StoreLimits(maxMemoryBytes, gas, maxTableElements = n))` | A store whose guests are limited; see [[#Limits for guests\|Limits for guests]]. `Store()` has no limits. |
| `Store.gas` | The gas left, or `null` when the store does not meter; settable to refill. |
| `Store(StoreLimits(interruptible = true))` | Allows a watchdog to request cancellation with `store.interrupt()`, without turning on gas. |
| `Store.instantiate(module, imports)` | Links, allocates, initializes and starts a validated module. |
| `Store.instantiate(code.module, imports, precompiled = code)` | The same with native code loaded by `kwa.execution.aot.loadArtifact`; see [[aot]]. |
| `ImportResolver` | `(module, name) -> Extern?`: where the imports come from. |
| `ModuleInstance` | `exports`, `export(name)`, `invoke(name, arguments)`. |
| `FunctionInstance`, `TableInstance`, `MemoryInstance`, `GlobalInstance`, `TagInstance` | The externs; `Store.hostFunction`, `table`, `memory`, `global` and `tag` create host-side ones. |
| `Value` | A typed value at the boundary: `I32`, `I64`, `F32` and `F64` (raw bits, so NaN payloads survive), `FuncRef`, `ExternRef`, `ExnRef`. |
| `Trap` | Execution stopped; `kind` is a `TrapKind` whose `message` is the wording of the official tests. |
| `GuestException` | An exception of the guest that no guest frame caught; see [[#Exceptions]]. |
| `LinkException` | An import is missing (`unknown import`) or has another type (`incompatible import type`). |

A host function that throws a `Trap` traps the guest with it; one that throws a `HostExit` (WASI's
`proc_exit` throws `WasiExit`) stops the guest and reaches the caller of `invoke` unchanged; one that
throws a `GuestException` throws that exception into the guest, which can catch it; any other exception becomes a trap of kind `HostFunction` with the exception as its cause. After a trap the store and its instances stay
usable, with whatever the guest wrote before it.

`instantiate` expects a module that passed `validateModule`; it does not validate again.

### Exceptions

A guest throws an exception with a *tag* and the values the tag's type names; a `catch` clause names
a tag and gets the values. Tags are compared by identity, so modules that catch each other's
exceptions share one tag by import. The host takes part through three types:

```kotlin
val tag = store.tag(FunctionType(listOf(ValueType.I32), emptyList())) // or instance.export("tag") as TagInstance
val parse = store.hostFunction(PARSE_TYPE) { args ->
    val number = parse(args) ?: throw GuestException(store.exception(tag, listOf(Value.I32(ERROR_CODE))))
    listOf(number)
}
try {
    instance.invoke("main")
} catch (uncaught: GuestException) {
    if (uncaught.exception.tag === tag) println(uncaught.exception.arguments)
}
```

| What happens in Kotlin code | What the guest sees |
| --- | --- |
| A host function throws `GuestException` | An exception it can catch with the tag, `catch_all` or not at all |
| A host function throws any other exception | A trap of kind `HostFunction`. No clause catches it, `catch_all` included, so a bug in the host is never taken for an error the guest knows how to handle |
| A host function throws a `Trap` or a `HostExit` (`proc_exit`) | The guest stops; no clause catches either |
| `invoke` ends with a `GuestException` | Nobody caught the exception. In a host function it may be let through: a guest frame further out can then catch it |

Traps are not exceptions: `catch_all` does not catch a division by zero or an exhausted stack.
`throw_ref` of a null reference traps with `null exception reference`. A `GuestException` whose
exception belongs to another store becomes a trap of kind `HostFunction`.

Exception handling is always on. A module that does not use it pays nothing, and a `try_table` costs
nothing until something is thrown. `return_call` out of a `try_table` leaves it first, so its clauses
do not apply to the callee.

### Host deadlines

Keep store ownership on one thread. A watchdog may call `store.interrupt()` on an explicitly
interruptible store. A recorded request remains in force across nested guest calls until the
outer call exits. The next interpreter checkpoint throws `TrapKind.Interrupted`; the store can
be used again. An idle store ignores requests instead of queuing them. Stop or join the watchdog
before starting another call, since a late watchdog would otherwise target whichever guest call
is active when it runs.

Interruption is cooperative: the interpreter checks at the entry of every function, at every loop
header and when a host function returns, not inside host callbacks or within a single bulk operation.
A guest that reaches none of these before it returns completes normally. It is not a hard deadline,
does not roll back writes, and does not pause a blocked system call. Precompiled code is rejected for an
interruptible store because native code does not check these flags. The default store does not
accept interruption requests. Test the native hand-off with `mise run check` on Linux or macOS.

## How it works

1. **Compilation.** The first call of a function translates its stack code into register code: a
   flat `IntArray` in which each instruction is an opcode followed by its operands, and an operand
   is a register (a slot of the frame), a constant, or a code position. Wasm's operand stack
   disappears: its height at every instruction is known from validation, so the value at height `h`
   gets a register of its own, and the compiler resolves every stack access to a register. The
   design is recorded in [[0004-register-bytecode|decision 0004]].
2. **Frames.** A frame's registers are, in order: the parameters, the other locals, the function's
   constants (up to 64 distinct ones, copied in on entry), and one register per operand stack
   height. Every value is a 64-bit `Long`: `i32` and `f32` as their 32 bits sign-extended, `i64` and
   `f64` as their bits, a reference as an index into the store (a function address or an extern
   handle) or `-1` for null. Reinterpretations are therefore free, and floats are never boxed.
3. **No copies for reads.** `local.get` and constants emit nothing: the instruction that uses the
   value reads the local's or the constant's register directly. The compiler keeps, for each value on
   its model of the stack, the register that holds it. Before a local is written while an older read
   of it is still on the stack, that value is first copied to its own register. At every point where
   control flow merges (block, loop and `if` entry, `else`, `end`) all values are in their own
   registers, so every path agrees on where each value is.
4. **Fused instructions.** Common sequences become one instruction:

   | Stack code | Register instruction |
   | --- | --- |
   | `local.get a`, `local.get b`, `i32.add` | `i32.add r, a, b` (every operator reads registers) |
   | an operator, then `local.set x` (or `local.tee x`) | the operator writes `x` directly |
   | `local.get a`, `local.set b` | `move b, a` |
   | `i32.add` or `i32.sub` of a constant; `i64.add` or `i64.sub` of one that fits 32 bits | `i32.add_imm` / `i64.add_imm r, a, constant` |
   | `mul`, `and`, `or`, `xor`, `shl`, `shr_s`, `shr_u` of an `i32` constant, or of an `i64` one that fits 32 bits | `i32.mul_imm r, a, constant` and so on; shift amounts are masked when compiled |
   | an integer comparison with a constant, on either side | `i32.lt_s_imm r, a, constant` and so on; a constant on the left swaps the comparison (`lt` ↔ `gt`, `le` ↔ `ge`) |
   | a comparison with a constant, then `br_if` or `if` | `br_i32_<cmp>_imm a, constant, target` / `br_i64_<cmp>_imm` |
   | address, constant, `i32.store` or `i64.store` | `i32.store_imm address, constant, n` / `i64.store_imm` |
   | an `i32` or `i64` comparison (all ten of each), then `br_if` | `br_i32_<cmp> a, b, target` / `br_i64_<cmp>` |
   | an `i32` or `i64` comparison, then `if` | the negated compare-and-branch to `else` |
   | `i32.eqz` or `i64.eqz`, then `br_if` or `if` | `br_eqz` / `br_nez` / `br_i64_eqz` / `br_i64_nez` |
   | address, `i32.load offset=n` (also `i64.load`, `i32.load8_u`) | `i32.load r, address, n` |
   | address, value, `i32.store offset=n` (also `i64.store`, `i32.store8`) | `i32.store address, value, n` |
   | `return` or the function's end with one result | `return_one r` |

   The other loads, stores and numeric operators have one generic instruction each (`load`,
   `store`, `unary`, `binary`) that names the operator. The `_imm` forms are wasm3's "constant
   operand" variants; its "register" and "stack slot" variants need no counterpart here, because
   every operand is already a frame register (decision 0005). A commutative operator with the
   constant on the left (`2 * x`) is swapped so it gets the constant form too.
5. **Branches.** There is no label stack at run time. A branch that carries values compiles to
   moves into the target block's result registers followed by a jump; a `br_if` that needs moves
   branches around them on the negated condition. `br_table` jumps through a table whose entries
   point at the target or at a short move-and-jump stub. Code after an unconditional branch,
   `return` or `unreachable` is not compiled.
6. **Calls.** A call's arguments sit in consecutive registers at the top of the caller's frame; that
   register becomes the callee's frame base, so the arguments are its parameters without a copy, and
   the callee returns its results at its base. One `Interpreter` serves one call from the host and
   keeps all frames on one value stack, with an explicit call stack, so deep guest recursion does
   not consume the native stack. On entry to a function the value stack is grown to the frame size
   the compiler computed, so the loop itself does no bounds checks of its own.
7. **Traps.** Every trap is a Kotlin `Trap` exception thrown from the point of failure; it unwinds
   the interpreter, which is discarded.
8. **Exceptions.** A `try_table` compiles to no instruction. Its clauses go to a table of the function:
   the range of code positions they cover, the tag, the position to go on at and the register that
   gets the first value. A throw looks the current position up in that table, inner blocks first,
   then drops the frame and tries the caller at the position of its call, and so on. The operands
   below the label are already in their own registers, so there is nothing else to restore. When the
   last frame of the invocation is gone, a Kotlin `GuestException` carries the exception through the
   host function or the native code that made the call, and the lookup goes on in the next
   interpreter. An `exnref` is an index into a list of the store; when the list has grown large, the
   entries that no frame, table or global refers to are reused, so a guest that catches exceptions in
   an endless loop does not use up the host's memory. Registers have no types, so a number, or the
   low half of a vector, that equals an index only keeps that entry longer. An exception keeps the
   high halves of its vectors after the other values, as a call to the host does.
9. **Tail calls.** The arguments move down to the frame's base and the callee takes its place.
10. **Gas.** In a store with a gas limit, functions are compiled with a `gas n` instruction at the
   start of every straight-line run of code: the function entry, every loop header, every label a
   branch reaches, and the fall-through after every conditional branch. `n` is the number of Wasm
   instructions in the run. Unmetered stores get code without `gas`, so they do not pay for it.
11. **Interruption.** In an interruptible store, functions are compiled with an `interrupt` instruction
   at the function entry and at every loop header, after the `gas` there if any: every execution that
   does not end passes one of them again and again. It costs no gas. Other stores get code without it.

Linear memory is one `ByteArray`; every access computes the effective address as an unsigned
33-bit sum of the address register and the constant offset and checks it against the current size.
`memory.grow` copies the array.

`disassemble(CompiledFunction)` (internal) prints the register code one instruction per line, as
`position: name operands`; the unit tests use it to pin the translation.

## Turning it on and off

Execution is part of the runtime library and always available; there is no flag. From the command
line it is reached through `kwa run` (see [[usage#`kwa run`|usage]]) and `kwa script`, the test
runner's entry point. Programs that do not call `instantiate` pay nothing for it.

The register code replaced the stack code of T01.3 behind the same API; there is no switch back.
A function is compiled on its first call, and only then.

Native code is opt-in per instance: `instantiate(..., precompiled = code)` with an artifact from
`kwa compile` (`kwa run --allow-precompiled`). Without it nothing changes. A function with native
code is called directly by the interpreter, and native code calls interpreted functions back, so
one instance can mix both; see [[aot#Turning it on and off|aot.md]].

## Limits for guests

A `Store` takes `StoreLimits` (decision 0005); the CLI has `kwa run --gas`, `--max-memory`
and `--max-table-elements` ([[usage#`kwa run`|usage]]).

```kotlin
val store = Store(StoreLimits(maxMemoryBytes = 16L * PAGE_SIZE, gas = 1_000_000, maxTableElements = 10_000))
try {
    store.instantiate(module).invoke("main")
} catch (trap: Trap) {
    if (trap.kind == TrapKind.OutOfGas) store.gas = 1_000_000 // refill and go on
}
```

- **Gas.** Every Wasm instruction costs one unit. Gas is charged when a straight-line run of code
  starts, for the whole run, so a run that would go below zero traps with `out of gas`
  (`TrapKind.OutOfGas`) before any of it executes, and the gas left is then zero. A run left early
  (by a branch, a `return` or a trap) has still paid for all of it, so the
  charge can be a little more than the instructions executed, never less. A call charges the
  callee's instructions on top of the caller's. Gas is per store: every instance and every
  invocation in it draws from the same amount. `Store.gas` reads the rest and can refill it.
- **Memory.** `maxMemoryBytes` caps every linear memory of the store. A memory that starts larger
  fails to instantiate with `resource limit exceeded`; `memory.grow` past the cap returns -1, as
  the specification allows. A cap below one page (64 KiB) still lets a one-page memory exist, with
  only that many bytes, as wasm3 does for small devices: `memory.size` reports one page, an access
  past the cap traps with `out of bounds memory access`, and the memory cannot grow.
- **Tables.** `maxTableElements` caps the elements of all tables of the store together, because a
  module may declare many tables. A table that would start past the cap fails to instantiate with
  `resource limit exceeded`; `table.grow` past it returns -1, as the specification allows, and
  leaves the count unchanged. Tables that the host makes with `Store.table` count too. Elements
  stay counted as long as the store lives, also after a failed instantiation.
- **Native code.** The memory and table caps hold there as well, because both kinds of growth go
  through the store. Native code neither counts gas nor checks for interruption, so `instantiate`
  refuses precompiled code in a store with `gas` or `interruptible`: a limit that is set always
  holds. Run an untrusted guest in the interpreter when it must be stoppable ([[aot#Limitations|aot]]).
- All default to no limit. Without gas, a guest that loops forever runs until the host interrupts
  it ([[#Host deadlines|Host deadlines]]), or forever.

## Tests

- Unit tests in `runtime/src/commonTest/kotlin/kwa/execution`: the numeric operators, including
  the edge cases of division, truncation, rounding, NaN payloads and unsigned conversion
  (`NumericsTest`), and control flow, calls, memory, tables, globals, linking, the start function
  and host functions (`InterpreterTest`), and the register translation (`RegisterCodeTest`): the
  exact code of small functions, every fused instruction with both outcomes of every comparison,
  values kept alive across a write to their local, branches that carry values, loop parameters, an
  `if` without `else`, `br_table` stubs, skipped unreachable code, several results, calls, constants
  beyond the register limit and the unsigned 33-bit address check. `OperandVariantsTest` runs
  every constant operand form against the generic operators, with the constant on either side,
  32-bit and too-large `i64` constants and masked shift amounts. `LimitsTest` pins the gas charge
  of straight code, loops and fused compare-and-branch, the `out of gas` trap and refill, that
  metered and unmetered code compute the same, where an interruptible store gets its checkpoints, and
  the memory cap, including a sub-page memory, and the table cap: a guest that grows a table without
  end stops at it, and two instances share it. `InterruptTest` (Linux and macOS, as it needs a second thread and the AOT trap codes)
  interrupts a loop without calls and a call blocked in the host. `ExceptionsTest` covers exceptions
  and tail calls: which clause wins, what stays on the stack, frames dropped across functions, host
  functions and nested invocations, what a clause must not catch (traps, `HostExit`, other Kotlin
  exceptions), tags linked by type and compared by identity, `exnref` values in tables, globals and
  the host's hands, the reuse of their entries, and a million tail calls in one frame. `VectorTest` covers what moves a
  vector around in the engine, and `VectorExceptionsTest` the same for exceptions, tail calls and the
  host's side of both.
  CLI tests for `run` (with `--gas`, `--max-memory` and `--max-table-elements`) and `script` are in
  `cli/src/commonTest/kotlin/kwa/cli/RunTest.kt`.
- `scripts/smoke.sh` runs `kwa run` on `testdata/run.wasm`: results, multi-value output, traps,
  stack exhaustion, a missing import and a bad argument; on `testdata/exceptions.wasm`: a caught and an
  uncaught exception; and on `testdata/bench.wasm`, the
  [[#Speed|speed]] fixture, with small inputs.
- `scripts/spec.py` runs every executing command of the official core tests (`assert_return`,
  `assert_trap`, `assert_exhaustion`, `assert_exception`, `assert_unlinkable`, `assert_uninstantiable`, `action`,
  `register`) and prints pass and fail counts per script; see [[usage#Official core tests|usage]].

```sh
./gradlew check
scripts/smoke.sh cli/build/bin/macosArm64/releaseExecutable/kwa.kexe
scripts/spec.py cli/build/bin/macosArm64/releaseExecutable/kwa.kexe
```

## Speed

Measured on an Apple M3 Max with [hyperfine](https://github.com/sharkdp/hyperfine) (`-N -w 2 -r 10`),
`kwa run` of the release executable, wall time of the whole process (mean ± σ). "Stack code" is the
interpreter of T01.3 (pull request #5, commit `8aadbef`); "register code" is this one.

| Workload | Stack code | Register code | Speed-up |
| --- | --- | --- | --- |
| Counting loop, 10^8 iterations (`testdata/bench.wasm`, `loop`) | 4544 ± 21 ms | 602 ± 17 ms | 7.6× |
| `fib(30)`, i32, 1.3 million calls (`testdata/bench.wasm`, `fib`) | 220 ± 9 ms | 95 ± 2 ms | 2.3× |
| `fib(35)`, i64, 30 million calls (the research fib module) | 2409 ± 34 ms | 1006 ± 27 ms | 2.4× |
| BLAKE3, 1000 × 1 KiB (Zig module) | 322 ± 16 ms | 105 ± 5 ms | 3.1× |
| JSON, 1000 parses (Zig module) | 715 ± 32 ms | 230 ± 5 ms | 3.1× |
| Cold start, `noop` of the fib module | 4.7 ± 0.3 ms | 5.2 ± 0.6 ms | same within noise |

The loop runs 12 Wasm instructions per iteration, which the compiler turns into 4 register
instructions (`br_eqz`, `i32.add`, `i32.add_imm`, `br`): about 2.0 billion Wasm instructions a second,
against 264 million before. For comparison, Wasmtime 50.0.1's Pulley interpreter
(`--target pulley64`) on the same machine and day: `fib(35)` 537 ms, BLAKE3 62 ms, JSON 175 ms, so
KWA is now 1.3–1.9× behind Pulley, against 4.1–5.2× with the stack code.

To repeat the first two rows:

```sh
wasm-tools parse testdata/bench.wat -o testdata/bench.wasm   # only after editing bench.wat
hyperfine -N -w 2 -r 10 \
  "cli/build/bin/macosArm64/releaseExecutable/kwa.kexe run testdata/bench.wasm loop 100000000" \
  "cli/build/bin/macosArm64/releaseExecutable/kwa.kexe run testdata/bench.wasm fib 30"
```

The other modules are the guests of the runtime research (task T22); they are not in the repository.

### Constant operand forms and gas (T24)

Same machine and method, measured on 2026-12-01. "T23" is the register code without constant operand
forms; "T24" adds them; "T24, gas" is the same build with `--gas 10^18`, so every run is charged
but none runs out. Pulley is Wasmtime 50.0.1 with `--target pulley64`, which also compiles the module
on every run.

| Workload | T23 | T24 | T24, gas | Pulley |
| --- | --- | --- | --- | --- |
| Counting loop, 10^8 iterations | 599 ± 5 ms | 637 ± 7 ms | 864 ± 6 ms | 714 ± 10 ms |
| `fib(30)`, i32 | 95 ± 0 ms | 95 ± 1 ms | 103 ± 1 ms | 52 ± 0 ms |
| `fib(35)`, i64 | 1005 ± 12 ms | 1055 ± 12 ms | 1169 ± 12 ms | 537 ± 10 ms |
| BLAKE3, 1000 × 1 KiB | 105 ± 1 ms | 111 ± 1 ms | 110 ± 1 ms | 55 ± 0 ms |
| JSON, 1000 parses | 238 ± 3 ms | 248 ± 4 ms | 261 ± 4 ms | 162 ± 4 ms |

- The constant operand forms do not make these workloads faster; they are 0–6 % slower. A constant
  was already a register of its own (decision 0004), read from the frame like any other operand, so
  reading it from the code instead saves no work. What the forms do change is the dispatch: every
  new case in the interpreter's `when` moved the whole loop. Nine layouts of the new cases were
  measured (all in the `when`, none, the hot ones only, the rest specialized or generic); between
  them the counting loop varied from 581 to 711 ms and BLAKE3 from 104 to 122 ms, although the loop
  executes none of the new instructions. The layout kept is the most even one.
- Gas costs 0–36 %: nothing measurable on BLAKE3, 5 % on JSON, 8–11 % on calls, 36 % on the
  counting loop, whose 4 register instructions per iteration get two `gas` more: one at the loop
  header and one after the conditional exit.
- KWA's counting loop is faster than Pulley's; calls (`fib`) are about 2× behind, BLAKE3 2×,
  JSON 1.5×.

### Native code (T17)

Ahead-of-time compiled code runs these workloads 6–150× faster than the register code: `fib(30)`
in 7 ms, `fib(40)` in 367 ms, BLAKE3 in 9 ms, JSON in 37 ms. The table, with Wasmtime's AOT for
comparison, is in [[aot#Speed|aot.md]].

## Limits

| Limit | Value | Constant |
| --- | --- | --- |
| Pages in one memory | 32767 (just under 2 GiB): a Kotlin array holds fewer than 2^31 bytes. A module whose memory starts larger fails to instantiate with `resource limit exceeded`; `memory.grow` past it returns -1. | `MAX_MEMORY_PAGES` |
| Elements in one table | 10 000 000; a store can set less for all its tables with `maxTableElements` | `MAX_TABLE_ELEMENTS` |
| Nested guest calls in one invocation | 100 000, then `call stack exhausted` | `MAX_CALL_DEPTH` |
| Value stack of one invocation | 4 Mi slots (32 MiB, twice that with vectors), then `call stack exhausted`. A function whose parameters and declared locals alone exceed it traps the same way when it is first called, before its locals are expanded | `MAX_STACK_SLOTS` |
| Host functions re-entering the engine | 100 nested invocations | `MAX_NESTED_INVOCATIONS` |
| Constants of one function kept in registers | 64 distinct values; further ones are loaded from a pool by a `const` instruction where they are used | `MAX_CONSTANT_REGISTERS` |

Other limits:

- Vector instructions run lane by lane, without host SIMD, and are not compiled ahead of time. Relaxed SIMD
  is not supported.
- Gas counts Wasm instructions, not time. A time limit needs a watchdog thread of the embedder
  ([[#Host deadlines|Host deadlines]]); there is no built-in deadline.
- One thread. A `Store` must not be used from two threads at once, except for `interrupt()`.
- Each `ExternRef` passed into the store gets a new handle that lives as long as the store.
- `memory.grow` copies the whole memory; a memory is not a reserved address range yet (task T02).
- Speed: see [[#Speed|Speed]]. Dispatch is still one `when` over the opcode (Kotlin/Native has no
  guaranteed tail calls or computed goto). Ahead-of-time compilation to native code is in
  [[aot]] (T17); a JIT is task T18.
- `kwa run` provides only the WASI preview 1 imports ([[wasi]]); an exported function
  takes only numeric arguments, and floats are printed in Kotlin's notation.
