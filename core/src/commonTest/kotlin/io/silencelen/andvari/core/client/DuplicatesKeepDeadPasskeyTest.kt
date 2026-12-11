package io.silencelen.andvari.core.client

import io.silencelen.andvari.core.client.items.PasskeyKeptRig.BLANK_TEXTS
import io.silencelen.andvari.core.client.items.PasskeyKeptRig.KEY
import io.silencelen.andvari.core.client.items.PasskeyKeptRig.OTHER_CRED
import io.silencelen.andvari.core.client.items.PasskeyKeptRig.loginJson
import io.silencelen.andvari.core.client.items.PasskeyKeptRig.recordJson
import io.silencelen.andvari.core.client.items.PasskeyKeptRig.str
import kotlinx.serialization.json.Json
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

/**
 * "Keep this one" and a passkey record whose private key is blank (it cannot sign), as the web's keep does: such a record
 * is no passkey. A kept login holding one never keeps it over a keyed passkey of a copy being removed (that is refused, as
 * two different passkeys are), and a copy's dead record is never carried nor counted against a keyed one.
 */
class DuplicatesKeepDeadPasskeyTest {
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
    private val vault = "bbbbbbbb-bbbb-4bbb-8bbb-bbbbbbbbbbbb"
    private val keepId = "11111111-0000-4000-8000-000000000001"
    private val otherId = "11111111-0000-4000-8000-000000000002"
    private val thirdId = "11111111-0000-4000-8000-000000000003"

    private fun item(id: String, name: String, passkeyJson: String?, updatedAt: Long) =
        VaultItem(id, vault, 6, updatedAt, json.decodeFromString(ItemDoc.serializer(), loginJson(name, passkeyJson)))

    private fun keep(items: List<VaultItem>): Duplicates.KeepPlan =
        Duplicates.planKeep(items, items.map { it.itemId }, keepId, { "owner" }, 1_000)

    @Test
    fun aKeptLoginHoldingADeadRecordIsRefusedOverACopysKeyedPasskey() {
        for ((text, label) in BLANK_TEXTS) {
            val plan = keep(listOf(item(keepId, "Shed", recordJson(str(text)), 2), item(otherId, "Shed", recordJson(str(KEY)), 1)))
            assertNull(plan.keep, "$label: nothing is planned")
            assertEquals(Duplicates.REFUSAL_PASSKEYS, plan.keepRefusal, label)
        }
    }

    @Test
    fun aCopysDeadRecordIsNotCountedAgainstAnotherCopysKeyedPasskey_whichIsCarried() {
        for ((text, label) in BLANK_TEXTS) {
            val plan = keep(
                listOf(
                    item(keepId, "Shed", null, 3),
                    item(otherId, "Shed", recordJson(str(text), credentialId = OTHER_CRED), 2),
                    item(thirdId, "Shed", recordJson(str(KEY)), 1),
                ),
            )
            val kept = assertNotNull(plan.keep, "$label: planned, refused with ${plan.keepRefusal}")
            assertEquals(KEY, kept.doc.login?.passkey?.privateKey, "$label: the keyed passkey is carried")
        }
    }

    @Test
    fun controlAKeptLoginHoldingADeadRecordWithNoKeyedPasskeyAmongTheCopiesKeepsItsValueForThePushToDrop() {
        for ((text, label) in BLANK_TEXTS) {
            val plan = keep(listOf(item(keepId, "Shed", recordJson(str(text)), 2), item(otherId, "Shed", null, 1)))
            val kept = assertNotNull(plan.keep, label)
            assertEquals(text, kept.doc.login?.passkey?.privateKey, label)
        }
    }

    @Test
    fun controlAKeptLoginsKeyedPasskeyStaysAndACopysKeyedPasskeyIsCarriedIntoOneWithout() {
        for ((text, label) in BLANK_TEXTS) {
            val own = keep(listOf(item(keepId, "Shed", recordJson(str(KEY)), 2), item(otherId, "Shed", recordJson(str(text)), 1)))
            assertEquals(KEY, assertNotNull(own.keep, label).doc.login?.passkey?.privateKey, "$label: its own")
        }
        val carried = keep(listOf(item(keepId, "Shed", null, 2), item(otherId, "Shed", recordJson(str(KEY)), 1)))
        assertEquals(KEY, assertNotNull(carried.keep).doc.login?.passkey?.privateKey, "carried")
    }
}
