package io.silencelen.andvari.core.app.engine

import io.silencelen.andvari.core.app.ActionResult
import io.silencelen.andvari.core.app.AppPhase
import io.silencelen.andvari.core.app.VaultUnlockResult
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
import io.silencelen.andvari.core.model.wire.WireError
import io.silencelen.andvari.core.model.wire.WireRoute
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * A removal owed under a rule against copies counts and removes the copy only where a card of its server verified in this
 * start of the engine, whatever road brought the run to its count:
 * - the card's route answered with a refusal of the server (503, 429) and no card verified in this start;
 * - no request carrying a credential made at all (only changes that cannot be sent wait);
 * - a kept session its server ended, at a new start;
 * a pin that turns damaged, or a move left unfinished, during the try holds it as before, each on its own; a device with
 * no answer from the server, and a server whose card verified in this start, act as before.
 *
 * The bed: a copy at rest with "Bank" synced and "Shop" waiting.
 */
class EnginePolicyWipeNoCardThisStartTest {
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

    /** A copy at rest whose only change waiting is one the server denied, set aside: nothing of it can be sent. */
    private suspend fun deniedOnly(): Env {
        val e = RestoredStopRig.env(crypto)
        e.copyAtRest()
        e.server.denyPushes = true
        e.server.override[WireRoute.SYNC] = noAnswer
        assertEquals(ActionResult.Ok, assertNotNull(e.app.content).saveLogin(null, login("Denied"), null))
        e.server.denyPushes = false
        e.server.override.remove(WireRoute.SYNC)
        e.server.down = true
        return e
    }

    private fun Env.describe(how: String): String {
        val (o, u) = account()
        val n = app.snapshot.policyWipe
        return "$how: seen ${server.seen}, deleted ${files.deleted}, mark ${PolicyWipeMarks(state).mark(o, u)?.count?.let { "counted" } ?: "uncounted or none"}, " +
            "rule ${app.policies.get(o)?.offlineCacheAllowed}, notice notSent=${n?.notSent} unsure=${n?.unsure} lines=${n?.lines?.map { it.key }}"
    }

    /** Nothing counted or removed: the copy stays, the removal is owed and not counted, and there is no notice. */
    private fun Env.assertNothingCountedOrRemoved(name: String, what: String) {
        val (o, u) = account()
        assertFalse(name in files.deleted, "the copy is not removed: $what")
        assertNotNull(files.caches[name], "the copy stays: $what")
        assertNull(assertNotNull(PolicyWipeMarks(state).mark(o, u), "the removal stays owed: $what").count, "and is not counted: $what")
        assertNull(app.snapshot.policyWipe, "no notice: $what")
    }

    /** As [assertNothingCountedOrRemoved], with Shop still waiting and the open vault closed for writing. */
    private fun Env.assertHeld(name: String, what: String) {
        assertNothingCountedOrRemoved(name, what)
        assertEquals(1, server.items.size, "Shop did not reach the server: $what")
        assertEquals(1, assertNotNull(files.caches[name]).pending().size, "Shop still waits: $what")
        assertTrue(app.snapshot.policyWipeOwed, "the app says a removal is owed: $what")
        assertTrue(assertNotNull(app.vault, "the vault stays open to read: $what").wipeOwed, "closed for writing: $what")
    }

    /**
     * [first]'s device at a new start, opened on its copy at rest with the card's route not answered, under rules that
     * allow the copy; then a rule against copies is kept as an earlier start keeps it, with its removal owed.
     */
    private suspend fun keptFromBeforeThisStart(first: Env): Env {
        first.app.lock()
        first.app.close()
        first.server.override[WireRoute.INSTANCE] = noAnswer
        val e = RestoredStopRig.env(crypto, from = first)
        assertEquals(VaultUnlockResult.DONE, e.app.unlock(e.app.snapshot.locked!!, STRONG), "opened on the copy at rest")
        val (o, u) = e.account()
        assertFalse(e.app.trust.cardVerifiedThisStart(o), "no card verified in this start")
        e.server.offlineCache = false
        assertNotNull(KeptPolicies(e.state).fetch(e.server, e.instance.now), "the rule against copies is kept")
        PolicyWipeMarks(e.state).owe(o, u)
        e.server.down = false
        e.server.seen.clear()
        return e
    }

