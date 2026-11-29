package io.silencelen.andvari.core.iphone

import io.silencelen.andvari.core.app.AppApi
import io.silencelen.andvari.core.app.AppPhase
import io.silencelen.andvari.core.app.AppSnapshot
import io.silencelen.andvari.core.app.CopyKey
import io.silencelen.andvari.core.app.EntryScreen
import io.silencelen.andvari.core.app.IntentResult
import io.silencelen.andvari.core.app.KitReason
import io.silencelen.andvari.core.app.NewAccountInput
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
 * A recovery kit under the lock clock: one that arrives while the app is away is locked as it arrives and never drawn;
 * every kit counts its own limit with its warning; the screen is kept awake only while a kit is on show; and a kit is
 * covered the moment the app goes away, until the person uncovers it. The fake plays the engine's lock: a kit of a
 * committed change is wiped and the notice follows.
 */
class IphoneKitClockTest {
    /** Attack: a refusal kit whose answer arrives in the background is drawn at the return, uncovered, its count fresh. */
    @Test
    fun aRefusalKitArrivingWhileTheAppIsAwayIsLockedAsItArrivesNeverDrawnAtTheReturn() {
        val b = KitBed(FakeScene.CREATE_ACCOUNT)
        b.fake.script.refusedAfterCommit = "self_identity_mismatch"
        b.m.backgrounded()
        assertEquals(0, b.api.locks, "nothing to lock on the form")
        b.clock.now = 1_000
        b.createAccount()
        assertIs<EntryScreen.FirstRun>(b.api.snapshot.entry, "the lock took the kit as it arrived")
        val notice = assertNotNull(b.api.snapshot.kitWiped, "the kit is said gone")
        assertTrue(notice.unseen, "the engine was told the app was away: never on the screen")
        assertEquals(CopyKey.KIT_WIPED_UNSEEN_AFTER_REGISTRATION_NOT_HERE, notice.line)
        assertEquals(1, b.api.locks, "locked as it arrived")
        assertTrue(b.m.kitCovered.value, "and covered, in case the lock leaves it in place")
        assertFalse(b.m.keepScreenOn.value)

        b.clock.now += 3_600_000
        b.m.returnedToForeground()
        b.seen()
        assertFalse(b.api.snapshot.entry is EntryScreen.Kit, "no frame of the kit at the return")
        assertEquals(1, b.api.locks, "the lock came before the return, not at it")
        assertSame(notice, b.api.snapshot.kitWiped, "the notice stands until its dismissal")
        // The refusal that came with the kit is not left standing, nor said on the first screen beside the engine's notice.
        assertNull(b.m.kitRefusal.value, "no refusal of a kit locked away")
        assertNull(b.m.said.value, "nothing said beside the notice, on any screen")
        b.m.tick()
        assertEquals(1, b.api.locks)
        assertNull(b.m.idleLockDueInMs(), "nothing left under the clock")
        b.crashes.none()
    }

    /** Attack: an ordinary kit arriving in the background waits for the first tick after the return. */
    @Test
    fun anOrdinaryKitArrivingWhileTheAppIsAwayIsLockedAsItArrivesToo() {
        val b = KitBed(FakeScene.CREATE_ACCOUNT)
        b.m.backgrounded()
        b.createAccount()
        assertEquals(1, b.api.locks, "locked as it arrived, not at the first tick after the return")
        assertTrue(b.api.snapshot.entry !is EntryScreen.Kit || b.m.kitCovered.value, "taken by the lock, or covered")
        assertNull(b.m.wentWrong.value)
        b.clock.now += 3_600_000
        b.m.returnedToForeground()
        b.seen()
        assertTrue(b.api.snapshot.entry !is EntryScreen.Kit || b.m.kitCovered.value, "no frame of the kit at the return")
    }

