package io.silencelen.andvari.core.app.engine

import io.silencelen.andvari.core.app.AppPhase
import io.silencelen.andvari.core.app.CopyKey
import io.silencelen.andvari.core.app.InstanceCardState
import io.silencelen.andvari.core.app.MoveResult
import io.silencelen.andvari.core.app.PlainResult
import io.silencelen.andvari.core.app.engine.RestoredStopRig.Env
import io.silencelen.andvari.core.app.engine.RestoredStopRig.JUMP
import io.silencelen.andvari.core.app.engine.RestoredStopRig.account
import io.silencelen.andvari.core.app.engine.RestoredStopRig.cacheName
import io.silencelen.andvari.core.app.engine.RestoredStopRig.copyAtRest
import io.silencelen.andvari.core.client.items.ItemCacheNames
import io.silencelen.andvari.core.client.items.ItemStore
import io.silencelen.andvari.core.client.onboard.FakeInstance
import io.silencelen.andvari.core.client.pin.PinStore
import io.silencelen.andvari.core.crypto.createCryptoProvider
import io.silencelen.andvari.core.model.Mutation
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * A server moved to an address where this device already knows a server. Forgetting the server at the new address deletes
 * every copy held there with what waits in it, so it asks as "Forget this server" does: its check counts the copies held
 * there, stopped or not, and where it needs a confirmation the plain call deletes nothing; only the check on show is a yes.
 * The old server's own pin, session and copy are never touched by it.
 */
class EngineForgetOtherServerAsksTest {
    private val crypto = createCryptoProvider()
    private val moved = "https://moved.example"
    private val there = "0d0d0d0d-0000-4000-8000-000000000004"
    private val there2 = "0e0e0e0e-0000-4000-8000-000000000005"

    private class Bed(val e: Env, val store: PinStore, val name: String, val ownOrigin: String, val ownUser: String, val ownName: String)

    /** The operator signs the next card of [s]'s chain, at [origin]. */
    private fun nextCard(s: FakeInstance, origin: String) {
        s.cards += io.silencelen.andvari.core.trust.InstanceCard.sign(
            crypto, s.operatorSign,
            io.silencelen.andvari.core.trust.CardFields(
                s.instanceId, s.cards.size.toLong(), io.silencelen.andvari.core.trust.SignedFrame.hash(crypto, s.cards.last()), origin, "Home", s.kind,
                "99999999-9999-4999-8999-999999999999", io.silencelen.andvari.core.crypto.Bytes.toB64(s.operatorSign.publicKey), s.recoveryFp,
                s.now - 10_000 + s.cards.size * 1_000L,
            ),
        )
    }

    /** Another account's copy at rest at the new address: [waiting] with one change the server never received, [stopped] by a mark. */
    private fun Bed.holdThere(waiting: Boolean, stopped: Boolean) {
        val cache = e.files.open(name, there)
        if (waiting) cache.enqueue(Mutation("m-there", "delete", "aaaaaaaa-aaaa-4aaa-8aaa-aaaaaaaaaaaa", "vault-there", 3))
        if (stopped) ItemStore(cache).setRestoredStop(0, JUMP)
        cache.close()
        e.app.noteHeld(moved, there)
    }

    /** A session with its copy at rest; this device pins a server at [moved]; the session's server signs a move there. */
    private fun bed(held: Boolean, waiting: Boolean = held, stopped: Boolean = false): Bed = runBlocking {
        val e = RestoredStopRig.env(crypto)
        e.copyAtRest()
        val store = PinStore(e.state)
        store.put(assertNotNull(store.get(e.server.origin)).copy(origin = moved, instanceId = "dddddddd-dddd-4ddd-8ddd-dddddddddddd"))
        val (origin, userId) = e.account()
        val b = Bed(e, store, EngineVault.cacheName(e.app, moved, there), origin, userId, e.cacheName())
        if (held) b.holdThere(waiting, stopped)
        nextCard(e.server.instance, moved)
        b
    }

