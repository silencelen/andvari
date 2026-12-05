package io.silencelen.andvari.core.iphone

import io.silencelen.andvari.core.app.AppApi
import io.silencelen.andvari.core.app.AppPhase
import io.silencelen.andvari.core.app.AppSnapshot
import io.silencelen.andvari.core.app.CopyKey
import io.silencelen.andvari.core.app.ForgetServerCheck
import io.silencelen.andvari.core.app.InstanceApi
import io.silencelen.andvari.core.app.InstanceCardState
import io.silencelen.andvari.core.app.InstanceSnapshot
import io.silencelen.andvari.core.app.LockedScreen
import io.silencelen.andvari.core.app.PlainResult
import io.silencelen.andvari.core.app.fake.FakeScene
import io.silencelen.andvari.core.app.fake.FakeScenes
import kotlinx.coroutines.CompletableDeferred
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
 * The engine's fake, keeping every forgetting asked of it: its check is [standIn] where [useStandIn], its answer [answer]
 * where set (the fake is then not asked), held until [hold] completes where that is set; [over] is the snapshot read in
 * place of the fake's where set.
 */
private class LockForgetRecorder(val inner: FaultyEngine) : AppApi by inner {
    val plain = ArrayList<InstanceSnapshot>()
    val confirmed = ArrayList<ForgetServerCheck>()
    var useStandIn = false
    var standIn: ForgetServerCheck? = null
    var answer: PlainResult? = null
    var hold: CompletableDeferred<PlainResult>? = null
    var over: AppSnapshot? = null

    override val snapshot: AppSnapshot get() = over ?: inner.snapshot

    override val instance: InstanceApi = object : InstanceApi by inner.instance {
        override suspend fun forgetServer(instance: InstanceSnapshot): PlainResult {
            plain += instance
            hold?.let { return it.await() }
            return answer ?: inner.instance.forgetServer(instance)
        }

        override suspend fun forgetServerConfirmed(check: ForgetServerCheck): PlainResult {
            confirmed += check
            hold?.let { return it.await() }
            return answer ?: inner.instance.forgetServerConfirmed(check)
        }

        override fun forgetServerCheck(instance: InstanceSnapshot): ForgetServerCheck? =
            if (useStandIn) standIn else inner.instance.forgetServerCheck(instance)
    }
}

/** The iPhone's model and screens over a locked account, on a clock the case sets. */
private class LockForgetBed(scene: FakeScene = FakeScene.LOCKED) {
    val crashes = Crashes()
    val faulty = FaultyEngine(fake(scene))
    val api = LockForgetRecorder(faulty)
    var t = 5_000L
    val m = model(api, crashes, clock = { t })
    val screens = IphoneScreens(m, crashes.scope, {})
    val actions: IphoneActions get() = screens.actions

    fun seen() = m.onSnapshot(api.snapshot)

    /** A form whose taps hold whatever the screen's key is now, so that the list built here can be tapped. */
    val form = IphoneForm(m, null, {}, {})

    /** The lock screen's list over the snapshot the engine (or the case's stand-in) shows now. */
    fun rows(): IphoneRowList = IphoneLockRows.locked(form, m, "case", { api.snapshot }, actions)

    fun all(list: IphoneRowList = rows()): List<IphoneRow> = ArrayList<IphoneRow>().also { out -> IphoneForm.walk(list.rows) { out += it } }

    fun ids(list: IphoneRowList = rows()): List<String> = all(list).map { it.id }.filter { !it.startsWith("frame.") }

    fun forgetIds(list: IphoneRowList = rows()): List<String> = ids(list).filter { it.startsWith(PREFIX) }

    inline fun <reified T : IphoneRow> row(id: String, list: IphoneRowList = rows()): T = assertIs<T>(all(list).single { it.id == id }, id)

    fun press(id: String) = row<IphoneRow.Press>(id).tap.press(emptyMap())

    fun asked(): Int = api.plain.size + api.confirmed.size

    fun shown(): LockedScreen = assertNotNull(api.snapshot.locked, "the bed: the lock screen is on show")

    /** The fake's own record of the server's identity damaged: the engine's road, not a hand-built snapshot. */
    fun damagedForReal(): InstanceSnapshot {
        faulty.fake.script.pinRecordDamaged(null)
        seen()
        val inst = assertNotNull(api.snapshot.instance, "the bed: a server on show")
        assertIs<InstanceCardState.Damaged>(inst.card, "the bed: the record damaged")
        assertEquals(AppPhase.LOCKED, api.snapshot.phase, "the bed: locked")
        return inst
    }

