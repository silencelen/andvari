package io.silencelen.andvari.core.ios

import io.silencelen.andvari.core.client.session.KeyWrapOpen
import io.silencelen.andvari.core.client.session.KeyWrapPrepare
import io.silencelen.andvari.core.client.session.quickUnlockAad
import io.silencelen.andvari.core.crypto.CryptoProvider
import io.silencelen.andvari.core.crypto.createCryptoProvider
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * [FaceIdKeyWrap] when a call of the Secure Enclave or the prompt throws, waits, or answers that the Keychain is not
 * there now, and when a tag is not the new path's: each case is an attack, and shows in the same bed that what it
 * refuses could have happened.
 */
class FaceIdKeyWrapFailureTest {
    private val crypto = createCryptoProvider()
    private val origin = "https://vault.example"
    private val user = "123e4567-e89b-42d3-a456-426614174000"
    private val aad = quickUnlockAad(origin, user)!!
    private val slot = "andvari.ovh." + "0123456789abcdef".repeat(2) + ".qk"
    private val oldAppTag = "io.silencelen.andvari.quickunlock.vault.example.user-1"
    private val secret = ByteArray(32) { (it * 5 + 1).toByte() }

    /** A digest that can be made to throw: an open that fails after the enclave handed its plaintext back. */
    private class ThrowingDigest(private val real: CryptoProvider) : CryptoProvider by real {
        var fail = false

        override fun sha256(data: ByteArray): ByteArray {
            if (fail) throw IllegalStateException("the digest threw")
            return real.sha256(data)
        }
    }

    private class Bed(val enclave: ScriptedEnclave, val wrap: FaceIdKeyWrap)

    private fun bed(c: CryptoProvider = crypto): Bed {
        val enclave = ScriptedEnclave(StandInEnclave(crypto))
        return Bed(enclave, FaceIdKeyWrap(enclave, c, { true }, ::standInWords))
    }

    private suspend fun Bed.seal(s: String = slot): ByteArray =
        assertNotNull(assertIs<KeyWrapPrepare.Prepared>(wrap.prepare(s, aad)).sealer.seal(secret.copyOf()))

    private fun frameOf(s: ByteArray): ByteArray = byteArrayOf(FaceIdFrame.VERSION) + crypto.sha256(aad) + s

    /** A consent prompt that throws leaves no key for the slot. In the same bed, a consent given leaves one. */
    @Test fun aConsentThatThrowsLeavesNoKey() = runBlocking<Unit> {
        val b = bed()
        b.enclave.consentThrows = IllegalStateException("the prompt threw")
        assertFailsWith<IllegalStateException> { b.wrap.prepare(slot, aad) }
        assertEquals(listOf(slot), b.enclave.made, "a key was made before the prompt")
        assertFalse(b.enclave.inner.hasKey(slot), "and none is left")
        b.enclave.consentThrows = null
        assertIs<KeyWrapPrepare.Prepared>(b.wrap.prepare(slot, aad))
        assertTrue(b.enclave.inner.hasKey(slot), "a consent given leaves the key")
    }

    /**
     * A preparation cancelled while its consent prompt is up leaves no key; while the prompt is up, the key is there. In
     * the same bed, a prompt that is up and then consented leaves the key.
     */
    @Test fun aPreparationCancelledWhileItsPromptIsUpLeavesNoKey() = runBlocking<Unit> {
        val b = bed()
        b.enclave.holdConsents = 1
        var answer: KeyWrapPrepare? = null
        val job = launch(start = CoroutineStart.UNDISPATCHED) { answer = b.wrap.prepare(slot, aad) }
        assertEquals(1, b.enclave.held.size, "the prompt is up")
        assertTrue(b.enclave.inner.hasKey(slot), "while the prompt is up the key is there")
        job.cancel()
        job.join()
        assertTrue(job.isCancelled)
        assertNull(answer)
        assertFalse(b.enclave.inner.hasKey(slot), "a cancelled preparation leaves no key")
        assertEquals(0, b.enclave.inner.keyCount)

        b.enclave.holdConsents = 1
        val given = launch(start = CoroutineStart.UNDISPATCHED) { answer = b.wrap.prepare(slot, aad) }
        b.enclave.held.last().complete(Consent.Given)
        given.join()
        assertIs<KeyWrapPrepare.Prepared>(answer)
        assertTrue(b.enclave.inner.hasKey(slot), "a prompt consented after a wait leaves the key")
    }

