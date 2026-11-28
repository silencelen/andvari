package io.silencelen.andvari.core.app.engine

import io.silencelen.andvari.core.app.AppPhase
import io.silencelen.andvari.core.app.PlainResult
import io.silencelen.andvari.core.app.engine.RestoredStopRig.copyAtRest
import io.silencelen.andvari.core.app.engine.RestoredStopRig.stoppedByMark
import io.silencelen.andvari.core.app.fake.FakeDesktopAppApi
import io.silencelen.andvari.core.app.fake.FakeScene
import io.silencelen.andvari.core.app.fake.FakeScenes
import io.silencelen.andvari.core.crypto.createCryptoProvider
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertSame

/**
 * The question before "Keep me signed in" goes off, on the fake computer and on the engine's: the same answer, open and
 * locked, for a copy stopped at a jump of the server's counter and for one that is not; and the answer to it, given while
 * locked, ends the stop on both.
 */
class EngineAndFakeKeepOffTest {
    private val crypto = createCryptoProvider()

    private fun RestoredStopRig.Env.desktop() = app as EngineDesktopAppApi

    private fun fake(stopped: Boolean): FakeDesktopAppApi = FakeScenes.desktopAt(FakeScene.OPENED_OTHER_INSTANCE).also {
        if (stopped) it.script.jumpStopsTheCopy()
    }

    @Test fun aStoppedCopyIsAskedOpenAndLockedOnBoth() = runBlocking<Unit> {
        val e = RestoredStopRig.env(crypto, desktop = true)
        e.stoppedByMark()
        val f = fake(stopped = true)
        assertNotNull(e.desktop().keepOffCheck(), "engine, open: asked")
        assertNotNull(f.keepOffCheck(), "fake, open: asked")
        e.app.lock()
        f.lock()
        assertEquals(AppPhase.LOCKED, f.snapshot.phase)
        assertNotNull(e.desktop().keepOffCheck(), "engine, locked: asked")
        val ask = assertNotNull(f.keepOffCheck(), "fake, locked: asked")
        assertSame(ask, f.keepOffCheck(), "fake: the same question while it holds")
    }

    @Test fun aCopyNotStoppedIsAskedNothingOpenOrLockedOnBoth() = runBlocking<Unit> {
        val e = RestoredStopRig.env(crypto, desktop = true)
        e.copyAtRest()
        val f = fake(stopped = false)
        assertNull(e.desktop().keepOffCheck(), "engine, open")
        assertNull(f.keepOffCheck(), "fake, open")
        e.app.lock()
        f.lock()
        assertNull(e.desktop().keepOffCheck(), "engine, locked")
        assertNull(f.keepOffCheck(), "fake, locked")
    }

    @Test fun theAnswerGivenWhileLockedEndsTheStopOnBoth() = runBlocking<Unit> {
        val e = RestoredStopRig.env(crypto, desktop = true)
        e.stoppedByMark()
        val f = fake(stopped = true)
        e.app.lock()
        f.lock()
        assertEquals(PlainResult.DONE, e.desktop().keepOffConfirmed(assertNotNull(e.desktop().keepOffCheck())), "engine")
        assertEquals(PlainResult.DONE, f.keepOffConfirmed(assertNotNull(f.keepOffCheck())), "fake")
        assertNull(e.desktop().keepOffCheck(), "engine: nothing to ask")
        assertNull(f.keepOffCheck(), "fake: nothing to ask")
        assertFalse(assertNotNull(e.app.signOutCheck()).restoredStop, "engine: the stop is over")
        assertFalse(assertNotNull(f.signOutCheck()).restoredStop, "fake: the stop is over")
        f.script.unlock()
        assertEquals(emptyList(), assertNotNull(f.snapshot.account).restoredStop, "fake: unlocked, not stopped")
    }
}
