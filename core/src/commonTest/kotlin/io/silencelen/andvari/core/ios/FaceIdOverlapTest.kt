package io.silencelen.andvari.core.ios

import io.silencelen.andvari.core.client.session.KeyWrapOpen
import io.silencelen.andvari.core.client.session.KeyWrapPrepare
import io.silencelen.andvari.core.client.session.quickUnlockAad
import io.silencelen.andvari.core.crypto.createCryptoProvider
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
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
 * Two or more preparations of one slot that overlap (the keeper allows it: a second enrolment may start while the
 * first one's prompt is up): an older preparation's clean-up must never delete the key a newer one made, and the newest
 * one's clean-up must still leave no key. Each case shows in the same bed that the key it keeps could have gone.
 */
class FaceIdOverlapTest {
    private val crypto = createCryptoProvider()
    private val aad = quickUnlockAad("https://vault.example", "123e4567-e89b-42d3-a456-426614174000")!!
    private val slot = "andvari.ovh." + "0123456789abcdef".repeat(2) + ".qk"
    private val otherSlot = "andvari.ovh." + "fedcba9876543210".repeat(2) + ".qk"
    private val secret = ByteArray(32) { (it * 3 + 2).toByte() }

    private class Bed(val enclave: ScriptedEnclave, val wrap: FaceIdKeyWrap)

    private fun bed(): Bed {
        val enclave = ScriptedEnclave(StandInEnclave(crypto))
        return Bed(enclave, FaceIdKeyWrap(enclave, crypto, { true }, ::standInWords))
    }

    /** A preparation whose consent prompt stays up until the case answers [held] or cancels the job. */
    private class Waiting(val job: Job, val answer: () -> KeyWrapPrepare?)

    private fun CoroutineScope.waiting(b: Bed, s: String = slot): Waiting {
        b.enclave.holdConsents = 1
        var answer: KeyWrapPrepare? = null
        val job = launch(start = CoroutineStart.UNDISPATCHED) { answer = b.wrap.prepare(s, aad) }
        assertEquals(0, b.enclave.holdConsents, "its prompt is up")
        return Waiting(job, { answer })
    }

    private suspend fun Bed.sealed(s: String = slot): ByteArray =
        assertNotNull(assertIs<KeyWrapPrepare.Prepared>(wrap.prepare(s, aad)).sealer.seal(secret.copyOf()))

    private suspend fun Bed.opens(s: String, sealed: ByteArray, why: String) =
        assertContentEquals(secret, assertIs<KeyWrapOpen.Opened>(wrap.open(s, sealed, aad), why).secret, why)

    /**
     * The older preparation is cancelled while its prompt is up, after a newer one made the slot's key anew, consented
     * and sealed: the newer record still opens. In the same bed, the older one alone, cancelled, leaves no key.
     */
    @Test fun anOlderPreparationCancelledLeavesTheNewerKey() = runBlocking<Unit> {
        val b = bed()
        val older = waiting(b)
        val newer = b.sealed()
        b.opens(slot, newer, "the newer record opens while the older prompt is up")
        older.job.cancel()
        older.job.join()
        b.opens(slot, newer, "the newer record still opens after the older one was cancelled")

        val alone = bed()
        val only = waiting(alone)
        only.job.cancel()
        only.job.join()
        assertFalse(alone.enclave.inner.hasKey(slot), "the only preparation, cancelled, leaves no key")
    }

    /** The older preparation is declined (its prompt answers a cancel, then a failure) after a newer one sealed: the newer record still opens. */
    @Test fun anOlderPreparationDeclinedLeavesTheNewerKey() = runBlocking<Unit> {
        for (code in listOf(-2L, -1L)) {
            val b = bed()
            val older = waiting(b)
            val newer = b.sealed()
            b.enclave.held.single().complete(Consent.Declined(code))
            older.job.join()
            assertTrue(older.answer() is KeyWrapPrepare.Cancelled || older.answer() is KeyWrapPrepare.Failed, "code $code: the older one is not prepared")
            b.opens(slot, newer, "code $code: the newer record still opens after the older one was declined")
        }
    }

    /** Three preparations: the first is cancelled and the second declined after the third sealed; the third's record opens, under the key it made. */
    @Test fun threePreparationsLeaveTheNewestKey() = runBlocking<Unit> {
        val b = bed()
        val first = waiting(b)
        val second = waiting(b)
        val third = b.sealed()
        val generation = b.enclave.inner.generation(slot)
        first.job.cancel()
        first.job.join()
        b.enclave.held[1].complete(Consent.Declined(-2L))
        second.job.join()
        assertEquals(generation, b.enclave.inner.generation(slot), "the newest key is the one there")
        b.opens(slot, third, "the third record opens")
        assertFalse(b.enclave.asked.contains(slot), "nothing asked the slot's key to go")
    }

    /**
     * The newer preparation fails (declined, or its key maker throws) while the older one still waits: the newer one's
     * clean-up leaves no key, the older one's consent then seals nothing, and no key is left.
     */
    @Test fun aNewerPreparationThatFailsWhileTheOlderWaitsLeavesNoKey() = runBlocking<Unit> {
        val b = bed()
        val older = waiting(b)
        b.enclave.inner.nextConsent = -1L
        assertEquals(KeyWrapPrepare.Failed, b.wrap.prepare(slot, aad))
        assertFalse(b.enclave.inner.hasKey(slot), "the newer one's clean-up left no key")
        b.enclave.held.single().complete(Consent.Given)
        older.job.join()
        val sealer = assertIs<KeyWrapPrepare.Prepared>(older.answer()).sealer
        assertNull(sealer.seal(secret.copyOf()), "the older one seals nothing: its key is gone")
        assertEquals(0, b.enclave.inner.keyCount)

        val t = bed()
        val waits = waiting(t)
        t.enclave.makeThrows = true
        assertFailsWith<IllegalStateException> { t.wrap.prepare(slot, aad) }
        t.enclave.makeThrows = false
        assertFalse(t.enclave.inner.hasKey(slot), "a newer key maker that threw left no key")
        waits.job.cancel()
        waits.job.join()
        assertEquals(0, t.enclave.inner.keyCount)
    }

    /** The newer preparation is cancelled at its prompt while the older one waits; the older one is then cancelled too: no key is left. */
    @Test fun aNewerPreparationDeclinedWhileTheOlderWaitsLeavesNoKey() = runBlocking<Unit> {
        val b = bed()
        val older = waiting(b)
        b.enclave.inner.nextConsent = -2L
        assertEquals(KeyWrapPrepare.Cancelled, b.wrap.prepare(slot, aad))
        assertFalse(b.enclave.inner.hasKey(slot), "the newer one's clean-up left no key")
        older.job.cancel()
        older.job.join()
        assertEquals(0, b.enclave.inner.keyCount, "and none came back")
        val again = b.sealed()
        b.opens(slot, again, "a later preparation works")
    }

    /**
     * A destroy of the slot between the two: before the newer one began, and after it sealed. The newer one's key stays
     * through the older one's clean-up in the first; in the second the destroy took it, and the older one's clean-up
     * changes nothing.
     */
    @Test fun aDestroyBetweenTwoPreparations() = runBlocking<Unit> {
        val b = bed()
        val older = waiting(b)
        b.wrap.destroy(slot)
        assertFalse(b.enclave.inner.hasKey(slot), "the destroy took the older one's key")
        val newer = b.sealed()
        older.job.cancel()
        older.job.join()
        b.opens(slot, newer, "the newer record opens after the older one's clean-up")

        val d = bed()
        val waits = waiting(d)
        val made = d.sealed()
        d.opens(slot, made, "before the destroy it opens")
        d.wrap.destroy(slot)
        waits.job.cancel()
        waits.job.join()
        assertEquals(0, d.enclave.inner.keyCount, "the destroy took it, and nothing came back")
        assertEquals(KeyWrapOpen.Invalidated, d.wrap.open(slot, made, aad))
    }

    /**
     * Two slots at once: a preparation of another slot is not a newer one of this slot, so the older one, cancelled,
     * still cleans its own slot up, and the other slot's key stays.
     */
    @Test fun twoSlotsAtOnceEachCleanTheirOwn() = runBlocking<Unit> {
        val b = bed()
        val first = waiting(b, slot)
        val other = b.sealed(otherSlot)
        first.job.cancel()
        first.job.join()
        assertFalse(b.enclave.inner.hasKey(slot), "the cancelled slot's key went")
        b.opens(otherSlot, other, "the other slot's record still opens")
        assertFalse(b.enclave.asked.contains(otherSlot), "the other slot's key was never asked to go")
    }

    /**
     * A key maker that runs [duringMake] in its middle and then fails: as the iPhone's maker does, the tag's earlier key
     * goes first; then, while it would create the new one, another thread's preparation begins (run here inside it).
     */
    private class MakerThatFailsLate(val scripted: ScriptedEnclave) : SecureEnclaveCalls by scripted {
        var duringMake: (() -> Unit)? = null

        override fun makeKey(tag: String): Boolean {
            val hook = duringMake ?: return scripted.makeKey(tag)
            duringMake = null
            scripted.inner.deleteKey(tag)
            hook()
            return false
        }
    }

    /**
     * Two preparations on two threads: the newer one begins while the older one's key maker runs, makes its key and
     * puts its prompt up; the older one's maker then fails. Its clean-up must leave the newer one's key, whose record
     * then opens. In the same bed, a key maker that fails with no newer preparation leaves no key.
     */
    @Test fun aKeyMakerThatFailsAfterANewerPreparationBeganLeavesTheNewerKey() = runBlocking<Unit> {
        val scripted = ScriptedEnclave(StandInEnclave(crypto))
        val enclave = MakerThatFailsLate(scripted)
        val wrap = FaceIdKeyWrap(enclave, crypto, { true }, ::standInWords)
        var newer: KeyWrapPrepare? = null
        var newerJob: Job? = null
        scripted.holdConsents = 1
        enclave.duringMake = { newerJob = launch(start = CoroutineStart.UNDISPATCHED) { newer = wrap.prepare(slot, aad) } }
        assertEquals(KeyWrapPrepare.Failed, wrap.prepare(slot, aad), "the older one's key maker failed")
        assertEquals(1, scripted.held.size, "the newer one's prompt is up")
        assertTrue(scripted.inner.hasKey(slot), "the newer one's key is there after the older one's clean-up")
        scripted.held.single().complete(Consent.Given)
        assertNotNull(newerJob).join()
        val sealed = assertNotNull(assertIs<KeyWrapPrepare.Prepared>(newer).sealer.seal(secret.copyOf()), "the newer one seals")
        assertContentEquals(secret, assertIs<KeyWrapOpen.Opened>(wrap.open(slot, sealed, aad), "its record opens").secret)

        val alone = bed()
        alone.enclave.inner.makeFails = true
        alone.enclave.inner.plant(slot)
        assertEquals(KeyWrapPrepare.Failed, alone.wrap.prepare(slot, aad))
        assertFalse(alone.enclave.inner.hasKey(slot), "a key maker that failed alone leaves no key")
        assertTrue(alone.enclave.asked.contains(slot), "its clean-up asked the slot's key to go")
    }

    /** A key maker that runs [beforeMake] (another thread's step, run here inside it) and then makes the key as usual. */
    private class MakerThatWaits(val scripted: ScriptedEnclave) : SecureEnclaveCalls by scripted {
        var beforeMake: (() -> Unit)? = null

        override fun makeKey(tag: String): Boolean {
            beforeMake?.let {
                beforeMake = null
                it()
            }
            return scripted.makeKey(tag)
        }
    }

    /**
     * An older preparation seals while a newer one has begun but its key maker has not made the key yet: the older
     * record is under the key the newer one is about to replace, so it does not take the slot's key for itself. The
     * newer one is then declined, and its clean-up leaves no key. In the same bed, the older one did seal, and the newer
     * one did make a key.
     */
    @Test fun aSealWhileANewerPreparationMakesItsKeyLeavesThatKeyToTheNewerCleanUp() = runBlocking<Unit> {
        val scripted = ScriptedEnclave(StandInEnclave(crypto))
        val enclave = MakerThatWaits(scripted)
        val wrap = FaceIdKeyWrap(enclave, crypto, { true }, ::standInWords)
        val older = assertIs<KeyWrapPrepare.Prepared>(wrap.prepare(slot, aad)).sealer
        var olderSealed: ByteArray? = null
        enclave.beforeMake = { olderSealed = older.seal(secret.copyOf()) }
        scripted.inner.nextConsent = -1L
        assertEquals(KeyWrapPrepare.Failed, wrap.prepare(slot, aad), "the newer one is declined")
        assertNotNull(olderSealed, "the older one sealed while the newer one made its key")
        assertEquals(listOf(slot, slot), scripted.made, "the newer one made the slot's key anew")
        assertFalse(scripted.inner.hasKey(slot), "the newer one's clean-up left no key")
        assertEquals(0, scripted.inner.keyCount)
    }
}
