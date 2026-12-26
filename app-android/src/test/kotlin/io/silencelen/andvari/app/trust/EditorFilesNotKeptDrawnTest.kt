package io.silencelen.andvari.app.trust

import android.content.Context
import android.content.ContextWrapper
import android.content.res.Resources
import android.graphics.Bitmap
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Drawable
import android.os.Looper
import android.util.TypedValue
import android.view.View
import android.view.ViewGroup
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.ViewRootForTest
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getAllSemanticsNodes
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.text.TextLayoutResult
import io.silencelen.andvari.app.ComposeLiveness
import io.silencelen.andvari.app.store.ROBOLECTRIC_SDK
import io.silencelen.andvari.core.app.ActionResult
import io.silencelen.andvari.core.app.AppApi
import io.silencelen.andvari.core.app.AppPhase
import io.silencelen.andvari.core.app.AppPlatform
import io.silencelen.andvari.core.app.BlobStore
import io.silencelen.andvari.core.app.CodeResult
import io.silencelen.andvari.core.app.CreateAccountResult
import io.silencelen.andvari.core.app.EntryScreen
import io.silencelen.andvari.core.app.FillSnapshotStore
import io.silencelen.andvari.core.app.InMemoryBlobs
import io.silencelen.andvari.core.app.InMemoryFillSnapshots
import io.silencelen.andvari.core.app.IntentResult
import io.silencelen.andvari.core.app.KitConfirmResult
import io.silencelen.andvari.core.app.LoginInput
import io.silencelen.andvari.core.app.NewAccountInput
import io.silencelen.andvari.core.app.ServerResult
import io.silencelen.andvari.core.app.SignUpStartResult
import io.silencelen.andvari.core.app.VaultUnlockResult
import io.silencelen.andvari.core.app.content.ContentCopy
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
import io.silencelen.andvari.core.model.wire.WireError
import io.silencelen.andvari.core.model.wire.WireErrors
import io.silencelen.andvari.core.model.wire.WireJson
import io.silencelen.andvari.core.model.wire.WireRoute
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ActivityController
import org.robolectric.annotation.Config
import kotlin.concurrent.thread
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNotSame
import kotlin.test.assertSame
import kotlin.test.assertTrue

