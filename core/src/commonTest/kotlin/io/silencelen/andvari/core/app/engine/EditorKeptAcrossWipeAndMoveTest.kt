package io.silencelen.andvari.core.app.engine

import io.silencelen.andvari.core.app.ActionResult
import io.silencelen.andvari.core.app.CopyKey
import io.silencelen.andvari.core.app.PolicyWipeNotice
import io.silencelen.andvari.core.app.LoginInput
import io.silencelen.andvari.core.app.SecretField
import io.silencelen.andvari.core.app.fromNoEditor
import io.silencelen.andvari.core.app.content.CloseRoad
import io.silencelen.andvari.core.app.content.ContentController
import io.silencelen.andvari.core.app.content.ContentCopy
import io.silencelen.andvari.core.app.content.EngineVaultContent
import io.silencelen.andvari.core.app.content.PendingEditor
import io.silencelen.andvari.core.app.content.UnsavedAtLock
import io.silencelen.andvari.core.app.content.VaultContent
import io.silencelen.andvari.core.app.AppPhase
import io.silencelen.andvari.core.app.VaultUnlockResult
import io.silencelen.andvari.core.client.DeviceState
import io.silencelen.andvari.core.client.session.PolicyWipeMarks
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * An editor that Android and the desktop keep on screen across the policy's removal of the copy and across a followed
 * move ([EditorKeptRig]): the files removed in it stay removed; files added in it, which went with the closed content,
 * are said above its files, and its first Save is held once with the line that says so; the next Save saves the typed
 * fields and the removals without those files. The removal's notice says only that every change saved had synced, from
 * its first draw. The note that carries this is held in memory only.
 */
class EditorKeptAcrossWipeAndMoveTest {
    private val line8 = "The files you added here weren't kept, but what you typed is still here. Add the files again if you still need them."
    private val line9 = "Not saved yet: the files you added here weren't kept. Add them again, or choose Save again to save the item without them."
    private val savedSynced = "{1} doesn't allow a saved copy of your vault on devices, so andvari removed it from this one. Every change you saved had synced."

    /** Line 8 stands, the first Save is held with line 9, then the next Save saves without the files and with the removal. */
    private suspend fun heldOnceThenSaved(w: EditorKeptRig, e: EditorKeptRig.Editing, now: VaultContent) {
        val view = assertNotNull(now.state.attachmentDraft)
        assertTrue(view.filesNotKept, "line 8 stands above the files")
        assertTrue(view.added.isEmpty(), "the added file went with the closed content")
        assertEquals(listOf("b.txt"), view.kept.map { it.name }, "the removed file stays removed")
        assertEquals(ActionResult.NotDone(line9), now.saveLogin(e.id, w.login("Bank 2", user = "typed-here"), null), "the first Save is held once, with line 9")
        assertFalse(assertNotNull(now.state.attachmentDraft).filesNotKept, "line 9 says line 8's fact: line 8 is off")
        assertEquals(ActionResult.Ok, now.saveLogin(e.id, w.login("Bank 2", user = "typed-here"), null), "the second Save is not held again")
        assertNotNull(now.state.items.firstOrNull { it.itemId == e.id && it.name == "Bank 2" }, "the typed fields are saved")
        now.closeAttachmentDraft()
        now.openAttachmentDraft(e.id)
        val after = assertNotNull(now.state.attachmentDraft)
        assertEquals(listOf("b.txt"), after.kept.map { it.name }, "saved with the removal, without the added file")
        assertFalse(after.filesNotKept, "nothing is said for an editor opened again later")
        assertEquals(ActionResult.Ok, now.saveLogin(e.id, w.login("Bank 3"), null), "never held again")
    }

    @Test
    fun acrossTheWipe_line8Stands_theFirstSaveIsHeldOnceWithLine9_theSecondSavesWithoutTheFilesAndWithTheRemoval() = EditorKeptRig.bounded {
        val w = EditorKeptRig()
        w.open()
        val e = w.editingBank(addFile = true)
        w.wipe()
        heldOnceThenSaved(w, e, w.reopened(e))
    }

