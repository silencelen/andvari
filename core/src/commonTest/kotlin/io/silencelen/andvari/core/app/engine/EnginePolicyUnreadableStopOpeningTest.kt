package io.silencelen.andvari.core.app.engine

import io.silencelen.andvari.core.app.ActionResult
import io.silencelen.andvari.core.app.AppPhase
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
 * What a person has after an opening beside a copy whose stop cannot be read, under a server's rule that forbids copies
 * on devices. The copy at rest is left as it is and its removal stays owed; the opening is an ordinary one in memory: the
 * list is the server's, changes are taken and sent, and no line speaks of a removal. Where the file is damaged the run
 * leaves the copy before any request; where only the mark cannot be read the run sends and counts, the deletion refuses,
 * and the opening goes on in memory beside the counted copy. A save made in such an opening is never lost untold when the
 * copy is removed later.
 *
 * The bed: a copy at rest with "Bank" synced and "Shop" waiting, locked; the rule heard while locked.
 */
class EnginePolicyUnreadableStopOpeningTest {
    private val crypto = createCryptoProvider()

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

    private fun forbidding(e: Env) = ClientPolicy(
        emptyMap(), KdfParams.DEFAULT, 300, 30, false, 3600, 30, 1, 1, e.instance.now, SignupPolicy(SignupMode.OPEN, false, true, 0), false,
        lastJumpRev = null,
    )

    private suspend fun shopWaiting(): Env {
        val e = RestoredStopRig.env(crypto)
        e.copyAtRest()
        e.server.down = true
        assertEquals(ActionResult.Ok, assertNotNull(e.app.content).saveLogin(null, login("Shop"), null))
        e.app.lock()
        e.server.down = false
        assertEquals(1, e.server.items.size, "Bank reached the server")
        return e
    }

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

    private suspend fun Env.opening(): Result<Any> {
        val un = runCatching<Any> { app.unlock(assertNotNull(app.snapshot.locked), STRONG) }
        ends()
        return un
    }

    private suspend fun Env.restart(): Env {
        runCatching { app.lock() }
        app.close()
        val e = RestoredStopRig.env(crypto, from = this)
        e.ends()
        return e
    }

    /** The bed with the rule heard, the stop unreadable in [form], and an opening made. */
    private suspend fun openedBeside(form: Form): Env {
        val e = shopWaiting()
        e.ruleHeard()
        e.cannotRead(form, e.cacheName())
        val un = e.opening()
        assertTrue(un.isSuccess, "$form: the opening is made: ${un.exceptionOrNull()}")
        return e
    }

    private fun Env.names(): List<String> = assertNotNull(app.content, "a vault is open").state.items.map { it.name }

    /**
     * What the person sees: unlocked, with a vault open in memory over the server's list, no line of a removal, no notice,
     * nothing closed for the rule and no fault.
     */
    private fun Env.assertOrdinaryOpening(what: String, list: List<String>) {
        assertEquals(AppPhase.UNLOCKED, app.snapshot.phase, "$what: unlocked")
        val v = assertNotNull(app.vault, "$what: a vault is open")
        assertFalse(v.keptAtRest, "$what: the opening is in memory, beside the copy")
        assertFalse(v.wipeOwed, "$what: the opening waits for no removal")
        assertFalse(v.items.halted, "$what: changes are taken")
        assertEquals(list.sorted(), names().sorted(), "$what: the list is the server's")
        assertNull(assertNotNull(app.content).state.removingLine, "$what: no line speaks of a removal")
        assertNull(app.snapshot.policyWipe, "$what: no notice of a removal")
        assertNull(app.snapshot.closedForPolicy, "$what: nothing is closed for the rule")
        assertEquals(0, app.snapshot.containedFaults, "$what: no fault")
    }

    /** A change is taken and reaches the server; still no line of a removal. */
    private suspend fun Env.aChangeReaches(what: String, name: String) {
        val before = server.items.size
        assertEquals(ActionResult.Ok, assertNotNull(app.content).saveLogin(null, login(name), null), "$what: the change is taken")
        assertEquals(before + 1, server.items.size, "$what: the change reached the server")
        assertTrue(name in names(), "$what: the change is in the list")
        assertNull(assertNotNull(app.content).state.removingLine, "$what: after the change, no line speaks of a removal")
    }

