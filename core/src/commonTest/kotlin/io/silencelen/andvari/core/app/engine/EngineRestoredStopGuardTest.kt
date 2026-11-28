package io.silencelen.andvari.core.app.engine

import io.silencelen.andvari.core.app.AppPhase
import io.silencelen.andvari.core.app.CopyKey
import io.silencelen.andvari.core.app.PlainResult
import io.silencelen.andvari.core.app.SignOutCheck
import io.silencelen.andvari.core.app.engine.RestoredStopRig.account
import io.silencelen.andvari.core.app.engine.RestoredStopRig.cacheName
import io.silencelen.andvari.core.app.engine.RestoredStopRig.copyAtRest
import io.silencelen.andvari.core.app.engine.RestoredStopRig.mark
import io.silencelen.andvari.core.app.engine.RestoredStopRig.stoppedByMark
import io.silencelen.andvari.core.app.engine.RestoredStopRig.unlock
import io.silencelen.andvari.core.app.engine.RestoredStopRig.writeMark
import io.silencelen.andvari.core.client.net.NoAnswerKind
import io.silencelen.andvari.core.client.net.WireResult
import io.silencelen.andvari.core.client.session.KeptPolicies
import io.silencelen.andvari.core.client.session.PolicyWipeMarks
import io.silencelen.andvari.core.crypto.KdfParams
import io.silencelen.andvari.core.crypto.createCryptoProvider
import io.silencelen.andvari.core.model.wire.ClientPolicy
import io.silencelen.andvari.core.model.wire.SignupMode
import io.silencelen.andvari.core.model.wire.SignupPolicy
import io.silencelen.andvari.core.model.wire.WireRoute
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * A copy stopped at a jump of the server's change counter is deleted only by its person's own end (decided on 24
 * November 2026): the sign-out after its question about the backup file was answered, "Keep me signed in" turned off
 * after its question was answered, and the forgetting of the server. Every other road leaves the copy at rest with its
 * mark, and nothing says that a copy was removed. Each case shows first that the same call deletes a copy that is not
 * stopped.
 */
class EngineRestoredStopGuardTest {
    private val crypto = createCryptoProvider()

    /** The kept policy record of the server becomes unreadable, and the server answers no policy read. */
    private fun RestoredStopRig.Env.damagePolicy() {
        state.set(KeptPolicies.KEY_PREFIX + server.origin, "{damaged")
        server.override[WireRoute.CLIENT_POLICY] = WireResult.NoAnswer(NoAnswerKind.TRANSPORT)
    }

    private fun SignOutCheck.asksAboutTheBackup(what: String) {
        assertTrue(restoredStop, "$what: the stop")
        assertEquals(CopyKey.RESTORED_KEEP_SAVES, restoredLine?.key, "$what: the backup question")
    }

    private fun RestoredStopRig.Env.desktop() = assertIs<EngineDesktopAppApi>(app)

    /**
     * Unlocked over a kept policy record that cannot be read (the copy kept closed): a sign-out without the backup question
     * answered deletes nothing of a stopped copy; the check asks, and its confirmation deletes the copy.
     */
    @Test fun anUnreadablePolicyTheSignOutWithoutTheQuestionLeavesTheStoppedCopy() = runBlocking<Unit> {
        val twin = RestoredStopRig.env(crypto)
        twin.copyAtRest()
        twin.app.lock()
        twin.damagePolicy()
        twin.unlock()
        assertNull(twin.app.content, "the copy is kept closed")
        val twinName = twin.cacheName()
        assertEquals(PlainResult.DONE, twin.app.signOutConfirmed(assertNotNull(twin.app.signOutCheck())))
        assertNull(twin.files.caches[twinName], "the same confirmation deletes a copy that is not stopped")

        val e = RestoredStopRig.env(crypto)
        e.stoppedByMark()
        e.app.lock()
        e.damagePolicy()
        e.unlock()
        assertEquals(AppPhase.UNLOCKED, e.app.snapshot.phase)
        assertNull(e.app.content, "the copy is kept closed")
        val name = e.cacheName()
        assertEquals(PlainResult.UNSENT_NOT_CONFIRMED, e.app.signOut(), "no sign-out without the question answered")
        assertNotNull(e.mark(), "the stopped copy and its mark are still there")
        assertEquals(AppPhase.UNLOCKED, e.app.snapshot.phase, "nothing ended")
        assertNull(e.app.snapshot.policyWipe, "nothing says that a copy was removed")
        val asked = assertNotNull(e.app.signOutCheck())
        asked.asksAboutTheBackup("the next check")
        assertEquals(PlainResult.DONE, e.app.signOutConfirmed(asked))
        assertNull(e.files.caches[name], "the answered sign-out deletes it")
    }

