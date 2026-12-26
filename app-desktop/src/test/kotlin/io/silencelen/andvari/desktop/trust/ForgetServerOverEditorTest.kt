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
import io.silencelen.andvari.core.app.ActionResult
import io.silencelen.andvari.core.app.AppPhase
import io.silencelen.andvari.core.app.AskAgainApi
import io.silencelen.andvari.core.app.CopyKey
import io.silencelen.andvari.core.app.DesktopAppApi
import io.silencelen.andvari.core.app.ForgetServerCheck
import io.silencelen.andvari.core.app.InstanceApi
import io.silencelen.andvari.core.app.InstanceCardState
import io.silencelen.andvari.core.app.InstanceSnapshot
import io.silencelen.andvari.core.app.PlainResult
import io.silencelen.andvari.core.app.ServerKind
import io.silencelen.andvari.core.app.content.VaultContent
import io.silencelen.andvari.core.app.fake.FakeDesktopAppApi
import io.silencelen.andvari.core.app.fake.FakeScene
import io.silencelen.andvari.core.app.fake.FakeScenes
import io.silencelen.andvari.desktop.AndvariDesktopTheme
import io.silencelen.andvari.desktop.ThemeMode
import io.silencelen.andvari.desktop.trust.EditorGenerateRig.Bed
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.jetbrains.skia.Surface as SkiaSurface
import java.awt.EventQueue
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * On the computer's whole drawn app, signed in over a vault holding one login, with the login's editor open: "Forget
 * this server" in the attention area above the vault (on the server's card, on the fork line, beside the update notice)
 * ends the session, so with a field typed (or a file added) in the editor its confirm asks the editors' own leave
 * question first (its title, Keep editing and Leave) and forgets nothing until it is answered, however long the app then
 * draws. Keep editing keeps the session and the typing, and the forget stays dropped once the editor ends (by its Save,
 * or, where saves are held, by its own Cancel and Leave). Leave forgets: the forget itself runs once and is done, the
 * server is gone from the session, and it reaches the shared code only after the content heard that the editor holds no
 * work, so the shared code's note of an editor that went with the forget is not said as well. With nothing typed it
 * forgets at once. In the kit's narrow window the attention area stands above the editor (and moves into the list once
 * the editor goes); in the wide one it heads the list beside it. Pressed and typed into through the nodes' own actions.
 * Where a press finds its node among others of the same words, the forget question is counted drawn before it and gone
 * once the forget ran.
 */
class ForgetServerOverEditorTest {
    private fun w(p: Placeholder): String = UiText.ph(p).shown()
    private val edit = w(Placeholder.ITEM_EDIT_BUTTON)
    private val username = w(Placeholder.ITEM_USERNAME)
    private val save = w(Placeholder.ITEM_SAVE)
    private val editorCancel = w(Placeholder.EDITOR_CANCEL)
    private val leaveTitle = w(Placeholder.EDITOR_DISCARD_TITLE)
    private val keepEditing = w(Placeholder.EDITOR_KEEP_EDITING)
    private val discard = w(Placeholder.EDITOR_DISCARD)
    private val forget = UiText.of(CopyKey.FORGET_THIS_SERVER).shown()
    private val cancel = UiText.of(CopyKey.CANCEL).shown()
    private val notKept = listOf(CopyKey.FORGOT_SERVER_EDITOR_NOT_KEPT, CopyKey.EDITOR_NOT_KEPT).map { UiText.of(it).shown() }
    private val typed = "ana-2"

    /** [inner] as the screens see it; [last] is the last yes or no the open editor gave it about holding work. */
    private class Told(private val inner: VaultContent) : VaultContent by inner {
        var last: Boolean? = null
        override fun editorUnsaved(unsaved: Boolean) {
            last = unsaved
            inner.editorUnsaved(unsaved)
        }
    }

