package kwa.execution.aot

import kwa.binary.decodeModule
import kwa.execution.GuestException
import kwa.execution.ImportResolver
import kwa.execution.ModuleInstance
import kwa.execution.PAGE_SIZE
import kwa.execution.Store
import kwa.execution.StoreLimits
import kwa.execution.Trap
import kwa.execution.TrapKind
import kwa.execution.Value
import kwa.execution.WasmFunction
import kwa.execution.instantiate
import kwa.module.FunctionType
import kwa.module.ValueType
import kwa.validation.ModuleValidationException
import kwa.validation.validateModule
import kwa.wasi.HostFileSystem
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

// The AOT tests compile testdata/aot.wasm with the clang on the PATH (or KWA_CC), as
// `kwa compile` does, and check that native code and the interpreter agree on every export.

/** Snapshot of testdata/aot.wasm (wasm-tools parse testdata/aot.wat). */
private val AOT_MODULE: ByteArray =
    hex(
        """
        0061736d01000000015e1160027f7f017f60017f017f60017f017e60027e7e017e60017e017e60017c017f60017d017e
        60027d7d017d60027c7e017c60027c7c017f60027f7f027f7f60037f7e7e017e60037f7f7f017f6000017f6000006001
        7d017d60017c017c020c0104686f73740361646400000325240000010201000003010405060507080902010101010101
        0b0c000d010e0101010f10100f0404017000060504010101030612027f0141000b7c0044000000000000f83f0b07ce02
        22036669620003056669623634000405636f756e740005056469765f7300060572656d5f730007076469765f75363400
        08046269747300090477696465000a057472756e63000b097472756e635f753634000c097472756e635f736174000d05
        666c6f6174000e06646f75626c65000f07636f6d706172650010066d656d6f727900110467726f7700120462756c6b00
        13046c6f61640014047469636b0015067377697463680016047061697200170673656c656374001808696e6469726563
        74001904686f7374001a0a7461626c655f73697a65001b0e63616c6c735f66616c6c6261636b001c0b756e7265616368
        61626c65001d0464656570001e0e66616c6c6261636b5f63616c6c73001f09636f756e74646f776e0020087375625f7a
        65726f0021076d756c5f6f6e6500220b6469765f6e65675f6f6e6500230e70726f6d6f74655f64656d6f74650024090f
        020041000b030102030041050b01200ad404240700200020016a0b0700200020016b0b1c002000410248047f20000520
        0041016b1003200041026b10036a0b0b2901027e42012102024003402000450d01200120027c20022101210220004101
        6b21000c000b0b20010b2101017f024003402000450d01200120006a2101200041016b21000c000b0b20010b07002000
        20016d0b0700200020016f0b070020002001800b1d002000672000686a2000696a20004105777320004121766a2000c0
        6a0b1800200042037e200042c1008685200042078a7c2000c47d0b05002000aa0b05002000af0b06002000fc030b1b00
        200020019620002001979220009092200191922000200198940b160020009c2001baa02301a220009a99a12000b6bba3
        0b190020002001632000200162410174722000200166410274720b1c00200020002d001041e4006a3b01202000290310
        20002e0120ac7c0b0c00200040003f004110746a0b240041c00020004108fc0b0041c80041104108fc0a000041c00028
        020041cc002802006a0b070020002802000b0b00230020006a240023000b1f00027f02400240024020000e020001020b
        410a0c020b41140c010b411e0b0b150020004101020a41026a0b6c2000040141016a0b0b09002001200220001b0b0b00
        2001200220001100000b0b0020002001100041016a0b0500fc10000b0700101b20006a0b0300000b0900200041016a10
        1e0b0a00fc1000200010036a0b1800200045047f410005200041016b410511010041016a0b0b0a002000430000000093
        0b0e00200044000000000000f03fa20b0e00200044000000000000f0bfa30b06002000bbb60b0b0e010041100b080102
        0304050607080067046e616d650137070008686f73745f6164640103616464020373756203036669621b0a7461626c65
        5f73697a651e04646565702009636f756e74646f776e0209010402010161020162040901000662696e61727907110200
        07636f756e74657201057363616c65
        """,
    )

