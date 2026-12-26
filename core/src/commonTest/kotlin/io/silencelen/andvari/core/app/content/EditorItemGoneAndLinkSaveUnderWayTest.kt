package io.silencelen.andvari.core.app.content

import io.silencelen.andvari.core.app.ActionResult
import io.silencelen.andvari.core.app.LoginInput
import io.silencelen.andvari.core.app.content.EditorDraftBed.Companion.ADDED
import io.silencelen.andvari.core.app.content.EditorDraftBed.Companion.NAME
import io.silencelen.andvari.core.app.content.EditorDraftBed.Companion.TYPED_USERNAME
import io.silencelen.andvari.core.app.content.EditorDraftBed.Companion.USERNAME
import io.silencelen.andvari.core.app.waitFor
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.selects.select
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.yield
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlin.test.fail

/**
 * An item gone under an open editor ([VaultContent.editorItemGone], [CloseRoad.ITEM_GONE]) and a link from another app
 * opened over it ([VaultContent.editorLinkOpened], [CloseRoad.LINK]) note the editor's work not saved with the gates of
 * the lock's note: while the editor's own Save of that work runs, the save stands for it, so nothing is noted and the
 * content's notice says no end, during the save or after it where the save took. An item gone while that save runs, and
 * the editor let go as the iPhone does, is noted when the save ends only where the save failed and left nothing of the
 * change on this device (a change kept refused and a kept save are told by their own notices): no screen takes that
 * save's answer, so the item's own line says the typing was not kept. The controls: the same editor with no save
 * running is noted at once, an item gone with no name, a link by the item's name.
 */
class EditorItemGoneAndLinkSaveUnderWayTest {
    private fun scene(block: suspend CoroutineScope.() -> Unit) = runBlocking { withTimeout(60_000) { block() } }

    private val itemGone = "The item you were editing isn't available here anymore, so the changes you hadn't saved weren't kept."
    private val linkOpened = "A link from another app opened while you were editing “{0}”, so the changes you hadn't saved weren't kept."

    /**
     * [save] started and held at its first upload or put to the server; there [during] runs, then the save is let go on
     * and ends.
     */
    private suspend fun CoroutineScope.whileTheSaveIsHeld(b: EditorDraftBed, save: suspend () -> ActionResult, during: () -> Unit): Result<ActionResult> {
        val entered = CompletableDeferred<String>()
        val release = CompletableDeferred<Unit>()
        b.r.server.hold = { route ->
            if ((route == "upload" || route == "push") && !entered.isCompleted) {
                entered.complete(route)
                release.await()
            }
        }
        val run = async { runCatching { save() } }
        val reached = waitFor("the save to reach the server") { select<Boolean> { entered.onAwait { true }; run.onAwait { false } } }
        if (!reached) fail("bed: the save ended before it reached the server: ${run.await()}")
        during()
        release.complete(Unit)
        val ended = waitFor("the save to end") { run.await() }
        b.r.server.hold = null
        return ended
    }

    private fun assertNothingNoted(b: EditorDraftBed, label: String) {
        assertEquals(emptyList(), b.c.state.editorEnds.map { it.road to it.name }, "$label: no end noted")
        val said = b.c.state.notice.orEmpty()
        assertFalse(said.contains(itemGone), "$label: $said")
        assertFalse(said.contains(linkOpened.replace("{0}", NAME)), "$label: $said")
    }

    @Test
    fun withTheEditorsOwnSaveUnderWay_anItemGoneNotesNothing() = scene {
        val b = EditorDraftBed(durable = false)
        val login = b.serveLogin()
        val form = b.openEditor(login)
        whileTheSaveIsHeld(b, { EditorSaveSeam.saveLogin(b.c, login, b.typed(form, TYPED_USERNAME), b.r.personal) }) {
            b.c.editorItemGone()
            assertNothingNoted(b, "while the save runs")
        }
        assertNothingNoted(b, "after the save ended")
    }

