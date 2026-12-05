package io.silencelen.andvari.core.iphone

import io.silencelen.andvari.core.app.ActionResult
import io.silencelen.andvari.core.app.AppApi
import io.silencelen.andvari.core.app.AppPhase
import io.silencelen.andvari.core.app.AppSnapshot
import io.silencelen.andvari.core.app.ForgetServerCheck
import io.silencelen.andvari.core.app.InstanceApi
import io.silencelen.andvari.core.app.InstanceCardState
import io.silencelen.andvari.core.app.InstanceSnapshot
import io.silencelen.andvari.core.app.LoginInput
import io.silencelen.andvari.core.app.MoveResult
import io.silencelen.andvari.core.app.PlainResult
import io.silencelen.andvari.core.app.content.ContentState
import io.silencelen.andvari.core.app.content.VaultContent
import io.silencelen.andvari.core.app.fake.FakeScene
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

/**
 * The engine's fake, keeping every forgetting and every follow asked of it (each forgetting answered done): both checks
 * are [check]; the content's state says busy while [contentBusy]; [over] is the snapshot read in place of the fake's
 * where set. The engine's own snapshots never reach the model: only what a case hands with [HeldBed.seen] does.
 */
private class HeldRecorder(val inner: FaultyEngine) : AppApi by inner {
    val plain = ArrayList<InstanceSnapshot>()
    val confirmed = ArrayList<ForgetServerCheck>()
    val plainOther = ArrayList<InstanceCardState.Moved>()
    val confirmedOther = ArrayList<ForgetServerCheck>()
    val moves = ArrayList<InstanceCardState.Moved>()
    val finishes = ArrayList<io.silencelen.andvari.core.app.UnfinishedMove>()
    var check: ForgetServerCheck? = HeldBed.confirming()
    var over: AppSnapshot? = null
    var contentBusy = false
    private var wrapped: BusyContent? = null

    inner class BusyContent(val within: VaultContent) : VaultContent by within {
        override val state: ContentState get() = if (contentBusy) busyContentState(within.state) else within.state
    }

    override val content: VaultContent?
        get() {
            val c = inner.content ?: return null
            val w = wrapped
            return if (w != null && w.within === c) w else BusyContent(c).also { wrapped = it }
        }

    override val snapshot: AppSnapshot get() = over ?: inner.snapshot

    /** The engine's picture as the screens last had it handed ([HeldBed.seen]). */
    val shown = MutableStateFlow(inner.snapshot)

    override val snapshots: StateFlow<AppSnapshot> = shown

    override val instance: InstanceApi = object : InstanceApi by inner.instance {
        override suspend fun forgetServer(instance: InstanceSnapshot): PlainResult {
            plain += instance
            return PlainResult.DONE
        }

        override suspend fun forgetServerConfirmed(check: ForgetServerCheck): PlainResult {
            confirmed += check
            return PlainResult.DONE
        }

        override fun forgetServerCheck(instance: InstanceSnapshot): ForgetServerCheck? = check

        override suspend fun forgetServerAtNewAddress(card: InstanceCardState.Moved): PlainResult {
            plainOther += card
            return PlainResult.DONE
        }

        override suspend fun forgetServerAtNewAddressConfirmed(check: ForgetServerCheck): PlainResult {
            confirmedOther += check
            return PlainResult.DONE
        }

        override fun forgetServerAtNewAddressCheck(card: InstanceCardState.Moved): ForgetServerCheck? = check

        override suspend fun followMove(card: InstanceCardState.Moved): MoveResult {
            moves += card
            return inner.instance.followMove(card)
        }

        override suspend fun finishMove(move: io.silencelen.andvari.core.app.UnfinishedMove): MoveResult {
            finishes += move
            return inner.instance.finishMove(move)
        }
    }

    fun forgotten(): Int = plain.size + confirmed.size + plainOther.size + confirmedOther.size
}

/** One of the card's two questions: its ids, the part it is told by, its state on show, its answer and a direct opening. */
private class Question(
    val what: String,
    val prefix: String,
    val part: IphoneScreenPart,
    val asked: (HeldBed) -> Any?,
    val answer: (HeldBed, Any) -> Unit,
    val ask: (HeldBed) -> Unit,
) {
    val opening = prefix + "forget"
    val yes = prefix + "yes"
    val cancel = prefix + "cancel"
}

private val other = Question(
    "the other server", "vault.card.forgetOther.", IphoneScreenPart.FORGET_OTHER_SERVER_ASK,
    { it.actions.forgetOtherServerAsked },
    { b, a -> b.actions.forgetOtherServer(assertIs(a)) {} },
    { b -> b.actions.askToForgetOtherServer(b.card()) },
)

