package io.silencelen.andvari.core.app.engine

import io.silencelen.andvari.core.app.AppPhase
import io.silencelen.andvari.core.app.PlainResult
import io.silencelen.andvari.core.app.SignOutCheck
import io.silencelen.andvari.core.app.engine.RestoredStopRig.Env
import io.silencelen.andvari.core.app.engine.RestoredStopRig.cacheName
import io.silencelen.andvari.core.app.engine.RestoredStopRig.copyAtRest
import io.silencelen.andvari.core.app.engine.RestoredStopRig.signInAgain
import io.silencelen.andvari.core.app.engine.RestoredStopRig.unlock
import io.silencelen.andvari.core.client.session.SessionKeeper
import io.silencelen.andvari.core.crypto.createCryptoProvider
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNotSame
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

/**
 * The first answer of the sign-out over this device's copy that cannot be opened ("Try again"), pressed with whichever
 * check the app kept: a try is made whenever the check handed now is of the same account and says the copy cannot be
 * opened, since a try deletes nothing; the answer then says whether the check the press carried still holds. The bed is
 * a sign-in whose opening of the account's copy at rest (not stopped) fails, with the keys held and no vault open.
 */
class EngineTryOpeningAgainPressTest {
    private val crypto = createCryptoProvider()

    /** The dead end of a sign-in: [name] is the copy's file, and the file opens again once [Env.files]' `openFails` is off. */
    private class Bed(val e: Env, val name: String)

    private suspend fun signedInIntoTheDeadEnd(): Bed {
        val first = RestoredStopRig.env(crypto)
        first.copyAtRest()
        val name = first.cacheName()
        first.app.lock()
        first.app.close()
        first.secure.set(SessionKeeper.KEY, null)
        val e = RestoredStopRig.env(crypto, from = first)
        e.files.openFails = true
        assertTrue(runCatching { e.signInAgain() }.isFailure, "the sign-in's opening fails")
        assertEquals(AppPhase.UNLOCKED, e.app.snapshot.phase, "signed in")
        assertNotNull(e.app.keeper.established, "the keys are held")
        assertNull(e.app.content, "no vault")
        assertTrue(assertNotNull(e.app.signOutCheck(), "a check").unopenableCopy, "the check says the copy cannot be opened")
        assertFalse(name in e.files.deleted)
        return Bed(e, name)
    }

    private fun Bed.check(what: String): SignOutCheck {
        val c = assertNotNull(e.app.signOutCheck(), "$what: a check")
        assertTrue(c.unopenableCopy, "$what: the copy cannot be opened")
        return c
    }

    /** What a press over [check] did: its answer, the files opened during it and the snapshots published during it. */
    private class Press(val answer: PlainResult, val opens: Int, val published: Int)

    private suspend fun Bed.press(check: SignOutCheck): Press {
        var opens = 0
        var published = 0
        e.files.duringOpen = { opens++ }
        val sub = e.app.observe { published++ }
        val before = published
        try {
            val answer = e.app.tryOpeningAgain(check)
            return Press(answer, opens, published - before)
        } finally {
            sub.close()
            e.files.duringOpen = null
        }
    }

    /** The files that one reading of the check opens now (it reads the copy's mark at rest where it cannot tell yet). */
    private fun Bed.opensOfARead(): Int {
        var opens = 0
        e.files.duringOpen = { opens++ }
        e.app.signOutCheck()
        e.files.duringOpen = null
        return opens
    }

    /**
     * A try was made: the failure or the vault was published, which no reading of the check does, and a file was opened
     * beyond what the press's own reading of the check opens.
     */
    private fun assertTried(p: Press, read: Int, what: String) {
        assertTrue(p.published > 0, "$what: the try is published")
        assertTrue(p.opens >= read + 1, "$what: an opening was tried (${p.opens} files opened, a reading opens $read)")
    }

    private fun Bed.assertNothingDeleted(what: String) {
        assertFalse(name in e.files.deleted, "$what: the copy stays")
        assertTrue(e.files.deleted.isEmpty(), "$what: nothing is deleted")
    }

    /** A: a failed press, the file mended, and the next press with the check the app kept opens the vault. */
    @Test fun theNextPressAfterAFailedTryAndAMendedFileOpensTheVault() = runBlocking<Unit> {
        val b = signedInIntoTheDeadEnd()
        val kept = b.check("before")
        val read = b.opensOfARead()
        val failed = b.press(kept)
        assertEquals(PlainResult.FAILED, failed.answer, "the file is still bad")
        assertTried(failed, read, "the first press")
        assertSame(kept, b.e.app.signOutCheck(), "the same check after the failed try")
        b.e.files.openFails = false
        val opened = b.press(kept)
        assertEquals(PlainResult.DONE, opened.answer, "the next press opens the vault")
        assertTrue(opened.opens > 0, "an opening was tried")
        val v = assertNotNull(b.e.app.vault, "a vault is open")
        assertTrue(!v.closed && v.keptAtRest, "the copy at rest itself")
        assertNotNull(b.e.app.content, "its content is there")
        assertEquals(AppPhase.UNLOCKED, b.e.app.snapshot.phase)
        assertFalse(assertNotNull(b.e.app.signOutCheck()).unopenableCopy, "the next check is the ordinary one")
        b.assertNothingDeleted("after the opening")
    }

