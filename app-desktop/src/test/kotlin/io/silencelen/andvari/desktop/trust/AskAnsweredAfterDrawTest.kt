@file:OptIn(InternalComposeUiApi::class)

package io.silencelen.andvari.desktop.trust

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Surface
import androidx.compose.ui.InternalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asComposeCanvas
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.platform.PlatformContext
import androidx.compose.ui.scene.CanvasLayersComposeScene
import androidx.compose.ui.scene.ComposeSceneContext
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsOwner
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getAllSemanticsNodes
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import io.silencelen.andvari.core.app.AskState
import io.silencelen.andvari.core.app.LoginInput
import io.silencelen.andvari.core.app.content.FakeVaultContent
import io.silencelen.andvari.core.app.fake.FakeDesktopAppApi
import io.silencelen.andvari.core.app.fake.FakeScene
import io.silencelen.andvari.core.app.fake.FakeScenes
import io.silencelen.andvari.desktop.AndvariDesktopTheme
import io.silencelen.andvari.desktop.ThemeMode
import java.awt.EventQueue
import java.util.concurrent.ConcurrentLinkedQueue
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.jetbrains.skia.Surface as SkiaSurface
import kotlin.coroutines.CoroutineContext
import kotlin.test.Test
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * The ask a Show on an item's password raises, answered with the right master password, goes from the app interface
 * and from the window, and the password is drawn: answered at once (before the window draws the ask), answered through
 * the app interface after the window drew it, and answered in the drawn ask itself as a person does.
 */
class AskAnsweredAfterDrawTest {
    private val edit = UiText.ph(Placeholder.ITEM_EDIT_BUTTON).shown()
    private val askField = UiText.ph(Placeholder.ASK_PASSWORD_FIELD).shown()
    private val askConfirm = UiText.ph(Placeholder.ASK_CONFIRM).shown()

    @Test
    fun anAskAnsweredThroughTheAppInterfaceAfterTheWindowDrewItGoes() {
        window { w ->
            pressShowOnFirst(w)
            settleUntilAskDrawn(w)
            val before = w.api.snapshot.ask
            w.api.answerAskWithPassword(FakeScenes.PASSWORD.toCharArray())
            val rightAfter = w.api.snapshot.ask
            w.model.onSnapshot(w.api.snapshot)
            expectAnsweredAndShown(w, "answered through the app interface after the draw (the ask before the answer: $before; right after it: $rightAfter)")
        }
    }

    @Test
    fun anAskAnsweredAtOnceBeforeTheWindowDrawsItGoes() {
        window { w ->
            pressShowOnFirst(w)
            val before = w.api.snapshot.ask
            assertTrue(before is AskState.Asking, "a Show on $FIRST's password asks first: $before")
            w.api.answerAskWithPassword(FakeScenes.PASSWORD.toCharArray())
            val rightAfter = w.api.snapshot.ask
            w.model.onSnapshot(w.api.snapshot)
            expectAnsweredAndShown(w, "answered at once (the ask before the answer: $before; right after it: $rightAfter)")
        }
    }

    @Test
    fun anAskAnsweredInTheWindowAfterItWasDrawnGoes() {
        window { w ->
            pressShowOnFirst(w)
            settleUntilAskDrawn(w)
            val before = w.api.snapshot.ask
            w.enter(askField, FakeScenes.PASSWORD)
            w.settle("the ask's $askConfirm offered once the password is typed") { w.offered(askConfirm) }
            w.open(askConfirm)
            val rightAfter = w.api.snapshot.ask
            expectAnsweredAndShown(w, "answered in the drawn ask after the draw (the ask before the answer: $before; right after it: $rightAfter)")
        }
    }

    private fun askDrawn(lines: List<String>): Boolean = lines.any { askField in it } || askConfirm in lines

