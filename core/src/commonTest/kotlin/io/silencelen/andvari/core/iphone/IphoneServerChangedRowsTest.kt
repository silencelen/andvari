package io.silencelen.andvari.core.iphone

import io.silencelen.andvari.core.app.AppApi
import io.silencelen.andvari.core.app.AppPhase
import io.silencelen.andvari.core.app.AppSnapshot
import io.silencelen.andvari.core.app.CopyKey
import io.silencelen.andvari.core.app.EntryScreen
import io.silencelen.andvari.core.app.InstanceApi
import io.silencelen.andvari.core.app.InstanceCardState
import io.silencelen.andvari.core.app.InstanceSnapshot
import io.silencelen.andvari.core.app.MoveResult
import io.silencelen.andvari.core.app.PlainResult
import io.silencelen.andvari.core.app.TrustGatePrompt
import io.silencelen.andvari.core.app.fake.FakeScene
import kotlinx.coroutines.CompletableDeferred
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

/**
 * The engine's fake, keeping each card a move, an accepted change of kind or a "not now" is asked for, answering
 * [answer] and [acceptAnswer] where they are set, and holding an accept until [hold] completes where it is set.
 */
private class MoveRecorder(val inner: FaultyEngine) : AppApi by inner {
    val asked = ArrayList<InstanceCardState.Moved>()
    val finishes = ArrayList<io.silencelen.andvari.core.app.UnfinishedMove>()
    var answer: MoveResult? = null
    val accepted = ArrayList<InstanceCardState.KindChanged>()
    val notNow = ArrayList<InstanceCardState.KindChanged>()
    var acceptAnswer: PlainResult? = null
    var hold: CompletableDeferred<PlainResult>? = null

    override val instance: InstanceApi = object : InstanceApi by inner.instance {
        override suspend fun followMove(card: InstanceCardState.Moved): MoveResult {
            asked += card
            return answer ?: inner.instance.followMove(card)
        }

        override suspend fun finishMove(move: io.silencelen.andvari.core.app.UnfinishedMove): MoveResult {
            finishes += move
            return inner.instance.finishMove(move)
        }

        override suspend fun acceptKindChange(card: InstanceCardState.KindChanged): PlainResult {
            accepted += card
            hold?.let { return it.await() }
            return acceptAnswer ?: inner.instance.acceptKindChange(card)
        }

        override fun kindChangeNotNow(card: InstanceCardState.KindChanged) {
            notNow += card
            inner.instance.kindChangeNotNow(card)
        }
    }
}

/** The iPhone's model and screens over a server that says it moved, and a snapshot the case can set by hand. */
private class ServerChangedBed(scene: FakeScene = FakeScene.SERVER_CHANGED) {
    val crashes = Crashes()
    val faulty = FaultyEngine(fake(scene))
    val api = MoveRecorder(faulty)
    val m = model(api, crashes)
    val screens = IphoneScreens(m, crashes.scope, {})

    /** The snapshot a hand-built list reads; null reads the engine's. */
    var set: AppSnapshot? = null
    val now: () -> AppSnapshot = { set ?: api.snapshot }

    /** A form whose taps hold whatever the screen's key is now, so that a hand-built list can be tapped. */
    val form = IphoneForm(m, null, {}, {})

    fun seen() = m.onSnapshot(api.snapshot)

    fun shown(): EntryScreen.ServerChanged = assertIs(api.snapshot.entry, "the bed: the screen of a changed server is on show")

    fun all(list: IphoneRowList): List<IphoneRow> = ArrayList<IphoneRow>().also { out -> IphoneForm.walk(list.rows) { out += it } }

    fun ids(list: IphoneRowList): List<String> = all(list).map { it.id }.filter { !it.startsWith("frame.") }

    inline fun <reified T : IphoneRow> row(id: String, list: IphoneRowList): T = assertIs<T>(all(list).single { it.id == id }, id)

    /** The screen on show with its card replaced by [card], set as the snapshot the hand-built list reads. */
    fun withCard(card: InstanceCardState, busy: Boolean = false): EntryScreen.ServerChanged {
        val s = api.snapshot
        val on = shown()
        val inst = InstanceSnapshot(on.instance.label, card, on.instance.details)
        val screen = EntryScreen.ServerChanged(assertNotNull(on.flow, "the bed: a journey"), inst)
        set = AppSnapshot(AppPhase.ENTRY, screen, null, null, inst, s.oldData, busy)
        return screen
    }

