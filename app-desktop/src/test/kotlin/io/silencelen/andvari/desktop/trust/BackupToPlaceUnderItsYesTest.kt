package io.silencelen.andvari.desktop.trust

import io.silencelen.andvari.core.app.ActionResult
import io.silencelen.andvari.core.app.AskState
import io.silencelen.andvari.core.app.ExportKind
import io.silencelen.andvari.core.app.LoginInput
import io.silencelen.andvari.core.app.VaultUnlockResult
import io.silencelen.andvari.core.app.content.VaultContent
import io.silencelen.andvari.core.client.Backup
import kotlinx.coroutines.runBlocking
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The export page's own backup road on the computer ([backupTo]), over the shared code's REAL engine and its question
 * before an export: the backup is put at the place picked, and said saved, only under the yes to that question. A no
 * closes the export's page.
 */
internal class BackupToPlaceUnderItsYesTest : RestoreTestKit() {
    /** Alice's vault with one login, the backup's export opened and its question on show; the folder picked is empty. */
    private inner class Bed {
        val w = world("backup-under-yes")
        private val picked = File(w.dir, "picked").also { it.mkdirs() }
        val dest = File(picked, "mine.andvari")
        val c: VaultContent

        init {
            w.api.lock()
            w.m.onSnapshot(w.api.snapshot)
            runBlocking { assertEquals(VaultUnlockResult.DONE, w.api.unlock(assertNotNull(w.api.snapshot.locked, "bed: locked"), strong), "bed: unlocked") }
            w.m.onSnapshot(w.api.snapshot)
            c = assertNotNull(w.m.content.value, "bed: the vault is open")
            val bank = LoginInput("Bank", "me", "pw-bank", listOf("https://bank.test"), "", "", false)
            assertEquals(ActionResult.Ok, runBlocking { c.saveLogin(null, bank, null) }, "bed: the login is saved")
            assertEquals(ActionResult.Ok, runBlocking { c.openExport(ExportKind.BACKUP) }, "bed: the export opens")
            val ask = assertIs<AskState.Asking>(w.api.snapshot.ask, "bed: a question is on show")
            assertTrue(ask.forExport, "bed: the question is the export's own")
            assertNotNull(c.state.exporting, "bed: the export's page is open")
            assertEquals(emptyList(), atThePlace(), "bed: the folder picked is empty")
        }

        /** The page's press once the person picked [dest], the passphrase typed twice; what it says beside the content's lines. */
        fun press(): String? = runBlocking { backupTo(w.m, c, dest, PHRASE.toCharArray(), PHRASE.toCharArray()) }

        /** Every file in the folder picked: the place itself and whatever lies beside it. */
        fun atThePlace(): List<String> = picked.list().orEmpty().toList()
    }

    @Test
    fun theQuestionNotAnswered_aPressPutsNoFileAtThePlaceAndSaysSo() {
        val b = Bed()
        val said = b.press()
        assertEquals(emptyList(), b.atThePlace(), "no file at the place picked, and nothing beside it")
        assertNull(b.c.state.exporting?.done, "no line of the page says a file was saved")
        assertEquals(NOTHING_SAVED, b.c.state.exporting?.error, "the page says that nothing was saved")
        assertNull(said, "nothing is said of a file kept aside")
    }

    @Test
    fun theQuestionAnsweredNo_aPressPutsNoFileAtThePlaceAndThePageIsClosed() {
        val b = Bed()
        b.w.m.cancelAsk()
        assertNull(b.w.api.snapshot.ask, "bed: the question is answered")
        val said = b.press()
        assertEquals(emptyList(), b.atThePlace(), "no file at the place picked, and nothing beside it")
        assertNull(b.c.state.exporting, "the export's page is closed")
        assertNull(said, "nothing is said of a file kept aside")
    }

    @Test
    fun theQuestionAnsweredYes_thePressPutsTheBackupAtThePlaceAndSaysSo() {
        val b = Bed()
        b.w.m.answerAsk(strong.toCharArray())
        assertNull(b.w.api.snapshot.ask, "bed: the question is answered")
        val said = b.press()
        assertEquals(listOf("mine.andvari"), b.atThePlace(), "the backup is at the place picked, and nothing beside it")
        val names = Backup.open(crypto, PHRASE, b.dest.readBytes()).payload.items.map { it.doc.name }
        assertEquals(listOf("Bank"), names, "it opens under its passphrase and holds the login")
        val done = assertNotNull(b.c.state.exporting?.done, "a line of the page says it was saved")
        assertTrue("mine.andvari" in done, "the line names the file: $done")
        assertNull(b.c.state.exporting?.error, "the page names nothing that went wrong")
        assertNull(said, "nothing is said of a file kept aside")
    }

    private companion object {
        const val PHRASE = "correct horse battery staple"

        /** What the page says of a file refused for want of a yes, word for word. */
        const val NOTHING_SAVED = "Nothing was saved. You have 10 minutes to save an export, so close this one and start again."
    }
}
