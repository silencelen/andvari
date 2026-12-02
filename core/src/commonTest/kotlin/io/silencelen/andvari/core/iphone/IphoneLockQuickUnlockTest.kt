package io.silencelen.andvari.core.iphone

import io.silencelen.andvari.core.app.AppApi
import io.silencelen.andvari.core.app.AppPhase
import io.silencelen.andvari.core.app.AppSnapshot
import io.silencelen.andvari.core.app.LockedScreen
import io.silencelen.andvari.core.app.MasterPasswordPrompt
import io.silencelen.andvari.core.app.QuickUnlockResult
import io.silencelen.andvari.core.app.VaultUnlockResult
import io.silencelen.andvari.core.app.fake.FakeAppApi
import io.silencelen.andvari.core.app.fake.FakeScene
import io.silencelen.andvari.core.app.fake.FakeScenes
import kotlinx.coroutines.CompletableDeferred
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNotSame
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

/**
 * The engine's fake, keeping every quick unlock and every unlock asked for; a quick unlock answers [answer] where it is
 * set, waits for [hold] where it is set, and throws where [throwing] is set. Its snapshot can say busy, and can be
 * replaced by [set].
 */
private class QuickApi(val fake: FakeAppApi) : AppApi by fake {
    val asked = ArrayList<LockedScreen>()
    val unlocks = ArrayList<String>()
    var answer: QuickUnlockResult? = null
    var hold: CompletableDeferred<QuickUnlockResult>? = null
    var throwing = false
    var busy = false
    var set: AppSnapshot? = null

    /** Run as a quick unlock answers, before its answer is handed back: where the engine changes its lock screen. */
    var atAnswer: (() -> Unit)? = null

    override val snapshot: AppSnapshot
        get() {
            val s = set ?: fake.snapshot
            return if (busy) AppSnapshot(s.phase, s.entry, s.locked, s.account, s.instance, s.oldData, true) else s
        }

    override suspend fun quickUnlock(screen: LockedScreen): QuickUnlockResult {
        asked += screen
        val r = hold?.await() ?: run {
            if (throwing) throw IllegalStateException("the engine's fault")
            answer ?: fake.quickUnlock(screen)
        }
        atAnswer?.invoke()
        return r
    }

    override suspend fun unlock(screen: LockedScreen, password: String): VaultUnlockResult {
        unlocks += password
        return fake.unlock(screen, password)
    }
}

/** The iPhone's model and screens over a locked account whose lock screen offers quick unlock. */
private class QuickBed(scene: FakeScene = FakeScene.LOCKED) {
    val crashes = Crashes()
    val api = QuickApi(fake(scene))
    val m = model(api, crashes)
    val screens = IphoneScreens(m, crashes.scope, {})

    /** A form whose taps hold whatever the screen's key is now, so that a hand-built list can be tapped. */
    val form = IphoneForm(m, null, {}, {})

    init {
        offered(true)
        assertTrue(shown().quickUnlock, "the bed: quick unlock offered")
    }

    fun seen() = m.onSnapshot(api.snapshot)

    fun offered(on: Boolean) {
        api.fake.script.biometricAvailable = true
        api.fake.script.quickUnlock = on
        api.fake.publish()
        seen()
    }

    fun shown(): LockedScreen = assertNotNull(api.snapshot.locked, "the bed: the lock screen is on show")

    fun all(list: IphoneRowList = screens.rows): List<IphoneRow> = ArrayList<IphoneRow>().also { out -> IphoneForm.walk(list.rows) { out += it } }

    fun ids(list: IphoneRowList = screens.rows): List<String> = all(list).map { it.id }.filter { !it.startsWith("frame.") }

    fun quick(list: IphoneRowList = screens.rows): IphoneRow.Press = assertIs<IphoneRow.Press>(all(list).single { it.id == QUICK }, QUICK)

    fun tap() {
        quick().tap.press(emptyMap())
        seen()
    }

    /** The lock screen's list built over [form] for the snapshot on show. */
    fun list(): IphoneRowList = IphoneLockRows.locked(form, m, "case", { api.snapshot }, screens.actions)

    fun said() = m.saidOn(api.snapshot)

    /** [locked] set as the lock screen on show. */
    fun lockWith(locked: LockedScreen, busy: Boolean = false): LockedScreen {
        val s = api.fake.snapshot
        api.set = AppSnapshot(AppPhase.LOCKED, null, locked, null, s.instance, s.oldData, busy)
        seen()
        return locked
    }

