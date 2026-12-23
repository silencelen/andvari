package io.silencelen.andvari.core.app.engine

import io.silencelen.andvari.core.app.AppPhase
import io.silencelen.andvari.core.app.CopyKey
import io.silencelen.andvari.core.app.EntryScreen
import io.silencelen.andvari.core.app.InstanceSnapshot
import io.silencelen.andvari.core.app.PlainResult
import io.silencelen.andvari.core.app.engine.RestoredStopRig.Env
import io.silencelen.andvari.core.app.engine.RestoredStopRig.copyAtRest
import io.silencelen.andvari.core.crypto.createCryptoProvider
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Runnable
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlin.coroutines.CoroutineContext
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

/**
 * Forget this server while an item editor holds work not saved yet, with the server's end of the session landing on
 * either side of it (the event bell's revoke, which the keeper posts to the main thread): the first screen says the
 * editor's line ([CopyKey.FORGOT_SERVER_EDITOR_NOT_KEPT]) whichever lands first. A lock screen that already said the
 * editor's loss is not said over again.
 *
 * The bed: a copy kept at rest with "Bank" synced, the vault open, and a new item's editor holding typing not saved; the
 * engine's main thread is [Gate].
 */
class ForgetLineAcrossSessionEndTest {
    private val crypto = createCryptoProvider()
    private val line = CopyKey.FORGOT_SERVER_EDITOR_NOT_KEPT.english

    /** The engine's main thread: runs in place, or holds what is posted to it until [release]. */
    private class Gate : CoroutineDispatcher() {
        var held = false
        private val queue = ArrayList<Runnable>()
        val waiting: Int get() = queue.size
        override fun isDispatchNeeded(context: CoroutineContext): Boolean = held
        override fun dispatch(context: CoroutineContext, block: Runnable) {
            if (held) queue += block else block.run()
        }

        fun release() {
            held = false
            while (queue.isNotEmpty()) {
                val q = queue.toList()
                queue.clear()
                for (b in q) b.run()
            }
        }
    }

    private class Bed(val e: Env, val gate: Gate)

    private fun bounded(body: suspend () -> Unit) = runBlocking { withTimeout(60_000) { body() } }

    private suspend fun bed(): Bed {
        val gate = Gate()
        val e = RestoredStopRig.env(crypto, main = gate)
        e.copyAtRest()
        val c = assertNotNull(e.app.content, "the bed: the vault is open")
        c.openAttachmentDraft(null)
        c.editorUnsaved(true)
        assertNotNull(c.state.attachmentDraft, "the bed: an editor is open")
        return Bed(e, gate)
    }

    /** The server the person sees, as the screen they tap on holds it. */
    private fun Bed.onShow(): InstanceSnapshot = assertNotNull(e.app.snapshot.instance, "the bed: the server on show")

    /** The event bell says the session is over: the keeper ends it and posts the app's end to the main thread. */
    private fun Bed.serverEnds() {
        val s = assertNotNull(e.app.keeper.session, "the bed: signed in")
        e.app.bellRevoked(s.origin, s.userId)
    }

    /** The person forgets [tapped] (confirming it where the app asks first): the first screen follows. */
    private suspend fun Bed.forget(tapped: InstanceSnapshot) {
        val a = e.app
        val r = a.instance.forgetServer(tapped)
        if (r != PlainResult.DONE) {
            val check = assertNotNull(a.instance.forgetServerCheck(tapped), "the bed: the forget asks first ($r)")
            assertEquals(PlainResult.DONE, a.instance.forgetServerConfirmed(check), "the bed: the forget is confirmed")
        }
        assertEquals(AppPhase.ENTRY, a.snapshot.phase, "the bed: at the first screen")
    }

    private fun Bed.firstRun(): EntryScreen.FirstRun = assertIs<EntryScreen.FirstRun>(e.app.snapshot.entry, "the bed: on the first screen")

    @Test
    fun withNoServerEndQueued_theForgetsFirstScreenSaysTheEditorsLine() = bounded {
        val b = bed()
        val tapped = b.onShow()
        b.gate.held = true
        b.forget(tapped)
        b.gate.release()
        assertEquals(line, b.firstRun().editorNotKeptAtForget, "with no server's end queued, the first screen says the editor's line")
    }

    @Test
    fun aServerEndPostedBeforeTheForget_landingAfterIt_keepsTheEditorsLine() = bounded {
        val b = bed()
        val tapped = b.onShow()
        b.gate.held = true
        b.serverEnds()
        assertTrue(b.gate.waiting > 0, "the bed: the server's end waits on the main thread")
        assertEquals(AppPhase.UNLOCKED, b.e.app.snapshot.phase, "the bed: the server's end has not landed")
        b.forget(tapped)
        assertEquals(line, b.firstRun().editorNotKeptAtForget, "the bed: the forget's first screen says the editor's line")
        b.gate.release()
        assertEquals(AppPhase.ENTRY, b.e.app.snapshot.phase, "the bed: still at the first screen")
        assertEquals(line, b.firstRun().editorNotKeptAtForget, "the server's end landing after the forget leaves the editor's line on the first screen")
    }

    @Test
    fun aServerEndLandingBeforeTheForget_theForgetsFirstScreenSaysTheEditorsLine() = bounded {
        val b = bed()
        val tapped = b.onShow()
        b.gate.held = true
        b.serverEnds()
        b.gate.release()
        val locked = assertNotNull(b.e.app.snapshot.locked, "the bed: the server's end landed first, at the lock screen")
        assertTrue(locked.editorNotKept, "the bed: the lock screen holds the editor's note, not reported said")
        assertSame(tapped, b.e.app.snapshot.instance, "the bed: the server the person chose to forget is still the one on show")
        b.forget(tapped)
        assertEquals(line, b.firstRun().editorNotKeptAtForget, "a forget the server's end overtook still says the editor's line on the first screen")
    }

    @Test
    fun aLockScreenThatSaidTheEditorsNote_thenTheForget_addsNoEditorsLine() = bounded {
        val b = bed()
        b.gate.held = true
        b.serverEnds()
        b.gate.release()
        val locked = assertNotNull(b.e.app.snapshot.locked, "the bed: the server's end landed, at the lock screen")
        assertTrue(locked.editorNotKept, "the bed: the lock screen holds the editor's note")
        b.e.app.editorNotKeptShown()
        b.forget(b.onShow())
        assertNull(b.firstRun().editorNotKeptAtForget, "a lock screen that said the editor's loss: the forget's first screen does not say it again")
    }
}
