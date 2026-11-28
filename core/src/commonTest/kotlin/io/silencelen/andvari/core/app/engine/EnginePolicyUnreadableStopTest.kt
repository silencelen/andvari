package io.silencelen.andvari.core.app.engine

import io.silencelen.andvari.core.app.ActionResult
import io.silencelen.andvari.core.app.AppPhase
import io.silencelen.andvari.core.app.PlainResult
import io.silencelen.andvari.core.app.QuickEnrolResult
import io.silencelen.andvari.core.app.engine.RestoredStopRig.Env
import io.silencelen.andvari.core.app.engine.RestoredStopRig.STRONG
import io.silencelen.andvari.core.app.engine.RestoredStopRig.account
import io.silencelen.andvari.core.app.engine.RestoredStopRig.cacheName
import io.silencelen.andvari.core.app.engine.RestoredStopRig.copyAtRest
import io.silencelen.andvari.core.app.engine.RestoredStopRig.login
import io.silencelen.andvari.core.app.engine.RestoredStopRig.writeMark
import io.silencelen.andvari.core.client.items.ItemStore
import io.silencelen.andvari.core.client.session.KeptPolicies
import io.silencelen.andvari.core.client.session.PolicyWipeMarks
import io.silencelen.andvari.core.client.session.QuickUnlockKeeper
import io.silencelen.andvari.core.client.session.SessionKeeper
import io.silencelen.andvari.core.client.session.TestClocks
import io.silencelen.andvari.core.client.session.TestKeyWrap
import io.silencelen.andvari.core.crypto.KdfParams
import io.silencelen.andvari.core.crypto.createCryptoProvider
import io.silencelen.andvari.core.model.wire.ClientPolicy
import io.silencelen.andvari.core.model.wire.SignupMode
import io.silencelen.andvari.core.model.wire.SignupPolicy
import io.silencelen.andvari.core.model.wire.WireRoute
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Under a server's rule that forbids copies on devices, a copy whose stop cannot be read may be a stopped one: the rule's
 * run leaves it as it is. Nothing is sent from it, nothing is counted, no notice says that it was removed, and the removal
 * stays owed, for the next start or opening to try again. Once the stop can be read, "not stopped" lets the run go on as
 * before and "stopped" lets the rule wait for the sign-out. The person's own "Forget this server" asks and then removes
 * it, with what the rule still owed. The keys that open a copy without the server go at once, as before.
 *
 * The bed: a copy at rest with "Bank" synced and "Shop" waiting, locked.
 */
class EnginePolicyUnreadableStopTest {
    private val crypto = createCryptoProvider()

    /** The two forms of a stop that cannot be read that the rig makes. */
    private enum class Form {
        /** The copy's file is damaged: it cannot be opened, nor its mark read. */
        FILE_DAMAGED,

        /** The mark's record cannot be read, while the file still opens. */
        MARK_UNREADABLE,
    }

    private fun Env.cannotRead(form: Form, name: String) {
        when (form) {
            Form.FILE_DAMAGED -> files.unreadable += name
            Form.MARK_UNREADABLE -> files.markUnreadable += name
        }
    }

    private fun Env.readableAgain(name: String) {
        files.unreadable -= name
        files.markUnreadable -= name
    }

    private fun forbidding(e: Env, lastJump: Long?) = ClientPolicy(
        emptyMap(), KdfParams.DEFAULT, 300, 30, false, 3600, 30, 1, 1, e.instance.now, SignupPolicy(SignupMode.OPEN, false, true, 0), false,
        lastJumpRev = lastJump,
    )

    /** [then] runs with the copy at rest open, before Shop is saved. */
    private suspend fun shopWaiting(e: Env = RestoredStopRig.env(crypto), then: suspend Env.() -> Unit = {}): Env {
        e.copyAtRest()
        e.then()
        e.server.down = true
        assertEquals(ActionResult.Ok, assertNotNull(e.app.content).saveLogin(null, login("Shop"), null))
        e.app.lock()
        e.server.down = false
        assertEquals(1, e.server.items.size, "Bank reached the server")
        return e
    }

