package io.silencelen.andvari.core.iphone

import io.silencelen.andvari.core.app.AppApi
import io.silencelen.andvari.core.app.AppPhase
import io.silencelen.andvari.core.app.content.ContentState
import io.silencelen.andvari.core.app.content.FakeVaultContent
import io.silencelen.andvari.core.app.fake.FakeScene
import io.silencelen.andvari.core.app.fake.FakeScenes
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Runnable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.runBlocking
import kotlin.coroutines.CoroutineContext
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The roads on which the model hands something although it should not: its own lock, the model's end, a lock that is
 * due and failed, a touch while away, showing the kit again; and the two acts of the person's that count as a touch
 * (an unlock, and showing the kit again).
 */
class IphoneCloseAndLockTest {
    private val window = IphoneTrustModel.DEFAULT_AUTO_LOCK_MS

    /** Delivers what the model launches only when the case says so, as the iPhone's main queue does, later. */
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
     * Attack: the person's lock goes to the engine, and until the model's subscription runs (later, on the main
     * queue) a screen still reads the kit and the open vault's content. The model's own lock wipes the kit and hands no
     * content in the same call, and a fault of the engine's lock is said, never thrown to the caller.
     */
    @Test
    fun theModelsOwnLockTakesTheKitAndTheContentInTheSameCall() {
        val q = Queue()
        val b = KitBed(FakeScene.VAULTS)
        val crashes = ArrayList<Throwable>()
        val m = IphoneTrustModel(b.api, CoroutineScope(q + SupervisorJob() + CoroutineExceptionHandler { _, t -> crashes += t }), JOIN_BASE, b.clock.read)
        q.drain()
        m.onSnapshot(b.api.snapshot)
        m.run({ recovery.makeKit(FakeScenes.PASSWORD) })
        q.drain()
        m.onSnapshot(b.api.snapshot)
        val kit = assertNotNull(b.api.snapshot.account?.kit, "the bed: a kit made in Settings")
        assertTrue(m.kitHold.reveal(kit))
        val kept = assertNotNull(m.content.value, "the bed: the content is handed")
        m.lock()
        assertEquals(AppPhase.LOCKED, b.api.snapshot.phase)
        assertTrue(q.tasks.isNotEmpty(), "the bed: the subscription has not run yet")
        assertEquals(0, m.kitHold.groupCount, "the kit is wiped in the same call")
        assertNull(m.content.value, "no content is handed")
        assertTrue((kept as GuardedContent).retired, "and the kept one is retired")
        assertNull(m.contentNow())
        q.drain()
        assertEquals(emptyList(), crashes)

        // The engine's lock throws: said above the screen, nothing escapes.
        val failing = KitBed(FakeScene.VAULTS)
        val api = object : AppApi by failing.api {
            override fun lock() = throw IllegalStateException("the engine's lock failed")
        }
        val fm = model(api, failing.crashes, failing.clock.read)
        assertNull(runCatching { fm.lock() }.exceptionOrNull()?.let { it::class.simpleName }, "nothing escapes")
        assertEquals(ModelLine.WENT_WRONG, fm.wentWrong.value?.line)
        failing.crashes.none()
    }

    /**
     * Attack: "show the kit again" is tapped while the app is away (or after the model ended), so the kit is drawn
     * uncovered at the return without the person seeing the cover. It does nothing then; on show, it uncovers (the bed).
     */
    @Test
    fun showingTheKitAgainWhileAwayOrAfterTheEndDoesNothing() {
        val b = KitBed(FakeScene.KIT_REVEAL)
        assertTrue(b.m.wentAway())
        b.m.uncoverKit()
        assertTrue(b.m.kitCovered.value, "while away")
        b.m.returnedToForeground()
        b.seen()
        assertTrue(b.m.kitCovered.value, "still covered at the return")
        b.m.close()
        b.m.uncoverKit()
        assertTrue(b.m.kitCovered.value, "after the end")

        val on = KitBed(FakeScene.KIT_REVEAL)
        on.m.wentAway()
        on.m.returnedToForeground()
        on.seen()
        on.m.uncoverKit()
        assertFalse(on.m.kitCovered.value, "the bed: on show, it uncovers")
    }

