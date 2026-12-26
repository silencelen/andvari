package io.silencelen.andvari.app.autofill

import android.app.Activity
import android.app.Dialog
import android.content.Intent
import androidx.fragment.app.FragmentActivity
import io.silencelen.andvari.app.autofill.BrowserTrustRig.Companion.FIREFOX
import io.silencelen.andvari.app.autofill.BrowserTrustRig.Source
import io.silencelen.andvari.core.app.ActionResult
import io.silencelen.andvari.core.app.CardInput
import io.silencelen.andvari.core.app.FillRequester
import io.silencelen.andvari.core.app.LoginInput
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The value gate's own ask dialog ([FillValueGateActivity]) really drawn, on the PASSWORD road, with the rig the fill
 * windows' ask tests share ([FillConfirmRig]) and the material3-only string shadow ([M3cStringsShadow]). The gate is
 * fired from the row of a verified browser's page form, as [FillValueGateAskTest] builds it, for a login row and for a
 * card row; the vault is open and no 30 seconds run. The rig's launch also makes the gate visible, so its content is
 * attached and composed and its ask's dialog can be drawn.
 * - The gate's pick asks; the dialog draws the FILL ask's title, a secret field and a secure window; the master typed
 *   there and its own confirm give the row's values.
 * - A wrong master typed there hands back nothing and the ask stands.
 * - Its own Cancel gives nothing, leaves no ask and shows no toast.
 * - A control: a FILL ask on another item stands while the gate waits, and the gate draws no dialog for it.
 * - Only this window's ask: after another ask overtakes the gate's (on another item, or on the same item from another
 *   requester), nothing in the gate's still-showing dialog acts on that other ask. The master typed there answers
 *   nothing (D-G5 (b), D-G6); its Cancel and its Back cancel nothing (D-G7).
 * - The confirm's typed master is zeroed on both roads: a refused confirm answers nothing and zeroes it (D-G8 (a)); this
 *   window's own confirm answers and it is zeroed after (D-G8 (b)).
 * Every case with an absence check first proves the gate's own dialog drawn, and ends with the rig's liveness probe
 * after its last frame. The rig's setUp proves no dialog shows from an earlier test, and every dialog a check reads
 * belongs to a window this test launched.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], shadows = [M3cStringsShadow::class])
class FillValueGateDrawTest {
    private val fc = FillConfirmRig()
    private val rig get() = fc.rig
    private val ctx get() = fc.ctx
    private val master get() = fc.master
    private val api get() = fc.api

    private val user = "me@example.com"
    private val loginWord = "pw-bank"
    private val cardHolder = "Me Example"
    private val cardNumber = "4111111111111111"
    private val cardMonth = "07"
    private val cardYear = "2031"
    private val cardCode = "123"

    /** App S: an unvetted app with a login of its own, whose pick puts the control's ask on another item. */
    private val appS = "com.example.shopapp"

    private lateinit var form: ParsedForm
    private lateinit var gate: Intent

    @Before
    fun setUp() {
        fc.setUp()
        val content = assertNotNull(api.content, "rig: the vault is open")
        val personal = assertNotNull(content.vaultsForNewItems().firstOrNull { it.personal }, "rig: a personal vault").vaultId
        assertEquals(ActionResult.Ok, runBlocking { content.saveLogin(null, LoginInput("Bank", user, loginWord, listOf("https://bank.example"), "", "", false), personal) })
        assertEquals(ActionResult.Ok, runBlocking { content.saveCard(null, CardInput("Visa", cardHolder, cardNumber, cardMonth, cardYear, cardCode, "", "", false), personal) })

        rig.install(FIREFOX, Source.PLAY_STORE, rig.cert("the browser's own certificate"))
        assertTrue(BrowserTrustSeam.approve(ctx, FIREFOX, rig.digestOf(FIREFOX)), "rig: the browser is approved")
        form = rig.pageLoginForm(FIREFOX, "bank.example")
        val rows = rig.datasets(BrowserTrustSeam.directResponse(ctx, content, form))
        assertEquals(1, rows.size, "rig: one login, one row")
        gate = assertNotNull(BrowserTrustSeam.valueGateOf(rows.single()), "rig: the row is behind the value gate")
        assertEquals(FillValueGateActivity::class.java.name, gate.component?.className, "rig: the row's gate is the value gate")
        fc.noGrace()
    }

    @After
    fun tearDown() {
        fc.tearDown()
    }

    /** The gate fired from [intent] (the login's row by default) by the rig's launch. */
    private fun launchGate(intent: Intent = gate): Activity = fc.launchWindow(FillValueGateActivity::class.java, intent).get()

