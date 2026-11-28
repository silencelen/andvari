package io.silencelen.andvari.app.trust

import io.silencelen.andvari.core.app.AccountPrompt
import io.silencelen.andvari.core.app.ActionResult
import io.silencelen.andvari.core.app.AppApi
import io.silencelen.andvari.core.app.AppPhase
import io.silencelen.andvari.core.app.AppPlatform
import io.silencelen.andvari.core.app.BlobStore
import io.silencelen.andvari.core.app.CodeResult
import io.silencelen.andvari.core.app.CopyKey
import io.silencelen.andvari.core.app.CreateAccountResult
import io.silencelen.andvari.core.app.EntryScreen
import io.silencelen.andvari.core.app.FillSnapshotStore
import io.silencelen.andvari.core.app.InMemoryBlobs
import io.silencelen.andvari.core.app.InMemoryFillSnapshots
import io.silencelen.andvari.core.app.IntentResult
import io.silencelen.andvari.core.app.KitConfirmResult
import io.silencelen.andvari.core.app.LinkCreateResult
import io.silencelen.andvari.core.app.LoginInput
import io.silencelen.andvari.core.app.NewAccountInput
import io.silencelen.andvari.core.app.PlainResult
import io.silencelen.andvari.core.app.RecoveryChangeResult
import io.silencelen.andvari.core.app.ServerResult
import io.silencelen.andvari.core.app.SignUpStartResult
import io.silencelen.andvari.core.app.VaultUnlockResult
import io.silencelen.andvari.core.app.Trouble
import io.silencelen.andvari.core.app.content.ContentStores
import io.silencelen.andvari.core.app.content.KeptStorage
import io.silencelen.andvari.core.app.content.VaultContent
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
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Over the shared code's REAL implementation ([EngineAppApi] over [AppEngine]) and its own test server ([FakeInstance]),
 * with this app's model over that: on a copy kept at rest and stopped at a jump of the server's change counter, what the
 * person asks of the server through the model, as the screen asks it, shows the stopped copy's own line
 * ([CopyKey.RESTORED_NOT_ASKED]) and reaches the server not at all; and the Cancel under the alert of a request for the
 * operator's help, which a stopped copy still sends, sends the cancelling and the list's read and nothing else.
 */
class StoppedCopyAsksSayTheirOwnLineEngineTest {
    private val crypto = createCryptoProvider()
    private val strong = "correct horse Battery 9 staple"
    private val alice = "alice@example.com"
    private val jump = 1_000_000_000L
    private val markKey = "restore.stopped"

    private class CacheFiles : VaultCacheFiles {
        val caches = HashMap<String, VaultCache>()
        override fun open(fileName: String, userId: String): VaultCache =
            caches.getOrPut(fileName) { object : VaultCache by InMemoryVaultCache() { override val durable: Boolean get() = true } }

