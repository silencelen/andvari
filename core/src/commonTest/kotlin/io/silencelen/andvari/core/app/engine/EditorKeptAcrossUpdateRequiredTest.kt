package io.silencelen.andvari.core.app.engine

import io.silencelen.andvari.core.app.ActionResult
import io.silencelen.andvari.core.app.AppPhase
import io.silencelen.andvari.core.app.CopyKey
import io.silencelen.andvari.core.app.content.ContentCopy
import io.silencelen.andvari.core.app.content.VaultContent
import io.silencelen.andvari.core.client.net.WireResult
import io.silencelen.andvari.core.model.wire.WireError
import io.silencelen.andvari.core.model.wire.WireErrors
import io.silencelen.andvari.core.model.wire.WireRoute
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Red first: an open item editor while the server answers that this build must be updated, so the open vault is composed
 * again read-only, and again once that answer ends with no restart ([EditorDropRig] over [EngineAppApi], the server's
 * answer on a version-checked route). Before the change the close of each composition noted nothing of the editor.
 *
 * Android and the desktop keep the editor and open its draft again on the content that follows: the files added in it
 * went with the closed content, and nothing said so; after the end a Save landed without them. The iPhone lets the editor
 * go: nothing was said at all. Both for a copy in memory (the server's policy forbids a copy at rest, a real
 * [io.silencelen.andvari.core.client.InMemoryVaultCache]) and for a copy kept at rest: the editor's added files live in
 * the closed content's memory either way. Existing words only: lines 8 and 9 of the kept editor, and the plain line that
 * the changes not saved were not kept, with its form at rest.
 */
class EditorKeptAcrossUpdateRequiredTest {
    private val line8 = CopyKey.EDITOR_FILES_NOT_KEPT.english
    private val line9 = CopyKey.EDITOR_FILES_NOT_KEPT_SAVE_HELD.english
    private val notKept = CopyKey.EDITOR_NOT_KEPT.english
    private val notKeptAtRestOne = CopyKey.EDITOR_NOT_KEPT_AT_REST_ONE.english

    /** The server's policy removes the copy at rest first: the vault goes on over a copy in memory. */
    private suspend fun EditorDropRig.openInMemory() {
        open()
        wipe()
        app.dismissPolicyWipe(assertNotNull(app.snapshot.policyWipe, "the bed: the removal's notice"))
        assertFalse(assertNotNull(app.vault, "the bed: the vault is open").keptAtRest, "the bed: the copy is in memory")
        assertEquals(ActionResult.Ok, content.refresh(), "the bed: the copy in memory synced")
    }

    /** The server answers that this build must be updated: the vault is composed again, read-only, and stays open. */
    private suspend fun EditorDropRig.updateRequired() {
        val before = assertNotNull(app.vault, "the bed: the vault is open")
        instance.override[WireRoute.LINK_ACK] = WireResult.Refused(426, WireError(WireErrors.UPGRADE_REQUIRED, "m"))
        app.keeper.clientFor(home).call(WireRoute.LINK_ACK, authenticated = true) { it }
        val now = assertNotNull(app.vault, "the bed: the vault stays open")
        assertTrue(now !== before, "the bed: composed again")
        assertTrue(now.haltedForUpdate, "the bed: read-only while the update is required")
        assertEquals(before.keptAtRest, now.keptAtRest, "the bed: the copy is where it was")
        assertEquals(AppPhase.UNLOCKED, app.snapshot.phase, "the bed: the account stays open")
    }

    /** A later answer on a version-checked route ends it with no restart: the vault is composed again, writable. */
    private suspend fun EditorDropRig.updateNoLongerRequired() {
        val before = assertNotNull(app.vault, "the bed: the vault is open")
        assertTrue(WireRoute.LINK_ACK.versionChecked, "the bed: a route the server checks the version on")
        instance.override[WireRoute.LINK_ACK] = WireResult.Ok("{}", 200)
        app.keeper.clientFor(home).call(WireRoute.LINK_ACK, authenticated = true) { it }
        val now = assertNotNull(app.vault, "the bed: the vault stays open")
        assertTrue(now !== before, "the bed: composed again")
        assertFalse(now.haltedForUpdate, "the bed: writable again")
        assertEquals(AppPhase.UNLOCKED, app.snapshot.phase, "the bed: the account stays open")
    }

    /** The read-only content that followed, with the kept editor's draft opened again as Android and the desktop do. */
    private fun EditorDropRig.reopenedStopped(e: EditorDropRig.Editing): VaultContent {
        val now = content
        assertTrue(now !== e.content, "the bed: a new content opened")
        now.openAttachmentDraft(e.id)
        // The apps keep the typing on screen and say it is not saved, on the content they now draw.
        now.editorUnsaved(true)
        return now
    }

