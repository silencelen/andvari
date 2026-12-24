package io.silencelen.andvari.desktop.trust

import io.silencelen.andvari.core.app.ActionResult
import io.silencelen.andvari.core.app.CopyKey
import io.silencelen.andvari.core.app.LoginInput
import io.silencelen.andvari.core.client.onboard.FakeInstance
import io.silencelen.andvari.core.crypto.createCryptoProvider
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.runBlocking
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
 * The server answers that this build is too old while an item's editor is open on this computer, holding typing, a
 * stored file the person removed, and (in the first tests) a file the person added. The vault is composed again, to be
 * read only, under the same editor. While that stands:
 * - a file added there did not survive, and the editor says so right above its files, in plain ink;
 * - with nothing added, nothing of the kind is said;
 * - the stored file the person removed stays removed, the typing stays on show, Save is drawn and takes no press, and
 *   nothing is sent;
 * - no line that the editor's changes weren't kept is drawn: the typing stays.
 * When a server's rule removed this computer's copy under the editor first, and its first Save was held with its own
 * line, a file added again after that, and then the stop: the stop counts that file, and the files are not kept again;
 * the held line still stands once, right above Save, and the line above the files is not drawn beside it.
 * The stop's end with the editor kept, and the held first Save after it, are the shared code's own tests: on this
 * computer, while the vault is read only, the Links card's answers poll is the only call that reaches a route where the
 * server checks this build's version, on its own timer.
 *
 * Over the shared code's REAL engine and test server ([EditorDropRig]), with the copy kept on this computer, and with
 * the copy in memory only (where the read-only vault is composed over an empty cache); the editor is opened, typed into
 * and its stored file removed on the drawn window. Each test first proves the stop ARRIVED (the server's answer in the
 * snapshot, a new content); then that the same editor was kept, with what was typed; only then does it read what is
 * told.
 */
class EditorKeptAcrossTheUpdateStopDrawnTest {
    private val crypto = createCryptoProvider()
    private val edit = UiText.ph(Placeholder.ITEM_EDIT_BUTTON).shown()
    private val username = UiText.ph(Placeholder.ITEM_USERNAME).shown()
    private val save = UiText.ph(Placeholder.ITEM_SAVE).shown()
    private val remove = UiText.ph(Placeholder.ATTACHMENT_REMOVE).shown()
    private val addFile = UiText.ph(Placeholder.ATTACHMENT_ADD).shown()
    private val typed = "typed-before-the-stop"

    /**
     * The lines that an editor's changes weren't kept: the plain one, its form at rest, and the one the desktop draws
     * over a copy the server ended (drawn on this computer's window there, so this reading can see such a line).
     */
    private val lost = listOf(
        EditorDropRig.EDITOR_NOT_KEPT,
        UiText.of(CopyKey.EDITOR_NOT_KEPT_AT_REST_ONE).shown(),
        EditorDropRig.signedOutEdit("Bank"),
    )

    private fun List<String>.fileRow(name: String): Boolean = any { it.startsWith("$name  ") }

    /** The run, its server and the stand-in that answers in its place, the window, and Bank's id, Bank's editor open as staged. */
    private class Staged(val r: EditorDropRig.Run, val plane: EditorDropRig.Plane, val wire: EditorDropRig.TooOld, val w: EditorDropRig.Window, val bank: String)

