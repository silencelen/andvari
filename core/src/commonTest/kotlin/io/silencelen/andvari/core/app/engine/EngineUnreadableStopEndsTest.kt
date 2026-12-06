package io.silencelen.andvari.core.app.engine

import io.silencelen.andvari.core.app.ActionResult
import io.silencelen.andvari.core.app.AppPhase
import io.silencelen.andvari.core.app.PlainResult
import io.silencelen.andvari.core.app.SignInAnswer
import io.silencelen.andvari.core.app.VaultUnlockResult
import io.silencelen.andvari.core.app.engine.RestoredStopRig.Env
import io.silencelen.andvari.core.app.engine.RestoredStopRig.JUMP
import io.silencelen.andvari.core.app.engine.RestoredStopRig.STRONG
import io.silencelen.andvari.core.app.engine.RestoredStopRig.account
import io.silencelen.andvari.core.app.engine.RestoredStopRig.cache
import io.silencelen.andvari.core.app.engine.RestoredStopRig.cacheName
import io.silencelen.andvari.core.app.engine.RestoredStopRig.cardReadCarriedNothing
import io.silencelen.andvari.core.app.engine.RestoredStopRig.cardReadFirst
import io.silencelen.andvari.core.app.engine.RestoredStopRig.copyAtRest
import io.silencelen.andvari.core.app.engine.RestoredStopRig.login
import io.silencelen.andvari.core.app.engine.RestoredStopRig.signInAgain
import io.silencelen.andvari.core.app.engine.RestoredStopRig.signUp
import io.silencelen.andvari.core.app.engine.RestoredStopRig.stoppedThroughCourse
import io.silencelen.andvari.core.app.engine.RestoredStopRig.unlock
import io.silencelen.andvari.core.app.engine.RestoredStopRig.writeMark
import io.silencelen.andvari.core.client.items.ItemStore
import io.silencelen.andvari.core.client.net.NoAnswerKind
import io.silencelen.andvari.core.client.net.WireResult
import io.silencelen.andvari.core.client.session.SessionKeeper
import io.silencelen.andvari.core.crypto.createCryptoProvider
import io.silencelen.andvari.core.model.wire.WireRoute
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * A copy at rest whose mark of a stop cannot be read is never let go without its person's question, and a stopped copy
 * whose file cannot be opened never opens as one that is not stopped: "Forget this server" asks about another account's
 * copy whose mark cannot be read; a road that is not a stop's own end (a sign-out beside the copy, a sign-in, the record
 * of an end at a start) deletes no copy whose mark cannot be read; and an unlock over a copy whose mark says that it
 * stopped, but whose file cannot be opened or read, fails. Their neighbours stay as they were.
 */
class EngineUnreadableStopEndsTest {
    private val crypto = createCryptoProvider()

    private val allowed = setOf(WireRoute.ACCOUNT_KEYS, WireRoute.ACCOUNT_RECOVERY_REQUESTS, WireRoute.REFRESH, WireRoute.LOGOUT, WireRoute.END_SESSION)

    /** The routes asked through the keeper's own client, each answered with no answer. */
    private val asked = listOf(WireRoute.CLIENT_POLICY, WireRoute.ACCOUNT_STATE_GET, WireRoute.ACCOUNT_KEYS, WireRoute.DEVICES, WireRoute.ACCOUNT_RECOVERY_REQUESTS, WireRoute.SYNC)

    private val askedHeld = asked.filter { it in allowed }

    private suspend fun ask(e: Env): List<WireRoute> {
        for (r in asked) e.server.override[r] = WireResult.NoAnswer(NoAnswerKind.TRANSPORT)
        e.server.seen.clear()
        val client = e.app.keeper.clientFor(e.server.origin)
        for (r in asked) client.call(r) { it }
        val seen = e.server.seen.toList()
        for (r in asked) e.server.override.remove(r)
        e.server.seen.clear()
        return seen
    }

    private val other = "11111111-2222-4333-8444-555555555555"

    private fun Env.markOf(name: String): String? = files.caches[name]?.clientState(ItemStore.RESTORED_STOP)
    private fun Env.pendingOf(name: String): Int = assertNotNull(files.caches[name], "the copy is at rest").pending().size

