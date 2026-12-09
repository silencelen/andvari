package io.silencelen.andvari.app.autofill

import android.content.Context
import android.os.Bundle
import android.service.autofill.Dataset
import android.service.autofill.FillResponse
import android.util.Size
import android.view.autofill.AutofillId
import android.view.inputmethod.InlineSuggestionsRequest
import android.widget.inline.InlinePresentationSpec
import androidx.autofill.inline.UiVersions
import androidx.autofill.inline.v1.InlineSuggestionUi
import io.silencelen.andvari.app.store.ROBOLECTRIC_SDK
import io.silencelen.andvari.core.client.ItemDoc
import io.silencelen.andvari.core.client.LoginData
import io.silencelen.andvari.core.client.VaultItem
import io.silencelen.andvari.core.client.autofill.FieldKind
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The answer an unlock (or a browser's trust step) hands back reaches a field whose keyboard is down: the unlock
 * window took the focus. Rows in the keyboard's strip would show only after the next tap, so that answer carries the
 * dropdown rows alone, which the platform anchors to the field at once. The service's first answer, given while the
 * keyboard is up, keeps its strip rows.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [ROBOLECTRIC_SDK])
class UnlockAnswerIsMenuOnlyTest {
    private val ctx: Context get() = RuntimeEnvironment.getApplication()
    private var nextId = 7100

    private fun id(): AutofillId = AutofillId::class.java.getDeclaredConstructor(Int::class.javaPrimitiveType).newInstance(nextId++)

    private val pkg = "com.example.shop"

    private fun form() = ParsedForm(
        listOf(FieldOf(id(), FieldKind.USERNAME, null, autofillType = 1), FieldOf(id(), FieldKind.PASSWORD, null, autofillType = 1)),
        pkg,
    ).let { it.copy(focusedId = it.fields.first().id) }

    private val item = VaultItem("i1", "", 0L, 0L, ItemDoc(type = "login", name = "Shop", login = LoginData(username = "u-a1", password = "pw-a1", uris = listOf("androidapp://$pkg"))))

    /** A keyboard's request for strip rows, with the style the strip rows are drawn in. */
    private fun inlineRequest(): InlineSuggestionsRequest {
        val style: Bundle = UiVersions.newStylesBuilder().addStyle(InlineSuggestionUi.newStyleBuilder().build()).build()
        val spec = InlinePresentationSpec.Builder(Size(100, 40), Size(800, 120)).setStyle(style).build()
        return InlineSuggestionsRequest.Builder(listOf(spec)).setMaxSuggestionCount(5).build()
    }

    @Suppress("UNCHECKED_CAST")
    private fun datasets(r: FillResponse): List<Dataset> = FillResponse::class.java.getMethod("getDatasets").invoke(r) as List<Dataset>

    private fun fieldCount(d: Dataset): Int = (Dataset::class.java.getMethod("getFieldIds").invoke(d) as List<*>).size

    private fun inlineOf(d: Dataset, i: Int): Any? = Dataset::class.java.getMethod("getFieldInlinePresentation", Int::class.javaPrimitiveType).invoke(d, i)

    private fun menuOf(d: Dataset, i: Int): Any? = Dataset::class.java.getMethod("getFieldPresentation", Int::class.javaPrimitiveType).invoke(d, i)

    @Test
    fun theServicesFirstAnswerKeepsItsStripRows() {
        val r = assertNotNull(DatasetBuilder.buildUnlockedResponse(ctx, listOf(item), form(), false, inlineRequest(), null, throughApp = false) { if (it == item.itemId) item else null })
        val all = datasets(r)
        assertTrue(all.isNotEmpty(), "the first answer has rows")
        // The control: a strip row can be built here, so the next case's absence of one is the rule, not the setting.
        assertTrue(all.all { d -> (0 until fieldCount(d)).all { inlineOf(d, it) != null } }, "every row of the first answer has its strip row")
    }

    @Test
    fun theUnlocksAnswerIsMenuOnly() {
        val r = assertNotNull(DatasetBuilder.responseForUnlocked(ctx, form(), listOf(item), inlineRequest(), null) { if (it == item.itemId) item else null })
        val all = datasets(r)
        assertTrue(all.isNotEmpty(), "the unlock's answer has rows")
        for (d in all) {
            for (i in 0 until fieldCount(d)) {
                assertNull(inlineOf(d, i), "no strip row: the keyboard is down when the unlock window closes")
                assertNotNull(menuOf(d, i), "the dropdown row shows on the field at once")
            }
        }
    }

    @Test
    fun aRowWithNothingToOfferIsMenuOnlyAfterTheUnlockToo() {
        val none = VaultItem("i2", "", 0L, 0L, ItemDoc(type = "login", name = "Other", login = LoginData(username = "u-b2", password = "pw-b2", uris = listOf("androidapp://com.example.other"))))
        val r = assertNotNull(DatasetBuilder.responseForUnlocked(ctx, form(), listOf(none), inlineRequest(), null) { null })
        for (d in datasets(r)) for (i in 0 until fieldCount(d)) assertNull(inlineOf(d, i))
    }

    @Test
    fun theUnlocksTraceSaysNoStripRows() {
        // The keyboard asked for strip rows, but the answer is the dropdown's alone, so the trace says no strip rows.
        val trace = AutofillDebugLog.FillTrace("unlock") { 0L }
        assertNotNull(DatasetBuilder.responseForUnlocked(ctx, form(), listOf(item), inlineRequest(), trace) { if (it == item.itemId) item else null })
        kotlin.test.assertFalse(trace.inline, "the trace records the answer's rows, not the keyboard's request")
    }
}
