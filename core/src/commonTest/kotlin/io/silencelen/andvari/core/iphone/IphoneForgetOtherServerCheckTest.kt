package io.silencelen.andvari.core.iphone

import io.silencelen.andvari.core.app.AppApi
import io.silencelen.andvari.core.app.AppPhase
import io.silencelen.andvari.core.app.AppSnapshot
import io.silencelen.andvari.core.app.EntryApi
import io.silencelen.andvari.core.app.EntryScreen
import io.silencelen.andvari.core.app.ForgetServerCheck
import io.silencelen.andvari.core.app.InstanceApi
import io.silencelen.andvari.core.app.InstanceCardState
import io.silencelen.andvari.core.app.MoveResult
import io.silencelen.andvari.core.app.PlainResult
import io.silencelen.andvari.core.app.engine.EngineInstance
import io.silencelen.andvari.core.app.engine.EngineVault
import io.silencelen.andvari.core.app.engine.RestoredStopRig
import io.silencelen.andvari.core.app.engine.RestoredStopRig.Env
import io.silencelen.andvari.core.app.engine.RestoredStopRig.JUMP
import io.silencelen.andvari.core.app.engine.RestoredStopRig.account
import io.silencelen.andvari.core.app.engine.RestoredStopRig.cacheName
import io.silencelen.andvari.core.app.engine.RestoredStopRig.copyAtRest
import io.silencelen.andvari.core.app.fake.FakeScene
import io.silencelen.andvari.core.client.items.ItemStore
import io.silencelen.andvari.core.client.onboard.FakeInstance
import io.silencelen.andvari.core.client.pin.PinStore
import io.silencelen.andvari.core.crypto.createCryptoProvider
import io.silencelen.andvari.core.model.Mutation
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

/**
 * The real engine, signed in with its vault open, shown to the iPhone's model as the screen of a changed server whose card
 * is the engine's own moved card. The screen object stays the same while the engine's card on show is the same object. The
 * model gets a new picture only where a case hands it one ([snapshots] never moves by itself), as the phone does; Back is
 * the model's own act that leaves the screen ([away] is on show then, until a case brings the screen back).
 */
private class EngineOnScreen(val inner: AppApi) : AppApi by inner {
    private val flow = assertNotNull(assertIs<EntryScreen.ServerChanged>(fake(FakeScene.SERVER_CHANGED).snapshot.entry).flow, "the bed: a journey")
    private val awayScreen = fake(FakeScene.FIRST_RUN).snapshot

    /** The snapshot on show instead of the screen, while set. */
    var away: AppSnapshot? = null
    private var shownCard: InstanceCardState? = null
    private var made: AppSnapshot? = null

    /** Every forgetting of the server at a new address asked of the engine, plain and confirmed. */
    val plain = ArrayList<InstanceCardState.Moved>()
    val confirmed = ArrayList<ForgetServerCheck>()

    /** Called as the confirmed forgetting is asked, before the engine answers it. */
    var onConfirmed: () -> Unit = {}

    override val snapshot: AppSnapshot
        get() {
            away?.let { return it }
            val instance = assertNotNull(inner.snapshot.instance, "the bed: a server on show")
            val kept = made
            if (kept != null && instance.card === shownCard) return kept
            shownCard = instance.card
            return AppSnapshot(AppPhase.ENTRY, EntryScreen.ServerChanged(flow, instance), null, null, instance, null, false).also { made = it }
        }

    private val still = MutableStateFlow(snapshot)
    override val snapshots: StateFlow<AppSnapshot> get() = still

    override val entry: EntryApi = object : EntryApi by inner.entry {
        override fun back(): Boolean {
            away = awayScreen
            return true
        }
    }

    override val instance: InstanceApi = object : InstanceApi by inner.instance {
        override suspend fun forgetServerAtNewAddress(card: InstanceCardState.Moved): PlainResult {
            plain += card
            return inner.instance.forgetServerAtNewAddress(card)
        }

        override suspend fun forgetServerAtNewAddressConfirmed(check: ForgetServerCheck): PlainResult {
            confirmed += check
            onConfirmed()
            return inner.instance.forgetServerAtNewAddressConfirmed(check)
        }
    }
}

/**
 * A session with its copy at rest; this device pins a server at [moved]; the session's server signs a move there and the
 * follow was refused, so the card offers to forget the server at the new address. [held]: a copy is held there, with one
 * change the server never received where [waiting], stopped by a mark where [stopped].
 */
