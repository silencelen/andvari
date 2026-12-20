package io.silencelen.andvari.core.app.engine

import io.silencelen.andvari.core.app.ActionResult
import io.silencelen.andvari.core.app.AppPhase
import io.silencelen.andvari.core.app.AppPlatform
import io.silencelen.andvari.core.app.CodeResult
import io.silencelen.andvari.core.app.CreateAccountResult
import io.silencelen.andvari.core.app.EntryScreen
import io.silencelen.andvari.core.app.KitConfirmResult
import io.silencelen.andvari.core.app.LoginInput
import io.silencelen.andvari.core.app.NewAccountInput
import io.silencelen.andvari.core.app.ServerResult
import io.silencelen.andvari.core.app.SignUpStartResult
import io.silencelen.andvari.core.app.VaultUnlockResult
import io.silencelen.andvari.core.client.InMemoryVaultCache
import io.silencelen.andvari.core.client.MemoryDeviceState
import io.silencelen.andvari.core.client.VaultCache
import io.silencelen.andvari.core.client.items.ItemCacheNames
import io.silencelen.andvari.core.client.net.NoAnswerKind
import io.silencelen.andvari.core.client.net.WireClient
import io.silencelen.andvari.core.client.net.WireResult
import io.silencelen.andvari.core.client.net.passOn
import io.silencelen.andvari.core.client.onboard.FakeInstance
import io.silencelen.andvari.core.client.session.BearerTransport
import io.silencelen.andvari.core.crypto.createCryptoProvider
import io.silencelen.andvari.core.model.wire.AccountStatePut
import io.silencelen.andvari.core.model.wire.AccountStateResponse
import io.silencelen.andvari.core.model.wire.MutationResult
import io.silencelen.andvari.core.model.wire.PushRequest
import io.silencelen.andvari.core.model.wire.PushResponse
import io.silencelen.andvari.core.model.wire.SyncItem
import io.silencelen.andvari.core.model.wire.SyncResponse
import io.silencelen.andvari.core.model.wire.SyncVault
import io.silencelen.andvari.core.model.wire.WireError
import io.silencelen.andvari.core.model.wire.WireJson
import io.silencelen.andvari.core.model.wire.WireRoute
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * Saves that wait on this device when its server ends the session are not lost: nothing is sent while the session is
 * ended, and after the next sign-in on this device each waiting save is sent, once.
 *
 * Real: the app's engines over a stand-in server that serves one personal vault and records every applied push.
 */
class EngineQueuedSavesSentAfterSignInAgainTest {
    private val crypto = createCryptoProvider()
    private val strong = "correct horse Battery 9 staple"
    private val email = "alice@example.com"

    /** Durable cache files by name; every deletion is recorded. */
    private class Files : VaultCacheFiles {
        val caches = HashMap<String, VaultCache>()
        val deleted = ArrayList<String>()

        override fun open(fileName: String, userId: String): VaultCache = caches.getOrPut(fileName) {
            object : VaultCache by InMemoryVaultCache() {
                override val durable = true
            }
        }

        override fun delete(fileName: String): Boolean {
            deleted += fileName
            caches.remove(fileName)
            return true
        }
    }

    /** The vault routes over [instance]; the item id of every mutation a push applied is recorded. */
    private class Server(val instance: FakeInstance) {
        val items = LinkedHashMap<String, SyncItem>()
        val states = HashMap<String, Pair<String?, Long>>()
        var rev = 1L

        /** While true, a sync and a push get no answer. */
        var down = false

        val pushed = ArrayList<String>()