    /**
     * [atRest]: "Keep me signed in" on (this computer has no key store: the copy at rest in a file only this account
     * reads); else off, the copy in memory only. Bank saved with one stored file, kept.txt; on a window [width] pixels
     * wide Bank's editor opened, a field typed, kept.txt removed, and [add] (when not null) added as a picked file.
     * Staged, before the stop: the typing and the added file drawn, kept.txt not, and Save drawn once, taking a press.
     */
    private suspend fun staged(dir: File, width: Int, add: File?, atRest: Boolean, opened: suspend (Staged) -> Unit) {
        val instance = FakeInstance(crypto)
        val plane = EditorDropRig.Plane(instance, crypto)
        val wire = EditorDropRig.TooOld(plane)
        val r = EditorDropRig.Run(dir, instance, wire, crypto)
        var window: EditorDropRig.Window? = null
        try {
            r.signUp()
            if (atRest) {
                r.m.setKeepSignIn(true)
                r.m.answerNoKeyStore(true)
            }
            r.lockAndUnlock()
            assertEquals(atRest, r.home.vaultFileOnDisk(), "staged: the copy is ${if (atRest) "at rest" else "in memory only"}")
            val c = assertNotNull(r.api.content)
            c.openAttachmentDraft(null)
            assertEquals(ActionResult.Ok, c.addAttachment("kept.txt", "a stored file".encodeToByteArray()))
            assertEquals(ActionResult.Ok, c.saveLogin(null, LoginInput("Bank", "alice-at-bank", "pw-bank", listOf("https://bank.example"), "", "", false), null))
            c.closeAttachmentDraft()
            assertEquals(ActionResult.Ok, c.syncQuietly())
            val bank = assertNotNull(c.state.items.singleOrNull { it.name == "Bank" }, "staged: Bank saved").itemId
            assertEquals(1, plane.item(bank).attachmentIds.size, "staged: the server holds Bank's one file")
            r.m.onSnapshot(r.api.snapshot)

            val w = EditorDropRig.Window(width, HEIGHT) { TrustApp(r.m, null, "log") }.also { window = it }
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
            val before = w.shown().texts()
            assertTrue(typed in before && !before.fileRow("kept.txt") && (add == null || before.fileRow(add.name)), "staged: before the stop, the typing and the added file drawn, kept.txt not: $before")
            val s = Staged(r, plane, wire, w, bank)
            s.saveOnce(pressable = true, "staged: before the stop")
            opened(s)
        } finally {
            window?.close()
            r.api.close()
        }
    }

    /** Save drawn once, and taking a press now or not, as [pressable] says. */
    private fun Staged.saveOnce(pressable: Boolean, what: String) {
        assertEquals(1, w.shown().texts().count { it == save }, "$what: Save drawn once: ${w.shown().texts()}")
        assertEquals(pressable, w.pressable(save), "$what: Save ${if (pressable) "takes" else "takes no"} press")
    }

    /** No line that the editor's changes weren't kept is drawn, and the shared code told no editor's end. */
    private fun Staged.noLoss(texts: List<String>, what: String) {
        assertTrue(texts.none { t -> lost.any { it in t } }, "$what: no line that the editor's changes weren't kept: $texts")
        assertEquals(emptyList(), assertNotNull(r.api.content).state.editorEnds.map { it.line }, "$what: no editor's end told")
    }

    /**
     * The server says this build is too old: the vault composed again. Proves it arrived (staged); then checks that the
     * same editor was kept under the stop, with what was typed.
     */
    private suspend fun Staged.stopArrives() {
        val before = assertNotNull(r.api.content)
        wire.tooOld = true
        before.syncQuietly()
        r.m.onSnapshot(r.api.snapshot)
        assertTrue(r.api.snapshot.instance?.updateRequired == true, "staged: the server said this build is too old")
        assertNotSame(before, assertNotNull(r.api.content), "staged: the vault composed again under the stop, in a new content")
        w.settle("the same editor kept under the stop, with what was typed") { typed in it && save in it }
    }