/** `grow` returns the old size plus the new size shifted by this many bits. */
private const val PAGE_SHIFT = 16

/** A memory cap below one page, past the data segment of the fixture (bytes 16 to 23). */
private const val SUB_PAGE_BYTES = 100

private const val GAS = 1_000L

/** testdata/aot-ping.wasm: "ping" recurses through element 0 of its exported table. */
private val PING_MODULE: ByteArray =
    hex(
        """
        0061736d0100000001060160017f017f03020100040401700001071002057461626c6501000470696e6700000a1a0118
        00200045047f410005200041016b410011000041016a0b0b
        """,
    )

/** testdata/aot-pong.wasm: puts a function that calls "ping" into ping's table. */
private val PONG_MODULE: ByteArray =
    hex(
        """
        0061736d0100000001060160017f017f021c020470696e670470696e6700000470696e67057461626c65017000010302
        01000907010041000b01010a08010600200010000b0014046e616d65010d02000470696e670104706f6e67
        """,
    )

/** testdata/exceptions.wasm: native and interpreted functions in turn, with an exception between them. */
private val EXCEPTIONS_MODULE: ByteArray =
    hex(
        """
        0061736d01000000010a0260017f0060017f017f030504010101010d03010000072504086e6567617469766504000664
        6f75626c6500010567756172640002056f7574657200030a3404100020004100480440200008000b20000b0900200010
        0041026c0b0d001f7f01000000200010010b0b09002000100241016a0b002b046e616d650117030005636865636b0106
        646f75626c65020567756172640b0b0100086e65676174697665
        """,
    )

/** NaNs with the quiet bit clear (the payload of float_exprs.wast), and the quiet bit with the exponent. */
private const val SIGNALLING_NAN_F32 = 0x7FA0_0000
private const val QUIET_NAN_F32 = 0x7FC0_0000
private const val SIGNALLING_NAN_F64 = 0x7FF4_0000_0000_0000L
private const val QUIET_NAN_F64 = 0x7FF8_0000_0000_0000L

/**
 * Deeper than [kwa.execution.MAX_NESTED_INVOCATIONS] and within the native stack budget. Every
 * level passes through a callback and Kotlin frames, about 4 KiB of stack in the debug test build,
 * so the 4 MiB budget holds about 500 levels of ping-pong (two callbacks a level) there.
 */
private const val DEEP_RECURSION = 300

/** Far deeper than the native stack budget allows. */
private const val ENDLESS_RECURSION = 100_000_000

private const val HEX_RADIX = 16
private const val HEX_DIGITS_PER_BYTE = 2

private fun hex(text: String): ByteArray =
    text
        .filterNot { it.isWhitespace() }
        .chunked(HEX_DIGITS_PER_BYTE)
        .map { it.toInt(HEX_RADIX).toByte() }
        .toByteArray()

/** Compiled once: clang takes a moment, and every test reads the same artifact. */
private val ARTIFACT: CompiledArtifact by lazy { compileArtifact(AOT_MODULE) }

private val BINARY = FunctionType(listOf(ValueType.I32, ValueType.I32), listOf(ValueType.I32))

/** `host.add`, the import of the fixture. */
private fun hostImports(store: Store): ImportResolver {
    val add = store.hostFunction(BINARY) { (a, b) -> listOf(Value.I32((a as Value.I32).value + (b as Value.I32).value)) }
    return ImportResolver { module, name -> if (module == "host" && name == "add") add else null }
}

/** An interpreted instance of the fixture. */
private fun interpreted(limits: StoreLimits = StoreLimits()): ModuleInstance {
    val module = decodeModule(AOT_MODULE).also { validateModule(it) }
    val store = Store(limits)
    return store.instantiate(module, hostImports(store))
}

