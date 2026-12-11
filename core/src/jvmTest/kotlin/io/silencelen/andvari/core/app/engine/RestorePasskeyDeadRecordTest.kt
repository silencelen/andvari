package io.silencelen.andvari.core.app.engine

import io.silencelen.andvari.core.app.ActionResult
import io.silencelen.andvari.core.app.engine.RestoredStopRig.signUp
import io.silencelen.andvari.core.client.Backup
import io.silencelen.andvari.core.client.BackupItem
import io.silencelen.andvari.core.client.BackupPayload
import io.silencelen.andvari.core.client.BackupVault
import io.silencelen.andvari.core.client.ItemDoc
import io.silencelen.andvari.core.client.items.PasskeyKeptRig.BLANK_TEXTS
import io.silencelen.andvari.core.client.items.PasskeyKeptRig.KEY
import io.silencelen.andvari.core.client.items.PasskeyKeptRig.loginJson
import io.silencelen.andvari.core.client.items.PasskeyKeptRig.recordJson
import io.silencelen.andvari.core.client.items.PasskeyKeptRig.str
import io.silencelen.andvari.core.client.restore.RestoreOpening
import io.silencelen.andvari.core.client.restore.RestoreResult
import io.silencelen.andvari.core.crypto.KdfParams
import io.silencelen.andvari.core.crypto.createCryptoProvider
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull

/**
 * A backup file whose login holds a passkey record with a blank private key (it cannot sign) restores into an account
 * through the item engine's import: the login is stored without the record, every other field kept. A record with its
 * key restores with it.
 */
class RestorePasskeyDeadRecordTest {
    private val crypto = createCryptoProvider()
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
    private val phrase = "dead record pass phrase"
    private val vaultId = "aaaaaaaa-0000-4000-8000-0000000000a1"
    private val itemId = "11111111-0000-4000-8000-000000000001"

    private fun file(doc: ItemDoc): ByteArray {
        val payload = BackupPayload(
            exportedAt = 1L, origin = "https://backup.example", userId = "eeeeeeee-eeee-4eee-8eee-eeeeeeeeee01",
            vaults = listOf(BackupVault(vaultId, "personal", "Personal", "owner")),
            items = listOf(BackupItem(itemId, vaultId, 1, 0, doc)),
        )
        val out = ArrayList<ByteArray>()
        Backup.build(crypto, phrase, "eeeeeeee-eeee-4eee-8eee-eeeeeeeeee02", crypto.randomBytes(16), KdfParams(ops = 1, memBytes = 8 * 1024 * 1024), payload) { out += it.copyOf() }
        val all = ByteArray(out.sumOf { it.size })
        var at = 0
        for (b in out) {
            b.copyInto(all, at)
            at += b.size
        }
        return all
    }

    /** The passkey the restored login "Shed" shows in the account, after the restore and a sync. */
    private fun restored(doc: ItemDoc) = runBlocking {
        val e = RestoredStopRig.env(crypto, desktop = true).also { it.server.fileMaxBytes = 1_000_000 }
        e.server.filesAnswer = true
        e.signUp()
        val d = assertIs<EngineDesktopAppApi>(e.app)
        val opened = assertIs<RestoreOpening.Opened>(d.restores.open(phrase.toCharArray(), file(doc)), "the file opens").file
        val preview = assertNotNull(d.restores.preview(opened))
        val line = preview.vaults.single()
        val result = assertIs<RestoreResult.Done>(d.restores.restore(opened, preview.choose(setOf(line.vaultId))) {}, "the restore ends")
        assertEquals(1, result.stored, "the login is stored")
        val c = assertNotNull(e.app.content)
        assertEquals(ActionResult.Ok, c.syncQuietly())
        val row = c.state.items.single { it.name == "Shed" }
        assertNotNull(c.itemDetail(row.itemId)).passkey
    }

    private fun decoded(text: String): ItemDoc = json.decodeFromString(ItemDoc.serializer(), text)

    @Test
    fun aLoginHoldingADeadRecordIsRestoredWithoutIt() {
        for ((text, label) in BLANK_TEXTS) {
            assertNull(restored(decoded(loginJson("Shed", recordJson(str(text))))), "$label: restored without the record")
        }
    }

    @Test
    fun controlALoginHoldingAKeyedRecordIsRestoredWithIt() {
        assertNotNull(restored(decoded(loginJson("Shed", recordJson(str(KEY))))), "restored with the record")
    }
}
