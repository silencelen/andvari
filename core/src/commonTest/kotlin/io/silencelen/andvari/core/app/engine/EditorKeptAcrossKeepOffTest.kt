package io.silencelen.andvari.core.app.engine

import io.silencelen.andvari.core.app.ActionResult
import io.silencelen.andvari.core.app.AppPhase
import io.silencelen.andvari.core.app.CopyKey
import io.silencelen.andvari.core.app.LoginInput
import io.silencelen.andvari.core.app.PlainResult
import io.silencelen.andvari.core.app.content.ContentStores
import io.silencelen.andvari.core.app.content.EditorEnd
import io.silencelen.andvari.core.app.content.UnsavedAtLock
import io.silencelen.andvari.core.app.content.VaultContent
import io.silencelen.andvari.core.app.engine.RestoredStopRig.Env
import io.silencelen.andvari.core.app.engine.RestoredStopRig.account
import io.silencelen.andvari.core.app.engine.RestoredStopRig.jumpNow
import io.silencelen.andvari.core.app.engine.RestoredStopRig.signUp
import io.silencelen.andvari.core.app.engine.RestoredStopRig.unlock
import io.silencelen.andvari.core.client.items.ItemCacheNames
import io.silencelen.andvari.core.crypto.createCryptoProvider
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * Red first: an open item editor on a computer while "Keep me signed in" is turned off. A computer asks about that switch
 * over every screen, an open editor's too, and its answer that does not keep the sign-in turns the switch off: the open
 * vault is composed again at once in memory ([EngineAppApi.atRestConsentChanged]). A copy stopped at a jump of the
 * server's change counter is composed in memory first, by the answer to its own question
 * ([EngineDesktopAppApi.keepOffConfirmed]). Before the change neither close noted anything of the editor.
 *
 * The computer keeps the editor and its typing and opens its draft again on the content that follows. That draft was a
 * fresh one: the files added in the editor went with the closed content and nothing said so, the stored file removed in
 * it came back, and a Save landed without the one and with the other undone. Existing words only: the line that the
 * editor's added files were not kept, the held Save's line, and the plain line that the changes not saved were not kept,
 * with its form at rest.
 */
class EditorKeptAcrossKeepOffTest {
    private val crypto = createCryptoProvider()
    private val saveHeldLine = CopyKey.EDITOR_FILES_NOT_KEPT_SAVE_HELD.english
    private val notKept = CopyKey.EDITOR_NOT_KEPT.english
    private val notKeptAtRestOne = CopyKey.EDITOR_NOT_KEPT_AT_REST_ONE.english

    /** A computer whose server takes the bed's files as they go up and serves them as kept. */
    private fun env(): Env = RestoredStopRig.env(crypto, desktop = true).also {
        it.server.fileMaxBytes = 1_000_000
        it.server.filesAnswer = true
    }

    private val Env.desktop: EngineDesktopAppApi get() = assertIs<EngineDesktopAppApi>(app, "the bed: a computer's app")

    private val Env.content: VaultContent get() = assertNotNull(app.content, "the bed: the vault is open")

    private fun bank(name: String, user: String = "alice-at-bank") = LoginInput(name, user, "pw-bank-very-secret", listOf("https://bank.example"), "", "", false)

    /** The record at rest of the signed-in account's notes of work not kept, as text ("" where there is none). */
    private fun Env.unsavedAtRest(): String = account().let { (origin, userId) ->
        records.records[ItemCacheNames.keptPrefix(crypto, origin, userId) + ContentStores.UNSAVED]?.read()?.decodeToString().orEmpty()
    }

    /** Signed up, then opened again so that the copy is kept at rest, with "Keep me signed in" on. */
    private suspend fun Env.openAtRest() {
        signUp()
        app.lock()
        unlock()
        assertTrue(assertNotNull(app.vault, "the bed: the vault is open").keptAtRest, "the bed: the copy is kept at rest")
        assertTrue(consent.on, "the bed: Keep me signed in is on")
    }

