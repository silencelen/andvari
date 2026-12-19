package io.silencelen.andvari.core.app.content

import io.silencelen.andvari.core.app.ActionResult
import io.silencelen.andvari.core.app.content.EditorDraftBed.Companion.NAME
import io.silencelen.andvari.core.app.content.EditorDraftBed.Companion.takeNewPasswordOffer
import io.silencelen.andvari.core.app.content.OfferLateAnswerSeam.Meaning
import io.silencelen.andvari.core.app.content.OfferWaitingSteps.Heard
import io.silencelen.andvari.core.app.content.OfferWaitingSteps.OTHER
import io.silencelen.andvari.core.app.content.OfferWaitingSteps.scene
import io.silencelen.andvari.core.app.content.OfferWaitingSteps.tellings
import io.silencelen.andvari.core.app.content.OfferWaitingSteps.waits
import io.silencelen.andvari.core.app.waitFor
import io.silencelen.andvari.core.client.net.WireResult
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.async
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlin.test.fail

/**
 * The weak-password offer's waiting line ([Meaning.WAITING], not an end) is never said at an unlock, never stands beside
 * an end, and is never said for a save whose end is known at once. The scenes stand on [LateAnswerBed], the offer's push
 * held at its wire and then timed out ([offerAnswerLostAtTheWire]); what is told is read through [OfferLateAnswerSeam]
 * alone.
 *
 * Each scene binds its control first, the waiting line said at a loss, so that the absences it checks after can never
 * pass by absence alone.
 *
 * RED TODAY: nothing says the waiting line, and [OfferLateAnswerSeam.waitingTold] reads nothing yet, so each scene fails
 * at its control.
 */
class OfferWaitingLineIsNeverSaidAtAnUnlockOrBesideAnEndTest {
    /**
     * One scene on a copy kept at rest: the loss while the vault is open; the waiting line reported shown before the lock
     * where [shownBeforeTheLock]; a lock while the push is still held at the wire, and the next unlock; then the settle
     * sync and two more syncs.
     */
    private suspend fun CoroutineScope.closedThenUnlocked(shownBeforeTheLock: Boolean) {
        val b = LateAnswerBed(durable = true)
        offerAnswerLostAtTheWire(b, b.serveLogin())
        val atLoss = waits(b.c.state)
        assertEquals(listOf(Meaning.WAITING), atLoss.map { it.meaning }, "the waiting line is said once at the lost answer: $atLoss")
        if (shownBeforeTheLock) b.c.noticeShown(assertNotNull(b.c.state.noticeToken, "the waiting line stands under a notice"))
        b.lock()
        b.unlockAgain()
        val heard = Heard(b)
        val atUnlock = heard.at().getValue(NAME)
        assertEquals(emptyList(), atUnlock.filter { it.meaning == Meaning.WAITING }, "no waiting line at the unlock's notice: $heard")
        assertEquals(ActionResult.Ok, b.c.syncQuietly(), "bed: the settle sync reaches the server")
        val atSettle = heard.at().getValue(NAME)
        assertTrue(atSettle.all { it.meaning.isEnd }, "whatever the settle tells of the save is an end: $heard")
        assertEquals(ActionResult.Ok, b.c.syncQuietly(), "bed: a first sync after the settle")
        val first = heard.at().getValue(NAME)
        assertEquals(ActionResult.Ok, b.c.syncQuietly(), "bed: a second sync after the settle")
        val second = heard.at().getValue(NAME)
        assertEquals(emptyList(), (first + second).filter { it.meaning == Meaning.WAITING }, "no waiting line at the two syncs after the settle: $heard")
    }

    /** PROVES: the waiting line, reported shown before a lock, is said neither at the next unlock nor at its settle nor after it. */
    @Test
    fun noneAtAnUnlockAfterAClose() = scene { closedThenUnlocked(shownBeforeTheLock = true) }

    /** PROVES: the waiting line not reported shown before a lock is not given back at the close: none at the next unlock, its settle, or after it. */
    @Test
    fun noneAtAnUnlockAfterACloseWhenItWasNotShown() = scene { closedThenUnlocked(shownBeforeTheLock = false) }

    /**
     * One scene on a copy that dies with the session: the loss, the waiting line NOT reported shown, then the settle sync,
     * the held push landing at the server before it where [landsBeforeTheSettle], or after it; the state read after each
     * step.
     */
    private suspend fun CoroutineScope.endAtTheSettle(landsBeforeTheSettle: Boolean) {
        val b = LateAnswerBed(durable = false)
        offerAnswerLostAtTheWire(b, b.serveLogin())
        val atLoss = b.c.state
        val waiting = waits(atLoss)
        assertEquals(listOf(Meaning.WAITING), waiting.map { it.meaning }, "the waiting line is said once at the lost answer: $waiting")
        val read = arrayListOf(atLoss)
        if (landsBeforeTheSettle) read.add(b.landsLate())
        assertEquals(ActionResult.Ok, b.c.syncQuietly(), "bed: the settle sync reaches the server")
        b.c.settled()
        val atSettle = b.c.state
        read.add(atSettle)
        if (!landsBeforeTheSettle) read.add(b.landsLate())
        assertNotEquals(atLoss.noticeToken, assertNotNull(atSettle.noticeToken, "the settle's end stands under a notice"), "the settle's notice has a new token")
        assertEquals(listOf(Meaning.SAVED), tellings(atSettle).map { it.meaning }, "the settle's notice tells the save's end alone, saved: ${tellings(atSettle)}")
        for ((i, s) in read.withIndex()) {
            assertFalse(waits(s).isNotEmpty() && OfferLateAnswerSeam.notices(s, NAME).isNotEmpty(), "no read holds the waiting line and an end together; read $i holds ${tellings(s)}")
        }
    }