    /** The rule is heard while locked: the removal is owed and not counted yet. */
    private suspend fun Env.ruleHeard() {
        val (o, u) = account()
        server.offlineCache = false
        app.policies.fetch(app.clientFor(o), instance.now)
        assertNull(assertNotNull(PolicyWipeMarks(state).mark(o, u), "the rule owes the removal").count, "not counted yet")
        server.seen.clear()
        files.deleted.clear()
    }

    private suspend fun Env.ends() {
        app.policyWipe.running?.join()
        app.policyWipe.counting?.join()
    }

    /** An opening with the master password, its run waited for; its answer (an opening may fail over such a copy). */
    private suspend fun Env.opening(): Result<Any> {
        val un = runCatching<Any> { app.unlock(assertNotNull(app.snapshot.locked), STRONG) }
        ends()
        return un
    }

    /** A start over the same stores and server, the wipe's read waited for. */
    private suspend fun Env.restart(): Env {
        runCatching { app.lock() }
        app.close()
        val e = RestoredStopRig.env(crypto, from = this)
        e.ends()
        return e
    }

    /** The copy left as it is: at rest with Shop waiting, nothing sent, no notice of a removal. */
    private fun Env.assertLeft(name: String, what: String) {
        assertFalse(name in files.deleted, "$what: nothing of the copy is deleted (deleted: ${files.deleted})")
        val cache = assertNotNull(files.caches[name], "$what: the copy stays at rest")
        assertEquals(1, cache.pending().size, "$what: Shop still waits in the copy")
        assertFalse(WireRoute.PUSH in server.seen, "$what: nothing is sent: ${server.seen}")
        assertEquals(1, server.items.size, "$what: only Bank is at the server")
        assertEquals(emptyList(), PolicyWipeMarks(state).notices().map { it.userId }, "$what: no notice of a removal is kept")
        assertNull(app.snapshot.policyWipe, "$what: none is shown")
    }

    /** [assertLeft], and the removal stays owed, not counted. */
    private fun Env.assertLeftAndOwed(name: String, what: String) {
        assertLeft(name, what)
        val (o, u) = account()
        val m = assertNotNull(PolicyWipeMarks(state).mark(o, u), "$what: the removal stays owed")
        assertNull(m.count, "$what: nothing is counted")
    }

    /** The run went on as before: Shop sent once, the copy removed, its notice with its counts. */
    private fun Env.assertRemovedAsBefore(name: String, what: String) {
        assertTrue(WireRoute.PUSH in server.seen, "$what: the one try to send was made: ${server.seen}")
        assertEquals(2, server.items.size, "$what: Shop reached the server")
        assertTrue(name in files.deleted, "$what: the copy is removed")
        assertNull(files.caches[name], "$what: nothing of it is at rest")
        val (o, u) = account()
        assertNull(PolicyWipeMarks(state).mark(o, u), "$what: nothing is owed any more")
        val notice = assertNotNull(app.snapshot.policyWipe, "$what: the notice is shown")
        assertEquals(0, notice.notSent, "$what: nothing was left unsent")
        assertEquals(0, notice.unsure, "$what: nothing is unsure")
        assertFalse(notice.cannotTell, "$what: the device can tell")
    }

    // ---- 1. the course ----

