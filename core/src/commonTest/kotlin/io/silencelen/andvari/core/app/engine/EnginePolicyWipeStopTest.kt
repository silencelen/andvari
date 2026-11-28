package io.silencelen.andvari.core.app.engine

import io.silencelen.andvari.core.app.ActionResult
import io.silencelen.andvari.core.app.engine.RestoredStopRig.account
import io.silencelen.andvari.core.app.engine.RestoredStopRig.cacheName
import io.silencelen.andvari.core.app.engine.RestoredStopRig.copyAtRest
import io.silencelen.andvari.core.app.engine.RestoredStopRig.login
import io.silencelen.andvari.core.app.engine.RestoredStopRig.unlock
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
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull

/**
 * The run of a rule that forbids copies, against a copy marked stopped and against its own sends: the wipe at a start
 * of a copy already counted does not remove a copy marked stopped (the operator's rule waits for the sign-out, decided
 * on 24 November 2026), and the run's own sends to a copy it found not stopped are not held by the rule of what a stopped
 * copy sends, also where nothing is open over the copy any more.
 */
class EnginePolicyWipeStopTest {
    private val crypto = createCryptoProvider()

    private fun forbidding(e: RestoredStopRig.Env) = ClientPolicy(
        emptyMap(), KdfParams.DEFAULT, 300, 30, false, 3600, 30, 1, 1, e.instance.now, SignupPolicy(SignupMode.OPEN, false, true, 0), false,
    )

    /** A copy counted by the rule's run and marked stopped after it: the start leaves it at rest, and nothing is owed of it. */
    @Test fun theWipeAtAStartDoesNotRemoveACopyMarkedStopped() = runBlocking<Unit> {
        val first = RestoredStopRig.env(crypto)
        first.copyAtRest()
        val name = first.cacheName()
        val (o, u) = first.account()
        first.app.lock()
        first.writeMark()
        KeptPolicies(first.state).record(o, forbidding(first), first.instance.now)
        PolicyWipeMarks(first.state).counted(o, u, PolicyWipeMarks.Count(0, 0, false))
        first.app.close()
        val e = RestoredStopRig.env(crypto, from = first)
        val cache = assertNotNull(e.files.caches[name], "the stopped copy stays at the start (deleted: ${e.files.deleted})")
        assertNotNull(cache.clientState(ItemStore.RESTORED_STOP), "with its mark")
        assertFalse(name in e.files.deleted, "nothing of it is deleted")
        assertNull(PolicyWipeMarks(e.state).mark(o, u), "nothing is owed of a stopped copy")
        assertNull(e.app.snapshot.policyWipe, "no notice says that it was removed")
    }

    /**
     * The run's own sends: a removal owed with 101 changes waiting (two requests of the run). While the server holds the
     * first, the person locks and the platform's consent is read again, so nothing open or remembered speaks for the copy;
     * the run's second request leaves all the same, and both reach the server.
     */
    @Test fun theRunsOwnSendsAreNotHeldWhereNothingIsOpenOverTheCopy() = runBlocking<Unit> {
        val e = RestoredStopRig.env(crypto)
        e.copyAtRest()
        val (o, u) = e.account()
        e.server.down = true
        val c = assertNotNull(e.app.content)
        for (i in 1..EnginePolicyWipe.BATCH + 1) assertEquals(ActionResult.Ok, c.saveLogin(null, login("Item $i"), null))
        e.app.lock()
        KeptPolicies(e.state).record(o, forbidding(e), e.instance.now)
        PolicyWipeMarks(e.state).owe(o, u)
        e.server.down = false
        e.server.offlineCache = false
        e.server.seen.clear()
        e.server.during[WireRoute.PUSH] = {
            e.app.lock()
            e.app.atRestConsentChanged()
        }
        e.unlock()
        e.app.policyWipe.running?.join()
        assertEquals(2, e.server.seen.count { it == WireRoute.PUSH }, "the run's two requests left: ${e.server.seen}")
        assertEquals(1 + EnginePolicyWipe.BATCH + 1, e.server.items.size, "every change reached the server")
    }
}
