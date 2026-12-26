package io.silencelen.andvari.core.app.content

import io.silencelen.andvari.core.app.ActionResult
import io.silencelen.andvari.core.app.content.EditorDraftBed.Companion.ADDED
import io.silencelen.andvari.core.app.content.EditorDraftBed.Companion.NAME
import io.silencelen.andvari.core.app.content.EditorDraftBed.Companion.takeNewPasswordOffer
import io.silencelen.andvari.core.app.content.OfferLateAnswerSeam.Meaning
import io.silencelen.andvari.core.app.content.OfferLateAnswerSeam.Told
import io.silencelen.andvari.core.app.content.OfferWaitingSteps.Heard
import io.silencelen.andvari.core.app.content.OfferWaitingSteps.scene
import io.silencelen.andvari.core.app.content.OfferWaitingSteps.waits
import io.silencelen.andvari.core.app.waitFor
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.selects.select
import kotlinx.coroutines.withTimeout
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlin.test.fail

/**
 * The lost answer of the weak-password offer's save, as [OfferLateArrivalEndsOnceTest] makes it: vault health opened over
 * [login] and its check begun, the offer taken as the Android and desktop apps take it, its push held at [b]'s wire;
 * [whileHeld] runs while its client waits there; then that client gets its timeout. Answers the save's answer, once the
 * content's work settled.
 */
internal suspend fun CoroutineScope.offerAnswerLostAtTheWire(
    b: LateAnswerBed,
    login: String,
    whileHeld: suspend CoroutineScope.() -> Unit = {},
): ActionResult {
    b.c.openHealth()
    b.c.checkLogin(login)
    b.wire.arm(login)
    val offer = async { runCatching { takeNewPasswordOffer(b.c, login).second } }
    val held = waitFor("the offer's push to be held at the wire") { select<Boolean> { b.wire.held.onAwait { true }; offer.onAwait { false } } }
    if (!held) fail("bed: the offer's save ended before its push was held at the wire: ${offer.await()}")
    assertFalse(offer.isCompleted, "bed: the offer's push is held at the wire, its client waiting on the gate")
    whileHeld()
    b.wire.timeOut()
    val answer = waitFor("the offer's save to end after its timeout") { offer.await() }.getOrElse { fail("bed: the offer threw: $it") }
    assertTrue(b.wire.timedOut, "bed: the client of the held push got its timeout; the save answered $answer")
    b.c.settled()
    return answer
}

/** What the scenes of the offer's waiting line share: names, the bound, and the reads through [OfferLateAnswerSeam] alone. */
internal object OfferWaitingSteps {
    /** A second login's stored name, beside [NAME]. */
    const val OTHER = "Shop"

    /** The waiting line's form for a login whose stored name is blank, byte for byte. */
    const val NO_NAME_LINE = "andvari doesn't know yet whether the new password for a login with no name was saved. It will tell you when it knows."

    /** Every case runs under a bound; each wait inside it has its own ([waitFor]). */
    fun scene(block: suspend CoroutineScope.() -> Unit) = runBlocking { withTimeout(60_000) { block() } }

    /** The waiting lines for the login named [name] that the notice on show in [state] tells. */
    fun waits(state: ContentState, name: String = NAME): List<Told> = OfferLateAnswerSeam.waitingTold(state, name)

    /** All that the notice on show in [state] tells of the offer's save of the login named [name]: its ends, then its waiting lines. */
    fun tellings(state: ContentState, name: String = NAME): List<Told> =
        OfferLateAnswerSeam.notices(state, name) + OfferLateAnswerSeam.waitingTold(state, name)

    /**
     * What is told of the logins named [names] at the points of a scene, read once the content's work settled; each notice
     * read is then reported shown, as an app reports it.
     */
    class Heard(private val b: LateAnswerBed, private val names: List<String> = listOf(NAME)) {
        private val points = ArrayList<Map<String, List<Told>>>()

        /** One point: what is told now, per name. */
        suspend fun at(): Map<String, List<Told>> {
            b.c.settled()
            val state = b.c.state
            val now = names.associateWith { OfferWaitingSteps.tellings(state, it) }
            points.add(now)
            state.noticeToken?.let { b.c.noticeShown(it) }
            return now
        }

        /** Every telling of the login named [name] at every point, in order, each once by its key. */
        fun told(name: String = NAME): List<Told> = points.flatMap { it.getValue(name) }.distinctBy { it.key }

        override fun toString(): String =
            points.joinToString(", ", "{", "}") { p -> p.entries.joinToString(" ") { (n, t) -> "$n=${t.map { it.meaning }}" } }
    }
}

/**
 * The weak-password offer's waiting line: when the answer to the offer's save was lost after its push left this device,
 * the content says once, while the vault stays open, that it does not know the save's end yet ([Meaning.WAITING], not an
 * end). The scenes stand on [LateAnswerBed]: the offer's push is held at its wire, then timed out; what is told is read
 * through [OfferLateAnswerSeam] alone.
 *
 * Each scene binds its control first, the waiting line said at the loss, so that what it checks after can never pass by
 * absence alone.
 *
 * RED TODAY: nothing says the waiting line, and [OfferLateAnswerSeam.waitingTold] reads nothing yet, so each scene fails
 * at its control.
 */
