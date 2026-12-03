package io.silencelen.andvari.core.iphone

import io.silencelen.andvari.core.app.AppApi
import io.silencelen.andvari.core.app.AppPhase
import io.silencelen.andvari.core.app.AppSnapshot
import io.silencelen.andvari.core.app.EntryScreen
import io.silencelen.andvari.core.app.ForgetServerCheck
import io.silencelen.andvari.core.app.InstanceApi
import io.silencelen.andvari.core.app.InstanceCardState
import io.silencelen.andvari.core.app.InstanceSnapshot
import io.silencelen.andvari.core.app.PlainResult
import io.silencelen.andvari.core.app.fake.FakeScene
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

/**
 * The engine's fake, whose checks for both questions are the ones a case sets ([heldHere] for the server on show,
 * [heldThere] for the server at the move's new address). A confirmed forgetting is done only for the check held now
 * (STALE otherwise), a plain forgetting answers [onPlain], and a check read throws while [throwing]. The snapshot is
 * [over] where set, and never moves by itself: the model gets a new picture only where a case hands it one.
 */
private class HoldAsksApi(val inner: AppApi) : AppApi by inner {
    var over: AppSnapshot? = null
    override val snapshot: AppSnapshot get() = over ?: inner.snapshot
    var heldHere: ForgetServerCheck? = null
    var heldThere: ForgetServerCheck? = null
    var throwing = false
    var onPlain: () -> PlainResult = { PlainResult.DONE }
    val confirmed = ArrayList<ForgetServerCheck>()
    val plain = ArrayList<Any>()

    override val instance: InstanceApi = object : InstanceApi by inner.instance {
        override fun forgetServerCheck(instance: InstanceSnapshot): ForgetServerCheck? {
            if (throwing) throw IllegalStateException("bed")
            return heldHere
        }

        override suspend fun forgetServerConfirmed(check: ForgetServerCheck): PlainResult {
            confirmed += check
            return if (check === heldHere) PlainResult.DONE else PlainResult.STALE
        }

        override suspend fun forgetServer(instance: InstanceSnapshot): PlainResult {
            plain += instance
            return onPlain()
        }

        override fun forgetServerAtNewAddressCheck(card: InstanceCardState.Moved): ForgetServerCheck? {
            if (throwing) throw IllegalStateException("bed")
            return heldThere
        }

        override suspend fun forgetServerAtNewAddressConfirmed(check: ForgetServerCheck): PlainResult {
            confirmed += check
            return if (check === heldThere) PlainResult.DONE else PlainResult.STALE
        }

        override suspend fun forgetServerAtNewAddress(card: InstanceCardState.Moved): PlainResult {
            plain += card
            return onPlain()
        }
    }
}

/** One of the two questions, as a case drives it: its press, its rows, its state on show and its yes. */
private abstract class HoldAsk(val b: HoldAsksBed) {
    abstract val prefix: String
    abstract var held: ForgetServerCheck?
    abstract val shown: Any?
    abstract fun yes(ask: Any): PlainResult?
    abstract fun cancel()

    /** A check whose two lines are drawn, a new object at every call. */
    abstract fun withLines(): ForgetServerCheck

    /** A check with nothing to confirm, a new object at every call. */
    abstract fun nothingHeld(): ForgetServerCheck

    fun ids(): List<String> = b.all().map { it.id }.filter { it.startsWith(prefix) }
    fun lines(): Int = ids().count { it.startsWith(prefix + "line.") }

    fun open(): Any {
        assertIs<IphoneRow.Press>(b.all().single { it.id == prefix + "forget" }).tap.press(emptyMap())
        return assertNotNull(shown, "the bed: the question is open")
    }
}

/** The iPhone's model and screens over a stopped server's changed screen, on a clock the case sets; every part told is kept. */
private class HoldAsksBed(other: Boolean) {
    val crashes = Crashes()
    val api = HoldAsksApi(fake(FakeScene.SERVER_STOPPED))
    var t = 5_000L
    val m: IphoneTrustModel
    val calls = ArrayList<IphoneScreenPart>()
    val screens: IphoneScreens
    val actions: IphoneActions get() = screens.actions
    val form: IphoneForm