    /** The card on show, refreshed and a follow tried: refused because this device pins the new address already. */
    private suspend fun Bed.pinnedThere(): InstanceCardState.Moved {
        (e.app.instance as EngineInstance).refresh()
        val first = assertIs<InstanceCardState.Moved>(e.app.snapshot.instance!!.card)
        assertEquals(MoveResult.ALREADY_PINNED_THERE, e.app.instance.followMove(first))
        return onShow()
    }

    private fun Bed.onShow(): InstanceCardState.Moved {
        val card = assertIs<InstanceCardState.Moved>(e.app.snapshot.instance!!.card)
        assertTrue(card.alreadyPinnedThere)
        assertEquals(moved, card.toOrigin)
        return card
    }

    /** The copy there is still held, with its change if it had one, and the server there is still pinned. */
    private fun Bed.keptThere(waiting: Boolean) {
        assertFalse(name in e.files.deleted, "the copy there is not deleted")
        val cache = assertNotNull(e.files.caches[name], "the copy there is kept")
        if (waiting) assertEquals(1, cache.pending().size, "its change still waits")
        assertTrue((moved to there) in e.app.heldCopies(), "and stays held")
        assertNotNull(store.get(moved), "the server there stays pinned")
    }

    private fun Bed.goneThere() {
        assertTrue(name in e.files.deleted, "the copy there is deleted")
        assertFalse((moved to there) in e.app.heldCopies())
        assertNull(store.get(moved), "the server there is forgotten")
    }

    /** The old server keeps its pin, the session and its copy. */
    private fun Bed.oldServerUntouched() {
        assertNotNull(store.get(ownOrigin), "the old server stays pinned")
        assertEquals(ownOrigin, e.app.keeper.session?.origin, "the session stays at the old server")
        assertEquals(ownUser, e.app.keeper.session?.userId)
        assertFalse(ownName in e.files.deleted, "the old server's copy is not deleted")
        assertTrue((ownOrigin to ownUser) in e.app.heldCopies(), "and stays held")
    }

    @Test fun thePlainCallKeepsACopyWithAChangeWaitingAtTheNewAddressAndAsks() = runBlocking<Unit> {
        val b = bed(held = true)
        val card = b.pinnedThere()
        val answer = b.e.app.instance.forgetServerAtNewAddress(card)
        assertFalse(b.name in b.e.files.deleted, "the copy there is not deleted")
        assertEquals(1, assertNotNull(b.e.files.caches[b.name], "the copy there is kept").pending().size, "its change still waits")
        assertEquals(PlainResult.UNSENT_NOT_CONFIRMED, answer)
        b.keptThere(waiting = true)
        b.oldServerUntouched()
    }

    @Test fun theCheckAsksWithTheLineForACountThatCannotBeToldAndOnlyTheCheckOnShowIsAYes() = runBlocking<Unit> {
        val b = bed(held = false)
        b.pinnedThere()
        val before = assertNotNull(b.e.app.instance.forgetServerAtNewAddressCheck(b.onShow()))
        assertFalse(before.needsConfirmation, "nothing held there yet")
        b.holdThere(waiting = true, stopped = false)
        val check = assertNotNull(b.e.app.instance.forgetServerAtNewAddressCheck(b.onShow()))
        assertFalse(check === before, "a further change gives a new check")
        assertTrue(check.needsConfirmation)
        assertFalse(check.restoredStop)
        assertNull(check.unsentChanges, "another account's copy cannot be counted here")
        assertEquals(CopyKey.FORGET_SERVER_UNSENT_UNKNOWN, check.countLine?.key)
        assertNull(check.restoredLine)
        assertFalse(check.backupOffered)
        assertTrue(check === b.e.app.instance.forgetServerAtNewAddressCheck(b.onShow()), "the same object while nothing changes")
        assertEquals(PlainResult.STALE, b.e.app.instance.forgetServerAtNewAddressConfirmed(before), "the check from before the change")
        b.keptThere(waiting = true)
        b.oldServerUntouched()
        assertEquals(PlainResult.DONE, b.e.app.instance.forgetServerAtNewAddressConfirmed(check))
        b.goneThere()
        b.oldServerUntouched()
    }