    /**
     * Attack: a registration's commit is refused (a kit comes with its refusal) while the app is away, and the engine
     * publishes the kit before its answer comes back. The model locks the kit away as it arrives, and then the answer
     * says its refusal on the first screen, or keeps it beside a kit that is gone, although the engine's notice says
     * the kit is gone. Nothing of such an answer is said or kept; on show, the answer stands with its kit (the bed).
     */
    @Test
    fun aRegistrationsAnswerWhoseKitWasLockedAwayBeforeTheAnswerSaysNothing() {
        for (away in listOf(false, true)) {
            val b = KitBed(FakeScene.CREATE_ACCOUNT)
            b.fake.script.refusedAfterCommit = "self_identity_mismatch"
            if (away) b.m.backgrounded()
            val screen = assertIs<EntryScreen.CreateAccount>(b.api.snapshot.entry)
            val gate = CompletableDeferred<Unit>()
            var answered: Any? = null
            b.m.run({
                val r = entry.createAccount(screen, NewAccountInput("", "Ada", NEW_PASSWORD, true))
                gate.await()
                r
            }, after = { answered = it })
            if (!away) {
                assertIs<EntryScreen.Kit>(b.api.snapshot.entry, "the bed: on show, the kit stands before the answer")
                assertEquals(0, b.api.locks, "the bed: on show, nothing locks")
                gate.complete(Unit)
                assertNotNull(answered, "the bed: the answer came")
                assertTrue(movesWithPerson(answered as IntentResult), "the bed: an answer that moves the person")
                assertNotNull(b.m.kitRefusal.value, "the bed: on show, the answer is kept with its kit")
            } else {
                assertEquals(1, b.api.locks, "the bed: the kit was locked away as it arrived")
                assertFalse(b.api.snapshot.entry is EntryScreen.Kit, "the bed: the lock took the kit off the screen before the answer")
                gate.complete(Unit)
                assertNotNull(answered, "the bed: the answer came")
                assertNull(b.m.said.value?.result, "nothing said of an answer whose kit was locked away")
                assertNull(b.m.said.value, "nothing said at all of it")
                assertNull(b.m.kitRefusal.value, "nothing kept beside a kit that is gone")
            }
            b.crashes.none()
        }
    }

    /** Attack: a kit arriving while the app is on show is locked away, or counts from before it came on show. */
    @Test
    fun aKitArrivingInTheForegroundIsShownAndItsCountStartsAtItsArrival() {
        val b = KitBed(FakeScene.CREATE_ACCOUNT)
        b.fake.script.refusedAfterCommit = "self_identity_mismatch"
        b.clock.now = 200_000
        b.createAccount()
        val limit = assertNotNull(assertNotNull(b.kit).idleLockAfterMs)
        assertEquals(0, b.api.locks, "a kit arriving while the app is on show is shown")
        assertFalse(b.m.kitCovered.value)
        assertEquals(limit, b.m.idleLockDueInMs(), "its count starts at its arrival")
        b.clock.now += limit
        b.m.tick()
        assertEquals(1, b.api.locks)
    }

    /** Attack: a kit made while the app is away on an excursion (a share sheet, the print screen) is drawn at the return. */
    @Test
    fun aKitArrivingAfterAnExcursionIsLockedAsItArrives() {
        val b = KitBed(FakeScene.LOCKED)
        b.fake.script.publicInstance.accounts.values.first().kitSaved = false
        b.m.wentAway()
        b.m.run({ unlock(assertNotNull(snapshot.locked), FakeScenes.PASSWORD) })
        assertEquals(1, b.api.locks, "the kit that unlock made was locked away at once")
        assertEquals(AppPhase.LOCKED, b.api.snapshot.phase, "the lock took the kit and its keys")
    }

    /** Attack: a refusal kit left behind an excursion outlives its own limit because no frame is drawn meanwhile. */
    @Test
    fun aRefusalKitBehindAnExcursionIsLockedAtItsOwnLimit() {
        val b = KitBed(FakeScene.REPLACE_PASSWORD)
        b.clock.now = 50_000
        b.recoverWithRefusal()
        val limit = assertNotNull(assertNotNull(b.kit).idleLockAfterMs)
        b.m.wentAway()
        assertEquals(limit, b.m.idleLockDueInMs(), "the kit's own limit, from its arrival")
        b.clock.now += limit / 2
        assertEquals(limit / 2, b.m.idleLockDueInMs())
        b.clock.now += limit / 2
        b.m.tick()
        assertEquals(1, b.api.locks, "locked while away")
    }