    /**
     * The rule was kept before this start; this start's rules are read and answered, and the card's route is answered
     * with a refusal of the server ([status]) while no card has verified in this start: the try is held. Once a card
     * verifies in this start, Shop is sent and the copy goes. While it is held, the way to forget the server is there.
     */
    private suspend fun refusedCardRouteHolds(status: Int) {
        val e = keptFromBeforeThisStart(shopWaiting())
        val name = e.cacheName()
        val (o, _) = e.account()
        e.server.override[WireRoute.INSTANCE] = WireResult.Refused(status, WireError("unavailable", "try later"))
        e.app.policies.fetch(e.app.clientFor(o), e.instance.now)
        e.app.policyWipe.running?.join()
        val what = e.describe("card route answered $status, none verified in this start")
        assertTrue(WireRoute.CLIENT_POLICY in e.server.seen, "this start's rules were read: $what")
        assertTrue(WireRoute.INSTANCE in e.server.seen, "the card's route was asked: $what")
        assertTrue(WireRoute.PUSH !in e.server.seen, "the push never left: $what")
        e.assertHeld(name, what)
        assertNotNull(e.app.instancePart.forgetServerCheck(assertNotNull(e.app.snapshot.instance)), "forgetting the server is offered: $what")

        e.server.override.remove(WireRoute.INSTANCE)
        e.app.instancePart.refresh()
        e.app.policyWipe.running?.join()
        val after = e.describe("verified in this start")
        assertTrue(e.app.trust.cardVerifiedThisStart(o), "the card verifies: $after")
        assertEquals(2, e.server.items.size, "Shop reached the server: $after")
        assertTrue(name in e.files.deleted, "the copy is removed after its one try: $after")
        val notice = assertNotNull(e.app.snapshot.policyWipe, after)
        assertEquals(0, notice.notSent, after)
        assertEquals(0, notice.unsure, after)
    }

    @Test fun aCardRouteAnswered503WithNoCardVerifiedInThisStartHoldsTheTry() = runBlocking<Unit> { refusedCardRouteHolds(503) }

    @Test fun aCardRouteAnswered429WithNoCardVerifiedInThisStartHoldsTheTry() = runBlocking<Unit> { refusedCardRouteHolds(429) }

    /**
     * Only a change the server denied waits, so the try makes no request that carries a credential: no card is read and
     * none verified in this start. Nothing is counted or removed.
     */
    @Test fun aTryThatSendsNothingWithNoCardVerifiedInThisStartIsHeld() = runBlocking<Unit> {
        val e = keptFromBeforeThisStart(deniedOnly())
        val name = e.cacheName()
        val (o, _) = e.account()
        assertEquals(1, assertNotNull(e.files.caches[name]).stagedDenied().size, "the denied change is set aside")
        e.app.policies.fetch(e.app.clientFor(o), e.instance.now)
        e.app.policyWipe.running?.join()
        val what = e.describe("nothing to send, none verified in this start")
        assertTrue(WireRoute.CLIENT_POLICY in e.server.seen, "this start's rules were read: $what")
        assertTrue(e.server.seen.none { !it.credentialFree }, "no request that carries a credential: $what")
        e.assertNothingCountedOrRemoved(name, what)
        assertEquals(1, assertNotNull(e.files.caches[name]).stagedDenied().size, "the denied change stays: $what")
    }

    /**
     * A session its server ended, kept with a rule against copies and its removal owed, at a new start with the card not
     * read: the run reads the rules (no credential) and can send nothing; nothing is counted or removed. Once a card
     * verifies in this start, the one try counts Shop as not sent and the copy goes.
     */
    @Test fun aSessionItsServerEndedWithNoCardVerifiedInThisStartIsHeld() = runBlocking<Unit> {
        val first = shopWaiting()
        val name = first.cacheName()
        val (o, u) = first.account()
        first.app.keeper.endedByServer(o)
        assertTrue(assertNotNull(first.app.keeper.session).endedByServer)
        first.server.offlineCache = false
        assertNotNull(KeptPolicies(first.state).fetch(first.server, first.instance.now), "the rule against copies is kept")
        PolicyWipeMarks(first.state).owe(o, u)
        first.app.lock()
        first.app.close()
        first.server.override[WireRoute.INSTANCE] = noAnswer
        first.server.down = false
        first.server.seen.clear()
        val e = RestoredStopRig.env(crypto, from = first)
        e.app.policyWipe.startIfOwed()
        e.app.policyWipe.running?.join()
        val what = e.describe("ended, none verified in this start")
        assertFalse(e.app.trust.cardVerifiedThisStart(o), "no card verified in this start: $what")
        assertTrue(WireRoute.CLIENT_POLICY in e.server.seen, "the run read the rules: $what")
        assertTrue(WireRoute.PUSH !in e.server.seen, "nothing was sent: $what")
        e.assertNothingCountedOrRemoved(name, what)
        assertEquals(1, e.server.items.size, "Shop did not reach the server: $what")

        e.server.override.remove(WireRoute.INSTANCE)
        e.app.instancePart.refresh()
        e.app.policyWipe.running?.join()
        val after = e.describe("ended, verified in this start")
        assertTrue(e.app.trust.cardVerifiedThisStart(o), "the card verifies: $after")
        assertTrue(name in e.files.deleted, "the copy is removed after its one try: $after")
        assertEquals(1, assertNotNull(e.app.snapshot.policyWipe, after).notSent, after)
    }

