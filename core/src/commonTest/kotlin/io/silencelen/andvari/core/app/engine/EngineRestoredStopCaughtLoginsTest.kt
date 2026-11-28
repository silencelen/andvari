package io.silencelen.andvari.core.app.engine

import io.silencelen.andvari.core.app.AppPhase
import io.silencelen.andvari.core.app.CopyKey
import io.silencelen.andvari.core.app.PlainResult
import io.silencelen.andvari.core.app.SaveQueued
import io.silencelen.andvari.core.app.SignInAnswer
import io.silencelen.andvari.core.app.content.ContentCapture
import io.silencelen.andvari.core.app.engine.RestoredStopRig.Env
import io.silencelen.andvari.core.app.engine.RestoredStopRig.copyAtRest
import io.silencelen.andvari.core.app.engine.RestoredStopRig.signInAgain
import io.silencelen.andvari.core.app.engine.RestoredStopRig.stoppedByMark
import io.silencelen.andvari.core.crypto.createCryptoProvider
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * A login the phone caught ("Save to andvari?") beside a stopped copy waits in the save queue, outside the copy and its
 * backup file. The sign-out that ends the stop does not take it: it waits, sealed to the account, for the next sign-in
 * of that account, which offers it. Nothing new is caught meanwhile (the queue's key goes).
 */
class EngineRestoredStopCaughtLoginsTest {
    private val crypto = createCryptoProvider()
    private val site = assertNotNull(ContentCapture.appSite("com.example.shop"))

    /** What the phone's autofill service does on "Save to andvari?": the login sealed into the queue. */
    private fun Env.capture(password: String): SaveQueued = ContentCapture.queue(queue, crypto, site, "caught@example.com", password, instance.now)

    @Test fun aLoginCaughtBesideAStoppedCopyIsKeptThroughTheAnsweredSignOut() = runBlocking<Unit> {
        // The twin: the same sign-out of a copy that is not stopped empties the queue, as it always did.
        val twin = RestoredStopRig.env(crypto)
        twin.copyAtRest()
        twin.app.lock()
        assertEquals(SaveQueued.QUEUED, twin.capture("caught-pass-0"))
        assertEquals(1, twin.queue.entries().size)
        assertEquals(PlainResult.DONE, twin.app.signOutConfirmed(assertNotNull(twin.app.signOutCheck())))
        assertEquals(0, twin.queue.entries().size, "a sign-out that ends no stop takes the queue")

        val e = RestoredStopRig.env(crypto)
        e.stoppedByMark()
        e.app.lock()
        assertEquals(SaveQueued.QUEUED, e.capture("caught-pass-1"))
        assertEquals(1, e.queue.entries().size)
        val check = assertNotNull(e.app.signOutCheck())
        assertEquals(CopyKey.RESTORED_KEEP_SAVES, check.restoredLine?.key)
        assertEquals(PlainResult.DONE, e.app.signOutConfirmed(check))
        assertEquals(AppPhase.ENTRY, e.app.snapshot.phase)
        assertEquals(1, e.queue.entries().size, "the caught login waits through the sign-out")
        assertNull(e.queue.publication(), "nothing new is caught while signed out")
        assertEquals(SaveQueued.NO_ACCOUNT, e.capture("caught-pass-2"))

        assertEquals(SignInAnswer.DONE, e.signInAgain())
        val c = assertNotNull(e.app.content)
        c.syncQuietly()
        assertTrue(c.state.pendingSaves.isNotEmpty() || c.state.items.any { it.name != "Bank" }, "the next sign-in offers it")
    }
}
