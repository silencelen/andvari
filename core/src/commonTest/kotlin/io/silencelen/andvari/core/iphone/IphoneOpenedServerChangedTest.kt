package io.silencelen.andvari.core.iphone

import io.silencelen.andvari.core.app.AccountSnapshot
import io.silencelen.andvari.core.app.AppApi
import io.silencelen.andvari.core.app.AppPhase
import io.silencelen.andvari.core.app.AppSnapshot
import io.silencelen.andvari.core.app.CopyKey
import io.silencelen.andvari.core.app.EntryScreen
import io.silencelen.andvari.core.app.ForgetServerCheck
import io.silencelen.andvari.core.app.InstanceApi
import io.silencelen.andvari.core.app.InstanceCardState
import io.silencelen.andvari.core.app.InstanceSnapshot
import io.silencelen.andvari.core.app.MoveResult
import io.silencelen.andvari.core.app.OpenedInvite
import io.silencelen.andvari.core.app.PlainResult
import io.silencelen.andvari.core.app.TrustGatePrompt
import io.silencelen.andvari.core.app.fake.FakeAppApi
import io.silencelen.andvari.core.app.fake.FakeScene
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

/**
 * The engine's fake as the opened link's page sees it: the link on show can be replaced by the engine's own act
 * ([link], with [replaced] set), the snapshot can say busy, and every ask of the card's presses is counted.
 */
private class ChangedApi(val fake: FakeAppApi) : AppApi by fake {
    /** The snapshots the model and the screens follow: [snapshot] as [publish] last handed it. */
    private val flow = MutableStateFlow(fake.snapshot)
    override val snapshots: StateFlow<AppSnapshot> get() = flow

    fun publish() {
        flow.value = snapshot
    }

    var busy = false
    var replaced = false
    var link: OpenedInvite? = null

    val followed = ArrayList<InstanceCardState.Moved>()
    val accepted = ArrayList<InstanceCardState.KindChanged>()
    val notNow = ArrayList<InstanceCardState.KindChanged>()
    val forgot = ArrayList<InstanceSnapshot>()
    val forgotOther = ArrayList<InstanceCardState.Moved>()

    /** Called as the engine answers a forgetting, before the answer is handed back. */
    var onForget: () -> Unit = {}

    val finished = ArrayList<io.silencelen.andvari.core.app.UnfinishedMove>()

    fun asked(): Int = followed.size + accepted.size + notNow.size + forgot.size + forgotOther.size + finished.size

    override val instance: InstanceApi = object : InstanceApi by fake.instance {
        override suspend fun followMove(card: InstanceCardState.Moved): MoveResult {
            followed += card
            return if (replaced) MoveResult.DONE else fake.instance.followMove(card)
        }

        override suspend fun finishMove(move: io.silencelen.andvari.core.app.UnfinishedMove): MoveResult {
            finished += move
            return fake.instance.finishMove(move)
        }

        override suspend fun acceptKindChange(card: InstanceCardState.KindChanged): PlainResult {
            accepted += card
            return PlainResult.DONE
        }

        override fun kindChangeNotNow(card: InstanceCardState.KindChanged) {
            notNow += card
        }

        override fun forgetServerCheck(instance: InstanceSnapshot): ForgetServerCheck? = null

        override fun forgetServerAtNewAddressCheck(card: InstanceCardState.Moved): ForgetServerCheck? = null

        override suspend fun forgetServer(instance: InstanceSnapshot): PlainResult {
            forgot += instance
            onForget()
            return PlainResult.DONE
        }

        override suspend fun forgetServerAtNewAddress(card: InstanceCardState.Moved): PlainResult {
            forgotOther += card
            onForget()
            return PlainResult.DONE
        }
    }

    private var lastIn: AppSnapshot? = null
    private var lastLink: OpenedInvite? = null
    private var lastBusy = false
    private var lastOut: AppSnapshot? = null

