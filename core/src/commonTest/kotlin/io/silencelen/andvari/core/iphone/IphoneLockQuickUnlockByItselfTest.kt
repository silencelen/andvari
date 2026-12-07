package io.silencelen.andvari.core.iphone

import io.silencelen.andvari.core.app.AppApi
import io.silencelen.andvari.core.app.AppPhase
import io.silencelen.andvari.core.app.AppSnapshot
import io.silencelen.andvari.core.app.LockedScreen
import io.silencelen.andvari.core.app.QuickUnlockResult
import io.silencelen.andvari.core.app.fake.FakeAppApi
import io.silencelen.andvari.core.app.fake.FakeScene
import io.silencelen.andvari.core.app.fake.FakeScenes
import kotlinx.coroutines.CompletableDeferred
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

/**
 * The engine's fake, keeping every quick unlock asked for; a quick unlock waits for [hold] where it is set, throws
 * where [throwing] is set, answers [answer] where it is set and else as the fake does. Its snapshot can say busy.
 */
private class ByItselfApi(val fake: FakeAppApi) : AppApi by fake {
    val asked = ArrayList<LockedScreen>()
    var answer: QuickUnlockResult? = null
    var hold: CompletableDeferred<QuickUnlockResult>? = null
    var throwing = false
    var busy = false

    override val snapshot: AppSnapshot
        get() {
            val s = fake.snapshot
            return if (busy) AppSnapshot(s.phase, s.entry, s.locked, s.account, s.instance, s.oldData, true) else s
        }

    override suspend fun quickUnlock(screen: LockedScreen): QuickUnlockResult {
        asked += screen
        hold?.let { return it.await() }
        if (throwing) throw IllegalStateException("the engine's fault")
        return answer ?: fake.quickUnlock(screen)
    }
}

/**
 * The iPhone's model over a locked account, built in front (or after [leave] where it is given, before its first
 * drawing), with quick unlock offered from the start where [offered] says so. The fake answers a cancelled prompt
 * unless [setUp] says otherwise. Every change the screens' watcher hands is kept in [parts].
 */
private class ByItselfBed(offered: Boolean = true, leave: ((IphoneTrustModel) -> Unit)? = null, setUp: ByItselfApi.() -> Unit = {}) {
    /** The model's clock, in milliseconds; it stands until a test moves it. */
    var now = 0L
    val crashes = Crashes()
    val api = ByItselfApi(fake(FakeScene.LOCKED)).also { a ->
        a.fake.script.biometricAvailable = true
        a.fake.script.quickUnlock = offered
        a.fake.publish()
        a.answer = QuickUnlockResult.CANCELLED
        a.setUp()
    }
    val m: IphoneTrustModel = IphoneTrustModel(api, crashes.scope, JOIN_BASE, { now }, { false }, {}, { null }, {}).also {
        assertTrue(it.asksQuickByItself, "the app's model asks by itself")
        leave?.invoke(it)
        it.onSnapshot(api.snapshot)
    }
    val parts = ArrayList<IphoneScreenPart>()
    val screens = IphoneScreens(m, crashes.scope, { parts += it })

    fun seen() = m.onSnapshot(api.snapshot)

    fun offered(on: Boolean) {
        api.fake.script.quickUnlock = on
        api.fake.publish()
        seen()
    }

    fun shown(): LockedScreen = assertNotNull(api.snapshot.locked, "the bed: the lock screen is on show")

    fun all(): List<IphoneRow> = ArrayList<IphoneRow>().also { out -> IphoneForm.walk(screens.rows.rows) { out += it } }

    fun quick(): IphoneRow.Press = assertIs<IphoneRow.Press>(all().single { it.id == QUICK }, QUICK)

    fun press() {
        quick().tap.press(emptyMap())
        seen()
    }

    /** A real trip to the background and back, the lock on show at the return. */
    fun backAndForth() {
        m.backgrounded()
        seen()
        m.returnedToForeground()
        seen()
    }

    /** The scene made inactive and active again, as the system's own prompt makes it. */
    fun awayAndBack() {
        m.wentAway()
        seen()
        m.returnedToForeground()
        seen()
    }

    fun saidWords(): String? = m.saidOn(api.snapshot)?.let { IphoneSentences.said(it)?.shown() }

    /** The open vault left alone in front for its whole idle window: the model's tick locks it. */
    fun idleOut() {
        assertEquals(AppPhase.UNLOCKED, api.snapshot.phase, "the bed: open before the idle limit")
        now += m.autoLockMs()
        m.tick()
        assertEquals(AppPhase.LOCKED, api.snapshot.phase, "the bed: locked by the idle limit")
    }

