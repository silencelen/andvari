package io.silencelen.andvari.core.app.engine

import io.silencelen.andvari.core.app.AppPhase
import io.silencelen.andvari.core.app.CopyKey
import io.silencelen.andvari.core.app.DeletionResult
import io.silencelen.andvari.core.app.ForgetEarlierResult
import io.silencelen.andvari.core.app.InstanceCardState
import io.silencelen.andvari.core.app.MoveResult
import io.silencelen.andvari.core.app.PlainResult
import io.silencelen.andvari.core.app.SignInAnswer
import io.silencelen.andvari.core.app.SignOutCheck
import io.silencelen.andvari.core.app.engine.RestoredStopRig.EMAIL
import io.silencelen.andvari.core.app.engine.RestoredStopRig.JUMP
import io.silencelen.andvari.core.app.engine.RestoredStopRig.STRONG
import io.silencelen.andvari.core.app.engine.RestoredStopRig.account
import io.silencelen.andvari.core.app.engine.RestoredStopRig.cacheName
import io.silencelen.andvari.core.app.engine.RestoredStopRig.copyAtRest
import io.silencelen.andvari.core.app.engine.RestoredStopRig.jumpWhileHeld
import io.silencelen.andvari.core.app.engine.RestoredStopRig.mark
import io.silencelen.andvari.core.app.engine.RestoredStopRig.signInAgain
import io.silencelen.andvari.core.app.engine.RestoredStopRig.signUp
import io.silencelen.andvari.core.app.engine.RestoredStopRig.stoppedByMark
import io.silencelen.andvari.core.app.engine.RestoredStopRig.unlock
import io.silencelen.andvari.core.app.engine.RestoredStopRig.writeMark
import io.silencelen.andvari.core.client.items.CopyDeletion
import io.silencelen.andvari.core.client.items.ItemStore
import io.silencelen.andvari.core.client.net.NoAnswerKind
import io.silencelen.andvari.core.client.net.WireResult
import io.silencelen.andvari.core.client.onboard.FakeInstance
import io.silencelen.andvari.core.client.pin.PinStore
import io.silencelen.andvari.core.client.session.KeptPolicies
import io.silencelen.andvari.core.client.session.PolicyWipeMarks
import io.silencelen.andvari.core.client.session.SessionKeeper
import io.silencelen.andvari.core.crypto.KdfParams
import io.silencelen.andvari.core.crypto.createCryptoProvider
import io.silencelen.andvari.core.model.wire.ClientPolicy
import io.silencelen.andvari.core.model.wire.SignupMode
import io.silencelen.andvari.core.model.wire.SignupPolicy
import io.silencelen.andvari.core.model.wire.WireRoute
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * What a road that may not delete a stopped copy at rest leaves behind (the copy held, its stop known), what the stop
 * kept at a lock answers, and the forgetting of the server at a moved server's new address, a stop's own end.
 */
class EngineRestoredStopRefusalTest {
    private val crypto = createCryptoProvider()

    private fun SignOutCheck.asksAboutTheBackup(what: String) {
        assertTrue(restoredStop, "$what: the stop")
        assertEquals(CopyKey.RESTORED_KEEP_SAVES, restoredLine?.key, "$what: the backup question")
    }

    /** The server answers the account's deletion: planned with the personal vault going, then done. */
    private fun RestoredStopRig.Env.deletionAnswered() {
        val personal = assertNotNull(app.keeper.established?.account?.personalVaultId)
        server.override[WireRoute.ACCOUNT_DELETE_PREVIEW] = WireResult.Ok(
            """{"blockers":[],"deletedVaults":["$personal"],"leftVaults":[],"memberships":[],"totpRequired":false}""", 200)
        server.override[WireRoute.ACCOUNT_DELETE] = WireResult.Ok("""{"deletedAt":1}""", 200)
    }

