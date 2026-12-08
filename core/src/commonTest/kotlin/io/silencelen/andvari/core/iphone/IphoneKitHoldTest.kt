package io.silencelen.andvari.core.iphone

import io.silencelen.andvari.core.app.AppApi
import io.silencelen.andvari.core.app.AppPhase
import io.silencelen.andvari.core.app.CreateAccountResult
import io.silencelen.andvari.core.app.EntryApi
import io.silencelen.andvari.core.app.EntryScreen
import io.silencelen.andvari.core.app.KeptStops
import io.silencelen.andvari.core.app.KitConfirmResult
import io.silencelen.andvari.core.app.KitStep
import io.silencelen.andvari.core.app.ReplacePasswordResult
import io.silencelen.andvari.core.app.SignInAnswer
import io.silencelen.andvari.core.app.fake.FakeScene
import io.silencelen.andvari.core.app.fake.FakeScenes
import kotlinx.coroutines.Job
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.Runnable

/**
 * The recovery kit as the model holds it for the screens ([KitHold]): read once while on show, typed back through the
 * hold, wiped on every road out and never brought back; the refusal that came with a kit, and the line said once it is
 * typed back; and the lock that overtakes a kit's confirm or a sign-in.
 */
class IphoneKitHoldTest {
    private fun zeroed(a: CharArray) = a.all { it.code == 0 }

    /** Android's AccountJourneyTest, the model's part. Attack: the kit is readable from its confirm step, or a wrong group opens the vault. */
    @Test
    fun theKitIsRevealedWithElevenGroupsThenConfirmedByTypingThreeThroughTheHold() {
        val b = KitBed(FakeScene.KIT_REVEAL)
        val reveal = assertNotNull(b.kit)
        assertTrue(b.m.kitHold.reveal(reveal))
        assertEquals(11, b.m.kitHold.groupCount)
        assertNotNull(b.m.kitHold.qrPayload())
        assertNotNull(b.m.kitHold.accountIdLine)
        val groups = (0 until 11).map { assertNotNull(b.m.kitHold.group(it)).copyOf() }
        b.m.act { kit.proceedToConfirm(reveal) }
        b.seen()
        val confirm = assertNotNull(b.kit)
        assertEquals(KitStep.CONFIRM, confirm.step)
        assertFalse(b.m.kitHold.reveal(confirm), "the secret is not readable from the confirm step")
        assertEquals(0, b.m.kitHold.groupCount, "and nothing of the reveal is held on it")
        b.m.kitHold.startTyping(confirm)
        for (i in 0 until 3) b.m.kitHold.type(confirm, i, "xyz".toCharArray())
        b.m.confirmTypedKit(confirm)
        assertEquals(KitConfirmResult.MISMATCH, b.m.saidOn(b.api.snapshot)?.result)
        val again = assertNotNull(b.kit)
        b.m.kitHold.startTyping(again)
        again.groupsToType.forEachIndexed { i, g -> b.m.kitHold.type(again, i, groups[g - 1].copyOf()) }
        b.m.confirmTypedKit(again)
        assertEquals(AppPhase.UNLOCKED, b.api.snapshot.phase, "the vault opens once the kit is confirmed")
        b.crashes.none()
    }

    /** Android's AccountJourneyTest. Attack: a kit that was not made has no way on but the master password. */
    @Test
    fun aKitThatWasNotMadeIsMadeAgainWithTheMasterPassword() {
        val b = KitBed(FakeScene.KIT_NOT_MADE)
        val notMade = assertNotNull(b.kit)
        assertEquals(KitStep.NOT_MADE, notMade.step)
        b.m.run({ kit.retryKit(notMade, "wrong") })
        assertEquals(KitConfirmResult.WRONG_PASSWORD, b.m.saidOn(b.api.snapshot)?.result)
        b.m.run({ kit.retryKit(assertNotNull((snapshot.entry as? EntryScreen.Kit)?.kit), FakeScenes.PASSWORD) })
        assertEquals(KitStep.REVEAL, assertNotNull(b.kit).step)
    }

