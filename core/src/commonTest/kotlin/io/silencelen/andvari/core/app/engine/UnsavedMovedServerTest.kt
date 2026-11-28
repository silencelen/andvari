package io.silencelen.andvari.core.app.engine

import io.silencelen.andvari.core.app.AppPhase
import io.silencelen.andvari.core.app.AppPlatform
import io.silencelen.andvari.core.app.BlobStore
import io.silencelen.andvari.core.app.CodeResult
import io.silencelen.andvari.core.app.CreateAccountResult
import io.silencelen.andvari.core.app.EntryScreen
import io.silencelen.andvari.core.app.FillSnapshotStore
import io.silencelen.andvari.core.app.InMemoryBlobs
import io.silencelen.andvari.core.app.InMemoryFillSnapshots
import io.silencelen.andvari.core.app.KitConfirmResult
import io.silencelen.andvari.core.app.NewAccountInput
import io.silencelen.andvari.core.app.PlainResult
import io.silencelen.andvari.core.app.ServerResult
import io.silencelen.andvari.core.app.SignUpStartResult
import io.silencelen.andvari.core.app.content.ContentStores
import io.silencelen.andvari.core.app.content.KeptStorage
import io.silencelen.andvari.core.app.content.LockCutKind
import io.silencelen.andvari.core.app.content.UnsavedAtLock
import io.silencelen.andvari.core.client.MemoryDeviceState
import io.silencelen.andvari.core.client.items.ItemCacheNames
import io.silencelen.andvari.core.client.onboard.FakeInstance
import io.silencelen.andvari.core.client.pin.CardStatus
import io.silencelen.andvari.core.client.pin.CardTrust
import io.silencelen.andvari.core.client.pin.PinStore
import io.silencelen.andvari.core.client.pin.TrustCardChainVerifier
import io.silencelen.andvari.core.client.session.BearerTransport
import io.silencelen.andvari.core.crypto.Bytes
import io.silencelen.andvari.core.crypto.createCryptoProvider
import io.silencelen.andvari.core.trust.CardFields
import io.silencelen.andvari.core.trust.InstanceCard
import io.silencelen.andvari.core.trust.SignedFrame
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull

/**
 * A followed move of a server while an account of it is signed out: the move carries the signed-in session's copy
 * only, so the signed-out account's record of what a lock overtook stays under the old address's name, with its line,
 * and forgetting the new address does not take it. Pinned as it is today.
 */
class UnsavedMovedServerTest {
    private val crypto = createCryptoProvider()
    private val strong = "correct horse Battery 9 staple"
    private val moved = "https://moved.example"

    private class Disk : KeptStorage {
        val records = HashMap<String, FillSnapshotStore>()
        override fun record(name: String): FillSnapshotStore = records.getOrPut(name) { InMemoryFillSnapshots() }
        override fun blobs(name: String): BlobStore = InMemoryBlobs()
    }

    private class Env(val server: FakeInstance, val transport: BearerTransport, val state: MemoryDeviceState, val secure: MemoryDeviceState, val disk: Disk)

    private fun env(): Env {
        val server = FakeInstance(crypto)
        return Env(server, BearerTransport(mapOf(server.origin to server, moved to server)), MemoryDeviceState(), MemoryDeviceState(), Disk())
    }

    private fun Env.app(): EngineAppApi = EngineAppApi(
        AppEngine(AppPlatform.WINDOWS, "Desk", transport, state, secure, crypto, { server.now }, baked = null, storeBuild = false,
            stores = null, main = Dispatchers.Unconfined, work = Dispatchers.Unconfined,
            keepsAtRest = { true }, contentStores = ContentStores(crypto, disk)),
    ).also { it.start() }

    private inline fun <reified T : EntryScreen> EngineAppApi.at(): T = assertIs<T>(snapshot.entry, "on ${snapshot.entry}")

