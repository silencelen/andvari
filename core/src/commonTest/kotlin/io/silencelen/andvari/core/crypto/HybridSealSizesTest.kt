package io.silencelen.andvari.core.crypto

import io.silencelen.andvari.core.crypto.HybridSealTestSeam as H
import io.silencelen.andvari.core.readVector
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs

/**
 * spec/test-vectors/hybrid-sizes.json (spec 01 §6.8 "Overhead", §6.9), written from the spec text: the seal's
 * overhead and the maxima derived from it. The file is first checked against itself (every derived value from its
 * parts), then against the spec's numbers held here, then the product's constants against the file, then against a
 * real seal of the largest plaintext.
 *
 * Only the seal's own sizes are asserted here. The server caps the file also lists (GRANT_MAX, OUTER_MAX, the link envelope,
 * the account state) are wired by later pieces, which assert them against this same file.
 *
 * These cases pin the seal's required behaviour; change one only with a written security review.
 */
class HybridSealSizesTest {
    private val crypto = createCryptoProvider()
    private val v: JsonObject = Json.parseToJsonElement(readVector("hybrid-sizes.json")).jsonObject
    private val seal = v["seal"]!!.jsonObject
    private val mlkem = v["mlkem"]!!.jsonObject
    private val purposes = v["purposes"]!!.jsonArray.map { it.jsonObject }
    private val caps = v["caps"]!!.jsonArray.map { it.jsonObject }

    private fun JsonObject.i(k: String): Int = requireNotNull(this[k]) { "missing $k" }.jsonPrimitive.int
    private fun JsonObject.s(k: String): String = requireNotNull(this[k]) { "missing $k" }.jsonPrimitive.content
    private fun purpose(p: String) = purposes.single { it.s("purpose") == p }
    private fun cap(n: String) = caps.single { it.s("name") == n }

    /** Unpadded base64url length of [bytes] bytes. */
    private fun chars(bytes: Int) = (4 * bytes + 2) / 3

    @Test
    fun theFileAgreesWithItself() {
        assertEquals(seal.i("idBytes") + seal.i("ephBytes") + seal.i("ctBytes") + seal.i("tagBytes"), seal.i("overhead"))
        assertEquals(seal.i("overhead"), seal.i("minBlobBytes"))
        assertEquals(seal.i("keyBytes") + seal.i("nonceBytes"), seal.i("okmBytes"))
        assertEquals(seal.s("label").length + 1 + seal.i("ctBytes") + seal.i("ephBytes") + 32 + 32, seal.i("infoFixedBytes"))
        assertEquals(mlkem.i("ctBytes"), seal.i("ctBytes"))
        for (p in purposes) {
            val name = p.s("purpose")
            assertEquals(seal.i("infoFixedBytes") + name.length, p.i("infoBytes"), name)
            assertEquals(Bytes.toHexLower(HybridSpec.ad(name)), p.s("ad"), name)
            when (p.s("form")) {
                "capped" -> {
                    assertEquals(p.i("oldMaxBlobBytes") + seal.i("ctBytes"), p.i("maxBlobBytes"), "$name: the old cap plus ct")
                    assertEquals(chars(p.i("maxBlobBytes")), p.i("maxChars"), name)
                    assertEquals(chars(p.i("oldMaxBlobBytes")), p.i("oldMaxChars"), name)
                    assertEquals(p.i("maxBlobBytes") - seal.i("overhead"), p.i("maxPlaintextBytes"), name)
                    assertEquals(p.i("oldMaxBlobBytes") - seal.i("oldOverhead"), p.i("maxPlaintextBytes"), "$name: the same plaintext room as before")
                    val c = cap(p.s("capName"))
                    assertEquals(p.i("maxChars"), c.i("new"), name)
                    assertEquals(p.i("oldMaxChars"), c.i("old"), name)
                }
                "exact" -> {
                    val withId = p["idInStoredForm"]!!.jsonPrimitive.boolean
                    val idByte = if (withId) 0 else 1
                    assertEquals(p.i("plaintextBytesWithoutAddress") + seal.i("overhead") - idByte, p.i("bytesWithoutAddress"), name)
                    assertEquals(p.i("oldBytesWithoutAddress") + seal.i("ctBytes"), p.i("bytesWithoutAddress"), name)
                    val rows = p["byAddress"]!!.jsonArray.map { it.jsonObject }
                    assertEquals(listOf(5, 17, 254), rows.map { it.i("addressOctets") }, name)
                    for (a in rows) {
                        val e = chars(a.i("addressOctets"))
                        assertEquals(e, a.i("e"), "$name E")
                        assertEquals(p.i("plaintextBytesWithoutAddress") + e, a.i("plaintextBytes"), name)
                        assertEquals(p.i("bytesWithoutAddress") + e, a.i("storedBytes"), name)
                        assertEquals(p.i("oldBytesWithoutAddress") + e, a.i("oldStoredBytes"), name)
                    }
                }
                else -> error("unknown form for $name")
            }
        }
        for (c in caps) {
            assertEquals(c.i("new"), c.i("atLimit"), c.s("name"))
            assertEquals(c.i("new") + 1, c.i("onePast"), c.s("name"))
        }
    }

