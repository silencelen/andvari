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
import kotlin.test.assertNotNull
import kotlin.test.fail

/**
 * The weak-password offer's save of a login, cut by a lock after its put was sent. Once the save starts it has two
 * ends, each told once and never twice: the made password stored ([End.SAVED]), or nothing stored ([End.NOT_SAVED]).
 * A lock after the send began loses the save's answer, so this device cannot know at once whether the server took the
 * put: the end is told only once this device has heard from the server again after the unlock, and while the server
 * cannot be reached nothing is told. [End.MAY_HAVE_BEEN_SAVED] is for where the server's word cannot settle it, which
 * it can in both scenes here.
 *
 * The scene: a copy kept at rest ([EditorDraftBed] with durable true: a put the server does not answer waits in its
 * queue), the login's editor open on work not saved and no file, vault health opened over it and the login's check
 * begun. The offer is taken as the Android and desktop apps take it ([takeNewPasswordOffer]); its put is held as the
 * server's push begins ([ItemRig]'s server `hold`), and the lock lands there as the app interface runs it. Then the
 * server either never takes the put (it answers nothing from then on) or takes it, its answer meeting an engine the
 * lock closed. The unlock comes while the server cannot be reached, and a sync then gets no answer; the server comes
 * back, the first sync runs, then a second.
 *
 * What is told is read from the content's notice at each of those points, as an app draws it, after the content's work
 * settled ([OfferSaveEndSeam]); each notice read is reported shown, as an app reports it. A notice another replaced
 * before the next point is not read. The offer's own answer is not read: once a lock overtook it, no app draws it, since
 * the screen that would say it goes with the lock.
 */
class OfferSaveCutAtItsPutEndsOnceTest {
    /** Every case runs under a bound; each wait inside it has its own ([waitFor]). */
    private fun scene(block: suspend CoroutineScope.() -> Unit) = runBlocking { withTimeout(60_000) { block() } }

    /** The login's editor opened as the apps open it, its kept form then its file draft, with work typed and no file added. */
    private fun openEditorWithNoFile(b: EditorDraftBed, itemId: String) {
        assertNotNull(b.c.keptLoginForm(itemId), "bed: the editor's kept form opens")
        b.c.openAttachmentDraft(itemId)
        b.c.editorUnsaved(true)
        assertNotNull(b.c.state.attachmentDraft, "bed: the editor's file draft is open")
        assertEquals(emptyList(), b.draftAdded(), "bed: the editor's draft adds no file")
    }

    /**
     * The offer taken over the login's open editor, its put held as the server's push begins; the lock lands there; the
     * server then takes the put ([serverTakesIt]) or answers nothing; the save ends. From then on the server answers
     * nothing, until the case brings it back. Answers the made password.
     */
    private suspend fun CoroutineScope.offerCutAtItsPut(b: EditorDraftBed, login: String, serverTakesIt: Boolean): String {
        b.c.openHealth()
        b.c.checkLogin(login)
        val entered = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        b.r.server.hold = { route -> if (route == "push" && entered.complete(Unit)) release.await() }
        val offer = async { runCatching { takeNewPasswordOffer(b.c, login) } }
        val reached = waitFor("the offer's put to reach the server") { select<Boolean> { entered.onAwait { true }; offer.onAwait { false } } }
        if (!reached) fail("bed: the offer's save ended before its put reached the server: ${offer.await()}")
        b.lock()
        b.r.server.offline = !serverTakesIt
        release.complete(Unit)
        val ended = waitFor("the offer's save to end after the lock") { offer.await() }
        b.r.server.hold = null
        b.r.server.offline = true
        return ended.getOrElse { fail("bed: the offer threw: $it") }.first
    }

    /** What the content told of the offer's save, read at the points of a scene: each telling once, at the point it was first read. */
    private class Heard(private val b: EditorDraftBed) {
        private val seen = HashSet<String>()
        private val byPoint = LinkedHashMap<String, List<End>>()

        /** What the content tells now and did not tell before, once its work settled; the notice on show is reported shown. */
        suspend fun at(point: String): List<End> {
            b.c.settled()
            val state = b.c.state
            val fresh = OfferSaveEndSeam.toldNamedOrNameless(state, NAME).filter { seen.add(it.key) }.map { it.end }
            byPoint[point] = fresh
            state.noticeToken?.let { b.c.noticeShown(it) }
            return fresh
        }

        override fun toString(): String = byPoint.toString()
    }

