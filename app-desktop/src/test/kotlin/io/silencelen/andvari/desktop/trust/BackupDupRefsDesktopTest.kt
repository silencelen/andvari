package io.silencelen.andvari.desktop.trust

import io.silencelen.andvari.core.client.AttachmentRef
import io.silencelen.andvari.core.client.BackupAttachmentEntry
import io.silencelen.andvari.core.client.BackupItem
import io.silencelen.andvari.core.client.BackupPayload
import io.silencelen.andvari.core.crypto.Bytes
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * The desktop's "Restore a backup" over a backup whose attached files are arranged badly (one file named twice under one
 * item, one file id under items of two vaults) and, in the second group, one whose file part does not open. The file
 * opens to its preview (it is not refused whole), every item of the vaults ticked is restored, and the page names each
 * file it left out together with its item. The wording is not pinned: a drawn line names the item and the file.
 *
 * Bed: [RestoreTestKit] (the real engine and restore over this computer's real stores, the test server with an item
 * plane, the page drawn as the window draws it).
 */
internal class BackupDupRefsDesktopTest : RestoreTestKit() {
    private fun ref(fileId: String, name: String, size: Long) = AttachmentRef(fileId, name, size, Bytes.toB64(crypto.randomBytes(32)))

    /** Some drawn line names [item] and [file] together. */
    private fun namedTogether(lines: List<String>, item: String, file: String) = lines.any { it.contains(item) && it.contains(file) }

    /** No item the server holds names one file twice. */
    private fun noFileTwice(w: World) {
        for (i in w.server.items) assertEquals(i.attachmentIds.distinct(), i.attachmentIds, "an item names a file twice: ${i.itemId}")
    }

    @Test
    fun theSamePairTwice_opensToThePreview_restoresEveryItem_andTheEndNamesTheItemWithTheFile() {
        val w = world("dup-pair")
        val x = id()
        val k = List(2) { crypto.randomBytes(32) }
        val plain = "the gate's plan".encodeToByteArray()
        val gate = BackupItem(id(), personal.vaultId, 1, 0, doc("Garden gate", listOf(ref(x, "gate-plan.pdf", plain.size.toLong()))))
        val mail = BackupItem(id(), personal.vaultId, 1, 0, doc("Mail"))
        val bytes = build(
            BackupPayload(
                exportedAt = 1_794_484_800_000L, origin = "https://vault.example.org", vaults = listOf(personal), items = listOf(gate, mail),
                attachments = listOf(
                    BackupAttachmentEntry(1, x, gate.itemId, "gate-plan.pdf", plain.size.toLong(), Bytes.toB64(k[0])),
                    BackupAttachmentEntry(2, x, gate.itemId, "gate-plan.pdf", plain.size.toLong(), Bytes.toB64(k[1])),
                ),
            ),
            listOf(k[0] to plain, k[1] to plain),
        )
        val f = flow(w, bytes)
        open(f)
        assertEquals(RestoreFlow.Stage.PREVIEW, f.views.value.stage, "the file opens: ${f.views.value.said?.shown()}")
        assertTrue(namedTogether(page(w, f), "Garden gate", "gate-plan.pdf"), "the preview names the item with the file")
        runBlocking { f.confirm() }
        assertEquals(RestoreFlow.Stage.ENDED, f.views.value.stage, "${f.views.value.stop}")
        assertEquals(2, personalItems(w))
        noFileTwice(w)
        val end = page(w, f)
        assertTrue(namedTogether(end, "Garden gate", "gate-plan.pdf"), "the end names the item with the file: $end")
    }

    @Test
    fun oneFileIdUnderTwoVaults_opensToThePreview_andThePersonalVaultComesBackWhole() {
        val w = world("two-vaults")
        val x = id()
        val k = List(2) { crypto.randomBytes(32) }
        val plain = "AAAA".encodeToByteArray()
        val mine = BackupItem(id(), personal.vaultId, 1, 0, doc("Passport", listOf(ref(x, "a.txt", 4))))
        val other = BackupItem(id(), personal.vaultId, 1, 0, doc("Mail"))
        val planted = BackupItem(id(), family.vaultId, 1, 0, doc("Planted", listOf(ref(x, "a.txt", 4))))
        val bytes = build(
            BackupPayload(
                exportedAt = 1_794_484_800_000L, origin = "https://vault.example.org", vaults = listOf(personal, family), items = listOf(mine, other, planted),
                attachments = listOf(
                    BackupAttachmentEntry(1, x, mine.itemId, "a.txt", 4, Bytes.toB64(k[0])),
                    BackupAttachmentEntry(2, x, planted.itemId, "a.txt", 4, Bytes.toB64(k[1])),
                ),
            ),
            listOf(k[0] to plain, k[1] to "EVIL".encodeToByteArray()),
        )
        val f = flow(w, bytes)
        open(f)
        assertEquals(RestoreFlow.Stage.PREVIEW, f.views.value.stage, "the file opens: ${f.views.value.said?.shown()}")
        // The personal vault only (ticked by default).
        runBlocking { f.confirm() }
        assertEquals(RestoreFlow.Stage.ENDED, f.views.value.stage, "${f.views.value.stop}")
        assertEquals(2, personalItems(w), "the personal vault's items come back")
        noFileTwice(w)
    }

    // ---- second group: a part that does not open ----

    @Test
    fun secondGroup_aPartThatCannotBeRead_endsTheRestoreWithEveryItem_andNamesTheFile() {
        val w = world("damaged-part")
        val bytes = backup(3)
        // One byte of the attached file's part (the last part of the file) changed.
        bytes[bytes.size - 40] = (bytes[bytes.size - 40].toInt() xor 0x55).toByte()
        val f = flow(w, bytes)
        open(f)
        runBlocking { f.confirm() }
        assertEquals(RestoreFlow.Stage.ENDED, f.views.value.stage, "the run does not stop at the damaged part: ${f.views.value.stop}")
        assertEquals(3, personalItems(w), "every item of the personal vault comes back")
        val end = page(w, f)
        assertTrue(end.any { it.contains("scan.pdf") }, "the end names the file: $end")
    }
}
