package io.silencelen.andvari.desktop.trust

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.ui.InternalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asComposeCanvas
import androidx.compose.ui.platform.PlatformContext
import androidx.compose.ui.scene.CanvasLayersComposeScene
import androidx.compose.ui.scene.ComposeSceneContext
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsOwner
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getAllSemanticsNodes
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import io.silencelen.andvari.core.app.OpenedInvite
import io.silencelen.andvari.core.app.fake.FakeDesktopAppApi
import io.silencelen.andvari.core.app.fake.FakeScene
import io.silencelen.andvari.core.app.fake.FakeScenes
import io.silencelen.andvari.desktop.AndvariDesktopTheme
import io.silencelen.andvari.desktop.ThemeMode
import io.silencelen.andvari.desktop.trust.EditorGenerateRig.Bed
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import org.jetbrains.skia.EncodedImageFormat
import org.jetbrains.skia.Surface as SkiaSurface
import java.awt.EventQueue
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * On the computer's whole drawn app, signed in over a vault holding one login: with the login's editor open and a field
 * typed in, each road that ends the editor asks the editors' own leave question first (the one Cancel and Esc ask: its
 * title, Keep editing and Leave), and the road is not taken until it is answered. Keep editing keeps the typing (its
 * Save saves it) and the road is not taken; Leave lets the road go on. With nothing typed the road is taken at once,
 * with no question. The roads:
 * - the window's close and the menu's Quit (Ctrl+Q): both reach the model's own [TrustModel.askBeforeQuit], which the
 *   window's close request and the Quit item call; the app's end is the model's [TrustModel.quit], counted here;
 * - Sign out: the toolbar's Settings (the page change that drops the editor), then Settings' Sign out and its
 *   confirmation's Sign out;
 * - the switch to another server (the desktop's only switch of account): an invitation for another server opened while
 *   signed in, whose window is drawn on the Sharing page, reached by the toolbar's Sharing;
 * - every other toolbar control that changes the page: Trash, Health, and the console where the account is an operator
 *   (not Import or Export, which keep the vault page, and not Lock, which locks at once).
 * The toolbar stands beside an open editor only in the two-pane window, so the toolbar roads are drawn that wide
 * ([WIDE_WIDTH], at least [TWO_PANE_MIN_WIDTH]); the window's close and Quit are drawn in the kit's own window.
 * Pressed and typed into through the nodes' own actions, found by the app's own words (or a toolbar icon's own name).
 */
class TypingAskedOnLeavingRoadsTest {
    private fun w(p: Placeholder): String = UiText.ph(p).shown()
    private val edit = w(Placeholder.ITEM_EDIT_BUTTON)
    private val username = w(Placeholder.ITEM_USERNAME)
    private val save = w(Placeholder.ITEM_SAVE)
    private val leaveTitle = w(Placeholder.EDITOR_DISCARD_TITLE)
    private val leaveLine = w(Placeholder.EDITOR_DISCARD_BODY)
    private val keepEditing = w(Placeholder.EDITOR_KEEP_EDITING)
    private val discard = w(Placeholder.EDITOR_DISCARD)
    private val settings = w(Placeholder.SETTINGS)
    private val sharing = w(Placeholder.SHARING)
    private val trash = w(Placeholder.TRASH)
    private val health = w(Placeholder.HEALTH)
    private val console = w(Placeholder.OPERATOR_CONSOLE)
    private val signOut = w(Placeholder.SIGN_OUT)
    private val otherServer = w(Placeholder.OTHER_INSTANCE_TITLE)
    private val typed = "ana-2"

    /** The drawn app over [api] and the model over it, with the vault's content [bed]'s; [quits] counts the app's ends. */
    private class App(val bed: Bed, val api: FakeDesktopAppApi, val m: TrustModel, val d: Screen, val wide: Boolean) {
        var quits = 0
        val startAccount = api.snapshot.account?.accountId
        val signedIn get() = api.snapshot.account != null
        val sameAccount get() = signedIn && api.snapshot.account?.accountId == startAccount
        val inviteOpen get() = api.snapshot.account?.opened is OpenedInvite.OtherInstance
        fun said() = "phase ${api.snapshot.phase}, signed in $signedIn, same account $sameAccount, invitation for another server open $inviteOpen, " +
            "app ended $quits time(s), quit question on show ${m.quitAsked.value != null}"
    }

    /** One road: how it is taken (answering the steps taken), that it is not taken yet, and that it went on. */
    private class Road(val name: String, val scene: FakeScene, val take: App.() -> List<String>, val notTaken: App.() -> Boolean, val goneOn: App.() -> Boolean)

    /**
     * One road out through a toolbar control that changes the page, in the wide window: [word] the control's, [page]
     * whether its page is drawn, [next] what the page offers once shown (asserted).
     */
    private class PageRoad(val name: String, val scene: FakeScene, val word: String, val page: App.() -> Boolean, val next: App.() -> Unit)

    /**
     * The whole app drawn over a fresh bed at [scene], [wide] in the two-pane window ([widthPx] by [heightPx] pixels);
     * [block] runs on it, and the drawing is closed after.
     */
    private fun app(scene: FakeScene, wide: Boolean, widthPx: Int = WIDE_WIDTH, heightPx: Int = WIDE_HEIGHT, block: (App) -> Unit) {
        assertTrue(WIDE_WIDTH >= TWO_PANE_MIN_WIDTH.value, "control: the wide window ($WIDE_WIDTH) is at least the two-pane width ($TWO_PANE_MIN_WIDTH)")
        val bed = Bed(offerOpen = false)
        val api = FakeScenes.desktopAt(scene)
        val m = TrustModel(EditorGenerateRig.WithContent(api, bed.fake), CoroutineScope(Dispatchers.Unconfined), { 0L }).also { it.onSnapshot(api.snapshot) }
        val d: Screen = if (wide) Wide(widthPx, heightPx) { TrustApp(m, null, "log") } else Narrow(RestoreTestKit.Drawn { TrustApp(m, null, "log") })
        try {
            val a = App(bed, api, m, d, wide)
            m.quit = { a.quits++ }
            block(a)
        } finally {
            d.close()
        }
    }

    /** The drawn lines once [text] is among them: redraws up to 20 times (no sleep), then answers what is drawn. */
    private fun showing(d: Screen, text: String): List<String> {
        var l = d.lines()
        var n = 0
        while (text !in l && n++ < 20) l = d.lines()
        return l
    }

    /** The toolbar control [word] is drawn: by its word, or by its icon's name where the bar draws no words. */
    private fun App.barDrawn(word: String): Boolean = word in showing(d, word) || d.named(word)

    /** The login's row pressed, then its Edit: the login's editor open (in the wide window, beside the toolbar). */
    private fun App.openTheLoginsEditor() {
        assertTrue("Bank" in showing(d, "Bank"), "control: the login is listed: ${d.lines()}")
        assertTrue(d.press("Bank"), "its row opens it")
        assertTrue(edit in showing(d, edit), "control: Edit is drawn: ${d.lines()}")
        assertTrue(d.press(edit), "Edit takes the press")
        assertTrue(save in showing(d, save), "control: the login's editor is open: ${d.lines()}")
        if (wide) {
            assertTrue(
                barDrawn(settings) && barDrawn(sharing),
                "control: in the wide window the toolbar stands beside the open editor (Settings drawn ${barDrawn(settings)}, " +
                    "Sharing drawn ${barDrawn(sharing)}): ${d.lines()}",
            )
        }
    }

    private fun App.typeIntoIt() {
        assertTrue(d.type(username, typed), "the user name field takes typing")
        d.lines()
    }

    /** The editors' leave question is drawn: its title, Keep editing and Leave (redrawn up to 20 times first). */
    private fun App.asked(): Boolean {
        val l = showing(d, leaveTitle)
        return leaveTitle in l && keepEditing in l && discard in l
    }

    private fun App.editorDrawn(): Boolean = save in d.lines()

    private fun App.typingDrawn(): Boolean = d.lines().any { typed in it }

    /** Keep editing answered: the editor is still open and its Save saves what was typed. */
    private fun App.keptTheTyping(road: String) {
        assertTrue(save in showing(d, save), "$road, Keep editing: the editor is still open: ${d.lines()}")
        assertTrue(d.press(save), "Save takes the press")
        d.lines()
        assertEquals(typed, bed.fake.itemDetail(bed.bank)?.username, "$road, Keep editing: the typing was kept, and its Save saved it")
    }

    /** The window's close and the menu's Quit: the model's [TrustModel.askBeforeQuit], the one call both reach. */
    private fun App.askBeforeQuit(): List<String> {
        m.askBeforeQuit()
        return listOf("TrustModel.askBeforeQuit called")
    }

    /** The toolbar's control [word] pressed, by its word or else by its icon's name; answers the step taken. */
    private fun App.pressBar(word: String): List<String> = when {
        word in showing(d, word) -> listOf(if (d.press(word)) "the toolbar's $word pressed" else "the toolbar's $word refused the press")
        d.named(word) -> listOf(if (d.pressNamed(word)) "the toolbar's $word pressed by its icon's name" else "the toolbar's $word icon refused the press")
        else -> listOf("the toolbar's $word not drawn")
    }

    /**
     * Settings' Sign out, then its confirmation's Sign out (the last node reading Sign out: the confirmation's button), as
     * the app's own Sign out confirmation is driven; stops at the leave question or once signed out.
     */
    private fun App.driveSignOut(): List<String> {
        val took = ArrayList<String>()
        var n = 0
        while (signedIn && !asked() && n++ < 4) {
            val l = d.lines()
            when {
                signOut in l -> if (d.pressLast(signOut)) took += "a Sign out pressed" else return took
                settings in l -> if (d.press(settings)) took += "Settings pressed" else return took
                else -> return took + "neither Settings nor Sign out drawn"
            }
        }
        return took
    }

    /** The switch the open invitation's window offers, in its own words (null while no such invitation is open). */
    private fun App.switchWord(): String? = (api.snapshot.account?.opened as? OpenedInvite.OtherInstance)?.let { UiText.of(it.switchLabel).shown() }

    private val windowClose = Road(
        "the window's close", FakeScene.VAULTS, { askBeforeQuit() }, { quits == 0 }, { quits == 1 },
    )
    private val quit = Road(
        "Quit", FakeScene.VAULTS, { askBeforeQuit() }, { quits == 0 }, { quits == 1 },
    )

    /** The way to Sign out: the toolbar's Settings; its page is the one drawing Sign out. */
    private val settingsRoad = PageRoad(
        "Settings (the way to Sign out)", FakeScene.VAULTS, settings, { signOut in showing(d, signOut) },
        {
            val took = driveSignOut()
            assertTrue(!signedIn, "Settings, the leave answer: Settings' Sign out and its confirmation's Sign out sign out; steps: $took; ${said()}; drawn ${d.lines()}")
        },
    )

    /** The way to the switch: the toolbar's Sharing; its page draws the invitation's window for the other server. */
    private val sharingRoad = PageRoad(
        "Sharing (the way to the switch to another server)", FakeScene.OPENED_OTHER_INSTANCE, sharing, { otherServer in showing(d, otherServer) },
        {
            val sw = switchWord()
            val offered = sw != null && sw in showing(d, sw)
            assertTrue(
                sameAccount && inviteOpen && offered,
                "Sharing, the leave answer: the other server's invitation with its switch offered ($sw); instead: switch drawn $offered; ${said()}; drawn ${d.lines()}",
            )
        },
    )

    private fun asks(r: Road) = app(r.scene, wide = false) { a ->
        a.openTheLoginsEditor()
        a.typeIntoIt()
        val took = r.take(a)
        val asked = a.asked()
        val stayed = r.notTaken(a)
        val open = a.editorDrawn()
        assertTrue(
            asked && stayed && open,
            "${r.name} with typing in the editor: expected the editors' leave question, the road not taken and the editor still " +
                "open; instead: question drawn $asked, road not taken $stayed, editor drawn $open; steps: $took; ${a.said()}; drawn ${a.d.lines()}",
        )
    }

    private fun keeps(r: Road) = app(r.scene, wide = false) { a ->
        a.openTheLoginsEditor()
        a.typeIntoIt()
        val took = r.take(a)
        assertTrue(a.asked(), "${r.name}: no leave question to answer Keep editing to; steps: $took; editor drawn ${a.editorDrawn()}; ${a.said()}")
        assertTrue(a.d.pressLast(keepEditing), "Keep editing takes the press")
        assertTrue(r.notTaken(a), "${r.name}, Keep editing: the road is not taken: ${a.said()}")
        a.keptTheTyping(r.name)
        assertTrue(r.notTaken(a), "${r.name}, Keep editing then Save: the road is still not taken: ${a.said()}")
    }

    private fun leaves(r: Road) = app(r.scene, wide = false) { a ->
        a.openTheLoginsEditor()
        a.typeIntoIt()
        val took = r.take(a)
        assertTrue(a.asked(), "${r.name}: no leave question to answer Leave to; steps: $took; editor drawn ${a.editorDrawn()}; ${a.said()}")
        assertTrue(a.d.pressLast(discard), "Leave takes the press")
        assertTrue(r.goneOn(a), "${r.name}, the leave answer: the road goes on: ${a.said()}; drawn ${a.d.lines()}")
    }

    private fun control(r: Road) = app(r.scene, wide = false) { a ->
        a.openTheLoginsEditor()
        val took = r.take(a)
        val asked = a.asked()
        val went = r.goneOn(a)
        assertTrue(
            !asked && went,
            "${r.name} with nothing typed: expected the road taken at once, no question; instead: question drawn $asked, road taken " +
                "$went; steps: $took; ${a.said()}; drawn ${a.d.lines()}",
        )
    }

    private fun asks(r: PageRoad) = app(r.scene, wide = true) { a ->
        a.openTheLoginsEditor()
        a.typeIntoIt()
        val took = a.pressBar(r.word)
        val asked = a.asked()
        val page = r.page(a)
        val open = a.editorDrawn()
        val kept = a.typingDrawn()
        assertTrue(
            asked && !page && open && kept && a.sameAccount,
            "${r.name} with typing in the editor: expected the editors' leave question, ${r.word}'s page not shown, the editor and its " +
                "typing still drawn; instead: question drawn $asked, ${r.word}'s page shown $page, editor drawn $open, typing drawn $kept; " +
                "steps: $took; ${a.said()}; drawn ${a.d.lines()}",
        )
    }

    private fun keeps(r: PageRoad) = app(r.scene, wide = true) { a ->
        a.openTheLoginsEditor()
        a.typeIntoIt()
        val took = a.pressBar(r.word)
        assertTrue(
            a.asked(),
            "${r.name}: no leave question to answer Keep editing to; steps: $took; ${r.word}'s page shown ${r.page(a)}; " +
                "editor drawn ${a.editorDrawn()}; typing drawn ${a.typingDrawn()}; ${a.said()}; drawn ${a.d.lines()}",
        )
        assertTrue(a.d.pressLast(keepEditing), "Keep editing takes the press")
        assertTrue(!a.asked(), "${r.name}, Keep editing: the question goes; drawn ${a.d.lines()}")
        val page = r.page(a)
        val kept = a.typingDrawn()
        assertTrue(
            !page && kept && a.sameAccount,
            "${r.name}, Keep editing: still the vault page with the typing; instead: ${r.word}'s page shown $page, typing drawn $kept; ${a.said()}",
        )
        a.keptTheTyping(r.name)
    }

    private fun leaves(r: PageRoad) = app(r.scene, wide = true) { a ->
        a.openTheLoginsEditor()
        a.typeIntoIt()
        val took = a.pressBar(r.word)
        assertTrue(
            a.asked(),
            "${r.name}: no leave question to answer Leave to; steps: $took; ${r.word}'s page shown ${r.page(a)}; " +
                "editor drawn ${a.editorDrawn()}; typing drawn ${a.typingDrawn()}; ${a.said()}; drawn ${a.d.lines()}",
        )
        assertTrue(a.d.pressLast(discard), "Leave takes the press")
        assertTrue(r.page(a), "${r.name}, the leave answer: ${r.word}'s page is shown; ${a.said()}; drawn ${a.d.lines()}")
        r.next(a)
    }

    private fun control(r: PageRoad) = app(r.scene, wide = true) { a ->
        a.openTheLoginsEditor()
        val took = a.pressBar(r.word)
        val asked = a.asked()
        val page = r.page(a)
        assertTrue(
            !asked && page,
            "${r.name} with nothing typed: expected ${r.word}'s page at once, no question; instead: question drawn $asked, " +
                "${r.word}'s page shown $page; steps: $took; ${a.said()}; drawn ${a.d.lines()}",
        )
    }

    @Test fun theWindowsCloseWithTypingAsksTheLeaveQuestionFirst() = asks(windowClose)

    @Test fun theWindowsCloseKeepEditingKeepsTheTypingAndTheWindow() = keeps(windowClose)

    @Test fun theWindowsCloseLeaveAnswerEndsTheApp() = leaves(windowClose)

    @Test fun theWindowsCloseWithNothingTypedEndsTheAppAtOnce() = control(windowClose)

    @Test fun quitWithTypingAsksTheLeaveQuestionFirst() = asks(quit)

    @Test fun quitKeepEditingKeepsTheTypingAndTheApp() = keeps(quit)

    @Test fun quitLeaveAnswerEndsTheApp() = leaves(quit)

    @Test fun quitWithNothingTypedEndsTheAppAtOnce() = control(quit)

    @Test fun settingsWithTypingAsksTheLeaveQuestionAndKeepsTheVaultPage() = asks(settingsRoad)

    @Test fun settingsKeepEditingKeepsTheTypingOnTheVaultPage() = keeps(settingsRoad)

    @Test fun settingsLeaveAnswerShowsSettingsAndItsSignOutSignsOut() = leaves(settingsRoad)

    @Test fun settingsWithNothingTypedShowsSettingsAtOnce() = control(settingsRoad)

    @Test fun sharingWithTypingAsksTheLeaveQuestionAndKeepsTheVaultPage() = asks(sharingRoad)

    @Test fun sharingKeepEditingKeepsTheTypingOnTheVaultPage() = keeps(sharingRoad)

    @Test fun sharingLeaveAnswerShowsTheInvitationAndItsSwitch() = leaves(sharingRoad)

    @Test fun sharingWithNothingTypedShowsSharingAtOnce() = control(sharingRoad)

    @Test
    fun everyOtherToolbarPageWithTypingAsksTheLeaveQuestionAndKeepsThePage() {
        val seen = ArrayList<String>()
        val wrong = ArrayList<String>()
        for (word in listOf(trash, health, console)) {
            app(FakeScene.VAULTS, wide = true) { a ->
                a.openTheLoginsEditor()
                if (word == console && !a.barDrawn(console)) {
                    seen += "$console not drawn (the account is not an operator)"
                    return@app
                }
                a.typeIntoIt()
                val took = a.pressBar(word)
                val asked = a.asked()
                val open = a.editorDrawn()
                val kept = a.typingDrawn()
                val line = "$word: question drawn $asked, editor drawn $open, typing drawn $kept; steps: $took"
                seen += line
                if (!(asked && open && kept)) wrong += "$line; ${a.said()}; drawn ${a.d.lines()}"
            }
        }
        assertTrue(
            wrong.isEmpty(),
            "with typing in the editor, each toolbar control that changes the page should ask the leave question and keep the page; " +
                "instead: ${wrong.joinToString(" | ")}; every control: $seen",
        )
    }

    // ---- the toolbar's Import and the list's New beside the open editor, in the wide window ----

    private val importWord = w(Placeholder.IMPORT_PASSWORDS)
    private val newLogin = itemEditorTitle(null, "login").shown()

    /**
     * The toolbar's Import pressed; answers the steps and whether the vault page was asked for the import, read at once
     * after the press, before any frame is drawn. The import view follows only a file picked in the system's file dialog,
     * which a test cannot pick, and the next frame hands the request to that dialog: a taken import is not drawn again.
     */
    private fun App.pressImport(): Pair<List<String>, Boolean> {
        val took = pressBar(importWord)
        return took to m.importRequested.value
    }

    /** The list's New pressed (drawn "+ New", spoken "New item"), then the menu's login entry, as the menu's own test picks it. */
    private fun App.pressNewLogin(): List<String> {
        val took = ArrayList<String>()
        took += when {
            d.press("+ New") -> "the list's + New pressed"
            d.pressNamed("New item") -> "the list's New item pressed by its name"
            else -> return took + "the list's New not drawn or refused the press"
        }
        showing(d, newLogin)
        took += if (d.pressLast(newLogin)) "the menu's $newLogin picked" else "the menu's $newLogin not drawn or refused the press"
        d.lines()
        return took
    }

    /** A new login's editor is drawn, titled so, with its Save and without the typing. */
    private fun App.newEditorDrawn(): Boolean {
        val l = showing(d, newLogin)
        return newLogin in l && save in l && l.none { typed in it }
    }

    @Test
    fun importWithTypingAsksTheLeaveQuestionAndKeepsTheEditor() = app(FakeScene.VAULTS, wide = true) { a ->
        a.openTheLoginsEditor()
        a.typeIntoIt()
        val (took, went) = a.pressImport()
        val asked = !went && a.asked()
        val open = !went && a.editorDrawn()
        val kept = !went && a.typingDrawn()
        assertTrue(
            asked && !went && open && kept,
            "Import with typing in the editor: expected the editors' leave question, no import asked, the editor and its typing " +
                "still drawn; instead: question drawn $asked, import asked $went, editor drawn $open, typing drawn $kept; steps: $took; " +
                "${a.said()}; drawn ${if (went) "(not drawn again)" else a.d.lines()}",
        )
    }

    @Test
    fun importKeepEditingKeepsTheTypingAndAsksNoImport() = app(FakeScene.VAULTS, wide = true) { a ->
        a.openTheLoginsEditor()
        a.typeIntoIt()
        val (took, went) = a.pressImport()
        assertTrue(!went && a.asked(), "Import: no leave question to answer Keep editing to; import asked $went; steps: $took; ${a.said()}")
        assertTrue(a.d.pressLast(keepEditing), "Keep editing takes the press")
        val after = a.m.importRequested.value
        assertTrue(!after && !a.asked(), "Import, Keep editing: the question goes and no import is asked; import asked $after; drawn ${a.d.lines()}")
        assertTrue(a.editorDrawn() && a.typingDrawn(), "Import, Keep editing: the editor and its typing are still drawn: ${a.d.lines()}")
        a.keptTheTyping("Import")
    }

    @Test
    fun importLeaveAnswerAsksTheImport() = app(FakeScene.VAULTS, wide = true) { a ->
        a.openTheLoginsEditor()
        a.typeIntoIt()
        val (took, went) = a.pressImport()
        assertTrue(!went && a.asked(), "Import: no leave question to answer Leave to; import asked $went; steps: $took; ${a.said()}")
        assertTrue(a.d.pressLast(discard), "Leave takes the press")
        val asked = a.m.importRequested.value
        assertTrue(asked, "Import, the leave answer: the vault page is asked for the import (its file dialog); ${a.said()}")
    }

    @Test
    fun importWithNothingTypedAsksTheImportAtOnce() = app(FakeScene.VAULTS, wide = true) { a ->
        a.openTheLoginsEditor()
        val (took, went) = a.pressImport()
        assertTrue(went, "Import with nothing typed: expected the import asked at once (its file dialog), no question; steps: $took; ${a.said()}")
    }

    @Test
    fun newWithTypingAsksTheLeaveQuestionAndKeepsTheEditor() = app(FakeScene.VAULTS, wide = true) { a ->
        a.openTheLoginsEditor()
        a.typeIntoIt()
        val took = a.pressNewLogin()
        val asked = a.asked()
        val open = a.editorDrawn()
        val kept = a.typingDrawn()
        val fresh = newLogin in a.d.lines()
        assertTrue(
            asked && open && kept && !fresh,
            "New with typing in the editor: expected the editors' leave question, the editor and its typing still drawn, no new " +
                "editor; instead: question drawn $asked, editor drawn $open, typing drawn $kept, new editor drawn $fresh; steps: $took; " +
                "${a.said()}; drawn ${a.d.lines()}",
        )
    }

    @Test
    fun newKeepEditingKeepsTheOldEditorAndItsTyping() = app(FakeScene.VAULTS, wide = true) { a ->
        a.openTheLoginsEditor()
        a.typeIntoIt()
        val took = a.pressNewLogin()
        assertTrue(
            a.asked(),
            "New: no leave question to answer Keep editing to; steps: $took; editor drawn ${a.editorDrawn()}; typing drawn " +
                "${a.typingDrawn()}; ${a.said()}; drawn ${a.d.lines()}",
        )
        assertTrue(a.d.pressLast(keepEditing), "Keep editing takes the press")
        assertTrue(!a.asked(), "New, Keep editing: the question goes; drawn ${a.d.lines()}")
        val fresh = newLogin in a.d.lines()
        val kept = a.typingDrawn()
        assertTrue(kept && !fresh, "New, Keep editing: still the login's editor with the typing; instead: new editor drawn $fresh, typing drawn $kept; ${a.said()}")
        a.keptTheTyping("New")
    }

    @Test
    fun newLeaveAnswerOpensANewEmptyLoginEditor() = app(FakeScene.VAULTS, wide = true) { a ->
        a.openTheLoginsEditor()
        a.typeIntoIt()
        val took = a.pressNewLogin()
        assertTrue(
            a.asked(),
            "New: no leave question to answer Leave to; steps: $took; editor drawn ${a.editorDrawn()}; typing drawn " +
                "${a.typingDrawn()}; ${a.said()}; drawn ${a.d.lines()}",
        )
        assertTrue(a.d.pressLast(discard), "Leave takes the press")
        assertTrue(a.newEditorDrawn(), "New, the leave answer: a new, empty login editor; ${a.said()}; drawn ${a.d.lines()}")
    }

    @Test
    fun newWithNothingTypedOpensTheNewEditorAtOnce() = app(FakeScene.VAULTS, wide = true) { a ->
        a.openTheLoginsEditor()
        val took = a.pressNewLogin()
        val fresh = a.newEditorDrawn()
        val asked = leaveTitle in a.d.lines()
        assertTrue(
            fresh && !asked,
            "New with nothing typed: expected the new, empty login editor at once, no question; instead: new editor drawn $fresh, " +
                "question drawn $asked; steps: $took; ${a.said()}; drawn ${a.d.lines()}",
        )
    }

    // ---- one picture: the window's close with typing, in a two-pane window of a common desktop size ----

    /**
     * The window's close with typing in the login's editor, drawn at 1100 x 800 pixels (density 1, light theme; over the
     * two-pane width, so the list stands beside the editor): the leave question is checked as drawn over the editor and its
     * typing, with the app not ended, and then the picture is written for a person to look at.
     */
    @Test
    fun aPictureOfTheQuestionTheWindowsCloseRaises() = app(windowClose.scene, wide = true, widthPx = PICTURE_WIDTH, heightPx = PICTURE_HEIGHT) { a ->
        assertTrue(
            PICTURE_WIDTH >= TWO_PANE_MIN_WIDTH.value,
            "control: the picture's window ($PICTURE_WIDTH) is at least the two-pane width ($TWO_PANE_MIN_WIDTH)",
        )
        a.openTheLoginsEditor()
        a.typeIntoIt()
        val took = windowClose.take(a)
        val l = showing(a.d, leaveTitle)
        val question = listOf(leaveTitle, leaveLine, keepEditing, discard).associateWith { it in l }
        val open = save in l
        val kept = l.any { typed in it }
        val stayed = windowClose.notTaken(a)
        assertTrue(
            question.values.all { it } && open && kept && stayed,
            "the window's close with typing at $PICTURE_WIDTH x $PICTURE_HEIGHT: expected the leave question's title, line, " +
                "Keep editing and Leave drawn over the editor and its typing, the app not ended; instead: question drawn $question, " +
                "editor drawn $open, typing drawn $kept, app not ended $stayed; steps: $took; ${a.said()}; drawn $l",
        )
        val dir = File(System.getProperty("andvari.screens.dir") ?: "build/desktop-screens", "leave-roads")
        (a.d as Wide).writePng(File(dir, "light-close-question-1100x800.png"))
    }
}

/** The two-pane window's width and height (one pixel per dp), as the two-pane safety cases draw it wide. */
private const val WIDE_WIDTH = 1600
private const val WIDE_HEIGHT = 4000

/** The picture's window: a common desktop size, over the two-pane width. */
private const val PICTURE_WIDTH = 1100
private const val PICTURE_HEIGHT = 800

/** What a case reads and presses on a drawn app: the kit's own window, or the wide one. */
private interface Screen {
    fun lines(): List<String>
    fun press(text: String): Boolean
    fun pressLast(text: String): Boolean
    fun pressNamed(name: String): Boolean
    fun type(label: String, value: String): Boolean

    /** A control a screen reader names [name] is drawn. */
    fun named(name: String): Boolean = false
    fun close()
}

/** The kit's own window, of the desktop's default width. */
private class Narrow(private val d: RestoreTestKit.Drawn) : Screen {
    override fun lines(): List<String> = d.lines()
    override fun press(text: String): Boolean = d.press(text)
    override fun pressLast(text: String): Boolean = d.pressLast(text)
    override fun pressNamed(name: String): Boolean = d.pressNamed(name)
    override fun type(label: String, value: String): Boolean = d.type(label, value)
    override fun close() {
        d.close()
    }
}

/**
 * [content] drawn in a window [widthPx] wide and [heightPx] high; read and pressed as the kit's own window is, each
 * piece of work on its scene done [alone].
 */
@OptIn(InternalComposeUiApi::class)
private class Wide(widthPx: Int, heightPx: Int, content: @Composable () -> Unit) : Screen {
    private val who = "TypingAskedOnLeavingRoadsTest.Wide"
    private val owners = LinkedHashSet<SemanticsOwner>()
    private val surface = SkiaSurface.makeRasterN32Premul(widthPx, heightPx)
    private var t = 0L
    private val scene = CanvasLayersComposeScene(
        Density(1f), LayoutDirection.Ltr, IntSize(widthPx, heightPx), Dispatchers.Unconfined,
        object : ComposeSceneContext {
            override val platformContext: PlatformContext = object : PlatformContext by PlatformContext.Empty {
                // The window's size, so that a dialog is placed in the window's middle as in the app (the empty
                // context's is zero, which pushes every dialog into the corner). Its focus is the empty context's.
                override val windowInfo: androidx.compose.ui.platform.WindowInfo = object : androidx.compose.ui.platform.WindowInfo {
                    override val isWindowFocused: Boolean get() = PlatformContext.Empty.windowInfo.isWindowFocused

                    @androidx.compose.ui.ExperimentalComposeUiApi
                    override val containerSize: IntSize = IntSize(widthPx, heightPx)
                }

                override val semanticsOwnerListener: PlatformContext.SemanticsOwnerListener = object : PlatformContext.SemanticsOwnerListener {
                    override fun onSemanticsOwnerAppended(semanticsOwner: SemanticsOwner) {
                        owners += semanticsOwner
                    }

                    override fun onSemanticsOwnerRemoved(semanticsOwner: SemanticsOwner) {
                        owners -= semanticsOwner
                    }

                    override fun onSemanticsChange(semanticsOwner: SemanticsOwner) {}

                    override fun onLayoutChange(semanticsOwner: SemanticsOwner, semanticsNodeId: Int) {}
                }
            }
        },
        {},
    )

    init {
        alone { scene.setContent { AndvariDesktopTheme(ThemeMode.Light) { Surface { Column(Modifier.fillMaxSize()) { content() } } } } }
    }

    private fun nodes(): List<SemanticsNode> = owners.toList().flatMap { it.getAllSemanticsNodes(mergingEnabled = false) }

    /**
     * Runs [work] on this thread while the window's thread is held, then lets that thread go and waits until it has
     * done what it was given meanwhile; the hold starts once it has done all it was given before. The window's thread
     * hands each change of the global snapshot on to the scene (Compose's snapshot manager), and for each frame the
     * scene's recomposer takes the changes handed on so far, records them, then empties its list: a change handed on
     * from the window's thread while this thread records is emptied with them unrecorded, and no later frame draws it.
     * Held, the window's thread hands changes on only while this thread waits, as the app's own window does all of
     * this on one thread.
     */
    private fun <T> alone(work: () -> T): T {
        val held = CountDownLatch(1)
        val done = CountDownLatch(1)
        EventQueue.invokeLater {
            held.countDown()
            done.await()
        }
        val r = try {
            assertTrue(held.await(Settle.SETTLE_MS, TimeUnit.MILLISECONDS), "$who: the window's thread did not answer within ${Settle.SETTLE_MS} ms")
            work()
        } finally {
            done.countDown()
        }
        Settle.windowThread(who)
        return r
    }

    /** Three frames, 50 ms apart, as the kit's window draws them. */
    private fun frames() {
        repeat(3) {
            t += 50_000_000L
            surface.canvas.clear(0)
            scene.render(surface.canvas.asComposeCanvas(), t)
        }
    }

    private fun texts(): List<String> = nodes().filter { it.boundsInRoot.let { b -> b.width > 0f && b.height > 0f } }
        .sortedBy { it.boundsInRoot.top }
        .mapNotNull(::textOf)

    override fun lines(): List<String> = alone {
        frames()
        texts()
    }

    /** Presses [start] or its nearest parent that takes a click, as a click on it does; false when none does. */
    private fun click(start: SemanticsNode?): Boolean {
        var n: SemanticsNode? = start
        while (n != null) {
            val click = n.config.getOrNull(SemanticsActions.OnClick)
            if (click != null) return click.action?.invoke() ?: false
            n = n.parent
        }
        return false
    }

    private fun namedNode(name: String): SemanticsNode? =
        nodes().firstOrNull { name in it.config.getOrNull(SemanticsProperties.ContentDescription).orEmpty() }

    override fun press(text: String): Boolean = alone {
        frames()
        click(nodes().firstOrNull { textOf(it) == text })
    }

    override fun pressLast(text: String): Boolean = alone {
        frames()
        click(nodes().lastOrNull { textOf(it) == text })
    }

    override fun pressNamed(name: String): Boolean = alone {
        frames()
        click(namedNode(name))
    }

    override fun named(name: String): Boolean = alone {
        frames()
        namedNode(name) != null
    }

    override fun type(label: String, value: String): Boolean = alone {
        frames()
        setText(label, value)
    }

    /** Types [value] into the field labelled [label] through its own text action; false when no field is labelled so. */
    private fun setText(label: String, value: String): Boolean {
        var n: SemanticsNode? = nodes().firstOrNull { textOf(it) == label } ?: return false
        while (n != null) {
            val set = n.config.getOrNull(SemanticsActions.SetText)
            if (set != null) return set.action?.invoke(AnnotatedString(value)) ?: false
            n = n.parent
        }
        return false
    }

    /** Settles and draws as [lines] does, then writes the last frame drawn to [file] as a PNG. */
    fun writePng(file: File) {
        lines()
        file.parentFile.mkdirs()
        file.writeBytes(assertNotNull(surface.makeImageSnapshot().encodeToData(EncodedImageFormat.PNG)).bytes)
    }

    override fun close() {
        alone { scene.close() }
    }

    private fun textOf(n: SemanticsNode): String? =
        (n.config.getOrNull(SemanticsProperties.Text).orEmpty() + listOfNotNull(n.config.getOrNull(SemanticsProperties.EditableText)))
            .joinToString(" ") { it.text }.takeIf { it.isNotBlank() }
}