    private fun pressShowOnFirst(w: AskAnsweredAfterDrawWindow) {
        w.open(FIRST)
        w.settle("$FIRST's page") { l -> FIRST in l && edit in l && l.any { FIRST_USER in it } }
        val eye = assertNotNull(w.eyes().firstOrNull { it.startsWith(SHOW) }, "$FIRST's page offers Show on its password: ${w.eyes()}")
        w.open(eye)
    }

    private fun settleUntilAskDrawn(w: AskAnsweredAfterDrawWindow) {
        assertTrue(w.api.snapshot.ask is AskState.Asking, "a Show on $FIRST's password asks first: ${w.api.snapshot.ask}")
        w.settle("the ask drawn over $FIRST's page ($askField, $askConfirm)") { askDrawn(it) }
    }

    /** Lets the window draw what the answer changed, then names whatever of the ask stayed. */
    private fun expectAnsweredAndShown(w: AskAnsweredAfterDrawWindow, how: String) {
        repeat(5) { w.frames() }
        w.settle("the window after the answer") { true }
        val lines = w.shown()
        val ask = w.api.snapshot.ask
        val askLeft = lines.filter { askField in it || it == askConfirm }
        val stayed = listOfNotNull(
            ask?.let { "the app interface still asks ($it)" },
            askLeft.takeIf { it.isNotEmpty() }?.let { "the ask's words are still drawn ($it)" },
            "$FIRST's password is not drawn".takeIf { lines.none { FIRST_PASSWORD in it } },
        )
        assertTrue(stayed.isEmpty(), "$how: $stayed; drawn: $lines")
    }

    /**
     * The steps of [anAskAnsweredThroughTheAppInterfaceAfterTheWindowDrewItGoes] in a window paced as the real desktop
     * window is: its scene and its model run their work later on the AWT event thread, not at once inside the caller, and
     * every frame, read and press happens on that thread. It tells whether the real window's pacing meets the same fault.
     */
    @Test
    fun anAskAnsweredThroughTheAppInterfaceAfterAWindowPacedAsTheRealOneDrewItGoes() {
        window(paced = true) { w ->
            pressShowOnFirst(w)
            settleUntilAskDrawn(w)
            val before = w.api.snapshot.ask
            w.api.answerAskWithPassword(FakeScenes.PASSWORD.toCharArray())
            val rightAfter = w.api.snapshot.ask
            w.model.onSnapshot(w.api.snapshot)
            expectAnsweredAndShown(w, "answered through the app interface after the draw in a window paced as the real one (the ask before the answer: $before; right after it: $rightAfter)")
        }
    }

    /**
     * The ask a Show raises holds the focus in its masked field once it is drawn, so what a person types next lands there and
     * nowhere else: a master password typed into the search box or a list's type-ahead would sit there in plain text. The
     * keys go to the scene as the keyboard sends them, through the focus, never through the field's own setter. The field
     * draws through a password mask, so its EditableText holds the MASKED text (one mask character per character typed and
     * none of the typed ones); it grows by exactly what was typed, and the ask's Confirm is then offered.
     */
    @Test
    fun theDrawnAskHoldsTheFocusInItsMaskedFieldAndWhatIsTypedLandsThereOnly() {
        window { w -> expectFocusInTheMaskedFieldAndTypingThereOnly(w, "in the window") }
    }

    /**
     * The steps of [theDrawnAskHoldsTheFocusInItsMaskedFieldAndWhatIsTypedLandsThereOnly] in a window paced as the real
     * desktop window is: the focus the ask asks for is posted to the AWT event thread, as the real window's is.
     */
    @Test
    fun theDrawnAskInAWindowPacedAsTheRealOneHoldsTheFocusInItsMaskedFieldAndWhatIsTypedLandsThereOnly() {
        window(paced = true) { w -> expectFocusInTheMaskedFieldAndTypingThereOnly(w, "in the window paced as the real one") }
    }