    @Test
    fun anItemGoneWhileTheEditorsOwnSaveRuns_andTheEditorLetGo_thatSaveTaking_notesNothing() = scene {
        val b = EditorDraftBed(durable = false)
        val login = b.serveLogin()
        val form = b.openEditor(login)
        val ended = whileTheSaveIsHeld(b, { EditorSaveSeam.saveLogin(b.c, login, b.typed(form, TYPED_USERNAME), b.r.personal) }) {
            b.c.editorItemGone()
            // The iPhone lets the editor go at once: no screen takes the save's answer.
            b.c.closeAttachmentDraft()
            assertNothingNoted(b, "while the save runs")
        }
        assertIs<ActionResult.Ok>(ended.getOrThrow(), "bed: the save took")
        assertNothingNoted(b, "after the save took")
    }

    /** The editor of [login] opened with no file added, and work not saved reported: a save of it keeps no files. */
    private suspend fun openEditorWithNoFile(b: EditorDraftBed, login: String): LoginInput {
        val form = assertNotNull(b.c.keptLoginForm(login), "bed: the editor's kept form opens")
        b.c.openAttachmentDraft(login)
        b.c.editorUnsaved(true)
        assertEquals(emptyList(), b.draftAdded(), "bed: the editor adds no file")
        return form
    }

    /**
     * The road where nothing of the change stays: a save with no files waits behind a running sync, and the engine stops
     * before the save's change is handed to its queue. Nothing of it was sent, waits, is kept refused or is kept to finish,
     * so the item's own line is true and is noted when the save ends. Green on the tree before as well: that tree noted
     * every failed save.
     */
    @Test
    fun anItemGoneWhileTheEditorsOwnSaveWaits_andTheEditorLetGo_thatSaveEndingBeforeItsChangeIsQueued_isNotedWhenItEnds_withNoName() = scene {
        val b = EditorDraftBed(durable = false)
        val login = b.serveLogin()
        val form = openEditorWithNoFile(b, login)
        val entered = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        b.r.server.hold = { route ->
            if (route == "pull" && !entered.isCompleted) {
                entered.complete(Unit)
                release.await()
            }
        }
        val syncing = async { b.r.engine.sync() }
        waitFor("the sync to reach the server") { entered.await() }
        val run = async { runCatching { EditorSaveSeam.saveLogin(b.c, login, b.typed(form, TYPED_USERNAME), b.r.personal) } }
        repeat(10) { yield() }
        assertTrue(run.isActive, "bed: the save waits behind the sync")
        b.c.editorItemGone()
        b.c.closeAttachmentDraft()
        assertNothingNoted(b, "while the save waits")
        b.r.engine.halt()
        release.complete(Unit)
        syncing.await()
        val ended = waitFor("the save to end") { run.await() }
        b.r.server.hold = null
        assertTrue(ended.getOrThrow() !is ActionResult.Ok, "bed: the save did not take: ${ended.getOrNull()}")
        assertEquals(USERNAME, b.serverDoc(login).login?.username, "bed: nothing of the change reached the server")
        assertFalse(login in b.r.engine.pendingSyncItemIds(), "bed: nothing of the change waits")
        assertTrue(b.r.engine.refusedChanges().none { it.itemId == login }, "bed: nothing of the change is kept refused")
        assertEquals(listOf(CloseRoad.ITEM_GONE to null), b.c.state.editorEnds.map { it.road to it.name }, "the item's going, noted as the save ended")
        assertTrue(b.c.state.notice.orEmpty().contains(itemGone), "said: ${b.c.state.notice}")
    }