    fun list(): IphoneRowList = IphoneServerRows.serverChanged(form, "case", now, screens.actions)

    fun moved(pinned: Boolean = false): InstanceCardState.Moved {
        val on = shown().instance.label
        return InstanceCardState.Moved(on, "https://vault.elsewhere.example", pinned)
    }

    fun kindChanged(putOff: Boolean = false, gate: TrustGatePrompt = prompt()): InstanceCardState.KindChanged = InstanceCardState.KindChanged(gate, putOff)

    fun prompt(): TrustGatePrompt {
        val g = fake(FakeScene.CARD_KIND_CHANGED).snapshot.instance?.card
        return assertIs<InstanceCardState.KindChanged>(g, "the bed: a card of a changed kind").gate
    }

    /** Another gate of a change of kind: another address and key, with both cautions. */
    fun otherPrompt(): TrustGatePrompt {
        val p = prompt()
        return TrustGatePrompt(p.wording, "http://127.0.0.1:8443", p.name, "0123456789abcdef0123456789abcdef", p.switching, true, true, false, false, p.claimedKind)
    }

    /** The Trust Gate screen's own list for [gate], on a form of its own. */
    fun trustGateList(gate: TrustGatePrompt): IphoneRowList {
        val s = api.snapshot
        val screen = EntryScreen.TrustGate(assertNotNull(shown().flow, "the bed: a journey"), gate)
        val snap = AppSnapshot(AppPhase.ENTRY, screen, null, null, s.instance, s.oldData, false)
        return IphoneEntryRows.trustGate(IphoneForm(m, null, {}, {}), "gate", { snap }, screens.actions)
    }

    /** The one press whose id starts with [prefix], or null. */
    fun pressOf(prefix: String, list: IphoneRowList): IphoneRow.Press? =
        all(list).filterIsInstance<IphoneRow.Press>().filter { it.id.startsWith(prefix) }.let { assertTrue(it.size <= 1, "$prefix: once at most"); it.singleOrNull() }

    /** What a row shows, by kind, look and text, for comparing two lists' bodies. */
    fun shownOf(row: IphoneRow): String = when (row) {
        is IphoneRow.Title -> "title|" + row.small + "|" + row.text.shown()
        is IphoneRow.Line -> "line|" + row.look.name + "|" + row.text.shown()
        else -> "row|" + row::class.simpleName
    }

    companion object {
        const val PREFIX = "serverChanged."
        const val INSTANCE = "serverChanged.instance"
        const val ORIGIN = "serverChanged.origin"
        const val SELF_NAMED = "serverChanged.selfNamed"
        const val INSTANCE_GAP = "serverChanged.instanceGap"
        const val LINE = "serverChanged.card.line"
        const val FOLLOW = "serverChanged.follow"
        const val PUT_OFF = "serverChanged.putOff"
        const val ANSWER_NOW = "serverChanged.answerNow"
        const val GATE = "serverChanged.gate"
        const val NOT_NOW = "serverChanged.notNow."
        const val ACCEPT = "serverChanged.accept."
        const val GAP = "serverChanged.gap"
        const val BACK = "serverChanged.back"
    }
}

/**
 * The screen of a server whose card changed, drawn as rows for the cards that ask for no second step: the server's name,
 * a gap, the card's own rows, the way back; the move followed once with the card on show at the tap, and every other
 * card left to the not-drawn line.
 */
class IphoneServerChangedRowsTest {
    private fun nameIds(b: ServerChangedBed): List<String> {
        val label = b.shown().instance.label
        val ids = ArrayList<String>()
        if (label.name.isNotEmpty()) ids += ServerChangedBed.INSTANCE
        ids += ServerChangedBed.ORIGIN
        if (label.selfNamed) ids += ServerChangedBed.SELF_NAMED
        return ids
    }

