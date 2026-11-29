package io.silencelen.andvari.core.ios

/**
 * The names of the content's kept records on the iPhone: each one is a file name in the kept records' folder. Core's
 * names are hex and dashes (`kept-<hex>` and a suffix); the grammar is Android's: letters, digits, `.`, `_` and `-`,
 * 1 to 128 of them, and never `.` or `..`. So no name climbs out of the folder, names a folder, or hides in it.
 */
internal object KeptNames {
    private val NAME = Regex("^[A-Za-z0-9._-]{1,128}$")

    /** True when [name] may name a file there. */
    fun isSafe(name: String): Boolean = NAME.matches(name) && name != "." && name != ".."

    /** [name] itself, or an [IllegalArgumentException] when it may not name a file there. */
    fun safe(name: String): String {
        require(isSafe(name)) { "not a kept record's name" }
        return name
    }
}
