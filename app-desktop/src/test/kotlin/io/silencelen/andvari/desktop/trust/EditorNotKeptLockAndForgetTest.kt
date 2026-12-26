package io.silencelen.andvari.desktop.trust

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.ui.InternalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asComposeCanvas
import androidx.compose.ui.platform.PlatformContext
import androidx.compose.ui.scene.CanvasLayersComposeScene
import androidx.compose.ui.scene.ComposeSceneContext
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsOwner
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getAllSemanticsNodes
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import io.silencelen.andvari.core.app.AppPhase
import io.silencelen.andvari.core.app.AppSnapshot
import io.silencelen.andvari.core.app.AskAgainApi
import io.silencelen.andvari.core.app.AskNotice
import io.silencelen.andvari.core.app.CopyKey
import io.silencelen.andvari.core.app.DesktopAppApi
import io.silencelen.andvari.core.app.EntryScreen
import io.silencelen.andvari.core.app.FirstRunNotice
import io.silencelen.andvari.core.app.PlainResult
import io.silencelen.andvari.core.app.engine.AppEngine
import io.silencelen.andvari.core.app.engine.EngineDesktopAppApi
import io.silencelen.andvari.core.client.JsonDeviceState
import io.silencelen.andvari.core.client.net.WireResult
import io.silencelen.andvari.core.client.onboard.FakeInstance
import io.silencelen.andvari.core.client.session.BearerTransport
import io.silencelen.andvari.core.model.wire.WireError
import io.silencelen.andvari.core.model.wire.WireErrors
import io.silencelen.andvari.desktop.AndvariDesktopTheme
import io.silencelen.andvari.desktop.ThemeMode
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.jetbrains.skia.Surface as SkiaSurface
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The server ends the session while a new item's editor holds changes not saved, over the shared code's real engine on
 * this computer's stores. The lock card says the changes were not kept: its own paragraph 8 dp under the end's line, in
 * the plain color, centered like it, and above the line after five wrong answers where that stands too. Drawn with the
 * window on show it is reported once, so the next content and the next lock say nothing; drawn while the window is away
 * it is reported only once the window comes back. Forget this server after such an end: the first screen says its own
 * line, alone with its Dismiss, or as the second paragraph of the notice standing there, under that notice's one
 * Dismiss.
 */
internal class EditorNotKeptLockAndForgetTest : RestoreTestKit() {
    private companion object {
        const val WIDTH = 900
        const val HEIGHT = 2400
    }

    private val paragraph = UiText.of(CopyKey.EDITOR_NOT_KEPT).shown()
    private val dismiss = UiText.ph(Placeholder.DISMISS).shown()

    /** The real engine's interface, counting each report that the lock card's paragraph was shown. */
    private class Counting(private val inner: EngineDesktopAppApi) : DesktopAppApi by inner, AskAgainApi by inner {
        var shown = 0

        override fun editorNotKeptShown() {
            shown++
            inner.editorNotKeptShown()
        }
    }

    private class Bed(val w: World, val api: Counting)