    @Test
    fun acrossAFollowedMove_theNoteCrossesToTheNewAddress_andTheEditorIsTreatedTheSame() = EditorKeptRig.bounded {
        val w = EditorKeptRig()
        w.open()
        val e = w.editingBank(addFile = true)
        w.move()
        val userId = assertNotNull(w.app.keeper.session).userId
        assertNull(w.app.stores.pendingEditor(w.home, userId), "nothing stays at the old address")
        val p = assertNotNull(w.app.stores.pendingEditor(w.moved, userId), "the note went with the account to the new address")
        assertEquals(e.id, p.itemId)
        heldOnceThenSaved(w, e, w.reopened(e))
        assertNull(w.app.stores.pendingEditor(w.moved, userId), "taken by the editor's draft")
    }

    @Test
    fun noAddedFiles_noLineAndNoHeldSave_theRemovalStillCarries() = EditorKeptRig.bounded {
        val w = EditorKeptRig()
        w.open()
        val e = w.editingBank(addFile = false)
        w.wipe()
        val now = w.reopened(e)
        val view = assertNotNull(now.state.attachmentDraft)
        assertFalse(view.filesNotKept, "no line 8")
        assertEquals(listOf("b.txt"), view.kept.map { it.name }, "the removal carries")
        assertEquals(ActionResult.Ok, now.saveLogin(e.id, w.login("Bank 2"), null), "the first Save is not held")
        now.closeAttachmentDraft()
        now.openAttachmentDraft(e.id)
        assertEquals(listOf("b.txt"), assertNotNull(now.state.attachmentDraft).kept.map { it.name }, "saved with the removal")
    }

    @Test
    fun theWipesNoticeSaysTheNewWordsFromItsFirstDraw_andOnlyThem() = EditorKeptRig.bounded {
        val w = EditorKeptRig()
        w.open()
        w.editingBank(addFile = false, removeFile = false)
        val drawn = ArrayList<Pair<CopyKey, String>>()
        w.app.observe { s -> s.policyWipe?.let { n -> drawn += n.lines.first().key to n.lines.first().english } }
        w.wipe()
        val notice = assertNotNull(w.app.snapshot.policyWipe, "the notice stands")
        assertTrue(drawn.isNotEmpty(), "the bed: the notice was drawn")
        assertEquals(listOf(CopyKey.POLICY_COPY_REMOVED_SAVED_SYNCED), drawn.map { it.first }.distinct(), "the NEW words from the first draw: $drawn")
        assertEquals(savedSynced.replace("{1}", notice.serverName), drawn.first().second)
        assertEquals(listOf(CopyKey.POLICY_COPY_REMOVED_SAVED_SYNCED), notice.lines.map { it.key }, "no other line")
        w.app.dismissPolicyWipe(notice)
        assertNull(w.app.snapshot.policyWipe, "dismissed as before")
    }

    @Test
    fun aWipeWithNoEditorWorkStillSaysNothingWasLost() = EditorKeptRig.bounded {
        val w = EditorKeptRig()
        w.open()
        w.editingBank(addFile = false, removeFile = false, typed = false)
        w.wipe()
        assertEquals(listOf(CopyKey.POLICY_COPY_REMOVED_NOTHING_LOST), assertNotNull(w.app.snapshot.policyWipe).lines.map { it.key })
    }

