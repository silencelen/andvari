package io.silencelen.andvari.core.iphone

import io.silencelen.andvari.core.app.ActionResult
import io.silencelen.andvari.core.app.AppApi
import io.silencelen.andvari.core.app.AppPhase
import io.silencelen.andvari.core.app.AppSnapshot
import io.silencelen.andvari.core.app.InstanceApi
import io.silencelen.andvari.core.app.InstanceCardState
import io.silencelen.andvari.core.app.InstanceSnapshot
import io.silencelen.andvari.core.app.LoginInput
import io.silencelen.andvari.core.app.MoveResult
import io.silencelen.andvari.core.app.PlainResult
import io.silencelen.andvari.core.app.fake.FakeAppApi
import io.silencelen.andvari.core.app.fake.FakeScene
import io.silencelen.andvari.core.app.fake.FakeScenes
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

/**
 * The engine's fake, keeping every card a follow, an accepted change of kind or a "not now" is asked for. The model reads
 * [shown] as the engine's snapshot: the fake's own pictures reach it only when a case hands them ([PressBed.seen]), and a
 * case can hand one of its own.
 */
private class PressRecorder(val fake: FakeAppApi) : AppApi by fake {
    val moves = ArrayList<InstanceCardState.Moved>()
    val finishes = ArrayList<io.silencelen.andvari.core.app.UnfinishedMove>()
    val accepted = ArrayList<InstanceCardState.KindChanged>()
    val notNow = ArrayList<InstanceCardState.KindChanged>()
    val shown = MutableStateFlow(fake.snapshot)

    override val snapshots: StateFlow<AppSnapshot> = shown
    override val snapshot: AppSnapshot get() = shown.value

    override val instance: InstanceApi = object : InstanceApi by fake.instance {
        override suspend fun followMove(card: InstanceCardState.Moved): MoveResult {
            moves += card
            return fake.instance.followMove(card)
        }

        override suspend fun finishMove(move: io.silencelen.andvari.core.app.UnfinishedMove): MoveResult {
            finishes += move
            return fake.instance.finishMove(move)
        }

        override suspend fun acceptKindChange(card: InstanceCardState.KindChanged): PlainResult {
            accepted += card
            return fake.instance.acceptKindChange(card)
        }

        override fun kindChangeNotNow(card: InstanceCardState.KindChanged) {
            notNow += card
            fake.instance.kindChangeNotNow(card)
        }
    }

    fun asked(): Int = moves.size + accepted.size + notNow.size
}

/** The iPhone's model and screens over an open vault whose server's card is [scene]'s, keeping every part told changed. */
private class PressBed(scene: FakeScene) {
    val crashes = Crashes()
    val fake = fake(scene)
    val api = PressRecorder(fake)
    val m = model(api, crashes)
    val parts = ArrayList<IphoneScreenPart>()
    val screens = IphoneScreens(m, crashes.scope, { parts += it })
    val actions: IphoneActions get() = screens.actions

    /** The fake's newest picture, handed to the model. */
    fun seen() {
        api.shown.value = fake.snapshot
        m.onSnapshot(api.shown.value)
    }

    /** The snapshot on show with its card replaced by [card] and its busy set to [busy], handed as the engine's. */
    fun hand(card: InstanceCardState, busy: Boolean = false) {
        val s = api.snapshot
        val i = assertNotNull(s.instance, "the bed: a server")
        api.shown.value = AppSnapshot(s.phase, s.entry, s.locked, s.account, InstanceSnapshot(i.label, card, i.details), s.oldData, busy)
    }

    /** The snapshot on show, said busy, with the same card object. */
    fun busy() {
        val s = api.snapshot
        api.shown.value = AppSnapshot(s.phase, s.entry, s.locked, s.account, s.instance, s.oldData, true)
    }

    fun card(): InstanceCardState = assertNotNull(api.snapshot.instance, "the bed: a server").card

    fun all(): List<IphoneRow> = ArrayList<IphoneRow>().also { out -> IphoneForm.walk(screens.rows.rows) { out += it } }

    fun ids(): List<String> = all().map { it.id }.filter { !it.startsWith("frame.") }

    fun cardIds(): List<String> = ids().filter { it.startsWith(CARD) }

    inline fun <reified T : IphoneRow> row(id: String): T = assertIs<T>(all().single { it.id == id }, id)

    /** The one press whose id starts with [prefix], or null. */
    fun pressOf(prefix: String): IphoneRow.Press? =
        all().filterIsInstance<IphoneRow.Press>().filter { it.id.startsWith(prefix) }.let { assertTrue(it.size <= 1, "$prefix: once at most"); it.singleOrNull() }