private class OtherBed(held: Boolean, waiting: Boolean = held, stopped: Boolean = false) {
    val crypto = createCryptoProvider()
    val moved = "https://moved.example"
    val there = "0d0d0d0d-0000-4000-8000-000000000004"
    val there2 = "0d0d0d0d-0000-4000-8000-000000000005"
    val e: Env = runBlocking { RestoredStopRig.env(crypto).also { it.copyAtRest() } }
    val store = PinStore(e.state)
    val ownOrigin: String
    val ownName: String = e.cacheName()

    init {
        store.put(assertNotNull(store.get(e.server.origin)).copy(origin = moved, instanceId = "dddddddd-dddd-4ddd-8ddd-dddddddddddd"))
        ownOrigin = e.account().first
        if (held) holdThere(there, waiting, stopped)
        nextCard(e.server.instance, moved)
        runBlocking {
            (e.app.instance as EngineInstance).refresh()
            val first = assertIs<InstanceCardState.Moved>(e.app.snapshot.instance!!.card)
            assertEquals(MoveResult.ALREADY_PINNED_THERE, e.app.instance.followMove(first), "the bed: the follow refused")
        }
        assertTrue(card().alreadyPinnedThere, "the bed: the card offers to forget the server there")
    }

    val crashes = Crashes()
    var t = 5_000L
    val api = EngineOnScreen(e.app)
    val m = model(api, crashes, clock = { t })
    val screens = IphoneScreens(m, crashes.scope, {})
    val actions: IphoneActions get() = screens.actions
    val form = IphoneForm(m, null, {}, {})

    fun nameOf(user: String): String = EngineVault.cacheName(e.app, moved, user)

    /** The operator signs the next card of [s]'s chain, at [origin]. */
    private fun nextCard(s: FakeInstance, origin: String) {
        s.cards += io.silencelen.andvari.core.trust.InstanceCard.sign(
            crypto, s.operatorSign,
            io.silencelen.andvari.core.trust.CardFields(
                s.instanceId, s.cards.size.toLong(), io.silencelen.andvari.core.trust.SignedFrame.hash(crypto, s.cards.last()), origin, "Home", s.kind,
                "99999999-9999-4999-8999-999999999999", io.silencelen.andvari.core.crypto.Bytes.toB64(s.operatorSign.publicKey), s.recoveryFp,
                s.now - 10_000 + s.cards.size * 1_000L,
            ),
        )
    }

    /** Another account's copy at rest at the new address, as [user]: [waiting] with one change the server never received, [stopped] by a mark. */
    fun holdThere(user: String, waiting: Boolean, stopped: Boolean) {
        val cache = e.files.open(nameOf(user), user)
        if (waiting) cache.enqueue(Mutation("m-$user", "delete", "aaaaaaaa-aaaa-4aaa-8aaa-aaaaaaaaaaaa", "vault-there", 3))
        if (stopped) ItemStore(cache).setRestoredStop(0, JUMP)
        cache.close()
        e.app.noteHeld(moved, user)
    }

    /** The engine's moved card on show. */
    fun card(): InstanceCardState.Moved = assertIs(e.app.snapshot.instance?.card, "the bed: a moved card on show")

    /** The engine's own check for the card on show, read past the model. */
    fun engineCheck(): ForgetServerCheck = assertNotNull(e.app.instance.forgetServerAtNewAddressCheck(card()), "the bed: the engine's check")

    fun list(): IphoneRowList = IphoneServerRows.serverChanged(form, "case", { api.snapshot }, actions)

    fun all(list: IphoneRowList = list()): List<IphoneRow> = ArrayList<IphoneRow>().also { out -> IphoneForm.walk(list.rows) { out += it } }

    fun ids(list: IphoneRowList = list()): List<String> = all(list).map { it.id }.filter { it.startsWith(Q) }

    inline fun <reified T : IphoneRow> row(id: String, list: IphoneRowList = list()): T = assertIs<T>(all(list).single { it.id == id }, id)

    fun press(id: String) = row<IphoneRow.Press>(id).tap.press(emptyMap())

    fun asked(): Int = api.plain.size + api.confirmed.size

