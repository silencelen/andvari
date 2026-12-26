package io.silencelen.andvari.app.autofill

import android.app.Dialog
import android.content.Intent
import android.os.Looper
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import io.silencelen.andvari.app.autofill.BrowserTrustRig.Companion.FIREFOX
import io.silencelen.andvari.app.autofill.BrowserTrustRig.Source
import io.silencelen.andvari.app.trust.AskAgainDialog
import io.silencelen.andvari.app.trust.askTitleFor
import io.silencelen.andvari.core.app.ActionResult
import io.silencelen.andvari.core.app.AskMethod
import io.silencelen.andvari.core.app.AskState
import io.silencelen.andvari.core.app.LoginInput
import io.silencelen.andvari.core.app.SecretUse
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.android.controller.ActivityController
import org.robolectric.annotation.Config
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.test.fail

/**
 * The master password ask's field takes the focus when the ask's dialog opens in a window's FIRST frame, and nothing
 * dies. A window's first traversal composes its content; the ask's Dialog, shown from that composition, gets a window of
 * its own, whose content is composed only in that window's own first traversal, a frame later. An effect launched from
 * the outer composition is dispatched before that traversal, so a focus request made there finds no field yet and
 * throws "FocusRequester is not initialized". The request has to come from inside the dialog's own content.
 *
 * - The value gate ([FillValueGateActivity]) on the ask road, with the rig the fill windows' ask tests share
 *   ([FillConfirmRig]): Ask Again on, no 30 seconds running, the row of a verified browser's page form picked, so the
 *   real engine puts the FILL ask for the row's item on show and the gate's own content composes the real FillAsk and
 *   the real AskPasswordDialog in the gate's first frame. Nothing dies, the field is shown, and the field holds the focus.
 * - The ask over the open vault (the real AskAgainDialog over the real model; here the ask to turn Ask Again off) in a
 *   window's first frame: the same checks.
 * - A control: the same in-app ask opened over a window already drawn, as the app's screens open it. The dialog's window
 *   is then composed in the same frame as the composition that shows it, so its field holds the focus.
 * - A control for the death check: a fault thrown by an effect in a real window's composition reaches the main thread's
 *   uncaught-exception handler, which this test watches. So "nothing died" is no vacuous absence check.
 *
 * An uncaught exception on the main thread kills the app on a phone; this runner only prints it, so the test watches
 * the main thread's handler itself. Presence first: each case proves the ask on show and its dialog drawn before it
 * asserts that nothing died, and ends with the rig's liveness probe after its last frame.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], shadows = [M3cStringsShadow::class])
class FillValueGateAskFocusTest {
    private val fc = FillConfirmRig()
    private val rig get() = fc.rig
    private val ctx get() = fc.ctx
    private val api get() = fc.api

    private val user = "me@example.com"
    private val loginWord = "pw-bank"

    private lateinit var gate: Intent

    /** Every exception that reached the main thread's uncaught-exception handler in this case. */
    private val died = ArrayList<Throwable>()

    private var handlerBefore: Thread.UncaughtExceptionHandler? = null

    @Before
    fun setUp() {
        val main = Looper.getMainLooper().thread
        handlerBefore = main.uncaughtExceptionHandler
        main.uncaughtExceptionHandler = Thread.UncaughtExceptionHandler { _, e -> died += e }
        fc.setUp()
        val content = assertNotNull(api.content, "rig: the vault is open")
        val personal = assertNotNull(content.vaultsForNewItems().firstOrNull { it.personal }, "rig: a personal vault").vaultId
        assertEquals(ActionResult.Ok, runBlocking { content.saveLogin(null, LoginInput("Bank", user, loginWord, listOf("https://bank.example"), "", "", false), personal) })
        rig.install(FIREFOX, Source.PLAY_STORE, rig.cert("the browser's own certificate"))
        assertTrue(BrowserTrustSeam.approve(ctx, FIREFOX, rig.digestOf(FIREFOX)), "rig: the browser is approved")
        val form = rig.pageLoginForm(FIREFOX, "bank.example")
        val rows = rig.datasets(BrowserTrustSeam.directResponse(ctx, content, form))
        assertEquals(1, rows.size, "rig: one login, one row")
        gate = assertNotNull(BrowserTrustSeam.valueGateOf(rows.single()), "rig: the row is behind the value gate")
        assertEquals(FillValueGateActivity::class.java.name, gate.component?.className, "rig: the row's gate is the value gate")
        fc.noGrace()
        assertEquals(emptyList<String>(), died.map { describe(it) }, "rig: nothing died in the set-up")
    }

    @After
    fun tearDown() {
        try {
            fc.tearDown()
        } finally {
            Looper.getMainLooper().thread.uncaughtExceptionHandler = handlerBefore
        }
    }

    // ---- Deaths ----

    /** An exception for a failure's message: its class, its message, and where AskAgainScreens.kt threw it, if there. */
    private fun describe(e: Throwable): String {
        val at = e.stackTrace.firstOrNull { it.className.contains("AskAgainScreens") } ?: e.stackTrace.firstOrNull()
        return "${e.javaClass.name}: ${e.message} (at $at)"
    }

    /** Nothing reached the main thread's uncaught-exception handler: on a phone, each one kills the app. */
    private fun assertNothingDied(case: String) {
        assertEquals(emptyList<String>(), died.map { describe(it) }, "$case: the app died, an uncaught exception reached the main thread")
    }

    /** Runs [check]; a failure's message also names every death seen so far, so a red says what killed the app. */
    private fun <T> naming(check: () -> T): T = try {
        check()
    } catch (e: AssertionError) {
        throw AssertionError("${e.message} [uncaught on the main thread: ${died.map { describe(it) }}]", e)
    }

    // ---- The ask's field ----

    private fun nodesOf(n: SemanticsNode): List<SemanticsNode> = listOf(n) + n.children.flatMap { nodesOf(it) }

    private fun textOf(n: SemanticsNode): String =
        if (SemanticsProperties.Text in n.config) n.config[SemanticsProperties.Text].joinToString("") { it.text } else ""

    /** The dialog's one text field, which is a masked field: the ask's field, shown. */
    private fun askField(case: String, nodes: List<SemanticsNode>): SemanticsNode {
        val fields = nodes.filter { SemanticsActions.SetText in it.config }
        val field = fields.singleOrNull() ?: fail("$case: ${fields.size} text fields in the ask's dialog, not one")
        assertTrue(SemanticsProperties.Password in field.config, "$case: the dialog's field is masked (SemanticsProperties.Password)")
        return field
    }

    /** The ask's field holds the focus: the field's own node says Focused, true. */
    private fun assertFieldHoldsFocus(case: String, dialog: Dialog) {
        val nodes = fc.askNodes(case, dialog)
        val field = askField(case, nodes)
        val focused = nodes.filter { SemanticsProperties.Focused in it.config && it.config[SemanticsProperties.Focused] }
        assertTrue(SemanticsProperties.Focused in field.config, "$case: the ask's field carries a focus state (SemanticsProperties.Focused)")
        assertTrue(
            field.config[SemanticsProperties.Focused],
            "$case: the ask's field holds the focus (focused nodes: ${focused.map { "#${it.id} '${textOf(it)}'" }})",
        )
    }

    // ---- The in-app ask ----

    /** The ask to turn Ask Again off, put on show by the real engine through the model; by master password. */
    private fun raiseInAppAsk(case: String): AskState.Asking {
        fc.model.setAskAgain(false)
        val asking = assertIs<AskState.Asking>(api.snapshot.ask, "$case: turning Ask Again off put the ask on show")
        assertEquals(SecretUse.SETTING_OFF, asking.use, "$case: the ask is the one to turn Ask Again off")
        assertEquals(AskMethod.PASSWORD, asking.method, "$case: the ask is by master password")
        return asking
    }

    /**
     * A plain activity whose content is the in-app ask as the app's screens draw it (AskAgainDialog over the model's
     * snapshots), set right after create as an onCreate sets it; then started, resumed, made visible, given window focus,
     * and run on past a frame.
     */
    private fun launchInAppHost(): ActivityController<ComponentActivity> {
        val model = fc.model
        val c = Robolectric.buildActivity(ComponentActivity::class.java).create()
        fc.launched += c
        c.get().setContent {
            val s by model.api.snapshots.collectAsState(model.api.snapshot)
            AskAgainDialog(model, s)
        }
        c.start().resume().visible().windowFocusChanged(true)
        fc.frame()
        fc.idle()
        return c
    }

    /** The in-app ask's dialog: showing, this test's own, drawing the title of [asking] and one masked field. */
    private fun assertInAppAskDrawn(case: String, asking: AskState.Asking): Dialog {
        val dialog = assertNotNull(fc.showingDialog(), "$case: the ask's dialog is showing (ask ${api.snapshot.ask})")
        val nodes = fc.askNodes(case, dialog)
        val title = assertNotNull(askTitleFor(asking.use, asking.turnsOnFingerprint, asking.forExport), "rig: the ask has a title").shown().toString()
        assertTrue(nodes.any { textOf(it) == title }, "$case: the dialog draws the ask's title \"$title\" (drew ${nodes.map { textOf(it) }.filter { it.isNotEmpty() }})")
        askField(case, nodes)
        return dialog
    }

    // ---- Cases ----

    @Test
    fun theGatesAskInItsFirstFrameKillsNothingShowsTheFieldAndTheFieldHoldsTheFocus() {
        val case = "gate ask, first frame"
        val a = fc.launchWindow(FillValueGateActivity::class.java, gate).get()
        val asking = naming { fc.assertFillAskOnShow(case, a) }
        assertEquals(AskMethod.PASSWORD, asking.method, "$case: the FILL ask is by master password")
        naming { assertFalse(a.isFinishing, "$case: the gate waits on its ask (${fc.stateOf(a)})") }
        val dialog = naming { fc.assertAskDrawn(case) }
        assertNothingDied(case)
        fc.frame()
        naming { assertFieldHoldsFocus(case, dialog) }
        assertTrue(dialog.isShowing, "$case: the ask's dialog still shows")
        assertFalse(a.isFinishing, "$case: the gate still waits on its ask (${fc.stateOf(a)})")
        assertNothingDied(case)
        fc.assertComposeLive(case)
    }

    @Test
    fun anInAppAskInAWindowsFirstFrameKillsNothingShowsTheFieldAndTheFieldHoldsTheFocus() {
        val case = "in-app ask, first frame"
        val asking = raiseInAppAsk(case)
        val c = launchInAppHost()
        val dialog = naming { assertInAppAskDrawn(case, asking) }
        assertNothingDied(case)
        fc.frame()
        naming { assertFieldHoldsFocus(case, dialog) }
        assertIs<AskState.Asking>(api.snapshot.ask, "$case: the ask still stands")
        assertFalse(c.get().isFinishing, "$case: the window still stands")
        assertNothingDied(case)
        fc.assertComposeLive(case)
    }

    @Test
    fun controlAnInAppAskOpenedOverAWindowAlreadyDrawnKillsNothingAndItsFieldHoldsTheFocus() {
        val case = "control, in-app ask opened over a drawn window"
        assertNull(api.snapshot.ask, "rig: no ask is on show before the window is drawn")
        val c = launchInAppHost()
        fc.frame()
        val asking = raiseInAppAsk(case)
        fc.frame()
        fc.frame()
        val dialog = naming { assertInAppAskDrawn(case, asking) }
        assertNothingDied(case)
        naming { assertFieldHoldsFocus(case, dialog) }
        assertFalse(c.get().isFinishing, "$case: the window still stands")
        assertNothingDied(case)
        fc.assertComposeLive(case)
    }

    @Test
    fun controlAFaultThrownByAnEffectInAWindowsCompositionIsSeenAsADeath() {
        val case = "control, the death check"
        val c = Robolectric.buildActivity(ComponentActivity::class.java).create()
        fc.launched += c
        c.get().setContent { LaunchedEffect(Unit) { error("a control fault from an effect") } }
        c.start().resume().visible().windowFocusChanged(true)
        fc.frame()
        fc.idle()
        assertTrue(
            died.size == 1 && died.single().message == "a control fault from an effect",
            "$case: the effect's fault, and only it, reached the main thread's uncaught-exception handler (saw ${died.map { describe(it) }})",
        )
        died.clear()
        fc.assertComposeLive(case)
    }
}
