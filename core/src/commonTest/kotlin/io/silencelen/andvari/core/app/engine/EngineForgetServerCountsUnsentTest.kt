package io.silencelen.andvari.core.app.engine

import io.silencelen.andvari.core.app.ActionResult
import io.silencelen.andvari.core.app.AppPhase
import io.silencelen.andvari.core.app.CopyKey
import io.silencelen.andvari.core.app.PlainResult
import io.silencelen.andvari.core.app.engine.RestoredStopRig.Env
import io.silencelen.andvari.core.app.engine.RestoredStopRig.account
import io.silencelen.andvari.core.app.engine.RestoredStopRig.cacheName
import io.silencelen.andvari.core.app.engine.RestoredStopRig.copyAtRest
import io.silencelen.andvari.core.app.engine.RestoredStopRig.login
import io.silencelen.andvari.core.app.engine.RestoredStopRig.unlock
import io.silencelen.andvari.core.app.engine.RestoredStopRig.writeMark
import io.silencelen.andvari.core.client.items.ItemStore
import io.silencelen.andvari.core.client.net.WireResult
import io.silencelen.andvari.core.client.session.BearerTransport
import io.silencelen.andvari.core.crypto.createCryptoProvider
import io.silencelen.andvari.core.model.Mutation
import io.silencelen.andvari.core.model.wire.WireError
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * "Forget this server" deletes every copy this device holds there with what waits in it, so its check counts what waits in
 * every copy, stopped or not, as the sign-out counts it, and asks wherever something would go or cannot be counted: a copy
 * the server signed out and this device kept, another account's copy at the same server. After the yes, what went is gone
 * and nothing is left waiting.
 */
class EngineForgetServerCountsUnsentTest {
    private val crypto = createCryptoProvider()

    /** A copy at rest, open, not stopped, with one save waiting that the server never received. */
    private suspend fun oneWaiting(): Env {
        val e = RestoredStopRig.env(crypto)
        e.copyAtRest()
        e.server.down = true
        assertEquals(ActionResult.Ok, assertNotNull(e.app.content).saveLogin(null, login("Shop"), null))
        e.server.down = false
        assertEquals(1, assertNotNull(e.app.vault).queued().pending.size, "the save waits")
        return e
    }

    /**
     * The server ends the session at the device's next contact; the copy and its waiting change are kept. The check asks,
     * and its count is the true number or "cannot tell", never none; the forgetting asked for at once deletes nothing.
     */
    @Test fun aCopyTheServerSignedOutWithAChangeWaitingIsAskedAbout() = runBlocking<Unit> {
        val e = oneWaiting()
        val name = e.cacheName()
        // The server ended every session of the device: its next contact meets a refused refresh.
        val transport = assertIs<BearerTransport>(e.app.engine.transport)
        transport.expired += "at-${assertNotNull(e.app.keeper.session).deviceId}"
        transport.refreshAnswer = { WireResult.Refused(401, WireError("refresh_reuse", "x")) }
        runCatching { e.app.content?.refresh() }
        assertTrue(e.app.keeper.session?.endedByServer == true, "the server ended the session")
        assertEquals(1, assertNotNull(e.files.caches[name], "the copy is kept").pending().size, "its change is kept")
        val instance = assertNotNull(e.app.snapshot.instance)
        val check = assertNotNull(e.app.instance.forgetServerCheck(instance))
        assertFalse(check.restoredStop)
        assertTrue(check.needsConfirmation, "asked")
        assertTrue(check.unsentChanges == null || check.unsentChanges == 1, "the true number or unknown, never none: ${check.unsentChanges}")
        assertNotNull(check.countLine)
        assertEquals(PlainResult.UNSENT_NOT_CONFIRMED, e.app.instance.forgetServer(instance), "not forgotten at once")
        assertFalse(name in e.files.deleted, "the copy is not deleted")
        assertEquals(1, assertNotNull(e.files.caches[name]).pending().size, "its change still waits")
    }