    /** Attack: the kit an unlock makes for a never-saved account is counted on the vault's window, not its own limit. */
    @Test
    fun aNeverSavedKitAnUnlockLeavesInTheJourneyIsLockedAtItsOwnLimit() {
        val b = KitBed(FakeScene.LOCKED)
        b.fake.script.publicInstance.accounts.values.first().kitSaved = false
        b.m.touched()
        b.m.run({ unlock(assertNotNull(snapshot.locked), FakeScenes.PASSWORD) })
        val kit = assertNotNull(b.kit, "the unlock made a kit in the journey")
        assertEquals(KitReason.NEVER_SAVED, kit.reason)
        val limit = assertNotNull(kit.idleLockAfterMs)
        assertEquals(minOf(limit, 30_000L), kit.idleWarnBeforeMs)
        assertEquals(limit, b.m.idleLockDueInMs())
        b.clock.now = limit - 1
        b.m.tick()
        assertEquals(0, b.api.locks)
        b.clock.now = limit
        assertEquals(0L, b.m.idleLockDueInMs())
        b.m.tick()
        assertEquals(1, b.api.locks)
        assertEquals(AppPhase.LOCKED, b.api.snapshot.phase)
        assertNull(b.m.idleLockDueInMs(), "nothing left under the clock")
    }

    /** Attack: the screen is kept awake with no kit on show, in the background, or past the kit's limit. */
    @Test
    fun theScreenStaysOnWhileAKitIsOnShowUpToItsLimitAndNotOtherwise() {
        val b = KitBed(FakeScene.KIT_REVEAL)
        assertTrue(b.m.keepScreenOn.value, "a kit on show")
        b.clock.now = b.m.autoLockMs() - 1
        b.m.tick()
        assertTrue(b.m.keepScreenOn.value, "up to its limit")
        b.m.backgrounded()
        assertFalse(b.m.keepScreenOn.value, "not in the background, nor covered")
        b.m.returnedToForeground()
        b.seen()
        assertFalse(b.m.keepScreenOn.value)

        val v = KitBed(FakeScene.VAULTS)
        assertFalse(v.m.keepScreenOn.value, "an open vault without a kit never keeps the screen on")
        v.m.tick()
        assertFalse(v.m.keepScreenOn.value)
    }

    /** Attack: a refusal kit keeps the screen on past its limit, or the hold outlives the lock. */
    @Test
    fun theRefusalKitKeepsTheScreenOnUntilItsLimitThenLetsGo() {
        val b = KitBed(FakeScene.REPLACE_PASSWORD)
        b.recoverWithRefusal()
        val kit = assertNotNull(b.kit)
        val limit = assertNotNull(kit.idleLockAfterMs)
        assertTrue(b.m.keepScreenOn.value)
        b.clock.now = limit - (kit.idleWarnBeforeMs ?: 0L)
        b.m.tick()
        assertEquals(kit.idleWarningLine, b.m.kitIdleWarning.value?.key, "the warning comes")
        assertTrue(b.m.keepScreenOn.value, "the warning's time included")
        b.clock.now = limit
        b.m.tick()
        assertEquals(1, b.api.locks)
        assertFalse(b.m.keepScreenOn.value, "the limit ends it, not the phone's timeout")
        assertNull(b.m.kitIdleWarning.value)
    }

    /** Attack: some way out of a kit (a cover, an excursion, a lock, a typed-back kit, a fault, the model's end) keeps the screen on. */
    @Test
    fun theScreenIsLetGoOnEveryWayOut() {
        val ways = listOf<Pair<String, (KitBed) -> Unit>>(
            "cover" to { it.m.wentAway() },
            "lock" to { it.m.act { lock() } },
            "typed back" to { it.typeBack() },
            "the background" to { it.m.backgrounded() },
            "a fault: the snapshot cannot be read" to { b ->
                b.api.snapshotFails = true
                b.m.tick()
                b.api.snapshotFails = false
            },
            "the model's end" to { it.m.close() },
        )
        for ((name, way) in ways) {
            val b = KitBed(FakeScene.KIT_REVEAL)
            assertTrue(b.m.keepScreenOn.value, "$name: the bed keeps it on")
            way(b)
            b.seen()
            b.m.tick()
            assertFalse(b.m.keepScreenOn.value, "$name lets the screen go")
            b.crashes.none()
        }
    }