private val own = Question(
    "this server", "vault.card.forget.", IphoneScreenPart.FORGET_SERVER_ASK,
    { it.actions.forgetServerAsked },
    { b, a -> b.actions.forgetServer(assertIs(a)) {} },
    { b -> b.actions.askToForgetServer(b.instance()) },
)

private val questions = listOf(other, own)

/** The iPhone's model and screens over an open vault whose server's card is [scene]'s, on a clock the case sets. */
private class HeldBed(scene: FakeScene = FakeScene.CARD_MOVE_ALREADY_PINNED) {
    val crashes = Crashes()
    val faulty = FaultyEngine(fake(scene))
    val api = HeldRecorder(faulty)
    var t = 5_000L
    val m = model(api, crashes, clock = { t })
    val parts = ArrayList<IphoneScreenPart>()
    val screens = IphoneScreens(m, crashes.scope, { parts += it })
    val actions: IphoneActions get() = screens.actions

    fun seen() {
        api.shown.value = api.snapshot
        m.onSnapshot(api.snapshot)
    }

    fun all(): List<IphoneRow> = ArrayList<IphoneRow>().also { out -> IphoneForm.walk(screens.rows.rows) { out += it } }

    fun ids(): List<String> = all().map { it.id }.filter { !it.startsWith("frame.") }

    fun cardIds(): List<String> = ids().filter { it.startsWith(CARD) }

    fun idsOf(q: Question): List<String> = ids().filter { it.startsWith(q.prefix) }

    inline fun <reified T : IphoneRow> row(id: String): T = assertIs<T>(all().single { it.id == id }, id)

    fun press(id: String) = row<IphoneRow.Press>(id).tap.press(emptyMap())

    fun pressOf(prefix: String): IphoneRow.Press? =
        all().filterIsInstance<IphoneRow.Press>().filter { it.id.startsWith(prefix) }.let { assertTrue(it.size <= 1, "$prefix: once at most"); it.singleOrNull() }

    fun instance(): InstanceSnapshot = assertNotNull(api.snapshot.instance, "the bed: a server on show")

    fun card(): InstanceCardState.Moved = assertIs(instance().card, "the bed: a move")

    fun bare(): Boolean = IphoneVaultRows.shows(m.placeOf(api.snapshot), api.snapshot) && ids().contains(IphoneVaultRows.SEARCH)

    /** The snapshot on show with its card replaced by [card] and its busy set to [busy], handed as the engine's. */
    fun hand(card: InstanceCardState, busy: Boolean = false) {
        val s = api.snapshot
        val i = instance()
        api.over = AppSnapshot(s.phase, s.entry, s.locked, s.account, InstanceSnapshot(i.label, card, i.details), s.oldData, busy)
        seen()
    }

    /** An item of the open vault: the first one there, else one saved for the case. */
    fun itemId(): String {
        m.contentState.value?.items?.firstOrNull()?.let { return it.itemId }
        val content = assertNotNull(faulty.fake.fakeContent, "the bed: the vault is open")
        val saved = runBlocking { content.saveLogin(null, LoginInput("kept", "me", "", listOf("https://kept.test"), "", "", false), null) }
        assertEquals(ActionResult.Ok, saved, "the bed: an item, sent")
        return assertNotNull(m.contentState.value?.items?.firstOrNull(), "the bed: an item").itemId
    }

    /** [q] opened by its press, with no snapshot handed after it. */
    fun open(q: Question) {
        press(q.opening)
        assertNotNull(q.asked(this), "the bed: ${q.what}: the question is open")
    }

    companion object {
        const val CARD = "vault.card."
        const val NOT_DRAWN = "vault.card.notDrawn"
        const val FOLLOW_AT = "vault.card.follow."
        const val HOLD = IphoneTrustModel.SIGN_OUT_SECOND_YES_HOLD_MS

        /** A check that needs the person's confirmation, with no backup file to offer. */
        fun confirming() = ForgetServerCheck("https://moved.example", true, 3, false)
    }
}

/** A step that puts a page over the open vault, and the step back, each with no snapshot handed after it. */
private class Cover(val what: String, val away: (HeldBed) -> Unit, val back: (HeldBed) -> Unit)

