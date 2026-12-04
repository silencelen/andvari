package io.silencelen.andvari.core.app.engine

import io.silencelen.andvari.core.app.ActionResult
import io.silencelen.andvari.core.app.AppPhase
import io.silencelen.andvari.core.app.CopyKey
import io.silencelen.andvari.core.app.InstanceCardState
import io.silencelen.andvari.core.app.engine.RestoredStopRig.copyAtRest
import io.silencelen.andvari.core.app.engine.RestoredStopRig.login
import io.silencelen.andvari.core.app.engine.RestoredStopRig.unlock
import io.silencelen.andvari.core.client.pin.PinState
import io.silencelen.andvari.core.client.pin.PinStore
import io.silencelen.andvari.core.crypto.createCryptoProvider
import io.silencelen.andvari.core.model.wire.WireRoute
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * Design §4.6 step 2 and §4.4: while the pinned server serves no card at all (its operator reset the instance's identity,
 * or anyone else answers at the address with an empty chain), the device keeps its copy usable and sends no credential
 * until a card verifies. A change made meanwhile waits on the device and goes out once, after the card verifies again;
 * the pin and the session are kept.
 */
class EmptyCardChainKeepsChangesTest {
    private val crypto = createCryptoProvider()

    @Test fun aChangeMadeWhileNoCardIsServedWaitsAndGoesOnceAfterTheCardVerifies() = runBlocking<Unit> {
        val first = RestoredStopRig.env(crypto)
        first.copyAtRest()
        val origin = first.instance.origin
        first.app.lock()
        val chain = ArrayList(first.instance.cards)
        first.instance.cards.clear()
        first.server.seen.clear()
        val pushedBefore = first.server.pushedIds.size
        val itemsBefore = first.server.items.size

        // A new start of the app over the same stores: nothing of the card is verified in it yet.
        val e = RestoredStopRig.env(crypto, from = first)
        e.unlock()
        assertEquals(AppPhase.UNLOCKED, e.app.snapshot.phase, "the copy at rest opens")
        val c = assertNotNull(e.app.content)
        assertEquals(ActionResult.Ok, c.saveLogin(null, login("Mail"), null), "a change is taken on the device")
        c.syncQuietly()
        c.syncQuietly()
        e.app.instancePart.refresh()
        val card = assertIs<InstanceCardState.Withheld>(e.app.snapshot.instance?.card, "${e.app.snapshot.instance?.card}")
        assertEquals(CopyKey.CARD_NOT_SERVED, card.line, "the line says no card is served, not an older one")

        // Only the public reads (the card, the client policy) reach it: they carry no credential.
        assertEquals(emptyList(), e.server.seen.filter { !it.credentialFree }, "no request that carries a credential reaches the server")
        assertEquals(pushedBefore, e.server.pushedIds.size, "the change is not sent")
        assertIs<PinState.Pinned>(PinStore(e.state).state(origin), "the pin is kept")
        assertNotNull(e.app.keeper.session, "the session is kept")
        assertFalse(assertNotNull(e.app.snapshot.account).serverStopped, "the copy is not stopped: changes are taken")

        e.instance.cards.addAll(chain)
        c.syncQuietly()
        val sent = e.server.pushedIds.drop(pushedBefore)
        assertEquals(1, sent.size, "the change goes once the card verifies: $sent")
        assertEquals(itemsBefore + 1, e.server.items.size, "the server has it")
        c.syncQuietly()
        assertEquals(sent, e.server.pushedIds.drop(pushedBefore), "and goes only once")
        assertTrue(e.server.seen.contains(WireRoute.SYNC))
    }
}
