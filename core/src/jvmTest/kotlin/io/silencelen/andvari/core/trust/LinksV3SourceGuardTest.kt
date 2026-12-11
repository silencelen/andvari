package io.silencelen.andvari.core.trust

import io.silencelen.andvari.core.trust.LinksV3TestSeam as Seam
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * Source guards for keys in links (spec 01 §5.1, §5.6, §6.8 "Links do not seal", §6.9; spec 03 §15.1), over the main
 * sources of core (every source set that ships), the Android and desktop apps, the iPhone app's Swift targets, the
 * command-line tool and the server, and over the link vectors' generators:
 *
 * 1. No main source makes the old `F`, a SHA-256 cut to 16 bytes (none of the old-path files does either), and no
 *    two-argument `F` (an identity key alone) is defined or called anywhere: there is no either-form compare.
 * 2. The link formats compute `F` from F3 (`IdentityF3`), and name `kem_mismatch`.
 * 3. Only the link formats write a link statement: no other file frames purpose 0x06 or 0x07, encodes their templates, or
 *    writes their JSON by hand.
 * 4. The files that make, carry or read a link seal nothing to a public key: no `crypto_box_seal`, no hybrid seal, no ML-KEM
 *    call, no X25519. Links are envelopes under keys from the link's secret, and no file builds its own combiner.
 * 5. The engine seals offers and answers through the keyed sealers ([Seam.KEYED_OFFER_SEAL_CALL],
 *    [Seam.KEYED_ANSWER_SEAL_CALL]) and composes `F` through [Seam.F_CALL]; no other file seals a link frame without its
 *    key, and only [Seam.LINK_AD_SITES] name a link's envelope AD.
 * 6. The old caps (2,049 bytes, 2,732 characters) are written nowhere in code.
 * 7. links.json is made by the independent oracle, which knows the keyed frame, `kem_mismatch` and the new cap, and never
 *    by the engine's own generator.
 *
 * A net for the commonest slips, read from source with patterns, not a proof. Each scanner is first run on planted files,
 * so a scanner that finds nothing because it is broken goes red. Change a list, pattern or assertion only with a written
 * security review.
 */
class LinksV3SourceGuardTest {
    private val repo = File(System.getProperty("andvari.vectors.dir") ?: error("andvari.vectors.dir not set")).resolve("../..").canonicalFile

    private val core = "core/src/commonMain/kotlin/io/silencelen/andvari/core/"

    private val roots = listOf(
        "core/src/commonMain", "core/src/jvmMain", "core/src/jvmShared", "core/src/androidMain", "core/src/iosMain",
        "app-android/src/main", "app-desktop/src/main", "tools/andvari-cli/src/main", "server/src/main",
        "app-ios/Andvari", "app-ios/AndvariAutoFill", "app-ios/AndvariSafari",
    )
    private val optionalRoots = listOf("core/src/iosArm64Main", "core/src/iosSimulatorArm64Main")
    private val skipDirs = setOf(".git", "build", "node_modules", ".gradle", ".idea", "out", "dist", "Pods", "DerivedData", ".kotlin")