/**
 * An item editor drawn by the vault's section over the shared code's REAL implementation ([EngineAppApi] over [AppEngine])
 * and a test server with an item plane, holding a file added in it, while a close takes the content under it and the
 * app keeps the editor on the content composed next: the server's policy that forbids a copy on devices (its removal of
 * the copy), and the server's answer that this build must be updated (the vault read-only while it stands).
 *
 * The files added there went with the closed content. The editor says so right above its files, in its own ink (not the
 * error color: nothing the person did failed), heard once as it appears. Its first Save is held once: that answer
 * stands above Save, in the same ink, and the line above the files goes; the two are never drawn together. The next Save
 * saves. Under the update the server requires, Save is off, so only the line above the files is reachable.
 *
 * The bed: the window is tall enough for the whole editor, and the page is laid out before each read, as the phone lays
 * it out before it draws. This window draws no frame, so a part composed after the page's first layout (the editor's
 * files, opened just after the editor; Save's answer) is otherwise never placed, and a part below a short window is
 * clipped out of view: either has no box on the page, and its top reads 0.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [ROBOLECTRIC_SDK], qualifiers = "w360dp-h3000dp")
class EditorFilesNotKeptDrawnTest {
    /**
     * The module's unit tests carry no compiled resources: a lookup a control makes answers an empty text here, and a
     * drawing a one-dot picture.
     */
    private class LibraryWordsStandIn(base: Context) : ContextWrapper(base) {
        @Suppress("DEPRECATION")
        private val words = object : Resources(base.resources.assets, base.resources.displayMetrics, base.resources.configuration) {
            override fun getText(id: Int): CharSequence = try { super.getText(id) } catch (_: NotFoundException) { "" }
            override fun getString(id: Int): String = getText(id).toString()
            override fun getValue(id: Int, outValue: TypedValue, resolveRefs: Boolean) {
                try { super.getValue(id, outValue, resolveRefs) } catch (_: NotFoundException) {
                    outValue.type = TypedValue.TYPE_STRING
                    outValue.string = "res/drawable/stand_in.png"
                }
            }
            override fun getDrawable(id: Int, theme: Theme?): Drawable =
                try { super.getDrawable(id, theme) } catch (_: NotFoundException) { BitmapDrawable(this, Bitmap.createBitmap(1, 1, Bitmap.Config.ARGB_8888)) }
        }

        override fun getResources(): Resources = words
    }

    /** Cache files in memory that answer as durable (the copy is "at rest"), as the phone's database files are. */
    private class CacheFiles : VaultCacheFiles {
        val caches = HashMap<String, VaultCache>()
        override fun open(fileName: String, userId: String): VaultCache =
            caches.getOrPut(fileName) { object : VaultCache by InMemoryVaultCache() { override val durable: Boolean get() = true } }

        override fun delete(fileName: String): Boolean = caches.remove(fileName) != null
    }

    /** The content's kept records, in memory by name, as the phone's files are. */
    private class Records : KeptStorage {
        val records = HashMap<String, InMemoryFillSnapshots>()
        val blobs = HashMap<String, InMemoryBlobs>()
        override fun record(name: String): FillSnapshotStore = records.getOrPut(name) { InMemoryFillSnapshots() }
        override fun blobs(name: String): BlobStore = blobs.getOrPut(name) { InMemoryBlobs() }
    }

    /**
     * [instance] with an honest item plane: the personal vault's row, each change pushed kept, and a policy that allows
     * files and allows the copy until [forbid]. [down]: no answer to a sync or a push. [upAfterPolicy]: the network comes
     * back with the next policy read. [pushGate]: every push is taken and its answer waits for it. [updateRequired]: a
     * sync or a push is answered that this build must be updated.
     */
    private class PlaneServer(private val instance: FakeInstance) : WireClient {
        override val origin: String get() = instance.origin
        var down = false
        var upAfterPolicy = false
        var forbid = false
        var updateRequired = false
        var pushGate: CompletableDeferred<Unit>? = null
        var rev = 1L
        val items = ArrayList<SyncItem>()

        /** The item of each change taken, in order. */
        val pushed = ArrayList<String>()

        private fun policy(forbids: Boolean): String = WireJson.json.encodeToString(
            ClientPolicy.serializer(),
            ClientPolicy(emptyMap(), KdfParams.DEFAULT, 300, 30, !forbids, 3600, 30, 1024L * 1024, 10L * 1024 * 1024, instance.now, SignupPolicy(SignupMode.OPEN, false, true, 0), false),
        )

        override suspend fun <T> call(route: WireRoute, pathParams: Map<String, String>, query: String?, bodyJson: String?, authenticated: Boolean, decode: (String) -> T): WireResult<T> =
            callAsSent(route, pathParams, query, bodyJson, null, authenticated, decode)

        override suspend fun <T> callProved(route: WireRoute, pathParams: Map<String, String>, query: String?, bodyJson: String?, proof: String, authenticated: Boolean, decode: (String) -> T): WireResult<T> =
            callAsSent(route, pathParams, query, bodyJson, proof, authenticated, decode)

        override suspend fun <T> callBytes(route: WireRoute, pathParams: Map<String, String>, query: String?, body: ByteArray, authenticated: Boolean, decode: (String) -> T): WireResult<T> =
            WireResult.NoAnswer(NoAnswerKind.TRANSPORT)

        override suspend fun fetchBytes(route: WireRoute, pathParams: Map<String, String>, query: String?, authenticated: Boolean): WireResult<ByteArray> =
            WireResult.NoAnswer(NoAnswerKind.TRANSPORT)

        private suspend fun <T> callAsSent(route: WireRoute, pathParams: Map<String, String>, query: String?, bodyJson: String?, proof: String?, authenticated: Boolean, decode: (String) -> T): WireResult<T> =
            when (route) {
                WireRoute.CLIENT_POLICY -> {
                    if (upAfterPolicy) down = false
                    WireResult.Ok(decode(policy(forbid)), 200)
                }
                WireRoute.SYNC -> if (updateRequired) WireResult.Refused(426, WireError(WireErrors.UPGRADE_REQUIRED, "m"))
                else if (down) WireResult.NoAnswer(NoAnswerKind.TRANSPORT) else {
                    val since = query?.substringAfter("since=")?.toLongOrNull() ?: 0L
                    val pv = instance.accounts.values.lastOrNull()?.personalWrap?.vaultId
                    val vaults = pv?.let { listOf(SyncVault(it, "personal", 1, "", instance.now)) }.orEmpty()
                    val r = SyncResponse(rev, since == 0L, vaults, emptyList(), items.filter { it.rev > since }, emptyList(), emptyList(), 0, 0)
                    WireResult.Ok(decode(WireJson.json.encodeToString(SyncResponse.serializer(), r)), 200)
                }
                WireRoute.PUSH -> if (updateRequired) WireResult.Refused(426, WireError(WireErrors.UPGRADE_REQUIRED, "m"))
                else if (down) WireResult.NoAnswer(NoAnswerKind.TRANSPORT) else {
                    val b = WireJson.json.decodeFromString(PushRequest.serializer(), bodyJson!!)
                    val results = b.mutations.map { m ->
                        rev++
                        pushed += m.itemId
                        items.removeAll { it.itemId == m.itemId }
                        val up = m.item
                        items += SyncItem(m.itemId, m.vaultId, rev, instance.now, instance.now, m.op == MutationOp.DELETE, false,
                            up?.formatVersion ?: 1, up?.attachmentIds.orEmpty(), up?.blob)
                        MutationResult(m.mutationId, MutationStatus.APPLIED, rev)
                    }
                    pushGate?.await()
                    WireResult.Ok(decode(WireJson.json.encodeToString(PushResponse.serializer(), PushResponse(rev, results))), 200)
                }
                else -> instance.passOn(route, pathParams, query, bodyJson, proof, authenticated, decode)
            }
    }

    private val crypto = createCryptoProvider()
    private val strong = "correct horse Battery 9 staple"
    private val alice = "alice@example.com"
    private val bank = LoginInput("Bank", "me", "pw-bank", listOf("https://bank.test"), "", "", false)

    /** The line above the files, and the held Save's answer, as the shared code words them. */
    private val filesLine = ContentCopy.editorFilesNotKept()
    private val heldLine = ContentCopy.editorFilesNotKeptSaveHeld()
    private val saveWord = UiText.ph(Placeholder.ITEM_SAVE).shown()
    private val filesWord = UiText.ph(Placeholder.ATTACHMENTS).shown()
    private val addWord = UiText.ph(Placeholder.ATTACHMENT_ADD).shown()

    private val engines = ArrayList<EngineAppApi>()
    private val windows = mutableListOf<ActivityController<ComponentActivity>>()

    @Before
    fun rearm() = ComposeLiveness.rearm()

    /** Each window is closed and each engine shut before the test ends. */
    @After
    fun closeEverything() {
        windows.forEach { it.pause().stop().destroy() }
        idle()
        engines.forEach { runCatching { it.close() } }
    }

    private fun idle() = shadowOf(Looper.getMainLooper()).idle()

    /** Turns the main thread until [what] holds, at most ten seconds. */
    private fun until(what: () -> Boolean): Boolean {
        val end = System.nanoTime() + 10_000_000_000L
        while (System.nanoTime() < end) {
            idle()
            if (what()) return true
            Thread.sleep(10)
        }
        idle()
        return what()
    }

    private inner class World {
        val instance = FakeInstance(crypto)
        val server = PlaneServer(instance)
        val api = EngineAppApi(
            AppEngine(
                AppPlatform.ANDROID, "Pixel", BearerTransport(mapOf(instance.origin to server)), MemoryDeviceState(), MemoryDeviceState(), crypto, { instance.now },
                baked = null, storeBuild = false, stores = null, main = Dispatchers.Unconfined, work = Dispatchers.Unconfined,
                cacheFiles = CacheFiles(), keepsAtRest = { true }, contentStores = ContentStores(crypto, Records()),
            ),
        ).also { engines += it }
        val m = TrustModel(api, CoroutineScope(Dispatchers.Unconfined), BuildConstants.JOIN_BASE, { 0L }).also {
            it.start()
            it.onSnapshot(api.snapshot)
        }
        lateinit var activity: ComponentActivity

        /** The theme's colors as the screen draws them, read once it is composed. */
        var tones: ColorScheme? = null

        inline fun <reified T : EntryScreen> at(): T = assertIs<T>(api.snapshot.entry, "the bed: on ${api.snapshot.entry}")

        fun <R : IntentResult> done(intent: suspend AppApi.() -> R): R {
            var result: R? = null
            runBlocking { m.run(intent) { result = it }.join() }
            m.onSnapshot(api.snapshot)
            return assertNotNull(result, "the bed: the intent ended without a result: ${m.wentWrong.value?.text}")
        }

        fun step(intent: AppApi.() -> Unit) {
            m.act(intent)
            m.onSnapshot(api.snapshot)
        }

        val content: VaultContent get() = assertNotNull(api.content, "the bed: the vault is open")

        /** A new account through the first screens, its kit typed back, then locked and opened again: the vault is open. */
        fun register() {
            step { entry.openOwnServer(at()) }
            assertEquals(ServerResult.DONE, done { entry.submitServerAddress(at(), "h.example") }, "the bed: the server's address")
            (api.snapshot.entry as? EntryScreen.TrustGate)?.let { gate -> assertEquals(ServerResult.DONE, done { entry.confirmTrustGate(gate) }, "the bed: trusted") }
            assertEquals(ServerResult.DONE, done { entry.createAccountHere(at()) }, "the bed: an account here")
            assertEquals(SignUpStartResult.DONE, done { entry.startSignUp(at(), alice, true) }, "the bed: sign-up starts")
            assertEquals(CodeResult.DONE, done { entry.verifySignUpCode(at(), "482915") }, "the bed: the code")
            assertEquals(CreateAccountResult.DONE, done { entry.createAccount(at(), NewAccountInput("", "P", strong, true)) }, "the bed: the account")
            val reveal = at<EntryScreen.Kit>().kit
            val doc = assertNotNull(api.kit.kitDocument(reveal), "the bed: the kit")
            step { kit.proceedToConfirm(reveal) }
            val confirm = at<EntryScreen.Kit>().kit
            assertEquals(KitConfirmResult.DONE, done { kit.confirmKit(confirm, confirm.groupsToType.map { doc.groups[it - 1] }) }, "the bed: the kit confirmed")
            assertEquals(AppPhase.UNLOCKED, api.snapshot.phase, "the bed: the vault is open")
            lockNow()
            unlockNow()
        }

        fun lockNow() {
            step { lock() }
            assertEquals(AppPhase.LOCKED, api.snapshot.phase, "the bed: locked")
        }

        fun unlockNow() = assertEquals(VaultUnlockResult.DONE, done { unlock(assertNotNull(snapshot.locked, "the bed: locked"), strong) }, "the bed: unlocked")

        /** The content the screens draw now. */
        fun guarded(): GuardedContent = assertIs<GuardedContent>(m.content.value, "the bed: the vault is open")

        fun bankIn(c: VaultContent): String = assertNotNull(c.state.items.firstOrNull { it.name == "Bank" }, "the bed: Bank is listed").itemId

        /** Bank's editor, as the vault's section draws it once its Edit was pressed. */
        fun drawEditor(itemId: String) {
            val drawn = Robolectric.buildActivity(ComponentActivity::class.java).setup()
            windows += drawn
            activity = drawn.get()
            activity.setContent {
                CompositionLocalProvider(LocalContext provides LibraryWordsStandIn(activity)) {
                    MaterialTheme {
                        tones = MaterialTheme.colorScheme
                        CompositionLocalProvider(LocalFirstVaultView provides FirstVaultView(open = itemId, editKind = "login", editItem = itemId)) {
                            VaultItemsSection(m, header = {}, go = {})
                        }
                    }
                }
            }
            idle()
            assertTrue(saveWord in texts(), "the bed: Bank's editor is drawn: ${texts()}")
        }

        /** A file added in the open editor, as Add hands a picked file to the content, then drawn among its files. */
        fun addFile() {
            assertEquals(ActionResult.Ok, runBlocking { guarded().addAttachment("new.txt", "third".encodeToByteArray()) }, "the bed: a file is added in the editor")
            assertTrue(until { texts().any { it.startsWith("new.txt") } }, "the bed: the added file is drawn among the editor's files: ${texts()}")
        }

        private fun rootOf(v: View): ViewRootForTest? {
            if (v is ViewRootForTest) return v
            if (v is ViewGroup) for (i in 0 until v.childCount) rootOf(v.getChildAt(i))?.let { return it }
            return null
        }

        /** Every node on the page, unmerged, once the page is laid out as the phone lays it out before it draws. */
        @OptIn(androidx.compose.ui.ExperimentalComposeUiApi::class)
        fun nodes(): List<SemanticsNode> {
            idle()
            val root = assertNotNull(rootOf(activity.window.decorView), "the bed: the page is drawn")
            root.measureAndLayoutForTest()
            idle()
            root.measureAndLayoutForTest()
            return root.semanticsOwner.getAllSemanticsNodes(mergingEnabled = false)
        }

        fun texts(): List<String> = nodes().flatMap { it.config.getOrNull(SemanticsProperties.Text).orEmpty() }.map { it.text }

        fun count(text: String): Int = texts().count { it == text }

        /** The node that draws [text]. */
        fun drawing(text: String): SemanticsNode =
            assertNotNull(nodes().firstOrNull { n -> n.config.getOrNull(SemanticsProperties.Text).orEmpty().any { it.text == text } }, "$text is drawn: ${texts()}")

        /**
         * Where the top of [text] is drawn on the page: a larger number is lower down. A node that is not placed, or is
         * clipped out of view, has no box on the page (its top reads 0), so it is refused here, never compared.
         */
        fun topOf(text: String): Float {
            val n = drawing(text)
            val box = n.boundsInRoot
            assertTrue(n.layoutInfo.isPlaced && box.width > 0f && box.height > 0f, "the bed: $text is laid out in view on the page: $box")
            return box.top
        }

        /** The color the text [text] is drawn in, as its layout holds it. */
        fun colourOf(text: String): Color {
            val laid = ArrayList<TextLayoutResult>()
            assertNotNull(drawing(text).config.getOrNull(SemanticsActions.GetTextLayoutResult)?.action, "$text is laid out").invoke(laid)
            return laid.first().layoutInput.style.color
        }

        /** How a screen reader is told of [text] as it appears. */
        fun regionOf(text: String): LiveRegionMode? = drawing(text).config.getOrNull(SemanticsProperties.LiveRegion)

        /** Presses what draws [text], as a tap on it does (its nearest node that takes a tap); false when none does. */
        fun press(text: String): Boolean {
            var n: SemanticsNode? = nodes().firstOrNull { node -> node.config.getOrNull(SemanticsProperties.Text).orEmpty().any { it.text == text } }
            while (n != null) {
                val click = n.config.getOrNull(SemanticsActions.OnClick)
                if (click != null) return (click.action?.invoke() ?: false).also { idle() }
                n = n.parent
            }
            return false
        }

        /** The theme's plain ink, checked apart from its error color. */
        fun ink(): Color {
            val t = assertNotNull(tones, "the bed: the theme is read")
            assertNotEquals(t.error, t.onSurface, "the bed: the theme's plain ink is not its error color")
            return t.onSurface
        }
    }

    /**
     * Bank saved while the server was out of reach, then the vault opened again as the server's policy now forbids a copy:
     * the removal's own run sends Bank and its answer waits, so the vault is open while the copy is being removed. Bank's
     * editor is drawn there and a file is added in it; then the answer comes, the copy goes, and the shared code composes
     * the vault again under the same opening: the editor stays, bound to the content that follows, which is synced.
     */
    private fun World.editorKeptAcrossTheRemoval(): String {
        register()
        assertEquals(ActionResult.Ok, runBlocking { content.syncQuietly() }, "the bed: synced")
        server.down = true
        assertEquals(ActionResult.Ok, runBlocking { content.saveLogin(null, bank, null) }, "the bed: Bank is saved on this device")
        lockNow()
        server.upAfterPolicy = true
        server.forbid = true
        val gate = CompletableDeferred<Unit>()
        server.pushGate = gate
        // Never a hang: should the opening wait for the run itself, the answer comes after a while and the bed fails.
        val watchdog = thread(isDaemon = true) { runCatching { Thread.sleep(30_000); gate.complete(Unit) } }
        unlockNow()
        val during = guarded()
        assertNotNull(during.states.value.removingLine, "the bed: the copy is being removed")
        val id = bankIn(during)
        drawEditor(id)
        addFile()

        gate.complete(Unit)
        watchdog.interrupt()
        m.onSnapshot(api.snapshot)
        val after = guarded()
        assertNotSame(during.inner, after.inner, "the bed: the shared code composed the vault again")
        assertSame(during.opening, after.opening, "the bed: the same opening: the editor stays")
        idle()
        runBlocking { after.syncQuietly() }
        assertTrue(until { after.state.items.any { it.itemId == id } }, "the bed: Bank is in the content that followed")
        assertTrue(saveWord in texts(), "the bed: the editor is still drawn: ${texts()}")
        assertFalse(texts().any { it.startsWith("new.txt") }, "the bed: the added file went with the closed content")
        return id
    }

    @Test
    fun afterThePolicysRemovalTheLineStandsAboveTheFilesInPlainInkAndNotAboveSave() {
        val w = World()
        w.editorKeptAcrossTheRemoval()

        assertEquals(1, w.count(filesLine), "the line that the added files were not kept is drawn once: ${w.texts()}")
        assertTrue(w.topOf(filesWord) < w.topOf(filesLine), "it stands among the editor's files, under their heading")
        assertTrue(w.topOf(filesLine) < w.topOf(addWord), "right above the files, not in Save's answer place under them")
        assertTrue(w.topOf(filesLine) < w.topOf(saveWord), "above Save")
        assertEquals(w.ink(), w.colourOf(filesLine), "in plain ink, not the error color")
        assertEquals(LiveRegionMode.Polite, w.regionOf(filesLine), "heard once, politely, as it appears")
        assertEquals(0, w.count(heldLine), "Save's held answer is not drawn before Save is pressed: ${w.texts()}")

        // The control: in this same editor the held answer can be drawn, once Save is pressed.
        assertTrue(w.press(saveWord), "the bed: Save takes a press")
        assertTrue(until { w.count(heldLine) == 1 }, "the control: the held answer is drawn after Save: ${w.texts()}")
    }

    @Test
    fun theFirstSaveIsHeldWithItsLineAboveSaveInPlainInkTheLineAboveTheFilesGoesAndTheNextSaveSaves() {
        val w = World()
        val id = w.editorKeptAcrossTheRemoval()
        val sentBefore = w.server.pushed.count { it == id }

        assertTrue(w.press(saveWord), "the bed: Save takes a press")
        assertTrue(until { w.count(heldLine) == 1 }, "the first Save is held, its answer drawn once: ${w.texts()}")
        assertEquals(sentBefore, w.server.pushed.count { it == id }, "the held Save sent nothing")
        assertTrue(w.topOf(addWord) < w.topOf(heldLine), "the answer stands under the editor's files")
        assertTrue(w.topOf(heldLine) < w.topOf(saveWord), "right above Save")
        assertEquals(w.ink(), w.colourOf(heldLine), "in plain ink, not the error color: the Save was held, nothing failed")
        assertEquals(LiveRegionMode.Polite, w.regionOf(heldLine), "heard once, politely, as it appears")
        // One line in one place: the screen drew the files' part (its heading and Add), and the line is not above them.
        assertTrue(w.count(filesWord) == 1 && w.count(addWord) == 1, "the control: the editor's files are drawn: ${w.texts()}")
        assertEquals(0, w.count(filesLine), "the line above the files is gone while Save's answer says it: ${w.texts()}")

        assertTrue(w.press(saveWord), "the bed: Save takes a second press")
        assertTrue(until { w.server.pushed.count { it == id } > sentBefore }, "the second Save saves Bank: sent ${w.server.pushed}, drawn ${w.texts()}")
        assertTrue(until { w.count(heldLine) == 0 }, "no third hold: the held answer is gone after the save: ${w.texts()}")
        assertEquals(0, w.count(filesLine), "and the line above the files does not come back: ${w.texts()}")
    }

    /**
     * Save held, then a new file added, then a second close (the server now requires an update) while the held answer
     * still stands: the shared code says again that the added files were not kept, and the screen still says it in one
     * place only, above Save.
     */
    @Test
    fun aSecondCloseWhileTheHeldAnswerStandsLeavesTheLineAboveSaveOnly() {
        val w = World()
        w.editorKeptAcrossTheRemoval()
        assertTrue(w.press(saveWord), "the bed: Save takes a press")
        assertTrue(until { w.count(heldLine) == 1 }, "the bed: the first Save is held: ${w.texts()}")
        val after = w.guarded()
        w.addFile()

        // The server now answers that this build must be updated: the vault is composed again under the same opening.
        w.server.updateRequired = true
        // The sync's own end does not matter here: the content it ran on may be closed under it.
        runCatching { runBlocking { after.syncQuietly() } }
        assertTrue(until { w.api.content != null && w.api.content !== after.inner }, "the bed: the shared code composed the vault again")
        w.m.onSnapshot(w.api.snapshot)
        val stopped = w.guarded()
        assertSame(after.opening, stopped.opening, "the bed: the same opening: the editor stays")
        idle()
        assertTrue(saveWord in w.texts(), "the bed: the editor is still drawn: ${w.texts()}")
        assertFalse(w.texts().any { it.startsWith("new.txt") }, "the bed: the file added after the hold went with the closed content")

        // The control: the shared code says again, on the content that followed, that the added files were not kept.
        val view = assertNotNull(stopped.states.value.attachmentDraft, "the control: the editor's files on the content that followed")
        assertTrue(view.filesNotKept, "the control: the files not kept are said again on the content that followed")

        assertEquals(1, w.count(heldLine), "the held answer still stands: ${w.texts()}")
        assertTrue(w.topOf(addWord) < w.topOf(heldLine) && w.topOf(heldLine) < w.topOf(saveWord), "above Save, under the files")
        assertEquals(w.ink(), w.colourOf(heldLine), "in plain ink, not the error color")
        assertEquals(0, w.count(filesLine), "the line above the files is not drawn beside it: one line in one place: ${w.texts()}")
    }

    @Test
    fun whileTheServerRequiresAnUpdateTheLineStandsAboveTheFilesOfTheKeptEditor() {
        val w = World()
        w.register()
        assertEquals(ActionResult.Ok, runBlocking { w.content.saveLogin(null, bank, null) }, "the bed: Bank is saved")
        w.m.onSnapshot(w.api.snapshot)
        val before = w.guarded()
        val id = w.bankIn(before)
        w.drawEditor(id)
        w.addFile()

        // The server now answers that this build must be updated: the vault is composed again, read-only, and stays open.
        w.server.updateRequired = true
        // The sync's own end does not matter here: the content it ran on may be closed under it.
        runCatching { runBlocking { before.syncQuietly() } }
        assertTrue(until { w.api.content != null && w.api.content !== before.inner }, "the bed: the shared code composed the vault again")
        w.m.onSnapshot(w.api.snapshot)
        val stopped = w.guarded()
        assertSame(before.opening, stopped.opening, "the bed: the same opening: the editor stays")
        assertEquals(AppPhase.UNLOCKED, w.api.snapshot.phase, "the bed: the account stays open")
        idle()
        assertFalse(canSave(stopped.states.value), "the bed: Save is off while the update is required")
        assertTrue(saveWord in w.texts(), "the bed: the editor is still drawn: ${w.texts()}")
        assertFalse(w.texts().any { it.startsWith("new.txt") }, "the bed: the added file went with the closed content")

        assertEquals(1, w.count(filesLine), "the line that the added files were not kept is drawn once: ${w.texts()}")
        assertTrue(w.topOf(filesWord) < w.topOf(filesLine), "it stands among the editor's files, under their heading")
        assertTrue(w.topOf(filesLine) < w.topOf(addWord), "right above the files")
        assertEquals(w.ink(), w.colourOf(filesLine), "in plain ink, not the error color")
        assertEquals(LiveRegionMode.Polite, w.regionOf(filesLine), "heard once, politely, as it appears")
    }
}
