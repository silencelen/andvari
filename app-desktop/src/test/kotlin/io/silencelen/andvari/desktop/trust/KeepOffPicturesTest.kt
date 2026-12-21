package io.silencelen.andvari.desktop.trust

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.InternalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asComposeCanvas
import androidx.compose.ui.platform.PlatformContext
import androidx.compose.ui.platform.WindowInfo
import androidx.compose.ui.scene.CanvasLayersComposeScene
import androidx.compose.ui.scene.ComposeSceneContext
import androidx.compose.ui.semantics.SemanticsOwner
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getAllSemanticsNodes
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import io.silencelen.andvari.core.app.ActionResult
import io.silencelen.andvari.core.app.AppPhase
import io.silencelen.andvari.core.app.CodeResult
import io.silencelen.andvari.core.app.CreateAccountResult
import io.silencelen.andvari.core.app.DesktopAppApi
import io.silencelen.andvari.core.app.EntryScreen
import io.silencelen.andvari.core.app.KitConfirmResult
import io.silencelen.andvari.core.app.LoginInput
import io.silencelen.andvari.core.app.NewAccountInput
import io.silencelen.andvari.core.app.ServerResult
import io.silencelen.andvari.core.app.SignUpStartResult
import io.silencelen.andvari.core.app.VaultUnlockResult
import io.silencelen.andvari.core.app.content.ContentStores
import io.silencelen.andvari.core.app.engine.AppEngine
import io.silencelen.andvari.core.app.engine.EngineDesktopAppApi
import io.silencelen.andvari.core.app.engine.SqliteVaultCacheFiles
import io.silencelen.andvari.core.app.engine.VaultCacheFiles
import io.silencelen.andvari.core.client.JsonDeviceState
import io.silencelen.andvari.core.client.VaultCache
import io.silencelen.andvari.core.client.net.WireClient
import io.silencelen.andvari.core.client.net.WireResult
import io.silencelen.andvari.core.client.net.passOn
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
import io.silencelen.andvari.desktop.AndvariDesktopTheme
import io.silencelen.andvari.desktop.ThemeMode
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.jetbrains.skia.EncodedImageFormat
import org.jetbrains.skia.Surface as SkiaSurface
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Pictures of the ask before "Keep me signed in" goes off over unsent work this computer cannot read, at 1100 x 800, the
 * vault open, over the real engine and this computer's real files (built as [KeepOffDeletesNoUnreadWorkTest] builds them):
 * - a stopped copy and the work: the stopped copy's line, the work line, the backup button, then the count line; light
 *   and dark;
 * - the work only: its line alone; light.
 * Written to `app-desktop/build/desktop-screens/keep-off/<theme>-<name>.png` as the other picture tests write theirs, and
 * the same bytes to `app-desktop/build/test-results/desktop-screens/keep-off/`, the folder a run on another machine
 * brings back. Nothing here compares images.
 */
class KeepOffPicturesTest {
    private companion object {
        const val EMAIL = "alice@example.com"
        const val RESTORED_STOP = "restore.stopped"
        const val WIDTH = 1100
        const val HEIGHT = 800
    }

    private val outDir = File(System.getProperty("andvari.screens.dir") ?: "build/desktop-screens", "keep-off")
    private val backDir = File("build/test-results/desktop-screens", "keep-off")
    private val crypto = createCryptoProvider()
    private val strong = "correct horse Battery 9 staple"
    private val backup = UiText.ph(Placeholder.EXPORT_BACKUP).shown()

    /** The model's item server, as [KeepOffDeletesNoUnreadWorkTest] has it. */
    private class ItemServer(private val instance: FakeInstance) : WireClient {
        override val origin: String get() = instance.origin
        var rev = 1L
        val items = ArrayList<SyncItem>()