    init {
        if (other) {
            // The card on show becomes a move to an address this device already pins: its own question is offered.
            val on = assertIs<EntryScreen.ServerChanged>(api.snapshot.entry, "the bed")
            val card = InstanceCardState.Moved(on.instance.label, "https://vault.pinned.example", true)
            val inst = InstanceSnapshot(on.instance.label, card, on.instance.details)
            api.over = AppSnapshot(AppPhase.ENTRY, EntryScreen.ServerChanged(assertNotNull(on.flow), inst), null, null, inst, api.snapshot.oldData, false)
        }
        m = model(api, crashes, clock = { t })
        screens = IphoneScreens(m, crashes.scope, { part -> calls.add(part) })
        form = IphoneForm(m, null, {}, {})
    }

    fun list(): IphoneRowList = IphoneServerRows.serverChanged(form, "case", { api.snapshot }, actions)
    fun all(): List<IphoneRow> = ArrayList<IphoneRow>().also { out -> IphoneForm.walk(list().rows) { out += it } }
    fun asked(): Int = api.plain.size + api.confirmed.size

    /** The screen drawn again with the same picture, as Swift draws it after a part it was told of. */
    fun drawn() = m.onSnapshot(api.snapshot)

    /** The parts told since [from]. */
    fun told(from: Int): List<IphoneScreenPart> = calls.drop(from)

    /** As Swift does for every part told since [from]: one drawing each (bounded). */
    fun drawEachTold(from: Int) {
        val n = calls.size - from
        assertTrue(n <= 20, "the bed: few parts told")
        repeat(n) { drawn() }
    }

    fun answer(start: ((PlainResult?) -> Unit) -> Unit): PlainResult? = runBlocking {
        val d = CompletableDeferred<PlainResult?>()
        start { d.complete(it) }
        withTimeout(20_000) { d.await() }
    }

    fun noPressBusy() = assertTrue(all().filterIsInstance<IphoneRow.Press>().none { it.busy }, "no press busy")
}

private fun hereAsk(b: HoldAsksBed): HoldAsk = object : HoldAsk(b) {
    override val prefix = "serverChanged.forget."
    override var held: ForgetServerCheck?
        get() = b.api.heldHere
        set(v) {
            b.api.heldHere = v
        }
    override val shown: Any? get() = b.actions.forgetServerAsked
    override fun yes(ask: Any): PlainResult? = b.answer { done -> b.actions.forgetServer(ask as IphoneTrustModel.ForgetServerAsk, done) }
    override fun cancel() = b.actions.cancelForgetServer()
    override fun withLines() = ForgetServerCheck("https://stopped.example", true, 3, false)
    override fun nothingHeld() = ForgetServerCheck("https://stopped.example", false, 0, false)
}

private fun thereAsk(b: HoldAsksBed): HoldAsk = object : HoldAsk(b) {
    override val prefix = "serverChanged.forgetOther."
    override var held: ForgetServerCheck?
        get() = b.api.heldThere
        set(v) {
            b.api.heldThere = v
        }
    override val shown: Any? get() = b.actions.forgetOtherServerAsked
    override fun yes(ask: Any): PlainResult? = b.answer { done -> b.actions.forgetOtherServer(ask as IphoneTrustModel.ForgetOtherServerAsk, done) }
    override fun cancel() = b.actions.cancelForgetOtherServer()
    override fun withLines() = ForgetServerCheck("https://vault.pinned.example", true, null, false)
    override fun nothingHeld() = ForgetServerCheck("https://vault.pinned.example", false, 0, false)
}

/**
 * Both questions before a forgetting (of the server on show, and of the server at a move's new address): the yes is
 * armed only once the lines on show have been in front of the person for the whole hold. A check the model replaces
 * at a drawing is told to the page as the question's own part, and a yes that comes for a state no longer on show
 * starts the hold of the state on show anew.
 */
class IphoneForgetAsksHoldTest {
    private val hold = IphoneTrustModel.SIGN_OUT_SECOND_YES_HOLD_MS

