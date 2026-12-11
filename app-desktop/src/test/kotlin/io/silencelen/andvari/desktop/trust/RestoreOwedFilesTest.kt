package io.silencelen.andvari.desktop.trust

import io.silencelen.andvari.core.client.restore.RestoreFileLeftOut
import io.silencelen.andvari.core.client.restore.RestoreFileLeftOutReason
import io.silencelen.andvari.core.client.restore.RestoreFileOwed
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * A file a first restore left out (a copy of the backup cut short, or one whose file part is damaged), then the whole
 * file restored on the same record. A restore never changes an item it already stored, so the file is not added: the
 * vault can be chosen again, the file is named with why it is not restored, and nothing is sent, uploaded or stored a
 * second time.
 */
internal class RestoreOwedFilesTest : RestoreTestKit() {
    /** The line that names [file] on [item] as in the backup and not restored, because the item was restored without it. */
    private fun alreadyRestored(item: String, file: String): String = ph(Placeholder.RESTORE_FILE_LEFT_OUT_ALREADY_RESTORED, item, file)

    /**
     * [first] of the backup restored, which leaves out "A"'s file "scan.pdf" with [firstLine]; then the whole backup into
     * the same account; then [after] with the world and the whole backup.
     */
    private fun firstThenWhole(name: String, firstLine: Placeholder, first: (ByteArray) -> ByteArray, after: (World, ByteArray) -> Unit = { _, _ -> }) {
        val w = world(name)
        val whole = backup(3, familyItems = 0)
        val copy = flow(w, first(whole))
        open(copy)
        assertEquals(RestoreFlow.Stage.PREVIEW, copy.views.value.stage, "${copy.views.value.said?.shown()}")
        runBlocking { copy.confirm() }
        assertEquals(RestoreFlow.Stage.ENDED, copy.views.value.stage, "${copy.views.value.stop}")
        assertEquals(3, personalItems(w))
        has(page(w, copy), ph(firstLine, "A", "scan.pdf"))
        val stored = w.server.items.map { it.itemId to it.rev }
        val pushes = w.server.pushes
        val uploads = w.server.uploads.toList()

        val again = flow(w, whole)
        open(again)
        assertEquals(RestoreFlow.Stage.PREVIEW, again.views.value.stage, "${again.views.value.said?.shown()}")
        val p = assertNotNull(again.views.value.preview)
        val mine = p.vaults.single { it.personal }
        assertEquals(0, mine.left, "every item of it is in the account")
        assertTrue(mine.choosable, "the vault can be chosen while a file of it is owed")
        assertTrue(mine.vaultId in again.views.value.chosen, "ticked, as the personal vault is")
        val line = alreadyRestored("A", "scan.pdf")
        has(page(w, again), line)
        runBlocking { again.confirm() }
        assertEquals(RestoreFlow.Stage.ENDED, again.views.value.stage, "${again.views.value.stop}")
        val end = page(w, again)
        has(end, line)
        assertFalse(ph(firstLine, "A", "scan.pdf") in end, "the part reads now: $end")
        assertEquals(pushes, w.server.pushes, "no item is put")
        assertEquals(uploads, w.server.uploads, "no file is uploaded")
        assertEquals(stored, w.server.items.map { it.itemId to it.rev }, "nothing is stored twice, and no item is changed")
        assertEquals(3, personalItems(w))
        after(w, whole)
    }

    /** The items the server holds, each with the revision it was stored at. */
    private fun storedNow(w: World): Map<String, Long> = w.server.items.associate { it.itemId to it.rev }

    /** [w]'s restore of [bytes] (its personal vault, two batches, "A" in the first), whose first batch the server takes while its answer is lost. */
    private fun firstBatchTakenUnheard(w: World, bytes: ByteArray) {
        val f = flow(w, bytes)
        open(f)
        assertEquals(RestoreFlow.Stage.PREVIEW, f.views.value.stage, "${f.views.value.said?.shown()}")
        w.server.beforePush = { n -> if (n == 1) w.server.loseNextAnswer = true }
        runBlocking { f.confirm() }
        w.server.beforePush = null
        assertEquals(RestoreFlow.Stage.STOPPED, f.views.value.stage)
        assertEquals(200, personalItems(w), "the server holds the first batch")
    }

    @Test
    fun aCutCopyWhoseFirstBatchTheServerTookUnheardThenTheWholeFileUploadsNothingAndNamesTheFileOwed() {
        val w = world("owed-unheard-cut")
        val whole = backup(201, familyItems = 0)
        firstBatchTakenUnheard(w, whole.copyOf(whole.size - 1))
        val uploads = w.server.uploads.toList()
        val stored = storedNow(w)

        val again = flow(w, whole)
        open(again)
        assertEquals(RestoreFlow.Stage.PREVIEW, again.views.value.stage, "${again.views.value.said?.shown()}")
        runBlocking { again.confirm() }
        assertEquals(RestoreFlow.Stage.ENDED, again.views.value.stage, "${again.views.value.stop}")
        val end = page(w, again)
        has(end, alreadyRestored("A", "scan.pdf"))
        assertFalse(ph(Placeholder.RESTORE_FILE_LEFT_OUT_NO_SECTION, "A", "scan.pdf") in end, "$end")
        assertEquals(uploads, w.server.uploads, "no file is uploaded")
        assertEquals(201, personalItems(w), "nothing is stored twice")
        assertEquals(stored, storedNow(w).filterKeys { it in stored }, "no item stored before is changed")
    }