    /**
     * The removal owed, the stop unreadable at the opening: the run leaves the copy, and the removal stays owed. Where
     * only the mark's record cannot be read, the vault opens at rest over the file and reads the stop itself ("not
     * stopped"): the run makes its one try and counts, and the stop that cannot be read is met at the deletion, which
     * leaves the copy; nothing is said of a removal, and the counted removal stays owed.
     */
    @Test fun aCopyWhoseStopCannotBeReadIsLeftByTheRulesRunAtAnOpening() = runBlocking<Unit> {
        for (form in Form.entries) {
            val e = shopWaiting()
            val name = e.cacheName()
            e.ruleHeard()
            e.cannotRead(form, name)
            val un = e.opening()
            e.readableAgain(name)
            val what = "$form, the opening answered ${un.getOrNull() ?: un.exceptionOrNull()}"
            if (form == Form.FILE_DAMAGED) {
                e.assertLeftAndOwed(name, what)
                continue
            }
            assertFalse(name in e.files.deleted, "$what: nothing of the copy is deleted (deleted: ${e.files.deleted})")
            assertNotNull(e.files.caches[name], "$what: the copy stays at rest")
            assertEquals(emptyList(), PolicyWipeMarks(e.state).notices().map { it.userId }, "$what: no notice of a removal is kept")
            assertNull(e.app.snapshot.policyWipe, "$what: none is shown")
            val (o, u) = e.account()
            val m = assertNotNull(PolicyWipeMarks(e.state).mark(o, u), "$what: the removal stays owed")
            assertNotNull(m.count, "$what: counted by the one try")
        }
    }

    /**
     * The removal counted, the process ended before the file went, the stop unreadable at the next start (no number of a
     * jump served, so the place of the copy is not what holds it): nothing is removed, the count stays owed.
     */
    @Test fun aCountedCopyWhoseStopCannotBeReadIsLeftAtAStart() = runBlocking<Unit> {
        for (form in Form.entries) {
            val first = shopWaiting()
            val name = first.cacheName()
            first.countedThenEnded()
            first.cannotRead(form, name)
            val e = RestoredStopRig.env(crypto, from = first)
            e.ends()
            e.readableAgain(name)
            e.assertLeft(name, "$form")
            val (o, u) = e.account()
            assertNotNull(assertNotNull(PolicyWipeMarks(e.state).mark(o, u), "$form: still owed").count, "$form: still counted")
        }
    }

    private fun Env.countedThenEnded() {
        val (o, u) = account()
        KeptPolicies(state).record(o, forbidding(this, null), instance.now)
        PolicyWipeMarks(state).counted(o, u, PolicyWipeMarks.Count(1, 0, false))
        app.close()
        server.offlineCache = false
        server.seen.clear()
        files.deleted.clear()
    }

    /**
     * The copy's file damaged at the opening, so the vault opens beside it; the stop reads "not stopped" when the next try
     * begins, and cannot be read once the run's read of the rules is answered: the run still leaves the copy.
     */
    @Test fun aStopThatCannotBeReadOnceTheRulesAnswerLeavesTheCopy() = runBlocking<Unit> {
        val e = shopWaiting()
        val name = e.cacheName()
        e.ruleHeard()
        e.cannotRead(Form.FILE_DAMAGED, name)
        val un = e.opening()
        val what = "the opening answered ${un.getOrNull() ?: un.exceptionOrNull()}, vault ${e.app.vault?.keptAtRest}"
        e.readableAgain(name)
        e.server.during[WireRoute.CLIENT_POLICY] = { e.files.unreadable += name }
        e.app.policyWipe.startIfOwed()
        e.ends()
        assertTrue(WireRoute.CLIENT_POLICY in e.server.seen, "$what: the run read the rules: ${e.server.seen}")
        e.readableAgain(name)
        e.assertLeftAndOwed(name, what)
    }

    // ---- 2. readable again ----

    /**
     * At a later start the stop reads "not stopped": the run removes as before, with its notice and counts. (At an opening
     * the stop goes unread only where the file is damaged; the other form is the counted copy's, below.)
     */
    @Test fun readableAgainAndNotStoppedTheRunRemovesAsBefore() = runBlocking<Unit> {
        for (form in listOf(Form.FILE_DAMAGED)) {
            val first = shopWaiting()
            val name = first.cacheName()
            first.ruleHeard()
            first.cannotRead(form, name)
            first.opening()
            first.readableAgain(name)
            val e = first.restart()
            e.server.seen.clear()
            assertEquals(AppPhase.LOCKED, e.app.snapshot.phase)
            assertTrue(e.opening().isSuccess, "$form: the opening is made")
            e.assertRemovedAsBefore(name, "$form, readable again")
        }
    }