    /**
     * Opens [FIRST], presses Show, and once the ask is drawn: the one node holding the focus is the node marked as a
     * password; then [TYPED] typed with keys lands in that node alone (every other node's Text and EditableText compared,
     * node by node, with what it held before), its masked text grows by the typed length, and the ask's Confirm is offered.
     */
    private fun expectFocusInTheMaskedFieldAndTypingThereOnly(w: AskAnsweredAfterDrawWindow, where: String) {
        pressShowOnFirst(w)
        settleUntilAskDrawn(w)
        val before = w.read()
        val focused = before.filter { it.focused }
        val field = assertNotNull(
            focused.singleOrNull()?.takeIf { it.password },
            "$where, once the ask is drawn the focus is in its masked field (the nodes marked as a password: ${before.filter { it.password }}); " +
                "the focus is in: ${if (focused.isEmpty()) "nothing" else focused.toString()}",
        )
        w.type(TYPED)
        w.settle("the ask after typing") { true }
        val after = w.read()
        val was = before.associateBy { it.key }
        fun gained(n: AskTypingNode): List<Char> =
            TYPED.toSet().filter { c -> n.words.count { it == c } > was[n.key]?.words.orEmpty().count { it == c } }
        val elsewhere = after.filter { it.key != field.key }
            .mapNotNull { n -> gained(n).takeIf { it.isNotEmpty() }?.let { "$n gained $it (before: ${was[n.key] ?: "not there"})" } }
        val fieldAfter = after.firstOrNull { it.key == field.key }
        val grew = fieldAfter?.editable?.let { it.length - field.editable.orEmpty().length }
        val offered = w.offeredNames()
        val wrong = listOfNotNull(
            elsewhere.takeIf { it.isNotEmpty() }?.let { "typed characters landed outside the masked field: $it" },
            "the masked field grew by $grew characters, not ${TYPED.length} (before: $field; after: ${fieldAfter ?: "gone"})".takeIf { grew != TYPED.length },
            "the masked field holds typed characters, not the mask (after: $fieldAfter)".takeIf { fieldAfter?.editable.orEmpty().any { it in TYPED } },
            "the ask's $askConfirm is not offered after typing (offered: $offered)".takeIf { askConfirm !in offered },
        )
        assertTrue(wrong.isEmpty(), "$where, typing \"$TYPED\" once the ask is drawn: $wrong")
    }

    /** A window of 1600 x 1000 pixels with the three logins listed, paced as the real window when [paced], handed to [body], then closed. */
    private fun <T> window(paced: Boolean = false, body: (AskAnsweredAfterDrawWindow) -> T): T {
        val w = AskAnsweredAfterDrawWindow(1600, 1000, SEEDED, paced)
        try {
            w.settle("the vault list") { l -> listOf(FIRST, SECOND, THIRD).all { it in l } }
            return body(w)
        } finally {
            w.close()
        }
    }

    private companion object {
        const val FIRST = "Book club"
        const val FIRST_USER = "reader-book-17"
        const val FIRST_PASSWORD = "Seed-Book-Lantern-Quartz-58"
        const val SECOND = "Water and power"
        const val THIRD = "Garden shop"
        val SEEDED = listOf(
            LoginInput(FIRST, FIRST_USER, FIRST_PASSWORD, listOf("https://club.example"), "", "", false),
            LoginInput(SECOND, "payer-water-24", "Seed-Water-Pinecone-Harbor-24", listOf("https://water.example"), "", "", false),
            LoginInput(THIRD, "grower-garden-31", "Seed-Garden-Meadow-Ember-31", listOf("https://garden.example"), "", "", false),
        )

        /** The start of an eye button's name while its value is hidden ("Show Password"). */
        val SHOW = UiText.ph(Placeholder.SHOW_FIELD_NAMED, "").shown().trim() + " "

        /** What a person types into the drawn ask: letters (two capitals) and digits, none of them in the window before. */
        const val TYPED = "Kq7zW3"
    }
}