    /**
     * Attack: after the model ended, it still hands the open vault, sends what it is asked, opens a link, and its
     * subscription still acts on the engine's snapshots. Nothing is handed, nothing is sent, nothing is listened to. The
     * bed: the same calls on a model not ended do each.
     */
    @Test
    fun afterTheModelsEndNothingIsHandedSentOrListenedTo() {
        for (ended in listOf(false, true)) {
            val f = fake(FakeScene.VAULTS)
            val links = CountingLinks(f)
            val crashes = Crashes()
            val m = model(links, crashes)
            val kept = assertNotNull(m.contentNow()) as GuardedContent
            if (ended) m.close()
            val done = ArrayList<String>()
            if (!kept.retired || m.content.value != null) done += "the content stays on the flow"
            if (m.contentNow() != null) done += "the content is handed"
            m.onSnapshot(links.snapshot)
            if (m.content.value != null) done += "a drawing hands the content"
            var asked = 0
            m.run({
                asked++
                io.silencelen.andvari.core.app.PlainResult.DONE
            })
            if (asked > 0) done += "an intent is sent"
            var acted = false
            m.act { acted = true }
            if (acted) done += "an act is done"
            m.openLink("$JOIN_BASE/l#invite")
            if (links.opened.isNotEmpty()) done += "a link is opened"
            m.wentAway()
            // A kit the engine makes while the app is away is locked as it arrives: only by a model that listens.
            runBlocking { f.recovery.makeKit(FakeScenes.PASSWORD) }
            if (f.snapshot.phase == AppPhase.LOCKED) done += "the subscription acts"
            if (ended) {
                assertEquals(emptyList(), done, "after the end")
            } else {
                assertEquals(listOf("the content stays on the flow", "an intent is sent", "an act is done", "a link is opened", "the subscription acts"),
                    done - setOf("the content is handed", "a drawing hands the content"), "the bed: each is done by a model not ended")
                assertTrue("the content is handed" in done && "a drawing hands the content" in done, "the bed: the content is handed")
            }
            crashes.none()
        }
    }

    /**
     * Attack: the app reached the open vault's content before the model followed the unlock, and kept it; the model
     * then ends (the app's window goes), and that content still lists the vault's items to whoever holds it. A content
     * handed before the model followed the unlock is retired at the model's end, and lists nothing.
     */
    @Test
    fun aContentHandedBeforeTheModelFollowedTheUnlockIsRetiredAtTheModelsEnd() {
        val api = LateSnapshots(fake(FakeScene.LOCKED))
        val m = model(api)
        m.run({ unlock(assertNotNull(snapshot.locked), FakeScenes.PASSWORD) })
        val early = assertIs<GuardedContent>(m.contentNow())
        assertNull(m.content.value, "the bed: handed before the model followed the unlock")
        assertNotNull(api.fake.fakeContent).seedLogin(FakeVaultContent.PERSONAL_VAULT_ID, "Bank", "me", "pw", "https://bank.example")
        assertTrue("Bank" in namesIn(early.state), "the bed: it lists the item")
        m.close()
        assertTrue(early.retired, "retired at the model's end")
        assertEquals(emptyList(), namesIn(early.state), "and lists nothing")
    }

    /**
     * Attack: the lock falls due and the engine's lock throws, and the open vault's content is handed anyway, by
     * [IphoneTrustModel.contentNow] or a drawing. Nothing is handed while the lock is due.
     */
    @Test
    fun aLockThatIsDueAndFailedHandsNothing() {
        val b = KitBed(FakeScene.VAULTS)
        var fail = false
        val api = object : AppApi by b.api {
            override fun lock() = if (fail) throw IllegalStateException("the engine's lock failed") else b.api.lock()
        }
        val m = model(api, b.crashes, b.clock.read)
        assertNotNull(m.contentNow(), "the bed: inside the window the content is handed")
        fail = true
        b.clock.now = window
        val handed = ArrayList<String>()
        if (m.contentNow() != null) handed += "by contentNow"
        m.onSnapshot(api.snapshot)
        if (m.content.value != null) handed += "by a drawing"
        assertEquals(emptyList(), handed, "nothing handed while the lock is due")
        assertEquals(AppPhase.UNLOCKED, api.snapshot.phase, "the bed: the engine's lock did not lock")
        b.crashes.none()
    }

    /** Attack: a touch that reaches the model while the app is away, past the limit, leaves the vault open. It locks. */
    @Test
    fun aTouchWhileAwayPastTheLimitLocks() {
        val b = KitBed(FakeScene.VAULTS)
        b.m.wentAway()
        b.clock.now = window - 1
        b.m.touched()
        assertEquals(AppPhase.UNLOCKED, b.api.snapshot.phase, "the bed: inside the limit nothing locks")
        b.clock.now = window
        b.m.touched()
        assertEquals(AppPhase.LOCKED, b.api.snapshot.phase, "past the limit, the touch locks")
        b.crashes.none()
    }

