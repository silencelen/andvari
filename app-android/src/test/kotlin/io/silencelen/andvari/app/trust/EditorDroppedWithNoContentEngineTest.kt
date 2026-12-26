package io.silencelen.andvari.app.trust

import io.silencelen.andvari.core.app.ActionResult
import io.silencelen.andvari.core.app.AppApi
import io.silencelen.andvari.core.app.AppPhase
import io.silencelen.andvari.core.app.AppPlatform
import io.silencelen.andvari.core.app.CodeResult
import io.silencelen.andvari.core.app.CopyKey
import io.silencelen.andvari.core.app.CreateAccountResult
import io.silencelen.andvari.core.app.EntryScreen
import io.silencelen.andvari.core.app.IntentResult
import io.silencelen.andvari.core.app.KitConfirmResult
import io.silencelen.andvari.core.app.LoginInput
import io.silencelen.andvari.core.app.NewAccountInput
import io.silencelen.andvari.core.app.ServerResult
import io.silencelen.andvari.core.app.SignUpStartResult
import io.silencelen.andvari.core.app.VaultUnlockResult
import io.silencelen.andvari.core.app.engine.AppEngine
import io.silencelen.andvari.core.app.engine.EngineAppApi
import io.silencelen.andvari.core.app.engine.VaultCacheFiles
import io.silencelen.andvari.core.client.InMemoryVaultCache
import io.silencelen.andvari.core.client.MemoryDeviceState
import io.silencelen.andvari.core.client.VaultCache
import io.silencelen.andvari.core.client.net.NoAnswerKind
import io.silencelen.andvari.core.client.net.WireClient
import io.silencelen.andvari.core.client.net.WireResult
import io.silencelen.andvari.core.client.onboard.FakeInstance
import io.silencelen.andvari.core.client.session.BearerTransport
import io.silencelen.andvari.core.crypto.KdfParams
import io.silencelen.andvari.core.crypto.createCryptoProvider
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
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlin.concurrent.thread
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

/**
 * Over the shared code's REAL implementation ([EngineAppApi] over [AppEngine]) and its own test server ([FakeInstance]),
 * driven through this app's model as the screens drive it: a server's policy forbids the copy on devices, and the copy is
 * removed while an item's editor stands over it, typed into.
 *
 * - Where the kept policy cannot be read by the time the vault would open again, the account stays open with no content,
 *   and the vault's screens drop the editor with it: the removal's notice says the editor's work was not kept.
 * - Where the vault opens again, the editor stays (its opening goes on) and opens its draft on the new content: the
 *   removal's notice never says that line, nor after a lock that follows.
 */
class EditorDroppedWithNoContentEngineTest {
    private val crypto = createCryptoProvider()
    private val strong = "correct horse Battery 9 staple"
    private val alice = "alice@example.com"

    /** The device-state key under which the shared code keeps a server's policy, followed by the server's origin. */
    private val keptPolicyKey = "ovh.policy|"

    /** Cache files in memory that answer as durable (the copy is "at rest"), as the phone's database files are. */
    private class Files : VaultCacheFiles {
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

    /**
     * [instance] with an honest item plane: the personal vault's row, the items pushed, each change taken once by its id,
     * and a policy that allows the copy until [forbid]. [down]: no answer to a sync or a push. [pushGate]: every push is
     * taken and its answer waits for it.
     */
    private class PlaneServer(private val instance: FakeInstance) : WireClient by instance {
        var down = false

        /** The network comes back with the next policy read (so the opening's own sync does not send what waits first). */
        var upAfterPolicy = false
        var forbid = false
        var pushGate: CompletableDeferred<Unit>? = null
        var rev = 1L
        val items = ArrayList<SyncItem>()
        val taken = LinkedHashSet<String>()

        private fun policy(forbids: Boolean): String = WireJson.json.encodeToString(
            ClientPolicy.serializer(),
            ClientPolicy(emptyMap(), KdfParams.DEFAULT, 300, 30, !forbids, 3600, 30, 1, 1, instance.now, SignupPolicy(SignupMode.OPEN, false, true, 0), false),
        )