/** A signed-in account whose personal vault holds [logins], saved and synced before any window opens; its ask takes [FakeScenes.PASSWORD]. */
private fun askSeededAccount(logins: List<LoginInput>): FakeDesktopAppApi {
    val api = FakeScenes.desktopAt(FakeScene.VAULTS)
    val content = assertNotNull(api.fakeContent, "the vault is open")
    runBlocking {
        for (login in logins) content.saveLogin(null, login, FakeVaultContent.PERSONAL_VAULT_ID)
        content.syncQuietly()
    }
    return api
}

/**
 * The vault window, drawn off screen in the light theme at [widthPx] x [heightPx] pixels, with its fake app interface at hand.
 * When [paced], it is paced as the real desktop window is: the scene and the model run their work on the AWT event thread,
 * always later rather than at once inside the caller, and every frame, read, press and typing happens on that thread.
 * Otherwise the scene's work runs on the test's own thread alone ([TestThreadLater]): at once when the test's thread
 * starts it, at the next frame when another thread hands it over, so no other thread draws while a key is sent or the
 * window is read.
 */
private class AskAnsweredAfterDrawWindow(widthPx: Int, private val heightPx: Int, seeded: List<LoginInput>, private val paced: Boolean = false) {
    val api: FakeDesktopAppApi = askSeededAccount(seeded)
    val model = TrustModel(api, CoroutineScope(if (paced) SwingMain else Dispatchers.Unconfined), { 0L }).also { it.onSnapshot(api.snapshot) }
    private val owners = LinkedHashSet<SemanticsOwner>()
    private val platform = object : PlatformContext by PlatformContext.Empty {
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
    private val later = TestThreadLater(Thread.currentThread())
    private val scene = onThread {
        CanvasLayersComposeScene(
            Density(1f),
            LayoutDirection.Ltr,
            IntSize(widthPx, heightPx),
            if (paced) AwtThreadLater else later,
            object : ComposeSceneContext {
                override val platformContext: PlatformContext = platform
            },
            {},
        )
    }
    private val surface = SkiaSurface.makeRasterN32Premul(widthPx, heightPx)
    private var t = 0L

    init {
        onThread {
            scene.setContent {
                AndvariDesktopTheme(ThemeMode.Light) { Surface { Column(Modifier.fillMaxSize()) { TrustApp(model, null, "log") } } }
            }
        }
    }

    fun frames() = onThread {
        repeat(4) {
            // The scene's work other threads handed over since the last frame, done here on the test's thread (none when paced).
            later.run()
            t += 50_000_000L
            surface.canvas.clear(0)
            scene.render(surface.canvas.asComposeCanvas(), t)
        }
    }

    private fun nodes(merged: Boolean): List<SemanticsNode> = owners.toList().flatMap { it.getAllSemanticsNodes(mergingEnabled = merged) }

    /** Every line of text inside the window now, top first. */
    fun shown(): List<String> = onThread {
        nodes(merged = false)
            .filter { it.boundsInRoot.let { b -> b.width > 0f && b.height > 0f && b.top < heightPx && b.bottom > 0f } }
            .mapNotNull { n -> textOf(n)?.let { n.boundsInRoot.top to it } }
            .sortedBy { it.first }
            .map { it.second }
    }

    /** The words and names of everything a click would act on now: clickable and not disabled. */
    fun offeredNames(): List<String> = onThread {
        nodes(merged = true)
            .filter { it.config.getOrNull(SemanticsActions.OnClick) != null && it.config.getOrNull(SemanticsProperties.Disabled) == null }
            .flatMap { n -> n.config.getOrNull(SemanticsProperties.Text).orEmpty().map { it.text } + n.config.getOrNull(SemanticsProperties.ContentDescription).orEmpty() }
    }

    fun offered(name: String): Boolean = name in offeredNames()

    /** The names of the eye buttons now drawn ("Show Password" while hidden, "Hide Password" while shown). */
    fun eyes(): List<String> = onThread {
        val hide = UiText.ph(Placeholder.HIDE_FIELD_NAMED, "").shown().trim() + " "
        val show = UiText.ph(Placeholder.SHOW_FIELD_NAMED, "").shown().trim() + " "
        nodes(merged = true)
            .filter { it.config.getOrNull(SemanticsActions.OnClick) != null }
            .flatMap { it.config.getOrNull(SemanticsProperties.ContentDescription).orEmpty() }
            .filter { it.startsWith(show) || it.startsWith(hide) }
    }

    /** Opens what shows [name], as a click on it does: the row or button whose words are [name], else the icon it names. */
    fun open(name: String) {
        onThread {
            val clickable = nodes(merged = true).filter { it.config.getOrNull(SemanticsActions.OnClick) != null }
            val target = clickable.firstOrNull { n -> n.config.getOrNull(SemanticsProperties.Text).orEmpty().any { it.text == name } }
                ?: clickable.firstOrNull { n -> n.config.getOrNull(SemanticsProperties.ContentDescription).orEmpty().any { it == name } }
            assertNotNull(assertNotNull(target, "something to click that shows $name").config[SemanticsActions.OnClick].action).invoke()
        }
    }

    /** Types [text] into the field labelled [label] through its SetText action (the last field drawn when none is). */
    fun enter(label: String, text: String) {
        onThread {
            val fields = nodes(merged = true).filter { it.config.getOrNull(SemanticsActions.SetText) != null }
            val field = fields.firstOrNull { n -> n.config.getOrNull(SemanticsProperties.Text).orEmpty().any { label in it.text } } ?: fields.lastOrNull()
            assertNotNull(assertNotNull(field, "a field for $label, among ${fields.size} text fields").config[SemanticsActions.SetText].action).invoke(AnnotatedString(text))
        }
    }

    /** Every node now (unmerged), keyed by its layer and id: whether it holds the focus, whether it is marked a password, its words. */
    fun read(): List<AskTypingNode> = onThread {
        owners.toList().flatMap { o ->
            o.getAllSemanticsNodes(mergingEnabled = false).map { n ->
                AskTypingNode(
                    "${System.identityHashCode(o)}/${n.id}",
                    n.config.getOrNull(SemanticsProperties.Focused) == true,
                    SemanticsProperties.Password in n.config,
                    n.config.getOrNull(SemanticsProperties.Text).orEmpty().joinToString("\n") { it.text },
                    n.config.getOrNull(SemanticsProperties.EditableText)?.text,
                    n.config.getOrNull(SemanticsProperties.ContentDescription).orEmpty(),
                )
            }
        }
    }

    private val keySource = javax.swing.JPanel()

    /**
     * Types [text] as a person does at the keyboard: for each character its key pressed, typed and let go, sent to the scene
     * as the window hands keys to it (the AWT event beside each part, Shift held for a capital), so it lands wherever the
     * focus is and never through a field's own setter. Only the characters [TYPING_KEYS] names.
     */
    @OptIn(InternalComposeUiApi::class)
    fun type(text: String) {
        for (c in text) {
            val key = assertNotNull(TYPING_KEYS[c.lowercaseChar()], "a key for \"$c\" (the keys known here: ${TYPING_KEYS.keys})")
            val vk = java.awt.event.KeyEvent.getExtendedKeyCodeForChar(c.uppercaseChar().code)
            val shift = c.isUpperCase()
            val mods = if (shift) java.awt.event.KeyEvent.SHIFT_DOWN_MASK else 0
            onThread {
                fun send(id: Int, type: KeyEventType, code: Int) {
                    val awt = java.awt.event.KeyEvent(keySource, id, System.currentTimeMillis(), mods, code, c)
                    scene.sendKeyEvent(KeyEvent(key = key, type = type, codePoint = c.code, isShiftPressed = shift, nativeEvent = awt))
                }
                send(java.awt.event.KeyEvent.KEY_PRESSED, KeyEventType.KeyDown, vk)
                send(java.awt.event.KeyEvent.KEY_TYPED, KeyEventType.Unknown, java.awt.event.KeyEvent.VK_UNDEFINED)
                send(java.awt.event.KeyEvent.KEY_RELEASED, KeyEventType.KeyUp, vk)
            }
            frames()
        }
    }

    /** Waits until the window draws what a change made. */
    fun settle(what: String, ready: (List<String>) -> Boolean) =
        Settle.screen(what, { frames() }, { shown() }, { onThread { scene.hasInvalidations() || later.waiting } }, ready)

    fun close() = onThread { scene.close() }

    /** Runs [body] on the AWT event thread and hands back what it gave (or threw) when [paced]; otherwise runs it here at once. */
    private fun <T> onThread(body: () -> T): T {
        if (!paced || EventQueue.isDispatchThread()) return body()
        var result: Result<T>? = null
        EventQueue.invokeAndWait { result = runCatching(body) }
        return assertNotNull(result, "the AWT event thread ran the window's step").getOrThrow()
    }

    private fun textOf(n: SemanticsNode): String? =
        (n.config.getOrNull(SemanticsProperties.Text).orEmpty() + listOfNotNull(n.config.getOrNull(SemanticsProperties.EditableText)))
            .joinToString(" ") { it.text }.takeIf { it.isNotBlank() }
}

/** The keys [AskAnsweredAfterDrawWindow.type] presses, by the character they type in lower case (a capital adds Shift). */
private val TYPING_KEYS = mapOf('k' to Key.K, 'q' to Key.Q, 'w' to Key.W, 'z' to Key.Z, '3' to Key.Three, '7' to Key.Seven)

/** One node of the window (unmerged semantics) as read at one moment, keyed by its layer and its id. */
private data class AskTypingNode(val key: String, val focused: Boolean, val password: Boolean, val text: String, val editable: String?, val names: List<String>) {
    /** Its Text and EditableText together. */
    val words: String get() = text + "\n" + editable.orEmpty()

