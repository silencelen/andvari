package io.silencelen.andvari.app.autofill

import org.junit.Test
import java.io.File
import kotlin.test.assertEquals

/**
 * A fill takes an item's values only through the one pick. No main source calls the old reads of a login or a card by id,
 * nor the release read, by name or by reference, on one line or split across lines. Comments are not code.
 */
class FillReadsOnlyThroughOnePickScanTest {
    private fun mainDir(): File {
        var d: File? = File("").absoluteFile
        while (d != null) {
            if (File(d, "app-android/src/main").isDirectory) return File(d, "app-android/src/main")
            if (d.name == "app-android" && File(d, "src/main").isDirectory) return File(d, "src/main")
            d = d.parentFile
        }
        error("rig: app-android/src/main not found from ${File("").absolutePath}")
    }

    /** A line's code: a comment line is blank, and a trailing line comment is cut off. */
    private fun codeOf(line: String): String {
        val t = line.trim()
        if (t.startsWith("//") || t.startsWith("*") || t.startsWith("/*")) return ""
        val cut = line.indexOf("// ")
        return if (cut >= 0) line.substring(0, cut) else line
    }

    /** The file's code, line for line, so an offset still counts to its line. */
    private fun code(text: String): String = text.lines().joinToString("\n") { codeOf(it) }

    private val oldRead = Regex("""(?<![\w$])ContentFill\s*(?:\.|::)\s*(loginById|cardById|release)(?![\w$])""")

    @Test
    fun noMainSourceCallsLoginByIdCardByIdOrRelease() {
        val root = mainDir()
        val sources = root.walkTopDown().filter { it.isFile && (it.extension == "kt" || it.extension == "java") }.toList()
        assertEquals(true, sources.any { it.name == "ContentFill.kt" }, "rig: the scan reaches ContentFill.kt under $root")
        val callers = sources.flatMap { f ->
            val text = code(f.readText())
            oldRead.findAll(text).map { m ->
                val line = text.substring(0, m.range.first).count { it == '\n' } + 1
                "${f.relativeTo(root).path}:$line ${m.groupValues[1]}"
            }.toList()
        }
        assertEquals(emptyList(), callers, "no main source calls ContentFill.loginById, cardById or release: found at $callers")
    }
}
