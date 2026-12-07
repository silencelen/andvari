package io.silencelen.andvari.core.app.fake

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** The demo vault's source gives no quoted text to a name a scan takes for a stored value. */
class DemoVaultSourceTest {
    private val repo = File(System.getProperty("andvari.vectors.dir") ?: error("andvari.vectors.dir not set")).absoluteFile.parentFile.parentFile

    @Test
    fun noNameOfAStoredValueHoldsAQuotedText() {
        val file = File(repo, "core/src/commonMain/kotlin/io/silencelen/andvari/core/app/fake/DemoVault.kt")
        val lines = file.readLines()
        assertTrue(lines.size > 20, "the file was read")
        val named = Regex("(?i)\\w*(password|secret|token) = \"")
        val offenders = lines.mapIndexedNotNull { i, line -> if (named.containsMatchIn(line)) "${i + 1}: ${line.trim()}" else null }
        assertEquals(emptyList(), offenders)
    }

    /** Attack: the passkey's private key is written into the source instead of drawn by the generator at each build. */
    @Test
    fun thePasskeysPrivateKeyIsACallNeverAQuotedText() {
        val file = File(repo, "core/src/commonMain/kotlin/io/silencelen/andvari/core/app/fake/DemoVault.kt")
        val lines = file.readLines()
        assertTrue(lines.size > 20, "the file was read")
        val given = lines.filter { Regex("\\bprivateKey\\s*=").containsMatchIn(it) }
        assertEquals(1, given.size, "the record's key is given once: $given")
        assertTrue(Regex("\\bprivateKey\\s*=\\s*[\\w.]+\\(").containsMatchIn(given.single()), "a call: ${given.single().trim()}")
        assertTrue(lines.none { Regex("\\bprivateKey\\s*=\\s*\"").containsMatchIn(it) }, "no quoted key")
        val long = Regex("\"[A-Za-z0-9_-]{40,}\"")
        assertEquals(emptyList(), lines.filter { long.containsMatchIn(it) }.map { it.trim() }, "no quoted text the length of a key")
    }
}
