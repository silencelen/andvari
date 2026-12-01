package io.silencelen.andvari.core.iphone

import io.silencelen.andvari.core.app.AppApi
import io.silencelen.andvari.core.app.AppPhase
import io.silencelen.andvari.core.app.AppSnapshot
import io.silencelen.andvari.core.app.CopyKey
import io.silencelen.andvari.core.app.EarlierAccountKnown
import io.silencelen.andvari.core.app.EntryApi
import io.silencelen.andvari.core.app.EntryScreen
import io.silencelen.andvari.core.app.ForgetEarlierResult
import io.silencelen.andvari.core.app.InstanceLabel
import io.silencelen.andvari.core.app.LinkDeviceEnd
import io.silencelen.andvari.core.app.ServerKind
import io.silencelen.andvari.core.app.fake.FakeScene
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The fake, with the offer to forget an earlier account standing on the ended device link as the engine raises it at a
 * link's pickup (the fake's own link never raises it): shown only in the entry phase on the screen it was raised on, its
 * steps played as the engine plays them, every forgetting counted. At NOT_CONFIRMED, as the engine, the second step is
 * shown again as a NEW confirming object with what holds now (another count of changes not sent).
 */
private class OfferOnEndedLink(val ends: Ends) : AppApi by ends {
    var offer: EarlierAccountKnown? = null
    var answer: ForgetEarlierResult = ForgetEarlierResult.FORGOTTEN
    var forgets = 0
    var forgotten = 0
    var asks = 0
    private var unsentNow = 2
    private var cachedBase: AppSnapshot? = null
    private var cachedOffer: EarlierAccountKnown? = null
    private var cached: AppSnapshot? = null
    private val drawn = MutableStateFlow(ends.snapshot)

    override val snapshots: StateFlow<AppSnapshot> get() = drawn
    override val snapshot: AppSnapshot get() = derive().also { drawn.value = it }

    init {
        CoroutineScope(Dispatchers.Unconfined).launch { ends.snapshots.collect { drawn.value = derive() } }
    }

    private fun shown(): EarlierAccountKnown? {
        val base = ends.snapshot
        return offer?.takeIf { base.phase == AppPhase.ENTRY && it.on === base.entry }
    }

    private fun derive(): AppSnapshot {
        val base = ends.snapshot
        val o = shown()
        val c = cached
        if (c != null && cachedBase === base && cachedOffer === o) return c
        val s = if (o == null) base else AppSnapshot(
            base.phase, base.entry, base.locked, base.account, base.instance, base.oldData, base.busy,
            keptSignedOut = base.keptSignedOut,
            keptSignedOutNotConfirmed = base.keptSignedOutNotConfirmed,
            keptSignedOutLine = base.keptSignedOutLine,
            keptSignedOutSignOutFirstLine = base.keptSignedOutSignOutFirstLine,
            containedFaults = base.containedFaults,
            kitWiped = base.kitWiped,
            earlierAccount = o,
            rememberedNewAccount = base.rememberedNewAccount,
            policyWipe = base.policyWipe,
            closedForPolicy = base.closedForPolicy,
            policyWipeOwed = base.policyWipeOwed,
        )
        cachedBase = base
        cachedOffer = o
        cached = s
        return s
    }

    private fun publish() {
        drawn.value = derive()
    }

    /** A new offer on [on], at its first step; [confirming]: at its second step, with no ask through the model. */
    fun raise(on: Any, keptCopy: Boolean = true, confirming: Boolean = false) {
        offer = make(on, keptCopy, confirming)
        publish()
    }

    private fun make(on: Any, keptCopy: Boolean, confirming: Boolean): EarlierAccountKnown =
        EarlierAccountKnown(
            "ada@example.com", InstanceLabel("Server", "https://server.example.com", ServerKind.PUBLIC_SERVER, false),
            keptCopy, if (keptCopy) unsentNow else null, confirming,
            "https://server.example.com", "ada@example.com", "earlier:ada", on, "served:ada",
        )