    /**
     * Android's KitWipedAndIdleLimitTest's first case, the model's part (the dismissal itself and the drawing are
     * other parts'): the notice that a kit is gone stands through an opening, a tick, a lock and the background, and
     * the model never dismisses it by itself. The bed: the engine's dismissal takes it.
     */
    @Test
    fun theKitWipedNoticeStandsThroughOpeningLockAndBackgroundAndTheModelNeverDismissesIt() {
        val b = KitBed(FakeScene.REPLACE_PASSWORD)
        b.recoverWithRefusal()
        b.m.act { lock() }
        b.seen()
        val notice = assertNotNull(b.api.snapshot.kitWiped)
        b.m.tick()
        b.m.touched()
        b.m.backgrounded()
        b.m.returnedToForeground()
        b.m.wentAway()
        b.m.returnedToForeground()
        b.seen()
        b.m.close()
        assertSame(notice, b.api.snapshot.kitWiped, "nothing the model does takes it")
        assertTrue(b.api.dismissed.isEmpty(), "the model never dismisses it by itself")
        b.api.dismissKitWiped(notice)
        assertNull(b.api.snapshot.kitWiped, "the bed: the engine's dismissal takes it")
    }

    /** Attack: a refusal kit counts from before it came on show, warns at the wrong time, or loses the count at a step change. */
    @Test
    fun aKitShownWithARefusalLocksAtItsLimitAfterItsWarningCountedFromWhenItCameOnShow() {
        val b = KitBed(FakeScene.REPLACE_PASSWORD)
        b.clock.now = 200_000
        b.recoverWithRefusal()
        val kit = assertNotNull(b.kit)
        val limit = assertNotNull(kit.idleLockAfterMs)
        val warnBefore = assertNotNull(kit.idleWarnBeforeMs)
        val shownAt = b.clock.now
        b.clock.now = shownAt + limit - warnBefore - 1
        b.m.tick()
        assertNull(b.m.kitIdleWarning.value)
        assertEquals(0, b.api.locks, "the count starts when the kit came on show")
        b.clock.now += 1
        b.m.tick()
        assertEquals(assertNotNull(kit.idleWarningLine), b.m.kitIdleWarning.value?.key, "the engine's warning, at its time")
        b.m.act { this.kit.proceedToConfirm(kit) }
        b.seen()
        b.m.tick()
        assertNotNull(b.m.kitIdleWarning.value, "still warned on the confirm step")
        b.m.touched()
        assertNull(b.m.kitIdleWarning.value)
        val touchedAt = b.clock.now
        b.clock.now = touchedAt + limit - 1
        b.m.tick()
        assertEquals(0, b.api.locks)
        b.clock.now = touchedAt + limit
        b.m.tick()
        assertEquals(1, b.api.locks, "at the limit the model locks; the lock wipes the kit and sets the notice")
        assertNull(b.m.kitIdleWarning.value)
    }

    /** Attack: the ordinary kit has no limit of its own, or is counted on the vault's window. */
    @Test
    fun anOrdinaryKitHasItsOwnLimitAndWarningAndLocksAtIt() {
        val b = KitBed(FakeScene.KIT_REVEAL)
        val kit = assertNotNull(b.kit)
        assertNull(kit.notKeptLine)
        val limit = assertNotNull(kit.idleLockAfterMs)
        assertEquals(300_000L, limit, "no policy kept for this server")
        assertEquals(minOf(limit, 30_000L), kit.idleWarnBeforeMs)
        val line = assertNotNull(kit.idleWarningLine)
        assertTrue(b.m.locksNow(b.api.snapshot))
        b.clock.now = limit - 30_000L - 1
        b.m.tick()
        assertNull(b.m.kitIdleWarning.value)
        b.clock.now += 1
        b.m.tick()
        assertEquals(line, b.m.kitIdleWarning.value?.key)
        b.clock.now = limit - 1
        b.m.tick()
        assertEquals(0, b.api.locks)
        b.clock.now = limit
        b.m.tick()
        assertEquals(1, b.api.locks)
        assertNull(b.m.kitIdleWarning.value)
    }