        override suspend fun <T> call(route: WireRoute, pathParams: Map<String, String>, query: String?, bodyJson: String?, authenticated: Boolean, decode: (String) -> T): WireResult<T> =
            when (route) {
                WireRoute.CLIENT_POLICY -> {
                    if (upAfterPolicy) down = false
                    WireResult.Ok(decode(policy(forbid)), 200)
                }
                WireRoute.SYNC -> if (down) WireResult.NoAnswer(NoAnswerKind.TRANSPORT) else {
                    val since = query?.substringAfter("since=")?.toLongOrNull() ?: 0L
                    val pv = instance.accounts.values.lastOrNull()?.personalWrap?.vaultId
                    val vaults = pv?.let { listOf(SyncVault(it, "personal", 1, "", instance.now)) }.orEmpty()
                    val r = SyncResponse(rev, since == 0L, vaults, emptyList(), items.filter { it.rev > since }, emptyList(), emptyList(), 0, 0)
                    WireResult.Ok(decode(WireJson.json.encodeToString(SyncResponse.serializer(), r)), 200)
                }
                WireRoute.PUSH -> if (down) WireResult.NoAnswer(NoAnswerKind.TRANSPORT) else {
                    val b = WireJson.json.decodeFromString(PushRequest.serializer(), bodyJson!!)
                    val results = b.mutations.map { m ->
                        if (taken.add(m.mutationId)) {
                            rev++
                            items.removeAll { it.itemId == m.itemId }
                            val up = m.item
                            items += SyncItem(m.itemId, m.vaultId, rev, instance.now, instance.now, m.op == MutationOp.DELETE, false,
                                up?.formatVersion ?: 1, up?.attachmentIds.orEmpty(), up?.blob)
                        }
                        MutationResult(m.mutationId, MutationStatus.APPLIED, rev)
                    }
                    pushGate?.await()
                    WireResult.Ok(decode(WireJson.json.encodeToString(PushResponse.serializer(), PushResponse(rev, results))), 200)
                }
                else -> instance.call(route, pathParams, query, bodyJson, authenticated, decode)
            }
    }

    private class Phone(val state: MemoryDeviceState = MemoryDeviceState(), val secure: MemoryDeviceState = MemoryDeviceState(), val files: Files = Files())

    private val opened = ArrayList<EngineAppApi>()

    private fun app(instance: FakeInstance, server: PlaneServer, phone: Phone): EngineAppApi = EngineAppApi(
        AppEngine(
            AppPlatform.ANDROID, "Pixel", BearerTransport(mapOf(instance.origin to server)), phone.state, phone.secure, crypto, { instance.now },
            baked = null, storeBuild = false, stores = null, main = Dispatchers.Unconfined, work = Dispatchers.Unconfined,
            cacheFiles = phone.files, keepsAtRest = { true },
        ),
    ).also { opened += it }

    private fun model(api: EngineAppApi): TrustModel =
        TrustModel(api, CoroutineScope(Dispatchers.Unconfined), BuildConstants.JOIN_BASE, { 0L }).also {
            it.start()
            it.onSnapshot(api.snapshot)
        }

    private fun walk(body: suspend () -> Unit) = try {
        runBlocking { body() }
    } finally {
        opened.forEach { runCatching { it.close() } }
    }

    private inline fun <reified T : EntryScreen> AppApi.at(): T = assertIs<T>(snapshot.entry, "the bed: on ${snapshot.entry}")

    private fun <R : IntentResult> TrustModel.done(intent: suspend AppApi.() -> R): R {
        var result: R? = null
        runBlocking { run(intent) { result = it }.join() }
        onSnapshot(api.snapshot)
        return assertNotNull(result, "the bed: the intent ended without a result: ${wentWrong.value?.text}")
    }

