package io.silencelen.andvari.core.crypto

import io.silencelen.andvari.core.crypto.HybridSealTestSeam as H
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue

/**
 * The reader of the hybrid purposes (spec 01 §6.7, §6.8 "Open"): the id first, before any key is used; `0x01` is
 * `old_seal` and is never opened; any other id, an empty blob and a seal written without the id are
 * `needs_newer_andvari` and never retried; every failure after the id is the ONE verdict `unopenable`, the same for a
 * damaged `ct` and a damaged tag, and never an exception. Hostile blobs are built here from the vector rows and the
 * product's primitives, so this class does not depend on the open rows of the file.
 *
 * These cases pin the seal's required behaviour; change one only with a written security review.
 */
class HybridSealRefusalTest {
    private val crypto = createCryptoProvider()
    private val f = HybridSealFile()

    private fun open(over: CryptoProvider, purpose: String, rc: HRecipient, blob: ByteArray): HOpen =
        H.open(over, purpose, rc.skX, rc.pkX, rc.dk, rc.ek, blob)

    private fun refused(got: HOpen, what: String): HOpen.Refused = assertIs<HOpen.Refused>(got, "$what: refused, not opened")

    /** Opens [blob] for [purpose] through a spy; asserts the verdict, that [blob] was kept as found, and gives the spy. */
    private fun refusedAs(verdict: HVerdict, purpose: String, rc: HRecipient, blob: ByteArray, what: String): Pair<HOpen.Refused, H.Spy> {
        val spy = H.Spy(crypto)
        val kept = blob.copyOf()
        val r = refused(open(spy, purpose, rc, blob), what)
        assertEquals(verdict, r.verdict, what)
        assertContentEquals(kept, blob, "$what: the blob is kept as found, never rewritten")
        assertEquals(0, spy.sealOpens, "$what: never opened as crypto_box_seal")
        return r to spy
    }

    /** No key was used: no ML-KEM engine call, no X25519, no AEAD. */
    private fun noKeyUsed(spy: H.Spy, what: String) {
        assertEquals(0, spy.engineCalls(), "$what: no ML-KEM engine call")
        assertEquals(0, spy.x25519Calls, "$what: no X25519")
        assertEquals(0, spy.aeadDecrypts, "$what: no AEAD")
    }

    private val typical get() = HybridSpec.PURPOSES.map { f.row(it, "typical") }

    // ------------------------------------------------------------------ the id byte

    @Test
    fun id01ForEveryHybridPurposeIsOldSealAndIsNeverOpened() {
        for (r in typical) {
            val rc = f.recipientOf(r)
            // (a) The right hybrid blob renamed 0x01.
            val (a, spyA) = refusedAs(HVerdict.OLD_SEAL, r.purpose, rc, r.blob.withByte(0, 0x01), "${r.name} renamed 0x01")
            noKeyUsed(spyA, "${r.name} renamed 0x01")
            // (b) A genuine 0x01 blob, crypto_box_seal of the same plaintext to the same X25519 key, which the old reader opens.
            val genuine = Sealed.seal(crypto, rc.pkX, r.plaintext)
            assertEquals(HybridSpec.OLD_ID, genuine[0].toInt())
            assertContentEquals(r.plaintext, Sealed.open(crypto, rc.pkX, rc.skX, genuine), "control: the 0x01 blob is a good one")
            val (b, spyB) = refusedAs(HVerdict.OLD_SEAL, r.purpose, rc, genuine, "${r.name} genuine 0x01")
            noKeyUsed(spyB, "${r.name} genuine 0x01")
            assertEquals(a.refusalType, b.refusalType)
        }
    }