    /** The lock screen on show with the server's card [card] (a new instance object), as the engine and the list read it. */
    fun lockWith(card: InstanceCardState, locked: LockedScreen = shown(), busy: Boolean = false): InstanceSnapshot {
        val s = faulty.snapshot
        val on = assertNotNull(s.instance, "the bed: a server on show")
        val inst = InstanceSnapshot(on.label, card, on.details)
        over = AppSnapshot(AppPhase.LOCKED, null, locked, null, inst, s.oldData, busy)
        seen()
        return inst
    }

    var over: AppSnapshot?
        get() = api.over
        set(v) {
            api.over = v
        }

    fun open() {
        press(FORGET)
        assertNotNull(actions.forgetServerAsked, "the bed: the question is open")
    }

    /** The fake's own unlock, as the person's password would open it. */
    fun unlockForReal() {
        over = null
        val locked = assertNotNull(faulty.snapshot.locked, "the bed: a lock screen to unlock")
        crashes.scope.launch { faulty.unlock(locked, FakeScenes.PASSWORD) }
        seen()
        assertEquals(AppPhase.UNLOCKED, api.snapshot.phase, "the bed: unlocked")
    }

    companion object {
        const val PREFIX = "lock.forget."
        const val FORGET = "lock.forget.forget"
        const val TITLE = "lock.forget.title"
        const val NAME = "lock.forget.name"
        const val ORIGIN = "lock.forget.origin"
        const val LINE = "lock.forget.line."
        const val YES = "lock.forget.yes"
        const val CANCEL = "lock.forget.cancel"
        const val NOT_DRAWN = "lock.forget.notDrawn"
        const val CARD_BODY = "lock.card.body"
        const val HOLD = IphoneTrustModel.SIGN_OUT_SECOND_YES_HOLD_MS

        /** A check that needs the person's confirmation; [open]: a backup file could be made now. */
        fun confirming(open: Boolean = false) = ForgetServerCheck("https://stopped.example", true, 3, open)
    }
}

/**
 * "Forget this server" on the lock screen where the record of the server's identity is damaged: the same question as on
 * the screen of a changed server, drawn only there, acting once for the server it was opened for, and gone with the lock
 * screen.
 */
class IphoneLockForgetTest {
    /** Attack: the press drawn on a healthy card, a stopped server or a lock its server ended; missing or twice where the record is damaged. */
    @Test
    fun thePressStandsOnlyWhereTheRecordIsDamaged() {
        val healthy = LockForgetBed()
        assertTrue(healthy.forgetIds().isEmpty(), "a healthy card: none: ${healthy.ids()}")
        healthy.actions.askToForgetServer(assertNotNull(healthy.api.snapshot.instance))
        assertNull(healthy.actions.forgetServerAsked, "a healthy card: a direct ask opens nothing")
        healthy.crashes.none()

        val stopped = LockForgetBed(FakeScene.LOCKED_SERVER_STOPPED)
        assertIs<InstanceCardState.Stopped>(stopped.api.snapshot.instance?.card, "the bed: a stopped card")
        assertTrue(stopped.forgetIds().isEmpty(), "a stopped server: none: ${stopped.ids()}")
        stopped.actions.askToForgetServer(assertNotNull(stopped.api.snapshot.instance))
        assertNull(stopped.actions.forgetServerAsked, "a stopped server: a direct ask opens nothing")
        stopped.crashes.none()

        val ended = LockForgetBed()
        val endedLock = LockedScreen(ended.shown().prompt, false, true, false, false)
        ended.over = AppSnapshot(AppPhase.LOCKED, null, endedLock, null, ended.faulty.snapshot.instance, ended.faulty.snapshot.oldData, false)
        ended.seen()
        assertTrue(ended.forgetIds().isEmpty(), "a lock its server ended, healthy card: none: ${ended.ids()}")
        ended.crashes.none()

        for (signedOut in listOf(false, true)) {
            val b = LockForgetBed()
            b.lockWith(InstanceCardState.Damaged(), LockedScreen(b.shown().prompt, false, signedOut, false, false))
            val ids = b.ids()
            assertEquals(ids.distinct(), ids, "no id twice: $ids")
            assertEquals(listOf(LockForgetBed.FORGET), b.forgetIds(), "signed out $signedOut: one press: $ids")
            assertEquals(ids.indexOf(LockForgetBed.CARD_BODY) + 1, ids.indexOf(LockForgetBed.FORGET), "right under the card's body: $ids")
            assertTrue(ids.none { it.endsWith(".notDrawn") }, "no quiet line in its place: $ids")
            val p = b.row<IphoneRow.Press>(LockForgetBed.FORGET)
            assertEquals(IphoneText.of(CopyKey.FORGET_THIS_SERVER).shown(), p.label.shown(), "the press's label")
            assertEquals(IphonePressStyle.SECOND, p.style, "the second style")
            assertTrue(p.enabled, "enabled")
            b.crashes.none()
        }

        // The fake's own damaged record: drawn, opened, and forgotten while locked, through the engine's road.
        val real = LockForgetBed()
        val inst = real.damagedForReal()
        assertEquals(listOf(LockForgetBed.FORGET), real.forgetIds(), "the damaged record: one press")
        assertEquals(listOf(LockForgetBed.FORGET), real.forgetIds(real.screens.rows), "the screen on show draws it")
        real.faulty.asked.clear()
        real.open()
        assertSame(inst, real.actions.forgetServerAsked?.instance, "opened for the server on show")
        assertTrue(real.faulty.asked.all { it == "forgetServerCheck" }, "opening only reads the check: ${real.faulty.asked}")
        assertEquals(0, real.asked(), "opening forgets nothing")
        real.t += LockForgetBed.HOLD
        real.press(LockForgetBed.YES)
        real.seen()
        assertSame(inst, real.api.plain.single(), "forgotten once, this server")
        assertTrue(real.api.confirmed.isEmpty(), "nothing to confirm while locked")
        assertEquals(AppPhase.ENTRY, real.api.snapshot.phase, "the server forgotten: the first screen")
        assertNull(real.actions.forgetServerAsked, "no question left")
        real.crashes.none()
    }