    /** The open account deleted through the settings, answered by the server: the device is at the first screen. */
    private suspend fun RestoredStopRig.Env.deleteTheAccount() {
        deletionAnswered()
        assertEquals(PlainResult.DONE, app.settings.openDeletion())
        assertEquals(DeletionResult.DONE, app.settings.deleteAccount(assertNotNull(app.snapshot.account?.deletion), EMAIL, STRONG, null))
        assertEquals(AppPhase.ENTRY, app.snapshot.phase)
    }

    /**
     * A stopped copy locked, its kept policy record made unreadable, then unlocked: the copy is kept closed, and the sign-out's
     * check asks about the backup file from the stop kept at the lock, with no open of the copy's file.
     */
    @Test fun theStopKeptAtTheLockAnswersWithoutAReadWhenTheCopyIsKeptClosed() = runBlocking<Unit> {
        val e = RestoredStopRig.env(crypto)
        e.stoppedByMark()
        e.app.lock()
        e.state.set(KeptPolicies.KEY_PREFIX + e.server.origin, "{damaged")
        assertTrue(e.app.policies.unreadable(e.server.origin), "the kept policy record cannot be read")
        e.server.override[WireRoute.CLIENT_POLICY] = WireResult.NoAnswer(NoAnswerKind.TRANSPORT)
        e.unlock()
        assertNull(e.app.content, "kept closed for its policy")
        val opened = e.files.opened.size
        assertNotNull(e.app.signOutCheck()).asksAboutTheBackup("kept closed")
        assertEquals(opened, e.files.opened.size, "what the lock kept answers: no read of the copy")
    }

    /**
     * A start that finds the record of an end of the person's own for an account it holds no session of (the end's data
     * was not deleted before a stop) settles that end: over a copy that is not stopped the copy goes and the account is let
     * go from the held list; over a stopped copy, which a record of an end may not delete (it is not the person's answer),
     * the account stays held with its copy at rest.
     */
    @Test fun aRefusedOwnEndAtAStartKeepsTheStoppedCopyHeld() = runBlocking<Unit> {
        suspend fun ownEndRecorded(e: RestoredStopRig.Env): RestoredStopRig.Env {
            val (origin, userId) = e.account()
            e.app.lock()
            e.app.close()
            e.secure.set(SessionKeeper.KEY, null)
            e.state.set(SessionKeeper.OWN_ENDS_KEY, "$origin|$userId|SIGNED_OUT")
            return RestoredStopRig.env(crypto, from = e)
        }

        val first = RestoredStopRig.env(crypto)
        first.copyAtRest()
        val twinAccount = first.account()
        val twinName = first.cacheName()
        val twin = ownEndRecorded(first)
        assertTrue(twinName in twin.files.deleted, "twin: a copy that is not stopped goes at the start")
        assertFalse(twinAccount in twin.app.heldCopies(), "twin: and the account with it")

        val stopped = RestoredStopRig.env(crypto)
        stopped.stoppedByMark()
        val account = stopped.account()
        val name = stopped.cacheName()
        val e = ownEndRecorded(stopped)
        assertFalse(name in e.files.deleted, "the record of an end deletes no stopped copy")
        assertNotNull(e.files.caches[name]?.clientState(ItemStore.RESTORED_STOP), "the stopped copy stays at rest")
        assertTrue(account in e.app.heldCopies(), "the account stays held")
    }

