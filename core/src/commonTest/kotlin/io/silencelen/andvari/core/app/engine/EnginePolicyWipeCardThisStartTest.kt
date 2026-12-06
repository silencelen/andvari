package io.silencelen.andvari.core.app.engine

import io.silencelen.andvari.core.app.ActionResult
import io.silencelen.andvari.core.app.AppPhase
import io.silencelen.andvari.core.app.VaultUnlockResult
import io.silencelen.andvari.core.app.content.ContentCopy
import io.silencelen.andvari.core.app.engine.RestoredStopRig.Env
import io.silencelen.andvari.core.app.engine.RestoredStopRig.STRONG
import io.silencelen.andvari.core.app.engine.RestoredStopRig.account
import io.silencelen.andvari.core.app.engine.RestoredStopRig.cacheName
import io.silencelen.andvari.core.app.engine.RestoredStopRig.copyAtRest
import io.silencelen.andvari.core.app.engine.RestoredStopRig.login
import io.silencelen.andvari.core.client.net.NoAnswerKind
import io.silencelen.andvari.core.client.net.WireResult
import io.silencelen.andvari.core.client.pin.PinStore
import io.silencelen.andvari.core.client.session.KeptPolicies
import io.silencelen.andvari.core.client.session.PolicyWipeMarks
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
 * The removal of a copy that a rule against copies owes acts only on the word of a server whose identity card verified in
 * this start of the engine, and holds its one try where the pin stops being in force during it:
 * - a pin that is forked, damaged or moving keeps no newly forbidding rule;
 * - a pin that turns damaged or moving during the try holds it, as a fork does;
 * - a forbidding rule kept from before this start, whose try meets a card that could not be read while no card has
 *   verified in this start, holds the try until a card verifies;
 * - a device with no answer from the server acts as before;
 * - a server whose card verified in this start counts and removes only on its card verified again right before the
 *   count: where that read does not verify, the try is held until a card verifies.
 *
 * The bed: a copy at rest with "Bank" synced and "Shop" waiting.
 */
class EnginePolicyWipeCardThisStartTest {
    private val crypto = createCryptoProvider()

    private val noAnswer = WireResult.NoAnswer(NoAnswerKind.TRANSPORT)

    private suspend fun shopWaiting(): Env {
        val e = RestoredStopRig.env(crypto)
        e.copyAtRest()
        e.server.down = true
        assertEquals(ActionResult.Ok, assertNotNull(e.app.content).saveLogin(null, login("Shop"), null))
        assertEquals(1, e.server.items.size, "Bank reached the server")
        return e
    }

    private fun Env.describe(how: String): String {
        val (o, u) = account()
        val n = app.snapshot.policyWipe
        return "$how: seen ${server.seen}, deleted ${files.deleted}, mark ${PolicyWipeMarks(state).mark(o, u)?.count?.let { "counted" } ?: "uncounted or none"}, " +
            "rule ${app.policies.get(o)?.offlineCacheAllowed}, notice notSent=${n?.notSent} unsure=${n?.unsure} lines=${n?.lines?.map { it.key }}"
    }

    /** Nothing is counted or removed: Shop still waits, the removal is owed and not counted, and there is no notice. */
    private fun Env.assertHeld(name: String, what: String) {
        val (o, u) = account()
        assertEquals(1, server.items.size, "Shop did not reach the server: $what")
        assertFalse(name in files.deleted, "the copy is not removed: $what")
        assertEquals(1, assertNotNull(files.caches[name], "the copy stays: $what").pending().size, "Shop still waits: $what")
        assertNull(assertNotNull(PolicyWipeMarks(state).mark(o, u), "the removal stays owed: $what").count, "and is not counted: $what")
        assertTrue(app.snapshot.policyWipeOwed, "the app says a removal is owed: $what")
        assertNull(app.snapshot.policyWipe, "no notice: $what")
    }

    private enum class NotInForce { FORKED, DAMAGED, MOVING, ABSENT }