    /**
     * [inner] with the content [own]; each forget of the session's server that reaches the shared code adds to
     * [heardAtForget] what the content had last heard from the editor at that moment, and its answer to [answered]. Each
     * forget of the server at a moved card's new address adds its answer to [otherAnswered]. Everything else goes to
     * [inner] unchanged.
     */
    private class Forgets(private val inner: FakeDesktopAppApi, private val own: Told) : DesktopAppApi by inner, AskAgainApi by inner {
        val heardAtForget = ArrayList<Boolean?>()
        val answered = ArrayList<PlainResult>()
        val otherAnswered = ArrayList<PlainResult>()
        override val content: VaultContent? get() = inner.content?.let { own }
        private val innerInstance = inner.instance
        override val instance: InstanceApi = object : InstanceApi by innerInstance {
            override suspend fun forgetServer(instance: InstanceSnapshot): PlainResult {
                heardAtForget += own.last
                return innerInstance.forgetServer(instance).also { answered += it }
            }

            override suspend fun forgetServerConfirmed(check: ForgetServerCheck): PlainResult {
                heardAtForget += own.last
                return innerInstance.forgetServerConfirmed(check).also { answered += it }
            }

            override suspend fun forgetServerAtNewAddress(card: InstanceCardState.Moved): PlainResult =
                innerInstance.forgetServerAtNewAddress(card).also { otherAnswered += it }

            override suspend fun forgetServerAtNewAddressConfirmed(check: ForgetServerCheck): PlainResult =
                innerInstance.forgetServerAtNewAddressConfirmed(check).also { otherAnswered += it }
        }
    }

    /** One drawn app; [origin] is the address of the server the session is signed in to, read as the app is drawn. */
    private class App(val bed: Bed, val fake: FakeDesktopAppApi, val api: Forgets, val m: TrustModel, val d: ForgetScreen, val origin: String) {
        val signedIn get() = fake.snapshot.phase == AppPhase.UNLOCKED && fake.snapshot.account != null

        /** The session's server is still the one the fake shows: it draws no instance for a server whose pin went. */
        val known get() = fake.snapshot.instance?.label?.origin == origin

        /** No forget of the session's server reached the shared code, and none answered. */
        fun nothingForgotten() = api.heardAtForget.isEmpty() && api.answered.isEmpty()

        /** The app hears the fake's latest state, as its listener does, and draws a few more frames. */
        fun settle() {
            repeat(3) {
                m.onSnapshot(fake.snapshot)
                d.lines()
            }
        }

        fun said() = "phase ${fake.snapshot.phase}, signed in $signedIn, server still known $known, forgets that reached the " +
            "shared code ${api.heardAtForget}, their answers ${api.answered}, held road ${m.leaveAsked.value != null}"
    }

    /**
     * One place the attention area offers "Forget this server": how the vault comes to show it, and which button it is.
     * [savesHeld]: the app holds every save there, so the editor's Save is drawn disabled.
     */
    private class Place(val name: String, val turn: App.() -> Unit, val lastButton: Boolean, val savesHeld: Boolean = false)

    private val forkCard = Place("the server's card after a fork", { fake.script.cardForked() }, lastButton = false)
    private val damagedCard = Place("the server's card with its record damaged", { fake.script.pinRecordDamaged(null) }, lastButton = false)

    /** The damaged record stops the copy too, and the card is not the fork's: the fork line draws its own button, after the card's. */
    private val forkLine = Place("the fork line", { fake.script.pinRecordDamaged(null) }, lastButton = true)

    /** This build too old for the session's server: the vault stays open, and nothing is saved meanwhile. */
    private val updateNotice = Place(
        "beside the update notice",
        {
            assertNotNull(fake.script.server(assertNotNull(fake.snapshot.instance).label.origin)).tooNewForThisBuild = true
            m.run({ vaults.createVault("Trips") })
            assertTrue(m.updateRequiredOn(fake.snapshot), "control: the session's server answered that this build is too old")
        },
        lastButton = false,
        savesHeld = true,
    )