    /**
     * Attack: a vault the person unlocks after a long time locked (by Face ID, with no touch the model saw) is locked
     * again at its first drawing, and again at every unlock. The unlock counts as the person's touch: the vault stays
     * open for its window from the unlock, and locks at its end.
     */
    @Test
    fun anUnlockCountsAsATouch() {
        val b = KitBed(FakeScene.LOCKED)
        b.clock.now = 3 * window
        b.m.run({ unlock(assertNotNull(snapshot.locked), FakeScenes.PASSWORD) })
        b.seen()
        assertEquals(AppPhase.UNLOCKED, b.api.snapshot.phase, "not locked again at its first drawing")
        assertEquals(0, b.api.locks)
        b.clock.now = 4 * window - 1
        b.m.tick()
        assertEquals(AppPhase.UNLOCKED, b.api.snapshot.phase, "open for its window from the unlock")
        b.clock.now = 4 * window
        b.m.tick()
        assertEquals(AppPhase.LOCKED, b.api.snapshot.phase, "and locked at its end")
        b.crashes.none()
    }

    /**
     * Attack: the person shows the kit again near its limit, and it is locked away within seconds although they just
     * acted on it. Showing the kit again counts as a touch: the kit's count starts again from it.
     */
    @Test
    fun showingTheKitAgainCountsAsATouch() {
        val b = KitBed(FakeScene.KIT_REVEAL)
        val limit = assertNotNull(assertNotNull(b.kit).idleLockAfterMs)
        b.m.wentAway()
        b.m.returnedToForeground()
        b.seen()
        assertTrue(b.m.kitCovered.value, "the bed: covered")
        b.clock.now = limit - 1_000
        b.m.uncoverKit()
        b.clock.now = limit + 1_000
        b.m.tick()
        assertEquals(0, b.api.locks, "the count started again when it was shown again")
        b.clock.now = 2 * limit - 1_000
        b.m.tick()
        assertEquals(1, b.api.locks, "and the kit locks at its limit from then")
        b.crashes.none()
    }

    /**
     * Attack: an end the engine makes (the person's sign-out through the model, the engine's own lock, the server's end
     * of the session, the account's deletion) closes the opening, and until the next drawing the model still hands the
     * closed opening's content with its list: to its flow, to the kept content's state, to a flow collected before the
     * end and to a listener added after it. The content is retired as the engine publishes the end, with no drawing.
     */
    @Test
    fun anEndTheEngineMakesRetiresTheContentBeforeAnyDrawing() {
        val left = ArrayList<String>()
        for (end in listOf("sign-out", "engine's lock", "server's end", "deletion")) {
            val crashes = Crashes()
            val api = fake(if (end == "deletion") FakeScene.DELETION else FakeScene.LOCKED)
            val m = model(api, crashes)
            if (end != "deletion") {
                m.run({ unlock(assertNotNull(snapshot.locked), FakeScenes.PASSWORD) })
                m.onSnapshot(api.snapshot)
            }
            assertNotNull(api.fakeContent).seedLogin(FakeVaultContent.PERSONAL_VAULT_ID, "Bank", "me", "pw", "https://bank.example")
            val kept = assertNotNull(m.content.value, "the bed: $end")
            val bound = kept.states
            assertTrue("Bank" in namesIn(bound.value), "the bed: $end lists the item")
            when (end) {
                "sign-out" -> m.run({ signOut() })
                "engine's lock" -> api.lock()
                "server's end" -> api.script.sessionEndedByServer()
                else -> m.deleteAccount(assertNotNull(api.snapshot.account?.deletion), FakeScenes.EMAIL, FakeScenes.PASSWORD, null)
            }
            assertTrue(api.snapshot.phase != AppPhase.UNLOCKED, "the bed: $end ended the opening")
            if (m.content.value != null) left += "$end: the model's flow hands the content"
            if ("Bank" in namesIn(kept.state)) left += "$end: the kept content's state lists ${namesIn(kept.state)}"
            if ("Bank" in namesIn(bound.value)) left += "$end: the collected flow lists ${namesIn(bound.value)}"
            val late = ArrayList<ContentState>()
            kept.observe { late += it }
            if (late.any { "Bank" in namesIn(it) }) left += "$end: a new listener is handed the list"
            crashes.none()
        }
        assertEquals(emptyList(), left, "nothing is handed between the engine's end and the next drawing")
    }
}