    /** Signed up with the copy at rest open, and another account's copy held at the same server, stopped by its mark where [marked]. */
    private suspend fun withAnotherAccountsCopy(marked: Boolean): Pair<Env, String> {
        val e = RestoredStopRig.env(crypto)
        e.copyAtRest()
        val (origin, _) = e.account()
        e.app.noteHeld(origin, other)
        val name2 = EngineVault.cacheName(e.app, origin, other)
        val c = e.files.open(name2, other)
        if (marked) ItemStore(c).setRestoredStop(5L, 5L + JUMP)
        return e to name2
    }

    /** A copy at rest with "Bank" synced and "Unsent" waiting, locked, stopped by its mark. */
    private suspend fun stoppedWithUnsent(): Env {
        val e = RestoredStopRig.env(crypto)
        e.copyAtRest()
        e.server.down = true
        assertEquals(ActionResult.Ok, assertNotNull(e.app.content).saveLogin(null, login("Unsent"), null))
        e.app.lock()
        e.writeMark()
        e.server.down = false
        return e
    }

    /** The app closed with no session kept, the platform's consent off; a new process at its first screen. */
    private fun restartSignedOut(first: Env): Env {
        first.app.close()
        first.secure.set(SessionKeeper.KEY, null)
        first.consent.on = false
        val e = RestoredStopRig.env(crypto, from = first)
        assertEquals(AppPhase.ENTRY, e.app.snapshot.phase)
        return e
    }

    /** A copy at rest (stopped through its own course where [stopped]), locked, and the app started again into the lock screen. */
    private fun restartedLocked(stopped: Boolean, consentOn: Boolean): Env = runBlocking {
        val before = RestoredStopRig.env(crypto)
        if (stopped) before.stoppedThroughCourse() else before.copyAtRest()
        before.app.lock()
        before.app.close()
        before.consent.on = consentOn
        val e = RestoredStopRig.env(crypto, from = before)
        assertEquals(AppPhase.LOCKED, e.app.snapshot.phase)
        e
    }

    /** The account's own stopped copy, open at rest, stopped, with [pending] changes waiting; its sign-out's check asks. */
    private fun Env.assertStoppedCopyOpenAndAsked(name: String, pending: Int, what: String) {
        val v = assertNotNull(app.vault, "$what: a vault is open")
        assertTrue(v.keptAtRest && v.items.stoppedAtJump, "$what: the stopped copy itself is open, stopped")
        assertEquals(pending, pendingOf(name), "$what: its waiting change is still in the copy")
        val check = assertNotNull(app.signOutCheck(), "$what: check")
        assertTrue(check.restoredStop, "$what: the sign-out's check asks about the stopped copy")
        assertEquals(pending, check.unsentChanges, "$what: and counts what waits")
    }

    // ---- "Forget this server" over another account's copy ----

    /**
     * Another account's copy at the same server whose mark cannot be read counts as a stop: the check asks, cannot count
     * and offers a backup file of the kept account's open vault only; the first call deletes nothing; the confirmation
     * deletes it, the mark still unreadable.
     */
    @Test fun forgettingTheServerAsksAboutAnotherAccountsCopyWhoseMarkCannotBeRead() = runBlocking<Unit> {
        val (e, name2) = withAnotherAccountsCopy(marked = true)
        val own = e.cacheName()
        e.files.unreadable += name2
        val fc = assertNotNull(e.app.instance.forgetServerCheck(assertNotNull(e.app.snapshot.instance)))
        assertTrue(fc.restoredStop, "the check counts the unreadable mark as a stop")
        assertNull(fc.unsentChanges, "it cannot count")
        assertTrue(fc.backupOffered, "the kept account's open vault is offered as a backup file; the other copy gets none")
        assertEquals(PlainResult.UNSENT_NOT_CONFIRMED, e.app.instance.forgetServer(assertNotNull(e.app.snapshot.instance)))
        assertFalse(name2 in e.files.deleted, "the other account's copy is not deleted")
        assertNotNull(e.files.caches[name2], "it stays at rest")
        assertFalse(own in e.files.deleted, "nor is the kept account's own copy")
        assertEquals(AppPhase.UNLOCKED, e.app.snapshot.phase)
        val confirm = assertNotNull(e.app.instance.forgetServerCheck(assertNotNull(e.app.snapshot.instance)))
        assertEquals(PlainResult.DONE, e.app.instance.forgetServerConfirmed(confirm))
        assertTrue(name2 in e.files.deleted, "the confirmation, a stop's own end, deletes it with its mark unreadable")
        assertEquals(AppPhase.ENTRY, e.app.snapshot.phase)
    }