    /**
     * Attack: the kit's groups, its QR or the typed fields outlive the kit's screen in the model's memory. Each road
     * out wipes them, in place, to zero: the idle limit, the lock, the sign-out of the journey, a fault that leaves the
     * model unable to see what is on show, and the model's end. The bed: before the road, the hold holds the kit.
     */
    @Test
    fun theKitIsWipedOnItsIdleLimitTheLockTheSignOutAFaultAndTheModelsEnd() {
        val roads = listOf<Pair<String, (KitBed) -> Unit>>(
            "its idle limit" to { b -> b.clock.now = assertNotNull(assertNotNull(b.kit).idleLockAfterMs); b.m.tick() },
            "the lock" to { it.m.act { lock() } },
            "the background" to { it.m.backgrounded() },
            "the sign-out" to { it.m.run({ signOut() }) },
            "a fault that ends its screen" to { b ->
                b.api.snapshotFails = true
                b.m.tick()
                b.api.snapshotFails = false
            },
            "the model's end" to { it.m.close() },
        )
        for ((name, road) in roads) {
            // The sign-out ends an open account: its kit is the one made in Settings.
            val b = KitBed(if (name == "the sign-out") FakeScene.VAULTS else FakeScene.KIT_REVEAL)
            if (name == "the sign-out") {
                b.m.run({ recovery.makeKit(FakeScenes.PASSWORD) })
                b.seen()
            }
            val kit = assertNotNull(b.kit, name)
            assertTrue(b.m.kitHold.reveal(kit), name)
            val held = (0 until b.m.kitHold.groupCount).map { assertNotNull(b.m.kitHold.group(it)) }
            val qr = assertNotNull(b.m.kitHold.qrPayload())
            assertTrue(held.none { zeroed(it) } && qr.any { it.toInt() != 0 }, "$name: the bed holds the kit")
            road(b)
            assertTrue(held.all { zeroed(it) }, "$name: every group is zeroed in place")
            assertTrue(qr.all { it.toInt() == 0 }, "$name: the QR's payload is zeroed")
            assertEquals(0, b.m.kitHold.groupCount, name)
            assertNull(b.m.kitHold.group(0), name)
            assertNull(b.m.kitHold.qrPayload(), name)
            assertNull(b.m.kitHold.accountIdLine, name)
            b.crashes.none()
        }

        // The typed fields of the confirm step too, at the lock.
        val b = KitBed(FakeScene.KIT_CONFIRM)
        val confirm = assertNotNull(b.kit)
        b.m.kitHold.startTyping(confirm)
        val typed = "abcd".toCharArray()
        b.m.kitHold.type(confirm, 0, typed)
        assertEquals("abcd", assertNotNull(b.m.kitHold.typed(0)).concatToString(), "the bed: the field holds what was typed")
        b.m.act { lock() }
        assertTrue(zeroed(typed), "the typed field is zeroed in place")
        assertNull(b.m.kitHold.typed(0))
    }

    /**
     * Attack: a kit once wiped is read again: from a screen object kept from before, over a cover, after the model's
     * end, or while the app is away. Nothing brings it back but a kit that is on show and on its reveal now, uncovered
     * (the bed: the same reveal is read again once uncovered).
     */
    @Test
    fun aWipedKitNeverComesBack() {
        val b = KitBed(FakeScene.KIT_REVEAL)
        val kit = assertNotNull(b.kit)
        assertTrue(b.m.kitHold.reveal(kit))
        b.m.wentAway()
        assertFalse(b.m.kitHold.reveal(kit), "not while away")
        b.m.returnedToForeground()
        b.seen()
        assertFalse(b.m.kitHold.reveal(kit), "not while covered")
        b.m.uncoverKit()
        val shown = assertNotNull(b.kit)
        assertTrue(b.m.kitHold.reveal(shown), "the bed: on show, uncovered, read again")
        b.m.act { lock() }
        b.seen()
        assertFalse(b.m.kitHold.reveal(shown), "a screen object kept from before the lock reads nothing")
        assertFalse(b.m.kitHold.reveal(kit))
        assertEquals(0, b.m.kitHold.groupCount)

        val ended = KitBed(FakeScene.KIT_REVEAL)
        val k2 = assertNotNull(ended.kit)
        ended.m.close()
        assertFalse(ended.m.kitHold.reveal(k2), "nothing after the model's end")
        ended.m.uncoverKit()
        ended.seen()
        assertFalse(ended.m.kitHold.reveal(k2), "not even uncovered")
        assertFalse(ended.m.keepScreenOn.value)
    }