    companion object {
        const val QUICK = "lock.quick"
        const val UNLOCK = "lock.unlock"
        const val UNLOCKING = "lock.unlocking"
        const val FIELD = "lock.password"
        const val SIGN_IN_AGAIN = "lock.signInAgain"
    }
}

/**
 * The lock screen's quick unlock press: drawn where the engine offers it, in the place and look of the other phone's,
 * asking once for the lock screen on show and saying each answer as the other phone says it.
 */
class IphoneLockQuickUnlockTest {
    private val button: IphonePlaceholder = IphonePlaceholder.QUICK_UNLOCK_BUTTON

    private fun placeholderOf(t: IphoneText, what: String): IphonePlaceholder = assertIs<IphoneText.Ph>(t, what).placeholder

    /** Attack: a press without the offer, a quiet line left in its place, a press out of place or in another look. */
    @Test
    fun onePressWhereTheEngineOffersItAndNoneElse() {
        val b = QuickBed()
        val with = b.ids()
        b.offered(false)
        assertFalse(b.shown().quickUnlock, "the bed: not offered")
        val without = b.ids()
        assertTrue(without.none { it.startsWith(QuickBed.QUICK) || it.endsWith(".notDrawn") }, "no press and no quiet line: $without")
        assertEquals(1, with.count { it == QuickBed.QUICK }, "one press: $with")
        assertTrue(with.none { it.endsWith(".notDrawn") }, "no quiet line: $with")
        assertEquals(without, with.filter { it != QuickBed.QUICK }, "every other id as before")
        assertEquals(with.indexOf(QuickBed.UNLOCK) + 1, with.indexOf(QuickBed.QUICK), "right under the unlock: $with")

        b.offered(true)
        val p = b.quick()
        assertSame(button, placeholderOf(p.label, "the label"))
        assertEquals(IphonePressStyle.SECOND, p.style, "a second-style press")
        assertTrue(p.sends.isEmpty(), "it sends no field: ${p.sends}")
        assertTrue(p.enabled && !p.busy, "enabled, not busy")

        // Busy: under the unlocking line. Signed out by the server: above the sign-in-again press.
        val c = QuickBed()
        val shown = c.shown()
        c.lockWith(LockedScreen(shown.prompt, true, true, false, false), busy = true)
        val ids = c.ids(c.list())
        assertEquals(ids.indexOf(QuickBed.UNLOCKING) + 1, ids.indexOf(QuickBed.QUICK), "under the unlocking line: $ids")
        assertEquals(ids.indexOf(QuickBed.QUICK) + 1, ids.indexOf(QuickBed.SIGN_IN_AGAIN), "above the sign-in-again press: $ids")
        assertEquals(ids.distinct(), ids, "no id twice")
        b.crashes.none()
        c.crashes.none()
    }

    /** Attack: a double tap or a direct call asking twice, another screen asked for, or a press left on while it runs. */
    @Test
    fun aTapAsksOnceWithTheStandingScreenAndThePressIsOffWhileAwaitedOrBusy() {
        val b = QuickBed()
        val shown = b.shown()
        val hold = CompletableDeferred<QuickUnlockResult>()
        b.api.hold = hold
        val kept = b.quick()
        kept.tap.press(emptyMap())
        b.seen()
        assertEquals(1, b.api.asked.size, "asked once")
        assertSame(shown, b.api.asked.single(), "with the lock screen on show")
        kept.tap.press(emptyMap())
        b.quick().tap.press(emptyMap())
        var answered = false
        var answer: QuickUnlockResult? = QuickUnlockResult.FAILED
        b.screens.actions.quickUnlock(shown) { answered = true; answer = it }
        assertEquals(1, b.api.asked.size, "nothing more asked while it is awaited")
        assertTrue(answered && answer == null, "a direct call is answered with nothing at once")
        assertFalse(b.quick().enabled, "the press is off while awaited")
        hold.complete(QuickUnlockResult.CANCELLED)
        b.seen()
        assertTrue(b.quick().enabled, "the press is on again")
        b.crashes.none()

        val busy = QuickBed()
        busy.api.busy = true
        busy.seen()
        val drawnBusy = busy.quick(busy.list())
        assertFalse(drawnBusy.enabled, "the press is off while the app is busy")
        drawnBusy.tap.press(emptyMap())
        busy.screens.actions.quickUnlock(busy.shown()) {}
        assertTrue(busy.api.asked.isEmpty(), "nothing asked while the app is busy")
        busy.crashes.none()
    }

