package io.silencelen.andvari.core.iphone

import io.silencelen.andvari.core.app.AppApi
import io.silencelen.andvari.core.app.AppPhase
import io.silencelen.andvari.core.app.AppSnapshot
import io.silencelen.andvari.core.app.CopyKey
import io.silencelen.andvari.core.app.EntryScreen
import io.silencelen.andvari.core.app.ForgetServerCheck
import io.silencelen.andvari.core.app.InstanceApi
import io.silencelen.andvari.core.app.InstanceCardState
import io.silencelen.andvari.core.app.InstanceSnapshot
import io.silencelen.andvari.core.app.PlainResult
import io.silencelen.andvari.core.app.fake.FakeScene
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

/**
 * The engine's fake, keeping every forgetting asked of it; its check is the stand-in [standIn] where [useStandIn], its
 * answer [answer] where set (the fake is then not asked), and [over] is the snapshot read instead of the fake's where set.
 */
private class ForgetRecorder(val inner: FaultyEngine) : AppApi by inner {
    val plain = ArrayList<InstanceSnapshot>()
    val confirmed = ArrayList<ForgetServerCheck>()
    var useStandIn = false
    var standIn: ForgetServerCheck? = null
    var answer: PlainResult? = null

    /** Called as the engine answers, before the answer is handed back. */
    var onAnswer: () -> Unit = {}
    var over: AppSnapshot? = null

    override val snapshot: AppSnapshot get() = over ?: inner.snapshot

    override val instance: InstanceApi = object : InstanceApi by inner.instance {
        override suspend fun forgetServer(instance: InstanceSnapshot): PlainResult {
            plain += instance
            val r = answer ?: inner.instance.forgetServer(instance)
            onAnswer()
            return r
        }

        override suspend fun forgetServerConfirmed(check: ForgetServerCheck): PlainResult {
            confirmed += check
            val r = answer ?: inner.instance.forgetServerConfirmed(check)
            onAnswer()
            return r
        }

        override suspend fun forgetServerAtNewAddress(card: InstanceCardState.Moved): PlainResult {
            other += card
            onAnswer()
            return otherAnswer
        }

        override fun forgetServerCheck(instance: InstanceSnapshot): ForgetServerCheck? =
            if (useStandIn) standIn else inner.instance.forgetServerCheck(instance)
    }

    /** Every card the server at a move's new address was asked to be forgotten for, and the answer given. */
    val other = ArrayList<InstanceCardState.Moved>()
    var otherAnswer: PlainResult = PlainResult.DONE
}

/** The iPhone's model and screens over a server whose copy is stopped, on a clock the case sets. */
private class ForgetBed(scene: FakeScene = FakeScene.SERVER_STOPPED) {
    val crashes = Crashes()
    val faulty = FaultyEngine(fake(scene))
    val api = ForgetRecorder(faulty)
    var t = 5_000L
    val m = model(api, crashes, clock = { t })
    val screens = IphoneScreens(m, crashes.scope, {})
    val actions: IphoneActions get() = screens.actions

    /** The snapshot the hand-built list reads; null reads the engine's. */
    var set: AppSnapshot? = null
    val now: () -> AppSnapshot = { set ?: api.snapshot }
    val form = IphoneForm(m, null, {}, {})

    fun seen() = m.onSnapshot(api.snapshot)

    fun shown(): EntryScreen.ServerChanged = assertIs(api.snapshot.entry, "the bed: the screen of a changed server is on show")

    fun list(): IphoneRowList = IphoneServerRows.serverChanged(form, "case", now, actions)

    fun all(list: IphoneRowList): List<IphoneRow> = ArrayList<IphoneRow>().also { out -> IphoneForm.walk(list.rows) { out += it } }

    fun ids(list: IphoneRowList = list()): List<String> = all(list).map { it.id }.filter { !it.startsWith("frame.") }

    inline fun <reified T : IphoneRow> row(id: String, list: IphoneRowList = list()): T = assertIs<T>(all(list).single { it.id == id }, id)

    fun press(id: String) = row<IphoneRow.Press>(id).tap.press(emptyMap())

    fun asked(): Int = api.plain.size + api.confirmed.size

    fun open() {
        press(FORGET)
        assertNotNull(actions.forgetServerAsked, "the bed: the question is open")
    }

    /** The screen on show again as a new object, or with [instance] in place of its own, as the engine and the list read it. */
    fun screenAnew(instance: InstanceSnapshot = shown().instance, busy: Boolean = false): AppSnapshot {
        val s = api.snapshot
        val screen = EntryScreen.ServerChanged(assertNotNull(shown().flow, "the bed: a journey"), instance)
        val snap = AppSnapshot(AppPhase.ENTRY, screen, null, null, instance, s.oldData, busy)
        api.over = snap
        set = snap
        return snap
    }

    /** The screen on show again with [card] in place of its own card, as the engine and the list read it; the screen's instance. */
    fun withCard(card: InstanceCardState, busy: Boolean = false): InstanceSnapshot {
        val on = shown().instance
        val inst = InstanceSnapshot(on.label, card, on.details)
        screenAnew(inst, busy)
        return inst
    }

