package io.silencelen.andvari.core.iphone

import io.silencelen.andvari.core.app.AppApi
import io.silencelen.andvari.core.app.AppPhase
import io.silencelen.andvari.core.app.EntryScreen
import io.silencelen.andvari.core.app.content.FakeVaultContent
import io.silencelen.andvari.core.app.content.VaultContent
import io.silencelen.andvari.core.app.fake.FakeAppApi
import io.silencelen.andvari.core.app.fake.FakeScene
import io.silencelen.andvari.core.app.fake.FakeScenes
import io.silencelen.andvari.core.crypto.KeysGoneException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Runnable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlin.coroutines.CoroutineContext
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNotSame
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The open vault under the lock clock: its idle window, the background, the return, and the clock itself. */
class IphoneLockClockTest {
    private val window = IphoneTrustModel.DEFAULT_AUTO_LOCK_MS

    /** Attack: an open vault left alone stays open; a touch must start the window again, and the background locks it. */
    @Test
    fun anOpenVaultLocksAfterTheIdleWindowAndWhenTheAppIsBackgrounded() {
        val b = KitBed(FakeScene.VAULTS)
        assertEquals(AppPhase.UNLOCKED, b.api.snapshot.phase)
        b.clock.now += window - 1
        b.m.tick()
        assertEquals(AppPhase.UNLOCKED, b.api.snapshot.phase)
        b.m.touched()
        b.clock.now += window - 1
        b.m.tick()
        assertEquals(AppPhase.UNLOCKED, b.api.snapshot.phase, "a touch starts the window again")
        b.clock.now += 1
        b.m.tick()
        assertEquals(AppPhase.LOCKED, b.api.snapshot.phase)

        val other = KitBed(FakeScene.VAULTS)
        other.m.backgrounded()
        assertEquals(AppPhase.LOCKED, other.api.snapshot.phase)
        b.crashes.none()
    }

    /** Attack: a link opens over the kit before the vault, or the kit stays in the clear in the background. */
    @Test
    fun theKitBeforeTheVaultOpensIsKeptCoveredInTheBackgroundAndIsNeverOpenedOver() {
        val b = KitBed(FakeScene.KIT_REVEAL)
        b.m.openLink(b.fake.script.connectInvite(b.fake.script.publicInstance, "Cy"))
        assertNotNull(b.m.heldLink, "a link never opens over the kit: kept for later")
        assertIs<EntryScreen.Kit>(b.api.snapshot.entry)
        assertTrue(b.m.backgrounded(), "the background covers the kit")
        assertIs<EntryScreen.Kit>(b.api.snapshot.entry, "the background keeps the kit, covered")
        assertTrue(b.m.kitCovered.value, "covered")
    }

    /**
     * Attack: some order of touches, ticks, going away and coming back leaves the vault open past its window. Every
     * order of the four is walked; whenever the window, counted from the last touch, is over, the vault is not open at
     * the next check the app makes; and while it is not over, the vault is open (so the walk can see it open).
     */
    @Test
    fun theVaultNeverShowsOpenPastItsIdleLimitInAnyOrder() {
        val steps = listOf("touch", "tick", "away", "back")
        fun orders(left: List<String>): List<List<String>> =
            if (left.isEmpty()) listOf(emptyList()) else left.flatMap { s -> orders(left - s).map { listOf(s) + it } }
        var sawOpen = 0
        for (order in orders(steps)) for (gap in listOf(1L, window / 2, window - 1, window, window * 3)) {
            val b = KitBed(FakeScene.VAULTS)
            var lastTouch = 0L
            var wentAway = false
            for (step in order + order) {
                b.clock.now += gap
                when (step) {
                    "touch" -> {
                        // A touch counts only on show and inside the window: one that comes after it is over revives nothing.
                        val over = b.clock.now - lastTouch >= window
                        b.m.touched()
                        if (b.api.snapshot.phase == AppPhase.UNLOCKED && !wentAway && !over) lastTouch = b.clock.now
                    }
                    "tick" -> b.m.tick()
                    "away" -> b.m.wentAway().also { wentAway = true }
                    "back" -> b.m.returnedToForeground().also { wentAway = false }
                }
                b.seen()
                if (b.api.snapshot.phase == AppPhase.UNLOCKED) {
                    assertTrue(b.clock.now - lastTouch < window, "$order, gap $gap, at $step: open ${b.clock.now - lastTouch} ms after the last touch")
                    sawOpen++
                }
            }
            b.crashes.none()
        }
        assertTrue(sawOpen > 0, "the walk saw the vault open where its window was not over")
    }