    private fun Env.takeOutOfForce(how: NotInForce) {
        val o = instance.origin
        val store = PinStore(state)
        when (how) {
            NotInForce.ABSENT -> store.remove(o)
            NotInForce.FORKED -> assertTrue(store.markForked(assertNotNull(store.get(o))), "the fork is recorded")
            NotInForce.DAMAGED -> state.set(PinStore.KEY_PREFIX + o, "{")
            NotInForce.MOVING -> state.set(PinStore.MOVE_PREFIX + o, "https://old.example")
        }
    }

    /**
     * A rule that newly forbids the copy is answered while the pin stops being in force (forked, damaged, or a move not
     * finished) during its read: no card verifies now, so the rule is not kept and owes nothing.
     */
    @Test fun aRuleAnsweredAfterThePinLeftForceIsNotKept() = runBlocking<Unit> {
        val kept = ArrayList<String>()
        for (how in NotInForce.values()) {
            val e = shopWaiting()
            val name = e.cacheName()
            val (o, u) = e.account()
            e.server.down = false
            e.server.offlineCache = false
            e.server.during[WireRoute.CLIENT_POLICY] = { e.takeOutOfForce(how) }
            e.server.seen.clear()
            e.app.policies.fetch(e.app.clientFor(o), e.instance.now)
            e.app.policyWipe.running?.join()
            val what = e.describe("$how")
            assertTrue(WireRoute.CLIENT_POLICY in e.server.seen, "the rules were read: $what")
            if (e.app.policies.get(o)?.offlineCacheAllowed == false) kept += "rule kept at $what"
            if (PolicyWipeMarks(e.state).mark(o, u) != null) kept += "removal owed at $what"
            if (name in e.files.deleted) kept += "copy removed at $what"
        }
        assertEquals(emptyList(), kept, "the forbidding rule is not kept and owes nothing")
    }

    /**
     * A removal owed while the card verified; the pin turns damaged, or a move is left unfinished, while the run reads
     * the rules: the try is held as at a fork. Nothing is counted or removed, and Shop still waits.
     */
    @Test fun aPinThatLeavesForceDuringTheTryHoldsItAsAFork() = runBlocking<Unit> {
        for (how in listOf(NotInForce.DAMAGED, NotInForce.MOVING)) {
            val e = shopWaiting()
            val name = e.cacheName()
            val (o, _) = e.account()
            e.server.down = false
            e.server.offlineCache = false
            e.server.during[WireRoute.CLIENT_POLICY] = {
                e.server.during[WireRoute.CLIENT_POLICY] = { e.takeOutOfForce(how) }
            }
            e.server.seen.clear()
            assertNotNull(e.app.policies.fetch(e.app.clientFor(o), e.instance.now), "the rules were read with the card verified")
            e.app.policyWipe.running?.join()
            val what = e.describe("$how during the try")
            assertEquals(2, e.server.seen.count { it == WireRoute.CLIENT_POLICY }, "the run read the rules: $what")
            assertTrue(e.server.seen.none { !it.credentialFree }, "no request that carries a credential reached the server: $what")
            e.assertHeld(name, what)
        }
    }

    /**
     * A new start opened on the device's own copy with the server not reached and its card not read, under rules that
     * allow the copy; then a rule against copies is kept as an earlier start keeps it, with its removal owed.
     */
    private suspend fun keptFromBeforeThisStart(): Env {
        val first = shopWaiting()
        first.app.lock()
        first.app.close()
        val e = RestoredStopRig.env(crypto, from = first)
        e.server.override[WireRoute.INSTANCE] = noAnswer
        assertEquals(VaultUnlockResult.DONE, e.app.unlock(e.app.snapshot.locked!!, STRONG), "opened on the copy at rest")
        val (o, u) = e.account()
        assertFalse(e.app.trust.checkedHere(o), "no card verified in this start")
        e.server.offlineCache = false
        assertNotNull(KeptPolicies(e.state).fetch(e.server, e.instance.now), "the rule against copies is kept")
        PolicyWipeMarks(e.state).owe(o, u)
        e.server.down = false
        e.server.seen.clear()
        return e
    }

