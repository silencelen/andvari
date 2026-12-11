package io.silencelen.andvari.core.crypto

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * Source guard for the operator's anchor (spec 04 §4 step 2: the anchor is the account ID on the kit, the short form of
 * F3; spec 01 §5.6: the old `SHA-256(identityPub)` form "is no longer computed for any account"), over the shared escrow
 * opener (`Escrow.kt`) and the operator's offline tool (`tools/recovery-cli/src/main`):
 *
 * 1. Neither takes a digest of an identity key: no `sha256...(`, `fingerprint(`, `.digest(` or `Fingerprint.<name>(`
 *    call whose argument names an identity key. The anchor is F3 from the stored genesis, and what the tool shows the
 *    operator about the account is the same ID or nothing.
 * 2. Neither makes F3 from an ML-KEM key it is handed (`IdentityF3.compute`, `IdentityF3.ofEmptyPlace`): the anchor's F3
 *    comes from the `kemKey` of the anchored identity's genesis only. The tool names no ML-KEM maker at all.
 *
 * A net for the commonest slips, read from source with patterns, not a proof; each scanner first runs on planted text.
 * Change a pattern or assertion only with a written security review.
 */
class EscrowAnchorSourceGuardTest {
    private val repo = File(System.getProperty("andvari.vectors.dir") ?: error("andvari.vectors.dir not set")).resolve("../..").canonicalFile

    private val escrow = "core/src/commonMain/kotlin/io/silencelen/andvari/core/crypto/Escrow.kt"
    private val tool = "tools/recovery-cli/src/main"

    /** Escrow.kt and every Kotlin file of the tool, by path from the repository root. */
    private fun sources(): Map<String, String> {
        val out = LinkedHashMap<String, String>()
        out[escrow] = repo.resolve(escrow).also { assertTrue(it.isFile, "the scan found $escrow") }.readText()
        val dir = repo.resolve(tool)
        assertTrue(dir.isDirectory, "the scan found $tool")
        dir.walkTopDown().filter { it.isFile && it.extension == "kt" }.forEach { out[it.relativeTo(repo).invariantSeparatorsPath] = it.readText() }
        assertTrue(out.keys.any { it.endsWith("/Recover.kt") } && out.keys.any { it.endsWith("/Verify.kt") }, "the walk reached the tool's sources: ${out.keys}")
        return out
    }

    /** [text] without comments: a name in a comment is not a use. Strings stay. */
    private fun code(text: String): String =
        text.replace(Regex("""/\*.*?\*/""", RegexOption.DOT_MATCHES_ALL), " ").lines().joinToString("\n") { line ->
            val i = line.indexOf("//")
            if (i >= 0 && line.lastIndexOf('"', i) < 0) line.substring(0, i) else line
        }

    /** The argument text of every call [name] makes in [code]: from its `(` to the matching `)`. */
    private fun argsOf(code: String, name: Regex): List<String> = name.findAll(code).map { m ->
        var depth = 1
        var i = m.range.last + 1
        while (i < code.length && depth > 0) {
            when (code[i]) {
                '(' -> depth++
                ')' -> depth--
            }
            i++
        }
        code.substring(m.range.last + 1, (i - 1).coerceAtLeast(m.range.last + 1))
    }.toList()

    // ------------------------------------------------------------------ 1. no digest of an identity key

    /** A digest call, its `(` right after the name (a sentence in a string such as "fingerprint (" is not a call). */
    private val digestCall = Regex("""(\bsha256\w*|\bfingerprint|\.digest|\bFingerprint\s*\.\s*\w+)\(""")
    private val identityArg = Regex("""(?i)identity""")

    private fun digestHits(files: Map<String, String>): List<String> =
        files.filter { (_, text) -> argsOf(code(text), digestCall).any { identityArg.containsMatchIn(it) } }.keys.toList()

    @Test fun theDigestScannerFindsPlantedDigests() {
        val planted = mapOf(
            "a.kt" to "if (!fingerprint(crypto, identityPub).startsWith(expectedIdentityFpPrefix!!)) x()\n",
            "b.kt" to "val idFp = Escrow.fingerprint(crypto, opened.identityKey)\n",
            "c.kt" to "val idFp = Fingerprint.shortForm(Escrow.fingerprint(\n    crypto,\n    opened.identityKey,\n))\n",
            "d.kt" to "val h = Bytes.toHexLower(crypto.sha256(identityCheck.identityPub))\n",
            "e.kt" to "val h = MessageDigest.getInstance(\"SHA-256\").digest(identityPub)\n",
            // Not a digest of an identity key:
            "f.kt" to "val orgFp = fingerprint(crypto, recoveryKeypair.publicKey)\nval s = Fingerprint.groupedShort(idFp)\n",
            "g.kt" to "throw RecoverRefused(\"REFUSED (bad_anchor): recovery must name the account and its identity fingerprint (--identity-fp)\")\n",
            "h.kt" to "// fingerprint(crypto, identityPub)\nval x = 1\n",
        )
        assertEquals(listOf("a.kt", "b.kt", "c.kt", "d.kt", "e.kt"), digestHits(planted))
    }

    @Test fun theOpenerAndTheToolTakeNoDigestOfAnIdentityKey() {
        assertEquals(emptyList(), digestHits(sources()), "a digest of an identity key in the escrow opener or the operator's tool (the old form of the anchor)")
    }

    // ------------------------------------------------------------------ 2. F3 never from an ML-KEM key in hand

    private val f3FromAnEk = Regex("""\bIdentityF3\s*\.\s*(?:compute|ofEmptyPlace)\s*\(|\bofEmptyPlace\s*\(""")
    private val kemMaker = Regex("""\bAccountKem\b|\bMlKem768\b|\bmlKem768\s*\(""")

    @Test fun theF3ScannersSeePlantedMakers() {
        assertTrue(f3FromAnEk.containsMatchIn(code("val f3 = IdentityF3.ofEmptyPlace(crypto, pub, ek)\n")))
        assertTrue(f3FromAnEk.containsMatchIn(code("val v = IdentityF3 . compute(crypto, pub, ek, IdentityF3.EMPTY_PLACE)\n")))
        assertFalse(f3FromAnEk.containsMatchIn(code("val v = IdentityF3.fromEkHash(crypto, pub, kemKey, IdentityF3.EMPTY_PLACE)\n")))
        assertFalse(f3FromAnEk.containsMatchIn(code("// IdentityF3.ofEmptyPlace(crypto, pub, ek)\nval x = 1\n")))
        assertTrue(kemMaker.containsMatchIn(code("val ek = AccountKem.fromIdentitySeed(crypto, seed).publicKey\n")))
    }

    @Test fun theAnchorsF3IsNeverMadeFromAnMlKemKeyInHand() {
        val files = sources()
        assertEquals(emptyList(), files.filter { f3FromAnEk.containsMatchIn(code(it.value)) }.keys.toList(), "F3 made from an ML-KEM key in the opener or the tool")
        assertEquals(emptyList(), files.filter { it.key != escrow && kemMaker.containsMatchIn(code(it.value)) }.keys.toList(), "the operator's tool names an ML-KEM maker")
    }
}