    @Test
    fun theWordsAreByteForByte_andTheOtherOpeningLinesStay() {
        assertEquals(line8, CopyKey.EDITOR_FILES_NOT_KEPT.english)
        assertEquals(line9, CopyKey.EDITOR_FILES_NOT_KEPT_SAVE_HELD.english)
        assertEquals(savedSynced, CopyKey.POLICY_COPY_REMOVED_SAVED_SYNCED.english)
        assertEquals(
            listOf("Home doesn't allow a saved copy of your vault on devices, so andvari removed it from this one. Every change you saved had synced."),
            PolicyWipeNotice.of("https://h.example", "Home", 0, 0, false, editorWorkWent = true).lines.map { it.english },
        )
        assertEquals(CopyKey.POLICY_COPY_REMOVED_NOTHING_LOST, PolicyWipeNotice.of("https://h.example", "Home", 0, 0, false).lines.first().key)
        assertEquals(CopyKey.POLICY_COPY_REMOVED_ONE_LOST, PolicyWipeNotice.of("https://h.example", "Home", 1, 0, false, editorWorkWent = true).lines.first().key)
        assertEquals(CopyKey.POLICY_COPY_REMOVED_NONE_KNOWN_LOST, PolicyWipeNotice.of("https://h.example", "Home", 0, 1, false, editorWorkWent = true).lines.first().key)
        assertEquals(CopyKey.POLICY_COPY_REMOVED_ALL_SYNCED, PolicyWipeNotice.of("https://h.example", "Home", 0, 0, false, held = 1, editorWorkWent = true).lines.first().key)
        assertEquals(CopyKey.POLICY_COPY_REMOVED_CANNOT_TELL, PolicyWipeNotice.of("https://h.example", "Home", 0, 0, true, editorWorkWent = true).lines.first().key)
    }

    @Test
    fun thePendingNoteIsInMemoryOnly_andOneNoDraftTakesStaysForTheNextPart() = EditorKeptRig.bounded {
        val w = EditorKeptRig()
        w.open()
        val e = w.editingBank(addFile = true)
        w.wipe()
        val s = assertNotNull(w.app.keeper.session)
        val p = assertNotNull(w.app.stores.pendingEditor(s.origin, s.userId), "held in memory")
        assertEquals(e.id, p.itemId)
        assertTrue(p.typed)
        assertEquals(1, p.filesAdded)
        assertEquals(listOf(e.removed), p.removed)
        val rest = w.unsavedAtRest(s.origin)
        assertFalse(e.id in rest, "no item id at rest: $rest")
        assertFalse(e.removed in rest, "no file id at rest: $rest")
        assertFalse(w.app.stores.holdsUnsaved(s.origin, s.userId), "nothing for an opening to tell")
        // The app opens another editor (a new item): the note is not taken, and nothing says it in this part.
        val now = w.content
        now.openAttachmentDraft(null)
        assertFalse(assertNotNull(now.state.attachmentDraft).filesNotKept)
        assertNotNull(w.app.stores.pendingEditor(s.origin, s.userId), "kept for the road that knows the editor went")
        assertNull(now.state.notice, "said by no notice yet")
    }

    @Test
    fun afterARestartWhileTheNoticeStands_theNewWordsStillShow_andTheOldDecoderReadsTheRecord() = EditorKeptRig.bounded {
        val w = EditorKeptRig()
        w.open()
        w.editingBank(addFile = false, removeFile = false)
        w.wipe()
        assertEquals(listOf(CopyKey.POLICY_COPY_REMOVED_SAVED_SYNCED), assertNotNull(w.app.snapshot.policyWipe).lines.map { it.key }, "before the restart")
        w.restart()
        val shown = assertNotNull(w.app.snapshot.policyWipe, "the notice stands after the restart")
        assertEquals(listOf(CopyKey.POLICY_COPY_REMOVED_SAVED_SYNCED), shown.lines.map { it.key }, "the NEW words after the restart, never 'Nothing was lost'")
        val state = w.app.engine.state
        val bytes = assertNotNull(state.get(PolicyWipeMarks.NOTICES_KEY), "the notice at rest")
        assertTrue(bytes.endsWith("|1"), "the flag is the ninth field of the notice's count: $bytes")
        val now = PolicyWipeMarks(state).notices().single()
        assertTrue(now.count.editorWent)
        // The decoder as it stood before the flag reads the same record, every field as the new one reads it.
        val old = assertNotNull(OldNoticeDecoder(state).notices().singleOrNull(), "the old decoder does not reject the record: $bytes")
        assertEquals(now.origin to now.userId, old.origin to old.userId)
        fun fields(c: PolicyWipeMarks.Count) = listOf(c.notSent, c.unsure, c.cannotTell, c.captures, c.unopened, c.moves, c.held, c.parked)
        assertEquals(fields(now.count), fields(old.count), "the old decoder reads the counts as before")
        assertFalse(old.count.editorWent, "the old decoder ignores the flag")
        w.app.dismissPolicyWipe(shown)
        assertNull(w.app.snapshot.policyWipe, "dismissed as before")
    }

