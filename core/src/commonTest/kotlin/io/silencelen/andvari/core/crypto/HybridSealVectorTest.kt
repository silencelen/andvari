package io.silencelen.andvari.core.crypto

import io.silencelen.andvari.core.crypto.HybridSealTestSeam as H
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue

/**
 * spec/test-vectors/hybrid-seal.json (spec 01 §6.8), written by an independent oracle (README of these tests): every
 * seal row is sealed again through the product with the row's `ephPriv` and ML-KEM message, and the blob must be the
 * row's byte for byte; every intermediate is recomputed here from the product's primitives, never from the product's
 * sealer, and must be the row's; every blob opens with the recipient's keys to the row's plaintext. Then every open row.
 *
 * These cases pin the seal's required behaviour; change one only with a written security review.
 */
class HybridSealVectorTest {
    private val crypto = createCryptoProvider()
    private val f = HybridSealFile()

    @Test
    fun theFileHasEveryPurposeAndEverySizeAndNamesItsOracle() {
        val oracle = f.json["oracle"]!!.jsonObject
        for (k in listOf("description", "python", "cryptography", "openssl", "mlkem", "xchacha", "x25519", "hkdf")) {
            assertTrue(oracle[k]!!.jsonPrimitive.content.isNotBlank(), "oracle.$k is recorded")
        }
        assertEquals(HybridSpec.LABEL, f.json["label"]!!.jsonPrimitive.content)
        assertTrue(f.recipients.size >= 2, "at least two recipients")
        for (p in HybridSpec.PURPOSES) for (s in listOf("typical", "empty", "largest")) f.row(p, s) // exactly one each
        assertEquals(HybridSpec.PURPOSES.size * 3, f.seals.size, "one typical, one empty and one largest row per purpose, no more")
        assertEquals(HybridSpec.PURPOSES.toSet(), f.seals.map { it.purpose }.toSet(), "no purpose outside the closed table")
        assertTrue(f.seals.map { it.recipient }.toSet().size >= 2, "the seal rows use at least two recipients")
        assertEquals(f.seals.size, f.seals.map { it.ephPriv.toList() }.toSet().size, "every row has its own ephPriv")
        assertEquals(f.seals.size, f.seals.map { it.m.toList() }.toSet().size, "every row has its own ML-KEM message")
        for (r in f.seals) {
            when (r.size) {
                "empty" -> assertEquals(0, r.plaintext.size, r.name)
                "typical" -> assertTrue(r.plaintext.size in 1..64, "${r.name}: a typical plaintext is 1..64 bytes")
                "largest" -> assertTrue(r.plaintext.size > 64, r.name)
            }
            // The test suite's zero-key tripwire counts a sealed plaintext of 32 or 64 zero bytes as a wiped key.
            assertTrue(r.plaintext.isEmpty() || r.plaintext.any { it != 0.toByte() }, "${r.name}: plaintext is not all zero")
        }
    }

    @Test
    fun theRecipientsKeysAreWhatTheirSeedsAndSecretsGive() {
        for (rc in f.recipients.values) {
            assertContentEquals(rc.pkX, H.x25519(crypto, rc.skX, HybridSpec.BASE_POINT), "pkX of ${rc.name}")
            val pair = MlKem768.keypairFromSeed(crypto, rc.kemSeed)
            assertContentEquals(rc.ek, pair.publicKey, "ek of ${rc.name}")
            assertContentEquals(rc.dk, pair.privateKey, "dk of ${rc.name}")
            assertContentEquals(rc.ekSha256, crypto.sha256(rc.ek), "SHA-256(ek) of ${rc.name}")
            assertEquals(HybridSpec.EK_BYTES, rc.ek.size)
            assertEquals(HybridSpec.DK_BYTES, rc.dk.size)
        }
    }