        private fun policy(): String = WireJson.json.encodeToString(
            ClientPolicy.serializer(),
            ClientPolicy(emptyMap(), KdfParams.DEFAULT, 300, 30, true, 3600, 30, 1_000_000, 1_000_000, instance.now, SignupPolicy(SignupMode.OPEN, false, true, 0), false),
        )

        override suspend fun <T> call(route: WireRoute, pathParams: Map<String, String>, query: String?, bodyJson: String?, authenticated: Boolean, decode: (String) -> T): WireResult<T> =
            callAsSent(route, pathParams, query, bodyJson, null, authenticated, decode)

        override suspend fun <T> callProved(route: WireRoute, pathParams: Map<String, String>, query: String?, bodyJson: String?, proof: String, authenticated: Boolean, decode: (String) -> T): WireResult<T> =
            callAsSent(route, pathParams, query, bodyJson, proof, authenticated, decode)

        private suspend fun <T> callAsSent(route: WireRoute, pathParams: Map<String, String>, query: String?, bodyJson: String?, proof: String?, authenticated: Boolean, decode: (String) -> T): WireResult<T> =
            when (route) {
                WireRoute.CLIENT_POLICY -> WireResult.Ok(decode(policy()), 200)
                WireRoute.SYNC -> {
                    val since = query?.substringAfter("since=")?.toLongOrNull() ?: 0L
                    val pv = instance.accounts.values.lastOrNull()?.personalWrap?.vaultId
                    val vaults = pv?.let { listOf(SyncVault(it, "personal", 1, "", instance.now)) }.orEmpty()
                    val r = SyncResponse(rev, since == 0L, vaults, emptyList(), items.filter { it.rev > since }, emptyList(), emptyList(), 0, 0, lastJumpRev = null)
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
                else -> instance.passOn(route, pathParams, query, bodyJson, proof, authenticated, decode)
            }
    }

    private class Recording(private val inner: VaultCacheFiles) : VaultCacheFiles by inner {
        var last: Pair<String, String>? = null
        override fun open(fileName: String, userId: String): VaultCache {
            last = fileName to userId
            return inner.open(fileName, userId)
        }
    }

    private class World(val dir: File, val instance: FakeInstance, val server: ItemServer)

    private class Run(val dir: File, val home: DesktopHome, val api: EngineDesktopAppApi, val m: TrustModel, val files: Recording)

    private fun world(name: String): World {
        val instance = FakeInstance(crypto)
        return World(java.nio.file.Files.createTempDirectory("andvari-keepoff-pictures-$name").toFile(), instance, ItemServer(instance))
    }

    /** One start of the app over the world's folder, as [KeepOffDeletesNoUnreadWorkTest] builds it. */
    private fun start(w: World): Run {
        val home = DesktopHome(w.dir, NoKeyStore, log = {}, keyStorePause = {})
        val files = Recording(home.cacheFiles)
        val api = EngineDesktopAppApi(
            AppEngine(
                platform = TrustSeam.desktopPlatform(), deviceName = "test", transport = BearerTransport(mapOf(w.instance.origin to w.server)),
                state = JsonDeviceState(home.stateFile()), secure = JsonDeviceState(home.secureFile), requestStore = JsonDeviceState(home.requestFile),
                crypto = crypto, clock = { w.instance.now }, baked = null, storeBuild = false, stores = null,
                main = Dispatchers.Unconfined, work = Dispatchers.Unconfined,
                cacheFiles = files, contentStores = home.content.stores, keepsAtRest = home::keepsAtRest,
            ),
        )
        home.consentWithdrawn = api::atRestConsentChanged
        val m = TrustModel(api, CoroutineScope(Dispatchers.Unconfined), { 0L }, HomeSignInKeeping(home), faultLog = {})
        m.start()
        m.onSnapshot(api.snapshot)
        return Run(w.dir, home, api, m, files)
    }

    private inline fun <reified T : EntryScreen> DesktopAppApi.at(): T = assertIs<T>(snapshot.entry, "on ${snapshot.entry}")