    /** What the lock screen says for [r] as the other phone says it; null where it says nothing. */
    private fun expectedFor(r: QuickUnlockResult, retryAfterSeconds: Int): IphoneText? = when (r) {
        QuickUnlockResult.DONE, QuickUnlockResult.CANCELLED -> null
        QuickUnlockResult.USE_PASSWORD -> IphoneText.ph(IphonePlaceholder.QUICK_UNLOCK_USE_PASSWORD)
        QuickUnlockResult.TURNED_OFF -> IphoneText.ph(IphonePlaceholder.QUICK_UNLOCK_TURNED_OFF)
        QuickUnlockResult.SERVER_BLOCKED -> IphoneText.forResult(VaultUnlockResult.SERVER_BLOCKED, retryAfterSeconds)
        else -> IphoneText.forResult(r, retryAfterSeconds)
    }

    /** Attack: a cancelled prompt or an opened vault said, an answer said elsewhere or in other words. */
    @Test
    fun eachResultIsSaidAsTheOtherPhoneSaysIt() {
        val results = QuickUnlockResult.entries
        assertTrue(results.size <= 64, "the bed: a bounded walk")
        for (i in 0 until minOf(results.size, 64)) {
            val r = results[i]
            val b = QuickBed()
            b.api.answer = if (r == QuickUnlockResult.DONE) null else r
            b.tap()
            assertEquals(1, b.api.asked.size, "$r: asked once")
            val said = b.said()
            if (r == QuickUnlockResult.DONE) {
                assertEquals(AppPhase.UNLOCKED, b.api.snapshot.phase, "the bed: the vault opened")
                assertNull(said, "an opened vault says nothing")
            } else {
                val expected = expectedFor(r, said?.retryAfterSeconds ?: 0)
                if (expected == null) {
                    assertNull(said, "$r: nothing said")
                } else {
                    val s = assertNotNull(said, "$r: said")
                    assertNull(s.section, "$r: under the screen's top, as the unlock's answers")
                    assertEquals(AppPhase.LOCKED, s.place.phase, "$r: on the lock screen")
                    assertEquals(expected.shown(), IphoneSentences.said(s)?.shown(), "$r: its words")
                }
            }
            b.crashes.none()
        }
    }

    /** Attack: a press kept from an earlier lock or another account's lock screen, or a direct call with it, that asks. */
    @Test
    fun aPressOrACallForALockScreenNoLongerOnShowAsksNothing() {
        val b = QuickBed()
        val old = b.shown()
        val kept = b.quick()
        b.m.run({ unlock(old, FakeScenes.PASSWORD) })
        b.seen()
        assertEquals(AppPhase.UNLOCKED, b.api.snapshot.phase, "the bed: opened")
        b.screens.actions.lock()
        b.seen()
        val again = b.shown()
        assertNotSame(old, again, "the bed: a new lock screen")
        assertTrue(again.quickUnlock, "the bed: offered again")
        kept.tap.press(emptyMap())
        b.screens.actions.quickUnlock(old) {}
        assertTrue(b.api.asked.isEmpty(), "nothing asked for the earlier lock: ${b.api.asked.size}")
        b.tap()
        assertSame(again, b.api.asked.single(), "the press drawn now asks for the lock on show")
        b.crashes.none()

        val c = QuickBed()
        val first = c.shown()
        val keptFirst = c.quick()
        val other = LockedScreen(MasterPasswordPrompt("bo@example.com", first.prompt.instance, "another"), true, false, false, false)
        c.lockWith(other)
        keptFirst.tap.press(emptyMap())
        c.screens.actions.quickUnlock(first) {}
        assertTrue(c.api.asked.isEmpty(), "nothing asked for the lock no longer on show")
        c.crashes.none()
    }

