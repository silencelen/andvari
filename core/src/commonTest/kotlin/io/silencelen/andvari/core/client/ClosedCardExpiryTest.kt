package io.silencelen.andvari.core.client

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * A card's "has expiry" fact, closed or whole: it is yes only when the month and the year both parse (the month 1 to 12,
 * the year two or four digits), the same rule the web vault and the extension keep, so a fill offer never says a card
 * has an expiry that no fill could write.
 */
class ClosedCardExpiryTest {
    private fun card(month: String?, year: String?) =
        ItemDoc(type = "card", name = "Card", card = CardData(number = "4242424242424242", expMonth = month, expYear = year))

    @Test
    fun anExpiryThatDoesNotParse_isNoExpiry_closedOrWhole() {
        val unreadable = listOf("13" to "2031", "00" to "2031", "ab" to "2031", "07" to "abc", "07" to "203", "07" to "20311")
        for ((m, y) in unreadable) {
            val whole = card(m, y)
            assertFalse(ItemClosed.hasCardExpiry(ItemClosed.close(whole)), "a closed card with $m/$y has no expiry")
            assertFalse(ItemClosed.hasCardExpiry(whole), "a whole card with $m/$y has no expiry")
        }
    }

    @Test
    fun anExpiryThatParses_isAnExpiry_closedOrWhole() {
        val readable = listOf("07" to "2031", "7" to "31", "12" to "2099", " 01 " to "30")
        for ((m, y) in readable) {
            val whole = card(m, y)
            assertTrue(ItemClosed.hasCardExpiry(ItemClosed.close(whole)), "a closed card with $m/$y has an expiry")
            assertTrue(ItemClosed.hasCardExpiry(whole), "a whole card with $m/$y has an expiry")
        }
    }

    @Test
    fun halfAnExpiry_isNoExpiry_andClosedAndWholeAgree() {
        val cases = listOf("07" to null, null to "2031", "" to "2031", "07" to "", null to null, "13" to "2031", "07" to "2031")
        for ((m, y) in cases) {
            val whole = card(m, y)
            assertEquals(ItemClosed.hasCardExpiry(whole), ItemClosed.hasCardExpiry(ItemClosed.close(whole)), "closed and whole agree on $m/$y")
        }
        assertFalse(ItemClosed.hasCardExpiry(ItemClosed.close(card("07", null))), "a month alone is no expiry")
        assertFalse(ItemClosed.hasCardExpiry(ItemClosed.close(card(null, "2031"))), "a year alone is no expiry")
    }
}
