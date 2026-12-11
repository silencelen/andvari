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
 * A passkey the vault already holds stays the one used for its credential id when a restore brings another record with
 * that id, whatever `createdAt` the file gives it (spec 08 §8). The credential id is no secret (every site sees it), so a
 * file can be made with the person's own credential id, a later `createdAt` and another key: the person's passkey stays
 * usable, the record the file brings is not restored, and the restore names the passkey it brings with its item.
 *
 * Bed: [RestoreTestKit] (the real engine and restore over this computer's real stores, the test server with an item
 * plane, the page drawn as the window draws it).
 */
internal class RestoreHeldPasskeyWinsDesktopTest : RestoreTestKit() {
    private val ownKey = "T1dOLUtFWS1tYWRlLWJ5LXRoaXMtYWNjb3VudHMtb3duLWF1dGhlbnRpY2F0b3ItZm9yLWl0"
    private val otherKey = "QU5PVEhFUi1LRVktbWFkZS1ieS1hbm90aGVyLWFjY291bnQtZm9yLXRoaXMtY3JlZGVudGlhbA"
    private val credentialId = "X1yz3kOC7zdKePj0iIWgVA"
    private val made = 1_764_979_200_000L

    private fun record(key: String, createdAt: Long) =
        PasskeyRecord(credentialId = credentialId, rpId = "shop.example", userHandle = "UsDL98hOkjE", userName = "sam", alg = -7, privateKey = key, createdAt = createdAt)

    /** A personal item named [name] holding [record]. */
    private fun item(name: String, record: PasskeyRecord): BackupItem {
        val d = doc(name)
        return BackupItem(id(), personal.vaultId, 1, 0, d.copy(login = d.login!!.copy(passkey = record)))
    }

    /** [payload] sealed under the kit's passphrase. */
    private fun file(payload: BackupPayload): ByteArray {
        val out = ByteArrayOutputStream()
        Backup.build(crypto, pass, id(), crypto.randomBytes(16), KdfParams(ops = 1, memBytes = 8 * 1024 * 1024), payload, emptyList()) { out.write(it) }
        return out.toByteArray()
    }

    /** [payload] marked as the desktop's writer marks a backup of the kit's account: its server, user id and account ID. */
    private fun own(w: World, payload: BackupPayload): BackupPayload {
        val account = w.instance.accounts.values.first()
        return payload.copy(
            origin = w.instance.origin, userId = account.userId,
            identityFingerprint = Fingerprint.shortForm(Bytes.toHexLower(crypto.sha256(Bytes.fromB64(account.identityPub)))),
        )
    }

    private fun namedTogether(lines: List<String>, item: String, site: String) = lines.any { it.contains(item) && it.contains(site) }

    private fun detailOf(w: World, name: String): ItemDetail? {
        val c = w.m.content.value ?: return null
        val row = c.state.items.firstOrNull { it.name == name } ?: return null
        return c.itemDetail(row.itemId)
    }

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
    fun aFileWithThePersonsCredentialIdAndALaterCreatedAt_leavesTheirPasskeyUsable_andIsNamed() {
        val w = world("held-wins")
        // The person's own passkey, in the vault before the other file is restored.
        val mine = own(w, BackupPayload(exportedAt = 1_794_484_800_000L, origin = "", userId = "", identityFingerprint = "", vaults = listOf(personal), items = listOf(item("Shop", record(ownKey, made)))))
        restored(w, file(mine), "own.andvari")
        assertTrue(until { detailOf(w, "Shop")?.passkey?.usable == true }, "the person's passkey is usable")

        // Another account's file: the person's credential id and site, a later createdAt, another key.
        val other = BackupPayload(
            exportedAt = 1_794_484_800_000L, origin = w.instance.origin, userId = id(), identityFingerprint = "00112233445566778899aabbccddeeff",
            vaults = listOf(personal), items = listOf(item("Shop login", record(otherKey, made + 86_400_000L))),
        )
        val (before, end) = restored(w, file(other), "other.andvari")
        assertTrue(namedTogether(before, "Shop login", "shop.example"), "the preview names the passkey the file brings: $before")
        assertTrue(namedTogether(end, "Shop login", "shop.example"), "the end names the passkey the file brings: $end")
        assertTrue(until { detailOf(w, "Shop login") != null }, "the file's item comes back")

        assertEquals(true, detailOf(w, "Shop")?.passkey?.usable, "the person's passkey stays usable")
        assertNull(detailOf(w, "Shop login")?.passkey, "the record the file brings is not restored")
        val c = w.m.content.value!!
        val shopId = c.state.items.single { it.name == "Shop" }.itemId
        assertEquals(listOf(shopId), c.offerablePasskeys("shop.example").map { it.itemId }, "the person's passkey is the one offered")
    }
}
