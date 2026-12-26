@file:OptIn(InternalComposeUiApi::class)

package io.silencelen.andvari.desktop.trust

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Surface
import androidx.compose.ui.InternalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.asComposeCanvas
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.platform.PlatformContext
import androidx.compose.ui.scene.CanvasLayersComposeScene
import androidx.compose.ui.scene.ComposeSceneContext
import androidx.compose.ui.semantics.Role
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
import io.silencelen.andvari.core.app.AskAgainApi
import io.silencelen.andvari.core.app.DesktopAppApi
import io.silencelen.andvari.core.app.LoginInput
import io.silencelen.andvari.core.app.content.FakeVaultContent
import io.silencelen.andvari.core.app.content.VaultContent
import io.silencelen.andvari.core.app.fake.FakeDesktopAppApi
import io.silencelen.andvari.core.app.fake.FakeScene
import io.silencelen.andvari.core.app.fake.FakeScenes
import io.silencelen.andvari.core.client.ItemDoc
import io.silencelen.andvari.core.client.LoginData
import io.silencelen.andvari.desktop.AndvariDesktopTheme
import io.silencelen.andvari.desktop.ThemeMode
import io.silencelen.andvari.desktop.trust.EditorGenerateRig.showing
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.jetbrains.skia.EncodedImageFormat
import org.jetbrains.skia.Surface as SkiaSurface
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlin.test.fail

/**
 * The vault list's one way to make a new item: an outlined button drawn "+ New" and spoken "New item", beside no other
 * add button, that opens a menu of "New login", "New note" and "New card" (each the title of the editor it opens). Ctrl+N
 * opens the same menu and Escape closes it. In the list pane, at every width, the search box comes first, the button on
 * a row of its own next, and the type and sort chips after. The button is disabled while vault health's offer of a new
 * password is saving, its spoken name holds no "+", and its role says it opens a menu. The old keys for "Add note" and
 * "Add card" are gone from the desktop's words.
 */
class NewMenuTest {
    private val save = UiText.ph(Placeholder.ITEM_SAVE).shown()
    private val newPassword = UiText.ph(Placeholder.HEALTH_NEW_PASSWORD).shown()
    private val searchLabel = UiText.ph(Placeholder.VAULT_SEARCH).shown()
    private val allTypes = UiText.ph(Placeholder.TYPE_ALL).shown()

    /** The menu's entries, in order: the titles of the editors they open. */
    private val entries = listOf("login", "note", "card").map { itemEditorTitle(null, it).shown() }

    @Test
    fun theListOffersOneNewButtonAndNoAddButtonsAtEveryWidth() {
        for ((wd, ht) in SIZES) window(wd, ht) { w ->
            val adds = w.addControls()
            assertEquals(1, adds.size, "at ${wd}x$ht the list holds exactly one add control: ${adds.map { it.names }}")
            val c = adds.single()
            assertEquals(NEW_SPOKEN, c.spoken, "at ${wd}x$ht the add control is spoken $NEW_SPOKEN: ${c.names}")
            assertTrue(NEW_DRAWN in w.shown(), "at ${wd}x$ht the add control is drawn $NEW_DRAWN: ${w.shown()}")
            val old = w.clickableNames().filter { it in OLD_ADDS }
            assertTrue(old.isEmpty(), "at ${wd}x$ht no control is named Add, Add note or Add card: $old")
        }
    }

    @Test
    fun pressingNewOpensTheMenuOfTheThreeKindsAndEachEntryOpensItsEditor() {
        for (entry in entries) window(1600, 1000) { w ->
            w.pressNew()
            w.settle("the menu after a press on $NEW_DRAWN") { true }
            assertEquals(entries, w.menuEntries(), "a press on $NEW_DRAWN opens a menu of exactly these, in order")
            w.pickInMenu(entry)
            w.settle("the editor $entry opens") { true }
            assertEquals(emptyList(), w.menuEntries(), "the menu closes once $entry is picked")
            val lines = w.shown()
            assertTrue(entry in lines && save in lines, "$entry opens that kind's new editor, titled $entry: $lines")
        }
    }