    /** The gate fired from [intent], and the FILL ask on show while it waits. */
    private fun gateIntoTheAsk(case: String, intent: Intent = gate): Activity {
        val a = launchGate(intent)
        fc.assertFillAskOnShow(case, a)
        assertFalse(a.isFinishing, "$case: the gate waits on the ask")
        assertNull(shadowOf(a).resultIntent, "$case: nothing is handed back before the answer")
        return a
    }

    private fun assertGaveValues(case: String, a: Activity): List<String> {
        assertNull(fc.fillAsk(), "$case: no FILL ask is left after the yes")
        assertTrue(a.isFinishing, "$case: the gate finished")
        assertEquals(Activity.RESULT_OK, shadowOf(a).resultCode, "$case: the gate handed back no values (${fc.stateOf(a)})")
        return fc.handedBack(a)
    }

    @Test
    fun dG1_theGatesDialogDrawsTheAskAndTheMasterTypedThereGivesTheLogin() {
        val a = gateIntoTheAsk("D-G1")
        val dialog = fc.assertAskDrawn("D-G1")
        fc.typeIntoAsk("D-G1", dialog, master)
        fc.clickAskConfirm("D-G1", dialog)
        fc.idle()
        val values = assertGaveValues("D-G1 after the yes", a)
        assertTrue(user in values && loginWord in values, "D-G1 after the yes: the values are the login's, got ${values.size} values")
        fc.assertComposeLive("D-G1")
    }

    @Test
    fun dG2_aWrongMasterTypedInTheGatesDialogHandsBackNothingAndTheAskStands() {
        val a = gateIntoTheAsk("D-G2")
        val dialog = fc.assertAskDrawn("D-G2")
        fc.typeIntoAsk("D-G2", dialog, "not the master 0")
        fc.clickAskConfirm("D-G2", dialog)
        fc.idle()
        assertFalse(a.isFinishing, "D-G2: the gate still waits (${fc.stateOf(a)})")
        assertNull(shadowOf(a).resultIntent, "D-G2: nothing is handed back")
        assertNotNull(fc.fillAsk(), "D-G2: the ask still stands after a wrong master")
        assertTrue(dialog.isShowing, "D-G2: the ask's dialog still shows")
        fc.assertComposeLive("D-G2")
    }

    @Test
    fun dG3_theGatesDialogsOwnCancelGivesNothing() {
        val a = gateIntoTheAsk("D-G3")
        val dialog = fc.assertAskDrawn("D-G3")
        fc.clickAskCancel("D-G3", dialog)
        fc.idle()
        fc.assertEndedSilently("D-G3", a)
        fc.assertComposeLive("D-G3")
    }

    @Test
    fun dG4_onACardRowTheGatesDialogGivesTheCardWithinTheRowsFields() {
        val content = assertNotNull(api.content, "rig: the vault is open")
        val cardId = assertNotNull(content.fillCards().singleOrNull { it.name == "Visa" }, "rig: the seeded card").itemId
        val cardForm = rig.pageCardForm(FIREFOX, "shop.example")
        val a = gateIntoTheAsk("D-G4", FillValueGateActivity.bake(ctx, cardForm, cardId))
        val dialog = fc.assertAskDrawn("D-G4")
        fc.typeIntoAsk("D-G4", dialog, master)
        fc.clickAskConfirm("D-G4", dialog)
        fc.idle()
        val values = assertGaveValues("D-G4 after the yes", a)
        assertTrue(values.any { v -> v.filter { it.isDigit() } == cardNumber }, "D-G4 after the yes: the card's number is handed back, got ${values.size} values")
        val cardsOwn = { v: String ->
            v.filter { it.isDigit() } == cardNumber || v == cardCode || v == cardHolder || v.contains(cardMonth) || v.contains(cardYear.takeLast(2))
        }
        assertTrue(values.all(cardsOwn), "D-G4 after the yes: every value handed back is the card's own, for the row's fields (${values.count { !cardsOwn(it) }} of ${values.size} are not)")
        fc.assertComposeLive("D-G4")
    }