    @Test fun nothingHeldAtTheNewAddressAsksNothingAndThePlainCallForgets() = runBlocking<Unit> {
        val b = bed(held = false)
        val card = b.pinnedThere()
        val check = assertNotNull(b.e.app.instance.forgetServerAtNewAddressCheck(card))
        assertFalse(check.needsConfirmation)
        assertFalse(check.restoredStop)
        assertEquals(0, check.unsentChanges)
        assertEquals(PlainResult.DONE, b.e.app.instance.forgetServerAtNewAddress(card))
        assertNull(b.store.get(moved), "the server there is forgotten")
        b.oldServerUntouched()
    }

    @Test fun aStoppedCopyAtTheNewAddressAsks() = runBlocking<Unit> {
        val b = bed(held = true, waiting = false, stopped = true)
        val card = b.pinnedThere()
        val check = assertNotNull(b.e.app.instance.forgetServerAtNewAddressCheck(card))
        assertTrue(check.restoredStop)
        assertTrue(check.needsConfirmation)
        assertEquals(CopyKey.RESTORED_KEEP_SAVES_FORGET, check.restoredLine?.key)
        assertEquals(PlainResult.UNSENT_NOT_CONFIRMED, b.e.app.instance.forgetServerAtNewAddress(card))
        b.keptThere(waiting = false)
        assertNotNull(b.e.files.caches[b.name]?.clientState(ItemStore.RESTORED_STOP), "the stopped copy keeps its mark")
        b.oldServerUntouched()
        assertEquals(PlainResult.DONE, b.e.app.instance.forgetServerAtNewAddressConfirmed(assertNotNull(b.e.app.instance.forgetServerAtNewAddressCheck(b.onShow()))))
        b.goneThere()
        b.oldServerUntouched()
    }

    @Test fun aCardThatNoLongerStandsIsStaleForThePlainAndTheConfirmedCall() = runBlocking<Unit> {
        val b = bed(held = true)
        val card = b.pinnedThere()
        val check = assertNotNull(b.e.app.instance.forgetServerAtNewAddressCheck(card))
        (b.e.app.instance as EngineInstance).refresh()
        val now = b.e.app.snapshot.instance!!.card
        assertFalse(now === card, "the card on show is another object")
        assertEquals(PlainResult.STALE, b.e.app.instance.forgetServerAtNewAddress(card))
        assertNull(b.e.app.instance.forgetServerAtNewAddressCheck(card), "no check for a card not on show")
        b.keptThere(waiting = true)
        // Once the server there is forgotten, the card no longer offers it: a check used once is no yes again.
        assertEquals(PlainResult.DONE, b.e.app.instance.forgetServerAtNewAddressConfirmed(assertNotNull(b.e.app.instance.forgetServerAtNewAddressCheck(b.onShow()))))
        assertEquals(PlainResult.STALE, b.e.app.instance.forgetServerAtNewAddressConfirmed(check))
        b.goneThere()
        b.oldServerUntouched()
    }

    /** A further account's copy at the new address, with one change waiting; its file's name. */
    private fun Bed.holdAnother(user: String): String {
        val other = EngineVault.cacheName(e.app, moved, user)
        val cache = e.files.open(other, user)
        cache.enqueue(Mutation("m-$user", "delete", "aaaaaaaa-aaaa-4aaa-8aaa-aaaaaaaaaaaa", "vault-there", 3))
        cache.close()
        e.app.noteHeld(moved, user)
        return other
    }

