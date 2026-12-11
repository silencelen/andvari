package io.silencelen.andvari.core.app.content

import io.silencelen.andvari.core.app.AttachmentRules
import io.silencelen.andvari.core.client.items.ItemResult
import io.silencelen.andvari.core.client.items.ItemRig
import io.silencelen.andvari.core.client.items.PasskeyKeptRig
import io.silencelen.andvari.core.crypto.KdfParams
import io.silencelen.andvari.core.model.wire.SyncItem
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/**
 * A passkey record whose private key is a blank text (empty, white space, or padding with nothing before it) is no
 * passkey on every read: it is never offered and never handed out for a signature, and it never hides a record with a
 * key that shares its credential id. Read through the shared code's content over the real item engine.
 */
class PasskeyBlankKeyReadTest {
    private class Host(val r: ItemRig) : ContentHost {
        override fun wallMs(): Long = r.now
        override fun attachmentLimits() = AttachmentRules.limits(null, null)
        override fun origin(): String = "https://vault.example.com"
        override fun userId(): String = r.userId
        override fun accountId(): String = "0123456789abcdef0123456789abcdef"
        override fun backupKdfParams(): KdfParams? = null
    }

    /** The rig's account with [personal] rows in its personal vault, opened. */
    private fun content(r: ItemRig, personal: List<SyncItem>): EngineVaultContent {
        for (row in personal) r.server.itemRows[row.itemId] = row
        r.server.queue.add(r.response(maxOf(r.server.rev, 50L) + 1, items = personal))
        runBlocking { check(r.engine.sync() is ItemResult.Ok) }
        r.server.echo = true
        val c = EngineVaultContent(r.engine, r.crypto, Host(r))
        runBlocking { c.syncQuietly() }
        return c
    }

    private fun row(r: ItemRig, id: String, name: String, keyJson: String, cred: String, createdAt: Long, rev: Long): SyncItem =
        PasskeyKeptRig.plantedRow(r.crypto, r.personalKey, r.personal, id, PasskeyKeptRig.loginJson(name, PasskeyKeptRig.recordJson(keyJson, cred, createdAt)), rev)

    @Test
    fun aBlankKeyRecordIsNeverOfferedNorSignedWith_andNeverHidesAKeyedRecordOfTheSameId() {
        for ((text, label) in PasskeyKeptRig.BLANK_TEXTS) {
            val r = ItemRig()
            val keyed = r.id()
            val deadSameId = r.id()
            val deadOwnId = r.id()
            val blank = PasskeyKeptRig.str(text)
            val c = content(
                r,
                listOf(
                    row(r, keyed, "Keyed", PasskeyKeptRig.str(PasskeyKeptRig.KEY), PasskeyKeptRig.CRED, 1_000L, rev = 60),
                    row(r, deadSameId, "Dead, same id", blank, PasskeyKeptRig.CRED, 2_000L, rev = 61),
                    row(r, deadOwnId, "Dead, own id", blank, PasskeyKeptRig.OTHER_CRED, 3_000L, rev = 62),
                ),
            )
            assertEquals(listOf(keyed), c.offerablePasskeys(null).map { it.itemId }, "$label: offered, any site")
            assertEquals(listOf(keyed), c.offerablePasskeys("example.com").map { it.itemId }, "$label: offered for the site")
            assertEquals(PasskeyKeptRig.KEY, c.passkeyForSigning(keyed, PasskeyKeptRig.CRED)?.privateKey, "$label: the keyed record signs")
            assertNull(c.passkeyForSigning(deadSameId, PasskeyKeptRig.CRED), "$label: the dead record of the same id is never handed out")
            assertNull(c.passkeyForSigning(deadOwnId, PasskeyKeptRig.OTHER_CRED), "$label: the dead record of its own id is never handed out")
        }
    }
}
