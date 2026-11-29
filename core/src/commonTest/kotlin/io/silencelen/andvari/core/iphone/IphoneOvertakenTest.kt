package io.silencelen.andvari.core.iphone

import io.silencelen.andvari.core.app.AppApi
import io.silencelen.andvari.core.app.AppPhase
import io.silencelen.andvari.core.app.DeviceLinkHost
import io.silencelen.andvari.core.app.EntryScreen
import io.silencelen.andvari.core.app.PasswordChangeResult
import io.silencelen.andvari.core.app.PlainResult
import io.silencelen.andvari.core.app.fake.FakeAppApi
import io.silencelen.andvari.core.app.fake.FakeScene
import io.silencelen.andvari.core.app.fake.FakeScenes
import io.silencelen.andvari.core.crypto.KeysGoneException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * A lock, the server's end of the session or the person's own end landing during work the iPhone's model launched:
 * the screen on show says which one it was, with the model's own line; never a crash, never a failure, never a wrong
 * password.
 */
class IphoneOvertakenTest {
    /** The fake, counting the model's calls of the lock. */
    private class CountingLocks(val fake: FakeAppApi) : AppApi by fake {
        var locks = 0

        override fun lock() {
            locks++
            fake.lock()
        }
    }

    /** A held intent of the fake, with a lock landing while it waits, then let go. */
    private fun lockDuring(api: FakeAppApi, m: IphoneTrustModel, crashes: Crashes, start: () -> Unit) {
        api.script.holdNext()
        start()
        assertTrue(api.script.holding, "the intent is under way")
        m.act { lock() }
        api.script.releaseHold()
        m.onSnapshot(api.snapshot)
        crashes.none()
    }

    /** The person's own sign-out, as the sign-out's confirmation makes it. */
    private fun signOut(m: IphoneTrustModel) {
        m.personEnds()
        m.runSaying({ signOut() }, { null }) { r -> m.personEndAnswered(r.done) }
    }

    /**
     * Attack: the shared code's "the keys are gone", thrown into an intent, crashes the app or is said as a failure.
     * It is the lock: the app shows the lock screen, which says the lock's line, and nothing after the intent runs, so a
     * screen still there keeps what was typed. Wrapped in another exception it is the same lock; any other exception is
     * said as the general fault, and the vault stays open.
     */
    @Test
    fun anIntentThatThrowsTheKeysAreGoneIsTheLockNotACrash() {
        val crashes = Crashes()
        val (api, m) = openVault(crashes)
        var after = false
        m.run<PlainResult>({ throw KeysGoneException() }) { after = true }
        crashes.none()
        assertEquals(AppPhase.LOCKED, api.snapshot.phase, "the app shows the lock it is")
        assertEquals(ModelLine.LOCK_OVERTOOK, ownSaid(api, m))
        assertFalse(after, "nothing after it runs")

        m.run({ unlock(assertNotNull(snapshot.locked), FakeScenes.PASSWORD) })
        m.run<PlainResult>({ throw IllegalStateException("outer", KeysGoneException()) })
        crashes.none()
        assertEquals(ModelLine.LOCK_OVERTOOK, ownSaid(api, m), "wrapped, it is the same lock")

        m.run({ unlock(assertNotNull(snapshot.locked), FakeScenes.PASSWORD) })
        m.run<PlainResult>({ throw IllegalStateException("something else") })
        crashes.none()
        assertEquals(ModelLine.WENT_WRONG, ownSaid(api, m), "an intent names no vault: the general line")
        assertEquals(AppPhase.UNLOCKED, api.snapshot.phase, "not the lock: the vault stays open")
    }

