package io.silencelen.andvari.app.autofill

import android.app.Activity
import android.content.Intent
import android.content.res.Configuration
import android.view.autofill.AutofillId
import androidx.compose.runtime.MutableState
import io.silencelen.andvari.app.autofill.BrowserTrustRig.Source
import io.silencelen.andvari.app.trust.Placeholder
import io.silencelen.andvari.app.trust.UiText
import io.silencelen.andvari.core.app.ActionResult
import io.silencelen.andvari.core.app.CardInput
import io.silencelen.andvari.core.app.FillRequester
import kotlinx.coroutines.runBlocking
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
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue
import kotlin.test.fail

/**
 * The card confirm ([CardFillConfirmActivity]) and andvari's own chooser ([FillChooserActivity]) with the real engine
 * behind the app's one session, Ask Again on, on a phone, the vault open and no 30 seconds running ([FillConfirmRig]).
 *
 * The confirm is the choice and the fill ask is the identity:
 * - The card confirm draws the card's line with no value read and no ask. Its armed tap starts the one pick, which puts
 *   the FILL ask over the card; the yes gives the card's number, expiry and code. Cancel, Back or a stop while the ask
 *   waits give nothing; right after a fill unlock for this form the tap fills at once and a second confirm asks; the
 *   answer is taken once; a fold keeps the ask; an identity change while the ask waits hands back nothing.
 * - The chooser: a login that needs the confirm, and every card, shows its confirm after the pick, and the confirm's tap
 *   asks; a vetted app's own login asks at the pick, over the list. Cancel or Back while the ask waits gives nothing and
 *   the window finishes. Right after a fill unlock for this form the values come at once after the confirm. An identity
 *   change while the ask waits hands back nothing.
 *
 * A chooser row and the confirm's Fill are pressed as the window presses them: its own private pick and fill
 * functions, reached by reflection, with the rows the window itself builds.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], shadows = [M3cStringsShadow::class])
class CardConfirmAndChooserAskTest {
    private val fc = FillConfirmRig()
    private val rig get() = fc.rig
    private val master get() = fc.master
    private val api get() = fc.api
    private val model get() = fc.model

    /** App C: an unvetted app whose checkout page takes the card. */
    private val appC = "com.example.payapp"
    private val cardName = "Visa"
    private val cardNumber = "4111111111111111"
    private val cardMonth = "07"
    private val cardCode = "987"

    /** App M: an unvetted app with two logins of its own, whose sign-in form opens the chooser. */
    private val appM = "com.example.mailapp"
    private val userM = "m1@example.com"
    private val wordM = "pw-mail"
    private val userM2 = "m2@example.com"
    private val wordM2 = "pw-m2"

    /** App P: a Play-installed app (the gate's SILENT verdict) with two logins of its own. */
    private val appP = "com.example.newsapp"
    private val userP = "p1@example.com"
    private val wordP = "pw-news"
    private val userP2 = "p2@example.com"
    private val wordP2 = "pw-p2"

    private lateinit var formC: ParsedForm
    private lateinit var formM: ParsedForm
    private lateinit var formP: ParsedForm
    private lateinit var confirmC: Intent

    // ---- Rig ----

    private fun addCard(name: String, number: String) {
        val content = assertNotNull(api.content, "rig: the vault is open")
        val personal = assertNotNull(content.vaultsForNewItems().firstOrNull { it.personal }, "rig: a personal vault").vaultId
        assertEquals(ActionResult.Ok, runBlocking { content.saveCard(null, CardInput(name, "Holder", number, cardMonth, "2031", cardCode, "90210", "", false), personal) })
    }

    /** The intent of the one generic row the unlock's result carries for [form] (an app that is not a verified browser), which opens the chooser. */
    private fun chooserOf(form: ParsedForm): Intent {
        val content = assertNotNull(api.content, "rig: the vault is open")
        val rows = rig.datasets(BrowserTrustSeam.unlockResult(fc.ctx, content, form))
        val intents = rows.mapNotNull { fc.launchIntentOf(it) }
        return assertNotNull(
            intents.firstOrNull { it.component?.className == FillChooserActivity::class.java.name },
            "rig: a row for ${form.appPackage} opens the chooser (rows ${rows.size}, windows ${intents.map { it.component?.shortClassName }})",
        )
    }

    private fun launchCardConfirm(): ActivityController<CardFillConfirmActivity> = fc.launchWindow(CardFillConfirmActivity::class.java, confirmC)

    private fun launchChooser(form: ParsedForm, case: String): ActivityController<FillChooserActivity> {
        val c = fc.launchWindow(FillChooserActivity::class.java, chooserOf(form))
        assertFalse(c.get().isFinishing, "rig $case: the chooser shows its list (${fc.stateOf(c.get())})")
        return c
    }

    private fun formOf(a: Activity): ParsedForm = assertNotNull(FillBinding.resolve(a.intent), "rig: the form")
    private fun gateOf(a: Activity): AppFillBinding.AppGate = assertNotNull(AppFillBinding.resolveGate(a.intent), "rig: the gate")

    /** The chooser's row for the item named [name], from the rows the chooser itself builds. */
    private fun rowNamed(a: FillChooserActivity, name: String): FillRow<AutofillId> {
        val form = formOf(a)
        val kind = assertNotNull(FillChooserActivity.kindOf(a.intent), "rig: the kind")
        val content = assertNotNull(api.content, "rig: the vault is open")
        val items = ContentFill.offersFor(content, form, trusted = false)
        val rows = FillPlan.chooserRows(items, form, FillPlan.Asker.App(gateOf(a).verdict), kind)
        val id = items.firstOrNull { it.doc.name == name }?.itemId
        return assertNotNull(rows.firstOrNull { it.itemId == id }, "rig: the chooser lists $name (rows ${rows.map { it::class.simpleName }})")
    }

    private fun chooserMethod(name: String) = FillChooserActivity::class.java.declaredMethods.single { it.name == name }.also { it.isAccessible = true }

    /** A row in the list pressed as the list presses it: the chooser's own pick(form, gate, row); then past the arming delay. */
    private fun pickRow(a: FillChooserActivity, row: FillRow<AutofillId>) {
        if (a.isFinishing) return
        chooserMethod("pick").invoke(a, formOf(a), gateOf(a), row)
        fc.idle()
        fc.idlePastArming()
        fc.idle()
    }

    private fun pickedOf(a: FillChooserActivity): FillRow<AutofillId>? {
        val field = FillChooserActivity::class.java.getDeclaredField("picked").also { it.isAccessible = true }
        @Suppress("UNCHECKED_CAST")
        return (field.get(a) as MutableState<FillRow<AutofillId>?>).value
    }

    /** The chooser's confirm Fill pressed as its button presses it: fillLogin(..., confirmed = true) or fillCard(...). */
    private fun pressChooserFill(a: FillChooserActivity) {
        if (a.isFinishing) return
        when (val p = pickedOf(a)) {
            is FillRow.LoginConfirm -> chooserMethod("fillLogin").invoke(a, formOf(a), gateOf(a), p.itemId, p.pageDomain, true)
            is FillRow.CardConfirm -> chooserMethod("fillCard").invoke(a, formOf(a), gateOf(a), p.itemId)
            else -> fail("rig: a confirm is on show in the chooser (picked $p)")
        }
        fc.idle()
    }

    private fun assertGaveTheCard(case: String, a: Activity) {
        assertTrue(a.isFinishing, "$case: the window finished")
        assertEquals(Activity.RESULT_OK, shadowOf(a).resultCode, "$case: the window handed back no values (${fc.stateOf(a)})")
        val values = fc.handedBack(a)
        val number = values.any { v -> v.filter { it.isDigit() } == cardNumber }
        val expiry = values.any { it.contains(cardMonth) }
        assertTrue(number && expiry && cardCode in values, "$case: the values are the card's number, expiry and code, got ${values.size} values")
    }

    private fun assertGaveTheLogin(case: String, a: Activity, user: String, word: String) {
        assertTrue(a.isFinishing, "$case: the window finished")
        assertEquals(Activity.RESULT_OK, shadowOf(a).resultCode, "$case: the window handed back no values (${fc.stateOf(a)})")
        val values = fc.handedBack(a)
        assertTrue(user in values && word in values, "$case: the values are the login's, got ${values.size} values")
    }

    private fun words(p: Placeholder): String = UiText.ph(p).shown().toString()

    /** App C's card confirm launched, Fill pressed, and the FILL ask on show over the card. */
    private fun tapIntoTheCardAsk(case: String): ActivityController<CardFillConfirmActivity> {
        val c = launchCardConfirm()
        fc.pressFill(c.get())
        fc.assertFillAskOnShow(case, c.get())
        assertFalse(c.get().isFinishing, "$case: the window waits on the ask")
        assertNull(shadowOf(c.get()).resultIntent, "$case: nothing is handed back before the answer")
        return c
    }

    /** App M's chooser launched, its first login picked, the confirm card shown, Fill pressed, and the FILL ask on show. */
    private fun pickIntoTheAsk(case: String): ActivityController<FillChooserActivity> {
        val c = launchChooser(formM, case)
        val a = c.get()
        pickRow(a, rowNamed(a, "Mail"))
        assertTrue(pickedOf(a) is FillRow.LoginConfirm, "$case: the pick shows the confirm card (picked ${pickedOf(a)}; ${fc.stateOf(a)})")
        assertNull(fc.fillAsk(), "$case: no ask before the confirm's tap")
        pressChooserFill(a)
        fc.assertFillAskOnShow(case, a)
        assertFalse(a.isFinishing, "$case: the window waits on the ask")
        assertNull(shadowOf(a).resultIntent, "$case: nothing is handed back before the answer")
        return c
    }

    /** App C's card, as offered for its checkout form. */
    private fun cardId(): String {
        val content = assertNotNull(api.content, "rig: the vault is open")
        return assertNotNull(ContentFill.offersFor(content, formC, trusted = false).firstOrNull { it.doc.name == cardName }, "rig: the card is offered").itemId
    }

    // No public read of a card's use exists (itemHealth and loginAges are login-only): the engine's own record,
    // ContentController.usedAt, written by used() (ContentController.kt:981), is read by reflection through
    // EngineVaultContent's private controller (EngineVaultContent.kt:15).
    private fun fieldOf(o: Any, name: String): Any? {
        val f = generateSequence<Class<*>>(o.javaClass) { it.superclass }.firstNotNullOfOrNull { k -> k.declaredFields.firstOrNull { it.name == name } }
        return assertNotNull(f, "rig: ${o.javaClass.name} has $name").also { it.isAccessible = true }.get(o)
    }

    private fun usesOf(c: Any): Map<*, *> = fieldOf(assertNotNull(fieldOf(c, "controller"), "rig: the controller"), "usedAt") as Map<*, *>

    /**
     * A real 30 s grace, opened the way a person opens one and with the clock left alone: a fill pick of ANOTHER item
     * (App M's login "Mail", never the card) through the engine's one-pick road puts the FILL ask on show, and the
     * master password answers it yes.
     */
    private fun openGraceByAYes(case: String) {
        val content = assertNotNull(api.content, "rig: the vault is open")
        val mail = assertNotNull(ContentFill.offersFor(content, formM, trusted = false).firstOrNull { it.doc.name == "Mail" }, "rig $case: the login Mail is offered").itemId
        var answered = false
        var given: Any? = null
        api.fillOnePick(mail, FillRequester(appM, null)) { given = it; answered = true }
        fc.idle()
        assertNotNull(fc.fillAsk(), "rig $case: the pick of Mail put the FILL ask on show (ask ${api.snapshot.ask}, answered $answered)")
        assertFalse(answered, "rig $case: nothing is given before the yes")
        model.answerAsk(master.toCharArray())
        fc.idle()
        assertTrue(answered, "rig $case: the yes answered the pick of Mail (ask ${api.snapshot.ask})")
        assertNotNull(given, "rig $case: the yes gave Mail's values")
        assertNull(fc.fillAsk(), "rig $case: no FILL ask is left after the yes")
        assertEquals(0, ShadowToast.shownToastCount(), "rig $case: the yes showed no toast")
    }

    @Before
    fun setUp() {
        fc.setUp()
        addCard(cardName, cardNumber)
        fc.addAppLogin("Mail", userM, wordM, appM)
        fc.addAppLogin("Mail two", userM2, wordM2, appM)
        fc.addAppLogin("News", userP, wordP, appP)
        fc.addAppLogin("News two", userP2, wordP2, appP)
        rig.install(appC, Source.PACKAGE_INSTALLER, rig.cert("the maker of $appC"))
        formC = rig.pageCardForm(appC, "pay.example")
        formM = fc.installUnvettedApp(appM)
        rig.install(appP, Source.PLAY_STORE, rig.cert("the maker of $appP"))
        formP = rig.appLoginForm(appP)
        confirmC = fc.rowWindowOf(formC, CardFillConfirmActivity::class.java)
        fc.noGrace()
    }

    @After
    fun tearDown() {
        fc.tearDown()
    }

    // ---- The card confirm ----

    @Test
    fun c0controlA_aYesToAFillAskOnAnotherItemOpensTheGrace() {
        val content = assertNotNull(api.content, "rig: the vault is open")
        val card = cardId()
        assertNull(content.fillCardFieldUnrecorded(card, "number"), "C0 control A: with no yes the 30 s are over, so the card's unrecorded read is refused")
        openGraceByAYes("C0 control A")
        assertNotNull(content.fillCardFieldUnrecorded(card, "number"), "C0 control A: after the yes to the FILL ask on another item the grace is open, so the card's unrecorded read passes")
    }

    @Test
    fun c0controlB_theUseReachSeesARealRecordedUse() {
        val content = assertNotNull(api.content, "rig: the vault is open")
        val card = cardId()
        assertNull(usesOf(content)[card], "rig C0 control B: no use of the card is recorded at the start")
        openGraceByAYes("C0 control B")
        assertNull(usesOf(content)[card], "C0 control B: the yes on another item recorded no use of the card")
        val recorded = content.recordFillPicked(card)
        assertNotNull(usesOf(content)[card], "C0 control B: after the card's fill pick is recorded (returned $recorded), usedAt holds the card")
    }

    @Test
    fun c0_theCardsLineIsDrawnWithNoUseBeforeTheTap() {
        val content = assertNotNull(api.content, "rig: the vault is open")
        // Inside a real 30 s grace, where the engine's card read PASSES and so would record a use: a yes to a FILL ask on
        // another item opens it (control A shows it open; control B shows the use reach sees a real use).
        openGraceByAYes("C0")
        fun offered() = assertNotNull(ContentFill.offersFor(content, formC, trusted = false).firstOrNull { it.doc.name == cardName }, "rig: the card is offered")
        val before = offered()
        assertNotNull(content.fillCardFieldUnrecorded(before.itemId, "number"), "rig C0: the grace is open before the window opens")
        val linesBefore = ContentFill.cardLines(content)
        assertNull(usesOf(content)[before.itemId], "rig C0: no use of the card is recorded before the window opens")
        val a = launchCardConfirm().get()
        assertNull(usesOf(content)[before.itemId], "C0: drawing the card's line recorded a use of it before any tap (${fc.stateOf(a)})")
        assertFalse(a.isFinishing, "C0: the card's line is drawn at create, with no value read (${fc.stateOf(a)})")
        assertEquals(0, ShadowToast.shownToastCount(), "C0: no toast at create")
        assertNull(fc.fillAsk(), "C0: no ask before the tap")
        assertNull(shadowOf(a).resultIntent, "C0: nothing is handed back before the tap")
        assertEquals(linesBefore, ContentFill.cardLines(content), "C0: the card's line is the one cardLines draws")
        assertEquals(before, offered(), "C0: drawing the card recorded no use on it")
    }

    @Test
    fun c1_theTapAsksAndTheYesGivesTheCard() {
        val a = launchCardConfirm().get()
        assertNull(fc.fillAsk(), "C1: no ask is on show before the tap")
        fc.pressFill(a)
        fc.assertFillAskOnShow("C1", a)
        assertFalse(a.isFinishing, "C1: the window waits on the ask")
        assertNull(shadowOf(a).resultIntent, "C1: nothing is handed back before the answer")
        model.answerAsk(master.toCharArray())
        fc.idle()
        assertGaveTheCard("C1 after the yes", a)
    }

    @Test
    fun c2_theDialogsCancelGivesNothing() {
        val a = tapIntoTheCardAsk("C2 cancel").get()
        fc.pressAskCancel(a)
        fc.idle()
        fc.assertEndedSilently("C2 cancel", a)
    }

    @Test
    fun c2_backWhileTheAskWaitsGivesNothing() {
        val a = tapIntoTheCardAsk("C2 back").get()
        a.onBackPressedDispatcher.onBackPressed()
        fc.idle()
        fc.assertEndedSilently("C2 back", a)
    }

    @Test
    fun c2_pauseAndStopWhileTheAskWaitsGivesNothing() {
        val c = tapIntoTheCardAsk("C2 pause and stop")
        c.pause().stop()
        fc.idle()
        fc.assertEndedSilently("C2 pause and stop", c.get())
    }

    @Test
    fun c3_afterAFillUnlockForThisFormTheTapFillsAtOnce() {
        fc.fillUnlock(fillRequester(formC))
        val a = launchCardConfirm().get()
        assertFalse(a.isFinishing, "C3 covered: the card shows (${fc.stateOf(a)})")
        assertNull(fc.fillAsk(), "C3 covered: no ask before the tap")
        fc.pressFill(a)
        assertNull(api.snapshot.ask, "C3 covered: the tap asks nothing")
        assertGaveTheCard("C3 covered", a)
    }

    @Test
    fun c3_aSecondConfirmForTheSameFormAsks() {
        fc.fillUnlock(fillRequester(formC))
        val first = launchCardConfirm().get()
        fc.pressFill(first)
        assertNull(api.snapshot.ask, "C3 covered: the first tap asks nothing")
        assertGaveTheCard("C3 covered", first)
        val second = launchCardConfirm().get()
        assertFalse(second.isFinishing, "C3 second confirm: the card shows")
        fc.pressFill(second)
        fc.assertFillAskOnShow("C3 second confirm", second)
        assertNull(shadowOf(second).resultIntent, "C3 second confirm: nothing is handed back before the answer")
    }

    @Test
    fun c5_twoTapsGiveOneAskAndOneResult() {
        val a = launchCardConfirm().get()
        fc.pressFill(a)
        val first = fc.assertFillAskOnShow("C5 first tap", a)
        fc.pressFill(a)
        assertEquals(first, fc.fillAsk(), "C5 second tap: the same ask, no second pick")
        model.answerAsk(master.toCharArray())
        fc.idle()
        assertNull(fc.fillAsk(), "C5: no second ask after the yes")
        assertGaveTheCard("C5 after the yes", a)
        val given = fc.handedBack(a)
        model.cancelAsk()
        model.answerAsk(master.toCharArray())
        fc.idle()
        assertEquals(Activity.RESULT_OK, shadowOf(a).resultCode, "C5: a late answer changes nothing")
        assertEquals(given, fc.handedBack(a), "C5: a late answer changes the values")
    }

    @Test
    fun c6_aFoldWhileTheAskWaitsKeepsTheWindowAndTheAsk() {
        val c = tapIntoTheCardAsk("C6 before the fold")
        val a = c.get()
        val folded = Configuration(a.resources.configuration).apply {
            screenWidthDp = 673
            screenHeightDp = 841
            smallestScreenWidthDp = 673
        }
        c.configurationChange(folded)
        fc.idle()
        assertSame(a, c.get(), "C6: the fold kept the same window")
        fc.assertFillAskOnShow("C6 after the fold", c.get())
        assertFalse(a.isFinishing, "C6: the window still waits on the ask")
        model.answerAsk(master.toCharArray())
        fc.idle()
        assertGaveTheCard("C6 after the yes", a)
    }

    @Test
    fun n7bC_anIdentityChangeWhileTheCardAskWaitsHandsBackNothing() {
        val a = tapIntoTheCardAsk("N7b-C").get()
        rig.install(appC, Source.PACKAGE_INSTALLER, rig.cert("another maker"))
        model.answerAsk(master.toCharArray())
        fc.idle()
        fc.assertGaveNothing("N7b-C after the yes", a)
        assertEquals(words(Placeholder.FILL_CONFIRM_APP_CHANGED), ShadowToast.getTextOfLatestToast(), "N7b-C: the confirm's app-changed words")
    }

    // ---- The chooser ----

    @Test
    fun h1_aLoginNeedingTheConfirmAsksAfterTheConfirmsTap() {
        val a = pickIntoTheAsk("H1").get()
        model.answerAsk(master.toCharArray())
        fc.idle()
        assertGaveTheLogin("H1 after the yes", a, userM, wordM)
    }

    @Test
    fun h2_theVettedAppsOwnLoginAsksAtThePickOverTheList() {
        val a = launchChooser(formP, "H2").get()
        val row = rowNamed(a, "News")
        assertTrue(row is FillRow.Login, "rig H2: the vetted app's own login fills from the list (row ${row::class.simpleName})")
        pickRow(a, row)
        fc.assertFillAskOnShow("H2", a)
        assertNull(pickedOf(a), "H2: the ask is over the list, no confirm card")
        assertFalse(a.isFinishing, "H2: the window waits on the ask")
        assertNull(shadowOf(a).resultIntent, "H2: nothing is handed back before the answer")
        model.answerAsk(master.toCharArray())
        fc.idle()
        assertGaveTheLogin("H2 after the yes", a, userP, wordP)
    }

    @Test
    fun h3_aCardAsksAfterTheCardConfirmsTap() {
        addCard("Spare", "5555555555554444")
        val a = launchChooser(formC, "H3").get()
        pickRow(a, rowNamed(a, cardName))
        assertTrue(pickedOf(a) is FillRow.CardConfirm, "H3: the pick shows the card confirm (picked ${pickedOf(a)}; ${fc.stateOf(a)})")
        assertNull(fc.fillAsk(), "H3: no ask before the confirm's tap")
        pressChooserFill(a)
        fc.assertFillAskOnShow("H3", a)
        assertFalse(a.isFinishing, "H3: the window waits on the ask")
        assertNull(shadowOf(a).resultIntent, "H3: nothing is handed back before the answer")
        model.answerAsk(master.toCharArray())
        fc.idle()
        assertGaveTheCard("H3 after the yes", a)
    }

    @Test
    fun h4_theDialogsCancelGivesNothingAndTheChooserFinishes() {
        val a = pickIntoTheAsk("H4 cancel").get()
        fc.pressAskCancel(a)
        fc.idle()
        fc.assertEndedSilently("H4 cancel", a)
    }

    @Test
    fun h4_backWhileTheAskWaitsGivesNothingAndTheChooserFinishes() {
        val a = pickIntoTheAsk("H4 back").get()
        a.onBackPressedDispatcher.onBackPressed()
        fc.idle()
        fc.assertEndedSilently("H4 back", a)
    }

    @Test
    fun h5_afterAFillUnlockForThisFormTheConfirmFillsAtOnce() {
        fc.fillUnlock(fillRequester(formM))
        val a = launchChooser(formM, "H5").get()
        pickRow(a, rowNamed(a, "Mail"))
        assertTrue(pickedOf(a) is FillRow.LoginConfirm, "H5: the pick shows the confirm card (picked ${pickedOf(a)}; ${fc.stateOf(a)})")
        assertNull(fc.fillAsk(), "H5 covered: no ask before the confirm's tap")
        pressChooserFill(a)
        assertNull(api.snapshot.ask, "H5 covered: the tap asks nothing")
        assertGaveTheLogin("H5 covered", a, userM, wordM)
    }

    @Test
    fun n7bH_anIdentityChangeWhileTheChoosersAskWaitsHandsBackNothing() {
        val a = pickIntoTheAsk("N7b-H").get()
        rig.install(appM, Source.PACKAGE_INSTALLER, rig.cert("another maker"))
        model.answerAsk(master.toCharArray())
        fc.idle()
        fc.assertGaveNothing("N7b-H after the yes", a)
        assertEquals(words(Placeholder.FILL_CHOOSER_APP_CHANGED), ShadowToast.getTextOfLatestToast(), "N7b-H: the chooser's app-changed words")
    }

    // ---- D: the ask's dialog really drawn, on the PASSWORD road ----

    /**
     * A FILL ask put on show over the login [name] offered for [form], picked for [pkg] through the engine's one-pick
     * road and left standing. Returns that login's item.
     */
    private fun askOnAnotherItem(case: String, form: ParsedForm, name: String, pkg: String): String {
        val content = assertNotNull(api.content, "rig: the vault is open")
        val id = assertNotNull(ContentFill.offersFor(content, form, trusted = false).firstOrNull { it.doc.name == name }, "rig $case: the login $name is offered").itemId
        api.fillOnePick(id, FillRequester(pkg, null)) { }
        fc.idle()
        assertEquals(id, fc.fillAsk()?.itemId, "rig $case: the pick of $name put a FILL ask on show (ask ${api.snapshot.ask})")
        return id
    }

    @Test
    fun dC1_theCardDialogDrawsTheAskAndTheMasterTypedThereGivesTheCard() {
        val a = tapIntoTheCardAsk("D-C1").get()
        val dialog = fc.assertAskDrawn("D-C1")
        fc.typeIntoAsk("D-C1", dialog, master)
        fc.clickAskConfirm("D-C1", dialog)
        fc.idle()
        assertNull(fc.fillAsk(), "D-C1: no FILL ask is left after the yes")
        assertGaveTheCard("D-C1 after the yes", a)
    }

    @Test
    fun dC2_aWrongMasterTypedInTheCardDialogHandsBackNothingAndTheAskStands() {
        val a = tapIntoTheCardAsk("D-C2").get()
        val dialog = fc.assertAskDrawn("D-C2")
        fc.typeIntoAsk("D-C2", dialog, "not the master 0")
        fc.clickAskConfirm("D-C2", dialog)
        fc.idle()
        assertFalse(a.isFinishing, "D-C2: the window still waits (${fc.stateOf(a)})")
        assertNull(shadowOf(a).resultIntent, "D-C2: nothing is handed back")
        assertNotNull(fc.fillAsk(), "D-C2: the ask still stands after a wrong master")
        assertTrue(dialog.isShowing, "D-C2: the ask's dialog still shows")
    }

    @Test
    fun dC3_theCardDialogsOwnCancelReachesStopWaitingAndGivesNothing() {
        val a = tapIntoTheCardAsk("D-C3").get()
        val dialog = fc.assertAskDrawn("D-C3")
        fc.clickAskCancel("D-C3", dialog)
        fc.idle()
        fc.assertEndedSilently("D-C3", a)
    }

    /** A control: a FILL ask on ANOTHER item stands, and the card confirm draws no dialog. */
    @Test
    fun dC4_anAskOnAnotherItemDrawsNoDialogInTheCardConfirm() {
        val mail = askOnAnotherItem("D-C4", formM, "Mail", appM)
        val a = launchCardConfirm().get()
        fc.frame()
        assertEquals(mail, fc.fillAsk()?.itemId, "D-C4: the ask on Mail still stands (${fc.stateOf(a)})")
        assertNull(fc.showingDialog(), "D-C4: the card confirm draws no dialog for an ask on another item")
    }

    /**
     * A FILL ask raised on the login [name] offered for [form], picked for [pkg] through the engine's one-pick road while
     * a window's own pick waits, then one frame. Returns that login's item.
     */
    private fun overtakeWithAskOn(case: String, form: ParsedForm, name: String, pkg: String): String {
        val content = assertNotNull(api.content, "rig: the vault is open")
        val id = assertNotNull(ContentFill.offersFor(content, form, trusted = false).firstOrNull { it.doc.name == name }, "rig $case: the login $name is offered").itemId
        api.fillOnePick(id, FillRequester(pkg, null)) { }
        fc.frame()
        return id
    }

    /**
     * The control in its overtaking form: the card confirm's own pick waits with its ask on show, then a FILL ask on
     * ANOTHER item is raised. The engine holds one ask: the new ask replaces the waiting one, and the waiting pick is
     * answered with nothing at once. The card confirm draws no dialog for the other item's ask, hands back nothing for
     * its own card, and shows the not-filled words (only the person's own cancel is silent).
     */
    @Test
    fun dC4b_anAskOnAnotherItemOvertakingTheWaitingCardConfirmDrawsNoDialogAndGivesNothing() {
        val a = tapIntoTheCardAsk("D-C4b").get()
        fc.assertPasswordRoad("D-C4b")
        val mail = overtakeWithAskOn("D-C4b", formM, "Mail", appM)
        assertNull(fc.showingDialog(), "D-C4b: the card confirm draws no dialog for the ask on another item (${fc.stateOf(a)})")
        fc.assertGaveNothing("D-C4b", a)
        assertEquals(mail, fc.fillAsk()?.itemId, "D-C4b: the ask on Mail overtook the card confirm's ask (${fc.stateOf(a)})")
        assertEquals(words(Placeholder.FILL_CONFIRM_CARD_NOT_FILLED), ShadowToast.getTextOfLatestToast(), "D-C4b: the card confirm's not-filled words")
    }

    // ---- D-C4b and D-H5b: only this window's ask, after an overtake (the value gate's D-G5 (b), D-G6 and D-G7 shape) ----

    /** A window overtaken: its own dialog proven drawn before, the other ask's item, and how often its pick was answered. */
    private class Overtaken(val a: androidx.activity.ComponentActivity, val dialog: android.app.Dialog, val other: String, val otherAnswers: IntArray)

    /**
     * Presence first: the window [into] gives waits with its own ask on show and its own dialog drawn for it. Then [pkg]'s
     * pick raises a FILL ask on the login [name] offered for [form] (cross-item) or, with [sameItem], on the window's own
     * item (the same item from another requester), and that ask replaces the window's. The window's pick is answered
     * with nothing (it finished and handed back nothing), the other ask is on show, and the other pick still waits.
     */
    private fun overtaken(
        case: String,
        into: (String) -> androidx.activity.ComponentActivity,
        form: ParsedForm,
        name: String,
        pkg: String,
        sameItem: Boolean,
    ): Overtaken {
        val a = into(case)
        val own = assertNotNull(assertNotNull(fc.fillAsk(), "$case: the window's own ask").itemId, "$case: the window's own ask names its item")
        val dialog = fc.assertAskDrawn(case)
        val content = assertNotNull(api.content, "rig: the vault is open")
        val other = if (sameItem) {
            own
        } else {
            assertNotNull(ContentFill.offersFor(content, form, trusted = false).firstOrNull { it.doc.name == name }, "rig $case: the login $name is offered").itemId
        }
        val otherAnswers = IntArray(1)
        api.fillOnePick(other, FillRequester(pkg, null)) { otherAnswers[0]++ }
        fc.frame()
        fc.assertGaveNothing("$case after the overtake", a)
        assertEquals(other, fc.fillAsk()?.itemId, "$case: the other ask overtook the window's ask (${fc.stateOf(a)})")
        assertEquals(0, otherAnswers[0], "$case: the other pick waits on its ask before the window's action (${fc.stateOf(a)})")
        return Overtaken(a, dialog, other, otherAnswers)
    }

    /** The card confirm overtaken by app M's pick: on the login Mail, or with [sameItem] on the card itself. */
    private fun cardOvertaken(case: String, sameItem: Boolean): Overtaken =
        overtaken(case, { tapIntoTheCardAsk(it).get() }, formM, "Mail", appM, sameItem)

    /** The chooser (its pick: Mail) overtaken by app P's pick: on the login News, or with [sameItem] on Mail itself. */
    private fun chooserOvertaken(case: String, sameItem: Boolean): Overtaken =
        overtaken(case, { pickIntoTheAsk(it).get() }, formP, "News", appP, sameItem)

    /** After the window's [what] in its [acted] showing dialog(s): the other ask still stands and the other pick still waits. */
    private fun assertOtherStillStands(case: String, o: Overtaken, what: String, acted: Int) {
        val askAfter = fc.fillAsk()?.itemId
        val state = fc.stateOf(o.a)
        assertEquals(o.other, askAfter, "$case: the window's $what in its $acted showing dialog(s) left the other ask standing, not answered or cancelled from this window ($state)")
        assertEquals(0, o.otherAnswers[0], "$case: the other pick still waits after the window's $what; nothing ended it from the window ($state)")
        fc.assertGaveNothing("$case after the window's $what", o.a)
    }

    /** After the overtake and a frame no dialog shows, so there is nothing to type the master into; the other ask stands. */
    private fun typedAfterTheOvertake(case: String, o: Overtaken) {
        fc.frame()
        assertNull(fc.showingDialog(), "$case: no dialog shows after the overtake, so there is nothing to type into (${fc.stateOf(o.a)})")
        fc.idle()
        assertOtherStillStands(case, o, "typed master and confirm", 0)
        fc.assertComposeLive(case)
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
        }.singleOrNull() ?: fail("$case: no one confirm button \"$words\" in the stale dialog")
        val clicked = confirm.config[androidx.compose.ui.semantics.SemanticsActions.OnClick].action?.invoke()
        assertEquals(true, clicked, "$case: the stale dialog's confirm node took the click")
    }

    /**
     * The stale confirm: the window [into] gives has its own dialog drawn and the master typed into it; then [pkg]'s pick
     * on the window's own item (the same item from another requester), raised straight through the engine; then, with NO
     * frame driven, the stale dialog's confirm pressed. The other ask still stands, the other pick still waits and the
     * window hands back nothing. Then one frame: no dialog shows, and Compose is live.
     */
    private fun staleConfirmBeforeTheNextFrame(case: String, into: (String) -> androidx.activity.ComponentActivity, pkg: String) {
        val a = into(case)
        val own = assertNotNull(assertNotNull(fc.fillAsk(), "$case: the window's own ask").itemId, "$case: the window's own ask names its item")
        val dialog = fc.assertAskDrawn(case)
        fc.typeIntoAsk(case, dialog, master)
        val frames = IntArray(1)
        android.view.Choreographer.getInstance().postFrameCallback { frames[0]++ }
        val clockBefore = android.os.SystemClock.uptimeMillis()
        val otherAnswers = IntArray(1)
        api.fillOnePick(own, FillRequester(pkg, null)) { otherAnswers[0]++ }
        val clockAfterOvertake = android.os.SystemClock.uptimeMillis()
        assertEquals(own, fc.fillAsk()?.itemId, "$case: the other requester's ask on the same item is on show (${fc.stateOf(a)})")
        assertEquals(0, otherAnswers[0], "$case: the other pick waits on its ask before the press (${fc.stateOf(a)})")
        assertTrue(dialog.isShowing, "$case: the stale dialog still shows at the press")
        pressConfirmWithNoFrame(case, dialog)
        val clockAfterPress = android.os.SystemClock.uptimeMillis()
        println("$case: main looper clock (ms): before the overtake $clockBefore, after it $clockAfterOvertake, after the press $clockAfterPress; Choreographer frames since before the overtake: ${frames[0]}")
        assertEquals(0, frames[0], "$case: no frame ran between the overtake and the press (a Choreographer frame callback posted before the overtake has not run; clock $clockBefore, $clockAfterOvertake, $clockAfterPress)")
        assertEquals(own, fc.fillAsk()?.itemId, "$case: the stale confirm left the other requester's ask standing, not answered (${fc.stateOf(a)})")
        assertEquals(0, otherAnswers[0], "$case: the other pick still waits; the stale confirm did not answer it (${fc.stateOf(a)})")
        fc.assertGaveNothing("$case after the stale confirm", a)
        fc.frame()
        assertEquals(own, fc.fillAsk()?.itemId, "$case: after the next frame the other requester's ask still stands, not answered (${fc.stateOf(a)})")
        assertEquals(0, otherAnswers[0], "$case: after the next frame the other pick still waits (${fc.stateOf(a)})")
        assertNull(fc.showingDialog(), "$case: after the next frame no dialog shows (${fc.stateOf(a)})")
        fc.assertComposeLive(case)
    }

    /** D-C4b stale confirm: the card confirm's stale confirm, pressed before the next frame after app M's pick on the card. */
    @Test
    fun dC4b_staleConfirmBeforeTheNextFrame() {
        staleConfirmBeforeTheNextFrame("D-C4b stale confirm before the next frame", { tapIntoTheCardAsk(it).get() }, appM)
    }

    /** D-H5b stale confirm: the chooser's stale confirm, pressed before the next frame after app P's pick on Mail. */
    @Test
    fun dH5b_staleConfirmBeforeTheNextFrame() {
        staleConfirmBeforeTheNextFrame("D-H5b stale confirm before the next frame", { pickIntoTheAsk(it).get() }, appP)
    }

    /** After the overtake and a frame no dialog shows, so there is no Cancel node to press; the other ask stands. */
    private fun cancelAfterTheOvertake(case: String, o: Overtaken) {
        fc.frame()
        assertNull(fc.showingDialog(), "$case: no dialog shows after the overtake, so there is no Cancel node to press (${fc.stateOf(o.a)})")
        fc.idle()
        assertOtherStillStands(case, o, "own Cancel", 0)
        fc.assertComposeLive(case)
    }

    /**
     * Back after the overtake. While the window's own dialog shows it holds the focus, so Back reaches the dialog (its
     * onBackPressed), and the dialog is proven the window's own and showing right at the press; with no dialog showing,
     * Back reaches the window itself (its dispatcher).
     */
    private fun backAfterTheOvertake(case: String, o: Overtaken) {
        val acted = if (o.dialog.isShowing) 1 else 0
        if (acted == 1) {
            fc.assertOwnDialog(case, o.dialog)
            assertTrue(o.dialog.isShowing, "$case: the window's own dialog shows at the Back press")
            @Suppress("DEPRECATION")
            o.dialog.onBackPressed()
        } else {
            assertNull(fc.showingDialog(), "$case: no dialog shows after the overtake, so Back reaches the window itself (${fc.stateOf(o.a)})")
            o.a.onBackPressedDispatcher.onBackPressed()
        }
        fc.frame()
        fc.idle()
        assertOtherStillStands(case, o, "Back", acted)
        fc.assertComposeLive(case)
    }

    /** D-C4b typed: a CROSS-item overtake; the master typed into the card confirm's still-showing dialog answers nothing. */
    @Test
    fun dC4b_typed() {
        typedAfterTheOvertake("D-C4b typed", cardOvertaken("D-C4b typed", sameItem = false))
    }

    /** D-C4b same item typed: app M's ask on the card itself; the master typed into the card confirm's dialog answers nothing. */
    @Test
    fun dC4b_sameItemTyped() {
        typedAfterTheOvertake("D-C4b same item typed", cardOvertaken("D-C4b same item typed", sameItem = true))
    }

    /** D-C4b cancel: after a cross-item overtake, the card confirm's own dialog's Cancel node, if it shows, cancels nothing. */
    @Test
    fun dC4b_cancel() {
        cancelAfterTheOvertake("D-C4b cancel", cardOvertaken("D-C4b cancel", sameItem = false))
    }

    /** D-C4b back: after a cross-item overtake, the card confirm's Back cancels nothing. */
    @Test
    fun dC4b_back() {
        backAfterTheOvertake("D-C4b back", cardOvertaken("D-C4b back", sameItem = false))
    }

    @Test
    fun dH1_theChoosersDialogAfterTheConfirmsTapGivesTheLogin() {
        val a = pickIntoTheAsk("D-H1").get()
        val dialog = fc.assertAskDrawn("D-H1")
        fc.typeIntoAsk("D-H1", dialog, master)
        fc.clickAskConfirm("D-H1", dialog)
        fc.idle()
        assertNull(fc.fillAsk(), "D-H1: no FILL ask is left after the yes")
        assertGaveTheLogin("D-H1 after the yes", a, userM, wordM)
    }

    @Test
    fun dH2_theChoosersDialogOverTheListGivesTheVettedAppsOwnLogin() {
        val a = launchChooser(formP, "D-H2").get()
        val row = rowNamed(a, "News")
        assertTrue(row is FillRow.Login, "rig D-H2: the vetted app's own login fills from the list (row ${row::class.simpleName})")
        pickRow(a, row)
        fc.assertFillAskOnShow("D-H2", a)
        assertNull(pickedOf(a), "D-H2: the ask is over the list, no confirm card")
        assertNull(shadowOf(a).resultIntent, "D-H2: nothing is handed back before the answer")
        val dialog = fc.assertAskDrawn("D-H2")
        fc.typeIntoAsk("D-H2", dialog, master)
        fc.clickAskConfirm("D-H2", dialog)
        fc.idle()
        assertNull(fc.fillAsk(), "D-H2: no FILL ask is left after the yes")
        assertGaveTheLogin("D-H2 after the yes", a, userP, wordP)
    }

    @Test
    fun dH3_theChoosersDialogAfterTheCardConfirmsTapGivesTheCard() {
        addCard("Spare", "5555555555554444")
        val a = launchChooser(formC, "D-H3").get()
        pickRow(a, rowNamed(a, cardName))
        assertTrue(pickedOf(a) is FillRow.CardConfirm, "D-H3: the pick shows the card confirm (picked ${pickedOf(a)}; ${fc.stateOf(a)})")
        assertNull(fc.fillAsk(), "D-H3: no ask before the confirm's tap")
        pressChooserFill(a)
        fc.assertFillAskOnShow("D-H3", a)
        assertNull(shadowOf(a).resultIntent, "D-H3: nothing is handed back before the answer")
        val dialog = fc.assertAskDrawn("D-H3")
        fc.typeIntoAsk("D-H3", dialog, master)
        fc.clickAskConfirm("D-H3", dialog)
        fc.idle()
        assertNull(fc.fillAsk(), "D-H3: no FILL ask is left after the yes")
        assertGaveTheCard("D-H3 after the yes", a)
    }

    @Test
    fun dH4_theChoosersDialogsOwnCancelGivesNothingAndTheChooserFinishes() {
        val a = pickIntoTheAsk("D-H4").get()
        val dialog = fc.assertAskDrawn("D-H4")
        fc.clickAskCancel("D-H4", dialog)
        fc.idle()
        fc.assertEndedSilently("D-H4", a)
    }

    /** A control: a FILL ask on ANOTHER item stands, and the chooser draws no dialog. */
    @Test
    fun dH5_anAskOnAnotherItemDrawsNoDialogInTheChooser() {
        val news = askOnAnotherItem("D-H5", formP, "News", appP)
        val a = launchChooser(formM, "D-H5").get()
        fc.frame()
        assertEquals(news, fc.fillAsk()?.itemId, "D-H5: the ask on News still stands (${fc.stateOf(a)})")
        assertNull(fc.showingDialog(), "D-H5: the chooser draws no dialog for an ask on another item")
    }

    /**
     * The control in its overtaking form: the chooser's own pick (Mail) waits with its ask on show, then a FILL ask on
     * ANOTHER item (News) is raised. The engine holds one ask: the new ask replaces the waiting one, and the waiting pick
     * is answered with nothing at once. The chooser draws no dialog for the other item's ask, hands back nothing for its
     * own pick, and shows the not-filled words (only the person's own cancel is silent).
     */
    @Test
    fun dH5b_anAskOnAnotherItemOvertakingTheWaitingChooserDrawsNoDialogAndGivesNothing() {
        val a = pickIntoTheAsk("D-H5b").get()
        fc.assertPasswordRoad("D-H5b")
        val news = overtakeWithAskOn("D-H5b", formP, "News", appP)
        assertNull(fc.showingDialog(), "D-H5b: the chooser draws no dialog for the ask on another item (${fc.stateOf(a)})")
        fc.assertGaveNothing("D-H5b", a)
        assertEquals(news, fc.fillAsk()?.itemId, "D-H5b: the ask on News overtook the chooser's ask (${fc.stateOf(a)})")
        assertEquals(words(Placeholder.FILL_CHOOSER_NOT_FILLED), ShadowToast.getTextOfLatestToast(), "D-H5b: the chooser's not-filled words")
    }

    /** D-H5b typed: a CROSS-item overtake; the master typed into the chooser's still-showing dialog answers nothing. */
    @Test
    fun dH5b_typed() {
        typedAfterTheOvertake("D-H5b typed", chooserOvertaken("D-H5b typed", sameItem = false))
    }

    /** D-H5b same item typed: app P's ask on the chooser's own pick (Mail); the master typed into its dialog answers nothing. */
    @Test
    fun dH5b_sameItemTyped() {
        typedAfterTheOvertake("D-H5b same item typed", chooserOvertaken("D-H5b same item typed", sameItem = true))
    }

    /** D-H5b cancel: after a cross-item overtake, the chooser's own dialog's Cancel node, if it shows, cancels nothing. */
    @Test
    fun dH5b_cancel() {
        cancelAfterTheOvertake("D-H5b cancel", chooserOvertaken("D-H5b cancel", sameItem = false))
    }

    /** D-H5b back: after a cross-item overtake, the chooser's Back cancels nothing. */
    @Test
    fun dH5b_back() {
        backAfterTheOvertake("D-H5b back", chooserOvertaken("D-H5b back", sameItem = false))
    }
}