    /** A move to an address this device already pins. */
    fun pinnedMove(): InstanceCardState.Moved = InstanceCardState.Moved(shown().instance.label, "https://vault.pinned.example", true)

    companion object {
        const val INSTANCE = "serverChanged.instance"
        const val ORIGIN = "serverChanged.origin"
        const val SELF_NAMED = "serverChanged.selfNamed"
        const val INSTANCE_GAP = "serverChanged.instanceGap"
        const val CARD_LINE = "serverChanged.card.line"
        const val CARD_TITLE = "serverChanged.card.title"
        const val CARD_BODY = "serverChanged.card.body"
        const val OTHER = "serverChanged.forgetOther.forget"
        const val OTHER_TITLE = "serverChanged.forgetOther.title"
        const val OTHER_ORIGIN = "serverChanged.forgetOther.origin"
        const val OTHER_YES = "serverChanged.forgetOther.yes"
        const val OTHER_CANCEL = "serverChanged.forgetOther.cancel"
        const val GAP = "serverChanged.gap"
        const val BACK = "serverChanged.back"
        const val FORGET = "serverChanged.forget.forget"
        const val TITLE = "serverChanged.forget.title"
        const val NAME = "serverChanged.forget.name"
        const val Q_ORIGIN = "serverChanged.forget.origin"
        const val LINE = "serverChanged.forget.line."
        const val YES = "serverChanged.forget.yes"
        const val CANCEL = "serverChanged.forget.cancel"
        const val NOT_DRAWN = "serverChanged.forget.notDrawn"
        const val HOLD = IphoneTrustModel.SIGN_OUT_SECOND_YES_HOLD_MS

        /** A check that needs the person's confirmation; [open]: a backup file could be made now. */
        fun confirming(open: Boolean = false) = ForgetServerCheck("https://stopped.example", true, 3, open)

        fun nothingToConfirm() = ForgetServerCheck("https://stopped.example", false, 0, false)
    }
}

/**
 * "Forget this server" on the stopped server's card: the press opens the question and asks nothing; the yes waits a
 * second from the state on show, takes the engine's road (the confirmed forgetting where the check needs it), never
 * where a backup could still be made, and never for a server other than the one on show.
 */
class IphoneForgetServerTest {
    private fun nameIds(b: ForgetBed): List<String> {
        val label = b.shown().instance.label
        val ids = ArrayList<String>()
        if (label.name.isNotEmpty()) ids += ForgetBed.INSTANCE
        ids += ForgetBed.ORIGIN
        if (label.selfNamed) ids += ForgetBed.SELF_NAMED
        return ids
    }

    private fun questionHead() = listOf(ForgetBed.TITLE, ForgetBed.NAME, ForgetBed.Q_ORIGIN)

    /** Attack: the stop left to the not-drawn line, a row missing or twice, or the forget press asking the engine to forget. */
    @Test
    fun theStoppedCardDrawsItsLineAndOnePressThatOnlyOpens() {
        val b = ForgetBed()
        assertIs<InstanceCardState.Stopped>(b.shown().instance.card, "the bed: a stopped card")
        assertTrue(IphoneServerRows.serverChangedDrawn(b.shown()), "the stop is drawn here")
        val l = b.list()
        val ids = b.ids(l)
        assertEquals(ids.size, ids.toSet().size, "no id twice: $ids")
        assertEquals(nameIds(b) + ForgetBed.INSTANCE_GAP + ForgetBed.CARD_LINE + ForgetBed.FORGET + ForgetBed.GAP + ForgetBed.BACK, ids, "the rows in order")
        val line = b.row<IphoneRow.Line>(ForgetBed.CARD_LINE, l)
        assertEquals(IphoneText.of(CopyKey.CARD_FORK).shown(), line.text.shown(), "the card's line")
        assertEquals(IphoneLineLook.ERROR, line.look, "in the error look")
        val forget = b.row<IphoneRow.Press>(ForgetBed.FORGET, l)
        assertEquals(IphoneText.of(CopyKey.FORGET_THIS_SERVER).shown(), forget.label.shown(), "the press's label")
        assertEquals(IphonePressStyle.SECOND, forget.style, "the second style")
        assertTrue(forget.enabled, "enabled")
        assertEquals(b.ids(b.screens.rows).filter { it.startsWith("serverChanged.") }, b.ids(b.screens.rows), "the screen's own list draws it")
        b.faulty.asked.clear()
        forget.tap.press(emptyMap())
        assertNotNull(b.actions.forgetServerAsked, "the question opened")
        assertEquals(0, b.asked(), "nothing forgotten")
        assertTrue(b.faulty.asked.all { it == "forgetServerCheck" }, "only the check read: ${b.faulty.asked}")
        assertSame(b.shown(), b.api.snapshot.entry, "the screen stays")
        b.crashes.none()
    }