/** An instance of the fixture made from its artifact, after a round trip through its bytes. */
private fun native(
    artifact: ByteArray = ARTIFACT.bytes,
    limits: StoreLimits = StoreLimits(),
): ModuleInstance {
    val code = loadArtifact(artifact)
    val store = Store(limits)
    return store.instantiate(code.module, hostImports(store), code)
}

/** A call's outcome in a form two engines can be compared by: the results, or the trap kind. */
private fun outcome(
    instance: ModuleInstance,
    name: String,
    arguments: List<Value>,
): Any =
    try {
        instance.invoke(name, arguments).map(::comparable)
    } catch (trap: Trap) {
        trap.kind
    }

/** Floats by their bits, except that any NaN equals any other: their payloads may differ. */
private fun comparable(value: Value): Any =
    when (value) {
        is Value.F32 -> if (value.value.isNaN()) "nan" else value
        is Value.F64 -> if (value.value.isNaN()) "nan" else value
        else -> value
    }

private fun i32(value: Int) = Value.I32(value)

private fun i64(value: Long) = Value.I64(value)

private fun f32(value: Float) = Value.f32(value)

private fun f64(value: Double) = Value.f64(value)

/** Calls in order: some of them change memory or globals, which the later ones then read. */
private val CALLS: List<Pair<String, List<Value>>> =
    listOf(
        "fib" to listOf(i32(0)),
        "fib" to listOf(i32(1)),
        "fib" to listOf(i32(20)),
        "fib64" to listOf(i32(0)),
        "fib64" to listOf(i32(90)),
        "count" to listOf(i32(0)),
        "count" to listOf(i32(100_000)),
        "div_s" to listOf(i32(-7), i32(2)),
        "div_s" to listOf(i32(1), i32(0)),
        "div_s" to listOf(i32(Int.MIN_VALUE), i32(-1)),
        "rem_s" to listOf(i32(Int.MIN_VALUE), i32(-1)),
        "rem_s" to listOf(i32(-7), i32(2)),
        "rem_s" to listOf(i32(-7), i32(0)),
        "div_u64" to listOf(i64(-1), i64(3)),
        "bits" to listOf(i32(0)),
        "bits" to listOf(i32(-1)),
        "bits" to listOf(i32(0x1234_5678)),
        "wide" to listOf(i64(0)),
        "wide" to listOf(i64(-1)),
        "wide" to listOf(i64(Long.MIN_VALUE)),
        "trunc" to listOf(f64(-1.9)),
        "trunc" to listOf(f64(2147483647.9)),
        "trunc" to listOf(f64(2147483648.0)),
        "trunc" to listOf(f64(Double.NaN)),
        "trunc_u64" to listOf(f32(1.5f)),
        "trunc_u64" to listOf(f32(-1f)),
        "trunc_u64" to listOf(f32(1.8e19f)),
        "trunc_u64" to listOf(f32(1.9e19f)),
        "trunc_sat" to listOf(f64(Double.NaN)),
        "trunc_sat" to listOf(f64(-5.0)),
        "trunc_sat" to listOf(f64(1e20)),
        "trunc_sat" to listOf(f64(3.7)),
        "float" to listOf(f32(1.5f), f32(-2.25f)),
        "float" to listOf(f32(-0f), f32(0f)),
        "float" to listOf(f32(Float.NaN), f32(1f)),
        "double" to listOf(f64(2.75), i64(5)),
        "double" to listOf(f64(-1.5), i64(-1)),
        "compare" to listOf(f64(1.0), f64(2.0)),
        "compare" to listOf(f64(Double.NaN), f64(1.0)),
        "compare" to listOf(f64(2.0), f64(2.0)),
        "memory" to listOf(i32(0)),
        "memory" to listOf(i32(4)),
        "memory" to listOf(i32(65535)),
        "load" to listOf(i32(16)),
        "load" to listOf(i32(65533)),
        "load" to listOf(i32(-1)),
        "grow" to listOf(i32(0)),
        "grow" to listOf(i32(1)),
        "grow" to listOf(i32(5)),
        "load" to listOf(i32(65536 + 4)),
        "bulk" to listOf(i32(0x11)),
        "tick" to listOf(i32(1)),
        "tick" to listOf(i32(41)),
        "switch" to listOf(i32(0)),
        "switch" to listOf(i32(1)),
        "switch" to listOf(i32(2)),
        "switch" to listOf(i32(-1)),
        "pair" to listOf(i32(0)),
        "pair" to listOf(i32(5)),
        "select" to listOf(i32(0), i64(1), i64(2)),
        "select" to listOf(i32(7), i64(1), i64(2)),
        "indirect" to listOf(i32(0), i32(5), i32(3)),
        "indirect" to listOf(i32(1), i32(5), i32(3)),
        "indirect" to listOf(i32(2), i32(5), i32(3)),
        "indirect" to listOf(i32(3), i32(5), i32(3)),
        "indirect" to listOf(i32(9), i32(5), i32(3)),
        "host" to listOf(i32(2), i32(3)),
        "table_size" to emptyList(),
        "calls_fallback" to listOf(i32(1)),
        "fallback_calls" to listOf(i32(10)),
        "countdown" to listOf(i32(1_000)),
        "unreachable" to emptyList(),
        "deep" to listOf(i32(0)),
        // After the traps the instance must still work.
        "fib" to listOf(i32(10)),
        "tick" to listOf(i32(0)),
    )