    /**
     * Android's and the desktop's road through both compositions: line 8 at the reopened draft; while read-only, every
     * Save is refused, never with line 9, and the hold is not spent; once the update is no longer required, line 8 again,
     * the first Save held once with line 9, then the second saves the typing and the removal without the added file.
     * Over a copy kept at rest the refusal is the stopped line. Over a copy in memory the read-only content is composed
     * on an empty cache and holds no item yet, so its refusal comes from that emptiness, not from this road, and only
     * the refusal itself is asserted there ([stoppedLineExact]).
     */
    private suspend fun keptAcrossBoth(w: EditorDropRig, e: EditorDropRig.Editing, stoppedLineExact: Boolean) {
        w.updateRequired()
        val stopped = w.reopenedStopped(e)
        val view = assertNotNull(stopped.state.attachmentDraft, "the editor's files on the read-only content")
        assertTrue(view.filesNotKept, "line 8 stands above the files on the read-only content")
        assertTrue(view.added.isEmpty(), "the added file went with the closed content")
        repeat(2) { n ->
            val refused = stopped.saveLogin(e.id, w.login("Bank 2", user = "typed-here"), null)
            assertTrue(refused is ActionResult.Failed, "Save ${n + 1} while the update is required is refused, never held with line 9: $refused")
            if (stoppedLineExact) {
                assertEquals(ActionResult.Failed(ContentCopy.SERVER_STOPPED), refused, "Save ${n + 1} while read-only: the stopped line")
            }
            assertTrue(assertNotNull(stopped.state.attachmentDraft).filesNotKept, "the refusal leaves line 8 standing")
        }

        w.updateNoLongerRequired()
        val now = w.content
        assertTrue(now !== stopped, "the bed: a new content opened")
        assertEquals(ActionResult.Ok, now.refresh(), "the bed: the new content synced")
        now.openAttachmentDraft(e.id)
        now.editorUnsaved(true)
        val after = assertNotNull(now.state.attachmentDraft, "the editor's files after the update is no longer required")
        assertTrue(after.filesNotKept, "line 8 still stands after the update is no longer required")
        assertEquals(listOf("b.txt"), after.kept.map { it.name }, "the file removed in the editor stays removed")
        assertEquals(ActionResult.NotDone(line9), now.saveLogin(e.id, w.login("Bank 2", user = "typed-here"), null), "the first Save is held once, with line 9")
        assertFalse(assertNotNull(now.state.attachmentDraft).filesNotKept, "line 9 said line 8's fact: line 8 is off")
        assertEquals(ActionResult.Ok, now.saveLogin(e.id, w.login("Bank 2", user = "typed-here"), null), "the second Save saves")
        now.closeAttachmentDraft()
        now.openAttachmentDraft(e.id)
        val saved = assertNotNull(now.state.attachmentDraft, "Bank's files after the Save")
        assertEquals(listOf("b.txt"), saved.kept.map { it.name }, "saved with the removal, without the added file")
        assertFalse(saved.filesNotKept, "nothing is said for an editor opened again later")
        assertNotNull(now.state.items.firstOrNull { it.itemId == e.id && it.name == "Bank 2" }, "the typing is saved")
    }

    // ---- Android and the desktop: the editor kept on screen

    @Test
    fun inMemory_anEditorKeptAcrossTheUpdateStopAndItsEnd_saysLine8_thenHoldsTheFirstSaveOnceWithLine9() = EditorDropRig.bounded {
        val w = EditorDropRig()
        w.openInMemory()
        keptAcrossBoth(w, w.editingBank(addFile = true), stoppedLineExact = false)
    }

    @Test
    fun atRest_anEditorKeptAcrossTheUpdateStopAndItsEnd_losesItsAddedFilesToo_andSaysItTheSameWay() = EditorDropRig.bounded {
        val w = EditorDropRig()
        w.open()
        assertTrue(assertNotNull(w.app.vault).keptAtRest, "the bed: the copy is kept at rest")
        keptAcrossBoth(w, w.editingBank(addFile = true), stoppedLineExact = true)
    }

    @Test
    fun anEditorWithNoWork_acrossTheUpdateStopAndItsEnd_saysNothing_andItsFirstSaveSaves() = EditorDropRig.bounded {
        val w = EditorDropRig()
        w.openInMemory()
        val e = w.editingBank(addFile = false, removeFile = false, typed = false)
        w.updateRequired()
        val stopped = w.content
        stopped.openAttachmentDraft(e.id)
        assertFalse(assertNotNull(stopped.state.attachmentDraft).filesNotKept, "no line 8 on the read-only content")
        w.updateNoLongerRequired()
        val now = w.content
        assertEquals(ActionResult.Ok, now.refresh(), "the bed: the new content synced")
        now.openAttachmentDraft(e.id)
        assertFalse(assertNotNull(now.state.attachmentDraft).filesNotKept, "no line 8 after it")
        assertEquals(ActionResult.Ok, now.saveLogin(e.id, w.login("Bank 2"), null), "the first Save is not held")
    }

    // ---- a second close before any Save, on the policy's wipe and a followed move