    fun bare(): Boolean = IphoneVaultRows.shows(m.placeOf(api.snapshot), api.snapshot) && ids().contains(IphoneVaultRows.SEARCH)

    fun unlock() {
        m.run({ unlock(assertNotNull(snapshot.locked), FakeScenes.PASSWORD) })
        seen()
        assertEquals(AppPhase.UNLOCKED, api.snapshot.phase, "the bed: opened")
    }

    /** An item of the open vault: the first one there, else one saved for the case. */
    fun itemId(): String {
        m.contentState.value?.items?.firstOrNull()?.let { return it.itemId }
        val content = assertNotNull(fake.fakeContent, "the bed: the vault is open")
        val saved = runBlocking { content.saveLogin(null, LoginInput("kept", "me", "", listOf("https://kept.test"), "", "", false), null) }
        assertEquals(ActionResult.Ok, saved, "the bed: an item, sent")
        return assertNotNull(m.contentState.value?.items?.firstOrNull(), "the bed: an item").itemId
    }

    companion object {
        const val CARD = "vault.card."
        const val LINE = "vault.card.line"
        const val NOT_DRAWN = "vault.card.notDrawn"
        const val FOLLOW = "vault.card.follow."
        const val PUT_OFF = "vault.card.putOff"
        const val ANSWER_NOW = "vault.card.answerNow"
        const val GATE = "vault.card.gate"
        const val NOT_NOW = "vault.card.notNow."
        const val ACCEPT = "vault.card.accept."

        /** The presses this list's card draws for a move and for a change of kind. */
        val PRESSES = listOf(FOLLOW, ANSWER_NOW, NOT_NOW, ACCEPT)
    }
}

/** The presses of a moved server and of a server whose kind changed, on the card above the open vault's list. */
class IphoneListCardPressesTest {
    private fun noPressOfTheCard(ids: List<String>, what: String) {
        for (p in PressBed.PRESSES) assertTrue(ids.none { it.startsWith(p) }, "$what: no $p: $ids")
    }

    /** Attack: a move on the bare list has no follow, a follow of another style, or one that asks twice or another card. */
    @Test
    fun aMovedCardOnTheBareListFollowsOnceWithItsCard() {
        val b = PressBed(FakeScene.CARD_MOVED)
        assertTrue(b.bare(), "the bed: the bare list")
        val card = assertIs<InstanceCardState.Moved>(b.card(), "the bed: a move")
        assertFalse(card.alreadyPinnedThere, "the bed: free to follow")
        val follow = assertNotNull(b.pressOf(PressBed.FOLLOW), "the follow")
        assertEquals(IphonePlaceholder.FOLLOW_MOVE, assertIs<IphoneText.Ph>(follow.label).placeholder, "the follow's label")
        assertEquals(IphonePressStyle.MAIN, follow.style, "a main press")
        assertTrue(follow.enabled, "enabled")
        assertFalse(b.ids().contains(PressBed.NOT_DRAWN), "no quiet line: ${b.ids()}")
        assertEquals(listOf(PressBed.LINE, follow.id), b.cardIds(), "the card's rows")
        assertEquals(0, b.api.asked(), "drawing asks nothing")

        follow.tap.press(emptyMap())
        assertEquals(1, b.api.moves.size, "one follow")
        assertSame(card, b.api.moves.single(), "with the card drawn")
        assertEquals(1, b.api.asked(), "nothing else asked")
        b.crashes.none()
    }

    /** Attack: the follow acts while the engine is busy. */
    @Test
    fun theFollowWaitsWhileTheEngineIsBusy() {
        val b = PressBed(FakeScene.CARD_MOVED)
        val card = assertIs<InstanceCardState.Moved>(b.card(), "the bed: a move")
        b.busy()
        assertSame(card, b.card(), "the bed: the same card")
        val follow = assertNotNull(b.pressOf(PressBed.FOLLOW), "the follow")
        assertFalse(follow.enabled, "not enabled while busy")
        follow.tap.press(emptyMap())
        assertEquals(0, b.api.asked(), "a tap asks nothing")
        b.crashes.none()
    }

    /** Attack: a follow read for one card follows another card the engine put in its place. */
    @Test
    fun aFollowReadForOneCardFollowsNoOther() {
        val b = PressBed(FakeScene.CARD_MOVED)
        val card = assertIs<InstanceCardState.Moved>(b.card(), "the bed: a move")
        val kept = assertNotNull(b.pressOf(PressBed.FOLLOW), "the follow")
        assertTrue(kept.enabled, "the bed: enabled")
        val other = InstanceCardState.Moved(card.from, card.toOrigin, false)
        b.hand(other)
        assertTrue(other !== card, "the bed: another object")

        kept.tap.press(emptyMap())
        assertEquals(0, b.api.asked(), "the kept press asks nothing")

        val next = assertNotNull(b.pressOf(PressBed.FOLLOW), "the next follow")
        assertTrue(next.enabled, "the next list's press is enabled")
        next.tap.press(emptyMap())
        assertSame(other, b.api.moves.single(), "the press read for the new card follows the new card")
        b.crashes.none()
    }