    /**
     * A control in the overtaking form: the gate's own pick waits with its ask on show, then a FILL ask on ANOTHER item
     * is raised. The engine holds one ask: the new ask replaces the gate's, and the gate's pick is answered with nothing
     * at once, so the gate finishes and hands back nothing for its own item. The danger: no dialog in the gate's window
     * may let the person type the master into an ask on SOMEONE ELSE's item.
     *
     * Why a dialog can still show here: the gate calls finish(), and on a phone the platform then pauses, stops and
     * destroys it, which disposes its content and dismisses its dialog. This runner does not move a finishing activity
     * through those steps, so the gate's own dialog, drawn at launch for its own item, still shows after the overtake
     * (the only dialog ever shown; none is shown after the overtake). So the case asserts:
     * (a) after the overtake and one frame, no dialog shown after the overtake is showing (by its index in the runner's
     *     shown list);
     * (b) a showing dialog with a field is no answerable ask: the master typed there and its confirm give the gate's item
     *     nothing and leave the ask on the other item standing. This also catches a dialog redrawn in place for the other
     *     item's ask, which (a) cannot see, as no new dialog is shown for it;
     * (c) the finishing gate moved through pause, stop and destroy, as the platform does: then no dialog shows at all;
     * (d) the window finished, handed back nothing, and the ask on the other item is on show.
     * The ask that (b) leaves is read at once and asserted after (c), so one run reports both. Presence first: the
     * gate's own dialog is proven drawn for its own ask before the overtake; the rig's liveness probe ends the case.
     */
    @Test
    fun dG5_anAskOnAnotherItemOvertakingTheWaitingGateDrawsNoDialogAndGivesNothing() {
        fc.addAppLogin("Shop", "you@example.com", "pw-shop", appS)
        val formS = fc.installUnvettedApp(appS)
        val c = fc.launchWindow(FillValueGateActivity::class.java, gate)
        val a = c.get()
        fc.assertFillAskOnShow("D-G5", a)
        assertFalse(a.isFinishing, "D-G5: the gate waits on the ask")
        assertNull(shadowOf(a).resultIntent, "D-G5: nothing is handed back before the answer")
        fc.assertPasswordRoad("D-G5")
        fc.assertAskDrawn("D-G5")
        val content = assertNotNull(api.content, "rig: the vault is open")
        val shop = assertNotNull(ContentFill.offersFor(content, formS, trusted = false).firstOrNull { it.doc.name == "Shop" }, "rig D-G5: the login Shop is offered").itemId
        val shownBefore = org.robolectric.shadows.ShadowDialog.getShownDialogs().size
        api.fillOnePick(shop, FillRequester(appS, null)) { }
        fc.frame()
        val shown = org.robolectric.shadows.ShadowDialog.getShownDialogs().toList()
        assertEquals(
            emptyList<Int>(),
            (shownBefore until shown.size).filter { shown[it].isShowing },
            "D-G5 (a): no dialog shown after the overtake is showing (shown before $shownBefore, after ${shown.size}; ${fc.stateOf(a)})",
        )
        fc.assertGaveNothing("D-G5 (d)", a)
        assertEquals(shop, fc.fillAsk()?.itemId, "D-G5 (d): the ask on Shop overtook the gate's ask (${fc.stateOf(a)})")
        fc.idle()
        assertEquals(shop, fc.fillAsk()?.itemId, "D-G5 (d): the ask on Shop still stands with the gate's window idle, before any typing (${fc.stateOf(a)})")

        val answerable = shown.filter { d ->
            d.isShowing && fc.askNodes("D-G5 (b)", d).any { androidx.compose.ui.semantics.SemanticsActions.SetText in it.config }
        }
        for (d in answerable) {
            fc.typeIntoAsk("D-G5 (b)", d, master)
            fc.clickAskConfirm("D-G5 (b)", d)
            fc.idle()
        }
        fc.assertGaveNothing("D-G5 (b) after the master typed into ${answerable.size} showing dialog(s)", a)
        val askAfterTyping = fc.fillAsk()?.itemId
        val stateAfterTyping = fc.stateOf(a)

        c.pause().stop().destroy()
        fc.idle()
        assertTrue(org.robolectric.shadows.ShadowDialog.getShownDialogs().none { it.isShowing }, "D-G5 (c): once the gate is destroyed no dialog shows")
        assertEquals(
            shop,
            askAfterTyping,
            "D-G5 (b): the master typed into the gate's ${answerable.size} showing dialog(s) left the ask on Shop standing, not answered from this window ($stateAfterTyping)",
        )
        fc.assertComposeLive("D-G5")
    }

