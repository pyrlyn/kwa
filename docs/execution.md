# Execution

KWA executes a validated module with an interpreter written in Kotlin. This page covers the
embedding API, how the interpreter works, how to run and test it, and its limits. The design is
recorded in [decision 0003](decisions/0003-interpreter.md).

## What runs

The whole WebAssembly 2.0 instruction set except SIMD — the set the [validator](validation.md)
accepts:

- control flow: `unreachable`, `nop`, `block`, `loop`, `if`/`else`, `br`, `br_if`, `br_table`,
  `return`, `call`, `call_indirect`, with multi-value block types;
- locals, globals, `drop`, `select` (typed and untyped);
- every numeric operator of `i32`, `i64`, `f32` and `f64`, sign extension, and the trapping and the
  saturating float-to-integer conversions;
- linear memory: every load and store, `memory.size`, `memory.grow`, and the bulk instructions
  `memory.init`, `data.drop`, `memory.copy`, `memory.fill`;
- reference types and tables: `ref.null`, `ref.is_null`, `ref.func`, `table.get`, `table.set`,
  `table.size`, `table.grow`, `table.fill`, `table.copy`, `table.init`, `elem.drop`;
- instantiation: imports checked against their types, globals, tables and memories allocated,
  active element and data segments applied, declarative segments dropped, the start function run.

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
| `Store` | Owns every function, table, memory and global instance. Instances that link against each other share one store. Not thread-safe. |
| `Store.instantiate(module, imports)` | Links, allocates, initializes and starts a validated module. |
| `ImportResolver` | `(module, name) -> Extern?`: where the imports come from. |
| `ModuleInstance` | `exports`, `export(name)`, `invoke(name, arguments)`. |
| `FunctionInstance`, `TableInstance`, `MemoryInstance`, `GlobalInstance` | The externs; `Store.hostFunction`, `table`, `memory` and `global` create host-side ones. |
| `Value` | A typed value at the boundary: `I32`, `I64`, `F32` and `F64` (raw bits, so NaN payloads survive), `FuncRef`, `ExternRef`. |
| `Trap` | Execution stopped; `kind` is a `TrapKind` whose `message` is the wording of the official tests. |
| `LinkException` | An import is missing (`unknown import`) or has another type (`incompatible import type`). |

A host function that throws a `Trap` traps the guest with it; any other exception becomes a trap of
kind `HostFunction` with the exception as its cause. After a trap the store and its instances stay
usable, with whatever the guest wrote before it.

`instantiate` expects a module that passed `validateModule`; it does not validate again.

## How it works

1. **Compilation.** The first call of a function compiles its instruction list into a flat
   `IntArray`: an opcode followed by its immediates. The matching `else` and `end` of every
   `block`, `loop` and `if` are resolved to code positions once, so the interpreter never searches
   for them. 64-bit constants go into a side pool. The compiler also bounds, from the instructions,
   how many operands and labels the function can have open at once.
2. **Slots.** Every value lives in a 64-bit `Long` slot: `i32` and `f32` as their 32 bits
   sign-extended, `i64` and `f64` as their bits, a reference as an index into the store (a function
   address or an extern handle) or `-1` for null. Reinterpretations are therefore free, and floats
   are never boxed.
3. **Stacks.** One `Interpreter` serves one call from the host. It owns a value stack (each frame's
   locals, then its operands), a label stack (for each open block: the height a branch restores,
   how many values it carries and where it continues) and a call stack. A guest-to-guest call
   pushes a frame and stays in the same loop, so deep guest recursion does not consume the native
   stack. On entry to a function the stacks are grown to the bounds the compiler computed, so the
   loop itself does no bounds checks of its own.
4. **Branches.** `br n` copies the label's values down to its height, pops `n + 1` labels and jumps.
   A loop's label continues at the `loop` instruction, which pushes the label again. The function
   body has a label of its own whose continuation is the final `return`.
5. **Traps.** Every trap is a Kotlin `Trap` exception thrown from the point of failure; it unwinds
   the interpreter, which is discarded.

Linear memory is one `ByteArray`; every access computes the effective address as an unsigned
33-bit sum and checks it against the current size. `memory.grow` copies the array.

## Turning it on and off

Execution is part of the runtime library and always available; there is no flag. From the command
line it is reached through `kwa run` (see [usage](usage.md#kwa-run)) and `kwa script`, the test
runner's entry point. Programs that do not call `instantiate` pay nothing for it.

## Tests

- Unit tests in `runtime/src/commonTest/kotlin/kwa/execution`: the numeric operators, including
  the edge cases of division, truncation, rounding, NaN payloads and unsigned conversion
  (`NumericsTest`), and control flow, calls, memory, tables, globals, linking, the start function
  and host functions (`InterpreterTest`). CLI tests for `run` and `script` are in
  `cli/src/commonTest/kotlin/kwa/cli/RunTest.kt`.
- `scripts/smoke.sh` runs `kwa run` on `testdata/run.wasm`: results, multi-value output, traps,
  stack exhaustion, a missing import and a bad argument.
- `scripts/spec.py` runs every executing command of the official core tests (`assert_return`,
  `assert_trap`, `assert_exhaustion`, `assert_unlinkable`, `assert_uninstantiable`, `action`,
  `register`) and prints pass and fail counts per script; see [usage](usage.md#official-core-tests).

```sh
./gradlew check
scripts/smoke.sh cli/build/bin/macosArm64/releaseExecutable/kwa.kexe
scripts/spec.py cli/build/bin/macosArm64/releaseExecutable/kwa.kexe
```

## Limits

| Limit | Value | Constant |
| --- | --- | --- |
| Pages in one memory | 32767 (just under 2 GiB): a Kotlin array holds fewer than 2^31 bytes. A module whose memory starts larger fails to instantiate with `resource limit exceeded`; `memory.grow` past it returns -1. | `MAX_MEMORY_PAGES` |
| Elements in one table | 10 000 000 | `MAX_TABLE_ELEMENTS` |
| Nested guest calls in one invocation | 100 000, then `call stack exhausted` | `MAX_CALL_DEPTH` |
| Value stack of one invocation | 4 Mi slots (32 MiB), then `call stack exhausted` | `MAX_STACK_SLOTS` |
| Host functions re-entering the engine | 100 nested invocations | `MAX_NESTED_INVOCATIONS` |

Other limits:

- SIMD (`v128`) is not supported (task T11); such modules do not get past the decoder.
- No fuel or time limit: a guest that loops forever runs forever (task T16).
- One thread. A `Store` must not be used from two threads at once.
- Each `ExternRef` passed into the store gets a new handle that lives as long as the store.
- `memory.grow` copies the whole memory; a memory is not a reserved address range yet (task T02).
- Speed: a plain `switch` interpreter over 64-bit slots. On an M3 Max a counting loop runs about
  270 million instructions a second, and `fib(30)` (1.3 million calls) takes 0.2 s. AOT and JIT are
  tasks T17 and T18.
- `kwa run` provides no imports (WASI is task T05), takes only numeric arguments and prints floats
  in Kotlin's notation.