    /**
     * The unlock with the server out of reach, then a sync that gets no answer: what was told meanwhile. Then the server
     * is back.
     */
    private suspend fun EditorDraftBed.unlockedOutOfReach(heard: Heard): List<End> {
        unlockAgain()
        val atUnlock = heard.at("the unlock, the server out of reach")
        val sync = c.syncQuietly()
        val atSync = heard.at("a sync with the server out of reach ($sync)")
        r.server.offline = false
        return atUnlock + atSync
    }

    /**
     * PROVES: an offer's put that a lock cut after its send began, and that the server never took, is sent again once,
     * under the same change id, from the revision it was made on; the server takes it; told saved, once, at the first
     * sync that reaches the server again; nothing is told while the server cannot be reached, nor at a second sync.
     *
     * RED TODAY: the offer sends its put first, outside the queue, and keeps it as sent once the lock cut its answer
     * (ContentController's offerSave: the record stays SENT, nothing is noted, since the put had gone). Nothing sends
     * that kept put again: no queue holds it, and no settle is built. So after the first sync with the server back the
     * server still holds the old password, and the line that reads the made password fails before the end told is
     * read; nothing tells an end either.
     *
     * GREEN: the offer sends its put first, outside the queue (ItemEngine's sendFirst), and keeps it as sent; once
     * this device hears from the server again, the settle finds the login still at the put's base, so the put is sent
     * again once, under the same change id, from the revision it was made on; the server takes it; told saved, once.
     */
    @Test
    fun anOfferPutTheServerNeverTook_cutByALockAfterItsSend_isSentAgainUnderItsChangeId_andEndsSavedOnceTheServerIsHeardAgain() = scene {
        val b = EditorDraftBed(durable = true)
        val login = b.serveLogin()
        val base = assertNotNull(b.r.server.itemRows[login], "bed: the server holds the login").rev
        openEditorWithNoFile(b, login)
        val made = offerCutAtItsPut(b, login, serverTakesIt = false)
        assertEquals(OLD_PASSWORD, b.serverDoc(login).login?.password, "bed: the server never took the offer's put")

        val heard = Heard(b)
        assertEquals(emptyList(), b.unlockedOutOfReach(heard), "an end was told before this device heard from the server again: $heard")
        val kept = OfferSaveSettleSeam.keptChangeId(b.c, login)
        val pushesBefore = b.r.server.pushes.size

        assertEquals(ActionResult.Ok, b.c.syncQuietly(), "bed: the first sync with the server back")
        val first = heard.at("the first sync with the server back")
        val password = b.serverDoc(login).login?.password
        val holds = if (password == made) "the made password" else "a password other than the made one"
        assertEquals(made, password, "after the first sync the login holds the made password: the settle sent the kept put again under its change id; told: $heard")
        assertEquals(listOf(End.SAVED), first, "the first sync with the server back tells the end once, as saved: $heard")
        val sentAgain = b.r.server.pushes.drop(pushesBefore).flatten()
            .filter { it.itemId == login && it.op == io.silencelen.andvari.core.model.wire.MutationOp.PUT }
            .map {
                val carries = if (b.r.pushedDoc(it).login?.password == made) "the made password" else "another password"
                val refused = b.r.server.rejectItems[it.itemId] ?: b.r.server.rejectIf?.invoke(it)
                "change id ${it.mutationId}, from revision ${it.baseItemRev}, carrying $carries, refused: $refused"
            }
        assertEquals(
            listOf("change id $kept, from revision $base, carrying the made password, refused: null"),
            sentAgain,
            "the first sync sends the kept put again once, as it was sent (the put the content keeps: change id $kept), and the server, reading it, takes it: $heard",
        )

        assertEquals(ActionResult.Ok, b.c.syncQuietly(), "bed: a second sync")
        assertEquals(emptyList(), heard.at("a second sync"), "a second sync tells nothing more: $heard")
    }