    /** Attack: a card row missing, one too many, an id twice, or a line by another key or text. */
    @Test
    fun eachDrawnCardHasExactlyItsRows() {
        val cards: List<Pair<String, (ServerChangedBed) -> InstanceCardState>> = listOf(
            "ok" to { _ -> InstanceCardState.Ok() },
            "withheld" to { _ -> InstanceCardState.Withheld() },
            "not verified" to { _ -> InstanceCardState.NotVerified() },
            "update moved" to { _ -> InstanceCardState.UpdateAndvari(CopyKey.CARD_MOVED_UPDATE) },
            "update changed" to { _ -> InstanceCardState.UpdateAndvari(CopyKey.CARD_CHANGED_UPDATE) },
            "moved" to { b -> b.moved() },
        )
        for ((what, make) in cards) {
            val b = ServerChangedBed()
            val card = make(b)
            b.withCard(card)
            assertTrue(IphoneServerRows.serverChangedDrawn(assertIs(b.now().entry)), "$what: drawn")
            val l = b.list()
            val ids = b.ids(l)
            assertEquals(ids.size, ids.toSet().size, "$what: no id twice: $ids")
            val cardIds = when (card) {
                is InstanceCardState.Ok -> emptyList()
                is InstanceCardState.Moved -> listOf(ServerChangedBed.LINE, ServerChangedBed.FOLLOW)
                else -> listOf(ServerChangedBed.LINE)
            }
            assertEquals(nameIds(b) + ServerChangedBed.INSTANCE_GAP + cardIds + listOf(ServerChangedBed.GAP, ServerChangedBed.BACK), ids, "$what: the rows in order")
            assertIs<IphoneRow.Gap>(b.all(l).single { it.id == ServerChangedBed.INSTANCE_GAP }, "$what: a gap")
            val expected: IphoneText? = when (card) {
                is InstanceCardState.Withheld -> IphoneText.of(CopyKey.CARD_WITHHELD)
                is InstanceCardState.NotVerified -> IphoneText.Plain(IphoneApproved.CARD_NOT_VERIFIED)
                is InstanceCardState.UpdateAndvari -> IphoneText.of(card.sentence)
                is InstanceCardState.Moved -> IphoneText.of(card.line)
                else -> null
            }
            if (expected != null) assertEquals(expected.shown(), b.row<IphoneRow.Line>(ServerChangedBed.LINE, l).text.shown(), "$what: the card's own line")
            if (card is InstanceCardState.Moved) {
                val p = b.row<IphoneRow.Press>(ServerChangedBed.FOLLOW, l)
                assertEquals(IphonePlaceholder.FOLLOW_MOVE, assertIs<IphoneText.Ph>(p.label).placeholder, "$what: the follow's label")
                assertEquals(IphonePressStyle.MAIN, p.style, "$what: the main press")
                assertTrue(p.enabled, "$what: enabled")
                assertFalse(p.busy, "$what: not busy")
                assertTrue(p.sends.isEmpty(), "$what: sends nothing typed")
            }
            assertTrue(b.row<IphoneRow.Back>(ServerChangedBed.BACK, l).enabled, "$what: the way back")
            b.crashes.none()
        }
    }

    /** Attack: the follow asking for another card, twice on a double tap, or asking anything else. */
    @Test
    fun followAsksOnceWithTheCardOnShow() {
        val b = ServerChangedBed()
        val card = assertIs<InstanceCardState.Moved>(b.shown().instance.card, "the bed: a moved card")
        assertFalse(card.alreadyPinnedThere, "the bed: not pinned there")
        val p = b.row<IphoneRow.Press>(ServerChangedBed.FOLLOW, b.screens.rows)
        b.faulty.asked.clear()
        p.tap.press(emptyMap())
        p.tap.press(emptyMap())
        b.seen()
        assertEquals(1, b.api.asked.size, "asked once")
        assertSame(card, b.api.asked.single(), "with the card on show")
        assertEquals(listOf("followMove"), b.faulty.asked, "nothing else asked")
        b.crashes.none()
    }

    /** Attack: an answer that throws the next build, leaves the press busy, or is said otherwise than the other presses say theirs. */
    @Test
    fun everyAnswerLeavesAListAndThePressFree() {
        for (answer in MoveResult.entries) {
            val b = ServerChangedBed()
            b.api.answer = answer
            val p = b.row<IphoneRow.Press>(ServerChangedBed.FOLLOW, b.screens.rows)
            p.tap.press(emptyMap())
            b.seen()
            assertEquals(1, b.api.asked.size, "$answer: asked once")
            val l = b.screens.rows
            assertTrue(l.rows.isNotEmpty(), "$answer: a list")
            b.all(l).filterIsInstance<IphoneRow.Press>().singleOrNull { it.id == ServerChangedBed.FOLLOW }?.let {
                assertFalse(it.busy, "$answer: the press not left busy")
            }
            val said = b.m.saidOn(b.api.snapshot)
            if (answer.trouble != null || answer.sentence != null) assertNotNull(said, "$answer: said")
            b.crashes.none()

            // The way another answered press of the entry says the same answer's kind.
            val c = ServerChangedBed()
            val asked = ArrayList<MoveResult?>()
            c.api.answer = answer
            c.screens.actions.followMove(assertIs<InstanceCardState.Moved>(c.shown().instance.card)) { asked += it }
            c.seen()
            assertEquals(listOf<MoveResult?>(answer), asked, "$answer: answered once with the engine's answer")
            val plain = c.m.saidOn(c.api.snapshot)
            assertEquals(said == null, plain == null, "$answer: said where the plain call says it")
            assertEquals(said?.words?.own, plain?.words?.own, "$answer: the same line of the model")
            assertEquals(said?.words?.key, plain?.words?.key, "$answer: the same sentence")
            assertEquals(said?.words?.line == null, plain?.words?.line == null, "$answer: the same kind of line")
            c.crashes.none()
        }
    }