    override val snapshot: AppSnapshot
        get() {
            val s = fake.snapshot
            if (!replaced && !busy) return s
            val held = lastOut
            if (held != null && lastIn === s && lastLink === link && lastBusy == busy) return held
            val a = s.account
            val account = if (replaced && a != null) withOpened(a, link) else a
            val out = AppSnapshot(s.phase, s.entry, s.locked, account, s.instance, s.oldData, s.busy || busy)
            lastIn = s
            lastLink = link
            lastBusy = busy
            lastOut = out
            return out
        }

    private fun withOpened(a: AccountSnapshot, o: OpenedInvite?) = AccountSnapshot(
        email = a.email,
        accountId = a.accountId,
        operatorAccount = a.operatorAccount,
        serverStopped = a.serverStopped,
        prompts = a.prompts,
        vaults = a.vaults,
        contacts = a.contacts,
        comparing = a.comparing,
        links = a.links,
        opened = o,
        members = a.members,
        shareWarning = a.shareWarning,
        moving = a.moving,
        devices = a.devices,
        deviceLink = a.deviceLink,
        recovery = a.recovery,
        kit = a.kit,
        deletion = a.deletion,
        quickUnlock = a.quickUnlock,
        policy = a.policy,
        twoStep = a.twoStep,
        kitAfterMove = a.kitAfterMove,
        contentRevision = a.contentRevision,
        signedOutByServer = a.signedOutByServer,
        sessionNotConfirmed = a.sessionNotConfirmed,
        endLine = a.endLine,
        inviteNotUsed = a.inviteNotUsed,
        liveUpdates = a.liveUpdates,
        unfinishedMoves = a.unfinishedMoves,
        movesStoredOutside = a.movesStoredOutside,
        signInNotice = a.signInNotice,
        kitDueAtOpening = a.kitDueAtOpening,
        moveNotes = a.moveNotes,
        waitingNotices = a.waitingNotices,
        restoredStop = a.restoredStop,
    )
}

/** The iPhone's model and screens with a link open whose server changed, on a clock the case sets. */
private class ChangedBed {
    val crashes = Crashes()
    val api = ChangedApi(fake(FakeScene.OPENED_SERVER_CHANGED))
    var t = 5_000L
    val m = model(api, crashes, clock = { t })
    val screens = IphoneScreens(m, crashes.scope, {})
    val actions: IphoneActions get() = screens.actions

    /** The link the scene opened, as the engine first showed it. */
    val first: OpenedInvite.ServerChanged = assertIs(api.snapshot.account?.opened, "the bed: a link whose server changed")

    init {
        seen()
    }

    fun seen() {
        api.publish()
        m.onSnapshot(api.snapshot)
    }

    /** The engine shows [o] (null: no link) in place of the link on show, and the model is told; nothing is drawn. */
    fun engineShows(o: OpenedInvite?) {
        api.replaced = true
        api.link = o
        seen()
    }

    /** A link whose server is the first link's, with [card] for its card. */
    fun linkWith(card: InstanceCardState): OpenedInvite.ServerChanged =
        OpenedInvite.ServerChanged(InstanceSnapshot(first.instance.label, card, first.instance.details))

    fun all(list: IphoneRowList = screens.rows): List<IphoneRow> =
        ArrayList<IphoneRow>().also { out -> IphoneForm.walk(list.rows) { out += it } }

    /** The rows of the opened page, in order. */
    fun page(list: IphoneRowList = screens.rows): List<IphoneRow> = all(list).filter { it.id.startsWith(IphoneOpenedRows.ROOT) }

    fun presses(list: IphoneRowList = screens.rows): List<IphoneRow.Press> =
        page(list).filterIsInstance<IphoneRow.Press>().filter { it.id != IphoneOpenedRows.OUT }

    fun pressEnding(end: String, list: IphoneRowList = screens.rows): IphoneRow.Press =
        presses(list).single { it.id.endsWith(end) }

    fun pressHolding(part: String, list: IphoneRowList = screens.rows): IphoneRow.Press =
        presses(list).single { part in it.id }

    /** The page as a list of its own on a form whose taps hold whatever the screen's key is now. */
    fun handList(): IphoneRowList =
        IphoneOpenedRows.page(IphoneForm(m, null, {}, {}), m, "case", { api.snapshot }, actions) { it }

