package io.silencelen.andvari.app.autofill

import io.silencelen.andvari.core.client.CardData
import io.silencelen.andvari.core.client.ItemDoc
import io.silencelen.andvari.core.client.VaultItem
import io.silencelen.andvari.core.client.autofill.AppFillGate
import io.silencelen.andvari.core.client.autofill.FieldKind
import io.silencelen.andvari.core.client.autofill.FormKind
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue

/**
 * A card is never put into a page or an app unless the person picked that card: every way a card's values can leave
 * is checked here. A response is a list the platform shows; only a picked row fills. The one kind of result that
 * fills at once, a single dataset, is built for a card only after the armed press of andvari's own card confirm. No
 * path takes a lone card as picked: with one card saved, it is still a row to pick.
 */
class CardNeedsAPickTest {
    private fun field(id: String, kind: FieldKind, domain: String? = null) = FieldOf(id = id, kind = kind, webDomain = domain, autofillType = 1)

    private fun form(pkg: String, domain: String? = null) = FormOf(
        fields = emptyList(),
        appPackage = pkg,
        ccFields = listOf(field("pan", FieldKind.CC_NUMBER, domain), field("exp", FieldKind.CC_EXP, domain), field("csc", FieldKind.CC_CSC, domain)),
        formKind = FormKind.CARD,
        focusedId = "pan",
    )

    private val only = VaultItem(
        "c1", "", 0L, 0L,
        ItemDoc(type = "card", name = "Visa", card = CardData(cardholderName = "Card Holder", number = "4242424242424242", expMonth = "07", expYear = "2031", securityCode = "987")),
    )

    @Test
    fun oneSavedCardIsStillARowToPick_onEveryAnswer() {
        val app = "com.example.shop"
        for (verdict in AppFillGate.Verdict.entries) {
            val asker = FillPlan.Asker.App(verdict)
            // The service's answer: a row with no value that opens the card confirm.
            assertIs<FillRow.CardConfirm<String>>(FillPlan.rows(listOf(only), form(app), asker).single(), "verdict $verdict")
            // The unlock's answer: one row naming nothing, which opens andvari's chooser.
            val result = FillPlan.resultRows(listOf(only), form(app), asker).single()
            assertEquals(ChooserKind.CARDS, assertIs<FillRow.Choose<String>>(result).kind, "verdict $verdict")
            // The chooser lists the card; picking it opens the confirm.
            assertIs<FillRow.CardConfirm<String>>(FillPlan.chooserRows(listOf(only), form(app), asker, ChooserKind.CARDS).single())
        }
        // A verified browser: a row in the platform's list, filled when the person picks it, on both answers.
        val chrome = "com.android.chrome"
        assertIs<FillRow.Card<String>>(FillPlan.rows(listOf(only), form(chrome, "pay.example"), FillPlan.Asker.VerifiedBrowser).single())
        assertIs<FillRow.Card<String>>(FillPlan.resultRows(listOf(only), form(chrome, "pay.example"), FillPlan.Asker.VerifiedBrowser).single())
    }

    @Test
    fun aCardsValuesLeaveAsAResultOnlyAfterTheArmedPress() {
        val db = code("DatasetBuilder.kt")
        // The card's own result is the one dataset built from a card's values outside a response.
        val callers = listOf("AutofillUnlockActivity.kt", "TrustBrowserActivity.kt", "AppFillConfirmActivity.kt", "CardFillConfirmActivity.kt", "FillChooserActivity.kt", "AndvariAutofillService.kt")
            .filter { code(it).contains("cardResultDataset(") }
        assertEquals(listOf("CardFillConfirmActivity.kt", "FillChooserActivity.kt"), callers)
        assertEquals(1, Regex("fun cardResultDataset\\(").findAll(db).count())

        val confirm = code("CardFillConfirmActivity.kt").substringAfter("private fun confirmAndFill(").substringBefore("override fun onWindowFocusChanged(")
        assertTrue(confirm.indexOf("if (!armed.value) return") in 0 until confirm.indexOf("cardResultDataset("), "the press must be armed first")
        val chooser = code("FillChooserActivity.kt").substringAfter("private fun fillCard(").substringBefore("private fun deliver(")
        assertTrue(chooser.indexOf("if (!armed.value) return") in 0 until chooser.indexOf("cardResultDataset("), "the press must be armed first")
        // A pick in the chooser's list only opens the card's confirm; it fills nothing by itself.
        val pick = code("FillChooserActivity.kt").substringAfter("private fun pick(").substringBefore("private fun back(")
        assertTrue(pick.contains("is FillRow.LoginConfirm, is FillRow.CardConfirm -> {\n                picked.value = row"))
        assertTrue(!pick.contains("fillCard("), "a pick in the list never fills a card")
        // No path counts the rows to skip the list when there is one.
        for (f in listOf("FillChooserActivity.kt", "CardFillConfirmActivity.kt", "AutofillUnlockActivity.kt", "TrustBrowserActivity.kt")) {
            val c = code(f)
            assertTrue(!c.contains(".single()") && !c.contains("size == 1") && !c.contains("singleOrNull()"), "$f takes no lone item as picked")
        }
    }

    @Test
    fun theUnlockAndTheTrustStepHandBackAListNeverADataset() {
        for (f in listOf("AutofillUnlockActivity.kt", "TrustBrowserActivity.kt")) {
            val c = code(f)
            assertTrue(c.contains("EXTRA_AUTHENTICATION_RESULT, response)"), f)
            assertTrue(!c.contains("EXTRA_AUTHENTICATION_RESULT, dataset)"), "$f hands back the platform's list, which fills nothing until a pick")
        }
        val db = code("DatasetBuilder.kt").substringAfter("fun responseForUnlocked(").substringBefore("fun buildUnlockedResponse(")
        assertTrue(db.contains("): FillResponse? {"), "the unlock's answer is a response")
    }

    private fun code(name: String): String = File("src/main/kotlin/io/silencelen/andvari/app/autofill/$name").readText()
        .replace(Regex("/\\*.*?\\*/", RegexOption.DOT_MATCHES_ALL), "")
        .lines().joinToString("\n") { it.substringBefore("//") }
}