    fun open(): IphoneTrustModel.ForgetOtherServerAsk {
        press(OPEN)
        return assertNotNull(actions.forgetOtherServerAsked, "the bed: the question is open")
    }

    /** The yes for [ask], with the answer handed back; null where nothing was asked. Bounded by a time limit. */
    fun answer(ask: IphoneTrustModel.ForgetOtherServerAsk): PlainResult? = runBlocking {
        val d = CompletableDeferred<PlainResult?>()
        actions.forgetOtherServer(ask) { d.complete(it) }
        withTimeout(20_000) { d.await() }
    }

    /** The question's lines as drawn, in order: (id, text shown, look). */
    fun lines(list: IphoneRowList = list()): List<IphoneRow.Line> = all(list).filterIsInstance<IphoneRow.Line>().filter { it.id.startsWith(LINE) }

    /** The rows hold exactly [check]'s lines, in the engine's order, in the error look, between the address and the yes. */
    fun drawsLinesOf(check: ForgetServerCheck, what: String) {
        val l = list()
        val want = listOfNotNull(check.restoredLine, check.countLine)
        val lineIds = want.indices.map { LINE + (it + 1) }
        assertEquals(listOf(TITLE, ORIGIN) + lineIds + listOf(YES, CANCEL), ids(l), "$what: the open question's rows")
        val drawn = lines(l)
        assertEquals(want.size, drawn.size, "$what: one row per line of the check")
        want.forEachIndexed { i, line ->
            assertEquals(IphoneText.of(line).shown(), drawn[i].text.shown(), "$what: line ${i + 1} as the check gives it")
            assertEquals(IphoneLineLook.ERROR, drawn[i].look, "$what: line ${i + 1} in the error look")
        }
    }

    fun keptThere(user: String = there) {
        assertFalse(nameOf(user) in e.files.deleted, "the copy there is not deleted")
        assertTrue((moved to user) in e.app.heldCopies(), "and stays held")
        assertNotNull(store.get(moved), "the server there stays pinned")
    }

    fun goneThere(user: String = there) {
        assertTrue(nameOf(user) in e.files.deleted, "the copy there is deleted")
        assertFalse((moved to user) in e.app.heldCopies())
        assertNull(store.get(moved), "the server there is forgotten")
    }

    fun oldServerUntouched() {
        assertNotNull(store.get(ownOrigin), "the old server stays pinned")
        assertEquals(ownOrigin, e.app.keeper.session?.origin, "the session stays at the old server")
        assertFalse(ownName in e.files.deleted, "the old server's copy is not deleted")
    }

    companion object {
        const val Q = "serverChanged.forgetOther."
        const val OPEN = "serverChanged.forgetOther.forget"
        const val TITLE = "serverChanged.forgetOther.title"
        const val ORIGIN = "serverChanged.forgetOther.origin"
        const val LINE = "serverChanged.forgetOther.line."
        const val YES = "serverChanged.forgetOther.yes"
        const val CANCEL = "serverChanged.forgetOther.cancel"
        const val HOLD = IphoneTrustModel.SIGN_OUT_SECOND_YES_HOLD_MS
    }
}

/**
 * The question before forgetting the server at a move's new address, on the real engine: it shows the engine's check of
 * what would go there and confirms only that very check; a check that changed, a screen that left, a card renewed or two
 * yeses at once never delete a copy the person was not told about.
 */
class IphoneForgetOtherServerCheckTest {
    /** Attack: the count left out, the plain road taken where a copy waits there, or the yes deleting nothing. */
    @Test
    fun aWaitingOrStoppedCopyThereIsShownAndTheYesConfirmsThatCheck() {
        for ((waiting, stopped) in listOf(true to false, false to true)) {
            val what = "waiting $waiting, stopped $stopped"
            val b = OtherBed(held = true, waiting = waiting, stopped = stopped)
            val check = b.engineCheck()
            assertTrue(check.needsConfirmation, "$what: the bed: the check asks")
            val ask = b.open()
            b.drawsLinesOf(check, what)
            assertTrue(b.ids().none { it.endsWith(".backup") || it.endsWith(".notDrawn") }, "$what: no backup press, no line in place of the yes: ${b.ids()}")
            assertEquals(0, b.asked(), "$what: opening forgets nothing")
            b.keptThere()
            b.t += OtherBed.HOLD
            assertEquals(PlainResult.DONE, b.answer(ask), "$what: the yes")
            assertSame(check, b.api.confirmed.single(), "$what: the very check on show confirmed")
            assertTrue(b.api.plain.isEmpty(), "$what: not the plain road")
            b.goneThere()
            b.oldServerUntouched()
            assertNull(b.actions.forgetOtherServerAsked, "$what: the question closed")
            b.crashes.none()
        }
    }