class AotTest {
    @Test
    fun nativeCodeAgreesWithTheInterpreter() {
        val reference = interpreted()
        val compiled = native()
        for ((name, arguments) in CALLS) {
            assertEquals(outcome(reference, name, arguments), outcome(compiled, name, arguments), "$name $arguments")
        }
        assertEquals(reference.memoryBytes(), compiled.memoryBytes())
        // And the code that ran was native: every compiled export has an entry point bound to it.
        for (index in ARTIFACT.compiledFunctions) {
            assertTrue((compiled.functions[index] as WasmFunction).native != null, "function $index")
        }
    }

    @Test
    fun trapsAreReportedWithTheirKind() {
        val compiled = native()
        assertEquals(TrapKind.IntegerDivideByZero, outcome(compiled, "div_s", listOf(i32(1), i32(0))))
        assertEquals(TrapKind.IntegerOverflow, outcome(compiled, "div_s", listOf(i32(Int.MIN_VALUE), i32(-1))))
        assertEquals(TrapKind.InvalidConversionToInteger, outcome(compiled, "trunc", listOf(f64(Double.NaN))))
        assertEquals(TrapKind.IntegerOverflow, outcome(compiled, "trunc", listOf(f64(3e9))))
        assertEquals(TrapKind.MemoryOutOfBounds, outcome(compiled, "load", listOf(i32(65533))))
        assertEquals(TrapKind.Unreachable, outcome(compiled, "unreachable", emptyList()))
        assertEquals(TrapKind.CallStackExhausted, outcome(compiled, "deep", listOf(i32(0))))
        assertEquals(TrapKind.IndirectCallTypeMismatch, outcome(compiled, "indirect", listOf(i32(2), i32(1), i32(1))))
        assertEquals(TrapKind.UninitializedElement, outcome(compiled, "indirect", listOf(i32(3), i32(1), i32(1))))
        assertEquals(TrapKind.UninitializedElement, outcome(compiled, "indirect", listOf(i32(4), i32(1), i32(1))))
        assertEquals(TrapKind.UndefinedElement, outcome(compiled, "indirect", listOf(i32(9), i32(1), i32(1))))
    }

    @Test
    fun aHostTrapCrossesNativeFrames() {
        val code = loadArtifact(ARTIFACT.bytes)
        val store = Store()
        val failing = store.hostFunction(BINARY) { throw Trap(TrapKind.Unreachable, "from the host") }
        val instance = store.instantiate(code.module, { _, _ -> failing }, code)
        val trap = assertFailsWith<Trap> { instance.invoke("host", listOf(i32(1), i32(2))) }
        assertEquals("unreachable: from the host", trap.message)
        assertEquals(listOf<Value>(i32(55)), instance.invoke("fib", listOf(i32(10))))
    }