    /** Attack: a line drawn with nothing to confirm, a yes before the second, twice on a double tap, or the confirmed road taken. */
    @Test
    fun nothingToConfirmAsksThePlainForgettingOnceAfterTheHold() {
        val b = ForgetBed()
        val instance = b.shown().instance
        b.open()
        assertFalse(b.actions.forgetServerAsked?.check?.needsConfirmation == true, "the bed: nothing to confirm")
        val l = b.list()
        val ids = b.ids(l)
        assertEquals(nameIds(b) + ForgetBed.INSTANCE_GAP + ForgetBed.CARD_LINE + questionHead() + ForgetBed.YES + ForgetBed.CANCEL + ForgetBed.GAP + ForgetBed.BACK, ids, "the open question's rows")
        assertEquals(IphoneText.of(CopyKey.FORGET_THIS_SERVER).shown(), b.row<IphoneRow.Title>(ForgetBed.TITLE, l).text.shown(), "the title")
        val label = instance.label
        assertEquals(label.name.ifEmpty { label.origin }, b.row<IphoneRow.Line>(ForgetBed.NAME, l).text.shown(), "the name, else the address")
        assertEquals(IphoneLineLook.MONO, b.row<IphoneRow.Line>(ForgetBed.Q_ORIGIN, l).look, "the address, mono")
        val yes = b.row<IphoneRow.Press>(ForgetBed.YES, l)
        assertEquals(IphoneText.of(CopyKey.FORGET_THIS_SERVER).shown(), yes.label.shown(), "the yes's label")
        assertTrue(yes.enabled, "the yes enabled")
        assertEquals(IphoneText.of(CopyKey.CANCEL).shown(), b.row<IphoneRow.Press>(ForgetBed.CANCEL, l).label.shown(), "the cancel's label")
        repeat(5) { b.press(ForgetBed.YES) }
        b.t += ForgetBed.HOLD - 1
        b.press(ForgetBed.YES)
        assertEquals(0, b.asked(), "before the second: nothing asked")
        b.t += 1
        val kept = b.row<IphoneRow.Press>(ForgetBed.YES)
        kept.tap.press(emptyMap())
        kept.tap.press(emptyMap())
        b.seen()
        assertEquals(1, b.api.plain.size, "the plain forgetting once")
        assertSame(instance, b.api.plain.single(), "for the instance on show")
        assertTrue(b.api.confirmed.isEmpty(), "not the confirmed one")
        b.crashes.none()
    }

    /** Attack: the lines out of the engine's order or look, the plain road taken, another check confirmed, or twice. */
    @Test
    fun aCheckThatNeedsConfirmationIsConfirmedOnceAfterTheHold() {
        val b = ForgetBed()
        val check = ForgetBed.confirming()
        b.api.useStandIn = true
        b.api.standIn = check
        b.api.answer = PlainResult.DONE
        b.open()
        val l = b.list()
        val lines = listOfNotNull(check.restoredLine, check.countLine)
        assertEquals(2, lines.size, "the bed: two lines")
        val lineIds = lines.indices.map { ForgetBed.LINE + (it + 1) }
        assertEquals(nameIds(b) + ForgetBed.INSTANCE_GAP + ForgetBed.CARD_LINE + questionHead() + lineIds + ForgetBed.YES + ForgetBed.CANCEL + ForgetBed.GAP + ForgetBed.BACK, b.ids(l), "the rows")
        lines.forEachIndexed { i, line ->
            val row = b.row<IphoneRow.Line>(lineIds[i], l)
            assertEquals(IphoneText.of(line).shown(), row.text.shown(), "line ${i + 1}")
            assertEquals(IphoneLineLook.ERROR, row.look, "line ${i + 1}: the error look")
        }
        b.press(ForgetBed.YES)
        assertEquals(0, b.asked(), "before the second: nothing asked")
        b.t += ForgetBed.HOLD
        val kept = b.row<IphoneRow.Press>(ForgetBed.YES)
        kept.tap.press(emptyMap())
        kept.tap.press(emptyMap())
        assertEquals(1, b.api.confirmed.size, "confirmed once")
        assertSame(check, b.api.confirmed.single(), "that check")
        assertTrue(b.api.plain.isEmpty(), "not the plain forgetting")
        b.crashes.none()
    }

