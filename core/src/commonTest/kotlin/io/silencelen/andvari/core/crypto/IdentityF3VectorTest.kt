package io.silencelen.andvari.core.crypto

import io.silencelen.andvari.core.readVector
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs

/**
 * spec/test-vectors/f3.json: the account's ML-KEM-768 key from its identity seed (spec 01 §5.6) and the identity
 * fingerprint F3 over the X25519 key, SHA-256 of the ML-KEM key and the post-quantum signature place, which is empty
 * today; a filled place is never hashed as if it were empty.
 */
class IdentityF3VectorTest {
    private val crypto = createCryptoProvider()
    private val v: JsonObject = Json.parseToJsonElement(readVector("f3.json")).jsonObject
    private val cases = v["cases"]!!.jsonArray.map { it.jsonObject }

    private fun JsonObject.text(key: String): String = this[key]!!.jsonPrimitive.content
    private fun JsonObject.hex(key: String): ByteArray = Bytes.fromHexLower(text(key))!!

    @Test
    fun theAccountKeyComesFromTheIdentitySeed() {
        assertEquals(2, cases.size)
        for (c in cases) {
            val seed = c.hex("identitySeed")
            val pair = AccountKem.fromIdentitySeed(crypto, seed)
            assertContentEquals(c.hex("ek"), pair.publicKey, "ek of ${c.text("name")}")
            assertContentEquals(c.hex("identitySeed"), seed, "the seed is the caller's to wipe, untouched here")
            // The dk is the seed-form key's own: d ‖ z is the HKDF output, so the pair from that seed is the same.
            val again = MlKem768.keypairFromSeed(crypto, c.hex("kemSeed"))
            assertContentEquals(again.privateKey, pair.privateKey)
            assertContentEquals(c.hex("identityPub"), crypto.boxKeypairFromSeed(seed).publicKey)
        }
    }

    @Test
    fun f3ShortFormAndLinkF() {
        for (c in cases) {
            val f3 = IdentityF3.compute(crypto, c.hex("identityPub"), c.hex("ek"), c.hex("pqSigPlace"))
            assertIs<F3Verdict.Value>(f3, c.text("name"))
            assertContentEquals(c.hex("f3"), f3.f3)
            assertContentEquals(c.hex("ekSha256"), crypto.sha256(c.hex("ek")))
            assertEquals(c.text("shortForm"), IdentityF3.shortForm(f3.f3))
            assertEquals(c.text("linkF"), IdentityF3.linkF(f3.f3))
            assertContentEquals(c.hex("f3"), IdentityF3.ofEmptyPlace(crypto, c.hex("identityPub"), c.hex("ek")))
        }
    }

    @Test
    fun everyPlaceRow() {
        val rows = v["places"]!!.jsonArray.map { it.jsonObject }
        assertEquals(9, rows.size)
        val c = cases.first()
        for (row in rows) {
            val place = Bytes.fromHexLower(row.text("place"))!!
            val verdict = IdentityF3.compute(crypto, c.hex("identityPub"), c.hex("ek"), place)
            when (row.text("expect")) {
                "empty" -> {
                    assertIs<F3Verdict.Value>(verdict, row.text("name"))
                    assertContentEquals(c.hex("f3"), verdict.f3, row.text("name"))
                }
                "needs_newer_andvari" -> assertIs<F3Verdict.NeedsNewerAndvari>(verdict, row.text("name"))
                "malformed" -> assertIs<F3Verdict.Malformed>(verdict, row.text("name"))
                else -> error("unknown expectation in ${row.text("name")}")
            }
        }
    }

    @Test
    fun keysOfTheWrongSizeAreMalformed() {
        val c = cases.first()
        val pub = c.hex("identityPub")
        val ek = c.hex("ek")
        val empty = IdentityF3.EMPTY_PLACE
        assertIs<F3Verdict.Malformed>(IdentityF3.compute(crypto, pub.copyOf(31), ek, empty))
        assertIs<F3Verdict.Malformed>(IdentityF3.compute(crypto, pub, ek.copyOf(1183), empty))
        assertIs<F3Verdict.Malformed>(IdentityF3.compute(crypto, pub, ek.copyOf(1185), empty))
    }

    /** F3 is never computed over an ML-KEM key that FIPS 203 refuses: the ek refusal rows of ml-kem-768.json. */
    @Test
    fun anEkTheModulusCheckRefusesIsMalformed() {
        val kem = Json.parseToJsonElement(readVector("ml-kem-768.json")).jsonObject
        val ekRows = kem["refusals"]!!.jsonObject["mlkem"]!!.jsonArray.map { it.jsonObject }.filter { it.containsKey("ek") }
        val names = ekRows.map { it.text("name") }
        assertEquals(
            listOf("ek coefficient 0 equals q (3329)", "ek last coefficient equals 4095", "ek of 1183 bytes", "ek of 1185 bytes"),
            names,
        )
        val c = cases.first()
        for (row in ekRows) {
            val ek = row.hex("ek")
            assertEquals(false, MlKem768.ekPasses(ek), row.text("name"))
            assertIs<F3Verdict.Malformed>(IdentityF3.compute(crypto, c.hex("identityPub"), ek, IdentityF3.EMPTY_PLACE), row.text("name"))
        }
    }

    @Test
    fun anIdentitySeedOfTheWrongSizeIsRefused() {
        assertFailsWith<CryptoException> { AccountKem.fromIdentitySeed(crypto, ByteArray(31) { 1 }) }
        assertFailsWith<CryptoException> { AccountKem.fromIdentitySeed(crypto, ByteArray(33) { 1 }) }
    }
}