    /**
     * A start whose kept policy forbids a copy, over a stopped copy the policy's run counted: the start's wipe is refused,
     * and the stop is known from then on. The check asks about the backup file without a read of the copy, although no
     * opening would open it at rest (the policy forbids a copy, and the wipe is counted).
     */
    @Test fun aRefusedWipeAtAStartLeavesTheStopKnownWithoutARead() = runBlocking<Unit> {
        val first = RestoredStopRig.env(crypto)
        first.copyAtRest()
        first.app.lock()
        first.writeMark()
        val (origin, userId) = first.account()
        val name = first.cacheName()
        first.app.close()
        KeptPolicies(first.state).record(origin, ClientPolicy(emptyMap(), KdfParams.DEFAULT, 300, 30, false, 3600, 30, 1, 1, first.instance.now,
            SignupPolicy(SignupMode.OPEN, false, true, 0), false), first.instance.now)
        PolicyWipeMarks(first.state).owe(origin, userId)
        PolicyWipeMarks(first.state).counted(origin, userId, PolicyWipeMarks.Count(0, 0, false))
        first.files.deleted.clear()
        val e = RestoredStopRig.env(crypto, from = first)
        assertFalse(name in e.files.deleted, "the start's wipe was refused")
        assertNotNull(e.mark(), "the stopped copy stays with its mark")
        assertEquals(AppPhase.LOCKED, e.app.snapshot.phase)
        assertFalse(e.app.policyWipe.owed(origin, userId), "the wipe is counted: not owed")
        assertFalse(e.app.policies.get(origin)?.offlineCacheAllowed ?: true, "the kept policy forbids a copy")
        val opened = e.files.opened.size
        assertNotNull(e.app.signOutCheck()).asksAboutTheBackup("after the refused wipe")
        assertEquals(opened, e.files.opened.size, "the stop is known: no read of the copy")
    }

    /**
     * "Forget the earlier account on this device", offered for an account whose stopped copy this device holds: the
     * forgetting the person confirmed is a stop's own end, so the copy goes and the account is let go from the held list.
     * The twin, in the same bed first: the offer itself is not the confirmation, and the account stays held.
     */
    @Test fun forgettingTheEarlierAccountLetsItsStoppedCopyGo() = runBlocking<Unit> {
        val first = RestoredStopRig.env(crypto)
        first.stoppedByMark()
        val name = first.cacheName()
        val account = first.account()
        first.app.lock()
        first.app.close()
        first.secure.set(SessionKeeper.KEY, null)
        val e = RestoredStopRig.env(crypto, from = first)
        assertTrue(account in e.app.heldCopies(), "the stopped copy's account is held")
        e.instance.accounts.remove(EMAIL)
        RestoredStopRig.env(crypto, from = e, otherDevice = true).signUp()
        assertEquals(SignInAnswer.IDENTITY_FAULT, e.signInAgain())
        val offer = assertNotNull(e.app.snapshot.earlierAccount)
        assertEquals(ForgetEarlierResult.NOT_CONFIRMED, e.app.entry.forgetEarlierAccount(offer), "twin: the offer")
        assertTrue(account in e.app.heldCopies(), "twin: the account stays held")
        assertTrue(e.app.entry.askToForgetEarlierAccount(assertNotNull(e.app.snapshot.earlierAccount)))
        val confirm = assertNotNull(e.app.snapshot.earlierAccount)
        assertEquals(ForgetEarlierResult.FORGOTTEN, e.app.entry.forgetEarlierAccount(confirm))
        assertTrue(name in e.files.deleted, "the stopped copy goes")
        assertFalse(account in e.app.heldCopies(), "and the account is let go")
    }

    /**
     * The deletion of an account while this device holds another account's copy at the same server deletes only that
     * account's records, the deleted account's copy among them: over a copy that is not stopped, and over a copy that
     * stopped while the server held the deletion (the confirmed deletion is a stop's own end; the deletion is not sent over
     * a copy already stopped), the deleted account goes from the held list and the other stays.
     */
    @Test fun aDeletionBesideAnotherHeldAccountEndsTheStoppedCopy() = runBlocking<Unit> {
        val other = "0c0c0c0c-0000-4000-8000-000000000003"
        val twin = RestoredStopRig.env(crypto)
        twin.copyAtRest()
        val twinAccount = twin.account()
        twin.app.noteHeld(twin.server.origin, other)
        twin.deleteTheAccount()
        assertTrue((twin.server.origin to other) in twin.app.heldCopies(), "twin: the other account stays held")
        assertFalse(twinAccount in twin.app.heldCopies(), "twin: a copy that is not stopped goes, and the account with it")

        val e = RestoredStopRig.env(crypto)
        e.copyAtRest()
        val account = e.account()
        val name = e.cacheName()
        e.app.noteHeld(e.server.origin, other)
        e.jumpWhileHeld(WireRoute.ACCOUNT_DELETE)
        e.deleteTheAccount()
        assertTrue(e.server.during.isEmpty(), "the copy met the jump (and took its mark) while the deletion was held")
        assertTrue((e.server.origin to other) in e.app.heldCopies(), "the other account stays held")
        assertTrue(name in e.files.deleted, "the stopped copy goes")
        assertFalse(account in e.app.heldCopies(), "and its account is let go")
    }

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

