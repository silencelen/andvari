package io.silencelen.andvari.core.ios

import io.silencelen.andvari.core.client.session.BiometricOutcome
import io.silencelen.andvari.core.client.session.KeyWrapOpen
import io.silencelen.andvari.core.client.session.KeyWrapPrepare
import io.silencelen.andvari.core.client.session.LocalAuthenticationCodes
import io.silencelen.andvari.core.client.session.quickUnlockAad
import io.silencelen.andvari.core.crypto.createCryptoProvider
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNotSame
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

/**
 * [FaceIdKeyWrap] over a stand-in Secure Enclave that encrypts for real: each case is an attack on the iPhone's
 * quick-unlock key, and shows in the same bed that what it refuses could have happened.
 */
class FaceIdKeyWrapTest {
    private val crypto = createCryptoProvider()
    private val origin = "https://vault.example"
    private val user = "123e4567-e89b-42d3-a456-426614174000"
    private val otherUser = "223e4567-e89b-42d3-a456-426614174000"
    private val aad = quickUnlockAad(origin, user)!!
    private val slot = "andvari.ovh." + "0123456789abcdef".repeat(2) + ".qk"
    private val otherSlot = "andvari.ovh." + "fedcba9876543210".repeat(2) + ".qk"
    private val oldAppTag = "io.silencelen.andvari.quickunlock.vault.example.user-1"
    private val secret = ByteArray(32) { (it * 7 + 3).toByte() }

    private class Bed(val enclave: StandInEnclave, val wrap: FaceIdKeyWrap)

    private fun bed(): Bed {
        val enclave = StandInEnclave(crypto)
        return Bed(enclave, FaceIdKeyWrap(enclave, crypto, { true }, ::standInWords))
    }

    /** Enrol [s] as the keeper does: prepare (the consent), then seal the lent secret. */
    private suspend fun Bed.seal(s: String = slot, a: ByteArray = aad, what: ByteArray = secret): ByteArray {
        val prepared = assertIs<KeyWrapPrepare.Prepared>(wrap.prepare(s, a))
        return assertNotNull(prepared.sealer.seal(what))
    }

    private fun frameOf(a: ByteArray, s: ByteArray): ByteArray = byteArrayOf(FaceIdFrame.VERSION) + crypto.sha256(a) + s

    /** (K1) A record bound to one origin and account, opened for another origin or another account, opens nothing. */
    @Test fun anotherOriginOrAccountOpensNothingAndTheRightOneOpens() = runBlocking<Unit> {
        val b = bed()
        val sealed = b.seal()
        assertEquals(KeyWrapOpen.Invalidated, b.wrap.open(slot, sealed, quickUnlockAad("https://other.example", user)!!))
        assertEquals(KeyWrapOpen.Invalidated, b.wrap.open(slot, sealed, quickUnlockAad(origin, otherUser)!!))
        val opened = assertIs<KeyWrapOpen.Opened>(b.wrap.open(slot, sealed, aad), "the right associated data opens")
        assertContentEquals(secret, opened.secret)
    }

    /** (K2) The app of today's record (the bare 32-byte key under the same algorithm, no frame) is never taken for a key. */
    @Test fun theOldAppsBareKeyIsNeverOpenedAsAKey() = runBlocking<Unit> {
        val b = bed()
        assertTrue(b.enclave.makeKey(slot))
        val bare = b.enclave.sealFor(slot, secret.copyOf())
        assertEquals(KeyWrapOpen.Invalidated, b.wrap.open(slot, bare, aad))
        val framed = b.enclave.sealFor(slot, frameOf(aad, secret))
        assertContentEquals(secret, assertIs<KeyWrapOpen.Opened>(b.wrap.open(slot, framed, aad)).secret, "a frame under the same key opens")
    }