    override val entry: EntryApi = object : EntryApi by ends.entry {
        override fun askToForgetEarlierAccount(offer: EarlierAccountKnown): Boolean {
            if (shown() !== offer || offer.confirming) return false
            asks++
            this@OfferOnEndedLink.offer = make(offer.on, offer.keptCopy, confirming = true)
            publish()
            return true
        }

        override fun keepEarlierAccount(offer: EarlierAccountKnown) {
            if (shown() !== offer) return
            this@OfferOnEndedLink.offer = if (offer.confirming) make(offer.on, offer.keptCopy, confirming = false) else null
            publish()
        }

        override suspend fun forgetEarlierAccount(confirmation: EarlierAccountKnown): ForgetEarlierResult {
            forgets++
            if (shown() !== confirmation) return ForgetEarlierResult.STALE
            if (!confirmation.confirming) return ForgetEarlierResult.NOT_CONFIRMED
            val r = answer
            offer = when (r) {
                ForgetEarlierResult.UNDER_WAY, ForgetEarlierResult.REQUEST_KEPT -> make(confirmation.on, confirmation.keptCopy, confirming = false)
                ForgetEarlierResult.NOT_CONFIRMED -> {
                    unsentNow += 5
                    make(confirmation.on, confirmation.keptCopy, confirming = true)
                }
                else -> null
            }
            if (r == ForgetEarlierResult.FORGOTTEN) forgotten++
            publish()
            return r
        }
    }
}

/** An ended device link over the fake, an account kept here and the offer raised on it; the model's clock reads [now]. */
private class EarlierBed(raise: Boolean = true) {
    val crashes = Crashes()
    val ends = Ends(fake(FakeScene.VAULTS))
    var now = 5_000L
    val api: OfferOnEndedLink
    val m: IphoneTrustModel
    val screens: IphoneScreens
    val screen: EntryScreen.LinkDeviceEnded

    init {
        ends.fake.script.sessionEndedByServer()
        ends.fake.signInAgain(assertNotNull(ends.fake.snapshot.locked, "the bed: locked"))
        api = OfferOnEndedLink(ends)
        m = model(api, crashes, { now })
        screens = IphoneScreens(m, crashes.scope, {})
        screen = EntryScreen.LinkDeviceEnded(LinkDeviceEnd.ANOTHER_SESSION_KEPT, null)
        ends.fake.entryScreen = screen
        ends.fake.publish()
        if (raise) api.raise(screen)
        m.onSnapshot(api.snapshot)
        assertTrue(api.snapshot.entry === screen, "the bed: the ended link is published")
        assertNotNull(api.snapshot.keptSignedOut, "the bed: an account kept")
    }

    val actions: IphoneActions get() = screens.actions
    val offer: EarlierAccountKnown? get() = api.snapshot.earlierAccount

    fun all(): List<IphoneRow> = ArrayList<IphoneRow>().also { out -> IphoneForm.walk(screens.rows.rows) { out += it } }

    fun ids(): List<String> = all().map { it.id }.filter { it.startsWith("linkEnded.") }

    fun has(id: String): Boolean = all().any { it.id == id }

    fun press(id: String): IphoneRow.Press = assertIs<IphoneRow.Press>(all().single { it.id == id }, id)

    fun row(id: String): IphoneRow = all().single { it.id == id }

    fun tap(p: IphoneRow.Press) {
        p.tap.press(emptyMap())
        m.onSnapshot(api.snapshot)
    }

    fun holdBusy() {
        ends.fake.script.holdNext()
        crashes.scope.launch { ends.fake.openAppLink("andvari://held") }
        m.onSnapshot(api.snapshot)
        assertTrue(api.snapshot.busy, "the bed: the engine is busy")
    }
}

private const val P = "linkEnded.earlier"
private const val GAP = "linkEnded.gap"
private const val SIGN_OUT = "linkEnded.wayOut.signOut"
private const val WAY_ASK = "linkEnded.wayOut.ask"
private const val FORGET = "$P.forget"
private const val CONFIRM = "$P.confirm"
private const val CANCEL = "$P.cancel"
private const val HOLD_MS = IphoneTrustModel.SIGN_OUT_SECOND_YES_HOLD_MS

