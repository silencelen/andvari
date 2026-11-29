package io.silencelen.andvari.core.app.engine

import io.silencelen.andvari.core.app.ActionResult
import io.silencelen.andvari.core.app.AppPhase
import io.silencelen.andvari.core.app.CopyKey
import io.silencelen.andvari.core.app.DeletionResult
import io.silencelen.andvari.core.app.ForgetEarlierResult
import io.silencelen.andvari.core.app.ForgetUnknownDeletion
import io.silencelen.andvari.core.app.PlainResult
import io.silencelen.andvari.core.app.SaveQueued
import io.silencelen.andvari.core.app.content.ContentCapture
import io.silencelen.andvari.core.app.SignInAnswer
import io.silencelen.andvari.core.app.engine.RestoredStopRig.EMAIL
import io.silencelen.andvari.core.app.engine.RestoredStopRig.Env
import io.silencelen.andvari.core.app.engine.RestoredStopRig.JUMP
import io.silencelen.andvari.core.app.engine.RestoredStopRig.STRONG
import io.silencelen.andvari.core.app.engine.RestoredStopRig.account
import io.silencelen.andvari.core.app.engine.RestoredStopRig.cacheName
import io.silencelen.andvari.core.app.engine.RestoredStopRig.copyAtRest
import io.silencelen.andvari.core.app.engine.RestoredStopRig.jumpNow
import io.silencelen.andvari.core.app.engine.RestoredStopRig.jumpWhileHeld
import io.silencelen.andvari.core.app.engine.RestoredStopRig.mark
import io.silencelen.andvari.core.app.engine.RestoredStopRig.signInAgain
import io.silencelen.andvari.core.app.engine.RestoredStopRig.signUp
import io.silencelen.andvari.core.app.engine.RestoredStopRig.stoppedByMark
import io.silencelen.andvari.core.client.items.ItemStore
import io.silencelen.andvari.core.client.net.NoAnswerKind
import io.silencelen.andvari.core.client.net.WireResult
import io.silencelen.andvari.core.client.pin.PinState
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
 * The other ends of a copy stopped at a jump of the server's change counter. "Forget this server" deletes the copy with
 * its mark, asking nothing. The deletion of the account its server confirmed, the forgetting of an earlier account this
 * device holds a stopped copy of, and the forgetting after a deletion whose outcome is not known are each a stop's own end
 * too, made only from the person's own confirmation (decided on 26 November 2026): the stopped copy goes with its mark,
 * and nothing is left at rest that no screen leads to. The deletion itself is not sent over a stopped copy: its end of a
 * stop is reached where its request left before the stop came.
 */
class EngineRestoredStopOtherEndsTest {
    private val crypto = createCryptoProvider()

    private fun Env.recordsOf(userId: String): List<String> = state.keys().filter { k ->
        listOf("ovh.acct|", "ovh.log|", "ovh.identity|").any { k.startsWith(it) } && userId in k
    }.sorted()

    private fun Env.deletionPlanned() {
        val personal = assertNotNull(app.keeper.established?.account?.personalVaultId)
        server.override[WireRoute.ACCOUNT_DELETE_PREVIEW] = WireResult.Ok(
            """{"blockers":[],"deletedVaults":["$personal"],"leftVaults":[],"memberships":[],"totpRequired":false}""", 200)
    }

