package io.silencelen.andvari.core.app.engine

import io.silencelen.andvari.core.app.AppPhase
import io.silencelen.andvari.core.app.AppPlatform
import io.silencelen.andvari.core.app.CodeResult
import io.silencelen.andvari.core.app.CopyKey
import io.silencelen.andvari.core.app.CreateAccountResult
import io.silencelen.andvari.core.app.EntryScreen
import io.silencelen.andvari.core.app.InstanceCardState
import io.silencelen.andvari.core.app.KitConfirmResult
import io.silencelen.andvari.core.app.NewAccountInput
import io.silencelen.andvari.core.app.PreCutoverStore
import io.silencelen.andvari.core.app.PreCutoverStores
import io.silencelen.andvari.core.app.ServerResult
import io.silencelen.andvari.core.app.SignUpStartResult
import io.silencelen.andvari.core.client.MemoryDeviceState
import io.silencelen.andvari.core.client.onboard.FakeInstance
import io.silencelen.andvari.core.client.pin.BakedInstance
import io.silencelen.andvari.core.client.pin.CardStatus
import io.silencelen.andvari.core.client.pin.PinState
import io.silencelen.andvari.core.client.pin.PinStore
import io.silencelen.andvari.core.client.session.BearerTransport
import io.silencelen.andvari.core.crypto.Bytes
import io.silencelen.andvari.core.crypto.createCryptoProvider
import io.silencelen.andvari.core.model.wire.WireRoute
import io.silencelen.andvari.core.trust.CardFields
import io.silencelen.andvari.core.trust.InstanceCard
import io.silencelen.andvari.core.trust.SignedFrame
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * A first pin made while signed out, at an address this device already holds a pin for (design §4.4): the chain is judged
 * against the pin before anything else. A chain that ends below the pin is an older card and is said as one; a server
 * that serves no card at all is said with the signed-out line, which promises only what is true there. On every one of
 * these roads only the card is read: nothing that carries a credential is sent, and the pin is never changed.
 */
class FirstPinCardAgeTest {
    private val crypto = createCryptoProvider()
    private val strong = "correct horse Battery 9 staple"

    private class NoStores : PreCutoverStores {
        override fun wipe(store: PreCutoverStore): Boolean = true
    }

    private class Bed(val server: FakeInstance, val state: MemoryDeviceState, val app: EngineAppApi)

    /**
     * A device and a server of [cards] cards. With [public], the server is the build's public instance: its address is
     * pinned by the first pin's own road (the public root), every time it is typed, with no Trust Gate.
     */
    private fun bed(cards: Int = 1, public: Boolean = true): Bed {
        val server = FakeInstance(crypto)
        repeat(cards - 1) { nextCard(server) }
        val state = MemoryDeviceState()
        val baked = if (public) BakedInstance(server.origin, server.instanceId, server.card0Hash, "private") else null
        val app = EngineAppApi(
            AppEngine(AppPlatform.ANDROID, "Pixel", BearerTransport(mapOf(server.origin to server)), state, MemoryDeviceState(), crypto,
                { server.now }, baked = baked, storeBuild = false, stores = NoStores(), main = Dispatchers.Unconfined, work = Dispatchers.Unconfined),
        ).also { it.start() }
        return Bed(server, state, app)
    }

    /** The operator signs the next card of [s]'s chain, at the same address. */
    private fun nextCard(s: FakeInstance) {
        s.cards += InstanceCard.sign(
            crypto, s.operatorSign,
            CardFields(
                s.instanceId, s.cards.size.toLong(), SignedFrame.hash(crypto, s.cards.last()), s.origin, "Home", s.kind,
                "99999999-9999-4999-8999-999999999999", Bytes.toB64(s.operatorSign.publicKey), s.recoveryFp,
                s.now - 10_000 + s.cards.size * 1_000L,
            ),
        )
    }

    private inline fun <reified T : EntryScreen> EngineAppApi.at(): T = assertIs<T>(snapshot.entry, "on ${snapshot.entry}")

    private fun key(name: String): CopyKey = CopyKey.entries.single { it.name == name }

    /** The typed address, pinned (at the Trust Gate where it is not the public one); then back to the first screen, signed out. */
    private suspend fun Bed.pinnedThenBack() {
        app.entry.openOwnServer(app.at())
        assertEquals(ServerResult.DONE, app.entry.submitServerAddress(app.at(), "h.example"))
        if (app.snapshot.entry is EntryScreen.TrustGate) assertEquals(ServerResult.DONE, app.entry.confirmTrustGate(app.at()))
        app.at<EntryScreen.Server>()
        app.entry.startOver()
        app.at<EntryScreen.FirstRun>()
        assertEquals(AppPhase.ENTRY, app.snapshot.phase)
    }

    /** The typed address again, signed out, under the pin: what it answers, and the routes it sent. */
    private suspend fun Bed.typedAgain(): Pair<ServerResult, List<WireRoute>> {
        app.entry.openOwnServer(app.at())
        server.calls.clear()
        val r = app.entry.submitServerAddress(app.at(), "h.example")
        return r to server.calls.toList()
    }

    private fun onlyTheCardIsRead(sent: List<WireRoute>) {
        assertTrue(sent.isNotEmpty(), "the card is read")
        assertEquals(listOf(WireRoute.INSTANCE), sent.distinct(), "only the card is read: $sent")
        assertFalse(WireRoute.PRELOGIN in sent, "no sign-in starts")
        assertEquals(emptyList(), sent.filter { !it.credentialFree }, "nothing that carries a credential")
    }

