package io.silencelen.andvari.cli.e2e

import io.silencelen.andvari.core.client.BackupPayload
import io.silencelen.andvari.core.client.BackupVault
import io.silencelen.andvari.core.client.restore.RestoreResult
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue

/**
 * SECOND GROUP (may be delivered after the first): a backup whose items are whole but one of whose attached files is
 * damaged, or which was cut short inside or between the parts that hold the attached files (a copy to a stick that was
 * interrupted). The items are what matters after a loss: every item is restored, the files whose parts do not read are
 * left out and named, and the run neither stops for good at the damaged part nor leaves the items after it behind. A
 * later restore of the whole file into the same account stores no item a second time.
 *
 * Bed: as [BackupDupRefsRestoreTest].
 */
class BackupDamagedSectionsRestoreTest {
    private val f = DupRefsFiles
    private val personal = f.PERSONAL
    private val family = f.FAMILY
    private val ids = (1..4).map { "44444444-4444-4444-8444-4444444444d$it" }

    /**
     * "Bank", "Mail", "Shop" (personal) and "C" (Family), each naming one file of its own, one part each in that order.
     * [mailKey]: the key Mail's entry gives (another than its part was sealed with: the part does not open); [mailSize]:
     * the size Mail's entry and document name (another than the part holds: the part is not the size named).
     */
    private fun fourWithFiles(fileId: String, mailKey: ByteArray? = null, mailSize: Long = 4): ByteArray {
        val k = List(4) { f.crypto.randomBytes(32) }
        val names = listOf("Bank", "Mail", "Shop", "C")
        val texts = names.map { TEXTS.getValue(it) }
        val size = { n: Int -> if (n == 2) mailSize else 4L }
        val items = names.mapIndexed { i, name -> f.item(i + 1, if (i == 3) family else personal, name, f.ref(ids[i], "${name.lowercase()}.pdf", size(i + 1))) }
        val entries = names.indices.map { i -> f.entry(i + 1, ids[i], i + 1, "${names[i].lowercase()}.pdf", size(i + 1), if (i == 1 && mailKey != null) mailKey else k[i]) }
        val p = BackupPayload(
            exportedAt = 1_760_000_000_000L, origin = "https://old.example",
            vaults = listOf(BackupVault(personal, "personal", "Personal", "owner"), BackupVault(family, "shared", "Family", "owner")),
            items = items, attachments = entries,
        )
        return f.sealed(p, names.indices.map { i -> k[i] to texts[i] }, fileId)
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

    @Test fun aPartThatDoesNotOpen_isLeftOutAndNamed_andEveryItemComesBack() {
        TestServer().use { it.journey {
            val w = watchedAlice()
            val file = f.opened(fourWithFiles("eeeeeeee-eeee-4eee-8eee-eeeeeeeee401", mailKey = f.crypto.randomBytes(32)))
            val done = assertIs<RestoreResult.Done>(w.restore().restore(file, setOf(personal, family)), "the run does not stop at the damaged part")
            assertEquals(4, done.stored)
            assertTrue(BackupDupRefsCliSeam.leftOutFiles(done).names(2, FileLeftOutReason.UNREADABLE_SECTION, "mail.pdf", 2), "${BackupDupRefsCliSeam.leftOutFiles(done)}")
            val got = heldItems(w.session).associateBy { i -> i.name }
            assertEquals(setOf("Bank", "Mail", "Shop", "C"), got.keys)
            assertEquals(emptyList(), got.getValue("Mail").files)
            assertEquals(listOf("bank.pdf" to "BANK"), got.getValue("Bank").files)
            assertEquals(listOf("shop.pdf" to "SHOP"), got.getValue("Shop").files, "the items after the damaged part keep their files")
            assertEquals(listOf("c.pdf" to "CCCC"), got.getValue("C").files, "so do the later vault's")
        } }
    }

    @Test fun aPartNotTheSizeItsEntryNames_isLeftOutAndNamed_andEveryItemComesBack() {
        TestServer().use { it.journey {
            val w = watchedAlice()
            val file = f.opened(fourWithFiles("eeeeeeee-eeee-4eee-8eee-eeeeeeeee402", mailSize = 9))
            val done = assertIs<RestoreResult.Done>(w.restore().restore(file, setOf(personal, family)))
            assertEquals(4, done.stored)
            assertTrue(BackupDupRefsCliSeam.leftOutFiles(done).names(2, FileLeftOutReason.UNREADABLE_SECTION, "mail.pdf", 2), "${BackupDupRefsCliSeam.leftOutFiles(done)}")
            val got = heldItems(w.session).associateBy { i -> i.name }
            assertEquals(emptyList(), got.getValue("Mail").files)
            assertEquals(listOf("shop.pdf" to "SHOP"), got.getValue("Shop").files)
        } }
    }

    @Test fun aFileCutInsideOrBetweenItsFileParts_restoresEveryItem_andNamesTheFilesItLost() {
        val whole = fourWithFiles("eeeeeeee-eeee-4eee-8eee-eeeeeeeee403")
        val e = edges(whole)
        // After the items (no file part left), after the second file part, and one byte inside the last part.
        val cuts = listOf(e[1], e[3], whole.size - 1)
        for (cut in cuts) TestServer().use { it.journey {
            val w = watchedAlice()
            val file = f.opened(whole.copyOf(cut))
            val done = assertIs<RestoreResult.Done>(w.restore().restore(file, setOf(personal, family)), "cut at $cut")
            assertEquals(4, done.stored, "cut at $cut")
            val named = BackupDupRefsCliSeam.leftOutFiles(done)
            val got = heldItems(w.session).associateBy { i -> i.name }
            assertEquals(setOf("Bank", "Mail", "Shop", "C"), got.keys, "cut at $cut")
            for ((n, name) in listOf(1 to "Bank", 2 to "Mail", 3 to "Shop", 4 to "C")) {
                val fileName = "${name.lowercase()}.pdf"
                val files = got.getValue(name).files
                if (files.isEmpty()) {
                    assertTrue(
                        named.names(n, FileLeftOutReason.SECTION_MISSING, fileName, n) || named.names(n, FileLeftOutReason.UNREADABLE_SECTION, fileName, n),
                        "cut at $cut: $name lost its file unnamed: $named",
                    )
                } else {
                    assertEquals(listOf(fileName to TEXTS.getValue(name)), files, "cut at $cut")
                }
            }
        } }
    }

    @Test fun theWholeFileAfterACutCopy_storesNoItemASecondTime() {
        TestServer().use { it.journey {
            val w = watchedAlice()
            val whole = fourWithFiles("eeeeeeee-eeee-4eee-8eee-eeeeeeeee404")
            val cut = whole.copyOf(whole.size - 1)
            assertIs<RestoreResult.Done>(w.restore().restore(f.opened(cut), setOf(personal, family)))
            // The intact copy is found later and restored into the same account.
            w.restore().restore(f.opened(whole), setOf(personal, family))
            val got = heldItems(w.session)
            assertEquals(listOf("Bank", "C", "Mail", "Shop"), got.map { i -> i.name }.sorted(), "no item twice")
        } }
    }

    private companion object {
        /** What each item's own file holds, as [fourWithFiles] seals it. */
        val TEXTS = mapOf("Bank" to "BANK", "Mail" to "MAIL", "Shop" to "SHOP", "C" to "CCCC")
    }
}