    @Test
    fun anExceptionCrossesNativeFrames() {
        val artifact = compileArtifact(EXCEPTIONS_MODULE)
        assertEquals(mapOf(0 to "exception instructions", 2 to "exception instructions"), artifact.fallbacks)
        val code = loadArtifact(artifact.bytes)
        val instance = Store().instantiate(code.module, precompiled = code)
        // Twice: the caught exception must leave nothing behind in the native binding.
        repeat(2) {
            // outer (native) calls guard, guard calls double (native), double calls check, check throws.
            assertEquals(listOf<Value>(i32(-3)), instance.invoke("outer", listOf(i32(-4))))
            assertEquals(listOf<Value>(i32(9)), instance.invoke("outer", listOf(i32(4))))
        }
        val uncaught = assertFailsWith<GuestException> { instance.invoke("double", listOf(i32(-4))) }
        assertEquals(listOf<Value>(i32(-4)), uncaught.exception.arguments)
        assertEquals(listOf<Value>(i32(8)), instance.invoke("double", listOf(i32(4))))
    }

    @Test
    fun aSignallingNanComesBackQuiet() {
        val compiled = native()
        val f32 = Value.F32(SIGNALLING_NAN_F32)
        val f64 = Value.F64(SIGNALLING_NAN_F64)
        for (name in listOf("sub_zero", "promote_demote")) {
            val bits = (compiled.invoke(name, listOf(f32)).single() as Value.F32).bits
            assertEquals(QUIET_NAN_F32, bits and QUIET_NAN_F32, name)
        }
        for (name in listOf("mul_one", "div_neg_one")) {
            val bits = (compiled.invoke(name, listOf(f64)).single() as Value.F64).bits
            assertEquals(QUIET_NAN_F64, bits and QUIET_NAN_F64, name)
        }
    }

    @Test
    fun indirectRecursionIsBoundedByTheStackNotByHostNesting() {
        val compiled = native()
        assertEquals(i32(DEEP_RECURSION), compiled.invoke("countdown", listOf(i32(DEEP_RECURSION))).single())
        assertEquals(TrapKind.CallStackExhausted, outcome(compiled, "countdown", listOf(i32(ENDLESS_RECURSION))))
        assertEquals(i32(1), compiled.invoke("countdown", listOf(i32(1))).single())
    }

    @Test
    fun recursionAcrossInstancesSharesOneStackBudget() {
        // Each instance's native code checks the stack; the limit must be the one set by the
        // outermost native call of the store, or alternating instances would never hit it.
        val ping = loadArtifact(compileArtifact(PING_MODULE).bytes)
        val pong = loadArtifact(compileArtifact(PONG_MODULE).bytes)
        val store = Store()
        val first = store.instantiate(ping.module, precompiled = ping)
        store.instantiate(pong.module, { _, name -> first.export(name) }, pong)
        assertEquals(i32(DEEP_RECURSION), first.invoke("ping", listOf(i32(DEEP_RECURSION))).single())
        assertEquals(TrapKind.CallStackExhausted, outcome(first, "ping", listOf(i32(ENDLESS_RECURSION))))
        assertEquals(i32(2), first.invoke("ping", listOf(i32(2))).single())
    }