    /** The same after a restart into the lock screen, its kept policy record unreadable. */
    @Test fun anUnreadablePolicyAfterARestartTheSignOutWithoutTheQuestionLeavesTheStoppedCopy() = runBlocking<Unit> {
        val twinFirst = RestoredStopRig.env(crypto)
        twinFirst.copyAtRest()
        twinFirst.app.lock()
        twinFirst.damagePolicy()
        val twin = RestoredStopRig.env(crypto, from = twinFirst)
        assertEquals(AppPhase.LOCKED, twin.app.snapshot.phase)
        val twinName = twin.cacheName()
        assertEquals(PlainResult.DONE, twin.app.signOutConfirmed(assertNotNull(twin.app.signOutCheck())))
        assertNull(twin.files.caches[twinName], "the same confirmation deletes a copy that is not stopped")

        val first = RestoredStopRig.env(crypto)
        first.stoppedByMark()
        first.app.lock()
        first.damagePolicy()
        val e = RestoredStopRig.env(crypto, from = first)
        assertEquals(AppPhase.LOCKED, e.app.snapshot.phase)
        val name = e.cacheName()
        assertEquals(PlainResult.UNSENT_NOT_CONFIRMED, e.app.signOut(), "no sign-out without the question answered")
        assertNotNull(e.mark(), "the stopped copy and its mark are still there")
        assertEquals(AppPhase.LOCKED, e.app.snapshot.phase, "nothing ended")
        val asked = assertNotNull(e.app.signOutCheck())
        asked.asksAboutTheBackup("the next check")
        assertEquals(PlainResult.DONE, e.app.signOutConfirmed(asked))
        assertNull(e.files.caches[name])
    }

    /**
     * A computer whose consent to keep a copy at rest reads off at an unlock (its settings, say): a copy that is not
     * stopped goes and the composition is in memory, while a stopped copy at rest is opened as it is, stopped, and stays
     * with its mark; its sign-out then asks about the backup file, and the answered sign-out is its own end.
     */
    @Test fun aCompositionInMemoryLeavesTheStoppedCopyAtRest() = runBlocking<Unit> {
        val twin = RestoredStopRig.env(crypto, desktop = true)
        twin.copyAtRest()
        twin.app.lock()
        val twinName = twin.cacheName()
        twin.consent.on = false
        twin.unlock()
        assertTrue(twinName in twin.files.deleted, "the same composition deletes a copy that is not stopped")

        val e = RestoredStopRig.env(crypto, desktop = true)
        e.stoppedByMark()
        e.app.lock()
        val name = e.cacheName()
        e.consent.on = false
        e.files.deleted.clear()
        e.unlock()
        val v = assertNotNull(e.app.vault)
        assertTrue(v.keptAtRest && v.items.stoppedAtJump, "the stopped copy itself is opened, stopped, whatever the consent says")
        assertFalse(name in e.files.deleted, "nothing deleted")
        assertNotNull(e.mark(), "the stopped copy and its mark stay at rest")
        assertNull(e.app.snapshot.policyWipe, "nothing says that a copy was removed")
        val asked = assertNotNull(e.app.signOutCheck())
        asked.asksAboutTheBackup("the sign-out beside the copy at rest")
        assertEquals(PlainResult.UNSENT_NOT_CONFIRMED, e.app.signOut())
        assertNotNull(e.mark(), "still there")
        assertEquals(PlainResult.DONE, e.app.signOutConfirmed(asked))
        assertNull(e.files.caches[name], "the answered sign-out deletes it")
    }