class OfferWaitingLineIsSaidOnceAtTheLossTest {
    /**
     * PROVES: on a copy that dies with the session, the waiting line is said once at the loss, and neither showing it nor
     * two publishes after it (a search query set, then cleared) say it under a new key.
     */
    @Test
    fun saidOnceAtTheLossWhileTheVaultStaysOpen() = scene {
        val b = LateAnswerBed(durable = false)
        val answer = offerAnswerLostAtTheWire(b, b.serveLogin())
        val atLoss = waits(b.c.state)
        assertEquals(listOf(Meaning.WAITING), atLoss.map { it.meaning }, "the waiting line is said once at the lost answer: $atLoss")
        assertEquals(ActionResult.NotDone(null), answer, "the save whose answer was lost answers NotDone with no message")
        b.c.noticeShown(assertNotNull(b.c.state.noticeToken, "the waiting line stands under a notice"))
        b.c.setQuery("Ba")
        b.c.settled()
        val queried = waits(b.c.state)
        b.c.setQuery("")
        b.c.settled()
        val cleared = waits(b.c.state)
        assertEquals(
            emptyList(), (queried + cleared).filter { it.key != atLoss.single().key },
            "no publish after the loss says the waiting line under a new key: at the loss $atLoss, then $queried, then $cleared",
        )
    }

    /**
     * PROVES: the offer's save of a login whose stored name is blank ends at once, refused for the blank name: nothing of
     * the login is sent, so no answer is lost and no waiting line is said.
     */
    @Test
    fun aLoginWithNoNameEndsAtOnceAndNothingWaits() = scene {
        val b = LateAnswerBed(durable = false)
        val login = b.serveLogin(name = "")
        b.c.openHealth()
        b.c.checkLogin(login)
        val handedBefore = b.r.server.pushesHanded.size
        val answer = takeNewPasswordOffer(b.c, login).second
        b.c.settled()
        assertEquals(ActionResult.Failed("Give the login a name."), answer, "the offer's save ends at once, refused for the blank name")
        assertEquals(emptyList(), b.r.server.pushesHanded.drop(handedBefore).flatten().filter { it.itemId == login }, "nothing of the login is sent")
        assertEquals(emptyList(), waits(b.c.state, ""), "no waiting line is said")
    }

    /**
     * PROVES: on a copy kept at rest, reporting the waiting line shown marks nothing told: after a lock and the next
     * unlock, the save's end is still told, as saved, exactly once.
     */
    @Test
    fun showingTheWaitingLineMarksNothingTold() = scene {
        val b = LateAnswerBed(durable = true)
        offerAnswerLostAtTheWire(b, b.serveLogin())
        val atLoss = waits(b.c.state)
        assertEquals(listOf(Meaning.WAITING), atLoss.map { it.meaning }, "the waiting line is said once at the lost answer: $atLoss")
        b.c.noticeShown(assertNotNull(b.c.state.noticeToken, "the waiting line stands under a notice"))
        b.lock()
        b.unlockAgain()
        val heard = Heard(b)
        heard.at()
        assertEquals(ActionResult.Ok, b.c.syncQuietly(), "bed: the settle sync reaches the server")
        heard.at()
        assertEquals(ActionResult.Ok, b.c.syncQuietly(), "bed: a sync after the settle")
        heard.at()
        assertEquals(listOf(Meaning.SAVED), heard.told().filter { it.meaning.isEnd }.map { it.meaning }, "the end is told once after the waiting line was shown, as saved: $heard")
    }

    /**
     * PROVES: the waiting line joins a LOCK notice that stands unseen, an open editor's work cut by a lock: the notice that
     * says it comes under a new token and holds the editor's cut too; reporting that notice shown marks the editor's part,
     * so the next opening does not say it again.
     */
    @Test
    fun theWaitingLineJoinsAnUnseenLockNotice() = scene {
        val b = LateAnswerBed(durable = true)
        val login = b.serveLogin()
        assertNotNull(b.c.keptLoginForm(login), "bed: the editor's kept form opens")
        b.c.openAttachmentDraft(login)
        assertEquals(ActionResult.Ok, b.c.addAttachment(ADDED, "added".encodeToByteArray()), "bed: the editor adds a file")
        b.c.editorUnsaved(true)
        b.lock()
        b.unlockAgain()
        b.c.settled()
        val opening = b.c.state
        offerAnswerLostAtTheWire(b, login)
        val joined = b.c.state
        val atLoss = waits(joined)
        assertEquals(listOf(Meaning.WAITING), atLoss.map { it.meaning }, "the waiting line is said once at the lost answer: $atLoss")
        assertTrue(opening.lockCut.any { it.kind.name == "EDIT" }, "the opening's notice, not reported shown, holds the editor's cut: ${opening.lockCut.map { it.kind }}")
        assertNotEquals(opening.noticeToken, joined.noticeToken, "the waiting line comes under a new token")
        assertTrue(joined.lockCut.any { it.kind.name == "EDIT" }, "the notice that says the waiting line holds the editor's cut too: ${joined.lockCut.map { it.kind }}")
        b.c.noticeShown(assertNotNull(joined.noticeToken, "the joined notice has a token"))
        b.lock()
        b.unlockAgain()
        b.c.settled()
        val next = b.c.state
        assertTrue(next.lockCut.none { it.kind.name == "EDIT" }, "the next opening does not say the editor's cut again: ${next.lockCut.map { it.kind }}")
        val heard = Heard(b)
        heard.at()
        assertEquals(ActionResult.Ok, b.c.syncQuietly(), "bed: the settle sync reaches the server")
        heard.at()
        assertEquals(ActionResult.Ok, b.c.syncQuietly(), "bed: a sync after the settle")
        heard.at()
        assertEquals(listOf(Meaning.SAVED), heard.told().filter { it.meaning.isEnd }.map { it.meaning }, "the end is told once after the joined notice was shown, as saved: $heard")
    }
}