private fun shownOf(r: IphoneRow): String = when (r) {
    is IphoneRow.Title -> r.text.shown()
    is IphoneRow.Line -> r.text.shown()
    is IphoneRow.Press -> r.label.shown()
    else -> error("no words: ${r.id}")
}

/**
 * The offer to forget an earlier account on this phone, drawn as rows under the ended device link's way out
 * ([IphoneAskRows.earlierAccount]): the offer, its second step, the second step's press held for a second after the
 * model first saw that very confirmation on show, and cancel at both.
 */
class IphoneEarlierAccountRowsTest {
    private fun firstStepIds(): List<String> = listOf("$P.gap", "$P.title", "$P.line.1", "$P.line.2", "$P.line.3", "$P.line.4", FORGET, CANCEL)

    // ---- 1 ----

    /** Attack: an offer drawn where none stands, out of place, outside the entry phase, an id twice, or words not its own. */
    @Test
    fun theOfferIsDrawnUnderTheWayOutOnlyWhereOneStands() {
        val none = EarlierBed(raise = false)
        assertNull(none.offer, "the bed: no offer")
        assertTrue(none.all().none { it.id.startsWith(P) }, "no offer: no row of it")
        none.crashes.none()

        val b = EarlierBed()
        val offer = assertNotNull(b.offer, "the bed: offered")
        assertFalse(offer.confirming)
        val all = b.all().map { it.id }
        assertEquals(all.distinct(), all, "no id twice")
        val ids = b.ids()
        val at = ids.indexOf("$P.gap")
        assertTrue(at > ids.indexOf(SIGN_OUT) && ids.indexOf(SIGN_OUT) >= 0, "after the way out: $ids")
        assertEquals(firstStepIds() + GAP, ids.subList(at, at + firstStepIds().size + 1), "the first step's ids, before the gap")
        val title = assertIs<IphoneRow.Title>(b.row("$P.title"))
        assertTrue(title.small)
        assertEquals(IphoneText.of(offer.title).shown(), title.text.shown())
        val lines = listOf(IphoneText.of(offer.refusal), IphoneText.of(offer.ifRemade), IphoneText.of(offer.ifServer), IphoneText.of(offer.howToTell))
        lines.forEachIndexed { i, t ->
            val l = assertIs<IphoneRow.Line>(b.row("$P.line.${i + 1}"))
            assertEquals(IphoneLineLook.PLAIN, l.look)
            assertEquals(t.shown(), l.text.shown(), "line ${i + 1}")
        }
        val f = b.press(FORGET)
        assertEquals(IphoneText.of(offer.forgetLabel).shown(), f.label.shown())
        val c = b.press(CANCEL)
        assertEquals(IphoneText.of(CopyKey.CANCEL).shown(), c.label.shown())
        for (p in listOf(f, c)) {
            assertEquals(IphonePressStyle.SECOND, p.style, p.id)
            assertTrue(p.enabled, p.id)
            assertFalse(p.busy, p.id)
        }
        b.crashes.none()

        // A snapshot outside the entry phase that carries an offer draws nothing of it.
        val base = b.api.snapshot
        val outside = AppSnapshot(AppPhase.UNLOCKED, base.entry, null, null, base.instance, base.oldData, false, earlierAccount = offer)
        val form = IphoneForm(b.m, null, {}, {})
        val l = form.list("case", false, false, false) { IphoneAskRows.earlierAccount(offer, outside, "case.earlier", form, b.actions) }
        assertTrue(l.rows.isEmpty(), "outside the entry phase: nothing")
        val inside = form.list("case", false, false, false) { IphoneAskRows.earlierAccount(offer, base, "case.earlier", form, b.actions) }
        assertTrue(inside.rows.isNotEmpty(), "the bed: drawn in the entry phase")
        val nul = form.list("case", false, false, false) { IphoneAskRows.earlierAccount(null, base, "case.earlier", form, b.actions) }
        assertTrue(nul.rows.isEmpty(), "no offer: nothing")
    }