private val covers = listOf(
    Cover(
        "an item's page",
        { b ->
            val id = b.itemId()
            b.actions.openItem(id)
            assertNotNull(b.m.itemOnShow.value, "the bed: the item's page")
        },
        { b -> b.actions.closeItem() },
    ),
    Cover("Settings", { b -> b.actions.openSettings(); assertTrue(b.m.settingsOnShow(), "the bed: Settings") }, { b -> b.actions.closeSettings() }),
    Cover(
        "the Trash",
        { b ->
            b.actions.openTrash {}
            assertNotNull(b.m.contentState.value?.trash, "the bed: the Trash")
        },
        { b -> b.actions.closeTrash() },
    ),
)

/**
 * The card above the open vault for a server that moved to an address this device already holds: on the list with
 * nothing over it, the two forget questions, each acting once for the card it was drawn for, and closed by the model
 * whenever the list or the card goes.
 */
class IphoneListCardMovedHeldTest {
    /** Attack: no way to forget, a quiet line left in the presses' place, a check's lines missing, or a tap that forgets. */
    @Test
    fun theBareListDrawsBothQuestions() {
        val b = HeldBed()
        assertTrue(b.bare(), "the bed: the bare list")
        assertTrue(b.card().alreadyPinnedThere, "the bed: held already")
        assertEquals(
            listOf("vault.card.line", "vault.card.title", "vault.card.body", other.opening, own.opening),
            b.cardIds(), "the card's rows",
        )
        assertFalse(b.ids().contains(HeldBed.NOT_DRAWN), "no quiet line")
        for (q in questions) {
            val opening = b.row<IphoneRow.Press>(q.opening)
            assertTrue(opening.enabled, "${q.what}: drawn on")
            assertEquals(IphonePressStyle.SECOND, opening.style, q.what)
        }
        b.open(other)
        assertEquals(
            listOf(other.prefix + "title", other.prefix + "origin", other.prefix + "line.1", other.prefix + "line.2", other.yes, other.cancel),
            b.idsOf(other), "the other server's question",
        )
        assertEquals(listOf(own.opening), b.idsOf(own), "this server's press, closed")
        b.open(own)
        assertNull(other.asked(b), "one question at a time")
        assertEquals(listOf(other.opening), b.idsOf(other), "the other server's press, closed")
        assertEquals(
            listOf(own.prefix + "title", own.prefix + "name", own.prefix + "origin", own.prefix + "line.1", own.prefix + "line.2", own.yes, own.cancel),
            b.idsOf(own), "this server's question",
        )
        assertEquals(0, b.api.forgotten(), "a tap forgets nothing")
        b.press(own.cancel)
        assertNull(own.asked(b), "cancel closes it")
        assertEquals(0, b.api.forgotten(), "nothing forgotten")
        b.crashes.none()
    }

    /** Attack: a yes before its hold, a replaced check confirmed unread, the page left unaware of it, or a second forgetting. */
    @Test
    fun forgetTheOtherServerHoldsAndActsOnce() {
        holdsAndActsOnce(other) { b -> b.api.confirmedOther }
        val b = HeldBed()
        b.api.check = null
        val card = b.card()
        b.open(other)
        b.t += HeldBed.HOLD
        b.press(other.yes)
        assertSame(card, b.api.plainOther.single(), "with no check: that card forgotten once")
        assertEquals(1, b.api.forgotten(), "nothing else")
        b.crashes.none()
    }

    /** Attack: as for the other server, with this server's question on the same card. */
    @Test
    fun forgetThisServerHoldsAndActsOnce() {
        holdsAndActsOnce(own) { b -> b.api.confirmed }
        val b = HeldBed()
        b.api.check = null
        val instance = b.instance()
        b.open(own)
        b.t += HeldBed.HOLD
        b.press(own.yes)
        assertSame(instance, b.api.plain.single(), "with no check: that server forgotten once")
        assertEquals(1, b.api.forgotten(), "nothing else")
        b.crashes.none()
    }

    private fun holdsAndActsOnce(q: Question, kept: (HeldBed) -> List<ForgetServerCheck>) {
        val b = HeldBed()
        b.open(q)
        b.press(q.yes)
        assertEquals(0, b.api.forgotten(), "${q.what}: no yes before its hold")
        b.t += HeldBed.HOLD / 2
        val next = ForgetServerCheck("https://moved.example", true, 4, false)
        b.api.check = next
        val keptYes = b.row<IphoneRow.Press>(q.yes)
        val before = assertNotNull(q.asked(b))
        b.parts.clear()
        keptYes.tap.press(emptyMap())
        assertEquals(0, b.api.forgotten(), "${q.what}: a replaced check forgets nothing")
        val shown = assertNotNull(q.asked(b), "${q.what}: the question stays")
        assertTrue(shown !== before, "${q.what}: as a new state")
        assertTrue(b.parts.contains(q.part), "${q.what}: the page is told: ${b.parts}")
        b.t += HeldBed.HOLD - 1
        b.press(q.yes)
        assertEquals(0, b.api.forgotten(), "${q.what}: the hold starts anew")
        b.t += 1
        b.press(q.yes)
        assertSame(next, kept(b).single(), "${q.what}: the check on show confirmed once")
        assertEquals(1, b.api.forgotten(), "${q.what}: nothing else")
        b.answer(q, before)
        b.answer(q, shown)
        assertEquals(1, b.api.forgotten(), "${q.what}: a second yes forgets nothing")
        b.crashes.none()
    }