        fun client(caller: () -> String?): WireClient = object : WireClient {
            override val origin: String = instance.origin
            override suspend fun <T> callBytes(route: WireRoute, pathParams: Map<String, String>, query: String?, body: ByteArray, authenticated: Boolean, decode: (String) -> T): WireResult<T> =
                instance.callBytes(route, pathParams, query, body, authenticated, decode)

            override suspend fun fetchBytes(route: WireRoute, pathParams: Map<String, String>, query: String?, authenticated: Boolean): WireResult<ByteArray> =
                instance.fetchBytes(route, pathParams, query, authenticated)

            override suspend fun <T> call(route: WireRoute, pathParams: Map<String, String>, query: String?, bodyJson: String?, authenticated: Boolean, decode: (String) -> T): WireResult<T> =
                callAsSent(route, pathParams, query, bodyJson, null, authenticated, decode)

            override suspend fun <T> callProved(route: WireRoute, pathParams: Map<String, String>, query: String?, bodyJson: String?, proof: String, authenticated: Boolean, decode: (String) -> T): WireResult<T> =
                callAsSent(route, pathParams, query, bodyJson, proof, authenticated, decode)

            private suspend fun <T> callAsSent(route: WireRoute, pathParams: Map<String, String>, query: String?, bodyJson: String?, proof: String?, authenticated: Boolean, decode: (String) -> T): WireResult<T> {
                val user = caller()
                fun ok(text: String): WireResult<T> = WireResult.Ok(decode(text), 200)
                return when (route) {
                    WireRoute.ACCOUNT_STATE_GET -> {
                        val (sealed, seq) = states[user] ?: (null to 0L)
                        ok(WireJson.json.encodeToString(AccountStateResponse.serializer(), AccountStateResponse(sealed, seq)))
                    }
                    WireRoute.ACCOUNT_STATE_PUT -> {
                        val put = WireJson.json.decodeFromString(AccountStatePut.serializer(), bodyJson!!)
                        val seq = states[user]?.second ?: 0L
                        if (put.baseSeq != seq) return WireResult.Refused(409, WireError("stale_state", "m"))
                        states[user!!] = put.sealedState to seq + 1
                        ok(WireJson.json.encodeToString(AccountStateResponse.serializer(), AccountStateResponse(put.sealedState, seq + 1)))
                    }
                    WireRoute.SYNC -> {
                        if (down) return WireResult.NoAnswer(NoAnswerKind.TRANSPORT)
                        val since = query?.removePrefix("since=")?.toLongOrNull()
                        val personal = instance.accounts.values.firstOrNull { it.userId == user }?.personalWrap?.vaultId
                        val vaults = personal?.let { listOf(SyncVault(it, "personal", 1, "", instance.now)) }.orEmpty()
                        val served = items.values.filter { it.vaultId == personal }
                        ok(WireJson.json.encodeToString(SyncResponse.serializer(), SyncResponse(rev++, since == 0L, vaults, emptyList(), served, emptyList<String>(), emptyList(), 0, 0)))
                    }
                    WireRoute.PUSH -> {
                        if (down) return WireResult.NoAnswer(NoAnswerKind.TRANSPORT)
                        val req = WireJson.json.decodeFromString(PushRequest.serializer(), bodyJson!!)
                        val results = req.mutations.map { m ->
                            val r = rev++
                            val body = m.item
                            items[m.itemId] = SyncItem(m.itemId, m.vaultId, r, instance.now, instance.now, m.op == "delete", false,
                                body?.formatVersion ?: 1, body?.attachmentIds ?: emptyList(), body?.blob)
                            pushed += m.itemId
                            MutationResult(m.mutationId, "applied", newItemRev = r)
                        }
                        ok(WireJson.json.encodeToString(PushResponse.serializer(), PushResponse(rev, results)))
                    }
                    WireRoute.LOG_FETCH -> WireResult.Refused(403, WireError("no_grant", "m"))
                    WireRoute.VAULTS_DELETED -> ok("[]")
                    WireRoute.VAULT_META -> WireResult.NoAnswer(NoAnswerKind.TRANSPORT)
                    else -> instance.passOn(route, pathParams, query, bodyJson, proof, authenticated, decode)
                }
            }
        }
    }

    private class World(val server: Server, val app: EngineAppApi, val files: Files)

    /** A computer on one server; its copy is a file from the second opening on. */
    private fun world(): World {
        val server = Server(FakeInstance(crypto))
        var self: EngineAppApi? = null
        val caller = { self?.keeper?.session?.userId }
        val transport = BearerTransport(mapOf(server.instance.origin to server.client(caller)))
        val files = Files()
        val app = EngineAppApi(
            AppEngine(AppPlatform.WINDOWS, "Device", transport, MemoryDeviceState(), MemoryDeviceState(), crypto,
                { server.instance.now }, baked = null, storeBuild = false, stores = null, main = Dispatchers.Unconfined, work = Dispatchers.Unconfined,
                cacheFiles = files, keepsAtRest = { true }),
        )
        self = app
        app.linksFlow.answersPollMs = Long.MAX_VALUE
        app.start()
        return World(server, app, files)
    }

    private inline fun <reified T : EntryScreen> EngineAppApi.at(): T = assertIs<T>(snapshot.entry, "on ${snapshot.entry}")

    /** Typed address, Trust Gate, sign-up, kit: the vault is open. */
    private suspend fun open(a: EngineAppApi) {
        a.entry.openOwnServer(a.at())
        assertEquals(ServerResult.DONE, a.entry.submitServerAddress(a.at(), "h.example"))
        assertEquals(ServerResult.DONE, a.entry.confirmTrustGate(a.at()))
        assertEquals(ServerResult.DONE, a.entry.createAccountHere(a.at()))
        assertEquals(SignUpStartResult.DONE, a.entry.startSignUp(a.at(), email, true))
        assertEquals(CodeResult.DONE, a.entry.verifySignUpCode(a.at(), "482915"))
        assertEquals(CreateAccountResult.DONE, a.entry.createAccount(a.at(), NewAccountInput("", "Alice", strong, true)))
        val kit = a.at<EntryScreen.Kit>()
        val doc = assertNotNull(a.kit.kitDocument(kit.kit))
        a.kit.proceedToConfirm(kit.kit)
        val confirm = a.at<EntryScreen.Kit>().kit
        assertEquals(KitConfirmResult.DONE, a.kit.confirmKit(confirm, confirm.groupsToType.map { doc.groups[it - 1] }))
        assertEquals(AppPhase.UNLOCKED, a.snapshot.phase)
    }