    /**
     * A refusal by the server keeps the refused change on this device, listed with the other refused changes and told by
     * their notices: the item's own line, that the changes weren't kept, would be untrue, so nothing is noted. A save
     * with no files, so no kept save stands for it.
     */
    @Test
    fun anItemGoneWhileTheEditorsOwnSaveRuns_andTheEditorLetGo_thatSaveRefusedByTheServer_notesNothing_andItsRefusedChangeIsListed() = scene {
        val b = EditorDraftBed(durable = false)
        val login = b.serveLogin()
        val form = openEditorWithNoFile(b, login)
        b.r.server.rejectItems[login] = "item_too_large"
        val ended = whileTheSaveIsHeld(b, { EditorSaveSeam.saveLogin(b.c, login, b.typed(form, TYPED_USERNAME), b.r.personal) }) {
            b.c.editorItemGone()
            b.c.closeAttachmentDraft()
            assertNothingNoted(b, "while the save runs")
        }
        assertIs<ActionResult.Failed>(ended.getOrThrow(), "bed: the server refused the save")
        assertTrue(b.r.engine.refusedChanges().any { it.itemId == login }, "the refused change is kept and listed")
        assertNothingNoted(b, "after the save was refused")
    }

    /**
     * A save with an added file keeps its record before anything is sent; the editor let go skips the give-up, so after
     * its upload fails the kept save stays, and the next unlock finishes it with the file and the typing. The item's own
     * line would be untrue, so nothing is noted.
     */
    @Test
    fun anItemGoneWhileTheEditorsOwnSaveRuns_andTheEditorLetGo_thatSaveFailingAtItsUpload_notesNothing_andItsKeptSaveIsFinishedAfterTheUnlock() = scene {
        val b = EditorDraftBed(durable = false)
        val login = b.serveLogin()
        val form = b.openEditor(login)
        val ended = whileTheSaveIsHeld(b, { EditorSaveSeam.saveLogin(b.c, login, b.typed(form, TYPED_USERNAME), b.r.personal) }) {
            b.c.editorItemGone()
            b.c.closeAttachmentDraft()
            assertNothingNoted(b, "while the save runs")
            // The held upload gets no answer: the save fails there.
            b.r.server.offline = true
        }
        assertTrue(ended.getOrThrow() !is ActionResult.Ok, "bed: the save failed at its upload: ${ended.getOrNull()}")
        assertNothingNoted(b, "after the save failed")
        b.r.server.offline = false
        b.lock()
        b.unlockAgain()
        assertEquals(ActionResult.Ok, b.c.syncQuietly(), "bed: the first sync after the unlock")
        assertTrue(ADDED in b.serverFiles(login), "the kept save is finished with the editor's file: ${b.serverFiles(login)}")
        assertEquals(TYPED_USERNAME, b.serverDoc(login).login?.username, "and with what the editor typed")
    }

    @Test
    fun withTheEditorsOwnSaveUnderWay_aLinkOpenedNotesNothing() = scene {
        val b = EditorDraftBed(durable = false)
        val login = b.serveLogin()
        val form = b.openEditor(login)
        whileTheSaveIsHeld(b, { EditorSaveSeam.saveLogin(b.c, login, b.typed(form, TYPED_USERNAME), b.r.personal) }) {
            b.c.editorLinkOpened()
            assertNothingNoted(b, "while the save runs")
        }
        assertNothingNoted(b, "after the save ended")
    }

    @Test
    fun withNoSaveRunning_anItemGoneIsNotedAtOnce_withNoName() = scene {
        val b = EditorDraftBed(durable = false)
        val login = b.serveLogin()
        b.openEditor(login)
        b.c.editorItemGone()
        assertEquals(listOf(CloseRoad.ITEM_GONE to null), b.c.state.editorEnds.map { it.road to it.name })
        assertEquals(itemGone, b.c.state.notice)
    }

    @Test
    fun withNoSaveRunning_aLinkOpenedIsNotedAtOnce_byTheItemsName() = scene {
        val b = EditorDraftBed(durable = false)
        val login = b.serveLogin()
        b.openEditor(login)
        b.c.editorLinkOpened()
        assertEquals(listOf(CloseRoad.LINK to NAME), b.c.state.editorEnds.map { it.road to it.name })
        assertEquals(linkOpened.replace("{0}", NAME), b.c.state.notice)
    }
}