    /**
     * Two accounts' copies at the same server, the other account's with a change waiting: what waits there cannot be
     * counted here, so the count is unknown and the forgetting asks; at once it deletes neither copy.
     */
    @Test fun anotherAccountsCopyWithAChangeWaitingMakesTheCountUnknownAndAsks() = runBlocking<Unit> {
        val e = RestoredStopRig.env(crypto)
        e.copyAtRest()
        val (origin, _) = e.account()
        val other = "11111111-2222-4333-8444-555555555555"
        e.app.noteHeld(origin, other)
        val name2 = EngineVault.cacheName(e.app, origin, other)
        e.files.open(name2, other).enqueue(Mutation("m-other", "delete", "aaaaaaaa-aaaa-4aaa-8aaa-aaaaaaaaaaaa", "other-vault", 3))
        assertEquals(1, assertNotNull(e.files.caches[name2]).pending().size, "the other account's change waits")
        val instance = assertNotNull(e.app.snapshot.instance)
        val check = assertNotNull(e.app.instance.forgetServerCheck(instance))
        assertFalse(check.restoredStop, "neither copy is stopped")
        assertNull(check.unsentChanges, "unknown, never none")
        assertTrue(check.needsConfirmation)
        assertNotNull(check.countLine)
        // The kept account's vault is open, so its own changes can be kept in a backup file first.
        assertTrue(check.backupOffered)
        assertEquals(PlainResult.UNSENT_NOT_CONFIRMED, e.app.instance.forgetServer(instance))
        assertFalse(name2 in e.files.deleted, "the other account's copy stays")
        assertFalse(e.cacheName() in e.files.deleted, "and the kept account's own")
        assertEquals(PlainResult.DONE, e.app.instance.forgetServerConfirmed(assertNotNull(e.app.instance.forgetServerCheck(assertNotNull(e.app.snapshot.instance)))))
        assertTrue(name2 in e.files.deleted, "the yes deletes it")
    }

    /**
     * After the yes over a copy not stopped with a change waiting, the forgetting removes what it removed before: the copy's
     * file with its queue, and nothing of the account waits here any more.
     */
    @Test fun theYesDeletesTheCopyWithItsQueueAndNothingWaitsAfter() = runBlocking<Unit> {
        val e = oneWaiting()
        val (origin, userId) = e.account()
        val name = e.cacheName()
        val check = assertNotNull(e.app.instance.forgetServerCheck(assertNotNull(e.app.snapshot.instance)))
        assertEquals(1, check.unsentChanges)
        assertEquals(PlainResult.DONE, e.app.instance.forgetServerConfirmed(check))
        assertEquals(AppPhase.ENTRY, e.app.snapshot.phase)
        assertTrue(name in e.files.deleted, "the copy's file goes, its queue with it")
        assertTrue(e.app.heldAt(origin).isEmpty(), "no copy is held there")
        assertEquals(0, e.app.unsentForForgetting(origin, userId), "nothing waits")
    }

    /**
     * A change waits in a copy held in memory only (the copy at rest went when keeping it was switched off), and the vault
     * locks: the change is kept across the lock, and the forgetting would drop it, so the check asks, with the true number
     * or "cannot tell", never none, and the line that fits it.
     */
    @Test fun aChangeKeptAcrossALockInACopyHeldInMemoryOnlyIsAskedAbout() = runBlocking<Unit> {
        val e = RestoredStopRig.env(crypto, desktop = true)
        e.copyAtRest()
        val name = e.cacheName()
        e.server.down = true
        assertNotNull(e.files.caches[name]).enqueue(Mutation("m-waiting", "delete", "aaaaaaaa-aaaa-4aaa-8aaa-aaaaaaaaaaaa", assertNotNull(e.app.vault).personalVaultId, 3))
        e.consent.on = false
        assertIs<EngineDesktopAppApi>(e.app).atRestConsentChanged()
        assertFalse(assertNotNull(e.app.vault).keptAtRest, "held in memory only")
        assertEquals(1, e.app.waitingInMemory(), "one change waits in memory")
        e.app.lock()
        assertEquals(AppPhase.LOCKED, e.app.snapshot.phase)
        assertEquals(1, e.app.waitingInMemory(), "kept across the lock")
        val check = assertNotNull(e.app.instance.forgetServerCheck(assertNotNull(e.app.snapshot.instance)))
        assertFalse(check.restoredStop)
        assertTrue(check.unsentChanges == null || check.unsentChanges == 1, "the true number or unknown, never none: ${check.unsentChanges}")
        assertTrue(check.needsConfirmation)
        assertEquals(if (check.unsentChanges == null) CopyKey.FORGET_SERVER_UNSENT_UNKNOWN else CopyKey.RESTORED_UNSENT_ONE, check.countLine?.key)
        assertEquals(PlainResult.UNSENT_NOT_CONFIRMED, e.app.instance.forgetServer(assertNotNull(e.app.snapshot.instance)))
    }

