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
import kotlin.test.assertTrue

/**
 * The desktop's "Restore a backup" over a backup that holds a passkey. Nothing is lost: every item of the personal vault
 * comes back with its passkey, from any file. A file another account made opens to its preview, and the page names the
 * passkey it brings in, with its item, before the person confirms and at the end. A file this account made itself brings
 * its passkey back too. The wording is not pinned: a drawn line names the item and the site id together.
 *
 * Bed: [RestoreTestKit] (the real engine and restore over this computer's real stores, the test server with an item
 * plane, the page drawn as the window draws it).
 */
internal class PlantedPasskeyDesktopTest : RestoreTestKit() {
    private val plantedKey = "UExBTlRFRC1LRVktZm9yLXRoZS1wbGFudGVycy1vd24tYWNjb3VudC1hdC10aGUtc2l0ZQ"
    private val ownKey = "T1dOLUtFWS1tYWRlLWJ5LXRoaXMtYWNjb3VudHMtb3duLWF1dGhlbnRpY2F0b3ItZm9yLWl0"

    private fun record(key: String) =
        PasskeyRecord(credentialId = "X1yz3kOC7zdKePj0iIWgVA", rpId = "shop.example", userHandle = "UsDL98hOkjE", userName = "sam", alg = -7, privateKey = key, createdAt = 1_764_979_200_000L)

    /** "Shop" (personal) holding a passkey for shop.example under [key], and "Mail" (personal) without one. */
    private fun items(key: String): List<BackupItem> {
        val d = doc("Shop")
        return listOf(
            BackupItem(id(), personal.vaultId, 1, 0, d.copy(login = d.login!!.copy(passkey = record(key)))),
            BackupItem(id(), personal.vaultId, 1, 0, doc("Mail")),
        )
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

    /** Some drawn line names [item] and [site] together. */
    private fun namedTogether(lines: List<String>, item: String, site: String) = lines.any { it.contains(item) && it.contains(site) }

    /** The detail of the item named [name] in the open vault, once the vault's list shows it; null while it does not. */
    private fun detailOf(w: World, name: String): ItemDetail? {
        val c = w.m.content.value ?: return null
        val row = c.state.items.firstOrNull { it.name == name } ?: return null
        return c.itemDetail(row.itemId)
    }

    @Test
    fun aBackupOfAnotherAccount_restoresThePasskey_andNamesTheItemWithTheSiteBeforeAndAtTheEnd() {
        val w = world("planted-other")
        // Another account's file: its own user id and account ID, this server.
        val p = BackupPayload(
            exportedAt = 1_794_484_800_000L, origin = w.instance.origin, userId = id(), identityFingerprint = "00112233445566778899aabbccddeeff",
            vaults = listOf(personal), items = items(plantedKey),
        )
        val f = flow(w, file(p))
        open(f)
        assertEquals(RestoreFlow.Stage.PREVIEW, f.views.value.stage, "the file opens: ${f.views.value.said?.shown()}")
        val before = page(w, f)
        assertTrue(namedTogether(before, "Shop", "shop.example"), "the preview names the item with the site id: $before")
        runBlocking { f.confirm() }
        assertEquals(RestoreFlow.Stage.ENDED, f.views.value.stage, "${f.views.value.stop}")
        assertEquals(2, personalItems(w), "every item of the personal vault comes back, each once")
        val end = page(w, f)
        assertTrue(namedTogether(end, "Shop", "shop.example"), "the end names the item with the site id: $end")
        assertTrue(until { detailOf(w, "Shop")?.passkey != null }, "the passkey comes back: nothing is lost")
        val shop = detailOf(w, "Shop")!!
        assertEquals("shop.example", shop.passkey!!.rpId)
        assertEquals("me", shop.username)
    }

    @Test
    fun control_thisAccountsOwnBackup_bringsItsPasskeyBack() {
        val w = world("planted-own")
        val p = own(w, BackupPayload(exportedAt = 1_794_484_800_000L, origin = "", userId = "", identityFingerprint = "", vaults = listOf(personal), items = items(ownKey)))
        val f = flow(w, file(p))
        open(f)
        assertEquals(RestoreFlow.Stage.PREVIEW, f.views.value.stage, "the file opens: ${f.views.value.said?.shown()}")
        runBlocking { f.confirm() }
        assertEquals(RestoreFlow.Stage.ENDED, f.views.value.stage, "${f.views.value.stop}")
        assertEquals(2, personalItems(w))
        assertTrue(until { detailOf(w, "Shop")?.passkey != null }, "the account's own passkey comes back")
        assertEquals("shop.example", detailOf(w, "Shop")!!.passkey!!.rpId)
    }
}