    /**
     * The rule was kept before this start; this start's read of the rules is answered, and the card read in front of the
     * first push gets no answer, with no card verified in this start: the try is held (nothing counted, nothing removed,
     * closed for writing, the removal owed). Once a card verifies in this start, Shop is sent and the copy goes.
     */
    @Test fun aRuleKeptBeforeThisStartWaitsForACardVerifiedInThisStart() = runBlocking<Unit> {
        val e = keptFromBeforeThisStart()
        val name = e.cacheName()
        val (o, _) = e.account()
        e.app.policies.fetch(e.app.clientFor(o), e.instance.now)
        e.app.policyWipe.running?.join()
        val what = e.describe("card not read, none verified in this start")
        assertTrue(WireRoute.CLIENT_POLICY in e.server.seen, "this start's rules were read: $what")
        assertTrue(WireRoute.PUSH !in e.server.seen, "the push never left: $what")
        e.assertHeld(name, what)
        assertTrue(assertNotNull(e.app.vault, "the vault stays open to read: $what").wipeOwed, "closed for writing: $what")

        e.server.override.remove(WireRoute.INSTANCE)
        e.app.instancePart.refresh()
        e.app.policyWipe.running?.join()
        val after = e.describe("verified in this start")
        assertTrue(e.app.trust.checkedHere(o), "the card verifies: $after")
        assertEquals(2, e.server.items.size, "Shop reached the server: $after")
        assertTrue(name in e.files.deleted, "the copy is removed after its one try: $after")
        val notice = assertNotNull(e.app.snapshot.policyWipe, after)
        assertEquals(0, notice.notSent, after)
        assertEquals(0, notice.unsure, after)
    }

    /**
     * The same rule kept before this start, and the device offline: this start's read of the rules gets no answer, so
     * nothing is tried, counted or removed. At the next opening the server answers: one try, Shop is sent, the copy goes.
     */
    @Test fun anOfflineDeviceWaitsForTheServerAsBefore() = runBlocking<Unit> {
        val e = keptFromBeforeThisStart()
        val name = e.cacheName()
        e.server.override[WireRoute.CLIENT_POLICY] = noAnswer
        e.server.down = true
        e.app.policyWipe.startIfOwed()
        e.app.policyWipe.running?.join()
        val what = e.describe("offline")
        assertTrue(WireRoute.PUSH !in e.server.seen, "nothing was tried: $what")
        e.assertHeld(name, what)

        e.app.lock()
        e.server.override.clear()
        e.server.down = false
        e.server.seen.clear()
        val opened = e.app.unlock(e.app.snapshot.locked!!, STRONG)
        e.app.policyWipe.running?.join()
        val after = e.describe("opened, the server answers ($opened)")
        assertEquals(AppPhase.UNLOCKED, e.app.snapshot.phase, after)
        assertEquals(2, e.server.items.size, "Shop reached the server: $after")
        assertTrue(name in e.files.deleted, "the copy is removed after its one try: $after")
        val notice = assertNotNull(e.app.snapshot.policyWipe, after)
        assertEquals(0, notice.notSent, after)
        assertEquals(0, notice.unsure, after)
    }

    /**
     * A server whose card verified in this start; the rules forbid the copy, and from the run's own read of them on its
     * card route gives no answer, so the card read in front of the push gets none and the push never leaves.
     */
    private suspend fun provenThenCardNotRead(): Env {
        val e = shopWaiting()
        val (o, _) = e.account()
        e.server.down = false
        e.server.offlineCache = false
        e.server.during[WireRoute.CLIENT_POLICY] = {
            e.server.during[WireRoute.CLIENT_POLICY] = {
                e.server.override[WireRoute.INSTANCE] = noAnswer
                e.app.instancePart.refresh()
            }
        }
        e.server.seen.clear()
        assertNotNull(e.app.policies.fetch(e.app.clientFor(o), e.instance.now), "the rules were read with the card verified")
        e.app.policyWipe.running?.join()
        assertTrue(e.app.trust.cardVerifiedThisStart(o), "a card verified in this start")
        return e
    }