    /**
     * Attack: a damaged record, a move pinned at the new address, a change of kind or a stop left to the not-drawn line
     * or to an empty list, a follow on a card that has none, or the branch and the rows deciding differently.
     */
    @Test
    fun everyCardWithASecondStepIsDrawnHere() {
        val stopped = ServerChangedBed()
        val stoppedScreen = stopped.withCard(InstanceCardState.Stopped())
        assertTrue(IphoneServerRows.serverChangedDrawn(stoppedScreen), "stopped: drawn here")
        val stoppedSnap = stopped.now()
        val stoppedOwn = stopped.ids(IphoneScreenRows.of(stopped.form, stopped.m, stopped.m.placeOf(stoppedSnap), stoppedSnap, stopped.screens.actions, stopped.now))
        assertTrue(stoppedOwn.isNotEmpty() && stoppedOwn.all { it.startsWith(ServerChangedBed.PREFIX) }, "stopped: its rows: $stoppedOwn")
        stopped.crashes.none()
        val cards: List<Pair<String, (ServerChangedBed) -> InstanceCardState>> = listOf(
            "damaged" to { _ -> InstanceCardState.Damaged() },
            "moved, pinned there" to { b -> b.moved(pinned = true) },
        )
        for (putOff in listOf(false, true)) {
            val b = ServerChangedBed()
            val screen = b.withCard(b.kindChanged(putOff))
            assertTrue(IphoneServerRows.serverChangedDrawn(screen), "kind changed, put off $putOff: drawn here")
            val snap = b.now()
            val own = b.ids(IphoneScreenRows.of(b.form, b.m, b.m.placeOf(snap), snap, b.screens.actions, b.now))
            assertTrue(own.isNotEmpty() && own.all { it.startsWith(ServerChangedBed.PREFIX) }, "kind changed, put off $putOff: its rows: $own")
            b.crashes.none()
        }
        for ((what, make) in cards) {
            val b = ServerChangedBed()
            val screen = b.withCard(make(b))
            assertTrue(IphoneServerRows.serverChangedDrawn(screen), "$what: drawn here")
            val snap = b.now()
            val place = b.m.placeOf(snap)
            val l = IphoneScreenRows.of(b.form, b.m, place, snap, b.screens.actions, b.now)
            val ids = b.ids(l)
            assertTrue(ids.isNotEmpty() && ids.all { it.startsWith(ServerChangedBed.PREFIX) }, "$what: its rows: $ids")
            assertEquals(b.ids(b.list()), ids, "$what: the branch and the rows agree")
            assertTrue(ids.none { it == ServerChangedBed.FOLLOW }, "$what: no follow")
            b.crashes.none()
        }
        for (scene in listOf(FakeScene.SERVER_CHANGED, FakeScene.SERVER_WITHHELD, FakeScene.SERVER_STOPPED)) {
            val b = ServerChangedBed(scene)
            assertTrue(IphoneServerRows.serverChangedDrawn(b.shown()), "$scene: drawn here")
            val own = b.ids(b.screens.rows)
            assertTrue(own.isNotEmpty() && own.all { it.startsWith(ServerChangedBed.PREFIX) }, "$scene: its rows: $own")
            b.crashes.none()
        }
    }

