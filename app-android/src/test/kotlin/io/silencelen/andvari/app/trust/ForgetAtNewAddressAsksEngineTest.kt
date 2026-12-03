package io.silencelen.andvari.app.trust

import io.silencelen.andvari.core.app.ActionResult
import io.silencelen.andvari.core.app.AppApi
import io.silencelen.andvari.core.app.AppPhase
import io.silencelen.andvari.core.app.AppPlatform
import io.silencelen.andvari.core.app.BlobStore
import io.silencelen.andvari.core.app.CodeResult
import io.silencelen.andvari.core.app.CopyKey
import io.silencelen.andvari.core.app.CopyLine
import io.silencelen.andvari.core.app.CreateAccountResult
import io.silencelen.andvari.core.app.EntryScreen
import io.silencelen.andvari.core.app.FillSnapshotStore
import io.silencelen.andvari.core.app.ForgetServerCheck
import io.silencelen.andvari.core.app.InMemoryBlobs
import io.silencelen.andvari.core.app.InMemoryFillSnapshots
import io.silencelen.andvari.core.app.InstanceCardState
import io.silencelen.andvari.core.app.IntentResult
import io.silencelen.andvari.core.app.KitConfirmResult
import io.silencelen.andvari.core.app.LoginInput
import io.silencelen.andvari.core.app.MoveResult
import io.silencelen.andvari.core.app.NewAccountInput
import io.silencelen.andvari.core.app.PlainResult
import io.silencelen.andvari.core.app.ServerResult
import io.silencelen.andvari.core.app.SignUpStartResult
import io.silencelen.andvari.core.app.content.ContentStores
import io.silencelen.andvari.core.app.content.KeptStorage
import io.silencelen.andvari.core.app.content.VaultContent
import io.silencelen.andvari.core.app.engine.AppEngine
import io.silencelen.andvari.core.app.engine.EngineAppApi
import io.silencelen.andvari.core.app.engine.VaultCacheFiles
import io.silencelen.andvari.core.client.InMemoryVaultCache
import io.silencelen.andvari.core.client.MemoryDeviceState
import io.silencelen.andvari.core.client.VaultCache
import io.silencelen.andvari.core.client.items.ItemCacheNames
import io.silencelen.andvari.core.client.net.WireClient
import io.silencelen.andvari.core.client.net.WireResult
import io.silencelen.andvari.core.client.onboard.FakeInstance
import io.silencelen.andvari.core.client.pin.PinStore
import io.silencelen.andvari.core.client.session.BearerTransport
import io.silencelen.andvari.core.crypto.Bytes
import io.silencelen.andvari.core.crypto.KdfParams
import io.silencelen.andvari.core.crypto.createCryptoProvider
import io.silencelen.andvari.core.model.Mutation
import io.silencelen.andvari.core.model.wire.ClientPolicy
import io.silencelen.andvari.core.model.wire.MutationOp
import io.silencelen.andvari.core.model.wire.MutationResult
import io.silencelen.andvari.core.model.wire.MutationStatus
import io.silencelen.andvari.core.model.wire.PushRequest
import io.silencelen.andvari.core.model.wire.PushResponse
import io.silencelen.andvari.core.model.wire.SignupMode
import io.silencelen.andvari.core.model.wire.SignupPolicy
import io.silencelen.andvari.core.model.wire.SyncItem
import io.silencelen.andvari.core.model.wire.SyncResponse
import io.silencelen.andvari.core.model.wire.SyncVault
import io.silencelen.andvari.core.model.wire.WireJson
import io.silencelen.andvari.core.model.wire.WireRoute
import io.silencelen.andvari.core.trust.CardFields
import io.silencelen.andvari.core.trust.InstanceCard
import io.silencelen.andvari.core.trust.SignedFrame
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNotSame
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

/**
 * Over the shared code's real implementation: the server this phone is signed in at moved to an address where this phone
 * already knows a server and holds a copy of another account. The question before that server is forgotten reads the
 * shared code's check when it opens and draws its lines as the question of "Forget this server" does; its yes confirms
 * that very check; an answer that the check no longer holds deletes nothing and opens the question again with the check
 * read anew. The server the session is at keeps its pin, its session and its copy throughout.
 */
