package io.silencelen.andvari.core.trust

import io.silencelen.andvari.core.trust.GenesisV3TestSeam as Seam
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * Source guards for the version-3 genesis (spec 01 §5.4; spec 03 §14.3), over the main sources of core (every source set
 * that ships), the Android and desktop apps, the iPhone app's Swift targets, the command-line tool and the server, and over
 * the vector generators:
 *
 * 1. Only the registration signs a genesis (`AccountGenesis.sign`, [Seam.GENESIS_SIGN_SITES]), and nothing but
 *    `AccountGenesis.kt` frames a statement under purpose 0x05 ("no client API can mint a second one").
 * 2. Only the one open every unlock funnels into runs the unlock check (`AccountGenesis.verify`,
 *    [Seam.GENESIS_UNLOCK_CHECK_SITES]); only the server's binding runs the register check (`verifyAtRegistration`,
 *    [Seam.GENESIS_REGISTRATION_CHECK_SITES]).
 * 3. `AccountGenesis.signerOf`, which still reads a version-2 genesis and verifies nothing, is called only by the server's
 *    binding for the operator card check ([Seam.GENESIS_SIGNER_OF_SITES]): no other path can treat a version-2 genesis as
 *    read.
 * 4. The registration makes its genesis' `kemKey` through the one checked maker ([Seam.KEM_KEY_FOR_EK_CALL]).
 * 5. accountgenesis.json is made by the independent oracle, which knows `kemKey` and `pqSig`, and never by the engine's
 *    own generator.
 *
 * A net for the commonest slips, read from source with patterns, not a proof. Each scanner is first run on planted files,
 * so a scanner that finds nothing because it is broken goes red. Change a list, pattern or assertion only with a written
 * security review.
 */
class GenesisV3SourceGuardTest {
    private val repo = File(System.getProperty("andvari.vectors.dir") ?: error("andvari.vectors.dir not set")).resolve("../..").canonicalFile

    private val core = "core/src/commonMain/kotlin/io/silencelen/andvari/core/"
    private val accountGenesis = core + "trust/AccountGenesis.kt"
    private val wireOnboarding = core + "client/onboard/WireOnboarding.kt"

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
        for (must in listOf(accountGenesis, wireOnboarding) + Seam.GENESIS_SIGN_SITES + Seam.GENESIS_UNLOCK_CHECK_SITES +
            Seam.GENESIS_REGISTRATION_CHECK_SITES + Seam.GENESIS_SIGNER_OF_SITES) {
            assertTrue(must in out, "the walk reached $must (a listed site that is gone is a list change)")
        }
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

    // ------------------------------------------------------------------ 1. who signs a genesis

    private val genesisSign = Regex("""\bAccountGenesis\s*\.\s*sign\s*\(""")
    private val genesisFrameSign = Regex("""\bSignedFrame\s*\.\s*sign\s*\([^)]*\bACCOUNT_GENESIS\b""")

    private fun signHits(files: Map<String, String>) =
        hits(files, genesisSign) { it in Seam.GENESIS_SIGN_SITES } + hits(files, genesisFrameSign) { it == accountGenesis }

    @Test fun theSignScannersFindPlantedSigners() {
        val planted = mapOf(
            core + "app/engine/Planted.kt" to "val g = AccountGenesis.sign(crypto, signing, fields)\n",
            core + "client/link/Planted.kt" to "val g = SignedFrame.sign(crypto, s, TrustPurpose.ACCOUNT_GENESIS, st)\n",
            core + "client/link/Comment.kt" to "// AccountGenesis.sign(crypto, signing, fields)\n",
            wireOnboarding to "val genesis = AccountGenesis.sign(crypto, signing, f)\n",
            accountGenesis to "return SignedFrame.sign(crypto, signer, TrustPurpose.ACCOUNT_GENESIS, statement)\n",
            core + "trust/Other.kt" to "return SignedFrame.sign(crypto, signer, TrustPurpose.INSTANCE_CARD, statement)\n",
        )
        assertEquals(listOf(core + "app/engine/Planted.kt", core + "client/link/Planted.kt"), signHits(planted))
    }

    @Test fun onlyTheRegistrationSignsAGenesis() {
        assertEquals(emptyList(), signHits(mainSources()), "signs a genesis outside the registration (spec 01 §5.4: exactly one)")
    }

    // ------------------------------------------------------------------ 2. who runs the unlock and register checks

    private val unlockCheck = Regex("""\bAccountGenesis\s*\.\s*verify\s*\(""")
    private val registrationCheck = Regex("""\bverifyAtRegistration\s*\(""")

    private fun checkHits(files: Map<String, String>) =
        hits(files, unlockCheck) { it in Seam.GENESIS_UNLOCK_CHECK_SITES } +
            hits(files, registrationCheck) { it in Seam.GENESIS_REGISTRATION_CHECK_SITES || it == accountGenesis }