    /** Attack: an enabled yes, or any press that forgets, where a backup file could still be made. */
    @Test
    fun aCheckThatOffersABackupHasNoYes() {
        val b = ForgetBed()
        val check = ForgetBed.confirming(open = true)
        assertTrue(check.backupOffered, "the bed: a backup offered")
        b.api.useStandIn = true
        b.api.standIn = check
        b.api.answer = PlainResult.DONE
        b.open()
        val l = b.list()
        val lineIds = listOf(ForgetBed.LINE + 1, ForgetBed.LINE + 2)
        assertEquals(nameIds(b) + ForgetBed.INSTANCE_GAP + ForgetBed.CARD_LINE + questionHead() + lineIds + ForgetBed.NOT_DRAWN + ForgetBed.CANCEL + ForgetBed.GAP + ForgetBed.BACK, b.ids(l), "the rows")
        assertEquals(IphonePlaceholder.FORGET_SERVER_YES_ELSEWHERE, assertIs<IphoneText.Ph>(b.row<IphoneRow.Line>(ForgetBed.NOT_DRAWN, l).text).placeholder, "the line in place of the yes")
        assertTrue(b.all(l).filterIsInstance<IphoneRow.Press>().none { it.id == ForgetBed.YES || (it.id.startsWith("serverChanged.forget.") && it.enabled && it.id != ForgetBed.CANCEL) }, "only cancel can be pressed")
        b.t += 10 * ForgetBed.HOLD
        for (p in b.all(b.list()).filterIsInstance<IphoneRow.Press>().filter { it.id != ForgetBed.CANCEL }) p.tap.press(emptyMap())
        b.actions.forgetServer(assertNotNull(b.actions.forgetServerAsked)) {}
        b.t += ForgetBed.HOLD
        b.actions.forgetServer(assertNotNull(b.actions.forgetServerAsked)) {}
        assertEquals(0, b.asked(), "nothing forgotten")
        b.crashes.none()
    }

    /** Attack: a refused forgetting closing the question, showing the old check, or a yes at once asking again. */
    @Test
    fun staleOrNotConfirmedForgetsNothingAndTheQuestionStaysWithANewSecond() {
        for (answer in listOf(PlainResult.STALE, PlainResult.UNSENT_NOT_CONFIRMED)) {
            val b = ForgetBed()
            b.api.answer = answer
            b.open()
            b.t += ForgetBed.HOLD
            b.press(ForgetBed.YES)
            assertEquals(1, b.api.plain.size, "$answer: the bed: asked")
            assertSame(b.shown(), b.api.snapshot.entry, "$answer: nothing forgotten, the screen stays")
            val asked = assertNotNull(b.actions.forgetServerAsked, "$answer: the question stays open")
            assertSame(b.api.instance.forgetServerCheck(b.shown().instance), asked.check, "$answer: the check that holds now")
            b.press(ForgetBed.YES)
            assertEquals(1, b.api.plain.size, "$answer: a yes at once asks nothing")
            b.t += ForgetBed.HOLD
            b.press(ForgetBed.YES)
            assertEquals(2, b.api.plain.size, "$answer: after a new second, asked again")
            b.crashes.none()
        }
        val b = ForgetBed()
        val first = ForgetBed.confirming()
        val then = ForgetBed.confirming()
        b.api.useStandIn = true
        b.api.standIn = first
        b.api.answer = PlainResult.STALE
        b.api.onAnswer = { b.api.standIn = then }
        b.open()
        b.t += ForgetBed.HOLD
        b.press(ForgetBed.YES)
        assertSame(first, b.api.confirmed.single(), "the bed: the first check confirmed")
        assertSame(then, b.actions.forgetServerAsked?.check, "the new check on show")
        b.press(ForgetBed.YES)
        assertEquals(1, b.api.confirmed.size, "a yes at once asks nothing")
        b.crashes.none()
    }

    /** Attack: a new check, a question opened again, or a clock that went back letting the yes through early. */
    @Test
    fun theHoldCountsFromTheStateOnShow() {
        // A new check object read when the screen is drawn again.
        val a = ForgetBed()
        a.api.useStandIn = true
        a.api.standIn = ForgetBed.nothingToConfirm()
        a.open()
        a.t += 900
        a.api.standIn = ForgetBed.nothingToConfirm()
        a.seen()
        a.t += 200
        a.press(ForgetBed.YES)
        assertEquals(0, a.asked(), "a new check: a new second")
        a.t += 800
        a.press(ForgetBed.YES)
        assertEquals(1, a.api.plain.size, "after its second: asked")
        a.crashes.none()

        // A new check object first read at the yes itself.
        val c = ForgetBed()
        c.api.useStandIn = true
        c.api.standIn = ForgetBed.nothingToConfirm()
        c.open()
        c.t += 5 * ForgetBed.HOLD
        c.api.standIn = ForgetBed.nothingToConfirm()
        c.press(ForgetBed.YES)
        assertEquals(0, c.asked(), "a check changed under the yes: nothing asked")
        c.t += ForgetBed.HOLD
        c.press(ForgetBed.YES)
        assertEquals(1, c.api.plain.size, "after its second: asked")
        c.crashes.none()

        // The question closed and opened again.
        val b = ForgetBed()
        b.open()
        b.t += 900
        b.press(ForgetBed.CANCEL)
        b.open()
        b.t += 200
        b.press(ForgetBed.YES)
        assertEquals(0, b.asked(), "opened again: a new second")
        b.t += 800
        b.press(ForgetBed.YES)
        assertEquals(1, b.api.plain.size, "after its second: asked")
        b.crashes.none()

        // A clock that went back.
        val d = ForgetBed()
        d.open()
        d.t = 100
        d.press(ForgetBed.YES)
        d.t = 100 + ForgetBed.HOLD - 1
        d.press(ForgetBed.YES)
        assertEquals(0, d.asked(), "a clock that went back: not early")
        d.t = 100 + ForgetBed.HOLD
        d.press(ForgetBed.YES)
        assertEquals(1, d.api.plain.size, "a full second from the lower reading: asked")
        d.crashes.none()
    }