    private fun Env.takeOutOfForce(damaged: Boolean) {
        val o = instance.origin
        if (damaged) state.set(PinStore.KEY_PREFIX + o, "{") else state.set(PinStore.MOVE_PREFIX + o, "https://old.example")
    }

    /** A removal owed while the card verified; the pin turns damaged (or a move is left unfinished) during the try. */
    private suspend fun pinLeavesForceDuringTheTry(damaged: Boolean) {
        val e = shopWaiting()
        val name = e.cacheName()
        val (o, _) = e.account()
        e.server.down = false
        e.server.offlineCache = false
        e.server.during[WireRoute.CLIENT_POLICY] = {
            e.server.during[WireRoute.CLIENT_POLICY] = { e.takeOutOfForce(damaged) }
        }
        e.server.seen.clear()
        assertNotNull(e.app.policies.fetch(e.app.clientFor(o), e.instance.now), "the rules were read with the card verified")
        e.app.policyWipe.running?.join()
        val what = e.describe(if (damaged) "damaged during the try" else "moving during the try")
        assertTrue(e.app.trust.cardVerifiedThisStart(o), "a card verified in this start: $what")
        assertEquals(2, e.server.seen.count { it == WireRoute.CLIENT_POLICY }, "the run read the rules: $what")
        assertTrue(e.server.seen.none { !it.credentialFree }, "no request that carries a credential reached the server: $what")
        e.assertHeld(name, what)
    }

    @Test fun aPinDamagedDuringTheTryHoldsIt() = runBlocking<Unit> { pinLeavesForceDuringTheTry(damaged = true) }

    @Test fun aMoveLeftUnfinishedDuringTheTryHoldsIt() = runBlocking<Unit> { pinLeavesForceDuringTheTry(damaged = false) }

    /**
     * A new start under a rule against copies kept from before, its removal owed, with the card's route not answered:
     * the opening is refused (the keys are at the server, and nothing that carries a credential goes before a card
     * verifies), so the app stays locked, and nothing is sent, counted or removed.
     */
    @Test fun aNewStartUnderAKeptRuleWithNoCardDoesNotOpen() = runBlocking<Unit> {
        val first = shopWaiting()
        val name = first.cacheName()
        val (o, u) = first.account()
        first.server.offlineCache = false
        assertNotNull(KeptPolicies(first.state).fetch(first.server, first.instance.now), "the rule against copies is kept")
        PolicyWipeMarks(first.state).owe(o, u)
        first.app.lock()
        first.app.close()
        first.server.override[WireRoute.INSTANCE] = noAnswer
        first.server.down = false
        first.server.seen.clear()
        val e = RestoredStopRig.env(crypto, from = first)
        val opened = e.app.unlock(e.app.snapshot.locked!!, STRONG)
        e.app.policyWipe.running?.join()
        val what = e.describe("new start, kept rule, card not answered: unlock $opened, phase ${e.app.snapshot.phase}, vault ${e.app.vault != null}")
        assertEquals(VaultUnlockResult.KEYS_AT_SERVER_UNREACHABLE, opened, "the copy at rest does not open under the kept rule: $what")
        assertEquals(AppPhase.LOCKED, e.app.snapshot.phase, what)
        assertFalse(e.app.trust.cardVerifiedThisStart(o), "no card verified in this start: $what")
        assertTrue(WireRoute.PUSH !in e.server.seen, "nothing was sent: $what")
        e.assertNothingCountedOrRemoved(name, what)
        assertEquals(1, e.server.items.size, "Shop did not reach the server: $what")
    }
}
