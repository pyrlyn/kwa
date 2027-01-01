package kwa.wasi

/** The longest name of one file on NTFS, in UTF-16 units. */
private const val MAX_WINDOWS_NAME = 255

/** Separators, the mark of a drive or an alternate data stream, and the wildcards. */
private const val WINDOWS_RESERVED_CHARACTERS = "\\/:*?\"<>|"

private val WINDOWS_DEVICES = setOf("CON", "PRN", "AUX", "NUL", "CONIN$", "CONOUT$")
private val WINDOWS_NUMBERED_DEVICES = setOf("COM", "LPT")

/** Windows reads the superscript digits of Latin-1 in `COM¹` like the plain ones. */
private const val WINDOWS_DEVICE_NUMBERS = "123456789\u00b9\u00b2\u00b3"

/**
 * Checks that [name], one component of a path after [resolvePath], names a file below its
 * directory on Windows too, and returns it.
 *
 * The sandbox splits paths at `/` only, as WASI does. To Windows, `..\x` is two components, `C:x`
 * a drive, `file:stream` a stream of another file and `NUL.txt` a device, and it drops dots and
 * spaces at the end of a name. Such names fail with [Errno.Invalid] before they reach the host,
 * the same on every version of Windows; a name over [MAX_WINDOWS_NAME] units fails with
 * [Errno.NameTooLong]. Upper and lower case, and short names like `PROGRA~1`, stay with the
 * file system: they only reach files of the same directory.
 */
internal fun checkWindowsName(name: String): String {
    if (name.length > MAX_WINDOWS_NAME) throw WasiException(Errno.NameTooLong, "a name of ${name.length} units")
    val problem =
        when {
            name.isEmpty() -> "an empty name"
            name.any { it < ' ' || it in WINDOWS_RESERVED_CHARACTERS } -> "a character that Windows reserves"
            name.last() == '.' || name.last() == ' ' -> "a name that ends with a dot or a space"
            isWindowsDevice(name) -> "the name of a device"
            else -> return name
        }
    throw WasiException(Errno.Invalid, problem)
}

/** An extension, and spaces before it, do not make a device name harmless: `NUL .txt` is `NUL`. */
private fun isWindowsDevice(name: String): Boolean {
    val base = name.substringBefore('.').trimEnd(' ').uppercase()
    return base in WINDOWS_DEVICES ||
        (base.isNotEmpty() && base.last() in WINDOWS_DEVICE_NUMBERS && base.dropLast(1) in WINDOWS_NUMBERED_DEVICES)
}