        override fun delete(fileName: String): Boolean {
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

    /** [instance] with an honest item plane answering every pull at [rev] and serving [lastJumpRev] once set; [seen] is every route that reached it. */
    private class PlaneServer(private val instance: FakeInstance) : WireClient by instance {
        var rev = 1L
        var lastJumpRev: Long? = null
        val items = ArrayList<SyncItem>()
        val override = HashMap<WireRoute, WireResult<String>>()
        val seen = ArrayList<WireRoute>()

        private fun policy(): String = WireJson.json.encodeToString(
            ClientPolicy.serializer(),
            ClientPolicy(emptyMap(), KdfParams.DEFAULT, 300, 30, true, 3600, 30, 1, 1, instance.now, SignupPolicy(SignupMode.OPEN, false, true, 0), false),
        )

        override suspend fun <T> call(route: WireRoute, pathParams: Map<String, String>, query: String?, bodyJson: String?, authenticated: Boolean, decode: (String) -> T): WireResult<T> {
            seen += route
            override[route]?.let { r ->
                return when (r) {
                    is WireResult.Ok -> WireResult.Ok(decode(r.value), 200)
                    is WireResult.Refused -> r
                    is WireResult.NoAnswer -> r
                }
            }
            return when (route) {
                WireRoute.CLIENT_POLICY -> WireResult.Ok(decode(policy()), 200)
                WireRoute.SYNC -> {
                    val since = query?.substringAfter("since=")?.toLongOrNull() ?: 0L
                    val pv = instance.accounts.values.lastOrNull()?.personalWrap?.vaultId
                    val vaults = pv?.let { listOf(SyncVault(it, "personal", 1, "", instance.now)) }.orEmpty()
                    val r = SyncResponse(rev, since == 0L, vaults, emptyList(), items.filter { it.rev > since }, emptyList(), emptyList(), 0, 0, lastJumpRev = lastJumpRev)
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
    }

    private val opened = ArrayList<EngineAppApi>()

    private inner class Phone {
        val instance = FakeInstance(crypto)
        val server = PlaneServer(instance)
        val files = CacheFiles()
        val records = Records()
        val queue = AndroidSaveQueue(File(java.nio.file.Files.createTempDirectory("andvari-stopped-asks").toFile(), "save-queue"))
        val api = EngineAppApi(
            AppEngine(
                AppPlatform.ANDROID, "Pixel", BearerTransport(mapOf(instance.origin to server)), MemoryDeviceState(), MemoryDeviceState(), crypto, { instance.now },
                baked = null, storeBuild = false, stores = null, main = Dispatchers.Unconfined, work = Dispatchers.Unconfined,
                cacheFiles = files, keepsAtRest = { true }, contentStores = ContentStores(crypto, records, queue),
            ),
        ).also { opened += it }
        val m = TrustModel(api, CoroutineScope(Dispatchers.Unconfined), BuildConstants.JOIN_BASE, { 0L }).also {
            it.start()
            it.onSnapshot(api.snapshot)
        }

        inline fun <reified T : EntryScreen> at(): T = assertIs<T>(api.snapshot.entry, "on ${api.snapshot.entry}")

        fun <R : IntentResult> done(intent: suspend AppApi.() -> R): R {
            var result: R? = null
            runBlocking { m.run(intent) { result = it }.join() }
            m.onSnapshot(api.snapshot)
            return assertNotNull(result, "the intent ended without a result: ${m.wentWrong.value?.text}")
        }

        fun step(intent: AppApi.() -> Unit) {
            m.act(intent)
            m.onSnapshot(api.snapshot)
        }

        val content: VaultContent get() = assertNotNull(api.content)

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

        fun lockNow() {
            step { lock() }
            assertEquals(AppPhase.LOCKED, api.snapshot.phase)
        }

        fun unlockNow() = assertEquals(VaultUnlockResult.DONE, done { unlock(assertNotNull(snapshot.locked), strong) })

        /** Signed up and opened again so that the copy is kept at rest, with "Bank" saved and synced. */
        fun copyAtRest() {
            register()
            lockNow()
            unlockNow()
            assertEquals(ActionResult.Ok, runBlocking { content.saveLogin(null, LoginInput("Bank", "me", "pw-bank", listOf("https://bank.test"), "", "", false), null) })
            assertEquals(ActionResult.Ok, runBlocking { content.syncQuietly() })
        }

        /** The open copy at rest meets the server's last jump at its next pull and stops. */
        fun stopsNow() {
            server.rev += jump
            server.lastJumpRev = server.rev
            runBlocking { content.syncQuietly() }
            m.onSnapshot(api.snapshot)
            val account = assertNotNull(api.snapshot.account)
            assertEquals(listOf(CopyKey.RESTORED_STOPPED, CopyKey.RESTORED_KEEP_SAVES, CopyKey.RESTORED_ASK_OPERATOR), account.restoredStop.map { it.key })
            assertNotNull(files.caches.values.singleOrNull()?.clientState(markKey), "the copy carries the mark")
        }

        /** The line the model shows for the ask just made, where the screen shows it. */
        fun said(): String? = m.saidOn(api.snapshot)?.text?.shown()
    }

    private fun walk(body: () -> Unit) = try {
        body()
    } finally {
        opened.forEach { runCatching { it.close() } }
    }

    private val stoppedLine = UiText.of(CopyKey.RESTORED_NOT_ASKED).shown()

    /** The ask [act] as the phone's model runs it on a stopped copy: its line is the stopped copy's own, and the server got nothing. */
    private fun assertRefusedAsStopped(p: Phone, what: String, act: () -> Unit) {
        p.copyAtRest()
        p.stopsNow()
        p.server.seen.clear()
        act()
        assertEquals(stoppedLine, p.said(), "$what: the line shown")
        assertEquals(emptyList(), p.server.seen, "$what: the server received nothing")
    }

    @Test
    fun makingAConnectLinkOnAStoppedCopyShowsTheStoppedCopysLineAndSendsNothing() = walk {
        val p = Phone()
        assertRefusedAsStopped(p, "a connect link") {
            var r: IntentResult? = null
            p.m.linkAct(TrustModel.LinkAct.MakeConnectLink(emptyList(), 30)) { r = it }
            p.m.onSnapshot(p.api.snapshot)
            assertEquals(LinkCreateResult.SERVER_STOPPED, r)
        }
    }

    @Test
    fun makingAnInvitationOnAStoppedCopyShowsTheStoppedCopysLineAndSendsNothing() = walk {
        val p = Phone()
        assertRefusedAsStopped(p, "an invitation") {
            var r: IntentResult? = null
            p.m.linkAct(TrustModel.LinkAct.MakeInvitation(30)) { r = it }
            p.m.onSnapshot(p.api.snapshot)
            assertEquals(LinkCreateResult.SERVER_STOPPED, r)
        }
    }

    @Test
    fun makingANewKitOnAStoppedCopyShowsTheStoppedCopysLineAndSendsNothing() = walk {
        val p = Phone()
        assertRefusedAsStopped(p, "a new kit") {
            assertEquals(RecoveryChangeResult.SERVER_STOPPED, p.done { recovery.makeKit(strong) })
        }
    }

    private val requestListed = { now: Long ->
        """[{"requestId":"AAAAAAAAAAAAAAAAAAAAAA","state":"holding","createdAt":${now - 2_000},"verifiedAt":${now - 1_000},"holdEndsAt":${now - 1_000 + 7L * 86_400_000L},"platform":"ios"}]"""
    }

    private fun src(name: String): String =
        listOf(File("src/main/kotlin/io/silencelen/andvari/app/trust"), File("app-android/src/main/kotlin/io/silencelen/andvari/app/trust"))
            .first { it.isDirectory }.resolve(name).readText()

    /**
     * On a stopped copy with a request for the operator's help standing, the alert draws the line that the Cancel still
     * goes and keeps its Cancel; the Cancel, run as the screen runs it, sends the cancelling and the list's read, and
     * nothing else.
     */
    @Test
    fun theAlertsCancelOnAStoppedCopyGoesAndSendsOnlyTheCancellingAndTheListsRead() = walk {
        val p = Phone()
        p.server.override[WireRoute.ACCOUNT_RECOVERY_REQUESTS] = WireResult.Ok(requestListed(p.instance.now), 200)
        p.copyAtRest()
        p.stopsNow()
        p.lockNow()
        p.unlockNow()
        val alert = assertNotNull(p.api.snapshot.account?.prompts?.filterIsInstance<AccountPrompt.RecoveryRequest>()?.singleOrNull(), "the alert stands over the stopped copy")
        assertEquals(CopyKey.RECOVERY_REQUEST_CANCEL_OVER_STOP, alert.stoppedLine)
        assertEquals(
            listOf(UiText.of(CopyKey.RECOVERY_REQUEST_ALERT).shown(), UiText.of(CopyKey.RECOVERY_REQUEST_CANCEL_OVER_STOP).shown()),
            alertLines(alert).map { it.shown() },
            "the alert's line, then the line that the Cancel still goes",
        )
        val view = src("RecoverySettingsScreens.kt").substringAfter("fun RecoveryRequestAlert(").substringBefore("\n}\n")
        assertTrue("if (p.stoppedLine != null) Say(lines[1])" in view, "the line is drawn")
        assertTrue("Second(UiText.of(CopyKey.CANCEL), enabled = !s.busy) { model.run({ recovery.cancelRecoveryRequest(r) }) }" in view, "the Cancel is kept")
        p.server.seen.clear()
        val r = p.done { recovery.cancelRecoveryRequest(alert.requests.single()) }
        assertEquals(listOf(WireRoute.RECOVERY_REQUEST_VETO, WireRoute.ACCOUNT_RECOVERY_REQUESTS), p.server.seen.toList(), "the cancelling and the list's read, and nothing else")
        assertTrue(r.trouble != Trouble.SERVER_STOPPED, "the Cancel is not refused: $r")
        assertNull(p.said().takeIf { it == stoppedLine }, "the stopped copy's refusal is not said")
    }
}
