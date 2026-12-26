package io.silencelen.andvari.desktop.trust

import io.silencelen.andvari.core.app.ActionResult
import io.silencelen.andvari.core.app.AppPhase
import io.silencelen.andvari.core.app.CopyKey
import io.silencelen.andvari.core.app.EntryScreen
import io.silencelen.andvari.core.app.LoginInput
import io.silencelen.andvari.core.client.onboard.FakeInstance
import io.silencelen.andvari.core.crypto.createCryptoProvider
import kotlinx.coroutines.runBlocking
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The server answers that this build is too old while an item's editor is open, and "Forget this server" is drawn beside
 * its notice, over the editor. Forgetting ends the session, so with typing in the editor it first asks the editor's own
 * leave question (its title, Keep editing and Leave):
 * - asks: the question is asked after the forget's own confirmation, and nothing is forgotten yet;
 * - keeps: Keep editing keeps the session and the typing, and nothing is forgotten later, also once the editor ends;
 * - leaves: Leave forgets, and the first screen that follows does not tell the editor's loss again: the person chose it;
 * - controls: a forget the person was not asked about (the shared code's own, below the app's question), with typing,
 *   tells it, drawn on the first screen, so the leaves test's reading can see it; with nothing typed the forget runs at
 *   once, with no question.
 * In a narrow window (the notice above the editor) and a wide one (in the list beside it).
 *
 * Over the shared code's REAL engine and test server ([EditorDropRig]); the editor is opened and typed into on the drawn
 * window, so the desktop reports the work itself. Each test first proves the notice ARRIVED over the open editor, with
 * its "Forget this server" drawn once, and that the press opened the forget's own question.
 */
class ForgetBesideTheUpdateNoticeOverEditorTest {
    private val crypto = createCryptoProvider()
    private fun w(p: Placeholder): String = UiText.ph(p).shown()
    private val edit = w(Placeholder.ITEM_EDIT_BUTTON)
    private val username = w(Placeholder.ITEM_USERNAME)
    private val save = w(Placeholder.ITEM_SAVE)
    private val leaveTitle = w(Placeholder.EDITOR_DISCARD_TITLE)
    private val keepEditing = w(Placeholder.EDITOR_KEEP_EDITING)
    private val leave = w(Placeholder.EDITOR_DISCARD)
    private val cancel = UiText.of(CopyKey.CANCEL).shown()
    private val forget = UiText.of(CopyKey.FORGET_THIS_SERVER).shown()
    private val forgetText = w(Placeholder.FORGET_DELETES_COPY)
    private val note = UiText.of(CopyKey.FORGOT_SERVER_EDITOR_NOT_KEPT).shown()
    private val typed = "typed-not-saved"

    private class Staged(val r: EditorDropRig.Run, val w: EditorDropRig.Window, val origin: String)

    private fun EditorDropRig.Window.count(text: String): Int = shown().texts().count { it == text }

    /** Phase UNLOCKED and this server still the one on show: no forget ran. */
    private fun Staged.notForgotten(what: String) {
        r.m.onSnapshot(r.api.snapshot)
        assertEquals(AppPhase.UNLOCKED, r.api.snapshot.phase, "$what: still signed in")
        assertEquals(origin, r.api.snapshot.instance?.label?.origin, "$what: the server is still known, nothing was forgotten")
    }

    /** The first screen, and this server no longer the one on show: the forget ran. */
    private fun Staged.forgotten(what: String): EntryScreen.FirstRun {
        r.m.onSnapshot(r.api.snapshot)
        assertEquals(AppPhase.ENTRY, r.api.snapshot.phase, "$what: signed out")
        val first = assertIs<EntryScreen.FirstRun>(r.api.snapshot.entry, "$what: the first screen")
        assertTrue(r.api.snapshot.instance?.label?.origin != origin, "$what: the server was forgotten: ${r.api.snapshot.instance?.label}")
        return first
    }