    private fun filesAndTyping(width: Int, name: String, atRest: Boolean) = runBlocking<Unit> {
        val dir = Files.createTempDirectory("andvari-editordrop-update").toFile()
        try {
            val add = File(dir, "added.txt").apply { writeText("an added file") }
            staged(dir, width, add, atRest) { s ->
                val sent = s.plane.pushed.size
                s.stopArrives()
                // The files line: once, between the typed field and the files' Add, in plain ink.
                val under = s.w.draw("update-stop-$name")
                val files = under.once(EditorDropRig.FILES_NOT_KEPT, "the line that the files added here were not kept")
                assertEquals(under.scheme.onSurface, files.color, "in plain ink, not ${files.color}")
                val typing = under.once(typed, "the typed field")
                val addPress = under.once(addFile, "the editor's Add")
                assertTrue(typing.top < files.top && files.top < addPress.top, "between the typed field and the files' Add: ${under.texts()}")
                assertFalse(under.texts().fileRow("added.txt"), "the added file is not shown as kept: ${under.texts()}")
                assertFalse(under.texts().fileRow("kept.txt"), "the removed file stays removed: ${under.texts()}")
                s.saveOnce(pressable = false, "while the stop stands")
                s.noLoss(under.texts(), "while the stop stands")
                assertEquals(sent, s.plane.pushed.size, "nothing sent while the stop stands")
                assertEquals(emptyList(), s.r.faults)
            }
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun filesAddedInAnEditorKeptAcrossTheUpdateStopAreToldAboveItsFilesWhileTheStopStands() = filesAndTyping(NARROW, "narrow", atRest = true)

    @Test
    fun filesAddedInAnEditorKeptAcrossTheUpdateStopAreToldAboveItsFilesWhileTheStopStandsInAWideWindow() = filesAndTyping(WIDE, "wide", atRest = true)

    @Test
    fun overACopyInMemoryTheEditorIsKeptAcrossTheUpdateStopAndItsAddedFilesAreToldAboveItsFiles() = filesAndTyping(NARROW, "narrow-in-memory", atRest = false)

    @Test
    fun overACopyInMemoryTheEditorIsKeptAcrossTheUpdateStopAndItsAddedFilesAreToldAboveItsFilesInAWideWindow() = filesAndTyping(WIDE, "wide-in-memory", atRest = false)

    @Test
    fun nothingAddedInAnEditorKeptAcrossTheUpdateStopTellsNothingWhileTheStopStands() = runBlocking<Unit> {
        val dir = Files.createTempDirectory("andvari-editordrop-update").toFile()
        try {
            staged(dir, NARROW, null, atRest = true) { s ->
                val sent = s.plane.pushed.size
                s.stopArrives()
                val under = s.w.shown().texts()
                assertTrue(under.none { it == EditorDropRig.FILES_NOT_KEPT }, "nothing added, so no files line: $under")
                assertTrue(typed in under, "the typing still drawn: $under")
                assertFalse(under.fileRow("kept.txt"), "the removed file stays removed: $under")
                s.saveOnce(pressable = false, "while the stop stands")
                s.noLoss(under, "while the stop stands")
                assertEquals(sent, s.plane.pushed.size, "nothing sent while the stop stands")
                assertEquals(emptyList(), s.r.faults)
            }
        } finally {
            dir.deleteRecursively()
        }
    }

    /**
     * "Keep me signed in" on (the copy at rest), Bank saved with one stored file, kept.txt; opened again with the server's
     * answer to its rule held back; on a window [width] pixels wide Bank's editor opened, a field typed, kept.txt removed
     * and [add] added as a picked file. Then the rule arrives and forbids the copy: the removal runs under the open
     * editor, and the added file goes with the content it closed. Staged: the removal arrived (its notice, the copy gone,
     * a new content), under the same editor, with what was typed.
     */
    private suspend fun removedUnderTheEditor(dir: File, width: Int, add: File, opened: suspend (Staged) -> Unit) {
        val instance = FakeInstance(crypto)
        val plane = EditorDropRig.Plane(instance, crypto)
        val wire = EditorDropRig.TooOld(plane)
        val r = EditorDropRig.Run(dir, instance, wire, crypto)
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

            val w = EditorDropRig.Window(width, HEIGHT) { TrustApp(r.m, null, "log") }.also { window = it }
            w.settle("staged: the vault lists Bank") { "Bank" in it }
            w.press("Bank")
            w.settle("staged: Bank open") { edit in it }
            w.press(edit)
            w.settle("staged: Bank's editor with its stored file") { save in it && it.fileRow("kept.txt") }
            w.type(username, typed)
            w.press(remove)
            w.settle("staged: the typing in the editor, the stored file removed") { typed in it && !it.fileRow("kept.txt") }
            assertNull(addPicked(assertNotNull(r.api.content), add), "staged: the picked file is added")
            w.settle("staged: the added file in the editor") { it.fileRow(add.name) }

            // The rule arrives and forbids the copy: the removal runs under the open editor.
            val before = assertNotNull(r.api.content)
            plane.forbid = true
            gate.complete(Unit)
            r.m.onSnapshot(r.api.snapshot)
            assertNotNull(r.api.snapshot.policyWipe, "staged: the removal's notice")
            assertFalse(r.home.vaultFileOnDisk(), "staged: the copy went")
            assertNotSame(before, assertNotNull(r.api.content), "staged: the vault goes on in a new content")
            w.settle("staged: the same editor after the removal, with what was typed") { typed in it && save in it }
            opened(Staged(r, plane, wire, w, bank))
        } finally {
            window?.close()
            r.api.close()
        }
    }

    @Test
    fun aSaveHeldAfterARemovalStillStandsOnceAcrossTheUpdateStopAndTheFilesLineIsNotDrawnBesideIt() = runBlocking<Unit> {
        val dir = Files.createTempDirectory("andvari-editordrop-held-stop").toFile()
        try {
            val first = File(dir, "added.txt").apply { writeText("an added file") }
            val again = File(dir, "added-again.txt").apply { writeText("a file added after the held Save") }
            removedUnderTheEditor(dir, NARROW, first) { s ->
                // After the removal the line above the files is drawn, once: this state draws it (the anchor of the
                // reads below that it is not drawn).
                s.w.settle("the line above the files after the removal") { EditorDropRig.FILES_NOT_KEPT in it }
                s.w.draw("held-then-stop-removed-$NARROW").once(EditorDropRig.FILES_NOT_KEPT, "the line above the files after the removal")
                // The first Save is held once: its line right above Save, in plain ink; the files line goes; nothing sent.
                val sent = s.plane.pushed.size
                s.w.press(save)
                s.r.m.onSnapshot(s.r.api.snapshot)
                s.w.settle("the held Save's line") { EditorDropRig.FILES_NOT_KEPT_SAVE_HELD in it }
                val held = s.w.draw("held-then-stop-held-$NARROW")
                val answer = held.once(EditorDropRig.FILES_NOT_KEPT_SAVE_HELD, "Save's held line")
                assertTrue(answer.top < held.once(save, "Save").top, "right above Save: ${held.texts()}")
                assertEquals(held.scheme.onSurface, answer.color, "in plain ink, not ${answer.color}")
                assertTrue(held.texts().none { it == EditorDropRig.FILES_NOT_KEPT }, "the files line is gone: ${held.texts()}")
                assertEquals(sent, s.plane.pushed.size, "nothing sent at the held Save")

                // A file added again, as the held line asks; then the server says this build is too old.
                assertNull(addPicked(assertNotNull(s.r.api.content), again), "the file picked again is added")
                s.w.settle("the file added again in the editor") { it.fileRow(again.name) }
                s.stopArrives()
                // Control: the stop counted the file added again, so the files are not kept again.
                assertEquals(true, assertNotNull(s.r.api.content).state.attachmentDraft?.filesNotKept, "control: the editor's files are not kept again")
                val under = s.w.draw("held-then-stop-under-$NARROW")
                val still = under.once(EditorDropRig.FILES_NOT_KEPT_SAVE_HELD, "the held line, still standing")
                assertTrue(still.top < under.once(save, "Save").top, "still right above Save: ${under.texts()}")
                assertTrue(under.texts().none { it == EditorDropRig.FILES_NOT_KEPT }, "the files line not drawn beside the held line: ${under.texts()}")
                assertFalse(under.texts().fileRow(again.name), "the file added again is not shown as kept: ${under.texts()}")
                s.saveOnce(pressable = false, "while the stop stands")
                s.noLoss(under.texts(), "while the stop stands")
                assertEquals(sent, s.plane.pushed.size, "nothing sent while the stop stands")
                assertEquals(emptyList(), s.r.faults)
            }
        } finally {
            dir.deleteRecursively()
        }
    }

    private companion object {
        /** Narrower than the two panes: the editor in the one column. */
        const val NARROW = 900

        /** Two panes: the list beside the editor. */
        const val WIDE = 1600

        /** Tall enough that the narrow column draws the whole editor and its Save in the window. */
        const val HEIGHT = 2400
    }
}
