package kwa.execution.aot

import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

private const val TRIPLE = "test-triple"
private val MODULE = byteArrayOf(0, 'a'.code.toByte(), 's'.code.toByte(), 'm'.code.toByte(), 1, 0, 0, 0)
private val LIBRARY = ByteArray(300) { it.toByte() }

class ArtifactTest {
    @Test
    fun partsSurviveTheRoundTrip() {
        val parts = decodeArtifact(encodeArtifact(TRIPLE, listOf(1, 4, 7), MODULE, LIBRARY))
        assertEquals(AOT_ABI_VERSION, parts.header.formatVersion)
        assertEquals(ENGINE_VERSION, parts.header.engineVersion)
        assertEquals(TRIPLE, parts.header.targetTriple)
        assertContentEquals(sha256(MODULE), parts.header.moduleHash)
        assertEquals(listOf(1, 4, 7), parts.compiled)
        assertContentEquals(MODULE, parts.module)
        assertContentEquals(LIBRARY, parts.library)
        checkArtifact(parts, TRIPLE)
    }

    @Test
    fun anotherTargetIsRejected() {
        val parts = decodeArtifact(encodeArtifact(TRIPLE, emptyList(), MODULE, LIBRARY))
        val failure = assertFailsWith<AotException> { checkArtifact(parts, "other-triple") }
        assertEquals(AotError.TargetMismatch, failure.error)
    }

    @Test
    fun aHugeCountIsMalformedRatherThanAnAllocation() {
        val bytes = encodeArtifact(TRIPLE, emptyList(), MODULE, LIBRARY)
        // The count of compiled functions sits right after the module hash; make it 0x7FFFFFFF.
        val countAt = ARTIFACT_MAGIC.size + Int.SIZE_BYTES * 2 + ENGINE_VERSION.length + Int.SIZE_BYTES + TRIPLE.length + MODULE_HASH_BYTES
        val changed = bytes.copyOf()
        changed[countAt] = -1
        changed[countAt + 1] = -1
        changed[countAt + 2] = -1
        changed[countAt + 3] = Byte.MAX_VALUE
        assertEquals(AotError.Malformed, assertFailsWith<AotException> { decodeArtifact(changed) }.error)
    }

    @Test
    fun anythingElseIsNotAnArtifact() {
        assertEquals(AotError.Malformed, assertFailsWith<AotException> { decodeArtifact(MODULE) }.error)
        assertEquals(AotError.Malformed, assertFailsWith<AotException> { decodeArtifact(ByteArray(0)) }.error)
    }
}