    /** Bank saved with two stored files, a.txt and b.txt, and its editor closed: Bank's id. */
    private suspend fun Env.savedBank(): String {
        val c = content
        c.openAttachmentDraft(null)
        assertEquals(ActionResult.Ok, c.addAttachment("a.txt", "first".encodeToByteArray()), "the bed: a.txt is added")
        assertEquals(ActionResult.Ok, c.addAttachment("b.txt", "second".encodeToByteArray()), "the bed: b.txt is added")
        assertEquals(ActionResult.Ok, c.saveLogin(null, bank("Bank"), null), "the bed: Bank is saved with two files")
        c.closeAttachmentDraft()
        return assertNotNull(c.state.items.firstOrNull { it.name == "Bank" }, "the bed: Bank is listed").itemId
    }

    /** An editor kept on screen: its item (null: a new item) and the content it opened on. */
    private class Editing(val id: String?, val content: VaultContent)

    /** Bank saved, then its editor open, with a.txt removed in it ([removeFile]), new.txt added ([addFile]) and typing ([typed]). */
    private suspend fun Env.editingBank(addFile: Boolean, removeFile: Boolean = true, typed: Boolean = true): Editing {
        val id = savedBank()
        val c = content
        c.openAttachmentDraft(id)
        val stored = assertNotNull(c.state.attachmentDraft, "the bed: the editor's files")
        assertEquals(listOf("a.txt", "b.txt"), stored.kept.map { it.name }.sorted(), "the bed: Bank holds both files")
        if (removeFile) c.removeAttachment(stored.kept.first { it.name == "a.txt" }.id)
        if (addFile) assertEquals(ActionResult.Ok, c.addAttachment("new.txt", "third".encodeToByteArray()), "the bed: new.txt is added")
        if (typed) c.editorUnsaved(true)
        return Editing(id, c)
    }

    /** The switch goes off as a computer turns it off: the consent reads as off first, then core is told. */
    private fun Env.switchOff() {
        val before = assertNotNull(app.vault, "the bed: the vault is open")
        consent.on = false
        app.atRestConsentChanged()
        val now = assertNotNull(app.vault, "the bed: the vault stays open")
        assertTrue(now !== before, "the bed: composed again")
        assertFalse(now.keptAtRest, "the bed: the copy is in memory now")
        assertEquals(AppPhase.UNLOCKED, app.snapshot.phase, "the bed: the account stays open")
    }

    /**
     * The open copy at rest stops at a jump, then the computer's order: the question answered, which composes the vault
     * in memory, then the switch goes off, which finds nothing at rest to compose again.
     */
    private suspend fun Env.stoppedCopyEnded() {
        jumpNow()
        val ask = assertNotNull(desktop.keepOffCheck(), "the bed: the question before the switch goes off")
        assertEquals(PlainResult.DONE, desktop.keepOffConfirmed(ask), "the bed: the stopped copy went")
        consent.on = false
        app.atRestConsentChanged()
        val v = assertNotNull(app.vault, "the bed: the vault stays open")
        assertFalse(v.keptAtRest, "the bed: composed in memory")
        assertFalse(v.items.stoppedAtJump, "the bed: no longer stopped")
        assertEquals(AppPhase.UNLOCKED, app.snapshot.phase, "the bed: the account stays open")
    }

    /**
     * The content that follows the close, synced, with the editor's draft opened again as the computer that kept it does.
     * [atOnce]: the draft opens on the new content before its sync, as the computer opens it, while a copy composed in
     * memory may hold no item yet; otherwise after the sync.
     */
    private suspend fun Env.reopened(e: Editing, atOnce: Boolean = false): VaultContent {
        val now = content
        assertTrue(now !== e.content, "the bed: a new content opened")
        if (atOnce) now.openAttachmentDraft(e.id)
        assertEquals(ActionResult.Ok, now.refresh(), "the bed: the new content synced")
        if (e.id != null) assertNotNull(now.state.items.firstOrNull { it.itemId == e.id }, "the bed: Bank is there after the close")
        if (!atOnce) now.openAttachmentDraft(e.id)
        // The computer keeps the typing on screen and says it is not saved, on the content it now draws.
        now.editorUnsaved(true)
        return now
    }