    /**
     * Alice signed up with Keep me signed in, the window's model over [Counting]; a new item's editor holds typing, then
     * the server ends the session as a server does: the token it handed is refused, and so is the one refresh after it.
     * The vault's next contact with the server meets that end, with the editor still open: the lock screen that follows.
     */
    private fun endedWhileEditing(name: String): Bed {
        val instance = FakeInstance(crypto)
        val server = KitServer(instance)
        val dir = newDir("editor-not-kept-$name")
        val home = DesktopHome(dir, NoKeyStore, log = {}, keyStorePause = {})
        val transport = BearerTransport(mapOf(instance.origin to server))
        val engine = EngineDesktopAppApi(
            AppEngine(
                platform = TrustSeam.desktopPlatform(), deviceName = "test", transport = transport,
                state = JsonDeviceState(home.stateFile()), secure = JsonDeviceState(home.secureFile), requestStore = JsonDeviceState(home.requestFile),
                crypto = crypto, clock = { instance.now }, baked = null, storeBuild = false, stores = null,
                main = Dispatchers.Unconfined, work = Dispatchers.Unconfined,
                cacheFiles = home.cacheFiles, contentStores = home.content.stores, keepsAtRest = home::keepsAtRest,
            ),
        )
        home.consentWithdrawn = engine::atRestConsentChanged
        val api = Counting(engine)
        val m = TrustModel(api, CoroutineScope(Dispatchers.Unconfined), { 0L }, HomeSignInKeeping(home), faultLog = keptFaultLog)
        m.start()
        m.onSnapshot(engine.snapshot)
        val w = World(server, engine, m, home, dir, instance)
        runBlocking { signUp(engine, instance) }
        m.onSnapshot(engine.snapshot)
        keepOn(w)
        val c = assertNotNull(m.content.value, "the bed: the vault is open")
        c.openAttachmentDraft(null)
        c.editorUnsaved(true)
        assertNotNull(c.state.attachmentDraft, "the bed: an editor is open")
        // The server ends the session as it does in use: the tokens it handed are refused, and so is the refresh that
        // follows. A refused refresh is what ends a session in the shared code; a sync refused behind this transport is
        // not refreshed, so it ends nothing. The vault's next sync meets the end, which closes the vault under that sync:
        // whatever the sync itself answers or throws is not this test's.
        assertTrue(transport.sent.any { it.bearer != null }, "the bed: the server was sent this session's token")
        transport.expired += transport.sent.mapNotNull { it.bearer }
        transport.refreshAnswer = { WireResult.Refused(401, WireError(WireErrors.SESSION_REVOKED, "the server ended the session")) }
        runBlocking { runCatching { c.refresh() } }
        transport.refreshAnswer = null
        m.onSnapshot(engine.snapshot)
        val locked = assertNotNull(engine.snapshot.locked, "the bed: the lock screen follows the server's end (on ${engine.snapshot.phase})")
        assertTrue(locked.signedOutByServer, "the bed: the server ended the session")
        assertTrue(locked.editorNotKept, "the bed: the shared code says the editor's changes were not kept")
        assertEquals(0, api.shown, "the bed: nothing reported before anything is drawn")
        return Bed(w, api)
    }

    /** The whole app drawn over [w]'s model, read and pressed as a person would. */
    private fun <T> app(w: World, block: (Drawn) -> T): T {
        val d = Drawn { TrustApp(w.m, null, "log") }
        try {
            return block(d)
        } finally {
            d.close()
        }
    }

    /** One line of text as drawn: its place, color and alignment. */
    private class Line(val top: Float, val bottom: Float, val text: String, val color: Color?, val align: TextAlign?)

    /** [content] in the desktop's light theme, read line by line with each line's color and alignment. */
    @OptIn(InternalComposeUiApi::class)
    private class Window(content: @Composable () -> Unit) : AutoCloseable {
        private val owners = LinkedHashSet<SemanticsOwner>()
        var scheme: ColorScheme? = null
        private val scene = CanvasLayersComposeScene(
            Density(1f), LayoutDirection.Ltr, IntSize(WIDTH, HEIGHT), Dispatchers.Unconfined,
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
        private val surface = SkiaSurface.makeRasterN32Premul(WIDTH, HEIGHT)
        private var t = 0L

        init {
            scene.setContent {
                AndvariDesktopTheme(ThemeMode.Light) {
                    scheme = MaterialTheme.colorScheme
                    Surface { Column(Modifier.fillMaxSize()) { content() } }
                }
            }
        }

        /** Every line of text drawn now, top to bottom. */
        fun lines(): List<Line> {
            Settle.windowThread("EditorNotKeptLockAndForgetTest.Window")
            repeat(4) {
                t += 50_000_000L
                surface.canvas.clear(0)
                scene.render(surface.canvas.asComposeCanvas(), t)
            }
            return owners.toList().flatMap { it.getAllSemanticsNodes(mergingEnabled = false) }
                .filter { it.boundsInRoot.let { b -> b.width > 0f && b.height > 0f } }
                .mapNotNull { n ->
                    val text = (n.config.getOrNull(SemanticsProperties.Text).orEmpty() + listOfNotNull(n.config.getOrNull(SemanticsProperties.EditableText)))
                        .joinToString(" ") { it.text }.takeIf { it.isNotBlank() } ?: return@mapNotNull null
                    val results = ArrayList<TextLayoutResult>()
                    val style = n.config.getOrNull(SemanticsActions.GetTextLayoutResult)?.action?.let { get -> if (get(results)) results.firstOrNull()?.layoutInput?.style else null }
                    Line(n.boundsInRoot.top, n.boundsInRoot.bottom, text, style?.color, style?.textAlign)
                }
                .sortedBy { it.top }
        }

        override fun close() = scene.close()
    }