    /** Android's LateResultsAndOvertakenTest. Attack: the refusal is said over the kit, said twice, or lost once the kit is typed back. */
    @Test
    fun aRegistrationRefusedHereAfterTheAccountWasMadeShowsItsOwnSentenceWithTheKitThenOnTheFirstScreen() {
        for ((reason, expected) in listOf(
            "self_identity_mismatch" to CreateAccountResult.ACCOUNT_MADE_IDENTITY_FAULT,
            "operator_account_held" to CreateAccountResult.ACCOUNT_MADE_OPERATOR_ACCOUNT_HELD,
        )) {
            val b = KitBed(FakeScene.CREATE_ACCOUNT)
            b.fake.script.refusedAfterCommit = reason
            b.createAccount()
            val kit = assertNotNull(b.kit, reason)
            assertEquals(expected.sentence, kit.notKeptLine, "the kit's line is the result's own sentence")
            val refusal = assertNotNull(b.m.kitRefusal.value, "the result goes with the kit: $reason")
            assertEquals(expected, refusal.result)
            assertNull(refusal.words, "said once: the kit's own line already is the sentence")
            assertNull(b.m.saidOn(b.api.snapshot), "nothing over the kit")
            b.typeBack()
            assertIs<EntryScreen.FirstRun>(b.api.snapshot.entry)
            val said = assertNotNull(b.m.saidOn(b.api.snapshot), "the first screen says it again: $reason")
            assertEquals(expected, said.result)
            assertNull(b.m.kitRefusal.value, "the refusal went with the kit")
        }
    }

    /** Android's LateResultsAndOvertakenTest. Attack: a recovery's commit that did not open here is said on the password step it left. */
    @Test
    fun aRecoverysCommitThatDidNotOpenHereIsSaidOnTheFirstScreenItLandsOn() {
        val inner = fake(FakeScene.REPLACE_PASSWORD)
        val api = object : AppApi by inner {
            override val entry: EntryApi = object : EntryApi by inner.entry {
                override suspend fun chooseReplacementPassword(screen: EntryScreen.ReplacePassword, password: String): ReplacePasswordResult {
                    inner.entry.startOver()
                    return ReplacePasswordResult.COMMITTED_NOT_OPENED
                }
            }
        }
        val m = model(api)
        m.run({ entry.chooseReplacementPassword(assertIs(snapshot.entry), NEW_PASSWORD) })
        m.onSnapshot(api.snapshot)
        assertIs<EntryScreen.FirstRun>(api.snapshot.entry, "not left on the password step")
        val said = assertNotNull(m.saidOn(api.snapshot), "said where the person lands")
        assertEquals(ReplacePasswordResult.COMMITTED_NOT_OPENED, said.result)
        assertEquals(ReplacePasswordResult.COMMITTED_NOT_OPENED.sentence, said.words.key)
    }

    /**
     * Attack: once a refusal kit is typed back, the first screen says the confirm's own answer (or the result's
     * sentence that says to save the kit now) instead of the kit's own reason; or a refusal is handed as a sentence. The
     * line is the engine's reason line for the refusal's result, a key; the refusal is a value holding the result.
     */
    @Test
    fun theTypedBackLineIsTheKitsOwnAndEachRefusalIsAValue() {
        val b = KitBed(FakeScene.REPLACE_PASSWORD)
        b.recoverWithRefusal()
        val refusal = assertNotNull(b.m.kitRefusal.value)
        val expected = KeptStops.lineWithoutKit(refusal.result)
        assertNotNull(expected, "the bed: the result has a reason line without the kit")
        // A wrong group first: said on the kit as the confirm's answer, and the refusal stays.
        val reveal = assertNotNull(b.kit)
        assertTrue(b.m.kitHold.reveal(reveal))
        val groups = (0 until b.m.kitHold.groupCount).map { assertNotNull(b.m.kitHold.group(it)).copyOf() }
        b.m.act { kit.proceedToConfirm(reveal) }
        b.seen()
        val confirm = assertNotNull(b.kit)
        b.m.kitHold.startTyping(confirm)
        for (i in 0 until 3) b.m.kitHold.type(confirm, i, "no".toCharArray())
        b.m.confirmTypedKit(confirm)
        assertEquals(KitConfirmResult.MISMATCH, b.m.saidOn(b.api.snapshot)?.result)
        assertEquals(refusal.result, b.m.kitRefusal.value?.result, "the refusal stays with the kit")
        b.m.act { kit.showKitAgain(assertNotNull((snapshot.entry as? EntryScreen.Kit)?.kit)) }
        b.seen()
        // Show again leaves the kit at its check: the groups read on the reveal are typed back there.
        val check = assertNotNull(b.kit)
        assertEquals(KitStep.CONFIRM, check.step, "show again leaves the kit at its check")
        b.m.kitHold.startTyping(check)
        check.groupsToType.forEachIndexed { i, g -> b.m.kitHold.type(check, i, groups[g - 1]) }
        b.m.confirmTypedKit(check)
        b.seen()
        assertIs<EntryScreen.FirstRun>(b.api.snapshot.entry)
        val said = assertNotNull(b.m.saidOn(b.api.snapshot))
        assertEquals(refusal.result, said.result, "the refusal's result, not the confirm's DONE")
        assertEquals(expected, said.words.key, "the kit's own reason line")
        assertNull(said.words.own)
        assertNull(said.words.line)
    }