    @Test
    fun everyOtherIdIsNeedsNewerAndIsNeverRetriedAsAnotherId() {
        val r = f.row("grant", "typical")
        val rc = f.recipientOf(r)
        for (id in listOf(0x00, 0x03, 0x04, 0x10, 0x20, 0x7f, 0x80, 0x81, 0xfe, 0xff)) {
            // The rest of the blob is a good 0x02 seal: a reader that ignored or retried the id would open it.
            val (ref, spy) = refusedAs(HVerdict.NEEDS_NEWER_ANDVARI, r.purpose, rc, r.blob.withByte(0, id), "id 0x${id.toString(16)}")
            noKeyUsed(spy, "id 0x${id.toString(16)}")
            assertEquals(id, ref.id, "the refusal names the id it read")
        }
    }

    @Test
    fun anEmptyBlobIsNeedsNewer() {
        for (p in HybridSpec.PURPOSES) {
            val rc = f.recipientOf(f.row(p, "typical"))
            val (ref, spy) = refusedAs(HVerdict.NEEDS_NEWER_ANDVARI, p, rc, ByteArray(0), "empty blob for $p")
            noKeyUsed(spy, "empty blob for $p")
            assertEquals(null, ref.id, "an empty blob names no id")
        }
    }

    /**
     * A seal written without the id is `eph ‖ ct ‖ aead`. The reader does not guess: its first byte (eph's first) is
     * read as the id. Fresh seals are drawn until eph's first byte is not 0x01 or 0x02, so the verdict is
     * needs_newer_andvari; a 0x01 first byte is old_seal and a 0x02 first byte is unopenable, never the plaintext.
     */
    @Test
    fun aSealWithoutItsIdIsNeedsNewerOrOldSealOrUnopenableNeverOpened() {
        val r = f.row("device-link-outer", "typical")
        val rc = f.recipientOf(r)
        var tested = 0
        repeat(64) {
            val fresh = assertIs<HSeal.Blob>(H.seal(crypto, r.purpose, rc.pkX, rc.ek, rc.ekSha256, r.plaintext)).blob
            val idless = fresh.copyOfRange(1, fresh.size)
            val expected = when (idless[0].toInt() and 0xff) {
                0x01 -> HVerdict.OLD_SEAL
                0x02 -> HVerdict.UNOPENABLE
                else -> HVerdict.NEEDS_NEWER_ANDVARI
            }
            val (_, spy) = refusedAs(expected, r.purpose, rc, idless, "a seal without its id (first byte ${idless[0]})")
            if (expected != HVerdict.UNOPENABLE) noKeyUsed(spy, "a seal without its id")
            if (expected == HVerdict.NEEDS_NEWER_ANDVARI) tested++
        }
        assertTrue(tested > 0, "at least one id-less seal read as an unknown id")
        // A bare crypto_box_seal (the form before the id) is never opened as one.
        repeat(16) {
            val bare = crypto.sealTo(rc.pkX, r.plaintext)
            val got = open(crypto, r.purpose, rc, bare)
            assertIs<HOpen.Refused>(got, "a bare crypto_box_seal is never opened")
        }
    }

    // ------------------------------------------------------------------ after the id: one verdict

    /** Every refusal after the id, collected so [afterTheIdItIsOneVerdict] can prove they are one and the same. */
    private val afterTheId = ArrayList<Pair<String, HOpen.Refused>>()

    private fun unopenable(purpose: String, rc: HRecipient, blob: ByteArray, what: String): H.Spy {
        val (ref, spy) = refusedAs(HVerdict.UNOPENABLE, purpose, rc, blob, what)
        afterTheId += what to ref
        return spy
    }

    @Test
    fun aFlippedBitInEphCtOrTheAeadIsUnopenable() {
        for (r in f.seals) {
            val rc = f.recipientOf(r)
            val b = r.blob
            unopenable(r.purpose, rc, b.flipBit(HybridSpec.AT_EPH), "${r.name}: eph's first byte")
            unopenable(r.purpose, rc, b.flipBit(HybridSpec.AT_CT - 1, 7), "${r.name}: eph's last byte")
            unopenable(r.purpose, rc, b.flipBit(HybridSpec.AT_CT), "${r.name}: ct's first byte")
            unopenable(r.purpose, rc, b.flipBit(HybridSpec.AT_AEAD - 1, 7), "${r.name}: ct's last byte")
            if (r.plaintext.isNotEmpty()) unopenable(r.purpose, rc, b.flipBit(HybridSpec.AT_AEAD), "${r.name}: the AEAD body")
            unopenable(r.purpose, rc, b.flipBit(b.size - HybridSpec.TAG_BYTES), "${r.name}: the tag's first byte")
            unopenable(r.purpose, rc, b.flipBit(b.size - 1, 7), "${r.name}: the tag's last byte")
        }
        afterTheIdItIsOneVerdict()
    }