    /** A key maker that throws after it made the key leaves no key, and no prompt is shown. In the same bed, one that works leaves it. */
    @Test fun aKeyMakerThatThrowsLeavesNoKey() = runBlocking<Unit> {
        val b = bed()
        b.enclave.makeThrows = true
        assertFailsWith<IllegalStateException> { b.wrap.prepare(slot, aad) }
        assertEquals(listOf(slot), b.enclave.made, "the key was made before the throw")
        assertFalse(b.enclave.inner.hasKey(slot), "and none is left")
        assertEquals(0, b.enclave.prompts, "no prompt was shown")
        b.enclave.makeThrows = false
        assertIs<KeyWrapPrepare.Prepared>(b.wrap.prepare(slot, aad))
        assertTrue(b.enclave.inner.hasKey(slot))
    }

    /**
     * A tag outside the rule (the app of today's, and a malformed one) is never made, opened, prompted for or destroyed
     * through the wrap, although a key is under it and a frame sealed under that key would open. In the same bed, the
     * new path's slot is made and opened.
     */
    @Test fun aTagOutsideTheRuleIsNeverMadeOpenedOrPromptedFor() = runBlocking<Unit> {
        val b = bed()
        for (stranger in listOf(oldAppTag, "andvari.ovh.notours")) {
            b.enclave.inner.plant(stranger)
            val generation = b.enclave.inner.generation(stranger)
            val sealed = b.enclave.inner.sealFor(stranger, frameOf(secret))
            assertEquals(KeyWrapPrepare.Failed, b.wrap.prepare(stranger, aad), stranger)
            assertEquals(generation, b.enclave.inner.generation(stranger), "$stranger's key is not replaced")
            assertEquals(KeyWrapOpen.Invalidated, b.wrap.open(stranger, sealed, aad), stranger)
            assertEquals(KeyWrapOpen.Invalidated, b.wrap.openToConfirm(stranger, sealed, aad, "a new phone"), stranger)
            assertEquals(KeyWrapOpen.Invalidated, b.wrap.openToConfirm(stranger, sealed, aad, null), stranger)
            b.wrap.destroy(stranger)
            assertTrue(b.enclave.inner.hasKey(stranger), "$stranger stays")
        }
        assertTrue(b.enclave.made.isEmpty(), "no stranger tag was made")
        assertTrue(b.enclave.decrypted.isEmpty(), "no stranger tag was opened")
        assertTrue(b.enclave.asked.isEmpty(), "no stranger tag was asked to go")
        assertEquals(0, b.enclave.prompts, "no prompt was shown for one")
        val sealed = b.seal()
        assertContentEquals(secret, assertIs<KeyWrapOpen.Opened>(b.wrap.open(slot, sealed, aad)).secret, "the new path's slot is made and opened")
    }

    /**
     * A Keychain that does not answer with the key now is Refused for an unlock and for a confirmation, and nothing is
     * deleted for it; afterwards the same record opens.
     */
    @Test fun anUnavailableKeychainIsRefusedKeepsTheKeyAndOpensAfterwards() = runBlocking<Unit> {
        val b = bed()
        val sealed = b.seal()
        b.enclave.nextAnswer = EnclaveDecrypt.Unavailable
        assertEquals(KeyWrapOpen.Refused, b.wrap.open(slot, sealed, aad))
        b.enclave.nextAnswer = EnclaveDecrypt.Unavailable
        assertEquals(KeyWrapOpen.Refused, b.wrap.openToConfirm(slot, sealed, aad, null))
        b.enclave.nextAnswer = EnclaveDecrypt.Unavailable
        assertEquals(KeyWrapOpen.Refused, b.wrap.openToConfirm(slot, sealed, aad, "a new phone"))
        assertTrue(b.enclave.asked.isEmpty(), "nothing deleted")
        assertTrue(b.enclave.inner.hasKey(slot))
        assertContentEquals(secret, assertIs<KeyWrapOpen.Opened>(b.wrap.open(slot, sealed, aad)).secret, "it opens afterwards")
    }