    /**
     * Signed up on the test server, Bank saved and synced; Bank's editor opened on a window [width] pixels wide (and
     * [typing]: a field typed in); then the server answers that this build is too old. Staged: its notice's "Forget this
     * server" drawn once over the open editor.
     */
    private fun staged(width: Int, typing: Boolean, block: suspend (Staged) -> Unit) = runBlocking<Unit> {
        val instance = FakeInstance(crypto)
        val wire = EditorDropRig.TooOld(EditorDropRig.Plane(instance, crypto))
        val dir = Files.createTempDirectory("andvari-forget-update").toFile()
        var run: EditorDropRig.Run? = null
        var window: EditorDropRig.Window? = null
        try {
            val r = EditorDropRig.Run(dir, instance, wire, crypto).also { run = it }
            r.signUp()
            r.lockAndUnlock()
            val c = assertNotNull(r.api.content)
            assertEquals(ActionResult.Ok, c.saveLogin(null, LoginInput("Bank", "alice-at-bank", "pw-bank", listOf("https://bank.example"), "", "", false), null))
            assertEquals(ActionResult.Ok, c.syncQuietly())
            r.m.onSnapshot(r.api.snapshot)
            val origin = assertNotNull(r.api.snapshot.instance?.label?.origin, "staged: the server on show")

            val w = EditorDropRig.Window(width, HEIGHT) { TrustApp(r.m, null, "log") }.also { window = it }
            w.settle("staged: the vault lists Bank") { "Bank" in it }
            w.press("Bank")
            w.settle("staged: Bank open") { edit in it }
            w.press(edit)
            w.settle("staged: Bank's editor") { save in it }
            if (typing) {
                w.type(username, typed)
                w.settle("staged: the typing in the editor") { typed in it }
            }

            wire.tooOld = true
            c.syncQuietly()
            r.m.onSnapshot(r.api.snapshot)
            assertTrue(r.api.snapshot.instance?.updateRequired == true, "staged: the server said this build is too old")
            w.settle("staged: the notice's Forget this server over the open editor") { t -> forget in t && save in t && (!typing || typed in t) }
            assertEquals(1, w.count(forget), "staged: Forget this server drawn once, beside the notice: ${w.shown().texts()}")
            block(Staged(r, w, origin))
            assertEquals(emptyList(), r.faults)
        } finally {
            window?.close()
            run?.api?.close()
            dir.deleteRecursively()
        }
    }

    /**
     * The notice's Forget this server pressed, its own question shown, and that question's confirmation pressed. The
     * question is counted exactly: "Forget this server" drawn three times, each in its own place, so that a fourth one
     * or a missing title fails: the notice's own button, above the question; the question's title, above the question's
     * text; and the question's confirmation, below that text, on the row of the question's own Cancel. That Cancel is
     * drawn beside the editor's.
     */
    private fun Staged.forgetConfirmed() {
        val cancels = w.count(cancel)
        w.press(forget)
        w.settle("staged: the forget's own question") { t -> t.count { it == forget } == 3 && t.count { it == cancel } == cancels + 1 }
        val lines = w.shown().lines
        val forgets = lines.filter { it.text == forget }.sortedBy { it.top }
        assertEquals(3, forgets.size, "staged: Forget this server drawn three times: ${lines.map { it.text }}")
        val (notice, title, confirm) = forgets
        assertTrue(notice.top < title.top, "staged: the notice's own Forget this server above the question's title: ${lines.map { "${it.top}:${it.text}" }}")
        assertTrue(lines.any { it.text == forgetText && it.top > title.top && it.top < confirm.top }, "staged: the question's text between its title and its confirmation: ${lines.map { "${it.top}:${it.text}" }}")
        assertTrue(lines.any { it.text == cancel && it.top == confirm.top }, "staged: the question's confirmation on the row of its own Cancel: ${lines.map { "${it.top}:${it.text}" }}")
        w.press(forget, last = true)
    }

    /** The editor's leave question drawn: its title, Keep editing and Leave. */
    private fun Staged.askedToLeave() =
        w.settle("the editor's leave question (title, Keep editing, Leave)") { t -> leaveTitle in t && keepEditing in t && leave in t }

    private fun asks(width: Int) = staged(width, typing = true) { s ->
        s.forgetConfirmed()
        s.askedToLeave()
        s.notForgotten("asked")
        assertTrue(typed in s.w.shown().texts(), "asked: the typing still drawn: ${s.w.shown().texts()}")
    }

