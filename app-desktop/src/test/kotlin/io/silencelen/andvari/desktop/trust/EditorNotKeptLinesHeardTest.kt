package io.silencelen.andvari.desktop.trust

import androidx.compose.foundation.layout.Column
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.InternalComposeUiApi
import androidx.compose.ui.graphics.asComposeCanvas
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.platform.PlatformContext
import androidx.compose.ui.platform.WindowInfo
import androidx.compose.ui.scene.CanvasLayersComposeScene
import androidx.compose.ui.scene.ComposeSceneContext
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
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
import io.silencelen.andvari.core.app.content.ContentCopy
import io.silencelen.andvari.core.app.content.VaultContent
import io.silencelen.andvari.core.app.engine.AppEngine
import io.silencelen.andvari.core.app.engine.EngineDesktopAppApi
import io.silencelen.andvari.core.client.JsonDeviceState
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
import io.silencelen.andvari.core.model.wire.WireJson
import io.silencelen.andvari.core.model.wire.WireRoute
import java.util.concurrent.ConcurrentLinkedQueue
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.jetbrains.skia.Surface as SkiaSurface
import java.awt.event.KeyEvent as AwtKeyEvent
import kotlin.coroutines.CoroutineContext
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNotSame
import kotlin.test.assertSame
import kotlin.test.assertTrue

/**
 * The item editor's two lines about files that were not kept, and the keyboard focus they take on the desktop: Compose
 * for desktop hands no live region to the platform, so each of these lines takes the keyboard's focus once, as it
 * comes, which the toolkit reports to assistive technology. The editor is kept on screen while the server's policy
 * removes this computer's copy of the vault, over the shared code's REAL engine and the shared code's test server, as
 * in [EditorFilesNotKeptDrawnTest], in a window that has the focus. The line above the files takes the focus as it
 * comes, once, only while the editor itself holds it: from the editor's own Cancel, in a wide window too, but never
 * from a field of the editor that holds it, nor from the search box beside the editor. Where nothing holds the focus,
 * it does not take it. If it holds the focus when a wide window is made too narrow for two panes, it takes the focus
 * again where the editor is drawn again, once. The first Save's held line takes the focus as it comes, right above
 * Save: from Save, from the search box, or where nothing held it, but never from a field of the editor that holds it. A
 * redraw does not take it again.
 */
class EditorNotKeptLinesHeardTest {
    private val crypto = createCryptoProvider()
    private val strong = "correct horse Battery 9 staple"
    private val typedName = "Typed during the removal"
    private val addedFile = "added-here.txt"
    private val filesNotKept = ContentCopy.editorFilesNotKept()
    private val saveHeld = ContentCopy.editorFilesNotKeptSaveHeld()
    private val save = UiText.ph(Placeholder.ITEM_SAVE).shown()
    private val cancel = UiText.ph(Placeholder.EDITOR_CANCEL).shown()

    /**
     * The test server with an honest item plane (the personal vault's row, each change taken once by its id) and a policy
     * that allows the copy until [forbid], as [EditorFilesNotKeptDrawnTest]'s: files of up to 1,000,000 bytes. [down]: no
     * answer to a sync or a push; [upAfterPolicy]: the network comes back with the first policy read; [pushGate]: each
     * push waits for it after the server took the change.
     */
    private class ItemServer(private val instance: FakeInstance) : WireClient {
        override val origin: String get() = instance.origin
        var down = false
        var upAfterPolicy = false
        var forbid = false
        var pushGate: CompletableDeferred<Unit>? = null
        var rev = 1L
        val items = ArrayList<SyncItem>()
        val taken = LinkedHashSet<String>()
        val pushed = ArrayList<String>()

        private fun policy(forbids: Boolean): String = WireJson.json.encodeToString(
            ClientPolicy.serializer(),
            ClientPolicy(emptyMap(), KdfParams.DEFAULT, 300, 30, !forbids, 3600, 30, 1_000_000, 1_000_000, instance.now, SignupPolicy(SignupMode.OPEN, false, true, 0), false),
        )

        override suspend fun <T> call(route: WireRoute, pathParams: Map<String, String>, query: String?, bodyJson: String?, authenticated: Boolean, decode: (String) -> T): WireResult<T> =
            callAsSent(route, pathParams, query, bodyJson, null, authenticated, decode)