    private fun List<Line>.one(text: String, what: String): Line {
        val found = filter { it.text == text }
        assertEquals(1, found.size, "$what: ${map { it.text }}")
        return found.single()
    }

    private fun assertEightApart(upper: Line, lower: Line, what: String) {
        val gap = lower.top - upper.bottom
        assertTrue(abs(gap - 8f) <= 1f, "$what: 8 dp apart (within 1), not $gap: \"${upper.text}\" ends at ${upper.bottom}, \"${lower.text}\" starts at ${lower.top}")
    }

    @Test
    fun theLockCardSaysItUnderTheEndsLine_8dpUnder_inThePlainColour_centredLikeIt() {
        val b = endedWhileEditing("under")
        val s = b.w.api.snapshot
        val end = serverEndText(s).shown()
        Window { LockScreen(b.w.m, s, assertNotNull(s.locked)) }.use { win ->
            val lines = win.lines()
            val scheme = assertNotNull(win.scheme, "the bed: the theme composed")
            val endLine = assertNotNull(lines.singleOrNull { it.text == end }, "the bed: the lock card draws the end's line once: ${lines.map { it.text }}")
            assertEquals(scheme.onSurfaceVariant, endLine.color, "the bed: the end's line is in the quiet color")
            val p = lines.one(paragraph, "the lock card says the editor's changes were not kept, once")
            assertEquals(lines.indexOf(endLine) + 1, lines.indexOf(p), "the paragraph stands directly under the end's line: ${lines.map { it.text }}")
            assertEightApart(endLine, p, "the end's line, then the paragraph")
            assertEquals(scheme.onSurface, p.color, "the paragraph is in the plain color")
            assertNotEquals(endLine.color, p.color, "the paragraph is not in the end line's quiet color")
            assertEquals(TextAlign.Center, p.align, "the paragraph is centered")
            assertEquals(endLine.align, p.align, "the paragraph is aligned like the end's line")
        }
    }

    @Test
    fun withTheFiveWrongLineToo_theEndsLineThenTheParagraphThenTheFiveWrongLine_8dpApart() {
        val b = endedWhileEditing("five-wrong")
        val ended: AppSnapshot = rebuilt(b.w.api.snapshot, "askNotice" to AskNotice.ASK_LOCKED_AFTER_WRONG_ANSWERS)
        val ask = assertNotNull(askNoticeLine(ended.askNotice), "the bed: the line after five wrong answers has words").shown()
        val end = serverEndText(ended).shown()
        Window { LockScreen(b.w.m, ended, assertNotNull(ended.locked)) }.use { win ->
            val lines = win.lines()
            val endLine = assertNotNull(lines.singleOrNull { it.text == end }, "the bed: the lock card draws the end's line once: ${lines.map { it.text }}")
            val askLine = assertNotNull(lines.singleOrNull { it.text == ask }, "the bed: the lock card draws the line after five wrong answers once: ${lines.map { it.text }}")
            val p = lines.one(paragraph, "the lock card says the editor's changes were not kept beside the five-wrong line, once")
            val order = lines.map { it.text }
            assertEquals(listOf(end, paragraph, ask), order.subList(order.indexOf(end), order.indexOf(end) + 3), "the end's line, the paragraph, the line after five wrong answers: $order")
            assertEightApart(endLine, p, "the end's line, then the paragraph")
            assertEightApart(p, askLine, "the paragraph, then the line after five wrong answers")
        }
    }

