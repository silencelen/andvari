package io.silencelen.andvari.core.iphone

import io.silencelen.andvari.core.app.AppApi
import io.silencelen.andvari.core.app.AppPhase
import io.silencelen.andvari.core.app.AppSnapshot
import io.silencelen.andvari.core.app.CreateAccountResult
import io.silencelen.andvari.core.app.EarlierAccountKnown
import io.silencelen.andvari.core.app.EntryApi
import io.silencelen.andvari.core.app.EntryScreen
import io.silencelen.andvari.core.app.ForgetEarlierResult
import io.silencelen.andvari.core.app.InstanceLabel
import io.silencelen.andvari.core.app.IntentResult
import io.silencelen.andvari.core.app.KeptStops
import io.silencelen.andvari.core.app.KeptWayOut
import io.silencelen.andvari.core.app.KitRecoverResult
import io.silencelen.andvari.core.app.KitScanResult
import io.silencelen.andvari.core.app.LinkDeviceEnd
import io.silencelen.andvari.core.app.LinkPasswordResult
import io.silencelen.andvari.core.app.MasterPasswordPrompt
import io.silencelen.andvari.core.app.ReplacePasswordResult
import io.silencelen.andvari.core.app.ServerKind
import io.silencelen.andvari.core.app.SignInAnswer
import io.silencelen.andvari.core.app.SignUpStartResult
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
import kotlin.test.assertSame
import kotlin.test.assertTrue

/**
 * The fake, with an offer to forget an earlier account handed in its snapshot as the engine hands one after a refusal
 * (shown in whatever phase the test puts it, so that the rows alone must keep it out where it does not stand), and the
 * kept account's prompt replaced where [keptInstead] is set. Every ask, keep and forgetting is counted.
 */
private class OfferBeside(val ends: Ends) : AppApi by ends {
    var offer: EarlierAccountKnown? = null
    var keptInstead: MasterPasswordPrompt? = null
    var asks = 0
    var keeps = 0
    var forgets = 0
    private var cachedBase: AppSnapshot? = null
    private var cachedOffer: EarlierAccountKnown? = null
    private var cachedKept: MasterPasswordPrompt? = null
    private var cached: AppSnapshot? = null
    private val drawn = MutableStateFlow(ends.snapshot)

    override val snapshots: StateFlow<AppSnapshot> get() = drawn
    override val snapshot: AppSnapshot get() = derive().also { drawn.value = it }

    init {
        CoroutineScope(Dispatchers.Unconfined).launch { ends.snapshots.collect { drawn.value = derive() } }
    }

    private fun derive(): AppSnapshot {
        val base = ends.snapshot
        val o = offer
        val k = keptInstead
        val c = cached
        if (c != null && cachedBase === base && cachedOffer === o && cachedKept === k) return c
        val s = if (o == null && k == null) base else AppSnapshot(
            base.phase, base.entry, base.locked, base.account, base.instance, base.oldData, base.busy,
            keptSignedOut = k ?: base.keptSignedOut,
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
        cachedKept = k
        cached = s
        return s
    }

    fun publish() {
        drawn.value = derive()
    }

    /** A new offer on [on]; [confirming]: at its second step, with no ask through the model. */
    fun raise(on: Any, confirming: Boolean = false) {
        offer = make(on, confirming)
        publish()
    }

    private fun make(on: Any, confirming: Boolean): EarlierAccountKnown =
        EarlierAccountKnown(
            "bo@example.org", InstanceLabel("Home", "https://home.example.org", ServerKind.PUBLIC_SERVER, false),
            true, 3, confirming,
            "https://home.example.org", "bo@example.org", "earlier:bo", on, "served:bo",
        )

    override val entry: EntryApi = object : EntryApi by ends.entry {
        override fun askToForgetEarlierAccount(offer: EarlierAccountKnown): Boolean {
            if (this@OfferBeside.offer !== offer || offer.confirming) return false
            asks++
            this@OfferBeside.offer = make(offer.on, confirming = true)
            publish()
            return true
        }

        override fun keepEarlierAccount(offer: EarlierAccountKnown) {
            if (this@OfferBeside.offer !== offer) return
            keeps++
            this@OfferBeside.offer = if (offer.confirming) make(offer.on, confirming = false) else null
            publish()
        }

        override suspend fun forgetEarlierAccount(confirmation: EarlierAccountKnown): ForgetEarlierResult {
            if (offer !== confirmation || !confirmation.confirming) return ForgetEarlierResult.STALE
            forgets++
            offer = null
            publish()
            return ForgetEarlierResult.FORGOTTEN
        }
    }
}

/**
 * The iPhone's screens over the fake on [scene], with the account its server signed out kept here where [kept]; the
 * model's clock reads [now], which only the test moves.
 */
private class SaidBed(scene: FakeScene = FakeScene.VAULTS, kept: Boolean = true) {
    val crashes = Crashes()
    val ends = Ends(fake(scene))
    var now = 5_000L
    val api: OfferBeside
    val m: IphoneTrustModel
    val screens: IphoneScreens