    @Test
    fun theNoteIsOnlyForTheFirstDraftOfTheContentThatOpenedAfterTheClose_aLaterOpenOfTheItemNeverTakesIt() = EditorKeptRig.bounded {
        val w = EditorKeptRig()
        w.open()
        val e = w.editingBank(addFile = true)
        w.wipe()
        val s = assertNotNull(w.app.keeper.session)
        val now = w.content
        assertEquals(ActionResult.Ok, now.refresh(), "the bed: the new content synced")
        // The first draft opened on this content is another one (a new item): the note is not taken, then or later.
        now.openAttachmentDraft(null)
        now.closeAttachmentDraft()
        now.openAttachmentDraft(e.id)
        val view = assertNotNull(now.state.attachmentDraft)
        assertFalse(view.filesNotKept, "no line 8 for a later open of the item")
        assertEquals(listOf("a.txt", "b.txt"), view.kept.map { it.name }.sorted(), "no removal carried into a later open")
        assertNotNull(w.app.stores.pendingEditor(s.origin, s.userId), "the note stays, untaken, for the road that knows the editor went")
        assertEquals(ActionResult.Ok, now.saveLogin(e.id, w.login("Bank 2"), null), "its Save is not held")
    }

    @Test
    fun aContentThatOpensLaterNeverTakesTheNote() = EditorKeptRig.bounded {
        val w = EditorKeptRig()
        w.open()
        val e = w.editingBank(addFile = true)
        w.wipe()
        // The content that opened after the close opens no draft; a lock and an unlock open another content.
        w.app.lock()
        assertEquals(VaultUnlockResult.DONE, w.app.unlock(assertNotNull(w.app.snapshot.locked, "the bed: locked"), w.strong), "the bed: unlocked")
        assertEquals(AppPhase.UNLOCKED, w.app.snapshot.phase, "the bed: the vault is open")
        val later = w.content
        assertEquals(ActionResult.Ok, later.refresh(), "the bed: the later content synced")
        later.openAttachmentDraft(e.id)
        val view = assertNotNull(later.state.attachmentDraft)
        assertFalse(view.filesNotKept, "no line 8 on a later content")
        assertEquals(listOf("a.txt", "b.txt"), view.kept.map { it.name }.sorted(), "no removal carried into a later content")
        assertEquals(ActionResult.Ok, later.saveLogin(e.id, w.login("Bank 2"), null), "its Save is not held")
    }

    @Test
    fun aLiftedRemovalMarksNoNotice_andTheHeldSaveIsAHold() = EditorKeptRig.bounded {
        val w = EditorKeptRig()
        w.open()
        val e = w.editingBank(addFile = true)
        w.lift()
        heldOnceThenSaved(w, e, w.reopened(e))
        assertNull(w.app.snapshot.policyWipe, "nothing was removed, so no notice")
    }

    @Test
    fun theKeptFormOfAnEditorKeptAcrossALiftedRemoval_isHeldOnce_thenSaves() = EditorKeptRig.bounded {
        val w = EditorKeptRig()
        w.open()
        val e = w.editingBank(addFile = true)
        val typed = w.keptTyped(e)
        w.lift()
        val now = w.reopened(e)
        assertEquals(ActionResult.NotDone(line9), now.saveLogin(e.id, typed, null), "the first Save of the kept form is held once, with line 9")
        assertEquals(ActionResult.Ok, now.saveLogin(e.id, typed, null), "the second Save of the kept form saves")
        assertEquals("typed-here", assertNotNull(now.keptLoginForm(e.id)).username, "the typed username is saved")
    }