    companion object {
        const val QUICK = "lock.quick"
    }
}

/**
 * The lock screen's quick unlock asked for by the model itself, without a press: once when the app comes to the front
 * on a lock that offers it, never again after a cancel until a real trip to the background, and never over a lock the
 * person just made in front.
 */
class IphoneLockQuickUnlockByItselfTest {
    /** Attack: no ask at the launch on a lock that offers quick unlock, or a second one at later drawings and ticks. */
    @Test
    fun aLaunchOnALockThatOffersItAsksOnceWithoutAPress() {
        val b = ByItselfBed()
        assertEquals(1, b.api.asked.size, "asked once at the launch")
        assertSame(b.shown(), b.api.asked.single(), "with the lock screen on show")
        for (i in 0 until 6) {
            b.seen()
            b.m.tick()
            b.m.touched()
        }
        assertEquals(1, b.api.asked.size, "no more asks at later drawings and ticks")
        assertTrue(b.quick().enabled, "the press stays")
        b.crashes.none()

        // The prompt that opens the vault: one ask, the vault open.
        val opened = ByItselfBed { answer = null }
        assertEquals(1, opened.api.asked.size, "an opening launch: asked once")
        assertEquals(AppPhase.UNLOCKED, opened.api.snapshot.phase, "the vault opened")
        opened.crashes.none()
    }

    /** Attack: a second prompt after a cancelled one when the system's own sheet makes the scene inactive and active. */
    @Test
    fun noSecondAskAfterAnEndedAskUntilAPress() {
        val ends: List<ByItselfApi.() -> Unit> = listOf(
            { answer = QuickUnlockResult.CANCELLED },
            { answer = QuickUnlockResult.USE_PASSWORD },
            { answer = QuickUnlockResult.FAILED },
            { throwing = true },
        )
        for (i in 0 until minOf(ends.size, 8)) {
            val b = ByItselfBed(setUp = ends[i])
            assertEquals(1, b.api.asked.size, "end $i: asked once")
            for (n in 0 until 3) b.awayAndBack()
            assertEquals(1, b.api.asked.size, "end $i: no ask at the scene's own inactive and active")
            b.api.throwing = false
            b.api.answer = QuickUnlockResult.CANCELLED
            assertTrue(b.quick().enabled, "end $i: the press is on")
            b.press()
            assertEquals(2, b.api.asked.size, "end $i: the press asks once")
            assertSame(b.shown(), b.api.asked.last(), "end $i: for the lock on show")
            b.seen()
            assertEquals(2, b.api.asked.size, "end $i: nothing more")
        }
    }

    /** Attack: no ask at a return from the background, or one at a return with no trip to the background. */
    @Test
    fun aReturnFromTheBackgroundAsksOnceAndOnlyThen() {
        val b = ByItselfBed()
        assertEquals(1, b.api.asked.size, "the bed: the launch's ask")
        b.backAndForth()
        assertEquals(2, b.api.asked.size, "one new ask at the return")
        assertSame(b.shown(), b.api.asked.last(), "with the lock on show")
        b.awayAndBack()
        b.seen()
        assertEquals(2, b.api.asked.size, "no ask without a trip to the background")
        b.backAndForth()
        assertEquals(3, b.api.asked.size, "one at the next return from the background")
        b.crashes.none()
    }

    /** Attack: a prompt meeting the person who just locked the open vault in front. */
    @Test
    fun aLockMadeInFrontAsksNothing() {
        // No ask was made since the launch (not offered then): the vault opened by the master password.
        val b = ByItselfBed(offered = false)
        assertTrue(b.api.asked.isEmpty(), "the bed: nothing offered, nothing asked")
        b.m.run({ unlock(b.shown(), FakeScenes.PASSWORD) })
        b.seen()
        assertEquals(AppPhase.UNLOCKED, b.api.snapshot.phase, "the bed: opened by the master password")
        b.api.fake.script.quickUnlock = true
        b.api.fake.publish()
        b.seen()
        b.screens.actions.lock()
        b.seen()
        assertTrue(b.shown().quickUnlock, "the bed: offered on the new lock")
        b.seen()
        b.m.tick()
        assertTrue(b.api.asked.isEmpty(), "no ask after the Lock press")
        assertTrue(b.quick().enabled, "the press is on")
        b.backAndForth()
        assertEquals(1, b.api.asked.size, "one ask at the return from the background")

        // The launch's ask opened the vault: the Lock press afterwards asks nothing either.
        val c = ByItselfBed { answer = null }
        assertEquals(AppPhase.UNLOCKED, c.api.snapshot.phase, "the bed: opened at the launch")
        c.screens.actions.lock()
        c.seen()
        assertTrue(c.shown().quickUnlock, "the bed: offered on the new lock")
        c.seen()
        assertEquals(1, c.api.asked.size, "no ask after the Lock press")
        b.crashes.none()
        c.crashes.none()
    }

