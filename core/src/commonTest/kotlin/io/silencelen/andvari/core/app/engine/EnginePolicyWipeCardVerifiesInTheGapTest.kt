package io.silencelen.andvari.core.app.engine

import io.silencelen.andvari.core.app.ActionResult
import io.silencelen.andvari.core.app.VaultUnlockResult
import io.silencelen.andvari.core.app.engine.RestoredStopRig.STRONG
import io.silencelen.andvari.core.app.engine.RestoredStopRig.account
import io.silencelen.andvari.core.app.engine.RestoredStopRig.cacheName
import io.silencelen.andvari.core.app.engine.RestoredStopRig.copyAtRest
import io.silencelen.andvari.core.app.engine.RestoredStopRig.login
import io.silencelen.andvari.core.client.net.NoAnswerKind
import io.silencelen.andvari.core.client.net.WireResult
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
import kotlin.test.assertTrue

/**
 * A removal held because no card of its server verified in this start: a card that verifies on another road after the
 * run's check and before its wait for the card is taken up once the run ends, so the one try and the removal follow
 * without another opening. The bed: a copy at rest with "Bank" synced and "Shop" waiting, a rule against copies kept
 * from before this start, and the card's route refused by the server.
 */
class EnginePolicyWipeCardVerifiesInTheGapTest {
    private val crypto = createCryptoProvider()

    @Test fun aCardThatVerifiesBetweenTheCheckAndTheWaitIsTakenUp() = runBlocking<Unit> {
        val first = RestoredStopRig.env(crypto)
        first.copyAtRest()
        first.server.down = true
        assertEquals(ActionResult.Ok, assertNotNull(first.app.content).saveLogin(null, login("Shop"), null))
        first.app.lock()
        first.app.close()
        first.server.override[WireRoute.INSTANCE] = WireResult.NoAnswer(NoAnswerKind.TRANSPORT)
        val e = RestoredStopRig.env(crypto, from = first)
        assertEquals(VaultUnlockResult.DONE, e.app.unlock(e.app.snapshot.locked!!, STRONG), "opened on the copy at rest")
        val name = e.cacheName()
        val (o, u) = e.account()
        assertFalse(e.app.trust.cardVerifiedThisStart(o), "no card verified in this start")
        e.server.offlineCache = false
        assertNotNull(KeptPolicies(e.state).fetch(e.server, e.instance.now), "the rule against copies is kept")
        PolicyWipeMarks(e.state).owe(o, u)
        e.server.down = false
        e.server.override[WireRoute.INSTANCE] = WireResult.Refused(503, WireError("unavailable", "try later"))

        var landed = 0
        e.app.policyWipe.beforeWaiting = { origin ->
            if (landed++ == 0) {
                e.server.override.remove(WireRoute.INSTANCE)
                e.app.trust.refresh(origin)
            }
        }
        e.app.policies.fetch(e.app.clientFor(o), e.instance.now)
        // The held run, then the one its card's verify starts: each waited for, within a bound.
        for (i in 0 until 10) {
            val r = e.app.policyWipe.running ?: break
            r.join()
            if (e.app.policyWipe.running === r) break
        }
        e.app.policyWipe.beforeWaiting = null
        val n = e.app.snapshot.policyWipe
        val after = "seen ${e.server.seen}, deleted ${e.files.deleted}, landed $landed, notice notSent=${n?.notSent}"
        assertEquals(1, landed, "the verify landed between the check and the wait: $after")
        assertTrue(e.app.trust.cardVerifiedThisStart(o), "the card verifies: $after")
        assertEquals(2, e.server.items.size, "Shop reached the server: $after")
        assertTrue(name in e.files.deleted, "the copy is removed after its one try: $after")
        assertEquals(0, assertNotNull(n, after).notSent, after)
    }
}