    @Test
    fun ctrlNOpensTheSameMenuAndEscapeClosesIt() = window(1600, 1000) { w ->
        // The keyboard in the window, as a person brings it there with Tab.
        w.tabToTheFrame()
        w.press(Key.N, ctrl = true)
        w.settle("Ctrl+N with the list on show") { true }
        assertEquals(entries, w.menuEntries(), "Ctrl+N with the list on show opens the menu of new items; drawn: ${w.shown()}")
        w.press(Key.Escape)
        w.settle("Escape over the menu") { true }
        assertEquals(emptyList(), w.menuEntries(), "Escape closes the menu")
    }

    @Test
    fun newIsDisabledWhileTheHealthOffersSaveRuns() {
        val api = FakeScenes.desktopAt(FakeScene.VAULTS)
        val fake = assertNotNull(api.fakeContent, "bed: the vault is open")
        val x = fake.seed(FakeVaultContent.PERSONAL_VAULT_ID, ItemDoc(type = "login", name = "Bank X1", login = LoginData(username = "ana", password = "old-pw-fake", uris = listOf("https://bank.example"))))
        val held = HeldSave(fake)
        val m = TrustModel(HeldApi(api, held), CoroutineScope(Dispatchers.Unconfined), { 0L }).also { it.onSnapshot(api.snapshot) }
        val d = RestoreTestKit.Drawn { VaultItemsSection(m) }
        try {
            fake.openHealth()
            fake.checkLogin(x)
            assertFalse(runBlocking { fake.recordCheck(x, "bad") } is ActionResult.Failed, "bed: the verdict is recorded")
            assertTrue(newPassword in showing(d, newPassword), "control: the offer is on show: ${d.lines()}")
            held.gate = CompletableDeferred()
            assertTrue(d.press(newPassword), "the offer takes the press")
            assertTrue(NEW_DRAWN in showing(d, NEW_DRAWN), "the list with $NEW_DRAWN is on show while the save runs: ${d.lines()}")
            assertEquals(true, d.disabled(NEW_DRAWN), "$NEW_DRAWN is disabled while the offer's save runs")
            assertNotNull(held.gate).complete(Unit)
            d.lines()
            assertEquals(ActionResult.Ok, held.answers.singleOrNull(), "control: the offer's save was made")
            // This window is one column (900 px): the answered save opens the item in the list's place, so the list and
            // its "+ New" are not on show here. That "+ New" is offered again beside the item is
            // checked in a wide window ([ctrlNWhileNewIsDisabledOpensNothing]).
            val after = d.lines()
            assertTrue("Bank X1" in after && NEW_DRAWN !in after, "in one column the answered save opens the item in the list's place: $after")
        } finally {
            d.close()
        }
    }