    /** The screen's own list, as the screens draw it for [b]'s snapshot. */
    private fun ownIds(b: ForgetBed): List<String> {
        val s = b.now()
        return b.ids(IphoneScreenRows.of(b.form, b.m, b.m.placeOf(s), s, b.actions, b.now))
    }

    /** Attack: the damaged record left to the not-drawn line, its body filled with another address, a row missing or twice, or its forgetting not reached. */
    @Test
    fun theDamagedRecordDrawsItsTitleBodyAndTheForgetQuestion() {
        val b = ForgetBed()
        val instance = b.withCard(InstanceCardState.Damaged())
        val l = b.list()
        val ids = b.ids(l)
        assertEquals(ids.size, ids.toSet().size, "no id twice: $ids")
        assertEquals(nameIds(b) + ForgetBed.INSTANCE_GAP + ForgetBed.CARD_TITLE + ForgetBed.CARD_BODY + ForgetBed.FORGET + ForgetBed.GAP + ForgetBed.BACK, ids, "the rows in order")
        assertEquals(IphoneApproved.CARD_RECORD_DAMAGED_TITLE, b.row<IphoneRow.Title>(ForgetBed.CARD_TITLE, l).text.shown(), "the title")
        val body = b.row<IphoneRow.Line>(ForgetBed.CARD_BODY, l).text.shown()
        assertEquals(IphoneText.approved(IphoneApproved.CARD_RECORD_DAMAGED_BODY, instance.label.origin).shown(), body, "the body with the address")
        assertTrue(instance.label.origin in body, "the address in its slot")
        assertEquals(ids, ownIds(b), "the screen's own list draws it")
        assertTrue(b.ids(l).none { it.startsWith("serverChanged.forgetOther.") || it == "serverChanged.follow" }, "no other press")
        b.api.answer = PlainResult.DONE
        b.press(ForgetBed.FORGET)
        assertSame(instance, b.actions.forgetServerAsked?.instance, "the question opened for this server")
        b.press(ForgetBed.YES)
        assertEquals(0, b.asked(), "before the second: nothing asked")
        b.t += ForgetBed.HOLD
        b.press(ForgetBed.YES)
        assertSame(instance, b.api.plain.single(), "forgotten once, this server")
        assertTrue(b.api.other.isEmpty(), "never the server at another address")
        b.crashes.none()
    }

    /** Attack: the pinned move left to the not-drawn line, a follow press, its body filled with the old address, a row missing or twice. */
    @Test
    fun aMoveAlreadyPinnedDrawsItsLinesAndTwoClosedQuestions() {
        val b = ForgetBed()
        val card = b.pinnedMove()
        b.withCard(card)
        val l = b.list()
        val ids = b.ids(l)
        assertEquals(ids.size, ids.toSet().size, "no id twice: $ids")
        assertEquals(nameIds(b) + ForgetBed.INSTANCE_GAP + ForgetBed.CARD_LINE + ForgetBed.CARD_TITLE + ForgetBed.CARD_BODY + ForgetBed.OTHER + ForgetBed.FORGET + ForgetBed.GAP + ForgetBed.BACK, ids, "the rows in order")
        assertEquals(IphoneSentences.line(card.line).shown(), b.row<IphoneRow.Line>(ForgetBed.CARD_LINE, l).text.shown(), "the card's line")
        assertEquals(IphoneApproved.CARD_MOVE_NOT_FOLLOWED_TITLE, b.row<IphoneRow.Title>(ForgetBed.CARD_TITLE, l).text.shown(), "the title")
        val body = b.row<IphoneRow.Line>(ForgetBed.CARD_BODY, l).text.shown()
        assertEquals(IphoneText.approved(IphoneApproved.CARD_MOVE_NOT_FOLLOWED_BODY, card.toOrigin).shown(), body, "the body with the new address")
        assertTrue(card.toOrigin in body, "the new address in its slot")
        val other = b.row<IphoneRow.Press>(ForgetBed.OTHER, l)
        assertEquals(IphoneSentences.placeholder(IphonePlaceholder.FORGET_OTHER_SERVER).shown(), other.label.shown(), "the press's label")
        assertEquals(IphonePressStyle.SECOND, other.style, "the second style")
        assertTrue(other.enabled, "enabled")
        assertEquals(ids, ownIds(b), "the screen's own list draws it")
        b.crashes.none()
    }