    /** Every intermediate of every row, recomputed here from the primitives: the oracle and the Kotlin primitives agree. */
    @Test
    fun everyIntermediateIsTheRowsByteForByte() {
        for (r in f.seals) {
            val rc = f.recipientOf(r)
            val n = r.name
            // Step 2: (ssK, ct) = ML-KEM-768.Encaps(ek) with the row's message.
            val e = MlKem768.encapsWithMessage(crypto, rc.ek, r.m)
            assertContentEquals(r.ssK, e.sharedSecret, "ssK of $n")
            assertContentEquals(r.ct, e.ciphertext, "ct of $n")
            assertEquals(HybridSpec.CT_BYTES, r.ct.size)
            // Step 3: eph and ssX, from both sides.
            assertContentEquals(r.eph, H.x25519(crypto, r.ephPriv, HybridSpec.BASE_POINT), "eph of $n")
            assertContentEquals(r.ssX, H.x25519(crypto, r.ephPriv, rc.pkX), "ssX of $n (sender)")
            assertContentEquals(r.ssX, H.x25519(crypto, rc.skX, r.eph), "ssX of $n (reader)")
            assertTrue(r.ssX.any { it != 0.toByte() }, "ssX of $n is not all zero")
            // Step 4: ikm = ssK ‖ ssX, the ML-KEM secret first.
            assertContentEquals(r.ssK + r.ssX, r.ikm, "ikm of $n")
            // Step 5: the info, raw bytes, built here from its parts.
            val info = HybridSpec.info(crypto, r.ct, r.eph, rc.ek, rc.pkX, r.purpose)
            assertEquals(1215 + r.purpose.length, info.size, "info length of $n")
            assertEquals(info.size, r.infoLength, "infoLength of $n")
            assertContentEquals(info, r.info, "info of $n: raw bytes, no part hex- or base64-encoded")
            assertEquals(HybridSpec.LABEL, r.info.copyOfRange(0, 30).decodeToString(), "the info starts with the label")
            assertEquals(0, r.info[30].toInt(), "then one zero byte")
            val okm = Hkdf.sha256(crypto, r.ikm, ByteArray(0), r.info, HybridSpec.OKM_BYTES)
            assertContentEquals(r.okm, okm, "okm of $n")
            // Step 6: key, nonce, AD, AEAD.
            assertContentEquals(r.okm.copyOfRange(0, 32), r.key, "key of $n")
            assertContentEquals(r.okm.copyOfRange(32, 56), r.nonce, "nonce of $n")
            assertContentEquals(HybridSpec.ad(r.purpose), r.ad, "ad of $n")
            assertContentEquals(r.aead, crypto.aeadEncrypt(r.key, r.nonce, r.plaintext, r.ad), "aead of $n")
            assertEquals(r.plaintext.size + HybridSpec.TAG_BYTES, r.aead.size)
            // Step 7: the blob.
            assertContentEquals(HybridSpec.blob(r.eph, r.ct, r.aead), r.blob, "blob of $n")
            assertEquals(r.plaintext.size + HybridSpec.OVERHEAD, r.blob.size, "1,137 bytes over the plaintext: $n")
            assertEquals(r.blob.size, r.blobLength)
        }
    }

    /** The product, given the row's ephPriv and message, writes the row's blob byte for byte. */
    @Test
    fun theProductsSealIsTheRowsBlob() {
        for (r in f.seals) {
            val rc = f.recipientOf(r)
            val sealed = H.sealDeterministic(crypto, r.purpose, rc.pkX, rc.ek, rc.ekSha256, r.plaintext, r.ephPriv.copyOf(), r.m.copyOf())
            assertIs<HSeal.Blob>(sealed, r.name)
            assertContentEquals(r.blob, sealed.blob, "blob of ${r.name}")
            assertEquals(HybridSpec.ID, sealed.blob[0].toInt(), r.name)
        }
    }

    @Test
    fun everyRowsBlobOpensToItsPlaintext() {
        for (r in f.seals) {
            val rc = f.recipientOf(r)
            val opened = H.open(crypto, r.purpose, rc.skX, rc.pkX, rc.dk, rc.ek, r.blob.copyOf())
            assertIs<HOpen.Opened>(opened, r.name)
            assertContentEquals(r.plaintext, opened.plaintext, r.name)
        }
    }

    /** A fresh seal by the shipped sealer, to the same recipient and purpose, opens to the same plaintext. */
    @Test
    fun aFreshSealOfEveryRowOpens() {
        for (r in f.seals) {
            val rc = f.recipientOf(r)
            val sealed = assertIs<HSeal.Blob>(H.seal(crypto, r.purpose, rc.pkX, rc.ek, rc.ekSha256, r.plaintext), r.name)
            assertEquals(r.blob.size, sealed.blob.size, r.name)
            assertEquals(HybridSpec.ID, sealed.blob[0].toInt())
            val opened = assertIs<HOpen.Opened>(H.open(crypto, r.purpose, rc.skX, rc.pkX, rc.dk, rc.ek, sealed.blob), r.name)
            assertContentEquals(r.plaintext, opened.plaintext)
        }
    }

