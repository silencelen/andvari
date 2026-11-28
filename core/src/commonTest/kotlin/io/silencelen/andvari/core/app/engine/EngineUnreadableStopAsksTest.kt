package io.silencelen.andvari.core.app.engine

import io.silencelen.andvari.core.app.ActionResult
import io.silencelen.andvari.core.app.AppPhase
import io.silencelen.andvari.core.app.ForgetEarlierResult
import io.silencelen.andvari.core.app.PlainResult
import io.silencelen.andvari.core.app.SignInAnswer
import io.silencelen.andvari.core.app.engine.RestoredStopRig.EMAIL
import io.silencelen.andvari.core.app.engine.RestoredStopRig.Env
import io.silencelen.andvari.core.app.engine.RestoredStopRig.account
import io.silencelen.andvari.core.app.engine.RestoredStopRig.cacheName
import io.silencelen.andvari.core.app.engine.RestoredStopRig.copyAtRest
import io.silencelen.andvari.core.app.engine.RestoredStopRig.login
import io.silencelen.andvari.core.app.engine.RestoredStopRig.signInAgain
import io.silencelen.andvari.core.app.engine.RestoredStopRig.signUp
import io.silencelen.andvari.core.app.engine.RestoredStopRig.stoppedByMark
import io.silencelen.andvari.core.app.engine.RestoredStopRig.stoppedThroughCourse
import io.silencelen.andvari.core.app.engine.RestoredStopRig.writeMark
import io.silencelen.andvari.core.client.session.SessionKeeper
import io.silencelen.andvari.core.crypto.createCryptoProvider
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Where this device cannot read a copy's mark of a stop, it asks as it does over a stop: the sign-out beside a vault in
 * memory, the sign-out's own reading with no vault open, and the confirmation of forgetting an earlier account. The ends
 * the person confirmed (the sign-out's, "Keep me signed in" off, "Forget this server") delete such a copy. A copy whose
 * mark reads "not stopped" goes as before.
 */
class EngineUnreadableStopAsksTest {
    private val crypto = createCryptoProvider()

    private fun Env.desktop() = assertIs<EngineDesktopAppApi>(app)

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

    /** The app closed with no session kept and the platform's consent off; signed in again with a vault in memory only. */
    private fun besideInMemory(first: Env): Env = runBlocking {
        first.app.close()
        first.secure.set(SessionKeeper.KEY, null)
        first.consent.on = false
        val e = RestoredStopRig.env(crypto, from = first)
        e.files.memoryOnly = true
        assertEquals(SignInAnswer.DONE, e.signInAgain())
        val v = assertNotNull(e.app.vault, "a vault is open")
        assertFalse(v.keptAtRest, "in memory, beside the copy at rest")
        e
    }

    // ---- the sign-out beside a vault in memory ----

    /**
     * The vault in memory beside the account's own copy at rest; its mark cannot be read at the sign-out. The sign-out
     * confirmed on the check shown before asks first and deletes nothing; the check now answers a stop and cannot count;
     * its confirmation, the stop's own end, deletes the copy.
     */
    @Test fun aSignOutBesideAVaultInMemoryAsksWhereTheMarkCannotBeRead() = runBlocking<Unit> {
        val first = stoppedWithUnsent()
        val name = first.cacheName()
        val e = besideInMemory(first)
        val before = assertNotNull(e.app.signOutCheck())
        assertFalse(before.restoredStop, "while the mark reads, the copy beside is not this vault's stop")
        e.files.unreadable += name
        e.files.deleted.clear()
        assertEquals(PlainResult.UNSENT_NOT_CONFIRMED, e.app.signOutConfirmed(before), "the first call asks")
        assertEquals(PlainResult.UNSENT_NOT_CONFIRMED, e.app.signOut(), "a sign-out with no check asks too")
        assertFalse(name in e.files.deleted, "nothing is deleted")
        assertEquals(AppPhase.UNLOCKED, e.app.snapshot.phase, "the session goes on")
        val check = assertNotNull(e.app.signOutCheck())
        assertTrue(check.restoredStop, "the check answers a stop")
        assertNull(check.unsentChanges, "it cannot count what the copy holds")
        assertFalse(check.canSendFirst, "nothing is offered to send first")
        assertEquals(PlainResult.DONE, e.app.signOutConfirmed(check), "the confirmation")
        assertTrue(name in e.files.deleted, "the confirmation, the stop's own end, deletes the copy")
        assertEquals(AppPhase.ENTRY, e.app.snapshot.phase)
    }

    /**
     * The sign-out's own reading with no vault open: the copy, not stopped when its vault closed, cannot be read now. The
     * check (which cannot count) confirmed as it was shown does not end the session over the copy: it asks, and deletes
     * nothing; the next check answers a stop; its confirmation deletes the copy.
     */
    @Test fun aSignOutWithNoVaultOpenAsksWhereTheMarkCannotBeRead() = runBlocking<Unit> {
        val e = RestoredStopRig.env(crypto)
        e.copyAtRest()
        e.app.lock()
        val name = e.cacheName()
        e.files.unreadable += name
        val before = assertNotNull(e.app.signOutCheck())
        assertFalse(before.restoredStop, "the stop as the copy said it at its close")
        assertTrue(before.needsConfirmation, "it cannot count")
        e.files.deleted.clear()
        assertEquals(PlainResult.UNSENT_NOT_CONFIRMED, e.app.signOutConfirmed(before), "the sign-out's own reading asks")
        assertFalse(name in e.files.deleted, "nothing is deleted")
        assertEquals(AppPhase.LOCKED, e.app.snapshot.phase, "the session goes on")
        val check = assertNotNull(e.app.signOutCheck())
        assertTrue(check.restoredStop, "the next check answers a stop")
        assertEquals(PlainResult.DONE, e.app.signOutConfirmed(check))
        assertTrue(name in e.files.deleted, "the confirmation deletes the copy")
    }

    /** The twin: the same sign-out where the mark reads "not stopped" ends at once and deletes the copy, as before. */
    @Test fun theSameSignOutWithNoVaultOpenWhereTheMarkReadsNotStoppedEndsAtOnce() = runBlocking<Unit> {
        val e = RestoredStopRig.env(crypto)
        e.copyAtRest()
        e.app.lock()
        val name = e.cacheName()
        val check = assertNotNull(e.app.signOutCheck())
        assertFalse(check.restoredStop)
        e.files.deleted.clear()
        assertEquals(PlainResult.DONE, e.app.signOutConfirmed(check))
        assertTrue(name in e.files.deleted, "the copy goes")
    }

    // ---- the earlier account's confirmation ----

    /** The earlier account's copy at rest (stopped by its mark where [stopped]); its mark unreadable where [unreadable]. */
    private suspend fun earlierAccountConfirmation(stopped: Boolean, unreadable: Boolean) {
        val first = RestoredStopRig.env(crypto)
        if (stopped) first.stoppedByMark() else first.copyAtRest()
        val name = first.cacheName()
        val account = first.account()
        first.app.lock()
        first.app.close()
        first.secure.set(SessionKeeper.KEY, null)
        val e = RestoredStopRig.env(crypto, from = first)
        e.instance.accounts.remove(EMAIL)
        RestoredStopRig.env(crypto, from = e, otherDevice = true).signUp()
        assertEquals(SignInAnswer.IDENTITY_FAULT, e.signInAgain())
        if (unreadable) e.files.unreadable += name
        assertTrue(e.app.entry.askToForgetEarlierAccount(assertNotNull(e.app.snapshot.earlierAccount)))
        val confirm = assertNotNull(e.app.snapshot.earlierAccount)
        assertTrue(confirm.keptCopy, "the confirmation names the copy")
        assertEquals(stopped || unreadable, confirm.restoredStop, "the confirmation carries the stop (stopped=$stopped, unreadable=$unreadable)")
        assertEquals(ForgetEarlierResult.FORGOTTEN, e.app.entry.forgetEarlierAccount(confirm))
        assertTrue(name in e.files.deleted, "the copy goes")
        assertFalse(account in e.app.heldCopies(), "and the account is let go")
    }

    /** A copy whose mark cannot be read: the confirmation carries the stop. */
    @Test fun theEarlierAccountsConfirmationCarriesTheStopWhereTheMarkCannotBeRead() = runBlocking<Unit> {
        earlierAccountConfirmation(stopped = true, unreadable = true)
    }

    /** The twins: a copy whose mark reads "not stopped" is confirmed with no stop; one that reads "stopped", with it. */
    @Test fun theEarlierAccountsConfirmationWhereTheMarkReadsIsAsBefore() = runBlocking<Unit> {
        earlierAccountConfirmation(stopped = false, unreadable = false)
        earlierAccountConfirmation(stopped = true, unreadable = false)
    }

    // ---- the ends the person confirmed ----

    /** "Keep me signed in" off, confirmed while locked over a stopped copy whose mark cannot be read: the copy goes. */
    @Test fun theKeepOffConfirmationDeletesACopyWhoseMarkCannotBeRead() = runBlocking<Unit> {
        val before = RestoredStopRig.env(crypto, desktop = true)
        before.stoppedThroughCourse()
        before.app.lock()
        before.app.close()
        val e = RestoredStopRig.env(crypto, from = before, desktop = true)
        assertEquals(AppPhase.LOCKED, e.app.snapshot.phase)
        val name = e.cacheName()
        e.files.unreadable += name
        val ask = assertNotNull(e.desktop().keepOffCheck(), "the question is asked")
        assertEquals(PlainResult.DONE, e.desktop().keepOffConfirmed(ask))
        assertTrue(name in e.files.deleted, "the confirmed end deletes the copy")
    }

    /** "Forget this server", confirmed over the kept account's own copy whose mark cannot be read: the copy goes. */
    @Test fun theForgetServerConfirmationDeletesTheOwnCopyWhoseMarkCannotBeRead() = runBlocking<Unit> {
        val before = RestoredStopRig.env(crypto)
        before.copyAtRest()
        before.app.lock()
        before.app.close()
        before.consent.on = false
        val e = RestoredStopRig.env(crypto, from = before)
        assertEquals(AppPhase.LOCKED, e.app.snapshot.phase)
        val name = e.cacheName()
        e.files.unreadable += name
        assertEquals(PlainResult.UNSENT_NOT_CONFIRMED, e.app.instance.forgetServer(assertNotNull(e.app.snapshot.instance)))
        assertFalse(name in e.files.deleted, "nothing unasked")
        val confirm = assertNotNull(e.app.instance.forgetServerCheck(assertNotNull(e.app.snapshot.instance)))
        assertTrue(confirm.restoredStop, "asked as a stop")
        assertEquals(PlainResult.DONE, e.app.instance.forgetServerConfirmed(confirm))
        assertTrue(name in e.files.deleted, "the confirmed end deletes the copy")
    }
}
