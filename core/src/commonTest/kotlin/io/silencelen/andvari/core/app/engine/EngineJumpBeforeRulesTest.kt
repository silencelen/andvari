package io.silencelen.andvari.core.app.engine

import io.silencelen.andvari.core.app.ActionResult
import io.silencelen.andvari.core.app.CopyKey
import io.silencelen.andvari.core.app.PlainResult
import io.silencelen.andvari.core.app.SignInAnswer
import io.silencelen.andvari.core.app.engine.RestoredStopRig.Env
import io.silencelen.andvari.core.app.engine.RestoredStopRig.JUMP
import io.silencelen.andvari.core.app.engine.RestoredStopRig.account
import io.silencelen.andvari.core.app.engine.RestoredStopRig.cacheName
import io.silencelen.andvari.core.app.engine.RestoredStopRig.copyAtRest
import io.silencelen.andvari.core.app.engine.RestoredStopRig.cursor
import io.silencelen.andvari.core.app.engine.RestoredStopRig.login
import io.silencelen.andvari.core.app.engine.RestoredStopRig.signInAgain
import io.silencelen.andvari.core.app.engine.RestoredStopRig.signUp
import io.silencelen.andvari.core.app.engine.RestoredStopRig.unlock
import io.silencelen.andvari.core.client.items.ItemStore
import io.silencelen.andvari.core.client.net.NoAnswerKind
import io.silencelen.andvari.core.client.net.WireResult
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
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * A device looks for the jump before it follows the server's rules (decided on 23 November 2026: "No, the stop comes
 * first: no copy goes without its person. A device looks for the jump before it reads the server's rules, and the
 * operator's rule waits for the sign-out"). The rules' answer (`GET /client-policy`) carries the number of the server's
 * last jump; before a rule that forbids copies acts on a copy, that number is held against the copy's own cursor. Above
 * it, the copy stops as at a pull that met the jump, and stays; nothing of it is sent by the rule's run and nothing is
 * deleted. Equal or below, no number, or a number that is no whole number: the rule acts as before.
 *
 * The bed: a server put back from a backup made before "Bank" reached it (so only the copy holds Bank), its counter
 * jumped above the copy's cursor and its rules forbidding a copy; the copy holds one waiting change ("Shop").
 */
class EngineJumpBeforeRulesTest {
    private val crypto = createCryptoProvider()

    /** The copy at rest with Bank synced and Shop waiting, locked. */
    private suspend fun shopWaiting(): Env {
        val e = RestoredStopRig.env(crypto)
        e.copyAtRest()
        e.server.down = true
        assertEquals(ActionResult.Ok, assertNotNull(e.app.content).saveLogin(null, login("Shop"), null))
        e.app.lock()
        assertEquals(1, e.server.items.size, "Bank reached the server")
        return e
    }

    /** The restore: the backup held nothing of Bank; the command moved the counter and serves its number; the rules forbid a copy. */
    private fun Env.restored() {
        server.items.clear()
        server.rev += JUMP
        server.lastJumpRev = server.rev
        server.down = false
        server.offlineCache = false
        server.seen.clear()
    }

    private fun Env.pullUnanswered() {
        server.override[WireRoute.SYNC] = WireResult.NoAnswer(NoAnswerKind.TRANSPORT)
    }

    private fun Env.file() = files.caches[cacheName()]

    /** The copy stopped by the number in the rules' answer, and kept with what only it holds; nothing of it owed or said removed. */
    private fun Env.assertStoppedAndKept(name: String) {
        val cache = assertNotNull(files.caches[name], "the copy stays (deleted: ${files.deleted})")
        assertNotNull(cache.clientState(ItemStore.RESTORED_STOP), "the copy carries its stop (seen: ${server.seen})")
        assertFalse(name in files.deleted, "nothing of it is deleted")
        val v = assertNotNull(app.vault)
        assertTrue(v.keptAtRest && v.items.stoppedAtJump && v.items.halted, "the copy itself is open, stopped")
        assertFalse(v.wipeOwed, "not opened for the rule's removal")
        val c = assertNotNull(app.content)
        assertTrue("Bank" in c.state.items.map { it.name }, "Bank, which only the copy holds, is read: ${c.state.items.map { it.name }}")
        assertTrue(c.state.serverStopped, "read-only")
        assertNull(c.state.removingLine, "no line says that it is being removed")
        assertEquals(3, assertNotNull(app.snapshot.account).restoredStop.size, "the stop's lines, as at a stop met at a sync")
        val (o, u) = account()
        assertNull(PolicyWipeMarks(state).mark(o, u), "nothing is owed")
        assertNull(app.snapshot.policyWipe, "no notice says that a copy was removed")
        val afterRules = server.seen.dropWhile { it != WireRoute.CLIENT_POLICY }
        assertFalse(WireRoute.PUSH in afterRules, "nothing of the copy is sent after the rules' answer: ${server.seen}")
    }

