package io.silencelen.andvari.core.app.content

import io.silencelen.andvari.core.app.ActionResult
import io.silencelen.andvari.core.app.content.EditorDraftBed.Companion.ADDED
import io.silencelen.andvari.core.app.content.EditorDraftBed.Companion.NAME
import io.silencelen.andvari.core.app.content.EditorDraftBed.Companion.OLD_PASSWORD
import io.silencelen.andvari.core.app.content.EditorDraftBed.Companion.TYPED_USERNAME
import io.silencelen.andvari.core.app.content.EditorDraftBed.Companion.takeNewPasswordOffer
import io.silencelen.andvari.core.app.waitFor
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.selects.select
import kotlinx.coroutines.withTimeout
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlin.test.fail

/**
 * A lock that comes while the weak-password offer's save of a login waits at the server, with that login's editor open on
 * work not saved. The offer's save is made exactly as the Android and desktop apps make it
 * ([EditorDraftBed.takeNewPasswordOffer]), after vault health was opened over the editor and the login's check begun.
 * Its first call to the server (a file's upload or the put) is held at the rig's fake server ([ItemRig]'s server
 * `hold`, as LockAtEveryWaitTest holds a call); the lock lands there as the app interface runs it (the open editor
 * noted, the content closed, then the item engine, then the account's keys wiped); the server then answers nothing,
 * so the save ends failed; the next unlock follows, then its first sync. The copy dies with the session here
 * ([EditorDraftBed] not durable), so whatever reaches the server afterwards came from a save kept across the lock.
 *
 * The offer's save is not the editor's Save: it must not stand in the editor's place at the lock. The lock notes the
 * editor's unsaved work for the next unlock, no save of the offer is kept, and nothing of the editor's draft or the
 * made password reaches the login. The editor's own Save, held the same way, is still kept with its file and finished
 * after the unlock; with no save running, the lock notes the editor's work.
 */
class OfferSaveOvertakenByALockTest {
    /** Every case runs under a bound; each wait inside it has its own ([waitFor]). */
    private fun scene(block: suspend CoroutineScope.() -> Unit) = runBlocking { withTimeout(60_000) { block() } }

    /**
     * [save] started and held at its first upload or put to the server; there the lock comes as the app interface runs
     * it, the server then answers nothing, and the save ends. Answers what the save answered, or threw, once it ended.
     */
    private suspend fun CoroutineScope.heldWhileTheLockComes(b: EditorDraftBed, save: suspend () -> ActionResult): Result<ActionResult> {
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
        b.lock()
        b.r.server.noConnection = true
        release.complete(Unit)
        val outcome = waitFor("the save to end after the lock") { run.await() }
        b.r.server.hold = null
        b.r.server.noConnection = false
        return outcome
    }

    /** The login's editor opened as the apps open it, its kept form then its file draft, with work typed and no file added. */
    private fun openEditorWithNoFile(b: EditorDraftBed, itemId: String) {
        assertNotNull(b.c.keptLoginForm(itemId), "bed: the editor's kept form opens")
        b.c.openAttachmentDraft(itemId)
        b.c.editorUnsaved(true)
        assertNotNull(b.c.state.attachmentDraft, "bed: the editor's file draft is open")
        assertEquals(emptyList(), b.draftAdded(), "bed: the editor's draft adds no file")
    }

    /**
     * After the unlock: the lock's notes hold the editor's unsaved work, no save of the offer is kept, and after the first
     * sync none was finished: the login holds neither the editor's file nor the password the offer made.
     */
    private suspend fun EditorDraftBed.leftTheEditorsWorkNoted_andKeptNothing(login: String) {
        val said = c.state.lockCut.map { it.kind to it.name }
        assertTrue((LockCutKind.EDIT to NAME) in said, "the lock did not note the editor's unsaved work: the offer's save stood in its place, and the next unlock says only $said")
        assertEquals(0, c.keptSavesWaiting(), "a save of the offer was kept across the lock")
        assertEquals(ActionResult.Ok, c.syncQuietly(), "bed: the first sync after the unlock")
        assertNotEquals(ContentCopy.KEPT_SAVE_DONE, c.state.notice, "a kept save was finished at the first sync")
        assertEquals(0, c.keptSavesWaiting(), "no kept save waits")
        assertFalse(ADDED in serverFiles(login), "the editor's file was stored without the editor's Save: ${serverFiles(login)}")
        assertEquals(OLD_PASSWORD, serverDoc(login).login?.password, "the login holds a password the site never got")
    }