    @Test
    fun drawnInFront_itIsReportedOnce_andTheNextContentAndTheNextLockSayNothing() {
        val b = endedWhileEditing("once")
        app(b.w) { d ->
            // The first showing: the positive control for the absences below.
            assertTrue(paragraph in d.lines(), "the lock card says the editor's changes were not kept: ${d.lines()}")
            assertEquals(1, b.api.shown, "drawn with the window on show: reported once")
            d.lines()
            assertEquals(1, b.api.shown, "frames drawn again report nothing more")
        }
        unlock(b.w)
        val next = assertNotNull(b.w.m.content.value, "the bed: the copy opens to read after the server's end")
        assertTrue(next.state.editorEnds.isEmpty(), "reported shown by the lock card, the next content does not say it again: ${next.state.editorEnds}")
        lock(b.w)
        assertFalse(assertNotNull(b.w.api.snapshot.locked, "the bed: locked again").editorNotKept, "the next lock screen does not carry it")
        val end = serverEndText(b.w.api.snapshot).shown()
        app(b.w) { d ->
            val lines = d.lines()
            assertTrue(end in lines, "the bed: the next lock card draws the end's line: $lines")
            assertFalse(paragraph in lines, "the next lock card does not say it again: $lines")
        }
        assertEquals(1, b.api.shown, "one report in all")
    }

    @Test
    fun drawnWhileTheWindowIsAway_itIsReportedOnlyWhenTheWindowComesBack_once() {
        val b = endedWhileEditing("came-back")
        b.w.m.wentAway()
        app(b.w) { d ->
            assertTrue(paragraph in d.lines(), "the lock card draws the paragraph while the window is away too: ${d.lines()}")
            assertEquals(0, b.api.shown, "drawn while the window is away: not reported")
            b.w.m.cameBack()
            assertTrue(paragraph in d.lines(), "the paragraph still stands as the window comes back: ${d.lines()}")
            assertEquals(1, b.api.shown, "the window back with the paragraph standing: reported once")
            d.lines()
            assertEquals(1, b.api.shown, "frames drawn again report nothing more")
        }
        assertEquals(1, b.api.shown, "one report in all")
    }

    @Test
    fun drawnWhileTheWindowIsAway_neverBack_itIsNotReported_andTheNextContentSaysIt() {
        val b = endedWhileEditing("away")
        b.w.m.wentAway()
        app(b.w) { d ->
            assertTrue(paragraph in d.lines(), "the lock card draws the paragraph while the window is away too: ${d.lines()}")
        }
        assertEquals(0, b.api.shown, "never on show: not reported")
        unlock(b.w)
        val next = assertNotNull(b.w.m.content.value, "the bed: the copy opens to read after the server's end")
        assertEquals(1, next.state.editorEnds.size, "never read in front, never reported: the next content says it: ${next.state.editorEnds}")
    }