    /** (K3) A tampered frame: another version, a flipped digest, one byte short or long, or empty, opens nothing. */
    @Test fun aTamperedFrameOpensNothing() = runBlocking<Unit> {
        val b = bed()
        assertTrue(b.enclave.makeKey(slot))
        val good = frameOf(aad, secret)
        val tampered = mapOf(
            "another version" to good.copyOf().also { it[0] = 2 },
            "version zero" to good.copyOf().also { it[0] = 0 },
            "a flipped digest" to good.copyOf().also { it[5] = (it[5].toInt() xor 1).toByte() },
            "one byte short" to good.copyOf(good.size - 1),
            "one byte long" to good + byteArrayOf(0),
            "empty" to ByteArray(0),
            "the digest only" to good.copyOf(33),
        )
        for ((what, frame) in tampered) {
            assertEquals(KeyWrapOpen.Invalidated, b.wrap.open(slot, b.enclave.sealFor(slot, frame), aad), what)
        }
        assertContentEquals(secret, assertIs<KeyWrapOpen.Opened>(b.wrap.open(slot, b.enclave.sealFor(slot, good), aad)).secret, "the untampered frame opens")
    }

    /** (K4) The sealed bytes of another slot, presented under this slot's key, open nothing. */
    @Test fun anotherSlotsSealedBytesOpenNothing() = runBlocking<Unit> {
        val b = bed()
        b.seal(slot)
        val others = b.seal(otherSlot)
        assertEquals(KeyWrapOpen.Invalidated, b.wrap.open(slot, others, aad))
        assertIs<KeyWrapOpen.Opened>(b.wrap.open(otherSlot, others, aad), "under its own slot it opens")
    }

    /** (K5) A consent cancelled, failed or locked out, or a key that could not be made, leaves no key for the slot. */
    @Test fun aRefusedConsentLeavesNoKeyAndAGivenOneLeavesOne() = runBlocking<Unit> {
        val b = bed()
        b.enclave.nextConsent = -2L // userCancel
        assertEquals(KeyWrapPrepare.Cancelled, b.wrap.prepare(slot, aad))
        assertFalse(b.enclave.hasKey(slot), "a cancel leaves no key")
        b.enclave.nextConsent = -3L // userFallback
        assertEquals(KeyWrapPrepare.Cancelled, b.wrap.prepare(slot, aad))
        assertFalse(b.enclave.hasKey(slot))
        for (code in listOf(-1L, -8L, -7L, -6L, -10L)) {
            b.enclave.nextConsent = code
            assertEquals(KeyWrapPrepare.Failed, b.wrap.prepare(slot, aad), "code $code")
            assertFalse(b.enclave.hasKey(slot), "code $code leaves no key")
        }
        b.enclave.makeFails = true
        val prompts = b.enclave.prompts
        assertEquals(KeyWrapPrepare.Failed, b.wrap.prepare(slot, aad))
        assertEquals(prompts, b.enclave.prompts, "no consent is asked over no key")
        assertFalse(b.enclave.hasKey(slot))
        assertIs<KeyWrapPrepare.Prepared>(b.wrap.prepare(slot, aad))
        assertTrue(b.enclave.hasKey(slot), "a consent given leaves the key")
        assertEquals(1, b.enclave.keyCount)
    }

    /** (K6) A second prepare for the slot makes its key anew: what was sealed under the earlier key no longer opens. */
    @Test fun aSecondPrepareReplacesTheKey() = runBlocking<Unit> {
        val b = bed()
        val first = b.seal()
        assertIs<KeyWrapOpen.Opened>(b.wrap.open(slot, first, aad), "before: it opens")
        val generation = b.enclave.generation(slot)
        val second = b.seal()
        assertNotEquals(generation, b.enclave.generation(slot))
        assertEquals(1, b.enclave.keyCount)
        assertEquals(KeyWrapOpen.Invalidated, b.wrap.open(slot, first, aad))
        assertIs<KeyWrapOpen.Opened>(b.wrap.open(slot, second, aad))
    }