    /**
     * "Forget this server" on a stopped copy: asked as the sign-out asks (decided on 26 November 2026), then confirmed,
     * nothing sent; the copy and its mark go with the pin and the account's trust records; the next sign-in there starts
     * a copy that is not stopped, although the server answers far above 0.
     */
    @Test fun forgetThisServerOnAStoppedCopyDeletesItAndTheNextSignInIsNotStopped() = runBlocking<Unit> {
        val e = RestoredStopRig.env(crypto)
        e.stoppedByMark()
        val (origin, userId) = e.account()
        val name = e.cacheName()
        assertNotNull(e.mark(), "before: the copy with its mark")
        assertTrue(e.recordsOf(userId).isNotEmpty(), "before: the account's trust records")
        e.files.deleted.clear()
        val sent = e.server.seen.size
        assertEquals(PlainResult.UNSENT_NOT_CONFIRMED, e.app.instance.forgetServer(assertNotNull(e.app.snapshot.instance)))
        assertNotNull(e.mark(), "unconfirmed: the copy stays")
        val check = assertNotNull(e.app.instance.forgetServerCheck(assertNotNull(e.app.snapshot.instance)))
        assertEquals(PlainResult.DONE, e.app.instance.forgetServerConfirmed(check))
        assertEquals(sent, e.server.seen.size, "nothing was sent to that server")
        assertTrue(name in e.files.deleted)
        assertNull(e.files.caches[name], "the copy and its mark are gone")
        assertEquals(PinState.None, e.app.trust.pinState(origin), "the pin goes")
        assertEquals(emptyList(), e.recordsOf(userId), "the trust records go")

        e.server.rev += JUMP
        val since = e.server.pulledSince.size
        assertEquals(SignInAnswer.DONE, e.signInAgain())
        assertEquals(ActionResult.Ok, assertNotNull(e.app.content).syncQuietly())
        assertEquals(0L, e.server.pulledSince.drop(since).first(), "the new copy pulled from 0")
        assertFalse(assertNotNull(e.app.vault).items.stoppedAtJump, "not stopped")
        assertEquals(emptyList(), assertNotNull(e.app.snapshot.account).restoredStop)
    }

    /**
     * The deletion of the account over a stopped copy is not sent: it is a write that cannot be taken back, to a server
     * this device judged put back from a backup (decided on 26 November 2026; the person's way is to sign out, sign in
     * again, then delete). Its screen answers the stopped server's refusal, nothing of the deletion leaves, nothing is
     * deleted, and the copy stays stopped and held.
     */
    @Test fun overAStoppedCopyTheDeletionIsRefusedAndNothingLeaves() = runBlocking<Unit> {
        val e = RestoredStopRig.env(crypto)
        e.stoppedByMark()
        val account = e.account()
        e.files.deleted.clear()
        e.deletionPlanned()
        e.server.override[WireRoute.ACCOUNT_DELETE] = WireResult.Ok("""{"deletedAt":1}""", 200)
        val sent = e.server.seen.size
        assertEquals(PlainResult.SERVER_STOPPED, e.app.settings.openDeletion(), "the stopped server's refusal")
        val left = e.server.seen.drop(sent)
        assertTrue(WireRoute.ACCOUNT_DELETE_PREVIEW !in left && WireRoute.ACCOUNT_DELETE !in left, "nothing of the deletion leaves: $left")
        assertEquals(AppPhase.UNLOCKED, e.app.snapshot.phase)
        assertEquals(emptyList(), e.files.deleted, "nothing is deleted")
        assertNotNull(e.mark(), "the copy stays stopped")
        assertTrue(assertNotNull(e.app.vault).items.stoppedAtJump, "and open as stopped")
        assertTrue(account in e.app.heldCopies(), "the account stays held")
    }

