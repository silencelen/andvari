package io.silencelen.andvari.core.app.engine

import io.silencelen.andvari.core.app.AppPhase
import io.silencelen.andvari.core.app.CopyKey
import io.silencelen.andvari.core.app.PlainResult
import io.silencelen.andvari.core.app.SignOutCheck
import io.silencelen.andvari.core.app.engine.RestoredStopRig.cacheName
import io.silencelen.andvari.core.app.engine.RestoredStopRig.copyAtRest
import io.silencelen.andvari.core.app.engine.RestoredStopRig.mark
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
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

/**
 * The question about the backup file is handed out wherever the app interface can ask it: "Keep me signed in" turned
 * off on a locked computer whose copy at rest is stopped, and the sign-out of a copy kept closed because its kept policy
 * record cannot be read (it counts as stopped at rest, unless the copy said otherwise when its vault closed).
 */
class EngineRestoredStopQuestionTest {
    private val crypto = createCryptoProvider()

    private fun RestoredStopRig.Env.desktop() = assertIs<EngineDesktopAppApi>(app)

    private fun RestoredStopRig.Env.damagePolicy() {
        state.set(KeptPolicies.KEY_PREFIX + server.origin, "{damaged")
        server.override[WireRoute.CLIENT_POLICY] = WireResult.NoAnswer(NoAnswerKind.TRANSPORT)
    }

    private fun SignOutCheck.asksAboutTheBackup(what: String) {
        assertTrue(restoredStop, "$what: the stop")
        assertEquals(CopyKey.RESTORED_KEEP_SAVES, restoredLine?.key, "$what: the backup question")
    }

    /** Locked, a computer whose copy at rest is stopped: the question before "Keep me signed in" goes off, the same twice. */
    @Test fun lockedAStoppedComputerAsksBeforeKeepMeSignedInGoesOff() = runBlocking<Unit> {
        val twin = RestoredStopRig.env(crypto, desktop = true)
        twin.copyAtRest()
        twin.app.lock()
        assertNull(twin.desktop().keepOffCheck(), "a copy that is not stopped: nothing to ask")

        val e = RestoredStopRig.env(crypto, desktop = true)
        e.stoppedByMark()
        e.app.lock()
        assertEquals(AppPhase.LOCKED, e.app.snapshot.phase)
        val ask = assertNotNull(e.desktop().keepOffCheck(), "locked: the question")
        assertEquals(CopyKey.RESTORED_KEEP_OFF_LOCKED, ask.line.key)
        assertSame(ask, e.desktop().keepOffCheck(), "the same question while it holds")
    }

    /** Locked, the answer to that question deletes the stopped copy at rest; nothing is asked any more. */
    @Test fun lockedTheAnswerToTheKeepOffQuestionDeletesTheStoppedCopy() = runBlocking<Unit> {
        val e = RestoredStopRig.env(crypto, desktop = true)
        e.stoppedByMark()
        e.app.lock()
        val name = e.cacheName()
        val ask = assertNotNull(e.desktop().keepOffCheck())
        assertEquals(PlainResult.DONE, e.desktop().keepOffConfirmed(ask))
        assertTrue(name in e.files.deleted, "the copy's file is deleted")
        assertNull(e.desktop().keepOffCheck(), "nothing to ask")
        assertEquals(PlainResult.STALE, e.desktop().keepOffConfirmed(ask), "the answer is taken once")
    }

    /** After a restart into the lock screen: the copy at rest is read, and the question is asked. */
    @Test fun afterARestartTheLockedComputerAsksToo() = runBlocking<Unit> {
        val first = RestoredStopRig.env(crypto, desktop = true)
        first.stoppedByMark()
        first.app.lock()
        val e = RestoredStopRig.env(crypto, from = first, desktop = true)
        assertEquals(AppPhase.LOCKED, e.app.snapshot.phase)
        assertNotNull(e.mark())
        assertNotNull(e.desktop().keepOffCheck(), "after a restart: the question")
    }

    /** Unlocked over a kept policy record that cannot be read: the stopped copy's check asks at once. */
    @Test fun anUnreadablePolicyUnlockedTheCheckAsksAtOnce() = runBlocking<Unit> {
        val e = RestoredStopRig.env(crypto)
        e.stoppedByMark()
        e.app.lock()
        e.damagePolicy()
        e.unlock()
        assertNull(e.app.content, "the copy is kept closed")
        val name = e.cacheName()
        val check = assertNotNull(e.app.signOutCheck())
        check.asksAboutTheBackup("closed for its policy")
        assertEquals(PlainResult.UNSENT_NOT_CONFIRMED, e.app.signOut())
        assertNotNull(e.mark(), "nothing deleted")
        assertEquals(PlainResult.DONE, e.app.signOutConfirmed(check))
        assertNull(e.files.caches[name], "the answered sign-out deletes it")
    }

    /** After a restart into the lock screen, the kept policy record unreadable: the locked check asks at once. */
    @Test fun anUnreadablePolicyAfterARestartTheLockedCheckAsksAtOnce() = runBlocking<Unit> {
        val first = RestoredStopRig.env(crypto)
        first.stoppedByMark()
        first.app.lock()
        first.damagePolicy()
        val e = RestoredStopRig.env(crypto, from = first)
        assertEquals(AppPhase.LOCKED, e.app.snapshot.phase)
        val name = e.cacheName()
        val check = assertNotNull(e.app.signOutCheck())
        check.asksAboutTheBackup("after a restart, closed for its policy")
        assertSame(check, e.app.signOutCheck(), "the same check while it holds")
        assertEquals(PlainResult.UNSENT_NOT_CONFIRMED, e.app.signOut())
        assertNotNull(e.mark(), "nothing deleted")
        assertEquals(PlainResult.DONE, e.app.signOutConfirmed(check))
        assertNull(e.files.caches[name])
    }

    /**
     * A copy that said "not stopped" when its vault closed, then kept closed for an unreadable policy record: what it said
     * stands, and no backup question is asked of it.
     */
    @Test fun aCopyKnownNotStoppedKeptClosedForItsPolicyIsAskedNoBackupQuestion() = runBlocking<Unit> {
        val e = RestoredStopRig.env(crypto)
        e.copyAtRest()
        e.app.lock()
        e.damagePolicy()
        e.unlock()
        assertNull(e.app.content, "the copy is kept closed")
        val check = assertNotNull(e.app.signOutCheck())
        assertFalse(check.restoredStop, "what the open copy said at the lock")
        assertNull(check.restoredLine)
    }
}
