package io.silencelen.andvari.core.app.engine

import io.silencelen.andvari.core.app.ActionResult
import io.silencelen.andvari.core.app.AppPhase
import io.silencelen.andvari.core.app.AppPlatform
import io.silencelen.andvari.core.app.AskState
import io.silencelen.andvari.core.app.ExportKind
import io.silencelen.andvari.core.app.content.ContentController
import io.silencelen.andvari.core.app.content.VaultContent
import io.silencelen.andvari.core.client.Backup
import io.silencelen.andvari.core.model.wire.WireRoute
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * One yes covers the files of one export: every writer of an export's file hands a file over only under the yes to the
 * question its own opening asked, until the export is closed, another opening asks, or the yes's time is over
 * ([ContentController.EXPORT_YES_MS]). A question that goes without a yes closes the export it was asked for, also one
 * that is still opening. A file refused while its export stays open is said on the export's page. Run over the real
 * engine and its own question, on a phone and on a computer, for the writer into places of the caller's
 * ([VaultContent.backupInto]) and for the writers in memory ([VaultContent.csvFile], [VaultContent.backupFile],
 * [VaultContent.backupFileChars]). A writer into places opens a place only under that yes too.
 */
class ExportFilesUnderOneYesTest {
    /** What the export's page says of a file that was refused for want of a yes, word for word. */
    private val nothingSaved = "Nothing was saved. You have 10 minutes to save an export, so close this one and start again."

    /**
     * What one call of a writer came to: the file's bytes, null for no file; the places it opened, in order; the
     * passphrase arrays it was given.
     */
    private class Answer(val file: ByteArray?, val opened: List<String> = emptyList(), val typed: List<CharArray> = emptyList())

    /** One writer of an export's file: its [name], the [kind] of export it belongs to, and one call of it. */
    private class Writer(val name: String, val kind: ExportKind, val write: suspend (VaultContent) -> Answer)

    private val platforms = listOf(AppPlatform.ANDROID, AppPlatform.LINUX)

    private val phrase = AskWorld.BACKUP_PASSPHRASE

    private val intoPlaces = Writer("a backup into places", ExportKind.BACKUP) { c ->
        val places = MemoryBackupPlaces()
        val typed = listOf(phrase.toCharArray(), phrase.toCharArray())
        val made = c.backupInto(typed[0], typed[1], places)
        Answer(made?.source()?.let { it.read(0L, it.size.toInt()) }, places.opened, typed)
    }

    private val fromArrays = Writer("a backup from arrays", ExportKind.BACKUP) { c ->
        val typed = listOf(phrase.toCharArray(), phrase.toCharArray())
        Answer(c.backupFileChars(typed[0], typed[1])?.bytes, typed = typed)
    }

    /** The writers that make their file in memory. */
    private val inMemory = listOf(
        Writer("a CSV", ExportKind.CSV) { c -> Answer(c.csvFile(acknowledged = true, plaintextAcknowledged = true)?.bytes) },
        Writer("a backup", ExportKind.BACKUP) { c -> Answer(c.backupFile(phrase, phrase)?.bytes) },
        fromArrays,
    )

    /** An account on [p] with a login and a card in its vault. */
    private suspend fun world(p: AppPlatform): AskWorld {
        val w = AskWorld(p)
        w.start()
        w.signUp()
        w.seed()
        return w
    }

    /** Runs [rule] for each of [writers] on a phone and on a computer; [fresh]: each in a world of its own, for a rule that moves the clock. */
    private fun each(writers: List<Writer>, fresh: Boolean = false, rule: suspend (AskWorld, Writer, String) -> Unit) = runBlocking<Unit> {
        for (p in platforms) {
            var w = world(p)
            for ((n, writer) in writers.withIndex()) {
                if (fresh && n > 0) w = world(p)
                rule(w, writer, "${writer.name} on $p")
                w.gate.cancelAsk()
                w.content.closeExport()
            }
        }
    }

