package io.silencelen.andvari.desktop.trust

import io.silencelen.andvari.core.client.restore.RestoreFileLeftOut
import io.silencelen.andvari.core.client.restore.RestoreFileLeftOutReason
import kotlin.test.Test
import kotlin.test.assertEquals

/** A left-out file whose item the backup gives no name: the whole quoted slot of the item's name, quotes included, says so. */
class RestoreUnnamedItemLineTest {
    @Test fun aFileListedTwiceOnAnItemWithNoName_saysAnItemWithNoName() {
        val f = RestoreFileLeftOut("11111111-0000-4000-8000-000000000001", "scan.pdf", 2, RestoreFileLeftOutReason.DUPLICATE, itemName = "")
        assertEquals(
            listOf("“scan.pdf” is listed twice on an item with no name in the backup, so it isn't restored."),
            RestoreFlow.fileLines(listOf(f)).map { it.shown() },
        )
    }
}