    /**
     * Held, as [assertHeld] says, and the person is told so by the lines of a removal held for the card: the vault is
     * closed for writing, and nothing says that the removal comes in a moment.
     */
    private suspend fun Env.assertHeldAndSaid(name: String, what: String) {
        assertHeld(name, what)
        assertTrue(assertNotNull(app.vault, "the vault stays open to read: $what").wipeOwed, "closed for writing: $what")
        val c = assertNotNull(app.content, what)
        assertEquals(ContentCopy.REMOVAL_HELD_LINE, c.state.removingLine, "the line that the removal waits for the card: $what")
        assertEquals(ActionResult.Failed(ContentCopy.COPY_REMOVAL_HELD), c.saveLogin(null, login("Late"), null), "a change is refused: $what")
    }

    /**
     * A server whose card verified in this start; its card route then gives no answer, in front of the push and right
     * before the count: nothing is counted or removed, the vault stays closed for writing, and the removal stays owed.
     * Once its card verifies again, the one try is made: Shop is sent, the copy goes, and the count is true.
     */
    @Test fun aServerProvenInThisStartGetsItsOneTryAndTheTrueCount() = runBlocking<Unit> {
        val e = provenThenCardNotRead()
        val name = e.cacheName()
        val (o, _) = e.account()
        val what = e.describe("proven, then the card not read")
        assertFalse(e.app.trust.checkedHere(o), "the card was not read in front of the push: $what")
        assertTrue(WireRoute.PUSH !in e.server.seen, "the push never left: $what")
        e.assertHeldAndSaid(name, what)

        e.server.override.remove(WireRoute.INSTANCE)
        e.server.seen.clear()
        e.app.instancePart.refresh()
        e.app.policyWipe.running?.join()
        val after = e.describe("the card verifies again")
        assertTrue(e.app.trust.checkedHere(o), "the card verifies: $after")
        assertEquals(2, e.server.items.size, "Shop reached the server: $after")
        assertTrue(name in e.files.deleted, "the copy is removed after its one try: $after")
        val notice = assertNotNull(e.app.snapshot.policyWipe, after)
        assertEquals(0, notice.notSent, after)
        assertEquals(0, notice.unsure, after)
    }

    /**
     * The same server, whose card never verifies again: however far the clock moves and however often the rules are read
     * and the run is started, nothing is counted or removed and the vault stays closed for writing.
     */
    @Test fun aServerProvenInThisStartWhoseCardNeverVerifiesAgainKeepsTheCopy() = runBlocking<Unit> {
        val e = provenThenCardNotRead()
        val name = e.cacheName()
        val (o, _) = e.account()
        val first = e.describe("proven, then the card not read")
        assertTrue(WireRoute.INSTANCE in e.server.seen, "the card was asked for: $first")
        e.assertHeldAndSaid(name, first)
        for (step in 1..3) {
            e.instance.now += 400L * 24 * 60 * 60 * 1000
            e.server.seen.clear()
            e.app.instancePart.refresh()
            e.app.policies.fetch(e.app.clientFor(o), e.instance.now)
            e.app.policyWipe.startIfOwed()
            e.app.policyWipe.running?.join()
            val what = e.describe("${step * 400} days on")
            assertFalse(e.app.trust.checkedHere(o), "the card does not verify: $what")
            assertTrue(e.server.seen.count { it == WireRoute.INSTANCE } < 10, "no loop of card reads: $what")
            assertTrue(WireRoute.PUSH !in e.server.seen, "nothing was sent: $what")
            e.assertHeld(name, what)
        }
    }
}
