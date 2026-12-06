package io.silencelen.andvari.app.autofill

import android.service.autofill.SaveInfo
import android.view.autofill.AutofillId
import io.silencelen.andvari.app.store.ROBOLECTRIC_SDK
import io.silencelen.andvari.core.client.autofill.FieldKind
import io.silencelen.andvari.core.client.autofill.FormKind
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

/**
 * "Save to andvari?" names only what a save from autofill keeps. [AutofillSave.capture] keeps the user name
 * and the password and nothing of a card, so the save info a form gets carries no card type: the system dialog
 * never offers to save a card that would then be dropped, and a form with only a card gets no save offer at all.
 * Runs on the real framework classes, so the [SaveInfo] that [DatasetBuilder.saveInfoFor] builds is read as built.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [ROBOLECTRIC_SDK])
class NoCardSaveOfferTest {
    private var nextId = 1000

    private fun id(): AutofillId =
        AutofillId::class.java.getDeclaredConstructor(Int::class.javaPrimitiveType).newInstance(nextId++)

    private fun field(kind: FieldKind): ParsedField = FieldOf(id(), kind, webDomain = null)

    private fun typeOf(info: SaveInfo): Int = SaveInfo::class.java.getMethod("getType").invoke(info) as Int

    @Suppress("UNCHECKED_CAST")
    private fun requiredOf(info: SaveInfo): List<AutofillId> =
        (SaveInfo::class.java.getMethod("getRequiredIds").invoke(info) as Array<AutofillId>?)?.toList().orEmpty()

    private fun card(): List<ParsedField> = listOf(
        field(FieldKind.CC_NUMBER), field(FieldKind.CC_EXP_MONTH), field(FieldKind.CC_EXP_YEAR), field(FieldKind.CC_CSC),
    )

    @Test
    fun aLoginAndCardFormOffersToSaveTheLoginOnlyNeverTheCard() {
        val user = field(FieldKind.USERNAME)
        val pw = field(FieldKind.PASSWORD)
        val form = ParsedForm(listOf(user, pw), "com.example.shop", ccFields = card(), formKind = FormKind.MIXED)
        val info = assertNotNull(DatasetBuilder.saveInfoFor(form), "the login half is still offered")
        val type = typeOf(info)
        assertEquals(0, type and SaveInfo.SAVE_DATA_TYPE_CREDIT_CARD, "no card type: a card from autofill is not kept")
        assertEquals(SaveInfo.SAVE_DATA_TYPE_PASSWORD or SaveInfo.SAVE_DATA_TYPE_USERNAME, type)
        assertContentEquals(listOf(pw.id), requiredOf(info), "the password alone triggers the offer")
    }

    @Test
    fun aCardOnlyFormGetsNoSaveOffer() {
        val form = ParsedForm(emptyList(), "com.example.shop", ccFields = card(), formKind = FormKind.CARD)
        assertNull(DatasetBuilder.saveInfoFor(form), "nothing on the form is kept, so nothing is offered")
    }

    @Test
    fun aLoginFormIsOfferedAsBefore() {
        val user = field(FieldKind.USERNAME)
        val pw = field(FieldKind.PASSWORD)
        val withUser = assertNotNull(DatasetBuilder.saveInfoFor(ParsedForm(listOf(user, pw), "com.example.app")))
        assertEquals(SaveInfo.SAVE_DATA_TYPE_PASSWORD or SaveInfo.SAVE_DATA_TYPE_USERNAME, typeOf(withUser))
        assertContentEquals(listOf(pw.id), requiredOf(withUser))

        val pwOnly = field(FieldKind.PASSWORD)
        val passwordOnly = assertNotNull(DatasetBuilder.saveInfoFor(ParsedForm(listOf(pwOnly), "com.example.app")))
        assertEquals(SaveInfo.SAVE_DATA_TYPE_PASSWORD, typeOf(passwordOnly))
        assertContentEquals(listOf(pwOnly.id), requiredOf(passwordOnly))
    }

    @Test
    fun aFormWithNothingToKeepGetsNoSaveOffer() {
        assertNull(DatasetBuilder.saveInfoFor(ParsedForm(listOf(field(FieldKind.USERNAME)), "com.example.app")))
    }
}