    /** Android's LockOvertakesWorkTest. Attack: a kit's confirm that a lock overtook is said as a wrong group, or crashes. */
    @Test
    fun aKitConfirmALockOvertookIsSaidOnTheLockScreen() {
        val b = KitBed(FakeScene.KIT_REVEAL)
        val reveal = assertNotNull(b.kit)
        assertTrue(b.m.kitHold.reveal(reveal))
        val groups = (0 until 11).map { assertNotNull(b.m.kitHold.group(it)).copyOf() }
        b.m.act { kit.proceedToConfirm(reveal) }
        b.seen()
        val confirm = assertNotNull(b.kit)
        b.m.kitHold.startTyping(confirm)
        confirm.groupsToType.forEachIndexed { i, g -> b.m.kitHold.type(confirm, i, groups[g - 1]) }
        b.fake.script.holdNext()
        b.m.confirmTypedKit(confirm)
        assertTrue(b.fake.script.holding, "the confirm is under way")
        b.m.act { lock() }
        b.fake.script.releaseHold()
        b.seen()
        assertEquals(AppPhase.LOCKED, b.api.snapshot.phase)
        assertEquals(ModelLine.LOCK_OVERTOOK, ownSaid(b.api, b.m))
        assertEquals(0, b.m.kitHold.groupCount)
        assertNull(b.m.kitHold.typed(0), "nothing typed is left")
        b.crashes.none()
    }

    /**
     * Attack: a lock that lands while a refusal kit's confirm or a sign-in is under way leaves a line on the wrong
     * screen, a refusal or a kit held, a job running, or a crash.
     */
    @Test
    fun aLockOvertakingARefusalKitOrASignInLeavesNothingRunning() {
        val b = KitBed(FakeScene.REPLACE_PASSWORD)
        b.recoverWithRefusal()
        val reveal = assertNotNull(b.kit)
        assertTrue(b.m.kitHold.reveal(reveal))
        val groups = (0 until 11).map { assertNotNull(b.m.kitHold.group(it)).copyOf() }
        b.m.act { kit.proceedToConfirm(reveal) }
        b.seen()
        val confirm = assertNotNull(b.kit)
        b.m.kitHold.startTyping(confirm)
        confirm.groupsToType.forEachIndexed { i, g -> b.m.kitHold.type(confirm, i, groups[g - 1]) }
        b.fake.script.holdNext()
        b.m.confirmTypedKit(confirm)
        assertTrue(b.fake.script.holding)
        b.m.act { lock() }
        assertNotNull(b.api.snapshot.kitWiped, "the lock wiped the refusal kit and says so")
        b.fake.script.releaseHold()
        b.seen()
        assertFalse(b.api.snapshot.entry is EntryScreen.Kit)
        assertNull(b.m.kitRefusal.value, "nothing of the refusal is kept")
        assertNull(b.m.saidOn(b.api.snapshot)?.result?.takeIf { it == KitConfirmResult.DONE }, "never said as typed back")
        assertEquals(0, b.m.kitHold.groupCount)
        assertFalse(b.m.keepScreenOn.value)
        b.crashes.none()

        // A sign-in whose code is under way when the person's lock lands: the answer is said, nothing is left running.
        val s = KitBed(FakeScene.SIGN_IN)
        s.fake.script.publicInstance.addAccount(FakeScenes.EMAIL, FakeScenes.PASSWORD)
        s.fake.script.holdNext()
        var job: Job? = null
        job = s.m.run({ entry.submitSignIn(assertIs(snapshot.entry), FakeScenes.EMAIL, FakeScenes.PASSWORD) })
        assertTrue(s.fake.script.holding)
        s.m.act { lock() }
        s.m.backgrounded()
        s.fake.script.releaseHold()
        s.m.returnedToForeground()
        s.seen()
        assertTrue(assertNotNull(job).isCompleted, "nothing left running")
        val now = s.api.snapshot
        assertTrue(now.phase == AppPhase.LOCKED || now.phase == AppPhase.UNLOCKED || now.entry is EntryScreen.Kit || now.entry is EntryScreen.SignIn, "landed: ${now.phase}")
        assertFalse(s.m.saidOn(now)?.result == SignInAnswer.WRONG, "never a wrong password")
        assertNull(s.m.wentWrong.value)
        s.crashes.none()
    }