    /** Attack: a yes before the hold, twice on a double tap, from a press kept before the question opened, or from an ask that no longer stands. */
    @Test
    fun theYesForgetsOnce() {
        val b = LockForgetBed()
        val inst = b.lockWith(InstanceCardState.Damaged())
        b.api.answer = PlainResult.DONE
        val keptOpen = b.row<IphoneRow.Press>(LockForgetBed.FORGET)
        b.open()
        b.press(LockForgetBed.YES)
        assertEquals(0, b.asked(), "before the hold: nothing")
        b.t += LockForgetBed.HOLD
        keptOpen.tap.press(emptyMap())
        b.seen()
        assertEquals(0, b.asked(), "a press kept from before the question: nothing forgotten")
        val yes = b.row<IphoneRow.Press>(LockForgetBed.YES)
        val asked = assertNotNull(b.actions.forgetServerAsked)
        yes.tap.press(emptyMap())
        yes.tap.press(emptyMap())
        b.actions.forgetServer(asked) {}
        b.seen()
        assertEquals(1, b.api.plain.size, "once")
        assertSame(inst, b.api.plain.single(), "for the server on show")
        b.crashes.none()

        // A yes kept from a question that was cancelled and opened again.
        val c = LockForgetBed()
        c.lockWith(InstanceCardState.Damaged())
        c.api.answer = PlainResult.DONE
        c.open()
        c.t += LockForgetBed.HOLD
        val keptYes = c.row<IphoneRow.Press>(LockForgetBed.YES)
        val oldAsk = assertNotNull(c.actions.forgetServerAsked)
        c.press(LockForgetBed.CANCEL)
        assertNull(c.actions.forgetServerAsked, "cancel closes")
        c.open()
        c.t += LockForgetBed.HOLD
        keptYes.tap.press(emptyMap())
        c.actions.forgetServer(oldAsk) {}
        assertEquals(0, c.asked(), "a yes of an earlier question: nothing")
        assertNotNull(c.actions.forgetServerAsked, "the new question stands")
        c.crashes.none()

        // A yes kept from one server's question, tapped once another server's damaged record is on show.
        val d = LockForgetBed()
        val first = d.lockWith(InstanceCardState.Damaged())
        d.api.answer = PlainResult.DONE
        d.open()
        d.t += LockForgetBed.HOLD
        val kept = d.row<IphoneRow.Press>(LockForgetBed.YES)
        val ask = assertNotNull(d.actions.forgetServerAsked)
        val second = d.lockWith(InstanceCardState.Damaged())
        assertFalse(first === second, "the bed: another instance object")
        kept.tap.press(emptyMap())
        d.actions.forgetServer(ask) {}
        assertEquals(0, d.asked(), "another server on show: nothing")
        d.crashes.none()

        // While the engine is busy no press of the question is enabled, and none asks.
        val e = LockForgetBed()
        val busyInst = e.lockWith(InstanceCardState.Damaged(), busy = true)
        e.api.answer = PlainResult.DONE
        assertFalse(e.row<IphoneRow.Press>(LockForgetBed.FORGET).enabled, "busy: the press off")
        e.actions.askToForgetServer(busyInst)
        e.t += LockForgetBed.HOLD
        val presses = e.all().filterIsInstance<IphoneRow.Press>().filter { it.id.startsWith(LockForgetBed.PREFIX) }
        assertTrue(presses.isNotEmpty() && presses.none { it.enabled }, "busy: no press of the question enabled")
        presses.forEach { it.tap.press(emptyMap()) }
        assertEquals(0, e.asked(), "busy: nothing")
        e.crashes.none()
    }