    /** Attack: a line drawn where nothing goes, or the yes no longer forgetting. */
    @Test
    fun nothingHeldThereDrawsNoLineAndTheYesForgets() {
        val b = OtherBed(held = false)
        assertFalse(b.engineCheck().needsConfirmation, "the bed: nothing to confirm")
        val ask = b.open()
        assertEquals(listOf(OtherBed.TITLE, OtherBed.ORIGIN, OtherBed.YES, OtherBed.CANCEL), b.ids(), "no line of a check")
        b.t += OtherBed.HOLD
        assertEquals(PlainResult.DONE, b.answer(ask), "the yes")
        assertEquals(1, b.asked(), "asked once")
        assertNull(b.store.get(b.moved), "the server there is forgotten")
        b.oldServerUntouched()
        assertNull(b.actions.forgetOtherServerAsked, "the question closed")
        b.crashes.none()
    }

    /** Attack: a count made up where it cannot be told, or the line for that case left out. */
    @Test
    fun aCountThatCannotBeToldDrawsTheChecksLineForIt() {
        val b = OtherBed(held = true, waiting = false)
        val check = b.engineCheck()
        assertNull(check.unsentChanges, "the bed: the count cannot be told")
        val line = assertNotNull(check.countLine, "the bed: the check gives a line for it")
        b.open()
        b.drawsLinesOf(check, "a count not told")
        assertEquals(IphoneText.of(line).shown(), b.lines().last().text.shown(), "the check's own line for it")
        b.crashes.none()
    }

    /** Attack: a yes acting on lines from before a further copy arrived, before or while the engine is asked. */
    @Test
    fun aFurtherCopyArrivingNeedsAYesForTheNewLines() {
        // It arrives before the yes: the yes shows the new check and asks nothing.
        val a = OtherBed(held = false)
        val first = a.open()
        val keptFirst = a.row<IphoneRow.Press>(OtherBed.YES)
        a.t += OtherBed.HOLD
        a.holdThere(a.there, waiting = true, stopped = false)
        val now = a.engineCheck()
        assertTrue(now.needsConfirmation, "the bed: the check now asks")
        assertNull(a.answer(first), "the yes over the old lines asks nothing")
        assertEquals(0, a.asked(), "nothing asked of the engine")
        a.keptThere()
        val second = assertNotNull(a.actions.forgetOtherServerAsked, "the question stays open")
        a.drawsLinesOf(now, "the new check")
        keptFirst.tap.press(emptyMap())
        assertNull(a.answer(second), "a yes at once asks nothing: the new lines get their own hold")
        assertEquals(0, a.asked(), "still nothing asked")
        a.t += OtherBed.HOLD
        assertEquals(PlainResult.DONE, a.answer(second), "a yes for the new lines")
        assertSame(now, a.api.confirmed.single(), "that check confirmed")
        a.goneThere()
        a.oldServerUntouched()
        a.crashes.none()

        // It arrives as the engine is asked: the engine refuses, nothing is deleted, and the question shows the new lines.
        val b = OtherBed(held = true)
        val ask = b.open()
        val before = b.engineCheck()
        b.t += OtherBed.HOLD
        var arrivals = 0
        b.api.onConfirmed = {
            if (arrivals++ == 0) b.holdThere(b.there2, waiting = false, stopped = true)
        }
        val answer = b.answer(ask)
        assertTrue(answer == PlainResult.STALE || answer == PlainResult.UNSENT_NOT_CONFIRMED, "the bed: the engine refused: $answer")
        assertSame(before, b.api.confirmed.single(), "the bed: the check that was on show")
        b.keptThere(b.there)
        b.keptThere(b.there2)
        val after = b.engineCheck()
        assertFalse(after === before, "the bed: a new check")
        val reopened = assertNotNull(b.actions.forgetOtherServerAsked, "the question stays open")
        assertFalse(reopened === ask, "as a new state")
        b.drawsLinesOf(after, "after the refusal")
        assertNull(b.answer(reopened), "a yes at once asks nothing")
        assertEquals(1, b.api.confirmed.size, "nothing asked again")
        b.t += OtherBed.HOLD
        assertEquals(PlainResult.DONE, b.answer(reopened), "a yes for the new lines")
        assertSame(after, b.api.confirmed.last(), "the new check confirmed")
        b.goneThere(b.there)
        b.goneThere(b.there2)
        b.oldServerUntouched()
        b.crashes.none()
    }

