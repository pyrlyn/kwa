package kwa.wasi

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class WindowsNamesTest {
    private fun errors(vararg names: String): Map<String, Errno> =
        names.associateWith { name -> assertFailsWith<WasiException>(name) { checkWindowsName(name) }.errno }

    private fun assertInvalid(vararg names: String) =
        assertEquals(names.associateWith { Errno.Invalid }, errors(*names))

    private fun assertValid(vararg names: String) =
        assertEquals(names.toList(), names.map(::checkWindowsName))

    @Test
    fun ordinaryNamesPass() {
        assertValid("a", "file.txt", ".hidden", "..data", "a b", " leading", "x~1", "Ünïcode-日本語", "a\u007f")
        assertValid("console", "nul1", "com", "com0", "com10", "lpt", "xcon", "aux-file", "a.nul", "conin", "file.con")
    }

    @Test
    fun separatorsDrivesStreamsAndWildcardsFail() {
        assertInvalid("..\\up", "\\", "a\\b", "a/b", "C:", "C:x", "file:stream", "file::\$DATA")
        assertInvalid("*", "a?", "\"", "<", ">", "a|b")
        assertInvalid("", "a\u0000", "\u0001", "a\nb", "\u001f")
    }

    @Test
    fun namesThatWindowsWouldShortenFail() {
        assertInvalid(".", "..", "...", "a.", "a..", "a ", "a. ", ".. ", " ")
    }

    @Test
    fun devicesFailWithAnyCaseAndExtension() {
        assertInvalid("CON", "con", "Prn", "aux", "NUL", "nul.txt", "NUL .tar.gz", "nul..txt", "CONIN$", "conout$.log")
        assertInvalid("COM1", "com9.txt", "lpt1", "LPT9 .x", "COM\u00b9", "lpt\u00b2.txt", "com\u00b3")
    }

    @Test
    fun theLengthIsCountedInUtf16Units() {
        val longest = "n".repeat(255)
        assertEquals(longest, checkWindowsName(longest))
        val pairs = "\uD83D\uDE00".repeat(127)
        assertEquals(pairs, checkWindowsName(pairs))
        assertEquals(Errno.NameTooLong, errors(longest + "n").values.single())
        assertEquals(Errno.NameTooLong, errors(pairs + "ab").values.single())
    }

    @Test
    fun aGuestPathWithWindowsSeparatorsIsOneComponent() {
        // Why the check is needed: the common resolver has no reason to refuse this one.
        val path = resolvePath(MemoryFileSystem(), emptyList(), "..\\..\\secret", followLast = false)
        assertEquals(listOf("..\\..\\secret"), path.components)
        assertInvalid(path.components.single())
    }
}