class ForgetAtNewAddressAsksEngineTest {
    private val crypto = createCryptoProvider()
    private val strong = "correct horse Battery 9 staple"
    private val alice = "alice@example.com"
    private val moved = "https://moved.example"
    private val there = "0d0d0d0d-0000-4000-8000-000000000004"

    /** The record of the accounts whose copy this device holds, one origin and user id per line. */
    private val heldRecord = "ovh.content.held"

    /** The name under which the shared code's item store writes a stop's mark into a copy. */
    private val markKey = "restore.stopped"

    /** How far above the copy's place the server answered when the copy stopped. */
    private val jump = 1_000_000_000L

    private class CacheFiles : VaultCacheFiles {
        val caches = HashMap<String, VaultCache>()
        val deleted = ArrayList<String>()

        override fun open(fileName: String, userId: String): VaultCache =
            caches.getOrPut(fileName) { object : VaultCache by InMemoryVaultCache() { override val durable: Boolean get() = true } }

        override fun delete(fileName: String): Boolean {
            deleted += fileName
            caches.remove(fileName)
            return true
        }
    }

    private class Records : KeptStorage {
        val records = HashMap<String, InMemoryFillSnapshots>()
        val blobs = HashMap<String, InMemoryBlobs>()
        override fun record(name: String): FillSnapshotStore = records.getOrPut(name) { InMemoryFillSnapshots() }
        override fun blobs(name: String): BlobStore = blobs.getOrPut(name) { InMemoryBlobs() }
    }

    /** [instance] with an item plane that keeps what is pushed and answers every pull. */
    private class PlaneServer(private val instance: FakeInstance) : WireClient by instance {
        var rev = 1L
        val items = ArrayList<SyncItem>()

        private fun policy(): String = WireJson.json.encodeToString(
            ClientPolicy.serializer(),
            ClientPolicy(emptyMap(), KdfParams.DEFAULT, 300, 30, true, 3600, 30, 1, 1, instance.now, SignupPolicy(SignupMode.OPEN, false, true, 0), false),
        )

        override suspend fun <T> call(route: WireRoute, pathParams: Map<String, String>, query: String?, bodyJson: String?, authenticated: Boolean, decode: (String) -> T): WireResult<T> =
            when (route) {
                WireRoute.CLIENT_POLICY -> WireResult.Ok(decode(policy()), 200)
                WireRoute.SYNC -> {
                    val since = query?.substringAfter("since=")?.toLongOrNull() ?: 0L
                    val pv = instance.accounts.values.lastOrNull()?.personalWrap?.vaultId
                    val vaults = pv?.let { listOf(SyncVault(it, "personal", 1, "", instance.now)) }.orEmpty()
                    val r = SyncResponse(rev, since == 0L, vaults, emptyList(), items.filter { it.rev > since }, emptyList(), emptyList(), 0, 0)
                    WireResult.Ok(decode(WireJson.json.encodeToString(SyncResponse.serializer(), r)), 200)
                }
                WireRoute.PUSH -> {
                    val b = WireJson.json.decodeFromString(PushRequest.serializer(), bodyJson!!)
                    val results = b.mutations.map { m ->
                        rev++
                        items.removeAll { it.itemId == m.itemId }
                        val up = m.item
                        items += SyncItem(m.itemId, m.vaultId, rev, instance.now, instance.now, m.op == MutationOp.DELETE, false,
                            up?.formatVersion ?: 1, up?.attachmentIds.orEmpty(), up?.blob)
                        MutationResult(m.mutationId, MutationStatus.APPLIED, rev)
                    }
                    WireResult.Ok(decode(WireJson.json.encodeToString(PushResponse.serializer(), PushResponse(rev, results))), 200)
                }
                else -> instance.call(route, pathParams, query, bodyJson, authenticated, decode)
            }
    }

    private val opened = ArrayList<EngineAppApi>()