    /** What the link's page draws for its card: every row but the way out. */
    fun card(list: IphoneRowList = screens.rows): List<IphoneRow> {
        val rows = page(list)
        assertEquals(IphoneOpenedRows.OUT, rows.lastOrNull()?.id, "the way out comes last")
        return rows.dropLast(1)
    }
}

/** The opened link's page for a server that changed: the entry screen's card, its presses and its questions. */
class IphoneOpenedServerChangedTest {
    private fun prompt(): TrustGatePrompt =
        assertIs<InstanceCardState.KindChanged>(fake(FakeScene.CARD_KIND_CHANGED).snapshot.instance?.card, "the bed: a gate").gate

    private fun cards(b: ChangedBed): List<Pair<String, InstanceCardState>> {
        val label = b.first.instance.label
        return listOf(
            "withheld" to InstanceCardState.Withheld(),
            "not verified" to InstanceCardState.NotVerified(),
            "update" to InstanceCardState.UpdateAndvari(CopyKey.CARD_MOVED_UPDATE),
            "moved" to InstanceCardState.Moved(label, "https://vault.elsewhere.example", false),
            "moved, pinned there" to InstanceCardState.Moved(label, "https://vault.pinned.example", true),
            "kind changed" to InstanceCardState.KindChanged(prompt(), false),
            "kind changed, put off" to InstanceCardState.KindChanged(prompt(), true),
            "stopped" to InstanceCardState.Stopped(),
            "damaged" to InstanceCardState.Damaged(),
        )
    }

    /** What a row shows, by kind, look, text, style and state, ids aside. */
    private fun shownOf(row: IphoneRow): String = when (row) {
        is IphoneRow.Title -> "title|" + row.small + "|" + row.text.shown()
        is IphoneRow.Line -> "line|" + row.look.name + "|" + row.text.shown()
        is IphoneRow.Press -> "press|" + row.style.name + "|" + row.label.shown() + "|" + row.enabled + "|" + row.busy
        else -> "row|" + row::class.simpleName
    }

    /** The card part of the entry screen's rows for [instance], drawn with [busy]: between the server's gap and the last gap. */
    private fun entryCard(instance: InstanceSnapshot, busy: Boolean = false): List<String> {
        val crashes = Crashes()
        val api = fake(FakeScene.SERVER_CHANGED)
        val m = model(api, crashes)
        val screens = IphoneScreens(m, crashes.scope, {})
        val on = assertIs<EntryScreen.ServerChanged>(api.snapshot.entry, "the bed: the entry screen")
        val screen = EntryScreen.ServerChanged(assertNotNull(on.flow, "the bed: a journey"), instance)
        val snap = AppSnapshot(AppPhase.ENTRY, screen, null, null, instance, api.snapshot.oldData, busy)
        val list = IphoneServerRows.serverChanged(IphoneForm(m, null, {}, {}), "case", { snap }, screens.actions)
        val rows = ArrayList<IphoneRow>().also { out -> IphoneForm.walk(list.rows) { out += it } }
        val from = rows.indexOfFirst { it.id == "serverChanged.instanceGap" }
        val to = rows.indexOfFirst { it.id == "serverChanged.gap" }
        assertTrue(from >= 0 && to > from, "the bed: the entry's card")
        crashes.none()
        return rows.subList(from + 1, to).map { shownOf(it) }
    }