    /**
     * Attack: the app comes back after its window is over and a screen is handed the open vault's content before the
     * lock lands, whichever call the app makes first at the return. The bed hands it where the window is not over.
     */
    @Test
    fun aReturnAfterTheLimitLocksBeforeAnyContentIsHanded() {
        for (first in listOf("snapshot", "content", "return")) {
            val b = KitBed(FakeScene.VAULTS)
            assertNotNull(b.m.contentNow(), "the bed hands the content while the window runs")
            b.m.wentAway()
            b.clock.now += window + 1
            when (first) {
                "snapshot" -> b.seen()
                "content" -> Unit
                "return" -> b.m.returnedToForeground()
            }
            assertNull(b.m.contentNow(), "$first: no content once the window is over")
            assertNull(b.m.content.value, "$first: none handed")
            assertEquals(AppPhase.LOCKED, b.api.snapshot.phase, first)
            b.m.returnedToForeground()
            b.seen()
            assertNull(b.m.content.value)
            assertEquals(1, b.api.locks, "$first: one lock")
        }
    }

    /**
     * Attack: a touch that reaches the model while the app is away, or on the cover over a kit, starts the window
     * again, so what is under the clock outlives its limit. A touch on show does start it (the bed).
     */
    @Test
    fun aTouchWhileAwayOrCoveredNeverMovesTheLimit() {
        val b = KitBed(FakeScene.VAULTS)
        b.m.wentAway()
        b.clock.now = window - 10
        b.m.touched()
        b.clock.now = window
        b.m.returnedToForeground()
        assertEquals(AppPhase.LOCKED, b.api.snapshot.phase, "a touch while away is no activity")

        val k = KitBed(FakeScene.KIT_REVEAL)
        val limit = assertNotNull(assertNotNull(k.kit).idleLockAfterMs)
        k.m.wentAway()
        k.m.returnedToForeground()
        k.seen()
        assertTrue(k.m.kitCovered.value, "the kit is covered")
        k.clock.now = limit - 10
        k.m.touched()
        k.clock.now = limit
        k.m.tick()
        assertEquals(1, k.api.locks, "a touch on the cover is no activity")

        val on = KitBed(FakeScene.VAULTS)
        on.clock.now = window - 10
        on.m.touched()
        on.clock.now = window
        on.m.tick()
        assertEquals(AppPhase.UNLOCKED, on.api.snapshot.phase, "a touch on show is")

        // Locked, a touch is the person at the lock screen: the window after the unlock never runs longer from it.
        val l = KitBed(FakeScene.LOCKED)
        l.clock.now = 1_000
        l.m.touched()
        l.m.run({ unlock(assertNotNull(snapshot.locked), FakeScenes.PASSWORD) })
        l.seen()
        l.clock.now = 1_000 + window
        l.m.tick()
        assertEquals(AppPhase.LOCKED, l.api.snapshot.phase)
    }

    /**
     * Attack: the clock the model is made with stands still, jumps forward by hours or goes backwards, and the vault
     * stays open past its limit, or the model throws. A clock that goes back is a clock the model cannot count on: the
     * lock is due at once. The bed: the same vault with an honest clock stays open inside its window.
     */
    @Test
    fun aClockThatStandsJumpsOrGoesBackNeverKeepsTheVaultOpen() {
        val still = KitBed(FakeScene.VAULTS, clock = HandClock(5_000))
        repeat(1_000) { still.m.tick() }
        assertEquals(AppPhase.UNLOCKED, still.api.snapshot.phase, "no time passed on the model's clock: inside the window")
        still.m.backgrounded()
        assertEquals(AppPhase.LOCKED, still.api.snapshot.phase, "the background locks whatever the clock says")

        val jump = KitBed(FakeScene.VAULTS)
        jump.clock.now = 6 * 3_600_000L
        jump.m.tick()
        assertEquals(AppPhase.LOCKED, jump.api.snapshot.phase, "hours later")
        val far = KitBed(FakeScene.VAULTS)
        far.clock.now = Long.MAX_VALUE
        far.m.returnedToForeground()
        assertEquals(AppPhase.LOCKED, far.api.snapshot.phase, "the end of the clock")

        for (back in listOf(1L, 60_000L, 3_600_000L, Long.MAX_VALUE)) {
            val b = KitBed(FakeScene.VAULTS, clock = HandClock(10_000_000))
            b.m.touched()
            b.clock.now += window / 2
            b.m.tick()
            assertEquals(AppPhase.UNLOCKED, b.api.snapshot.phase, "the bed: inside the window")
            b.clock.now = if (back == Long.MAX_VALUE) Long.MIN_VALUE else b.clock.now - back
            b.m.touched()
            b.m.tick()
            assertEquals(AppPhase.LOCKED, b.api.snapshot.phase, "the clock went back $back ms")
            assertEquals(1, b.api.locks)
            b.crashes.none()
        }

        val kit = KitBed(FakeScene.KIT_REVEAL, clock = HandClock(10_000))
        kit.clock.now = 9_000
        kit.m.tick()
        assertEquals(AppPhase.LOCKED, kit.api.snapshot.phase, "a kit under a clock that went back is locked away too")
        listOf(still, jump, far, kit).forEach { it.crashes.none() }
    }