    @Test
    fun ctrlNWhileNewIsDisabledOpensNothing() {
        // The held offer's bed of [newIsDisabledWhileTheHealthOffersSaveRuns], drawn in a wide window of the app so the
        // keyboard can be brought to the vault page.
        val api = FakeScenes.desktopAt(FakeScene.VAULTS)
        val fake = assertNotNull(api.fakeContent, "bed: the vault is open")
        val x = fake.seed(FakeVaultContent.PERSONAL_VAULT_ID, ItemDoc(type = "login", name = "Bank X1", login = LoginData(username = "ana", password = "old-pw-fake", uris = listOf("https://bank.example"))))
        val held = HeldSave(fake)
        val m = TrustModel(HeldApi(api, held), CoroutineScope(Dispatchers.Unconfined), { 0L }).also { it.onSnapshot(api.snapshot) }
        val w = NewMenuWindow(1600, 1400, m)
        try {
            w.settle("the vault list") { l -> allTypes in l }
            fake.openHealth()
            fake.checkLogin(x)
            assertFalse(runBlocking { fake.recordCheck(x, "bad") } is ActionResult.Failed, "bed: the verdict is recorded")
            w.settle("the offer of a new password") { l -> newPassword in l }
            held.gate = CompletableDeferred()
            assertTrue(w.pressText(newPassword), "the offer takes the press")
            w.settle("the list while the offer's save runs") { l -> NEW_DRAWN in l }
            assertEquals(true, w.disabled(NEW_DRAWN), "control: $NEW_DRAWN is drawn disabled while the offer's save runs: ${w.shown()}")
            w.tabToTheFrame()
            w.press(Key.N, ctrl = true)
            w.settle("Ctrl+N while $NEW_DRAWN is disabled") { true }
            assertEquals(emptyList(), w.menuEntries(), "Ctrl+N while $NEW_DRAWN is disabled opens no menu; drawn: ${w.shown()}")
            // Each new item's editor is titled by its entry, so no entry drawn on any layer is no menu and no new editor.
            val lines = w.shown()
            assertTrue(entries.none { it in lines }, "Ctrl+N while $NEW_DRAWN is disabled draws no menu entry and opens no new item's editor: ${entries.filter { it in lines }} in $lines")
            assertNotNull(held.gate).complete(Unit)
            w.settle("the offer's save answered") { true }
            assertEquals(ActionResult.Ok, held.answers.singleOrNull(), "control: the offer's save was made")
            // Control: the same keys open the menu once the button is offered again, so the keys above reached the page.
            assertEquals(false, w.disabled(NEW_DRAWN), "control: $NEW_DRAWN is offered again beside the item once the save answered: ${w.shown()}")
            w.tabToTheFrame()
            w.press(Key.N, ctrl = true)
            w.settle("Ctrl+N once $NEW_DRAWN is offered again") { true }
            assertEquals(entries, w.menuEntries(), "control: the same keys open the menu once $NEW_DRAWN is offered again; drawn: ${w.shown()}")
        } finally {
            w.close()
        }
    }

    @Test
    fun aVaultThatCannotTakeANewItemOffersNoNewAndCtrlNOpensNothing() {
        // A forked server pin: the vault is readable and nothing can be saved.
        val api = FakeScenes.desktopAt(FakeScene.VAULTS)
        assertNotNull(api.fakeContent, "bed: the vault is open").stopServer()
        val m = TrustModel(api, CoroutineScope(Dispatchers.Unconfined), { 0L }).also { it.onSnapshot(api.snapshot) }
        val w = NewMenuWindow(1600, 1000, m)
        try {
            w.settle("the vault list with nothing to save into") { l -> allTypes in l }
            assertEquals(null, w.newControl()?.names, "a vault that cannot take a new item offers no $NEW_DRAWN: ${w.shown()}")
            w.tabToTheFrame()
            w.press(Key.N, ctrl = true)
            w.settle("Ctrl+N with no $NEW_DRAWN") { true }
            assertEquals(emptyList(), w.menuEntries(), "Ctrl+N with no $NEW_DRAWN opens no menu; drawn: ${w.shown()}")
            val lines = w.shown()
            assertTrue(entries.none { it in lines }, "Ctrl+N with no $NEW_DRAWN draws no menu entry and opens no new item's editor: ${entries.filter { it in lines }} in $lines")
        } finally {
            w.close()
        }
    }

    @Test
    fun searchThenNewOnItsOwnRowThenTheChipsAtEveryWidth() {
        for ((wd, ht) in SIZES) window(wd, ht) { w ->
            val search = assertNotNull(w.searchBounds(searchLabel), "at ${wd}x$ht control: the search box is drawn")
            val button = assertNotNull(w.newControl()?.bounds, "at ${wd}x$ht a control spoken $NEW_SPOKEN or drawn $NEW_DRAWN: ${w.addControls().map { it.names }}")
            val chip = assertNotNull(w.textBounds(allTypes), "at ${wd}x$ht control: the type chip ($allTypes) is drawn")
            assertTrue(button.top >= search.bottom - 1f, "at ${wd}x$ht the search box is above the button, which is not on its row: search $search, button $button")
            assertTrue(chip.top >= button.bottom - 1f, "at ${wd}x$ht the button is above the type chip: button $button, chip $chip")
        }
    }