    /**
     * A move to an address this device already pins: the card offers "Forget the other server" and "Forget this server".
     * The fake reads [io.silencelen.andvari.core.app.fake.FakeScript.storeBuild] only on this road; the other address is
     * pinned before the move, since a pin alone publishes nothing.
     */
    private val movedCard = Place(
        "the server's card after a move to an address already pinned",
        {
            fake.script.storeBuild = false
            fake.script.thisDevicePins(fake.script.addServer(MOVED_TO, "Moved", ServerKind.PRIVATE_SERVER))
            fake.script.cardMoved(MOVED_TO)
        },
        lastButton = false,
    )
    private val forgetOther = w(Placeholder.FORGET_OTHER_SERVER)

    private fun app(wide: Boolean, block: (App) -> Unit) {
        val bed = Bed(offerOpen = false)
        val fake = FakeScenes.desktopAt(FakeScene.VAULTS)
        val api = Forgets(fake, Told(bed.fake))
        val m = TrustModel(api, CoroutineScope(Dispatchers.Unconfined), { 0L }).also { it.onSnapshot(api.snapshot) }
        val origin = assertNotNull(fake.snapshot.instance, "bed: the session's server is shown").label.origin
        val d: ForgetScreen = if (wide) ForgetWide(FORGET_WIDE_WIDTH, FORGET_WIDE_HEIGHT) { TrustApp(m, null, "log") } else ForgetNarrow(RestoreTestKit.Drawn { TrustApp(m, null, "log") })
        try {
            block(App(bed, fake, api, m, d, origin))
        } finally {
            d.close()
        }
    }

    private fun showing(d: ForgetScreen, text: String): List<String> {
        var l = d.lines()
        var n = 0
        while (text !in l && n++ < 20) l = d.lines()
        return l
    }

    /** How many nodes of [l] read [text]. */
    private fun many(l: List<String>, text: String): Int = l.count { it == text }

    /** What a page drew before a forget question opened: its Cancel nodes and its "Forget this server" nodes, counted. */
    private class Counted(val cancels: Int, val forgets: Int)

    private fun App.counted(): Counted = d.lines().let { Counted(many(it, cancel), many(it, forget)) }

    /** A forget question is drawn over the page [b] counted: its own Cancel, and its title and its confirm beside the page's buttons. */
    private fun questionUp(b: Counted, l: List<String>): Boolean = many(l, cancel) > b.cancels && many(l, forget) >= b.forgets + 2

    /**
     * The login's editor open, then (with [typing]) a field typed in, (with [file]) a file added to its draft as its
     * "Add file" hands the content the file picked, then the vault turned to show [p]'s button.
     */
    private fun App.editorThen(p: Place, typing: Boolean, file: Boolean = false) {
        assertTrue("Bank" in showing(d, "Bank"), "control: the login is listed: ${d.lines()}")
        assertTrue(d.press("Bank"), "its row opens it")
        assertTrue(edit in showing(d, edit), "control: Edit is drawn: ${d.lines()}")
        assertTrue(d.press(edit), "Edit takes the press")
        assertTrue(save in showing(d, save), "control: the login's editor is open: ${d.lines()}")
        if (typing) {
            assertTrue(d.type(username, typed), "the user name field takes typing")
            d.lines()
        }
        if (file) {
            assertEquals(ActionResult.Ok, runBlocking { bed.fake.addAttachment(FILE_NAME, FILE_BYTES) }, "the editor's draft takes the file")
            d.lines()
            assertEquals(1, bed.fake.state.attachmentDraft?.added?.size, "control: the open editor's draft holds the file added")
        }
        p.turn(this)
        m.onSnapshot(fake.snapshot)
        val l = showing(d, forget)
        val buttons = l.count { it == forget }
        assertTrue(buttons >= (if (p.lastButton) 2 else 1), "control: ${p.name} draws Forget this server beside the open editor ($buttons drawn): $l")
        assertTrue(save in l, "control: the editor is still open as ${p.name} is drawn: $l")
    }

