package io.silencelen.andvari.desktop.trust

import androidx.compose.foundation.layout.Column
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.InternalComposeUiApi
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asComposeCanvas
import androidx.compose.ui.platform.PlatformContext
import androidx.compose.ui.scene.CanvasLayersComposeScene
import androidx.compose.ui.scene.ComposeSceneContext
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsOwner
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getAllSemanticsNodes
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.text.TextLayoutResult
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
import kotlin.coroutines.CoroutineContext
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNotSame
import kotlin.test.assertSame
import kotlin.test.assertTrue

/**
 * An editor the desktop keeps on screen while the server's policy removes this computer's copy of the vault, over the
 * shared code's REAL engine (as [TrustSeam] builds it) and the shared code's test server: a file was added in the editor,
 * and it went with the content the removal closed. The editor says so right above its files, in plain ink; its first Save
 * is held once with its own line, said above Save in plain ink, and that line leaves its place above the files; the
 * second Save saves.
 */
class EditorFilesNotKeptDrawnTest {
    private val crypto = createCryptoProvider()
    private val strong = "correct horse Battery 9 staple"
    private val typedName = "Typed during the removal"
    private val addedFile = "added-here.txt"
    private val filesNotKept = ContentCopy.editorFilesNotKept()
    private val saveHeld = ContentCopy.editorFilesNotKeptSaveHeld()
    private val save = UiText.ph(Placeholder.ITEM_SAVE).shown()
    private val filesHeading = UiText.ph(Placeholder.ATTACHMENTS).shown()

    /**
     * The test server with an honest item plane (the personal vault's row, each change taken once by its id) and a policy
     * that allows the copy until [forbid]. The policy takes files of up to 1,000,000 bytes, for one file and for one
     * item's files, as other test servers that add a file set it: at 1 byte the file the editor adds is refused as too
     * large, and the bed never reaches the removal. [down]: no answer to a sync or a push; [upAfterPolicy]: the network
     * comes back with the first policy read; [pushGate]: each push waits for it after the server took the change.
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

    /** One line of text the window draws: where it starts, its words, its color and its mark for a screen reader. */
    private data class Line(val top: Float, val text: String, val color: Color?, val live: LiveRegionMode?)