    /**
     * Attack: the idle lock falls due and the engine's lock throws at the tick. No snapshot changes, so no drawing comes,
     * and the model's flow keeps handing the open vault's content with its list, also after a touch. Nothing is left on
     * the flow, and the failed lock is said as it is said today: the general line above the screen.
     */
    @Test
    fun aDueLockThatFailsAtTheTickLeavesNoContentOnTheFlow() {
        val b = KitBed(FakeScene.VAULTS)
        var fail = false
        val api = object : AppApi by b.api {
            override fun lock() = if (fail) throw IllegalStateException("the engine's lock failed") else b.api.lock()
        }
        val m = model(api, b.crashes, b.clock.read)
        val kept = assertNotNull(m.content.value, "the bed: the content is on the flow")
        assertNotNull(b.fake.fakeContent).seedLogin(FakeVaultContent.PERSONAL_VAULT_ID, "Bank", "me", "pw", "https://bank.example")
        assertTrue("Bank" in namesIn(kept.state), "the bed: the content lists the item")
        fail = true
        b.clock.now = window
        m.tick()
        assertEquals(AppPhase.UNLOCKED, api.snapshot.phase, "the bed: the engine's lock did not lock")
        val left = ArrayList<String>()
        if (m.content.value != null) left += "the model's flow hands the content"
        if ("Bank" in namesIn(kept.state)) left += "the kept content's state lists ${namesIn(kept.state)}"
        m.touched()
        if (m.content.value != null) left += "the model's flow hands the content after a touch"
        assertEquals(emptyList(), left, "a lock that is due and failed leaves nothing on the flow")
        assertNull(m.contentNow())
        assertEquals(ModelLine.WENT_WRONG, assertNotNull(m.wentWrong.value, "the failed lock is said").line)
        assertNull(m.wentWrong.value?.vaultId)
        assertNull(m.said.value, "and nothing is said in place")
        b.crashes.none()
    }