    /** Runs [rule] for both kinds of export on a phone and on a computer. */
    private fun eachKind(rule: suspend (AskWorld, ExportKind, String) -> Unit) = runBlocking<Unit> {
        for (p in platforms) {
            val w = world(p)
            for (kind in listOf(ExportKind.CSV, ExportKind.BACKUP)) {
                rule(w, kind, "$kind on $p")
                w.gate.cancelAsk()
                w.content.closeExport()
            }
        }
    }

    /** One file of the open export of [kind], as its page asks for it: whether it is handed over. */
    private suspend fun handsAFileOver(w: AskWorld, kind: ExportKind): Boolean =
        inMemory.first { it.kind == kind }.write(w.content).file != null

    private fun assertPageOpen(w: AskWorld, kind: ExportKind, what: String) =
        assertEquals(kind, w.content.state.exporting?.kind, "$what: the export's page is open")

    private fun assertExportsQuestion(w: AskWorld, what: String) {
        val ask = assertIs<AskState.Asking>(w.app.snapshot.ask, "bed: $what: a question is on show")
        assertTrue(ask.forExport, "bed: $what: the question is the export's own")
    }

    /** Opens an export of [kind] as its page does: the page is open, and the export's own question is on show. */
    private suspend fun openAsking(w: AskWorld, kind: ExportKind, what: String) {
        assertEquals(ActionResult.Ok, w.content.openExport(kind), "bed: $what: the export opens")
        assertExportsQuestion(w, what)
        assertPageOpen(w, kind, "bed: $what")
    }

    /** Answers the question on show with a no. */
    private fun answerNo(w: AskWorld, what: String) {
        w.gate.cancelAsk()
        w.noAsk("bed: $what: the no took the question away")
    }

    /** Answers the question on show with a yes, and shows that it covers the export's file. */
    private suspend fun answerYesAndWrite(w: AskWorld, writer: Writer, what: String) {
        w.yes()
        w.noAsk("bed: $what: the yes took the question away")
        assertNotNull(writer.write(w.content).file, "bed: $what: the yes covers the export's file")
    }

    private fun assertNothing(a: Answer, what: String) {
        assertEquals(emptyList(), a.opened, "$what: no place is opened")
        assertNull(a.file, "$what: no file is handed over")
    }

    /** Nothing was made, and the export is closed: no page of it is left. */
    private fun assertClosed(w: AskWorld, a: Answer, what: String) {
        assertNothing(a, what)
        assertNull(w.content.state.exporting, "$what: the export is closed")
    }

    /** Nothing was made, and the page, still open, says so and says of no file that it was saved. */
    private fun assertRefused(w: AskWorld, writer: Writer, a: Answer, what: String) {
        assertNothing(a, what)
        assertPageOpen(w, writer.kind, what)
        assertNull(w.content.state.exporting?.done, "$what: the page says of no file that it was saved")
        assertEquals(nothingSaved, w.content.state.exporting?.error, "$what: the page says that nothing was saved")
    }

    // ---- the rules, each for one writer ----

    private suspend fun afterANo(w: AskWorld, writer: Writer, what: String) {
        openAsking(w, writer.kind, what)
        answerNo(w, what)
        assertClosed(w, writer.write(w.content), "$what, the question answered no")
    }

    private suspend fun beforeTheAnswer(w: AskWorld, writer: Writer, what: String) {
        openAsking(w, writer.kind, what)
        assertRefused(w, writer, writer.write(w.content), "$what, the question still on show")
    }

    private suspend fun afterTheYesRanOut(w: AskWorld, writer: Writer, what: String) {
        openAsking(w, writer.kind, what)
        answerYesAndWrite(w, writer, what)
        w.content.exportSaved("mine", "Documents")
        assertNotNull(w.content.state.exporting?.done, "bed: $what: the page says the first file was saved")
        w.advanceMonotonicOnly(ContentController.EXPORT_YES_MS)
        assertEquals(AppPhase.UNLOCKED, w.app.snapshot.phase, "bed: $what: the vault is still open")
        assertRefused(w, writer, writer.write(w.content), "$what, the yes's time over")
    }