    private fun isTestPath(rel: String): Boolean =
        Regex("""(^|/)src/[^/]*([Tt]est)[^/]*/""").containsMatchIn(rel) || Regex("""(^|/)[^/]*Tests/""").containsMatchIn(rel)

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
        for (must in Seam.LINK_SOURCES + Seam.LINK_AD_SITES) assertTrue(must in out, "the walk reached $must (a listed file that is gone is a list change)")
        return out
    }

    /** [text] without comments: a name in a comment is not a use. Strings stay. */
    private fun code(text: String): String =
        text.replace(Regex("""/\*.*?\*/""", RegexOption.DOT_MATCHES_ALL), " ").lines().joinToString("\n") { line ->
            val i = line.indexOf("//")
            if (i >= 0 && line.lastIndexOf('"', i) < 0) line.substring(0, i) else line
        }

    private fun hits(files: Map<String, String>, pattern: Regex, allowed: (String) -> Boolean): List<String> =
        files.filter { (rel, text) -> !allowed(rel) && pattern.containsMatchIn(code(text)) }.keys.toList()

    // ------------------------------------------------------------------ 1. no old F, no either-form compare

    /** A SHA-256 (of anything, one level of parentheses inside) cut to its first 16 bytes. */
    private val sha256Cut16 = Regex("""\bsha256\s*\(\s*(?:[^()]|\([^()]*\))*\)\s*\.\s*(?:copyOf\s*\(\s*16\s*\)|copyOfRange\s*\(\s*0\s*,\s*16\s*\))""")

    /** `creatorFingerprint` defined or called with exactly two arguments: an `F` of the identity key alone. */
    private val twoArgumentF = Regex("""\bcreatorFingerprint\s*\(\s*[^,()]+,\s*[^,()]+\)""")

    private fun oldFHits(files: Map<String, String>) = hits(files, sha256Cut16) { false } + hits(files, twoArgumentF) { false }

    @Test fun theOldFScannersFindPlantedOnes() {
        val planted = mapOf(
            core + "trust/Planted.kt" to "fun f(c: CryptoProvider, k: ByteArray) = Bytes.toB64(c.sha256(k).copyOf(16))\n",
            core + "client/link/Planted.kt" to "val f = crypto.sha256(Bytes.fromB64(key)).copyOfRange(0, 16)\n",
            core + "app/engine/Planted.kt" to "val ok = LinkUrl.creatorFingerprint(crypto, pub) == f || LinkUrl.creatorFingerprint(crypto, pub, ek) == f\n",
            core + "trust/PlantedDef.kt" to "fun creatorFingerprint(crypto: CryptoProvider, identityPub: ByteArray): String = \"\"\n",
            core + "trust/Fine.kt" to "val f = LinkUrl.creatorFingerprint(crypto, pub, ek)\nval h = crypto.sha256(k).copyOf(32)\n",
            core + "trust/Comment.kt" to "// crypto.sha256(k).copyOf(16)\nval x = 1\n",
            core + "client/Account.kt" to "val f = crypto.sha256(pub).copyOf(16)\n",
        )
        assertEquals(
            listOf(
                core + "trust/Planted.kt", core + "client/link/Planted.kt", core + "client/Account.kt", core + "app/engine/Planted.kt",
                core + "trust/PlantedDef.kt",
            ),
            oldFHits(planted).distinct(),
        )
    }

    @Test fun noMainSourceMakesTheOldFAndNoFOfTheIdentityKeyAloneExists() {
        assertEquals(emptyList(), oldFHits(mainSources()).distinct(), "spec 01 §5.6: the old F and F3 are never compared")
    }

    // ------------------------------------------------------------------ 2. F from F3, and the key check

    @Test fun theLinkFormatsComputeFFromF3AndCheckTheCarriedKey() {
        val links = code(mainSources().getValue(Seam.LINKS_SOURCE))
        assertTrue(Regex("""\bIdentityF3\s*\.""").containsMatchIn(links), "Links.kt computes F through IdentityF3")
        assertTrue("\"kem_mismatch\"" in links, "Links.kt names the kem_mismatch verdict")
        assertTrue("\"needs_newer_andvari\"" in links, "and needs_newer_andvari for a filled place")
    }

    // ------------------------------------------------------------------ 3. one writer of link statements

    private val linkFrameSign = Regex("""\bSignedFrame\s*\.\s*sign\s*\([^)]*\bLINK_(?:OFFER|ANSWER)\b""")
    private val linkEncode = Regex("""\bStatementCodec\s*\.\s*encode\s*\(\s*(?:TrustPurpose\s*\.\s*)?LINK_(?:OFFER|ANSWER)\b""")
    private val handWritten = Regex("""purpose\\?"\s*:\s*\\?"link-(?:offer|answer)""")

    private fun writerHits(files: Map<String, String>) =
        hits(files, linkFrameSign) { it == Seam.LINKS_SOURCE } + hits(files, linkEncode) { it == Seam.LINKS_SOURCE } + hits(files, handWritten) { false }

    @Test fun theWriterScannersFindPlantedWriters() {
        val planted = mapOf(
            core + "client/link/Planted.kt" to "val f = SignedFrame.sign(crypto, s, TrustPurpose.LINK_OFFER, st)\n",
            core + "app/engine/Planted.kt" to "val st = StatementCodec.encode(TrustPurpose.LINK_ANSWER, fields)\n",
            "tools/andvari-cli/src/main/kotlin/Planted.kt" to "val st = \"{\\\"v\\\":2,\\\"purpose\\\":\\\"link-offer\\\",\\\"linkId\\\":\\\"x\\\"}\"\n",
            "server/src/main/kotlin/Planted.kt" to "val st = \"\"\"{\"v\":2,\"purpose\":\"link-answer\"}\"\"\"\n",
            Seam.LINKS_SOURCE to "return SignedFrame.sign(crypto, signer, TrustPurpose.LINK_OFFER, statement)\n",
            core + "trust/Fine.kt" to "val p = TrustPurpose.LINK_OFFER.literal\n",
        )
        assertEquals(
            listOf(core + "client/link/Planted.kt", core + "app/engine/Planted.kt", "tools/andvari-cli/src/main/kotlin/Planted.kt", "server/src/main/kotlin/Planted.kt"),
            writerHits(planted),
        )
    }

    @Test fun onlyTheLinkFormatsWriteALinkStatement() {
        assertEquals(emptyList(), writerHits(mainSources()))
    }

    // ------------------------------------------------------------------ 4. links seal nothing

    private val sealing = Regex(
        """\b(?:HybridSeal|HybridPurpose|Sealed|MlKem768)\s*\.|\bsealTo\s*\(|\bsealOpen\s*\(|\bmlKem768\s*\(|\bx25519\s*\(|\bencaps\w*\s*\(|\bdecaps\s*\(|\bcrypto_box_seal\b""",
    )

    private fun sealHits(files: Map<String, String>) = files.filterKeys { it in Seam.LINK_SOURCES }.let { hits(it, sealing) { false } }

    @Test fun theSealScannerFindsPlantedSeals() {
        val planted = mapOf(
            Seam.LINKS_SOURCE to "val b = HybridSeal.seal(crypto, HybridPurpose.GRANT, pk, ek, h, p)\n",
            Seam.ENGINE_SOURCE to "val ss = MlKem768.encaps(crypto, ek)\n",
            core + "client/link/LinkFlows.kt" to "val s = crypto.sealTo(pk, frame)\n",
            core + "client/link/LinkStores.kt" to "val k = crypto.x25519(sk, pk)\n",
            core + "app/engine/EngineLinks.kt" to "// HybridSeal.seal(...)\nval x = SealedAnswer(a, b, c)\n",
            core + "trust/Other.kt" to "val b = HybridSeal.seal(crypto, HybridPurpose.GRANT, pk, ek, h, p)\n",
        )
        assertEquals(listOf(Seam.LINKS_SOURCE, Seam.ENGINE_SOURCE, core + "client/link/LinkFlows.kt", core + "client/link/LinkStores.kt"), sealHits(planted))
    }

    @Test fun theFilesThatMakeOrReadALinkSealNothingToAPublicKey() {
        assertEquals(emptyList(), sealHits(mainSources()), "spec 01 §6.8: links do not seal; the key travels beside the frame")
    }

    // ------------------------------------------------------------------ 5. the keyed sealers, the F call, the AD

    private val plainLinkSeal = Regex("""\bLink(?:Offer|Answer)\s*\.\s*seal\s*\(\s*[^,()]+,\s*[^,()]+,\s*[^,()]+\)""")
    private val linkAd = Regex("""\bAd\s*\.\s*link(?:Offer|Answer)\s*\(|link-(?:offer|answer)\|""")

    private fun sealSiteHits(files: Map<String, String>) =
        hits(files, plainLinkSeal) { it == Seam.LINKS_SOURCE } + hits(files, linkAd) { it in Seam.LINK_AD_SITES }

    @Test fun theSealSiteScannersFindPlantedOnes() {
        val planted = mapOf(
            Seam.ENGINE_SOURCE to "val envelope = Bytes.toB64(LinkOffer.seal(crypto, keys, frame))\n",
            core + "client/link/LinkFlows.kt" to "val e = LinkAnswer.seal(crypto, held, frame)\n",
            core + "app/engine/Planted.kt" to "val e = Envelope.seal(crypto, k, p, Ad.linkOffer(id))\n",
            "server/src/main/kotlin/Planted.kt" to "val ad = \"andvari/v2|link-answer|\$id\".encodeToByteArray()\n",
            core + "trust/Fine.kt" to "val e = LinkOffer.sealKeyed(crypto, keys, frame, ek)\n",
            "server/src/main/kotlin/io/silencelen/andvari/server/HostLinks.kt" to "val ad = \"andvari/v2|link-offer|\${d.linkId}\"\n",
        )
        assertEquals(
            listOf(Seam.ENGINE_SOURCE, core + "client/link/LinkFlows.kt", core + "app/engine/Planted.kt", "server/src/main/kotlin/Planted.kt"),
            sealSiteHits(planted),
        )
    }

    @Test fun noFileSealsALinkFrameWithoutItsKey() {
        assertEquals(emptyList(), sealSiteHits(mainSources()))
    }

    @Test fun theEngineSealsThroughTheKeyedSealersAndComposesFThroughF3() {
        val engine = code(mainSources().getValue(Seam.ENGINE_SOURCE))
        for (call in listOf(Seam.KEYED_OFFER_SEAL_CALL, Seam.KEYED_ANSWER_SEAL_CALL, Seam.F_CALL)) {
            val pattern = call.split('.').joinToString("""\s*\.\s*""") { Regex.escape(it) }
            assertTrue(Regex("""\b$pattern\s*\(""").containsMatchIn(engine), "the engine calls $call")
        }
        assertFalse(twoArgumentF.containsMatchIn(engine), "with the key")
    }

    // ------------------------------------------------------------------ 6. the old caps

    private val oldCap = Regex("""(?<![\w.])(?:2732|2_732|2049|2_049)(?![\w.])""")

    @Test fun theOldCapScannerFindsPlantedOnes() {
        val planted = mapOf(
            core + "trust/Planted.kt" to "const val MAX_ENVELOPE_BYTES = 2049\n",
            "server/src/main/kotlin/Planted.kt" to "const val LINK_ENVELOPE = 2_732\n",
            core + "client/Fine.kt" to "/** RFC 2732 IPv6 literals */\nval x = 12049\nval y = 2732.5f\n",
        )
        assertEquals(listOf(core + "trust/Planted.kt", "server/src/main/kotlin/Planted.kt"), hits(planted, oldCap) { false })
    }

    @Test fun theOldLinkCapsAreWrittenNowhereInCode() {
        val kotlin = mainSources().filterKeys { it.endsWith(".kt") }
        assertEquals(emptyList(), hits(kotlin, oldCap) { false }, "spec 01 §6.9: 3,233 bytes, 4,311 characters")
    }

    // ------------------------------------------------------------------ 7. the vectors' generators

    @Test fun theLinkVectorsComeFromTheOracleWhichKnowsTheKeyedFrame() {
        val oracle = repo.resolve("tools/vector-gen/oracle/src")
        val links = code(oracle.resolve("links.mjs").readText())
        val file = code(oracle.resolve("files/links.mjs").readText())
        for (word in listOf("kem_mismatch", "needs_newer_andvari", "fromKem", "toKem", "fromPqSig")) {
            assertTrue(word in links || word in file, "the oracle's links know $word")
        }
        assertTrue(Regex("""LINK_ENVELOPE_MAX_CHARS\s*=\s*4_?311\b""").containsMatchIn(links), "the oracle's cap is 4,311 characters")
        assertFalse(Regex("""\b(?:2732|2049)\b""").containsMatchIn(links + "\n" + file), "the oracle's links hold no old cap")
        assertFalse(Regex("""sha256\(\s*identityPub\s*\)\s*\.\s*slice\(\s*0\s*,\s*16\s*\)""").containsMatchIn(links), "the oracle's F is not the old form")
        val gen = repo.resolve("tools/vector-gen/src/main")
        assertTrue(gen.isDirectory)
        val writers = gen.walkTopDown().filter { it.isFile && it.extension == "kt" && "\"links.json\"" in code(it.readText()) }.map { it.name }.toList()
        assertEquals(emptyList(), writers, "the engine's own generator never writes links.json")
    }
}