    init {
        if (kept) {
            ends.fake.script.sessionEndedByServer()
            ends.fake.signInAgain(assertNotNull(ends.fake.snapshot.locked, "the bed: locked"))
        }
        api = OfferBeside(ends)
        m = model(api, crashes, { now })
        screens = IphoneScreens(m, crashes.scope, {})
    }

    /** [screen] on show, published as the engine publishes it. */
    fun show(screen: EntryScreen) {
        ends.fake.entryScreen = screen
        ends.fake.publish()
        m.onSnapshot(api.snapshot)
        assertSame(screen, api.snapshot.entry, "the bed: the screen is published")
    }

    /** The entry screen another fake shows on [scene]. */
    fun borrow(scene: FakeScene): EntryScreen = assertNotNull(fake(scene).snapshot.entry, "the bed: $scene shows an entry screen")

    /** [r] answered on the screen on show, said there. */
    fun say(r: IntentResult) {
        m.note(m.placeOf(api.snapshot), r)
    }

    fun rows(): IphoneRowList = screens.rows

    fun all(l: IphoneRowList = rows()): List<IphoneRow> = ArrayList<IphoneRow>().also { out -> IphoneForm.walk(l.rows) { out += it } }

    fun ids(l: IphoneRowList = rows()): List<String> = all(l).map { it.id }

    fun press(id: String, l: IphoneRowList = rows()): IphoneRow.Press = assertIs<IphoneRow.Press>(all(l).single { it.id == id }, id)

    /** The one press of [l] whose id starts with [start] and ends with [end]. */
    fun pressLike(start: String, end: String, l: IphoneRowList = rows()): IphoneRow.Press =
        assertIs<IphoneRow.Press>(all(l).single { it.id.startsWith(start) && it.id.endsWith(end) }, "$start…$end: ${ids(l)}")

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

private const val SAID = "frame.said"
private const val KEYS = "frame.keysWayOut"
private const val WAY = "frame.wayOut."
private const val EARLIER = "frame.earlier."
private const val HOLD_MS = IphoneTrustModel.SIGN_OUT_SECOND_YES_HOLD_MS

/** Every answer of a step of signing in or signing up that can name something kept here. */
private val RESULTS: List<IntentResult> =
    listOf<IntentResult>() + SignInAnswer.entries + SignUpStartResult.entries + CreateAccountResult.entries + ReplacePasswordResult.entries +
        KitRecoverResult.entries + KitScanResult.entries + LinkPasswordResult.entries

/** The end of the id of the press that opens [way]. */
private fun pressEnd(way: KeptWayOut): String = when (way) {
    KeptWayOut.SIGN_OUT_KEPT_ACCOUNT -> ".signOut"
    KeptWayOut.REMOVE_THIS_COPY -> ".removeCopy"
    KeptWayOut.REMOVE_HELD_OPERATOR_ACCOUNT -> ".removeHeld"
}

/**
 * What can be done about a refused step, drawn under the line the frame says it in ([IphoneFrameRows]), as the phone's
 * other app draws it under the same answer: the line for keys this phone does not know, the way out the answer names
 * ([KeptStops.wayOut], [IphoneAskRows.wayOut]) and the offer to forget an earlier account ([IphoneAskRows.earlierAccount]);
 * each once, only where it stands, every press bound to what it was drawn for.
 */
class IphoneSaidWaysOutTest {
    /** Attack: a refusal with a way out drawn without its press, out of order, under a screen's id, or one without it given more. */
    @Test
    fun eachAnswerWithAWayOutDrawsItUnderTheSaidLine() {
        val b = SaidBed()
        b.show(b.borrow(FakeScene.SIGN_IN))
        assertNotNull(b.api.snapshot.keptSignedOut, "the bed: an account is kept here")
        val own = b.ids()
        assertTrue(own.none { it.startsWith("frame.") }, "the bed: nothing above the screen yet: $own")
        val ways = HashSet<KeptWayOut>()
        var without = 0
        for (r in RESULTS) {
            b.m.clearSaid()
            b.say(r)
            val all = b.ids()
            val at = all.indexOf(SAID)
            if (at < 0) continue
            val under = all.drop(at + 1).takeWhile { it.startsWith("frame.") }
            assertTrue(all.drop(at + 1 + under.size).none { it.startsWith("frame.") }, "$r: the screen's own rows follow: $all")
            val keys = if (r == SignInAnswer.SERVER_KEYS_NOT_KNOWN_HERE) listOf(KEYS) else emptyList()
            val way = KeptStops.wayOut(r)
            if (way == null) {
                without++
                assertEquals(keys, under, "$r: nothing more than the said line: $all")
                continue
            }
            ways += way
            assertEquals(keys.size + 1, under.size, "$r: the way out's one press under the line: $all")
            assertEquals(keys, under.take(keys.size), "$r: the keys' line first: $all")
            val p = under.last()
            assertTrue(p.startsWith(WAY) && p.endsWith(pressEnd(way)), "$r: the press of $way, under the frame's own id: $all")
            assertTrue(b.press(p).enabled, "$r: it can be pressed")
            assertEquals(all.size, all.toSet().size, "$r: no two rows share an id: $all")
        }
        assertEquals(KeptWayOut.entries.toSet(), ways, "the bed: every way out was drawn")
        assertTrue(without > 0, "the bed: answers without a way out were said")
        b.m.clearSaid()
        b.say(SignInAnswer.SERVER_KEYS_NOT_KNOWN_HERE)
        val line = assertIs<IphoneRow.Line>(b.all().single { it.id == KEYS })
        assertEquals(IphonePlaceholder.SIGN_IN_KEYS_WAY_OUT, assertIs<IphoneText.Ph>(line.text).placeholder, "the keys' way-out line")
        b.crashes.none()
    }

