package io.silencelen.andvari.app.autofill

import android.app.Activity
import android.content.Intent
import android.content.res.Configuration
import io.silencelen.andvari.app.autofill.BrowserTrustRig.Source
import io.silencelen.andvari.app.trust.Placeholder
import io.silencelen.andvari.app.trust.UiText
import io.silencelen.andvari.core.app.FillRequester
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ActivityController
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowToast
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

/**
 * The one-tap confirm before an app gets a login ([AppFillConfirmActivity]), with the real engine behind the app's one
 * session, Ask Again on (it is on unless turned off), on a phone, the vault open and no 30 seconds running, for apps that
 * are neither verified browsers nor Play-installed (their rows need the confirm).
 *
 * The confirm is the choice and the fill ask is the identity:
 * - The card shows with no ask and no value read. The armed tap starts the one pick, which puts the FILL ask over the
 *   card; nothing is handed back before its yes, and the yes gives the login's values.
 * - Cancel, Back, or the window stopping while the ask waits hand back nothing, leave no ask and show no toast.
 * - Right after a fill unlock for this very form the tap fills at once; a second confirm, or another app, asks.
 * - A second tap starts no second pick, and the answer is taken once.
 * - A fold while the ask waits keeps the window and the ask.
 * - A lock while the ask waits ends it, with the confirm's not-filled words.
 * - The app's identity is read again at the answer: a change while the ask waits hands back nothing.
 *
 * The rig (the model, the app installs and their forms, the launch, the Fill press and the teardown of every launched
 * window) is [FillConfirmRig], shared with the card confirm's and the chooser's cases ([CardConfirmAndChooserAskTest]).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], shadows = [M3cStringsShadow::class])
class FillConfirmAskTest {
    private val fc = FillConfirmRig()
    private val rig get() = fc.rig
    private val master get() = fc.master
    private val api get() = fc.api
    private val model get() = fc.model

    /** App X: the app whose login most cases fill. */
    private val appX = "com.example.bankapp"
    private val userX = "me@example.com"
    private val wordX = "pw-bank"

    /** App Y: another app on the phone, with a login of its own. */
    private val appY = "com.example.shopapp"
    private val userY = "you@example.com"
    private val wordY = "pw-shop"

    private lateinit var formX: ParsedForm
    private lateinit var formY: ParsedForm
    private lateinit var confirmX: Intent
    private lateinit var confirmY: Intent

    // ---- The rig's helpers, under the names the cases use ----

    private fun idle() = fc.idle()
    private fun fillUnlock(requester: FillRequester) = fc.fillUnlock(requester)
    private fun pressFill(a: Activity) = fc.pressFill(a)
    private fun pressAskCancel(a: Activity) = fc.pressAskCancel(a)
    private fun fillAsk() = fc.fillAsk()
    private fun assertFillAskOnShow(case: String, a: Activity) = fc.assertFillAskOnShow(case, a)
    private fun handedBack(a: Activity): List<String> = fc.handedBack(a)
    private fun stateOf(a: Activity): String = fc.stateOf(a)
    private fun assertGaveNothing(case: String, a: Activity) = fc.assertGaveNothing(case, a)
    private fun assertEndedSilently(case: String, a: Activity) = fc.assertEndedSilently(case, a)

    private fun launchConfirm(intent: Intent): ActivityController<AppFillConfirmActivity> = fc.launchWindow(AppFillConfirmActivity::class.java, intent)

    private fun assertGaveTheLogin(case: String, a: Activity, user: String = userX, word: String = wordX) {
        assertTrue(a.isFinishing, "$case: the window finished")
        assertEquals(Activity.RESULT_OK, shadowOf(a).resultCode, "$case: the window handed back no values (${stateOf(a)})")
        val values = handedBack(a)
        assertTrue(user in values && word in values, "$case: the values are the login's, got ${values.size} values")
    }

    /** The confirm's own words, from its own string resources. */
    private fun notFilledWords(): String = UiText.ph(Placeholder.FILL_CONFIRM_LOGIN_NOT_FILLED).shown().toString()
    private fun appChangedWords(): String = UiText.ph(Placeholder.FILL_CONFIRM_APP_CHANGED).shown().toString()

    /** App X's confirm launched, Fill pressed, and the FILL ask on show over the card. */
    private fun tapIntoTheAsk(case: String): ActivityController<AppFillConfirmActivity> {
        val c = launchConfirm(confirmX)
        pressFill(c.get())
        assertFillAskOnShow(case, c.get())
        assertFalse(c.get().isFinishing, "$case: the window waits on the ask")
        assertNull(shadowOf(c.get()).resultIntent, "$case: nothing is handed back before the answer")
        return c
    }

    @Before
    fun setUp() {
        fc.setUp()
        fc.addAppLogin("Bank", userX, wordX, appX)
        fc.addAppLogin("Shop", userY, wordY, appY)
        formX = fc.installUnvettedApp(appX)
        formY = fc.installUnvettedApp(appY)
        confirmX = fc.rowWindowOf(formX, AppFillConfirmActivity::class.java)
        confirmY = fc.rowWindowOf(formY, AppFillConfirmActivity::class.java)
        fc.noGrace()
    }

    @After
    fun tearDown() {
        fc.tearDown()
    }

    // ---- A1 ----

    @Test
    fun a1_theCardShowsWithNoAskThenTheTapAsksAndTheYesGivesTheValues() {
        val c = launchConfirm(confirmX)
        val a = c.get()
        val cardAtCreate = !a.isFinishing
        assertNull(fillAsk(), "A1: no ask is on show before the tap")
        pressFill(a)
        assertFillAskOnShow("A1", a)
        assertTrue(cardAtCreate, "A1: the card showed at create")
        assertFalse(a.isFinishing, "A1: the window waits on the ask")
        assertNull(shadowOf(a).resultIntent, "A1: nothing is handed back before the answer")
        model.answerAsk(master.toCharArray())
        idle()
        assertGaveTheLogin("A1 after the yes", a)
    }

    // ---- A2: one test per road ----

    @Test
    fun a2_theDialogsCancelGivesNothing() {
        val a = tapIntoTheAsk("A2 cancel").get()
        pressAskCancel(a)
        idle()
        assertEndedSilently("A2 cancel", a)
    }

    /** The engine ends the ask (not the person): nothing is handed back, and the window says the login was not filled. */
    @Test
    fun a2engine_theEngineEndingTheAskGivesNothingWithTheNotFilledWords() {
        val a = tapIntoTheAsk("A2-engine").get()
        model.cancelAsk()
        idle()
        assertNull(fillAsk(), "A2-engine: no FILL ask is left")
        assertGaveNothing("A2-engine", a)
        assertEquals(notFilledWords(), ShadowToast.getTextOfLatestToast(), "A2-engine: the confirm's not-filled words")
    }

    @Test
    fun a2_backWhileTheAskWaitsGivesNothing() {
        val a = tapIntoTheAsk("A2 back").get()
        a.onBackPressedDispatcher.onBackPressed()
        idle()
        assertEndedSilently("A2 back", a)
    }

    @Test
    fun a2_pauseAndStopWhileTheAskWaitsGivesNothing() {
        val c = tapIntoTheAsk("A2 pause and stop")
        c.pause().stop()
        idle()
        assertEndedSilently("A2 pause and stop", c.get())
    }

    // ---- A3: covered by a fill unlock for this form ----

    /** The first half alone, so its state at base is recorded on its own. */
    @Test
    fun a3_afterAFillUnlockForThisFormTheTapFillsAtOnce() {
        fillUnlock(fillRequester(formX))
        val a = launchConfirm(confirmX).get()
        assertFalse(a.isFinishing, "A3 covered: the card shows (${stateOf(a)})")
        assertNull(fillAsk(), "A3 covered: no ask before the tap")
        pressFill(a)
        assertNull(api.snapshot.ask, "A3 covered: the tap asks nothing")
        assertGaveTheLogin("A3 covered", a)
    }

    @Test
    fun a3_aSecondConfirmForTheSameFormAsks() {
        fillUnlock(fillRequester(formX))
        val first = launchConfirm(confirmX).get()
        pressFill(first)
        assertNull(api.snapshot.ask, "A3 covered: the first tap asks nothing")
        assertGaveTheLogin("A3 covered", first)
        val second = launchConfirm(confirmX).get()
        assertFalse(second.isFinishing, "A3 second confirm: the card shows")
        pressFill(second)
        assertFillAskOnShow("A3 second confirm", second)
        assertNull(shadowOf(second).resultIntent, "A3 second confirm: nothing is handed back before the answer")
        fc.assertAskDrawn("A3 second confirm")
    }

    // ---- The rig's shadow: material3's own m3c strings answered, nothing else ----

    /** A rig control: under the shadow an m3c id answers material3's text, a framework id is untouched, a missing app id still throws. */
    @Test
    fun rig_theShadowAnswersOnlyMaterial3sM3cStrings() {
        val res = rig.ctx.resources
        val m3c = M3cStringsShadow.m3cIds()
        assertTrue(m3c.isNotEmpty(), "rig: material3's R.string has m3c_* fields")
        val dialogId = m3c.entries.single { it.value == "m3c_dialog" }.key
        assertEquals("Dialog", res.getString(dialogId), "rig: m3c_dialog answers material3's own text")
        assertEquals("OK", res.getString(android.R.string.ok), "rig: a framework string passes through untouched")
        // The app (namespace com.silencelen.andvari) has no string resources of its own: an id in its 0x7f space that is
        // not an m3c id is a missing app string, and it must still throw.
        val appId = (0x7f13ffff downTo 0x7f130000).first { it !in m3c.keys }
        kotlin.test.assertFailsWith<android.content.res.Resources.NotFoundException>("rig: a missing app string still throws") { res.getString(appId) }
    }

    /** A rig control: the compose-ui id the shadow names answers from the fixture, and one it does NOT name (close_drawer) still throws. */
    @Test
    fun rig_aComposeUiStringTheShadowDoesNotNameStillThrows() {
        val res = rig.ctx.resources
        val ui = Class.forName("androidx.compose.ui.R\$string")
        val errorMessage = ui.getField("default_error_message").getInt(null)
        val closeDrawer = ui.getField("close_drawer").getInt(null)
        val answered = M3cStringsShadow.answeredIds()
        assertEquals("default_error_message", answered[errorMessage], "rig: the named compose-ui id is in the answered set")
        assertTrue(res.getString(errorMessage).isNotEmpty(), "rig: the named compose-ui id answers text from the fixture")
        assertTrue(closeDrawer !in answered.keys, "rig: close_drawer is not in the answered set")
        kotlin.test.assertFailsWith<android.content.res.Resources.NotFoundException>("rig: an unnamed compose-ui string still throws") { res.getString(closeDrawer) }
    }

    // ---- D: the ask's dialog really drawn, on the PASSWORD road ----

    @Test
    fun dA1_theDialogDrawsTheAskAndTheMasterTypedThereGivesTheLogin() {
        val a = tapIntoTheAsk("D-A1").get()
        val dialog = fc.assertAskDrawn("D-A1")
        fc.typeIntoAsk("D-A1", dialog, master)
        fc.clickAskConfirm("D-A1", dialog)
        idle()
        assertNull(fillAsk(), "D-A1: no FILL ask is left after the yes")
        assertGaveTheLogin("D-A1 after the yes", a)
    }

    @Test
    fun dA2_aWrongMasterTypedInTheDialogHandsBackNothingAndTheAskStands() {
        val a = tapIntoTheAsk("D-A2").get()
        val dialog = fc.assertAskDrawn("D-A2")
        fc.typeIntoAsk("D-A2", dialog, "not the master 0")
        fc.clickAskConfirm("D-A2", dialog)
        idle()
        assertFalse(a.isFinishing, "D-A2: the window still waits (${stateOf(a)})")
        assertNull(shadowOf(a).resultIntent, "D-A2: nothing is handed back")
        kotlin.test.assertNotNull(fillAsk(), "D-A2: the ask still stands after a wrong master")
        assertTrue(dialog.isShowing, "D-A2: the ask's dialog still shows")
    }

    @Test
    fun dA3_theDialogsOwnCancelReachesStopWaitingAndGivesNothing() {
        val a = tapIntoTheAsk("D-A3").get()
        val dialog = fc.assertAskDrawn("D-A3")
        fc.clickAskCancel("D-A3", dialog)
        idle()
        assertEndedSilently("D-A3", a)
    }

    /** A control: a FILL ask on ANOTHER item stands, and the confirm window for app X draws no dialog. */
    @Test
    fun dA4_anAskOnAnotherItemDrawsNoDialogInTheConfirm() {
        val content = kotlin.test.assertNotNull(api.content, "rig: the vault is open")
        val shop = kotlin.test.assertNotNull(ContentFill.offersFor(content, formY, trusted = false).firstOrNull { it.doc.name == "Shop" }, "rig D-A4: the login Shop is offered").itemId
        api.fillOnePick(shop, FillRequester(appY, null)) { }
        idle()
        assertEquals(shop, fillAsk()?.itemId, "rig D-A4: the pick of Shop put a FILL ask on show (ask ${api.snapshot.ask})")
        val a = launchConfirm(confirmX).get()
        fc.frame()
        assertEquals(shop, fillAsk()?.itemId, "D-A4: the ask on Shop still stands (${stateOf(a)})")
        assertNull(fc.showingDialog(), "D-A4: the confirm for app X draws no dialog for an ask on another item")
    }

    /**
     * The control in its overtaking form: the confirm's own pick waits with its ask on show, then a FILL ask on ANOTHER
     * item is raised. The engine holds one ask: the new ask replaces the waiting one, and the waiting pick is answered
     * with nothing at once. The confirm draws no dialog for the other item's ask, hands back nothing for its own item,
     * and shows the not-filled words (only the person's own cancel is silent).
     */
    @Test
    fun dA4b_anAskOnAnotherItemOvertakingTheWaitingConfirmDrawsNoDialogAndGivesNothing() {
        val a = tapIntoTheAsk("D-A4b").get()
        fc.assertPasswordRoad("D-A4b")
        val content = kotlin.test.assertNotNull(api.content, "rig: the vault is open")
        val shop = kotlin.test.assertNotNull(ContentFill.offersFor(content, formY, trusted = false).firstOrNull { it.doc.name == "Shop" }, "rig D-A4b: the login Shop is offered").itemId
        api.fillOnePick(shop, FillRequester(appY, null)) { }
        fc.frame()
        assertNull(fc.showingDialog(), "D-A4b: the confirm for app X draws no dialog for the ask on another item (${stateOf(a)})")
        assertGaveNothing("D-A4b", a)
        assertEquals(shop, fillAsk()?.itemId, "D-A4b: the ask on Shop overtook the confirm's ask (${stateOf(a)})")
        assertEquals(notFilledWords(), ShadowToast.getTextOfLatestToast(), "D-A4b: the confirm's not-filled words")
    }

    // ---- D-A4b: only this window's ask, after an overtake (the value gate's D-G5 (b), D-G6 and D-G7 shape) ----

    /** The confirm overtaken: its own dialog proven drawn before, the other ask's item, and how often its pick was answered. */
    private class Overtaken(val a: androidx.activity.ComponentActivity, val dialog: android.app.Dialog, val other: String, val otherAnswers: IntArray)

    /**
     * Presence first: app X's confirm waits with its own ask on show and its own dialog drawn for it. Then app Y's pick
     * raises a FILL ask on the login Shop (cross-item) or, with [sameItem], on app X's own login (the same item from
     * another requester), and that ask replaces the confirm's. The confirm's pick is answered with nothing (it finished
     * and handed back nothing), the other ask is on show, and the other pick still waits.
     */
    private fun overtaken(case: String, sameItem: Boolean): Overtaken {
        val a = tapIntoTheAsk(case).get()
        val own = kotlin.test.assertNotNull(kotlin.test.assertNotNull(fillAsk(), "$case: the confirm's own ask").itemId, "$case: the confirm's own ask names its item")
        val dialog = fc.assertAskDrawn(case)
        val content = kotlin.test.assertNotNull(api.content, "rig: the vault is open")
        val other = if (sameItem) {
            own
        } else {
            kotlin.test.assertNotNull(ContentFill.offersFor(content, formY, trusted = false).firstOrNull { it.doc.name == "Shop" }, "rig $case: the login Shop is offered").itemId
        }
        val otherAnswers = IntArray(1)
        api.fillOnePick(other, FillRequester(appY, null)) { otherAnswers[0]++ }
        fc.frame()
        assertGaveNothing("$case after the overtake", a)
        assertEquals(other, fillAsk()?.itemId, "$case: the other ask overtook the confirm's ask (${stateOf(a)})")
        assertEquals(0, otherAnswers[0], "$case: the other pick waits on its ask before the confirm's action (${stateOf(a)})")
        return Overtaken(a, dialog, other, otherAnswers)
    }

    /** After the confirm's [what] in its [acted] showing dialog(s): the other ask still stands and the other pick still waits. */
    private fun assertOtherStillStands(case: String, o: Overtaken, what: String, acted: Int) {
        val askAfter = fillAsk()?.itemId
        val state = stateOf(o.a)
        assertEquals(o.other, askAfter, "$case: the confirm's $what in its $acted showing dialog(s) left the other ask standing, not answered or cancelled from this window ($state)")
        assertEquals(0, o.otherAnswers[0], "$case: the other pick still waits after the confirm's $what; nothing ended it from the confirm's window ($state)")
        assertGaveNothing("$case after the confirm's $what", o.a)
    }

    /** After the overtake and a frame no dialog shows, so there is nothing to type the master into; the other ask stands. */
    private fun typedAfterTheOvertake(case: String, sameItem: Boolean) {
        val o = overtaken(case, sameItem)
        fc.frame()
        assertNull(fc.showingDialog(), "$case: no dialog shows after the overtake, so there is nothing to type into (${stateOf(o.a)})")
        idle()
        assertOtherStillStands(case, o, "typed master and confirm", 0)
        fc.assertComposeLive(case)
    }

    /** D-A4b typed: a CROSS-item overtake; the master typed into the confirm's still-showing dialog answers nothing. */
    @Test
    fun dA4b_typed() {
        typedAfterTheOvertake("D-A4b typed", sameItem = false)
    }

    /** D-A4b same item typed: app Y's ask on app X's own login; the master typed into the confirm's dialog answers nothing. */
    @Test
    fun dA4b_sameItemTyped() {
        typedAfterTheOvertake("D-A4b same item typed", sameItem = true)
    }

    /** The text of [n] and its subtree, in the same order the rig reads a node's words. */
    private fun subtreeTextOf(n: androidx.compose.ui.semantics.SemanticsNode): String {
        val key = androidx.compose.ui.semantics.SemanticsProperties.Text
        val own = if (key in n.config) n.config[key].joinToString("") { it.text } else ""
        return own + n.children.joinToString("") { subtreeTextOf(it) }
    }

    /**
     * The stale dialog's confirm pressed with NO frame: the one clickable node (not the field) with the ASK_CONFIRM
     * words, read from [dialog]'s semantics as they stand now, and its OnClick action invoked directly. Not
     * fc.clickAskConfirm, which drives a frame right after its click.
     */
    private fun pressConfirmWithNoFrame(case: String, dialog: android.app.Dialog) {
        val words = UiText.ph(Placeholder.ASK_CONFIRM).shown().toString()
        val confirm = fc.askNodes(case, dialog).filter {
            androidx.compose.ui.semantics.SemanticsActions.OnClick in it.config &&
                androidx.compose.ui.semantics.SemanticsActions.SetText !in it.config &&
                subtreeTextOf(it) == words
        }.singleOrNull() ?: kotlin.test.fail("$case: no one confirm button \"$words\" in the stale dialog")
        val clicked = confirm.config[androidx.compose.ui.semantics.SemanticsActions.OnClick].action?.invoke()
        assertEquals(true, clicked, "$case: the stale dialog's confirm node took the click")
    }

    /**
     * D-A4b stale confirm: the confirm's own dialog drawn and the master typed into it; then app Y's pick on app X's own
     * login (the same item from another requester), raised straight through the engine; then, with NO frame driven, the
     * stale dialog's confirm pressed. The other ask still stands, the other pick still waits and the confirm hands back
     * nothing. Then one frame: no dialog shows, and Compose is live.
     */
    @Test
    fun dA4b_staleConfirmBeforeTheNextFrame() {
        val case = "D-A4b stale confirm before the next frame"
        val a = tapIntoTheAsk(case).get()
        val own = kotlin.test.assertNotNull(kotlin.test.assertNotNull(fillAsk(), "$case: the confirm's own ask").itemId, "$case: the confirm's own ask names its item")
        val dialog = fc.assertAskDrawn(case)
        fc.typeIntoAsk(case, dialog, master)
        val frames = IntArray(1)
        android.view.Choreographer.getInstance().postFrameCallback { frames[0]++ }
        val clockBefore = android.os.SystemClock.uptimeMillis()
        val otherAnswers = IntArray(1)
        api.fillOnePick(own, FillRequester(appY, null)) { otherAnswers[0]++ }
        val clockAfterOvertake = android.os.SystemClock.uptimeMillis()
        assertEquals(own, fillAsk()?.itemId, "$case: the other requester's ask on the same item is on show (${stateOf(a)})")
        assertEquals(0, otherAnswers[0], "$case: the other pick waits on its ask before the press (${stateOf(a)})")
        assertTrue(dialog.isShowing, "$case: the stale dialog still shows at the press")
        pressConfirmWithNoFrame(case, dialog)
        val clockAfterPress = android.os.SystemClock.uptimeMillis()
        println("$case: main looper clock (ms): before the overtake $clockBefore, after it $clockAfterOvertake, after the press $clockAfterPress; Choreographer frames since before the overtake: ${frames[0]}")
        assertEquals(0, frames[0], "$case: no frame ran between the overtake and the press (a Choreographer frame callback posted before the overtake has not run; clock $clockBefore, $clockAfterOvertake, $clockAfterPress)")
        assertEquals(own, fillAsk()?.itemId, "$case: the stale confirm left the other requester's ask standing, not answered (${stateOf(a)})")
        assertEquals(0, otherAnswers[0], "$case: the other pick still waits; the stale confirm did not answer it (${stateOf(a)})")
        assertGaveNothing("$case after the stale confirm", a)
        fc.frame()
        assertEquals(own, fillAsk()?.itemId, "$case: after the next frame the other requester's ask still stands, not answered (${stateOf(a)})")
        assertEquals(0, otherAnswers[0], "$case: after the next frame the other pick still waits (${stateOf(a)})")
        assertNull(fc.showingDialog(), "$case: after the next frame no dialog shows (${stateOf(a)})")
        fc.assertComposeLive(case)
    }

    /** D-A4b cancel: after a cross-item overtake and a frame no dialog shows, so there is no Cancel node; the other ask stands. */
    @Test
    fun dA4b_cancel() {
        val case = "D-A4b cancel"
        val o = overtaken(case, sameItem = false)
        fc.frame()
        assertNull(fc.showingDialog(), "$case: no dialog shows after the overtake, so there is no Cancel node to press (${stateOf(o.a)})")
        idle()
        assertOtherStillStands(case, o, "own Cancel", 0)
        fc.assertComposeLive(case)
    }

    /**
     * D-A4b back: after a cross-item overtake, Back cancels nothing. While the confirm's own dialog shows it holds the
     * focus, so Back reaches the dialog (its onBackPressed), and the dialog is proven the window's own and showing right
     * at the press; with no dialog showing, Back reaches the window itself (its dispatcher).
     */
    @Test
    fun dA4b_back() {
        val case = "D-A4b back"
        val o = overtaken(case, sameItem = false)
        val acted = if (o.dialog.isShowing) 1 else 0
        if (acted == 1) {
            fc.assertOwnDialog(case, o.dialog)
            assertTrue(o.dialog.isShowing, "$case: the confirm's own dialog shows at the Back press")
            @Suppress("DEPRECATION")
            o.dialog.onBackPressed()
        } else {
            assertNull(fc.showingDialog(), "$case: no dialog shows after the overtake, so Back reaches the window itself (${stateOf(o.a)})")
            o.a.onBackPressedDispatcher.onBackPressed()
        }
        fc.frame()
        idle()
        assertOtherStillStands(case, o, "Back", acted)
        fc.assertComposeLive(case)
    }

    // ---- A4: another requester ----

    @Test
    fun a4_aFillUnlockForAppXLetsAppYsConfirmAskAndXStillFillsAtOnce() {
        fillUnlock(fillRequester(formX))
        val y = launchConfirm(confirmY).get()
        pressFill(y)
        assertFillAskOnShow("A4 app Y", y)
        assertNull(shadowOf(y).resultIntent, "A4 app Y: nothing is handed back before the answer")
        model.cancelAsk()
        idle()
        assertGaveNothing("A4 app Y after the cancel", y)
        val x = launchConfirm(confirmX).get()
        assertFalse(x.isFinishing, "A4 app X: the card shows")
        pressFill(x)
        assertNull(api.snapshot.ask, "A4 app X: the tap asks nothing")
        assertGaveTheLogin("A4 app X", x)
    }

    // ---- A5: taken once ----

    @Test
    fun a5_twoTapsGiveOneAskAndOneResult() {
        val c = launchConfirm(confirmX)
        val a = c.get()
        pressFill(a)
        val first = assertFillAskOnShow("A5 first tap", a)
        pressFill(a)
        assertEquals(first, fillAsk(), "A5 second tap: the same ask, no second pick")
        model.answerAsk(master.toCharArray())
        idle()
        assertNull(fillAsk(), "A5: no second ask after the yes")
        assertGaveTheLogin("A5 after the yes", a)
        val given = handedBack(a)
        model.cancelAsk()
        model.answerAsk(master.toCharArray())
        idle()
        assertEquals(Activity.RESULT_OK, shadowOf(a).resultCode, "A5: a late answer changes nothing")
        assertEquals(given, handedBack(a), "A5: a late answer changes the values")
    }

    // ---- A6: fold ----

    @Test
    fun a6_aFoldWhileTheAskWaitsKeepsTheWindowAndTheAsk() {
        val c = tapIntoTheAsk("A6 before the fold")
        val a = c.get()
        val folded = Configuration(a.resources.configuration).apply {
            screenWidthDp = 673
            screenHeightDp = 841
            smallestScreenWidthDp = 673
        }
        c.configurationChange(folded)
        idle()
        assertSame(a, c.get(), "A6: the fold kept the same window")
        assertFillAskOnShow("A6 after the fold", c.get())
        assertFalse(a.isFinishing, "A6: the window still waits on the ask")
        model.answerAsk(master.toCharArray())
        idle()
        assertGaveTheLogin("A6 after the yes", a)
    }

    // ---- A7: a lock while waiting ----

    @Test
    fun a7_aLockWhileTheAskWaitsEndsItWithTheNotFilledWords() {
        val a = tapIntoTheAsk("A7").get()
        api.lock()
        model.onSnapshot(api.snapshot)
        idle()
        assertNull(fillAsk(), "A7: the lock ended the ask")
        assertGaveNothing("A7", a)
        assertEquals(notFilledWords(), ShadowToast.getTextOfLatestToast(), "A7: the confirm's not-filled words")
    }

    // ---- N7b: the identity read again at the answer ----

    @Test
    fun n7b_anIdentityChangeWhileTheAskWaitsHandsBackNothing() {
        val a = tapIntoTheAsk("N7b").get()
        rig.install(appX, Source.PACKAGE_INSTALLER, rig.cert("another maker"))
        model.answerAsk(master.toCharArray())
        idle()
        assertGaveNothing("N7b after the yes", a)
        assertEquals(appChangedWords(), ShadowToast.getTextOfLatestToast(), "N7b: the confirm's app-changed words")
    }
}