    /** Attack: the gate of a changed kind on the bare list is missing a part, asks on drawing, or asks twice or another card. */
    @Test
    fun aChangedKindOnTheBareListDrawsItsGate() {
        for (accept in listOf(true, false)) {
            val b = PressBed(FakeScene.CARD_KIND_CHANGED)
            assertTrue(b.bare(), "the bed: the bare list")
            val card = assertIs<InstanceCardState.KindChanged>(b.card(), "the bed: a changed kind")
            assertFalse(card.putOff, "the bed: not put off")
            val ids = b.cardIds()
            assertTrue(ids.any { it.startsWith(PressBed.GATE) }, "the gate's body: $ids")
            assertFalse(ids.contains(PressBed.NOT_DRAWN), "no quiet line: $ids")
            assertFalse(ids.contains(PressBed.PUT_OFF) || ids.contains(PressBed.ANSWER_NOW), "not put off: $ids")
            val notNow = assertNotNull(b.pressOf(PressBed.NOT_NOW), "not now: $ids")
            val yes = assertNotNull(b.pressOf(PressBed.ACCEPT), "accept: $ids")
            assertEquals(IphonePressStyle.SECOND, notNow.style)
            assertEquals(IphonePressStyle.MAIN, yes.style)
            assertTrue(notNow.enabled && yes.enabled, "enabled")
            assertTrue(ids.indexOf(yes.id) > ids.indexOf(notNow.id) && ids.indexOf(notNow.id) > ids.indexOfLast { it.startsWith(PressBed.GATE) }, "the order: $ids")
            assertEquals(0, b.api.asked(), "drawing asks nothing")

            if (accept) {
                yes.tap.press(emptyMap())
                assertSame(card, b.api.accepted.single(), "one accept, with the card drawn")
            } else {
                notNow.tap.press(emptyMap())
                assertSame(card, b.api.notNow.single(), "one not now, with the card drawn")
            }
            assertEquals(1, b.api.asked(), "nothing else asked")
            b.crashes.none()
        }
    }

    /** Attack: answer-now asks the engine, leaves the list as it was, or stays open for a later put-off card or opening. */
    @Test
    fun answerNowOpensTheGateUntilTheCardOrTheOpeningChanges() {
        val b = PressBed(FakeScene.CARD_KIND_CHANGE_PUT_OFF)
        assertTrue(b.bare(), "the bed: the bare list")
        assertTrue(assertIs<InstanceCardState.KindChanged>(b.card(), "the bed: a changed kind").putOff, "the bed: put off")
        fun closed(what: String) {
            val ids = b.cardIds()
            assertTrue(ids.contains(PressBed.PUT_OFF), "$what: the put-off line: $ids")
            val answer = b.row<IphoneRow.Press>(PressBed.ANSWER_NOW)
            assertEquals(IphonePressStyle.QUIET, answer.style, "$what: a quiet press")
            assertTrue(answer.enabled, "$what: enabled")
            assertTrue(ids.none { it.startsWith(PressBed.NOT_NOW) || it.startsWith(PressBed.ACCEPT) || it.startsWith(PressBed.GATE) }, "$what: the gate closed: $ids")
        }
        fun open(what: String) {
            val ids = b.cardIds()
            assertFalse(ids.contains(PressBed.PUT_OFF) || ids.contains(PressBed.ANSWER_NOW), "$what: no put-off line: $ids")
            assertNotNull(b.pressOf(PressBed.NOT_NOW), "$what: not now: $ids")
            assertNotNull(b.pressOf(PressBed.ACCEPT), "$what: accept: $ids")
        }
        closed("put off")

        // The tap is pressed on the row itself: no picture of the engine is handed between the tap and the next read.
        val before = b.api.snapshot
        b.parts.clear()
        b.row<IphoneRow.Press>(PressBed.ANSWER_NOW).tap.press(emptyMap())
        assertEquals(0, b.api.asked(), "answer now asks nothing")
        assertSame(before, b.api.snapshot, "no new picture")
        assertTrue(IphoneScreenPart.FORM in b.parts, "the page is told to draw again: ${b.parts}")
        assertFalse(IphoneScreenPart.SNAPSHOT in b.parts, "not by a picture: ${b.parts}")
        open("answered now")

        assertNotNull(b.pressOf(PressBed.NOT_NOW)).tap.press(emptyMap())
        assertEquals(1, b.api.notNow.size, "one not now")
        b.seen()
        assertTrue(assertIs<InstanceCardState.KindChanged>(b.card(), "the bed: still a changed kind").putOff, "the bed: put off again")
        closed("after not now")

        // A card that stops being a put-off change of kind lets the answer go, with no tap between.
        b.row<IphoneRow.Press>(PressBed.ANSWER_NOW).tap.press(emptyMap())
        open("answered again")
        b.fake.script.cardOk()
        b.seen()
        assertFalse(b.card() is InstanceCardState.KindChanged, "the bed: the change gone")
        b.fake.script.cardKindChanged()
        b.seen()
        assertTrue(assertIs<InstanceCardState.KindChanged>(b.card(), "the bed: a changed kind again").putOff, "the bed: put off")
        closed("a later put-off card")

        // A lock and an unlock let it go too.
        b.row<IphoneRow.Press>(PressBed.ANSWER_NOW).tap.press(emptyMap())
        open("answered before the lock")
        b.m.lock()
        b.seen()
        assertTrue(b.ids().none { it.startsWith(PressBed.CARD) }, "locked: no card")
        b.unlock()
        val after = assertIs<InstanceCardState.KindChanged>(b.card(), "the bed: a changed kind after the unlock")
        b.fake.instance.kindChangeNotNow(after)
        b.seen()
        assertTrue(assertIs<InstanceCardState.KindChanged>(b.card()).putOff, "the bed: put off by the engine")
        closed("after a lock and an unlock")
        b.crashes.none()
    }

