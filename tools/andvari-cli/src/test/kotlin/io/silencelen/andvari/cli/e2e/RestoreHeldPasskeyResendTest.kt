package io.silencelen.andvari.cli.e2e

import io.silencelen.andvari.core.client.BackupPayload
import io.silencelen.andvari.core.client.BackupVault
import io.silencelen.andvari.core.client.restore.RestoreResult
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * A restore whose send the server took while its answer was lost, then run again (the "Try again" road): the item is sent
 * again with what that send carried. A backup passkey with a credential id the personal vault already holds is left out
 * on that road too: its item is restored without it, and the person's own passkey stays as it is.
 *
 * Bed: as [RestoreFirstSyncFailedKeepsTest] (a device that can lose one push's answer), with files as
 * [PlantedPasskeyRestoreTest] makes them.
 */
class RestoreHeldPasskeyResendTest {
    private val f = PlantedFiles
    private val personal = BackupVault(f.PERSONAL, "personal", "Personal", "owner")

    private fun login(h: PlantedHeld): JsonObject = h.doc["login"]!!.jsonObject

    /** The record of the run of the file whose items include [itemId] (by its id in the file), as this device keeps it. */
    private fun record(w: Watched, itemId: String): JsonObject {
        val all = w.dir.listFiles().orEmpty().filter { it.name.endsWith(".json") }.map { Json.parseToJsonElement(it.readText()).jsonObject }
        return all.single { r -> (r["items"] as? JsonObject)?.containsKey(itemId) == true && (r["sending"] as? JsonObject)?.containsKey(itemId) == true }
    }

    @Test fun aSendWhoseAnswerWasLost_sentAgain_leavesOutTheBackupsPasskey_andKeepsThePersons() {
        TestServer().use { it.journey {
            val w = watchedAlice()
            val a = w.session
            // The person's own passkey for Shop, from their own backup.
            val mine = BackupPayload(
                exportedAt = 1_760_000_000_000L, origin = a.origin, userId = a.userId, identityFingerprint = a.held.session.account.accountId(a.host.crypto),
                vaults = listOf(personal), items = listOf(f.login(1, f.PERSONAL, "Shop", f.record("shop.example", f.OWN_KEY))),
            )
            assertIs<RestoreResult.Done>(w.restore().restore(f.opened(f.sealed(mine, emptyList(), "eeeeeeee-eeee-4eee-8eee-eeeeeeeee961")), setOf(f.PERSONAL)))
            val own = assertNotNull(plantedHeld(a).single { h -> h.name == "Shop" }.let { h -> login(h)["passkey"] as? JsonObject })
            assertEquals(f.OWN_KEY, own["privateKey"]?.jsonPrimitive?.content)

            // Another account's backup: "Shop login" with the person's credential id and site, a day later, another key.
            val theirs = BackupPayload(
                exportedAt = 1_760_000_000_000L, origin = a.origin, userId = "0f0f0f0f-0f0f-4f0f-8f0f-0f0f0f0f0f0f", identityFingerprint = "",
                vaults = listOf(personal),
                items = listOf(f.login(2, f.PERSONAL, "Shop login", f.record("shop.example", f.PLANTED_KEY).copy(createdAt = 1_764_979_200_000L + 86_400_000L))),
            )
            val opened = f.opened(f.sealed(theirs, emptyList(), "eeeeeeee-eeee-4eee-8eee-eeeeeeeee962"))
            w.loseNextPush.set(true)
            assertIs<RestoreResult.Stopped>(w.restore().restore(opened, setOf(f.PERSONAL)), "the first run stops at the lost answer")

            // The send reached the server, and the record still holds what it carried: the next run sends it again.
            val r = record(w, f.id(2))
            val newId = r["items"]!!.jsonObject[f.id(2)]!!.jsonPrimitive.content
            a.sync()
            assertTrue(newId in a.items.liveItemIds(), "the server holds the item the lost answer was for")

            assertIs<RestoreResult.Done>(w.restore().restore(opened, setOf(f.PERSONAL)), "the run sent again ends")
            val held = plantedHeld(a)
            assertEquals(listOf("Shop", "Shop login"), held.map { h -> h.name }.sorted(), "each item once")
            val restored = held.single { h -> h.name == "Shop login" }
            assertNull(login(restored)["passkey"], "the backup's passkey is not restored: ${restored.doc}")
            assertTrue(!restored.doc.toString().contains(f.PLANTED_KEY), "the backup's key is nowhere in the item")
            assertEquals("secret-password-2", login(restored)["password"]?.jsonPrimitive?.content, "the rest of the item is restored")
            assertEquals(own, login(held.single { h -> h.name == "Shop" })["passkey"], "the person's own passkey is as it was")
        } }
    }
}