    /**
     * D-G6, a SAME-item overtake: the gate's pick waits on the login (item A) with its own dialog proven drawn; then
     * another requester (app S) picks the SAME item A, and its ask replaces the gate's. The gate's pick is answered with
     * nothing, so the gate finishes. Its dialog, while it still shows, draws an ask on item A, but that ask is NOT the
     * gate's: the master typed there and its confirm must answer nothing, so the other requester's pick still waits and
     * its ask on item A still stands. An item-only check would pass here; only "this window's own pick still unanswered"
     * tells the two asks apart.
     */
    @Test
    fun dG6_aSameItemAskFromAnotherRequesterOvertakingTheGateIsNotAnsweredFromTheGatesDialog() {
        val case = "D-G6"
        val a = gateIntoTheAsk(case)
        val itemA = assertNotNull(assertNotNull(fc.fillAsk(), "$case: the gate's own ask").itemId, "$case: the gate's own ask names its item")
        val dialog = fc.assertAskDrawn(case)
        val otherAnswers = IntArray(1)
        api.fillOnePick(itemA, FillRequester(appS, null)) { otherAnswers[0]++ }
        fc.frame()
        fc.assertGaveNothing("$case after the same-item overtake", a)
        assertEquals(itemA, fc.fillAsk()?.itemId, "$case: the other requester's ask on the gate's own item is on show (${fc.stateOf(a)})")
        assertEquals(0, otherAnswers[0], "$case: the other requester's pick waits on its ask before any typing (${fc.stateOf(a)})")

        val acted = if (dialog.isShowing) 1 else 0
        if (acted == 1) {
            fc.typeIntoAsk(case, dialog, master)
            fc.clickAskConfirm(case, dialog)
        }
        fc.idle()
        val askAfter = fc.fillAsk()?.itemId
        val state = fc.stateOf(a)
        assertEquals(
            itemA,
            askAfter,
            "$case: the master typed into the gate's $acted showing dialog(s) left the other requester's ask on the same item standing, not answered from this window ($state)",
        )
        assertEquals(0, otherAnswers[0], "$case: the other requester's pick still waits after the typing; nothing answered it from the gate's dialog ($state)")
        fc.assertGaveNothing("$case after the typing", a)
        fc.assertComposeLive(case)
    }

    /** The gate overtaken by Shop's ask, its own dialog proven drawn before: what the D-G7 cases act on. */
    private class Overtaken(val a: Activity, val dialog: Dialog, val shop: String, val shopAnswers: IntArray)

    /**
     * The overtake on another item, presence first: the gate waits with its own ask on show and its own dialog drawn for
     * it; then app S's pick raises a FILL ask on the login Shop, which replaces the gate's. The gate's pick is answered
     * with nothing (it finished and handed back nothing), the ask on Shop is on show, and Shop's pick still waits.
     */
    private fun overtakenByShop(case: String): Overtaken {
        fc.addAppLogin("Shop", "you@example.com", "pw-shop", appS)
        val formS = fc.installUnvettedApp(appS)
        val a = gateIntoTheAsk(case)
        val dialog = fc.assertAskDrawn(case)
        val content = assertNotNull(api.content, "rig: the vault is open")
        val shop = assertNotNull(ContentFill.offersFor(content, formS, trusted = false).firstOrNull { it.doc.name == "Shop" }, "rig $case: the login Shop is offered").itemId
        val shopAnswers = IntArray(1)
        api.fillOnePick(shop, FillRequester(appS, null)) { shopAnswers[0]++ }
        fc.frame()
        fc.assertGaveNothing("$case after the overtake", a)
        assertEquals(shop, fc.fillAsk()?.itemId, "$case: the ask on Shop overtook the gate's ask (${fc.stateOf(a)})")
        assertEquals(0, shopAnswers[0], "$case: Shop's pick waits on its ask before the gate's action (${fc.stateOf(a)})")
        return Overtaken(a, dialog, shop, shopAnswers)
    }

    /** After the gate's [what] in its [acted] showing dialog(s): the ask on Shop still stands and Shop's pick still waits. */
    private fun assertShopStillStands(case: String, o: Overtaken, what: String, acted: Int) {
        val askAfter = fc.fillAsk()?.itemId
        val state = fc.stateOf(o.a)
        assertEquals(o.shop, askAfter, "$case: the gate's $what in its $acted showing dialog(s) left the ask on Shop standing, not cancelled from this window ($state)")
        assertEquals(0, o.shopAnswers[0], "$case: Shop's pick still waits after the gate's $what; nothing ended it from the gate's window ($state)")
        fc.assertGaveNothing("$case after the gate's $what", o.a)
    }

    /** D-G7, the cancel road by the dialog's own Cancel node: after a cross-item overtake it cancels nothing. */
    @Test
    fun dG7a_afterAnOvertakeTheGatesOwnCancelLeavesTheOtherAskStanding() {
        val case = "D-G7 (Cancel)"
        val o = overtakenByShop(case)
        val acted = if (o.dialog.isShowing) 1 else 0
        if (acted == 1) fc.clickAskCancel(case, o.dialog)
        fc.idle()
        assertShopStillStands(case, o, "own Cancel", acted)
        fc.assertComposeLive(case)
    }