    private fun TrustModel.step(intent: AppApi.() -> Unit) {
        act(intent)
        onSnapshot(api.snapshot)
    }

    /** A new account for [email] through the first screens, its kit typed back: the vault open. */
    private fun TrustModel.register(email: String) {
        step { entry.openOwnServer(at()) }
        assertEquals(ServerResult.DONE, done { entry.submitServerAddress(at(), "h.example") }, "the bed: the server's address")
        (api.snapshot.entry as? EntryScreen.TrustGate)?.let { gate -> assertEquals(ServerResult.DONE, done { entry.confirmTrustGate(gate) }, "the bed: trusted") }
        assertEquals(ServerResult.DONE, done { entry.createAccountHere(at()) }, "the bed: an account here")
        assertEquals(SignUpStartResult.DONE, done { entry.startSignUp(at(), email, true) }, "the bed: sign-up started")
        assertEquals(CodeResult.DONE, done { entry.verifySignUpCode(at(), "482915") }, "the bed: the code")
        assertEquals(CreateAccountResult.DONE, done { entry.createAccount(at(), NewAccountInput("", "P", strong, true)) }, "the bed: the account")
        val reveal = api.at<EntryScreen.Kit>().kit
        val doc = assertNotNull(api.kit.kitDocument(reveal), "the bed: the kit")
        step { kit.proceedToConfirm(reveal) }
        val confirm = api.at<EntryScreen.Kit>().kit
        assertEquals(KitConfirmResult.DONE, done { kit.confirmKit(confirm, confirm.groupsToType.map { doc.groups[it - 1] }) }, "the bed: the kit typed back")
        assertEquals(AppPhase.UNLOCKED, api.snapshot.phase, "the bed: the vault is open")
    }

    private fun TrustModel.unlockNow() =
        assertEquals(VaultUnlockResult.DONE, done { unlock(assertNotNull(snapshot.locked, "the bed: locked"), strong) }, "the bed: unlocked")

    private fun login(name: String) = LoginInput(name, "me", "pw-$name", listOf("https://$name.test"), "", "", false)

    /** Signed up, opened again with the copy at rest, [n] logins saved while the server was out of reach, locked. */
    private fun TrustModel.waiting(server: PlaneServer, n: Int) {
        register(alice)
        step { lock() }
        unlockNow()
        val c = assertNotNull(content.value, "the bed: the vault's content")
        assertEquals(ActionResult.Ok, runBlocking { c.syncQuietly() }, "the bed: synced")
        server.down = true
        for (i in 1..n) assertEquals(ActionResult.Ok, runBlocking { c.saveLogin(null, login("Site$i"), null) }, "the bed: saved while away")
        step { lock() }
        // Back with the policy's read at the next opening, as the forbidding answer arrives.
        server.upAfterPolicy = true
    }

    /** One phone whose copy a forbidding policy is removing, with an item's editor open over it and typed into. */
    private inner class Removing {
        val instance = FakeInstance(crypto)
        val server = PlaneServer(instance)
        val phone = Phone()
        val api = app(instance, server, phone)
        val m = model(api)
        val gate = CompletableDeferred<Unit>()
        private val watchdog: Thread
        val during: GuardedContent

        init {
            m.waiting(server, 2)
            server.forbid = true
            server.pushGate = gate
            // Never a hang: should the unlock wait for the push itself, the answer comes after a while and the bed fails.
            watchdog = thread(isDaemon = true) { runCatching { Thread.sleep(30_000); gate.complete(Unit) } }
            m.unlockNow()
            during = assertIs<GuardedContent>(m.content.value, "the bed: the vault is open")
            assertNotNull(during.states.value.removingLine, "the bed: the copy is being removed")
            assertNull(api.snapshot.policyWipe, "the bed: no removal notice before the copy is gone")
            // The editor of a new item opens (its draft first, as the screen opens it) and is typed into.
            during.openAttachmentDraft(null)
            during.editorUnsaved(true)
            assertTrue(during.editorHoldsWork, "the bed: the editor holds typing not saved")
        }

        /** The removal's notice as the removal itself published it, before the model heard that snapshot. */
        var firstNotice: List<CopyKey> = emptyList()

        /** The push's answer comes: the copy goes, and the shared code composes the account's vault again, or cannot. */
        fun answer() {
            gate.complete(Unit)
            watchdog.interrupt()
            firstNotice = noticeKeys()
            m.onSnapshot(api.snapshot)
            assertTrue(phone.files.deleted.isNotEmpty(), "the bed: the copy was removed")
            assertEquals(AppPhase.UNLOCKED, api.snapshot.phase, "the bed: the account stays open")
        }

        fun noticeKeys(): List<CopyKey> = api.snapshot.policyWipe?.lines.orEmpty().map { it.key }
    }