    private suspend fun open(a: EngineAppApi) {
        a.entry.openOwnServer(a.at())
        assertEquals(ServerResult.DONE, a.entry.submitServerAddress(a.at(), "h.example"))
        assertEquals(ServerResult.DONE, a.entry.confirmTrustGate(a.at()))
        assertEquals(ServerResult.DONE, a.entry.createAccountHere(a.at()))
        assertEquals(SignUpStartResult.DONE, a.entry.startSignUp(a.at(), "alice@example.com", true))
        assertEquals(CodeResult.DONE, a.entry.verifySignUpCode(a.at(), "482915"))
        assertEquals(CreateAccountResult.DONE, a.entry.createAccount(a.at(), NewAccountInput("", "Alice", strong, true)))
        val kit = a.at<EntryScreen.Kit>()
        val doc = assertNotNull(a.kit.kitDocument(kit.kit))
        a.kit.proceedToConfirm(kit.kit)
        val confirm = a.at<EntryScreen.Kit>().kit
        assertEquals(KitConfirmResult.DONE, a.kit.confirmKit(confirm, confirm.groupsToType.map { doc.groups[it - 1] }))
        assertEquals(AppPhase.UNLOCKED, a.snapshot.phase)
    }

    private fun nextCard(s: FakeInstance, origin: String) {
        s.cards += InstanceCard.sign(
            crypto, s.operatorSign,
            CardFields(s.instanceId, s.cards.size.toLong(), SignedFrame.hash(crypto, s.cards.last()), origin, "Home", s.kind,
                "99999999-9999-4999-8999-999999999999", Bytes.toB64(s.operatorSign.publicKey), s.recoveryFp, s.now - 10_000 + s.cards.size * 1_000L),
        )
    }

    private fun name(origin: String, userId: String) = ItemCacheNames.keptPrefix(crypto, origin, userId) + ContentStores.UNSAVED

    @Test fun aServerMovedWhileAnAccountIsSignedOut_leavesItsRecordAndLineUnderTheOldAddress_andForgettingTheNewOneLeavesThem() = runBlocking<Unit> {
        withTimeout(120_000) {
            val e = env()
            val a = e.app()
            open(a)
            val home = e.server.origin
            val aliceId = assertNotNull(a.keeper.session).userId
            e.disk.record(name(home, aliceId)).write(UnsavedAtLock.encode(UnsavedAtLock.AtRest(0, 200, 1, listOf(Triple(LockCutKind.ITEM_DELETE, 0, 0)))))
            // A new process, so that its holder reads the record written above.
            a.close()
            val a2 = e.app()
            val check = assertNotNull(a2.signOutCheck())
            assertEquals(PlainResult.DONE, if (check.needsConfirmation) a2.signOutConfirmed(check) else a2.signOut())
            val line = assertNotNull(e.state.get(EngineUnsavedKept.KEY), "bed: the record is noted")
            val bytes = assertNotNull(e.disk.records.getValue(name(home, aliceId)).read(), "bed: the record at rest").decodeToString()
            // The move is followed while nobody is signed in.
            a2.close()
            nextCard(e.server, moved)
            val outside = CardTrust(PinStore(e.state), TrustCardChainVerifier(crypto), { e.server }, crypto, null, false)
            assertIs<CardStatus.Ok>(outside.followMove(assertIs<CardStatus.Moved>(outside.refresh(home))))
            val b = e.app()
            assertEquals(bytes, e.disk.records[name(home, aliceId)]?.read()?.decodeToString(), "the record stays under the old address's name")
            assertNull(e.disk.records[name(moved, aliceId)]?.read(), "nothing under the new address's name")
            assertEquals(line, e.state.get(EngineUnsavedKept.KEY), "the line still names the old address")
            b.instancePart.forgetOrigin(moved)
            assertEquals(bytes, e.disk.records[name(home, aliceId)]?.read()?.decodeToString(), "forgetting the new address leaves the record")
            assertEquals(line, e.state.get(EngineUnsavedKept.KEY), "and its line")
        }
    }
}
