package io.silencelen.andvari.core.app.content

import io.silencelen.andvari.core.app.ActionResult
import io.silencelen.andvari.core.app.content.EditorDraftBed.Companion.NAME
import io.silencelen.andvari.core.app.content.EditorDraftBed.Companion.OLD_PASSWORD
import io.silencelen.andvari.core.app.content.EditorDraftBed.Companion.takeNewPasswordOffer
import io.silencelen.andvari.core.app.content.OfferSaveEndSeam.End
import io.silencelen.andvari.core.app.waitFor
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.selects.select
import kotlinx.coroutines.withTimeout
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlin.test.fail

/**
 * The weak-password offer's save of a login, overtaken by a lock while its put waits at the server, whose request then
 * never left this device: no connection was made ([ItemRig]'s server `noConnection`, an answer of no answer with
 * [io.silencelen.andvari.core.client.net.WireResult.NoAnswer.neverLeft] true), so nothing of the put reached the server.
 *
 * The scene, as [OfferSaveOvertakenByALockTest] stages it: a copy that dies with the session ([EditorDraftBed] not
 * durable), the login's editor open on work not saved and no file, vault health opened over it and the login's check
 * begun. The offer is taken as the Android and desktop apps take it ([takeNewPasswordOffer]); its put is held as the
 * server's push begins ([ItemRig]'s server `hold`), and the lock lands there as the app interface runs it (the open
 * editor noted, the content closed, then the item engine, then the account's keys wiped). The push then answers that
 * no connection was made, and the save ends. The connection comes back, the next unlock follows, then two syncs.
 *
 * What is told is read from the content's notice at the unlock, as an app draws it, after the content's work settled
 * ([OfferSaveEndSeam]). The offer's own answer is not read: once a lock overtook it, no app draws it.
 */
class OfferPutThatNeverLeftIsToldNotSavedOnceTest {
    /** Every case runs under a bound; each wait inside it has its own ([waitFor]). */
    private fun scene(block: suspend CoroutineScope.() -> Unit) = runBlocking { withTimeout(60_000) { block() } }

    /**
     * PROVES: an offer's put that never left this device, while a lock overtook its save, ends at once as not saved:
     * the next unlock tells it once, beside the editor's unsaved work, under one key; with the connection back, no sync
     * sends the put, the login keeps its password, and nothing of the put waits on this device to be sent.
     *
     * RED TODAY: the push's answer of no answer becomes an unreachable failure that holds only the answer's kind
     * (ItemEngine.kt:4180), so nothing reads that the request never left. The save fails while the lock has closed the
     * content, and the content keeps no end of it: the lock noted only the editor's work, so the next unlock tells no
     * end of the offer's save.
     *
     * GREEN: the offer's end reads the never-left answer of its own first send of the put: nothing reached the server,
     * so the end is not saved at once and the put is dropped for good. The content, closed by the lock, keeps that end,
     * and the next opening tells it once in its lock note, beside the editor's work.
     */
    @Test
    fun anOfferPutThatNeverLeftThisDevice_overtakenByALock_isToldNotSavedOnceAtTheNextUnlock_andIsNeverSentLater() = scene {
        val b = EditorDraftBed(durable = false)
        val login = b.serveLogin()
        assertNotNull(b.c.keptLoginForm(login), "bed: the editor's kept form opens")
        b.c.openAttachmentDraft(login)
        b.c.editorUnsaved(true)
        assertNotNull(b.c.state.attachmentDraft, "bed: the editor's file draft is open")
        b.c.openHealth()
        b.c.checkLogin(login)

        val entered = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        b.r.server.hold = { route -> if (route == "push" && entered.complete(Unit)) release.await() }
        val offer = async { runCatching { takeNewPasswordOffer(b.c, login) } }
        val reached = waitFor("the offer's put to reach the server") { select<Boolean> { entered.onAwait { true }; offer.onAwait { false } } }
        if (!reached) fail("bed: the offer's save ended before its put reached the server: ${offer.await()}")
        b.lock()
        assertFalse(offer.isCompleted, "bed: the lock came while the offer's save ran")
        b.r.server.noConnection = true
        release.complete(Unit)
        waitFor("the offer's save to end after the lock") { offer.await() }
        b.r.server.hold = null
        b.r.server.noConnection = false
        assertEquals(emptyList(), b.r.server.pushes.flatten().filter { it.itemId == login }.map { it.mutationId }, "bed: the server recorded no put of the login")

        b.unlockAgain()
        b.c.settled()
        val atUnlock = b.c.state
        val said = atUnlock.lockCut.map { it.kind to it.name }
        val told = OfferSaveEndSeam.toldNamedOrNameless(atUnlock, NAME)
        assertEquals(1, told.count { it.end == End.NOT_SAVED }, "the next unlock does not tell once that the offer's put was not saved: it tells $told, and its notes say $said")
        assertTrue((LockCutKind.EDIT to NAME) in said, "the next unlock does not note the editor's unsaved work beside the offer's end: its notes say $said")

        assertEquals(listOf(End.NOT_SAVED), told.map { it.end }, "the next unlock tells the offer's end other than once as not saved: $told")
        b.c.settled()
        assertEquals(told, OfferSaveEndSeam.toldNamedOrNameless(b.c.state, NAME), "a second read of the unlock's telling gives another key or end: first $told")

        assertEquals(ActionResult.Ok, b.c.syncQuietly(), "bed: the first sync with the connection back")
        assertEquals(ActionResult.Ok, b.c.syncQuietly(), "bed: a second sync")
        assertEquals(emptyList(), b.r.server.pushes.flatten().filter { it.itemId == login }.map { it.mutationId }, "a sync after the unlock sent the offer's put, which never left before")
        assertEquals(OLD_PASSWORD, b.serverDoc(login).login?.password, "the login holds a password the site never got")
        assertEquals(emptyList(), b.r.cache.pending().filter { it.itemId == login }.map { it.mutationId }, "a change of the login is still queued")
        assertEquals(emptyList(), b.r.cache.heldVaults().flatMap { it.parked }.filter { it.itemId == login }.map { it.mutationId }, "a change of the login is parked")
        assertEquals(emptyList(), b.r.cache.stagedDenied().filter { it.itemId == login }.map { it.mutationId }, "a change of the login is staged")
    }
}