    // ---- 2 ----

    /** Attack: the offer's press forgetting by itself, asking twice, or a second step missing a line the engine gives. */
    @Test
    fun theOffersPressOpensTheSecondStepAndForgetsNothing() {
        val b = EarlierBed()
        b.tap(b.press(FORGET))
        assertEquals(1, b.api.asks, "asked once")
        val confirming = assertNotNull(b.offer)
        assertTrue(confirming.confirming, "the second step")
        assertEquals(0, b.api.forgets, "nothing forgotten yet")
        assertFalse(b.has(FORGET), "no first-step press on the second step")
        val ids = b.ids()
        val at = ids.indexOf("$P.gap")
        val lines = confirming.confirmLines
        assertTrue(lines.size >= 2, "the bed: lines to draw")
        val expected = listOf("$P.gap", "$P.title") + lines.indices.map { "$P.line.${it + 1}" } + listOf(CONFIRM, CANCEL, GAP)
        assertEquals(expected, ids.subList(at, at + expected.size))
        assertEquals(IphoneText.of(assertNotNull(confirming.confirmTitle)).shown(), shownOf(b.row("$P.title")))
        lines.forEachIndexed { i, line -> assertEquals(IphoneText.of(line).shown(), shownOf(b.row("$P.line.${i + 1}")), "line ${i + 1}") }
        val c = b.press(CONFIRM)
        assertEquals(IphoneText.of(assertNotNull(confirming.confirmLabel)).shown(), c.label.shown())
        assertEquals(IphonePressStyle.SECOND, c.style)
        assertTrue(c.enabled)
        assertTrue(b.press(CANCEL).enabled)
        b.crashes.none()
    }

    // ---- 3 ----

    /** Attack: the second touch of a double tap landing on the second step's press and forgetting. */
    @Test
    fun aDoubleTapForgetsNothingAndTheHeldPressForgetsOnce() {
        for (double in listOf(false, true)) {
            val b = EarlierBed()
            b.tap(b.press(FORGET))
            val confirm = b.press(CONFIRM)
            b.tap(confirm)
            assertEquals(0, b.api.forgets, "double $double: at once: nothing")
            b.now += HOLD_MS - 1
            b.tap(confirm)
            assertEquals(0, b.api.forgets, "double $double: a moment short: nothing")
            assertTrue(assertNotNull(b.offer).confirming, "double $double: the second step stays")
            b.now += 1
            b.tap(confirm)
            if (double) b.tap(confirm)
            assertEquals(1, b.api.forgets, "double $double: at the second: forgotten once")
            assertNull(b.offer, "double $double: the offer gone")
            assertFalse(b.has("$P.gap"), "double $double: no row of it")
            b.crashes.none()
        }
    }

    // ---- 4 ----

    /** Attack: a press kept from one step, or from an offer gone, acting on another. */
    @Test
    fun aKeptTapForgetsNothing() {
        val b = EarlierBed()
        val forget = b.press(FORGET)
        b.tap(forget)
        b.now += HOLD_MS * 5
        b.tap(forget)
        assertEquals(1, b.api.asks, "the first step's press on the second asks nothing")
        assertEquals(0, b.api.forgets, "and forgets nothing")
        b.crashes.none()

        for (road in listOf("cancel", "forgotten", "kept")) {
            val c = EarlierBed()
            c.tap(c.press(FORGET))
            val confirm = c.press(CONFIRM)
            when (road) {
                "cancel" -> c.tap(c.press(CANCEL))
                "forgotten" -> {
                    c.now += HOLD_MS
                    c.tap(confirm)
                    assertEquals(1, c.api.forgets, "$road: the bed: forgotten")
                    c.api.raise(c.screen)
                    c.m.onSnapshot(c.api.snapshot)
                }
                else -> {
                    c.tap(c.press(CANCEL))
                    c.tap(c.press(CANCEL))
                    assertNull(c.offer, "$road: the bed: the offer kept and gone")
                    c.api.raise(c.screen)
                    c.m.onSnapshot(c.api.snapshot)
                }
            }
            val before = c.api.forgets
            assertFalse(assertNotNull(c.offer, "$road: an offer at its first step").confirming)
            c.now += HOLD_MS * 5
            c.tap(confirm)
            assertEquals(before, c.api.forgets, "$road: the kept press forgets nothing")
            assertFalse(assertNotNull(c.offer).confirming, "$road: no step taken")
            c.tap(c.press(FORGET))
            c.tap(confirm)
            assertEquals(before, c.api.forgets, "$road: on the new second step, at once: nothing")
            c.crashes.none()
        }
    }

