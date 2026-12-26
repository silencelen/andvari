package io.silencelen.andvari.desktop.trust

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.InternalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asComposeCanvas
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
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import io.silencelen.andvari.core.app.AppPhase
import io.silencelen.andvari.core.app.CodeResult
import io.silencelen.andvari.core.app.CreateAccountResult
import io.silencelen.andvari.core.app.DesktopAppApi
import io.silencelen.andvari.core.app.EntryScreen
import io.silencelen.andvari.core.app.KitConfirmResult
import io.silencelen.andvari.core.app.NewAccountInput
import io.silencelen.andvari.core.app.ServerResult
import io.silencelen.andvari.core.app.SignUpStartResult
import io.silencelen.andvari.core.app.VaultUnlockResult
import io.silencelen.andvari.core.app.engine.AppEngine
import io.silencelen.andvari.core.app.engine.EngineDesktopAppApi
import io.silencelen.andvari.core.client.JsonDeviceState
import io.silencelen.andvari.core.client.net.NoAnswerKind
import io.silencelen.andvari.core.client.net.WireClient
import io.silencelen.andvari.core.client.net.WireResult
import io.silencelen.andvari.core.client.net.passOn
import io.silencelen.andvari.core.client.onboard.FakeInstance
import io.silencelen.andvari.core.client.session.BearerTransport
import io.silencelen.andvari.core.crypto.Bytes
import io.silencelen.andvari.core.crypto.CryptoProvider
import io.silencelen.andvari.core.crypto.KdfParams
import io.silencelen.andvari.core.model.wire.AttachmentMeta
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
import io.silencelen.andvari.desktop.AndvariDesktopTheme
import io.silencelen.andvari.desktop.ThemeMode
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import org.jetbrains.skia.EncodedImageFormat
import org.jetbrains.skia.Surface as SkiaSurface
import java.io.File
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * What the desktop's tests of an editor's work cut short by a road the person did not choose (the server's end of the
 * sign-in, a server's rule that removes the copy) stand on: the shared code's REAL engine over this computer's stores,
 * the shared code's test server with an item plane in front of it (items, and their files kept as they go up), and the
 * whole window drawn, read by its lines (where, in which colour and alignment) and pressed and typed into through the
 * nodes' own actions, so that the desktop itself opens the editor and reports its work.
 */
internal object EditorDropRig {
    const val STRONG = "correct horse Battery 9 staple"

    /** The largest file, and the most an item's files may hold together, under the plane's rule (bytes). */
    const val FILE_MAX = 1_000_000L

    // The lines these roads draw, byte for byte as the app says them. The name in a line is set between the curly
    // quotes the shared code's lines use, written by their code points so the source stays ASCII.
    private val open = Char(0x201C)
    private val close = Char(0x201D)

    /** The paragraph under the end's line on the lock screen. Names nothing. */
    const val EDITOR_NOT_KEPT = "You were editing an item, and the changes you hadn't saved weren't kept."

    /** For [name]: the vault's notice after the server's end when no lock screen told it first. */
    fun signedOutEdit(name: String) =
        "This device was signed out while you were editing $open$name$close, so the changes you hadn't saved weren't kept."

    /** Right above the editor's files, after a rule's removal took the files added in it. */
    const val FILES_NOT_KEPT = "The files you added here weren't kept, but what you typed is still here. Add the files again if you still need them."

    /** Save's answer, once, in the place of [FILES_NOT_KEPT]. */
    const val FILES_NOT_KEPT_SAVE_HELD = "Not saved yet: the files you added here weren't kept. Add them again, or choose Save again to save the item without them."

    /**
     * The end of the removal notice's opening line beside an editor's loss: what was SAVED had synced (the server's name
     * stands before it).
     */
    const val WIPE_SAVED_SYNCED_END = " doesn't allow a saved copy of your vault on devices, so andvari removed it from this one. Every change you saved had synced."

    /** The end of the opening line that says nothing was lost, which never stands beside an editor's loss. */
    const val WIPE_NOTHING_LOST_END = " doesn't allow a saved copy of your vault on devices, so andvari removed it from this one. Nothing was lost: every change had synced."

    /**
     * The test server with an item plane: the personal vault's items, each change taken once; files kept as they go up
     * and served as kept. Its rule allows a copy at rest until [forbid]; [policyGate]: the next read of the rule waits
     * for it (a late answer).
     */
    class Plane(private val instance: FakeInstance, private val crypto: CryptoProvider) : WireClient {
        override val origin: String get() = instance.origin
        var forbid = false
        var policyGate: CompletableDeferred<Unit>? = null
        var rev = 1L
        val items = ArrayList<SyncItem>()
        val files = HashMap<String, ByteArray>()
        val pushed = ArrayList<String>()

        private fun policy(): String = WireJson.json.encodeToString(
            ClientPolicy.serializer(),
            ClientPolicy(emptyMap(), KdfParams.DEFAULT, 300, 30, !forbid, 3600, 30, FILE_MAX, FILE_MAX, instance.now, SignupPolicy(SignupMode.OPEN, false, true, 0), false),
        )

        /** The plane's row of [itemId] as the server holds it now. */
        fun item(itemId: String): SyncItem = assertNotNull(items.singleOrNull { it.itemId == itemId }, "the server holds $itemId: ${items.map { it.itemId }}")

        override suspend fun <T> call(route: WireRoute, pathParams: Map<String, String>, query: String?, bodyJson: String?, authenticated: Boolean, decode: (String) -> T): WireResult<T> =
            callAsSent(route, pathParams, query, bodyJson, null, authenticated, decode)

        override suspend fun <T> callProved(route: WireRoute, pathParams: Map<String, String>, query: String?, bodyJson: String?, proof: String, authenticated: Boolean, decode: (String) -> T): WireResult<T> =
            callAsSent(route, pathParams, query, bodyJson, proof, authenticated, decode)

        override suspend fun <T> callBytes(route: WireRoute, pathParams: Map<String, String>, query: String?, body: ByteArray, authenticated: Boolean, decode: (String) -> T): WireResult<T> {
            if (route != WireRoute.ATTACHMENT_UPLOAD) return WireResult.NoAnswer(NoAnswerKind.TRANSPORT)
            val id = pathParams.getValue("attachmentId")
            files[id] = body.copyOf()
            val q = query.orEmpty().split('&').associate { it.substringBefore('=') to it.substringAfter('=') }
            val meta = AttachmentMeta(id, q["itemId"].orEmpty(), q["vaultId"].orEmpty(), body.size.toLong(), Bytes.toHexLower(crypto.sha256(body)), instance.now)
            return WireResult.Ok(decode(WireJson.json.encodeToString(AttachmentMeta.serializer(), meta)), 200)
        }

        override suspend fun fetchBytes(route: WireRoute, pathParams: Map<String, String>, query: String?, authenticated: Boolean): WireResult<ByteArray> {
            val kept = files[pathParams["attachmentId"]] ?: return WireResult.NoAnswer(NoAnswerKind.TRANSPORT)
            return WireResult.Ok(kept.copyOf(), 200)
        }

        private suspend fun <T> callAsSent(route: WireRoute, pathParams: Map<String, String>, query: String?, bodyJson: String?, proof: String?, authenticated: Boolean, decode: (String) -> T): WireResult<T> =
            when (route) {
                WireRoute.CLIENT_POLICY -> {
                    policyGate?.let { g ->
                        policyGate = null
                        g.await()
                    }
                    WireResult.Ok(decode(policy()), 200)
                }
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
                        pushed += m.mutationId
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

    /** [plane], answering "update required" (426, `upgrade_required`) to every sync while [tooOld] is set; all else goes to it. */
    class TooOld(private val plane: Plane) : WireClient {
        var tooOld = false
        override val origin: String get() = plane.origin

        override suspend fun <T> call(route: WireRoute, pathParams: Map<String, String>, query: String?, bodyJson: String?, authenticated: Boolean, decode: (String) -> T): WireResult<T> =
            if (tooOld && route == WireRoute.SYNC) {
                WireResult.Refused(426, WireError(WireErrors.UPGRADE_REQUIRED, "x"))
            } else {
                plane.call(route, pathParams, query, bodyJson, authenticated, decode)
            }

        override suspend fun <T> callProved(route: WireRoute, pathParams: Map<String, String>, query: String?, bodyJson: String?, proof: String, authenticated: Boolean, decode: (String) -> T): WireResult<T> =
            plane.callProved(route, pathParams, query, bodyJson, proof, authenticated, decode)

        override suspend fun <T> callBytes(route: WireRoute, pathParams: Map<String, String>, query: String?, body: ByteArray, authenticated: Boolean, decode: (String) -> T): WireResult<T> =
            plane.callBytes(route, pathParams, query, body, authenticated, decode)

        override suspend fun fetchBytes(route: WireRoute, pathParams: Map<String, String>, query: String?, authenticated: Boolean): WireResult<ByteArray> =
            plane.fetchBytes(route, pathParams, query, authenticated)
    }

    /**
     * One process of the desktop over [dir]'s stores: its home, the device's own transport, the real engine and the window's
     * model. The transport reaches [instance]'s server through [wire]: the [Plane], or something that answers in its place.
     */
    class Run(dir: File, instance: FakeInstance, wire: WireClient, crypto: CryptoProvider) {
        val home = DesktopHome(dir, NoKeyStore, log = {}, keyStorePause = {})
        val transport = BearerTransport(mapOf(instance.origin to wire))
        val api = EngineDesktopAppApi(
            AppEngine(
                platform = TrustSeam.desktopPlatform(), deviceName = "test", transport = transport,
                state = JsonDeviceState(home.stateFile()), secure = JsonDeviceState(home.secureFile), requestStore = JsonDeviceState(home.requestFile),
                crypto = crypto, clock = { instance.now }, baked = null, storeBuild = false, stores = null,
                main = Dispatchers.Unconfined, work = Dispatchers.Unconfined,
                cacheFiles = home.cacheFiles, contentStores = home.content.stores, keepsAtRest = home::keepsAtRest,
            ),
        )
        val faults = ArrayList<String>()
        val m = TrustModel(api, CoroutineScope(Dispatchers.Unconfined), { 0L }, HomeSignInKeeping(home), faultLog = { faults += it })

        init {
            home.consentWithdrawn = api::atRestConsentChanged
            m.start()
            m.onSnapshot(api.snapshot)
        }

        private inline fun <reified T : EntryScreen> at(): T = assertIs<T>(api.snapshot.entry, "on ${api.snapshot.entry}")

        /** Sign-up of Alice on the plane's server, her kit confirmed: the vault open. */
        suspend fun signUp() {
            val a: DesktopAppApi = api
            a.entry.openOwnServer(at())
            assertEquals(ServerResult.DONE, a.entry.submitServerAddress(at(), "h.example"))
            assertEquals(ServerResult.DONE, a.entry.confirmTrustGate(at()))
            assertEquals(ServerResult.DONE, a.entry.createAccountHere(at()))
            assertEquals(SignUpStartResult.DONE, a.entry.startSignUp(at(), "alice@example.com", true))
            assertEquals(CodeResult.DONE, a.entry.verifySignUpCode(at(), "482915"))
            assertEquals(CreateAccountResult.DONE, a.entry.createAccount(at(), NewAccountInput("", "Alice", STRONG, true)))
            val kit = at<EntryScreen.Kit>()
            val doc = assertNotNull(a.kit.kitDocument(kit.kit))
            a.kit.proceedToConfirm(kit.kit)
            val confirm = at<EntryScreen.Kit>().kit
            assertEquals(KitConfirmResult.DONE, a.kit.confirmKit(confirm, confirm.groupsToType.map { doc.groups[it - 1] }))
            assertEquals(AppPhase.UNLOCKED, a.snapshot.phase)
            m.onSnapshot(api.snapshot)
        }

        /** Locked, and opened again with the master password: the vault reads the server's rule again. */
        suspend fun lockAndUnlock() {
            api.lock()
            m.onSnapshot(api.snapshot)
            assertEquals(VaultUnlockResult.DONE, api.unlock(assertNotNull(api.snapshot.locked), STRONG))
            m.onSnapshot(api.snapshot)
        }
    }

    /** One line of text as drawn: where, in which colour and alignment. */
    class Line(val top: Int, val bottom: Int, val text: String, val color: Color?, val align: TextAlign?)

    /** One reading of the window: its lines top to bottom, and the theme's colours it was drawn with. */
    class Shown(val lines: List<Line>, val scheme: ColorScheme) {
        fun texts(): List<String> = lines.map { it.text }

        /** The one line that reads [text]; fails when it is drawn not once. */
        fun once(text: String, what: String): Line {
            val found = lines.filter { it.text == text }
            assertEquals(1, found.size, "$what: drawn once, \"$text\"; drawn: ${texts()}")
            return found.single()
        }

        /** The lines drawn below [above], nearest first. */
        fun under(above: Line): List<Line> = lines.filter { it.top > above.top }.sortedBy { it.top }
    }

    /**
     * The window over [content], in the light theme at [width] by [height]: drawn by frames, read through its semantics
     * nodes, pressed and typed into through their own actions. [draw] also writes its picture and its lines under
     * `app-desktop/build/desktop-screens/editor-drop/`. The window's size is also its container's size, so a dialog is
     * placed in the middle of the window as the app places it; without it a dialog lies around the window's corner, and
     * its title and text above the window's top are not read as drawn.
     */
    @OptIn(InternalComposeUiApi::class)
    class Window(private val width: Int, private val height: Int, content: @Composable () -> Unit) : AutoCloseable {
        private val outDir = File(System.getProperty("andvari.screens.dir") ?: "build/desktop-screens", "editor-drop")
        private val owners = LinkedHashSet<SemanticsOwner>()
        private var scheme: ColorScheme? = null
        private val scene = CanvasLayersComposeScene(
            Density(1f), LayoutDirection.Ltr, IntSize(width, height), Dispatchers.Unconfined,
            object : ComposeSceneContext {
                override val platformContext: PlatformContext = object : PlatformContext by PlatformContext.Empty {
                    override val windowInfo: WindowInfo = object : WindowInfo {
                        override val isWindowFocused: Boolean get() = PlatformContext.Empty.windowInfo.isWindowFocused

                        @ExperimentalComposeUiApi
                        override val containerSize: IntSize = IntSize(width, height)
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
            },
            {},
        )
        private val surface = SkiaSurface.makeRasterN32Premul(width, height)
        private var t = 0L

        init {
            scene.setContent {
                AndvariDesktopTheme(ThemeMode.Light) {
                    scheme = MaterialTheme.colorScheme
                    Surface { Column(Modifier.fillMaxSize()) { content() } }
                }
            }
        }

        private fun nodes(merged: Boolean): List<SemanticsNode> = owners.toList().flatMap { it.getAllSemanticsNodes(mergingEnabled = merged) }

        private fun render() {
            repeat(4) {
                t += 50_000_000L
                surface.canvas.clear(0)
                scene.render(surface.canvas.asComposeCanvas(), t)
            }
        }

        private fun textOf(n: SemanticsNode): String? =
            (n.config.getOrNull(SemanticsProperties.Text).orEmpty() + listOfNotNull(n.config.getOrNull(SemanticsProperties.EditableText)))
                .joinToString(" ") { it.text }.takeIf { it.isNotBlank() }

        private fun linesNow(): List<Line> = nodes(merged = false)
            .filter { it.boundsInRoot.let { b -> b.width > 0f && b.height > 0f && b.top < height && b.bottom > 0f } }
            .mapNotNull { n ->
                val text = textOf(n) ?: return@mapNotNull null
                val results = ArrayList<TextLayoutResult>()
                val style = n.config.getOrNull(SemanticsActions.GetTextLayoutResult)?.action?.let { get -> if (get(results)) results.firstOrNull()?.layoutInput?.style else null }
                Line(n.boundsInRoot.top.toInt(), n.boundsInRoot.bottom.toInt(), text, style?.color, style?.textAlign)
            }
            .sortedBy { it.top }

        /** Draws frames until [ready] holds of the texts on show (at most [Settle.SETTLE_MS]), failing with what was drawn. */
        fun settle(what: String, ready: (List<String>) -> Boolean) =
            Settle.screen(what, ::render, { linesNow().map { it.text } }, { scene.hasInvalidations() }, ready)

        /** The window as it is drawn now. */
        fun shown(): Shown {
            Settle.windowThread("EditorDropRig.Window.shown")
            render()
            return Shown(linesNow(), assertNotNull(scheme, "the theme composed"))
        }

        /** [shown], with its picture and its lines written as `<name>.png` and `<name>.lines.tsv`. */
        fun draw(name: String): Shown {
            val s = shown()
            outDir.mkdirs()
            File(outDir, "$name.png").writeBytes(assertNotNull(surface.makeImageSnapshot().encodeToData(EncodedImageFormat.PNG)).bytes)
            File(outDir, "$name.lines.tsv").writeText(s.lines.joinToString("") { "${it.top}\t${it.color}\t${it.align}\t${it.text.replace('\n', ' ')}\n" })
            return s
        }

        private fun node(text: String, last: Boolean = false): SemanticsNode? {
            shown()
            val drawing = nodes(merged = false).filter { textOf(it) == text }
            return if (last) drawing.lastOrNull() else drawing.firstOrNull()
        }

        /**
         * Presses what draws [text], as a click on it does (its nearest node that takes a click). [last]: the last node
         * that draws it, a dialog's own button where its words are also drawn under the dialog.
         */
        fun press(text: String, last: Boolean = false) {
            var n: SemanticsNode? = assertNotNull(node(text, last), "drawn: \"$text\"; drawn: ${shown().texts()}")
            while (n != null) {
                n.config.getOrNull(SemanticsActions.OnClick)?.let { click ->
                    assertTrue(click.action?.invoke() == true, "\"$text\" takes the press")
                    render()
                    return
                }
                n = n.parent
            }
            throw AssertionError("nothing that takes a click draws \"$text\"")
        }

        /** Whether what draws [text] takes a press now: its nearest node that takes a click, and that node not disabled. */
        fun pressable(text: String): Boolean {
            var n: SemanticsNode? = assertNotNull(node(text), "drawn: \"$text\"; drawn: ${shown().texts()}")
            while (n != null) {
                if (n.config.getOrNull(SemanticsActions.OnClick) != null) return SemanticsProperties.Disabled !in n.config
                n = n.parent
            }
            return false
        }

        /** Types [value] into the field whose label reads [label], as typing it does (the field's own text action). */
        fun type(label: String, value: String) {
            var n: SemanticsNode? = assertNotNull(node(label), "a field labelled \"$label\"; drawn: ${shown().texts()}")
            while (n != null) {
                n.config.getOrNull(SemanticsActions.SetText)?.let { set ->
                    assertTrue(set.action?.invoke(AnnotatedString(value)) == true, "\"$label\" takes the typing")
                    render()
                    return
                }
                n = n.parent
            }
            throw AssertionError("no field is labelled \"$label\"")
        }

        override fun close() = scene.close()
    }
}
