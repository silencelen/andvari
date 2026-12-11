package io.silencelen.andvari.cli.e2e

import io.silencelen.andvari.core.client.BackupPayload
import io.silencelen.andvari.core.client.BackupVault
import io.silencelen.andvari.core.client.restore.RestoreFileLeftOutReason
import io.silencelen.andvari.core.client.restore.RestoreResult
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue

/**
 * An item stored without a file whose part did not read, that file then named once as owed by a later run: a copy cut
 * short that lacks that part still names it, since the item does not hold it.
 *
 * Bed: as [BackupDamagedSectionsRestoreTest].
 */
class RestoreHeldOnlyWhenReadTest {
    private val f = DupRefsFiles
    private val personal = f.PERSONAL
    private val ids = (1..2).map { "55555555-5555-4555-8555-5555555555d$it" }

    /** "Mail" and "Bank" (personal), each naming one file of its own: Mail's part first, then Bank's. */
    private fun twoWithFiles(fileId: String): ByteArray {
        val k = List(2) { f.crypto.randomBytes(32) }
        val names = listOf("Mail", "Bank")
        val items = names.mapIndexed { i, name -> f.item(i + 1, personal, name, f.ref(ids[i], "${name.lowercase()}.pdf", 4)) }
        val entries = names.indices.map { i -> f.entry(i + 1, ids[i], i + 1, "${names[i].lowercase()}.pdf", 4, k[i]) }
        val p = BackupPayload(
            exportedAt = 1_760_000_000_000L, origin = "https://old.example",
            vaults = listOf(BackupVault(personal, "personal", "Personal", "owner")),
            items = items, attachments = entries,
        )
        return f.sealed(p, names.indices.map { i -> k[i] to TEXTS.getValue(names[i]) }, fileId)
    }

    /** The offsets where the parts of [b] end: the header first, then each framed part (the last is the file's end). */
    private fun edges(b: ByteArray): List<Int> {
        fun le(at: Int, n: Int) = (0 until n).fold(0L) { acc, i -> acc or ((b[at + i].toLong() and 0xFF) shl (8 * i)) }
        var at = 12 + le(8, 4).toInt()
        val out = arrayListOf(at)
        while (at < b.size) {
            at += 8 + le(at, 8).toInt()
            out += at
        }
        return out
    }

    /** [b] with one byte of each part that ends at an offset of [ends] changed. */
    private fun damaged(b: ByteArray, vararg ends: Int): ByteArray =
        b.copyOf().also { c -> for (end in ends) c[end - 3] = (c[end - 3].toInt() xor 0x55).toByte() }

    @Test fun aFileWhosePartNeverReadThenNamedOwed_isNamedMissingByACutCopy() {
        TestServer().use { it.journey {
            val w = watchedAlice()
            val whole = twoWithFiles("eeeeeeee-eeee-4eee-8eee-eeeeeeeee602")
            val e = edges(whole)
            val bank = f.id(2)
            // Both parts damaged: Mail and Bank are stored without their files.
            val first = assertIs<RestoreResult.Done>(w.restore().restore(f.opened(damaged(whole, e[2], e[3])), setOf(personal)))
            assertTrue(first.filesLeftOut.any { l -> l.itemId == bank && l.reason == RestoreFileLeftOutReason.UNREADABLE_SECTION }, "${first.filesLeftOut}")

            // Mail's part still damaged, Bank's reads: Bank's file is named owed once (and so no longer owed); Mail's stays owed.
            val mailDamaged = damaged(whole, e[2])
            val second = assertIs<RestoreResult.Done>(w.restore().restore(f.opened(mailDamaged), setOf(personal)))
            assertTrue(second.filesOwed.any { o -> o.itemId == bank }, "${second.filesOwed}")

            // A copy cut after Mail's part: Bank's part is not in it, and Bank does not hold its file.
            val cut = f.opened(mailDamaged.copyOf(e[2]))
            val preview = w.restore().preview(cut)
            assertTrue(preview.filesLeftOut.any { l -> l.itemId == bank && l.reason == RestoreFileLeftOutReason.SECTION_MISSING }, "preview: ${preview.filesLeftOut}")
            val done = assertIs<RestoreResult.Done>(w.restore().restore(cut, setOf(personal)))
            assertTrue(done.filesLeftOut.any { l -> l.itemId == bank && l.reason == RestoreFileLeftOutReason.SECTION_MISSING }, "end: ${done.filesLeftOut}")
            assertEquals(emptyList(), heldItems(w.session).single { i -> i.name == "Bank" }.files, "Bank holds no file")
        } }
    }

    private companion object {
        /** What each item's own file holds. */
        val TEXTS = mapOf("Mail" to "MAIL", "Bank" to "BANK")
    }
}