    // ---- 5 ----

    /** Attack: cancel forgetting, or the cancel of the second step taking the offer away. */
    @Test
    fun cancelLeadsBackThenAway() {
        val b = EarlierBed()
        b.tap(b.press(FORGET))
        b.now += HOLD_MS * 5
        b.tap(b.press(CANCEL))
        assertFalse(assertNotNull(b.offer, "back to the offer").confirming)
        assertTrue(b.has(FORGET) && !b.has(CONFIRM), "the first step drawn")
        b.tap(b.press(CANCEL))
        assertNull(b.offer, "the offer away")
        assertTrue(b.all().none { it.id.startsWith(P) }, "no row of it")
        assertEquals(0, b.api.forgets)
        b.crashes.none()
    }

    // ---- 6 ----

    /** Attack: a press enabled or asking while the app is busy, or a result said in words not the offer's own. */
    @Test
    fun aBusyAppAsksNothingAndEachResultIsTheOffersLine() {
        val b = EarlierBed()
        val forget = b.press(FORGET)
        b.holdBusy()
        assertTrue(listOf(b.press(FORGET), b.press(CANCEL)).none { it.enabled }, "busy: nothing enabled")
        b.tap(b.press(FORGET))
        b.tap(forget)
        b.tap(b.press(CANCEL))
        assertEquals(0, b.api.asks, "busy: nothing asked")
        assertFalse(assertNotNull(b.offer, "busy: the offer stays").confirming)
        b.crashes.none()

        val c = EarlierBed()
        c.tap(c.press(FORGET))
        val confirm = c.press(CONFIRM)
        c.holdBusy()
        c.now += HOLD_MS * 5
        assertTrue(listOf(c.press(CONFIRM), c.press(CANCEL)).none { it.enabled }, "busy: the second step's presses not enabled")
        c.tap(c.press(CONFIRM))
        c.tap(confirm)
        c.tap(c.press(CANCEL))
        assertEquals(0, c.api.forgets, "busy: nothing forgotten")
        assertTrue(assertNotNull(c.offer).confirming, "busy: the second step stays")
        c.crashes.none()

        val said = ForgetEarlierResult.entries.filter { it.sentence != null }
        assertTrue(said.isNotEmpty(), "the bed: results with a line")
        for (r in said) {
            val d = EarlierBed()
            d.api.answer = r
            d.tap(d.press(FORGET))
            val confirmation = assertNotNull(d.offer)
            d.now += HOLD_MS
            d.tap(d.press(CONFIRM))
            assertEquals(1, d.api.forgets, "$r: the bed: asked")
            val want = assertNotNull(confirmation.lineFor(r), "$r: the bed: a line")
            val line = assertNotNull(assertNotNull(d.m.saidOn(d.api.snapshot), "$r: said").words.line, "$r: a line")
            assertEquals(want.key, line.key, "$r")
            assertEquals(want.values, line.values, "$r")
            d.crashes.none()
        }
    }

    // ---- 7 ----