    @Test
    fun theSpokenNameHoldsNoPlusAndTheRoleSaysItOpensAMenu() = window(1600, 1000) { w ->
        val c = assertNotNull(w.newControl(), "a control spoken $NEW_SPOKEN or drawn $NEW_DRAWN: ${w.addControls().map { it.names }}")
        assertFalse('+' in c.spoken, "the spoken name holds no +: ${c.spoken}")
        assertEquals(Role.DropdownList, c.role, "the role tells a screen reader the button opens a menu")
    }

    @Test
    fun theDesktopsWordsHoldNoAddNoteOrAddCardKey() {
        val f = File("src/main/kotlin/io/silencelen/andvari/desktop/trust/UiText.kt")
        assertTrue(f.isFile, "control: UiText.kt is read from ${f.absolutePath}")
        val text = f.readText()
        val left = listOf("ITEM_ADD_NOTE", "ITEM_ADD_CARD").filter { it in text }
        assertTrue(left.isEmpty(), "UiText.kt no longer holds the keys $left")
    }

    /**
     * Pictures to look at, no assertions of their own: the whole window over the demo vault at every width, in the
     * light and the dark theme, with the "+ New" menu closed and then open (pressed, as the menu's own case presses it), saved
     * to build/desktop-screens/new-menu/<light|dark>-<w>x<h>-<open|closed>.png.
     */
    @Test
    fun picturesOfTheWindowWithTheNewMenuClosedAndOpenAtEveryWidthInBothThemes() {
        val dir = File("build/desktop-screens/new-menu")
        for ((wd, ht) in SIZES) for (theme in listOf(ThemeMode.Light, ThemeMode.Dark)) {
            val name = if (theme == ThemeMode.Dark) "dark" else "light"
            window(wd, ht, theme) { w ->
                w.savePng(File(dir, "$name-${wd}x$ht-closed.png"))
                w.pressNew()
                w.settle("the menu after a press on $NEW_DRAWN") { true }
                w.savePng(File(dir, "$name-${wd}x$ht-open.png"))
            }
        }
    }

    /** A window of [width] x [height] pixels over the demo vault with its list drawn, handed to [body], then closed. */
    private fun <T> window(width: Int, height: Int, theme: ThemeMode = ThemeMode.Light, body: (NewMenuWindow) -> T): T {
        val w = NewMenuWindow(width, height, theme = theme)
        try {
            w.settle("the vault list") { l -> "Amazon" in l && "Google" in l }
            return body(w)
        } finally {
            w.close()
        }
    }

    /** The content with each login save held at [gate] while one is set; each answer kept in [answers]. */
    private class HeldSave(private val inner: VaultContent) : VaultContent by inner {
        var gate: CompletableDeferred<Unit>? = null
        val answers = ArrayList<ActionResult>()

        override suspend fun saveLogin(itemId: String?, input: LoginInput, vaultId: String?): ActionResult {
            gate?.await()
            return inner.saveLogin(itemId, input, vaultId).also { answers += it }
        }
    }

    /** The fake desktop interface with [own] as its open vault's content. */
    private class HeldApi(private val inner: FakeDesktopAppApi, private val own: VaultContent) : DesktopAppApi by inner, AskAgainApi by inner {
        override val content: VaultContent? get() = inner.content?.let { own }
    }

    private companion object {
        /** The two-pane widths and one column. */
        val SIZES = listOf(1600 to 1000, 1100 to 800, 900 to 800)
        const val NEW_DRAWN = "+ New"
        const val NEW_SPOKEN = "New item"
        val OLD_ADDS = setOf("Add", "Add note", "Add card")
    }
}

/** A clickable control: its words and names, what a screen reader says, where it is drawn, its role. */
private class NewMenuControl(val names: List<String>, val spoken: String, val bounds: Rect, val role: Role?)

/**
 * The vault window, drawn off screen in the light theme over the demo vault, as the two-pane cases draw theirs; over
 * [given]'s vault instead when a model is given.
 */