    /** Attack: the offer missing under the said line, drawn with none handed, or its presses acting otherwise than on the ended link. */
    @Test
    fun theEarlierOfferStandsUnderTheSaidLineAtBothSteps() {
        val b = SaidBed()
        val screen = b.borrow(FakeScene.SIGN_IN)
        b.show(screen)
        val plain = assertNotNull(SignInAnswer.entries.firstOrNull { KeptStops.wayOut(it) == null && !it.done }, "the bed: a refusal with no way out")
        b.say(plain)
        assertTrue(b.ids().none { it.startsWith(EARLIER) }, "no offer handed, none drawn: ${b.ids()}")

        b.api.raise(screen)
        val first = b.ids()
        val at = first.indexOf(SAID)
        assertTrue(at >= 0, "the bed: the refusal is said: $first")
        val offer = first.filter { it.startsWith(EARLIER) }
        assertEquals(offer, first.subList(at + 1, at + 1 + offer.size), "the offer right under the said line: $first")
        assertTrue(offer.any { it.endsWith(".forget") } && offer.any { it.endsWith(".cancel") }, "its two presses: $offer")
        b.tap(b.pressLike(EARLIER, ".forget"))
        assertEquals(1, b.api.asks, "the offer's press asks for the second step")
        assertTrue(assertNotNull(b.api.snapshot.earlierAccount).confirming, "the bed: the second step is on show")

        val second = b.ids().filter { it.startsWith(EARLIER) }
        assertTrue(second.any { it.endsWith(".confirm") } && second.none { it.endsWith(".forget") }, "the second step's press: $second")
        b.tap(b.pressLike(EARLIER, ".confirm"))
        assertEquals(0, b.api.forgets, "a confirmation pressed before its hold forgets nothing")
        b.now += HOLD_MS + 1
        b.tap(b.pressLike(EARLIER, ".confirm"))
        assertEquals(1, b.api.forgets, "after its hold the confirmation forgets")
        assertNull(b.api.snapshot.earlierAccount, "the bed: the offer is gone")
        assertTrue(b.ids().none { it.startsWith(EARLIER) }, "and so are its rows: ${b.ids()}")

        b.api.raise(screen)
        b.tap(b.pressLike(EARLIER, ".cancel"))
        assertEquals(1, b.api.keeps, "cancel keeps the earlier account")
        assertTrue(b.ids().none { it.startsWith(EARLIER) }, "the offer is gone: ${b.ids()}")
        b.crashes.none()
    }

