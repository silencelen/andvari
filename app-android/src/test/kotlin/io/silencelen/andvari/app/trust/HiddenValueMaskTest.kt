package io.silencelen.andvari.app.trust

import androidx.compose.ui.Modifier
import io.silencelen.andvari.core.app.SecretField
import io.silencelen.andvari.core.app.content.FakeVaultContent
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNotSame
import kotlin.test.assertSame
import kotlin.test.assertTrue

/**
 * A hidden value in an item's view draws the same eight dots whatever its length, so the mask tells nothing about it;
 * a card number keeps its last four, as the lists show it. The dots are never read out, and Show does not move the row.
 */
class HiddenValueMaskTest {
    private val personal = FakeVaultContent.PERSONAL_VAULT_ID
    private val eight = "•".repeat(8)
    private val items = File("src/main/kotlin/io/silencelen/andvari/app/trust/VaultItemsScreens.kt").readText()

    @Test
    fun aShortAndALongPasswordShowTheSameEightDots() {
        assertEquals(eight, MASK)
        val c = FakeVaultContent()
        val short = assertNotNull(c.itemDetail(c.seedLogin(personal, "Short", "ana", "pw-a1", "https://short.test")))
        val long = assertNotNull(c.itemDetail(c.seedLogin(personal, "Long", "ana", "pw-" + "x".repeat(61), "https://long.test")))
        assertEquals(eight, hiddenStandIn(SecretField.PASSWORD, short))
        assertEquals(eight, hiddenStandIn(SecretField.PASSWORD, long))
        for (field in listOf(SecretField.NOTES, SecretField.CARD_CODE, SecretField.TOTP_SECRET)) {
            assertEquals(eight, hiddenStandIn(field, long), field.name)
        }
    }

    @Test
    fun aHiddenCardNumberKeepsItsLastFourAsTheListsShowIt() {
        val c = FakeVaultContent()
        val card = assertNotNull(c.itemDetail(c.seedCard(personal, "Everyday", "4242424242424242", "12", "2099")))
        assertEquals("••4242", hiddenStandIn(SecretField.CARD_NUMBER, card))
        assertEquals(eight, hiddenStandIn(SecretField.CARD_CODE, card))
    }

    @Test
    fun theStandInIsDrawnInTheValuesPlaceAndReadAsTheFieldsName() {
        val row = items.substringAfter("internal fun SecretRow(").substringBefore("\n}\n")
        assertTrue("hiddenStandIn(field, d)" in row, row)
        assertFalse("Text(MASK" in row, "the row draws the stand-in, not a mask of its own")
        assertTrue("clearAndSetSemantics { contentDescription = hiddenSpoken(field, d, name) }" in row, "the dots are read as the field's name, hidden")
        // After Show the value is drawn as plain text, so a screen reader reads the value itself.
        assertTrue("Text(value, Modifier.weight(1f), " in row, row)
        // Hidden and shown, the value takes the row's free width, so Show neither widens nor narrows it.
        assertEquals(2, Regex("""Modifier\.weight\(1f\)""").findAll(row).count(), row)
    }

    @Test
    fun anEarlierVersionsHiddenPasswordIsReadAsItsName() {
        val history = items.substringAfter("h.versions.forEach { v ->").substringBefore("ButtonRow {")
        assertTrue("shown[v.rev] ?: MASK" in history, history)
        assertTrue("hiddenName(shown[v.rev] == null" in history, history)
        val named = items.substringAfter("internal fun Modifier.hiddenName(").substringBefore("\n\n")
        assertTrue("contentDescription = UiText.ph(Placeholder.ITEM_HIDDEN_SPOKEN, name).shown()" in named, named)
    }

    @Test
    fun aShortAndALongSecretAreReadTheSameAsTheirNameAndHidden() {
        val c = FakeVaultContent()
        val short = assertNotNull(c.itemDetail(c.seedLogin(personal, "Short", "ana", "pw-a1", "https://short.test")))
        val long = assertNotNull(c.itemDetail(c.seedLogin(personal, "Long", "ana", "pw-" + "x".repeat(61), "https://long.test")))
        val name = UiText.ph(Placeholder.ITEM_PASSWORD).shown()
        val spoken = UiText.ph(Placeholder.ITEM_HIDDEN_SPOKEN, name).shown()
        assertEquals("Password, hidden", spoken)
        assertEquals(spoken, hiddenSpoken(SecretField.PASSWORD, short, name))
        assertEquals(spoken, hiddenSpoken(SecretField.PASSWORD, long, name))
        val notes = UiText.ph(Placeholder.ITEM_NOTES).shown()
        assertEquals(UiText.ph(Placeholder.ITEM_HIDDEN_SPOKEN, notes).shown(), hiddenSpoken(SecretField.NOTES, long, notes))
        for (said in listOf(hiddenSpoken(SecretField.PASSWORD, short, name), hiddenSpoken(SecretField.PASSWORD, long, name))) {
            assertFalse('•' in said || said.any { it.isDigit() }, "neither a dot nor a count is said: $said")
        }
    }

    @Test
    fun aHiddenCardNumberIsReadByItsLastFour() {
        val c = FakeVaultContent()
        val card = assertNotNull(c.itemDetail(c.seedCard(personal, "Everyday", "4242424242424242", "12", "2099")))
        val number = UiText.ph(Placeholder.ITEM_CARD_NUMBER).shown()
        assertEquals(UiText.ph(Placeholder.ITEM_CARD_NUMBER_HIDDEN_SPOKEN, "4242").shown(), hiddenSpoken(SecretField.CARD_NUMBER, card, number))
        assertEquals("Card number ending in 4242", hiddenSpoken(SecretField.CARD_NUMBER, card, number))
        val code = UiText.ph(Placeholder.ITEM_CARD_CODE).shown()
        assertEquals(UiText.ph(Placeholder.ITEM_HIDDEN_SPOKEN, code).shown(), hiddenSpoken(SecretField.CARD_CODE, card, code))
    }

    @Test
    fun aShownValueKeepsItsOwnReading() {
        assertSame(Modifier, Modifier.hiddenName(false, UiText.ph(Placeholder.ITEM_PASSWORD).shown()))
        assertNotSame(Modifier, Modifier.hiddenName(true, UiText.ph(Placeholder.ITEM_PASSWORD).shown()))
    }
}