    /** The presses taken, and what the page drew before the forget question opened. */
    private class Pressed(val took: List<String>, val before: Counted)

    /**
     * [p]'s Forget this server, then its question's confirm: the last node reading so, pressed only once the question is
     * counted drawn (its Cancel, its title and its confirm), so that press cannot land on a card's button.
     */
    private fun App.forgetPressed(p: Place): Pressed {
        val before = counted()
        assertTrue(if (p.lastButton) d.pressLast(forget) else d.press(forget), "${p.name}: Forget this server takes the press")
        val l = d.lines()
        assertTrue(questionUp(before, l), "${p.name}: the forget question is drawn before its confirm is pressed: $l")
        assertTrue(d.pressLast(forget), "${p.name}: the question's confirm takes the press")
        d.lines()
        return Pressed(listOf("Forget this server pressed", "the question drawn", "its confirm pressed"), before)
    }

    private fun App.asked(): Boolean {
        val l = showing(d, leaveTitle)
        return leaveTitle in l && keepEditing in l && discard in l
    }

    private fun App.typingDrawn(): Boolean = d.lines().any { typed in it }

    private fun asks(p: Place, wide: Boolean) = app(wide) { a ->
        a.editorThen(p, typing = true)
        val pressed = a.forgetPressed(p)
        val asked = a.asked()
        // However long the app goes on drawing, the forget waits for the answer.
        a.settle()
        val l = a.d.lines()
        val still = leaveTitle in l
        val open = save in l
        val kept = a.typingDrawn()
        assertTrue(
            asked && still && a.signedIn && a.known && a.nothingForgotten() && open && kept,
            "${p.name} (wide $wide) with typing in the editor: expected the editors' leave question, still drawn after more " +
                "frames, still signed in, the server still known, nothing forgotten, the editor and its typing drawn; instead: " +
                "question drawn $asked, still drawn $still, editor drawn $open, typing drawn $kept; steps: ${pressed.took}; " +
                "${a.said()}; drawn $l",
        )
    }

    /** A file added and nothing typed is work not saved too: the forget asks first. */
    private fun asksOverAFile(p: Place, wide: Boolean) = app(wide) { a ->
        a.editorThen(p, typing = false, file = true)
        val pressed = a.forgetPressed(p)
        val asked = a.asked()
        a.settle()
        val l = a.d.lines()
        val open = save in l
        assertTrue(
            asked && leaveTitle in l && a.signedIn && a.known && a.nothingForgotten() && open,
            "${p.name} (wide $wide) with a file added and nothing typed: expected the editors' leave question, still signed " +
                "in, the server still known, nothing forgotten, the editor drawn; instead: question drawn $asked, editor drawn " +
                "$open; steps: ${pressed.took}; ${a.said()}; drawn $l",
        )
    }

    /**
     * Keep editing, then the editor ends: by its Save where saves go, or ([byItsOwnLeave]) by its own Cancel and Leave,
     * as where saves are held (the update notice here; on the shared code's own engine also a stopped copy).
     */
    private fun keeps(p: Place, wide: Boolean, byItsOwnLeave: Boolean = p.savesHeld) = app(wide) { a ->
        a.editorThen(p, typing = true)
        val pressed = a.forgetPressed(p)
        assertTrue(a.asked(), "${p.name} (wide $wide): no leave question to answer Keep editing to; steps: ${pressed.took}; ${a.said()}; drawn ${a.d.lines()}")
        assertTrue(a.d.pressLast(keepEditing), "Keep editing takes the press")
        a.settle()
        val l = a.d.lines()
        val open = save in l
        val kept = a.typingDrawn()
        assertTrue(
            leaveTitle !in l && a.signedIn && a.known && a.nothingForgotten() && a.m.leaveAsked.value == null && open && kept,
            "${p.name} (wide $wide), Keep editing: expected the leave question gone, still signed in, the server still known, " +
                "nothing forgotten, no road held, the editor and its typing drawn; instead: question drawn ${leaveTitle in l}, " +
                "editor drawn $open, typing drawn $kept; ${a.said()}; drawn $l",
        )
        // A forget held past Keep editing that went on once the editor ends would be a forget nobody was asked about.
        if (byItsOwnLeave) a.endedByItsOwnLeave(p, wide) else a.endedBySave(p, wide)
    }