    /**
     * PROVES: an offer's put that the server took while a lock lost its answer ends once, as saved, told only once the
     * first sync reaches the server again: the login holds the made password, nothing is told while the server cannot be
     * reached, nothing is told as not saved or as unknown, and a second sync tells nothing more.
     *
     * RED TODAY: nothing tells it. No notice or lock note of the content tells an offer's made password stored: the apps'
     * line for it is drawn on the offer's own screen only (Android VaultItemsScreens.kt:516, desktop :318), which went
     * with the lock, and the lock noted nothing, since the queue held the put (ItemEngine.kt:3896-3905). A put sent again
     * under the same change id is answered from the server's journal, never applied twice (ItemFakes.kt:99-109).
     *
     * GREEN: the answer the lock lost is settled after the unlock by the server's word, once this device hears from the
     * server: the server took the put, so the end told is saved, once.
     */
    @Test
    fun anOfferPutTheServerTook_whoseAnswerALockLost_endsSavedOnceTheServerIsHeardAgain_andNothingIsToldAsFailed() = scene {
        val b = EditorDraftBed(durable = true)
        val login = b.serveLogin()
        openEditorWithNoFile(b, login)
        val made = offerCutAtItsPut(b, login, serverTakesIt = true)
        assertEquals(made, b.serverDoc(login).login?.password, "bed: the server took the offer's put")

        val heard = Heard(b)
        assertEquals(emptyList(), b.unlockedOutOfReach(heard), "an end was told before this device heard from the server again: $heard")

        assertEquals(ActionResult.Ok, b.c.syncQuietly(), "bed: the first sync with the server back")
        val first = heard.at("the first sync with the server back")
        assertEquals(made, b.serverDoc(login).login?.password, "the login holds the made password the server took")
        assertEquals(listOf(End.SAVED), first, "the first sync with the server back tells the end once, as saved, and nothing as failed: $heard")

        assertEquals(ActionResult.Ok, b.c.syncQuietly(), "bed: a second sync")
        assertEquals(emptyList(), heard.at("a second sync"), "a second sync tells nothing more: $heard")
    }

    /**
     * PROVES: an offer's put that a lock cut after its send began, and that the server never took, is sent again once,
     * under the same change id, from the revision it was made on, at the first sync that reaches the server again; the
     * server refuses it for good, so the login keeps its password and the end is told once, as not saved; nothing is
     * told while the server cannot be reached, nor at a second sync. A not saved told by the pull alone, with no put
     * sent again, fails it.
     *
     * RED TODAY: the settle is not built: the first sync with the server back tells no end of the save the lock cut;
     * and the put the content keeps of it is not read from here yet ([OfferSaveSettleSeam.keptChangeId] answers null).
     *
     * GREEN: once this device hears from the server again, the answer the lock lost is settled: the login is still at
     * the put's base, so the settle sends the kept put again as it was sent; the server refuses it for good, as too
     * large, so the end told is not saved, once.
     */
    @Test
    fun anOfferPutTheServerNeverTook_cutByALockAfterItsSend_whoseSendAgainIsRefusedForGood_endsNotSavedOnceTheServerIsHeardAgain() = scene {
        val b = EditorDraftBed(durable = true)
        val login = b.serveLogin()
        val base = assertNotNull(b.r.server.itemRows[login], "bed: the server holds the login").rev
        openEditorWithNoFile(b, login)
        val made = offerCutAtItsPut(b, login, serverTakesIt = false)
        assertEquals(OLD_PASSWORD, b.serverDoc(login).login?.password, "bed: the server never took the offer's put")

        val heard = Heard(b)
        assertEquals(emptyList(), b.unlockedOutOfReach(heard), "an end was told before this device heard from the server again: $heard")
        b.r.server.rejectIf = { m -> if (m.itemId == login) io.silencelen.andvari.core.model.wire.WireErrors.ITEM_TOO_LARGE else null }
        val kept = OfferSaveSettleSeam.keptChangeId(b.c, login)
        val pushesBefore = b.r.server.pushes.size

        assertEquals(ActionResult.Ok, b.c.syncQuietly(), "bed: the first sync with the server back")
        val first = heard.at("the first sync with the server back")
        val password = b.serverDoc(login).login?.password
        val holds = if (password == made) "the made password" else "a password other than the made one"
        assertEquals(OLD_PASSWORD, password, "after the first sync the login holds $holds, which the site never got: the put the lock cut was sent after the unlock; told: $heard")
        assertEquals(listOf(End.NOT_SAVED), first, "the first sync with the server back tells the end once, as not saved: $heard")
        val sentAgain = b.r.server.pushes.drop(pushesBefore).flatten()
            .filter { it.itemId == login && it.op == io.silencelen.andvari.core.model.wire.MutationOp.PUT }
            .map {
                val carries = if (b.r.pushedDoc(it).login?.password == made) "the made password" else "another password"
                val refused = b.r.server.rejectItems[it.itemId] ?: b.r.server.rejectIf?.invoke(it)
                "change id ${it.mutationId}, from revision ${it.baseItemRev}, carrying $carries, refused: $refused"
            }
        assertEquals(
            listOf("change id $kept, from revision $base, carrying the made password, refused: ${io.silencelen.andvari.core.model.wire.WireErrors.ITEM_TOO_LARGE}"),
            sentAgain,
            "the first sync sends the kept put again once, as it was sent (the put the content keeps: change id $kept), and the server, reading it, refuses it for good: $heard",
        )

        assertEquals(ActionResult.Ok, b.c.syncQuietly(), "bed: a second sync")
        assertEquals(emptyList(), heard.at("a second sync"), "a second sync tells nothing more: $heard")
    }
}