    /** Attack: opening that asks the engine, a yes before the second or twice, the wrong card, a second not new on reopening, or a clock gone back. */
    @Test
    fun theOtherServersQuestionAsksOnceAfterItsOwnSecond() {
        val b = ForgetBed()
        val card = b.pinnedMove()
        b.withCard(card)
        b.faulty.asked.clear()
        b.press(ForgetBed.OTHER)
        assertSame(card, b.actions.forgetOtherServerAsked?.card, "the question opened for the card on show")
        assertTrue(b.faulty.asked.isEmpty(), "opening reaches no forgetting: ${b.faulty.asked}")
        assertTrue(b.api.other.isEmpty(), "nothing forgotten")
        val l = b.list()
        assertEquals(nameIds(b) + ForgetBed.INSTANCE_GAP + ForgetBed.CARD_LINE + ForgetBed.CARD_TITLE + ForgetBed.CARD_BODY + ForgetBed.OTHER_TITLE + ForgetBed.OTHER_ORIGIN + ForgetBed.OTHER_YES + ForgetBed.OTHER_CANCEL + ForgetBed.FORGET + ForgetBed.GAP + ForgetBed.BACK, b.ids(l), "the open question's rows")
        val what = IphoneSentences.placeholder(IphonePlaceholder.FORGET_OTHER_SERVER).shown()
        assertEquals(what, b.row<IphoneRow.Title>(ForgetBed.OTHER_TITLE, l).text.shown(), "the title")
        val origin = b.row<IphoneRow.Line>(ForgetBed.OTHER_ORIGIN, l)
        assertEquals(card.toOrigin, origin.text.shown(), "the new address")
        assertEquals(IphoneLineLook.MONO, origin.look, "mono")
        assertEquals(what, b.row<IphoneRow.Press>(ForgetBed.OTHER_YES, l).label.shown(), "the yes")
        assertEquals(IphoneText.of(CopyKey.CANCEL).shown(), b.row<IphoneRow.Press>(ForgetBed.OTHER_CANCEL, l).label.shown(), "cancel")
        repeat(5) { b.press(ForgetBed.OTHER_YES) }
        b.t += ForgetBed.HOLD - 1
        b.press(ForgetBed.OTHER_YES)
        assertTrue(b.api.other.isEmpty(), "before the second: nothing asked")
        b.t += 1
        val kept = b.row<IphoneRow.Press>(ForgetBed.OTHER_YES)
        kept.tap.press(emptyMap())
        kept.tap.press(emptyMap())
        b.seen()
        assertSame(card, b.api.other.single(), "once, with the card on show")
        assertEquals(0, b.asked(), "this server not forgotten")
        b.crashes.none()

        // Opened again: a new second.
        val c = ForgetBed()
        c.withCard(c.pinnedMove())
        c.press(ForgetBed.OTHER)
        c.t += 900
        c.press(ForgetBed.OTHER_CANCEL)
        c.press(ForgetBed.OTHER)
        c.t += 200
        c.press(ForgetBed.OTHER_YES)
        assertTrue(c.api.other.isEmpty(), "opened again: a new second")
        c.t += 800
        c.press(ForgetBed.OTHER_YES)
        assertEquals(1, c.api.other.size, "after its second: asked")
        c.crashes.none()

        // A clock that went back.
        val d = ForgetBed()
        d.withCard(d.pinnedMove())
        d.press(ForgetBed.OTHER)
        d.t = 100
        d.press(ForgetBed.OTHER_YES)
        d.t = 100 + ForgetBed.HOLD - 1
        d.press(ForgetBed.OTHER_YES)
        assertTrue(d.api.other.isEmpty(), "a clock that went back: not early")
        d.t = 100 + ForgetBed.HOLD
        d.press(ForgetBed.OTHER_YES)
        assertEquals(1, d.api.other.size, "a full second from the lower reading: asked")
        d.crashes.none()
    }

    /** Attack: both questions open at once, a yes of one drawn under the other, or a kept yes reaching the other server's forgetting. */
    @Test
    fun theTwoQuestionsNeverMix() {
        // This server's question opened over the other's: the other's kept yes asks nothing.
        val a = ForgetBed()
        a.api.answer = PlainResult.DONE
        a.withCard(a.pinnedMove())
        a.press(ForgetBed.OTHER)
        val keptOther = a.row<IphoneRow.Press>(ForgetBed.OTHER_YES)
        val otherAsk = assertNotNull(a.actions.forgetOtherServerAsked)
        a.press(ForgetBed.FORGET)
        assertNull(a.actions.forgetOtherServerAsked, "opening this server's question closes the other")
        assertNotNull(a.actions.forgetServerAsked, "this server's question open")
        val ids = a.ids()
        assertTrue(ForgetBed.OTHER in ids && ids.none { it.startsWith("serverChanged.forgetOther.") && it != ForgetBed.OTHER }, "the other closed: $ids")
        a.t += ForgetBed.HOLD
        keptOther.tap.press(emptyMap())
        a.actions.forgetOtherServer(otherAsk) {}
        assertEquals(0, a.asked() + a.api.other.size, "a kept yes of the other question asks nothing")
        a.press(ForgetBed.YES)
        assertEquals(1, a.api.plain.size, "this server's yes: this server")
        assertTrue(a.api.other.isEmpty(), "never the other server")
        a.crashes.none()

        // The other's question opened over this server's: this server's kept yes asks nothing.
        val c = ForgetBed()
        c.api.answer = PlainResult.DONE
        c.withCard(c.pinnedMove())
        c.press(ForgetBed.FORGET)
        val keptThis = c.row<IphoneRow.Press>(ForgetBed.YES)
        val thisAsk = assertNotNull(c.actions.forgetServerAsked)
        c.press(ForgetBed.OTHER)
        assertNull(c.actions.forgetServerAsked, "opening the other's question closes this one")
        assertNotNull(c.actions.forgetOtherServerAsked, "the other's question open")
        val idsC = c.ids()
        assertTrue(ForgetBed.FORGET in idsC && ForgetBed.YES !in idsC, "this one closed: $idsC")
        c.t += ForgetBed.HOLD
        keptThis.tap.press(emptyMap())
        c.actions.forgetServer(thisAsk) {}
        assertEquals(0, c.asked() + c.api.other.size, "a kept yes of this server's question asks nothing")
        c.press(ForgetBed.OTHER_YES)
        assertEquals(1, c.api.other.size, "the other's yes: the other server")
        assertEquals(0, c.asked(), "never this server")
        c.crashes.none()
    }