    /** The editor's Save, where saves go: the typing is saved and the editor ends; still no forget. */
    private fun App.endedBySave(p: Place, wide: Boolean) {
        assertTrue(d.press(save), "Save takes the press")
        settle()
        assertEquals(typed, bed.fake.itemDetail(bed.bank)?.username, "${p.name} (wide $wide), Keep editing: the typing was kept, and its Save saved it")
        val l = d.lines()
        assertTrue(
            save !in l && signedIn && known && nothingForgotten() && m.leaveAsked.value == null,
            "${p.name} (wide $wide), Keep editing then Save: expected the editor ended, still signed in, the server still " +
                "known, no forget ever ran and no road held; instead: editor drawn ${save in l}; ${said()}; drawn $l",
        )
    }

    /**
     * Where the app holds saves, the editor's Save is drawn disabled: the editor ends by its own Cancel and that question's
     * Leave instead, throwing the typing away; still no forget. A stopped copy holds saves too on the shared code's own
     * engine (the content says the server stopped), though this fake's content does not: the fork's, the damaged record's
     * and the fork line's roads take this form as well as the Save form.
     */
    private fun App.endedByItsOwnLeave(p: Place, wide: Boolean) {
        assertTrue(d.press(editorCancel), "the editor's own Cancel takes the press")
        assertTrue(asked(), "${p.name} (wide $wide), Keep editing then the editor's Cancel: its leave question is drawn: ${d.lines()}")
        assertTrue(d.pressLast(discard), "its Leave takes the press")
        settle()
        val l = d.lines()
        assertTrue(
            leaveTitle !in l && save !in l && signedIn && known && nothingForgotten() && m.leaveAsked.value == null,
            "${p.name} (wide $wide), Keep editing then the editor's own Cancel and Leave: expected the editor ended, still " +
                "signed in, the server still known, no forget ever ran and no road held; instead: question drawn " +
                "${leaveTitle in l}, editor drawn ${save in l}; ${said()}; drawn $l",
        )
    }

    private fun leaves(p: Place, wide: Boolean) = app(wide) { a ->
        a.editorThen(p, typing = true)
        val pressed = a.forgetPressed(p)
        assertTrue(a.asked(), "${p.name} (wide $wide): no leave question to answer Leave to; steps: ${pressed.took}; ${a.said()}; drawn ${a.d.lines()}")
        assertTrue(a.d.pressLast(discard), "Leave takes the press")
        a.settle()
        val l = a.d.lines()
        assertEquals(
            listOf<Boolean?>(false), a.api.heardAtForget,
            "${p.name} (wide $wide), Leave: one forget reaches the shared code, after the content heard the editor holds no work; ${a.said()}",
        )
        assertEquals(listOf(PlainResult.DONE), a.api.answered, "${p.name} (wide $wide), Leave: the forget itself ran once, and was done; ${a.said()}")
        assertTrue(
            !a.signedIn && !a.known,
            "${p.name} (wide $wide), Leave: the server is forgotten (the fake shows it no more) and the session ends; ${a.said()}; drawn $l",
        )
        assertTrue(
            leaveTitle !in l && !questionUp(pressed.before, l),
            "${p.name} (wide $wide), Leave: the leave question and the forget question are gone; drawn $l",
        )
        val told = notKept.filter { n -> l.any { n in it } }
        assertTrue(told.isEmpty(), "${p.name} (wide $wide), Leave: no line says the editor's changes weren't kept: $told; drawn $l")
    }