    private suspend fun afterALaterNo(w: AskWorld, writer: Writer, what: String) {
        openAsking(w, writer.kind, what)
        answerYesAndWrite(w, writer, what)
        openAsking(w, writer.kind, "$what, opened again")
        answerNo(w, "$what, opened again")
        assertClosed(w, writer.write(w.content), "$what, opened again and answered no")
    }

    private suspend fun afterTheClose(w: AskWorld, writer: Writer, what: String) {
        openAsking(w, writer.kind, what)
        answerYesAndWrite(w, writer, what)
        w.content.closeExport()
        assertNull(w.content.state.exporting, "bed: $what: the export's page is closed")
        assertNothing(writer.write(w.content), "$what, the export closed")
        assertNull(w.content.state.exporting, "$what, the export closed: a refused file opens no page")
    }

    private suspend fun underItsYes(w: AskWorld, writer: Writer, what: String) {
        openAsking(w, writer.kind, what)
        w.yes()
        w.noAsk("bed: $what: the yes took the question away")
        val a = writer.write(w.content)
        val file = assertNotNull(a.file, "$what: the file is handed over under its yes")
        if (writer === intoPlaces) assertEquals(listOf("parts", "container"), a.opened, "$what: it is made in the places given")
        assertNull(w.content.state.exporting?.error, "$what: the page names nothing that went wrong")
        if (writer.kind == ExportKind.CSV) {
            assertTrue("Bank" in file.decodeToString(), "$what: the file holds the login")
        } else {
            val names = Backup.open(w.crypto, phrase, file).payload.items.map { it.doc.name }.sorted()
            assertEquals(listOf("Bank", "Visa"), names, "$what: the file opens under its passphrase and holds both items")
        }
    }

    /** What the page's line tells the person to do: closed and opened again, the export asks, and its yes covers a file. */
    private suspend fun closedAndOpenedAgain(w: AskWorld, writer: Writer, what: String) {
        openAsking(w, writer.kind, what)
        w.yes()
        w.advanceMonotonicOnly(ContentController.EXPORT_YES_MS)
        assertRefused(w, writer, writer.write(w.content), "$what, the yes's time over")
        w.content.closeExport()
        openAsking(w, writer.kind, "$what, opened again")
        assertNull(w.content.state.exporting?.error, "$what, opened again: the page starts without the line")
        w.yes()
        assertNotNull(writer.write(w.content).file, "$what, opened again and answered yes: the file is handed over")
        assertNull(w.content.state.exporting?.error, "$what, opened again and answered yes: the page names nothing that went wrong")
    }

    private fun assertArraysZeroed(a: Answer, what: String) {
        assertEquals(2, a.typed.size, "bed: $what: the writer takes two arrays")
        assertTrue(a.typed.all { chars -> chars.all { it == Char(0) } }, "$what: both arrays are zeroed")
    }

    private suspend fun arraysZeroedWhenRefused(w: AskWorld, writer: Writer, what: String) {
        openAsking(w, writer.kind, what)
        val a = writer.write(w.content)
        assertNothing(a, "$what, the question still on show")
        assertArraysZeroed(a, "$what, the file refused")
    }

    private suspend fun arraysZeroedUnderTheYes(w: AskWorld, writer: Writer, what: String) {
        openAsking(w, writer.kind, what)
        w.yes()
        w.noAsk("bed: $what: the yes took the question away")
        val a = writer.write(w.content)
        assertNotNull(a.file, "bed: $what: the yes covers the export's file")
        assertArraysZeroed(a, "$what, under the yes")
    }

    /** The content of an open vault, kept across a lock and asked again: its export had its yes, and it makes nothing. */
    private suspend fun afterALock(w: AskWorld, writer: Writer, what: String) {
        openAsking(w, writer.kind, what)
        answerYesAndWrite(w, writer, what)
        val earlier = w.content
        w.app.lock()
        assertEquals(AppPhase.LOCKED, w.app.snapshot.phase, "bed: $what: the vault is locked")
        assertNothing(writer.write(earlier), "$what, the vault locked, asked of the content from before")
        w.unlock()
        assertNothing(writer.write(earlier), "$what, the vault unlocked again, asked of the content from before")
        assertNull(w.content.state.exporting, "$what, the vault unlocked again: no export is open")
    }

