package io.silencelen.andvari.desktop.trust

import io.silencelen.andvari.core.app.ActionResult
import io.silencelen.andvari.core.app.LoginInput
import io.silencelen.andvari.core.client.onboard.FakeInstance
import io.silencelen.andvari.core.crypto.createCryptoProvider
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import java.io.File
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNotSame
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * A server's rule that forbids a copy of the vault on devices arrives while an item's editor is open on this computer,
 * holding typing, a stored file the person removed, and (in the first test) a file the person added. The desktop keeps
 * the editor and what was typed across the removal of the copy; then:
 * - a file added there did not survive, and the editor says so right above its files, in plain ink;
 * - the removal's notice opens with the line that every change SAVED had synced, never "Nothing was lost", from its
 *   first drawing; the line of an editor that was let go is never drawn here, since the desktop keeps it;
 * - the stored file the person removed stays removed;
 * - the first Save is held once, its answer in plain ink right above Save in the files line's place, and nothing is
 *   sent; the second Save saves what was typed and the removal, without the files;
 * - a file picked again after the held Save, as its answer asks, is saved with the next Save: the item's one file.
 *
 * Over the shared code's REAL engine and test server ([EditorDropRig]); the editor is opened, typed into and its stored
 * file removed on the drawn window. Each test first proves that the removal ARRIVED under the same editor (the notice in
 * the snapshot, the copy gone, a new content, the typing still on show); only then does it read what is told.
 */
class PolicyWipeUnderEditorDrawnTest {
    private val crypto = createCryptoProvider()
    private val edit = UiText.ph(Placeholder.ITEM_EDIT_BUTTON).shown()
    private val username = UiText.ph(Placeholder.ITEM_USERNAME).shown()
    private val save = UiText.ph(Placeholder.ITEM_SAVE).shown()
    private val remove = UiText.ph(Placeholder.ATTACHMENT_REMOVE).shown()
    private val filesLabel = UiText.ph(Placeholder.ATTACHMENTS).shown()
    private val addFile = UiText.ph(Placeholder.ATTACHMENT_ADD).shown()
    private val typed = "typed-before-the-rule"

    private fun List<String>.fileRow(name: String): Boolean = any { it.startsWith("$name  ") }

    /** The run, its server, the window, and Bank's id, with Bank's editor open as staged. */
    private class Staged(val r: EditorDropRig.Run, val plane: EditorDropRig.Plane, val w: EditorDropRig.Window, val bank: String, val gate: CompletableDeferred<Unit>)

    /**
     * "Keep me signed in" on (this computer has no key store: the copy at rest in a file only this account reads), Bank
     * saved with one stored file, kept.txt; opened again, the server's answer to its rule held back; on the window Bank's
     * editor opened, a field typed, kept.txt removed, and [add] (when not null) added as a picked file.
     */
    private suspend fun staged(dir: File, add: File?, opened: suspend (Staged) -> Unit): Unit {
        val instance = FakeInstance(crypto)
        val plane = EditorDropRig.Plane(instance, crypto)
        val r = EditorDropRig.Run(dir, instance, plane, crypto)
        var window: EditorDropRig.Window? = null
        try {
            r.signUp()
            r.m.setKeepSignIn(true)
            r.m.answerNoKeyStore(true)
            r.lockAndUnlock()
            assertTrue(r.home.vaultFileOnDisk(), "staged: the copy is at rest")
            val c = assertNotNull(r.api.content)
            c.openAttachmentDraft(null)
            assertEquals(ActionResult.Ok, c.addAttachment("kept.txt", "a stored file".encodeToByteArray()))
            assertEquals(ActionResult.Ok, c.saveLogin(null, LoginInput("Bank", "alice-at-bank", "pw-bank", listOf("https://bank.example"), "", "", false), null))
            c.closeAttachmentDraft()
            assertEquals(ActionResult.Ok, c.syncQuietly())
            val bank = assertNotNull(c.state.items.singleOrNull { it.name == "Bank" }, "staged: Bank saved").itemId
            assertEquals(1, plane.item(bank).attachmentIds.size, "staged: the server holds Bank's one file")

            // Opened again: the server's answer to its rule comes late, so the vault opens under the rule it had.
            val gate = CompletableDeferred<Unit>()
            plane.policyGate = gate
            r.lockAndUnlock()
            assertNull(r.api.snapshot.policyWipe, "staged: nothing removed yet")

            val w = EditorDropRig.Window(1280, 1400) { TrustApp(r.m, null, "log") }.also { window = it }
            w.settle("staged: the vault lists Bank") { "Bank" in it }
            w.press("Bank")
            w.settle("staged: Bank open") { edit in it }
            w.press(edit)
            w.settle("staged: Bank's editor with its stored file") { save in it && it.fileRow("kept.txt") }
            w.type(username, typed)
            w.press(remove)
            w.settle("staged: the typing in the editor, the stored file removed") { typed in it && !it.fileRow("kept.txt") }
            if (add != null) {
                assertNull(addPicked(assertNotNull(r.api.content), add), "staged: the picked file is added")
                w.settle("staged: the added file in the editor") { it.fileRow(add.name) }
            }
            opened(Staged(r, plane, w, bank, gate))
        } finally {
            window?.close()
            r.api.close()
        }
    }