    /**
     * (K7) The lent secret is the guard's own buffer: the sealer neither zeroes it nor hands it to the enclave as is (the
     * enclave is given a frame, zero once the seal returns). It seals once, then answers null, and after a discard too.
     */
    @Test fun theSealerSealsOnceKeepsNothingAndNeverZeroesTheLentSecret() = runBlocking<Unit> {
        val b = bed()
        val sealer = assertIs<KeyWrapPrepare.Prepared>(b.wrap.prepare(slot, aad)).sealer
        val lent = secret.copyOf()
        val sealed = assertNotNull(sealer.seal(lent))
        assertContentEquals(secret, lent, "the lent secret is neither zeroed nor changed")
        val given = b.enclave.encryptedFrom.single()
        assertNotSame(lent, given, "the enclave is never handed the lent buffer itself")
        assertTrue(given.all { it == 0.toByte() }, "the frame the enclave read is zero after the seal")
        assertNull(sealer.seal(lent), "a second seal")
        assertEquals(1, b.enclave.encryptedFrom.size)
        assertIs<KeyWrapOpen.Opened>(b.wrap.open(slot, sealed, aad))

        val discarded = assertIs<KeyWrapPrepare.Prepared>(b.wrap.prepare(otherSlot, aad)).sealer
        discarded.discard()
        discarded.discard()
        assertNull(discarded.seal(lent), "after a discard")
        assertEquals(1, b.enclave.encryptedFrom.size, "nothing reached the enclave")
        assertNull(assertIs<KeyWrapPrepare.Prepared>(b.wrap.prepare(otherSlot, aad)).sealer.seal(ByteArray(31)), "only the 32-byte key is sealed")
    }

    /** (K8) After an open, every plaintext buffer the enclave handed back is zero; the secret returned is another array. */
    @Test fun everyPlaintextBufferIsZeroAndTheSecretIsAnotherArray() = runBlocking<Unit> {
        val b = bed()
        val sealed = b.seal()
        val opened = assertIs<KeyWrapOpen.Opened>(b.wrap.open(slot, sealed, aad))
        assertContentEquals(secret, opened.secret)
        val handed = b.enclave.handedBack.single()
        assertNotSame(handed, opened.secret)
        assertTrue(handed.all { it == 0.toByte() }, "the enclave's plaintext is zero")
        assertEquals(KeyWrapOpen.Invalidated, b.wrap.open(slot, sealed, quickUnlockAad(origin, otherUser)!!))
        assertTrue(b.enclave.handedBack.all { buf -> buf.all { it == 0.toByte() } }, "and after a refused open too")
        assertEquals(2, b.enclave.handedBack.size)
    }

    /**
     * (K9) Each answer of the prompt maps as the contract says (cancelled to Cancelled, a lockout and a device error to
     * Refused, an invalidated set to Invalidated), and none of them destroys the key; no key, or a key outside the
     * Secure Enclave, is Invalidated.
     */
    @Test fun eachPromptAnswerMapsAsTheContractSaysAndALockoutKeepsTheKey() = runBlocking<Unit> {
        val b = bed()
        val sealed = b.seal()
        val codes = listOf(-1L, -2L, -3L, -4L, -5L, -6L, -7L, -8L, -9L, -10L, -11L, -1000L, -1004L, 7L)
        for (code in codes) {
            val expected = when (LocalAuthenticationCodes.outcome(code)) {
                BiometricOutcome.CANCELLED -> KeyWrapOpen.Cancelled
                BiometricOutcome.LOCKED_OUT, BiometricOutcome.DEVICE_ERROR -> KeyWrapOpen.Refused
                BiometricOutcome.INVALIDATED -> KeyWrapOpen.Invalidated
            }
            b.enclave.nextDecrypt = code
            assertEquals(expected, b.wrap.open(slot, sealed, aad), "code $code")
            b.enclave.nextDecrypt = code
            assertEquals(expected, b.wrap.openToConfirm(slot, sealed, aad, "a new phone"), "code $code, confirming")
            assertEquals(1, b.enclave.keyCount, "code $code keeps the key")
            assertTrue(b.enclave.deleted.isEmpty(), "code $code deletes nothing")
        }
        assertEquals(KeyWrapOpen.Cancelled, run { b.enclave.nextDecrypt = -2L; b.wrap.open(slot, sealed, aad) })
        assertEquals(KeyWrapOpen.Refused, run { b.enclave.nextDecrypt = -8L; b.wrap.open(slot, sealed, aad) })
        assertIs<KeyWrapOpen.Opened>(b.wrap.open(slot, sealed, aad), "after them all, it opens")

        b.enclave.plant(otherSlot, inEnclave = false)
        assertEquals(KeyWrapOpen.Invalidated, b.wrap.open(otherSlot, b.enclave.sealFor(otherSlot, frameOf(aad, secret)), aad), "a key outside the Secure Enclave")
        b.enclave.faceChange()
        assertEquals(KeyWrapOpen.Invalidated, b.wrap.open(slot, sealed, aad), "no key")
    }

