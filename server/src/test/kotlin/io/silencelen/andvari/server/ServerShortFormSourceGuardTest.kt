package io.silencelen.andvari.server

import io.silencelen.andvari.server.GenesisV3ServerTestSeam as Seam
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Source guards for the server's short form (spec 03 §18.6; spec 01 §5.6: the old `SHA-256(identityPub)` form "is no
 * longer computed for any account"), over server/src/main:
 *
 * 1. No digest is taken of an identity key: no `sha256Hex(`, `sha256(`, `.digest(` or `Fingerprint.` call whose
 *    argument names an identity key, and no use of the old fingerprint helpers at all.
 * 2. No account-ID call ([Seam.ACCOUNT_ID_CALLS]) is handed a public key: the short form comes from the stored genesis.
 * 3. Each file whose notices or rows carry an account ID ([Seam.ACCOUNT_ID_CALLERS]) still makes it through one of those
 *    calls (no second way of making one).
 * 4. The server computes F3 from the genesis' hash only (`IdentityF3.fromEkHash`), and never names an ML-KEM key's maker
 *    or the engine: it holds no ML-KEM key.
 *
 * A net for the commonest slips, read from source with patterns, not a proof; each scanner first runs on planted files.
 * Change a list, pattern or assertion only with a written security review.
 */
class ServerShortFormSourceGuardTest {
    private val main = "server/src/main/kotlin/io/silencelen/andvari/server/"

    private fun sources(): Map<String, String> {
        val dir = G3Server.repo.resolve("server/src/main")
        val out = dir.walkTopDown().filter { it.isFile && it.extension == "kt" }
            .associate { it.relativeTo(G3Server.repo).invariantSeparatorsPath to it.readText() }
        assertTrue(out.size > 50, "the walk found the server's sources (${out.size})")
        for (f in Seam.ACCOUNT_ID_CALLERS + (main + "Mail.kt")) assertTrue(f in out, "the walk reached $f")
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

    private val digestCall = Regex("""(\bsha256Hex|\bsha256|\.digest|\bFingerprint\s*\.\s*\w+)\s*\(""")
    private val identityArg = Regex("""(?i)identity|curvepub|signerpub|edpub|\bpub\b""")
    private val oldHelpers = Regex("""\bFingerprint\s*\.|\bidentityFingerprint(Short|Full)?\b|\bSharedGrant\s*\.\s*(shortF|f)ingerprint\b""")

    private fun digestHits(files: Map<String, String>): List<String> = files.filter { (_, text) ->
        val c = code(text)
        oldHelpers.containsMatchIn(c) || argsOf(c, digestCall).any { identityArg.containsMatchIn(it) }
    }.keys.toList()

    @Test fun theDigestScannerFindsPlantedDigests() {
        val planted = mapOf(
            main + "A.kt" to "fun id(identityPubB64: String) = sha256Hex(Bytes.fromB64(identityPubB64)).take(32)\n",
            main + "B.kt" to "val h = ServerCrypto.sha256(u.identityPub.toByteArray())\n",
            main + "C.kt" to "val f = Fingerprint.shortForm(x)\n",
            main + "D.kt" to "val d = MessageDigest.getInstance(\"SHA-256\").digest(pub)\n",
            main + "E.kt" to "val h = sha256Hex(\n    Bytes.fromB64(row.getString(\"identityPub\")),\n)\n",
            main + "Fine.kt" to "val h = sha256Hex(recoveryPublicKey) + sha256Hex(emailNorm) + sha256Hex(id)\n// sha256Hex(identityPub)\n",
        )
        assertEquals(listOf(main + "A.kt", main + "B.kt", main + "C.kt", main + "D.kt", main + "E.kt"), digestHits(planted))
    }

    @Test fun theServerTakesNoDigestOfAnIdentityKey() {
        assertEquals(emptyList(), digestHits(sources()), "a digest of an identity key, or an old fingerprint helper, in the server")
    }

    // ------------------------------------------------------------------ 2. no account-ID call takes a key

    private val accountIdCall = Regex(Seam.ACCOUNT_ID_CALLS.joinToString("|") { n ->
        """\b""" + n.split('.').joinToString("""\s*\.\s*""") { Regex.escape(it) } + """\s*\("""
    })
    private val keyArg = Regex("""(?i)pub""")

    private fun accountIdHits(files: Map<String, String>): List<String> =
        files.filter { (_, text) -> argsOf(code(text), accountIdCall).any { keyArg.containsMatchIn(it) } }.keys.toList()

    @Test fun theAccountIdScannerFindsAPlantedKey() {
        val n = Seam.ACCOUNT_ID_CALLS
        val planted = mapOf(
            main + "A.kt" to "Mail.Ctx(${n[0]}(u.identityPub), now)\n",
            main + "B.kt" to "val (email, pub) = row\nMail.Ctx(${n[0]}(pub), now)\n",
            main + "Fine.kt" to "Mail.Ctx(${n[0]}(genesis), now)\nval x = ${n.last()}(c, userId)\n",
        )
        assertEquals(listOf(main + "A.kt", main + "B.kt"), accountIdHits(planted))
    }

    @Test fun noAccountIdIsMadeFromAKey() {
        assertEquals(emptyList(), accountIdHits(sources()), "an account ID made from a public key (spec 01 §5.6: from the stored genesis)")
    }

    // ------------------------------------------------------------------ 3. the callers still go through the one way

    @Test fun everyCallerMakesItsAccountIdThroughTheOneWay() {
        val files = sources()
        for (f in Seam.ACCOUNT_ID_CALLERS) {
            assertTrue(accountIdCall.containsMatchIn(code(files.getValue(f))), "$f makes its account ID through ${Seam.ACCOUNT_ID_CALLS}")
        }
    }

    // ------------------------------------------------------------------ 4. F3 from the hash only

    private val noKemMaker = Regex("""\bAccountKem\b|\bMlKem768\b|\bIdentityF3\s*\.\s*(compute|ofEmptyPlace)\b""")

    @Test fun theServerComputesF3FromTheGenesisHashOnly() {
        assertTrue(noKemMaker.containsMatchIn("val f = IdentityF3.ofEmptyPlace(crypto, pub, ek)"), "the scanner sees a planted maker")
        val files = sources()
        assertEquals(emptyList(), files.filter { noKemMaker.containsMatchIn(code(it.value)) }.keys.toList(), "the server holds no ML-KEM key")
        assertTrue(files.values.any { Regex("""\bIdentityF3\s*\.\s*fromEkHash\s*\(""").containsMatchIn(code(it)) },
            "the server's short form is IdentityF3.fromEkHash over the stored genesis' identityKey and kemKey")
    }
}