    private fun control(p: Place, wide: Boolean) = app(wide) { a ->
        a.editorThen(p, typing = false)
        val pressed = a.forgetPressed(p)
        a.settle()
        val l = a.d.lines()
        val asked = leaveTitle in l
        val up = questionUp(pressed.before, l)
        assertTrue(
            !asked && !up && !a.signedIn && !a.known && a.api.heardAtForget.size == 1 && a.api.answered == listOf(PlainResult.DONE),
            "${p.name} (wide $wide) with nothing typed: expected the server forgotten at once (the forget itself, once, done), " +
                "no question, the forget question gone; instead: leave question drawn $asked, forget question drawn $up; " +
                "steps: ${pressed.took}; ${a.said()}; drawn $l",
        )
    }

    @Test fun forgetOnTheForkCardWithTypingAsksTheLeaveQuestionFirst() = asks(forkCard, wide = false)

    @Test fun forgetOnTheForkCardWithTypingAsksTheLeaveQuestionFirstInAWideWindow() = asks(forkCard, wide = true)

    @Test fun forgetOnTheForkCardWithAFileAddedAndNothingTypedAsksTheLeaveQuestionFirst() = asksOverAFile(forkCard, wide = false)

    @Test fun forgetOnTheForkCardWithAFileAddedAndNothingTypedAsksTheLeaveQuestionFirstInAWideWindow() = asksOverAFile(forkCard, wide = true)

    @Test fun forgetOnTheForkCardKeepEditingKeepsTheSessionAndTheTyping() = keeps(forkCard, wide = false)

    @Test fun forgetOnTheForkCardKeepEditingKeepsTheSessionAndTheTypingInAWideWindow() = keeps(forkCard, wide = true)

    @Test fun forgetOnTheForkCardKeepEditingThenTheEditorsOwnLeaveAsWhereSavesAreHeldForgetsNothing() =
        keeps(forkCard, wide = false, byItsOwnLeave = true)

    @Test fun forgetOnTheForkCardLeaveForgetsWithNoSecondTelling() = leaves(forkCard, wide = false)

    @Test fun forgetOnTheForkCardLeaveForgetsWithNoSecondTellingInAWideWindow() = leaves(forkCard, wide = true)

    @Test fun forgetOnTheForkCardWithNothingTypedForgetsAtOnce() = control(forkCard, wide = false)

    @Test fun forgetOnTheForkCardWithNothingTypedForgetsAtOnceInAWideWindow() = control(forkCard, wide = true)

    @Test fun forgetOnTheDamagedCardWithTypingAsksTheLeaveQuestionFirst() = asks(damagedCard, wide = false)

    @Test fun forgetOnTheDamagedCardKeepEditingKeepsTheSessionAndTheTyping() = keeps(damagedCard, wide = false)

    @Test fun forgetOnTheDamagedCardKeepEditingThenTheEditorsOwnLeaveAsWhereSavesAreHeldForgetsNothing() =
        keeps(damagedCard, wide = false, byItsOwnLeave = true)

    @Test fun forgetOnTheDamagedCardLeaveForgetsWithNoSecondTelling() = leaves(damagedCard, wide = false)

    @Test fun forgetOnTheDamagedCardWithNothingTypedForgetsAtOnce() = control(damagedCard, wide = false)

    @Test fun forgetOnTheForkLineWithTypingAsksTheLeaveQuestionFirst() = asks(forkLine, wide = false)

    @Test fun forgetOnTheForkLineWithTypingAsksTheLeaveQuestionFirstInAWideWindow() = asks(forkLine, wide = true)