    /**
     * PROVES: an offer's save that waits at the server when a lock comes, while the login's editor holds an added file,
     * does not stand in the editor's place: the next unlock says the editor's unsaved work, and no save of the offer
     * with the editor's file and the made password is kept or finished.
     *
     * RED TODAY: the offer's saveLogin calls write() with no flag (ContentController.kt:988), whose default is true
     * (:1072), so write() takes the editor's draft (:1080) and marks it saving for the whole save (:1085, cleared at
     * :1152). Its added file makes keepSave (:1093, :1182) keep a save of the made password with the editor's file
     * before the upload this case holds. The lock's editorAtLock passes over a draft that is saving (:1726), so the
     * editor's work is never noted (:1729-1734); the kept save outlives the lock (:369) and the first sync after the
     * unlock finishes it (:3189, :1559).
     *
     * GREEN: the offer's save hands an input marked as no editor's at its call, so write() takes no draft: the draft is
     * never marked saving, the lock notes the editor's work, and nothing is kept.
     */
    @Test
    fun anOfferSaveHeldAtTheServerWhenALockComes_withAFileAddedInTheEditor_leavesTheEditorsWorkNoted_andKeepsNothing() = scene {
        val b = EditorDraftBed(durable = false)
        val login = b.serveLogin()
        b.openEditor(login)
        b.c.openHealth()
        b.c.checkLogin(login)
        heldWhileTheLockComes(b) { takeNewPasswordOffer(b.c, login).second }
        b.unlockAgain()
        b.leftTheEditorsWorkNoted_andKeptNothing(login)
    }

    /**
     * PROVES: the same with no file in the editor: the offer's save that waits at the server when the lock comes does
     * not stand in the editor's place, and the next unlock says the editor's unsaved work.
     *
     * RED TODAY: write() takes the editor's draft (ContentController.kt:988, :1072, :1080) and marks it saving (:1085)
     * while the put waits at the server; the lock's editorAtLock passes over it (:1726), and the put the lock cut is
     * noted as a save of the login instead (notingUnkept, :625-632, :629), or nothing is noted.
     *
     * GREEN: write() takes no draft for the offer's marked input, so the lock notes the editor's work; the offer's own
     * cut save may be noted beside it.
     */
    @Test
    fun anOfferSaveHeldAtTheServerWhenALockComes_withNoFileInTheEditor_leavesTheEditorsWorkNoted() = scene {
        val b = EditorDraftBed(durable = false)
        val login = b.serveLogin()
        openEditorWithNoFile(b, login)
        b.c.openHealth()
        b.c.checkLogin(login)
        heldWhileTheLockComes(b) { takeNewPasswordOffer(b.c, login).second }
        b.unlockAgain()
        b.leftTheEditorsWorkNoted_andKeptNothing(login)
    }

    /**
     * CONTROL, green today and with the change: the editor's own Save, held at its upload when the lock comes the same
     * way, still takes its draft: it is kept with the editor's file and what was typed, and the first sync after the
     * unlock finishes it (ContentController.kt:1080, :1093, then :3189, :1559).
     */
    @Test
    fun theEditorsOwnSaveHeldTheSameWay_isKeptWithItsFile_andFinishedAfterTheUnlock() = scene {
        val b = EditorDraftBed(durable = false)
        val login = b.serveLogin()
        val form = b.openEditor(login)
        heldWhileTheLockComes(b) { EditorSaveSeam.saveLogin(b.c, login, b.typed(form, TYPED_USERNAME), b.r.personal) }
        b.unlockAgain()
        assertEquals(ActionResult.Ok, b.c.syncQuietly(), "bed: the first sync after the unlock")
        val stored = b.serverDoc(login)
        assertTrue(ADDED in b.serverFiles(login), "the editor's own save, kept, is finished with the editor's file: ${b.serverFiles(login)}")
        assertEquals(TYPED_USERNAME, stored.login?.username, "and with what the editor typed")
        assertEquals(OLD_PASSWORD, stored.login?.password, "and the password the login had")
        assertEquals(0, b.c.keptSavesWaiting(), "no kept save waits")
    }

    /**
     * CONTROL, green today and with the change: in the same scene with no save running, the lock notes the editor's
     * unsaved work and the next unlock says it (ContentController.kt:1724-1735): what the cases above read is there to read.
     */
    @Test
    fun theEditorsUnsavedWorkWithNoSaveRunning_isNotedAtTheLock() = scene {
        val b = EditorDraftBed(durable = false)
        val login = b.serveLogin()
        b.openEditor(login)
        b.c.openHealth()
        b.c.checkLogin(login)
        b.lock()
        b.unlockAgain()
        assertEquals(listOf(LockCutKind.EDIT to NAME), b.c.state.lockCut.map { it.kind to it.name }, "the next unlock says the editor's unsaved work")
    }
}