    /** The card on show, refreshed and a follow tried: the move onto [moved], refused because this device pins it already. */
    private suspend fun RestoredStopRig.Env.movePinnedThere(): InstanceCardState.Moved {
        (app.instance as EngineInstance).refresh()
        val first = assertIs<InstanceCardState.Moved>(app.snapshot.instance!!.card)
        assertEquals(MoveResult.ALREADY_PINNED_THERE, app.instance.followMove(first))
        val pinned = assertIs<InstanceCardState.Moved>(app.snapshot.instance!!.card)
        assertTrue(pinned.alreadyPinnedThere)
        return pinned
    }

    /**
     * A server moved to an address this device already pins, where it holds a stopped copy of another account. A deletion's
     * forgetting of that server, which is not the person's end of the stop, leaves the copy; "Forget the server at the new
     * address", the person's own forgetting, asks first and deletes it after the yes.
     */
    @Test fun forgettingTheServerAtTheNewAddressDeletesAStoppedCopyThere() = runBlocking<Unit> {
        val moved = "https://moved.example"
        val there = "0d0d0d0d-0000-4000-8000-000000000004"
        val e = RestoredStopRig.env(crypto)
        e.copyAtRest()
        val store = PinStore(e.state)
        val pin = assertNotNull(store.get(e.server.origin)).copy(origin = moved, instanceId = "dddddddd-dddd-4ddd-8ddd-dddddddddddd")
        store.put(pin)
        // A stopped copy of another account, held at the new address.
        val name = EngineVault.cacheName(e.app, moved, there)
        val cache = e.files.open(name, there)
        ItemStore(cache).setRestoredStop(0, JUMP)
        cache.close()
        e.app.noteHeld(moved, there)
        assertNotNull(e.files.caches[name]?.clientState(ItemStore.RESTORED_STOP), "a stopped copy is at rest there")
        nextCard(e.server.instance, moved)

        e.app.instancePart.forgetOrigin(moved)
        assertFalse(name in e.files.deleted, "a deletion's forgetting deletes nothing of it")
        assertNotNull(e.files.caches[name]?.clientState(ItemStore.RESTORED_STOP), "the stopped copy stays")
        assertTrue((moved to there) in e.app.heldCopies(), "and stays held")

        store.put(pin)
        val pinned = e.movePinnedThere()
        assertEquals(PlainResult.UNSENT_NOT_CONFIRMED, e.app.instance.forgetServerAtNewAddress(pinned), "it asks first")
        assertFalse(name in e.files.deleted, "nothing deleted before the yes")
        val check = assertNotNull(e.app.instance.forgetServerAtNewAddressCheck(pinned))
        assertTrue(check.restoredStop)
        assertEquals(PlainResult.DONE, e.app.instance.forgetServerAtNewAddressConfirmed(check))
        assertTrue(name in e.files.deleted, "the person's forgetting deletes the stopped copy")
        assertNull(e.files.caches[name])
        assertNull(store.get(moved), "the server at the new address is forgotten")
    }