    /** Attack: an answer leaving a press busy, the question open after an answer that ends it, no list, or a second call. */
    @Test
    fun everyAnswerOfTheOtherServersForgettingLeavesTheListFree() {
        for (answer in listOf(PlainResult.DONE, PlainResult.STALE, PlainResult.FAILED)) {
            val b = ForgetBed()
            b.api.otherAnswer = answer
            b.withCard(b.pinnedMove())
            b.press(ForgetBed.OTHER)
            val first = b.actions.forgetOtherServerAsked
            b.t += ForgetBed.HOLD
            b.press(ForgetBed.OTHER_YES)
            b.seen()
            val l = b.list()
            assertTrue(b.ids(l).isNotEmpty(), "$answer: a list")
            assertTrue(b.all(l).filterIsInstance<IphoneRow.Press>().none { it.busy }, "$answer: no press busy")
            if (answer == PlainResult.STALE) {
                // The check no longer holds: the question stays open with what holds now, as a new state.
                val again = assertNotNull(b.actions.forgetOtherServerAsked, "$answer: the question stays open")
                assertFalse(again === first, "$answer: as a new state")
                b.press(ForgetBed.OTHER_YES)
            } else {
                assertNull(b.actions.forgetOtherServerAsked, "$answer: the question closed")
                assertTrue(ForgetBed.OTHER in b.ids(l), "$answer: the closed press again")
                b.t += ForgetBed.HOLD
                b.press(ForgetBed.OTHER)
                b.press(ForgetBed.OTHER_YES)
            }
            assertEquals(1, b.api.other.size, "$answer: nothing asked twice")
            b.crashes.none()
        }
    }

    /** Attack: cancel asking, a question kept over a new screen object or after the entry left, a kept yes acting elsewhere, or a press enabled while busy. */
    @Test
    fun theOtherServersQuestionClosesWithItsScreenAndKeptPressesAskNothing() {
        val a = ForgetBed()
        a.withCard(a.pinnedMove())
        a.press(ForgetBed.OTHER)
        a.t += ForgetBed.HOLD
        a.press(ForgetBed.OTHER_CANCEL)
        assertNull(a.actions.forgetOtherServerAsked, "cancel closes")
        assertTrue(a.api.other.isEmpty(), "cancel asks nothing")
        a.crashes.none()

        // The screen comes as a new object: closed, and not back open.
        val b = ForgetBed()
        val inst = b.withCard(b.pinnedMove())
        b.press(ForgetBed.OTHER)
        b.t += ForgetBed.HOLD
        val keptYes = b.row<IphoneRow.Press>(ForgetBed.OTHER_YES)
        b.m.onSnapshot(b.screenAnew(inst))
        assertNull(b.actions.forgetOtherServerAsked, "a new screen object closes the question")
        keptYes.tap.press(emptyMap())
        b.seen()
        assertNull(b.actions.forgetOtherServerAsked, "not back open")
        assertTrue(b.api.other.isEmpty(), "nothing asked")
        b.crashes.none()

        // The entry leaves this screen.
        val c = ForgetBed()
        c.withCard(c.pinnedMove())
        c.press(ForgetBed.OTHER)
        c.api.over = null
        c.set = null
        c.actions.back()
        c.seen()
        assertFalse(c.api.snapshot.entry is EntryScreen.ServerChanged, "the bed: the screen left")
        assertNull(c.actions.forgetOtherServerAsked, "leaving closes the question")
        c.crashes.none()

        // A yes kept from the question, tapped when another card or another instance is on show.
        for (what in listOf("another card", "another instance")) {
            val d = ForgetBed()
            val card = d.pinnedMove()
            d.withCard(card)
            d.press(ForgetBed.OTHER)
            d.t += ForgetBed.HOLD
            val kept = d.row<IphoneRow.Press>(ForgetBed.OTHER_YES)
            val asked = assertNotNull(d.actions.forgetOtherServerAsked)
            if (what == "another card") d.withCard(d.pinnedMove()) else d.withCard(card)
            kept.tap.press(emptyMap())
            d.actions.forgetOtherServer(asked) {}
            assertTrue(d.api.other.isEmpty(), "$what: nothing asked")
            assertEquals(0, d.asked(), "$what: nothing forgotten")
            d.crashes.none()
        }

        // While busy no press is enabled.
        val e = ForgetBed()
        val card = e.pinnedMove()
        e.withCard(card, busy = true)
        val closed = e.row<IphoneRow.Press>(ForgetBed.OTHER)
        assertFalse(closed.enabled, "busy: the press disabled")
        closed.tap.press(emptyMap())
        assertNull(e.actions.forgetOtherServerAsked, "busy: nothing opened")
        e.actions.askToForgetOtherServer(card)
        e.t += ForgetBed.HOLD
        val presses = e.all(e.list()).filterIsInstance<IphoneRow.Press>()
        assertTrue(presses.isNotEmpty() && presses.none { it.enabled }, "busy: no press enabled")
        presses.forEach { it.tap.press(emptyMap()) }
        assertTrue(e.api.other.isEmpty(), "busy: nothing asked")
        assertEquals(0, e.asked(), "busy: nothing forgotten")
        e.crashes.none()
    }