    @Test
    fun theWholeFileWhoseFirstBatchTheServerTookUnheardThenACutCopyNamesTheFileNeitherOwedNorMissing() {
        val w = world("owed-unheard-whole")
        val whole = backup(201, familyItems = 0)
        firstBatchTakenUnheard(w, whole)
        val uploads = w.server.uploads.toList()
        assertEquals(1, uploads.size, "the file went with its item")
        val stored = storedNow(w)
        val missing = ph(Placeholder.RESTORE_FILE_LEFT_OUT_NO_SECTION, "A", "scan.pdf")

        val cut = flow(w, whole.copyOf(whole.size - 1))
        open(cut)
        assertEquals(RestoreFlow.Stage.PREVIEW, cut.views.value.stage, "${cut.views.value.said?.shown()}")
        val before = page(w, cut)
        assertFalse(missing in before, "$before")
        runBlocking { cut.confirm() }
        assertEquals(RestoreFlow.Stage.ENDED, cut.views.value.stage, "${cut.views.value.stop}")
        val end = page(w, cut)
        assertFalse(missing in end, "$end")
        assertFalse(alreadyRestored("A", "scan.pdf") in end, "$end")
        assertEquals(uploads, w.server.uploads, "no file is uploaded")
        assertEquals(201, personalItems(w), "nothing is stored twice")
        assertEquals(stored, storedNow(w).filterKeys { it in stored }, "no item stored before is changed")

        // The record owes nothing: the whole file again offers nothing and names nothing owed.
        val again = flow(w, whole)
        open(again)
        val p = assertNotNull(again.views.value.preview)
        assertEquals(0, p.vaults.single { it.personal }.owedFiles)
        assertTrue(p.nothingLeft)
        assertFalse(alreadyRestored("A", "scan.pdf") in page(w, again))
    }

    @Test
    fun aFileOwedIsClearedOnceACompletedRunNamedItAndTheVaultIsNotOfferedAgainForItAlone() =
        firstThenWhole("owed-cleared", Placeholder.RESTORE_FILE_LEFT_OUT_NO_SECTION, { it.copyOf(it.size - 1) }) { w, whole ->
            val third = flow(w, whole)
            open(third)
            assertEquals(RestoreFlow.Stage.PREVIEW, third.views.value.stage, "${third.views.value.said?.shown()}")
            val p = assertNotNull(third.views.value.preview)
            val mine = p.vaults.single { it.personal }
            assertEquals(0, mine.owedFiles)
            assertFalse(mine.choosable)
            assertTrue(p.nothingLeft)
            val lines = page(w, third)
            assertFalse(alreadyRestored("A", "scan.pdf") in lines, "$lines")
            has(lines, ph(Placeholder.RESTORE_NOTHING_LEFT))
        }

    @Test
    fun aFileACopyCutShortLostIsNamedWhenTheWholeFileIsRestoredAfterItAndNothingIsSentAgain() =
        firstThenWhole("owed-cut", Placeholder.RESTORE_FILE_LEFT_OUT_NO_SECTION, { it.copyOf(it.size - 1) })

    @Test
    fun aFileWhosePartWasDamagedIsNamedWhenTheWholeFileIsRestoredAfterItAndNothingIsSentAgain() =
        firstThenWhole("owed-damaged", Placeholder.RESTORE_FILE_LEFT_OUT_UNREADABLE_SECTION, { whole ->
            // One byte of the attached file's part (the last part of the file) changed.
            whole.copyOf().also { it[it.size - 40] = (it[it.size - 40].toInt() xor 0x55).toByte() }
        })

    @Test
    fun anItemWithNoNameIsSaidSoInTheLinesOfADamagedPartAndOfAFileOwed() {
        val lines = RestoreFlow.fileLines(
            listOf(RestoreFileLeftOut("i", "scan.pdf", 1, RestoreFileLeftOutReason.UNREADABLE_SECTION, "")),
            listOf(RestoreFileOwed("j", "scan.pdf", ""), RestoreFileOwed("k", null, "")),
        ).map { it.shown() }
        assertEquals(
            listOf(
                "“scan.pdf” on an item with no name is damaged in the backup and can't be read, so it isn't restored.",
                "“scan.pdf” on an item with no name is in this backup but isn't restored, because that item was already restored without it. If you still have the file, add it to that item yourself.",
                "A file on an item with no name is in this backup but isn't restored, because that item was already restored without it. If you still have that file, add it to the item yourself.",
            ),
            lines,
        )
    }
}
