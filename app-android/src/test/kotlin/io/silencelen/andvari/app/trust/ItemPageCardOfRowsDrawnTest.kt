package io.silencelen.andvari.app.trust

import android.content.ClipboardManager
import android.content.Context
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Surface
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.ViewRootForTest
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getAllSemanticsNodes
import androidx.compose.ui.semantics.getOrNull
import io.silencelen.andvari.app.AndvariTheme
import io.silencelen.andvari.app.store.ROBOLECTRIC_SDK
import io.silencelen.andvari.core.app.ActionResult
import io.silencelen.andvari.core.app.AppPlatform
import io.silencelen.andvari.core.app.AskState
import io.silencelen.andvari.core.app.CardInput
import io.silencelen.andvari.core.app.LoginInput
import io.silencelen.andvari.core.app.NoteInput
import io.silencelen.andvari.core.app.SecretUse
import io.silencelen.andvari.core.app.content.VaultContent
import io.silencelen.andvari.core.app.fake.FakeAppApi
import io.silencelen.andvari.core.app.fake.FakeScene
import io.silencelen.andvari.core.app.fake.FakeScenes
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ActivityController
import org.robolectric.annotation.Config
import java.io.File
import java.time.Duration
import kotlin.math.abs
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * An item's page drawn as one card of rows, on the phone: the item's tile beside the kind line; the fields in one card
 * with a divider between rows, each row's label over its value; at the right of a row, icon buttons in place of the
 * "Copy" text, each named for a screen reader with the field's label as drawn ("Copy Password", "Show Password", "Hide
 * Password" after the yes), each at least 48 dp to the touch; the one-time code in a row of its own with its label, its
 * mask, its count drawn and kept out of what is read aloud, its eye (Show only, never Hide) and its copy. The ask roads
 * stay as they are: a press on the password's copy asks for a clipboard copy and copies only after the yes, its eye asks
 * to show. The page's foot keeps its links and buttons below the card.
 *
 * The page is drawn whole, through the vault's items section opened on the item, over the fake vault with three items
 * shaped as the screen images' login with a code, card and note.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [ROBOLECTRIC_SDK], qualifiers = "w360dp-h3000dp")
class ItemPageCardOfRowsDrawnTest {
    private companion object {
        const val LOGIN = "Bank of the North"
        const val USERNAME = "ada.lovelace"
        const val PASSWORD = "north-pw-7Q2"
        const val CARD = "Everyday card"
        const val NOTE = "Wi-Fi at home"
        const val MIN_TOUCH_DP = 48f
    }

    private val zwsp: String = Char(0x200B).toString()

    /** The page of one item, drawn in a phone's window, over the fake [api]. */
    private class Page(val api: FakeAppApi, val activity: WordsActivity, val itemId: String)

    /** Every window a case drew: closed after the case, the main thread run dry, so no copy's clock outlives it. */
    private val opened = mutableListOf<ActivityController<*>>()

    @After
    fun closeTheWindows() {
        opened.forEach { it.pause().stop().destroy() }
        idle()
    }

    private fun idle() = shadowOf(Looper.getMainLooper()).idle()