    /** Attack: the press left off after an answer, a throw or a cancelled ask, or after the vault opened another way. */
    @Test
    fun theAwaitedMarkGoesAtEveryEnd() {
        val answered = QuickBed()
        answered.api.answer = QuickUnlockResult.USE_PASSWORD
        answered.tap()
        assertTrue(answered.quick().enabled, "after an answer: on")
        answered.tap()
        assertEquals(2, answered.api.asked.size, "after an answer: asks again")
        answered.crashes.none()

        val thrown = QuickBed()
        thrown.api.throwing = true
        thrown.tap()
        thrown.api.throwing = false
        thrown.api.answer = QuickUnlockResult.CANCELLED
        assertTrue(thrown.quick().enabled, "after a throw: on")
        thrown.tap()
        assertEquals(2, thrown.api.asked.size, "after a throw: asks again")

        val cut = QuickBed()
        cut.api.hold = CompletableDeferred()
        val job = assertNotNull(cut.m.quickUnlockFromLock(cut.shown()) {}, "the bed: launched")
        assertFalse(cut.quick().enabled, "the bed: awaited")
        job.cancel()
        cut.seen()
        cut.api.hold = null
        cut.api.answer = QuickUnlockResult.CANCELLED
        assertTrue(cut.quick().enabled, "after a cancelled ask: on")
        cut.tap()
        assertEquals(2, cut.api.asked.size, "after a cancelled ask: asks again")
        cut.crashes.none()

        val opened = QuickBed()
        val hold = CompletableDeferred<QuickUnlockResult>()
        opened.api.hold = hold
        opened.tap()
        assertFalse(opened.quick().enabled, "the bed: awaited")
        opened.m.run({ unlock(opened.shown(), FakeScenes.PASSWORD) })
        opened.seen()
        assertEquals(AppPhase.UNLOCKED, opened.api.snapshot.phase, "the bed: opened by the master password")
        opened.screens.actions.lock()
        opened.seen()
        assertFalse(opened.m.lockQuickAwaited, "at the next lock: nothing awaited")
        opened.api.hold = CompletableDeferred()
        assertNotNull(opened.m.quickUnlockFromLock(opened.shown()) {}, "at the next lock: launched")
        assertEquals(2, opened.api.asked.size, "at the next lock: asks again")
        // The first ask's late end does not free the second one.
        hold.complete(QuickUnlockResult.CANCELLED)
        opened.seen()
        assertTrue(opened.m.lockQuickAwaited, "the second ask still awaited")
        assertFalse(opened.quick().enabled, "the press off while the second is awaited")
        opened.crashes.none()
    }

    /** Attack: an earlier ask's late answer said on a lock screen that came after an open and a new lock. */
    @Test
    fun aLateAnswerIsNotSaidOnALaterLockScreen() {
        val late = listOf(QuickUnlockResult.USE_PASSWORD, QuickUnlockResult.FAILED, QuickUnlockResult.TURNED_OFF, QuickUnlockResult.STALE)
        for (i in 0 until minOf(late.size, 8)) {
            val r = late[i]
            val b = QuickBed()
            val hold = CompletableDeferred<QuickUnlockResult>()
            b.api.hold = hold
            val first = b.shown()
            b.tap()
            b.m.run({ unlock(b.shown(), FakeScenes.PASSWORD) })
            b.seen()
            assertEquals(AppPhase.UNLOCKED, b.api.snapshot.phase, "$r")
            b.screens.actions.lock()
            b.seen()
            val second = b.shown()
            assertNotSame(first, second, "$r")
            hold.complete(r)
            b.seen()
            assertSame(second, b.shown(), "$r")
            assertNull(b.said(), "$r")
            assertFalse(b.m.lockQuickAwaited, "$r")
            b.crashes.none()
        }
    }

    /** The answers after which the engine no longer offers quick unlock, and builds its lock screen anew. */
    private val offerEnding = listOf(QuickUnlockResult.TURNED_OFF, QuickUnlockResult.IDENTITY_FAULT)

    /** At the answer the engine takes the offer away, as it does for these answers: a new lock screen object. */
    private fun QuickBed.offerEndsAtAnswer() {
        api.atAnswer = {
            api.fake.script.quickUnlock = false
            api.fake.publish()
        }
    }

    /** What the model says for [r] on a lock screen the answer leaves as it was. */
    private fun wordsWhereTheScreenStays(r: QuickUnlockResult): String? {
        val b = QuickBed()
        b.api.answer = r
        b.tap()
        val said = assertNotNull(b.said(), "$r: the bed: said where the screen stays")
        b.crashes.none()
        return IphoneSentences.said(said)?.shown()
    }

    /** Attack: an answer that took the offer away kept quiet on the very lock screen that asked, still on show. */
    @Test
    fun anAnswerThatChangesTheOfferIsSaidOnTheLockScreenThatAsked() {
        for (i in 0 until minOf(offerEnding.size, 8)) {
            val r = offerEnding[i]
            val expected = assertNotNull(wordsWhereTheScreenStays(r), "$r: the model has words for it")
            val b = QuickBed()
            val first = b.shown()
            b.api.answer = r
            b.offerEndsAtAnswer()
            b.tap()
            assertEquals(1, b.api.asked.size, "$r: asked once")
            assertEquals(AppPhase.LOCKED, b.api.snapshot.phase, "$r: still locked")
            val now = b.shown()
            assertNotSame(first, now, "$r: the bed: a new lock screen object")
            assertFalse(now.quickUnlock, "$r: the bed: no offer now")
            val said = assertNotNull(b.said(), "$r: said on the lock screen that asked")
            assertNull(said.section, "$r: under the screen's top")
            assertEquals(AppPhase.LOCKED, said.place.phase, "$r: on the lock screen")
            assertEquals(expected, IphoneSentences.said(said)?.shown(), "$r: its words")
            assertFalse(b.m.lockQuickAwaited, "$r: the mark is gone")
            b.seen()
            assertEquals(expected, b.said()?.let { IphoneSentences.said(it)?.shown() }, "$r: said once, and it stands")
            assertEquals(1, b.api.asked.size, "$r: nothing asked again")
            b.crashes.none()
        }
    }