    /** The spec's own numbers (spec 01 §6.8, §6.9), so a file that agreed with itself but not with the spec fails here. */
    @Test
    fun theFileHasTheSpecsNumbers() {
        assertEquals(HybridSpec.ID, seal.i("id"))
        assertEquals(1137, seal.i("overhead"))
        assertEquals(49, seal.i("oldOverhead"))
        assertEquals(HybridSpec.LABEL, seal.s("label"))
        assertEquals(1215, seal.i("infoFixedBytes"))
        assertEquals(56, seal.i("okmBytes"))
        assertEquals(1184, mlkem.i("ekBytes")); assertEquals(2400, mlkem.i("dkBytes")); assertEquals(1088, mlkem.i("ctBytes"))
        assertEquals(32, mlkem.i("ssBytes")); assertEquals(64, mlkem.i("seedBytes")); assertEquals(32, mlkem.i("messageBytes"))
        assertEquals(3329, mlkem.i("q"))
        assertEquals(HybridSpec.PURPOSES.toSet(), purposes.map { it.s("purpose") }.toSet())
        assertEquals(2663, purpose("grant").i("maxBlobBytes")); assertEquals(3551, purpose("grant").i("maxChars"))
        assertEquals(2138, purpose("device-link-outer").i("maxBlobBytes")); assertEquals(2851, purpose("device-link-outer").i("maxChars"))
        assertEquals(1544, purpose("recovery-copy").i("bytesWithoutAddress"))
        assertEquals(1613, purpose("recovery-answer").i("bytesWithoutAddress"))
        assertEquals(3551, cap("GRANT_MAX").i("new")); assertEquals(2851, cap("OUTER_MAX").i("new"))
        assertEquals(4311, cap("LINK_ENVELOPE_MAX").i("new")); assertEquals(4194304, cap("ACCOUNT_STATE_SEALED_MAX").i("new"))
    }

    @Test
    fun theProductsConstantsAreTheFiles() {
        assertEquals(seal.i("id"), H.Sizes.ID)
        assertEquals(seal.i("overhead"), H.Sizes.OVERHEAD)
        assertEquals(seal.i("minBlobBytes"), H.Sizes.MIN_BLOB_BYTES)
        assertEquals(seal.s("label"), H.Sizes.INFO_LABEL)
        assertEquals(purpose("grant").i("maxBlobBytes"), H.Sizes.GRANT_SEALED_MAX_BYTES)
        assertEquals(purpose("grant").i("maxChars"), H.Sizes.GRANT_SEALED_MAX_CHARS)
        assertEquals(purpose("device-link-outer").i("maxBlobBytes"), H.Sizes.OUTER_MAX_BYTES)
        assertEquals(purpose("device-link-outer").i("maxChars"), H.Sizes.OUTER_MAX_CHARS)
        assertEquals(purpose("recovery-copy").i("bytesWithoutAddress"), H.Sizes.RECOVERY_COPY_BYTES_WITHOUT_ADDRESS)
        assertEquals(purpose("recovery-answer").i("bytesWithoutAddress"), H.Sizes.ANSWER_SEALED_BYTES_WITHOUT_ADDRESS)
        for (a in purpose("recovery-copy")["byAddress"]!!.jsonArray.map { it.jsonObject }) {
            assertEquals(a.i("storedBytes"), H.Sizes.recoveryCopyBytes(a.i("addressOctets")), "recovery copy, ${a.i("addressOctets")} octets")
        }
        for (a in purpose("recovery-answer")["byAddress"]!!.jsonArray.map { it.jsonObject }) {
            assertEquals(a.i("storedBytes"), H.Sizes.answerSealedBytes(a.i("addressOctets")), "answer, ${a.i("addressOctets")} octets")
        }
        assertEquals(mlkem.i("ekBytes"), MlKem768.EK_BYTES)
        assertEquals(mlkem.i("dkBytes"), MlKem768.DK_BYTES)
        assertEquals(mlkem.i("ctBytes"), MlKem768.CT_BYTES)
        assertEquals(mlkem.i("ssBytes"), MlKem768.SS_BYTES)
        assertEquals(mlkem.i("seedBytes"), MlKem768.SEED_BYTES)
        assertEquals(mlkem.i("messageBytes"), MlKem768.MESSAGE_BYTES)
    }

    /** A real seal of the largest plaintext each purpose allows has the size the file names, and hybrid-seal.json agrees. */
    @Test
    fun aSealOfTheLargestPlaintextHasTheFilesSize() {
        val f = HybridSealFile()
        for (p in purposes) {
            val name = p.s("purpose")
            val largest = f.row(name, "largest")
            val rc = f.recipientOf(largest)
            val (plain, expectBlob) = when (p.s("form")) {
                "capped" -> p.i("maxPlaintextBytes") to p.i("maxBlobBytes")
                else -> {
                    val a = p["byAddress"]!!.jsonArray.map { it.jsonObject }.single { it.i("addressOctets") == 254 }
                    val idByte = if (p["idInStoredForm"]!!.jsonPrimitive.boolean) 0 else 1
                    a.i("plaintextBytes") to a.i("storedBytes") + idByte
                }
            }
            assertEquals(plain, largest.plaintext.size, "$name: hybrid-seal.json's largest row is the largest plaintext")
            assertEquals(expectBlob, largest.blob.size, "$name: hybrid-seal.json's largest blob")
            val blob = assertIs<HSeal.Blob>(H.seal(crypto, name, rc.pkX, rc.ek, rc.ekSha256, ByteArray(plain) { (it % 251 + 1).toByte() }), name).blob
            assertEquals(expectBlob, blob.size, "$name: a real seal of $plain bytes")
            if (p.s("form") == "capped") assertEquals(p.i("maxChars"), Bytes.toB64(blob).length, "$name: its text form is the cap")
        }
    }
}