    private fun HeldBed.answer(q: Question, ask: Any) = q.answer(this, ask)

    /** Attack: a page over the list leaves a question standing undrawn, draws its rows, or lets a kept yes forget. */
    @Test
    fun aPageOverTheListClosesEitherQuestion() {
        for (q in questions) {
            for (c in covers) {
                val b = HeldBed()
                b.open(q)
                b.t += HeldBed.HOLD
                val keptYes = b.row<IphoneRow.Press>(q.yes)
                val ask = assertNotNull(q.asked(b))
                b.parts.clear()
                c.away(b)
                assertNull(q.asked(b), "${q.what} ${c.what}: no question stands")
                assertTrue(b.parts.contains(q.part), "${q.what} ${c.what}: the page is told: ${b.parts}")
                // Settings draws this server's press in its own section, so the card draws only the other one there.
                val closed = if (c.what == "Settings") listOf(other.opening) else listOf(other.opening, own.opening)
                assertEquals(closed, b.ids().filter { it.startsWith(other.prefix) || it.startsWith(own.prefix) }, "${q.what} ${c.what}: nothing of the card's questions but their closed presses: ${b.ids()}")
                keptYes.tap.press(emptyMap())
                b.answer(q, ask)
                assertEquals(0, b.api.forgotten(), "${q.what} ${c.what}: a kept yes forgets nothing")
                // The card's presses act above the page: the question opens there anew, and its cancel closes it.
                if (q !== own || c.what != "Settings") {
                    q.ask(b)
                    assertNotNull(q.asked(b), "${q.what} ${c.what}: the question opens above the page")
                    b.row<IphoneRow.Press>(q.yes).tap.press(emptyMap())
                    assertEquals(0, b.api.forgotten(), "${q.what} ${c.what}: its yes waits for its own hold")
                    b.row<IphoneRow.Press>(q.cancel).tap.press(emptyMap())
                    assertNull(q.asked(b), "${q.what} ${c.what}: cancel closes it")
                }
                b.t += 10 * HeldBed.HOLD
                c.back(b)
                assertTrue(b.bare(), "${q.what} ${c.what}: the bed: back")
                assertNull(q.asked(b), "${q.what} ${c.what}: back: no question")
                keptYes.tap.press(emptyMap())
                b.answer(q, ask)
                assertEquals(0, b.api.forgotten(), "${q.what} ${c.what}: a kept yes forgets nothing")
                assertEquals(AppPhase.UNLOCKED, b.api.snapshot.phase, "${q.what} ${c.what}: still open")
                b.crashes.none()
            }
        }
    }

    /** Attack: a lock, a sign-out or another card leaves a question standing, and its kept yes forgets. */
    @Test
    fun aLockASignOutOrAnotherCardClosesEitherQuestion() {
        val roads = listOf<Pair<String, (HeldBed) -> Unit>>(
            "a lock" to { b ->
                b.actions.lock()
                assertEquals(AppPhase.LOCKED, b.faulty.fake.snapshot.phase, "the bed: locked")
            },
            "a sign-out" to { b ->
                b.m.run({ signOut() })
                assertEquals(AppPhase.ENTRY, b.faulty.fake.snapshot.phase, "the bed: signed out")
                b.seen()
            },
            "another moved card" to { b ->
                val card = b.card()
                b.hand(InstanceCardState.Moved(card.from, card.toOrigin, true))
            },
            "no card" to { b -> b.hand(InstanceCardState.Ok()) },
        )
        for (q in questions) {
            for ((what, road) in roads) {
                val b = HeldBed()
                b.open(q)
                b.t += HeldBed.HOLD
                val keptYes = b.row<IphoneRow.Press>(q.yes)
                val ask = assertNotNull(q.asked(b))
                b.parts.clear()
                road(b)
                assertNull(q.asked(b), "${q.what} $what: no question stands")
                assertTrue(b.parts.contains(q.part), "${q.what} $what: the page is told: ${b.parts}")
                b.t += HeldBed.HOLD
                keptYes.tap.press(emptyMap())
                b.answer(q, ask)
                assertEquals(0, b.api.forgotten(), "${q.what} $what: a kept yes forgets nothing")
                b.crashes.none()
            }
        }
    }