    @Test
    fun acrossTheWipe_aKeptPasswordChangedOnAnotherDeviceBeforeTheSave_isStillRefusedAsChangedElsewhere() = EditorKeptRig.bounded {
        val w = EditorKeptRig()
        w.open()
        val e = w.editingBank(addFile = false)
        val c = e.content
        // The bed: the server's record of Bank with another password, as another device seals it; then Bank as it was.
        val before = w.servedItem(e.id)
        val other = LoginInput("Bank", "alice-at-bank", "pw-changed-on-another-device", listOf("https://bank.example"), "", "", false)
        assertEquals(ActionResult.Ok, c.saveLogin(e.id, other.fromNoEditor(), null), "the bed: the other password is saved")
        assertEquals(ActionResult.Ok, c.refresh(), "the bed: synced")
        val elsewhere = w.servedItem(e.id)
        assertTrue(elsewhere.rev > before.rev, "the bed: the server took the other password")
        assertEquals(ActionResult.Ok, c.saveLogin(e.id, w.login("Bank").fromNoEditor(), null), "the bed: the first password is saved again")
        assertEquals(ActionResult.Ok, c.refresh(), "the bed: synced")
        assertTrue(w.servedItem(e.id).rev > elsewhere.rev, "the bed: the server holds the first password again")
        val typed = w.keptTyped(e)
        // This device sealed all three, so they carry the item's counter 1, 2 and 3, and a record served below the mark a
        // copy keeps is a replay it keeps off (the held version stays), not a change. So, before the wipe, the server holds
        // Bank as first saved (counter 1): the copy composed again after the wipe marks that one, and the other device's
        // record written after the wipe (counter 2) is a newer change it takes, as a real device's newer seal would be.
        w.writtenElsewhere(before)
        w.wipe()
        w.writtenElsewhere(elsewhere)
        val now = w.reopened(e)
        assertNotNull(now.keptLoginForm(e.id), "the bed: Bank as the other device wrote it opens")
        assertEquals(
            ActionResult.Failed(ContentCopy.forRefusal("item_changed", 409, ContentCopy.During.SAVE)),
            now.saveLogin(e.id, typed, null),
            "a kept password changed elsewhere after the open is still refused, across the wipe",
        )
        assertEquals("alice-at-bank", assertNotNull(now.keptLoginForm(e.id)).username, "nothing was saved")
    }

    @Test
    fun theCarriedRecordOfTheKeptOpenIsInMemoryOnly_andTheReopenedContentsCloseWipesIt() = EditorKeptRig.bounded {
        val w = EditorKeptRig()
        w.open()
        val e = w.editingBank(addFile = false)
        val form = assertNotNull(e.content.keptLoginForm(e.id), "the bed: Bank's kept form")
        val openId = assertNotNull(form.openId, "the bed: the open's id")
        val digest = assertIs<EngineVaultContent>(e.content).heldKeptDigests.single()
        w.wipe()
        val now = assertIs<EngineVaultContent>(w.content)
        assertTrue(now !== e.content, "the bed: a new content opened")
        assertEquals(1, now.keptOpensHeld, "the open came with the note, at the build, before any draft")
        assertTrue(now.keptKeyHeld, "with the key of its digest")
        assertTrue(digest.contentEquals(now.heldKeptDigests.single()), "the digest is as at the open")
        val s = assertNotNull(w.app.keeper.session)
        assertFalse(assertNotNull(w.app.stores.pendingEditor(s.origin, s.userId), "the note").carriesKept, "the note no longer carries it")
        val rest = w.unsavedAtRest(s.origin)
        assertFalse(openId in rest, "no open id at rest: $rest")
        w.disk.records.forEach { (name, record) ->
            val bytes = record.read() ?: return@forEach
            assertFalse((0..bytes.size - digest.size).any { i -> digest.indices.all { bytes[i + it] == digest[it] } }, "no digest at rest in $name")
        }
        w.app.lock()
        assertEquals(0, now.keptOpensHeld, "the close wiped the carried open")
        assertFalse(now.keptKeyHeld, "and the key of its digest")
    }