    /**
     * Runs the scene's work on the test's own thread alone: what the test's thread starts goes on at once inside the
     * caller, as with Dispatchers.Unconfined; what another thread hands over (Compose's snapshot manager on the window's
     * thread, a delay's end on the timer thread) waits until the next frame, when the test's thread runs it, in order.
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

    /** The vault's items section, as the window draws it, with the editor's draft recorded and the ink it draws text in. */
    @OptIn(InternalComposeUiApi::class)
    private class Window(m: TrustModel) {
        val drafts = ArrayList<EditorDraft>()
        var ink: Color = Color.Unspecified
        var error: Color = Color.Unspecified
        private val owners = LinkedHashSet<SemanticsOwner>()
        private val later = TestThreadLater(Thread.currentThread())
        private val surface = SkiaSurface.makeRasterN32Premul(900, 4000)
        private var t = 0L
        private val scene = CanvasLayersComposeScene(
            Density(1f), LayoutDirection.Ltr, IntSize(900, 4000), later,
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
                CompositionLocalProvider(LocalEditorShown provides { drafts += it }, LocalFault provides m.fault) {
                    MaterialTheme {
                        Surface {
                            ink = LocalContentColor.current
                            error = MaterialTheme.colorScheme.error
                            Column { VaultItemsSection(m) }
                        }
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

        private fun colorOf(n: SemanticsNode): Color? {
            val laid = ArrayList<TextLayoutResult>()
            val get = n.config.getOrNull(SemanticsActions.GetTextLayoutResult)?.action ?: return null
            return if (get(laid)) laid.firstOrNull()?.layoutInput?.style?.color else null
        }

        private fun liveOf(start: SemanticsNode): LiveRegionMode? {
            var n: SemanticsNode? = start
            while (n != null) {
                n.config.getOrNull(SemanticsProperties.LiveRegion)?.let { return it }
                n = n.parent
            }
            return null
        }

        /** Every line drawn now, top to bottom. */
        fun lines(): List<Line> = nodes().filter { it.boundsInRoot.let { b -> b.width > 0f && b.height > 0f } }
            .sortedBy { it.boundsInRoot.top }
            .mapNotNull { n -> textOf(n)?.let { Line(n.boundsInRoot.top, it, colorOf(n), liveOf(n)) } }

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

        fun close() = scene.close()
    }

    /** What the bed hands each test: the window, the model's content after the removal, and the server. */
    private class Bed(val w: Window, val after: VaultContent, val server: ItemServer, val faults: List<String>)

    /**
     * The copy is at rest and the server forbids it from the next opening, with two changes waiting in it, so the removal
     * first tries once to send them and that try waits. Meanwhile a new login's editor is opened from the list, a name is
     * typed and a file is added. Then the try is answered: the shared code removes the copy, a new content opens, and the
     * desktop keeps the same editor on screen over it, without the added file.
     */
    private fun withBed(body: suspend (Bed) -> Unit) = runBlocking<Unit> {
        val instance = FakeInstance(crypto)
        val server = ItemServer(instance)
        val dir = java.nio.file.Files.createTempDirectory("andvari-files-not-kept").toFile()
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

            val win = Window(m).also { w = it }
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

            gate.complete(Unit)
            m.onSnapshot(api.snapshot)
            assertFalse(home.vaultFileOnDisk(), "the bed: the copy was removed")
            val after = assertNotNull(m.content.value, "the bed: the vault goes on from the server")
            assertNotSame(during, after, "the bed: a new content")
            win.settle("the bed: the editor over the new content, without the added file") { t -> save in t && t.none { addedFile in it } }
            assertSame(draft, win.drafts.last(), "the bed: the same editor, the same draft")
            assertEquals(typedName, draft.name, "the bed: what was typed is kept")
            assertNotEquals(win.error, win.ink, "the bed: the window's plain ink is not its error color")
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
    fun afterTheRemovalTheEditorSaysItsAddedFilesWereNotKeptRightAboveItsFilesInPlainInkAndNotAboveSave() = withBed { bed ->
        val w = bed.w
        w.settle("the files-not-kept line above the editor's files") { filesNotKept in it }
        val lines = w.lines()
        val said = lines.filter { it.text == filesNotKept }
        assertEquals(1, said.size, "said once: ${lines.map { it.text }}")
        val line = said.single()
        // Right above the files: the next line under the files' heading (no file is left in this draft to list).
        val heading = lines.indexOfFirst { it.text == filesHeading }
        assertTrue(heading >= 0, "the files' heading is drawn: ${lines.map { it.text }}")
        assertEquals(filesNotKept, lines.getOrNull(heading + 1)?.text, "right under the files' heading: ${lines.map { it.text }}")
        assertEquals(w.ink, line.color, "plain ink, the window's own")
        assertNotEquals(w.error, line.color, "not red")
        assertEquals(LiveRegionMode.Polite, line.live, "marked for a polite announcement")
        // Not above Save: something is drawn there, and it is not this line.
        val aboveSave = assertNotNull(lines.aboveSave(), "a line is drawn right above Save: ${lines.map { it.text }}")
        assertNotEquals(filesNotKept, aboveSave.text, "not above Save")
        assertTrue(line.top < aboveSave.top, "inside the files, above what stands over Save")
        assertEquals(emptyList(), bed.faults)
    }

    @Test
    fun theFirstSaveIsHeldWithItsLineAboveSaveInPlainInkThatLineLeavesTheFilesAndTheSecondSaveSaves() = withBed { bed ->
        val w = bed.w
        w.settle("the bed: the editor drawn before the press") { save in it }
        val before = w.texts()
        assertTrue(w.press(save), "the bed: Save takes the press")
        w.settle("the held Save's line") { saveHeld in it }
        val held = w.lines()
        assertEquals(saveHeld, held.aboveSave()?.text, "the held line stands right above Save: ${held.map { it.text }}")
        val line = held.single { it.text == saveHeld }
        assertEquals(w.ink, line.color, "the held Save's line in plain ink")
        assertNotEquals(w.error, line.color, "not red: nothing failed")
        assertEquals(LiveRegionMode.Polite, line.live, "marked for a polite announcement")
        // One line in one place: the files-not-kept line stood above the files before the press, and is gone from there.
        assertTrue(filesNotKept in before, "the files-not-kept line stood above the files before the press: $before")
        assertFalse(filesNotKept in held.map { it.text }, "gone from above the files: ${held.map { it.text }}")
        assertTrue(bed.after.state.items.none { it.name == typedName }, "the held Save saved nothing")

        // The second Save saves: the editor closes, and the item is in the list.
        assertTrue(w.press(save), "the bed: Save takes the second press")
        w.settle("the editor closed by the saving Save") { save !in it }
        assertEquals(ActionResult.Ok, bed.after.syncQuietly())
        assertTrue(bed.after.state.items.any { it.name == typedName }, "saved over the new content")
        w.settle("the saved login listed") { t -> t.any { typedName in it } && save !in t && saveHeld !in t }
        assertEquals(3, bed.server.taken.size, "the two waiting changes and the saved login reached the server")
        assertEquals(emptyList(), bed.faults)
    }
}