    /**
     * The deletion of the account confirmed by its server, whose request left before the copy stopped (the copy met the
     * jump at a pull of its own while the server held the deletion): a stop's own end, made from the deletion the person
     * confirmed. It asks nothing (its stop came after its question, and its keys are gone with it): the copy and its mark
     * go, and the account is no longer held. The twin, in a bed of its own first: a deletion whose outcome is not known
     * ends nothing, and the copy that stopped meanwhile stays with its mark.
     */
    @Test fun aDeletionConfirmedBeforeTheStopArrivedEndsTheStoppedCopy() = runBlocking<Unit> {
        val twin = RestoredStopRig.env(crypto)
        twin.copyAtRest()
        twin.files.deleted.clear()
        twin.deletionPlanned()
        twin.server.override[WireRoute.ACCOUNT_DELETE] = WireResult.NoAnswer(NoAnswerKind.TRANSPORT)
        twin.jumpWhileHeld(WireRoute.ACCOUNT_DELETE)
        assertEquals(PlainResult.DONE, twin.app.settings.openDeletion())
        assertEquals(DeletionResult.OUTCOME_UNKNOWN, twin.app.settings.deleteAccount(assertNotNull(twin.app.snapshot.account?.deletion), EMAIL, STRONG, null))
        assertEquals(emptyList(), twin.files.deleted, "twin: an unknown outcome deletes nothing")
        assertNotNull(twin.mark(), "twin: the copy that stopped meanwhile keeps its mark")

        val e = RestoredStopRig.env(crypto)
        e.copyAtRest()
        val name = e.cacheName()
        val account = e.account()
        e.files.deleted.clear()
        e.deletionPlanned()
        e.server.override[WireRoute.ACCOUNT_DELETE] = WireResult.Ok("""{"deletedAt":1}""", 200)
        e.jumpWhileHeld(WireRoute.ACCOUNT_DELETE)
        assertEquals(PlainResult.DONE, e.app.settings.openDeletion())
        assertEquals(DeletionResult.DONE, e.app.settings.deleteAccount(assertNotNull(e.app.snapshot.account?.deletion), EMAIL, STRONG, null))
        assertTrue(e.server.during.isEmpty(), "the copy met the jump (and took its mark) while the deletion was held")
        assertEquals(AppPhase.ENTRY, e.app.snapshot.phase)
        assertTrue(name in e.files.deleted, "the stopped copy is deleted")
        assertNull(e.files.caches[name], "with its mark")
        assertFalse(account in e.app.heldCopies(), "the account is no longer held")
    }

    /**
     * The forgetting after a deletion whose outcome is not known, on a copy that stopped after it (the deletion is not
     * sent over a stopped copy), offered on the lock screen: its check carries the stop and asks the question about the
     * backup file; confirmed, it is a stop's own end, this device's own act. The copy and its mark go, the account is no
     * longer held, and a login caught beside the copy waits on (the account may still be there). The twin, in the same bed
     * first: another check that says the same is not the one on show, and ends nothing.
     */
    @Test fun theForgettingAfterAnUnknownDeletionOfAStoppedCopyAsksAndEndsTheStop() = runBlocking<Unit> {
        val e = RestoredStopRig.env(crypto)
        e.copyAtRest()
        val name = e.cacheName()
        val account = e.account()
        e.deletionPlanned()
        e.server.override[WireRoute.ACCOUNT_DELETE] = WireResult.NoAnswer(NoAnswerKind.TRANSPORT)
        assertEquals(PlainResult.DONE, e.app.settings.openDeletion())
        assertEquals(DeletionResult.OUTCOME_UNKNOWN, e.app.settings.deleteAccount(assertNotNull(e.app.snapshot.account?.deletion), EMAIL, STRONG, null))
        // The copy meets the jump at its next pull, after the deletion's unknown outcome.
        e.jumpNow()
        e.files.deleted.clear()
        e.app.lock()
        val site = assertNotNull(ContentCapture.appSite("com.example.shop"))
        assertEquals(SaveQueued.QUEUED, ContentCapture.queue(e.queue, crypto, site, "caught@example.com", "caught-pass", e.instance.now))
        val check = assertNotNull(e.app.forgetAfterUnknownDeletionCheck())
        assertTrue(check.restoredStop, "the check carries the stop")
        assertEquals(CopyKey.RESTORED_KEEP_SAVES_FORGET_ACCOUNT, check.restoredLine?.key, "and asks about the backup file")
        assertNull(check.unsentChanges, "locked: it cannot tell")

        val other = ForgetUnknownDeletion(check.email, check.instance, check.origin, check.userId, check.unsentChanges, check.restoredStop)
        assertEquals(PlainResult.STALE, e.app.forgetAfterUnknownDeletion(other), "twin: a check not on show")
        assertEquals(emptyList(), e.files.deleted, "twin: nothing deleted")
        assertNotNull(e.mark(), "twin: the copy keeps its mark")

        assertEquals(PlainResult.DONE, e.app.forgetAfterUnknownDeletion(assertNotNull(e.app.forgetAfterUnknownDeletionCheck())))
        assertTrue(name in e.files.deleted, "the stopped copy is deleted")
        assertNull(e.files.caches[name], "with its mark")
        assertFalse(account in e.app.heldCopies(), "the account is no longer held")
        assertEquals(1, e.queue.entries().size, "the caught login waits on")
    }