    override fun toString() = "[$key" + (if (password) " password" else "") + (if (focused) " focused" else "") +
        " text=\"$text\" editable=" + (editable?.let { "\"$it\"" } ?: "none") + " names=$names]"
}

/**
 * Runs what it is given on the AWT event thread, always later and in order, never at once inside the caller: the pacing of
 * the real desktop window, whose scene runs its work on that thread as `Dispatchers.Swing` does (that module is not on this
 * app's class path, so the test posts to the thread itself).
 */
private object AwtThreadLater : CoroutineDispatcher() {
    override fun dispatch(context: CoroutineContext, block: Runnable) = EventQueue.invokeLater(block)
}

/**
 * Runs the scene's work on the test's own thread alone. What the test's thread starts (a key, a press, a frame and the
 * effects it runs) goes on at once inside the caller, as with Dispatchers.Unconfined. What another thread hands over waits
 * until the window's next frame, when the test's thread runs it, in order. Compose's global snapshot manager hands a
 * change on from the AWT event thread, and a delay ends on the coroutines' timer thread: at once there, the scene's work
 * would run on those threads while the test's thread sends a key or reads the window. With this, one thread does all of
 * the scene's work, as the real window's one thread does.
 */
private class TestThreadLater(private val testThread: Thread) : CoroutineDispatcher() {
    private val queued = ConcurrentLinkedQueue<Runnable>()

    /** Whether work handed over on another thread waits for the next frame. */
    val waiting: Boolean get() = queued.isNotEmpty()

    /** At once on the test's own thread, as Dispatchers.Unconfined is; queued when handed over on any other thread. */
    override fun isDispatchNeeded(context: CoroutineContext): Boolean = Thread.currentThread() !== testThread

    override fun dispatch(context: CoroutineContext, block: Runnable) {
        queued.add(block)
    }

    /** Runs the work queued now, and what it queues in turn, up to 10000 pieces; anything past that waits for the next frame. */
    fun run() {
        repeat(10_000) { (queued.poll() ?: return).run() }
    }
}