    /**
     * The kept account's copy, not stopped, locked, beside another account's copy at that server stopped by its mark: the
     * count cannot be told and unlocking would not tell it, so the check asks with the line for a count that cannot be
     * told, never the one that asks to unlock first; unlocked, the same.
     */
    @Test fun aLockedCopyBesideAnotherAccountsStoppedCopyDoesNotAskToUnlockFirst() = runBlocking<Unit> {
        val e = RestoredStopRig.env(crypto)
        e.copyAtRest()
        val (origin, _) = e.account()
        val other = "11111111-2222-4333-8444-555555555555"
        e.app.noteHeld(origin, other)
        ItemStore(e.files.open(EngineVault.cacheName(e.app, origin, other), other)).setRestoredStop(0, RestoredStopRig.JUMP)
        e.app.lock()
        assertEquals(AppPhase.LOCKED, e.app.snapshot.phase)
        val locked = assertNotNull(e.app.instance.forgetServerCheck(assertNotNull(e.app.snapshot.instance)))
        assertTrue(locked.restoredStop, "the other account's copy is stopped")
        assertTrue(locked.needsConfirmation, "asked")
        assertNull(locked.unsentChanges, "cannot be told")
        assertFalse(locked.backupOffered)
        assertEquals(CopyKey.FORGET_SERVER_UNSENT_UNKNOWN, locked.countLine?.key, "not the line that asks to unlock first")
        e.unlock()
        assertEquals(AppPhase.UNLOCKED, e.app.snapshot.phase)
        val open = assertNotNull(e.app.instance.forgetServerCheck(assertNotNull(e.app.snapshot.instance)))
        assertNull(open.unsentChanges, "unlocked: still cannot be told")
        assertEquals(CopyKey.FORGET_SERVER_UNSENT_UNKNOWN, open.countLine?.key)
    }

    /**
     * A healthy copy with one change waiting, open: the number and its line are what they were, and the backup file is
     * offered first under its own line, since the forgetting deletes that change.
     */
    @Test fun aHealthyCopyWithOneChangeWaitingGivesTheNumberAndItsLine() = runBlocking<Unit> {
        val e = oneWaiting()
        val check = assertNotNull(e.app.instance.forgetServerCheck(assertNotNull(e.app.snapshot.instance)))
        assertFalse(check.restoredStop)
        assertEquals(1, check.unsentChanges)
        assertEquals(CopyKey.RESTORED_UNSENT_ONE, check.countLine?.key)
        assertEquals("FORGET_UNSENT_KEEP_BACKUP", check.restoredLine?.key?.name)
        assertTrue(check.backupOffered)
    }

    /** A stopped copy with two changes waiting, open: the number, its line with the number, and the backup file. */
    @Test fun aStoppedCopyWithTwoChangesWaitingGivesTheNumberAndItsLine() = runBlocking<Unit> {
        val e = RestoredStopRig.env(crypto)
        e.copyAtRest()
        e.server.down = true
        assertEquals(ActionResult.Ok, assertNotNull(e.app.content).saveLogin(null, login("Shop"), null))
        assertEquals(ActionResult.Ok, assertNotNull(e.app.content).saveLogin(null, login("Mail"), null))
        e.app.lock()
        e.writeMark()
        e.server.down = false
        e.unlock()
        val check = assertNotNull(e.app.instance.forgetServerCheck(assertNotNull(e.app.snapshot.instance)))
        assertTrue(check.restoredStop)
        assertEquals(2, check.unsentChanges)
        assertEquals(CopyKey.RESTORED_UNSENT_MANY, check.countLine?.key)
        assertEquals(listOf("2"), check.countLine?.values)
        assertEquals(CopyKey.RESTORED_KEEP_SAVES_FORGET, check.restoredLine?.key)
        assertTrue(check.backupOffered)
    }