    /**
     * The sign-out ends a stop only with the check on show (`EngineAppApi.signOutNow`, `answered?.takeIf { it === checkShown }`).
     * With the check on show, the sign-out of a stopped copy is DONE and deletes it. With another check that says the
     * same, it ends nothing: UNSENT_NOT_CONFIRMED, and the copy stays with its mark. With that `takeIf` out, the other check
     * would make the stop's own end and delete the copy (DONE): red at the first assertion of the second half.
     */
    @Test fun aSignOutWithACheckNotOnShowEndsNoStop() = runBlocking<Unit> {
        val twin = RestoredStopRig.env(crypto)
        twin.stoppedByMark()
        val twinName = twin.cacheName()
        val onShow = assertNotNull(twin.app.signOutCheck())
        assertTrue(onShow.restoredStop)
        assertEquals(PlainResult.DONE, twin.app.signOutNow(onShow), "twin: the check on show ends the stop")
        assertTrue(twinName in twin.files.deleted, "twin: and deletes the copy")

        val e = RestoredStopRig.env(crypto)
        e.stoppedByMark()
        val name = e.cacheName()
        val shown = assertNotNull(e.app.signOutCheck())
        val other = SignOutCheck(shown.unsentChanges, shown.canSendFirst, shown.origin, shown.userId, restoredStop = true)
        assertFalse(other === shown, "another check, saying the same")
        assertEquals(PlainResult.UNSENT_NOT_CONFIRMED, e.app.signOutNow(other), "a check not on show ends nothing")
        assertFalse(name in e.files.deleted, "nothing deleted")
        assertNotNull(e.mark(), "the stopped copy keeps its mark")
    }

    /**
     * The policy's run makes no attempt over a stopped copy (`EnginePolicyWipe.run`, `if (app.copyStopped(origin, userId)) return@hold`).
     * Locked, the run starts only for a session its server ended, so both beds end the session first; then a policy
     * that forbids a copy is recorded. Over a copy that is not stopped the run is made and deletes the copy. Over a
     * stopped copy no attempt is made: no PUSH, no count written (the wipe stays owed), nothing deleted. With the line
     * out, the run would read and count the copy (its wipe then refused by the one deletion): red at "no count written".
     */
    @Test fun thePolicysRunMakesNoAttemptOverAStoppedCopy() = runBlocking<Unit> {
        val forbids = ClientPolicy(emptyMap(), KdfParams.DEFAULT, 300, 30, false, 3600, 30, 1, 1, 0,
            SignupPolicy(SignupMode.OPEN, false, true, 0), false)

        val twin = RestoredStopRig.env(crypto)
        twin.copyAtRest()
        val (twinOrigin, twinUser) = twin.account()
        val twinName = twin.cacheName()
        twin.app.bellRevoked(twinOrigin, twinUser)
        assertEquals(AppPhase.LOCKED, twin.app.snapshot.phase)
        twin.server.offlineCache = false
        twin.app.policies.record(twinOrigin, forbids, twin.instance.now)
        twin.app.policyWipe.running?.join()
        assertTrue(twinName in twin.files.deleted, "twin: the run is made, and the copy goes")

        val e = RestoredStopRig.env(crypto)
        e.stoppedByMark()
        val (origin, userId) = e.account()
        val name = e.cacheName()
        e.app.bellRevoked(origin, userId)
        assertEquals(AppPhase.LOCKED, e.app.snapshot.phase)
        val pushes = e.server.seen.count { it == WireRoute.PUSH }
        e.app.policies.record(origin, forbids, e.instance.now)
        e.app.policyWipe.running?.join()
        assertTrue(e.app.policyWipe.owed(origin, userId), "the wipe stays owed")
        assertFalse(e.app.policyWipe.counted(origin, userId), "no count written")
        assertEquals(pushes, e.server.seen.count { it == WireRoute.PUSH }, "no PUSH")
        assertFalse(name in e.files.deleted, "nothing deleted")
        assertNotNull(e.mark(), "the stopped copy keeps its mark")
    }
}