    // ---- the writer into places ----

    @Test fun aBackupIntoPlaces_theQuestionAnsweredNo_opensNoPlace() =
        each(listOf(intoPlaces)) { w, writer, what -> afterANo(w, writer, what) }

    @Test fun aBackupIntoPlaces_theQuestionNotAnswered_opensNoPlace() =
        each(listOf(intoPlaces)) { w, writer, what -> beforeTheAnswer(w, writer, what) }

    @Test fun aBackupIntoPlaces_theYesRunOut_opensNoPlace() =
        each(listOf(intoPlaces)) { w, writer, what -> afterTheYesRanOut(w, writer, what) }

    @Test fun aBackupIntoPlaces_aLaterOpeningAnsweredNo_opensNoPlace() =
        each(listOf(intoPlaces)) { w, writer, what -> afterALaterNo(w, writer, what) }

    /** A negative control: a closed export makes no file, with or without a check of its yes. */
    @Test fun aBackupIntoPlaces_theExportClosed_opensNoPlace() =
        each(listOf(intoPlaces)) { w, writer, what -> afterTheClose(w, writer, what) }

    @Test fun aBackupIntoPlaces_underItsYes_isMadeAndOpens() =
        each(listOf(intoPlaces)) { w, writer, what -> underItsYes(w, writer, what) }

    @Test fun aBackupIntoPlaces_refused_isMadeOnceTheExportIsOpenedAgainAndAnsweredYes() =
        each(listOf(intoPlaces)) { w, writer, what -> closedAndOpenedAgain(w, writer, what) }

    // ---- the writers in memory, under the same rules ----

    @Test fun aFileInMemory_theQuestionAnsweredNo_isNotHandedOver_andTheExportIsClosed() =
        each(inMemory) { w, writer, what -> afterANo(w, writer, what) }

    @Test fun aFileInMemory_theQuestionNotAnswered_isNotHandedOver_andThePageSaysSo() =
        each(inMemory) { w, writer, what -> beforeTheAnswer(w, writer, what) }

    @Test fun aFileInMemory_theYesRunOut_isNotHandedOver_andThePageSaysSo() =
        each(inMemory, fresh = true) { w, writer, what -> afterTheYesRanOut(w, writer, what) }

    @Test fun aFileInMemory_aLaterOpeningAnsweredNo_isNotHandedOver_andTheExportIsClosed() =
        each(inMemory) { w, writer, what -> afterALaterNo(w, writer, what) }

    /** A negative control, as for the writer into places. */
    @Test fun aFileInMemory_theExportClosed_isNotHandedOver() =
        each(inMemory) { w, writer, what -> afterTheClose(w, writer, what) }

    @Test fun aFileInMemory_underItsYes_isHandedOver() =
        each(inMemory) { w, writer, what -> underItsYes(w, writer, what) }

    @Test fun aFileInMemory_refused_isHandedOverOnceTheExportIsOpenedAgainAndAnsweredYes() =
        each(inMemory, fresh = true) { w, writer, what -> closedAndOpenedAgain(w, writer, what) }

    // ---- the passphrase arrays, with the yes and without it ----

    @Test fun thePassphraseArrays_theFileRefused_areZeroed() =
        each(listOf(intoPlaces, fromArrays)) { w, writer, what -> arraysZeroedWhenRefused(w, writer, what) }

    @Test fun thePassphraseArrays_underTheYes_areZeroed() =
        each(listOf(intoPlaces, fromArrays)) { w, writer, what -> arraysZeroedUnderTheYes(w, writer, what) }

    // ---- a content kept across a lock ----

    @Test fun theContentFromBeforeALock_makesNoFile_andOpensNoPlace() =
        each(listOf(intoPlaces) + inMemory) { w, writer, what -> afterALock(w, writer, what) }

    // ---- a question that goes without a yes closes the export it was asked for, and no other ----