    /** Another account's copy held at [origin], with one change waiting; its file's name. */
    private fun Env.holdOther(origin: String, user: String): String {
        val name = EngineVault.cacheName(app, origin, user)
        val cache = files.open(name, user)
        cache.enqueue(Mutation("m-$user", "delete", "aaaaaaaa-aaaa-4aaa-8aaa-aaaaaaaaaaaa", "other-vault", 3))
        cache.close()
        app.noteHeld(origin, user)
        return name
    }

    private fun Env.stays(name: String) {
        assertFalse(name in files.deleted, "the copy is not deleted")
        assertEquals(1, assertNotNull(files.caches[name]).pending().size, "its change still waits")
    }

    @Test fun aYesGivenBeforeASecondCopyArrivedIsStaleAndEveryCopyStays() = runBlocking<Unit> {
        val e = RestoredStopRig.env(crypto)
        e.copyAtRest()
        val (origin, userId) = e.account()
        val one = e.holdOther(origin, "11111111-2222-4333-8444-555555555555")
        val first = assertNotNull(e.app.instance.forgetServerCheck(assertNotNull(e.app.snapshot.instance)))
        assertTrue(first.needsConfirmation)
        val two = e.holdOther(origin, "66666666-7777-4888-8999-aaaaaaaaaaaa")
        assertEquals(PlainResult.STALE, e.app.instance.forgetServerConfirmed(first), "the yes was for the copies held then")
        e.stays(one)
        e.stays(two)
        assertFalse(e.cacheName() in e.files.deleted, "the kept account's own copy stays")
        assertEquals(origin, e.app.keeper.session?.origin, "the session stays")
        assertTrue((origin to userId) in e.app.heldCopies())
        val second = assertNotNull(e.app.instance.forgetServerCheck(assertNotNull(e.app.snapshot.instance)))
        assertFalse(second === first, "a copy more gives a new check")
        assertEquals(PlainResult.DONE, e.app.instance.forgetServerConfirmed(second))
        assertTrue(one in e.files.deleted && two in e.files.deleted, "the yes for every copy deletes every copy")
    }

    @Test fun anotherAccountsCopyInThePlaceOfTheOneAskedAboutMakesTheYesStale() = runBlocking<Unit> {
        val e = RestoredStopRig.env(crypto)
        e.copyAtRest()
        val (origin, userId) = e.account()
        val gone = "11111111-2222-4333-8444-555555555555"
        val one = e.holdOther(origin, gone)
        val check = assertNotNull(e.app.instance.forgetServerCheck(assertNotNull(e.app.snapshot.instance)))
        val two = e.holdOther(origin, "66666666-7777-4888-8999-aaaaaaaaaaaa")
        // The copy asked about is no longer held; another account's copy is held there in its place.
        val now = e.app.heldCopies() - (origin to gone)
        e.state.set(EngineAppApi.HELD_KEY, now.joinToString("\n") { "${it.first}|${it.second}" })
        assertFalse((origin to gone) in e.app.heldCopies())
        assertEquals(PlainResult.STALE, e.app.instance.forgetServerConfirmed(check))
        assertFalse(one in e.files.deleted, "the copy asked about is not deleted")
        e.stays(two)
        assertFalse(e.cacheName() in e.files.deleted, "the kept account's own copy stays")
        assertTrue((origin to userId) in e.app.heldCopies())
    }