    /** Attack: cancel asking, a question kept over another screen object, coming back open, or a kept yes forgetting another server. */
    @Test
    fun theQuestionClosesWithItsScreenAndKeptPressesAskNothing() {
        val a = ForgetBed()
        a.open()
        a.t += ForgetBed.HOLD
        a.press(ForgetBed.CANCEL)
        assertNull(a.actions.forgetServerAsked, "cancel closes")
        assertTrue(ForgetBed.FORGET in a.ids(), "the press stands again")
        assertEquals(0, a.asked(), "cancel asks nothing")
        a.crashes.none()

        // The screen comes as a new object: the question closes and never comes back open by itself.
        val b = ForgetBed()
        val screen = b.shown()
        b.open()
        b.t += ForgetBed.HOLD
        val keptYes = b.row<IphoneRow.Press>(ForgetBed.YES)
        val anew = b.screenAnew()
        b.m.onSnapshot(anew)
        assertNull(b.actions.forgetServerAsked, "a new screen object closes the question")
        assertEquals(listOf(ForgetBed.FORGET), b.ids().filter { it.startsWith("serverChanged.forget.") }, "closed on the new screen")
        keptYes.tap.press(emptyMap())
        b.api.over = null
        b.set = null
        assertSame(screen, b.api.snapshot.entry, "the bed: the first screen object again")
        b.seen()
        assertNull(b.actions.forgetServerAsked, "not back open")
        assertEquals(0, b.asked(), "nothing asked")
        b.crashes.none()

        // The entry leaves this screen.
        val c = ForgetBed()
        c.open()
        c.actions.back()
        c.seen()
        assertFalse(c.api.snapshot.entry is EntryScreen.ServerChanged, "the bed: the screen left")
        assertNull(c.actions.forgetServerAsked, "leaving closes the question")
        c.crashes.none()

        // A yes kept from one question, tapped when another instance or another card is on show.
        for (what in listOf("another instance", "another card")) {
            val d = ForgetBed()
            d.open()
            d.t += ForgetBed.HOLD
            val kept = d.row<IphoneRow.Press>(ForgetBed.YES)
            val asked = assertNotNull(d.actions.forgetServerAsked)
            val on = d.shown().instance
            val card = if (what == "another card") InstanceCardState.Moved(on.label, "https://vault.elsewhere.example", false) else InstanceCardState.Stopped()
            d.screenAnew(InstanceSnapshot(on.label, card, on.details))
            kept.tap.press(emptyMap())
            d.actions.forgetServer(asked) {}
            assertEquals(0, d.asked(), "$what: nothing asked")
            d.crashes.none()
        }

        // While busy no press is enabled.
        val e = ForgetBed()
        e.set = AppSnapshot(AppPhase.ENTRY, e.shown(), null, null, e.api.snapshot.instance, e.api.snapshot.oldData, true)
        val closed = e.row<IphoneRow.Press>(ForgetBed.FORGET)
        assertFalse(closed.enabled, "busy: the forget press disabled")
        closed.tap.press(emptyMap())
        assertNull(e.actions.forgetServerAsked, "busy: nothing opened")
        e.actions.askToForgetServer(e.shown().instance)
        e.t += ForgetBed.HOLD
        val l = e.list()
        val presses = e.all(l).filterIsInstance<IphoneRow.Press>()
        assertTrue(presses.isNotEmpty() && presses.none { it.enabled }, "busy: no press enabled")
        presses.forEach { it.tap.press(emptyMap()) }
        assertEquals(0, e.asked(), "busy: nothing asked")
        e.crashes.none()
    }
}