    /**
     * An export that is still opening: the server holds its sync, so its question is on show and its page is not open
     * yet. [end] lets the sync go on and gives what the opening came to.
     */
    private class Opening(private val result: Deferred<ActionResult>, private val release: CompletableDeferred<Unit>) {
        suspend fun end(): ActionResult {
            release.complete(Unit)
            return withTimeout(WAIT_MS) { result.await() }
        }
    }

    private suspend fun openHeld(w: AskWorld, kind: ExportKind, what: String): Opening {
        val held = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        w.server.during[WireRoute.SYNC] = {
            held.complete(Unit)
            release.await()
        }
        val result = CoroutineScope(Dispatchers.Unconfined).async { w.content.openExport(kind) }
        withTimeout(WAIT_MS) { held.await() }
        assertFalse(result.isCompleted, "bed: $what: the export is still opening")
        assertExportsQuestion(w, what)
        assertNull(w.content.state.exporting, "bed: $what: its page is not open yet")
        return Opening(result, release)
    }

    @Test fun aNoWhileTheExportIsStillOpening_opensNoPage() = eachKind { w, kind, what ->
        val opening = openHeld(w, kind, what)
        answerNo(w, what)
        assertEquals(ActionResult.Ok, opening.end(), "$what: the opening names nothing that went wrong")
        assertNull(w.content.state.exporting, "$what: no page opens after the no")
        assertFalse(w.content.state.busy, "$what: nothing runs any more")
        assertFalse(handsAFileOver(w, kind), "$what: and no file is handed over")
        openAsking(w, kind, "$what, opened again")
        w.yes()
        assertTrue(handsAFileOver(w, kind), "$what, opened again and answered yes: the file is handed over")
    }

    @Test fun aYesWhileTheExportIsStillOpening_opensItsPageAndCoversItsFile() = eachKind { w, kind, what ->
        val opening = openHeld(w, kind, what)
        w.yes()
        w.noAsk("bed: $what: the yes took the question away")
        assertEquals(ActionResult.Ok, opening.end(), "$what: the export opens")
        assertPageOpen(w, kind, what)
        assertTrue(handsAFileOver(w, kind), "$what: the yes covers the export's file")
    }

    @Test fun anotherQuestionInItsPlace_closesTheExport() = eachKind { w, kind, what ->
        openAsking(w, kind, what)
        val shown = w.request(w.content.state.items.single { it.name == "Bank" }.itemId)
        assertFalse(w.asking().forExport, "bed: $what: another question took its place")
        assertNull(w.content.state.exporting, "$what: the export is closed")
        w.yes()
        assertEquals(1, shown.values.size, "bed: $what: the other question is answered yes")
        assertFalse(handsAFileOver(w, kind), "$what: the yes to the other question covers no file of the export")
        // That yes's 30 seconds are over before the next kind's turn, so the other question is asked again there.
        w.advanceMonotonicOnly(AskWorld.GRACE_MS + 1)
    }

    @Test fun anEarlierOpeningsQuestion_goesWithoutClosingTheLaterExport() = eachKind { w, kind, what ->
        openAsking(w, kind, "$what, the first opening")
        openAsking(w, kind, "$what, the second opening")
        w.yes()
        w.noAsk("bed: $what: the yes took the question away")
        assertPageOpen(w, kind, "$what, after the second question's yes")
        assertTrue(handsAFileOver(w, kind), "$what: that yes covers the export's file")
    }

    @Test fun aLockDropsTheQuestionAndClosesTheExport_andNoFaultThereStopsTheLock() = eachKind { w, kind, what ->
        openAsking(w, kind, what)
        var met = false
        w.content.observe { s ->
            if (s.exporting == null && !met) {
                met = true
                error("a fault in what listens to the content")
            }
        }
        w.app.lock()
        assertEquals(AppPhase.LOCKED, w.app.snapshot.phase, "$what: the lock is finished")
        w.noAsk("$what: the lock took the question away")
        assertTrue(met, "$what: the export was closed as its question went, and the fault there was met")
        w.unlock()
        assertNull(w.content.state.exporting, "$what: no export is open after the unlock")
    }

    private companion object {
        /** How long a held call may take to come to its hold or to its end. */
        const val WAIT_MS = 30_000L
    }
}