    /** Attack: a second way out or offer on a screen that draws its own, or one under an answer said in a section. */
    @Test
    fun nothingIsDrawnTwice() {
        val b = SaidBed()
        val ended = EntryScreen.LinkDeviceEnded(LinkDeviceEnd.ANOTHER_SESSION_KEPT, null)
        b.show(ended)
        b.say(SignInAnswer.ANOTHER_ACCOUNT_KEPT)
        b.api.raise(ended)
        val onEnded = b.ids()
        assertTrue(onEnded.none { it.startsWith(WAY) || it.startsWith(EARLIER) || it == KEYS }, "the ended link draws its own: $onEnded")
        assertEquals(1, onEnded.count { it.endsWith(".signOut") }, "one sign-out: $onEnded")
        assertEquals(1, onEnded.count { it.endsWith(".forget") }, "one offer: $onEnded")
        b.api.offer = null
        b.api.publish()

        val help = b.borrow(FakeScene.OPERATOR_HELP_AWAITING)
        assertIs<EntryScreen.OperatorHelp>(help, "the bed: the operator's help")
        b.show(help)
        for (r in listOf(SignInAnswer.SERVER_KEYS_NOT_KNOWN_HERE, ReplacePasswordResult.ANOTHER_ACCOUNT_KEPT, ReplacePasswordResult.OPERATOR_ACCOUNT_HELD)) {
            b.m.clearSaid()
            b.say(r)
            val l = b.ids()
            assertTrue(l.none { it.startsWith(WAY) || it == KEYS }, "$r: the operator's help draws its stop's own: $l")
        }

        b.show(b.borrow(FakeScene.SIGN_IN))
        b.m.clearSaid()
        b.m.note(b.m.placeOf(b.api.snapshot), SignInAnswer.ANOTHER_ACCOUNT_KEPT, section = SaidSection.DEVICE_LINK)
        assertNotNull(b.m.saidOn(b.api.snapshot), "the bed: said in a section")
        val inSection = b.ids()
        assertTrue(inSection.none { it == SAID || it.startsWith(WAY) }, "an answer shown in place brings nothing under the frame: $inSection")
        b.crashes.none()
    }

    /** Attack: a way out or the offer while the kit is on show, on the lock screen, or with a vault open. */
    @Test
    fun waysOutStandOnlyWhereTheOtherAppDrawsThem() {
        val stops = listOf(SignInAnswer.ANOTHER_ACCOUNT_KEPT, SignInAnswer.KEPT_COPY_DAMAGED, SignInAnswer.OPERATOR_ACCOUNT_HELD)

        val kit = SaidBed()
        kit.show(kit.borrow(FakeScene.KIT_REVEAL))
        assertIs<EntryScreen.Kit>(kit.api.snapshot.entry, "the bed: the kit is on show")
        for (r in stops) {
            kit.m.clearSaid()
            kit.say(r)
            assertTrue(kit.ids().none { it.startsWith(WAY) }, "$r: nothing while the kit is on show: ${kit.ids()}")
        }
        kit.crashes.none()

        for (scene in listOf(FakeScene.LOCKED, FakeScene.VAULTS)) {
            val b = SaidBed(scene, kept = false)
            assertTrue(b.api.snapshot.phase != AppPhase.ENTRY, "the bed: $scene is not an entry screen")
            b.api.raise(Any())
            for (r in stops) {
                b.m.clearSaid()
                b.say(r)
                val l = b.ids()
                assertTrue(l.none { it.startsWith(WAY) || it.startsWith(EARLIER) }, "$scene, $r: no way out, no offer: $l")
            }
            b.crashes.none()
        }
    }