    /**
     * Attack: a lock that is not due fails in the engine: the person's own lock, the lock as the app goes to the
     * background, or the lock the model makes when the keys went in the screen's own step. The vault stays open in the
     * engine, and the model keeps handing its content with its list, also after a touch and a drawing, although the
     * person asked for the vault to close. Nothing of the vault is handed while the lock has not been made, the failure
     * is said as the general line above the screen, and once the engine's lock works the next opening is handed again.
     */
    @Test
    fun aLockThatIsNotDueAndFailsLeavesNoContentHanded() {
        val roads = listOf<Pair<String, (IphoneTrustModel) -> Unit>>(
            "the person's lock" to { m -> m.lock() },
            "the background" to { m -> m.backgrounded() },
            "the keys gone in the screen's step" to { m -> m.run({ vaults.createVault("Trips") }) { throw KeysGoneException() } },
        )
        val left = ArrayList<String>()
        for ((road, act) in roads) {
            val b = KitBed(FakeScene.VAULTS)
            var fail = false
            val api = object : AppApi by b.api {
                override fun lock() = if (fail) throw IllegalStateException("the engine's lock failed") else b.api.lock()
            }
            val m = model(api, b.crashes, b.clock.read)
            val kept = assertNotNull(m.content.value, "$road: the bed: the content is on the flow")
            assertNotNull(b.fake.fakeContent).seedLogin(FakeVaultContent.PERSONAL_VAULT_ID, "Bank", "me", "pw", "https://bank.example")
            assertTrue("Bank" in namesIn(kept.state), "$road: the bed: the content lists the item")
            fail = true
            act(m)
            assertEquals(AppPhase.UNLOCKED, api.snapshot.phase, "$road: the bed: the engine's lock did not lock")
            if (m.content.value != null) left += "$road: the model's flow hands the content"
            if ("Bank" in namesIn(kept.state)) left += "$road: the kept content's state lists ${namesIn(kept.state)}"
            if (m.contentNow() != null) left += "$road: the content is handed to the app"
            m.touched()
            if (m.content.value != null) left += "$road: the model's flow hands the content after a touch"
            if (m.contentNow() != null) left += "$road: the content is handed to the app after a touch"
            m.onSnapshot(api.snapshot)
            if (m.content.value != null) left += "$road: the model's flow hands the content after a drawing"
            if (m.contentNow() != null) left += "$road: the content is handed to the app after a drawing"
            if ("Bank" in namesIn(kept.state)) left += "$road: the kept content's state lists ${namesIn(kept.state)} after a drawing"
            assertEquals(AppPhase.UNLOCKED, api.snapshot.phase, "$road: the engine still did not lock")
            assertEquals(ModelLine.WENT_WRONG, assertNotNull(m.wentWrong.value, "$road: the failed lock is said").line)
            assertNull(m.wentWrong.value?.vaultId, "$road: as the general line")
            b.crashes.none()
            // The mark does not outlive the failure: the engine's lock works again, and the next opening is handed.
            fail = false
            m.lock()
            assertEquals(AppPhase.LOCKED, api.snapshot.phase, "$road: the person's lock locks once the engine's lock works")
            // Back in front first: a vault opened in the background is locked at once.
            m.returnedToForeground()
            m.run({ unlock(assertNotNull(snapshot.locked), FakeScenes.PASSWORD) })
            m.onSnapshot(api.snapshot)
            assertEquals(AppPhase.UNLOCKED, api.snapshot.phase, "$road: the bed: unlocked again")
            val next = assertNotNull(m.content.value, "$road: the new opening's content is handed again")
            assertNotSame(kept, next, "$road: and it is the new opening's")
            assertNotNull(m.contentNow(), "$road: and it reaches the app")
            b.crashes.none()
        }
        assertEquals(emptyList(), left, "a lock that is not due and failed leaves nothing handed")
    }

    /**
     * The engine's fake whose lock throws while [failLock] is set and returns with the vault still open while
     * [lockLeavesOpen] is; whose content cannot be read while [contentFails] is set, and is [other] once that is set.
     */
    private class FailingLock(val f: FakeAppApi) : AppApi by f {
        var failLock = false
        var lockLeavesOpen = false
        var contentFails = false
        var other: VaultContent? = null

        override fun lock() {
            if (failLock) throw IllegalStateException("the engine's lock failed")
            if (lockLeavesOpen) return
            f.lock()
        }

        override val content: VaultContent?
            get() = if (contentFails) throw IllegalStateException("the content cannot be read") else other ?: f.content
    }

    /** Runs what is launched only when the case says so, as the iPhone's main queue does, later. */
    private class Queue : CoroutineDispatcher() {
        val tasks = ArrayDeque<Runnable>()
        override fun dispatch(context: CoroutineContext, block: Runnable) {
            tasks.addLast(block)
        }

        fun drain() {
            var n = 0
            while (true) {
                val t = tasks.removeFirstOrNull() ?: return
                t.run()
                check(++n < 10_000)
            }
        }
    }

    /**
     * The model's own lock fails while the open vault's content cannot be read, and the engine then locks by itself.
     * Were the mark of the failed lock kept over the closed vault, the next unlock would open a vault whose content is
     * never handed until a lock of the model's works. The vault seen closed ends the mark: the next opening is handed.
     */
    @Test
    fun aFailedLockWhoseContentCouldNotBeReadEndsWithTheEnginesOwnLock() {
        val crashes = Crashes()
        val api = FailingLock(fake(FakeScene.VAULTS))
        val m = model(api, crashes)
        val kept = assertNotNull(m.content.value, "the bed: the content is on the flow")
        api.failLock = true
        api.contentFails = true
        m.lock()
        api.failLock = false
        api.contentFails = false
        assertEquals(AppPhase.UNLOCKED, api.snapshot.phase, "the bed: the engine's lock did not lock")
        assertNull(m.content.value, "the bed: nothing is handed over the failed lock")
        api.f.lock()
        assertEquals(AppPhase.LOCKED, api.snapshot.phase, "the bed: the engine locked by itself")
        m.onSnapshot(api.snapshot)
        m.run({ unlock(assertNotNull(snapshot.locked), FakeScenes.PASSWORD) })
        m.onSnapshot(api.snapshot)
        assertEquals(AppPhase.UNLOCKED, api.snapshot.phase, "the bed: unlocked again")
        val next = assertNotNull(m.content.value, "the engine's own lock ends the mark: the next opening's content is handed")
        assertNotSame(kept, next, "and it is the next opening's")
        assertNotNull(m.contentNow(), "and it reaches the app")
        crashes.none()
    }