    private suspend fun signUp(a: DesktopAppApi) {
        a.entry.openOwnServer(a.at())
        assertEquals(ServerResult.DONE, a.entry.submitServerAddress(a.at(), "h.example"))
        assertEquals(ServerResult.DONE, a.entry.confirmTrustGate(a.at()))
        assertEquals(ServerResult.DONE, a.entry.createAccountHere(a.at()))
        assertEquals(SignUpStartResult.DONE, a.entry.startSignUp(a.at(), EMAIL, true))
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

    private suspend fun Run.unlock() {
        assertEquals(VaultUnlockResult.DONE, api.unlock(assertNotNull(api.snapshot.locked, "the lock screen is up"), strong))
        m.onSnapshot(api.snapshot)
    }

    private fun Run.lock() {
        api.lock()
        m.onSnapshot(api.snapshot)
        assertEquals(AppPhase.LOCKED, api.snapshot.phase)
    }

    /** The copy's stop mark, written into the copy at rest as a jump of the server's counter leaves it. */
    private fun Run.writeMark() {
        val (name, user) = assertNotNull(files.last)
        val cache = SqliteVaultCacheFiles(home.cacheDir.absolutePath) { true }.open(name, user)
        try {
            val cursor = cache.cursor()
            cache.setClientState(RESTORED_STOP, "$cursor ${cursor + 1_000_000_000L}")
        } finally {
            cache.close()
        }
    }

    /** Signed up, the switch on for this account, a copy at rest, stopped or not. */
    private suspend fun Run.copyAtRest(stopped: Boolean = false) {
        signUp(api)
        m.onSnapshot(api.snapshot)
        m.setKeepSignIn(true)
        m.answerNoKeyStore(true)
        assertTrue(m.keepSignIn.value)
        lock()
        unlock()
        assertTrue(home.vaultFileOnDisk(), "the copy is at rest")
        val c = assertNotNull(api.content)
        assertEquals(ActionResult.Ok, c.saveLogin(null, login("Bank"), null))
        assertEquals(ActionResult.Ok, c.syncQuietly())
        lock()
        if (stopped) writeMark()
        unlock()
        assertEquals(if (stopped) 3 else 0, assertNotNull(api.snapshot.account).restoredStop.size, "the copy is stopped: $stopped")
    }

    private fun Run.key(): String = assertNotNull(files.last).first.removePrefix("vault-").removeSuffix(".db")

    /** The open account's record [suffix], written through this computer's store, then a folder in place of its file. */
    private fun Run.unreadable(suffix: String): File {
        val name = "kept-${key()}$suffix"
        home.content.storage.record(name).write(byteArrayOf(1, 2, 3))
        val f = assertNotNull(dir.walkTopDown().firstOrNull { it.name == name && it.isFile }, "bed: the record's file is on disk")
        assertTrue(f.delete())
        assertTrue(f.mkdir())
        return f
    }

    private suspend fun Run.switchOff() {
        m.setKeepSignIn(false)?.join()
        m.onSnapshot(api.snapshot)
    }

    /**
     * Draws [content] at 1100 x 800 in each of [modes], in a focused window whose dialogs are layers of the same scene, as
     * the other picture tests do. A picture is written only once every word in [must] is a drawn text.
     */
    @OptIn(InternalComposeUiApi::class)
    private fun drawAt(name: String, modes: List<ThemeMode>, must: List<String>, content: @Composable () -> Unit) {
        outDir.mkdirs()
        backDir.mkdirs()
        for (mode in modes) {
            val owners = LinkedHashSet<SemanticsOwner>()
            val platform = object : PlatformContext by PlatformContext.Empty {
                override val windowInfo: WindowInfo = object : WindowInfo {
                    override val isWindowFocused: Boolean = true

                    @ExperimentalComposeUiApi
                    override val containerSize: IntSize = IntSize(WIDTH, HEIGHT)
                }

                override val semanticsOwnerListener: PlatformContext.SemanticsOwnerListener = object : PlatformContext.SemanticsOwnerListener {
                    override fun onSemanticsOwnerAppended(semanticsOwner: SemanticsOwner) {
                        owners += semanticsOwner
                    }

                    override fun onSemanticsOwnerRemoved(semanticsOwner: SemanticsOwner) {
                        owners -= semanticsOwner
                    }

                    override fun onSemanticsChange(semanticsOwner: SemanticsOwner) {}

                    override fun onLayoutChange(semanticsOwner: SemanticsOwner, semanticsNodeId: Int) {}
                }
            }
            val scene = CanvasLayersComposeScene(
                Density(1f), LayoutDirection.Ltr, IntSize(WIDTH, HEIGHT), Dispatchers.Unconfined,
                object : ComposeSceneContext {
                    override val platformContext: PlatformContext = platform
                },
                {},
            )
            try {
                scene.setContent { AndvariDesktopTheme(mode) { Surface { Column(Modifier.fillMaxSize()) { content() } } } }
                val surface = SkiaSurface.makeRasterN32Premul(WIDTH, HEIGHT)
                var t = 0L
                repeat(4) {
                    t += 50_000_000L
                    surface.canvas.clear(0)
                    scene.render(surface.canvas.asComposeCanvas(), t)
                }
                surface.canvas.clear(0)
                scene.render(surface.canvas.asComposeCanvas(), t + 50_000_000L)
                val png = assertNotNull(surface.makeImageSnapshot().encodeToData(EncodedImageFormat.PNG)).bytes
                val nodes = owners.toList().flatMap { it.getAllSemanticsNodes(mergingEnabled = false) }
                val texts = nodes.flatMap { it.config.getOrNull(SemanticsProperties.Text).orEmpty() }.map { it.text }
                for (word in must) assertTrue(word in texts, "$name (${mode.storeValue}): \"$word\" is drawn: $texts")
                File(outDir, "${mode.storeValue}-$name.png").writeBytes(png)
                File(backDir, "${mode.storeValue}-$name.png").writeBytes(png)
            } finally {
                scene.close()
            }
        }
    }

    private fun app(m: TrustModel): @Composable () -> Unit = { TrustApp(m, null, "log") }

    @Test
    fun theAskOverUnreadWorkIsDrawnWithAStoppedCopyAndAlone() = runBlocking<Unit> {
        val both = start(world("stopped-and-work"))
        both.copyAtRest(stopped = true)
        // A change made after the stop, so that the stopped copy has something to count.
        assertNotNull(both.api.content).saveLogin(null, login("Mail"), null)
        both.m.onSnapshot(both.api.snapshot)
        both.unreadable(ContentStores.KEPT_SAVES)
        both.switchOff()
        val ask = assertNotNull(both.m.keepOffAsked.value, "a stopped copy and unread work: the switch-off asks")
        val work = assertNotNull(ask.workLine, "the unread work has its own paragraph after the stopped copy's line")
        drawAt(
            "stopped-and-work-open",
            listOf(ThemeMode.Light, ThemeMode.Dark),
            listOfNotNull(UiText.of(ask.line).shown(), UiText.of(work).shown(), backup, ask.countLine?.let { UiText.of(it).shown() }),
            app(both.m),
        )

        val alone = start(world("work-only"))
        alone.copyAtRest()
        alone.unreadable(ContentStores.KEPT_SAVES)
        alone.switchOff()
        val only = assertNotNull(alone.m.keepOffAsked.value, "unread work alone: the switch-off asks")
        assertNull(only.workLine, "the work only: its line is the ask's line")
        drawAt("work-only-open", listOf(ThemeMode.Light), listOf(UiText.of(only.line).shown()), app(alone.m))

        assertNotNull(ask.countLine, "the stopped copy's ask ends with its count line")
    }
}