    /**
     * Attack: work a lock overtook (a shared vault's action, the password change in its section, a device link's
     * approval) answers STALE, and the screen says it as a refusal, a wrong password or nothing. The lock screen says the
     * lock's line, and the password change was not made.
     */
    @Test
    fun workALockOvertookIsSaidOnTheLockScreen() {
        run {
            val crashes = Crashes()
            val api = fake(FakeScene.VAULTS)
            val m = model(api, crashes)
            lockDuring(api, m, crashes) { m.run({ vaults.createVault("Trips") }) }
            assertEquals(AppPhase.LOCKED, api.snapshot.phase)
            assertEquals(ModelLine.LOCK_OVERTOOK, ownSaid(api, m))
        }
        run {
            val crashes = Crashes()
            val api = fake(FakeScene.VAULTS)
            val m = model(api, crashes)
            var answered: PasswordChangeResult? = null
            lockDuring(api, m, crashes) {
                m.runIn(SaidSection.PASSWORD_CHANGE, { settings.changeMasterPassword(FakeScenes.PASSWORD, "a much longer master password, 2026!") }) { answered = it }
            }
            assertEquals(AppPhase.LOCKED, api.snapshot.phase)
            assertEquals(ModelLine.LOCK_OVERTOOK, ownSaid(api, m))
            assertNull(m.saidOn(api.snapshot)?.section, "said under the lock screen's top, not in a section it no longer shows")
            assertNotNull(answered, "its answer came: $answered")
            m.run({ unlock(assertNotNull(snapshot.locked), FakeScenes.PASSWORD) })
            assertEquals(AppPhase.UNLOCKED, api.snapshot.phase, "not done: the old password still opens the vault")
            assertNull(m.saidOn(api.snapshot), "the unlock clears it")
        }
        run {
            val crashes = Crashes()
            val api = fake(FakeScene.HOST_LINK_TYPE_DIGITS)
            val m = model(api, crashes)
            val typing = assertIs<DeviceLinkHost.TypeDigits>(assertNotNull(api.snapshot.account).deviceLink)
            m.runIn(SaidSection.DEVICE_LINK, { devices.submitDeviceDigits(typing, api.script.joiningDeviceCode) })
            val approvable = assertIs<DeviceLinkHost.Approvable>(assertNotNull(api.snapshot.account).deviceLink)
            lockDuring(api, m, crashes) { m.runIn(SaidSection.DEVICE_LINK, { devices.approveWithPassword(approvable, FakeScenes.PASSWORD) }) }
            assertEquals(AppPhase.LOCKED, api.snapshot.phase)
            assertEquals(ModelLine.LOCK_OVERTOOK, ownSaid(api, m))
        }
    }

    /**
     * Attack: work the server's end of the session overtook is said as a lock (the person would unlock and find a
     * read-only copy). On the lock screen of a session the server ended, it says the session's line, thrown or answered
     * STALE, from an intent or a plain act; a lock is still the lock; the first screen has nothing to unlock.
     */
    @Test
    fun workTheServersEndOfTheSessionOvertookIsNotSaidAsALock() {
        openVault().let { (api, m) ->
            m.run<PlainResult>({ api.script.sessionEndedByServer(); throw KeysGoneException() })
            assertEquals(true, api.snapshot.locked?.signedOutByServer, "the lock screen of a session the server ended")
            assertEquals(ModelLine.SESSION_ENDED_OVERTOOK, ownSaid(api, m))
        }
        openVault().let { (api, m) ->
            m.run({ api.script.sessionEndedByServer(); PlainResult.STALE })
            assertEquals(ModelLine.SESSION_ENDED_OVERTOOK, ownSaid(api, m))
        }
        openVault().let { (api, m) ->
            m.act { api.script.sessionEndedByServer(); throw KeysGoneException() }
            assertEquals(ModelLine.SESSION_ENDED_OVERTOOK, ownSaid(api, m))
        }
        openVault().let { (api, m) ->
            m.run<PlainResult>({ lock(); throw KeysGoneException() })
            assertEquals(false, api.snapshot.locked?.signedOutByServer)
            assertEquals(ModelLine.LOCK_OVERTOOK, ownSaid(api, m))
        }
        val first = fake(FakeScene.FIRST_RUN)
        assertEquals(ModelLine.SESSION_ENDED_OVERTOOK, model(first).overtookWords(first.snapshot))
    }

