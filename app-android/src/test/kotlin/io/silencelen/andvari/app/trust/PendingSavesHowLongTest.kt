package io.silencelen.andvari.app.trust

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue

/**
 * The list of logins from autofill to check says how long each one is kept: the content removes a caught login at its
 * first read 30 days after it was caught, listed or not.
 */
class PendingSavesHowLongTest {
    @Test
    fun theListSaysHowLongEachLoginIsKeptWhileAnyIsListed() {
        for (listed in listOf(1, 4)) {
            assertEquals(listOf(Placeholder.PENDING_SAVES_HOW_LONG), pendingSavesLines(listed).map { assertIs<UiText.Ph>(it).placeholder }, "listed: $listed")
        }
        assertEquals(emptyList(), pendingSavesLines(0), "nothing listed: nothing said")
    }

    @Test
    fun theLineStandsUnderTheTitleAndAboveTheRows() {
        val src = File("src/main/kotlin/io/silencelen/andvari/app/trust/VaultItemsScreens.kt").readText()
        val section = src.substringAfter("private fun AutofillSavesSection(").substringBefore("\n}\n")
        val title = section.indexOf("Say(Placeholder.PENDING_SAVES,")
        val line = section.indexOf("pendingSavesLines(state.pendingSaves.size)")
        val rows = section.indexOf("state.pendingSaves.forEach")
        assertTrue(title in 0 until line, "under the title")
        assertTrue(line < rows, "above the rows")
    }
}