    /**
     * The kept editor of Bank on [now]: the line that its added files were not kept stands above its files, and the stored
     * file removed in it stays removed; its first Save is held once with the held Save's line, and the second saves the
     * typing and the removal without the added file.
     */
    private suspend fun keptAndHeld(now: VaultContent, id: String) {
        val view = assertNotNull(now.state.attachmentDraft, "the editor's files on the content that follows")
        assertTrue(view.filesNotKept, "the line that the added files were not kept stands above the editor's files")
        assertTrue(view.added.isEmpty(), "the added file went with the closed content")
        assertEquals(listOf("b.txt"), view.kept.map { it.name }, "the file removed in the editor stays removed")
        assertEquals(ActionResult.NotDone(saveHeldLine), now.saveLogin(id, bank("Bank 2", user = "typed-here"), null), "the first Save is held once, with its line")
        assertFalse(assertNotNull(now.state.attachmentDraft).filesNotKept, "the held Save said it: the line above the files is off")
        assertEquals(ActionResult.Ok, now.saveLogin(id, bank("Bank 2", user = "typed-here"), null), "the second Save saves")
        now.closeAttachmentDraft()
        now.openAttachmentDraft(id)
        val saved = assertNotNull(now.state.attachmentDraft, "Bank's files after the Save")
        assertEquals(listOf("b.txt"), saved.kept.map { it.name }, "saved with the removal, without the added file")
        assertFalse(saved.filesNotKept, "nothing is said for an editor opened again later")
        assertNotNull(now.state.items.firstOrNull { it.itemId == id && it.name == "Bank 2" }, "the typing is saved")
    }

    // ---- the switch turned off over an open editor

    @Test
    fun anItemsEditorKeptAcrossTheSwitchOff_saysItsFilesWerentKept_keepsTheRemoval_andHoldsTheFirstSaveOnce() = EditorDropRig.bounded {
        val e = env()
        e.openAtRest()
        val ed = e.editingBank(addFile = true)
        e.switchOff()
        keptAndHeld(e.reopened(ed), assertNotNull(ed.id))
    }

    @Test
    fun aNewItemsEditorKeptAcrossTheSwitchOff_saysItsFilesWerentKept_andHoldsTheFirstSaveOnce() = EditorDropRig.bounded {
        val e = env()
        e.openAtRest()
        val c = e.content
        c.openAttachmentDraft(null)
        assertEquals(ActionResult.Ok, c.addAttachment("new.txt", "third".encodeToByteArray()), "the bed: new.txt is added")
        c.editorUnsaved(true)
        e.switchOff()
        val now = e.reopened(Editing(null, c))
        val view = assertNotNull(now.state.attachmentDraft, "the new item's files on the content that follows")
        assertTrue(view.filesNotKept, "the line that the added files were not kept stands above the editor's files")
        assertTrue(view.added.isEmpty(), "the added file went with the closed content")
        assertEquals(ActionResult.NotDone(saveHeldLine), now.saveLogin(null, bank("Doc", user = "typed-here"), null), "the first Save is held once, with its line")
        assertEquals(ActionResult.Ok, now.saveLogin(null, bank("Doc", user = "typed-here"), null), "the second Save saves")
        now.closeAttachmentDraft()
        val id = assertNotNull(now.state.items.firstOrNull { it.name == "Doc" }, "the typing is saved as a new item").itemId
        now.openAttachmentDraft(id)
        assertTrue(assertNotNull(now.state.attachmentDraft, "Doc's files after the Save").kept.isEmpty(), "saved without the added file")
    }

    /**
     * A copy stopped at a jump: the answer to its question composes the vault in memory first, then the switch goes off
     * (the computer's order), and that second step finds nothing at rest to compose again.
     */
    @Test
    fun anEditorKeptAcrossTheStoppedCopysEnd_byItsQuestion_saysItsFilesWerentKept_andHoldsTheFirstSaveOnce() = EditorDropRig.bounded {
        val e = env()
        e.openAtRest()
        val ed = e.editingBank(addFile = true)
        e.stoppedCopyEnded()
        keptAndHeld(e.reopened(ed), assertNotNull(ed.id))
    }

