package io.silencelen.andvari.core.app.engine

import io.silencelen.andvari.core.app.ActionResult
import io.silencelen.andvari.core.app.AppPhase
import io.silencelen.andvari.core.app.CopyKey
import io.silencelen.andvari.core.app.PlainResult
import io.silencelen.andvari.core.app.SignInAnswer
import io.silencelen.andvari.core.app.engine.RestoredStopRig.Env
import io.silencelen.andvari.core.app.engine.RestoredStopRig.JUMP
import io.silencelen.andvari.core.app.engine.RestoredStopRig.cacheName
import io.silencelen.andvari.core.app.engine.RestoredStopRig.copyAtRest
import io.silencelen.andvari.core.app.engine.RestoredStopRig.jumpNow
import io.silencelen.andvari.core.app.engine.RestoredStopRig.login
import io.silencelen.andvari.core.app.engine.RestoredStopRig.mark
import io.silencelen.andvari.core.app.engine.RestoredStopRig.signInAgain
import io.silencelen.andvari.core.app.engine.RestoredStopRig.stoppedByMark
import io.silencelen.andvari.core.app.engine.RestoredStopRig.stoppedThroughCourse
import io.silencelen.andvari.core.app.engine.RestoredStopRig.unlock
import io.silencelen.andvari.core.app.engine.RestoredStopRig.writeMark
import io.silencelen.andvari.core.client.pin.PinState
import io.silencelen.andvari.core.crypto.createCryptoProvider
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

/**
 * The sign-out of a copy stopped at a jump of the server's change counter asks about the backup file first (decided on
 * 23 November 2026), also with nothing waiting to be sent; confirmed, it ends the stop: the copy and its mark go, and the
 * device keeps its pin and the account's trust records, so the next sign-in starts a copy that is not stopped.
 */
class EngineRestoredStopSignOutTest {
    private val crypto = createCryptoProvider()

    /** The account's trust records in the device state: its state copy, its vault logs, its identity record. */
    private fun Env.trustRecords(userId: String): List<String> = state.keys().filter { k ->
        listOf("ovh.acct|", "ovh.log|", "ovh.identity|").any { k.startsWith(it) } && userId in k
    }.sorted()

    /**
     * The confirmed sign-out of a stopped copy: done; the copy and its mark go; the pin and the trust records stay; the next
     * sign-in starts at cursor 0 although the server answers far above it, is not stopped, and holds the server's items.
     */
    private suspend fun Env.confirmedSignOutEndsTheStop(check: io.silencelen.andvari.core.app.SignOutCheck) {
        val (origin, userId) = assertNotNull(app.keeper.session).let { it.origin to it.userId }
        val name = cacheName()
        val records = trustRecords(userId)
        assertTrue(records.any { it.startsWith("ovh.acct|") }, "the account's state records are there: $records")
        assertEquals(PlainResult.DONE, app.signOutConfirmed(check))
        assertEquals(AppPhase.ENTRY, app.snapshot.phase)
        assertTrue(name in files.deleted, "the copy is deleted")
        assertNull(files.caches[name], "and with it its mark")
        assertIs<PinState.Pinned>(app.trust.pinState(origin), "the pin stays")
        assertEquals(records, trustRecords(userId), "the account's trust records stay")

        // The next sign-in: the server answers far above 0, as a restored server's jump does.
        server.rev += JUMP
        assertTrue(server.rev > JUMP, "the server's number is far above 0")
        val since = server.pulledSince.size
        assertEquals(SignInAnswer.DONE, signInAgain())
        assertEquals(AppPhase.UNLOCKED, app.snapshot.phase)
        assertEquals(ActionResult.Ok, assertNotNull(app.content).syncQuietly())
        assertEquals(0L, server.pulledSince.drop(since).first(), "the new copy pulled from 0")
        val v = assertNotNull(app.vault)
        assertFalse(v.items.stoppedAtJump, "the new copy is not stopped")
        assertFalse(v.items.halted)
        assertNull(mark())
        assertEquals(listOf("Bank"), assertNotNull(app.content).state.items.map { it.name }, "it holds the server's items")
        assertEquals(emptyList(), assertNotNull(app.snapshot.account).restoredStop)
        val after = assertNotNull(app.signOutCheck())
        assertFalse(after.restoredStop)
        assertNull(after.restoredLine)
    }