    private inner class Phone {
        val instance = FakeInstance(crypto)
        val server = PlaneServer(instance)
        val files = CacheFiles()
        val state = MemoryDeviceState()
        val api = EngineAppApi(
            AppEngine(
                AppPlatform.ANDROID, "Pixel", BearerTransport(mapOf(instance.origin to server)), state, MemoryDeviceState(), crypto, { instance.now },
                baked = null, storeBuild = false, stores = null, main = Dispatchers.Unconfined, work = Dispatchers.Unconfined,
                cacheFiles = files, keepsAtRest = { true },
                contentStores = ContentStores(crypto, Records(), AndroidSaveQueue(File(java.nio.file.Files.createTempDirectory("andvari-forget-other").toFile(), "save-queue"))),
            ),
        ).also { opened += it }
        val m = TrustModel(api, CoroutineScope(Dispatchers.Unconfined), BuildConstants.JOIN_BASE, { 0L }).also {
            it.start()
            it.onSnapshot(api.snapshot)
        }

        val thereName: String get() = ItemCacheNames.fileName(crypto, moved, there)

        inline fun <reified T : EntryScreen> at(): T = assertIs<T>(api.snapshot.entry, "on ${api.snapshot.entry}")

        fun <R : IntentResult> done(intent: suspend AppApi.() -> R): R {
            var result: R? = null
            runBlocking { m.run(intent) { result = it }.join() }
            m.onSnapshot(api.snapshot)
            return assertNotNull(result, "the intent ended without a result")
        }

        fun step(intent: AppApi.() -> Unit) {
            m.act(intent)
            m.onSnapshot(api.snapshot)
        }

        val content: VaultContent get() = assertNotNull(api.content)

        fun names(): List<String> = content.state.items.map { it.name }

        fun register() {
            step { entry.openOwnServer(at()) }
            assertEquals(ServerResult.DONE, done { entry.submitServerAddress(at(), "h.example") })
            (api.snapshot.entry as? EntryScreen.TrustGate)?.let { gate -> assertEquals(ServerResult.DONE, done { entry.confirmTrustGate(gate) }) }
            assertEquals(ServerResult.DONE, done { entry.createAccountHere(at()) })
            assertEquals(SignUpStartResult.DONE, done { entry.startSignUp(at(), alice, true) })
            assertEquals(CodeResult.DONE, done { entry.verifySignUpCode(at(), "482915") })
            assertEquals(CreateAccountResult.DONE, done { entry.createAccount(at(), NewAccountInput("", "P", strong, true)) })
            val reveal = at<EntryScreen.Kit>().kit
            val doc = assertNotNull(api.kit.kitDocument(reveal))
            step { kit.proceedToConfirm(reveal) }
            val confirm = at<EntryScreen.Kit>().kit
            assertEquals(KitConfirmResult.DONE, done { kit.confirmKit(confirm, confirm.groupsToType.map { doc.groups[it - 1] }) })
            assertEquals(AppPhase.UNLOCKED, api.snapshot.phase)
        }

        /** Another account's copy at the new address: [waiting] with one change that never reached that server, [stopped] by a mark. */
        fun holdThere(waiting: Boolean, stopped: Boolean) {
            val cache = files.open(thereName, there)
            if (waiting) cache.enqueue(Mutation("m-there", "delete", "aaaaaaaa-aaaa-4aaa-8aaa-aaaaaaaaaaaa", "vault-there", 3))
            if (stopped) cache.setClientState(markKey, "0 $jump")
            state.set(heldRecord, (heldLines() + "$moved|$there").joinToString("\n"))
        }

        fun heldLines(): List<String> = state.get(heldRecord).orEmpty().split('\n').filter { it.isNotEmpty() }

        /** The operator signs the next card of the chain, at [origin]. */
        fun nextCard(origin: String) {
            val s = instance
            s.cards += InstanceCard.sign(
                crypto, s.operatorSign,
                CardFields(
                    s.instanceId, s.cards.size.toLong(), SignedFrame.hash(crypto, s.cards.last()), origin, "Home", s.kind,
                    "99999999-9999-4999-8999-999999999999", Bytes.toB64(s.operatorSign.publicKey), s.recoveryFp,
                    s.now - 10_000 + s.cards.size * 1_000L,
                ),
            )
        }

        fun sync() {
            assertEquals(ActionResult.Ok, runBlocking { content.syncQuietly() })
            m.onSnapshot(api.snapshot)
        }

        /**
         * Signed up with "Bank" saved; this phone pins a server at [moved] and, where [waiting] or [stopped], holds a copy
         * there; the server signs a move there, and following it is refused for that pin. The card on show asks.
         */
        fun movedOver(waiting: Boolean, stopped: Boolean = false): InstanceCardState.Moved {
            register()
            assertEquals(ActionResult.Ok, runBlocking { content.saveLogin(null, LoginInput("Bank", "me", "pw-bank", listOf("https://bank.test"), "", "", false), null) })
            sync()
            val store = PinStore(state)
            store.put(assertNotNull(store.get(instance.origin)).copy(origin = moved, instanceId = "dddddddd-dddd-4ddd-8ddd-dddddddddddd"))
            if (waiting || stopped) holdThere(waiting, stopped)
            nextCard(moved)
            sync()
            val first = assertIs<InstanceCardState.Moved>(api.snapshot.instance?.card)
            assertEquals(MoveResult.ALREADY_PINNED_THERE, done { instance.followMove(first) })
            return onShow()
        }

        fun onShow(): InstanceCardState.Moved {
            val card = assertIs<InstanceCardState.Moved>(api.snapshot.instance?.card)
            assertTrue(card.alreadyPinnedThere)
            assertEquals(moved, card.toOrigin)
            return card
        }

        fun keptThere(waiting: Boolean) {
            assertFalse(thereName in files.deleted, "the copy there is not deleted")
            val cache = assertNotNull(files.caches[thereName], "the copy there is kept")
            if (waiting) assertEquals(1, cache.pending().size, "its change still waits")
            assertTrue("$moved|$there" in heldLines(), "and stays held")
            assertNotNull(PinStore(state).get(moved), "the server there stays pinned")
        }

        fun goneThere() {
            assertTrue(thereName in files.deleted, "the copy there is deleted")
            assertNull(files.caches[thereName])
            assertFalse("$moved|$there" in heldLines())
            assertNull(PinStore(state).get(moved), "the server there is forgotten")
        }

        fun oldServerUntouched() {
            assertNotNull(PinStore(state).get(instance.origin), "the old server stays pinned")
            assertEquals(AppPhase.UNLOCKED, api.snapshot.phase, "the session stays")
            assertEquals(instance.origin, api.snapshot.instance?.label?.origin)
            assertEquals(listOf("Bank"), names(), "the old server's copy stays")
        }

        /** Nothing on show says the sign-out's line that changes may be lost, which is not what happens here. */
        fun notSaidNotConfirmed() {
            val said = m.said.value
            assertFalse(said?.result == PlainResult.UNSENT_NOT_CONFIRMED, "said: ${said?.text}")
            assertFalse(said?.text?.shown() == UiText.of(CopyKey.UNSENT_NOT_CONFIRMED).shown(), "said: ${said?.text}")
        }

        /** The yes of the question as it was drawn with [check]; how many times the question was opened again. */
        fun yes(card: InstanceCardState.Moved, check: ForgetServerCheck?): Int {
            var again = 0
            m.forgetAtNewAddressRoad(card, check) { again++ }
            m.onSnapshot(api.snapshot)
            notSaidNotConfirmed()
            return again
        }
    }