    /**
     * The launch's ask ended, then an unlock by the master password still running when the app goes to the background
     * ends while away; the app comes back with no new drawing handed to the model.
     */
    private fun openedWhileAway(): ByItselfBed {
        val b = ByItselfBed()
        assertEquals(1, b.api.asked.size, "the bed: the launch's ask")
        b.api.fake.script.holdNext()
        b.m.run({ unlock(b.shown(), FakeScenes.PASSWORD) })
        assertTrue(b.api.snapshot.busy, "the bed: the unlock is running")
        b.m.backgrounded()
        assertEquals(AppPhase.LOCKED, b.api.snapshot.phase, "the bed: still locked as the app leaves")
        b.api.fake.script.releaseHold()
        b.m.returnedToForeground()
        return b
    }

    /** Attack: an unlock that ended while away left open behind the app, or met by more than one prompt at the return. */
    @Test
    fun anUnlockThatEndedAwayIsLockedAndTheReturnAsksOnce() {
        val b = openedWhileAway()
        assertEquals(AppPhase.LOCKED, b.api.snapshot.phase, "locked at the return")
        assertNull(b.m.content.value, "nothing open")
        assertEquals(2, b.api.asked.size, "one ask at the return")
        assertSame(b.shown(), b.api.asked.last(), "with the lock on show")
        b.seen()
        b.m.tick()
        assertEquals(2, b.api.asked.size, "no second ask")
        assertTrue(b.quick().enabled, "the press is on")
        b.backAndForth()
        assertEquals(3, b.api.asked.size, "one ask at the next return from the background")
        b.crashes.none()
    }

    /** Attack: a prompt meeting the person whose open vault the idle limit locked in front. */
    @Test
    fun theIdleLimitLockingInFrontAsksNothing() {
        // Opened by the master password in front, the offer on: the idle limit locks it.
        val b = ByItselfBed(offered = false)
        b.m.run({ unlock(b.shown(), FakeScenes.PASSWORD) })
        b.seen()
        assertEquals(AppPhase.UNLOCKED, b.api.snapshot.phase, "the bed: opened by the master password")
        b.api.fake.script.quickUnlock = true
        b.api.fake.publish()
        b.seen()
        b.idleOut()
        b.seen()
        assertTrue(b.shown().quickUnlock, "the bed: offered on the new lock")
        b.seen()
        b.m.tick()
        assertTrue(b.api.asked.isEmpty(), "no ask after the idle lock")
        assertTrue(b.quick().enabled, "the press is on")
        b.backAndForth()
        assertEquals(1, b.api.asked.size, "one ask at the return from the background")

        // The vault opened while away is locked there: the return asks once, and the idle window then finds nothing open.
        val c = openedWhileAway()
        assertEquals(AppPhase.LOCKED, c.api.snapshot.phase, "locked at the return")
        assertEquals(2, c.api.asked.size, "one ask at the return")
        c.now += c.m.autoLockMs()
        c.m.tick()
        c.seen()
        assertTrue(c.shown().quickUnlock, "the bed: offered on the lock")
        assertNull(c.m.content.value, "nothing open")
        assertEquals(2, c.api.asked.size, "no ask after the idle window")
        b.crashes.none()
        c.crashes.none()
    }

    /** Attack: an ask while the app is not in front, or none at its return. */
    @Test
    fun aModelBuiltAwayAsksOnlyAtTheReturn() {
        val leaves: List<(IphoneTrustModel) -> Unit> = listOf({ it.wentAway() }, { it.backgrounded() })
        for (i in 0 until minOf(leaves.size, 4)) {
            val b = ByItselfBed(leave = leaves[i])
            b.seen()
            b.m.tick()
            assertTrue(b.api.asked.isEmpty(), "leave $i: nothing asked while away")
            b.m.returnedToForeground()
            b.seen()
            assertEquals(1, b.api.asked.size, "leave $i: one ask at the return")
            assertSame(b.shown(), b.api.asked.single(), "leave $i: with the lock on show")
            b.seen()
            assertEquals(1, b.api.asked.size, "leave $i: no second one")
            b.crashes.none()
        }
    }