    /** Attack: such an answer, come late, said on a lock screen that came after an open and a new lock. */
    @Test
    fun anAnswerThatChangesTheOfferIsNotSaidOnALaterLockScreen() {
        for (i in 0 until minOf(offerEnding.size, 8)) {
            val r = offerEnding[i]
            val b = QuickBed()
            val hold = CompletableDeferred<QuickUnlockResult>()
            b.api.hold = hold
            val first = b.shown()
            b.tap()
            b.m.run({ unlock(b.shown(), FakeScenes.PASSWORD) })
            b.seen()
            assertEquals(AppPhase.UNLOCKED, b.api.snapshot.phase, "$r: the bed: opened")
            b.screens.actions.lock()
            b.seen()
            val second = b.shown()
            assertNotSame(first, second, "$r: the bed: a new lock")
            b.offerEndsAtAnswer()
            hold.complete(r)
            b.seen()
            assertEquals(AppPhase.LOCKED, b.api.snapshot.phase, "$r: still locked")
            assertNotSame(second, b.shown(), "$r: the bed: the later lock screen built anew")
            assertNull(b.said(), "$r: nothing said on the later lock screen")
            assertFalse(b.m.lockQuickAwaited, "$r")
            b.crashes.none()
        }
    }

    /** Attack: a press kept from the lock screen object before its offer changed that asks when pressed afterwards. */
    @Test
    fun aPressKeptFromBeforeTheOfferChangedAsksNothing() {
        for (i in 0 until minOf(offerEnding.size, 8)) {
            val r = offerEnding[i]
            val b = QuickBed()
            val before = b.shown()
            val kept = b.quick()
            b.api.answer = r
            b.offerEndsAtAnswer()
            b.tap()
            assertEquals(1, b.api.asked.size, "$r: the bed: asked once")
            b.api.atAnswer = null
            assertNotSame(before, b.shown(), "$r: the bed: the offer changed")
            kept.tap.press(emptyMap())
            b.seen()
            b.screens.actions.quickUnlock(before) {}
            assertEquals(1, b.api.asked.size, "$r: the kept press asks nothing while no offer stands")
            b.offered(true)
            assertTrue(b.shown().quickUnlock, "$r: the bed: offered again")
            assertNotSame(before, b.shown(), "$r: the bed: another lock screen object")
            kept.tap.press(emptyMap())
            b.seen()
            b.screens.actions.quickUnlock(before) {}
            assertEquals(1, b.api.asked.size, "$r: the kept press asks nothing when offered again")
            b.crashes.none()
        }
    }

    /** Attack: the typed text read, sent, emptied or lost by the quick press. */
    @Test
    fun theTypedTextStandsAndNeverReachesTheEngine() {
        val typed = "Zq7-quick-typed-text-42"
        val results = QuickUnlockResult.entries
        for (i in 0 until minOf(results.size, 64)) {
            val r = results[i]
            if (r == QuickUnlockResult.DONE) continue
            val b = QuickBed()
            b.api.answer = r
            b.form.typed(QuickBed.FIELD, typed)
            b.quick(b.list()).tap.press(mapOf(QuickBed.FIELD to typed))
            b.seen()
            assertEquals(1, b.api.asked.size, "$r: the bed: asked")
            assertEquals(0, b.form.resetOf(QuickBed.FIELD), "$r: the field not emptied")
            assertFalse(b.form.running(QuickBed.QUICK), "$r: the press free")
            assertTrue(b.api.unlocks.isEmpty(), "$r: no unlock asked")
            val words = b.said()?.let { IphoneSentences.said(it) }?.shown().orEmpty()
            assertFalse(words.contains(typed), "$r: not in the said line")
            b.crashes.none()
        }
        val t = QuickBed()
        t.api.throwing = true
        t.quick(t.list()).tap.press(mapOf(QuickBed.FIELD to typed))
        t.seen()
        assertEquals(0, t.form.resetOf(QuickBed.FIELD), "a throw: the field not emptied")
        assertTrue(t.api.unlocks.isEmpty(), "a throw: no unlock asked")
    }
}
