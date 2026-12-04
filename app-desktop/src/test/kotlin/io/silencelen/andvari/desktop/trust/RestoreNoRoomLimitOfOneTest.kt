package io.silencelen.andvari.desktop.trust

import io.silencelen.andvari.core.app.CopyKey
import io.silencelen.andvari.core.client.items.Shortfall
import io.silencelen.andvari.core.model.wire.QuotaName
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse

/**
 * A restore with no room names the item limit as the shared code does: one item over a limit of one item is said with
 * the limit in its one-form, one item over a larger limit with the line for one item over.
 */
class RestoreNoRoomLimitOfOneTest {
    private fun limitLine(limit: Long): String =
        RestoreFlow.noRoomLines(listOf(Shortfall(QuotaName.ITEMS, limit, limit, 1))).drop(1).single().shown()

    private fun key(name: String): CopyKey = CopyKey.entries.single { it.name == name }

    @Test
    fun oneItemOverALimitOfOneItemSaysTheLimitInItsOneForm() {
        assertEquals(key("SPACE_SHORT_ITEMS_ONE_OVER_LIMIT_ONE").english, limitLine(1))
        assertFalse("limit of 1 items" in limitLine(1), limitLine(1))
    }

    private fun limitLine(limit: Long, by: Long): String =
        RestoreFlow.noRoomLines(listOf(Shortfall(QuotaName.ITEMS, limit, limit, by))).drop(1).single().shown()

    @Test
    fun severalItemsOverALimitOfOneItemSayTheLimitInItsOneFormAndTheCountOver() {
        assertEquals(key("SPACE_SHORT_ITEMS_LIMIT_ONE").english.replace("{1}", "3"), limitLine(1, 3))
        assertFalse("limit of 1 items" in limitLine(1, 3), limitLine(1, 3))
        assertEquals(key("SPACE_SHORT_ITEMS_ONE_OVER_LIMIT_ONE").english, limitLine(1, 1))
        assertEquals(CopyKey.SPACE_SHORT_ITEMS.english.replace("{0}", "2").replace("{1}", "3"), limitLine(2, 3))
    }

    @Test
    fun oneItemOverALimitOfTwoItemsSaysTheLineForOneItemOver() {
        assertEquals(CopyKey.SPACE_SHORT_ITEMS_ONE_OVER.english.replace("{0}", "2"), limitLine(2))
    }
}