    /**
     * The model's own lock fails, and the engine then opens another content of the vault with no lock between (the
     * vault composed again). Were the mark of the failed lock kept over it, the new content would never be handed until
     * a lock of the model's works. The mark is of the content the lock failed over: another content ends it.
     */
    @Test
    fun aFailedLockEndsWhenTheEngineOpensAnotherContent() {
        val crashes = Crashes()
        val api = FailingLock(fake(FakeScene.VAULTS))
        val m = model(api, crashes)
        val kept = assertNotNull(m.content.value, "the bed: the content is on the flow")
        api.failLock = true
        m.lock()
        api.failLock = false
        assertEquals(AppPhase.UNLOCKED, api.snapshot.phase, "the bed: the engine's lock did not lock")
        assertNull(m.content.value, "the bed: nothing is handed over the failed lock")
        assertNull(m.contentNow(), "the bed: nothing reaches the app over the failed lock")
        api.other = assertNotNull(fake(FakeScene.VAULTS).content, "the bed: another content")
        m.onSnapshot(api.snapshot)
        val next = assertNotNull(m.content.value, "another content ends the mark: it is handed")
        assertNotSame(kept, next, "and it is the other content")
        assertNotNull(m.contentNow(), "and it reaches the app")
        crashes.none()
    }

    /**
     * The model's own lock fails over the open vault, and the engine then locks and opens again before the model's
     * subscription runs, so the model never sees the vault closed. Were the mark kept over the new opening, its content
     * would never be handed until a lock of the model's works. The mark holds the content read when the lock failed, so
     * the new opening's content ends it.
     */
    @Test
    fun aFailedLockEndsWithAnUnlockTheModelNeverSaw() {
        val q = Queue()
        val crashes = ArrayList<Throwable>()
        val scope = CoroutineScope(q + SupervisorJob() + CoroutineExceptionHandler { _, t -> crashes += t })
        val api = FailingLock(fake(FakeScene.VAULTS))
        val m = IphoneTrustModel(api, scope, JOIN_BASE, { 0L })
        q.drain()
        m.onSnapshot(api.snapshot)
        q.drain()
        val kept = assertNotNull(m.content.value, "the bed: the content is on the flow")
        val opened = api.content
        api.failLock = true
        m.lock()
        q.drain()
        api.failLock = false
        assertEquals(AppPhase.UNLOCKED, api.snapshot.phase, "the bed: the engine's lock did not lock")
        assertNull(m.content.value, "the bed: nothing is handed over the failed lock")
        // The engine locks and opens again on its own, before the model's queue runs.
        api.f.lock()
        CoroutineScope(Dispatchers.Unconfined).launch { api.f.unlock(assertNotNull(api.f.snapshot.locked), FakeScenes.PASSWORD) }
        assertEquals(AppPhase.UNLOCKED, api.snapshot.phase, "the bed: the engine opened again")
        assertNotSame(opened, api.content, "the bed: it is a new opening")
        q.drain()
        m.onSnapshot(api.snapshot)
        q.drain()
        val next = assertNotNull(m.content.value, "an unlock the model never saw ends the mark: the new opening's content is handed")
        assertNotSame(kept, next, "and it is the new opening's")
        assertNotNull(m.contentNow(), "and it reaches the app")
        assertEquals(emptyList(), crashes)
    }

    /**
     * The model's own lock fails, and the next one returns although the engine keeps the vault open. Were the mark of the
     * failed lock kept past that lock, the open vault would hand nothing until it is seen closed. A lock that returns
     * ends the mark.
     */
    @Test
    fun aLockThatReturnsEndsTheMarkOfTheLockThatFailed() {
        val crashes = Crashes()
        val api = FailingLock(fake(FakeScene.VAULTS))
        val m = model(api, crashes)
        assertNotNull(m.content.value, "the bed: the content is on the flow")
        api.failLock = true
        m.lock()
        api.failLock = false
        assertNull(m.content.value, "the bed: nothing is handed over the failed lock")
        api.lockLeavesOpen = true
        m.lock()
        assertEquals(AppPhase.UNLOCKED, api.snapshot.phase, "the bed: the lock returned with the vault open")
        assertNotNull(m.content.value, "a lock that returns ends the mark: the open vault's content is handed")
        assertNotNull(m.contentNow(), "and it reaches the app")
        crashes.none()
    }
}