    /** The same, with the draft opened again at once on the copy composed in memory, before its sync, as the computer does. */
    @Test
    fun anEditorKeptAcrossTheStoppedCopysEnd_openedAgainAtOnce_saysItsFilesWerentKept_andHoldsTheFirstSaveOnce() = EditorDropRig.bounded {
        val e = env()
        e.openAtRest()
        val ed = e.editingBank(addFile = true)
        e.stoppedCopyEnded()
        keptAndHeld(e.reopened(ed, atOnce = true), assertNotNull(ed.id))
    }

    /**
     * A new item's Save whose file got no answer as it went up is kept to finish, with that file set aside for it, and
     * the editor stays open. The stopped copy's end by its question drops the account's kept saves, that file with them,
     * before the vault is composed again: the file is not kept, so the line says it and the first Save is held once.
     */
    @Test
    fun aFileSetAsideForAKeptSave_goneWithTheStoppedCopysEnd_isSaidNotKept_andHoldsTheFirstSaveOnce() = EditorDropRig.bounded {
        val e = env()
        e.openAtRest()
        val c = e.content
        c.openAttachmentDraft(null)
        assertEquals(ActionResult.Ok, c.addAttachment("new.txt", "third".encodeToByteArray()), "the bed: new.txt is added")
        c.editorUnsaved(true)
        e.server.filesAnswer = false
        assertIs<ActionResult.Failed>(c.saveLogin(null, bank("Doc", user = "typed-here"), null), "the bed: the file got no answer")
        assertEquals(1, c.keptSavesWaiting(), "the bed: the save is kept to finish, its file set aside")
        c.editorUnsaved(true)
        e.stoppedCopyEnded()
        val now = e.reopened(Editing(null, c), atOnce = true)
        assertEquals(0, now.keptSavesWaiting(), "the bed: the kept save went with the copy")
        val view = assertNotNull(now.state.attachmentDraft, "the new item's files on the content that follows")
        assertTrue(view.filesNotKept, "the line that the added files were not kept stands above the editor's files")
        assertTrue(view.added.isEmpty(), "the file set aside went with the kept save")
        assertEquals(ActionResult.NotDone(saveHeldLine), now.saveLogin(null, bank("Doc", user = "typed-here"), null), "the first Save is held once, with its line")
        assertEquals(ActionResult.Ok, now.saveLogin(null, bank("Doc", user = "typed-here"), null), "the second Save saves")
        now.closeAttachmentDraft()
        val id = assertNotNull(now.state.items.firstOrNull { it.name == "Doc" }, "the typing is saved as a new item").itemId
        now.openAttachmentDraft(id)
        assertTrue(assertNotNull(now.state.attachmentDraft, "Doc's files after the Save").kept.isEmpty(), "saved without the file")
    }

    /** An app that lets the editor go rather than keep it: the plain line, nameless, then its form at rest. */
    @Test
    fun anEditorLetGoAfterTheSwitchOff_saysTheChangesWerentKept_andItsFormAtRestCountsIt() = EditorDropRig.bounded {
        val e = env()
        e.openAtRest()
        e.editingBank(addFile = false, removeFile = false)
        e.switchOff()
        e.app.editorLetGoAfterClose()
        assertEquals(listOf(notKept), e.content.state.editorEnds.map { it.line }, "the plain line, nameless")
        assertTrue(e.content.state.notice.orEmpty().contains(notKept), "said on the content that follows: ${e.content.state.notice}")
        val text = e.unsavedAtRest()
        assertTrue(text.endsWith(",\"ends\":[[\"KEEP_OFF\",1]]}"), "the road and its count at rest: $text")
        assertFalse("editorOpen" in text, "the editor's mark went in the same write: $text")
        val atRest = assertNotNull(UnsavedAtLock.decode(text.encodeToByteArray()), "the record at rest reads back: $text")
        val (road, count) = atRest.ends.single()
        assertEquals(notKeptAtRestOne, EditorEnd(road, null, count, atRest = true).line, "its form at rest, by its count")
    }

