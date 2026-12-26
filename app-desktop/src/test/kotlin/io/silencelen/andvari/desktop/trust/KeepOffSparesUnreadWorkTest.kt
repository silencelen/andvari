package io.silencelen.andvari.desktop.trust

import kotlinx.coroutines.runBlocking
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * "Don't keep me signed in" asks about no work: it drops the kept session at once, the switch goes off, and every record
 * of unsent work at rest stays where it lies until its account's next opening reads it:
 * - in the signed-out journey, a kept save, the copy's queue and loss lines the content said;
 * - unlocked with no vault composed (the kept policy cannot be read);
 * - a stopped copy in the journey stays with its stop, and its next opening sends nothing from its queue.
 */
class KeepOffSparesUnreadWorkTest {
    @Test
    fun inTheJourneyDontKeepMeSignedInDropsTheSessionAndSparesEveryWorkFile() = runBlocking<Unit> {
        with(SparesRig) {
            val r = fresh("entry")
            r.copyAtRest()
            r.queueAChange()
            r.keepASave()
            r.sayALossLine()
            r.serverEndsThenSignInAgain()
            val lines = assertNotNull(r.linesFile(), "bed: the loss lines are at rest")
            assertTrue(r.sessionFile().exists(), "bed: the kept session is on disk")
            assertNotNull(r.keptSaves(), "bed: the kept save is at rest")
            val before = r.work()
            r.dontKeepMeSignedIn()
            assertFalse(r.m.keepSignIn.value, "the switch is off")
            assertNull(r.m.keepOffAsked.value, "nothing is asked")
            assertFalse(r.sessionFile().exists(), "the kept session is gone at once")
            assertEquals(emptySet(), before - r.work(), "no work file is removed")
            assertTrue(lines.exists(), "the loss lines stay at rest")
            assertTrue(File(r.home.cacheDir, r.copyName()).exists(), "the copy with its queue stays at rest")
        }
    }

    @Test
    fun inTheJourneyAfterDontKeepMeSignedInTheSameAccountsSignInCarriesTheWork() = runBlocking<Unit> {
        with(SparesRig) {
            val r = fresh("carry")
            r.copyAtRest()
            val sent = r.queueAChange()
            r.keepASave()
            r.serverEndsThenSignInAgain()
            r.dontKeepMeSignedIn()
            assertFalse(r.m.keepSignIn.value, "bed: the switch is off")
            r.server.pushDown = false
            r.signIn()
            val c = assertNotNull(r.api.content, "the vault is composed")
            assertEquals(1, c.keptSavesWaiting(), "the kept save goes on")
            c.syncQuietly()
            assertTrue(r.server.items.size > sent, "the queued change is sent: ${r.server.items.size} items, $sent before")
        }
    }

    @Test
    fun unlockedWithNoVaultComposedDontKeepMeSignedInSparesEveryWorkFile() = runBlocking<Unit> {
        with(SparesRig) {
            val r = fresh("novault")
            r.copyAtRest()
            r.queueAChange()
            r.keepASave()
            r.sayALossLine()
            r.lock()
            r.state.set(POLICY_KEY + r.instance.origin, "not a policy")
            r.server.policyDown = true
            r.unlock()
            assertNull(r.api.content, "bed: the kept policy cannot be read, so no vault is composed")
            val lines = assertNotNull(r.linesFile(), "bed: the loss lines are at rest")
            val before = r.work()
            r.dontKeepMeSignedIn()
            assertFalse(r.m.keepSignIn.value, "the switch is off")
            assertNull(r.m.keepOffAsked.value, "nothing is asked")
            assertFalse(r.sessionFile().exists(), "the kept session is gone at once")
            assertEquals(emptySet(), before - r.work(), "no work file is removed")
            assertTrue(lines.exists(), "the loss lines stay at rest")
            assertNotNull(r.keptSaves(), "the kept save stays at rest")
        }
    }

    @Test
    fun aStoppedCopyInTheJourneyIsSparedWithItsStopAndItsNextOpeningSendsNothingFromItsQueue() = runBlocking<Unit> {
        with(SparesRig) {
            val r = fresh("stopped")
            r.copyAtRest()
            val sent = r.queueAChange()
            val (name, user) = assertNotNull(r.files.last)
            r.serverEndsThenSignInAgain()
            r.markStopped(name, user)
            assertTrue(r.home.stoppedCopyAtRest(), "bed: the copy at rest is stopped")
            val before = r.work()
            r.dontKeepMeSignedIn()
            assertFalse(r.m.keepSignIn.value, "the switch is off")
            assertFalse(r.sessionFile().exists(), "the kept session is gone at once")
            assertEquals(emptySet(), before - r.work(), "no work file is removed")
            assertTrue(r.home.stoppedCopyAtRest(), "the copy stays with its stop")
            r.server.pushDown = false
            r.signIn()
            r.api.content?.syncQuietly()
            assertEquals(sent, r.server.items.size, "the stopped copy's next opening sends nothing from its queue")
        }
    }
}