    /**
     * The editor kept across the policy's wipe holds its first Save for the files that went; before any Save, a followed
     * move closes the content again. The files the wipe did not keep are still not kept: line 8 still stands on the
     * content at the new address, and the first Save there is still held once with line 9.
     */
    @Test
    fun aFollowedMoveBeforeAnySave_afterThePolicysWipe_keepsLine8AndTheHeldSave() = EditorDropRig.bounded {
        val w = EditorDropRig()
        w.open()
        val e = w.editingBank(addFile = true)
        w.wipe()
        val first = w.reopened(e)
        first.editorUnsaved(true)
        assertTrue(assertNotNull(first.state.attachmentDraft, "the bed: the editor's files").filesNotKept, "the bed: line 8 after the wipe")
        w.move()
        val now = w.reopened(EditorDropRig.Editing(e.id, e.removed, first))
        now.editorUnsaved(true)
        val view = assertNotNull(now.state.attachmentDraft, "the editor's files at the new address")
        assertTrue(view.filesNotKept, "line 8 still stands after the second close")
        assertEquals(listOf("b.txt"), view.kept.map { it.name }, "the file removed in the editor stays removed")
        assertEquals(ActionResult.NotDone(line9), now.saveLogin(e.id, w.login("Bank 2", user = "typed-here"), null), "the first Save is held once, with line 9")
        assertFalse(assertNotNull(now.state.attachmentDraft).filesNotKept, "line 9 said line 8's fact: line 8 is off")
        assertEquals(ActionResult.Ok, now.saveLogin(e.id, w.login("Bank 2", user = "typed-here"), null), "the second Save saves")
        now.closeAttachmentDraft()
        now.openAttachmentDraft(e.id)
        assertEquals(listOf("b.txt"), assertNotNull(now.state.attachmentDraft, "Bank's files after the Save").kept.map { it.name }, "saved with the removal, without the added file")
    }

    // ---- the iPhone: the editor let go

    @Test
    fun inMemory_anEditorTheIphoneLetGoAtTheUpdateStop_saysTheChangesWerentKept() = EditorDropRig.bounded {
        val w = EditorDropRig()
        w.openInMemory()
        w.editingBank(addFile = true)
        w.updateRequired()
        w.app.editorLetGoAfterClose()
        assertEquals(listOf(notKept), w.content.state.editorEnds.map { it.line }, "the plain line, nameless")
        assertTrue(w.content.state.notice.orEmpty().contains(notKept), "said on the read-only content: ${w.content.state.notice}")
    }

    @Test
    fun atRest_anEditorTheIphoneLetGoAtTheUpdateStop_saysTheChangesWerentKept_thenTheFormAtRestAfterARestart() = EditorDropRig.bounded {
        val w = EditorDropRig()
        w.open()
        w.editingBank(addFile = false, removeFile = false)
        w.updateRequired()
        w.app.editorLetGoAfterClose()
        assertTrue(w.content.state.notice.orEmpty().contains(notKept), "the plain line, in the process that noted it: ${w.content.state.notice}")
        val text = w.unsavedAtRest(w.home)
        assertTrue(text.endsWith(",\"ends\":[[\"UPDATE_REQUIRED\",1]]}"), "the road and its count at rest: $text")
        assertFalse("editorOpen" in text, "the editor's mark went in the same write: $text")
        w.restart()
        w.unlockAgain()
        assertEquals(notKeptAtRestOne, w.content.state.notice, "the form at rest, only after a process start")
        w.content.noticeShown(assertNotNull(w.content.state.noticeToken))
        w.app.lock()
        w.unlockAgain()
        assertNull(w.content.state.notice, "said once")
    }

    @Test
    fun anEditorTheIphoneOpenedWhileReadOnly_andLetGoWhenTheUpdateIsNoLongerRequired_saysTheChangesWerentKept() = EditorDropRig.bounded {
        val w = EditorDropRig()
        w.openInMemory()
        val e = w.editingBank(addFile = false, removeFile = false, typed = false)
        w.updateRequired()
        val stopped = w.content
        stopped.openAttachmentDraft(e.id)
        stopped.editorUnsaved(true)
        w.updateNoLongerRequired()
        w.app.editorLetGoAfterClose()
        assertEquals(listOf(notKept), w.content.state.editorEnds.map { it.line }, "the plain line, nameless")
    }

    @Test
    fun anEditorWithNoWork_theIphoneLetGoAtTheUpdateStop_saysNothing() = EditorDropRig.bounded {
        val w = EditorDropRig()
        w.openInMemory()
        w.editingBank(addFile = false, removeFile = true, typed = false)
        w.updateRequired()
        w.app.editorLetGoAfterClose()
        assertTrue(w.content.state.editorEnds.isEmpty(), "nothing said: ${w.content.state.editorEnds.map { it.line }}")
        assertFalse(w.content.state.notice.orEmpty().contains(notKept), "no line of it: ${w.content.state.notice}")
    }
}
