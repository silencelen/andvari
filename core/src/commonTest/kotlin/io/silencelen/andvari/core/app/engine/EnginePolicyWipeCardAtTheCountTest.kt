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
import io.silencelen.andvari.core.client.session.KeptPolicies
import io.silencelen.andvari.core.client.session.PolicyWipeMarks
import io.silencelen.andvari.core.crypto.KdfParams
import io.silencelen.andvari.core.crypto.createCryptoProvider
import io.silencelen.andvari.core.model.wire.ClientPolicy
import io.silencelen.andvari.core.model.wire.SignupMode
import io.silencelen.andvari.core.model.wire.SignupPolicy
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
 * A removal of a kept copy under a rule against copies counts, and a count made earlier is completed, only on a card of
 * its server that verified in this start:
 * - a try held because nothing could be sent and no card verified is made, with its removal, once a card verifies;
 * - a count from an earlier start is not completed on a rules answer alone.
 *
 * The bed: a copy at rest with "Bank" synced and "Shop" waiting.
 */
class EnginePolicyWipeCardAtTheCountTest {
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
            "rule ${app.policies.get(o)?.offlineCacheAllowed}, notice notSent=${n?.notSent} unsure=${n?.unsure}"
    }

    private fun Env.assertNothingCountedOrRemoved(name: String, what: String) {
        val (o, u) = account()
        assertFalse(name in files.deleted, "the copy is not removed: $what")
        assertNotNull(files.caches[name], "the copy stays: $what")
        assertNull(assertNotNull(PolicyWipeMarks(state).mark(o, u), "the removal stays owed: $what").count, "and is not counted: $what")
        assertNull(app.snapshot.policyWipe, "no notice: $what")
    }

    /** A new start opened on the copy at rest with the card's route not answered; then a rule against copies is kept. */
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

    /** The held try with nothing to send: once a card verifies in this start, its one try is made and the copy goes. */
    @Test fun aTryThatSendsNothingIsMadeOnceACardVerifies() = runBlocking<Unit> {
        val e = keptFromBeforeThisStart(deniedOnly())
        val name = e.cacheName()
        val (o, _) = e.account()
        e.app.policies.fetch(e.app.clientFor(o), e.instance.now)
        e.app.policyWipe.running?.join()
        e.assertNothingCountedOrRemoved(name, e.describe("nothing to send, none verified"))

        e.server.override.remove(WireRoute.INSTANCE)
        e.app.trust.refresh(o)
        e.app.policyWipe.running?.join()
        val after = e.describe("nothing to send, then verified")
        assertTrue(e.app.trust.cardVerifiedThisStart(o), "the card verifies: $after")
        assertTrue(name in e.files.deleted, "the copy is removed after its one try: $after")
        val notice = assertNotNull(e.app.snapshot.policyWipe, after)
        assertEquals(0, notice.unsure, after)
    }

    /**
     * A copy counted at an earlier start, its removal not made; at this start the rules answer forbids it while no card
     * verifies: the copy stays, still counted. Once a card verifies in this start, the removal is completed.
     */
    @Test fun aCountedCopyIsNotCompletedOnARulesAnswerAloneWithNoCardThisStart() = runBlocking<Unit> {
        val first = shopWaiting()
        val name = first.cacheName()
        val (o, u) = first.account()
        first.app.lock()
        KeptPolicies(first.state).record(o, ClientPolicy(
            emptyMap(), KdfParams.DEFAULT, 300, 30, false, 3600, 30, 1, 1, first.instance.now, SignupPolicy(SignupMode.OPEN, false, true, 0), false,
        ), first.instance.now)
        PolicyWipeMarks(first.state).counted(o, u, PolicyWipeMarks.Count(1, 0, false))
        first.app.close()
        first.server.down = false
        first.server.offlineCache = false
        first.server.override[WireRoute.INSTANCE] = noAnswer
        first.server.seen.clear()
        val e = RestoredStopRig.env(crypto, from = first)
        e.app.policyWipe.counting?.join()
        val what = e.describe("counted earlier, card not answered at this start")
        assertEquals(AppPhase.LOCKED, e.app.snapshot.phase, what)
        assertTrue(WireRoute.CLIENT_POLICY in e.server.seen, "the rules were read: $what")
        assertFalse(e.app.trust.cardVerifiedThisStart(o), "no card verified in this start: $what")
        assertNotNull(e.files.caches[name], "the copy stays: $what")
        assertFalse(name in e.files.deleted, "nothing of it is deleted: $what")
        assertNotNull(assertNotNull(PolicyWipeMarks(e.state).mark(o, u), "the mark stays: $what").count, "still counted: $what")

        e.server.override.remove(WireRoute.INSTANCE)
        e.app.trust.refresh(o)
        e.app.policyWipe.counting?.join()
        val after = e.describe("then verified")
        assertTrue(e.app.trust.cardVerifiedThisStart(o), "the card verifies: $after")
        assertTrue(name in e.files.deleted, "the counted copy is removed: $after")
        assertNull(PolicyWipeMarks(e.state).mark(o, u), "the mark ends: $after")
    }
}