    /** The rule acted as before: the copy was removed, and its notice is set. */
    private fun Env.assertRemovedAsToday(name: String) {
        assertNull(files.caches[name], "the copy is removed as before (seen: ${server.seen})")
        assertTrue(name in files.deleted)
        assertNotNull(app.snapshot.policyWipe, "and its notice is set")
    }

    /** The reader's E2, turned: the opening's pull gets no answer and the rules' answer does; the copy stops and Bank stays. */
    @Test fun theRulesAnswerFirstAtAnUnlockStopsTheCopyAndNothingOfItGoes() = runBlocking<Unit> {
        val e = shopWaiting()
        val name = e.cacheName()
        e.restored()
        e.pullUnanswered()
        e.unlock()
        e.app.policyWipe.running?.join()
        assertTrue(WireRoute.CLIENT_POLICY in e.server.seen, "the rules were read: ${e.server.seen}")
        e.assertStoppedAndKept(name)
        assertEquals(e.server.lastJumpRev, assertNotNull(e.file()?.clientState(ItemStore.RESTORED_STOP)).substringAfter(' ').toLong(), "the mark holds the number served")
    }

    /**
     * A rule that arrives beside the jump: the rules' answer comes while the opening's pull is held, and the pull's answer
     * then carries the same jump. The copy stops once, nothing is owed, and the operator's rule waits for the sign-out: the
     * sign-out asks about the backup file and deletes the copy, and the sign-in after it reads the rules anew and keeps no
     * copy at rest, with nothing stopped.
     */
    @Test fun aRuleThatArrivesBesideTheJumpWaitsForTheSignOut() = runBlocking<Unit> {
        val e = shopWaiting()
        val name = e.cacheName()
        e.restored()
        e.server.during[WireRoute.SYNC] = {
            val (o, _) = e.account()
            e.app.policies.fetch(e.app.clientFor(o), e.instance.now)
        }
        e.unlock()
        e.app.policyWipe.running?.join()
        e.assertStoppedAndKept(name)

        val check = assertNotNull(e.app.signOutCheck())
        assertEquals(CopyKey.RESTORED_KEEP_SAVES, check.restoredLine?.key, "the sign-out asks about the backup file first")
        assertEquals(PlainResult.DONE, e.app.signOutConfirmed(check))
        assertNull(e.files.caches[name], "the copy goes with its person")
        assertNull(e.app.snapshot.policyWipe, "no notice says that the rule removed it")
        e.server.seen.clear()
        assertEquals(SignInAnswer.DONE, e.signInAgain())
        assertTrue(WireRoute.CLIENT_POLICY in e.server.seen, "the sign-in after it reads the rules anew")
        val v = assertNotNull(e.app.vault)
        assertFalse(v.keptAtRest || v.items.stoppedAtJump, "no copy at rest where they forbid one, and nothing stopped")
        assertNull(e.file(), "no copy on the device")
    }

    /** A number equal to the copy's cursor: no jump since this copy last synced; the rule acts as before. */
    @Test fun aNumberEqualToTheCursorLetsTheRuleActAsBefore() = runBlocking<Unit> {
        val e = shopWaiting()
        val name = e.cacheName()
        e.server.lastJumpRev = e.cursor()
        e.server.offlineCache = false
        e.server.seen.clear()
        e.unlock()
        e.app.policyWipe.running?.join()
        assertNull(PolicyWipeMarks(e.state).mark(e.account().first, e.account().second)?.takeIf { it.count == null }, "the run went")
        e.assertRemovedAsToday(name)
    }

    /** A number below the copy's cursor: the rule acts as before. */
    @Test fun aNumberBelowTheCursorLetsTheRuleActAsBefore() = runBlocking<Unit> {
        val e = shopWaiting()
        val name = e.cacheName()
        assertTrue(e.cursor() > 1, "a cursor above 1")
        e.server.lastJumpRev = e.cursor() - 1
        e.server.offlineCache = false
        e.server.seen.clear()
        e.unlock()
        e.app.policyWipe.running?.join()
        e.assertRemovedAsToday(name)
    }

    /** No number in the rules' answer (a server older than the field): followed as before, and the copy goes. That is the limit. */
    @Test fun noNumberInTheRulesAnswerIsFollowedAsBefore() = runBlocking<Unit> {
        val e = shopWaiting()
        val name = e.cacheName()
        e.restored()
        e.server.rulesCarryJump = false
        e.pullUnanswered()
        e.unlock()
        e.app.policyWipe.running?.join()
        e.assertRemovedAsToday(name)
    }

