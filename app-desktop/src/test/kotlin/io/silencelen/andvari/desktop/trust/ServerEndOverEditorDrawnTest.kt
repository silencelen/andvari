package io.silencelen.andvari.desktop.trust

import io.silencelen.andvari.core.app.ActionResult
import io.silencelen.andvari.core.app.AppPhase
import io.silencelen.andvari.core.app.LoginInput
import io.silencelen.andvari.core.client.net.WireResult
import io.silencelen.andvari.core.client.onboard.FakeInstance
import io.silencelen.andvari.core.crypto.createCryptoProvider
import io.silencelen.andvari.core.model.wire.WireError
import kotlinx.coroutines.runBlocking
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * The server ends this computer's sign-in while an item's editor holds typing not saved yet: the lock screen that
 * follows says that the work was not kept, in a paragraph of its own under the end's line (aligned like it, in plain
 * ink, naming nothing), and once it has stood there the vault opened from that screen does not say it again.
 *
 * Over the shared code's REAL engine and test server ([EditorDropRig]); the editor is opened and typed into on the drawn
 * window, so the desktop reports the work itself. Each test first proves that the end ARRIVED with the editor's work
 * noted (the lock screen of the server's end, with its line drawn); only then does it read the paragraph.
 */
class ServerEndOverEditorDrawnTest {
    private val crypto = createCryptoProvider()
    private val edit = UiText.ph(Placeholder.ITEM_EDIT_BUTTON).shown()
    private val username = UiText.ph(Placeholder.ITEM_USERNAME).shown()
    private val save = UiText.ph(Placeholder.ITEM_SAVE).shown()
    private val passwordField = UiText.ph(Placeholder.PASSWORD_FIELD).shown()
    private val unlock = UiText.ph(Placeholder.UNLOCK_BUTTON).shown()
    private val search = UiText.ph(Placeholder.VAULT_SEARCH).shown()
    private val typed = "typed-not-saved"

    /** How the server ends the sign-in. */
    private enum class End { REFRESH_REFUSED, NOT_CONFIRMED }

    private fun overAnEditor(end: End, picture: String) = runBlocking<Unit> {
        val instance = FakeInstance(crypto)
        val plane = EditorDropRig.Plane(instance, crypto)
        val dir = Files.createTempDirectory("andvari-editordrop-end").toFile()
        var run: EditorDropRig.Run? = null
        var window: EditorDropRig.Window? = null
        try {
            val r = EditorDropRig.Run(dir, instance, plane, crypto).also { run = it }
            r.signUp()
            r.lockAndUnlock()
            val c = assertNotNull(r.api.content)
            assertEquals(ActionResult.Ok, c.saveLogin(null, LoginInput("Bank", "alice-at-bank", "pw-bank", listOf("https://bank.example"), "", "", false), null))
            assertEquals(ActionResult.Ok, c.syncQuietly())
            r.m.onSnapshot(r.api.snapshot)

            // Bank's editor opened on the window, and a field typed in it: the desktop reports the work itself.
            val w = EditorDropRig.Window(1280, 900) { TrustApp(r.m, null, "log") }.also { window = it }
            w.settle("staged: the vault lists Bank") { "Bank" in it }
            w.press("Bank")
            w.settle("staged: Bank open") { edit in it }
            w.press(edit)
            w.settle("staged: Bank's editor") { save in it }
            w.type(username, typed)
            w.settle("staged: the typing in the editor") { typed in it }

            // The server ends the sign-in; the device learns it at its next call.
            when (end) {
                End.REFRESH_REFUSED -> {
                    r.transport.expired += r.transport.sent.mapNotNull { it.bearer }
                    r.transport.refreshAnswer = { WireResult.Refused(401, WireError("refresh_reuse", "x")) }
                    c.syncQuietly()
                }
                End.NOT_CONFIRMED -> {
                    // Two refresh answers lost: no try left, and the device ends the session as one it could not confirm.
                    r.transport.graceMs = 60_000
                    r.transport.clock = { instance.now }
                    r.transport.loseAnswers = 2
                    r.transport.expired += r.transport.sent.mapNotNull { it.bearer }
                    repeat(4) { if (r.api.snapshot.locked?.signedOutByServer != true) c.syncQuietly() }
                }
            }
            r.m.onSnapshot(r.api.snapshot)

            // Staged: the lock screen of the server's end, the editor's work noted by the shared code, the end's line drawn.
            val locked = assertNotNull(r.api.snapshot.locked, "staged: the lock screen after the server's end")
            assertTrue(locked.signedOutByServer, "staged: signed out by the server")
            assertTrue(locked.editorNotKept, "staged: the shared code noted the editor's work at the end")
            val endText = serverEndText(r.api.snapshot).shown()
            w.settle("staged: the end's line on the lock screen") { endText in it }

            // The paragraph: its own line, directly under the end's line, aligned like it, in plain ink.
            val lock = w.draw(picture)
            val endLine = lock.once(endText, "the end's line")
            val paragraph = lock.once(EditorDropRig.EDITOR_NOT_KEPT, "the paragraph that the editor's work was not kept")
            assertTrue(lock.under(endLine).firstOrNull() === paragraph, "directly under the end's line, nothing between: ${lock.texts()}")
            assertEquals(endLine.align, paragraph.align, "aligned like the end's line")
            assertEquals(lock.scheme.onSurface, paragraph.color, "in plain ink, not ${paragraph.color}")
            assertTrue(lock.texts().none { "Bank" in it || typed in it }, "nothing of the vault or the typing behind the lock: ${lock.texts()}")

            // Told once: the copy opened from that screen does not say it again. The end's line over the copy and the
            // vault list's search field anchor the read: the list draws the vault's notice in the same pass as its search
            // field, from the same state, whether the copy holds items or not.
            w.type(passwordField, EditorDropRig.STRONG)
            w.press(unlock)
            r.m.onSnapshot(r.api.snapshot)
            assertEquals(AppPhase.UNLOCKED, r.api.snapshot.phase, "the copy to read opened")
            val openEnd = serverEndText(r.api.snapshot).shown()
            w.settle("the copy to read under the end's line") { openEnd in it && search in it }
            val copy = w.draw("$picture-copy")
            copy.once(openEnd, "the end's line over the copy")
            copy.once(search, "the vault list's search field")
            assertTrue(copy.texts().none { EditorDropRig.signedOutEdit("Bank") in it }, "told once: the vault does not say it again: ${copy.texts()}")
            assertEquals(emptyList(), r.faults)
        } finally {
            window?.close()
            run?.api?.close()
            dir.deleteRecursively()
        }
    }

    @Test
    fun aRefreshTheServerRefusedOverAnEditorHoldingTypingIsToldOnTheLockScreenUnderTheEndsLineAndOnlyThere() =
        overAnEditor(End.REFRESH_REFUSED, "server-end-refused")

    @Test
    fun aSessionNotConfirmedOverAnEditorHoldingTypingIsToldOnTheLockScreenUnderItsEndLineAndOnlyThere() =
        overAnEditor(End.NOT_CONFIRMED, "server-end-not-confirmed")
}
