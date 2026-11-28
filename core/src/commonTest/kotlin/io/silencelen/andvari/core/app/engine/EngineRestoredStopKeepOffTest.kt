package io.silencelen.andvari.core.app.engine

import io.silencelen.andvari.core.app.ActionResult
import io.silencelen.andvari.core.app.AppPhase
import io.silencelen.andvari.core.app.CopyKey
import io.silencelen.andvari.core.app.PlainResult
import io.silencelen.andvari.core.app.engine.RestoredStopRig.JUMP
import io.silencelen.andvari.core.app.engine.RestoredStopRig.cacheName
import io.silencelen.andvari.core.app.engine.RestoredStopRig.copyAtRest
import io.silencelen.andvari.core.app.engine.RestoredStopRig.login
import io.silencelen.andvari.core.app.engine.RestoredStopRig.mark
import io.silencelen.andvari.core.app.engine.RestoredStopRig.stoppedByMark
import io.silencelen.andvari.core.app.engine.RestoredStopRig.stoppedThroughCourse
import io.silencelen.andvari.core.app.engine.RestoredStopRig.unlock
import io.silencelen.andvari.core.app.engine.RestoredStopRig.writeMark
import io.silencelen.andvari.core.crypto.createCryptoProvider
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
 * On a computer, "Keep me signed in" turned off while the copy at rest is stopped at a jump of the server's counter: the
 * app interface hands out the question about the backup file first (decided on 23 November 2026), and the person's
 * answer to it ([EngineDesktopAppApi.keepOffConfirmed]) ends the stop before the switch-off itself
 * ([EngineAppApi.atRestConsentChanged], then the files deleted).
 */
class EngineRestoredStopKeepOffTest {
    private val crypto = createCryptoProvider()

    private fun RestoredStopRig.Env.desktop() = assertIs<EngineDesktopAppApi>(app)

    /** A computer's open copy at rest, stopped: the question, the same object twice. */
    @Test fun aStoppedComputerAsksAboutTheBackupFileBeforeKeepMeSignedInGoesOff() = runBlocking<Unit> {
        val e = RestoredStopRig.env(crypto, desktop = true)
        e.stoppedByMark()
        val ask = assertNotNull(e.desktop().keepOffCheck())
        assertEquals(CopyKey.RESTORED_KEEP_OFF_OPEN, ask.line.key)
        assertSame(ask, e.desktop().keepOffCheck(), "the same question while it holds")
    }

    /**
     * The switch-off: the vault goes on in memory and is not halted; the copy's file and its mark are gone; a sync asks
     * the server from 0 and takes its items although the server answers far above 0; nothing is asked any more.
     */
    @Test fun theSwitchOffEndsTheStop() = runBlocking<Unit> {
        val e = RestoredStopRig.env(crypto, desktop = true)
        e.stoppedThroughCourse()
        val ask = assertNotNull(e.desktop().keepOffCheck())
        val name = e.cacheName()
        assertNotNull(e.mark(), "before: the file with its mark")
        assertTrue(e.server.rev > JUMP, "the server answers far above 0")
        val since = e.server.pulledSince.size
        // The person's answer to the question comes first: only it lets the stopped copy go.
        assertEquals(PlainResult.DONE, e.desktop().keepOffConfirmed(ask))
        e.consent.on = false
        e.desktop().atRestConsentChanged()
        val v = assertNotNull(e.app.vault)
        assertEquals(AppPhase.UNLOCKED, e.app.snapshot.phase)
        assertFalse(v.keptAtRest, "the vault goes on in memory")
        assertFalse(v.items.halted, "and is not halted")
        assertFalse(v.items.stoppedAtJump)
        assertTrue(name in e.files.deleted, "the copy's file is deleted")
        assertNull(e.files.caches[name], "with its mark")

        // The composition in memory syncs as it starts: from 0.
        assertEquals(0L, e.server.pulledSince.drop(since).first(), "pulled from 0")
        assertEquals(ActionResult.Ok, assertNotNull(e.app.content).syncQuietly())
        assertFalse(assertNotNull(e.app.vault).items.stoppedAtJump, "no stop at 0")
        assertEquals(listOf("Bank"), assertNotNull(e.app.content).state.items.map { it.name }, "the server's items")
        assertNull(e.desktop().keepOffCheck(), "nothing to ask")
        assertNull(assertNotNull(e.app.signOutCheck()).restoredLine, "the sign-out asks no backup question")
        assertEquals(emptyList(), assertNotNull(e.app.snapshot.account).restoredStop)
    }

    /** A computer's copy at rest that is not stopped: nothing is asked. */
    @Test fun aCopyThatIsNotStoppedIsAskedNothing() = runBlocking<Unit> {
        val e = RestoredStopRig.env(crypto, desktop = true)
        e.copyAtRest()
        assertTrue(assertNotNull(e.app.vault).keptAtRest, "the copy is at rest")
        assertNull(e.desktop().keepOffCheck())
    }

    /**
     * A stopped copy with one change waiting: at the switch-off the change goes with the copy, as at a sign-out (decided on
     * 26 November 2026). The vault in memory starts from the server's items at 0, and the restored server receives none
     * of the change, inside the switch-off or at a later sync.
     */
    @Test fun aStoppedCopyWithOneChangeWaitingLosesItWithTheCopyAndTheServerNeverReceivesIt() = runBlocking<Unit> {
        val e = RestoredStopRig.env(crypto, desktop = true)
        e.copyAtRest()
        e.server.down = true
        assertEquals(ActionResult.Ok, assertNotNull(e.app.content).saveLogin(null, login("Shop"), null))
        e.app.lock()
        e.writeMark()
        e.server.down = false
        e.unlock()
        assertTrue(assertNotNull(e.app.vault).items.stoppedAtJump)
        val ask = assertNotNull(e.desktop().keepOffCheck())
        assertEquals(1, assertNotNull(e.app.vault).queued().pending.size, "one change waits in the stopped copy")
        assertEquals(1, e.server.items.size, "only Bank is on the server before")
        val since = e.server.pulledSince.size
        // The person's answer to the question comes first: only it lets the stopped copy go.
        assertEquals(PlainResult.DONE, e.desktop().keepOffConfirmed(ask))
        e.consent.on = false
        e.desktop().atRestConsentChanged()
        assertFalse(assertNotNull(e.app.vault).keptAtRest)
        assertEquals(1, e.server.items.size, "the change did not reach the server inside the switch-off")
        assertEquals(0, assertNotNull(e.app.vault).queued().pending.size, "nothing waits in memory")
        assertEquals(0L, e.server.pulledSince.drop(since).first(), "the vault in memory pulled from 0")
        assertEquals(ActionResult.Ok, assertNotNull(e.app.content).syncQuietly())
        assertEquals(1, e.server.items.size, "nor at a later sync")
        assertEquals(listOf("Bank"), assertNotNull(e.app.content).state.items.map { it.name }, "the server's items")
    }
}