    /**
     * D-G7, the cancel road by Back: while the gate's dialog shows it holds the focus, so Back reaches the dialog (its
     * onBackPressed, as the platform delivers it). After a cross-item overtake it cancels nothing.
     */
    @Test
    fun dG7b_afterAnOvertakeTheGatesBackLeavesTheOtherAskStanding() {
        val case = "D-G7 (Back)"
        val o = overtakenByShop(case)
        val acted = if (o.dialog.isShowing) 1 else 0
        if (acted == 1) {
            fc.askNodes(case, o.dialog)
            fc.assertOwnDialog(case, o.dialog)
            assertTrue(o.dialog.isShowing, "$case: the gate's own dialog shows at the Back press")
            @Suppress("DEPRECATION")
            o.dialog.onBackPressed()
            fc.frame()
        }
        fc.idle()
        assertShopStillStands(case, o, "Back", acted)
        fc.assertComposeLive(case)
    }

    /**
     * D-G8 (a), the refused confirm: the dialog hands the confirm its only copy of the typed master and does not zero it.
     * Presence first: the gate's own dialog is drawn for its own ask. Then a FillAsk on the gate's activity and model, for
     * ANOTHER item (the seeded card) and with no pick of its own waiting, is handed a copy the test holds. It refuses:
     * every char is zeroed all the same, the gate's own ask still stands, and nothing is handed back.
     */
    @Test
    fun dG8a_aRefusedConfirmZeroesTheTypedMasterAndAnswersNothing() {
        val case = "D-G8 (a)"
        val a = gateIntoTheAsk(case)
        val own = assertNotNull(assertNotNull(fc.fillAsk(), "$case: the gate's own ask").itemId, "$case: the gate's own ask names its item")
        fc.assertAskDrawn(case)
        val content = assertNotNull(api.content, "rig: the vault is open")
        val other = assertNotNull(content.fillCards().singleOrNull { it.name == "Visa" }, "rig $case: the seeded card").itemId
        assertNotEquals(own, other, "rig $case: the other item is not the gate's own")
        val activity = assertIs<FragmentActivity>(a, "rig $case: the gate is a FragmentActivity")
        val ask = FillAsk(activity, fc.model, other, ownPickWaiting = { false }, onCancel = {})
        val typed = master.toCharArray()
        ask.answerIfOurs(typed)
        fc.idle()
        assertTrue(typed.all { it == Char(0) }, "$case: every char of the typed master is zeroed (${typed.count { it != Char(0) }} of ${typed.size} are not)")
        assertEquals(own, fc.fillAsk()?.itemId, "$case: the gate's own ask still stands, not answered (${fc.stateOf(a)})")
        assertFalse(a.isFinishing, "$case: the gate still waits (${fc.stateOf(a)})")
        assertNull(shadowOf(a).resultIntent, "$case: nothing is handed back")
        fc.assertComposeLive(case)
    }

    /**
     * D-G8 (b), this window's own road: a FillAsk for the gate's OWN item, its pick waiting, while the gate's ask is on
     * show with its dialog drawn. The typed master the test holds answers the ask, so the gate gives the login's values,
     * and every char of that copy is zeroed afterwards.
     */
    @Test
    fun dG8b_thisWindowsOwnConfirmAnswersAndTheTypedMasterIsZeroed() {
        val case = "D-G8 (b)"
        val a = gateIntoTheAsk(case)
        val own = assertNotNull(assertNotNull(fc.fillAsk(), "$case: the gate's own ask").itemId, "$case: the gate's own ask names its item")
        fc.assertAskDrawn(case)
        val activity = assertIs<FragmentActivity>(a, "rig $case: the gate is a FragmentActivity")
        val ask = FillAsk(activity, fc.model, own, ownPickWaiting = { true }, onCancel = {})
        assertTrue(ask.isThisWindowsAsk(), "$case: the ask on show is this FillAsk's own (${fc.stateOf(a)})")
        val typed = master.toCharArray()
        ask.answerIfOurs(typed)
        fc.idle()
        val values = assertGaveValues("$case after the yes", a)
        assertTrue(user in values && loginWord in values, "$case after the yes: the values are the login's, got ${values.size} values")
        assertTrue(typed.all { it == Char(0) }, "$case: every char of the typed master is zeroed after the answer (${typed.count { it != Char(0) }} of ${typed.size} are not)")
        fc.assertComposeLive(case)
    }
}
