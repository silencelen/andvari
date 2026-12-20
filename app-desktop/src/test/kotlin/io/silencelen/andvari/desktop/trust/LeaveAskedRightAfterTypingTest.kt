package io.silencelen.andvari.desktop.trust

import io.silencelen.andvari.core.app.fake.FakeScene
import io.silencelen.andvari.core.app.fake.FakeScenes
import io.silencelen.andvari.desktop.trust.EditorGenerateRig.Bed
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlin.test.Test
import kotlin.test.assertTrue

/**
 * Typing reaches the open editor's draft at the keystroke, and a road that would end the editor asks the editors' leave
 * question while what is typed differs from the item. Here each road is taken in the same turn as the typing, before any
 * frame draws it, as the window does with a close or a press it handles right after a keystroke (a busy moment queues
 * both): the question still comes first, nothing is ended or opened, and Keep editing keeps what was typed. Typing put
 * back as the item has it, in the same turn, is no work to lose: the road goes on at once, as with nothing typed.
 * Drawn in the kit's own window over a vault holding one login, through the nodes' own actions and the model's calls
 * the window's close, the menu's Quit and Import make.
 */
class LeaveAskedRightAfterTypingTest {
    private fun w(p: Placeholder): String = UiText.ph(p).shown()
    private val edit = w(Placeholder.ITEM_EDIT_BUTTON)
    private val username = w(Placeholder.ITEM_USERNAME)
    private val save = w(Placeholder.ITEM_SAVE)
    private val leaveTitle = w(Placeholder.EDITOR_DISCARD_TITLE)
    private val keepEditing = w(Placeholder.EDITOR_KEEP_EDITING)
    private val discard = w(Placeholder.EDITOR_DISCARD)
    private val typed = "ana-2"

    /** The drawn app over a fresh vault; [quits] counts the app's ends. */
    private class App(val m: TrustModel, val d: RestoreTestKit.Drawn) {
        var quits = 0
    }

    private fun app(block: (App) -> Unit) {
        val bed = Bed(offerOpen = false)
        val api = FakeScenes.desktopAt(FakeScene.VAULTS)
        val m = TrustModel(EditorGenerateRig.WithContent(api, bed.fake), CoroutineScope(Dispatchers.Unconfined), { 0L }).also { it.onSnapshot(api.snapshot) }
        val d = RestoreTestKit.Drawn { TrustApp(m, null, "log") }
        try {
            val a = App(m, d)
            m.quit = { a.quits++ }
            block(a)
        } finally {
            d.close()
        }
    }

    /** The drawn lines once [text] is among them: redraws up to 20 times, then answers what is drawn. */
    private fun showing(d: RestoreTestKit.Drawn, text: String): List<String> {
        var l = d.lines()
        var n = 0
        while (text !in l && n++ < 20) l = d.lines()
        return l
    }

    /** The login's row pressed, then its Edit: the login's editor open, its user name "ana". */
    private fun App.openTheLoginsEditor() {
        assertTrue("Bank" in showing(d, "Bank"), "control: the login is listed: ${d.lines()}")
        assertTrue(d.press("Bank"), "its row opens it")
        assertTrue(edit in showing(d, edit), "control: Edit is drawn: ${d.lines()}")
        assertTrue(d.press(edit), "Edit takes the press")
        assertTrue(save in showing(d, save), "control: the login's editor is open: ${d.lines()}")
        assertTrue(d.lines().any { "ana" in it } && d.lines().none { typed in it }, "control: the editor shows the login's user name: ${d.lines()}")
    }

    /** The editors' leave question drawn over the editor, which still shows the typing. */
    private fun App.askedOverTheTyping(road: String) {
        val l = showing(d, leaveTitle)
        assertTrue(
            leaveTitle in l && keepEditing in l && discard in l && save in l && l.any { typed in it },
            "$road right after typing: expected the editors' leave question over the editor and its typing; drawn $l",
        )
    }

    @Test
    fun theWindowsCloseRightAfterTypingAsksTheLeaveQuestionAndEndsNothing() = app { a ->
        a.openTheLoginsEditor()
        assertTrue(a.d.type(username, typed), "the user name field takes typing")
        // The window's close (the menu's Quit makes the same call) in the same turn as the typing: no frame between them.
        a.m.askBeforeQuit()
        val held = a.m.leaveAsked.value != null
        assertTrue(
            a.quits == 0 && held,
            "the window's close right after typing: expected the close held for the editors' leave question and the app not " +
                "ended; instead: app ended ${a.quits} time(s), close held $held",
        )
        a.askedOverTheTyping("the window's close")
        assertTrue(a.d.pressLast(keepEditing), "Keep editing takes the press")
        val l = a.d.lines()
        assertTrue(
            a.quits == 0 && leaveTitle !in l && save in l && l.any { typed in it },
            "the window's close, Keep editing: expected the app not ended, the question gone and the editor with its typing; " +
                "instead: app ended ${a.quits} time(s); drawn $l",
        )
    }

    @Test
    fun importRightAfterTypingAsksTheLeaveQuestionAndAsksNoImport() = app { a ->
        a.openTheLoginsEditor()
        assertTrue(a.d.type(username, typed), "the user name field takes typing")
        // The menu's Import in the same turn as the typing.
        a.m.requestImport()
        val went = a.m.importRequested.value
        val held = a.m.leaveAsked.value != null
        assertTrue(
            !went && held,
            "Import right after typing: expected Import held for the editors' leave question and no import asked; instead: " +
                "import asked $went, Import held $held",
        )
        a.askedOverTheTyping("Import")
    }

    @Test
    fun theWindowsCloseRightAfterTheTypingIsPutBackEndsTheAppAtOnce() = app { a ->
        a.openTheLoginsEditor()
        assertTrue(a.d.type(username, typed), "the user name field takes typing")
        assertTrue(a.d.lines().any { typed in it }, "control: the typing is drawn: ${a.d.lines()}")
        // The user name typed back as the login has it, and the window closed in the same turn: nothing typed differs
        // from the item, so there is nothing to lose and nothing to ask.
        assertTrue(a.d.type(username, "ana"), "the user name field takes the typing back")
        a.m.askBeforeQuit()
        val held = a.m.leaveAsked.value != null
        val l = a.d.lines()
        assertTrue(
            a.quits == 1 && !held && leaveTitle !in l,
            "the window's close right after the typing was put back: expected the app ended at once with no question; " +
                "instead: app ended ${a.quits} time(s), close held $held; drawn $l",
        )
    }
}