    private fun walk(body: () -> Unit) = try {
        body()
    } finally {
        opened.forEach { runCatching { it.close() } }
    }

    /** The check's own lines, in the order the question of "Forget this server" draws them. */
    private fun ownLines(check: ForgetServerCheck): List<CopyLine> = listOfNotNull(check.restoredLine, check.countLine)

    @Test
    fun aCopyWithAChangeWaitingThereIsAskedWithTheChecksLinesAndForgottenOnlyByTheYes() = walk {
        val p = Phone()
        val card = p.movedOver(waiting = true)
        val check = assertNotNull(p.api.instance.forgetServerAtNewAddressCheck(card))
        assertTrue(check.needsConfirmation)
        val asked = assertNotNull(p.m.forgetAtNewAddressAsk(card), "the question reads the check")
        assertSame(check, asked)
        val (lines, backup) = forgetCheckLines(asked)
        assertTrue(lines.isNotEmpty())
        assertEquals(ownLines(check).map { it.key }, lines.map { it.key })
        assertFalse(backup)
        p.keptThere(waiting = true)
        p.oldServerUntouched()
        assertEquals(0, p.yes(card, asked))
        p.goneThere()
        p.oldServerUntouched()
    }

    @Test
    fun aChangeThereAfterTheQuestionOpenedDeletesNothingAndTheQuestionOpensAgainWithTheCheckReadAnew() = walk {
        val p = Phone()
        val card = p.movedOver(waiting = true)
        val asked = assertNotNull(p.m.forgetAtNewAddressAsk(card))
        p.files.caches.getValue(p.thereName).setClientState(markKey, "0 $jump")
        assertEquals(1, p.yes(card, asked), "the question opens again")
        p.keptThere(waiting = true)
        p.oldServerUntouched()
        val again = assertNotNull(p.m.forgetAtNewAddressAsk(p.onShow()))
        assertNotSame(asked, again)
        val now = assertNotNull(p.api.instance.forgetServerAtNewAddressCheck(p.onShow()))
        assertEquals(ownLines(now).map { it.key }, forgetCheckLines(again).first.map { it.key })
        assertTrue(CopyKey.RESTORED_KEEP_SAVES_FORGET in forgetCheckLines(again).first.map { it.key })
        assertEquals(0, p.yes(p.onShow(), again))
        p.goneThere()
        p.oldServerUntouched()
    }