    /** A seal whose key went after the consent answers null, and the frame the enclave was handed is zero; the lent secret is untouched. */
    @Test fun aSealWhoseKeyWentZeroesItsFrame() = runBlocking<Unit> {
        val b = bed()
        val sealer = assertIs<KeyWrapPrepare.Prepared>(b.wrap.prepare(slot, aad)).sealer
        b.enclave.inner.deleteKey(slot)
        val lent = secret.copyOf()
        assertNull(sealer.seal(lent), "no key: no seal")
        assertContentEquals(secret, lent, "the lent secret is untouched")
        val frame = b.enclave.inner.encryptedFrom.single()
        assertEquals(FaceIdFrame.SIZE, frame.size, "the enclave was handed a frame")
        assertTrue(frame.all { it == 0.toByte() }, "the frame is zero after a seal that found no key")
    }

    /** A seal whose encryption throws: the throw comes through, the frame the enclave was handed is zero, and the lent secret is untouched. */
    @Test fun aSealWhoseEncryptionThrowsZeroesItsFrame() = runBlocking<Unit> {
        val b = bed()
        val sealer = assertIs<KeyWrapPrepare.Prepared>(b.wrap.prepare(slot, aad)).sealer
        b.enclave.encryptThrows = true
        val lent = secret.copyOf()
        assertFailsWith<IllegalStateException> { sealer.seal(lent) }
        val saw = assertNotNull(b.enclave.encryptSaw)
        assertEquals(FaceIdFrame.SIZE, saw.size, "the enclave was handed a frame")
        assertTrue(saw.all { it == 0.toByte() }, "the frame is zero after a seal that threw")
        assertContentEquals(secret, lent, "the lent secret is untouched")
    }

    /** An open that throws after the enclave handed its plaintext back (here the digest throws) still zeroes that plaintext; afterwards it opens. */
    @Test fun anOpenThatThrowsAfterTheDecryptionZeroesThePlaintext() = runBlocking<Unit> {
        val digest = ThrowingDigest(crypto)
        val b = bed(digest)
        val sealed = b.seal()
        digest.fail = true
        assertFailsWith<IllegalStateException> { b.wrap.open(slot, sealed, aad) }
        val handed = b.enclave.inner.handedBack.single()
        assertEquals(FaceIdFrame.SIZE, handed.size, "the enclave handed back a whole frame")
        assertTrue(handed.all { it == 0.toByte() }, "the plaintext is zero although the open threw")
        digest.fail = false
        assertContentEquals(secret, assertIs<KeyWrapOpen.Opened>(b.wrap.open(slot, sealed, aad)).secret)
    }

    /**
     * The app of today's bare 32-byte key whose first byte equals the frame's version: only the frame's length refuses
     * it, so the length is checked on its own and before any digest is read. In the same bed, a frame opens.
     */
    @Test fun aBareKeyThatStartsWithTheVersionIsRefusedByItsLength() = runBlocking<Unit> {
        val b = bed()
        assertTrue(b.enclave.inner.makeKey(slot))
        val bare = secret.copyOf().also { it[0] = FaceIdFrame.VERSION }
        assertEquals(KeyWrapOpen.Invalidated, b.wrap.open(slot, b.enclave.inner.sealFor(slot, bare), aad))
        assertTrue(b.enclave.inner.handedBack.single().all { it == 0.toByte() }, "what it handed back is zero")
        assertIs<KeyWrapOpen.Opened>(b.wrap.open(slot, b.enclave.inner.sealFor(slot, frameOf(secret)), aad), "a frame under the same key opens")
    }
}