    @Test fun forgetOnTheForkLineKeepEditingKeepsTheSessionAndTheTyping() = keeps(forkLine, wide = false)

    @Test fun forgetOnTheForkLineKeepEditingThenTheEditorsOwnLeaveAsWhereSavesAreHeldForgetsNothing() =
        keeps(forkLine, wide = false, byItsOwnLeave = true)

    @Test fun forgetOnTheForkLineLeaveForgetsWithNoSecondTelling() = leaves(forkLine, wide = false)

    @Test fun forgetOnTheForkLineWithNothingTypedForgetsAtOnce() = control(forkLine, wide = false)

    @Test fun forgetBesideTheUpdateNoticeWithTypingAsksTheLeaveQuestionFirst() = asks(updateNotice, wide = false)

    @Test fun forgetBesideTheUpdateNoticeWithTypingAsksTheLeaveQuestionFirstInAWideWindow() = asks(updateNotice, wide = true)

    @Test fun forgetBesideTheUpdateNoticeKeepEditingKeepsTheSessionAndTheTyping() = keeps(updateNotice, wide = false)

    @Test fun forgetBesideTheUpdateNoticeKeepEditingKeepsTheSessionAndTheTypingInAWideWindow() = keeps(updateNotice, wide = true)

    @Test fun forgetBesideTheUpdateNoticeLeaveForgetsWithNoSecondTelling() = leaves(updateNotice, wide = false)

    @Test fun forgetBesideTheUpdateNoticeLeaveForgetsWithNoSecondTellingInAWideWindow() = leaves(updateNotice, wide = true)

    @Test fun forgetBesideTheUpdateNoticeWithNothingTypedForgetsAtOnce() = control(updateNotice, wide = false)

    @Test fun forgetOnTheMovedCardWithTypingAsksTheLeaveQuestionFirst() = asks(movedCard, wide = false)

    @Test fun forgetOnTheMovedCardKeepEditingKeepsTheSessionAndTheTyping() = keeps(movedCard, wide = false)

    @Test fun forgetOnTheMovedCardLeaveForgetsWithNoSecondTelling() = leaves(movedCard, wide = false)

    @Test fun forgetOnTheMovedCardWithNothingTypedForgetsAtOnce() = control(movedCard, wide = false)

    /**
     * The other address's forget keeps the session: no editor's question, the editor stays with its typing, and the
     * other server goes from this device (the moved card no longer finds a pin at its new address) while this one stays.
     */
    @Test fun forgetTheOtherServerOnTheMovedCardWithTypingAsksNothingAndTheSessionStays() = app(wide = false) { a ->
        a.editorThen(movedCard, typing = true)
        assertTrue(forgetOther in a.d.lines(), "control: the moved card draws Forget the other server: ${a.d.lines()}")
        val before = a.counted()
        assertTrue(a.d.press(forgetOther), "Forget the other server takes the press")
        val up = a.d.lines()
        // Its question's confirm reads as the question's title does: the last such node is the dialog's button, pressed
        // only once the question is counted drawn.
        assertTrue(questionUp(before, up), "the other server's question is drawn before its confirm is pressed: $up")
        assertTrue(a.d.pressLast(forget), "the other server's question takes its confirm")
        a.settle()
        val l = a.d.lines()
        val asked = leaveTitle in l
        val open = save in l
        val kept = a.typingDrawn()
        val card = a.fake.snapshot.instance?.card
        assertEquals(listOf(PlainResult.DONE), a.api.otherAnswered, "the other server's forget ran once, and was done; ${a.said()}")
        assertEquals(
            false, (card as? InstanceCardState.Moved)?.alreadyPinnedThere,
            "the other server is gone from this device's pins: the moved card finds no pin at $MOVED_TO now; card $card",
        )
        assertTrue(!questionUp(before, l), "the other server's question is gone: $l")
        assertTrue(
            !asked && a.signedIn && a.known && a.nothingForgotten() && a.m.leaveAsked.value == null && open && kept,
            "Forget the other server with typing in the editor: expected no leave question, still signed in, this server " +
                "still known and not forgotten, the editor and its typing drawn; instead: question drawn $asked, editor drawn " +
                "$open, typing drawn $kept; ${a.said()}; drawn $l",
        )
    }
}