    private fun keeps(width: Int) = staged(width, typing = true) { s ->
        s.forgetConfirmed()
        s.askedToLeave()
        s.w.press(keepEditing, last = true)
        s.w.settle("Keep editing: the leave question gone, the typing still drawn") { t -> leaveTitle !in t && typed in t }
        s.notForgotten("Keep editing")
        // Nothing held fires later: the forget's question, where it still stands, cancelled as a person would before
        // reaching the editor; then the editor ended with its own Cancel and its leave question's Leave.
        if (s.w.count(forget) > 1) s.w.press(cancel, last = true)
        s.w.settle("Keep editing: the forget's question gone") { t -> t.count { it == forget } == 1 }
        s.w.press(cancel)
        s.askedToLeave()
        s.w.press(leave, last = true)
        s.w.settle("the editor ended with its own Leave") { t -> save !in t && leaveTitle !in t }
        // One round trip through the engine that a held forget would break, so a forget launched as the editor ended
        // lands before the reads below: the open copy's own sync (answered "update required" still), then the window
        // settled on the notice's Forget this server, drawn once again.
        val c = assertNotNull(s.r.api.content, "the editor ended after Keep editing: the copy still open")
        c.syncQuietly()
        s.r.m.onSnapshot(s.r.api.snapshot)
        s.w.settle("the editor ended after Keep editing: the notice's Forget this server drawn once") { t -> t.count { it == forget } == 1 }
        s.notForgotten("the editor ended after Keep editing")
    }

    private fun leaves(width: Int) = staged(width, typing = true) { s ->
        s.forgetConfirmed()
        s.askedToLeave()
        s.w.press(leave, last = true)
        s.w.settle("Leave: the leave question and the forget's question gone") { t -> leaveTitle !in t && forget !in t }
        val first = s.forgotten("Leave")
        assertNull(first.editorNotKeptAtForget, "Leave: the first screen does not tell the editor's loss again: the person chose it")
        val t = s.w.shown().texts()
        assertTrue(t.none { note in it }, "Leave: no line of it drawn: $t")
    }

    @Test
    fun forgetBesideTheUpdateNoticeOverTypingAsksTheEditorsLeaveQuestionFirst() = asks(NARROW)

    @Test
    fun forgetBesideTheUpdateNoticeOverTypingAsksTheEditorsLeaveQuestionFirstInAWideWindow() = asks(WIDE)

    @Test
    fun keepEditingKeepsTheSessionAndTheTypingAndNothingIsForgottenOnceTheEditorEnds() = keeps(NARROW)

    @Test
    fun keepEditingKeepsTheSessionAndTheTypingAndNothingIsForgottenOnceTheEditorEndsInAWideWindow() = keeps(WIDE)

    @Test
    fun leaveForgetsAndTheFirstScreenDoesNotTellTheEditorsLossAgain() = leaves(NARROW)

    @Test
    fun leaveForgetsAndTheFirstScreenDoesNotTellTheEditorsLossAgainInAWideWindow() = leaves(WIDE)

    /** Control: the shared code's own forget, below the app's question, over typing: the loss is told and drawn. */
    @Test
    fun aForgetNobodyWasAskedAboutOverTypingIsToldOnTheFirstScreen() = staged(NARROW, typing = true) { s ->
        s.r.api.instance.forgetServer(assertNotNull(s.r.api.snapshot.instance))
        val first = s.forgotten("the shared code's own forget")
        assertEquals(note, first.editorNotKeptAtForget, "the shared code's own forget: the editor's loss noted for the first screen")
        s.w.settle("the first screen draws that the editor's changes weren't kept") { t -> t.any { note in it } }
    }

    /** Control: with nothing typed, the forget runs at once, with no question and nothing told. */
    @Test
    fun forgetBesideTheUpdateNoticeWithNothingTypedForgetsAtOnce() = staged(NARROW, typing = false) { s ->
        s.forgetConfirmed()
        s.w.settle("nothing typed: the forget's question gone, no leave question") { t -> forget !in t && leaveTitle !in t }
        val first = s.forgotten("nothing typed")
        assertNull(first.editorNotKeptAtForget, "nothing typed: nothing to tell")
    }

    private companion object {
        /** Narrower than the two panes: the notice is drawn above the editor. */
        const val NARROW = 900

        /** Two panes: the notice heads the list beside the editor. */
        const val WIDE = 1600

        /** Tall enough that the narrow column draws the notice, the whole editor and its Save in the window. */
        const val HEIGHT = 2400
    }
}