    /** The held push reaches the server now. The state, once the content's work settled. */
    private suspend fun LateAnswerBed.landsLate(): ContentState {
        val late = wire.arrivesLate()
        assertTrue(late is WireResult.Ok, "bed: the late arrival reached the server; it got $late")
        c.settled()
        return c.state
    }

    /** PROVES: at the settle the save's end, saved, takes the waiting line's place under a new token, never beside it; the push lands after the settle. */
    @Test
    fun theEndTakesTheWaitingLinesPlaceAtTheSettle() = scene { endAtTheSettle(landsBeforeTheSettle = false) }

    /** PROVES: as above, where the held push lands at the server before the settle. */
    @Test
    fun theEndTakesTheWaitingLinesPlaceWhenThePushLandsFirst() = scene { endAtTheSettle(landsBeforeTheSettle = true) }

    /**
     * PROVES: a second offer on a login while its first is held at the wire ends at once, at the saving clash: its end,
     * not saved, is told once, and no waiting line names that login. A second login whose answer is lost binds the
     * waiting line in the same scene.
     */
    @Test
    fun noneForAnOfferEndedAtTheSavingClash() = scene {
        val b = LateAnswerBed(durable = false)
        val login = b.serveLogin()
        val other = b.serveLogin(name = OTHER)
        var clash: ActionResult? = null
        var otherOffer: Deferred<Result<ActionResult>>? = null
        val seen = ArrayList<ContentState>()
        val watch = b.c.observe { seen += it }
        offerAnswerLostAtTheWire(b, login) {
            b.c.openHealth()
            b.c.checkLogin(login)
            clash = waitFor("the second offer on the login to end at once") { takeNewPasswordOffer(b.c, login).second }
            val atClash = seen.toList() + b.c.state
            assertEquals(emptyList(), atClash.flatMap { waits(it) }, "(i) right after the saving clash, while the login's first offer is still held at the wire, no waiting line names the login")
            assertEquals(listOf(Meaning.NOT_SAVED), atClash.flatMap { OfferLateAnswerSeam.notices(it, NAME) }.distinctBy { it.key }.map { it.meaning }, "(i) the saving clash's end is told once, as not saved: ${atClash.map { tellings(it) }}")
            b.c.openHealth()
            b.c.checkLogin(other)
            b.wire.arm(other)
            otherOffer = async { runCatching { takeNewPasswordOffer(b.c, other).second } }
        }
        val otherAnswer = waitFor("the other login's offer to end after its timeout") { checkNotNull(otherOffer).await() }.getOrElse { fail("bed: the other offer threw: $it") }
        b.c.settled()
        val atLoss = waits(b.c.state, OTHER)
        assertEquals(listOf(Meaning.WAITING), atLoss.map { it.meaning }, "the other login's waiting line is said once at its lost answer (it answered $otherAnswer): $atLoss")
        val heard = Heard(b, listOf(NAME, OTHER))
        heard.at()
        assertEquals(ActionResult.NotDone(null), clash, "the second offer on the login, while its first is held, ends at once at the saving clash")
        watch.close()
        val loginWaits = seen.flatMap { waits(it) }.distinctBy { it.key }
        assertEquals(listOf(Meaning.WAITING), loginWaits.map { it.meaning }, "(ii) after the login's first offer lost its answer, its waiting line is said exactly once: $loginWaits; $heard")
    }

    /**
     * PROVES: an offer answered Ok, handed to the page's site step, ends at once: no waiting line ever names its login, and
     * its end, saved, is told once. A second login whose answer is lost binds the waiting line in the same scene.
     */
    @Test
    fun noneForAnOfferAnsweredOk() = scene {
        val b = LateAnswerBed(durable = false)
        val login = b.serveLogin()
        val other = b.serveLogin(name = OTHER)
        offerAnswerLostAtTheWire(b, other)
        val atLoss = waits(b.c.state, OTHER)
        assertEquals(listOf(Meaning.WAITING), atLoss.map { it.meaning }, "the other login's waiting line is said once at its lost answer: $atLoss")
        val heard = Heard(b, listOf(NAME, OTHER))
        heard.at()
        b.c.openHealth()
        b.c.checkLogin(login)
        val tokenBefore = b.c.state.noticeToken
        val answer = takeNewPasswordOffer(b.c, login).second
        val page = OfferLateAnswerSeam.toldByThePage(answer, tokenBefore, b.c.state)
        heard.at()
        assertEquals(ActionResult.Ok, b.c.syncQuietly(), "bed: a sync after the offer")
        heard.at()
        assertEquals(ActionResult.Ok, answer, "the offer on the login is answered Ok")
        assertEquals(emptyList(), heard.told().filter { it.meaning == Meaning.WAITING }, "no waiting line ever names the login whose end was known at once: $heard")
        assertEquals(
            listOf(Meaning.SAVED), listOfNotNull(page) + heard.told().filter { it.meaning.isEnd }.map { it.meaning },
            "that login's end is told once, as saved: by the page $page, then $heard",
        )
    }
}