    /**
     * The twin: another account's copy whose mark reads "not stopped" is not asked about as a stop; what waits in it cannot
     * be counted here, so the forgetting asks about that, and the confirmation forgets it.
     */
    @Test fun anotherAccountsCopyThatIsNotStoppedIsForgottenOnTheConfirmation() = runBlocking<Unit> {
        val (e, name2) = withAnotherAccountsCopy(marked = false)
        val fc = assertNotNull(e.app.instance.forgetServerCheck(assertNotNull(e.app.snapshot.instance)))
        assertFalse(fc.restoredStop, "not asked about as a stop")
        assertNull(fc.unsentChanges, "what waits in it cannot be counted here")
        assertEquals(PlainResult.UNSENT_NOT_CONFIRMED, e.app.instance.forgetServer(assertNotNull(e.app.snapshot.instance)))
        assertFalse(name2 in e.files.deleted, "nothing goes unasked")
        assertEquals(PlainResult.DONE, e.app.instance.forgetServerConfirmed(fc))
        assertTrue(name2 in e.files.deleted, "the other account's copy goes")
        assertEquals(AppPhase.ENTRY, e.app.snapshot.phase)
    }

    /** The twin: the kept account's own copy, locked, whose mark cannot be read is asked about, as before. */
    @Test fun theKeptAccountsOwnCopyWhoseMarkCannotBeReadIsAskedAbout() = runBlocking<Unit> {
        val e = restartedLocked(stopped = false, consentOn = false)
        val name = e.cacheName()
        e.files.unreadable += name
        val fc = assertNotNull(e.app.instance.forgetServerCheck(assertNotNull(e.app.snapshot.instance)))
        assertTrue(fc.restoredStop, "asked")
        assertEquals(PlainResult.UNSENT_NOT_CONFIRMED, e.app.instance.forgetServer(assertNotNull(e.app.snapshot.instance)))
        assertFalse(name in e.files.deleted, "nothing is deleted unasked")
    }

    // ---- a road that is not a stop's own end ----

    /**
     * The vault in memory beside the account's own stopped copy (the platform hands no file); the mark cannot be read at
     * the sign-out: the sign-out asks first (the copy may be a stopped one) and the copy stays with its waiting change.
     * Once the mark reads again, a sign-out beside it ends the session and leaves the stopped copy at rest; at the next
     * sign-in that reads the mark, the stopped copy opens at rest and its sign-out asks.
     */
    @Test fun aMarkUnreadableAtTheSignOutBesideTheCopyDeletesNothing() = runBlocking<Unit> {
        val first = stoppedWithUnsent()
        val name = first.cacheName()
        val e = restartSignedOut(first)
        e.files.memoryOnly = true
        assertEquals(SignInAnswer.DONE, e.signInAgain())
        val check = assertNotNull(e.app.signOutCheck())
        e.files.deleted.clear()
        e.files.unreadable += name
        assertEquals(PlainResult.UNSENT_NOT_CONFIRMED, e.app.signOutConfirmed(check), "the sign-out asks first")
        assertFalse(name in e.files.deleted, "the stopped copy is not deleted by a sign-out not its own")
        e.files.unreadable -= name
        assertNotNull(e.markOf(name), "it stays with its mark")
        assertEquals(1, e.pendingOf(name), "and with its waiting change")
        assertEquals(PlainResult.DONE, e.app.signOutConfirmed(assertNotNull(e.app.signOutCheck())), "the mark read again: the sign-out beside it is done")
        assertFalse(name in e.files.deleted, "and the stopped copy stays at rest")
        e.files.memoryOnly = false
        assertEquals(SignInAnswer.DONE, e.signInAgain())
        e.assertStoppedCopyOpenAndAsked(name, 1, "the next sign-in")
    }

    /** The twin: the same sign-out where the mark reads "not stopped" deletes the copy, as before. */
    @Test fun theSameSignOutWhereTheMarkSaysNotStoppedDeletesTheCopy() = runBlocking<Unit> {
        val first = stoppedWithUnsent()
        val name = first.cacheName()
        val e = restartSignedOut(first)
        e.files.memoryOnly = true
        assertEquals(SignInAnswer.DONE, e.signInAgain())
        val check = assertNotNull(e.app.signOutCheck())
        assertNotNull(e.files.caches[name]).setClientState(ItemStore.RESTORED_STOP, null)
        e.files.deleted.clear()
        assertEquals(PlainResult.DONE, e.app.signOutConfirmed(check))
        assertTrue(name in e.files.deleted, "the copy that is not stopped goes with its sign-out")
    }