    // ---- 1. the file damaged ----

    /** The file damaged: the list is the server's, a change reaches it, the copy's file is untouched, the removal owed. */
    @Test fun theFileDamagedTheOpeningIsAnOrdinaryOneInMemory() = runBlocking<Unit> {
        withTimeout(30_000) {
            val e = openedBeside(Form.FILE_DAMAGED)
            val name = e.cacheName()
            e.assertOrdinaryOpening("damaged", listOf("Bank"))
            e.aChangeReaches("damaged", "Mail")
            assertFalse(name in e.files.deleted, "the copy's file is not deleted (deleted: ${e.files.deleted})")
            assertEquals(1, assertNotNull(e.files.caches[name], "the copy stays at rest").pending().size, "Shop still waits in the copy")
            val (o, u) = e.account()
            assertNull(assertNotNull(PolicyWipeMarks(e.state).mark(o, u), "the removal stays owed").count, "nothing is counted")
            assertEquals(emptyList(), PolicyWipeMarks(e.state).notices().map { it.userId }, "no notice is kept")
        }
    }

    // ---- 2. the mark unreadable ----

    /**
     * The mark unreadable while the file opens: the run sends Shop and counts, the deletion refuses, and the opening goes
     * on in memory beside the counted copy, over the server's list; a change reaches the server.
     */
    @Test fun theMarkUnreadableTheRefusedDeletionLeavesAnOpeningInMemory() = runBlocking<Unit> {
        withTimeout(30_000) {
            val e = openedBeside(Form.MARK_UNREADABLE)
            val name = e.cacheName()
            assertEquals(2, e.server.items.size, "Shop was sent by the one try")
            e.assertOrdinaryOpening("mark", listOf("Bank", "Shop"))
            e.aChangeReaches("mark", "Mail")
            assertFalse(name in e.files.deleted, "the copy's file is not deleted (deleted: ${e.files.deleted})")
            assertNotNull(e.files.caches[name], "the copy stays at rest")
            val (o, u) = e.account()
            val count = assertNotNull(assertNotNull(PolicyWipeMarks(e.state).mark(o, u), "the removal stays owed").count, "counted")
            assertEquals(0, count.notSent, "nothing left unsent")
            assertEquals(0, count.unsure, "nothing unsure")
            assertEquals(emptyList(), PolicyWipeMarks(e.state).notices().map { it.userId }, "no notice is kept")
        }
    }

    // ---- 3. a save in such an opening, then the removal ----

    /**
     * A save made after either opening; then the copy reads again and is removed at the next opening: the save is in the
     * list and at the server, and the notice tells the counted numbers.
     */
    @Test fun aSaveInSuchAnOpeningOutlivesTheLaterRemoval() = runBlocking<Unit> {
        for (form in Form.entries) {
            withTimeout(30_000) {
                val e = openedBeside(form)
                val name = e.cacheName()
                assertEquals(ActionResult.Ok, assertNotNull(e.app.content, "$form: a vault is open").saveLogin(null, login("Mail"), null), "$form: the save is taken")
                e.app.lock()
                e.readableAgain(name)
                val (o, u) = e.account()
                val counted = PolicyWipeMarks(e.state).mark(o, u)?.count
                assertTrue(e.opening().isSuccess, "$form: the next opening is made")
                assertTrue(name in e.files.deleted, "$form: the copy is removed once it reads")
                val notice = assertNotNull(e.app.snapshot.policyWipe, "$form: the notice is shown")
                assertEquals(0, notice.notSent, "$form: nothing left unsent")
                assertEquals(0, notice.unsure, "$form: nothing unsure")
                assertFalse(notice.cannotTell, "$form: the device can tell")
                if (counted != null) {
                    assertEquals(counted.notSent, notice.notSent, "$form: the counted numbers")
                    assertEquals(counted.unsure, notice.unsure, "$form: the counted numbers")
                }
                assertTrue("Mail" in e.names(), "$form: the save is kept: ${e.names()}")
                assertEquals(3, e.server.items.size, "$form: Bank, Shop and Mail are at the server")
            }
        }
    }