    /** Attack: a card kind left to the not-drawn line, a row missing, out of order, of another text or state. */
    @Test
    fun everyCardIsDrawnAsTheEntryScreenDrawsIt() {
        for ((what, card) in cards(ChangedBed())) {
            val b = ChangedBed()
            val link = b.linkWith(card)
            b.engineShows(link)
            val ids = b.page().map { it.id }
            assertTrue(IphoneOpenedRows.NOT_DRAWN !in ids, "$what: never the not-drawn line")
            assertEquals(ids.size, ids.toSet().size, "$what: no id twice: $ids")
            val drawn = b.card().map { shownOf(it) }
            assertTrue(drawn.isNotEmpty(), "$what: the card is drawn")
            assertEquals(entryCard(link.instance), drawn, "$what: as the entry screen draws it")
            val out = b.press(IphoneOpenedRows.OUT)
            assertEquals(IphoneSentences.key(CopyKey.CANCEL).shown(), out.label.shown(), "$what: the way out unchanged")
            assertEquals(IphonePressStyle.QUIET, out.style, "$what: the way out unchanged")
            b.crashes.none()
        }
        // The link as the engine first opened it is drawn the same way.
        val b = ChangedBed()
        assertEquals(entryCard(b.first.instance), b.card().map { shownOf(it) }, "the scene's own link")
        b.crashes.none()
    }

    private fun ChangedBed.press(id: String): IphoneRow.Press = assertIs(page().single { it.id == id }, id)

    /** Attack: a kept follow or gate press acting on the card the engine put on show after the list was read. */
    @Test
    fun aKeptPressAsksNothingOnceTheEngineShowsAnotherCard() {
        val label = ChangedBed().first.instance.label
        val moved = { InstanceCardState.Moved(label, "https://vault.elsewhere.example", false) }
        val gate = { InstanceCardState.KindChanged(prompt(), false) }
        val cases: List<Triple<String, () -> InstanceCardState, String>> = listOf(
            Triple("follow", moved, ".follow"),
            Triple("not now", gate, ".notNow."),
            Triple("accept", gate, ".accept."),
        )
        for ((what, make, part) in cases) {
            for (next in listOf("another card", "another link of the same card")) {
                val b = ChangedBed()
                b.engineShows(b.linkWith(make()))
                val shown = assertIs<OpenedInvite.ServerChanged>(b.api.snapshot.account?.opened)
                for (list in listOf(b.screens.rows, b.handList())) {
                    val kept = b.pressHolding(part, list)
                    assertTrue(kept.enabled, "$what: the bed: drawn enabled")
                    val other = if (next == "another card") b.linkWith(make()) else OpenedInvite.ServerChanged(shown.instance)
                    b.engineShows(other)
                    kept.tap.press(emptyMap())
                    b.seen()
                    assertEquals(0, b.api.asked(), "$what, $next: nothing asked")
                    b.engineShows(shown)
                }
                b.crashes.none()
            }
        }
        // A link the engine put away under the kept press asks nothing either.
        val b = ChangedBed()
        b.engineShows(b.linkWith(moved()))
        val kept = b.pressEnding(".follow", b.handList())
        b.engineShows(null)
        kept.tap.press(emptyMap())
        b.seen()
        assertEquals(0, b.api.asked(), "the link put away: nothing asked")
        b.crashes.none()
    }

    /** Attack: an id of the card without the link's mark, so that a press drawn for one link finds its row on the next. */
    @Test
    fun everyPressOfTheCardCarriesTheLinksMark() {
        val label = ChangedBed().first.instance.label
        val makes: List<Pair<String, () -> InstanceCardState>> = listOf(
            "moved" to { InstanceCardState.Moved(label, "https://vault.elsewhere.example", false) },
            "moved, pinned there" to { InstanceCardState.Moved(label, "https://vault.pinned.example", true) },
            "kind changed" to { InstanceCardState.KindChanged(prompt(), false) },
            "kind changed, put off" to { InstanceCardState.KindChanged(prompt(), true) },
            "stopped" to { InstanceCardState.Stopped() },
            "damaged" to { InstanceCardState.Damaged() },
        )
        for ((what, make) in makes) {
            val b = ChangedBed()
            val first = b.linkWith(make())
            b.engineShows(first)
            val list = b.handList()
            val mark = IphoneOpenedRows.keyMark(b.m, b.api.snapshot)
            val kept = b.presses(list)
            assertTrue(kept.isNotEmpty(), "$what: the bed: presses")
            for (p in kept) assertTrue(mark in p.id, "$what: the link's mark in ${p.id}")
            for (p in kept) assertTrue(p.enabled, "$what: the bed: ${p.id} enabled")
            // The next link: the same server, the same card object, another link.
            b.engineShows(OpenedInvite.ServerChanged(first.instance))
            val next = IphoneOpenedRows.keyMark(b.m, b.api.snapshot)
            assertFalse(next == mark, "$what: the next link has another mark")
            val ids = b.presses(b.handList()).map { it.id }.toSet()
            for (p in kept) {
                assertFalse(p.id in ids, "$what: ${p.id} finds no row")
                p.tap.press(emptyMap())
                b.seen()
            }
            assertEquals(0, b.api.asked(), "$what: nothing asked")
            assertNull(b.actions.forgetServerAsked, "$what: no question opened")
            assertNull(b.actions.forgetOtherServerAsked, "$what: no question opened")
            b.crashes.none()
        }
    }

