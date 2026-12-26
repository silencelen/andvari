package io.silencelen.andvari.app.autofill

import android.app.slice.Slice
import android.app.slice.SliceItem
import android.content.Context
import android.os.Bundle
import android.service.autofill.Dataset
import android.service.autofill.FillResponse
import android.service.autofill.InlinePresentation
import android.util.Size
import android.view.autofill.AutofillId
import android.view.inputmethod.InlineSuggestionsRequest
import android.widget.RemoteViews
import android.widget.inline.InlinePresentationSpec
import androidx.autofill.inline.UiVersions
import androidx.autofill.inline.v1.InlineSuggestionUi
import io.silencelen.andvari.app.store.ROBOLECTRIC_SDK
import io.silencelen.andvari.core.client.CardData
import io.silencelen.andvari.core.client.ItemDoc
import io.silencelen.andvari.core.client.VaultItem
import io.silencelen.andvari.core.client.autofill.CardFill
import io.silencelen.andvari.core.client.autofill.CardNormalize
import io.silencelen.andvari.core.client.autofill.FieldKind
import io.silencelen.andvari.core.client.autofill.FormKind
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * In a verified browser one pick in Android's own list fills a card, so the row is all the person sees before the
 * card leaves. The row shows the card's name, its brand and its last four digits, and nothing more: no expiry, no
 * holder, no more of the number. That holds for every text of the row: the list's title and subtitle, the keyboard's
 * strip row, and what a screen reader speaks.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [ROBOLECTRIC_SDK])
class CardRowShowsNoExpiryTest {
    private val ctx: Context get() = RuntimeEnvironment.getApplication()
    private var nextId = 7300

    private fun id(): AutofillId = AutofillId::class.java.getDeclaredConstructor(Int::class.javaPrimitiveType).newInstance(nextId++)

    private val chrome = "com.android.chrome"
    private val holder = "Card Holder"

    private val card = VaultItem(
        "c1", "", 0L, 0L,
        ItemDoc(type = "card", name = "Personal card", card = CardData(cardholderName = holder, number = "4242424242424242", expMonth = "07", expYear = "2031", securityCode = "987")),
    )

    private fun stringForm(): FormOf<String> = FormOf(
        fields = emptyList(),
        appPackage = chrome,
        ccFields = listOf(
            FieldOf("pan", FieldKind.CC_NUMBER, "pay.example", autofillType = 1),
            FieldOf("exp", FieldKind.CC_EXP, "pay.example", autofillType = 1),
            FieldOf("csc", FieldKind.CC_CSC, "pay.example", autofillType = 1),
        ),
        formKind = FormKind.CARD,
        focusedId = "pan",
    )

    private fun parsedForm(): ParsedForm {
        val pan = id()
        return ParsedForm(
            fields = emptyList(),
            appPackage = chrome,
            ccFields = listOf(FieldOf(pan, FieldKind.CC_NUMBER, "pay.example", autofillType = 1), FieldOf(id(), FieldKind.CC_EXP, "pay.example", autofillType = 1), FieldOf(id(), FieldKind.CC_CSC, "pay.example", autofillType = 1)),
            formKind = FormKind.CARD,
            focusedId = pan,
        )
    }

    /** Every text a row may show or speak holds the card's name, brand and last four, and nothing more of the card. */
    private fun assertOnlyNameBrandAndLastFour(texts: List<String>) {
        assertTrue(texts.isNotEmpty(), "the row has texts to check")
        val all = texts.joinToString(" | ")
        for (t in texts) assertTrue(CardNormalize.digitsOnly(t) in setOf("", "4242"), "no digit beyond the last four: $t")
        assertFalse("07" in all || "31" in all || "2031" in all || "/" in all, "no expiry: $all")
        assertFalse(holder in all, "no holder: $all")
        assertFalse("987" in all, "no security code: $all")
        assertTrue("Personal card" in all, "the card's name: $all")
        assertTrue("Visa" in all, "the brand: $all")
    }

    @Test
    fun theVerifiedBrowsersCardRowShowsNameBrandAndLastFourOnly() {
        val cardLine = { id: String -> if (id == card.itemId) CardFill.presentationLine(card.doc) else null }
        val rows = FillPlan.rows(listOf(card), stringForm(), FillPlan.Asker.VerifiedBrowser, cardLine = cardLine) +
            FillPlan.resultRows(listOf(card), stringForm(), FillPlan.Asker.VerifiedBrowser, cardLine = cardLine)
        assertEquals(2, rows.size, "one card row on each answer")
        for (row in rows) {
            val c = row as FillRow.Card<String>
            assertOnlyNameBrandAndLastFour(listOfNotNull(c.title, c.subtitle))
        }
    }

