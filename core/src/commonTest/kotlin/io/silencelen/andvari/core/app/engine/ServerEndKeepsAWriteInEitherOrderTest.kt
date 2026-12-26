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
import io.silencelen.andvari.core.app.SignInAnswer
import io.silencelen.andvari.core.app.SignUpStartResult
import io.silencelen.andvari.core.app.VaultUnlockResult
import io.silencelen.andvari.core.client.InMemoryVaultCache
import io.silencelen.andvari.core.client.MemoryDeviceState
import io.silencelen.andvari.core.client.VaultCache
import io.silencelen.andvari.core.client.net.NoAnswerKind
import io.silencelen.andvari.core.client.net.WireClient
import io.silencelen.andvari.core.client.net.WireResult
import io.silencelen.andvari.core.client.net.passOn
import io.silencelen.andvari.core.client.onboard.FakeInstance
import io.silencelen.andvari.core.client.session.BearerTransport
import io.silencelen.andvari.core.crypto.Bytes
import io.silencelen.andvari.core.crypto.KdfParams
import io.silencelen.andvari.core.crypto.createCryptoProvider
import io.silencelen.andvari.core.model.Mutation
import io.silencelen.andvari.core.model.wire.AccountStatePut
import io.silencelen.andvari.core.model.wire.AccountStateResponse
import io.silencelen.andvari.core.model.wire.ClientPolicy
import io.silencelen.andvari.core.model.wire.SignupMode
import io.silencelen.andvari.core.model.wire.SignupPolicy
import io.silencelen.andvari.core.model.wire.LogAppendRequest
import io.silencelen.andvari.core.model.wire.LogAppendResponse
import io.silencelen.andvari.core.model.wire.LogHead
import io.silencelen.andvari.core.model.wire.LogPage
import io.silencelen.andvari.core.model.wire.MutationResult
import io.silencelen.andvari.core.model.wire.PushRequest
import io.silencelen.andvari.core.model.wire.PushResponse
import io.silencelen.andvari.core.model.wire.SyncGrant
import io.silencelen.andvari.core.model.wire.SyncItem
import io.silencelen.andvari.core.model.wire.SyncLogHead
import io.silencelen.andvari.core.model.wire.SyncResponse
import io.silencelen.andvari.core.model.wire.SyncVault
import io.silencelen.andvari.core.model.wire.WireError
import io.silencelen.andvari.core.model.wire.WireJson
import io.silencelen.andvari.core.model.wire.WireRoute
import io.silencelen.andvari.core.trust.Checked
import io.silencelen.andvari.core.trust.KnownHashes
import io.silencelen.andvari.core.trust.LogEntry
import io.silencelen.andvari.core.trust.VaultLog
import io.silencelen.andvari.core.app.content.LockCutKind
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Runnable
import kotlinx.coroutines.yield
import kotlin.coroutines.ContinuationInterceptor
import kotlin.coroutines.CoroutineContext
import kotlin.test.fail

/**
 * A write on its way when the server ends the session, over a copy held in memory. The end sets two things going, and
 * either can run first: the end's own work on the engine's main thread (EngineAppApi's `keeper.onEnded`, which keeps what
 * waits in the copy and closes it), and the answer of the write whose sending the server refused (the item engine's catch).
 *
 * In [Order.END_FIRST] the engine's main is Dispatchers.Unconfined, so the end's work runs inside the refused request,
 * before the write answers, as in ServerEndKeepsWaitingChangesTest. In [Order.REFUSAL_FIRST] its main posts what it is
 * given while the write is out, as a busy main thread does (the iPhone walk's main, a plain queue, always does), so the
 * end's work runs only after the write answered. Each case checks that its order is the one it ran in.
 *
 * Whichever runs first, the write is kept with what it folded, the answer is the same ("not done", with no line), the
 * same lines are said, and the write is sent once after the same account signs in again. A refusal that ends nothing
 * still takes the write out of the copy and tells it, in both orders. The bed is ServerEndKeepsWaitingChangesTest's.
 */
class ServerEndKeepsAWriteInEitherOrderTest {
    private val crypto = createCryptoProvider()
    private val strong = "correct horse Battery 9 staple"

    /** Durable cache files by name: the same name opens the same cache until it is deleted. */
    private class Files : VaultCacheFiles {
        val caches = HashMap<String, VaultCache>()
        override fun open(fileName: String, userId: String): VaultCache = caches.getOrPut(fileName) {
            object : VaultCache by InMemoryVaultCache() {
                override val durable = true
            }
        }
        override fun delete(fileName: String): Boolean {
            caches.remove(fileName)
            return true
        }
    }