/** The two-pane window's width and height (one pixel per dp), over the two-pane width. */
private const val FORGET_WIDE_WIDTH = 1600
private const val FORGET_WIDE_HEIGHT = 4000

/** The address the session's server moved to, one this device already pins. */
private const val MOVED_TO = "https://vault.moved.example"

/** The file added to the editor's draft, and its bytes. */
private const val FILE_NAME = "notes.txt"
private val FILE_BYTES = byteArrayOf(1, 2, 3)

/** What a case reads and presses on a drawn app: the kit's own window, or the wide one. */
private interface ForgetScreen {
    fun lines(): List<String>
    fun press(text: String): Boolean
    fun pressLast(text: String): Boolean
    fun type(label: String, value: String): Boolean
    fun close()
}

/** The kit's own window, of the desktop's default width (one pane: the attention area stands above the editor). */
private class ForgetNarrow(private val d: RestoreTestKit.Drawn) : ForgetScreen {
    override fun lines(): List<String> = d.lines()
    override fun press(text: String): Boolean = d.press(text)
    override fun pressLast(text: String): Boolean = d.pressLast(text)
    override fun type(label: String, value: String): Boolean = d.type(label, value)
    override fun close() {
        d.close()
    }
}

/**
 * [content] drawn in a window [widthPx] wide and [heightPx] high, read and pressed as the kit's own window is, each piece
 * of work on its scene done while the window's thread is held (as TypingAskedOnLeavingRoadsTest's wide window does).
 */
@OptIn(InternalComposeUiApi::class)
private class ForgetWide(widthPx: Int, heightPx: Int, content: @Composable () -> Unit) : ForgetScreen {
    private val who = "ForgetServerOverEditorTest.ForgetWide"
    private val owners = LinkedHashSet<SemanticsOwner>()
    private val surface = SkiaSurface.makeRasterN32Premul(widthPx, heightPx)
    private var t = 0L
    private val scene = CanvasLayersComposeScene(
        Density(1f), LayoutDirection.Ltr, IntSize(widthPx, heightPx), Dispatchers.Unconfined,
        object : ComposeSceneContext {
            override val platformContext: PlatformContext = object : PlatformContext by PlatformContext.Empty {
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

    private fun click(start: SemanticsNode?): Boolean {
        var n: SemanticsNode? = start
        while (n != null) {
            val click = n.config.getOrNull(SemanticsActions.OnClick)
            if (click != null) return click.action?.invoke() ?: false
            n = n.parent
        }
        return false
    }

    override fun press(text: String): Boolean = alone {
        frames()
        click(nodes().firstOrNull { textOf(it) == text })
    }

    override fun pressLast(text: String): Boolean = alone {
        frames()
        click(nodes().lastOrNull { textOf(it) == text })
    }

    override fun type(label: String, value: String): Boolean = alone {
        frames()
        var n: SemanticsNode? = nodes().firstOrNull { textOf(it) == label }
        var done = false
        while (n != null && !done) {
            val set = n.config.getOrNull(SemanticsActions.SetText)
            if (set != null) {
                done = set.action?.invoke(AnnotatedString(value)) ?: false
                n = null
            } else {
                n = n.parent
            }
        }
        done
    }

    override fun close() {
        alone { scene.close() }
    }

    private fun textOf(n: SemanticsNode): String? =
        (n.config.getOrNull(SemanticsProperties.Text).orEmpty() + listOfNotNull(n.config.getOrNull(SemanticsProperties.EditableText)))
            .joinToString(" ") { it.text }.takeIf { it.isNotBlank() }
}