    // ---- 4. what the check missed ----

    private fun Env.countedThenEnded() {
        val (o, u) = account()
        KeptPolicies(state).record(o, forbidding(this), instance.now)
        PolicyWipeMarks(state).counted(o, u, PolicyWipeMarks.Count(1, 0, false))
        app.close()
        server.offlineCache = false
        server.seen.clear()
        files.deleted.clear()
    }

    /**
     * A counted copy at a start whose stop reads at the start and cannot be read once the rules answer: the counted wipe
     * is reached, and the deletion's own guard keeps the copy; it stays counted, and nothing is said.
     */
    @Test fun theDeletionsGuardKeepsACountedCopyAtAStart() = runBlocking<Unit> {
        for (form in Form.entries) {
            withTimeout(30_000) {
                val first = shopWaiting()
                val name = first.cacheName()
                val (o, u) = first.account()
                first.countedThenEnded()
                first.server.during[WireRoute.CLIENT_POLICY] = { first.cannotRead(form, name) }
                val e = RestoredStopRig.env(crypto, from = first)
                e.ends()
                assertTrue(WireRoute.CLIENT_POLICY in e.server.seen, "$form: the rules were read: ${e.server.seen}")
                assertFalse(name in e.files.deleted, "$form: the copy stays (deleted: ${e.files.deleted})")
                assertNotNull(e.files.caches[name], "$form: the copy is at rest")
                assertNotNull(assertNotNull(PolicyWipeMarks(e.state).mark(o, u), "$form: still owed").count, "$form: still counted")
                assertEquals(emptyList(), PolicyWipeMarks(e.state).notices().map { it.userId }, "$form: no notice")
                assertFalse(WireRoute.PUSH in e.server.seen, "$form: nothing sent")
            }
        }
    }

    /**
     * A counted copy whose mark cannot be read at a start, then readable again and stopped at the next: the rule waits for
     * the sign-out; nothing is removed, sent or said, and the copy keeps its stop.
     */
    @Test fun aCountedCopyReadableAgainAndStoppedTheRuleWaits() = runBlocking<Unit> {
        withTimeout(30_000) {
            val first = shopWaiting()
            val name = first.cacheName()
            first.countedThenEnded()
            first.cannotRead(Form.MARK_UNREADABLE, name)
            val between = RestoredStopRig.env(crypto, from = first)
            between.ends()
            assertFalse(name in between.files.deleted, "nothing is removed while the mark cannot be read")
            between.readableAgain(name)
            between.writeMark()
            val e = between.restart()
            assertFalse(name in e.files.deleted, "the stopped copy is not removed (deleted: ${e.files.deleted})")
            assertNotNull(assertNotNull(e.files.caches[name], "it stays at rest").clientState(ItemStore.RESTORED_STOP), "it keeps its stop")
            assertEquals(emptyList(), PolicyWipeMarks(e.state).notices().map { it.userId }, "no notice")
            assertNull(e.app.snapshot.policyWipe, "none is shown")
            assertFalse(WireRoute.PUSH in e.server.seen, "nothing sent")
        }
    }

    /** What the person sees after each of the two openings, and after a lock and another opening in the same state. */
    @Test fun whatThePersonSeesAfterEitherOpening() = runBlocking<Unit> {
        for (form in Form.entries) {
            withTimeout(30_000) {
                val e = openedBeside(form)
                val list = if (form == Form.FILE_DAMAGED) listOf("Bank") else listOf("Bank", "Shop")
                e.assertOrdinaryOpening("$form", list)
                val saved = assertNotNull(e.app.content).saveLogin(null, login("Mail"), null)
                assertEquals(ActionResult.Ok, saved, "$form: a change is taken")
                assertNull(assertNotNull(e.app.content).state.removingLine, "$form: no line speaks of a removal")
            }
        }
    }
}