    /** Attack: a follow kept from an earlier list acting on another card, on a card with no follow, or after the screen left. */
    @Test
    fun aKeptFollowAsksNothingOnceTheCardChanged() {
        val others: List<Pair<String, (ServerChangedBed) -> InstanceCardState>> = listOf(
            "another moved card" to { b -> b.moved() },
            "withheld" to { _ -> InstanceCardState.Withheld() },
            "stopped" to { _ -> InstanceCardState.Stopped() },
        )
        for ((what, make) in others) {
            val b = ServerChangedBed()
            b.withCard(b.moved())
            val kept = b.row<IphoneRow.Press>(ServerChangedBed.FOLLOW, b.list())
            b.withCard(make(b))
            kept.tap.press(emptyMap())
            assertTrue(b.api.asked.isEmpty(), "$what: nothing asked: ${b.api.asked.size}")
            b.crashes.none()
        }
        val b = ServerChangedBed()
        val kept = b.row<IphoneRow.Press>(ServerChangedBed.FOLLOW, b.screens.rows)
        b.screens.actions.back()
        b.seen()
        assertFalse(b.api.snapshot.entry is EntryScreen.ServerChanged, "the bed: the screen left")
        kept.tap.press(emptyMap())
        assertTrue(b.api.asked.isEmpty(), "after the screen left: nothing asked")
        b.crashes.none()
    }

    /** Attack: a press enabled while the engine is busy, or the follow not drawn busy. */
    @Test
    fun whileBusyNothingIsPressable() {
        val b = ServerChangedBed()
        b.withCard(b.moved(), busy = true)
        val l = b.list()
        val follow = b.row<IphoneRow.Press>(ServerChangedBed.FOLLOW, l)
        assertFalse(follow.enabled, "the follow disabled")
        assertTrue(follow.busy, "the follow drawn busy")
        assertFalse(b.row<IphoneRow.Back>(ServerChangedBed.BACK, l).enabled, "the way back disabled")
        follow.tap.press(emptyMap())
        assertTrue(b.api.asked.isEmpty(), "nothing asked while busy")
        b.crashes.none()
    }

    /** The two presses of the open gate, found by their prefixes. */
    private class OpenGate(val notNow: IphoneRow.Press, val accept: IphoneRow.Press)

    private fun openGate(b: ServerChangedBed, l: IphoneRowList): OpenGate =
        OpenGate(assertNotNull(b.pressOf(ServerChangedBed.NOT_NOW, l), "the not-now"), assertNotNull(b.pressOf(ServerChangedBed.ACCEPT, l), "the accept"))

    private fun nothingAsked(b: ServerChangedBed, what: String) =
        assertTrue(b.api.accepted.isEmpty() && b.api.notNow.isEmpty() && b.api.asked.isEmpty() && b.api.finishes.isEmpty() && b.faulty.asked.isEmpty(),"$what: nothing asked: ${b.faulty.asked}")

    /**
     * Attack: a body row of the gate missing, out of order or showing other than the Trust Gate screen shows for that
     * gate; a press missing, of another label or style, without the mark, or an id twice.
     */
    @Test
    fun theOpenGateDrawsTheTrustGatesBodyThenNotNowThenAccept() {
        val gates: List<(ServerChangedBed) -> TrustGatePrompt> = listOf({ it.prompt() }, { it.otherPrompt() })
        for ((i, gate) in gates.withIndex()) {
            val b = ServerChangedBed()
            val prompt = gate(b)
            b.withCard(b.kindChanged(gate = prompt))
            val l = b.list()
            val ids = b.ids(l)
            assertEquals(ids.size, ids.toSet().size, "gate $i: no id twice: $ids")
            val body = b.all(l).filter { it.id.startsWith(ServerChangedBed.GATE) }
            assertTrue(body.isNotEmpty(), "gate $i: the gate's body")
            val g = b.trustGateList(prompt)
            val gateBody = b.all(g).takeWhile { it !is IphoneRow.Gap }
            assertTrue(gateBody.isNotEmpty(), "the bed: the Trust Gate's body")
            assertEquals(gateBody.map { b.shownOf(it) }, body.map { b.shownOf(it) }, "gate $i: the Trust Gate's body, in its order")
            val o = openGate(b, l)
            val mark = o.notNow.id.removePrefix(ServerChangedBed.NOT_NOW)
            assertTrue(mark.isNotEmpty() && !mark.contains('.'), "gate $i: the not-now carries the mark: ${o.notNow.id}")
            assertEquals(ServerChangedBed.ACCEPT + mark, o.accept.id, "gate $i: the accept carries the same mark")
            val expected = nameIds(b) + ServerChangedBed.INSTANCE_GAP + body.map { it.id } + listOf(o.notNow.id, o.accept.id, ServerChangedBed.GAP, ServerChangedBed.BACK)
            assertEquals(expected, ids, "gate $i: the rows in order")
            assertEquals(IphoneText.Plain(IphoneApproved.GATE_KIND_CHANGE_NOT_NOW).shown(), o.notNow.label.shown(), "gate $i: the not-now's label")
            assertEquals(IphonePressStyle.SECOND, o.notNow.style, "gate $i: the not-now's style")
            val confirm = assertNotNull(b.all(g).filterIsInstance<IphoneRow.Press>().singleOrNull { it.id.startsWith("trustGate.confirm.") }, "the bed: the Trust Gate's confirm")
            assertEquals(confirm.label.shown(), o.accept.label.shown(), "gate $i: the accept's label is the gate's confirm")
            assertEquals(IphonePressStyle.MAIN, o.accept.style, "gate $i: the main press")
            assertTrue(o.notNow.enabled && o.accept.enabled, "gate $i: enabled")
            assertFalse(o.notNow.busy || o.accept.busy, "gate $i: not busy")
            assertTrue(o.notNow.sends.isEmpty() && o.accept.sends.isEmpty(), "gate $i: sends nothing typed")
            assertTrue(ids.none { it == ServerChangedBed.PUT_OFF || it == ServerChangedBed.ANSWER_NOW }, "gate $i: no put-off row")
            b.crashes.none()
        }
        val b = ServerChangedBed()
        b.withCard(b.kindChanged())
        val one = openGate(b, b.list()).accept.id
        b.withCard(b.kindChanged(gate = b.otherPrompt()))
        val other = openGate(b, b.list()).accept.id
        assertTrue(one != other, "another gate, another mark")
        b.crashes.none()
    }