    /** Attack: a press of either question acts while the engine or the content is busy. */
    @Test
    fun busyDrawsBothPressesOff() {
        val ways = listOf<Pair<String, (HeldBed) -> Unit>>(
            "the engine" to { b -> b.hand(b.card(), busy = true) },
            "the content" to { b -> b.api.contentBusy = true },
        )
        for ((what, busy) in ways) {
            val b = HeldBed()
            val card = b.card()
            busy(b)
            assertSame(card, b.card(), "$what: the bed: the same card")
            for (q in questions) {
                val opening = b.row<IphoneRow.Press>(q.opening)
                assertFalse(opening.enabled, "$what ${q.what}: drawn off")
                opening.tap.press(emptyMap())
                assertNull(q.asked(b), "$what ${q.what}: a tap asks nothing")
            }
            if (what == "the content") {
                for (q in questions) {
                    q.ask(b)
                    assertNull(q.asked(b), "$what ${q.what}: a direct call opens nothing")
                }
            }
            assertEquals(0, b.api.forgotten(), "$what: nothing forgotten")
            b.crashes.none()
        }
        val b = HeldBed()
        b.open(other)
        b.t += HeldBed.HOLD
        val ask = assertNotNull(other.asked(b))
        b.api.contentBusy = true
        assertFalse(b.row<IphoneRow.Press>(other.yes).enabled, "the content busy: the yes drawn off")
        b.press(other.yes)
        b.answer(other, ask)
        assertEquals(0, b.api.forgotten(), "the content busy: the yes forgets nothing")
        b.api.contentBusy = false
        b.press(other.yes)
        assertEquals(1, b.api.forgotten(), "free: the yes forgets once")
        b.crashes.none()
    }

    /** Attack: the other cards lose their own presses, gain these questions, or a follow kept from another address acts. */
    @Test
    fun theOtherCardsDrawAndActAsBefore() {
        for (scene in listOf(FakeScene.CARD_STOPPED, FakeScene.CARD_DAMAGED)) {
            val b = HeldBed(scene)
            assertEquals(listOf(own.opening), b.idsOf(own), "$scene: this server's press")
            assertTrue(b.idsOf(other).isEmpty(), "$scene: no other server's press")
            b.open(own)
            assertTrue(b.idsOf(other).isEmpty(), "$scene: no other server's question")
            assertTrue(b.cardIds().none { it == HeldBed.NOT_DRAWN }, "$scene: no quiet line")
            b.crashes.none()
        }
        val m = HeldBed(FakeScene.CARD_MOVED)
        val card = m.card()
        assertFalse(card.alreadyPinnedThere, "the bed: free to follow")
        val follow = assertNotNull(m.pressOf(HeldBed.FOLLOW_AT), "the follow: ${m.ids()}")
        assertTrue(follow.id.length > HeldBed.FOLLOW_AT.length, "the follow carries a mark")
        assertEquals(listOf("vault.card.line", follow.id), m.cardIds(), "the move's rows")
        assertTrue(m.idsOf(other).isEmpty() && m.idsOf(own).isEmpty(), "no question of a held move")
        other.ask(m)
        assertNull(other.asked(m), "a direct call opens nothing")
        m.hand(InstanceCardState.Moved(card.from, "https://elsewhere.example", false))
        val next = assertNotNull(m.pressOf(HeldBed.FOLLOW_AT), "the next follow")
        assertTrue(next.id != follow.id, "another address, another mark")
        follow.tap.press(emptyMap())
        assertTrue(m.api.moves.isEmpty(), "a follow kept from another address finds no row")
        next.tap.press(emptyMap())
        assertEquals("https://elsewhere.example", m.api.moves.single().toOrigin, "the press of the list on show follows its card")
        m.crashes.none()

        for (scene in listOf(FakeScene.CARD_KIND_CHANGED, FakeScene.CARD_KIND_CHANGE_PUT_OFF)) {
            val k = HeldBed(scene)
            val ids = k.cardIds()
            assertTrue(ids.none { it.startsWith(other.prefix) || it.startsWith(own.prefix) || it == HeldBed.NOT_DRAWN }, "$scene: $ids")
            assertTrue(ids.any { it.startsWith("vault.card.accept.") || it == "vault.card.answerNow" }, "$scene: the gate's press: $ids")
            k.crashes.none()
        }
    }
}