    /** ML-KEM's implicit rejection gives a wrong secret, never an error: the open goes on and ends at the AEAD. */
    @Test
    fun implicitRejectionOfAWrongCtEndsInTheAeadRefusalNotAnException() {
        val r = f.row("grant", "typical")
        val rc = f.recipientOf(r)
        val foreign = f.seals.first { it.name != r.name }.ct
        for ((what, blob) in listOf(
            "ct with a flipped bit" to r.blob.flipBit(HybridSpec.AT_CT + 500, 3),
            "a foreign ct" to HybridSpec.blob(r.eph, foreign, r.aead),
            "an all-zero ct" to HybridSpec.blob(r.eph, ByteArray(HybridSpec.CT_BYTES), r.aead),
        )) {
            val spy = unopenable(r.purpose, rc, blob, what)
            assertEquals(1, spy.engineDecaps, "$what: decapsulated once, no error")
            assertEquals(1, spy.aeadDecrypts, "$what: the refusal is the AEAD's")
            assertEquals(emptyList(), spy.unwiped(), "$what: a refused open wipes too")
        }
        val tag = unopenable(r.purpose, rc, r.blob.flipBit(r.blob.size - 1), "a damaged tag")
        assertEquals(1, tag.aeadDecrypts)
        afterTheIdItIsOneVerdict()
    }

    @Test
    fun theRightBlobOpenedUnderAnotherPurposeIsUnopenable() {
        for (r in typical) {
            val rc = f.recipientOf(r)
            for (other in HybridSpec.PURPOSES - r.purpose) unopenable(other, rc, r.blob, "${r.name} opened as $other")
        }
        afterTheIdItIsOneVerdict()
    }

    /**
     * The associated data is `0x02 ‖ ASCII(purpose)` and the info names the purpose: a blob whose AEAD was made under any
     * other AD, or whose key came from another purpose's info, fails the tag itself.
     */
    @Test
    fun aChangedAssociatedDataOrInfoIsUnopenable() {
        for (r in typical) {
            val rc = f.recipientOf(r)
            // Control: the right AD rebuilds the row's AEAD exactly, so the builder below makes real blobs.
            assertContentEquals(r.aead, crypto.aeadEncrypt(r.key, r.nonce, r.plaintext, HybridSpec.ad(r.purpose)))
            fun withAd(ad: ByteArray) = HybridSpec.blob(r.eph, r.ct, crypto.aeadEncrypt(r.key, r.nonce, r.plaintext, ad))
            unopenable(r.purpose, rc, withAd(HybridSpec.ad(r.purpose, id = 0x01)), "${r.name}: AD id 0x01")
            unopenable(r.purpose, rc, withAd(HybridSpec.ascii(r.purpose)), "${r.name}: AD without the id")
            unopenable(r.purpose, rc, withAd(ByteArray(0)), "${r.name}: empty AD")
            unopenable(r.purpose, rc, withAd(HybridSpec.ad(r.purpose) + byteArrayOf(0)), "${r.name}: AD with a trailing zero")
            for (other in HybridSpec.PURPOSES - r.purpose) {
                unopenable(r.purpose, rc, withAd(HybridSpec.ad(other)), "${r.name}: AD of $other")
                // The key and nonce from the other purpose's info, with this purpose's AD.
                val info = HybridSpec.info(crypto, r.ct, r.eph, rc.ek, rc.pkX, other)
                val okm = Hkdf.sha256(crypto, r.ikm, ByteArray(0), info, HybridSpec.OKM_BYTES)
                val aead = crypto.aeadEncrypt(okm.copyOfRange(0, 32), okm.copyOfRange(32, 56), r.plaintext, HybridSpec.ad(r.purpose))
                unopenable(r.purpose, rc, HybridSpec.blob(r.eph, r.ct, aead), "${r.name}: info of $other")
            }
        }
        afterTheIdItIsOneVerdict()
    }