    /** The counted copy, readable again at a later start and not stopped: the wipe is made, with its notice. */
    @Test fun aCountedCopyReadableAgainIsWipedAtTheNextStart() = runBlocking<Unit> {
        for (form in Form.entries) {
            val first = shopWaiting()
            val name = first.cacheName()
            first.countedThenEnded()
            first.cannotRead(form, name)
            val between = RestoredStopRig.env(crypto, from = first)
            between.ends()
            assertFalse(name in between.files.deleted, "$form: nothing is removed while the stop cannot be read")
            between.readableAgain(name)
            val e = between.restart()
            assertTrue(name in e.files.deleted, "$form: the copy is removed")
            val (o, u) = e.account()
            assertNull(PolicyWipeMarks(e.state).mark(o, u), "$form: the mark ends")
            assertEquals(listOf(u), PolicyWipeMarks(e.state).notices().map { it.userId }, "$form: its notice is kept")
        }
    }

    /** At a later start the stop reads "stopped": the rule waits for the sign-out; nothing is sent, removed or said. */
    @Test fun readableAgainAndStoppedTheRuleWaits() = runBlocking<Unit> {
        for (form in listOf(Form.FILE_DAMAGED)) {
            val first = shopWaiting()
            val name = first.cacheName()
            first.ruleHeard()
            first.cannotRead(form, name)
            first.opening()
            first.readableAgain(name)
            val e = first.restart()
            assertEquals(AppPhase.LOCKED, e.app.snapshot.phase)
            e.writeMark()
            e.server.seen.clear()
            e.files.deleted.clear()
            assertTrue(e.opening().isSuccess, "$form: the opening is made")
            val v = assertNotNull(e.app.vault, "$form: a vault is open")
            assertTrue(v.keptAtRest && v.items.stoppedAtJump, "$form: the stopped copy is open at rest, stopped")
            e.assertLeft(name, "$form, stopped")
            assertNotNull(e.files.caches[name]!!.clientState(ItemStore.RESTORED_STOP), "$form: the copy carries its stop")
        }
    }

    // ---- 3. the person's own end ----

    /** "Forget this server" over such a copy asks, then removes it; nothing is owed after, and no later start says a thing. */
    @Test fun forgettingTheServerAsksThenRemovesAndNothingIsOwedAfter() = runBlocking<Unit> {
        for (form in Form.entries) {
            val e = shopWaiting()
            val name = e.cacheName()
            val (o, u) = e.account()
            e.ruleHeard()
            e.cannotRead(form, name)
            e.opening()
            val what = "$form, at ${e.app.snapshot.phase}"
            val check = assertNotNull(e.app.instance.forgetServerCheck(assertNotNull(e.app.snapshot.instance)), what)
            assertTrue(check.restoredStop, "$what: the check asks")
            assertEquals(PlainResult.UNSENT_NOT_CONFIRMED, e.app.instance.forgetServer(assertNotNull(e.app.snapshot.instance)), what)
            assertFalse(name in e.files.deleted, "$what: nothing is removed unasked")
            val confirm = assertNotNull(e.app.instance.forgetServerCheck(assertNotNull(e.app.snapshot.instance)), what)
            assertEquals(PlainResult.DONE, e.app.instance.forgetServerConfirmed(confirm), what)
            assertTrue(name in e.files.deleted, "$what: the confirmation removes the copy")
            assertNull(PolicyWipeMarks(e.state).mark(o, u), "$what: nothing is owed for the account")
            e.readableAgain(name)
            e.files.deleted.clear()
            val again = e.restart()
            assertEquals(emptyList(), again.files.deleted, "$what: a later start removes nothing")
            assertEquals(emptyList(), PolicyWipeMarks(again.state).marks().map { it.userId }, "$what: nothing owed")
            assertEquals(emptyList(), PolicyWipeMarks(again.state).notices().map { it.userId }, "$what: nothing said")
            assertNull(again.app.snapshot.policyWipe, "$what: nothing shown")
        }
    }

