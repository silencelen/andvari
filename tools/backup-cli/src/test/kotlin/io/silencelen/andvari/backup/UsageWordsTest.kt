package io.silencelen.andvari.backup

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.PrintStream
import java.util.concurrent.TimeUnit
import kotlin.io.path.createTempDirectory
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * The help and the dump banners as an operator reads them. The usage comes from the tool's own
 * entry point run as a child process (it exits after printing it); the banners come from `dump`
 * run in this process with the passphrase piped on stdin. Each expected line is the approved
 * sentence, with the mask and empty markers filled in from [Redact].
 */
class UsageWordsTest {
    private val usageDumpRow = "the backup as JSON: only ids, types, roles, dates, counts, sizes, format versions and section numbers show; everything else shows as ••• or (empty)"
    private val usageFlagParagraph = "--secrets prints every item and vault in full, as plain text on stdout: passwords,\npasskeys, card details, notes, names and web addresses. Use it only on a trusted\nmachine, and only to recover a value. Without it, dump shows no titles, names,\nweb addresses or secrets."
    private val showNamesHelp = "makes verify print private names: vault names, the server's address, and item and file names. Without it, verify names vaults and files only by id. Don't share output made with it."
    private val bannerWithFlag = "WARNING: what follows is every item and vault in full, as plain text (--secrets)."
    private val bannerDefault = "(Only ids, types, roles, dates, counts, sizes, format versions and section numbers show; everything else is ${Redact.MASK} or ${Redact.EMPTY}.)"

    /** The opening bracket that marks a line still waiting for its words (U+27E6). */
    private val placeholderMark = Char(0x27E6).toString()

    /** The tool run with no arguments and an empty stdin: its exit code and all it printed, read as UTF-8. */
    private fun usage(): Pair<Int, String> {
        val dir = createTempDirectory("usage-words").toFile()
        val printed = File(dir, "printed.txt")
        val java = File(System.getProperty("java.home"), "bin/java").path
        val p = ProcessBuilder(
            listOf(
                java, "-Dfile.encoding=UTF-8", "-Dstdout.encoding=UTF-8", "-Dstderr.encoding=UTF-8",
                "-cp", System.getProperty("java.class.path"), "io.silencelen.andvari.backup.MainKt",
            ),
        )
            .redirectErrorStream(true)
            .redirectOutput(printed)
            .redirectInput(ProcessBuilder.Redirect.from(File("/dev/null")))
            .start()
        val ended = p.waitFor(120, TimeUnit.SECONDS)
        if (!ended) p.destroyForcibly()
        assertTrue(ended, "the usage run did not end within 120 s")
        return p.exitValue() to printed.readText(Charsets.UTF_8)
    }

    /** `dump` on a sample backup, passphrase piped on stdin; stdout and stderr together. */
    private fun dumpRun(vararg flags: String): String {
        val s = TestBackups.buildSample("usage words phrase")
        val dir = createTempDirectory("usage-words-dump").toFile()
        val path = File(dir, "drill.andvari").also { it.writeBytes(s.file) }.path
        val out = ByteArrayOutputStream()
        val (oldIn, oldOut, oldErr) = Triple(System.`in`, System.out, System.err)
        try {
            System.setIn(ByteArrayInputStream("${s.passphrase}\n".encodeToByteArray()))
            val ps = PrintStream(out, true, "UTF-8")
            System.setOut(ps)
            System.setErr(ps)
            // The tool's own entry point; the test source set has a sample writer named main too.
            Class.forName("io.silencelen.andvari.backup.MainKt")
                .getMethod("main", Array<String>::class.java)
                .invoke(null, arrayOf("dump", path, *flags))
            ps.flush()
        } finally {
            System.setIn(oldIn)
            System.setOut(oldOut)
            System.setErr(oldErr)
        }
        return out.toString("UTF-8")
    }

    @Test
    fun usage_printsEachHelpLine_andNoPlaceholderMark() {
        val (code, text) = usage()
        assertEquals(1, code, text)
        assertTrue(usageDumpRow in text, "the dump row is missing from the usage:\n$text")
        assertTrue(usageFlagParagraph in text, "the --secrets paragraph is missing from the usage:\n$text")
        assertTrue("--show-names $showNamesHelp" in text, "the --show-names help is missing from the usage:\n$text")
        assertFalse(placeholderMark in text, "the usage prints a placeholder mark:\n$text")
    }

    @Test
    fun dump_banner_saysWhatShows() {
        val text = dumpRun()
        assertTrue(bannerDefault in text, "the default banner is missing:\n$text")
        assertFalse(bannerWithFlag in text)
        assertFalse(placeholderMark in text)
    }

    @Test
    fun dump_withFlag_banner_saysEverythingFollowsInFull() {
        val text = dumpRun("--secrets")
        assertTrue(bannerWithFlag in text, "the --secrets banner is missing:\n$text")
        assertFalse(bannerDefault in text)
        assertFalse(placeholderMark in text)
    }
}