    /** Attack: the put-off state drawing the gate or the accept, the answer-now reaching the engine, or the gate not opening after it. */
    @Test
    fun putOffDrawsItsLineAndAnswerNowOnlyOpensTheGate() {
        val b = ServerChangedBed()
        b.withCard(b.kindChanged(putOff = true))
        val l = b.list()
        val ids = b.ids(l)
        val putOffRows = listOf(ServerChangedBed.PUT_OFF, ServerChangedBed.ANSWER_NOW)
        assertEquals(nameIds(b) + ServerChangedBed.INSTANCE_GAP + putOffRows + listOf(ServerChangedBed.GAP, ServerChangedBed.BACK), ids, "the rows in order")
        assertTrue(ids.none { it.startsWith(ServerChangedBed.GATE) }, "no body of the gate")
        assertTrue(b.pressOf(ServerChangedBed.ACCEPT, l) == null && b.pressOf(ServerChangedBed.NOT_NOW, l) == null, "no accept, no not-now")
        assertEquals(IphonePlaceholder.KIND_CHANGE_PUT_OFF, assertIs<IphoneText.Ph>(b.row<IphoneRow.Line>(ServerChangedBed.PUT_OFF, l).text).placeholder, "the put-off line")
        val answerNow = b.row<IphoneRow.Press>(ServerChangedBed.ANSWER_NOW, l)
        assertEquals(IphonePlaceholder.KIND_CHANGE_ANSWER_NOW, assertIs<IphoneText.Ph>(answerNow.label).placeholder, "the answer-now's label")
        assertEquals(IphonePressStyle.QUIET, answerNow.style, "a quiet press")
        assertTrue(answerNow.enabled, "enabled")
        b.faulty.asked.clear()
        answerNow.tap.press(emptyMap())
        nothingAsked(b, "answer now")
        val after = b.list()
        val afterIds = b.ids(after)
        assertTrue(afterIds.any { it.startsWith(ServerChangedBed.GATE) }, "the gate opened: $afterIds")
        openGate(b, after)
        assertTrue(afterIds.none { it in putOffRows }, "the put-off rows gone")
        nothingAsked(b, "after the gate opened")
        b.crashes.none()
    }

    /** Attack: the not-now asking for another card, asking anything else, or not asking. */
    @Test
    fun notNowAsksOnceWithTheCardOnShow() {
        val b = ServerChangedBed()
        val card = b.kindChanged()
        b.withCard(card)
        val o = openGate(b, b.list())
        b.faulty.asked.clear()
        o.notNow.tap.press(emptyMap())
        assertEquals(1, b.api.notNow.size, "asked once")
        assertSame(card, b.api.notNow.single(), "with the card on show")
        assertEquals(listOf("kindChangeNotNow"), b.faulty.asked, "nothing else asked")
        assertTrue(b.api.accepted.isEmpty(), "no accept")
        b.crashes.none()
    }

