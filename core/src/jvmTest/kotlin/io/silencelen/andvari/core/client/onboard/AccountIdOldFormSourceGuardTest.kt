package io.silencelen.andvari.core.client.onboard

import io.silencelen.andvari.core.trust.GenesisV3TestSeam as Seam
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Source guard for the account ID (spec 01 §5, §5.6: F3 replaces the old form for "the account ID on the recovery kit and
 * in every notice"), over the main sources of core (every source set that ships, the iPhone's included), the Android and
 * desktop apps, the iPhone app's Swift targets, the command-line tool and the server: no main source makes an account ID
 * the old way (a short form over a bare SHA-256, the old identity fingerprint helpers, a SHA-256 of an identity key cut to
 * 32 hex), outside the closed list [Seam.OLD_FORM_SITES]: every new site goes red, and every listed site must still
 * exist. The operator's tool and the shared escrow opener have a guard of their own (`EscrowAnchorSourceGuardTest`).
 *
 * A net for the commonest slips, read from source with patterns, not a proof. The scanner is first run on planted files,
 * so a scanner that finds nothing because it is broken goes red. Change a list, pattern or assertion only with a written
 * security review.
 */
class AccountIdOldFormSourceGuardTest {
    private val repo = File(System.getProperty("andvari.vectors.dir") ?: error("andvari.vectors.dir not set")).resolve("../..").canonicalFile

    private val core = "core/src/commonMain/kotlin/io/silencelen/andvari/core/"
    private val accountOpen = core + "client/onboard/AccountOpen.kt"

    /** The main source roots scanned (every one must exist). */
    private val roots = listOf(
        "core/src/commonMain", "core/src/jvmMain", "core/src/jvmShared", "core/src/androidMain", "core/src/iosMain",
        "app-android/src/main", "app-desktop/src/main", "tools/andvari-cli/src/main", "server/src/main",
        "app-ios/Andvari", "app-ios/AndvariAutoFill", "app-ios/AndvariSafari",
    )

    /** Roots that may not exist in every checkout layout; scanned when they do. */
    private val optionalRoots = listOf("core/src/iosArm64Main", "core/src/iosSimulatorArm64Main")

    private val skipDirs = setOf(".git", "build", "node_modules", ".gradle", ".idea", "out", "dist", "Pods", "DerivedData", ".kotlin")

    /** A test or test-machinery path, even inside a scanned root (the iPhone app's `...Tests` folders). */
    private fun isTestPath(rel: String): Boolean =
        Regex("""(^|/)src/[^/]*([Tt]est)[^/]*/""").containsMatchIn(rel) || Regex("""(^|/)[^/]*Tests/""").containsMatchIn(rel)

    /** Every scanned Kotlin and Swift file, by its path from the repository root. */
    private fun mainSources(): Map<String, String> {
        val out = LinkedHashMap<String, String>()
        for (r in roots + optionalRoots) {
            val dir = repo.resolve(r)
            if (r in roots) assertTrue(dir.isDirectory, "the scan found $r")
            if (!dir.isDirectory) continue
            dir.walkTopDown().onEnter { it.name !in skipDirs }.filter { it.isFile && (it.extension == "kt" || it.extension == "swift") }.forEach { f ->
                val rel = f.relativeTo(repo).invariantSeparatorsPath
                if (!isTestPath(rel)) out[rel] = f.readText()
            }
        }
        assertTrue(out.size > 300, "the walk found the main sources (${out.size} files)")
        assertTrue(accountOpen in out, "the walk reached AccountOpen.kt")
        return out
    }

    /** [text] without comments: a name in a comment is not a use. Strings stay. */
    private fun code(text: String): String =
        text.replace(Regex("""/\*.*?\*/""", RegexOption.DOT_MATCHES_ALL), " ").lines().joinToString("\n") { line ->
            val i = line.indexOf("//")
            if (i >= 0 && line.lastIndexOf('"', i) < 0) line.substring(0, i) else line
        }

    /** The index of the `)` that closes the `(` at [open], or -1. */
    private fun closing(text: String, open: Int): Int {
        var depth = 0
        for (i in open until text.length) {
            when (text[i]) {
                '(' -> depth++
                ')' -> { depth--; if (depth == 0) return i }
            }
        }
        return -1
    }

    private val shortFormCall = Regex("""\bshortForm\s*\(""")
    private val shaCall = Regex("""\bsha256\w*\s*\(""")
    private val oldHelpers = Regex("""\bSharedGrant\s*\.\s*(?:fingerprint|shortFingerprint)\s*\(|\bidentityFingerprint(?:Short|Full)\s*\(""")
    /** After a SHA-256 call's own `)`: any closing parentheses of calls around it, then a cut to 32 characters. */
    private val cutTo32 = Regex("""^(?:\s*\))*\s*\.\s*(?:take\s*\(\s*32\s*\)|substring\s*\(\s*0\s*,\s*32\s*\))""")

    /** Whether [c] (code, no comments) makes an account-ID-shaped value the old way. */
    private fun makesOldForm(c: String): Boolean {
        // (a) a short form whose argument holds a bare SHA-256: F3's own short form goes through IdentityF3.shortForm(f3).
        for (m in shortFormCall.findAll(c)) {
            val end = closing(c, m.range.last)
            if (end > 0 && shaCall.containsMatchIn(c.substring(m.range.last + 1, end))) return true
        }
        // (b) the old identity fingerprint helpers.
        if (oldHelpers.containsMatchIn(c)) return true
        // (c) a SHA-256 of an identity key cut to 32 characters.
        for (m in shaCall.findAll(c)) {
            val end = closing(c, m.range.last)
            if (end > 0 && cutTo32.containsMatchIn(c.substring(end + 1)) && Regex("""(?i)identity""").containsMatchIn(c.substring(m.range.last + 1, end))) return true
        }
        return false
    }

    private fun oldFormHits(files: Map<String, String>): List<String> =
        files.filter { (rel, text) -> rel !in Seam.OLD_FORM_SITES && makesOldForm(code(text)) }.keys.toList()

    @Test fun theOldFormScannerFindsEveryPlantedShape() {
        val planted = mapOf(
            "a.kt" to "fun accountId(crypto: CryptoProvider): String = Fingerprint.shortForm(Bytes.toHexLower(crypto.sha256(identity.publicKey)))\n",
            "b.kt" to "val id = Fingerprint.shortForm(\n    Bytes.toHexLower(\n        crypto.sha256(pub),\n    ),\n)\n",
            "c.kt" to "val id = SharedGrant.shortFingerprint(crypto, identityPub)\n",
            "d.kt" to "val id = account.identityFingerprintShort()\n",
            "e.kt" to "fun accountId(b64: String) = sha256Hex(Bytes.fromB64(identityPubB64)).take(32)\n",
            "f.kt" to "val id = Bytes.toHexLower(crypto.sha256(identityPub)).substring(0, 32)\n",
            // Not the old form:
            "g.kt" to "val id = IdentityF3.shortForm(IdentityF3.ofEmptyPlace(crypto, pub, ek))\n",
            "h.kt" to "val etag = sha256Hex(text).take(32)\n",
            "i.kt" to "// Fingerprint.shortForm(Bytes.toHexLower(crypto.sha256(identityPub)))\n",
            "j.kt" to "val full = Fingerprint.shortForm(f3Hex)\n",
        )
        assertEquals(listOf("a.kt", "b.kt", "c.kt", "d.kt", "e.kt", "f.kt"), oldFormHits(planted))
    }

    @Test fun noMainSourceMakesAnAccountIdTheOldWay() {
        val files = mainSources()
        for (allowed in Seam.OLD_FORM_SITES.keys) assertTrue(allowed in files, "the allowed site $allowed is gone: take it off the list (a written security review)")
        assertEquals(emptyList(), oldFormHits(files), "makes an account ID as the short form of SHA-256(identityPub), outside the closed list")
    }
}