    /** Attack: an ask without the offer, while busy or over one awaited, or one more when the offer comes later. */
    @Test
    fun noAskWithoutTheOfferWhileBusyOrAwaitedAndAtMostOneForTheArrival() {
        val off = ByItselfBed(offered = false)
        off.seen()
        assertTrue(off.api.asked.isEmpty(), "not offered: nothing asked")
        off.offered(true)
        assertEquals(1, off.api.asked.size, "the offer came on the same lock: one ask")
        off.offered(false)
        off.offered(true)
        off.seen()
        assertEquals(1, off.api.asked.size, "a new lock screen object for the same lock: no second ask")
        off.crashes.none()

        val busy = ByItselfBed { this.busy = true }
        busy.seen()
        busy.m.tick()
        assertTrue(busy.api.asked.isEmpty(), "busy: nothing asked")
        busy.api.busy = false
        busy.seen()
        busy.seen()
        assertTrue(busy.api.asked.size <= 1, "at most one once the engine is free: ${busy.api.asked.size}")
        busy.crashes.none()

        val hold = CompletableDeferred<QuickUnlockResult>()
        val awaited = ByItselfBed { this.hold = hold }
        assertEquals(1, awaited.api.asked.size, "the bed: one awaited")
        assertTrue(awaited.m.lockQuickAwaited, "the bed: awaited")
        awaited.offered(false)
        awaited.offered(true)
        awaited.seen()
        awaited.m.wentAway()
        awaited.m.returnedToForeground()
        awaited.seen()
        assertEquals(1, awaited.api.asked.size, "nothing more while one is awaited")
        hold.complete(QuickUnlockResult.CANCELLED)
        awaited.seen()
        assertEquals(1, awaited.api.asked.size, "nothing more after it ended")
        awaited.crashes.none()
    }

    /** Attack: the press left off after the automatic ask ends, with no redraw handed for its end. */
    @Test
    fun thePressComesBackWhenTheAutomaticAskEnds() {
        val hold = CompletableDeferred<QuickUnlockResult>()
        val b = ByItselfBed { this.hold = hold }
        assertEquals(1, b.api.asked.size, "the bed: asked")
        assertFalse(b.quick().enabled, "the press is off while the automatic ask is awaited")
        b.parts.clear()
        hold.complete(QuickUnlockResult.CANCELLED)
        assertTrue(IphoneScreenPart.LOCK_QUICK in b.parts, "a redraw is handed at the end: ${b.parts}")
        assertFalse(b.m.lockQuickAwaited, "nothing awaited")
        assertTrue(b.quick().enabled, "the press is on again")
        assertNull(b.saidWords(), "a cancelled ask says nothing")
        b.crashes.none()
    }

    /** Attack: a failed automatic ask said in other words, in another place, twice, or with the press left off. */
    @Test
    fun aFailedAutomaticAskSaysWhatThePressSaysOnce() {
        val pressed = ByItselfBed()
        pressed.api.answer = QuickUnlockResult.USE_PASSWORD
        pressed.press()
        val pressedSaid = assertNotNull(pressed.m.saidOn(pressed.api.snapshot), "the bed: the press says it")
        val pressedWords = assertNotNull(pressed.saidWords(), "the bed: words")
        pressed.crashes.none()

        val b = ByItselfBed { answer = QuickUnlockResult.USE_PASSWORD }
        assertEquals(1, b.api.asked.size, "the bed: the automatic ask")
        val said = assertNotNull(b.m.saidOn(b.api.snapshot), "said")
        assertEquals(pressedSaid.section, said.section, "where the press says it")
        assertEquals(AppPhase.LOCKED, said.place.phase, "on the lock screen")
        assertEquals(pressedWords, b.saidWords(), "in the press's words")
        val expected = IphoneText.ph(IphonePlaceholder.QUICK_UNLOCK_USE_PASSWORD).shown()
        assertEquals(expected, b.saidWords(), "the use-password line")
        b.seen()
        b.m.tick()
        assertEquals(1, b.api.asked.size, "said once: nothing asked again")
        assertEquals(expected, b.saidWords(), "the one line stands")
        assertTrue(b.quick().enabled, "the press is on")
        b.crashes.none()
    }
}