        override suspend fun <T> callProved(route: WireRoute, pathParams: Map<String, String>, query: String?, bodyJson: String?, proof: String, authenticated: Boolean, decode: (String) -> T): WireResult<T> =
            callAsSent(route, pathParams, query, bodyJson, proof, authenticated, decode)

        private suspend fun <T> callAsSent(route: WireRoute, pathParams: Map<String, String>, query: String?, bodyJson: String?, proof: String?, authenticated: Boolean, decode: (String) -> T): WireResult<T> =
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
                    pushed += b.mutations.map { it.mutationId }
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
                else -> instance.passOn(route, pathParams, query, bodyJson, proof, authenticated, decode)
            }
    }

    private inline fun <reified T : EntryScreen> DesktopAppApi.at(): T = assertIs<T>(snapshot.entry, "the bed: on ${snapshot.entry}")

    private suspend fun signUp(a: DesktopAppApi) {
        a.entry.openOwnServer(a.at())
        assertEquals(ServerResult.DONE, a.entry.submitServerAddress(a.at(), "h.example"), "the bed: the address")
        assertEquals(ServerResult.DONE, a.entry.confirmTrustGate(a.at()), "the bed: the trust gate")
        assertEquals(ServerResult.DONE, a.entry.createAccountHere(a.at()), "the bed: a new account here")
        assertEquals(SignUpStartResult.DONE, a.entry.startSignUp(a.at(), "alice@example.com", true), "the bed: sign-up starts")
        assertEquals(CodeResult.DONE, a.entry.verifySignUpCode(a.at(), "482915"), "the bed: the code")
        assertEquals(CreateAccountResult.DONE, a.entry.createAccount(a.at(), NewAccountInput("", "Alice", strong, true)), "the bed: the account")
        val kit = a.at<EntryScreen.Kit>()
        val doc = assertNotNull(a.kit.kitDocument(kit.kit), "the bed: the kit")
        a.kit.proceedToConfirm(kit.kit)
        val confirm = a.at<EntryScreen.Kit>().kit
        assertEquals(KitConfirmResult.DONE, a.kit.confirmKit(confirm, confirm.groupsToType.map { doc.groups[it - 1] }), "the bed: the kit confirmed")
        assertEquals(AppPhase.UNLOCKED, a.snapshot.phase, "the bed: the vault is open")
    }

    private fun login(name: String) = LoginInput(name, "me", "pw-$name", listOf("https://$name.test"), "", "", false)

    /** One line of text the window draws: where it starts, and its words. */
    private data class Line(val top: Float, val text: String)

    /** The window's own focus, as the platform reports it: this window has it throughout. */
    private class WindowFocus : WindowInfo {
        override val isWindowFocused: Boolean get() = true
    }

    /**
     * Runs the scene's work on the test's own thread alone, as [EditorFilesNotKeptDrawnTest]'s: what the test's thread
     * starts goes on at once; what another thread hands over waits until the next frame, when the test's thread runs it.
     */
    private class TestThreadLater(private val testThread: Thread) : CoroutineDispatcher() {
        private val queued = ConcurrentLinkedQueue<Runnable>()
        val waiting: Boolean get() = queued.isNotEmpty()

        override fun isDispatchNeeded(context: CoroutineContext): Boolean = Thread.currentThread() !== testThread

        override fun dispatch(context: CoroutineContext, block: Runnable) {
            queued.add(block)
        }

        fun run() {
            repeat(10_000) { (queued.poll() ?: return).run() }
        }
    }

    /**
     * The vault's items section, as a window that has the focus draws it, with the editor's draft recorded and the focus
     * walk kept in [log]: the words of each control or line, each time it takes the keyboard's focus. A [wide] window
     * draws it in the signed-in frame, as the vault page does, [WIDE_WIDTH] wide: the list, with its search box, beside
     * the editor.
     */
    @OptIn(InternalComposeUiApi::class)
    private class Window(m: TrustModel, wide: Boolean = false) {
        val drafts = ArrayList<EditorDraft>()
        val log = ArrayList<String>()
        private val owners = LinkedHashSet<SemanticsOwner>()
        private val later = TestThreadLater(Thread.currentThread())
        private val width = if (wide) WIDE_WIDTH else NARROW_WIDTH
        private val surface = SkiaSurface.makeRasterN32Premul(width, 4000)
        private var t = 0L
        private val scene = CanvasLayersComposeScene(
            Density(1f), LayoutDirection.Ltr, IntSize(width, 4000), later,
            object : ComposeSceneContext {
                override val platformContext: PlatformContext = object : PlatformContext by PlatformContext.Empty {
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
            },
            {},
        )

        init {
            scene.setContent {
                CompositionLocalProvider(
                    LocalEditorShown provides { drafts += it }, LocalFault provides m.fault,
                    LocalFocusLog provides log, LocalWindowInfo provides WindowFocus(),
                ) {
                    MaterialTheme {
                        Surface { if (wide) SignedInFrame(vault = true) { VaultItemsSection(m) } else Column { VaultItemsSection(m) } }
                    }
                }
            }
            frames()
        }

        fun frames() = repeat(4) {
            later.run()
            t += 50_000_000L
            surface.canvas.clear(0)
            scene.render(surface.canvas.asComposeCanvas(), t)
        }

        private fun nodes(): List<SemanticsNode> = owners.toList().flatMap { it.getAllSemanticsNodes(mergingEnabled = false) }

        private fun textOf(n: SemanticsNode): String? =
            (n.config.getOrNull(SemanticsProperties.Text).orEmpty() + listOfNotNull(n.config.getOrNull(SemanticsProperties.EditableText)))
                .joinToString(" ") { it.text }.takeIf { it.isNotBlank() }

        /** Every line drawn now, top to bottom. */
        fun lines(): List<Line> = nodes().filter { it.boundsInRoot.let { b -> b.width > 0f && b.height > 0f } }
            .sortedBy { it.boundsInRoot.top }
            .mapNotNull { n -> textOf(n)?.let { Line(n.boundsInRoot.top, it) } }

        fun texts(): List<String> = lines().map { it.text }

        /** Draws frames until [ready] holds of the texts on show, or fails with [what] and what was drawn. */
        fun settle(what: String, ready: (List<String>) -> Boolean) =
            Settle.screen(what, ::frames, ::texts, { scene.hasInvalidations() || later.waiting }, ready)

        private fun click(start: SemanticsNode?): Boolean {
            var n: SemanticsNode? = start
            while (n != null) {
                val click = n.config.getOrNull(SemanticsActions.OnClick)
                if (click != null) return click.action?.invoke() ?: false
                n = n.parent
            }
            return false
        }

        /** Presses the last control that draws [text], as a click on it does. */
        fun press(text: String): Boolean {
            frames()
            return click(nodes().lastOrNull { textOf(it) == text })
        }

        /** Presses the control a screen reader names [name], as a click on it does. */
        fun pressNamed(name: String): Boolean {
            frames()
            return click(nodes().firstOrNull { name in it.config.getOrNull(SemanticsProperties.ContentDescription).orEmpty() })
        }

        /** The one drawing of the line with [words]. */
        fun line(words: String): SemanticsNode {
            val found = nodes().filter { n -> n.config.getOrNull(SemanticsProperties.Text).orEmpty().joinToString(" ") { it.text } == words }
            assertEquals(1, found.size, "the line is drawn once: ${texts()}")
            return found.single()
        }

        /** Whether the line with [words] holds the keyboard's focus. */
        fun lineFocused(words: String): Boolean = line(words).config.getOrNull(SemanticsProperties.Focused) == true

        /** Whether the keyboard's focus can stop on the line with [words], as on a line heard by taking it. */
        fun lineTakesFocus(words: String): Boolean = line(words).config.getOrNull(SemanticsProperties.Focused) != null

        /** The control that draws [text] (the last one), where the keyboard's focus stops on it. */
        fun control(text: String): SemanticsNode {
            var n: SemanticsNode? = nodes().lastOrNull { textOf(it) == text }
            while (n != null && n.config.getOrNull(SemanticsActions.RequestFocus) == null) n = n.parent
            return assertNotNull(n, "the bed: a control draws $text: ${texts()}")
        }

        fun focused(n: SemanticsNode): Boolean = n.config.getOrNull(SemanticsProperties.Focused) == true

        /** Whether anything drawn holds the keyboard's focus. */
        fun anyFocused(): Boolean = nodes().any { focused(it) }

        /** The editor's text field that holds [value]: the field itself, which takes the keys. */
        fun field(value: String): SemanticsNode {
            val found = nodes().filter { n ->
                n.config.getOrNull(SemanticsActions.SetText) != null && n.config.getOrNull(SemanticsProperties.EditableText)?.text == value
            }
            assertEquals(1, found.size, "the bed: one field holds \"$value\"")
            return found.single()
        }

        /** The editor's password field: the highest of its fields that hide what is typed (the one-time code's is lower). */
        fun passwordField(): SemanticsNode = assertNotNull(
            nodes().filter { it.config.getOrNull(SemanticsProperties.Password) != null && it.config.getOrNull(SemanticsActions.SetText) != null }
                .minByOrNull { it.boundsInRoot.top },
            "the bed: the editor's password field: ${texts()}",
        )

        /** The person moves the keyboard's focus onto [n], as a click into a field or onto a control does. */
        fun focusOn(n: SemanticsNode) {
            val take = assertNotNull(n.config.getOrNull(SemanticsActions.RequestFocus)?.action, "the bed: the focus can stop there")
            assertTrue(take(), "the bed: the focus moves there")
            frames()
        }

        /** The person presses Tab once. */
        fun tab() {
            scene.sendKeyEvent(KeyEvent(Key.Tab, KeyEventType.KeyDown))
            scene.sendKeyEvent(KeyEvent(Key.Tab, KeyEventType.KeyUp))
            frames()
        }

        private val source = javax.swing.JPanel()

        /**
         * The person types one lower-case letter, as the window hands its key to the scene (as
         * [WrongPasswordLineHandsTheKeyBackTest] does): pressed, typed, then let go, each with its AWT event beside it.
         */
        fun type(c: Char) {
            val vk = AwtKeyEvent.getExtendedKeyCodeForChar(c.code)
            fun send(id: Int, type: KeyEventType, code: Int) {
                val awt = AwtKeyEvent(source, id, System.currentTimeMillis(), 0, code, c)
                scene.sendKeyEvent(KeyEvent(key = Key(vk), type = type, codePoint = c.code, nativeEvent = awt))
            }
            send(AwtKeyEvent.KEY_PRESSED, KeyEventType.KeyDown, vk)
            send(AwtKeyEvent.KEY_TYPED, KeyEventType.Unknown, AwtKeyEvent.VK_UNDEFINED)
            send(AwtKeyEvent.KEY_RELEASED, KeyEventType.KeyUp, vk)
            frames()
        }

        /** The list's search box, in the list pane beside the editor (a wide window): the one text field there. */
        fun searchBox(): SemanticsNode {
            val pane = assertNotNull(nodes().firstOrNull { it.config.getOrNull(SemanticsProperties.TestTag) == LIST_PANE_TAG }, "the bed: the list pane: ${texts()}")
            val found = nodes().filter { n -> n.config.getOrNull(SemanticsActions.SetText) != null && pane.boundsInRoot.contains(n.boundsInRoot.center) }
            assertEquals(1, found.size, "the bed: one text field in the list pane")
            return found.single()
        }

        /** What the search box holds. */
        fun searched(): String? = searchBox().config.getOrNull(SemanticsProperties.EditableText)?.text

        /** Whether the list pane is drawn: a window two panes wide, with the list beside what is open. */
        fun listPaneDrawn(): Boolean = nodes().any { it.config.getOrNull(SemanticsProperties.TestTag) == LIST_PANE_TAG }

        /** The person makes the window [newWidth] wide, as dragging its edge does. */
        fun resize(newWidth: Int) {
            scene.size = IntSize(newWidth, 4000)
            frames()
        }

        fun close() = scene.close()
    }

    /** What the bed hands each test: the window, the model's content after the removal, and the server. */
    private class Bed(val w: Window, val after: VaultContent, val server: ItemServer, val faults: List<String>)

    /**
     * As [EditorFilesNotKeptDrawnTest]'s bed: the copy is at rest and the server forbids it from the next opening, with
     * two changes waiting, so the removal first tries once to send them and that try waits. Meanwhile a new login's editor
     * is opened, a name is typed and a file is added; then [beforeTheRemoval] runs (the person may move into a field).
     * Then the try is answered: the shared code removes the copy, a new content opens, and the desktop keeps the same
     * editor on screen over it, without the added file.
     */
    private fun withBed(beforeTheRemoval: (Window) -> Unit = {}, wide: Boolean = false, body: suspend (Bed) -> Unit) = runBlocking<Unit> {
        val instance = FakeInstance(crypto)
        val server = ItemServer(instance)
        val dir = java.nio.file.Files.createTempDirectory("andvari-files-not-kept-heard").toFile()
        val home = DesktopHome(dir, NoKeyStore, log = {}, keyStorePause = {})
        val api = EngineDesktopAppApi(
            AppEngine(
                platform = TrustSeam.desktopPlatform(), deviceName = "test", transport = BearerTransport(mapOf(instance.origin to server)),
                state = JsonDeviceState(home.stateFile()), secure = JsonDeviceState(home.secureFile), requestStore = JsonDeviceState(home.requestFile),
                crypto = crypto, clock = { instance.now }, baked = null, storeBuild = false, stores = null,
                main = Dispatchers.Unconfined, work = Dispatchers.Unconfined,
                cacheFiles = home.cacheFiles, contentStores = home.content.stores, keepsAtRest = home::keepsAtRest,
            ),
        )
        home.consentWithdrawn = api::atRestConsentChanged
        val faults = ArrayList<String>()
        val m = TrustModel(api, CoroutineScope(Dispatchers.Unconfined), { 0L }, HomeSignInKeeping(home), faultLog = { faults += it })
        var w: Window? = null
        try {
            m.start()
            m.onSnapshot(api.snapshot)
            signUp(api)
            m.onSnapshot(api.snapshot)
            m.setKeepSignIn(true)
            m.answerNoKeyStore(true)
            api.lock()
            m.onSnapshot(api.snapshot)
            assertEquals(VaultUnlockResult.DONE, api.unlock(assertNotNull(api.snapshot.locked), strong), "the bed: opened again")
            m.onSnapshot(api.snapshot)
            assertTrue(home.vaultFileOnDisk(), "the bed: the copy is at rest")
            val first = assertNotNull(api.content, "the bed: the vault is open")
            assertEquals(ActionResult.Ok, first.syncQuietly(), "the bed: synced")
            server.down = true
            for (i in 1..2) assertEquals(ActionResult.Ok, first.saveLogin(null, login("Site$i"), null), "the bed: a change waits")
            api.lock()
            m.onSnapshot(api.snapshot)

            server.forbid = true
            server.upAfterPolicy = true
            val gate = CompletableDeferred<Unit>()
            server.pushGate = gate
            assertEquals(VaultUnlockResult.DONE, api.unlock(assertNotNull(api.snapshot.locked), strong), "the bed: opened under the forbidding policy")
            m.onSnapshot(api.snapshot)
            assertEquals(2, server.pushed.size, "the bed: the one try is under way")
            assertTrue(api.snapshot.policyWipeOwed, "the bed: the removal is owed")
            val during = assertNotNull(m.content.value, "the bed: the content during the removal")

            val win = Window(m, wide).also { w = it }
            val newLogin = itemEditorTitle(null, "login").shown()
            assertTrue(win.pressNamed(UiText.ph(Placeholder.ITEM_NEW_MENU_SPOKEN).shown()), "the bed: the new item menu takes the press: ${win.texts()}")
            win.settle("the bed: the new item menu") { newLogin in it }
            assertTrue(win.press(newLogin), "the bed: the new login entry takes the press")
            win.settle("the bed: the new login's editor") { save in it }
            val draft = win.drafts.last()
            draft.name = typedName
            win.frames()
            assertEquals(ActionResult.Ok, during.addAttachment(addedFile, byteArrayOf(4, 5, 6)), "the bed: a file is added in the editor")
            win.settle("the bed: the editor lists the added file") { t -> t.any { addedFile in it } }
            beforeTheRemoval(win)

            gate.complete(Unit)
            m.onSnapshot(api.snapshot)
            assertFalse(home.vaultFileOnDisk(), "the bed: the copy was removed")
            val after = assertNotNull(m.content.value, "the bed: the vault goes on from the server")
            assertNotSame(during, after, "the bed: a new content")
            win.settle("the bed: the editor over the new content, without the added file") { t -> save in t && t.none { addedFile in it } }
            assertSame(draft, win.drafts.last(), "the bed: the same editor, the same draft")
            assertEquals(typedName, draft.name, "the bed: what was typed is kept")
            body(Bed(win, after, server, faults))
        } finally {
            w?.close()
            api.close()
            dir.deleteRecursively()
        }
    }

    /** The line drawn right above the last Save, or null when none is. */
    private fun List<Line>.aboveSave(): Line? = indexOfLast { it.text == save }.takeIf { it > 0 }?.let { this[it - 1] }

    @Test
    fun theFilesLineTakesTheFocusOnceAsItComes_notAgainOnARedraw_andTabGoesOnFromIt() = withBed({ w ->
        // The person is in the editor, on its Cancel, as the line comes up.
        w.focusOn(w.control(cancel))
        assertTrue(w.focused(w.control(cancel)), "the bed: the editor's Cancel holds the focus")
    }) { bed ->
        val w = bed.w
        w.settle("the files-not-kept line above the editor's files") { filesNotKept in it }
        w.frames()
        assertEquals(1, w.log.count { it == filesNotKept }, "the files line takes the keyboard's focus as it comes: ${w.log}")
        assertTrue(w.lineFocused(filesNotKept), "the files line holds the focus")
        // A redraw: the content syncs and the editor is drawn again, the line still standing.
        assertEquals(ActionResult.Ok, bed.after.syncQuietly(), "the bed: the content syncs")
        w.frames()
        assertEquals(1, w.log.count { it == filesNotKept }, "not again on a redraw: ${w.log}")
        // Tab goes on from it, and the line does not take the focus back.
        w.tab()
        assertFalse(w.lineFocused(filesNotKept), "Tab goes on from the files line")
        assertEquals(1, w.log.count { it == filesNotKept }, "the files line does not take the focus back: ${w.log}")
        assertEquals(emptyList(), bed.faults)
    }

    @Test
    fun theFilesLineNeverTakesTheFocusFromTheNameFieldThePersonIsIn() = withBed({ w ->
        w.focusOn(w.field(typedName))
        assertTrue(w.focused(w.field(typedName)), "the bed: the name field holds the focus")
    }) { bed ->
        val w = bed.w
        w.settle("the files-not-kept line above the editor's files") { filesNotKept in it }
        w.frames()
        assertTrue(w.lineTakesFocus(filesNotKept), "the files line is a line the keyboard's focus can stop on, as a heard line is")
        assertEquals(0, w.log.count { it == filesNotKept }, "the files line does not take the focus from the name field: ${w.log}")
        assertTrue(w.focused(w.field(typedName)), "the focus stays in the name field")
        assertEquals(emptyList(), bed.faults)
    }

    @Test
    fun theFilesLineNeverTakesTheFocusFromThePasswordFieldThePersonIsIn() = withBed({ w ->
        w.focusOn(w.passwordField())
        assertTrue(w.focused(w.passwordField()), "the bed: the password field holds the focus")
    }) { bed ->
        val w = bed.w
        w.settle("the files-not-kept line above the editor's files") { filesNotKept in it }
        w.frames()
        assertTrue(w.lineTakesFocus(filesNotKept), "the files line is a line the keyboard's focus can stop on, as a heard line is")
        assertEquals(0, w.log.count { it == filesNotKept }, "the files line does not take the focus from the password field: ${w.log}")
        assertTrue(w.focused(w.passwordField()), "the focus stays in the password field")
        assertEquals(emptyList(), bed.faults)
    }

    @Test
    fun theHeldSavesLineTakesTheFocusFromSaveAsItComes_tabGoesOnToSave_andARedrawDoesNotTakeItAgain() = withBed { bed ->
        val w = bed.w
        w.settle("the bed: the editor drawn before the press") { save in it }
        // The person moves to Save and presses it.
        w.focusOn(w.control(save))
        assertTrue(w.focused(w.control(save)), "the bed: Save holds the focus")
        assertTrue(w.press(save), "the bed: Save takes the press")
        w.settle("the held Save's line") { saveHeld in it }
        w.frames()
        assertEquals(1, w.log.count { it == saveHeld }, "the held Save's line takes the keyboard's focus as it comes: ${w.log}")
        assertTrue(w.lineFocused(saveHeld), "the focus went from Save to the held line")
        assertFalse(w.focused(w.control(save)), "Save no longer holds the focus")
        assertEquals(saveHeld, w.lines().aboveSave()?.text, "the held line stands right above Save: ${w.texts()}")
        // Tab goes on from the held line to Save, right under it.
        w.tab()
        assertTrue(w.focused(w.control(save)), "Tab goes on from the held line to Save")
        assertFalse(w.lineFocused(saveHeld), "the held line no longer holds the focus")
        // A redraw: the content syncs and the editor is drawn again, the held line still standing.
        assertEquals(ActionResult.Ok, bed.after.syncQuietly(), "the bed: the content syncs")
        w.frames()
        assertEquals(1, w.log.count { it == saveHeld }, "not again on a redraw: ${w.log}")
        assertTrue(w.focused(w.control(save)), "the focus stays on Save")
        assertTrue(bed.after.state.items.none { it.name == typedName }, "the held Save saved nothing")
        assertEquals(emptyList(), bed.faults)
    }

    @Test
    fun theHeldSavesLineNeverTakesTheFocusFromTheNameFieldThePersonIsIn() = withBed { bed ->
        val w = bed.w
        w.settle("the bed: the editor drawn before the press") { save in it }
        // Save is pressed by its click action, which moves no focus: the person stays in the name field.
        w.focusOn(w.field(typedName))
        assertTrue(w.focused(w.field(typedName)), "the bed: the name field holds the focus")
        assertTrue(w.press(save), "the bed: Save takes the press")
        w.settle("the held Save's line") { saveHeld in it }
        w.frames()
        assertTrue(w.lineTakesFocus(saveHeld), "the held Save's line is a line the keyboard's focus can stop on, as a heard line is")
        assertEquals(0, w.log.count { it == saveHeld }, "the held Save's line does not take the focus from the name field: ${w.log}")
        assertTrue(w.focused(w.field(typedName)), "the focus stays in the name field")
        assertTrue(bed.after.state.items.none { it.name == typedName }, "the held Save saved nothing")
        assertEquals(emptyList(), bed.faults)
    }

    @Test
    fun theHeldSavesLineNeverTakesTheFocusFromThePasswordFieldThePersonIsIn() = withBed { bed ->
        val w = bed.w
        w.settle("the bed: the editor drawn before the press") { save in it }
        // Save is pressed by its click action, which moves no focus: the person stays in the password field.
        w.focusOn(w.passwordField())
        assertTrue(w.focused(w.passwordField()), "the bed: the password field holds the focus")
        assertTrue(w.press(save), "the bed: Save takes the press")
        w.settle("the held Save's line") { saveHeld in it }
        w.frames()
        assertTrue(w.lineTakesFocus(saveHeld), "the held Save's line is a line the keyboard's focus can stop on, as a heard line is")
        assertEquals(0, w.log.count { it == saveHeld }, "the held Save's line does not take the focus from the password field: ${w.log}")
        assertTrue(w.focused(w.passwordField()), "the focus stays in the password field")
        assertTrue(bed.after.state.items.none { it.name == typedName }, "the held Save saved nothing")
        assertEquals(emptyList(), bed.faults)
    }

    @Test
    fun theFilesLineNeverTakesTheFocusFromTheSearchBoxBesideTheEditor_andTheRefusedSaveHandsItOver() = withBed({ w ->
        // A wide window: the list, with its search box, beside the editor. The person is in the search box, typing.
        w.focusOn(w.searchBox())
        w.type('s')
        assertEquals("s", w.searched(), "the bed: the search box takes what is typed")
        assertTrue(w.focused(w.searchBox()), "the bed: the search box holds the focus")
    }, wide = true) { bed ->
        val w = bed.w
        w.settle("the files-not-kept line above the editor's files") { filesNotKept in it }
        w.frames()
        assertTrue(w.lineTakesFocus(filesNotKept), "the files line is a line the keyboard's focus can stop on, as a heard line is")
        assertEquals(0, w.log.count { it == filesNotKept }, "the files line does not take the focus from the search box: ${w.log}")
        assertTrue(w.focused(w.searchBox()), "the focus stays in the search box")
        // The next key lands in the search box.
        val before = w.searched().orEmpty()
        w.type('i')
        assertEquals(before + "i", w.searched(), "the next key lands in the search box")
        // Save is pressed by its click action, which moves no focus: the refused Save hands the focus to its held line.
        assertTrue(w.press(save), "the bed: Save takes the press")
        w.settle("the held Save's line") { saveHeld in it }
        w.frames()
        assertEquals(1, w.log.count { it == saveHeld }, "the refused Save's held line takes the keyboard's focus: ${w.log}")
        assertTrue(w.lineFocused(saveHeld), "the held line holds the focus")
        assertTrue(bed.after.state.items.none { it.name == typedName }, "the held Save saved nothing")
        assertEquals(emptyList(), bed.faults)
    }

    @Test
    fun inAWideWindowTheFilesLineTakesTheFocusFromTheEditorsOwnCancel() {
        // A wide window, with the focus on the editor's own Cancel: inside the editor, though not in one of its fields.
        var cancelDrawn = -1
        withBed({ w ->
            w.focusOn(w.control(cancel))
            assertTrue(w.focused(w.control(cancel)), "the bed: the editor's Cancel holds the focus")
            cancelDrawn = w.control(cancel).id
        }, wide = true) { bed ->
            val w = bed.w
            w.settle("the files-not-kept line above the editor's files") { filesNotKept in it }
            w.frames()
            // The same drawing of Cancel as before the removal: its focus was not dropped by a new one.
            assertEquals(cancelDrawn, w.control(cancel).id, "the bed: the same drawing of Cancel")
            assertEquals(1, w.log.count { it == filesNotKept }, "the files line takes the focus from the editor's own Cancel: ${w.log}")
            assertTrue(w.lineFocused(filesNotKept), "the files line holds the focus")
            assertEquals(emptyList(), bed.faults)
        }
    }

    @Test
    fun theFilesLineWaitsWhereNothingHoldsTheFocus_andTheRefusedSaveHandsTheFocusToItsHeldLine() = withBed({ w ->
        assertFalse(w.anyFocused(), "the bed: nothing holds the focus")
    }) { bed ->
        val w = bed.w
        w.settle("the files-not-kept line above the editor's files") { filesNotKept in it }
        w.frames()
        assertTrue(w.lineTakesFocus(filesNotKept), "the files line is a line the keyboard's focus can stop on, as a heard line is")
        assertEquals(0, w.log.count { it == filesNotKept }, "the files line waits where nothing holds the focus: ${w.log}")
        assertFalse(w.anyFocused(), "nothing holds the focus while the files line waits")
        // Save is pressed by its click action, which moves no focus: the refused Save hands the focus to its held line.
        assertTrue(w.press(save), "the bed: Save takes the press")
        w.settle("the held Save's line") { saveHeld in it }
        w.frames()
        assertEquals(1, w.log.count { it == saveHeld }, "the refused Save's held line takes the keyboard's focus: ${w.log}")
        assertTrue(w.lineFocused(saveHeld), "the held line holds the focus")
        assertTrue(bed.after.state.items.none { it.name == typedName }, "the held Save saved nothing")
        assertEquals(emptyList(), bed.faults)
    }

    @Test
    fun theFilesLineThatHoldsTheFocusTakesItAgainWhenTheWindowIsMadeTooNarrowForTwoPanes() = withBed({ w ->
        w.focusOn(w.control(cancel))
        assertTrue(w.focused(w.control(cancel)), "the bed: the editor's Cancel holds the focus")
    }, wide = true) { bed ->
        val w = bed.w
        w.settle("the files-not-kept line above the editor's files") { filesNotKept in it }
        w.frames()
        assertTrue(w.lineFocused(filesNotKept), "the files line takes the focus from the editor's own Cancel")
        // The window is made too narrow for two panes: the editor is drawn again, in place of the list.
        w.resize(NARROW_WIDTH)
        w.settle("the bed: the editor drawn in place of the list") { filesNotKept in it && !w.listPaneDrawn() }
        w.frames()
        assertTrue(w.lineFocused(filesNotKept), "the files line takes the focus again where the editor is drawn again")
        assertEquals(2, w.log.count { it == filesNotKept }, "the files line takes it once more, as it moves: ${w.log}")
        assertEquals(emptyList(), bed.faults)
    }
}

/** The wide window's width, in pixels at density 1: more than the least width for two panes ([TWO_PANE_MIN_WIDTH]). */
private const val WIDE_WIDTH = 1400

/** The narrow window's width, in pixels at density 1: less than the least width for two panes ([TWO_PANE_MIN_WIDTH]). */
private const val NARROW_WIDTH = 900