    /** Attack: a press of the card enabled while the engine is busy, or the follow and the accept not drawn busy. */
    @Test
    fun whileBusyEveryPressOfTheCardIsOff() {
        for ((what, card) in cards(ChangedBed())) {
            val b = ChangedBed()
            val link = b.linkWith(card)
            b.engineShows(link)
            b.api.busy = true
            b.seen()
            val list = b.handList()
            assertEquals(entryCard(link.instance, busy = true), b.card(list).map { shownOf(it) }, "$what: as the entry screen draws it busy")
            for (p in b.presses(list)) {
                assertFalse(p.enabled, "$what: ${p.id} off")
                p.tap.press(emptyMap())
            }
            if (card is InstanceCardState.Moved && !card.alreadyPinnedThere) assertTrue(b.pressEnding(".follow", list).busy, "$what: the follow drawn busy")
            if (card is InstanceCardState.KindChanged && !card.putOff) assertTrue(b.pressHolding(".accept.", list).busy, "$what: the accept drawn busy")
            b.seen()
            assertEquals(0, b.api.asked(), "$what: nothing asked")
            assertNull(b.actions.forgetServerAsked, "$what: no question opened")
            b.crashes.none()
        }
    }

    /**
     * Attack: a forget question that does not open from this page, a yes before the hold or twice, or a question that
     * outlives a lock, the link put away, or another link on show.
     */
    @Test
    fun theForgetQuestionsOpenForThisLinkOnlyAndActOnce() {
        val hold = IphoneTrustModel.SIGN_OUT_SECOND_YES_HOLD_MS
        // "Forget this server" for a stopped server.
        val b = ChangedBed()
        val stopped = b.linkWith(InstanceCardState.Stopped())
        b.engineShows(stopped)
        b.pressEnding(".forget.forget").tap.press(emptyMap())
        b.seen()
        assertSame(stopped.instance, b.actions.forgetServerAsked?.instance, "the question opens for the link's server")
        val yes = b.pressEnding(".forget.yes")
        assertTrue(yes.enabled, "its yes is drawn")
        yes.tap.press(emptyMap())
        b.seen()
        assertEquals(0, b.api.forgot.size, "not before the hold")
        b.t += hold
        b.pressEnding(".forget.yes").tap.press(emptyMap())
        b.seen()
        assertEquals(listOf(stopped.instance), b.api.forgot, "forgotten once, the link's server")
        b.actions.forgetServerAsked?.let { asked -> b.actions.forgetServer(asked) {} }
        b.seen()
        assertEquals(1, b.api.forgot.size, "once")
        b.crashes.none()

        // "Forget the server at the new address" for a move to an address pinned here.
        val o = ChangedBed()
        val pinned = InstanceCardState.Moved(o.first.instance.label, "https://vault.pinned.example", true)
        o.engineShows(o.linkWith(pinned))
        o.pressEnding(".forgetOther.forget").tap.press(emptyMap())
        o.seen()
        assertSame(pinned, o.actions.forgetOtherServerAsked?.card, "that question opens for the link's card")
        o.t += hold
        o.pressEnding(".forgetOther.yes").tap.press(emptyMap())
        o.seen()
        assertEquals(listOf(pinned), o.api.forgotOther, "forgotten once")
        assertEquals(0, o.api.forgot.size, "never the link's own server")
        o.crashes.none()

        // A lock, the link put away, or another link on show closes each question, and a kept yes asks nothing.
        val ends: List<Pair<String, (ChangedBed, OpenedInvite.ServerChanged) -> Unit>> = listOf(
            "a lock" to { c, _ -> c.actions.lock(); c.seen() },
            "the link put away" to { c, _ -> c.engineShows(null) },
            "another link" to { c, l -> c.engineShows(OpenedInvite.ServerChanged(l.instance)) },
        )
        for ((what, end) in ends) {
            for (other in listOf(false, true)) {
                val c = ChangedBed()
                val card = if (other) InstanceCardState.Moved(c.first.instance.label, "https://vault.pinned.example", true) else InstanceCardState.Stopped()
                val link = c.linkWith(card)
                c.engineShows(link)
                val which = if (other) ".forgetOther" else ".forget"
                c.pressEnding("$which.forget").tap.press(emptyMap())
                c.seen()
                assertTrue(c.actions.forgetServerAsked != null || c.actions.forgetOtherServerAsked != null, "$what: the bed: open")
                c.t += hold
                val kept = c.pressEnding("$which.yes")
                val keptServer = c.actions.forgetServerAsked
                val keptOther = c.actions.forgetOtherServerAsked
                end(c, link)
                assertNull(c.actions.forgetServerAsked, "$what: closed")
                assertNull(c.actions.forgetOtherServerAsked, "$what: closed")
                kept.tap.press(emptyMap())
                keptServer?.let { c.actions.forgetServer(it) {} }
                keptOther?.let { c.actions.forgetOtherServer(it) {} }
                c.seen()
                assertEquals(0, c.api.asked(), "$what: nothing forgotten")
                c.crashes.none()
            }
        }
    }