    @Test
    fun carriedRecordsNoContentTook_areWipedWhenTheNoteIsReplacedDroppedOrCleared() {
        fun carrying(): Pair<PendingEditor, List<ByteArray>> {
            val digest = byteArrayOf(7, 7, 7)
            val key = byteArrayOf(9, 9, 9)
            val open = ContentController.KeptOpen("item", 3, mapOf(SecretField.PASSWORD to digest))
            return PendingEditor(CloseRoad.WIPE, "item", true, 0, emptyList(), ContentController.KeptOpensCarried(key, mapOf("open" to open))) to listOf(digest, key)
        }
        fun List<ByteArray>.wiped() = all { b -> b.all { it == 0.toByte() } }
        val h = UnsavedAtLock()
        val (first, firstBytes) = carrying()
        h.editorPending(first)
        val (second, secondBytes) = carrying()
        h.editorPending(second)
        assertTrue(firstBytes.wiped(), "a note replaced wipes what it carried")
        assertFalse(secondBytes.wiped(), "the note held keeps its own")
        h.dropEditors()
        assertTrue(secondBytes.wiped(), "a dropped note wipes what it carried")
        val (third, thirdBytes) = carrying()
        h.editorPending(third)
        h.clear()
        assertTrue(thirdBytes.wiped(), "a cleared note wipes what it carried")
        val (fourth, fourthBytes) = carrying()
        h.editorPending(fourth)
        val taken = assertNotNull(assertNotNull(h.offerPending(), "offered").takeKept(), "the content that takes the offer takes the records")
        assertNull(fourth.takeKept(), "handed over once")
        h.dropEditors()
        assertFalse(fourthBytes.wiped(), "records a content took are that content's to wipe")
        taken.wipe()
        assertTrue(fourthBytes.wiped())
    }
}

/** PolicyWipeMarks' decoding of its notices as it stood before the editor's flag, copied verbatim (only named apart). */
private class OldNoticeDecoder(private val state: DeviceState) {
    fun notices(): List<PolicyWipeMarks.Gone> = lines(PolicyWipeMarks.NOTICES_KEY).mapNotNull { p ->
        if (p.size < 2) null else parse(p.drop(2))?.let { PolicyWipeMarks.Gone(p[0], p[1], it) }
    }

    private fun lines(key: String): List<List<String>> =
        state.get(key).orEmpty().split('\n').filter { it.isNotBlank() }.map { it.split('|') }

    fun parse(parts: List<String>): PolicyWipeMarks.Count? {
        if (parts.size < 4) return null
        val n = parts[0].toIntOrNull() ?: return null
        val u = parts[1].toIntOrNull() ?: return null
        val c = parts[3].toIntOrNull() ?: return null
        // A record written before the fifth field: "cannot tell" then meant the copy could not be opened.
        val unopened = if (parts.size > 4) parts[4] == "1" else parts[2] == "1"
        // A record written before the sixth field counted no unfinished move.
        val moves = if (parts.size > 5) parts[5].toIntOrNull() ?: return null else 0
        // A record written before the held fields kept no held copy and parked nothing.
        val held = if (parts.size > 6) parts[6].toIntOrNull() ?: return null else 0
        val parked = if (parts.size > 7) parts[7].toIntOrNull() ?: return null else 0
        return PolicyWipeMarks.Count(n, u, parts[2] == "1", c, unopened && parts[2] == "1", moves, held, parked)
    }
}
