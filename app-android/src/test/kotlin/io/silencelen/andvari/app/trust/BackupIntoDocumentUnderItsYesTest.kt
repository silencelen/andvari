package io.silencelen.andvari.app.trust

import io.silencelen.andvari.core.app.ExportKind
import io.silencelen.andvari.core.client.Backup
import kotlinx.coroutines.runBlocking
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The export dialog's own backup road on the phone ([exportToPicked] with the app's own cache as its places), over the
 * shared code's REAL engine and its question before an export ([ExportUnderItsYesBed]): the backup is written into the
 * document picked, and said saved, only under the yes to that question; otherwise the picker's new, empty document goes.
 * A no closes the export.
 */
class BackupIntoDocumentUnderItsYesTest {
    /** A phone with the backup's export opened and its question on show; the document picked is the picker's new, empty one. */
    private class Bed {
        val phone = ExportUnderItsYesBed()
        val docs = FakeDocuments(ArrayList())
        val uri = docs.pickedNew()

        /** The app's cache folder, where the backup is made before it is written into the document. */
        val cache: File = Files.createTempDirectory("andvari-backup-cache").toFile()

        init {
            phone.openBackupExport()
            assertEquals(0L, docs.size(uri), "bed: the picker's document is new and empty")
        }

        /** The document picked, as the export meets it. */
        private val picked = object : PickedDocument {
            override fun holdsBytes(): Boolean? = docs.size(uri)?.let { it > 0 }
            override fun openForWriting(mode: String): OutputStream? = docs.openOutputStream(uri, mode)
            override fun openForReading(): InputStream? = docs.openInputStream(uri)
            override fun name(): String? = "mine.andvari"
            override fun removeIfStillEmpty(): Boolean = docs.size(uri) == 0L && docs.deleteDocument(uri)
        }

        /** Everything the dialog does once the person picked the document, the passphrase typed twice. */
        fun afterThePick(): ExportEnd = runBlocking {
            exportToPicked(phone.c, ExportKind.BACKUP, false, false, PHRASE.toCharArray(), PHRASE.toCharArray(), picked, AndroidBackupPlaces(cache))
        }

        /** Nothing was written: the picker's new, empty document is gone and the app's cache holds no file. */
        fun assertNothingWritten() {
            assertEquals(emptyList(), docs.writeOpensOf(uri).map { it.mode }, "the document picked is not opened for writing")
            assertNull(docs.bytesOf(uri), "the picker's new, empty document is gone")
            assertEquals(emptyList(), cached(), "no file is left in the app's cache")
        }

        /** Every file left in the app's cache folder. */
        fun cached(): List<String> = File(cache, "backup").list().orEmpty().toList()

        fun close() {
            phone.close()
            cache.deleteRecursively()
        }
    }

    private fun withBed(body: Bed.() -> Unit) {
        val b = Bed()
        try {
            b.body()
        } finally {
            b.close()
        }
    }

    @Test
    fun theQuestionNotAnswered_nothingIsWrittenAndTheDialogSaysSo() = withBed {
        val end = afterThePick()
        assertNothingWritten()
        assertEquals(ExportEnd.NOT_MADE, end, "the export ends with no file made")
        assertNull(exportEndLine(end, ExportKind.BACKUP), "the dialog has no line of its own for it, so it shows the content's")
        assertNull(phone.c.state.exporting?.done, "no line of the dialog says a file was saved")
        assertEquals(NOTHING_SAVED, phone.c.state.exporting?.error, "the content's line says that nothing was saved")
    }

    @Test
    fun theQuestionAnsweredNo_nothingIsWrittenAndTheExportIsClosed() = withBed {
        phone.answerNo()
        val end = afterThePick()
        assertNothingWritten()
        assertEquals(ExportEnd.NOT_MADE, end, "the export ends with no file made")
        assertNull(phone.c.state.exporting, "the export is closed")
    }

    @Test
    fun theQuestionAnsweredYes_theBackupIsInTheDocumentAndTheDialogSaysSo() = withBed {
        phone.answerYes()
        val end = afterThePick()
        assertEquals(ExportEnd.SAVED, end, "written once and read back the same")
        val written = assertNotNull(docs.bytesOf(uri), "the document is kept")
        val names = Backup.open(phone.crypto, PHRASE, written).payload.items.map { it.doc.name }
        assertEquals(listOf("Bank"), names, "it opens under its passphrase and holds the login")
        assertEquals(emptyList(), cached(), "no file is left in the app's cache")
        val saved = assertNotNull(phone.c.state.exporting?.done, "a line of the dialog says it was saved")
        assertTrue("mine.andvari" in saved, "the line names the file: $saved")
    }

    private companion object {
        const val PHRASE = "correct horse battery staple"

        /** What the dialog says of a file refused for want of a yes, word for word. */
        const val NOTHING_SAVED = "Nothing was saved. You have 10 minutes to save an export, so close this one and start again."
    }
}
