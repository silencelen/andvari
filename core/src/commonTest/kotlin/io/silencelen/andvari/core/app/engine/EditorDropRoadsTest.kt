package io.silencelen.andvari.core.app.engine

import io.silencelen.andvari.core.app.ActionResult
import io.silencelen.andvari.core.app.CopyKey
import io.silencelen.andvari.core.app.EntryScreen
import io.silencelen.andvari.core.app.SecretField
import io.silencelen.andvari.core.app.content.CloseRoad
import io.silencelen.andvari.core.app.content.ContentController
import io.silencelen.andvari.core.app.content.EditorEnd
import io.silencelen.andvari.core.app.content.LockCutKind
import io.silencelen.andvari.core.app.content.PendingEditor
import io.silencelen.andvari.core.app.content.UnsavedAtLock
import io.silencelen.andvari.core.client.session.PolicyWipeMarks
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.int
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Each road on which an app drops an editor holding work not saved yet is told after ([EditorDropRig]): an editor the app
 * let go after a policy's removal of the copy (one more line of that removal's notice) or after a followed move (the
 * content's notice at the new address), a move left unfinished, an item gone, a link from another app, and Forget this
 * server (the first screen, from memory only). The at-rest forms only after a process start.
 */
class EditorDropRoadsTest {
    private val line3Bank = "A link from another app opened while you were editing “Bank”, so the changes you hadn't saved weren't kept."
    private val line3New = "A link from another app opened while you were adding an item, so it wasn't saved."
    private val line3RestOne = "Before andvari was last closed, a link from another app opened while you were editing an item, so the changes you hadn't saved weren't kept. This device no longer knows which item it was."
    private val line3Rest = "Before andvari was last closed, links from other apps opened while you were editing {0} items, so the changes you hadn't saved weren't kept. This device no longer knows which items they were."
    private val line4 = "You chose Forget this server while you were editing an item, so the changes you hadn't saved weren't kept."
    private val line5 = "The item you were editing isn't available here anymore, so the changes you hadn't saved weren't kept."
    private val line5RestOne = "Before andvari was last closed, an item you were editing stopped being available here, so the changes you hadn't saved weren't kept. This device no longer knows which item it was."
    private val line5Rest = "Before andvari was last closed, {0} items you were editing stopped being available here, so the changes you hadn't saved weren't kept. This device no longer knows which items they were."
    private val line6 = "You were editing an item, and the changes you hadn't saved weren't kept."
    private val line6RestOne = "Before andvari was last closed, you were editing an item, and the changes you hadn't saved weren't kept. This device no longer knows which item it was."
    private val line6Rest = "Before andvari was last closed, the changes you hadn't saved in {0} items you were editing weren't kept. This device no longer knows which items they were."
    private val line7Bank = "andvari switched to your server's new address while you were editing “Bank”, so the changes you hadn't saved weren't kept."
    private val line7New = "andvari switched to your server's new address while you were adding an item, so it wasn't saved."
    private val line7RestOne = "Before andvari was last closed, it switched to your server's new address while you were editing an item, so the changes you hadn't saved weren't kept. This device no longer knows which item it was."
    private val line7Rest = "Before andvari was last closed, it switched to your server's new address while you were editing {0} items, so the changes you hadn't saved weren't kept. This device no longer knows which items they were."

    @Test
    fun theWordsAreByteForByte() {
        assertEquals(line3Bank.replace("Bank", "{0}"), CopyKey.LINK_OPENED_EDIT.english)
        assertEquals(line3New, CopyKey.LINK_OPENED_NEW_ITEM.english)
        assertEquals(line3RestOne, CopyKey.LINK_OPENED_EDIT_AT_REST_ONE.english)
        assertEquals(line3Rest, CopyKey.LINK_OPENED_EDIT_AT_REST.english)
        assertEquals(line4, CopyKey.FORGOT_SERVER_EDITOR_NOT_KEPT.english)
        assertEquals(line5, CopyKey.ITEM_GONE_EDITOR_NOT_KEPT.english)
        assertEquals(line5RestOne, CopyKey.ITEM_GONE_EDITOR_AT_REST_ONE.english)
        assertEquals(line5Rest, CopyKey.ITEM_GONE_EDITOR_AT_REST.english)
        assertEquals(line6, CopyKey.EDITOR_NOT_KEPT.english)
        assertEquals(line7Bank.replace("Bank", "{0}"), CopyKey.SERVER_MOVED_EDIT.english)
        assertEquals(line7New, CopyKey.SERVER_MOVED_NEW_ITEM.english)
        assertEquals(line7RestOne, CopyKey.SERVER_MOVED_EDIT_AT_REST_ONE.english)
        assertEquals(line7Rest, CopyKey.SERVER_MOVED_EDIT_AT_REST.english)
    }

    // ---- WIPE: line 6 in the removal's own notice

    @Test
    fun aRemovalWhoseEditorTheAppLetGo_saysLine6AfterItsOpening_once_andAfterARestart_withBothOldDecoders() = EditorDropRig.bounded {
        val w = EditorDropRig()
        w.open()
        w.editingBank(addFile = false, removeFile = false)
        w.wipe()
        // The iPhone drops the editor and tells core.
        w.app.editorLetGoAfterClose()
        val n = assertNotNull(w.app.snapshot.policyWipe, "the notice")
        assertEquals(listOf(CopyKey.POLICY_COPY_REMOVED_SAVED_SYNCED, CopyKey.EDITOR_NOT_KEPT), n.lines.map { it.key }, "line 6 right after the opening")
        assertTrue(n.editorDropped)
        w.app.editorLetGoAfterClose()
        assertEquals(2, assertNotNull(w.app.snapshot.policyWipe).lines.size, "said once")
        assertFalse(w.content.state.notice.orEmpty().contains(line6), "never said again by the content")
        val s = assertNotNull(w.app.keeper.session)
        assertNull(w.app.stores.pendingEditor(s.origin, s.userId), "the note went")
        w.restart()
        val after = assertNotNull(w.app.snapshot.policyWipe, "the notice stands after the restart")
        assertEquals(listOf(CopyKey.POLICY_COPY_REMOVED_SAVED_SYNCED, CopyKey.EDITOR_NOT_KEPT), after.lines.map { it.key }, "line 6 after the restart")
        val text = assertNotNull(w.app.engine.state.get(PolicyWipeMarks.NOTICES_KEY), "the notice at rest")
        assertTrue(text.endsWith("|1|1"), "the ninth and tenth fields: $text")
        val now = PolicyWipeMarks(w.app.engine.state).notices().single().count
        fun fields(c: PolicyWipeMarks.Count) = listOf(c.notSent, c.unsure, c.cannotTell, c.captures, c.unopened, c.moves, c.held, c.parked)
        val eight = assertNotNull(OldCounts.parse(text, nine = false), "the decoder before the editor's fields reads it: $text")
        val nine = assertNotNull(OldCounts.parse(text, nine = true), "the decoder with the ninth field reads it: $text")
        assertEquals(fields(now), fields(eight))
        assertEquals(fields(now), fields(nine))
        assertFalse(eight.editorWent)
        assertTrue(nine.editorWent, "the ninth field still says the editor's work went")
        assertFalse(nine.editorDropped, "the decoder with nine fields ignores the tenth")
        w.app.dismissPolicyWipe(after)
        assertNull(w.app.snapshot.policyWipe, "dismissed as before")
    }

    @Test
    fun noUnsavedMarkAndNoAddedFile_theLetGoSaysNothing() = EditorDropRig.bounded {
        val w = EditorDropRig()
        w.open()
        w.editingBank(addFile = false, removeFile = true, typed = false)
        w.wipe()
        w.app.editorLetGoAfterClose()
        val n = assertNotNull(w.app.snapshot.policyWipe)
        assertEquals(listOf(CopyKey.POLICY_COPY_REMOVED_NOTHING_LOST), n.lines.map { it.key })
        assertFalse(n.editorDropped)
    }

    @Test
    fun anEditorTheAppKept_theLetGoSaysNothing() = EditorDropRig.bounded {
        val w = EditorDropRig()
        w.open()
        val e = w.editingBank(addFile = false, removeFile = false)
        w.wipe()
        w.reopened(e)
        w.app.editorLetGoAfterClose()
        assertEquals(listOf(CopyKey.POLICY_COPY_REMOVED_SAVED_SYNCED), assertNotNull(w.app.snapshot.policyWipe).lines.map { it.key })
    }

    @Test
    fun aLiftedRemoval_hasNoNotice_soTheContentSaysLine6() = EditorDropRig.bounded {
        val w = EditorDropRig()
        w.open()
        w.editingBank(addFile = false, removeFile = false)
        w.lift()
        w.app.editorLetGoAfterClose()
        assertNull(w.app.snapshot.policyWipe)
        assertEquals(line6, w.content.state.notice, "in the process that noted it: line 6 itself, never the at-rest form")
        assertEquals(listOf(CloseRoad.WIPE to false), w.content.state.editorEnds.map { it.road to it.atRest })
    }

    // ---- WIPE at rest: where no removal notice stands, the end is its own road in `ends`

    @Test
    fun aLiftedRemovalsLetGoWithTyping_writesTheWipeRoadAtRest_andNoEditorsMark() = EditorDropRig.bounded {
        val w = EditorDropRig()
        w.open()
        w.editingBank(addFile = false, removeFile = false)
        w.lift()
        w.app.editorLetGoAfterClose()
        val text = w.unsavedAtRest(w.home)
        assertTrue(text.endsWith(",\"ends\":[[\"WIPE\",1]]}"), "the wipe's own road and its count, as the last key: $text")
        assertFalse("editorOpen" in text, "the editor's mark went in the same write as the end: $text")
    }

    @Test
    fun aLiftedRemovalsLetGoWithAddedFilesOnly_writesTheWipeRoadAtRestToo() = EditorDropRig.bounded {
        val w = EditorDropRig()
        w.open()
        w.editingBank(addFile = true, removeFile = false, typed = false)
        w.lift()
        w.app.editorLetGoAfterClose()
        assertEquals(listOf(CloseRoad.WIPE to false), w.content.state.editorEnds.map { it.road to it.atRest }, "files added count as work")
        val text = w.unsavedAtRest(w.home)
        assertTrue(text.endsWith(",\"ends\":[[\"WIPE\",1]]}"), "files added are work not kept: $text")
        assertFalse("editorOpen" in text, text)
    }

    @Test
    fun aLiftedRemovalsLetGoWithNoWork_leavesNothingAtRest_andARestartSaysNothing() = EditorDropRig.bounded {
        val w = EditorDropRig()
        w.open()
        w.editingBank(addFile = false, removeFile = true, typed = false)
        w.lift()
        w.app.editorLetGoAfterClose()
        assertTrue(w.content.state.editorEnds.isEmpty(), "nothing said: ${w.content.state.editorEnds.map { it.road }}")
        val text = w.unsavedAtRest(w.home)
        assertFalse("WIPE" in text, "no end at rest: $text")
        assertFalse("editorOpen" in text, "no editor's mark either: $text")
        w.restart()
        w.unlockAgain()
        val said = w.content.state.notice.orEmpty()
        for (line in listOf(line6, line6RestOne, CopyKey.EDITOR_LOST_AT_REST.english)) assertFalse(said.contains(line), "nothing said after a restart: $said")
    }

    @Test
    fun aRestartBetweenTheLetGoAndLine6sFirstDraw_saysTheAtRestLineOnce_neverTheEditorLostLine() = EditorDropRig.bounded {
        val w = EditorDropRig()
        w.open()
        w.editingBank(addFile = false, removeFile = false)
        w.lift()
        w.app.editorLetGoAfterClose()
        // The process ends before line 6 is drawn: nothing was reported shown.
        w.restart()
        w.unlockAgain()
        assertEquals(line6RestOne, w.content.state.notice, "the next start says line 6's own form at rest, not the lost-editor line")
        assertEquals(listOf(CloseRoad.WIPE to true), w.content.state.editorEnds.map { it.road to it.atRest })
        w.content.noticeShown(assertNotNull(w.content.state.noticeToken))
        assertFalse("WIPE" in w.unsavedAtRest(w.home), "shown: the end goes at rest too: ${w.unsavedAtRest(w.home)}")
        w.app.lock()
        w.unlockAgain()
        assertNull(w.content.state.notice, "said once")
        w.restart()
        w.unlockAgain()
        assertNull(w.content.state.notice, "never again after another restart")
    }

    @Test
    fun aLiftedRemovalsLine6ReportedShown_leavesNoWipeEndAtRest_andARestartSaysNothing() = EditorDropRig.bounded {
        val w = EditorDropRig()
        w.open()
        w.editingBank(addFile = false, removeFile = false)
        w.lift()
        w.app.editorLetGoAfterClose()
        assertEquals(line6, w.content.state.notice)
        w.content.noticeShown(assertNotNull(w.content.state.noticeToken))
        val text = w.unsavedAtRest(w.home)
        assertFalse("WIPE" in text, "shown: the end goes at rest too: $text")
        assertFalse("editorOpen" in text, text)
        w.restart()
        w.unlockAgain()
        assertNull(w.content.state.notice, "nothing said again after a restart")
    }

    @Test
    fun line6sAtRestWords_areByteForByte_countedAsTheFamilysOtherPlurals() {
        // Looked up by name, so this file reads on a tree without the keys and says why it fails there.
        fun key(name: String) = assertNotNull(CopyKey.entries.firstOrNull { it.name == name }, "the key $name")
        assertEquals(line6RestOne, key("EDITOR_NOT_KEPT_AT_REST_ONE").english)
        assertEquals(line6Rest, key("EDITOR_NOT_KEPT_AT_REST").english)
        assertEquals(line6, EditorEnd(CloseRoad.WIPE, null).line, "in the process that noted it: line 6 itself")
        assertEquals(line6RestOne, EditorEnd(CloseRoad.WIPE, null, 1, atRest = true).line)
        assertEquals(line6Rest.replace("{0}", "2"), EditorEnd(CloseRoad.WIPE, null, 2, atRest = true).line)
        // The family's other plurals, by the same count.
        assertEquals(line5Rest.replace("{0}", "2"), EditorEnd(CloseRoad.ITEM_GONE, null, 2, atRest = true).line)
        assertEquals(line7Rest.replace("{0}", "2"), EditorEnd(CloseRoad.MOVE, null, 2, atRest = true).line)
    }

    @Test
    fun aRecordWithAWipeEntry_readsWithTheEndsDecoder_andWithTheDecoderBeforeEnds() = EditorDropRig.bounded {
        val w = EditorDropRig()
        w.open()
        w.editingBank(addFile = false, removeFile = false)
        w.lift()
        w.app.editorLetGoAfterClose()
        val written = w.unsavedAtRest(w.home)
        val mixed = "{\"saves\":2,\"importKept\":1,\"importLost\":3,\"cuts\":[[\"EDIT\",0,1]],\"unshown\":4,\"editorOpen\":1,\"ends\":[[\"WIPE\",1],[\"SERVER_END\",2]]}"
        for (text in listOf(written, mixed)) {
            val now = assertNotNull(UnsavedAtLock.decode(text.encodeToByteArray()), "this build reads it: $text")
            assertEquals(1, now.ends.toMap()[CloseRoad.WIPE], "the wipe's road: $text")
            val fields = listOf(now.saves, now.importKept, now.importLost, now.cuts.map { (k, d, t) -> Triple(k.name, d, t) }, now.unshown, now.editorOpen)
            val (endsFields, endsRoads) = assertNotNull(OldUnsaved.withEndsBeforeTheWipe(text), "the decoder that brought `ends` reads it: $text")
            assertEquals(fields, endsFields, text)
            assertEquals(now.ends.filter { it.first == CloseRoad.SERVER_END }.map { it.first.name to it.second }, endsRoads, "the wipe's entry skipped, the rest kept: $text")
            assertEquals(fields, assertNotNull(OldUnsaved.beforeEnds(text), "the decoder before `ends` reads it: $text"), text)
        }
        assertEquals(listOf("SERVER_END" to 2), OldUnsaved.withEndsBeforeTheWipe(mixed)?.second)
    }

    @Test
    fun aNoteOfferedToAnEarlierContentIsNeverSaidLate() = EditorDropRig.bounded {
        val w = EditorDropRig()
        w.open()
        w.editingBank(addFile = false, removeFile = false)
        w.wipe()
        w.app.lock()
        w.unlockAgain()
        w.app.editorLetGoAfterClose()
        assertEquals(listOf(CopyKey.POLICY_COPY_REMOVED_SAVED_SYNCED), assertNotNull(w.app.snapshot.policyWipe).lines.map { it.key })
    }

    // ---- MOVE: line 7 at the new address

    @Test
    fun aFollowedMoveWhoseEditorTheAppLetGo_saysLine7AtTheNewAddress_thenTheAtRestFormAfterARestartThere() = EditorDropRig.bounded {
        val w = EditorDropRig()
        w.open()
        w.editingBank(addFile = false, removeFile = false)
        w.move()
        w.app.editorLetGoAfterClose()
        assertEquals(w.moved, assertNotNull(w.app.vault).origin, "the bed: at the new address")
        assertEquals(line7Bank, w.content.state.notice, "named, in the process that noted it")
        assertTrue("[\"MOVE\",1]" in w.unsavedAtRest(w.moved), "at rest in the new address's record: ${w.unsavedAtRest(w.moved)}")
        assertFalse("MOVE" in w.unsavedAtRest(w.home), "nothing at the old address: ${w.unsavedAtRest(w.home)}")
        w.restart()
        w.unlockAgain()
        assertEquals(line7RestOne, w.content.state.notice, "the at-rest form, only after a process start")
        w.content.noticeShown(assertNotNull(w.content.state.noticeToken))
        w.app.lock()
        w.unlockAgain()
        assertNull(w.content.state.notice, "said once")
    }

    @Test
    fun aFollowedMoveOfANewItemsEditor_saysTheNewItemLine() = EditorDropRig.bounded {
        val w = EditorDropRig()
        w.open()
        w.content.openAttachmentDraft(null)
        w.content.editorUnsaved(true)
        w.move()
        w.app.editorLetGoAfterClose()
        assertEquals(line7New, w.content.state.notice)
    }

    // ---- ITEM_GONE: line 5

    @Test
    fun anItemGoneUnderAnEditorHoldingWork_saysLine5AtOnce_nameless_toldOnlyOnItsReport() = EditorDropRig.bounded {
        val w = EditorDropRig()
        w.open()
        val e = w.editingBank(addFile = false, removeFile = false)
        e.content.editorItemGone()
        assertEquals(line5, e.content.state.notice)
        assertEquals(listOf(null), e.content.state.editorEnds.map { it.name }, "nameless")
        e.content.editorItemGone()
        assertEquals(line5, e.content.state.notice, "said once")
        // Not reported shown: the next opening says it again, in the same process by its words.
        w.app.lock()
        w.unlockAgain()
        assertEquals(line5, w.content.state.notice)
        w.content.noticeShown(assertNotNull(w.content.state.noticeToken))
        w.app.lock()
        w.unlockAgain()
        assertNull(w.content.state.notice, "told once reported")
    }

    @Test
    fun anItemGone_atRestAfterARestart() = EditorDropRig.bounded {
        val w = EditorDropRig()
        w.open()
        val e = w.editingBank(addFile = false, removeFile = false)
        e.content.editorItemGone()
        w.restart()
        w.unlockAgain()
        assertEquals(line5RestOne, w.content.state.notice)
    }

    @Test
    fun anItemGoneWithNoUnsavedMark_saysNothing() = EditorDropRig.bounded {
        val w = EditorDropRig()
        w.open()
        val e = w.editingBank(addFile = false, removeFile = false, typed = false)
        val token = e.content.state.noticeToken
        e.content.editorItemGone()
        assertEquals(token, e.content.state.noticeToken, "nothing said")
        assertTrue(e.content.state.editorEnds.isEmpty())
        assertFalse(w.app.stores.holdsEditorEnd(w.home, assertNotNull(w.app.keeper.session).userId, CloseRoad.ITEM_GONE))
    }

    // ---- LINK: line 3

    @Test
    fun aLinkOverAnEditorHoldingWork_saysLine3Named_andForANewItemTheNewItemLine() = EditorDropRig.bounded {
        val w = EditorDropRig()
        w.open()
        val e = w.editingBank(addFile = false, removeFile = false)
        e.content.editorLinkOpened()
        assertEquals(line3Bank, e.content.state.notice)
        e.content.noticeShown(assertNotNull(e.content.state.noticeToken))
        e.content.closeAttachmentDraft()
        e.content.openAttachmentDraft(null)
        e.content.editorUnsaved(true)
        e.content.editorLinkOpened()
        assertEquals(line3New, e.content.state.notice)
    }

    @Test
    fun aLink_atRestAfterARestart_andNothingWithNoUnsavedMark() = EditorDropRig.bounded {
        val w = EditorDropRig()
        w.open()
        val e = w.editingBank(addFile = false, removeFile = false)
        e.content.editorLinkOpened()
        w.restart()
        w.unlockAgain()
        assertEquals(line3RestOne, w.content.state.notice)
        w.content.noticeShown(assertNotNull(w.content.state.noticeToken))
        val token = w.content.state.noticeToken
        w.content.openAttachmentDraft(null)
        w.content.editorLinkOpened()
        assertEquals(token, w.content.state.noticeToken, "no mark, nothing said")
        assertFalse(w.app.stores.holdsEditorEnd(assertNotNull(w.app.vault).origin, assertNotNull(w.app.keeper.session).userId, CloseRoad.LINK), "nothing noted")
    }

    // ---- Forget this server: line 4 on the first screen

    @Test
    fun theForgetsFirstScreenSaysLine4_asItsOwnField_untilDismissed() = EditorDropRig.bounded {
        val w = EditorDropRig()
        w.open()
        w.editingBank(addFile = false, removeFile = false)
        w.forget()
        val first = assertIs<EntryScreen.FirstRun>(w.app.snapshot.entry)
        assertNull(first.notice, "no other notice is replaced")
        assertEquals(line4, first.editorNotKeptAtForget)
        w.app.entry.dismissNotice(first)
        assertNull(assertIs<EntryScreen.FirstRun>(w.app.snapshot.entry).editorNotKeptAtForget, "dismissed")
    }

    @Test
    fun theForgetWithNoUnsavedMark_saysNothing() = EditorDropRig.bounded {
        val w = EditorDropRig()
        w.open()
        w.editingBank(addFile = false, removeFile = false, typed = false)
        w.forget()
        assertNull(assertIs<EntryScreen.FirstRun>(w.app.snapshot.entry).editorNotKeptAtForget)
    }

    @Test
    fun withNoDraft_theContentsCallsSayNothing() = EditorDropRig.bounded {
        val w = EditorDropRig()
        w.open()
        val token = w.content.state.noticeToken
        w.content.editorItemGone()
        w.content.editorLinkOpened()
        assertEquals(token, w.content.state.noticeToken, "nothing said")
        assertEquals(ActionResult.Ok, w.content.refresh(), "the content still works")
    }

    @Test
    fun carriedRecordsNoContentTook_areWipedWhenTheAppLetsTheEditorGo_orTheNoteGoesStale() {
        fun carrying(): Pair<PendingEditor, List<ByteArray>> {
            val digest = byteArrayOf(7, 7, 7)
            val key = byteArrayOf(9, 9, 9)
            val open = ContentController.KeptOpen("item", 3, mapOf(SecretField.PASSWORD to digest))
            return PendingEditor(CloseRoad.MOVE, "item", true, 0, emptyList(), ContentController.KeptOpensCarried(key, mapOf("open" to open))) to listOf(digest, key)
        }
        fun List<ByteArray>.wiped() = all { b -> b.all { it == 0.toByte() } }
        val h = UnsavedAtLock()
        val (first, firstBytes) = carrying()
        h.editorPending(first)
        assertFalse(firstBytes.wiped(), "the bed: the note held carries its records")
        assertTrue(h.letGoPending() === first, "the bed: the app let the editor go")
        assertTrue(firstBytes.wiped(), "a note the app let go before any content took its records wipes them")
        val (second, secondBytes) = carrying()
        h.editorPending(second)
        assertTrue(h.offerPending() === second, "the bed: offered to the content that opened")
        assertFalse(secondBytes.wiped(), "the bed: offered, its records still held")
        assertNull(h.offerPending(), "the bed: offered once, so stale at the next content")
        assertTrue(secondBytes.wiped(), "a note gone stale wipes any records it still carried")
        val (third, thirdBytes) = carrying()
        h.editorPending(third)
        val taken = assertNotNull(assertNotNull(h.offerPending(), "the bed: offered").takeKept(), "the bed: the content took the records")
        assertTrue(h.letGoPending() === third, "the bed: let go after the content took the records")
        assertFalse(thirdBytes.wiped(), "records a content took are that content's to wipe, not the let-go's")
        taken.wipe()
        assertTrue(thirdBytes.wiped())
    }
}

/**
 * PolicyWipeMarks' parse of a notice's count as it stood before the editor's fields ([nine] false, eight fields) and with
 * the ninth only ([nine] true), copied from those builds (only named apart), reading the text kept at rest.
 */
private object OldCounts {
    fun parse(text: String, nine: Boolean): PolicyWipeMarks.Count? {
        val parts = text.split('\n').single { it.isNotBlank() }.split('|').drop(2)
        if (parts.size < 4) return null
        val n = parts[0].toIntOrNull() ?: return null
        val u = parts[1].toIntOrNull() ?: return null
        val c = parts[3].toIntOrNull() ?: return null
        val unopened = if (parts.size > 4) parts[4] == "1" else parts[2] == "1"
        val moves = if (parts.size > 5) parts[5].toIntOrNull() ?: return null else 0
        val held = if (parts.size > 6) parts[6].toIntOrNull() ?: return null else 0
        val parked = if (parts.size > 7) parts[7].toIntOrNull() ?: return null else 0
        if (!nine) return PolicyWipeMarks.Count(n, u, parts[2] == "1", c, unopened && parts[2] == "1", moves, held, parked)
        val editorWent = parts.size > 8 && parts[8] == "1"
        return PolicyWipeMarks.Count(n, u, parts[2] == "1", c, unopened && parts[2] == "1", moves, held, parked, editorWent)
    }
}

/**
 * The record at rest of notes of work not kept, as earlier builds read it, copied here as they were: [beforeEnds] knows
 * no `ends` key; [withEndsBeforeTheWipe] is the decoder that brought `ends`, when an end's road could only be the
 * server's end (a lock is never an end). Fields as a list, cut kinds by name.
 */
private object OldUnsaved {
    private fun count(e: JsonElement?): Int = (e as JsonPrimitive).also { require(!it.isString) }.int.also { require(it >= 0) }

    fun beforeEnds(text: String): List<Any>? = runCatching {
        val o = Json.parseToJsonElement(text) as JsonObject
        val cuts = (o["cuts"] as JsonArray).map { e ->
            val a = e as JsonArray
            require(a.size == 3)
            val kind = (a[0] as JsonPrimitive).also { require(it.isString) }.content
            Triple(LockCutKind.entries.first { it.name == kind }.name, count(a[1]), count(a[2]))
        }
        val unshown = if (o.containsKey("unshown")) count(o["unshown"]) else 0
        val editorOpen = if (o.containsKey("editorOpen")) count(o["editorOpen"]) else 0
        listOf(count(o["saves"]), count(o["importKept"]), count(o["importLost"]), cuts, unshown, editorOpen)
    }.getOrNull()

    /** The roads that decoder knew besides a lock. */
    private val roadsThen = setOf("SERVER_END")

    fun withEndsBeforeTheWipe(text: String): Pair<List<Any>, List<Pair<String, Int>>>? {
        val fields = beforeEnds(text) ?: return null
        val o = runCatching { Json.parseToJsonElement(text) as JsonObject }.getOrNull() ?: return null
        val list = o["ends"] as? JsonArray ?: return fields to emptyList()
        val known = LinkedHashMap<String, Int>()
        for (entry in list) {
            val a = entry as? JsonArray ?: continue
            if (a.size != 2) continue
            val name = (a[0] as? JsonPrimitive)?.takeIf { it.isString }?.content ?: continue
            val road = name.takeIf { it in roadsThen } ?: continue
            val n = (a[1] as? JsonPrimitive)?.takeIf { !it.isString }?.let { runCatching { it.int }.getOrNull() } ?: continue
            if (n < 1) continue
            known[road] = (known[road] ?: 0).let { if (it > Int.MAX_VALUE - n) Int.MAX_VALUE else it + n }
        }
        return fields to known.map { it.key to it.value }
    }
}
