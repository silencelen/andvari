package io.silencelen.andvari.core.app.content

import io.silencelen.andvari.core.client.ApiException
import io.silencelen.andvari.core.client.HouseholdCopy
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The owner of a shared vault renames it on a device that doesn't know yet that the vault was deleted. The server refuses that, and
 * only the vault's owner gets this answer. How long a deleted vault can be restored is the server's own setting, and the answer doesn't
 * say it. So the line names no day and no period.
 */
class ARefusalOfADeletedVaultNamesNoTimeTest {
    /** A word for a day or a period of time. */
    private val namesATime = Regex("\\b(hours?|days?|weeks?|months?|until|tomorrow)\\b", RegexOption.IGNORE_CASE)

    /** RED: the line named a few more days. */
    @Test
    fun theOwnerReadsNoDayAndNoPeriod() {
        val refused = ApiException(410, "vault_deleted", "gone")
        val lines = mapOf(
            "a change of the vault" to ContentCopy.forRefusal("vault_deleted", 410, ContentCopy.During.OTHER),
            "a save" to ContentCopy.forRefusal("vault_deleted", 410, ContentCopy.During.SAVE),
            "any other request" to HouseholdCopy.forError(refused),
            "a save, in the older map" to HouseholdCopy.forSaveError(refused),
        )
        for ((where, line) in lines) {
            assertTrue(line.startsWith("This vault was deleted."), "rig: the line says what happened, after $where: $line")
            assertNull(namesATime.find(line)?.value, "the line names no time, after $where: $line")
            assertEquals("This vault was deleted. If you want it back, restore it now: this server erases deleted vaults after a while.", line, where)
        }
    }
}