    @Test fun theCheckScannersFindPlantedCalls() {
        val planted = mapOf(
            core + "client/session/Planted.kt" to "val g = AccountGenesis.verify(crypto, f, s, i, e, u, n, v)\n",
            core + "app/engine/Planted.kt" to "val g = AccountGenesis.verifyAtRegistration(crypto, f, i, u, n, null)\n",
            "tools/andvari-cli/src/main/kotlin/Planted.kt" to "val g = verifyAtRegistration (crypto, f, i, u, n, null)\n",
            core + "client/session/Comment.kt" to "/** [AccountGenesis.verify] runs at unlock */\nval x = 1\n",
            core + "client/onboard/AccountOpen.kt" to "val g = AccountGenesis.verify(crypto, f, s, i, e, u, n, v)\n",
            "server/src/main/kotlin/io/silencelen/andvari/server/CoreTrust.kt" to "val v = AccountGenesis.verifyAtRegistration(crypto, f, i, u, n, null)\n",
            accountGenesis to "fun verifyAtRegistration(\n",
        )
        assertEquals(
            listOf(core + "client/session/Planted.kt", core + "app/engine/Planted.kt", "tools/andvari-cli/src/main/kotlin/Planted.kt"),
            checkHits(planted),
        )
    }

    @Test fun theUnlockCheckRunsInTheOneOpenAndTheRegisterCheckOnlyOnTheServer() {
        assertEquals(emptyList(), checkHits(mainSources()))
    }

    // ------------------------------------------------------------------ 3. signerOf

    private val signerOf = Regex("""\bAccountGenesis\s*\.\s*signerOf\s*\(""")

    private fun signerOfHits(files: Map<String, String>) = hits(files, signerOf) { it in Seam.GENESIS_SIGNER_OF_SITES }

    @Test fun theSignerOfScannerFindsAPlantedCall() {
        val planted = mapOf(
            core + "client/pin/Planted.kt" to "val k = AccountGenesis.signerOf(frame) ?: return null\n",
            "server/src/main/kotlin/io/silencelen/andvari/server/Planted.kt" to "val k = AccountGenesis . signerOf(f)\n",
            "server/src/main/kotlin/io/silencelen/andvari/server/CoreTrust.kt" to "override fun genesisSigner(frame: ByteArray) = AccountGenesis.signerOf(frame)\n",
        )
        assertEquals(listOf(core + "client/pin/Planted.kt", "server/src/main/kotlin/io/silencelen/andvari/server/Planted.kt"), signerOfHits(planted))
    }

    @Test fun signerOfIsReadOnlyForTheOperatorCardCheck() {
        assertEquals(emptyList(), signerOfHits(mainSources()), "reads a stored genesis' signer outside the server's operator card check")
    }

    // ------------------------------------------------------------------ 4. the kemKey maker

    private fun makesKemKeyThroughTheMaker(text: String): Boolean =
        Regex("""\b""" + Seam.KEM_KEY_FOR_EK_CALL.split('.').joinToString("""\s*\.\s*""") { Regex.escape(it) } + """\s*\(""").containsMatchIn(code(text))

    @Test fun theMakerScannerSeesAPlantedCall() {
        val name = Seam.KEM_KEY_FOR_EK_CALL
        assertTrue(makesKemKeyThroughTheMaker("val k = $name(crypto, kem.publicKey)\n"))
        assertFalse(makesKemKeyThroughTheMaker("// $name(crypto, kem.publicKey)\nval k = Bytes.toHexLower(crypto.sha256(kem.publicKey))\n"))
        assertFalse(makesKemKeyThroughTheMaker("val k = Bytes.toHexLower(crypto.sha256(kem.publicKey))\n"))
    }

    @Test fun theRegistrationMakesItsKemKeyThroughTheCheckedMaker() {
        assertTrue(makesKemKeyThroughTheMaker(mainSources().getValue(wireOnboarding)),
            "WireOnboarding.kt makes the genesis' kemKey through ${Seam.KEM_KEY_FOR_EK_CALL} (the ek checked before it is named)")
    }

    // ------------------------------------------------------------------ 5. the vectors' maker

    @Test fun accountgenesisJsonIsTheOraclesAndTheOracleKnowsTheNewFields() {
        val oracle = repo.resolve("tools/vector-gen/oracle/src")
        val file = oracle.resolve("files/accountgenesis.mjs")
        val checks = oracle.resolve("genesis.mjs")
        assertTrue(file.isFile && checks.isFile, "the oracle's genesis sources")
        val main = oracle.resolve("main.mjs").readText()
        assertTrue("'./files/accountgenesis.mjs'" in main, "the oracle writes accountgenesis.json")
        for ((f, text) in listOf(file to file.readText(), checks to checks.readText())) {
            assertTrue("kemKey" in text, "${f.name}: the oracle makes and checks kemKey")
            assertTrue("pqSig" in text, "${f.name}: the oracle makes and checks pqSig")
        }
        val engine = repo.resolve("tools/vector-gen/src/main").walkTopDown().filter { it.isFile && it.extension == "kt" }.toList()
        assertTrue(engine.isNotEmpty())
        for (f in engine) assertFalse("accountgenesis" in f.readText(), "${f.name}: the engine's own generator never writes accountgenesis.json")
    }
}