    /** A keyboard's request for strip rows, with the style the strip rows are drawn in. */
    private fun inlineRequest(): InlineSuggestionsRequest {
        val style: Bundle = UiVersions.newStylesBuilder().addStyle(InlineSuggestionUi.newStyleBuilder().build()).build()
        val spec = InlinePresentationSpec.Builder(Size(100, 40), Size(800, 120)).setStyle(style).build()
        return InlineSuggestionsRequest.Builder(listOf(spec)).setMaxSuggestionCount(5).build()
    }

    @Suppress("UNCHECKED_CAST")
    private fun datasets(r: FillResponse): List<Dataset> = FillResponse::class.java.getMethod("getDatasets").invoke(r) as List<Dataset>

    private fun fieldCount(d: Dataset): Int = (Dataset::class.java.getMethod("getFieldIds").invoke(d) as List<*>).size

    /** Every presentation the dataset holds, for the whole row and for each of its fields. */
    private fun presentations(d: Dataset): List<Any> {
        val whole = listOf("getPresentation", "getInlinePresentation", "getDialogPresentation", "getInlineTooltipPresentation")
            .mapNotNull { name -> runCatching { Dataset::class.java.getMethod(name).invoke(d) }.getOrNull() }
        val perField = (0 until fieldCount(d)).flatMap { i ->
            listOf("getFieldPresentation", "getFieldInlinePresentation", "getFieldDialogPresentation", "getFieldInlineTooltipPresentation")
                .mapNotNull { name -> runCatching { Dataset::class.java.getMethod(name, Int::class.javaPrimitiveType).invoke(d, i) }.getOrNull() }
        }
        return whole + perField
    }

    /**
     * Every text a list row sets on its views: each action the row carries (a text, a spoken description or any other
     * value) is read, so a text set in any way is seen.
     */
    private fun textsOf(rv: RemoteViews, out: MutableList<String>) {
        val actions = RemoteViews::class.java.getDeclaredField("mActions").apply { isAccessible = true }.get(rv) as List<*>? ?: emptyList<Any>()
        for (action in actions.filterNotNull()) {
            var c: Class<*>? = action.javaClass
            while (c != null && c != Any::class.java) {
                for (f in c.declaredFields) {
                    if (java.lang.reflect.Modifier.isStatic(f.modifiers)) continue
                    f.isAccessible = true
                    (f.get(action) as? CharSequence)?.toString()?.takeIf { it.isNotEmpty() }?.let(out::add)
                }
                c = c.superclass
            }
        }
    }

    /** The texts of a strip row's content, its spoken description included. */
    private fun textsOf(s: Slice, out: MutableList<String>) {
        for (item: SliceItem in s.items) {
            when (item.format) {
                SliceItem.FORMAT_TEXT -> item.text?.toString()?.takeIf { it.isNotEmpty() }?.let(out::add)
                SliceItem.FORMAT_SLICE -> textsOf(item.slice, out)
            }
        }
    }

    @Test
    fun everyTextOfTheBuiltRowHoldsNoExpiryNoHolderAndNoMoreOfTheNumber() {
        for (throughApp in listOf(false, true)) {
            val r = DatasetBuilder.buildUnlockedResponse(ctx, listOf(card), parsedForm(), true, inlineRequest(), null, throughApp = throughApp) { if (it == card.itemId) CardFill.presentationLine(card.doc) else null }
            val all = datasets(requireNotNull(r))
            assertEquals(1, all.size, "one card row")
            val texts = ArrayList<String>()
            var drawn = 0
            var strip = 0
            for (p in presentations(all.single())) {
                when (p) {
                    is RemoteViews -> { textsOf(p, texts); drawn++ }
                    is InlinePresentation -> { textsOf(p.slice, texts); strip++ }
                }
            }
            assertTrue(drawn > 0, "the list's row was drawn")
            if (!throughApp) assertTrue(strip > 0, "the strip row was read")
            assertOnlyNameBrandAndLastFour(texts)
        }
    }
}