    /**
     * Attack: the confirm is sent with a field the person has not typed yet (two groups of three), and the engine is
     * asked with a group missing, or the model throws. Nothing is sent and nothing is said until every field holds
     * something; then the confirm is sent.
     */
    @Test
    fun aConfirmWithAFieldNotTypedSendsNothing() {
        val b = KitBed(FakeScene.KIT_REVEAL)
        var sent = 0
        val api = object : AppApi by b.api {
            override val kit = object : io.silencelen.andvari.core.app.KitApi by b.api.kit {
                override suspend fun confirmKit(screen: io.silencelen.andvari.core.app.KitScreen, typedGroups: List<String>): KitConfirmResult {
                    sent++
                    return b.api.kit.confirmKit(screen, typedGroups)
                }
            }
        }
        val m = model(api, b.crashes, b.clock.read)
        val reveal = assertNotNull(b.kit)
        assertTrue(m.kitHold.reveal(reveal))
        val groups = (0 until m.kitHold.groupCount).map { assertNotNull(m.kitHold.group(it)).copyOf() }
        m.act { kit.proceedToConfirm(reveal) }
        m.onSnapshot(api.snapshot)
        val confirm = assertNotNull(b.kit)
        m.kitHold.startTyping(confirm)
        confirm.groupsToType.take(2).forEachIndexed { i, g -> m.kitHold.type(confirm, i, groups[g - 1]) }
        val thrown = runCatching { m.confirmTypedKit(confirm) }.exceptionOrNull()
        assertNull(thrown?.let { it::class.simpleName }, "nothing escapes")
        assertEquals(0, sent, "nothing is sent with a field not typed")
        assertNull(m.saidOn(api.snapshot), "and nothing is said")
        val last = confirm.groupsToType.size - 1
        m.kitHold.type(confirm, last, groups[confirm.groupsToType[last] - 1])
        m.confirmTypedKit(confirm)
        assertEquals(1, sent, "every field typed: the confirm is sent")
        b.crashes.none()
    }

    /** Delivers what the model launches only when the case says so, as the iPhone's main queue does, later. */
    private class Queue : kotlinx.coroutines.CoroutineDispatcher() {
        val tasks = ArrayDeque<Runnable>()
        override fun dispatch(context: kotlin.coroutines.CoroutineContext, block: Runnable) {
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
     * Attack: the model's own lock (here the kit's idle limit) leaves the kit held until its subscription runs, later on
     * the main queue, so in the same call a screen still reads the groups. The lock wipes the hold in the same call,
     * with the subscription not yet run. The bed: the kit is held before the lock.
     */
    @Test
    fun theModelsOwnLockWipesTheKitInTheSameCallUnderAQueue() {
        val q = Queue()
        val b = KitBed(FakeScene.VAULTS)
        val crashes = ArrayList<Throwable>()
        val scope = kotlinx.coroutines.CoroutineScope(q + kotlinx.coroutines.SupervisorJob() + kotlinx.coroutines.CoroutineExceptionHandler { _, t -> crashes += t })
        val m = IphoneTrustModel(b.api, scope, JOIN_BASE, b.clock.read)
        q.drain()
        m.onSnapshot(b.api.snapshot)
        m.run({ recovery.makeKit(FakeScenes.PASSWORD) })
        q.drain()
        m.onSnapshot(b.api.snapshot)
        val kit = assertNotNull(b.api.snapshot.account?.kit, "the bed: a kit made in Settings")
        assertTrue(m.kitHold.reveal(kit))
        assertTrue(m.kitHold.groupCount > 0, "the bed: the kit is held")
        b.clock.now = assertNotNull(kit.idleLockAfterMs)
        m.tick()
        assertEquals(AppPhase.LOCKED, b.api.snapshot.phase, "the kit's limit locked")
        assertTrue(q.tasks.isNotEmpty(), "the bed: the subscription has not run yet")
        assertEquals(0, m.kitHold.groupCount, "wiped in the same call")
        q.drain()
        assertEquals(emptyList(), crashes)
    }
}