    /** Attack: the question kept over an unlock, a sign-out or a card that healed, or a kept yes forgetting after one. */
    @Test
    fun theQuestionDoesNotOutliveTheLockScreen() {
        // An unlock.
        val a = LockForgetBed()
        a.lockWith(InstanceCardState.Damaged())
        a.api.answer = PlainResult.DONE
        a.open()
        a.t += LockForgetBed.HOLD
        val aYes = a.row<IphoneRow.Press>(LockForgetBed.YES)
        val aAsk = assertNotNull(a.actions.forgetServerAsked)
        a.unlockForReal()
        assertNull(a.actions.forgetServerAsked, "unlocked: no question")
        aYes.tap.press(emptyMap())
        a.actions.forgetServer(aAsk) {}
        a.t += LockForgetBed.HOLD
        a.actions.forgetServer(aAsk) {}
        assertEquals(0, a.asked(), "unlocked: a kept yes forgets nothing")
        assertEquals(AppPhase.UNLOCKED, a.api.snapshot.phase, "still unlocked")
        a.crashes.none()

        // A sign-out.
        val b = LockForgetBed()
        b.damagedForReal()
        b.api.answer = PlainResult.DONE
        b.open()
        b.t += LockForgetBed.HOLD
        val bYes = b.row<IphoneRow.Press>(LockForgetBed.YES)
        val bAsk = assertNotNull(b.actions.forgetServerAsked)
        b.crashes.scope.launch { b.faulty.signOut() }
        b.seen()
        assertEquals(AppPhase.ENTRY, b.api.snapshot.phase, "the bed: signed out")
        assertNull(b.actions.forgetServerAsked, "signed out: no question")
        bYes.tap.press(emptyMap())
        b.actions.forgetServer(bAsk) {}
        assertEquals(0, b.asked(), "signed out: a kept yes forgets nothing")
        b.crashes.none()

        // The card heals by itself.
        val c = LockForgetBed()
        c.lockWith(InstanceCardState.Damaged())
        c.api.answer = PlainResult.DONE
        c.open()
        c.t += LockForgetBed.HOLD
        val cYes = c.row<IphoneRow.Press>(LockForgetBed.YES)
        val cAsk = assertNotNull(c.actions.forgetServerAsked)
        c.over = null
        c.seen()
        assertTrue(c.api.snapshot.instance?.card !is InstanceCardState.Damaged, "the bed: healed")
        assertNull(c.actions.forgetServerAsked, "healed: no question")
        assertTrue(c.forgetIds().isEmpty(), "healed: nothing of it drawn: ${c.ids()}")
        cYes.tap.press(emptyMap())
        c.actions.forgetServer(cAsk) {}
        assertEquals(0, c.asked(), "healed: a kept yes forgets nothing")
        // Damaged again: the question does not come back open by itself.
        c.lockWith(InstanceCardState.Damaged())
        assertNull(c.actions.forgetServerAsked, "damaged again: closed")
        assertEquals(listOf(LockForgetBed.FORGET), c.forgetIds(), "damaged again: the closed press")
        c.crashes.none()
    }

