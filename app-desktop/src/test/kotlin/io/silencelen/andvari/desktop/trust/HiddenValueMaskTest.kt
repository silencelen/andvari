package io.silencelen.andvari.desktop.trust

import androidx.compose.runtime.mutableStateMapOf
import io.silencelen.andvari.core.app.SecretField
import io.silencelen.andvari.core.app.content.FakeVaultContent
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * A hidden value in an item's view draws the same eight dots whatever its length, so the mask tells nothing about it;
 * a card number keeps its last four, as the lists show it. The dots are never read out, and Show does not move the row.
 */
class HiddenValueMaskTest {
    private val personal = FakeVaultContent.PERSONAL_VAULT_ID
    private val eight = "•".repeat(8)
    private val longValue = "pw-" + "x".repeat(61)

    @Test
    fun aShortAndALongPasswordShowTheSameEightDots() {
        val c = FakeVaultContent()
        val short = assertNotNull(c.itemDetail(c.seedLogin(personal, "Short", "ana", "pw-a1", "https://short.test")))
        val long = assertNotNull(c.itemDetail(c.seedLogin(personal, "Long", "ana", longValue, "https://long.test")))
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
    fun theDotsAreNeverReadOutAndShowDoesNotMoveTheRow() {
        val c = FakeVaultContent()
        val id = c.seedLogin(personal, "Long", "ana", longValue, "https://long.test")
        val d = assertNotNull(c.itemDetail(id))
        val copy = UiText.ph(Placeholder.ITEM_COPY).shown()
        val hidden = RestoreTestKit.Drawn { SecretRow(Placeholder.ITEM_PASSWORD, SecretField.PASSWORD, c, d, mutableStateMapOf(), {}) }
        val lines = hidden.lines()
        assertFalse(lines.any { '•' in it }, "no text a screen reader reads holds the dots: $lines")
        val maskedCopy = assertNotNull(hidden.bounds(copy))
        hidden.close()
        val open = mutableStateMapOf(SecretField.PASSWORD to assertNotNull(c.revealSecret(id, SecretField.PASSWORD)))
        val shown = RestoreTestKit.Drawn { SecretRow(Placeholder.ITEM_PASSWORD, SecretField.PASSWORD, c, d, open, {}) }
        assertTrue(shown.lines().any { longValue in it }, "Show draws the value")
        val shownCopy = assertNotNull(shown.bounds(copy))
        shown.close()
        assertEquals(maskedCopy.left, shownCopy.left, "the value's area keeps its width at Show")
        assertEquals(maskedCopy.top, shownCopy.top, "the row keeps its place at Show")
    }

    @Test
    fun theStandInCarriesTheFieldsOwnNameForAScreenReader() {
        val items = File("src/main/kotlin/io/silencelen/andvari/desktop/trust/VaultItemsScreens.kt").readText()
        val row = items.substringAfter("internal fun SecretRow(").substringBefore("\n}\n")
        assertTrue("hiddenStandIn(field, d)" in row, row)
        assertTrue("clearAndSetSemantics { contentDescription = hiddenSpoken(field, d, name) }" in row, row)
        assertTrue("Modifier.weight(1f)" in row, "the value takes the row's free width, hidden or shown")
        // After Show the value is drawn as plain text, so a screen reader reads the value itself.
        assertTrue("Text(value, Modifier.weight(1f), " in row, row)
    }

    @Test
    fun aShortAndALongSecretAreReadTheSameAsTheirNameAndHidden() {
        val c = FakeVaultContent()
        val short = assertNotNull(c.itemDetail(c.seedLogin(personal, "Short", "ana", "pw-a1", "https://short.test")))
        val long = assertNotNull(c.itemDetail(c.seedLogin(personal, "Long", "ana", longValue, "https://long.test")))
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
}