    /** Attack: the accept asking for another card, twice on a double tap, or anything else; an answer leaving no list or the press busy. */
    @Test
    fun acceptAsksOnceWithTheCardOnShowAndEveryAnswerLeavesTheListFree() {
        for (answer in PlainResult.entries) {
            val b = ServerChangedBed()
            val card = b.kindChanged()
            b.withCard(card)
            val hold = CompletableDeferred<PlainResult>()
            b.api.hold = hold
            val accept = openGate(b, b.list()).accept
            b.faulty.asked.clear()
            accept.tap.press(emptyMap())
            val during = openGate(b, b.list()).accept
            assertTrue(during.busy, "$answer: drawn busy while it runs")
            accept.tap.press(emptyMap())
            during.tap.press(emptyMap())
            hold.complete(answer)
            assertEquals(1, b.api.accepted.size, "$answer: asked once")
            assertSame(card, b.api.accepted.single(), "$answer: with the card on show")
            assertTrue(b.faulty.asked.isEmpty() && b.api.notNow.isEmpty() && b.api.asked.isEmpty(), "$answer: nothing else asked: ${b.faulty.asked}")
            val l = b.list()
            assertTrue(l.rows.isNotEmpty(), "$answer: a list")
            assertFalse(openGate(b, l).accept.busy, "$answer: the press not left busy")
            b.crashes.none()
        }
    }

    /** Attack: an accept or a not-now kept from one question acting on another card, on a card with no gate, or after the screen left. */
    @Test
    fun keptGatePressesAskNothingOnceTheCardChanged() {
        val others: List<Pair<String, (ServerChangedBed) -> InstanceCardState>> = listOf(
            "the same gate on another card" to { b -> b.kindChanged() },
            "the same gate put off" to { b -> b.kindChanged(putOff = true) },
            "another gate" to { b -> b.kindChanged(gate = b.otherPrompt()) },
            "a move" to { b -> b.moved() },
            "a stop" to { _ -> InstanceCardState.Stopped() },
        )
        for ((what, make) in others) {
            for (which in listOf(ServerChangedBed.NOT_NOW, ServerChangedBed.ACCEPT)) {
                for (readAgain in listOf(false, true)) {
                    // Read again, the same gate on another card draws the same press for the card then on show.
                    if (readAgain && what == "the same gate on another card") continue
                    val b = ServerChangedBed()
                    b.withCard(b.kindChanged())
                    val kept = assertNotNull(b.pressOf(which, b.list()), "the bed: $which")
                    b.withCard(make(b))
                    if (readAgain) b.list()
                    b.faulty.asked.clear()
                    kept.tap.press(emptyMap())
                    nothingAsked(b, "$what, $which, read again $readAgain")
                    b.crashes.none()
                }
            }
        }
        for (which in listOf(ServerChangedBed.NOT_NOW, ServerChangedBed.ACCEPT)) {
            val b = ServerChangedBed()
            b.withCard(b.kindChanged())
            val kept = assertNotNull(b.pressOf(which, b.list()), "the bed: $which")
            b.set = null
            b.screens.actions.back()
            b.seen()
            assertFalse(b.api.snapshot.entry is EntryScreen.ServerChanged, "the bed: the screen left")
            b.faulty.asked.clear()
            kept.tap.press(emptyMap())
            nothingAsked(b, "$which, after the screen left")
            b.crashes.none()
        }
    }