    @Test fun withNothingChangedTheSameCheckStaysAYes() = runBlocking<Unit> {
        val e = RestoredStopRig.env(crypto)
        e.copyAtRest()
        val (origin, _) = e.account()
        val one = e.holdOther(origin, "11111111-2222-4333-8444-555555555555")
        val check = assertNotNull(e.app.instance.forgetServerCheck(assertNotNull(e.app.snapshot.instance)))
        assertTrue(check === e.app.instance.forgetServerCheck(assertNotNull(e.app.snapshot.instance)), "asked again, the same object")
        assertEquals(PlainResult.DONE, e.app.instance.forgetServerConfirmed(check))
        assertTrue(one in e.files.deleted)
    }

    /** [user]'s copy at [origin] is no longer held; its file stays where it is. */
    private fun Env.letGo(origin: String, user: String) {
        val now = app.heldCopies() - (origin to user)
        state.set(EngineAppApi.HELD_KEY, now.joinToString("\n") { "${it.first}|${it.second}" })
        assertFalse((origin to user) in app.heldCopies())
    }

    /** [user]'s copy in [name] is held at [origin] again, with one further change waiting. */
    private fun Env.holdAgain(origin: String, user: String, name: String) {
        val cache = files.open(name, user)
        cache.enqueue(Mutation("m-again-$user", "delete", "bbbbbbbb-bbbb-4bbb-8bbb-bbbbbbbbbbbb", "other-vault", 4))
        cache.close()
        app.noteHeld(origin, user)
        assertEquals(2, assertNotNull(files.caches[name]).pending().size)
    }

    @Test fun theSameAccountsCopyLetGoAndHeldAgainWithANewChangeMakesTheYesStale() = runBlocking<Unit> {
        val e = RestoredStopRig.env(crypto)
        e.copyAtRest()
        val (origin, userId) = e.account()
        val user = "11111111-2222-4333-8444-555555555555"
        val one = e.holdOther(origin, user)
        val check = assertNotNull(e.app.instance.forgetServerCheck(assertNotNull(e.app.snapshot.instance)))
        assertTrue(check.needsConfirmation)
        // No read of the check between the letting go and the holding again.
        e.letGo(origin, user)
        e.holdAgain(origin, user, one)
        assertEquals(PlainResult.STALE, e.app.instance.forgetServerConfirmed(check), "the yes was for the copy held before")
        assertFalse(one in e.files.deleted, "the copy held again is not deleted")
        assertEquals(2, assertNotNull(e.files.caches[one]).pending().size, "its new change still waits")
        assertTrue((origin to user) in e.app.heldCopies())
        assertFalse(e.cacheName() in e.files.deleted, "the kept account's own copy stays")
        assertTrue((origin to userId) in e.app.heldCopies())
        val second = assertNotNull(e.app.instance.forgetServerCheck(assertNotNull(e.app.snapshot.instance)))
        assertFalse(second === check, "the copy held again gives a new check")
        assertTrue(second === e.app.instance.forgetServerCheck(assertNotNull(e.app.snapshot.instance)), "which then stays the same object")
        assertEquals(PlainResult.DONE, e.app.instance.forgetServerConfirmed(second))
        assertTrue(one in e.files.deleted)
    }

    @Test fun aCopyLetGoAndNotHeldAgainMakesTheYesStale() = runBlocking<Unit> {
        val e = RestoredStopRig.env(crypto)
        e.copyAtRest()
        val (origin, userId) = e.account()
        val user = "11111111-2222-4333-8444-555555555555"
        val one = e.holdOther(origin, user)
        val check = assertNotNull(e.app.instance.forgetServerCheck(assertNotNull(e.app.snapshot.instance)))
        e.letGo(origin, user)
        assertEquals(PlainResult.STALE, e.app.instance.forgetServerConfirmed(check), "a copy fewer")
        assertFalse(one in e.files.deleted, "the copy let go is not deleted by the old yes")
        assertFalse(e.cacheName() in e.files.deleted, "the kept account's own copy stays")
        assertEquals(origin, e.app.keeper.session?.origin, "the session stays")
        assertTrue((origin to userId) in e.app.heldCopies())
    }
}