private class NewMenuWindow(
    private val widthPx: Int,
    private val heightPx: Int,
    given: TrustModel? = null,
    private val theme: ThemeMode = ThemeMode.Light,
) {
    val model = given ?: FakeDesktopAppApi().also { DemoVault.build(it) }.let { api ->
        TrustModel(api, CoroutineScope(Dispatchers.Unconfined), { 0L }).also { it.onSnapshot(api.snapshot) }
    }
    private val owners = LinkedHashSet<SemanticsOwner>()
    private val platform = object : PlatformContext by PlatformContext.Empty {
        // The window's size, so that the menu is placed under its button as in the app (the empty context's is zero,
        // which pushes every popup into the corner).
        override val windowInfo: androidx.compose.ui.platform.WindowInfo = object : androidx.compose.ui.platform.WindowInfo {
            override val isWindowFocused: Boolean = true

            @androidx.compose.ui.ExperimentalComposeUiApi
            override val containerSize: IntSize = IntSize(widthPx, heightPx)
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
    private val scene = CanvasLayersComposeScene(
        Density(1f),
        LayoutDirection.Ltr,
        IntSize(widthPx, heightPx),
        Dispatchers.Unconfined,
        object : ComposeSceneContext {
            override val platformContext: PlatformContext = platform
        },
        {},
    )
    private val surface = SkiaSurface.makeRasterN32Premul(widthPx, heightPx)
    private var t = 0L

    init {
        scene.setContent {
            AndvariDesktopTheme(theme) { Surface { Column(Modifier.fillMaxSize()) { TrustApp(model, null, "log") } } }
        }
    }

    fun frames() = repeat(4) {
        t += 50_000_000L
        surface.canvas.clear(0)
        scene.render(surface.canvas.asComposeCanvas(), t)
    }

    /** Draws a few frames and saves the window's raster surface as a PNG at [file]. */
    fun savePng(file: File) {
        frames()
        file.parentFile.mkdirs()
        file.writeBytes(assertNotNull(surface.makeImageSnapshot().encodeToData(EncodedImageFormat.PNG)).bytes)
    }

    private fun nodes(merged: Boolean): List<SemanticsNode> = owners.toList().flatMap { it.getAllSemanticsNodes(mergingEnabled = merged) }

    /** The nodes of the layers drawn over the window (a menu's popup), merged. */
    private fun overNodes(): List<SemanticsNode> = owners.toList().drop(1).flatMap { it.getAllSemanticsNodes(mergingEnabled = true) }

    private fun namesOf(n: SemanticsNode): List<String> =
        n.config.getOrNull(SemanticsProperties.Text).orEmpty().map { it.text } + n.config.getOrNull(SemanticsProperties.ContentDescription).orEmpty()

    /** Every line of text inside the window now, top first. */
    fun shown(): List<String> = nodes(merged = false)
        .filter { it.boundsInRoot.let { b -> b.width > 0f && b.height > 0f && b.top < heightPx && b.bottom > 0f } }
        .mapNotNull { n -> textOf(n)?.let { n.boundsInRoot.top to it } }
        .sortedBy { it.first }
        .map { it.second }

    /** The words and names of everything that takes a click now, disabled or not. */
    fun clickableNames(): List<String> = nodes(merged = true)
        .filter { it.config.getOrNull(SemanticsActions.OnClick) != null }
        .flatMap { namesOf(it) }

    /** Every clickable control named as an add button is, old or new. */
    fun addControls(): List<NewMenuControl> = nodes(merged = true)
        .filter { it.config.getOrNull(SemanticsActions.OnClick) != null }
        .filter { n -> namesOf(n).any { it == "+ New" || it == "New item" || it == "Add" || it == "Add note" || it == "Add card" } }
        .map { n ->
            val described = n.config.getOrNull(SemanticsProperties.ContentDescription).orEmpty()
            val words = n.config.getOrNull(SemanticsProperties.Text).orEmpty().map { it.text }
            NewMenuControl(namesOf(n), (described.ifEmpty { words }).joinToString(" "), n.boundsInRoot, n.config.getOrNull(SemanticsProperties.Role))
        }

    /** The control spoken "New item" or drawn "+ New"; null while there is none. */
    fun newControl(): NewMenuControl? = addControls().firstOrNull { c -> c.spoken == "New item" || "+ New" in c.names }

    /** Presses the new-item control, as a click on it does. */
    fun pressNew() {
        val n = nodes(merged = true).filter { it.config.getOrNull(SemanticsActions.OnClick) != null }
            .firstOrNull { n -> namesOf(n).any { it == "+ New" || it == "New item" } }
        assertNotNull(assertNotNull(n, "a control spoken New item or drawn + New to press; add controls: ${addControls().map { it.names }}").config[SemanticsActions.OnClick].action).invoke()
    }

    /** The clickable entries of a menu drawn over the window, top first; empty while none is open. */
    fun menuEntries(): List<String> = overNodes()
        .filter { it.config.getOrNull(SemanticsActions.OnClick) != null }
        .mapNotNull { n -> n.config.getOrNull(SemanticsProperties.Text).orEmpty().firstOrNull()?.let { n.boundsInRoot.top to it.text } }
        .sortedBy { it.first }
        .map { it.second }

    /** Picks the menu's entry [entry], as a click on it does. */
    fun pickInMenu(entry: String) {
        val n = overNodes().filter { it.config.getOrNull(SemanticsActions.OnClick) != null }
            .firstOrNull { n -> n.config.getOrNull(SemanticsProperties.Text).orEmpty().any { it.text == entry } }
        assertNotNull(assertNotNull(n, "the menu's entry $entry").config[SemanticsActions.OnClick].action).invoke()
    }

    /** Where the search box is drawn: the text field labelled [label], else the topmost text field. */
    fun searchBounds(label: String): Rect? {
        val fields = nodes(merged = true).filter { it.config.getOrNull(SemanticsActions.SetText) != null }
        return (fields.firstOrNull { n -> n.config.getOrNull(SemanticsProperties.Text).orEmpty().any { label in it.text } } ?: fields.minByOrNull { it.boundsInRoot.top })?.boundsInRoot
    }

    /** Whether the control drawn [text] is disabled; null while no line reads [text]. */
    fun disabled(text: String): Boolean? {
        var n: SemanticsNode? = nodes(merged = false).firstOrNull { textOf(it) == text } ?: return null
        while (n != null) {
            if (n.config.contains(SemanticsProperties.Disabled)) return true
            n = n.parent
        }
        return false
    }

    /** Presses what draws [text], as a click on it does (its nearest node that takes a click); false when nothing does. */
    fun pressText(text: String): Boolean {
        var n: SemanticsNode? = nodes(merged = false).firstOrNull { textOf(it) == text } ?: return false
        while (n != null) {
            val click = n.config.getOrNull(SemanticsActions.OnClick)
            if (click != null) return click.action?.invoke() ?: false
            n = n.parent
        }
        return false
    }

    /** Where the topmost line that reads [text] is drawn; null while none is. */
    fun textBounds(text: String): Rect? = nodes(merged = false).filter { textOf(it) == text }.minByOrNull { it.boundsInRoot.top }?.boundsInRoot

    /** Presses [key] (with Ctrl when [ctrl]): a key down and a key up sent to the scene. */
    fun press(key: Key, ctrl: Boolean = false) {
        scene.sendKeyEvent(KeyEvent(key = key, type = KeyEventType.KeyDown, isCtrlPressed = ctrl))
        scene.sendKeyEvent(KeyEvent(key = key, type = KeyEventType.KeyUp, isCtrlPressed = ctrl))
    }

    /** Gives the vault page's two-pane frame the focus with Tab: the stop where no line reports the focus. */
    fun tabToTheFrame() {
        repeat(60) {
            press(Key.Tab)
            frames()
            if (nodes(merged = false).none { it.config.getOrNull(SemanticsProperties.Focused) == true }) return
        }
        fail("Tab never gave the two-pane frame the focus in 60 presses")
    }

    /** Waits until the window draws what a change made. */
    fun settle(what: String, ready: (List<String>) -> Boolean) =
        Settle.screen(what, { frames() }, { shown() }, { scene.hasInvalidations() }, ready)

    fun close() = scene.close()

    private fun textOf(n: SemanticsNode): String? =
        (n.config.getOrNull(SemanticsProperties.Text).orEmpty() + listOfNotNull(n.config.getOrNull(SemanticsProperties.EditableText)))
            .joinToString(" ") { it.text }.takeIf { it.isNotBlank() }
}
