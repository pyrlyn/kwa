package kwa.execution.aot

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class WindowsAotTest {
    @Test
    fun aotOperationsReportUnsupportedTarget() {
        assertEquals(AotError.TargetMismatch, assertFailsWith<AotException> { hostTargetTriple() }.error)
        assertEquals(AotError.TargetMismatch, assertFailsWith<AotException> { compileArtifact(ByteArray(0)) }.error)
        assertEquals(AotError.TargetMismatch, assertFailsWith<AotException> { loadArtifact(ByteArray(0)) }.error)
    }
}