    /** Both secrets are needed: the wrong X25519 key alone, or the wrong ML-KEM key alone, does not open. */
    @Test
    fun anotherRecipientOrEitherHalfOfAnotherRecipientIsUnopenable() {
        for (r in typical) {
            val rc = f.recipientOf(r)
            val o = f.other(r)
            fun keys(skX: ByteArray, pkX: ByteArray, dk: ByteArray, ek: ByteArray, what: String) {
                val spy = H.Spy(crypto)
                val got = refused(H.open(spy, r.purpose, skX, pkX, dk, ek, r.blob.copyOf()), what)
                assertEquals(HVerdict.UNOPENABLE, got.verdict, what)
                afterTheId += what to got
            }
            keys(o.skX, o.pkX, o.dk, o.ek, "${r.name}: another recipient")
            keys(o.skX, rc.pkX, rc.dk, rc.ek, "${r.name}: another X25519 secret, the right pkX and ML-KEM keys")
            keys(rc.skX, rc.pkX, o.dk, rc.ek, "${r.name}: another dk, the right ek and X25519 keys")
        }
        afterTheIdItIsOneVerdict()
    }

    /** An eph of small order gives an all-zero ssX: unopenable, before the AEAD, whatever the library does with it. */
    @Test
    fun anEphOfSmallOrderIsUnopenableBeforeTheAead() {
        val points = smallOrderPoints()
        assertEquals(7, points.size)
        for (r in typical) {
            val rc = f.recipientOf(r)
            for (p in points) {
                val spy = unopenable(r.purpose, rc, HybridSpec.blob(p, r.ct, r.aead), "${r.name}: eph ${Bytes.toHexLower(p).take(8)}..")
                assertEquals(0, spy.aeadDecrypts, "an all-zero ssX stops the open before the AEAD")
            }
        }
        afterTheIdItIsOneVerdict()
    }

    @Test
    fun aBlobTruncatedOrExtendedOrBelowTheMinimumIsUnopenable() {
        for (r in f.seals) {
            val rc = f.recipientOf(r)
            unopenable(r.purpose, rc, r.blob.copyOf(r.blob.size - 1), "${r.name}: one byte short")
            unopenable(r.purpose, rc, r.blob + byteArrayOf(0), "${r.name}: one zero byte more")
            unopenable(r.purpose, rc, r.blob + r.blob.copyOfRange(r.blob.size - 1, r.blob.size), "${r.name}: its last byte twice")
        }
        val r = f.row("grant", "empty")
        val rc = f.recipientOf(r)
        assertEquals(HybridSpec.OVERHEAD, r.blob.size, "the empty row is exactly the minimum")
        for (len in listOf(1, 2, HybridSpec.AT_CT, HybridSpec.AT_AEAD, HybridSpec.OVERHEAD - 1)) {
            val spy = unopenable(r.purpose, rc, r.blob.copyOf(len), "$len bytes, below the minimum of 1,137")
            assertEquals(0, spy.engineCalls(), "$len bytes: refused before decapsulation (ct is always 1,088 bytes)")
            assertEquals(0, spy.aeadDecrypts)
        }
        afterTheIdItIsOneVerdict()
    }