    @Test fun signedOutUnderAPinAServerWithNoCardSaysTheSignedOutNoCardLine() = runBlocking<Unit> {
        val b = bed()
        b.pinnedThenBack()
        val pinned = assertNotNull(PinStore(b.state).get(b.server.origin))
        b.server.cards.clear()
        val (r, sent) = b.typedAgain()
        assertEquals(ServerResult.SERVER_CHANGED, r)
        onlyTheCardIsRead(sent)
        val status = assertIs<CardStatus.Withheld>(b.app.cardStatuses[b.server.origin])
        assertNull(status.servedSeq, "no card is served")
        val card = assertIs<InstanceCardState.Withheld>(b.app.at<EntryScreen.ServerChanged>().instance.card)
        assertTrue(card.noCard)
        assertEquals(key("CARD_NOT_SERVED_ENTRY"), card.line, "signed out, the line says only what is true there")
        assertEquals(pinned, PinStore(b.state).get(b.server.origin), "the pin is not changed")
        assertEquals(AppPhase.ENTRY, b.app.snapshot.phase)
    }

    @Test fun signedOutUnderAPinAChainBelowThePinIsSaidAsAnOlderCard() = runBlocking<Unit> {
        val b = bed(cards = 2)
        b.pinnedThenBack()
        val pinned = assertNotNull(PinStore(b.state).get(b.server.origin))
        assertEquals(1L, pinned.seq, "pinned at the second card")
        b.server.cards.removeAt(1)
        val (r, sent) = b.typedAgain()
        assertEquals(ServerResult.SERVER_CHANGED, r)
        onlyTheCardIsRead(sent)
        val status = assertIs<CardStatus.Withheld>(b.app.cardStatuses[b.server.origin])
        assertEquals(0L, status.servedSeq, "the served chain ends at its first card, below the pin")
        val card = assertIs<InstanceCardState.Withheld>(b.app.at<EntryScreen.ServerChanged>().instance.card)
        assertFalse(card.noCard, "a card is served, an older one")
        assertEquals(CopyKey.CARD_WITHHELD, card.line)
        assertEquals(pinned, PinStore(b.state).get(b.server.origin), "the pin is not changed")
        assertIs<PinState.Pinned>(PinStore(b.state).state(b.server.origin))
    }

    @Test fun signedOutUnderAPinTheMatchingChainGoesOnAsBefore() = runBlocking<Unit> {
        val b = bed(cards = 2)
        b.pinnedThenBack()
        val pinned = assertNotNull(PinStore(b.state).get(b.server.origin))
        val (r, sent) = b.typedAgain()
        assertEquals(ServerResult.DONE, r)
        assertFalse(b.app.snapshot.entry is EntryScreen.ServerChanged, "${b.app.snapshot.entry}")
        assertFalse(b.app.cardStatuses[b.server.origin] is CardStatus.Withheld)
        assertEquals(WireRoute.INSTANCE, sent.first(), "the card is read first: $sent")
        assertFalse(WireRoute.PRELOGIN in sent, "no sign-in starts: $sent")
        assertEquals(emptyList(), sent.filter { !it.credentialFree }, "nothing that carries a credential: $sent")
        assertEquals(pinned.hash, assertNotNull(PinStore(b.state).get(b.server.origin)).hash)
    }

    @Test fun signedOutUnderATrustGatePinAChainBelowThePinIsSaidAsAnOlderCardToo() = runBlocking<Unit> {
        val b = bed(cards = 2, public = false)
        b.pinnedThenBack()
        val pinned = assertNotNull(PinStore(b.state).get(b.server.origin))
        b.server.cards.removeAt(1)
        val (r, sent) = b.typedAgain()
        assertEquals(ServerResult.SERVER_CHANGED, r)
        onlyTheCardIsRead(sent)
        assertEquals(0L, assertIs<CardStatus.Withheld>(b.app.cardStatuses[b.server.origin]).servedSeq)
        assertEquals(CopyKey.CARD_WITHHELD, assertIs<InstanceCardState.Withheld>(b.app.at<EntryScreen.ServerChanged>().instance.card).line)
        assertEquals(pinned, PinStore(b.state).get(b.server.origin), "the pin is not changed")
    }

    @Test fun signedInAServerWithNoCardKeepsTheSignedInLine() = runBlocking<Unit> {
        val b = bed(public = false)
        val a = b.app
        a.entry.openOwnServer(a.at())
        assertEquals(ServerResult.DONE, a.entry.submitServerAddress(a.at(), "h.example"))
        assertEquals(ServerResult.DONE, a.entry.confirmTrustGate(a.at()))
        assertEquals(ServerResult.DONE, a.entry.createAccountHere(a.at()))
        assertEquals(SignUpStartResult.DONE, a.entry.startSignUp(a.at(), "alice@example.com", true))
        assertEquals(CodeResult.DONE, a.entry.verifySignUpCode(a.at(), "482915"))
        assertEquals(CreateAccountResult.DONE, a.entry.createAccount(a.at(), NewAccountInput("", "Alice", strong, true)))
        val kit = a.at<EntryScreen.Kit>().kit
        val doc = assertNotNull(a.kit.kitDocument(kit))
        a.kit.proceedToConfirm(kit)
        val confirm = a.at<EntryScreen.Kit>().kit
        assertEquals(KitConfirmResult.DONE, a.kit.confirmKit(confirm, confirm.groupsToType.map { doc.groups[it - 1] }))
        assertEquals(AppPhase.UNLOCKED, a.snapshot.phase)
        b.server.cards.clear()
        a.instancePart.refresh()
        val card = assertIs<InstanceCardState.Withheld>(a.snapshot.instance?.card, "${a.snapshot.instance?.card}")
        assertTrue(card.noCard)
        assertEquals(CopyKey.CARD_NOT_SERVED, card.line, "signed in, the line stays the signed-in one")
    }
}