    /** The twin: a stop's own end, confirmed, deletes a stopped copy whose mark cannot be read at that moment. */
    @Test fun aStopsOwnEndConfirmedDeletesACopyWhoseMarkCannotBeRead() = runBlocking<Unit> {
        val e = restartedLocked(stopped = true, consentOn = true)
        val name = e.cacheName()
        e.files.unreadable += name
        val check = assertNotNull(e.app.signOutCheck())
        assertTrue(check.restoredStop, "the check asks")
        assertEquals(PlainResult.DONE, e.app.signOutConfirmed(check))
        assertTrue(name in e.files.deleted, "the answered sign-out deletes the copy")
    }

    /**
     * The mark cannot be read at the sign-in (the consent off, a policy that allows copies): the stopped copy is not
     * deleted and keeps its waiting change. Once it can be read, the stopped copy opens at rest and its sign-out asks.
     */
    @Test fun aMarkUnreadableAtTheSignInDeletesNothing() = runBlocking<Unit> {
        val first = stoppedWithUnsent()
        val name = first.cacheName()
        val e = restartSignedOut(first)
        e.files.deleted.clear()
        e.files.unreadable += name
        val answer = runCatching { e.signInAgain() }
        e.files.unreadable -= name
        assertFalse(name in e.files.deleted, "the stopped copy is not deleted at a sign-in that could not read its mark ($answer)")
        assertNotNull(e.markOf(name), "it stays with its mark")
        assertEquals(1, e.pendingOf(name), "and with its waiting change")
        runCatching { e.app.lock() }
        e.app.close()
        val again = RestoredStopRig.env(crypto, from = e)
        when (again.app.snapshot.phase) {
            AppPhase.LOCKED -> again.unlock()
            AppPhase.ENTRY -> assertEquals(SignInAnswer.DONE, again.signInAgain())
            else -> error("at ${again.app.snapshot.phase}")
        }
        again.assertStoppedCopyOpenAndAsked(name, 1, "readable again")
    }

    /** The twin: the same sign-in where the mark reads "not stopped" deletes the copy, as before (the consent is off). */
    @Test fun theSameSignInWhereTheMarkSaysNotStoppedDeletesTheCopy() = runBlocking<Unit> {
        val first = RestoredStopRig.env(crypto)
        first.copyAtRest()
        first.app.lock()
        val name = first.cacheName()
        val e = restartSignedOut(first)
        e.files.deleted.clear()
        assertEquals(SignInAnswer.DONE, e.signInAgain())
        assertTrue(name in e.files.deleted, "the copy that is not stopped goes where no copy is kept at rest")
        assertFalse(assertNotNull(e.app.vault).items.stoppedAtJump)
    }

    /**
     * The record of a sign-out found at a start over a copy that is not stopped and whose mark cannot be read: the copy
     * stays, and nothing of that reading is kept, so once the mark can be read it decides (not stopped).
     */
    @Test fun anEndsRecordOverAnUnreadableMarkKeepsTheCopyAndRemembersNothing() = runBlocking<Unit> {
        val b = restartedLocked(stopped = false, consentOn = false)
        val name = b.cacheName()
        val (origin, userId) = b.account()
        b.files.unreadable += name
        b.app.close()
        b.secure.set(SessionKeeper.KEY, null)
        b.state.set(SessionKeeper.OWN_ENDS_KEY, "$origin|$userId|SIGNED_OUT")
        val e = RestoredStopRig.env(crypto, from = b)
        assertFalse(name in e.files.deleted, "the copy whose mark cannot be read stays")
        assertNotNull(e.files.caches[name], "at rest")
        e.files.unreadable -= name
        assertEquals(false, e.app.copyStopOf(origin, userId), "readable again: its own mark decides, nothing was kept of the failed reading")
    }

    // ---- a stopped copy whose file cannot be opened ----