    /**
     * The vault routes of a server over [FakeInstance] for everything else: `/sync` serves the caller's personal vault, the
     * shared vaults it holds a grant of and every item of them; the log routes store and serve each vault's chain; each
     * account's state is kept by caller.
     */
    private inner class Server(val instance: FakeInstance) {
        val logs = LinkedHashMap<String, MutableList<String>>()
        val meta = HashMap<String, String>()
        val grants = HashMap<Pair<String, String>, SyncGrant>()
        val items = LinkedHashMap<String, SyncItem>()
        val states = HashMap<String, Pair<String?, Long>>()
        var rev = 1L

        /** While true, a sync and a push get no answer: the device keeps its changes waiting. */
        var down = false

        /** Run once, as the next `/sync` is answered (the server ends the session right after that answer). */
        var afterSync: (() -> Unit)? = null

        /** The caller and item id of every mutation a push applied, in order. */
        val pushed = ArrayList<Pair<String?, String>>()

        /** The mutation id of every mutation a push applied, in the same order as [pushed]. */
        val pushedIds = ArrayList<String>()

        /** While a sync is answered, it waits for this first (a sync holding the item engine's turn). */
        var syncGate: CompletableDeferred<Unit>? = null

        /** Run once, as the next push arrives: an answer here is the push's answer, and nothing of it is applied. */
        var onPush: (() -> WireResult<Nothing>?)? = null

        /** Run once, after the next push was applied: an answer here replaces the push's answer (the answer is lost). */
        var afterApply: (() -> WireResult<Nothing>?)? = null

        /** While true, the server's policy forbids a copy on devices. */
        var forbid = false

        /**
         * While true, the server keeps a journal of what it applied, by device and mutation id, as the real server does: a
         * mutation the same device sends again is answered with the result it had, and is not applied again (a replay).
         * Off, every mutation sent is applied and counted, so a case that says "sent once" sees a second sending.
         */
        var journaled = false
        val journal = HashMap<Pair<String?, String>, MutationResult>()

        /** The mutation id of every mutation answered as a replay, in order. */
        val replays = ArrayList<String>()

        /** The mutation id of every put that the server would answer as a conflict (an item at another revision than its base). */
        val wouldConflict = ArrayList<String>()

        fun pushedItems(from: Int): List<String> = pushed.drop(from).map { it.second }

        private fun head(log: List<String>) = Bytes.toHexLower(crypto.sha256(Bytes.fromB64(log.last())))

        private fun policy(): String = WireJson.json.encodeToString(
            ClientPolicy.serializer(),
            ClientPolicy(emptyMap(), KdfParams.DEFAULT, 300, 30, false, 3600, 30, 1, 1, instance.now, SignupPolicy(SignupMode.OPEN, false, true, 0), false),
        )

        fun client(caller: () -> String?, device: () -> String?): WireClient = object : WireClient {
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
                    WireRoute.CLIENT_POLICY -> if (forbid) ok(policy()) else instance.passOn(route, pathParams, query, bodyJson, proof, authenticated, decode)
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
                        syncGate?.let { syncGate = null; it.await() }
                        if (down) return WireResult.NoAnswer(NoAnswerKind.TRANSPORT)
                        val since = query?.removePrefix("since=")?.toLongOrNull()
                        val mine = grants.values.filter { it.userId == user }
                        val personal = instance.accounts.values.firstOrNull { it.userId == user }?.personalWrap?.vaultId
                        val vaults = personal?.let { listOf(SyncVault(it, "personal", 1, "", instance.now)) }.orEmpty() + mine.mapNotNull { g ->
                            val log = logs[g.vaultId] ?: return@mapNotNull null
                            SyncVault(g.vaultId, "shared", rev, meta[g.vaultId].orEmpty(), 0, SyncLogHead(log.size - 1L, head(log)))
                        }
                        val served = items.values.filter { i -> i.vaultId == personal || mine.any { it.vaultId == i.vaultId } }
                        afterSync?.let { afterSync = null; it() }
                        ok(WireJson.json.encodeToString(SyncResponse.serializer(), SyncResponse(rev++, since == 0L, vaults, mine, served, emptyList<String>(), emptyList(), 0, 0)))
                    }
                    WireRoute.PUSH -> {
                        onPush?.let { hook -> onPush = null; hook()?.let { return it } }
                        if (down) return WireResult.NoAnswer(NoAnswerKind.TRANSPORT)
                        val req = WireJson.json.decodeFromString(PushRequest.serializer(), bodyJson!!)
                        val dev = device()
                        val results = req.mutations.map { m ->
                            if (journaled) journal[dev to m.mutationId]?.let { replays += m.mutationId; return@map it }
                            val existing = items[m.itemId]
                            if (m.op == "put" && existing != null && !existing.deleted && existing.rev != m.baseItemRev) wouldConflict += m.mutationId
                            val r = rev++
                            val body = m.item
                            items[m.itemId] = SyncItem(m.itemId, m.vaultId, r, instance.now, instance.now, m.op == "delete", false,
                                body?.formatVersion ?: 1, body?.attachmentIds ?: emptyList(), body?.blob)
                            pushed += user to m.itemId
                            pushedIds += m.mutationId
                            MutationResult(m.mutationId, "applied", newItemRev = r).also { journal[dev to m.mutationId] = it }
                        }
                        afterApply?.let { hook -> afterApply = null; hook()?.let { return it } }
                        ok(WireJson.json.encodeToString(PushResponse.serializer(), PushResponse(rev, results)))
                    }
                    WireRoute.LOG_FETCH -> {
                        val log = logs[pathParams.getValue("vaultId")] ?: return WireResult.Refused(403, WireError("no_grant", "m"))
                        val from = ((query?.removePrefix("after=")?.toLong() ?: -1) + 1).toInt()
                        val page = if (from < log.size) log.subList(from, log.size).toList() else emptyList()
                        ok(WireJson.json.encodeToString(LogPage.serializer(), LogPage(page, LogHead(log.size - 1L, head(log), 0), deleted = null)))
                    }
                    WireRoute.LOG_APPEND -> {
                        val vaultId = pathParams.getValue("vaultId")
                        val log = logs.getOrPut(vaultId) { ArrayList() }
                        val req = WireJson.json.decodeFromString(LogAppendRequest.serializer(), bodyJson!!)
                        if (req.entry !in log) {
                            val frame = Bytes.fromB64(req.entry)
                            val prior = if (log.isEmpty()) null else VaultLog.replay(crypto, vaultId, log.map { Bytes.fromB64(it) }, from = null, known = KnownHashes.NONE_HELD).state
                            if (VaultLog.verify(crypto, vaultId, prior, frame, KnownHashes.NONE_HELD) !is Checked.Ok) return WireResult.Refused(400, WireError("bad_entry", "m"))
                            log += req.entry
                            when (val entry = VaultLog.parse(crypto, frame).valueOrNull()?.entry) {
                                is LogEntry.Genesis -> grants[vaultId to user!!] = SyncGrant(vaultId, user, "owner", req.wrappedVk!!, rev)
                                is LogEntry.Add -> grants[vaultId to entry.member] = SyncGrant(vaultId, entry.member, entry.role.literal, "", rev, req.grant)
                                is LogEntry.Remove -> grants.remove(vaultId to entry.member)
                                else -> {}
                            }
                            req.metaBlob?.let { meta[vaultId] = it }
                        }
                        ok(WireJson.json.encodeToString(LogAppendResponse.serializer(), LogAppendResponse(rev++, LogHead(log.size - 1L, head(log), 0), null)))
                    }
                    WireRoute.VAULTS_DELETED -> ok("[]")
                    WireRoute.VAULT_META -> WireResult.NoAnswer(NoAnswerKind.TRANSPORT)
                    else -> instance.passOn(route, pathParams, query, bodyJson, proof, authenticated, decode)
                }
            }
        }
    }

    private class World(val server: Server, val files: Files, val transport: BearerTransport, val app: EngineAppApi)

    /**
     * An app on [server]: its copy is a (durable) file whenever the policy and [keep] (the platform's consent) allow. The
     * device's stores are [state] and [secure], so an app started again over them is the same device. Its engine's main
     * thread is [main].
     */
    private fun appOn(
        server: Server, files: Files, platform: AppPlatform, state: MemoryDeviceState = MemoryDeviceState(),
        secure: MemoryDeviceState = MemoryDeviceState(), main: CoroutineContext = Dispatchers.Unconfined, keep: () -> Boolean,
    ): World {
        var self: EngineAppApi? = null
        val client = server.client({ self?.keeper?.session?.userId }, { self?.keeper?.session?.deviceId })
        val transport = BearerTransport(mapOf(server.instance.origin to client))
        val app = EngineAppApi(
            AppEngine(platform, "Device", transport, state, secure, crypto,
                { server.instance.now }, baked = null, storeBuild = false, stores = null, main = main, work = Dispatchers.Unconfined,
                cacheFiles = files, keepsAtRest = keep),
        )
        self = app
        app.linksFlow.answersPollMs = Long.MAX_VALUE
        app.start()
        return World(server, files, transport, app)
    }

    private inline fun <reified T : EntryScreen> EngineAppApi.at(): T = assertIs<T>(snapshot.entry, "on ${snapshot.entry}")

    /** Typed address, Trust Gate, sign-up, kit: the vault is open. */
    private suspend fun open(a: EngineAppApi, email: String) {
        a.entry.openOwnServer(a.at())
        assertEquals(ServerResult.DONE, a.entry.submitServerAddress(a.at(), "h.example"))
        assertEquals(ServerResult.DONE, a.entry.confirmTrustGate(a.at()))
        assertEquals(ServerResult.DONE, a.entry.createAccountHere(a.at()))
        assertEquals(SignUpStartResult.DONE, a.entry.startSignUp(a.at(), email, true))
        assertEquals(CodeResult.DONE, a.entry.verifySignUpCode(a.at(), "482915"))
        assertEquals(CreateAccountResult.DONE, a.entry.createAccount(a.at(), NewAccountInput("", "Someone", strong, true)))
        val kit = a.at<EntryScreen.Kit>()
        val doc = assertNotNull(a.kit.kitDocument(kit.kit))
        a.kit.proceedToConfirm(kit.kit)
        val confirm = a.at<EntryScreen.Kit>().kit
        assertEquals(KitConfirmResult.DONE, a.kit.confirmKit(confirm, confirm.groupsToType.map { doc.groups[it - 1] }))
        assertEquals(AppPhase.UNLOCKED, a.snapshot.phase)
    }

    private fun login(name: String) = LoginInput(name, "me", "pw-$name", listOf("https://$name.test"), "", "", false)

    /** What the device's queue held at the moment its server refused the refresh: the writes on their way among them. */
    private class Seen {
        var queue: List<Mutation>? = null
        val held: List<Mutation> get() = assertNotNull(queue, "the server's end came")
    }

    /**
     * The server ends every session of the device at its next contact: the request it refuses, and the refresh after it.
     * [seen] records what the device's queue held when the refresh was refused, before the end.
     */
    private fun endsAtTheNextContact(w: World, seen: Seen = Seen()): Seen {
        w.transport.expired += "at-${w.app.keeper.session!!.deviceId}"
        w.transport.refreshAnswer = {
            seen.queue = w.app.vault?.let { v -> runCatching { v.queued().pending }.getOrNull() }.orEmpty()
            WireResult.Refused(401, WireError("refresh_reuse", "x"))
        }
        return seen
    }

    /**
     * Alice, whose account was made on another device, signs in by password on a new device of [platform]: the first
     * opening after that sign-in keeps its copy in memory only (the copy is kept at rest from the opening after the one
     * that read the policy). The new device's main thread is [main].
     */
    private suspend fun firstOpeningAfterASignIn(server: Server, main: CoroutineContext, platform: AppPlatform = AppPlatform.IOS): World {
        open(appOn(server, Files(), AppPlatform.WINDOWS) { true }.app, "alice@example.com")
        val w = appOn(server, Files(), platform, main = main) { true }
        val a = w.app
        assertEquals(SignInAnswer.DONE, signIn(w, "alice@example.com"))
        assertEquals(AppPhase.UNLOCKED, a.snapshot.phase)
        assertFalse(a.vault!!.keptAtRest, "the bed: the first opening after a sign-in by password keeps its copy in memory")
        assertEquals(ActionResult.Ok, a.content!!.refresh())
        return w
    }

    /** Alice on a computer whose "Keep me signed in" is off from the start, at its second opening: the copy is in memory. */
    private suspend fun computerKeepOff(server: Server, main: CoroutineContext): World {
        val w = appOn(server, Files(), AppPlatform.WINDOWS, main = main) { false }
        val a = w.app
        open(a, "alice@example.com")
        a.lock()
        assertEquals(VaultUnlockResult.DONE, a.unlock(a.snapshot.locked!!, strong))
        assertFalse(a.vault!!.keptAtRest, "the bed: in memory")
        assertEquals(ActionResult.Ok, a.content!!.refresh())
        return w
    }

    /**
     * Alice, whose account was made on another device, on an Android phone whose server forbids a copy on devices, at
     * its second opening (not a first opening after a sign-in): the copy is in memory under the policy.
     */
    private suspend fun phoneForbidden(server: Server, main: CoroutineContext): World {
        open(appOn(server, Files(), AppPlatform.WINDOWS) { true }.app, "alice@example.com")
        server.forbid = true
        val w = appOn(server, Files(), AppPlatform.ANDROID, main = main) { true }
        val a = w.app
        assertEquals(SignInAnswer.DONE, signIn(w, "alice@example.com"))
        a.lock()
        assertEquals(VaultUnlockResult.DONE, a.unlock(a.snapshot.locked!!, strong))
        assertFalse(a.vault!!.keptAtRest, "the bed: in memory under the forbidding policy")
        assertEquals(ActionResult.Ok, a.content!!.refresh())
        return w
    }

    /** The three devices whose copy is in memory, each at a bed ready for a change, on the main thread it is given. */
    private val inMemory: List<Pair<String, suspend (Server, CoroutineContext) -> World>> = listOf(
        "the iPhone's first opening" to { s, m -> firstOpeningAfterASignIn(s, m) },
        "a computer with Keep me signed in off" to { s, m -> computerKeepOff(s, m) },
        "a phone whose server forbids a copy" to { s, m -> phoneForbidden(s, m) },
    )

    /**
     * What the opening after the sign-in says a lock or an end cut short, then, after its own sync, a lock and an unlock,
     * what the next opening says: (at the sign-in, at the next opening).
     */
    private suspend fun linesOfTheOpenings(w: World): Pair<List<LockCutKind>, List<LockCutKind>> {
        val a = w.app
        val atSignIn = a.content!!.state.lockCut.map { it.kind }
        runCatching { a.content!!.refresh() }
        a.lock()
        assertEquals(VaultUnlockResult.DONE, a.unlock(a.snapshot.locked!!, strong))
        runCatching { a.content!!.refresh() }
        return atSignIn to a.content!!.state.lockCut.map { it.kind }
    }

    /** The server ended the session: the lock screen of the account its server signed out. */
    private fun assertEndedByServer(a: EngineAppApi) {
        assertEquals(AppPhase.LOCKED, a.snapshot.phase, "the session ended")
        assertTrue(assertNotNull(a.snapshot.locked).signedOutByServer, "as signed out by the server")
    }

    /**
     * The sign-in form after "Sign in again" on the lock screen of the account its server signed out (or, after a
     * sign-out, from the first screen), at the same server: submitted with [email], answered as the engine answers.
     */
    private suspend fun signIn(w: World, email: String): SignInAnswer {
        val a = w.app
        w.transport.expired.clear()
        w.transport.refreshAnswer = null
        val form = when (val now = a.snapshot.entry) {
            is EntryScreen.SignIn -> now
            else -> {
                if (a.snapshot.phase == AppPhase.LOCKED) a.signInAgain(assertNotNull(a.snapshot.locked))
                a.entry.openSignIn(a.at())
                a.entry.openPasswordSignIn(a.at())
                assertEquals(ServerResult.DONE, a.entry.chooseOwnServer(a.at(), w.server.instance.origin))
                val gate = a.snapshot.entry
                if (gate is EntryScreen.TrustGate) {
                    assertEquals(ServerResult.DONE, a.entry.confirmTrustGate(gate))
                    a.at<EntryScreen.SignIn>()
                } else assertIs<EntryScreen.SignIn>(gate)
            }
        }
        return a.entry.submitSignIn(form, email, strong)
    }

    /** Signed in again to the same account: the vault is open and the session is a live one. */
    private suspend fun signInAgain(w: World) {
        assertEquals(SignInAnswer.DONE, signIn(w, "alice@example.com"))
        assertEquals(AppPhase.UNLOCKED, w.app.snapshot.phase)
        assertFalse(w.app.keeper.session!!.endedByServer)
    }

    /** What waited: an edit of an existing item x and a new item, both made while the server was out of reach. */
    private class Waiting(val x: String, val newItem: String, val server: Server) {
        val both get() = listOf(x, newItem)

        /** How many mutations the server had applied when the two changes were made. */
        val pushedWhenMade = server.pushed.size

        /** Nothing was sent since the two changes were made. */
        fun noneSent(): Boolean = server.pushedItems(pushedWhenMade).isEmpty() && newItem !in server.items
    }

    /** Signed in and unlocked with the copy a durable file; x saved; then, out of reach, an edit of x and a new item wait. */
    private suspend fun twoChangesWaitInAFile(w: World, before: suspend () -> Unit = {}): Waiting {
        val a = w.app
        open(a, "alice@example.com")
        // The policy is read by now: the next opening's copy is a file where the consent allows one.
        a.lock()
        assertEquals(VaultUnlockResult.DONE, a.unlock(a.snapshot.locked!!, strong))
        assertTrue(a.vault!!.keptAtRest, "the copy is a file")
        before()
        assertEquals(ActionResult.Ok, a.content!!.saveLogin(null, login("x"), null))
        val x = a.vault!!.items.items().single { it.doc.name == "x" }.itemId
        w.server.down = true
        a.content!!.saveLogin(x, login("x-edited"), null)
        a.content!!.saveLogin(null, login("n"), null)
        val pending = a.vault!!.queued().pending
        assertEquals(2, pending.size, "an edit of x and a new item wait in the file's queue: $pending")
        val n = pending.single { it.itemId != x }.itemId
        // The server stays out of reach: the caller brings it back.
        return Waiting(x, n, w.server)
    }

    /** A computer: the changes waited in its file, and "Keep me signed in" turned off: they wait in memory now. */
    private suspend fun computerHoldsThemInMemory(w: World, keepOff: () -> Unit, count: Int = 2) {
        keepOff()
        w.app.atRestConsentChanged()
        assertFalse(w.app.vault!!.keptAtRest, "composed again in memory: Keep me signed in is off")
        assertEquals(count, w.app.waitingInMemory(), "the changes wait in memory")
    }

    /** A file of 201 rows: one batch of 200 and one of 1. */
    private val twoHundredAndOne = buildString {
        append("name,url,username,password,note\n")
        for (i in 1..201) append("I$i,https://i$i.test,u$i,pw$i,\n")
    }.encodeToByteArray()

    /**
     * What the opening after the cut says of the import ([LockCutKind.CSV_IMPORT]): its saved count and its total, and
     * every other line's kind.
     */
    private fun importLines(a: EngineAppApi): List<String> = a.content!!.state.lockCut.map { if (it.kind == LockCutKind.CSV_IMPORT) "import ${it.done}/${it.total}" else "${it.kind}" }

    // ---- the two orders ----

    /** Which runs first: the end's work on the engine's main thread, or the answer of the write the server refused. */
    private enum class Order { END_FIRST, REFUSAL_FIRST }

    /**
     * The engine's main in [Order.REFUSAL_FIRST]. While the bed is built, and after the write, it runs what it is given in
     * place, as Dispatchers.Unconfined does. While [posting], it posts what it is given to the case's own event loop
     * [loop], behind the code that gave it. [waiting] counts what it posted and has not run yet.
     */
    private class PostingMain(private val loop: CoroutineDispatcher) : CoroutineDispatcher() {
        var posting = false
        var waiting = 0

        override fun isDispatchNeeded(context: CoroutineContext): Boolean = posting

        override fun dispatch(context: CoroutineContext, block: Runnable) {
            waiting++
            loop.dispatch(context, object : Runnable {
                override fun run() {
                    waiting--
                    block.run()
                }
            })
        }
    }

    /** One case in one [order]: the engine's main for its bed, and how the write that the end overtakes is made. */
    private class InOrder(val order: Order, private val posted: PostingMain?) {
        val main: CoroutineContext = posted ?: Dispatchers.Unconfined

        /**
         * [write], made on [a]. The order is checked as it answers: where the end's work ran first, the app is at its lock
         * screen by then; where the refusal answered first, it is not. [ends] is false for a refusal that ends nothing:
         * the app stays open in both orders. In [Order.REFUSAL_FIRST], what main was given meanwhile then runs, before
         * anything else is checked.
         */
        suspend fun <T> overtaken(a: EngineAppApi, ends: Boolean = true, write: suspend () -> T): T {
            posted?.posting = true
            val answer = try {
                write()
            } finally {
                posted?.posting = false
            }
            val heard = a.snapshot.phase != AppPhase.UNLOCKED
            assertEquals(ends && order == Order.END_FIRST, heard, "$order: whether the app had heard of the end when the write answered")
            posted?.let { p ->
                var turns = 0
                while (p.waiting > 0) {
                    if (++turns > 1000) fail("$order: what main was given never ran")
                    yield()
                }
            }
            return answer
        }
    }

    /** [body] in [order], on the case's own event loop. */
    private fun inOrder(order: Order, body: suspend InOrder.() -> Unit) = runBlocking<Unit> {
        val loop = coroutineContext[ContinuationInterceptor] as CoroutineDispatcher
        InOrder(order, if (order == Order.REFUSAL_FIRST) PostingMain(loop) else null).body()
    }

    // ---- a save on its way ----

    /**
     * A save on its way in a copy held in memory (the iPhone's first opening after a password sign-in, and in the same way
     * a computer with "Keep me signed in" off or a phone whose server forbids a copy): the server refuses its sending and
     * the refresh, and the session ends. In either order the save answers "not done" with no line, is counted after the
     * end as what waits, is sent once after the same account signs in again, under its own mutation id, and no line says
     * that it was not saved.
     */
    private fun aSaveOnItsWay(order: Order, device: Int) = inOrder(order) {
        val (bed, make) = inMemory[device]
        val server = Server(FakeInstance(crypto))
        val w = make(server, main)
        val a = w.app
        val seen = endsAtTheNextContact(w)
        val answer = overtaken(a) { a.content!!.saveLogin(null, login("bank"), null) }
        assertEndedByServer(a)
        val m = seen.held.single()
        assertEquals(1, a.waitingInMemory(), "$bed, $order: after the end the save is among what waits")
        assertEquals(ActionResult.NotDone(null), answer, "$bed, $order: the save's answer at the end: not done, with no line")
        val check = assertNotNull(a.signOutCheck())
        assertNull(check.unsentChanges, "$bed, $order: the sign-out's question cannot tell the number while the account is locked")
        assertTrue(check.needsConfirmation, "$bed, $order: so a sign-out asks first")
        val from = server.pushedIds.size
        signInAgain(w)
        assertEquals(listOf(m.mutationId), server.pushedIds.drop(from), "$bed, $order: sent once after the sign-in, under its own mutation id")
        assertEquals(m.item?.blob, server.items.getValue(m.itemId).blob, "$bed, $order: the server holds the value that was saved")
        val (atSignIn, next) = linesOfTheOpenings(w)
        assertEquals(emptyList(), atSignIn, "$bed, $order: no line says it was not saved at the opening after the sign-in")
        assertEquals(emptyList(), next, "$bed, $order: nor at the next opening")
        assertEquals(listOf(m.mutationId), server.pushedIds.drop(from), "$bed, $order: still sent once")
    }

    @Test fun aSaveOnItsWayInTheIphonesFirstOpeningIsKeptWhenTheEndRunsFirst() = aSaveOnItsWay(Order.END_FIRST, 0)

    @Test fun aSaveOnItsWayInTheIphonesFirstOpeningIsKeptWhenTheRefusalAnswersFirst() = aSaveOnItsWay(Order.REFUSAL_FIRST, 0)

    @Test fun aSaveOnItsWayOnAComputerWithKeepSignedInOffIsKeptWhenTheEndRunsFirst() = aSaveOnItsWay(Order.END_FIRST, 1)

    @Test fun aSaveOnItsWayOnAComputerWithKeepSignedInOffIsKeptWhenTheRefusalAnswersFirst() = aSaveOnItsWay(Order.REFUSAL_FIRST, 1)

    @Test fun aSaveOnItsWayOnAPhoneWhoseServerForbidsACopyIsKeptWhenTheEndRunsFirst() = aSaveOnItsWay(Order.END_FIRST, 2)

    @Test fun aSaveOnItsWayOnAPhoneWhoseServerForbidsACopyIsKeptWhenTheRefusalAnswersFirst() = aSaveOnItsWay(Order.REFUSAL_FIRST, 2)

    /**
     * The same save made from an editor in the iPhone's first opening: the app opens the content's draft for every editor
     * and marks its typing. In either order the change is kept, counted, and sent once after the sign-in, and no line
     * says it was not saved: the save has told its own end, so its editor is not noted again.
     */
    private fun anEditorsSaveOnItsWay(order: Order) = inOrder(order) {
        val server = Server(FakeInstance(crypto))
        val w = firstOpeningAfterASignIn(server, main)
        val a = w.app
        a.content!!.openAttachmentDraft(null)
        a.content!!.editorUnsaved(true)
        val seen = endsAtTheNextContact(w)
        val answer = overtaken(a) { a.content!!.saveLogin(null, login("bank"), null) }
        assertEndedByServer(a)
        val m = seen.held.single()
        assertEquals(1, a.waitingInMemory(), "$order: after the end the editor's save is among what waits")
        assertEquals(ActionResult.NotDone(null), answer, "$order: the editor's save answers at the end: not done, with no line")
        val from = server.pushedIds.size
        signInAgain(w)
        assertEquals(listOf(m.mutationId), server.pushedIds.drop(from), "$order: sent once after the sign-in, under its own mutation id")
        assertEquals(m.item?.blob, server.items.getValue(m.itemId).blob, "$order: the server holds the value that was saved")
        val (atSignIn, next) = linesOfTheOpenings(w)
        assertEquals(emptyList(), atSignIn, "$order: no line says it was not saved at the opening after the sign-in")
        assertEquals(emptyList(), next, "$order: nor at the next opening")
    }

    @Test fun anEditorsSaveOnItsWayIsKeptWhenTheEndRunsFirst() = anEditorsSaveOnItsWay(Order.END_FIRST)

    @Test fun anEditorsSaveOnItsWayIsKeptWhenTheRefusalAnswersFirst() = anEditorsSaveOnItsWay(Order.REFUSAL_FIRST)

    /**
     * No doubling, in either order: on a computer whose "Keep me signed in" is off, a save of x on its way folds the edit
     * of x that waited in memory (spec 03 §5). The end keeps the save, which carries x's final state, with the new item
     * that waited; the sign-in sends each once, and the edit the save folded is never sent as well.
     */
    private fun aSaveThatFoldedAWaitingEdit(order: Order) = inOrder(order) {
        val server = Server(FakeInstance(crypto))
        var keep = true
        val w = appOn(server, Files(), AppPlatform.WINDOWS, main = main) { keep }
        val a = w.app
        val waiting = twoChangesWaitInAFile(w)
        computerHoldsThemInMemory(w, { keep = false })
        val before = a.vault!!.queued().pending
        val folded = before.single { it.itemId == waiting.x }.mutationId
        val newItem = before.single { it.itemId == waiting.newItem }.mutationId
        server.down = false
        val seen = endsAtTheNextContact(w)
        val answer = overtaken(a) { a.content!!.saveLogin(waiting.x, login("x-again"), null) }
        assertEndedByServer(a)
        assertEquals(ActionResult.NotDone(null), answer, "$order: the save's answer at the end: not done, with no line")
        assertTrue(waiting.noneSent(), "$order: nothing was sent before the sign-in")
        val atEnd = seen.held
        val save = atEnd.single { it.itemId == waiting.x }
        assertTrue(folded !in atEnd.map { it.mutationId }, "$order: the save folded the edit that waited: $atEnd")
        assertEquals(2, a.waitingInMemory(), "$order: the save and the new item wait, and nothing else")
        val from = server.pushedIds.size
        signInAgain(w)
        val sent = server.pushedIds.drop(from)
        assertEquals(listOf(save.mutationId, newItem).sorted(), sent.sorted(), "$order: each sent once: $sent")
        assertTrue(folded !in sent, "$order: the folded edit is not sent as well")
        assertEquals(save.item?.blob, server.items.getValue(waiting.x).blob, "$order: the server holds x's final state")
        assertEquals("x-again", a.vault!!.items.items().single { it.itemId == waiting.x }.doc.name)
        val (atSignIn, next) = linesOfTheOpenings(w)
        assertEquals(emptyList(), atSignIn, "$order: no line says it was not saved at the opening after the sign-in")
        assertEquals(emptyList(), next, "$order: nor at the next opening")
    }

    @Test fun aSaveThatFoldedAWaitingEditIsKeptWithTheFinalStateWhenTheEndRunsFirst() = aSaveThatFoldedAWaitingEdit(Order.END_FIRST)

    @Test fun aSaveThatFoldedAWaitingEditIsKeptWithTheFinalStateWhenTheRefusalAnswersFirst() = aSaveThatFoldedAWaitingEdit(Order.REFUSAL_FIRST)

    // ---- a delete on its way ----

    /**
     * A delete on its way in the iPhone's first opening, in either order: kept, counted after the end, and sent once
     * after the sign-in. The opening after the sign-in says that the delete was cut short and the item may still be
     * there (the line a lock gives a delete that may or may not have landed), the same line in both orders.
     */
    private fun aDeleteOnItsWay(order: Order) = inOrder(order) {
        val server = Server(FakeInstance(crypto))
        val w = firstOpeningAfterASignIn(server, main)
        val a = w.app
        assertEquals(ActionResult.Ok, a.content!!.saveLogin(null, login("old"), null))
        val id = a.vault!!.items.items().single { it.doc.name == "old" }.itemId
        val seen = endsAtTheNextContact(w)
        val answer = overtaken(a) { a.content!!.deleteItem(id) }
        assertEndedByServer(a)
        val m = seen.held.single()
        assertEquals(id to "delete", m.itemId to m.op, "$order: the delete was on its way")
        assertEquals(1, a.waitingInMemory(), "$order: after the end the delete is among what waits")
        assertEquals(ActionResult.NotDone(null), answer, "$order: the delete's answer at the end: not done, with no line")
        val from = server.pushedIds.size
        signInAgain(w)
        assertEquals(listOf(m.mutationId), server.pushedIds.drop(from), "$order: sent once after the sign-in, under its own mutation id")
        assertTrue(server.items.getValue(id).deleted, "$order: the server holds the delete")
        assertEquals(listOf(LockCutKind.ITEM_DELETE), a.content!!.state.lockCut.map { it.kind }, "$order: what the opening after the sign-in says")
    }

    @Test fun aDeleteOnItsWayIsKeptWhenTheEndRunsFirst() = aDeleteOnItsWay(Order.END_FIRST)

    @Test fun aDeleteOnItsWayIsKeptWhenTheRefusalAnswersFirst() = aDeleteOnItsWay(Order.REFUSAL_FIRST)

    // ---- an import on its way ----

    /**
     * An import of two items in the iPhone's first opening, one batch, every item sealed and queued: its own sync is
     * answered, and the server ends the session at its push. In either order the import answers "not done" with no line;
     * its items are kept, counted after the end, and sent once each after the sign-in, and nothing says it was not done.
     */
    private fun anImportOnItsWay(order: Order) = inOrder(order) {
        val server = Server(FakeInstance(crypto))
        val w = firstOpeningAfterASignIn(server, main)
        val a = w.app
        val csv = "name,url,username,password,note\nGH,https://gh.test,jordan,pw,hi\nNT,https://n.test,ana,pw2,\n".encodeToByteArray()
        assertEquals(ActionResult.Ok, a.content!!.importCsv(csv), "$order: the file is read for the import")
        val seen = Seen()
        server.afterSync = { endsAtTheNextContact(w, seen) }
        val answer = overtaken(a) { a.content!!.confirmImport() }
        assertEndedByServer(a)
        val rows = seen.held
        assertEquals(2, rows.size, "$order: the import's two items were on their way: $rows")
        assertEquals(2, a.waitingInMemory(), "$order: after the end the import's items are among what waits")
        assertEquals(ActionResult.NotDone(null), answer, "$order: the import's answer at the end: not done, with no line")
        val from = server.pushedIds.size
        signInAgain(w)
        assertEquals(rows.map { it.mutationId }.sorted(), server.pushedIds.drop(from).sorted(), "$order: each sent once after the sign-in")
        assertTrue(rows.all { it.itemId in server.items }, "$order: the server holds both")
        assertEquals(emptyList(), a.content!!.state.lockCut, "$order: nothing says the import was not done")
    }

    @Test fun anImportOnItsWayIsKeptWhenTheEndRunsFirst() = anImportOnItsWay(Order.END_FIRST)

    @Test fun anImportOnItsWayIsKeptWhenTheRefusalAnswersFirst() = anImportOnItsWay(Order.REFUSAL_FIRST)

    /**
     * An import of 201 items in the iPhone's first opening whose first batch is on its way when the server ends the
     * session: the batch was sealed and is kept; the last item was never sealed. In either order the import answers
     * "not done" with no line; the opening after the sign-in says how many were saved and how many were not, once; the
     * 200 are sent once each, and nothing more.
     */
    private fun aLargeImportTheEndCuts(order: Order) = inOrder(order) {
        val server = Server(FakeInstance(crypto))
        val w = firstOpeningAfterASignIn(server, main)
        val a = w.app
        assertEquals(ActionResult.Ok, a.content!!.importCsv(twoHundredAndOne), "$order: the file is read for the import")
        val seen = Seen()
        server.afterSync = { endsAtTheNextContact(w, seen) }
        val answer = overtaken(a) { a.content!!.confirmImport() }
        assertEndedByServer(a)
        val batch = seen.held
        assertEquals(200, batch.size, "$order: the first batch was on its way")
        assertEquals(ActionResult.NotDone(null), answer, "$order: the import's answer at the end: not done, with no line")
        assertEquals(200, a.waitingInMemory(), "$order: the batch on its way is kept")
        val from = server.pushedIds.size
        signInAgain(w)
        assertEquals(listOf("import 200/201"), importLines(a), "$order: the opening after the sign-in says 200 were saved and 1 was not")
        val (_, next) = linesOfTheOpenings(w)
        assertEquals(batch.map { it.mutationId }.sorted(), server.pushedIds.drop(from).sorted(), "$order: the 200 are sent once each, and nothing else")
        assertEquals(emptyList(), next, "$order: told once: the next opening says nothing more")
        assertEquals(200, a.vault!!.items.items().count { it.doc.name.startsWith("I") }, "$order: 200 items, the last one not among them")
    }

    @Test fun aLargeImportTheEndCutsIsToldWithItsCountWhenTheEndRunsFirst() = aLargeImportTheEndCuts(Order.END_FIRST)

    @Test fun aLargeImportTheEndCutsIsToldWithItsCountWhenTheRefusalAnswersFirst() = aLargeImportTheEndCuts(Order.REFUSAL_FIRST)

    // ---- a refusal that ends nothing ----

    /**
     * Where no end has come, nothing changes, on either main: a save in the iPhone's first opening whose sending the
     * server refuses for a fault of its own, with the session left standing, is taken out of the copy held in memory and
     * told as failed; the copy's queue holds nothing, and nothing of it is sent at the next sync.
     */
    private fun aRefusalThatEndsNothing(order: Order) = inOrder(order) {
        val server = Server(FakeInstance(crypto))
        val w = firstOpeningAfterASignIn(server, main)
        val a = w.app
        server.onPush = { WireResult.Refused(500, WireError("server_fault", "x")) }
        val answer = overtaken(a, ends = false) { a.content!!.saveLogin(null, login("bank"), null) }
        assertEquals(AppPhase.UNLOCKED, a.snapshot.phase, "$order: the session stands")
        assertFalse(a.keeper.session!!.endedByServer, "$order: nothing ended it")
        assertIs<ActionResult.Failed>(answer, "$order: the save is told as failed")
        assertEquals(emptyList(), a.vault!!.queued().pending, "$order: the copy's queue holds nothing of it")
        val from = server.pushedIds.size
        assertEquals(ActionResult.Ok, a.content!!.refresh(), "$order: the next sync")
        assertEquals(emptyList(), server.pushedIds.drop(from), "$order: nothing of it is sent")
    }

    @Test fun aRefusalThatEndsNothingStillTakesTheSaveOutAndTellsItOnAMainThatRunsInPlace() = aRefusalThatEndsNothing(Order.END_FIRST)

    @Test fun aRefusalThatEndsNothingStillTakesTheSaveOutAndTellsItOnAMainThatPosts() = aRefusalThatEndsNothing(Order.REFUSAL_FIRST)
}
