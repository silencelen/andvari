package io.silencelen.andvari.app.autofill

import io.silencelen.andvari.core.client.CardData
import io.silencelen.andvari.core.client.ItemDoc
import io.silencelen.andvari.core.client.VaultItem
import io.silencelen.andvari.core.client.autofill.CardFill
import io.silencelen.andvari.core.client.autofill.FieldKind
import io.silencelen.andvari.core.client.autofill.FormKind
import org.junit.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * A verified browser's card rows, planned by FillPlan alone (no Android, no vault):
 * - building a card row reads no card's values: the release lambda is asked for nothing;
 * - a row covers every card field of the focused frame, a field the card cannot fill included, while the plan at the
 *   pick fills only what the card holds;
 * - a frame with no card-number field gets no card row, and a row never covers another frame's card field.
 * - at the pick, the value gate fills the card's plan only within the row's fields ([FillPlan.cardPick]): a field the
 *   plan names outside the row (another frame's, or one the row leaves out) gets nothing.
 */
class FillPlanCardRowsTest {
    private val browser = "org.mozilla.firefox"
    private val verified = FillPlan.Asker.VerifiedBrowser
    private val number = "4111111111111111"

    private fun field(id: Int, kind: FieldKind, domain: String) =
        FieldOf(id, kind, domain, autofillType = CardFill.AUTOFILL_TYPE_TEXT, webScheme = "https", isHtml = true)

    private fun form(fields: List<FieldOf<Int>>, focus: Int) =
        FormOf(emptyList(), browser, ccFields = fields, formKind = FormKind.CARD, focusedId = focus)

    private fun card(id: String, code: String?) = VaultItem(
        id, "vault-1", 1L, 0L,
        ItemDoc("card", "Visa", card = CardData(cardholderName = "Me Example", number = number, expMonth = "07", expYear = "2031", securityCode = code)),
    )

    private fun cardRows(rows: List<FillRow<Int>>): List<FillRow.Card<Int>> = rows.filterIsInstance<FillRow.Card<Int>>()

    /** A checkout frame: the number (1), the expiry (2) and the security code (3), the focus on the number. */
    private val checkout = form(listOf(field(1, FieldKind.CC_NUMBER, "shop.example"), field(2, FieldKind.CC_EXP, "shop.example"), field(3, FieldKind.CC_CSC, "shop.example")), 1)

    @Test
    fun aVerifiedBrowsersCardRowAsksReleaseForNothing() {
        val whole = card("card-1", "123")
        val askedByRows = ArrayList<String>()
        val askedByResult = ArrayList<String>()
        val rows = cardRows(FillPlan.rows(listOf(whole), checkout, verified, release = { id -> askedByRows += id; whole.takeIf { it.itemId == id } }))
        val result = cardRows(FillPlan.resultRows(listOf(whole), checkout, verified, release = { id -> askedByResult += id; whole.takeIf { it.itemId == id } }))
        assertEquals(listOf("card-1"), rows.map { it.itemId }, "rows: one card row, the card's")
        assertEquals(listOf("card-1"), result.map { it.itemId }, "resultRows: one card row, the card's")
        assertEquals(emptyList(), askedByRows, "rows: building the card row asked release for no value")
        assertEquals(emptyList(), askedByResult, "resultRows: building the card row asked release for no value")
    }

    @Test
    fun aCardWithNoSecurityCodeHasARowCoveringTheCodeFieldWhileThePlanFillsNoCode() {
        val noCode = card("card-2", null)
        val planned = assertNotNull(FillPlan.cardResult(noCode, checkout), "the plan at the pick fills the card").map { it.first }
        assertFalse(3 in planned, "the plan at the pick fills no security code: planned $planned")
        val row = cardRows(FillPlan.rows(listOf(noCode), checkout, verified)).singleOrNull()
        val covered = CardRowSeam.coveredIds(assertNotNull(row, "one card row for the card"))
        assertTrue(3 in covered, "the row covers the frame's security code field (3) though the card has no code: covered $covered")
        assertEquals(listOf(1, 2, 3), covered.sorted(), "the row covers every card field of the focused frame")
    }

    @Test
    fun aFocusedFrameWithNoCardNumberFieldGivesNoCardRow() {
        val whole = card("card-3", "123")
        val noNumberAnywhere = form(listOf(field(1, FieldKind.CC_EXP, "shop.example"), field(2, FieldKind.CC_CSC, "shop.example")), 1)
        val numberElsewhere = form(
            listOf(field(1, FieldKind.CC_EXP, "shop.example"), field(2, FieldKind.CC_CSC, "shop.example"), field(3, FieldKind.CC_NUMBER, "pay.example")),
            1,
        )
        for ((case, f) in listOf("no number field at all" to noNumberAnywhere, "the number field in another frame" to numberElsewhere)) {
            assertEquals(emptyList(), cardRows(FillPlan.rows(listOf(whole), f, verified)), "$case: rows give no card row")
            assertEquals(emptyList(), cardRows(FillPlan.resultRows(listOf(whole), f, verified)), "$case: resultRows give no card row")
        }
    }

    @Test
    fun aCardRowNeverCoversAnotherFramesCardField() {
        val whole = card("card-4", "123")
        val twoFrames = form(
            listOf(
                field(1, FieldKind.CC_NUMBER, "shop.example"), field(2, FieldKind.CC_EXP, "shop.example"), field(3, FieldKind.CC_CSC, "shop.example"),
                field(4, FieldKind.CC_NUMBER, "pay.example"), field(5, FieldKind.CC_CSC, "pay.example"),
            ),
            1,
        )
        for ((case, rows) in listOf("rows" to FillPlan.rows(listOf(whole), twoFrames, verified), "resultRows" to FillPlan.resultRows(listOf(whole), twoFrames, verified))) {
            val row = assertNotNull(cardRows(rows).singleOrNull(), "$case: one card row for the focused frame")
            val covered = CardRowSeam.coveredIds(row)
            assertTrue(covered.isNotEmpty(), "$case: the row covers the focused frame's fields")
            assertTrue(covered.none { it == 4 || it == 5 }, "$case: the row covers no field of the other frame: covered $covered")
            assertTrue(covered.all { it in listOf(1, 2, 3) }, "$case: the row covers only the focused frame's fields: covered $covered")
        }
    }

    @Test
    fun theGateFillsThePlanOnlyWithinTheRowAndNothingItNamesOutsideIt() {
        val whole = card("card-5", "123")
        val fields = listOf(
            field(1, FieldKind.CC_NUMBER, "shop.example"), field(2, FieldKind.CC_EXP, "shop.example"), field(3, FieldKind.CC_CSC, "shop.example"),
            field(4, FieldKind.CC_NUMBER, "pay.example"), field(5, FieldKind.CC_CSC, "pay.example"),
        )
        val atShop = form(fields, 1)
        val atPay = form(fields, 4)
        val planned = assertNotNull(FillPlan.cardResult(whole, atShop), "rig: the plan at the pick fills the card").map { it.first }
        assertTrue(1 in planned && 3 in planned, "rig: the plan names the focused frame's number and code: planned $planned")
        assertTrue(planned.none { it == 4 || it == 5 }, "rig: the plan names no field of the other frame: planned $planned")
        val own = assertNotNull(cardRows(FillPlan.rows(listOf(whole), atShop, verified)).singleOrNull(), "rig: the focused frame's card row")
        val other = assertNotNull(cardRows(FillPlan.rows(listOf(whole), atPay, verified)).singleOrNull(), "rig: the other frame's card row")
        assertEquals(listOf(4, 5), other.fieldIds.sorted(), "rig: the other frame's row covers that frame's card fields")

        // The row's own fields: every field the plan names is within the row, so each is filled.
        assertEquals(planned.sorted(), FillPlan.cardPick(own, whole, atShop).map { it.first }.sorted(), "the row's own fields are filled")
        // A row of another frame: every field the plan names is another frame's card field for it, so nothing is set.
        assertEquals(emptyList(), FillPlan.cardPick(other, whole, atShop), "another frame's row: nothing the plan names is set")
        // A row that leaves out a field the plan names (the code, 3): nothing is set there; the row's own fields are filled.
        val partial = own.copy(fieldIds = own.fieldIds.filter { it != 3 } + listOf(4, 5))
        val filled = FillPlan.cardPick(partial, whole, atShop).map { it.first }
        assertFalse(3 in filled, "the code field (3), named by the plan outside the row, gets nothing: filled $filled")
        assertTrue(filled.none { it == 4 || it == 5 }, "the row's fields of the other frame, not planned, get nothing: filled $filled")
        assertEquals(planned.filter { it != 3 }.sorted(), filled.sorted(), "the row's own fields the plan names are filled: filled $filled")
    }
}