    // ---- 4. the twin ----

    /** A copy that reads "not stopped" under the rule is removed as before, with the same counts. */
    @Test fun aCopyThatReadsNotStoppedIsRemovedAsBefore() = runBlocking<Unit> {
        val e = shopWaiting()
        val name = e.cacheName()
        e.ruleHeard()
        assertTrue(e.opening().isSuccess)
        e.assertRemovedAsBefore(name, "not stopped")
    }

    // ---- 5. the keys ----

    /** The saved keys and the quick unlock go at once when the rule is heard, over such a copy too. */
    @Test fun theKeysGoAtOnceOverACopyWhoseStopCannotBeRead() = runBlocking<Unit> {
        for (form in Form.entries) {
            val wrap = TestKeyWrap()
            val clocks = TestClocks()
            val bed = RestoredStopRig.env(crypto, keyWrap = wrap, clocks = clocks)
            clocks.wall = bed.instance.now
            val e = shopWaiting(bed) {
                val setting = assertNotNull(app.snapshot.account).quickUnlock
                assertEquals(QuickEnrolResult.DONE, app.settings.turnOnQuickUnlock(setting), "$form: enrolled")
                assertNotNull(secure.get(QuickUnlockKeeper.KEY_SEALED), "$form: the quick unlock is kept")
            }
            val wrapped = assertNotNull(e.instance.accounts.values.last().wrappedUvk)
            assertTrue(wrapped in assertNotNull(e.secure.get(SessionKeeper.KEY)), "$form: before the rule, the wrapped key is kept")
            val name = e.cacheName()
            e.cannotRead(form, name)
            e.ruleHeard()
            assertNull(e.secure.get(QuickUnlockKeeper.KEY_SEALED), "$form: the quick unlock is gone")
            assertTrue(wrap.keys.isEmpty(), "$form: the platform key is gone")
            val session = assertNotNull(e.secure.get(SessionKeeper.KEY))
            assertFalse(wrapped in session, "$form: the wrapped key is gone")
            assertTrue("\"keysAtServer\":true" in session, "$form: the keys are at the server")
            e.readableAgain(name)
            e.assertLeftAndOwed(name, "$form, the rule heard")
        }
    }

    // ---- 6. no loop ----

    /** A removal that stays owed is tried once at an opening, at a new record of the rules and at a start: never in a circle. */
    @Test fun aRemovalThatStaysOwedIsTriedOnceNeverInACircle() = runBlocking<Unit> {
        withTimeout(20_000) {
            val e = shopWaiting()
            val name = e.cacheName()
            e.ruleHeard()
            e.cannotRead(Form.FILE_DAMAGED, name)
            e.opening()
            val policyReads = { e.server.seen.count { it == WireRoute.CLIENT_POLICY } }
            e.server.seen.clear()
            e.app.policyWipe.startIfOwed()
            e.ends()
            assertEquals(0, policyReads(), "a try at an opening reads nothing and sends nothing: ${e.server.seen}")
            assertFalse(e.app.policyWipe.running?.isActive == true, "no run goes on")
            // A request of this account is held while its stop cannot be read, the read of the rules too: the new record
            // is made as an answer would make it, and starts the try.
            val (o, _) = e.account()
            e.app.policies.record(o, forbidding(e, null), e.instance.now)
            e.ends()
            assertEquals(0, policyReads(), "a try at a new record of the rules reads nothing and sends nothing: ${e.server.seen}")
            assertFalse(e.app.policyWipe.running?.isActive == true, "no run goes on")
            e.server.seen.clear()
            val again = e.restart()
            assertTrue(policyReads() <= 1, "a start reads the rules at most once: ${again.server.seen}")
            again.readableAgain(name)
            again.assertLeftAndOwed(name, "after the tries")
        }
    }
}