    /** [b] forgets its server from the lock screen, as the Forget this server dialog's confirm does: the first screen. */
    private fun forgot(b: Bed): EntryScreen.FirstRun {
        val w = b.w
        val tapped = assertNotNull(w.api.snapshot.instance, "the bed: the server on show")
        runBlocking {
            val r = w.api.instance.forgetServer(tapped)
            if (r != PlainResult.DONE) {
                val check = assertNotNull(w.api.instance.forgetServerCheck(tapped), "the bed: the forget asks first ($r)")
                assertEquals(PlainResult.DONE, w.api.instance.forgetServerConfirmed(check), "the bed: the forget is confirmed")
            }
        }
        w.m.onSnapshot(w.api.snapshot)
        assertEquals(AppPhase.ENTRY, w.api.snapshot.phase, "the bed: at the first screen")
        return assertIs<EntryScreen.FirstRun>(w.api.snapshot.entry, "the bed: on the first screen")
    }

    @Test
    fun forgetThisServerAfterSuchAnEnd_theFirstScreenSaysItsLineAlone_andDismissTakesItAway() {
        val b = endedWhileEditing("forget")
        val first = forgot(b)
        val line = assertNotNull(first.editorNotKeptAtForget, "the bed: the shared code hands the first screen the editor's line")
        assertNull(first.notice, "the bed: no other notice stands")
        assertFalse(first.sessionNotConfirmed, "the bed: no other notice stands")
        app(b.w) { d ->
            val lines = d.lines()
            assertEquals(1, lines.count { it == line }, "the first screen says the editor's line once: $lines")
            assertEquals(1, lines.count { it == dismiss }, "one Dismiss: $lines")
            val lineAt = assertNotNull(d.bounds(line))
            val dismissAt = assertNotNull(d.bounds(dismiss))
            assertTrue(dismissAt.top >= lineAt.bottom, "Dismiss stands under the line: line $lineAt, Dismiss $dismissAt")
            assertTrue(d.press(dismiss), "Dismiss is pressed where it is drawn")
            assertFalse(line in d.lines(), "Dismiss took the line away: ${d.lines()}")
        }
        val after = assertIs<EntryScreen.FirstRun>(b.w.api.snapshot.entry, "Dismiss keeps the first screen")
        assertNull(after.editorNotKeptAtForget, "Dismiss cleared the line in the shared code")
    }

    @Test
    fun besideAnotherNoticeOnTheFirstScreen_theLineIsItsSecondParagraph_underOneDismiss() {
        val b = endedWhileEditing("beside")
        val first = forgot(b)
        val line = assertNotNull(first.editorNotKeptAtForget, "the bed: the shared code hands the first screen the editor's line")
        // The notice the server's end leaves there, and the one for a session this computer could not confirm: each
        // stood in beside the line, every other field as the shared code made it.
        val beside = listOf(
            rebuilt(first, "notice" to FirstRunNotice.SIGNED_OUT_BY_SERVER) to firstRunNotice(FirstRunNotice.SIGNED_OUT_BY_SERVER).shown(),
            rebuilt(first, "sessionNotConfirmed" to true) to UiText.of(CopyKey.SESSION_NOT_CONFIRMED).shown(),
        )
        val s = b.w.api.snapshot
        for ((screen, words) in beside) {
            Window { FirstRunScreen(b.w.m, s, screen) }.use { win ->
                val lines = win.lines()
                val notice = assertNotNull(lines.singleOrNull { it.text == words }, "the bed: the first screen draws \"$words\" once: ${lines.map { it.text }}")
                val loss = lines.one(line, "beside \"$words\", the editor's line once")
                val dismissLine = lines.one(dismiss, "beside \"$words\", one Dismiss under both")
                val order = lines.map { it.text }
                assertEquals(listOf(words, line, dismiss), order.subList(order.indexOf(words), order.indexOf(words) + 3), "the notice, its second paragraph, then the one Dismiss: $order")
                assertEightApart(notice, loss, "the notice, then the editor's line")
                assertTrue(dismissLine.top >= loss.bottom, "Dismiss under both: ${loss.bottom}, ${dismissLine.top}")
                assertEquals(assertNotNull(win.scheme, "the bed: the theme composed").onSurface, loss.color, "beside \"$words\", the editor's line in the plain ink")
            }
        }
    }
}