    /** Each prompt shows the words its builder gave for it; a blank reason shows no prompt at all. */
    @Test fun eachPromptShowsItsOwnWordsAndABlankReasonShowsNone() = runBlocking<Unit> {
        val b = bed()
        val sealed = b.seal()
        b.wrap.open(slot, sealed, aad)
        b.wrap.openToConfirm(slot, sealed, aad, "a new phone")
        b.wrap.openToConfirm(slot, sealed, aad, null)
        assertEquals(
            listOf(standInWords(FaceIdPrompt.Consent), standInWords(FaceIdPrompt.Unlock), standInWords(FaceIdPrompt.Confirm("a new phone")),
                standInWords(FaceIdPrompt.ConfirmWithoutReason)).map { it.reason to it.fallbackButton },
            b.enclave.promptWords.map { it.reason to it.fallbackButton },
        )

        val enclave = StandInEnclave(crypto)
        val blank = FaceIdKeyWrap(enclave, crypto, { true }) { PromptWords(" ", "") }
        assertEquals(KeyWrapPrepare.Failed, blank.prepare(slot, aad))
        assertFalse(enclave.hasKey(slot), "no key either")
        assertTrue(enclave.makeKey(slot))
        assertEquals(KeyWrapOpen.Refused, blank.open(slot, enclave.sealFor(slot, frameOf(aad, secret)), aad))
        assertEquals(0, enclave.prompts, "no prompt was shown")
        assertTrue(enclave.hasKey(slot))
    }

    /** A reason that is blank once trimmed is asked as a confirmation without one; any other reason goes through as given. */
    @Test fun aBlankReasonIsAskedAsAConfirmationWithoutOne() = runBlocking<Unit> {
        val asked = ArrayList<FaceIdPrompt>()
        val enclave = StandInEnclave(crypto)
        val wrap = FaceIdKeyWrap(enclave, crypto, { true }) { prompt -> asked += prompt; standInWords(prompt) }
        val b = Bed(enclave, wrap)
        val sealed = b.seal()
        asked.clear()
        assertIs<KeyWrapOpen.Opened>(wrap.openToConfirm(slot, sealed, aad, " \t\n "))
        assertIs<KeyWrapOpen.Opened>(wrap.openToConfirm(slot, sealed, aad, ""))
        assertIs<KeyWrapOpen.Opened>(wrap.openToConfirm(slot, sealed, aad, " r1 "))
        assertEquals(3, asked.size)
        assertSame(FaceIdPrompt.ConfirmWithoutReason, asked[0])
        assertSame(FaceIdPrompt.ConfirmWithoutReason, asked[1])
        assertEquals(" r1 ", assertIs<FaceIdPrompt.Confirm>(asked[2]).reason)
    }