    @Test
    fun anEditorDroppedWithTheContentIsSaidByTheRemovalsNoticeAndOneKeptOnANewContentIsNot() = walk {
        // The kept policy cannot be read by the time the vault would open again: no content follows the removal.
        val dropped = Removing()
        dropped.phone.state.set(keptPolicyKey + dropped.instance.origin, "{damaged")
        dropped.answer()
        assertTrue(dropped.firstNotice.isNotEmpty(), "the bed: the removal published its notice before the model heard it")
        assertFalse(CopyKey.POLICY_COPY_REMOVED_NOTHING_LOST in dropped.firstNotice,
            "the removal's first notice, before the editor is let go, never says nothing was lost: ${dropped.firstNotice}")
        assertNull(dropped.api.content, "the bed: no content follows the removal (its kept policy could not be read)")
        assertNull(dropped.m.content.value, "the bed: the vault's screens have no content, so they drop the editor")
        assertNotNull(dropped.api.snapshot.policyWipe, "the bed: the removal's notice stands")
        assertTrue(CopyKey.EDITOR_NOT_KEPT in dropped.noticeKeys(),
            "the removal's notice says the dropped editor's work was not kept: ${dropped.noticeKeys()}")
        assertEquals(1, dropped.noticeKeys().count { it == CopyKey.EDITOR_NOT_KEPT }, "said once")
        dropped.m.onSnapshot(dropped.api.snapshot)
        assertEquals(1, dropped.noticeKeys().count { it == CopyKey.EDITOR_NOT_KEPT }, "and not again at a later snapshot")

        // Control: the vault is composed again, the editor's opening goes on, and the editor opens its draft on the new
        // content as the screen does. The editor was not dropped: the line is never said, nor after a lock.
        val kept = Removing()
        kept.answer()
        assertTrue(kept.firstNotice.isNotEmpty(), "the bed: the removal published its notice before the model heard it")
        assertFalse(CopyKey.POLICY_COPY_REMOVED_NOTHING_LOST in kept.firstNotice,
            "an editor's typing went with the copy: the first notice never says nothing was lost: ${kept.firstNotice}")
        val after = assertIs<GuardedContent>(kept.m.content.value, "the bed: the vault is composed again")
        assertSame(kept.during.opening, after.opening, "the bed: the editor's opening goes on over the new content")
        after.openAttachmentDraft(null)
        after.editorUnsaved(true)
        kept.m.onSnapshot(kept.api.snapshot)
        assertNotNull(kept.api.snapshot.policyWipe, "the bed: the removal's notice stands")
        assertTrue(kept.noticeKeys().isNotEmpty(), "the bed: the removal's notice has its lines")
        assertFalse(CopyKey.EDITOR_NOT_KEPT in kept.noticeKeys(), "an editor kept is not said as dropped: ${kept.noticeKeys()}")
        kept.m.step { lock() }
        assertEquals(AppPhase.LOCKED, kept.api.snapshot.phase, "the bed: locked")
        assertFalse(CopyKey.EDITOR_NOT_KEPT in kept.noticeKeys(), "nor once a lock closes it: ${kept.noticeKeys()}")
    }
}