    /** Attack: a page over the list loses a press of the card's move or of its changed kind, or draws a quiet line. */
    @Test
    fun aPageOverTheListDrawsThePressesOfTheCard() {
        val scenes = listOf(FakeScene.CARD_MOVED, FakeScene.CARD_KIND_CHANGED, FakeScene.CARD_KIND_CHANGE_PUT_OFF)
        val pages = listOf<Pair<String, (PressBed) -> Unit>>(
            "an item's page" to { b ->
                b.actions.openItem(b.itemId())
                assertNotNull(b.m.itemOnShow.value, "the bed: the item's page")
            },
            "Settings" to { b ->
                b.actions.openSettings()
                assertTrue(b.m.settingsOnShow(), "the bed: Settings")
            },
        )
        for (scene in scenes) {
            for ((what, away) in pages) {
                val b = PressBed(scene)
                assertTrue(b.bare(), "$scene: the bed: the bare list")
                val onList = b.all().filter { it.id.startsWith(PressBed.CARD) }.map { r -> r.id to (r as? IphoneRow.Press)?.enabled }
                assertTrue(onList.any { it.second == true }, "$scene: the bed: a press on the list")
                away(b)
                val ids = b.ids()
                assertEquals(onList, b.all().filter { it.id.startsWith(PressBed.CARD) }.map { r -> r.id to (r as? IphoneRow.Press)?.enabled }, "$scene $what: the card's rows and presses as on the list")
                assertFalse(ids.contains(PressBed.NOT_DRAWN), "$scene $what: no quiet line: $ids")
                when (val card = b.card()) {
                    is InstanceCardState.Moved -> assertTrue(ids.contains(PressBed.LINE), "$scene $what: the card's line: $ids")
                    is InstanceCardState.KindChanged -> if (card.putOff) assertTrue(ids.contains(PressBed.PUT_OFF), "$scene $what: the put-off line: $ids")
                    else -> error("$scene: the bed: another card")
                }
                assertEquals(0, b.api.asked(), "$scene $what: nothing asked")
                b.crashes.none()
            }
        }
    }

    /**
     * Attack: a move to an address this device already holds gains a follow or a gate, or loses its lines; its two forget
     * questions are drawn in place of the quiet line ([IphoneListCardMovedHeldTest]).
     */
    @Test
    fun aMoveNotFollowedKeepsItsLinesAndDrawsNoFollow() {
        val b = PressBed(FakeScene.CARD_MOVE_ALREADY_PINNED)
        assertTrue(b.bare(), "the bed: the bare list")
        assertTrue(assertIs<InstanceCardState.Moved>(b.card(), "the bed: a move").alreadyPinnedThere, "the bed: held already")
        assertEquals(listOf(PressBed.LINE, "vault.card.title", "vault.card.body", "vault.card.forgetOther.forget", "vault.card.forget.forget"), b.cardIds())
        noPressOfTheCard(b.ids(), "held already")
        b.crashes.none()
    }
}