    /**
     * (K10) Destroying a slot, and the first start's deletion, touch only the new path's tags: the app of today's key,
     * a tag of any other shape and another slot's key stay; in the same bed the new path's keys go.
     */
    @Test fun destroyAndTheFirstStartTouchOnlyTheNewPathsTags() = runBlocking<Unit> {
        val b = bed()
        b.seal(slot)
        b.seal(otherSlot)
        val strangers = listOf(oldAppTag, "andvari.ovh.notours", "andvari.ovh." + "0123456789ABCDEF".repeat(2) + ".qk", "group.com.andvaripass.app")
        strangers.forEach { b.enclave.plant(it) }
        b.wrap.destroy(slot)
        assertFalse(b.enclave.hasKey(slot), "the slot's key goes")
        assertTrue(b.enclave.hasKey(otherSlot), "another slot's key stays")
        b.wrap.destroy(slot)
        strangers.forEach { b.wrap.destroy(it) }
        strangers.forEach { assertTrue(b.enclave.hasKey(it), "$it stays") }
        assertFalse(b.enclave.deleted.any { it in strangers }, "nothing of another tag was asked to go")

        b.seal(slot)
        assertTrue(FaceIdEarlierInstall.deleteKeys(b.enclave))
        assertFalse(b.enclave.hasKey(slot))
        assertFalse(b.enclave.hasKey(otherSlot))
        strangers.forEach { assertTrue(b.enclave.hasKey(it), "$it stays at the first start") }
        assertFalse(b.enclave.deleted.any { it in strangers })
        assertTrue(FaceIdEarlierInstall.deleteKeys(b.enclave), "nothing left: still true")
        b.enclave.listFails = true
        assertFalse(FaceIdEarlierInstall.deleteKeys(b.enclave), "keys that could not be listed are not 'gone'")
    }

    /** (K10) The rule that names the new path's tags matches the keeper's slots and never the app of today's prefix. */
    @Test fun theTagRuleNeverMatchesTheOldApp() {
        assertTrue(FaceIdTags.isNewPath(slot))
        assertTrue(FaceIdTags.isNewPath(otherSlot))
        for (tag in listOf(oldAppTag, "io.silencelen.andvari.quickunlock.", "io.silencelen.andvari.quickunlock.andvari.ovh.${"a".repeat(32)}.qk",
            "andvari.ovh.${"a".repeat(31)}.qk", "andvari.ovh.${"a".repeat(33)}.qk", "andvari.ovh.${"A".repeat(32)}.qk", "andvari.ovh.${"g".repeat(32)}.qk",
            "x" + slot, slot + "x", slot.removeSuffix(".qk"), "", "andvari.ovh..qk")) {
            assertFalse(FaceIdTags.isNewPath(tag), tag)
        }
    }

    /**
     * (K11) The process ends between two steps: a key made and consented, its record never written. The next prepare
     * for the slot replaces it, the first start of a later install deletes it, and a record whose key is gone opens
     * nothing.
     */
    @Test fun aKeyLeftByARestartIsReplacedOrDeletedAndARecordWithoutItsKeyOpensNothing() = runBlocking<Unit> {
        val enclave = StandInEnclave(crypto)
        assertIs<KeyWrapPrepare.Prepared>(FaceIdKeyWrap(enclave, crypto, { true }, ::standInWords).prepare(slot, aad))
        val left = enclave.generation(slot)
        assertNotNull(left, "the key is there, with no record")
        val later = FaceIdKeyWrap(enclave, crypto, { true }, ::standInWords)
        val sealed = assertNotNull(assertIs<KeyWrapPrepare.Prepared>(later.prepare(slot, aad)).sealer.seal(secret))
        assertNotEquals(left, enclave.generation(slot), "replaced")
        assertEquals(1, enclave.keyCount)
        assertIs<KeyWrapOpen.Opened>(later.open(slot, sealed, aad), "its record opens while its key is there")

        assertTrue(FaceIdEarlierInstall.deleteKeys(enclave), "a later install's first start")
        assertEquals(0, enclave.keyCount)
        assertEquals(KeyWrapOpen.Invalidated, FaceIdKeyWrap(enclave, crypto, { true }, ::standInWords).open(slot, sealed, aad), "a record whose key is gone")
        assertSame(null, enclave.generation(slot))
    }
}
