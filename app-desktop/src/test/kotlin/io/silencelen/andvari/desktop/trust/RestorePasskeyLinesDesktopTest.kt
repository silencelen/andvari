package io.silencelen.andvari.desktop.trust

import io.silencelen.andvari.core.client.Backup
import io.silencelen.andvari.core.client.BackupItem
import io.silencelen.andvari.core.client.BackupPayload
import io.silencelen.andvari.core.client.PasskeyRecord
import io.silencelen.andvari.core.crypto.KdfParams
import kotlinx.coroutines.runBlocking
import java.io.ByteArrayOutputStream
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * The exact words the desktop's "Restore a backup" draws for a passkey a backup brings in, on the preview and at the end:
 * the line for a backup of another account, here for an item with no name (its words are the subject, unquoted), and the
 * line for a backup that names no account.
 *
 * Bed: [RestoreTestKit] (the real engine and restore, the test server with an item plane, the page drawn as the window
 * draws it).
 */
internal class RestorePasskeyLinesDesktopTest : RestoreTestKit() {
    private val key = "UExBTlRFRC1LRVktZm9yLXRoZS1wbGFudGVycy1vd24tYWNjb3VudC1hdC10aGUtc2l0ZQ"

    private fun record() =
        PasskeyRecord(credentialId = "X1yz3kOC7zdKePj0iIWgVA", rpId = "shop.example", userHandle = "UsDL98hOkjE", userName = "sam", alg = -7, privateKey = key, createdAt = 1_764_979_200_000L)

    /** An item named [name] (personal) holding a passkey for shop.example, and "Mail" (personal) without one. */
    private fun items(name: String): List<BackupItem> {
        val d = doc(name)
        return listOf(
            BackupItem(id(), personal.vaultId, 1, 0, d.copy(login = d.login!!.copy(passkey = record()))),
            BackupItem(id(), personal.vaultId, 1, 0, doc("Mail")),
        )
    }

    /** [payload] sealed under the kit's passphrase. */
    private fun file(payload: BackupPayload): ByteArray {
        val out = ByteArrayOutputStream()
        Backup.build(crypto, pass, id(), crypto.randomBytes(16), KdfParams(ops = 1, memBytes = 8 * 1024 * 1024), payload, emptyList()) { out.write(it) }
        return out.toByteArray()
    }

    /** The passkey lines of a drawn page. */
    private fun passkeyLines(drawn: List<String>): List<String> = drawn.filter { it.contains("brings a passkey for") }

    /** [p] opened and restored: the preview and the end each draw exactly [line] for its passkey. */
    private fun drawsExactly(w: World, p: BackupPayload, line: String) {
        val f = flow(w, file(p))
        open(f)
        assertEquals(RestoreFlow.Stage.PREVIEW, f.views.value.stage, "the file opens: ${f.views.value.said?.shown()}")
        val before = page(w, f)
        assertEquals(listOf(line), passkeyLines(before), "the preview: $before")
        runBlocking { f.confirm() }
        assertEquals(RestoreFlow.Stage.ENDED, f.views.value.stage, "${f.views.value.stop}")
        val end = page(w, f)
        assertEquals(listOf(line), passkeyLines(end), "the end: $end")
    }

    @Test
    fun aBackupOfAnotherAccount_anItemWithNoName_isTheSubjectUnquoted() {
        val w = world("lines-other")
        val p = BackupPayload(
            exportedAt = 1_794_484_800_000L, origin = w.instance.origin, userId = id(), identityFingerprint = "00112233445566778899aabbccddeeff",
            vaults = listOf(personal), items = items(""),
        )
        drawsExactly(
            w, p,
            "An item with no name brings a passkey for shop.example. This backup is from another account, or from this account at a server address it has since moved from. Whoever made it may still have that passkey.",
        )
    }

    @Test
    fun aBackupThatNamesNoAccount_hasItsOwnLine() {
        val w = world("lines-none")
        val p = BackupPayload(
            exportedAt = 1_794_484_800_000L, origin = "", userId = "", identityFingerprint = "",
            vaults = listOf(personal), items = items("Shop"),
        )
        drawsExactly(
            w, p,
            "“Shop” brings a passkey for shop.example. This backup doesn't say which account made it, and whoever made it may still have that passkey.",
        )
    }
}