    /**
     * Attack: the picture iOS takes for the app switcher shows the kit, because the cover lands after the call that
     * reports the going away has returned. Both calls answer the cover in the same call, for the journey's kit and for a
     * kit made in Settings, and whether the lock then takes the kit or not; with no kit on show they answer no cover.
     */
    @Test
    fun theKitIsCoveredInTheSameCallThatReportsTheGoingAway() {
        val journey = KitBed(FakeScene.KIT_REVEAL)
        assertTrue(journey.m.wentAway(), "an excursion: covered in the call")
        assertTrue(journey.m.kitCovered.value)
        val background = KitBed(FakeScene.KIT_REVEAL)
        assertTrue(background.m.backgrounded(), "the background: covered in the call, the lock after")

        val settings = KitBed(FakeScene.VAULTS)
        settings.m.run({ recovery.makeKit(FakeScenes.PASSWORD) })
        settings.seen()
        assertNotNull(settings.api.snapshot.account?.kit, "a kit made in Settings is on show")
        assertTrue(settings.m.wentAway(), "covered in the call")

        val none = KitBed(FakeScene.VAULTS)
        assertFalse(none.m.wentAway(), "nothing to cover")
        assertFalse(KitBed(FakeScene.SIGN_IN).m.backgrounded())
    }

    /** The fake, its snapshot unreadable for one read once armed: a fault in the kit's own work. */
    private class SnapshotThrowsOnce(val fake: FakeAppApi) : AppApi by fake {
        var armed = false

        override val snapshot: AppSnapshot
            get() {
                if (armed) {
                    armed = false
                    throw IllegalStateException("the snapshot cannot be read once")
                }
                return fake.snapshot
            }
    }

    /**
     * Attack: the cover a fault makes while the app stays on screen is taken for the background's, so the screen says the
     * kit waits to be shown again. Each cover is told apart and said in its own words, and each goes when the cover goes:
     * the background's when the person shows the kit again, the fault's by the lock, the way out of the kit's screen.
     */
    @Test
    fun theFaultsCoverAndTheBackgroundsAreToldApartAndEachIsSaidInItsOwnWords() {
        val crashes = Crashes()
        val api = SnapshotThrowsOnce(fake(FakeScene.KIT_REVEAL))
        val m = model(api, crashes)
        assertNotNull((api.snapshot.entry as? EntryScreen.Kit)?.kit, "the bed: a kit on show")
        assertFalse(m.kitCoveredByFault.value, "the bed: no cover")
        api.armed = true
        m.tick()
        assertTrue(m.kitCovered.value, "a fault in the kit's own work covers it")
        assertTrue(m.kitCoveredByFault.value, "as the fault's cover")
        val faultWords = assertNotNull(IphoneSentences.kitCovered(m.kitCovered.value, m.kitCoveredByFault.value)).shown()

        val away = KitBed(FakeScene.KIT_REVEAL)
        away.m.wentAway()
        assertTrue(away.m.kitCovered.value, "going away covers it")
        assertFalse(away.m.kitCoveredByFault.value, "as the background's cover")
        val awayWords = assertNotNull(IphoneSentences.kitCovered(away.m.kitCovered.value, away.m.kitCoveredByFault.value)).shown()
        assertTrue(faultWords != awayWords, "each cover in its own words: $faultWords")

        away.m.returnedToForeground()
        away.seen()
        away.m.uncoverKit()
        assertFalse(away.m.kitCovered.value || away.m.kitCoveredByFault.value, "showing it again clears the background's cover")

        m.onSnapshot(api.snapshot)
        assertTrue(m.kitCovered.value && m.kitCoveredByFault.value, "a drawing keeps the fault's cover while the kit is on show")
        m.lock()
        m.onSnapshot(api.snapshot)
        assertTrue(api.snapshot.entry !is EntryScreen.Kit, "the lock takes the kit's screen")
        assertFalse(m.kitCovered.value || m.kitCoveredByFault.value, "and the fault's cover goes with it")
        crashes.none()
        away.crashes.none()
    }

