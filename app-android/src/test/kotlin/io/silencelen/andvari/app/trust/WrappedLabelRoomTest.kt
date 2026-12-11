package io.silencelen.andvari.app.trust

import android.content.Context
import android.content.ContextWrapper
import android.content.res.Resources
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.ViewRootForTest
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import io.silencelen.andvari.app.AndvariTheme
import io.silencelen.andvari.app.SecretField as MaskedField
import io.silencelen.andvari.app.store.ROBOLECTRIC_SDK
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.time.Duration
import kotlin.math.abs
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * A field whose label wraps keeps the label clear of the field above it, as a one-line label is, at large text on a
 * narrow phone, with real text measuring: the card editor's fields in the editor's order and padding, each filled as
 * in an edit (so every label stands on its box's top edge), drawn through the same shared fields the editor draws
 * them with; then every label the app gives a shared field, at the page's width and a card's. A field whose label is
 * one line keeps its place exactly as before. Each case prints the labels that wrapped there.
 *
 * The whole editor page is not composed here: this module's unit tests carry no compiled resources, and the page's
 * top bar draws the wordmark, a drawable. The screen images draw the whole editor.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [ROBOLECTRIC_SDK], qualifiers = "w360dp-h800dp")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class WrappedLabelRoomTest {
    /** The Material library's own words are not found under Robolectric (no compiled resources): an empty text here. */
    private class LibraryWordsStandIn(base: Context) : ContextWrapper(base) {
        @Suppress("DEPRECATION")
        private val words = object : Resources(base.resources.assets, base.resources.displayMetrics, base.resources.configuration) {
            override fun getText(id: Int): CharSequence = try { super.getText(id) } catch (_: NotFoundException) { "" }
            override fun getString(id: Int): String = getText(id).toString()
        }

        override fun getResources(): Resources = words
    }

    /** A text field as drawn: its label's words and edges, and its own place's top and its box's bottom, in pixels. */
    private class Drawn(val label: String, val labelTop: Float, val labelHeight: Float, val top: Float, val bottom: Float)

    private class Page(val fields: List<Drawn>, val px: Float) {
        fun field(words: String): Drawn =
            assertNotNull(fields.firstOrNull { it.label.startsWith(words) }, "a field labelled $words among ${fields.map { it.label }}")

        val oneLine: Float get() = fields.minOf { it.labelHeight }

        fun wrapped(): List<Drawn> = fields.filter { it.labelHeight > oneLine * 1.5f }
    }

    private fun words(n: SemanticsNode): String? =
        n.config.getOrNull(SemanticsProperties.Text)?.joinToString(" ") { it.text }?.replace("\u200B", "")

    private fun labelOf(n: SemanticsNode): SemanticsNode? = n.children.firstNotNullOfOrNull { c -> if (words(c) != null) c else labelOf(c) }

    /** Every text field under [n], top to bottom, each with the first line of text inside it (its label). */
    private fun fieldsUnder(n: SemanticsNode): List<Drawn> {
        if (n.config.getOrNull(SemanticsProperties.EditableText) != null) {
            val label = labelOf(n) ?: return emptyList()
            return listOf(Drawn(assertNotNull(words(label)), label.positionInRoot.y, label.size.height.toFloat(), n.positionInRoot.y, n.positionInRoot.y + n.size.height))
        }
        return n.children.flatMap { fieldsUnder(it) }
    }

    private fun composeRoot(v: View): ViewRootForTest? =
        v as? ViewRootForTest ?: (v as? ViewGroup)?.let { g -> (0 until g.childCount).firstNotNullOfOrNull { composeRoot(g.getChildAt(it)) } }

    /** Runs the main thread's frames for about a second. */
    private fun settle() = repeat(60) { shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(16)) }

    /** [fields] drawn at [fontScale] in a page [widthDp] wide with the page's 16 dp at each side (and [inset] more inside). */
    private fun drawn(fontScale: Float, widthDp: Int, inset: Int = 0, what: String, fields: @Composable () -> Unit): Page {
        val activity = Robolectric.buildActivity(ComponentActivity::class.java).setup().get()
        val density = activity.resources.displayMetrics.density
        activity.setContent {
            CompositionLocalProvider(LocalContext provides LibraryWordsStandIn(activity), LocalDensity provides Density(density, fontScale)) {
                AndvariTheme {
                    Surface {
                        Column(Modifier.width(widthDp.dp).verticalScroll(rememberScrollState()).padding(16.dp).padding(horizontal = inset.dp)) { fields() }
                    }
                }
            }
        }
        settle()
        val root = assertNotNull(composeRoot(activity.window.decorView), "the window composed")
        val page = Page(fieldsUnder(root.semanticsOwner.unmergedRootSemanticsNode).sortedBy { it.top }, density)
        println("wrapped at $fontScale, $widthDp dp${if (inset > 0) " in a card" else ""}, $what: " +
            page.wrapped().joinToString { "${it.label} (${(it.labelHeight / page.oneLine).toInt()} lines)" })
        return page
    }

    private fun ph(p: Placeholder, vararg args: String) = UiText.ph(p, *args)

    /** The card editor's fields as an edit of a card shows them, in the editor's order. */
    private fun cardEditor(fontScale: Float, widthDp: Int) = drawn(fontScale, widthDp, what = "the card editor") {
        Field(ph(Placeholder.ITEM_NAME), "Everyday card") {}
        Field(ph(Placeholder.ITEM_CARDHOLDER), "Ada Lovelace") {}
        MaskedField(ph(Placeholder.ITEM_CARD_NUMBER).shown() + " · Visa", "4111111111111111", digits = true) {}
        Field(ph(Placeholder.ITEM_EXP_MONTH), "07", KeyboardType.Number) {}
        Field(ph(Placeholder.ITEM_EXP_YEAR), "31", KeyboardType.Number) {}
        MaskedField(ph(Placeholder.ITEM_CARD_CODE).shown(), "123", digits = true) {}
        Field(ph(Placeholder.ITEM_POSTAL_CODE), "94110") {}
        LinesField(ph(Placeholder.ITEM_NOTES), "Branch 12") {}
    }

    /**
     * Every label stands at least as clear of the field box above it as the second field's one-line label stands of
     * the first field's box, whatever its number of lines; and the first two fields, both labelled in one line, stand
     * exactly the fields' own spacing (4 dp each) apart, as before.
     */
    private fun Page.everyLabelClear() {
        val (first, second) = fields.take(2)
        assertTrue(second.labelHeight < oneLine * 1.5f, "the second field's label is one line")
        assertTrue(abs(second.top - first.bottom - 8 * px) <= 0.5f, "a one-line label's field keeps its place: ${second.top - first.bottom} px, not ${8 * px}")
        val clear = second.labelTop - first.bottom
        for ((above, f) in fields.zipWithNext()) {
            assertTrue(
                f.labelTop >= above.bottom + clear - 1f,
                "\"${f.label}\" (${f.labelHeight} px tall) stands ${f.labelTop - above.bottom} px under \"${above.label}\"'s box; a one-line label stands $clear px",
            )
        }
    }

    private fun Page.monthWrapsAndClearsTheCardNumber() {
        val month = field(ph(Placeholder.ITEM_EXP_MONTH).shown())
        val number = field(ph(Placeholder.ITEM_CARD_NUMBER).shown())
        assertTrue(month.labelHeight > oneLine * 1.5f, "the expiry month's label wraps here: ${month.labelHeight} px against $oneLine px")
        assertTrue(month.labelTop >= number.bottom, "the expiry month's label (top ${month.labelTop}) does not reach the card number's box (bottom ${number.bottom})")
        everyLabelClear()
        // The year's label is one line: its field stands right under the month's, the fields' own spacing apart.
        val year = field(ph(Placeholder.ITEM_EXP_YEAR).shown())
        assertTrue(abs(year.top - month.bottom - 8 * px) <= 0.5f, "the year's field keeps its place under the month's: ${year.top - month.bottom} px")
    }

    @Test
    fun atTheLargestTextTheCardEditorsExpiryMonthLabelWrapsClearOfTheCardNumber() = cardEditor(2f, 360).monthWrapsAndClearsTheCardNumber()

    @Test
    fun atOneAndAHalfTimesTheTextOnANarrowPhoneTheExpiryMonthLabelWrapsClearOfTheCardNumber() = cardEditor(1.5f, 320).monthWrapsAndClearsTheCardNumber()

    @Test
    fun atTheNormalTextNoLabelOfTheCardEditorWrapsAndEveryFieldKeepsItsPlace() {
        val page = cardEditor(1f, 360)
        assertTrue(page.wrapped().isEmpty(), "no label wraps: ${page.fields.map { it.label to it.labelHeight }}")
        page.everyLabelClear()
    }

    /** Every label the app gives a shared field, each in the field that carries it, under a one-line field. */
    @Composable
    private fun everyFieldLabel() {
        Field(ph(Placeholder.ITEM_NAME), "a") {}
        for (p in listOf(
            Placeholder.ITEM_USERNAME, Placeholder.ITEM_ADDRESS, Placeholder.ITEM_CARDHOLDER, Placeholder.ITEM_EXP_MONTH,
            Placeholder.ITEM_EXP_YEAR, Placeholder.ITEM_POSTAL_CODE, Placeholder.EMAIL_FIELD, Placeholder.CODE_FIELD,
            Placeholder.DISPLAY_NAME_FIELD, Placeholder.LINK_FIELD, Placeholder.LINK_NAME_FIELD, Placeholder.SERVER_ADDRESS_FIELD,
            Placeholder.TWO_STEP_CODE_FIELD, Placeholder.VAULT_NAME_FIELD,
        )) Field(ph(p), "a") {}
        Field(ph(Placeholder.KIT_GROUP_FIELD, "12"), "a") {}
        LinesField(ph(Placeholder.ITEM_NOTES), "a") {}
        for (p in listOf(
            Placeholder.ITEM_CARD_CODE, Placeholder.ITEM_PASSWORD, Placeholder.ITEM_TOTP, Placeholder.ASK_PASSWORD_FIELD,
            Placeholder.EXPORT_PASSPHRASE, Placeholder.EXPORT_PASSPHRASE_AGAIN, Placeholder.KIT_GROUPS_FIELD, Placeholder.KIT_TEXT_FIELD,
            Placeholder.NEW_PASSWORD_AGAIN_FIELD, Placeholder.NEW_PASSWORD_FIELD, Placeholder.PASSWORD_FIELD,
        )) MaskedField(ph(p).shown(), "a") {}
        MaskedField(ph(Placeholder.ITEM_CARD_NUMBER).shown() + " · Visa", "4111", digits = true) {}
    }

    @Test
    fun everyLabelOfASharedFieldStandsClearAtLargeTextOnAPageAndInACard() {
        for ((scale, width) in listOf(2f to 360, 1.5f to 320, 1.5f to 360)) {
            drawn(scale, width, what = "every field label") { everyFieldLabel() }.everyLabelClear()
            drawn(scale, width, inset = 16, what = "every field label") { everyFieldLabel() }.everyLabelClear()
        }
    }
}