    /**
     * What a lock kept of a copy said "not stopped", and the copy at rest carries the mark all the same: the sign-out
     * confirmed without the backup question deletes nothing and ends nothing; the next check asks.
     */
    @Test fun aSignOutWhoseCheckMissedTheStopLeavesTheCopyAndTheNextCheckAsks() = runBlocking<Unit> {
        val twin = RestoredStopRig.env(crypto)
        twin.copyAtRest()
        twin.app.lock()
        val twinName = twin.cacheName()
        assertEquals(PlainResult.DONE, twin.app.signOutConfirmed(assertNotNull(twin.app.signOutCheck())))
        assertNull(twin.files.caches[twinName], "the same confirmation deletes a copy that is not stopped")

        val e = RestoredStopRig.env(crypto)
        e.copyAtRest()
        e.app.lock()
        val name = e.cacheName()
        val missed = assertNotNull(e.app.signOutCheck())
        assertFalse(missed.restoredStop, "said from what the open copy said at the lock")
        e.writeMark()
        assertEquals(PlainResult.UNSENT_NOT_CONFIRMED, e.app.signOutConfirmed(missed))
        assertNotNull(e.mark(), "the stopped copy and its mark are still there")
        assertEquals(AppPhase.LOCKED, e.app.snapshot.phase, "nothing ended")
        val asked = assertNotNull(e.app.signOutCheck())
        asked.asksAboutTheBackup("the next check")
        assertEquals(PlainResult.DONE, e.app.signOutConfirmed(asked))
        assertNull(e.files.caches[name])
    }

    /**
     * The consent switched off while the vault is open over a stopped copy at rest, without the question answered: the
     * vault stays as it is, at rest and stopped, and the copy keeps its mark and its lines.
     */
    @Test fun theConsentSwitchedOffWithoutTheAnswerLeavesTheStoppedCopyOpen() = runBlocking<Unit> {
        val twin = RestoredStopRig.env(crypto, desktop = true)
        twin.copyAtRest()
        val twinName = twin.cacheName()
        twin.consent.on = false
        twin.desktop().atRestConsentChanged()
        assertTrue(twinName in twin.files.deleted, "the same switch-off deletes a copy that is not stopped")

        val e = RestoredStopRig.env(crypto, desktop = true)
        e.stoppedByMark()
        val name = e.cacheName()
        e.files.deleted.clear()
        e.consent.on = false
        e.desktop().atRestConsentChanged()
        assertFalse(name in e.files.deleted, "nothing deleted")
        assertNotNull(e.mark(), "the copy keeps its mark")
        val v = assertNotNull(e.app.vault)
        assertTrue(v.keptAtRest && v.items.stoppedAtJump, "the vault stays open over the stopped copy")
        assertEquals(3, assertNotNull(e.app.snapshot.account).restoredStop.size, "its lines stay")
    }

    /**
     * A start whose kept policy forbids a copy, over a copy the policy's run counted and did not remove: a copy that is
     * not stopped is removed there once the start's read of the server's rules has answered, and stays while the read
     * has no answer; a stopped one stays with its mark, and no notice says it went.
     */
    @Test fun aCountedWipeAtAStartLeavesTheStoppedCopy() = runBlocking<Unit> {
        suspend fun counted(stopped: Boolean, answer: Boolean = true): Pair<RestoredStopRig.Env, String> {
            val first = RestoredStopRig.env(crypto)
            first.copyAtRest()
            first.app.lock()
            if (stopped) first.writeMark()
            val (origin, userId) = first.account()
            val name = first.cacheName()
            first.app.close()
            KeptPolicies(first.state).record(origin, ClientPolicy(emptyMap(), KdfParams.DEFAULT, 300, 30, false, 3600, 30, 1, 1, first.instance.now,
                SignupPolicy(SignupMode.OPEN, false, true, 0), false), first.instance.now)
            PolicyWipeMarks(first.state).owe(origin, userId)
            PolicyWipeMarks(first.state).counted(origin, userId, PolicyWipeMarks.Count(0, 0, false))
            first.files.deleted.clear()
            // The server's rules, read at the start, still forbid the copy.
            first.server.offlineCache = false
            if (!answer) first.server.override[WireRoute.CLIENT_POLICY] = WireResult.NoAnswer(NoAnswerKind.TRANSPORT)
            first.server.seen.clear()
            val e = RestoredStopRig.env(crypto, from = first)
            withTimeout(10_000) { e.app.policyWipe.counting?.join() }
            return e to name
        }
        val (twin, twinName) = counted(stopped = false)
        assertTrue(WireRoute.CLIENT_POLICY in twin.server.seen, "the start read the rules")
        assertTrue(twinName in twin.files.deleted, "a counted copy that is not stopped is removed at the start once the read answered")

        val (unanswered, unansweredName) = counted(stopped = false, answer = false)
        assertFalse(unansweredName in unanswered.files.deleted, "with no answer to the read, the counted copy stays")

        val (e, name) = counted(stopped = true)
        assertFalse(name in e.files.deleted, "nothing deleted")
        assertNotNull(e.mark(), "the stopped copy and its mark stay")
        assertNull(e.app.snapshot.policyWipe, "no notice says that it went")
    }
}