    private fun login(name: String) = LoginInput(name, "me", "pw-$name", listOf("https://$name.test"), "", "", false)

    @Test fun savesWaitingWhenTheServerEndedTheSession_areSentOnceEach_afterTheNextSignInOnThisDevice() = runBlocking<Unit> {
        val w = world()
        val a = w.app
        open(a)
        a.lock()
        assertEquals(VaultUnlockResult.DONE, a.unlock(a.snapshot.locked!!, strong))
        assertTrue(a.vault!!.keptAtRest, "the bed: the copy is a file")
        assertEquals(ActionResult.Ok, a.content!!.saveLogin(null, login("x"), null))
        val x = a.content!!.state.items.single().itemId

        // Out of reach: a new item and an edit wait on this device.
        w.server.down = true
        a.content!!.saveLogin(null, login("n"), null)
        val n = a.vault!!.queued().pending.single().itemId
        a.content!!.saveLogin(x, login("x2"), null)
        assertEquals(setOf(n, x), a.vault!!.queued().pending.map { it.itemId }.toSet(), "both saves wait")

        // The server ends the session; it answers again from here on.
        val s = assertNotNull(a.keeper.session)
        val cacheFile = ItemCacheNames.fileName(crypto, s.origin, s.userId)
        w.files.deleted.clear()
        a.keeper.endedByServer(s.origin)
        assertEquals(AppPhase.LOCKED, a.snapshot.phase)
        assertTrue(a.snapshot.locked!!.signedOutByServer)
        w.server.down = false
        a.content?.refresh()
        a.signInAgain(a.snapshot.locked!!)
        a.at<EntryScreen.FirstRun>()
        a.content?.refresh()

        // Control: while the session is ended, nothing of the waiting saves is sent.
        assertTrue(x in w.server.items, "the save made in reach is on the server")
        assertEquals(listOf(x), w.server.pushed, "only the save made in reach was sent")
        assertTrue(n !in w.server.items, "the waiting item is not on the server while the session is ended")
        assertTrue(cacheFile in w.files.caches, "the copy with its waiting saves is kept")

        // The next sign-in on this device.
        a.entry.openSignIn(a.at())
        a.entry.openPasswordSignIn(a.at())
        assertEquals(ServerResult.DONE, a.entry.chooseOwnServer(a.at(), w.server.instance.origin))
        (a.snapshot.entry as? EntryScreen.TrustGate)?.let { assertEquals(ServerResult.DONE, a.entry.confirmTrustGate(it)) }
        val answer = a.entry.submitSignIn(a.at<EntryScreen.SignIn>(), email, strong)
        if (a.snapshot.phase == AppPhase.LOCKED) assertEquals(VaultUnlockResult.DONE, a.unlock(a.snapshot.locked!!, strong))
        assertEquals(AppPhase.UNLOCKED, a.snapshot.phase, "signed in again: $answer, on ${a.snapshot.entry}")
        assertEquals(ActionResult.Ok, a.content!!.refresh())

        // Presence: each waiting save reached the server once.
        assertEquals(1, w.server.pushed.count { it == n }, "the new item is sent once: ${w.server.pushed}")
        assertEquals(2, w.server.pushed.count { it == x }, "the edit is sent once, after the first save: ${w.server.pushed}")
        assertEquals(setOf("x2", "n"), a.content!!.state.items.map { it.name }.toSet())

        // Two more syncs, a lock and an unlock: nothing is sent again.
        assertEquals(ActionResult.Ok, a.content!!.refresh())
        assertEquals(ActionResult.Ok, a.content!!.refresh())
        a.lock()
        assertEquals(VaultUnlockResult.DONE, a.unlock(a.snapshot.locked!!, strong))
        assertEquals(ActionResult.Ok, a.content!!.refresh())
        assertEquals(1, w.server.pushed.count { it == n })
        assertEquals(2, w.server.pushed.count { it == x })

        // Absence: no copy of the device's own value, nothing waits, no cache file deleted.
        assertEquals(2, a.content!!.state.items.size, "no second copy: ${a.content!!.state.items.map { it.name }}")
        assertEquals(0, a.vault!!.queued().pending.size, "nothing waits any more")
        assertEquals(emptyList(), w.files.deleted, "no cache file was deleted")
    }
}