    @Test
    fun nothingHeldThereAsksNothingMoreAndTheYesForgetsAsBefore() = walk {
        val p = Phone()
        val card = p.movedOver(waiting = false)
        assertNull(p.m.forgetAtNewAddressAsk(card), "no check to confirm")
        assertTrue(forgetCheckLines(null).first.isEmpty())
        assertEquals(0, p.yes(card, null))
        assertNull(PinStore(p.state).get(moved), "the server there is forgotten")
        p.oldServerUntouched()
    }

    @Test
    fun cancelDeletesNothingAndUsesUpNoCheck() = walk {
        val p = Phone()
        val card = p.movedOver(waiting = true)
        val asked = assertNotNull(p.m.forgetAtNewAddressAsk(card))
        // Cancel closes the question and calls nothing.
        p.keptThere(waiting = true)
        p.oldServerUntouched()
        val later = assertNotNull(p.m.forgetAtNewAddressAsk(p.onShow()))
        assertSame(asked, later, "the later question reads the same check")
        assertEquals(0, p.yes(p.onShow(), later))
        p.goneThere()
        p.oldServerUntouched()
    }

    @Test
    fun aCardRenewedWhileTheQuestionIsOpenTakesNoYes() = walk {
        val p = Phone()
        val card = p.movedOver(waiting = true)
        val asked = assertNotNull(p.m.forgetAtNewAddressAsk(card))
        p.sync()
        val renewed = p.onShow()
        assertNotSame(card, renewed, "the card on show is another one")
        assertEquals(0, p.yes(card, asked), "the old card's question is not opened again")
        p.keptThere(waiting = true)
        assertEquals(0, p.yes(card, null))
        p.keptThere(waiting = true)
        p.oldServerUntouched()
        assertEquals(0, p.yes(renewed, assertNotNull(p.m.forgetAtNewAddressAsk(renewed))))
        p.goneThere()
        p.oldServerUntouched()
    }

    @Test
    fun aStoppedCopyThereIsAskedAndDeletedOnlyAfterTheYes() = walk {
        val p = Phone()
        val card = p.movedOver(waiting = false, stopped = true)
        val check = assertNotNull(p.api.instance.forgetServerAtNewAddressCheck(card))
        assertTrue(check.restoredStop)
        val asked = assertNotNull(p.m.forgetAtNewAddressAsk(card))
        assertEquals(ownLines(check).map { it.key }, forgetCheckLines(asked).first.map { it.key })
        assertEquals(CopyKey.RESTORED_KEEP_SAVES_FORGET, forgetCheckLines(asked).first.first().key)
        p.keptThere(waiting = false)
        assertNotNull(p.files.caches[p.thereName]?.clientState(markKey), "the stopped copy keeps its mark")
        assertEquals(0, p.yes(card, asked))
        p.goneThere()
        p.oldServerUntouched()
    }
}