    /** The required open rows exist (README, "open rows"), and every open row has its outcome through the product. */
    @Test
    fun everyOpenRowHasItsOutcome() {
        val required = mapOf(
            "opens" to "opens", "id" to null, "empty" to "needs_newer_andvari", "without-id" to null,
            "truncated" to "unopenable", "extended" to "unopenable", "below-minimum" to "unopenable",
            "flip-eph" to "unopenable", "flip-ct-first" to "unopenable", "flip-ct-last" to "unopenable",
            "flip-aead-body" to "unopenable", "flip-tag" to "unopenable", "small-order-eph" to "unopenable",
            "other-purpose" to "unopenable", "ad-id-01" to "unopenable", "ad-without-id" to "unopenable",
            "ad-other-purpose" to "unopenable", "info-other-purpose" to "unopenable", "other-recipient" to "unopenable",
            "x25519-only-other" to "unopenable", "mlkem-only-other" to "unopenable", "foreign-ct" to "unopenable",
        )
        assertEquals(required.keys, f.opens.map { it.case }.toSet(), "the open rows' cases are exactly the README's")
        for (p in HybridSpec.PURPOSES) {
            for (c in listOf("opens", "other-purpose", "flip-tag", "flip-ct-first", "ad-id-01")) {
                assertTrue(f.opens.any { it.case == c && it.purpose == p }, "an open row '$c' for $p")
            }
        }
        val ids = f.opens.filter { it.case == "id" }.map { it.blob[0].toInt() and 0xff }.toSet()
        assertTrue(ids.containsAll(setOf(0x00, 0x01, 0x03, 0x80, 0xff)), "id rows for 0x00, 0x01, 0x03, 0x80 and 0xff: $ids")
        assertEquals(7, f.opens.count { it.case == "small-order-eph" }, "one row per point of small order")

        for (o in f.opens) {
            required[o.case]?.let { assertEquals(it, o.expect, "${o.name}: the case's outcome") }
            if (o.case == "id") assertEquals(if (o.blob[0].toInt() == 0x01) "old_seal" else if (o.blob[0].toInt() == 0x02) "opens" else "needs_newer_andvari", o.expect, o.name)
            if (o.case == "without-id") {
                // A reader does not guess: the first byte decides, whatever it was in the seal.
                val first = o.blob[0].toInt() and 0xff
                assertEquals(when (first) { 0x01 -> "old_seal"; 0x02 -> "unopenable"; else -> "needs_newer_andvari" }, o.expect, o.name)
            }
            val k = o.keys
            val got = H.open(crypto, o.purpose, f.recipient(k["skX"]!!).skX, f.recipient(k["pkX"]!!).pkX,
                f.recipient(k["dk"]!!).dk, f.recipient(k["ek"]!!).ek, o.blob.copyOf())
            when (o.expect) {
                "opens" -> assertContentEquals(o.plaintext!!, assertIs<HOpen.Opened>(got, o.name).plaintext, o.name)
                "old_seal" -> assertEquals(HVerdict.OLD_SEAL, assertIs<HOpen.Refused>(got, o.name).verdict, o.name)
                "needs_newer_andvari" -> assertEquals(HVerdict.NEEDS_NEWER_ANDVARI, assertIs<HOpen.Refused>(got, o.name).verdict, o.name)
                "unopenable" -> assertEquals(HVerdict.UNOPENABLE, assertIs<HOpen.Refused>(got, o.name).verdict, o.name)
                else -> error("unknown expect in ${o.name}: ${o.expect}")
            }
        }
    }

    /** Spec 01 §6.8 step 6: key, okm, ssK, ssX and ikm are wiped, and so are ephPriv and m (step 3; MlKem768.encaps). */
    @Test
    fun aSealWipesWhatItDerived() {
        val r = f.row("grant", "typical")
        val rc = f.recipientOf(r)
        val spy = H.Spy(crypto)
        assertIs<HSeal.Blob>(H.seal(spy, r.purpose, rc.pkX, rc.ek, rc.ekSha256, r.plaintext))
        assertTrue(spy.secrets.any { it.first.startsWith("ML-KEM ssK") }, "the spy saw the encapsulation")
        assertTrue(spy.secrets.any { it.first == "X25519 output" }, "the spy saw ssX")
        assertTrue(spy.secrets.any { it.first == "AEAD key (seal)" }, "the spy saw the AEAD key")
        assertTrue(spy.secrets.any { it.first == "HKDF ikm" }, "the spy saw ikm")
        assertEquals(emptyList(), spy.unwiped(), "every secret of the seal is wiped once it returns")
    }

    @Test
    fun anOpenWipesWhatItDerived() {
        val r = f.row("recovery-copy", "typical")
        val rc = f.recipientOf(r)
        val spy = H.Spy(crypto)
        assertIs<HOpen.Opened>(H.open(spy, r.purpose, rc.skX, rc.pkX, rc.dk, rc.ek, r.blob.copyOf()))
        assertTrue(spy.secrets.any { it.first == "ML-KEM ssK (decaps)" } && spy.secrets.any { it.first == "X25519 output" })
        assertEquals(emptyList(), spy.unwiped(), "ssK, ssX, ikm and the key are wiped once the open returns")
    }
}