    private fun both(case: (String, HoldAsk) -> Unit) {
        case("this server", hereAsk(HoldAsksBed(other = false)))
        case("other server", thereAsk(HoldAsksBed(other = true)))
    }

    /** Attack: a replaced check whose hold runs while the old lines stay drawn, so that a yes at once confirms it. */
    private fun aReplacedCheckGetsItsWholeHoldBeforeItsYes(what: String, q: HoldAsk) {
        val b = q.b
        q.held = q.nothingHeld()
        val first = q.open()
        b.t += hold / 2
        val now = q.withLines()
        q.held = now
        b.drawn()
        val second = assertNotNull(q.shown, "$what: the question stays open")
        assertFalse(second === first, "$what: the bed: the drawing replaced the state")
        b.t += hold
        assertNull(q.yes(first), "$what: a yes on the old state asks nothing")
        assertEquals(0, b.asked(), "$what: nothing asked of the engine")
        assertNull(q.yes(second), "$what: a second yes at once asks nothing")
        assertEquals(0, b.asked(), "$what: still nothing asked")
        b.t += hold
        assertEquals(PlainResult.DONE, q.yes(second), "$what: after the whole hold the yes is answered")
        assertEquals(1, b.asked(), "$what: one engine call")
        assertSame(now, b.api.confirmed.single(), "$what: the new check confirmed")
        b.crashes.none()
    }

    @Test
    fun theOtherServersReplacedCheckGetsItsWholeHold() = aReplacedCheckGetsItsWholeHoldBeforeItsYes("other server", thereAsk(HoldAsksBed(other = true)))

    @Test
    fun thisServersReplacedCheckGetsItsWholeHold() = aReplacedCheckGetsItsWholeHoldBeforeItsYes("this server", hereAsk(HoldAsksBed(other = false)))

    /** Attack: a replacement the page is not told of, told twice, or a drawing with the same check that tells it again. */
    @Test
    fun aReplacementIsToldOnceAsTheQuestionsOwnPart() {
        val parts = ArrayList<IphoneScreenPart>()
        both { what, q ->
            val b = q.b
            q.held = q.nothingHeld()
            q.open()
            b.drawn()
            q.held = q.withLines()
            val before = b.calls.size
            b.drawn()
            val told = b.told(before)
            assertEquals(1, told.size, "$what: one part told for the replacement: $told")
            val part = told.single()
            assertNotEquals(IphoneScreenPart.SNAPSHOT, part, "$what: not the snapshot's part")
            assertNotEquals(IphoneScreenPart.FORM, part, "$what: not the form's part")
            repeat(10) { b.drawn() }
            assertEquals(before + 1, b.calls.size, "$what: drawings with the same check tell nothing more")
            parts += part
            b.crashes.none()
        }
        assertNotEquals(parts[0], parts[1], "each question has its own part")
    }

    /** Attack: an opening or a closing the page is not told of, or a drawing after it that restarts the hold or closes the question. */
    @Test
    fun openingAndClosingAreToldAndStartNoSecondHold() {
        both { what, q ->
            val b = q.b
            q.held = q.withLines()
            var before = b.calls.size
            val ask = q.open()
            val atOpen = b.told(before)
            assertTrue(atOpen.isNotEmpty(), "$what: the opening is told")
            b.drawEachTold(before)
            assertSame(ask, q.shown, "$what: the drawings keep the state on show")
            b.t += hold - 1
            assertNull(q.yes(ask), "$what: before the hold: nothing")
            assertEquals(0, b.asked(), "$what: nothing asked before the hold")
            b.t += 1
            assertEquals(PlainResult.DONE, q.yes(ask), "$what: the hold counted from the opening")
            assertEquals(1, b.asked(), "$what: one engine call")

            q.open()
            before = b.calls.size
            q.cancel()
            val atClose = b.told(before)
            assertTrue(atClose.isNotEmpty(), "$what: the closing is told")
            b.drawEachTold(before)
            assertNull(q.shown, "$what: the drawings keep it closed")
            assertEquals(1, b.asked(), "$what: nothing more asked")

            q.open()
            b.drawn()
            q.held = q.withLines()
            before = b.calls.size
            b.drawn()
            val part = b.told(before).single()
            assertTrue(part in atOpen, "$what: the opening tells the question's part")
            assertTrue(part in atClose, "$what: the closing tells the question's part")
            b.crashes.none()
        }
    }