    /**
     * Attack: the keys are gone but the app still shows the vault open (the throw came before any lock), so the person
     * goes on working in a vault that can do nothing. The model locks it, once; where the lock already landed, it does
     * not lock again.
     */
    @Test
    fun theVaultLocksWhenALockOvertookWorkWhileItStillShowsOpen() {
        val (fake, _) = openVault()
        val api = CountingLocks(fake)
        val m = model(api)
        assertEquals(AppPhase.UNLOCKED, api.snapshot.phase, "the vault shows open")
        m.run<PlainResult>({ throw KeysGoneException() })
        assertEquals(1, api.locks, "the model locked it")
        assertEquals(AppPhase.LOCKED, api.snapshot.phase)
        assertEquals(ModelLine.LOCK_OVERTOOK, ownSaid(api, m))

        m.run({ unlock(assertNotNull(snapshot.locked), FakeScenes.PASSWORD) })
        assertEquals(AppPhase.UNLOCKED, api.snapshot.phase)
        m.run<PlainResult>({ fake.lock(); throw KeysGoneException() })
        assertEquals(1, api.locks, "already locked: not locked again")
        assertEquals(ModelLine.LOCK_OVERTOOK, ownSaid(api, m))
    }

    /**
     * Attack: work overtaken by the person's own sign-out is said as the server's end, or a later end by the server is
     * said as the person's. The person's line holds at the landing and for work asked before it (even once the person
     * asked something since); the first thing asked after the landing takes it away, a plain act too; an end whose act
     * threw is not made, so the server's later end is the server's.
     */
    @Test
    fun workAskedBeforeThePersonsEndSaysThePersonsEnd() {
        run {
            val api = fake(FakeScene.VAULTS)
            val m = model(api)
            signOut(m)
            assertIs<EntryScreen.FirstRun>(api.snapshot.entry)
            assertEquals(ModelLine.PERSON_ENDED_OVERTOOK, m.overtookWords(api.snapshot), "the moment of the landing")
            m.run({ PlainResult.DONE })
            assertEquals(ModelLine.SESSION_ENDED_OVERTOOK, m.overtookWords(api.snapshot), "gone at the first thing asked after it")
        }
        run {
            val api = fake(FakeScene.VAULTS)
            val m = model(api)
            signOut(m)
            m.act { }
            assertEquals(ModelLine.SESSION_ENDED_OVERTOOK, m.overtookWords(api.snapshot), "a plain act counts as asking")
        }
        run {
            val api = fake(FakeScene.VAULTS)
            val m = model(api)
            api.script.holdNext()
            m.runIn(SaidSection.PASSWORD_CHANGE, { settings.changeMasterPassword(FakeScenes.PASSWORD, "a much longer master password, 2026!") })
            assertTrue(api.script.holding)
            signOut(m)
            assertIs<EntryScreen.FirstRun>(api.snapshot.entry)
            m.act { }
            api.script.releaseHold()
            m.onSnapshot(api.snapshot)
            assertEquals(ModelLine.PERSON_ENDED_OVERTOOK, ownSaid(api, m), "it was the person's end that overtook it")
        }
        run {
            val api = fake(FakeScene.VAULTS)
            val m = model(api)
            m.personEnds()
            m.run<PlainResult>({ throw IllegalStateException("a fault of the shared code") })
            assertNotNull(m.saidOn(api.snapshot), "the fault is said")
            assertEquals(AppPhase.UNLOCKED, api.snapshot.phase)
            api.script.sessionEndedByServer()
            api.signInAgain(assertNotNull(api.snapshot.locked))
            m.onSnapshot(api.snapshot)
            assertEquals(AppPhase.ENTRY, api.snapshot.phase)
            assertEquals(ModelLine.SESSION_ENDED_OVERTOOK, m.overtookWords(api.snapshot), "the server's end, not the person's")
        }
        run {
            val first = fake(FakeScene.FIRST_RUN)
            val f = model(first)
            f.personEnds()
            f.onSnapshot(first.snapshot)
            f.run<PlainResult>({ throw IllegalStateException("a fault of the shared code") })
            assertEquals(ModelLine.SESSION_ENDED_OVERTOOK, f.overtookWords(first.snapshot))
        }
    }
}