    /** Attack: the opened gate kept after a not-now the engine answered by putting the card off again, or opening another card's gate. */
    @Test
    fun theOpenedGateIsForgottenAfterNotNowAndOpensNoOtherGate() {
        val b = ServerChangedBed()
        b.withCard(b.kindChanged(putOff = true))
        b.row<IphoneRow.Press>(ServerChangedBed.ANSWER_NOW, b.list()).tap.press(emptyMap())
        openGate(b, b.list()).notNow.tap.press(emptyMap())
        assertEquals(1, b.api.notNow.size, "the bed: not now asked")
        b.withCard(b.kindChanged(putOff = true))
        val l = b.list()
        assertTrue(ServerChangedBed.PUT_OFF in b.ids(l), "the put-off line stands")
        assertTrue(b.ids(l).none { it.startsWith(ServerChangedBed.GATE) } && b.pressOf(ServerChangedBed.ACCEPT, l) == null, "the gate shut")
        b.crashes.none()

        val c = ServerChangedBed()
        c.withCard(c.kindChanged(putOff = true))
        c.row<IphoneRow.Press>(ServerChangedBed.ANSWER_NOW, c.list()).tap.press(emptyMap())
        assertNotNull(c.pressOf(ServerChangedBed.ACCEPT, c.list()), "the bed: the gate opened")
        c.withCard(c.kindChanged(putOff = true, gate = c.otherPrompt()))
        val m = c.list()
        assertTrue(ServerChangedBed.PUT_OFF in c.ids(m), "another gate stays put off")
        assertTrue(c.ids(m).none { it.startsWith(ServerChangedBed.GATE) } && c.pressOf(ServerChangedBed.ACCEPT, m) == null, "another gate stays shut")
        c.crashes.none()

        // Where the form cannot tell two cards apart (the same gate), the opened state shows a gate and presses nothing.
        val d = ServerChangedBed()
        d.withCard(d.kindChanged(putOff = true))
        d.row<IphoneRow.Press>(ServerChangedBed.ANSWER_NOW, d.list()).tap.press(emptyMap())
        val kept = assertNotNull(d.pressOf(ServerChangedBed.ACCEPT, d.list()), "the bed: the gate opened")
        d.withCard(d.kindChanged(putOff = true))
        d.faulty.asked.clear()
        kept.tap.press(emptyMap())
        nothingAsked(d, "a kept accept on another card of the same gate")
        d.crashes.none()
    }

    /** Attack: a press of the gate or the answer-now enabled while the engine is busy, or the accept not drawn busy. */
    @Test
    fun whileBusyNoGatePressIsPressable() {
        val b = ServerChangedBed()
        b.withCard(b.kindChanged(), busy = true)
        val l = b.list()
        val o = openGate(b, l)
        assertFalse(o.notNow.enabled, "the not-now disabled")
        assertFalse(o.accept.enabled, "the accept disabled")
        assertTrue(o.accept.busy, "the accept drawn busy")
        assertFalse(b.row<IphoneRow.Back>(ServerChangedBed.BACK, l).enabled, "the way back disabled")
        b.faulty.asked.clear()
        o.notNow.tap.press(emptyMap())
        o.accept.tap.press(emptyMap())
        nothingAsked(b, "while busy")
        b.crashes.none()

        val c = ServerChangedBed()
        c.withCard(c.kindChanged(putOff = true), busy = true)
        val answerNow = c.row<IphoneRow.Press>(ServerChangedBed.ANSWER_NOW, c.list())
        assertFalse(answerNow.enabled, "the answer-now disabled")
        answerNow.tap.press(emptyMap())
        assertTrue(c.ids(c.list()).none { it.startsWith(ServerChangedBed.GATE) }, "the gate stays shut while busy")
        c.crashes.none()
    }

    /** Attack: a scene whose list cannot be built, or another drawn screen's ids changed by this one. */
    @Test
    fun everySceneBuildsAndTheOtherDrawnScreensKeepTheirIds() {
        var shownHere = 0
        for (scene in FakeScene.entries) {
            val b = RowsBed(scene)
            val s = b.api.snapshot
            val place = b.m.placeOf(s)
            val l = b.screens.rows
            assertTrue(l.rows.isNotEmpty(), "$scene: a list")
            val shown = place.screen
            val own = b.all(l).map { it.id }.filter { !it.startsWith("frame.") }
            val entry = s.entry
            when {
                entry is EntryScreen.ServerChanged -> {
                    shownHere++
                    assertTrue(own.isNotEmpty() && own.all { it.startsWith("serverChanged.") }, "$scene: its own rows: $own")
                }
                shown != null && shown in drawnEntryIds -> assertEquals(drawnEntryIds[shown], own, "$scene: its ids")
                shown != null && shown in drawnEntryPrefixes -> {
                    val prefix = drawnEntryPrefixes.getValue(shown)
                    assertTrue(own.isNotEmpty() && own.all { it.startsWith(prefix) }, "$scene: its own rows: $own")
                }
                drawsOpenVault(place, s) -> assertTrue(own.isNotEmpty() && own.all { it.startsWith(drawnVaultPrefix) }, "$scene: the open vault's rows: $own")
                else -> assertEquals(listOf("notDrawn." + (shown?.simpleName ?: "none")), own, "$scene: the not-drawn line")
            }
            b.crashes.none()
        }
        assertTrue(shownHere >= 2, "the bed: scenes show the screen: $shownHere")
    }
}
