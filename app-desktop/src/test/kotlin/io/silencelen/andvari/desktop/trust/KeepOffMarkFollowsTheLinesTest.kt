package io.silencelen.andvari.desktop.trust

import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The mark follows the lines:
 * - lines spared at rest by a switch-off with no vault open (in the journey; with no vault composed) are counted while
 *   spared, and the next opening says each once;
 * - switched on, off and on with a line carried, a lock, or a quit and a new start, shows it once;
 * - the locked and the open yes name the lines ("messages"): their record goes, the mark drops them, and the next start
 *   says nothing of them.
 */
class KeepOffMarkFollowsTheLinesTest {
    @Test
    fun inTheJourneyTheSparedLinesAreCountedAndTheNextOpeningSaysEachOnce() = runBlocking<Unit> {
        with(KeepOffMatrix) {
            with(SparesRig) {
                val r = fresh("k2-entry")
                r.copyAtRest()
                val key = r.key()
                r.sayALossLine()
                r.serverEndsThenSignInAgain()
                r.dontKeepMeSignedIn()
                assertFalse(r.m.keepSignIn.value, "bed: the switch is off")
                r.assertLineCounted(key, "journey")
                r.signIn()
                r.assertSaidOnce("journey, the next opening")
                r.lock()
                r.unlock()
                r.assertSaidOnce("journey, after a lock")
            }
        }
    }

    @Test
    fun withNoVaultComposedTheSparedLinesAreCountedAndTheNextStartSaysEachOnce() = runBlocking<Unit> {
        with(KeepOffMatrix) {
            with(SparesRig) {
                val r = fresh("k2-novault")
                r.copyAtRest()
                val key = r.key()
                r.sayALossLine()
                r.lock()
                r.state.set(POLICY_KEY + r.instance.origin, "not a policy")
                r.server.policyDown = true
                r.unlock()
                assertNull(r.api.content, "bed: no vault is composed")
                r.dontKeepMeSignedIn()
                assertFalse(r.m.keepSignIn.value, "bed: the switch is off")
                r.assertLineCounted(key, "no vault")
                r.api.close()
                r.server.policyDown = false
                val s = start(r.dir, r.instance, r.server)
                if (s.api.snapshot.locked != null) s.unlock() else s.signIn()
                s.assertSaidOnce("no vault, a quit and a new start")
            }
        }
    }

    /** Signed up with the switch off, a line said and carried; then on, off (read back by the open vault) and on again. */
    private suspend fun onOffOnWithALineCarried(name: String): SparesRun = with(SparesRig) {
        val r = fresh(name)
        r.signUp()
        assertFalse(r.m.keepSignIn.value, "bed: the switch is off, the default")
        r.lock()
        r.unlock()
        r.sayALossLine()
        r.m.setKeepSignIn(true)
        r.m.answerNoKeyStore(true)
        assertTrue(r.m.keepSignIn.value, "bed: on")
        r.m.setKeepSignIn(false)?.join()
        r.m.onSnapshot(r.api.snapshot)
        assertNull(r.m.keepOffAsked.value, "bed: a readable line is read with no question")
        assertFalse(r.m.keepSignIn.value, "bed: off")
        r.m.setKeepSignIn(true)
        r.m.answerNoKeyStore(true)
        assertTrue(r.m.keepSignIn.value, "bed: on again")
        r
    }

    @Test
    fun onOffOnWithALineCarriedThenALockShowsItOnce() = runBlocking<Unit> {
        with(KeepOffMatrix) {
            with(SparesRig) {
                val r = onOffOnWithALineCarried("k2-onoffon-lock")
                r.lock()
                r.unlock()
                r.assertSaidOnce("on, off, on, then a lock")
            }
        }
    }

    @Test
    fun onOffOnWithALineCarriedThenAQuitAndANewStartShowItOnce() = runBlocking<Unit> {
        with(KeepOffMatrix) {
            with(SparesRig) {
                val r = onOffOnWithALineCarried("k2-onoffon-quit")
                r.lock()
                r.api.close()
                val s = start(r.dir, r.instance, r.server)
                if (s.api.snapshot.locked != null) s.unlock() else s.signIn()
                s.assertSaidOnce("on, off, on, then a quit and a new start")
            }
        }
    }

    @Test
    fun theLockedYesDeletesTheLinesItNamesAndTheNextStartSaysNothingOfThem() = runBlocking<Unit> {
        with(KeepOffMatrix) {
            with(SparesRig) {
                val c = setUp(MatrixPhase.LOCKED, MatrixState.READABLE)
                c.switchOff()
                c.yes()
                assertFalse(c.r.m.keepSignIn.value, "bed: yes turns the switch off")
                c.assertLinesAsked()
                c.r.api.close()
                val s = start(c.r.dir, c.r.instance, c.r.server)
                if (s.api.snapshot.locked != null) s.unlock() else s.signIn()
                assertEquals(emptyList(), s.carried(), "the next start says nothing of the deleted lines")
            }
        }
    }

    @Test
    fun theOpenYesDeletesTheUnreadableLinesAndTheNextStartSaysNothingOfThem() = runBlocking<Unit> {
        with(KeepOffMatrix) {
            with(SparesRig) {
                val c = setUp(MatrixPhase.OPEN, MatrixState.UNREADABLE)
                c.switchOff()
                c.yes()
                assertFalse(c.r.m.keepSignIn.value, "bed: yes turns the switch off")
                c.assertLinesAsked()
                c.r.lock()
                c.r.api.close()
                val s = start(c.r.dir, c.r.instance, c.r.server)
                if (s.api.snapshot.locked != null) s.unlock() else s.signIn()
                assertEquals(emptyList(), s.carried(), "the next start says nothing of the deleted lines")
            }
        }
    }
}