    /** Attack: a question left standing after the model's own Back, so that a kept yes acts once the screen is back with no new picture. */
    @Test
    fun aKeptYesAfterThePageWasLeftAndCameBackActsNot() {
        val b = OtherBed(held = true)
        val screen = b.api.snapshot.entry
        val ask = b.open()
        b.t += OtherBed.HOLD
        val kept = b.row<IphoneRow.Press>(OtherBed.YES)
        b.actions.back()
        assertFalse(b.api.snapshot.entry is EntryScreen.ServerChanged, "the bed: another page in front")
        assertNull(b.actions.forgetOtherServerAsked, "the model's own act closed the question")
        b.api.away = null
        assertSame(screen, b.api.snapshot.entry, "the bed: the same screen back, no new picture handed")
        kept.tap.press(emptyMap())
        assertNull(b.answer(ask), "the kept yes asks nothing")
        assertEquals(0, b.asked(), "nothing asked of the engine")
        assertNull(b.actions.forgetOtherServerAsked, "not back open")
        b.keptThere()
        b.crashes.none()
    }

    /** Attack: a second yes while the first is being answered reaching the engine again. */
    @Test
    fun twoYesesAtOnceAskTheEngineOnce() {
        val b = OtherBed(held = true)
        val ask = b.open()
        b.t += OtherBed.HOLD
        val kept = b.row<IphoneRow.Press>(OtherBed.YES)
        var again = 0
        b.api.onConfirmed = {
            if (again++ == 0) {
                kept.tap.press(emptyMap())
                b.actions.forgetOtherServer(ask) {}
            }
        }
        kept.tap.press(emptyMap())
        kept.tap.press(emptyMap())
        assertNull(b.answer(ask), "a yes after the answer asks nothing")
        assertEquals(1, b.asked(), "the engine asked once")
        b.goneThere()
        b.crashes.none()
    }

    /** Attack: a kept yes acting for a card the engine renewed or a move followed since; the engine alone would take the old check. */
    @Test
    fun aCardNoLongerOnShowTakesNoYesAndClosesTheQuestion() {
        // The engine renews the card.
        val a = OtherBed(held = true)
        val old = a.card()
        val check = a.engineCheck()
        val ask = a.open()
        a.t += OtherBed.HOLD
        val kept = a.row<IphoneRow.Press>(OtherBed.YES)
        runBlocking { (a.e.app.instance as EngineInstance).refresh() }
        val renewed = a.card()
        assertFalse(renewed === old, "the bed: the card on show is another object")
        assertSame(check, a.e.app.instance.forgetServerAtNewAddressCheck(renewed), "the bed: the engine gives the same check for the renewed card")
        kept.tap.press(emptyMap())
        assertNull(a.answer(ask), "the kept yes asks nothing")
        assertEquals(0, a.asked(), "nothing asked of the engine")
        assertNull(a.actions.forgetOtherServerAsked, "the question closed")
        a.keptThere()
        a.crashes.none()

        // The move is followed past the model.
        val b = OtherBed(held = false)
        val bAsk = b.open()
        b.t += OtherBed.HOLD
        val bKept = b.row<IphoneRow.Press>(OtherBed.YES)
        runBlocking {
            assertEquals(PlainResult.DONE, b.e.app.instance.forgetServerAtNewAddress(b.card()), "the bed: the server there forgotten")
            val card = assertIs<InstanceCardState.Moved>(b.e.app.snapshot.instance?.card, "the bed: the move still on show")
            assertEquals(MoveResult.DONE, b.e.app.instance.followMove(card), "the bed: the move followed")
        }
        bKept.tap.press(emptyMap())
        assertNull(b.answer(bAsk), "the kept yes asks nothing")
        assertEquals(0, b.asked(), "nothing asked of the engine")
        assertNull(b.actions.forgetOtherServerAsked, "the question closed")
        b.crashes.none()
    }
}