    /** Attack: "show the kit again" over the fault's cover shows the kit that the fault closed. */
    @Test
    fun onTheFaultsCoverShowingTheKitAgainShowsNothing() {
        val crashes = Crashes()
        val api = SnapshotThrowsOnce(fake(FakeScene.KIT_REVEAL))
        val m = model(api, crashes)
        api.armed = true
        m.tick()
        m.onSnapshot(api.snapshot)
        val kit = assertNotNull((api.snapshot.entry as? EntryScreen.Kit)?.kit, "the bed: the kit's screen is still there")
        assertTrue(m.kitCovered.value, "the bed: covered")
        m.uncoverKit()
        m.onSnapshot(api.snapshot)
        m.tick()
        assertTrue(m.kitCovered.value, "the fault's cover stays")
        assertTrue(m.kitCoveredByFault.value, "as the fault's")
        assertFalse(m.kitHold.reveal(kit), "nothing of the kit is read")
        assertEquals(0, m.kitHold.groupCount, "nothing of the kit is held")
        assertFalse(m.keepScreenOn.value, "and the screen is not kept on for it")
        crashes.none()
    }

    /**
     * Attack: the cover goes by itself (a snapshot, the return, a tick, a touch) and the kit is drawn again without
     * the person asking. Only `uncoverKit` takes it, and then the kit is drawn again (the bed).
     */
    @Test
    fun aCoveredKitStaysCoveredUntilThePersonUncoversIt() {
        for (scene in listOf("journey", "settings")) {
            val b = KitBed(if (scene == "journey") FakeScene.KIT_REVEAL else FakeScene.VAULTS)
            if (scene == "settings") {
                b.m.run({ recovery.makeKit(FakeScenes.PASSWORD) })
                b.seen()
            }
            assertNotNull(b.kit, scene)
            b.m.wentAway()
            b.m.returnedToForeground()
            b.seen()
            b.m.tick()
            b.m.touched()
            b.seen()
            assertNotNull(b.kit, "$scene: still on show")
            assertTrue(b.m.kitCovered.value, "$scene: still covered")
            assertFalse(b.m.kitHold.reveal(assertNotNull(b.kit)), "$scene: nothing of it is read while covered")
            b.m.uncoverKit()
            assertFalse(b.m.kitCovered.value)
            assertTrue(b.m.kitHold.reveal(assertNotNull(b.kit)), "$scene: drawn again once the person uncovers it")
            assertTrue(b.m.keepScreenOn.value, scene)
        }
    }

    /**
     * Attack: a kit whose own limit is shorter than the app's window is locked by the app's window instead, so it stays on
     * show past the limit its server set: an ordinary kit of the journey, and one an unlock left there because it was
     * never saved, each under a server's policy of one minute while the journey's window is five. Each locks at its own
     * limit, not before it.
     */
    @Test
    fun aKitWhoseOwnLimitIsNotTheAppsWindowLocksAtItsOwnLimit() {
        // The kit's server keeps a policy of one minute when the kit is made.
        val ordinary = KitBed(FakeScene.CREATE_ACCOUNT)
        ordinary.fake.script.publicInstance.autoLockSeconds = 60
        ordinary.createAccount()
        ordinary.seen()
        val never = KitBed(FakeScene.LOCKED)
        never.fake.script.publicInstance.accounts.values.first().kitSaved = false
        never.fake.script.publicInstance.autoLockSeconds = 60
        never.m.run({ unlock(assertNotNull(snapshot.locked), FakeScenes.PASSWORD) })
        never.seen()
        val beds = listOf(ordinary, never)
        for (b in beds) {
            val kit = assertNotNull(b.kit)
            assertEquals(60_000L, kit.idleLockAfterMs, "the bed: the kit's own limit is the server's minute")
            assertEquals(IphoneTrustModel.DEFAULT_AUTO_LOCK_MS, b.m.autoLockMs(), "the bed: the journey's window is the default")
            b.clock.now = 60_000L - 1
            b.m.tick()
            assertEquals(0, b.api.locks, "${kit.reason}: not before its limit")
            b.clock.now = 60_000L
            b.m.tick()
            assertEquals(1, b.api.locks, "${kit.reason}: locked at its own limit")
            b.crashes.none()
        }
    }
}
