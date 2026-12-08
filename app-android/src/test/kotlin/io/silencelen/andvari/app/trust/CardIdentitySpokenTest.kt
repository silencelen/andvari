package io.silencelen.andvari.app.trust

import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsConfiguration
import androidx.compose.ui.semantics.SemanticsModifier
import androidx.compose.ui.semantics.SemanticsProperties
import io.silencelen.andvari.core.app.ItemSummary
import io.silencelen.andvari.core.app.content.FakeVaultContent
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

/**
 * A card's identity line ("Visa ••4242") keeps its dots on the screen, but a screen reader says the network and the last
 * four in words, or the last four alone where the network is not known; it never reads a dot.
 */
class CardIdentitySpokenTest {
    private val personal = FakeVaultContent.PERSONAL_VAULT_ID
    private val home = File("src/main/kotlin/io/silencelen/andvari/app/trust/VaultHome.kt").readText()
    private val items = File("src/main/kotlin/io/silencelen/andvari/app/trust/VaultItemsScreens.kt").readText()

    private fun cardRow(brand: String?, lastFour: String?) =
        ItemSummary("c1", "Everyday", "card", null, null, false, false, false, cardBrand = brand, cardLastFour = lastFour)

    @Test
    fun aCardRowOfAKnownNetworkIsReadAsItsNetworkAndLastFour() {
        val row = cardRow("Visa", "4242")
        assertEquals("Visa ••4242", rowSecondLine(row))
        val spoken = assertNotNull(rowSecondLineSpoken(row))
        assertEquals(UiText.ph(Placeholder.ITEM_CARD_IDENTITY_SPOKEN, "Visa", "4242").shown(), spoken)
        assertEquals("Visa ending in 4242", spoken)
        assertFalse('•' in spoken)
    }

    @Test
    fun aCardRowOfAnUnknownNetworkIsReadByItsLastFour() {
        val row = cardRow(null, "9123")
        val spoken = assertNotNull(rowSecondLineSpoken(row))
        assertEquals(UiText.ph(Placeholder.ITEM_CARD_IDENTITY_UNKNOWN_SPOKEN, "9123").shown(), spoken)
        assertEquals("Card ending in 9123", spoken)
        assertFalse('•' in spoken)
    }

    @Test
    fun onlyACardRowWithItsLastFourGetsAReadingOfItsOwn() {
        assertNull(rowSecondLineSpoken(cardRow("Visa", null)))
        assertNull(rowSecondLineSpoken(ItemSummary("l1", "Mail", "login", "pat", "mail.example.com", false, false, false)))
    }

    @Test
    fun anItemsKindLineReadsTheCardSummaryInWords() {
        val c = FakeVaultContent()
        val card = assertNotNull(c.itemDetail(c.seedCard(personal, "Everyday", "4242424242424242", "12", "2099")))
        val summary = assertNotNull(card.card).summary
        assertEquals("Visa ••4242", summary)
        assertEquals("Visa ending in 4242", cardIdentitySpoken(summary))
        val spoken = assertNotNull(kindLineSpoken(listOf("Card", summary, "Personal"), summary))
        assertEquals("Card · Visa ending in 4242 · Personal", spoken)
        assertFalse('•' in spoken)
        assertEquals("Card ending in 9123", cardIdentitySpoken("••9123"))
        assertNull(cardIdentitySpoken("card"))
        assertNull(kindLineSpoken(listOf("Login", "Personal"), null))
    }

    @Test
    fun theRowAndTheKindLineAreReadWithTheirSpokenText() {
        val row = home.substringAfter("internal fun ItemCard(").substringBefore("\n}\n")
        assertTrue(row.contains("spokenAs(rowSecondLineSpoken(item))"), "the list row's second line is read in words")
        val detail = items.substringAfter("Text(d.name, style = MaterialTheme.typography.headlineMedium)").substringBefore("LoginHealthLine")
        assertTrue(detail.contains("spokenAs(kindLineSpoken("), "the item's kind line is read in words")
    }

    /** The semantics [m] gives the node it is set on: those of its last semantics element, or null where it sets none. */
    @Suppress("DEPRECATION")
    private fun semanticsOf(m: Modifier): SemanticsConfiguration? =
        m.foldIn<SemanticsConfiguration?>(null) { found, e -> (e as? SemanticsModifier)?.semanticsConfiguration ?: found }

    @Test
    fun aLineWithItsOwnReadingIsReadAsThoseWordsAloneAndNeverItsDots() {
        for ((row, words) in listOf(cardRow("Visa", "4242") to "Visa ending in 4242", cardRow(null, "9123") to "Card ending in 9123")) {
            val spoken = assertNotNull(rowSecondLineSpoken(row))
            val node = assertNotNull(semanticsOf(Modifier.spokenAs(spoken)), "the line gets a reading of its own")
            assertEquals(listOf(words), node[SemanticsProperties.ContentDescription], "it is read as the words")
            assertTrue(node.isClearingSemantics, "and the drawn text under it, with its dots, is not read as well")
            assertFalse(node[SemanticsProperties.ContentDescription].any { '•' in it })
        }
        val kind = assertNotNull(semanticsOf(Modifier.spokenAs(kindLineSpoken(listOf("Card", "Visa ••4242", "Personal"), "Visa ••4242"))))
        assertEquals(listOf("Card · Visa ending in 4242 · Personal"), kind[SemanticsProperties.ContentDescription])
        assertTrue(kind.isClearingSemantics)
    }

    @Test
    fun aLineWithoutItsOwnReadingIsLeftAsDrawn() {
        assertSame(Modifier, Modifier.spokenAs(null))
        assertNull(semanticsOf(Modifier.spokenAs(kindLineSpoken(listOf("Login", "Personal"), null))))
    }
}