    /** The rule arrives and forbids the copy: the removal runs under the open editor. Proves it arrived under the same editor. */
    private fun Staged.ruleArrives() {
        val before = assertNotNull(r.api.content)
        plane.forbid = true
        gate.complete(Unit)
        r.m.onSnapshot(r.api.snapshot)
        assertNotNull(r.api.snapshot.policyWipe, "staged: the removal's notice")
        assertFalse(r.home.vaultFileOnDisk(), "staged: the copy went")
        assertNotSame(before, assertNotNull(r.api.content), "staged: the vault goes on in a new content")
        w.settle("staged: the same editor, with what was typed") { typed in it && save in it }
    }

    @Test
    fun filesAddedInAnOpenEditorThatARuleRemovedAreToldAndTheFirstSaveIsHeldOnceThenSavesWithoutThem() = runBlocking<Unit> {
        val dir = Files.createTempDirectory("andvari-editordrop-wipe").toFile()
        try {
            val add = File(dir, "added.txt").apply { writeText("an added file") }
            staged(dir, add) { s ->
                s.ruleArrives()
                val first = s.w.draw("wipe-under-editor-files")
                // The files line: once, right above the editor's files, in plain ink.
                val files = first.once(EditorDropRig.FILES_NOT_KEPT, "the line that the files added here were not kept")
                assertEquals(first.scheme.onSurface, files.color, "in plain ink, not ${files.color}")
                val typing = first.once(typed, "the typed field")
                val addPress = first.once(addFile, "the editor's Add")
                assertTrue(typing.top < files.top && files.top < addPress.top, "between the typed field and the files' Add: ${first.texts()}")
                // From the first drawing, the removal's notice opens with what was SAVED; never "Nothing was lost".
                assertTrue(first.texts().any { EditorDropRig.WIPE_SAVED_SYNCED_END in it }, "the notice's opening: every change saved had synced: ${first.texts()}")
                assertTrue(first.texts().none { EditorDropRig.WIPE_NOTHING_LOST_END in it }, "never \"Nothing was lost\" beside the editor's loss: ${first.texts()}")
                // The desktop kept the editor: the line of an editor let go is not drawn (the files line anchors the read).
                assertTrue(first.texts().none { EditorDropRig.EDITOR_NOT_KEPT in it }, "no line of an editor let go: ${first.texts()}")
                // The stored file the person removed stays removed, and the added one is not shown as kept.
                assertFalse(first.texts().fileRow("kept.txt"), "the removed file stays removed: ${first.texts()}")
                assertFalse(first.texts().fileRow("added.txt"), "the added file is not shown as kept: ${first.texts()}")

                // The first Save is held once: its answer right above Save, in plain ink, in the files line's place.
                val sent = s.plane.pushed.size
                s.w.press(save)
                s.r.m.onSnapshot(s.r.api.snapshot)
                val held = s.w.draw("wipe-under-editor-save-held")
                val answer = held.once(EditorDropRig.FILES_NOT_KEPT_SAVE_HELD, "Save's answer that the item is not saved yet")
                assertEquals(held.scheme.onSurface, answer.color, "in plain ink, not ${answer.color}")
                assertTrue(answer.top < held.once(save, "Save").top, "right above Save: ${held.texts()}")
                assertTrue(held.texts().none { it == EditorDropRig.FILES_NOT_KEPT }, "one line in one place: the files line is gone: ${held.texts()}")
                assertEquals(sent, s.plane.pushed.size, "nothing sent at the held Save")

                // The second Save saves what was typed and the removal, without the files; it is not held again.
                s.w.press(save)
                s.r.m.onSnapshot(s.r.api.snapshot)
                s.w.settle("the editor closed by its Save") { save !in it }
                assertEquals(sent + 1, s.plane.pushed.size, "the second Save sent Bank once")
                assertEquals(emptyList(), s.plane.item(s.bank).attachmentIds, "saved without the added file and without the removed one")
                assertEquals(typed, assertNotNull(s.r.api.content).itemDetail(s.bank)?.username, "saved with what was typed")
                assertTrue(s.w.shown().texts().none { it == EditorDropRig.FILES_NOT_KEPT_SAVE_HELD }, "not held again")
                assertEquals(emptyList(), s.r.faults)
            }
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun aFileAddedAgainAfterTheHeldSaveIsSavedWithTheNextSaveAsTheItemsOneFile() = runBlocking<Unit> {
        val dir = Files.createTempDirectory("andvari-editordrop-wipe-again").toFile()
        try {
            val add = File(dir, "added.txt").apply { writeText("an added file") }
            val again = File(dir, "again.txt").apply { writeText("a file picked again after the held save") }
            staged(dir, add) { s ->
                s.ruleArrives()
                // The first Save is held once: its answer stands and nothing is sent.
                val sent = s.plane.pushed.size
                s.w.press(save)
                s.r.m.onSnapshot(s.r.api.snapshot)
                s.w.settle("the first Save held") { EditorDropRig.FILES_NOT_KEPT_SAVE_HELD in it }
                s.w.draw("wipe-under-editor-held-then-picked-again").once(EditorDropRig.FILES_NOT_KEPT_SAVE_HELD, "Save's answer that the item is not saved yet")
                assertEquals(sent, s.plane.pushed.size, "nothing sent at the held Save")

                // A file picked again, as that answer asks, on show among the editor's files.
                assertNull(addPicked(assertNotNull(s.r.api.content), again), "the file picked again is added")
                s.w.settle("the file picked again in the editor's files") { it.fileRow(again.name) }

                // The next Save saves the item with that file as its one file, and the typing.
                s.w.press(save)
                s.r.m.onSnapshot(s.r.api.snapshot)
                s.w.settle("the editor closed by its Save") { save !in it }
                assertEquals(sent + 1, s.plane.pushed.size, "one push in all, counted from before the first Save")
                val ids = s.plane.item(s.bank).attachmentIds
                assertEquals(1, ids.size, "the server's Bank holds exactly one file: $ids")
                val c = assertNotNull(s.r.api.content)
                // Reading the file back asks first, as the app does before it shows a file: the master password typed into
                // that ask lets the read go on. Bounded, so a read that never ends fails here instead of stopping the run.
                val one = withTimeout(60_000) {
                    coroutineScope {
                        val reading = async(start = CoroutineStart.UNDISPATCHED) { c.readAttachment(s.bank, ids.single()) }
                        assertNotNull(s.r.api.snapshot.ask, "reading the file back asks first")
                        s.r.m.answerAsk(EditorDropRig.STRONG.toCharArray())
                        reading.await()
                    }
                }
                assertEquals(again.name, one.name, "the one file is the one picked again (${one.error})")
                assertEquals(again.readText(), one.bytes?.decodeToString(), "with the bytes picked (${one.error})")
                assertEquals(typed, c.itemDetail(s.bank)?.username, "saved with what was typed")
                assertTrue(s.w.shown().texts().none { it == EditorDropRig.FILES_NOT_KEPT_SAVE_HELD }, "no answer of a held Save stands")
                assertEquals(emptyList(), s.r.faults)
            }
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun aStoredFileRemovedInAnOpenEditorStaysRemovedAcrossARulesRemovalAndTheSaveGoesThroughAtOnce() = runBlocking<Unit> {
        val dir = Files.createTempDirectory("andvari-editordrop-wipe-removed").toFile()
        try {
            staged(dir, add = null) { s ->
                s.ruleArrives()
                val first = s.w.draw("wipe-under-editor-removed")
                // The editor's files are drawn (their label anchors the read); the removed one is not among them.
                first.once(filesLabel, "the editor's files")
                assertFalse(first.texts().fileRow("kept.txt"), "the removed file stays removed: ${first.texts()}")
                assertTrue(first.texts().none { it == EditorDropRig.FILES_NOT_KEPT }, "nothing added, so no files line: ${first.texts()}")

                val sent = s.plane.pushed.size
                s.w.press(save)
                s.r.m.onSnapshot(s.r.api.snapshot)
                s.w.settle("the editor closed by its Save") { save !in it }
                assertEquals(sent + 1, s.plane.pushed.size, "the Save sent Bank at once")
                assertEquals(emptyList(), s.plane.item(s.bank).attachmentIds, "saved with the removal")
                assertEquals(typed, assertNotNull(s.r.api.content).itemDetail(s.bank)?.username, "saved with what was typed")
                assertEquals(emptyList(), s.r.faults)
            }
        } finally {
            dir.deleteRecursively()
        }
    }
}