    /**
     * "Forget the earlier account on this device", offered for an account whose stopped copy this device holds (its session
     * lost, the account made again under the address): the confirmation carries the stop and says, in a line of its own,
     * that the stopped copy goes; the forgetting is a stop's own end: the copy and its mark go. The twin, in the same bed
     * first: the offer itself, not the confirmation, forgets nothing.
     */
    @Test fun forgettingTheEarlierAccountEndsItsStoppedCopy() = runBlocking<Unit> {
        val first = RestoredStopRig.env(crypto)
        first.stoppedByMark()
        val name = first.cacheName()
        first.app.lock()
        first.app.close()
        first.secure.set(SessionKeeper.KEY, null)
        val e = RestoredStopRig.env(crypto, from = first)
        assertNotNull(e.files.caches[name]?.clientState(ItemStore.RESTORED_STOP), "the stopped copy is held")
        // The account is made again under the address, on another device.
        e.instance.accounts.remove(EMAIL)
        RestoredStopRig.env(crypto, from = e, otherDevice = true).signUp()

        assertEquals(SignInAnswer.IDENTITY_FAULT, e.signInAgain())
        val offer = assertNotNull(e.app.snapshot.earlierAccount)
        assertTrue(offer.keptCopy, "the copy is kept")
        assertTrue(offer.restoredStop, "the offer carries the stop")
        assertNull(offer.unsentChanges, "this device cannot tell, its copy not open")
        e.files.deleted.clear()
        assertEquals(ForgetEarlierResult.NOT_CONFIRMED, e.app.entry.forgetEarlierAccount(offer), "twin: the offer is not the confirmation")
        assertEquals(emptyList(), e.files.deleted, "twin: nothing deleted")
        assertTrue(e.app.entry.askToForgetEarlierAccount(assertNotNull(e.app.snapshot.earlierAccount)))
        val confirm = assertNotNull(e.app.snapshot.earlierAccount)
        assertTrue(confirm.confirmLines.any { it.key == CopyKey.REMADE_ACCOUNT_CONFIRM_STOPPED_COPY }, "a line says that the stopped copy goes")
        val account = (first.server.origin to confirm.earlierUserId)
        assertEquals(ForgetEarlierResult.FORGOTTEN, e.app.entry.forgetEarlierAccount(confirm))
        assertTrue(name in e.files.deleted, "the stopped copy is deleted")
        assertNull(e.files.caches[name], "with its mark")
        assertFalse(account in e.app.heldCopies(), "the account is no longer held")
    }

    /**
     * A confirmation of "Forget the earlier account" shown while its copy was not stopped no longer holds once the copy
     * says it is: nothing is forgotten, and the confirmation is shown again with the stop and its line. That one, confirmed,
     * is the stop's own end. The twin is the first step: the confirmation as shown carries no stop.
     */
    @Test fun aConfirmationShownBeforeTheEarlierAccountsCopyStoppedNoLongerHolds() = runBlocking<Unit> {
        val first = RestoredStopRig.env(crypto)
        first.copyAtRest()
        val name = first.cacheName()
        first.app.lock()
        first.app.close()
        first.secure.set(SessionKeeper.KEY, null)
        val e = RestoredStopRig.env(crypto, from = first)
        e.instance.accounts.remove(EMAIL)
        RestoredStopRig.env(crypto, from = e, otherDevice = true).signUp()

        assertEquals(SignInAnswer.IDENTITY_FAULT, e.signInAgain())
        assertTrue(e.app.entry.askToForgetEarlierAccount(assertNotNull(e.app.snapshot.earlierAccount)))
        val shown = assertNotNull(e.app.snapshot.earlierAccount)
        assertTrue(shown.keptCopy, "the copy is kept")
        assertFalse(shown.restoredStop, "twin: the confirmation as shown carries no stop")
        // The copy at rest now says it stopped (as its item engine writes the mark).
        val cache = assertNotNull(e.files.caches[name])
        ItemStore(cache).setRestoredStop(cache.cursor(), cache.cursor() + JUMP)
        e.files.deleted.clear()

        assertEquals(ForgetEarlierResult.NOT_CONFIRMED, e.app.entry.forgetEarlierAccount(shown), "the confirmation no longer holds")
        assertEquals(emptyList(), e.files.deleted, "nothing is deleted")
        assertNotNull(e.files.caches[name]?.clientState(ItemStore.RESTORED_STOP), "the copy keeps its mark")
        val again = assertNotNull(e.app.snapshot.earlierAccount)
        assertTrue(again.restoredStop, "shown again with the stop")
        assertTrue(again.confirmLines.any { it.key == CopyKey.REMADE_ACCOUNT_CONFIRM_STOPPED_COPY }, "and its line")
        assertEquals(ForgetEarlierResult.FORGOTTEN, e.app.entry.forgetEarlierAccount(again))
        assertTrue(name in e.files.deleted, "the stopped copy is deleted")
    }