    private fun Bed.keptToo(other: String, user: String) {
        assertFalse(other in e.files.deleted, "the further copy is not deleted")
        assertEquals(1, assertNotNull(e.files.caches[other]).pending().size, "its change still waits")
        assertTrue((moved to user) in e.app.heldCopies(), "and stays held")
    }

    @Test fun aYesGivenBeforeASecondCopyArrivedThereIsStaleAndBothCopiesStay() = runBlocking<Unit> {
        val b = bed(held = true)
        val first = assertNotNull(b.e.app.instance.forgetServerAtNewAddressCheck(b.pinnedThere()))
        assertTrue(first.needsConfirmation)
        val other = b.holdAnother(there2)
        assertEquals(PlainResult.STALE, b.e.app.instance.forgetServerAtNewAddressConfirmed(first), "the yes was for one copy only")
        b.keptThere(waiting = true)
        b.keptToo(other, there2)
        b.oldServerUntouched()
        val second = assertNotNull(b.e.app.instance.forgetServerAtNewAddressCheck(b.onShow()))
        assertFalse(second === first, "a copy more gives a new check")
        assertEquals(PlainResult.DONE, b.e.app.instance.forgetServerAtNewAddressConfirmed(second))
        b.goneThere()
        assertTrue(other in b.e.files.deleted, "the yes for both copies deletes both")
        b.oldServerUntouched()
    }

    @Test fun anotherAccountsCopyInThePlaceOfTheOneAskedAboutMakesTheYesStale() = runBlocking<Unit> {
        val b = bed(held = true)
        val check = assertNotNull(b.e.app.instance.forgetServerAtNewAddressCheck(b.pinnedThere()))
        val other = b.holdAnother(there2)
        // The copy asked about is no longer held; another account's copy is held there in its place.
        val now = b.e.app.heldCopies() - (moved to there)
        b.e.state.set(EngineAppApi.HELD_KEY, now.joinToString("\n") { "${it.first}|${it.second}" })
        assertEquals(listOf(there2), b.e.app.heldAt(moved))
        assertEquals(PlainResult.STALE, b.e.app.instance.forgetServerAtNewAddressConfirmed(check))
        assertFalse(b.name in b.e.files.deleted, "the copy asked about is not deleted")
        b.keptToo(other, there2)
        assertNotNull(b.store.get(moved), "the server there stays pinned")
        b.oldServerUntouched()
    }

    @Test fun withNothingChangedTheSameCheckStaysAYesAlsoAfterTheCardWasRenewed() = runBlocking<Unit> {
        val b = bed(held = true)
        val card = b.pinnedThere()
        val check = assertNotNull(b.e.app.instance.forgetServerAtNewAddressCheck(card))
        assertTrue(check === b.e.app.instance.forgetServerAtNewAddressCheck(b.onShow()), "asked again, the same object")
        (b.e.app.instance as EngineInstance).refresh()
        val renewed = b.onShow()
        assertFalse(renewed === card, "the card on show is another object")
        assertTrue(check === b.e.app.instance.forgetServerAtNewAddressCheck(renewed), "the renewed card gives the same object")
        assertEquals(PlainResult.DONE, b.e.app.instance.forgetServerAtNewAddressConfirmed(check))
        b.goneThere()
        b.oldServerUntouched()
    }

    /**
     * A record of what a lock overtook, noted at the new address after its account ended there: it holds kinds, counts
     * and names only, never what was entered, so the check asks nothing for it and the forgetting takes it.
     */
    @Test fun aRecordOfWhatALockOvertookThereAsksNothingAndGoesWithTheServer() = runBlocking<Unit> {
        val b = bed(held = false)
        val kept = EngineUnsavedKept(b.e.state, crypto)
        val record = ItemCacheNames.keptPrefix(crypto, moved, there)
        kept.note(moved, record) { true }
        assertEquals(listOf(record), kept.namesAt(moved))
        val card = b.pinnedThere()
        val check = assertNotNull(b.e.app.instance.forgetServerAtNewAddressCheck(card))
        assertFalse(check.needsConfirmation)
        assertEquals(0, check.unsentChanges)
        assertEquals(PlainResult.DONE, b.e.app.instance.forgetServerAtNewAddress(card))
        assertEquals(emptyList(), kept.namesAt(moved), "the record's line goes with the server")
        assertNull(b.store.get(moved), "the server there is forgotten")
        b.oldServerUntouched()
    }