    /** Attack: a refusal that leaves the question on an empty state, keeps every yes stale, or lets a yes through at once. */
    @Test
    fun thePlainRoadShowsTheLinesWithANewHoldAndThenForgets() {
        for (refusal in listOf(PlainResult.UNSENT_NOT_CONFIRMED, PlainResult.STALE)) {
            both { what, q ->
                val b = q.b
                val label = "$what, $refusal"
                q.held = null
                val ask = q.open()
                assertEquals(0, q.lines(), "$label: the bed: no line at first")
                b.t += hold
                val needing = q.withLines()
                b.api.onPlain = {
                    q.held = needing
                    refusal
                }
                assertEquals(refusal, q.yes(ask), "$label: the plain road answered")
                assertEquals(1, b.api.plain.size, "$label: the plain road once")
                assertTrue(b.api.confirmed.isEmpty(), "$label: nothing confirmed")
                val again = assertNotNull(q.shown, "$label: the question stays open")
                assertFalse(again === ask, "$label: as a new state")
                assertEquals(2, q.lines(), "$label: both lines drawn")
                assertNull(q.yes(again), "$label: a yes at once asks nothing")
                assertEquals(1, b.asked(), "$label: still one engine call")
                b.t += hold
                assertEquals(PlainResult.DONE, q.yes(again), "$label: after the whole hold the yes forgets")
                assertSame(needing, b.api.confirmed.single(), "$label: the check on show confirmed")
                assertNull(q.shown, "$label: the question closed")
                b.crashes.none()
            }
        }
    }

    /** Attack: a failed read that deletes, keeps a question on a state nobody read, or leaves a press busy. */
    @Test
    fun aCheckReadThatThrowsDeletesNothingAndLeavesTheListFree() {
        both { what, q ->
            val b = q.b
            q.held = q.withLines()
            // At the opening.
            b.api.throwing = true
            assertIs<IphoneRow.Press>(b.all().single { it.id == q.prefix + "forget" }).tap.press(emptyMap())
            assertNull(q.shown, "$what: a failed read at the opening opens nothing")
            b.noPressBusy()
            b.api.throwing = false
            // At a later drawing.
            val ask = q.open()
            b.t += hold
            b.api.throwing = true
            b.drawn()
            assertNull(q.shown, "$what: a failed read at a drawing closes the question")
            assertNull(q.yes(ask), "$what: its kept yes asks nothing")
            b.noPressBusy()
            // At the yes.
            b.api.throwing = false
            val third = q.open()
            b.t += hold
            b.api.throwing = true
            assertNull(q.yes(third), "$what: a failed read at the yes asks nothing")
            assertNull(q.shown, "$what: and closes the question")
            b.noPressBusy()
            b.api.throwing = false
            assertEquals(0, b.asked(), "$what: nothing deleted")
            assertNotNull(q.open(), "$what: the question opens again")
            b.crashes.none()
        }
    }

    /** Attack: the ordinary road broken by the change: lines not drawn, a yes before the hold, or more than one call. */
    @Test
    fun theOrdinaryRoadStillHolds() {
        both { what, q ->
            val b = q.b
            val check = q.withLines()
            q.held = check
            val ask = q.open()
            b.drawn()
            assertEquals(2, q.lines(), "$what: both lines drawn")
            assertTrue(q.prefix + "yes" in q.ids(), "$what: the yes drawn")
            b.t += hold - 1
            assertNull(q.yes(ask), "$what: before the hold: nothing")
            b.t += 1
            assertEquals(PlainResult.DONE, q.yes(ask), "$what: after the whole hold: answered")
            assertNull(q.yes(ask), "$what: a second yes asks nothing")
            assertEquals(1, b.asked(), "$what: one engine call")
            assertSame(check, b.api.confirmed.single(), "$what: that check")
            b.crashes.none()
        }
    }
}