    /**
     * An open stopped copy with nothing waiting: the check asks about the backup file, "Sign out" without the confirmation
     * deletes nothing, and the confirmed one ends the stop. Before, the check asked nothing and the sign-out deleted the
     * copy at once.
     */
    @Test fun theSignOutOfAStoppedCopyWithNothingWaitingAsksAboutTheBackupFileFirst() = runBlocking<Unit> {
        val e = RestoredStopRig.env(crypto)
        e.stoppedByMark()
        val a = e.app
        e.files.deleted.clear()
        val check = assertNotNull(a.signOutCheck())
        assertEquals(0, check.unsentChanges, "nothing waits")
        assertTrue(check.restoredStop)
        assertTrue(check.needsConfirmation)
        assertEquals(CopyKey.RESTORED_KEEP_SAVES, check.restoredLine?.key)
        assertNull(check.line, "no count to say")
        assertFalse(check.canSendFirst)
        assertSame(check, a.signOutCheck(), "the same check while what it says holds")

        assertNotNull(e.mark(), "before: the copy is there with its mark")
        assertEquals(PlainResult.UNSENT_NOT_CONFIRMED, a.signOut())
        assertNotNull(e.mark(), "after: still there with its mark")
        assertEquals(emptyList(), e.files.deleted, "nothing deleted")
        assertEquals(AppPhase.UNLOCKED, a.snapshot.phase)
        assertNotNull(a.keeper.session, "still signed in")

        e.confirmedSignOutEndsTheStop(check)
    }

    /** The same, after the stop's own course. */
    @Test fun theSameAfterTheStopsOwnCourse() = runBlocking<Unit> {
        val e = RestoredStopRig.env(crypto)
        e.stoppedThroughCourse()
        e.files.deleted.clear()
        val check = assertNotNull(e.app.signOutCheck())
        assertEquals(0, check.unsentChanges)
        assertTrue(check.needsConfirmation)
        assertEquals(CopyKey.RESTORED_KEEP_SAVES, check.restoredLine?.key)
        assertEquals(PlainResult.UNSENT_NOT_CONFIRMED, e.app.signOut())
        assertNotNull(e.mark())
        assertEquals(emptyList(), e.files.deleted)
        e.confirmedSignOutEndsTheStop(check)
    }

    /**
     * A stopped copy with one change waiting: the count's line and the backup question; "Try sending them first" is not
     * offered, since a stopped copy sends nothing.
     */
    @Test fun aStoppedCopyWithOneChangeWaitingSaysTheCountAndOffersNoSendingFirst() = runBlocking<Unit> {
        val e = RestoredStopRig.env(crypto)
        e.copyAtRest()
        e.server.down = true
        assertEquals(ActionResult.Ok, assertNotNull(e.app.content).saveLogin(null, login("Shop"), null))
        e.app.lock()
        e.writeMark()
        e.server.down = false
        e.unlock()
        val check = assertNotNull(e.app.signOutCheck())
        assertEquals(1, check.unsentChanges)
        assertEquals(CopyKey.RESTORED_UNSENT_ONE, check.line?.key, "the stopped copy's count, for one change")
        assertEquals(CopyKey.RESTORED_KEEP_SAVES, check.restoredLine?.key)
        assertFalse(check.canSendFirst)
        assertNull(check.sendFirstLabel)
        assertEquals(PlainResult.UNSENT_NOT_CONFIRMED, e.app.signOut())
        assertEquals(PlainResult.DONE, e.app.signOutConfirmed(check))
    }

    /** A copy that is not stopped asks as before: no backup question; the count and "send first" as they were. */
    @Test fun aCopyThatIsNotStoppedAsksAsBefore() = runBlocking<Unit> {
        val e = RestoredStopRig.env(crypto)
        e.copyAtRest()
        val none = assertNotNull(e.app.signOutCheck())
        assertFalse(none.restoredStop)
        assertNull(none.restoredLine)
        assertFalse(none.needsConfirmation, "nothing waits: no question")
        e.server.down = true
        assertEquals(ActionResult.Ok, assertNotNull(e.app.content).saveLogin(null, login("Shop"), null))
        val one = assertNotNull(e.app.signOutCheck())
        assertFalse(one.restoredStop)
        assertNull(one.restoredLine)
        assertEquals(1, one.unsentChanges)
        assertTrue(one.canSendFirst)
        assertEquals(CopyKey.SIGN_OUT_SEND_FIRST, one.sendFirstLabel?.key)
    }

    /** A check handed out before the stop and confirmed after it is refused: the copy stays, and the new check asks. */
    @Test fun aCheckTakenBeforeTheStopAndConfirmedAfterItIsRefused() = runBlocking<Unit> {
        val e = RestoredStopRig.env(crypto)
        e.copyAtRest()
        val before = assertNotNull(e.app.signOutCheck())
        assertFalse(before.needsConfirmation)
        e.jumpNow()
        e.files.deleted.clear()
        assertEquals(PlainResult.UNSENT_NOT_CONFIRMED, e.app.signOutConfirmed(before))
        assertNotNull(e.mark(), "the copy stays with its mark")
        assertEquals(emptyList(), e.files.deleted)
        val now = assertNotNull(e.app.signOutCheck())
        assertTrue(now.restoredStop)
        assertEquals(CopyKey.RESTORED_KEEP_SAVES, now.restoredLine?.key)
        assertEquals(PlainResult.DONE, e.app.signOutConfirmed(now))
    }
}