    /**
     * A deletion the server confirmed, whose request left before the copy stopped (the copy met the jump while the server
     * held it), cut by a stop of the process just after its mark of a deletion begun: the next start finishes it by its
     * own steps, and the stopped copy goes with its mark, the account no longer held. The twin, in the same bed: a stop at
     * the mark itself (the mark not made) leaves the device as it was, the stopped copy kept and held.
     */
    @Test fun aDeletionAStopCutEndsTheStoppedCopyAtTheNextStart() = runBlocking<Unit> {
        val (twin, twinName, twinAccount) = cutDeletion(afterTheMark = false)
        assertNotNull(twin.files.caches[twinName]?.clientState(ItemStore.RESTORED_STOP), "twin: the stopped copy keeps its mark")
        assertTrue(twinAccount in twin.app.heldCopies(), "twin: and stays held")
        assertEquals(AppPhase.LOCKED, twin.app.snapshot.phase, "twin: its session is kept")

        val (e, name, account) = cutDeletion(afterTheMark = true)
        assertNull(e.state.get(EngineAccountSettings.DELETION_KEY), "the deletion is finished")
        assertTrue(name in e.files.deleted, "the stopped copy is deleted")
        assertNull(e.files.caches[name], "with its mark")
        assertFalse(account in e.app.heldCopies(), "the account is no longer held")
        assertEquals(AppPhase.ENTRY, e.app.snapshot.phase)
    }

    /**
     * A copy that stopped while the server held its confirmed deletion, whose deletion a stop then cut at its mark of a
     * deletion begun ([afterTheMark]: just after it), then a start over the same stores: the new process, the copy's file
     * name and its account.
     */
    private suspend fun cutDeletion(afterTheMark: Boolean): Triple<Env, String, Pair<String, String>> {
        val e = RestoredStopRig.env(crypto)
        e.copyAtRest()
        val name = e.cacheName()
        val account = e.account()
        e.deletionPlanned()
        e.server.override[WireRoute.ACCOUNT_DELETE] = WireResult.Ok("""{"deletedAt":1}""", 200)
        e.jumpWhileHeld(WireRoute.ACCOUNT_DELETE)
        assertEquals(PlainResult.DONE, e.app.settings.openDeletion())
        val screen = assertNotNull(e.app.snapshot.account?.deletion)
        val mark: (String, String?) -> Boolean = { key, value -> key == EngineAccountSettings.DELETION_KEY && value != null }
        if (afterTheMark) e.stop.after = mark else e.stop.at = mark
        runCatching { e.app.settings.deleteAccount(screen, EMAIL, STRONG, null) }
        assertTrue(e.stop.stopped, "the stop cut the deletion")
        assertEquals(afterTheMark, e.state.get(EngineAccountSettings.DELETION_KEY) != null, "its mark")
        assertNotNull(e.mark(), "nothing of the copy is deleted before the start")
        e.files.deleted.clear()
        return Triple(RestoredStopRig.env(crypto, from = e), name, account)
    }
}