    /** Attack: a row of the old card left on the page after the engine followed the move or forgot the server. */
    @Test
    fun afterTheEngineActedThePageDrawsItsNewPicture() {
        // The move followed through the engine's fake.
        val b = ChangedBed()
        assertIs<InstanceCardState.Moved>(b.first.instance.card, "the bed: a move")
        val old = b.presses().map { it.id } + b.card().map { it.id }
        b.pressEnding(".follow").tap.press(emptyMap())
        b.seen()
        assertEquals(1, b.api.followed.size, "followed once")
        val after = b.page().map { it.id }
        for (id in old) assertFalse(id in after, "no row of the old card: $id")
        when (val now = b.api.snapshot.account?.opened) {
            null -> assertTrue(after.isEmpty(), "no link: no page")
            is OpenedInvite.ServerChanged -> assertEquals(entryCard(now.instance), b.card().map { shownOf(it) }, "the new card")
            else -> assertTrue(IphoneOpenedRows.OUT in after, "another kind of link: its page")
        }
        b.crashes.none()

        // The server forgotten, and the engine put the link away or showed another kind of link.
        for (next in listOf("no link", "another kind")) {
            val c = ChangedBed()
            val link = c.linkWith(InstanceCardState.Damaged())
            c.engineShows(link)
            val connect = fake(FakeScene.OPENED_CONNECT).snapshot.account?.opened
            c.api.onForget = { c.api.link = if (next == "no link") null else connect }
            c.pressEnding(".forget.forget").tap.press(emptyMap())
            c.seen()
            c.t += IphoneTrustModel.SIGN_OUT_SECOND_YES_HOLD_MS
            val oldIds = c.page().map { it.id }.filter { it != IphoneOpenedRows.OUT }
            c.pressEnding(".forget.yes").tap.press(emptyMap())
            c.seen()
            assertEquals(1, c.api.forgot.size, "$next: forgotten once")
            val ids = c.page().map { it.id }
            for (id in oldIds) assertFalse(id in ids, "$next: no row of the old card: $id")
            if (next == "no link") assertTrue(ids.isEmpty(), "no link: no page") else assertTrue(IphoneOpenedRows.QUESTION in ids, "another kind: its page")
            assertNull(c.actions.forgetServerAsked, "$next: nothing of the question is left")
            c.crashes.none()
        }
    }
}