    /** A number that is no whole number reads as not served: the rule is followed as with none, and the answer is not refused. */
    @Test fun aNumberThatIsNoWholeNumberIsReadAsNotServed() = runBlocking<Unit> {
        val e = shopWaiting()
        val name = e.cacheName()
        e.restored()
        e.server.rulesCarryJump = false
        e.server.override[WireRoute.CLIENT_POLICY] = WireResult.Ok(e.server.policyWith("\"lastJumpRev\":1.5"), 200)
        e.pullUnanswered()
        e.unlock()
        e.app.policyWipe.running?.join()
        assertEquals(false, e.app.policies.get(e.account().first)?.offlineCacheAllowed, "the rules' answer was taken")
        assertNull(e.app.policies.get(e.account().first)?.lastJumpRev, "its number as not served")
        e.assertRemovedAsToday(name)
    }

    /**
     * A copy whose cursor cannot be read, under a number above 0: it is left as it is, neither stopped nor removed, and
     * nothing becomes owed. The opening goes on over it as it was; the next opening is in memory beside it, as the rule
     * says, and the copy stays at rest untouched.
     */
    @Test fun aCursorThatCannotBeReadLeavesTheCopyAsItIs() = runBlocking<Unit> {
        val e = shopWaiting()
        val name = e.cacheName()
        e.restored()
        e.files.cursorUnreadable = true
        e.pullUnanswered()
        e.unlock()
        e.app.policyWipe.running?.join()
        assertTrue(WireRoute.CLIENT_POLICY in e.server.seen)
        val cache = assertNotNull(e.files.caches[name], "the copy stays")
        assertNull(cache.clientState(ItemStore.RESTORED_STOP), "not stopped")
        assertFalse(name in e.files.deleted, "not removed")
        assertNull(PolicyWipeMarks(e.state).mark(e.account().first, e.account().second), "nothing owed")
        assertNull(e.app.snapshot.policyWipe)
        e.app.lock()
        e.unlock()
        e.app.policyWipe.running?.join()
        val v = assertNotNull(e.app.vault)
        assertFalse(v.keptAtRest || v.items.stoppedAtJump, "the next opening is in memory, as the rule says")
        assertNotNull(e.files.caches[name], "and the copy stays at rest beside it")
        assertFalse(name in e.files.deleted)
    }

    /** The road of an opening in a new process: the app started again, then unlocked. */
    @Test fun atAnOpeningAfterARestartTheNumberComesFirst() = runBlocking<Unit> {
        val first = shopWaiting()
        val name = first.cacheName()
        first.app.close()
        val e = RestoredStopRig.env(crypto, from = first)
        e.restored()
        e.pullUnanswered()
        e.unlock()
        e.app.policyWipe.running?.join()
        e.assertStoppedAndKept(name)
    }

    /** The road of a sign-in for the account of a copy at rest (its session record gone): the number comes first. */
    @Test fun atASignInForTheAccountOfACopyAtRestTheNumberComesFirst() = runBlocking<Unit> {
        val first = shopWaiting()
        val name = first.cacheName()
        first.app.close()
        first.secure.set(SessionKeeper.KEY, null)
        val e = RestoredStopRig.env(crypto, from = first)
        e.restored()
        e.pullUnanswered()
        assertEquals(SignInAnswer.DONE, e.signInAgain())
        e.app.policyWipe.running?.join()
        e.assertStoppedAndKept(name)
    }

    /** The road of a later read of the rules, while the vault is open over the copy: the open copy stops. */
    @Test fun atALaterReadOfTheRulesTheOpenCopyStops() = runBlocking<Unit> {
        val e = RestoredStopRig.env(crypto)
        e.copyAtRest()
        val name = e.cacheName()
        e.restored()
        val (o, _) = e.account()
        assertNotNull(e.app.policies.fetch(e.app.clientFor(o), e.instance.now), "a later read of the rules")
        e.app.policyWipe.running?.join()
        e.assertStoppedAndKept(name)
    }

    /**
     * The road of a removal owed by an earlier read, at the next opening, whose own read of the rules gets no answer: the
     * number kept with those rules is held against the cursor before the rule's run sends or removes anything.
     */
    @Test fun atAnOpeningOverARemovalOwedFromAnEarlierReadTheKeptNumberComesFirst() = runBlocking<Unit> {
        val e = shopWaiting()
        val name = e.cacheName()
        val (o, u) = e.account()
        KeptPolicies(e.state).record(o, forbidding(e, e.cursor() + JUMP), e.instance.now)
        PolicyWipeMarks(e.state).owe(o, u)
        e.restored()
        e.server.override[WireRoute.CLIENT_POLICY] = WireResult.NoAnswer(NoAnswerKind.TRANSPORT)
        e.pullUnanswered()
        e.unlock()
        e.app.policyWipe.running?.join()
        assertFalse(WireRoute.PUSH in e.server.seen, "the rule's run sends nothing: ${e.server.seen}")
        e.assertStoppedAndKept(name)
    }