    /** Attack: two confirmations open at once, or another screen's ids changed. */
    @Test
    fun oneConfirmationAtATimeAndEveryOtherScreenAsItWas() {
        val b = EarlierBed()
        b.tap(b.press(SIGN_OUT))
        assertEquals(SignOutStep.FIRST, b.actions.signOutAskShown.step, "the bed: the way out's confirmation open")
        b.tap(b.press(FORGET))
        assertEquals(SignOutStep.CLOSED, b.actions.signOutAskShown.step, "the forget press closes it")
        assertFalse(b.has(WAY_ASK), "its question gone")
        assertTrue(assertNotNull(b.offer).confirming, "the second step on show")
        assertEquals(0, b.ends.count("signOut"))
        b.crashes.none()

        val c = EarlierBed()
        c.tap(c.press(FORGET))
        assertTrue(assertNotNull(c.offer).confirming, "the bed: the second step")
        c.tap(c.press(SIGN_OUT))
        assertFalse(assertNotNull(c.offer).confirming, "the way out's press takes the second step back")
        assertFalse(c.has(CONFIRM))
        assertEquals(SignOutStep.FIRST, c.actions.signOutAskShown.step, "its own confirmation open")
        assertEquals(0, c.api.forgets)
        c.crashes.none()

        for (scene in FakeScene.entries) {
            val r = RowsBed(scene)
            val s = r.api.snapshot
            val own = r.all(r.screens.rows).map { it.id }.filter { !it.startsWith("frame.") }
            assertTrue(own.none { it.contains(".earlier") }, "$scene: no offer drawn: $own")
            val shown = r.m.placeOf(s).screen
            if (shown != null && shown in drawnEntryIds) assertEquals(drawnEntryIds[shown], own, "$scene: its ids")
            r.crashes.none()
        }
    }

    // ---- 8 ----

    /**
     * Attack: a confirmation the engine shows again by itself (the one answered no longer holds) confirmed by the second
     * touch of the same double tap, under a hold long over since the ask.
     */
    @Test
    fun aConfirmationShownAgainByTheEngineIsHeldFromItsOwnSight() {
        val b = EarlierBed()
        b.tap(b.press(FORGET))
        val first = assertNotNull(b.offer, "the bed: the second step")
        b.now += 10_000
        b.api.answer = ForgetEarlierResult.NOT_CONFIRMED
        b.tap(b.press(CONFIRM))
        assertEquals(1, b.api.forgets, "the bed: the first touch reached the engine")
        val again = assertNotNull(b.offer, "the bed: shown again")
        assertTrue(again !== first && again.confirming, "the bed: a new confirmation")
        assertTrue(again.unsentChanges != first.unsentChanges, "the bed: with what holds now")
        val seenAt = b.now
        b.api.answer = ForgetEarlierResult.FORGOTTEN
        b.now += 120
        b.tap(b.press(CONFIRM))
        assertEquals(1, b.api.forgets, "the second touch of the double tap reaches nothing")
        assertEquals(0, b.api.forgotten, "and forgets nothing")
        b.now = seenAt + HOLD_MS - 1
        b.tap(b.press(CONFIRM))
        assertEquals(0, b.api.forgotten, "a moment short of the hold: nothing")
        b.now = seenAt + HOLD_MS
        val confirm = b.press(CONFIRM)
        b.tap(confirm)
        b.tap(confirm)
        assertEquals(1, b.api.forgotten, "a second after it came on show: forgotten once")
        assertNull(b.offer)
        b.crashes.none()
    }

    // ---- 9 ----

    /** Attack: the hold counted from a first refused tap, so the person who read the second step must tap twice. */
    @Test
    fun theFirstTapAfterTheHoldForgets() {
        val b = EarlierBed()
        b.tap(b.press(FORGET))
        assertTrue(assertNotNull(b.offer).confirming, "the bed: the second step on show")
        b.now += 5_000
        b.tap(b.press(CONFIRM))
        assertEquals(1, b.api.forgets, "the first tap reaches the engine")
        assertEquals(1, b.api.forgotten, "and forgets")
        b.crashes.none()
    }

    // ---- 10 ----