    /** Attack: the check's lines missing, out of order or look, or a yes drawn where a backup file could be made. */
    @Test
    fun theChecksLinesStandBeforeTheYesAndABackupOfferHasNoYes() {
        val b = LockForgetBed()
        val check = LockForgetBed.confirming()
        b.api.useStandIn = true
        b.api.standIn = check
        b.api.answer = PlainResult.DONE
        val inst = b.lockWith(InstanceCardState.Damaged())
        b.open()
        val lines = listOfNotNull(check.restoredLine, check.countLine)
        assertEquals(2, lines.size, "the bed: two lines")
        val lineIds = lines.indices.map { LockForgetBed.LINE + (it + 1) }
        assertEquals(listOf(LockForgetBed.TITLE, LockForgetBed.NAME, LockForgetBed.ORIGIN) + lineIds + LockForgetBed.YES + LockForgetBed.CANCEL, b.forgetIds(), "the question's rows")
        lines.forEachIndexed { i, line ->
            val row = b.row<IphoneRow.Line>(lineIds[i])
            assertEquals(IphoneText.of(line).shown(), row.text.shown(), "line ${i + 1}")
            assertEquals(IphoneLineLook.ERROR, row.look, "line ${i + 1}: the error look")
        }
        assertEquals(inst.label.name.ifEmpty { inst.label.origin }, b.row<IphoneRow.Line>(LockForgetBed.NAME).text.shown(), "the name, else the address")
        b.t += LockForgetBed.HOLD
        b.press(LockForgetBed.YES)
        assertSame(check, b.api.confirmed.single(), "that check confirmed once")
        assertTrue(b.api.plain.isEmpty(), "not the plain road")
        b.crashes.none()

        val o = LockForgetBed()
        val offer = LockForgetBed.confirming(open = true)
        assertTrue(offer.backupOffered, "the bed: a backup offered")
        o.api.useStandIn = true
        o.api.standIn = offer
        o.api.answer = PlainResult.DONE
        o.lockWith(InstanceCardState.Damaged())
        o.open()
        val ids = o.forgetIds()
        assertEquals(listOf(LockForgetBed.TITLE, LockForgetBed.NAME, LockForgetBed.ORIGIN, LockForgetBed.LINE + 1, LockForgetBed.LINE + 2, LockForgetBed.NOT_DRAWN, LockForgetBed.CANCEL), ids, "no yes")
        assertEquals(IphonePlaceholder.FORGET_SERVER_YES_ELSEWHERE, assertIs<IphoneText.Ph>(o.row<IphoneRow.Line>(LockForgetBed.NOT_DRAWN).text).placeholder, "the line in place of the yes")
        o.t += 10 * LockForgetBed.HOLD
        for (p in o.all().filterIsInstance<IphoneRow.Press>().filter { it.id.startsWith(LockForgetBed.PREFIX) && it.id != LockForgetBed.CANCEL }) p.tap.press(emptyMap())
        o.actions.forgetServer(assertNotNull(o.actions.forgetServerAsked)) {}
        assertEquals(0, o.asked(), "nothing forgotten")
        o.crashes.none()
    }

    /** Attack: a refusal not said, said elsewhere than on the changed-server screen's road, or a late answer said after an unlock. */
    @Test
    fun aRefusalIsSaidAndALateAnswerAfterAnUnlockSaysNothing() {
        val b = LockForgetBed()
        b.lockWith(InstanceCardState.Damaged())
        b.api.answer = PlainResult.FAILED
        b.open()
        b.t += LockForgetBed.HOLD
        b.press(LockForgetBed.YES)
        b.seen()
        assertEquals(1, b.api.plain.size, "the bed: asked")
        val said = assertNotNull(b.m.saidOn(b.api.snapshot), "the refusal said on the lock screen")
        assertEquals(b.m.placeOf(b.api.snapshot), said.place, "above the screen on show")
        assertNull(said.words.own, "the engine's answer, not a line of the model's own")
        b.crashes.none()

        val l = LockForgetBed()
        l.lockWith(InstanceCardState.Damaged())
        val hold = CompletableDeferred<PlainResult>()
        l.api.hold = hold
        l.open()
        l.t += LockForgetBed.HOLD
        l.press(LockForgetBed.YES)
        assertEquals(1, l.api.plain.size, "the bed: asked and held")
        l.unlockForReal()
        hold.complete(PlainResult.FAILED)
        l.seen()
        assertNull(l.m.saidOn(l.api.snapshot), "a late answer after an unlock: nothing said")
        assertEquals(AppPhase.UNLOCKED, l.api.snapshot.phase, "still unlocked")
        l.crashes.none()
    }
}