    /** The reader's dk fails FIPS 203 §7.3 (its stored H(ek)) or its length: refused before any engine call. */
    @Test
    fun aDkFailingItsInputChecksIsRefusedBeforeAnyEngineCall() {
        val r = f.row("recovery-answer", "typical")
        val rc = f.recipientOf(r)
        val hashAt = 1152 + HybridSpec.EK_BYTES // dk = dkPKE (1,152) ‖ ek (1,184) ‖ H(ek) (32) ‖ z (32)
        for ((what, dk) in listOf(
            "dk with its H(ek) changed" to rc.dk.flipBit(hashAt),
            "dk with its last H(ek) byte changed" to rc.dk.flipBit(hashAt + 31, 7),
            "dk with its ek changed" to rc.dk.flipBit(1152 + 10),
            "dk of 2,399 bytes" to rc.dk.copyOf(HybridSpec.DK_BYTES - 1),
            "dk of 2,401 bytes" to rc.dk + byteArrayOf(0),
        )) {
            val spy = H.Spy(crypto)
            val got = refused(H.open(spy, r.purpose, rc.skX, rc.pkX, dk, rc.ek, r.blob.copyOf()), what)
            assertEquals(HVerdict.UNOPENABLE, got.verdict, "$what: after the id, every failure is unopenable")
            assertEquals(0, spy.engineDecaps, "$what: the shared code refused it before the engine")
            assertEquals(0, spy.aeadDecrypts, what)
            afterTheId += what to got
        }
        // The same checks stand before an engine that checks nothing.
        val accepting = H.Spy(crypto).also { it.engine = HAcceptingEngine() }
        assertIs<HOpen.Refused>(H.open(accepting, r.purpose, rc.skX, rc.pkX, rc.dk.flipBit(hashAt), rc.ek, r.blob.copyOf()))
        assertEquals(0, accepting.engineCalls())
        afterTheIdItIsOneVerdict()
    }

    /** An engine that throws is the same one verdict, never its exception. */
    @Test
    fun anEngineFaultOnOpenIsUnopenable() {
        val r = f.row("grant", "largest")
        val rc = f.recipientOf(r)
        val spy = H.Spy(crypto).also { it.engine = HThrowingEngine() }
        val got = refused(H.open(spy, r.purpose, rc.skX, rc.pkX, rc.dk, rc.ek, r.blob.copyOf()), "a throwing engine")
        assertEquals(HVerdict.UNOPENABLE, got.verdict)
        afterTheId += "a throwing engine" to got
        afterTheIdItIsOneVerdict()
    }

    /**
     * Every refusal after the id in one test is the same: one type, one message, so a reader cannot be used to tell which
     * half failed (spec 01 §6.8, "the same outcome for a damaged ct and a damaged tag").
     */
    private fun afterTheIdItIsOneVerdict() {
        assertTrue(afterTheId.isNotEmpty())
        val first = afterTheId.first().second
        for ((what, r) in afterTheId) {
            assertEquals(HVerdict.UNOPENABLE, r.verdict, what)
            assertEquals(first.refusalType, r.refusalType, "$what: the same refusal type as ${afterTheId.first().first}")
            assertEquals(first.message, r.message, "$what: the same message as ${afterTheId.first().first}")
        }
    }
}

/** An engine that accepts anything: the shared checks must stand before it on their own. */
internal class HAcceptingEngine : MlKemEngine {
    override fun keypairFromSeed(seed: ByteArray): KeyPairBytes = KeyPairBytes(ByteArray(HybridSpec.EK_BYTES), ByteArray(HybridSpec.DK_BYTES))
    override fun encaps(ek: ByteArray, m: ByteArray): KemEncapsulation = KemEncapsulation(ByteArray(HybridSpec.CT_BYTES), ByteArray(32) { 1 })
    override fun decaps(dk: ByteArray, ct: ByteArray): ByteArray = ByteArray(32) { 1 }
}

/** An engine whose every call throws something other than a CryptoException. */
internal class HThrowingEngine : MlKemEngine {
    override fun keypairFromSeed(seed: ByteArray): KeyPairBytes = throw IllegalStateException("engine")
    override fun encaps(ek: ByteArray, m: ByteArray): KemEncapsulation = throw IllegalArgumentException("engine")
    override fun decaps(dk: ByteArray, ct: ByteArray): ByteArray = throw IllegalStateException("engine")
}