    /**
     * The road of the wipe at a start, of a copy its run already counted: the number kept with the rules is held against
     * the cursor first; the copy stops and stays, and nothing is owed of it.
     */
    @Test fun atTheWipeAtAStartTheKeptNumberComesFirst() = runBlocking<Unit> {
        val first = shopWaiting()
        val name = first.cacheName()
        val (o, u) = first.account()
        KeptPolicies(first.state).record(o, forbidding(first, first.cursor() + JUMP), first.instance.now)
        PolicyWipeMarks(first.state).counted(o, u, PolicyWipeMarks.Count(1, 0, false))
        first.app.close()
        val e = RestoredStopRig.env(crypto, from = first)
        val cache = assertNotNull(e.files.caches[name], "the copy stays at the start (deleted: ${e.files.deleted})")
        assertNotNull(cache.clientState(ItemStore.RESTORED_STOP), "and carries its stop")
        assertNull(PolicyWipeMarks(e.state).mark(o, u), "nothing is owed of it")
        assertNull(e.app.snapshot.policyWipe, "no notice says that it was removed")
    }

    /**
     * A copy that is new (a first sign-in on a device, its first pull not answered) on a server that was put back once:
     * the number stays above 0 there for good. Nothing a restore could have gone behind is in such a copy: it is not
     * stopped, whichever of the rules' answer and the first pull's answer comes first, and under a rule that forbids
     * copies the sign-in makes none.
     */
    @Test fun aFirstSignInOnANewDeviceIsNotStoppedAndMakesNoCopyUnderTheRule() = runBlocking<Unit> {
        val first = RestoredStopRig.env(crypto)
        first.signUp()
        first.server.rev += JUMP
        first.server.lastJumpRev = first.server.rev
        first.server.offlineCache = false
        for (pullAnswered in listOf(false, true)) {
            val e = RestoredStopRig.env(crypto, from = first, otherDevice = true)
            if (!pullAnswered) e.pullUnanswered() else e.server.override.remove(WireRoute.SYNC)
            assertEquals(SignInAnswer.DONE, e.signInAgain(), "pull answered: $pullAnswered")
            e.app.policyWipe.running?.join()
            val v = assertNotNull(e.app.vault)
            assertFalse(v.keptAtRest, "no copy at rest under the rule (pull answered: $pullAnswered)")
            assertFalse(v.items.stoppedAtJump, "not stopped (pull answered: $pullAnswered)")
            assertEquals(emptyList(), assertNotNull(e.app.snapshot.account).restoredStop, "no stop said")
            assertTrue(e.files.caches.values.none { it.clientState(ItemStore.RESTORED_STOP) != null }, "no mark anywhere")
            assertTrue(e.files.caches.isEmpty(), "the sign-in made no copy: ${e.files.caches.keys}")
            e.server.override.remove(WireRoute.SYNC)
        }
    }

    /**
     * A copy at rest whose first pull was never answered has the cursor 0: under a number above 0 it is not stopped, and the
     * rule acts on it as before.
     */
    @Test fun aNewCopyAtRestWithTheCursorZeroIsNotStoppedAndTheRuleActsAsBefore() = runBlocking<Unit> {
        val e = RestoredStopRig.env(crypto)
        e.server.rev += JUMP
        e.server.lastJumpRev = e.server.rev
        e.signUp()
        e.app.lock()
        e.pullUnanswered()
        e.server.offlineCache = false
        var cursorAtTheRules: Long? = null
        var name: String? = null
        e.server.during[WireRoute.CLIENT_POLICY] = {
            name = e.cacheName()
            cursorAtTheRules = e.files.caches[name!!]?.cursor()
        }
        e.unlock()
        e.app.policyWipe.running?.join()
        assertEquals(0L, cursorAtTheRules, "a copy at rest whose first pull was never answered")
        assertTrue(name!! in e.files.deleted, "the rule acts as before: the copy is removed")
        assertTrue(e.files.caches.values.none { it.clientState(ItemStore.RESTORED_STOP) != null }, "nothing stopped")
    }

    private fun forbidding(e: Env, lastJump: Long) = ClientPolicy(
        emptyMap(), KdfParams.DEFAULT, 300, 30, false, 3600, 30, 1, 1, e.instance.now, SignupPolicy(SignupMode.OPEN, false, true, 0), false,
        lastJumpRev = lastJump,
    )
}