    // ---- controls

    @Test
    fun anEditorWithTypingOnly_keptAcrossTheSwitchOff_saysNoFilesLine_andItsFirstSaveSaves() = EditorDropRig.bounded {
        val e = env()
        e.openAtRest()
        val ed = e.editingBank(addFile = false, removeFile = false)
        e.switchOff()
        val now = e.reopened(ed)
        val view = assertNotNull(now.state.attachmentDraft, "the editor's files on the content that follows")
        assertEquals(listOf("a.txt", "b.txt"), view.kept.map { it.name }.sorted(), "the editor's files are there: both stored files")
        assertFalse(view.filesNotKept, "no line that files were not kept")
        assertEquals(ActionResult.Ok, now.saveLogin(ed.id, bank("Bank 2", user = "typed-here"), null), "the first Save saves at once")
        assertNotNull(now.state.items.firstOrNull { it.itemId == ed.id && it.name == "Bank 2" }, "the typing is saved")
    }

    @Test
    fun noEditorOpenAtTheSwitchOff_notesNothing() = EditorDropRig.bounded {
        val e = env()
        e.openAtRest()
        val id = e.savedBank()
        e.switchOff()
        e.app.editorLetGoAfterClose()
        val now = e.content
        assertTrue(now.state.editorEnds.isEmpty(), "nothing said: ${now.state.editorEnds.map { it.line }}")
        assertFalse(now.state.notice.orEmpty().contains(notKept), "no plain line: ${now.state.notice}")
        assertEquals(ActionResult.Ok, now.refresh(), "the bed: the new content synced")
        now.openAttachmentDraft(id)
        val view = assertNotNull(now.state.attachmentDraft, "Bank's editor opened on the content that follows")
        assertEquals(listOf("a.txt", "b.txt"), view.kept.map { it.name }.sorted(), "the editor's files are there: both stored files")
        assertFalse(view.filesNotKept, "no line that files were not kept")
        assertEquals(ActionResult.Ok, now.saveLogin(id, bank("Bank 2"), null), "the first Save saves at once")
    }

    /**
     * Turned off while locked, nothing is composed: the lock noted the editor already, and its own line says it at the
     * opening that follows (the control that this content says what was noted). No other note is made, so the editor
     * opened again there is a fresh one.
     */
    @Test
    fun theSwitchOffWhileLocked_notesNothingMore_theLocksOwnLineSaysTheEditor() = EditorDropRig.bounded {
        val e = env()
        e.openAtRest()
        val ed = e.editingBank(addFile = true)
        e.app.lock()
        assertEquals(AppPhase.LOCKED, e.app.snapshot.phase, "the bed: locked")
        e.consent.on = false
        e.app.atRestConsentChanged()
        assertEquals(AppPhase.LOCKED, e.app.snapshot.phase, "the switch-off leaves the vault locked")
        e.unlock()
        assertFalse(assertNotNull(e.app.vault, "the bed: the vault is open").keptAtRest, "the bed: the opening is in memory")
        val now = e.content
        val notice = now.state.notice.orEmpty()
        assertTrue(notice.contains(CopyKey.LOCK_CUT_EDIT.english.substringBefore("{0}")) && notice.contains("Bank"), "the lock's own line for Bank: $notice")
        assertTrue(now.state.editorEnds.isEmpty(), "no end of another road: ${now.state.editorEnds.map { it.line }}")
        assertEquals(ActionResult.Ok, now.refresh(), "the bed: the new content synced")
        now.openAttachmentDraft(ed.id)
        val view = assertNotNull(now.state.attachmentDraft, "Bank's editor opened again")
        assertFalse(view.filesNotKept, "no line that files were not kept: the lock's line said the editor")
        assertEquals(listOf("a.txt", "b.txt"), view.kept.map { it.name }.sorted(), "a fresh editor: both stored files")
    }
}