    /**
     * The consent off, the mark reads "stopped", and the copy's file cannot be opened ([openFails]) or the opened copy's
     * own reading fails ([rereadFails]): only the allowed routes leave at the lock screen; the unlock fails; nothing more
     * leaves and nothing is saved at the server; the copy and its mark stay. Once the file opens again, the next start
     * opens the stopped copy at rest, stopped.
     */
    private fun aStoppedCopyThatCannotBeOpened(reread: Boolean) = runBlocking<Unit> {
        val e = restartedLocked(stopped = true, consentOn = false)
        val name = e.cacheName()
        if (reread) e.files.rereadFails = true else e.files.openFails = true
        assertEquals(cardReadFirst(askedHeld), ask(e), "at the lock screen only the allowed routes leave")
        e.cardReadCarriedNothing()
        val pushed = e.server.items.size
        e.server.seen.clear()
        val un = runCatching { e.app.unlock(assertNotNull(e.app.snapshot.locked), STRONG) }
        assertTrue(un.isFailure, "the unlock fails: ${un.getOrNull()}")
        assertNull(e.app.content, "no vault opens")
        runCatching { e.app.content?.saveLogin(null, login("After"), null) }
        runCatching { e.app.content?.syncQuietly() }
        runCatching { e.app.devices.openDevices() }
        val seen = e.server.seen.toList() + ask(e)
        assertEquals(emptyList(), seen.filter { it !in allowed }, "after the unlock nothing more leaves")
        assertEquals(pushed, e.server.items.size, "nothing is saved at the server")
        assertFalse(name in e.files.deleted, "the copy stays")
        assertNotNull(e.markOf(name), "with its mark")
        runCatching { e.app.lock() }
        e.app.close()
        e.files.openFails = false
        e.files.rereadFails = false
        val again = RestoredStopRig.env(crypto, from = e)
        assertEquals(AppPhase.LOCKED, again.app.snapshot.phase)
        assertEquals(VaultUnlockResult.DONE, again.app.unlock(assertNotNull(again.app.snapshot.locked), STRONG))
        val v = assertNotNull(again.app.vault)
        assertTrue(v.keptAtRest && v.items.stoppedAtJump, "the stopped copy opens at rest, stopped")
        assertEquals(emptyList(), ask(again).filter { it !in allowed })
    }

    @Test fun aStoppedCopyWhoseFileCannotBeOpenedFailsTheUnlock() = aStoppedCopyThatCannotBeOpened(reread = false)

    @Test fun aStoppedCopyWhoseFileCannotBeReadAgainFailsTheUnlock() = aStoppedCopyThatCannotBeOpened(reread = true)

    /**
     * The twin: a copy that is not stopped and cannot be opened, the consent off, behaves as today: its mark says not
     * stopped, so the unlock opens in memory, free. The copy at rest stays: whether it holds changes never sent cannot
     * be told while it cannot be opened, so it is not deleted for want of them.
     */
    @Test fun aCopyNotStoppedThatCannotBeOpenedBehavesAsBefore() = runBlocking<Unit> {
        val e = restartedLocked(stopped = false, consentOn = false)
        val name = e.cacheName()
        e.files.openFails = true
        assertEquals(cardReadFirst(asked), ask(e), "at the lock screen every route asked leaves")
        e.cardReadCarriedNothing()
        e.unlock()
        val v = assertNotNull(e.app.vault)
        assertFalse(v.keptAtRest || v.items.stoppedAtJump, "in memory, not stopped")
        assertFalse(name in e.files.deleted, "the copy at rest stays: what waits in it cannot be told")
        e.server.seen.clear()
        assertEquals(ActionResult.Ok, assertNotNull(e.app.content).syncQuietly())
        assertTrue(WireRoute.SYNC in e.server.seen, "it syncs")
    }

    /** The twin: a device that holds no copy is not held where every opening fails. */
    @Test fun aDeviceThatHoldsNoCopyIsNotHeldWhereOpeningsFail() = runBlocking<Unit> {
        val e = RestoredStopRig.env(crypto)
        e.consent.on = false
        e.files.openFails = true
        e.signUp()
        e.server.seen.clear()
        assertEquals(ActionResult.Ok, assertNotNull(e.app.content).saveLogin(null, login("Bank"), null))
        assertEquals(ActionResult.Ok, assertNotNull(e.app.content).syncQuietly())
        assertTrue(WireRoute.SYNC in e.server.seen && WireRoute.PUSH in e.server.seen, "the vault syncs and saves: ${e.server.seen}")
        assertNull(e.cache(), "no file is there")
    }
}
