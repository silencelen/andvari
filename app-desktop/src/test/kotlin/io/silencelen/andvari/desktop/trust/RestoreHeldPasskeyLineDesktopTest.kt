package io.silencelen.andvari.desktop.trust

import io.silencelen.andvari.core.app.ItemDetail
import io.silencelen.andvari.core.client.Backup
import io.silencelen.andvari.core.client.BackupItem
import io.silencelen.andvari.core.client.BackupPayload
import io.silencelen.andvari.core.client.PasskeyRecord
import io.silencelen.andvari.core.crypto.Bytes
import io.silencelen.andvari.core.crypto.Fingerprint
import io.silencelen.andvari.core.crypto.KdfParams
import kotlinx.coroutines.runBlocking
import java.io.ByteArrayOutputStream
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The desktop's "Restore a backup" of a backup of this account that brings a passkey with a credential id the vault
 * already holds: the preview and the end each draw exactly the one line for it, the backup's passkey is not restored
 * (its item comes back without it), and the person's own passkey stays the one used.
 *
 * Bed: [RestoreTestKit] (the real engine and restore over this computer's real stores, the test server with an item
 * plane, the page drawn as the window draws it).
 */
internal class RestoreHeldPasskeyLineDesktopTest : RestoreTestKit() {
    private val ownKey = "T1dOLUtFWS1tYWRlLWJ5LXRoaXMtYWNjb3VudHMtb3duLWF1dGhlbnRpY2F0b3ItZm9yLWl0"
    private val otherKey = "QU5PVEhFUi1LRVktbWFkZS1ieS1hbm90aGVyLWFjY291bnQtZm9yLXRoaXMtY3JlZGVudGlhbA"
    private val made = 1_764_979_200_000L

    /** The approved words for a passkey the vault already has (`{0}` the item, `{1}` the site). */
    private val words = "“{0}” in this backup brings a passkey for {1}, but your vault already has one there. Your vault's own passkey is kept, and the one in the backup isn't restored."

    private fun record(key: String, createdAt: Long) =
        PasskeyRecord(credentialId = "X1yz3kOC7zdKePj0iIWgVA", rpId = "shop.example", userHandle = "UsDL98hOkjE", userName = "sam", alg = -7, privateKey = key, createdAt = createdAt)

    private fun item(name: String, record: PasskeyRecord): BackupItem {
        val d = doc(name)
        return BackupItem(id(), personal.vaultId, 1, 0, d.copy(login = d.login!!.copy(passkey = record)))
    }

    private fun file(payload: BackupPayload): ByteArray {
        val out = ByteArrayOutputStream()
        Backup.build(crypto, pass, id(), crypto.randomBytes(16), KdfParams(ops = 1, memBytes = 8 * 1024 * 1024), payload, emptyList()) { out.write(it) }
        return out.toByteArray()
    }

    /** [items] in a backup marked as the desktop's writer marks one of the kit's account. */
    private fun own(w: World, vararg items: BackupItem): BackupPayload {
        val account = w.instance.accounts.values.first()
        return BackupPayload(
            exportedAt = 1_794_484_800_000L, origin = w.instance.origin, userId = account.userId,
            identityFingerprint = Fingerprint.shortForm(Bytes.toHexLower(crypto.sha256(Bytes.fromB64(account.identityPub)))),
            vaults = listOf(personal), items = items.toList(),
        )
    }

    private fun detailOf(w: World, name: String): ItemDetail? {
        val c = w.m.content.value ?: return null
        val row = c.state.items.firstOrNull { it.name == name } ?: return null
        return c.itemDetail(row.itemId)
    }

    private fun passkeyLines(drawn: List<String>): List<String> = drawn.filter { it.contains("brings a passkey for") }

    private fun restored(w: World, bytes: ByteArray, name: String): Pair<List<String>, List<String>> {
        val f = flow(w, bytes, name)
        open(f)
        assertEquals(RestoreFlow.Stage.PREVIEW, f.views.value.stage, "the file opens: ${f.views.value.said?.shown()}")
        val before = page(w, f)
        runBlocking { f.confirm() }
        assertEquals(RestoreFlow.Stage.ENDED, f.views.value.stage, "${f.views.value.stop}")
        return before to page(w, f)
    }

    @Test
    fun aBackupOfThisAccount_withThePersonsCredentialId_drawsTheOneLine_andLeavesItsPasskeyOut() {
        val w = world("held-line")
        restored(w, file(own(w, item("Shop", record(ownKey, made)))), "own.andvari")
        assertTrue(until { detailOf(w, "Shop")?.passkey?.usable == true }, "the person's passkey is usable")

        val (before, end) = restored(w, file(own(w, item("Shop login", record(otherKey, made + 86_400_000L)))), "again.andvari")
        val line = words.replace("{0}", "Shop login").replace("{1}", "shop.example")
        assertEquals(listOf(line), passkeyLines(before), "the preview: $before")
        assertEquals(listOf(line), passkeyLines(end), "the end: $end")

        assertTrue(until { detailOf(w, "Shop login") != null }, "the backup's item comes back")
        assertNull(detailOf(w, "Shop login")?.passkey, "the backup's passkey is not restored")
        assertEquals(true, detailOf(w, "Shop")?.passkey?.usable, "the person's passkey stays usable")
        val c = w.m.content.value!!
        val shopId = c.state.items.single { it.name == "Shop" }.itemId
        assertEquals(listOf(shopId), c.offerablePasskeys("shop.example").map { it.itemId }, "the person's passkey is the one offered")
    }
}