    @Test
    fun theMemoryCapHoldsInNativeCode() {
        // Two pages: the first grow by one succeeds, the next fails, in both engines.
        val twoPages = StoreLimits(maxMemoryBytes = 2L * PAGE_SIZE)
        val reference = interpreted(twoPages)
        val compiled = native(limits = twoPages)
        val growCalls = listOf(1, 1, 0).map { "grow" to listOf(i32(it)) } + ("load" to listOf(i32(2 * PAGE_SIZE - Int.SIZE_BYTES)))
        for ((name, arguments) in growCalls) {
            assertEquals(outcome(reference, name, arguments), outcome(compiled, name, arguments), "$name $arguments")
        }
        assertEquals(i32(2 + (2 shl PAGE_SHIFT)), compiled.invoke("grow", listOf(i32(0))).single())

        // Below a page the memory has only the capped bytes, and native bounds checks see that.
        val small = StoreLimits(maxMemoryBytes = SUB_PAGE_BYTES.toLong())
        val tiny = native(limits = small)
        assertEquals(i32(0), tiny.invoke("load", listOf(i32(SUB_PAGE_BYTES - Int.SIZE_BYTES))).single())
        assertEquals(TrapKind.MemoryOutOfBounds, outcome(tiny, "load", listOf(i32(SUB_PAGE_BYTES - Int.SIZE_BYTES + 1))))
        assertEquals(outcome(interpreted(small), "grow", listOf(i32(1))), outcome(tiny, "grow", listOf(i32(1))))
    }

    @Test
    fun aStoreThatMetersGasRefusesNativeCode() {
        val code = loadArtifact(ARTIFACT.bytes)
        val store = Store(StoreLimits(gas = GAS))
        val failure = assertFailsWith<IllegalArgumentException> { store.instantiate(code.module, hostImports(store), code) }
        assertEquals("native code does not meter gas; a store with gas runs modules in the interpreter", failure.message)
    }

    @Test
    fun anInterruptibleStoreRefusesNativeCode() {
        val code = loadArtifact(ARTIFACT.bytes)
        val store = Store(StoreLimits(interruptible = true))
        val imports = hostImports(store)
        val failure = assertFailsWith<IllegalArgumentException> { store.instantiate(code.module, imports, code) }
        assertEquals(
            "native code has no interrupt checkpoints; an interruptible store runs modules in the interpreter",
            failure.message,
        )
    }

    @Test
    fun unsupportedFunctionsStayInTheInterpreter() {
        val module = decodeModule(AOT_MODULE)
        val imported = module.imports.size
        val fallbacks = listOf("table_size", "fallback_calls").map { name -> module.exports.single { it.name == name }.index.toInt() }
        assertEquals(fallbacks.associateWith { "table instructions" }, ARTIFACT.fallbacks)
        assertEquals((imported until module.functionSpace.size).filter { it !in fallbacks }, ARTIFACT.compiledFunctions)
        assertEquals(ARTIFACT.compiledFunctions, loadArtifact(ARTIFACT.bytes).compiledFunctions)
    }

    @Test
    fun theHeaderNamesModuleEngineAndTarget() {
        val header = readArtifactHeader(ARTIFACT.bytes)
        assertEquals(AOT_ABI_VERSION, header.formatVersion)
        assertEquals(ENGINE_VERSION, header.engineVersion)
        assertEquals(hostTargetTriple(), header.targetTriple)
        assertContentEquals(sha256(AOT_MODULE), header.moduleHash)
    }

    @Test
    fun mismatchedHeadersAreRejected() {
        val bytes = ARTIFACT.bytes
        val engineAt = ARTIFACT_MAGIC.size + 2 * Int.SIZE_BYTES
        val tripleAt = engineAt + ENGINE_VERSION.length + Int.SIZE_BYTES
        val hashAt = tripleAt + hostTargetTriple().length
        val moduleAt = bytes.size - AOT_MODULE.size - Int.SIZE_BYTES - libraryLength(bytes) - Int.SIZE_BYTES

        fun rejected(
            expected: AotError,
            at: Int,
        ) {
            val changed = bytes.copyOf()
            changed[at] = (changed[at] + 1).toByte()
            val failure = assertFailsWith<AotException>("byte $at") { loadArtifact(changed) }
            assertEquals(expected, failure.error, failure.message)
        }
        rejected(AotError.Malformed, 0)
        rejected(AotError.FormatVersionMismatch, ARTIFACT_MAGIC.size)
        rejected(AotError.EngineVersionMismatch, engineAt)
        rejected(AotError.TargetMismatch, tripleAt)
        rejected(AotError.ModuleHashMismatch, hashAt)
        rejected(AotError.ModuleHashMismatch, moduleAt + AOT_MODULE.size - 1)
        for (cut in listOf(0, ARTIFACT_MAGIC.size, hashAt, bytes.size - 1)) {
            val failure = assertFailsWith<AotException>("cut at $cut") { loadArtifact(bytes.copyOf(cut)) }
            assertEquals(AotError.Malformed, failure.error)
        }
        assertEquals(AotError.Malformed, assertFailsWith<AotException> { loadArtifact(bytes + 0) }.error)
    }