    /** Attack: a press kept from an earlier drawing acts on what took its place. */
    @Test
    fun aTapKeptFromAnEarlierDrawingAsksNothing() {
        val b = SaidBed()
        val screen = b.borrow(FakeScene.SIGN_IN)
        b.show(screen)
        b.say(SignInAnswer.ANOTHER_ACCOUNT_KEPT)
        val dismissed = b.pressLike(WAY, ".signOut")
        b.m.clearSaid()
        b.tap(dismissed)
        assertEquals(SignOutStep.CLOSED, b.screens.actions.signOutAskShown.step, "the answer was dismissed: nothing asked")

        b.say(SignInAnswer.ANOTHER_ACCOUNT_KEPT)
        val changed = b.pressLike(WAY, ".signOut")
        b.say(SignUpStartResult.ANOTHER_ACCOUNT_KEPT)
        assertEquals(1, b.ids().count { it.startsWith(WAY) }, "the bed: the new answer's own press")
        b.tap(changed)
        assertEquals(SignOutStep.CLOSED, b.screens.actions.signOutAskShown.step, "the answer changed: nothing asked")

        val before = b.pressLike(WAY, ".signOut")
        val kept = assertNotNull(b.api.snapshot.keptSignedOut)
        b.api.keptInstead = MasterPasswordPrompt(kept.email, kept.instance, kept.keptMark + "-another")
        b.api.publish()
        b.m.onSnapshot(b.api.snapshot)
        b.tap(before)
        assertEquals(SignOutStep.CLOSED, b.screens.actions.signOutAskShown.step, "the kept account changed: nothing asked")
        b.tap(b.pressLike(WAY, ".signOut"))
        assertEquals(SignOutStep.FIRST, b.screens.actions.signOutAskShown.step, "the press drawn now asks")

        b.m.clearSaid()
        b.api.raise(screen)
        val cancelFirst = b.pressLike(EARLIER, ".cancel")
        b.api.raise(screen, confirming = true)
        b.tap(cancelFirst)
        assertEquals(0, b.api.keeps, "the offer moved to its second step: nothing asked")
        assertTrue(assertNotNull(b.api.snapshot.earlierAccount).confirming, "the second step stays")
        b.crashes.none()
    }

    /** Attack: a press usable while busy, or a sign-out question other than the one the ended link asks. */
    @Test
    fun busyTurnsEveryPressOffAndTheQuestionIsTheSame() {
        val b = SaidBed()
        val screen = b.borrow(FakeScene.SIGN_IN)
        b.show(screen)
        b.say(SignInAnswer.ANOTHER_ACCOUNT_KEPT)
        b.tap(b.pressLike(WAY, ".signOut"))
        val ask = assertIs<IphoneRow.Ask>(b.all().single { it.id.startsWith(WAY) && it.id.endsWith(".ask") }, "the question: ${b.ids()}")
        val asked = ask.body.map { it.id.substringAfterLast(".ask") to (it as? IphoneRow.Line)?.text?.shown() }
        val title = ask.question.shown()
        val yes = ask.yes.label.shown()
        b.tap(ask.no)
        assertEquals(SignOutStep.CLOSED, b.screens.actions.signOutAskShown.step, "the bed: closed")

        b.show(EntryScreen.LinkDeviceEnded(LinkDeviceEnd.ANOTHER_SESSION_KEPT, null))
        b.tap(b.press("linkEnded.wayOut.signOut"))
        val there = assertIs<IphoneRow.Ask>(b.all().single { it.id == "linkEnded.wayOut.ask" }, "the ended link's question")
        assertEquals(title, there.question.shown(), "the same title")
        assertEquals(asked, there.body.map { it.id.substringAfterLast(".ask") to (it as? IphoneRow.Line)?.text?.shown() }, "the same lines and warning")
        assertTrue(asked.any { it.first == ".warning" }, "with the warning: $asked")
        assertEquals(yes, there.yes.label.shown(), "the same yes")
        b.tap(there.no)

        b.show(screen)
        b.say(SignInAnswer.ANOTHER_ACCOUNT_KEPT)
        b.api.raise(screen)
        b.holdBusy()
        val presses = b.all().filterIsInstance<IphoneRow.Press>().filter { it.id.startsWith(WAY) || it.id.startsWith(EARLIER) }
        assertTrue(presses.size >= 3, "the bed: the way out and the offer's presses: ${b.ids()}")
        assertTrue(presses.none { it.enabled }, "busy: every press off: ${presses.map { it.id }}")
        b.crashes.none()
    }

    /** Attack: the rows under the said line push the frame's other rows out of their order. */
    @Test
    fun theFramesOtherRowsKeepTheirOrder() {
        val b = SaidBed()
        b.show(b.borrow(FakeScene.SIGN_IN))
        val own = b.ids()
        b.m.fault(null)
        b.say(SignInAnswer.ANOTHER_ACCOUNT_KEPT)
        val all = b.ids()
        val frame = all.take(all.size - own.size)
        assertEquals(own, all.drop(frame.size), "the screen's own rows follow, as they were: $all")
        assertEquals(4, frame.size, "the fault, its close, the said line, the way out: $all")
        assertEquals("frame.wentWrong", frame[0], all.toString())
        assertTrue(frame[1].startsWith("frame.wentWrong.dismiss"), all.toString())
        assertEquals(SAID, frame[2], all.toString())
        assertTrue(frame[3].startsWith(WAY), all.toString())
        assertFalse(b.api.snapshot.busy, "the bed: not busy")
        b.crashes.none()
    }
}