    /**
     * B: the check changed between two presses (a reading of the mended file between them; the file bad again): the press
     * over the older check still tries, and is STALE; the press over the check handed now fails, and that check stays.
     */
    @Test fun aPressOverAnOlderCheckOfTheSameCopyTriesAndIsStale() = runBlocking<Unit> {
        val b = signedInIntoTheDeadEnd()
        val older = b.check("before")
        b.e.files.openFails = false
        val now = b.check("the file read once")
        assertNotSame(older, now, "the check changed")
        b.e.files.openFails = true
        assertSame(now, b.check("the file bad again"), "the check handed now holds")
        val read = b.opensOfARead()
        val stale = b.press(older)
        assertEquals(PlainResult.STALE, stale.answer, "the older check no longer holds")
        assertTried(stale, read, "the press over the older check")
        assertNull(b.e.app.content, "no vault")
        // The try's composition forgets what the reading kept of the copy's stop, so the check handed after it is another
        // again (the copy's mark cannot be read while the file is bad); the press carrying that one fails, and it stays.
        val after = b.check("after the try")
        assertNotSame(older, after, "the older check stays spent")
        val failed = b.press(after)
        assertEquals(PlainResult.FAILED, failed.answer, "the press over the check handed now")
        assertTried(failed, read, "the press over the check handed now")
        assertSame(after, b.e.app.signOutCheck(), "the same check after it")
        b.assertNothingDeleted("after both presses")
    }

    /** C: two presses over the same check, the file still bad, nothing else changed: FAILED both times, the same check. */
    @Test fun twoPressesOverTheSameCheckFailAndKeepTheVeryCheck() = runBlocking<Unit> {
        val b = signedInIntoTheDeadEnd()
        val c = b.check("before")
        repeat(2) { n ->
            val what = "press ${n + 1}"
            val read = b.opensOfARead()
            val p = b.press(c)
            assertEquals(PlainResult.FAILED, p.answer, what)
            assertTried(p, read, what)
            assertSame(c, b.e.app.signOutCheck(), "$what: the very check after it")
            assertNull(b.e.app.content, "$what: no vault")
        }
        b.assertNothingDeleted("after both presses")
    }

    /** D: a check of another account, or none handed any more: STALE, and no try (the file has mended, so a try would open it). */
    @Test fun aPressOverAnotherAccountsCheckOrWithNoCheckTriesNothing() = runBlocking<Unit> {
        val b = signedInIntoTheDeadEnd()
        val own = b.check("this app")
        val other = signedInIntoTheDeadEnd().check("another app")
        assertNotEquals(own.userId, other.userId, "another account")
        b.e.files.openFails = false
        val p = b.press(other)
        assertEquals(PlainResult.STALE, p.answer, "another account's check")
        assertEquals(0, p.published, "nothing published")
        assertNull(b.e.app.vault, "no opening was tried")
        b.assertNothingDeleted("another account's check")

        val gone = signedInIntoTheDeadEnd()
        val last = gone.check("before the sign-out")
        assertEquals(PlainResult.DONE, gone.e.app.signOutConfirmed(last), "signed out")
        assertNull(gone.e.app.signOutCheck(), "no check any more")
        gone.e.files.openFails = false
        val none = gone.press(last)
        assertEquals(PlainResult.STALE, none.answer, "no check")
        assertEquals(0, none.opens, "no opening was tried")
        assertNull(gone.e.app.vault, "no vault")
    }

    /** E: the copy opened by another road meanwhile (a lock, then the unlock): STALE, and no try. */
    @Test fun aPressAfterTheCopyOpenedByAnotherRoadTriesNothing() = runBlocking<Unit> {
        val b = signedInIntoTheDeadEnd()
        val c = b.check("before")
        b.e.files.openFails = false
        b.e.app.lock()
        b.e.unlock()
        val v = assertNotNull(b.e.app.vault, "the unlock opened the copy")
        assertFalse(assertNotNull(b.e.app.signOutCheck()).unopenableCopy, "the check no longer says it")
        val p = b.press(c)
        assertEquals(PlainResult.STALE, p.answer)
        assertEquals(0, p.opens, "no opening was tried")
        assertEquals(0, p.published, "nothing published")
        assertSame(v, b.e.app.vault, "the vault as it was")
        b.assertNothingDeleted("after the press")
    }

    /** F: locked, no keys held: no try; FAILED over the very check, STALE over the check from before the lock. */
    @Test fun lockedAPressTriesNothingAndIsFailedOnlyOverTheVeryCheck() = runBlocking<Unit> {
        val b = signedInIntoTheDeadEnd()
        val before = b.check("before the lock")
        assertFalse(before.unlockTriesAgain, "the keys are held")
        b.e.app.lock()
        b.e.files.openFails = false
        val locked = b.check("locked")
        assertTrue(locked.unlockTriesAgain, "locked: the unlock is the try")
        assertNotSame(before, locked)
        val stale = b.press(before)
        assertEquals(PlainResult.STALE, stale.answer, "the check from before the lock")
        assertEquals(0, stale.published, "nothing published")
        assertNull(b.e.app.vault, "no opening was tried")
        val failed = b.press(locked)
        assertEquals(PlainResult.FAILED, failed.answer, "the very check")
        assertEquals(0, failed.published, "nothing published")
        assertNull(b.e.app.vault, "no opening was tried")
        assertEquals(AppPhase.LOCKED, b.e.app.snapshot.phase, "still locked")
        assertNull(b.e.app.keeper.established, "no keys are held")
        assertSame(locked, b.e.app.signOutCheck(), "the very check after it")
        b.assertNothingDeleted("after both presses")
    }
}