    @Test
    fun codeOfAnotherModuleIsRefused() {
        val code = loadArtifact(ARTIFACT.bytes)
        val other = decodeModule(AOT_MODULE).also { validateModule(it) }
        val store = Store()
        assertFailsWith<IllegalArgumentException> { store.instantiate(other, hostImports(store), code) }
    }

    @Test
    fun invalidModulesAreNotCompiled() {
        // A function that claims an i32 result and leaves nothing.
        val invalid = hex("0061736d01000000010501600001 7f030201000a040102000b")
        assertFailsWith<ModuleValidationException> { compileArtifact(invalid) }
    }

    @Test
    fun theIrCompilesForEveryTarget() {
        // Each backend selects instructions differently (x86-64 cannot select llvm.maximum in a
        // strictfp function, for one), so the IR must compile for every target, not only the host.
        val module = decodeModule(AOT_MODULE)
        for (triple in AOT_TARGETS) {
            val emitted = emitLlvmModule(module, triple)
            assertTrue(buildLibrary(emitted.text, triple, AotOptions(), link = false).isNotEmpty(), triple)
        }
    }

    @Test
    fun aMissingCompilerIsReported() {
        val failure = assertFailsWith<AotException> { compileArtifact(AOT_MODULE, AotOptions(compiler = "kwa-no-such-clang")) }
        assertEquals(AotError.Toolchain, failure.error)
    }

    @Test
    fun theCompilerWorksInADirectoryOfItsOwn() {
        // Regression: the IR, the library and the log were `<unique name>.ll`, `.so` and `.log` next to
        // each other in the shared scratch directory, where another user could put them first.
        val shared = createScratchDirectory(scratchDirectory(AotOptions()))
        try {
            // `echo` exits with 0 and builds nothing, so the failure names the library it expected.
            val options = AotOptions(compiler = "echo", scratchDirectory = shared)
            val failure = assertFailsWith<AotException> { compileArtifact(AOT_MODULE, options) }
            val message = failure.message.orEmpty()
            val path = message.substring(message.indexOf(shared), message.indexOf(SCRATCH_LIBRARY))
            assertTrue(path.startsWith("$shared/kwa-aot-") && path.endsWith("/"), message)
            assertEquals(1, path.removePrefix("$shared/").count { it == '/' }, message)
            assertTrue(HostFileSystem(shared).list(emptyList()).isEmpty(), "the scratch files are gone")
        } finally {
            removeDirectory(shared)
        }
    }

    @Test
    fun hostCallsCanReenterCompiledCode() {
        val code = loadArtifact(ARTIFACT.bytes)
        val store = Store()
        lateinit var instance: ModuleInstance
        // host.add calls back into the instance: fib(a) + b, through native code again.
        val reentrant =
            store.hostFunction(BINARY) { (a, b) ->
                val fib = instance.invoke("fib", listOf(a)).single() as Value.I32
                listOf(i32(fib.value + (b as Value.I32).value))
            }
        instance = store.instantiate(code.module, { _, _ -> reentrant }, code)
        assertEquals(listOf<Value>(i32(55 + 3 + 1)), instance.invoke("host", listOf(i32(10), i32(3))))
        assertEquals(listOf<Value>(i32(2)), instance.invoke("tick", listOf(i32(2))))
    }
}

/** The length of the native library, the last part of an artifact: counted back from the end. */
private fun libraryLength(artifact: ByteArray): Int = decodeArtifact(artifact).library.size

private fun ModuleInstance.memoryBytes(): List<Byte> = memories.first().bytes.toList()
