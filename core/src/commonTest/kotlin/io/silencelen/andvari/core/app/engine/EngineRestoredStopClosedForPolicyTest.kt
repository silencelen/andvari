package io.silencelen.andvari.core.app.engine

import io.silencelen.andvari.core.app.AppPhase
import io.silencelen.andvari.core.app.CopyKey
import io.silencelen.andvari.core.app.engine.RestoredStopRig.cache
import io.silencelen.andvari.core.app.engine.RestoredStopRig.copyAtRest
import io.silencelen.andvari.core.app.engine.RestoredStopRig.mark
import io.silencelen.andvari.core.app.engine.RestoredStopRig.signUp
import io.silencelen.andvari.core.app.engine.RestoredStopRig.stoppedByMark
import io.silencelen.andvari.core.app.engine.RestoredStopRig.unlock
import io.silencelen.andvari.core.client.net.NoAnswerKind
import io.silencelen.andvari.core.client.net.WireResult
import io.silencelen.andvari.core.client.session.KeptPolicies
import io.silencelen.andvari.core.crypto.createCryptoProvider
import io.silencelen.andvari.core.model.wire.WireRoute
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * A stopped copy at rest that an unlock keeps closed because the kept policy record of its server cannot be read: no
 * vault opens to say that the copy is stopped, and its sign-out still asks about the backup file first. Under such a
 * record the copy's own mark decides: a copy that is not stopped, or none at rest, is asked nothing about a backup file.
 */
class EngineRestoredStopClosedForPolicyTest {
    private val crypto = createCryptoProvider()

    /** The kept policy record of the server cannot be read, and the server does not answer for its policy. */
    private fun RestoredStopRig.Env.policyCannotBeRead() {
        val origin = instance.origin
        state.set(KeptPolicies.KEY_PREFIX + origin, "not a policy")
        assertTrue(app.policies.unreadable(origin), "the kept policy cannot be read")
        server.override[WireRoute.CLIENT_POLICY] = WireResult.NoAnswer(NoAnswerKind.TRANSPORT)
    }

    /** Locked over a stopped copy, then unlocked into a copy kept closed for its policy: the stop kept at the lock stays. */
    @Test fun aStoppedCopyKeptClosedForAnUnreadablePolicyStillAsksAboutTheBackup() = runBlocking<Unit> {
        val e = RestoredStopRig.env(crypto)
        e.stoppedByMark()
        e.app.lock()
        assertTrue(assertNotNull(e.app.signOutCheck()).restoredStop, "locked: the check asks")
        e.policyCannotBeRead()
        e.unlock()
        assertEquals(AppPhase.UNLOCKED, e.app.snapshot.phase)
        assertNull(e.app.vault, "kept closed for the policy: no vault")
        assertNotNull(e.mark(), "the stopped copy is there")
        val check = assertNotNull(e.app.signOutCheck())
        assertTrue(check.restoredStop, "the sign-out of the stopped copy asks about the backup file")
        assertEquals(CopyKey.RESTORED_KEEP_SAVES, check.restoredLine?.key)
    }

    /** The same after a restart into the lock screen: nothing is kept in memory, and the unlocked check asks all the same. */
    @Test fun afterARestartTheUnlockKeptClosedForAnUnreadablePolicyAsksToo() = runBlocking<Unit> {
        val first = RestoredStopRig.env(crypto)
        first.stoppedByMark()
        first.app.lock()
        first.policyCannotBeRead()
        val e = RestoredStopRig.env(crypto, from = first)
        assertEquals(AppPhase.LOCKED, e.app.snapshot.phase)
        e.unlock()
        assertEquals(AppPhase.UNLOCKED, e.app.snapshot.phase)
        assertNull(e.app.vault, "kept closed for the policy: no vault")
        assertNotNull(e.mark(), "the stopped copy is there")
        val check = assertNotNull(e.app.signOutCheck())
        assertTrue(check.restoredStop, "after a restart: the sign-out asks about the backup file")
        assertEquals(CopyKey.RESTORED_KEEP_SAVES, check.restoredLine?.key)
    }

    /**
     * After a restart into the lock screen, a copy at rest that is not stopped under a kept policy record that cannot be
     * read: the copy's own mark decides, so nothing asks about a backup file and no line of a restore is handed out.
     */
    @Test fun afterARestartACopyNotStoppedUnderAnUnreadableRecordIsAskedNoBackupQuestion() = runBlocking<Unit> {
        val first = RestoredStopRig.env(crypto)
        first.copyAtRest()
        first.app.lock()
        first.policyCannotBeRead()
        val e = RestoredStopRig.env(crypto, from = first)
        assertEquals(AppPhase.LOCKED, e.app.snapshot.phase)
        assertTrue(e.app.policies.unreadable(e.instance.origin), "the kept policy cannot be read")
        assertNotNull(e.cache(), "the copy is at rest")
        assertNull(e.mark(), "and it is not stopped")
        val check = assertNotNull(e.app.signOutCheck())
        assertFalse(check.restoredStop, "no backup question")
        assertNull(check.restoredLine, "no line of a restore")
        e.unlock()
        assertNull(e.app.vault, "kept closed for the policy")
        val open = assertNotNull(e.app.signOutCheck())
        assertFalse(open.restoredStop, "unlocked, kept closed: no backup question")
        assertNull(open.restoredLine)
    }

    /**
     * The same where no copy is at rest at all (a computer with "Keep me signed in" off, its vault only ever in memory):
     * nothing asks about a backup file and no line of a restore is handed out.
     */
    @Test fun afterARestartNoCopyAtRestUnderAnUnreadableRecordIsAskedNoBackupQuestion() = runBlocking<Unit> {
        val first = RestoredStopRig.env(crypto, desktop = true)
        first.consent.on = false
        first.signUp()
        first.app.lock()
        first.unlock()
        assertFalse(assertNotNull(first.app.vault).keptAtRest, "the vault is in memory")
        first.app.lock()
        first.policyCannotBeRead()
        val e = RestoredStopRig.env(crypto, from = first, desktop = true)
        assertEquals(AppPhase.LOCKED, e.app.snapshot.phase)
        assertTrue(e.app.policies.unreadable(e.instance.origin), "the kept policy cannot be read")
        assertNull(e.cache(), "no copy at rest")
        val check = assertNotNull(e.app.signOutCheck())
        assertNull(check.unsentChanges, "the account is held: cannot tell")
        assertFalse(check.restoredStop, "no backup question")
        assertNull(check.restoredLine, "no line of a restore")
    }

    /**
     * Under a kept policy record that cannot be read, after a restart, a read of the copy at rest that fails counts as a
     * stop (the safer reading for the question) and is not kept: the next asking reads again, and the copy's mark decides.
     */
    @Test fun underAnUnreadableRecordAFailedReadAsksAndTheNextReadDecides() = runBlocking<Unit> {
        val first = RestoredStopRig.env(crypto)
        first.copyAtRest()
        first.app.lock()
        first.policyCannotBeRead()
        val e = RestoredStopRig.env(crypto, from = first)
        assertEquals(AppPhase.LOCKED, e.app.snapshot.phase)
        assertNull(e.mark(), "the copy at rest is not stopped")
        e.files.failOpen = true
        val failed = assertNotNull(e.app.signOutCheck())
        assertTrue(failed.restoredStop, "a failed read counts as a stop")
        e.files.failOpen = false
        val read = assertNotNull(e.app.signOutCheck())
        assertFalse(read.restoredStop, "read now: not stopped")
        assertNull(read.restoredLine)
    }
}