    /** Runs the main thread's frames for about two seconds, so the page opened on the item has settled. */
    private fun settle() = repeat(120) { shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(16)) }

    private fun clipboard(ctx: Context): ClipboardManager = ctx.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager

    /**
     * The vault open over a fresh fake, with a login with a code (and notes), a card and a note in it, as the screen
     * images fill theirs, and the page of the item named [name] drawn.
     */
    private fun page(name: String): Page {
        val api = FakeScenes.onPlatform(AppPlatform.ANDROID, FakeScene.VAULTS)
        val content: VaultContent = assertNotNull(api.content, "the vault is open")
        val vault = content.vaultsForNewItems().first { it.personal }.vaultId
        fun ok(r: ActionResult) = assertEquals(ActionResult.Ok, r, "the fake takes the save")
        runBlocking {
            ok(content.saveLogin(null, LoginInput(LOGIN, USERNAME, PASSWORD, listOf("https://bank.example"), "Branch 12", "JBSWY3DPEHPK3PXP", false), vault))
            ok(content.saveCard(null, CardInput(CARD, "Ada Lovelace", "4111111111111111", "07", "31", "123", "94110", "", false), vault))
            ok(content.saveNote(null, NoteInput(NOTE, "Network: hoard\nPassword: correct horse battery staple", false), vault))
        }
        val id = content.state.items.first { it.name == name }.itemId
        val m = TrustModel(api, CoroutineScope(Dispatchers.Unconfined), BuildConstants.JOIN_BASE, { 0L }).also { it.onSnapshot(api.snapshot) }
        val drawn = Robolectric.buildActivity(WordsActivity::class.java).setup()
        opened += drawn
        val p = Page(api, drawn.get(), id)
        clipboard(p.activity).clearPrimaryClip()
        p.activity.setContent {
            CompositionLocalProvider(
                LocalContext provides EditorGenerateRig.LibraryWordsStandIn(p.activity),
                LocalFirstVaultView provides FirstVaultView(open = id),
            ) {
                AndvariTheme { Surface(Modifier.fillMaxSize()) { VaultItemsSection(m, header = {}) {} } }
            }
        }
        settle()
        return p
    }

    private fun rootOf(v: View): ViewRootForTest? {
        if (v is ViewRootForTest) return v
        if (v is ViewGroup) for (i in 0 until v.childCount) rootOf(v.getChildAt(i))?.let { return it }
        return null
    }

    private fun Page.root(): ViewRootForTest = assertNotNull(rootOf(activity.window.decorView), "the page is drawn")

    /** Every node, each on its own (a button's icon apart from the button). */
    private fun Page.nodes(): List<SemanticsNode> {
        idle()
        return root().semanticsOwner.getAllSemanticsNodes(mergingEnabled = false)
    }

    /** Every node as a screen reader meets it: a button with what it holds, as one. */
    private fun Page.merged(): List<SemanticsNode> {
        idle()
        return root().semanticsOwner.getAllSemanticsNodes(mergingEnabled = true)
    }

    private fun textOf(n: SemanticsNode): String? =
        n.config.getOrNull(SemanticsProperties.Text).orEmpty().joinToString(" ") { it.text }.replace(zwsp, "").trim().takeIf { it.isNotEmpty() }

    private fun descOf(n: SemanticsNode): List<String> = n.config.getOrNull(SemanticsProperties.ContentDescription).orEmpty()

    /** The texts drawn now, each node's own. */
    private fun Page.lines(): List<String> = nodes().mapNotNull { textOf(it) }

    /** Every single text drawn now, as its own entry. */
    private fun Page.texts(): List<String> =
        nodes().flatMap { n -> n.config.getOrNull(SemanticsProperties.Text).orEmpty().map { it.text.replace(zwsp, "").trim() } }

    /** What a screen reader names now: every control's and image's spoken name. */
    private fun Page.spoken(): List<String> = merged().flatMap { descOf(it) }

    /** The controls a screen reader names exactly [name]. */
    private fun Page.named(name: String): List<SemanticsNode> = merged().filter { name in descOf(it) }

    /** Presses the control that holds [node], as a tap on it does; false when none takes a tap. */
    private fun pressAt(node: SemanticsNode?): Boolean {
        var n = node
        while (n != null) {
            val click = n.config.getOrNull(SemanticsActions.OnClick)
            if (click != null) return (click.action?.invoke() ?: false).also { idle() }
            n = n.parent
        }
        return false
    }

    /** The control found as a screen reader names it. */
    private fun Page.pressNamed(name: String): Boolean = pressAt(named(name).firstOrNull())

    private fun perDp(n: SemanticsNode): Float = n.layoutInfo.density.density

    /**
     * How wide and high [n] is to the touch, in dp: its laid-out size with every modifier of its own (a minimum touch
     * size included), or its drawn bounds where those are larger.
     */
    private fun touchDp(n: SemanticsNode): Pair<Float, Float> {
        val d = perDp(n)
        return maxOf(n.boundsInRoot.width, n.layoutInfo.width.toFloat()) / d to maxOf(n.boundsInRoot.height, n.layoutInfo.height.toFloat()) / d
    }

    /** Exactly one control is named [name]: a button, that takes a press, at least 48 dp square to the touch. */
    private fun Page.assertOneButton(name: String) {
        val found = named(name)
        assertEquals(1, found.size, "one control is named \"$name\"; named now: ${spoken()}")
        val b = found.single()
        assertEquals(Role.Button, b.config.getOrNull(SemanticsProperties.Role), "\"$name\" is a button")
        assertNotNull(b.config.getOrNull(SemanticsActions.OnClick), "\"$name\" takes a press")
        val (w, h) = touchDp(b)
        assertTrue(w >= MIN_TOUCH_DP - 0.5f && h >= MIN_TOUCH_DP - 0.5f, "\"$name\" is at least 48 dp square to the touch: $w x $h dp")
    }

    private fun word(p: Placeholder): String = UiText.ph(p).shown()

    /** The spoken names of a row's icon buttons: the action's word and the field's label as drawn. */
    private fun copyName(label: Placeholder) = "Copy ${word(label)}"
    private fun showName(label: Placeholder) = "Show ${word(label)}"
    private fun hideName(label: Placeholder) = "Hide ${word(label)}"

    /** What a hidden value's stand-in is read out as: the field's label and that it is hidden. */
    private fun hiddenSpoken(label: Placeholder) = UiText.ph(Placeholder.ITEM_HIDDEN_SPOKEN, word(label)).shown()

    private fun Page.asking(): AskState.Asking = assertIs<AskState.Asking>(api.snapshot.ask, "the ask is on show")

    /** A yes as the drawn dialog gives it: through the model, which moves a fingerprint ask to the master password first. */
    private fun Page.yes() {
        val m = TrustModel(api, CoroutineScope(Dispatchers.Unconfined), BuildConstants.JOIN_BASE, { 0L })
        m.onSnapshot(api.snapshot)
        m.answerAsk(FakeScenes.PASSWORD.toCharArray())
        idle()
    }

    /** What the clipboard holds as text; null when it holds nothing. */
    private fun Page.clip(): String? {
        idle()
        val clip = clipboard(activity).primaryClip ?: return null
        if (clip.itemCount == 0) return null
        return clip.getItemAt(0).text?.toString()
    }

    /** The source of the item's page, read as the other source-reading tests read it. */
    private fun src(name: String) = File("src/main/kotlin/io/silencelen/andvari/app/trust/$name").readText()

    /** The body of the function [fn] opens, up to the next top-level declaration. */
    private fun body(text: String, fn: Regex): String {
        val start = assertNotNull(fn.find(text)?.range?.first, "$fn is gone")
        val end = Regex("""\n(@Composable|internal fun|private fun|fun |/\*\*)""").find(text, start + 1)?.range?.first ?: text.length
        return text.substring(start, end)
    }

    private fun itemPageBody(): String = body(src("VaultItemsScreens.kt"), Regex("""fun ItemDetailView\("""))

    /** The first call to [callee] in [text], whole (to its closing bracket); null when there is none. */
    private fun callOf(text: String, callee: String): String? {
        val at = Regex("""(?<![A-Za-z0-9_])$callee\(""").find(text) ?: return null
        var depth = 0
        for (i in (at.range.last) until text.length) {
            when (text[i]) {
                '(' -> depth++
                ')' -> {
                    depth--
                    if (depth == 0) return text.substring(at.range.first, i + 1)
                }
            }
        }
        return null
    }

    // C1. The head: the item's tile, the list's, beside the kind line.

    @Test
    fun theHeadDrawsTheItemsTileBesideTheKindLine() {
        // The tile reads as nothing to a screen reader, so its call is pinned by source: the list's tile at the list's size.
        val call = assertNotNull(callOf(itemPageBody(), "ItemTile"), "the item's page draws an ItemTile in its head")
        assertTrue("ITEM_TILE_SIZE" in call || (".dp" !in call && "size" !in call), "the tile is drawn at the list's size, ITEM_TILE_SIZE: $call")

        // Drawn: a node of the tile's size, with nothing to read or press, on the kind line's row, beside it.
        val p = page(LOGIN)
        val kind = word(Placeholder.KIND_LOGIN)
        val line = assertNotNull(p.nodes().firstOrNull { textOf(it)?.startsWith(kind) == true }, "the kind line is drawn: ${p.lines()}")
        val size = ITEM_TILE_SIZE.value
        val beside = p.nodes().filter { n ->
            val b = n.boundsInRoot
            val l = line.boundsInRoot
            textOf(n) == null && descOf(n).isEmpty() && n.config.getOrNull(SemanticsActions.OnClick) == null &&
                abs(b.width / perDp(n) - size) < 1f && abs(b.height / perDp(n) - size) < 1f &&
                b.top < l.bottom && b.bottom > l.top && (b.right <= l.left || b.left >= l.right)
        }
        assertEquals(1, beside.size, "one tile of $size dp is drawn beside the kind line")
    }

    // C2. The card: one card of rows, with dividers, each label over its value.

    @Test
    fun theFieldsAreDrawnInsideOneCardWithItsColoursAndDividersBetweenThem() {
        val detail = itemPageBody()
        val cards = Regex("""(?<![A-Za-z0-9_])Card\(""").findAll(detail).count()
        assertEquals(1, cards, "the item's page draws its field rows inside one Card")
        assertTrue("andvariCardColors" in detail, "the card takes the app's card colours, andvariCardColors")
        assertTrue(Regex("""(?<![A-Za-z0-9_])HorizontalDivider\(""").containsMatchIn(detail), "a divider is drawn between the rows")
    }

    @Test
    fun eachLoginRowDrawsItsLabelAboveItsValue() {
        val p = page(LOGIN)
        val nodes = p.nodes()
        fun labelled(label: Placeholder) = assertNotNull(nodes.firstOrNull { textOf(it) == word(label) }, "the label ${word(label)} is drawn: ${p.lines()}")
        val rows = listOf(
            labelled(Placeholder.ITEM_USERNAME) to assertNotNull(nodes.firstOrNull { textOf(it) == USERNAME }, "the username is drawn: ${p.lines()}"),
            labelled(Placeholder.ITEM_PASSWORD) to assertNotNull(
                nodes.firstOrNull { hiddenSpoken(Placeholder.ITEM_PASSWORD) in descOf(it) }, "the password's stand-in is drawn: ${p.spoken()}",
            ),
            labelled(Placeholder.ITEM_CODE) to assertNotNull(
                nodes.firstOrNull { hiddenSpoken(Placeholder.ITEM_CODE) in descOf(it) }, "the code's mask is drawn: ${p.spoken()}",
            ),
        )
        for ((label, value) in rows) {
            assertTrue(
                label.boundsInRoot.bottom <= value.boundsInRoot.top + 0.5f,
                "${textOf(label)}: the label lies above its value (${label.boundsInRoot} over ${value.boundsInRoot})",
            )
        }
    }

    // C3. Icon buttons in place of the "Copy" text, each named with the field's label, each at least 48 dp.

    /** No "Copy" text is drawn, and each of [labels] has one copy button named with its label. */
    private fun Page.copiesByNamedIconsOnly(vararg labels: Placeholder) {
        assertFalse(word(Placeholder.ITEM_COPY) in texts(), "no \"Copy\" text is drawn: ${lines()}")
        labels.forEach { assertOneButton(copyName(it)) }
    }

    @Test
    fun theLoginCopiesByNamedIconButtonsOnly() {
        page(LOGIN).copiesByNamedIconsOnly(Placeholder.ITEM_USERNAME, Placeholder.ITEM_PASSWORD, Placeholder.ITEM_CODE, Placeholder.ITEM_NOTES)
    }

    @Test
    fun theCardCopiesByNamedIconButtonsOnly() {
        page(CARD).copiesByNamedIconsOnly(
            Placeholder.ITEM_CARDHOLDER, Placeholder.ITEM_CARD_NUMBER, Placeholder.ITEM_EXPIRY, Placeholder.ITEM_CARD_CODE, Placeholder.ITEM_POSTAL_CODE,
        )
    }

    @Test
    fun theNoteCopiesByNamedIconButtonsOnly() {
        page(NOTE).copiesByNamedIconsOnly(Placeholder.ITEM_NOTES)
    }

    /** The eye of the hidden [label] is named "Show <label>" and, once the value is shown (after the yes), "Hide <label>". */
    private fun Page.eyeShowsThenHides(label: Placeholder) {
        val show = showName(label)
        val hide = hideName(label)
        assertOneButton(show)
        assertTrue(named(hide).isEmpty(), "no \"$hide\" while the value is hidden: ${spoken()}")
        assertTrue(pressNamed(show), "\"$show\" takes a press")
        // The first show asks; inside the grace a yes opened, the next shows at once.
        if (api.snapshot.ask is AskState.Asking) {
            assertEquals(SecretUse.SHOW, asking().use)
            yes()
        }
        assertOneButton(hide)
        assertTrue(named(show).isEmpty(), "the shown value's eye is \"$hide\", not \"$show\": ${spoken()}")
    }

    @Test
    fun theLoginsEyesAreNamedShowThenHideAndTheCodesHasNoHide() {
        val p = page(LOGIN)
        p.eyeShowsThenHides(Placeholder.ITEM_PASSWORD)
        p.eyeShowsThenHides(Placeholder.ITEM_NOTES)
        val code = showName(Placeholder.ITEM_CODE)
        val noHide = hideName(Placeholder.ITEM_CODE)
        p.assertOneButton(code)
        assertTrue(p.named(noHide).isEmpty(), "the code has no \"$noHide\": ${p.spoken()}")
        assertTrue(p.pressNamed(code), "\"$code\" takes a press")
        if (p.api.snapshot.ask is AskState.Asking) p.yes()
        assertTrue(p.named(noHide).isEmpty(), "the code shown has no \"$noHide\" either: ${p.spoken()}")
    }

    @Test
    fun theCardsEyesAreNamedShowThenHide() {
        val p = page(CARD)
        p.eyeShowsThenHides(Placeholder.ITEM_CARD_NUMBER)
        p.eyeShowsThenHides(Placeholder.ITEM_CARD_CODE)
    }

    @Test
    fun theNotesEyeIsNamedShowThenHide() {
        page(NOTE).eyeShowsThenHides(Placeholder.ITEM_NOTES)
    }

    // C4. The code row: its label, its mask, its count drawn and kept out of what is read aloud, its eye and its copy.

    @Test
    fun theCodeRowHasItsLabelMaskCountEyeAndCopy() {
        val p = page(LOGIN)
        val name = word(Placeholder.ITEM_CODE)
        assertTrue(name in p.lines(), "the code row's label is drawn: ${p.lines()}")
        assertTrue(p.nodes().any { hiddenSpoken(Placeholder.ITEM_CODE) in descOf(it) }, "the mask stands in for the code, read as hidden: ${p.spoken()}")
        p.assertOneButton(showName(Placeholder.ITEM_CODE))
        p.assertOneButton(copyName(Placeholder.ITEM_CODE))

        // After the yes the code is drawn, and its count is drawn only: nothing read aloud is "<n>s".
        assertTrue(p.pressNamed(showName(Placeholder.ITEM_CODE)), "the code's eye takes a press")
        assertEquals(SecretUse.SHOW, p.asking().use)
        assertEquals(p.itemId, p.asking().itemId)
        p.yes()
        assertNull(p.api.snapshot.ask, "the yes ends the ask")
        assertTrue(p.lines().any { Regex("""^\d{3} ?\d{3}$""").matches(it) }, "the code is drawn after the yes: ${p.lines()}")
        val count = Regex("""^\d+\s?s$""")
        assertFalse(p.nodes().any { n -> textOf(n)?.let(count::matches) == true || descOf(n).any(count::matches) }, "the count is kept out of what is read aloud")
        assertTrue(p.named(hideName(Placeholder.ITEM_CODE)).isEmpty(), "the code has no Hide: ${p.spoken()}")

        // The count's place, by source: the seconds left, drawn, with what is read aloud cleared.
        val row = body(src("VaultItemsScreens.kt"), Regex("""fun OneTimeCodeRow\("""))
        assertTrue("secondsRemaining" in row && "clearAndSetSemantics {}" in row, "the count is the seconds left, kept out of what is read aloud")
    }

    // C5. The ask roads are kept. Red today by the button's name alone; they must stand after the change.

    @Test
    fun pressingCopyPasswordAsksForAClipboardCopyAndSetsTheClipOnlyAfterTheYes() {
        val p = page(LOGIN)
        assertTrue(p.pressNamed(copyName(Placeholder.ITEM_PASSWORD)), "\"Copy Password\" is drawn: ${p.spoken()}")
        assertEquals(SecretUse.CLIPBOARD_COPY, p.asking().use)
        assertEquals(p.itemId, p.asking().itemId)
        assertNull(p.clip(), "nothing is copied before the yes")
        p.yes()
        assertNull(p.api.snapshot.ask, "the yes ends the ask")
        assertEquals(PASSWORD, p.clip(), "the password is copied after the yes")
        assertFalse(PASSWORD in p.lines(), "a copy draws nothing")
    }

    @Test
    fun pressingShowPasswordAsksToShow() {
        val p = page(LOGIN)
        assertTrue(p.pressNamed(showName(Placeholder.ITEM_PASSWORD)), "\"Show Password\" is drawn: ${p.spoken()}")
        assertEquals(SecretUse.SHOW, p.asking().use)
        assertEquals(p.itemId, p.asking().itemId)
        assertFalse(PASSWORD in p.lines(), "nothing is drawn before the yes")
        p.yes()
        assertNull(p.api.snapshot.ask, "the yes ends the ask")
        assertTrue(PASSWORD in p.lines(), "the password is drawn after the yes")
    }

    // C6. The foot keeps its links and buttons, by their words, below the card's last row.

    @Test
    fun theFootKeepsItsLinksAndButtonsBelowTheCardsLastRow() {
        val p = page(LOGIN)
        val nodes = p.nodes()
        // The login's last row is its notes: the label and the stand-in.
        val last = listOfNotNull(
            nodes.firstOrNull { textOf(it) == word(Placeholder.ITEM_NOTES) },
            nodes.firstOrNull { hiddenSpoken(Placeholder.ITEM_NOTES) in descOf(it) },
        )
        assertEquals(2, last.size, "the notes row is drawn: ${p.lines()} ${p.spoken()}")
        val lastBottom = last.maxOf { it.boundsInRoot.bottom }
        for (foot in listOf(Placeholder.HISTORY, Placeholder.MOVE_OR_COPY, Placeholder.ITEM_EDIT_BUTTON, Placeholder.ITEM_DELETE)) {
            val n = assertNotNull(nodes.firstOrNull { textOf(it) == word(foot) }, "\"${word(foot)}\" is drawn: ${p.lines()}")
            assertTrue(n.boundsInRoot.top >= lastBottom - 0.5f, "\"${word(foot)}\" lies below the card's last row")
        }
    }
}