    @Test fun duringTheStartTheCheckIsRefusedAsForgetThisServersIs() = runBlocking<Unit> {
        val b = bed(held = true)
        val card = b.pinnedThere()
        val check = assertNotNull(b.e.app.instance.forgetServerAtNewAddressCheck(card))
        b.e.app.phase = AppPhase.STARTING
        assertNull(b.e.app.instance.forgetServerCheck(assertNotNull(b.e.app.snapshot.instance)), "this server's check is refused")
        assertNull(b.e.app.instance.forgetServerAtNewAddressCheck(card), "and so is the check for the new address")
        assertEquals(PlainResult.STALE, b.e.app.instance.forgetServerAtNewAddress(card))
        assertEquals(PlainResult.STALE, b.e.app.instance.forgetServerAtNewAddressConfirmed(check))
        b.keptThere(waiting = true)
        b.oldServerUntouched()
    }

    /** The copy there is no longer held; its file stays where it is. */
    private fun Bed.letGoThere() {
        val now = e.app.heldCopies() - (moved to there)
        e.state.set(EngineAppApi.HELD_KEY, now.joinToString("\n") { "${it.first}|${it.second}" })
        assertFalse((moved to there) in e.app.heldCopies())
    }

    @Test fun theSameAccountsCopyLetGoAndHeldAgainThereWithANewChangeMakesTheYesStale() = runBlocking<Unit> {
        val b = bed(held = true)
        val check = assertNotNull(b.e.app.instance.forgetServerAtNewAddressCheck(b.pinnedThere()))
        assertTrue(check.needsConfirmation)
        // No read of the check between the letting go and the holding again.
        b.letGoThere()
        val cache = b.e.files.open(b.name, there)
        cache.enqueue(Mutation("m-there-again", "delete", "bbbbbbbb-bbbb-4bbb-8bbb-bbbbbbbbbbbb", "vault-there", 4))
        cache.close()
        b.e.app.noteHeld(moved, there)
        assertEquals(PlainResult.STALE, b.e.app.instance.forgetServerAtNewAddressConfirmed(check), "the yes was for the copy held before")
        assertFalse(b.name in b.e.files.deleted, "the copy held again is not deleted")
        assertEquals(2, assertNotNull(b.e.files.caches[b.name]).pending().size, "its new change still waits")
        assertTrue((moved to there) in b.e.app.heldCopies())
        assertNotNull(b.store.get(moved), "the server there stays pinned")
        b.oldServerUntouched()
        val second = assertNotNull(b.e.app.instance.forgetServerAtNewAddressCheck(b.onShow()))
        assertFalse(second === check, "the copy held again gives a new check")
        assertEquals(PlainResult.DONE, b.e.app.instance.forgetServerAtNewAddressConfirmed(second))
        b.goneThere()
        b.oldServerUntouched()
    }

    @Test fun aCopyLetGoThereAndNotHeldAgainMakesTheYesStale() = runBlocking<Unit> {
        val b = bed(held = true)
        val check = assertNotNull(b.e.app.instance.forgetServerAtNewAddressCheck(b.pinnedThere()))
        b.letGoThere()
        assertEquals(PlainResult.STALE, b.e.app.instance.forgetServerAtNewAddressConfirmed(check), "a copy fewer")
        assertFalse(b.name in b.e.files.deleted, "the copy let go is not deleted by the old yes")
        assertNotNull(b.store.get(moved), "the server there stays pinned")
        b.oldServerUntouched()
    }
}