    /** Attack: the same confirmation drawn again, busy and not, starting its hold anew. */
    @Test
    fun theSameConfirmationDrawnAgainKeepsItsHold() {
        val b = EarlierBed()
        b.tap(b.press(FORGET))
        val confirming = assertNotNull(b.offer)
        val seenAt = b.now
        b.now += 400
        b.holdBusy()
        b.now += 200
        b.ends.fake.script.releaseHold()
        b.m.onSnapshot(b.api.snapshot)
        assertFalse(b.api.snapshot.busy, "the bed: busy no more")
        b.ends.fake.publish()
        b.m.onSnapshot(b.api.snapshot)
        assertTrue(b.offer === confirming, "the bed: the same confirmation drawn again")
        b.now = seenAt + HOLD_MS - 1
        b.tap(b.press(CONFIRM))
        assertEquals(0, b.api.forgets, "a moment short: nothing")
        b.now = seenAt + HOLD_MS
        b.tap(b.press(CONFIRM))
        assertEquals(1, b.api.forgotten, "a second after its first sight: forgotten")
        b.crashes.none()
    }

    // ---- 11 ----

    /** Attack: a confirmation that came on show with no ask through this model confirmed at once. */
    @Test
    fun aConfirmationWithNoAskHereIsHeldFromWhenTheModelSawIt() {
        val b = EarlierBed(raise = false)
        b.api.raise(b.screen, confirming = true)
        val seenAt = b.now
        b.m.onSnapshot(b.api.snapshot)
        assertTrue(assertNotNull(b.offer).confirming, "the bed: the second step on show")
        assertEquals(0, b.api.asks, "the bed: no ask")
        b.now += 120
        b.tap(b.press(CONFIRM))
        b.now = seenAt + HOLD_MS - 1
        b.tap(b.press(CONFIRM))
        assertEquals(0, b.api.forgets, "within the first second: nothing")
        b.now = seenAt + HOLD_MS
        val confirm = b.press(CONFIRM)
        b.tap(confirm)
        b.tap(confirm)
        assertEquals(1, b.api.forgotten, "after it: forgotten once")
        assertEquals(1, b.api.forgets)
        b.crashes.none()
    }

    // ---- 12 ----

    /** Attack: the hold of a confirmation cancelled carried over to the next ask's. */
    @Test
    fun cancelThenAskAgainHoldsTheNewConfirmation() {
        val b = EarlierBed()
        b.tap(b.press(FORGET))
        val first = assertNotNull(b.offer)
        b.now += 5_000
        b.tap(b.press(CANCEL))
        assertFalse(assertNotNull(b.offer).confirming, "the bed: back to the offer")
        b.tap(b.press(FORGET))
        val second = assertNotNull(b.offer)
        assertTrue(second !== first && second.confirming, "the bed: a new confirmation")
        val seenAt = b.now
        b.tap(b.press(CONFIRM))
        b.now = seenAt + HOLD_MS - 1
        b.tap(b.press(CONFIRM))
        assertEquals(0, b.api.forgets, "the new confirmation's own hold: nothing")
        b.now = seenAt + HOLD_MS
        b.tap(b.press(CONFIRM))
        assertEquals(1, b.api.forgotten, "after it: forgotten")
        b.crashes.none()
    }

    // ---- 13 ----

    /** Attack: a clock gone back between the sight and the tap counted as a hold over. */
    @Test
    fun aClockGoneBackCountsAgainFromTheLowerReading() {
        val b = EarlierBed()
        b.tap(b.press(FORGET))
        val seenAt = b.now
        b.now = seenAt - 1_000
        b.tap(b.press(CONFIRM))
        assertEquals(0, b.api.forgets, "the clock gone back: not over")
        val lower = b.now
        b.now = lower + HOLD_MS - 1
        b.tap(b.press(CONFIRM))
        assertEquals(0, b.api.forgets, "counted again from the lower reading: a moment short")
        b.now = lower + HOLD_MS
        b.tap(b.press(CONFIRM))
        assertEquals(1, b.api.forgotten, "a second after the lower reading: forgotten")
        b.crashes.none()
    }
}
