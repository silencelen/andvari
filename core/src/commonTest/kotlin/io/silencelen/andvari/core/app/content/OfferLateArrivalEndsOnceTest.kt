package io.silencelen.andvari.core.app.content

import io.silencelen.andvari.core.app.ActionResult
import io.silencelen.andvari.core.app.content.EditorDraftBed.Companion.NAME
import io.silencelen.andvari.core.app.content.EditorDraftBed.Companion.OLD_PASSWORD
import io.silencelen.andvari.core.app.content.EditorDraftBed.Companion.takeNewPasswordOffer
import io.silencelen.andvari.core.app.content.OfferLateAnswerSeam.Meaning
import io.silencelen.andvari.core.app.waitFor
import io.silencelen.andvari.core.client.net.WireResult
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.selects.select
import kotlinx.coroutines.withTimeout
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.test.fail

/**
 * The weak-password offer's save of a login whose push left this device and whose answer was lost to a timeout: the
 * server had not read the push when its client gave up, and reads it later. The made password then lands in the vault,
 * so the save has one end, told once and never twice: saved ([Meaning.SAVED]); never not saved, which would leave the
 * site's password as it was while the vault holds the made one. While this device cannot know the end yet it may say
 * once that the save waits ([Meaning.WAITING], not an end), but never beside or after an end, and never at an unlock.
 *
 * The scenes: [LateAnswerBed], the real item engine under the real content over the rig's fake server, with
 * [LateAnswerWire] between them, which holds the offer's push before the server reads it, times its client out, and
 * later hands the push on. Vault health is opened over the login and its check begun, and the offer is taken as the
 * Android and desktop apps take it ([EditorDraftBed.takeNewPasswordOffer]). Either its page stands, on a copy that dies
 * with the session, and reads the save's answer as the apps read it ([OfferLateAnswerSeam.toldByThePage]); or a lock
 * lands while the push is out, on a copy kept at rest, the page goes with the lock (no app draws its answer), and the
 * next unlock follows. The push then lands at the server before or after the settle sync (the first sync after the lost
 * answer, which reaches the server), and two more syncs run.
 *
 * What is told is read at each point of a scene, as an app draws it, after the content's work settled; each notice read
 * is reported shown, as an app reports it ([OfferLateAnswerSeam]). The rig's server is a fake: it answers a change id it
 * already applied from its journal, the first answer again with nothing applied twice (ItemFakes.kt:99-109), keyed by
 * the change id alone. The real server's journal, keyed by device and change id, is pinned by
 * PushSentAgainUnderItsChangeIdTest.
 */
class OfferLateArrivalEndsOnceTest {
    /** Every case runs under a bound; each wait inside it has its own ([waitFor]). */
    private fun scene(block: suspend CoroutineScope.() -> Unit) = runBlocking { withTimeout(60_000) { block() } }

    /** What the page and the content told of the offer's save, read at the points of a scene: each telling once, by its key. */
    private class Heard(private val b: LateAnswerBed, private val login: String, private val made: String) {
        /** One point: what was first told there, what this device's copy of the login held there, and whether it was an unlock. */
        class Point(val name: String, val told: List<Meaning>, val copy: String, val unlock: Boolean)

        private val seen = HashSet<String>()
        val points = ArrayList<Point>()

        /**
         * What is told now and was not told before, once the content's work settled: [page] where the page tells at this
         * point, then the notice on show (reported shown, as an app reports it) and the waiting line.
         */
        suspend fun at(name: String, page: OfferLateAnswerSeam.Told? = null, unlock: Boolean = false) {
            b.c.settled()
            val state = b.c.state
            val told = (listOfNotNull(page) + OfferLateAnswerSeam.notices(state, NAME) + OfferLateAnswerSeam.waitingTold(state, NAME))
                .filter { seen.add(it.key) }
            points += Point(name, told.map { it.meaning }, holding(b.engine.open(login)?.doc?.login?.password, made), unlock)
            state.noticeToken?.let { b.c.noticeShown(it) }
        }

        /** Every end told, in order. */
        fun ends(): List<Meaning> = points.flatMap { p -> p.told.filter { it.isEnd } }

        /** What was first told at the point [name]; null where the scene has no such point. */
        fun toldAt(name: String): List<Meaning>? = points.singleOrNull { it.name == name }?.told

        /**
         * The waiting line, which is not an end: told at most once, never beside or after an end, never at an unlock, and
         * only where the scene binds it ([boundAt]).
         */
        fun waitingLine(boundAt: List<String>) {
            val waits = points.withIndex().filter { (_, p) -> Meaning.WAITING in p.told }
            val times = points.sumOf { p -> p.told.count { it == Meaning.WAITING } }
            val firstEnd = points.indexOfFirst { p -> p.told.any { it.isEnd } }
            assertTrue(times <= 1, "the waiting line is told at most once; it was told $times times: $this")
            assertTrue(waits.none { (i, _) -> firstEnd in 0..i }, "the waiting line is never told beside or after an end: $this")
            assertTrue(waits.none { (_, p) -> p.unlock }, "the waiting line is never told at an unlock: $this")
            assertEquals(boundAt, waits.map { it.value.name }, "the waiting line is told where this scene binds it: $this")
        }

        override fun toString(): String = points.joinToString(", ", "{", "}") { "${it.name}=${it.told}" }
    }

    /** The held push reaches the server now; what is told is read there. */
    private suspend fun LateAnswerBed.landsLate(heard: Heard) {
        val late = wire.arrivesLate()
        assertTrue(late is WireResult.Ok, "bed: the late arrival reached the server; it got $late")
        heard.at(AT_LATE)
    }

    /**
     * One scene. The login served, vault health opened over it and its check begun; the offer taken as the apps take it,
     * its push held at the wire, its client waiting. With [lockWhileOut], a lock lands there on a copy kept at rest, the
     * client then gets its timeout, and the next unlock follows; otherwise the page stands on a copy that dies with the
     * session and reads the save's answer once the client got its timeout. Then the held push lands at the server before
     * the settle sync ([landsBeforeTheSettle]) or after it, and two more syncs run, what is told read at each point. Then
     * the scene's assertions, in order.
     */
    private suspend fun CoroutineScope.lateArrival(lockWhileOut: Boolean, landsBeforeTheSettle: Boolean) {
        val b = LateAnswerBed(durable = lockWhileOut)
        val login = b.serveLogin()
        b.c.openHealth()
        b.c.checkLogin(login)
        val versionsBefore = b.r.server.versions[login]?.size ?: 0

        b.wire.arm(login)
        val tokenBefore = b.c.state.noticeToken
        val offer = async { runCatching { takeNewPasswordOffer(b.c, login).let { (made, answer) -> Triple(made, answer, b.c.state) } } }
        val held = waitFor("the offer's push to be held at the wire") { select<Boolean> { b.wire.held.onAwait { true }; offer.onAwait { false } } }
        if (!held) fail("bed: the offer's save ended before its push was held at the wire: ${offer.await()}")
        assertFalse(offer.isCompleted, "bed: the offer's push is held at the wire, its client waiting on the gate")
        if (lockWhileOut) b.lock()
        b.wire.timeOut()
        val (made, answer, after) = waitFor("the offer's save to end after its timeout") { offer.await() }.getOrElse { fail("bed: the offer threw: $it") }
        assertTrue(b.wire.timedOut, "bed: the client of the held push got its timeout; the save answered $answer")

        val heard = Heard(b, login, made)
        if (lockWhileOut) {
            b.unlockAgain()
            heard.at(AT_UNLOCK, unlock = true)
        } else {
            val page = OfferLateAnswerSeam.toldByThePage(answer, tokenBefore, after)
            heard.at(AT_LOST_ANSWER, page = page?.let { OfferLateAnswerSeam.Told(PAGE_KEY, it) })
        }
        if (landsBeforeTheSettle) b.landsLate(heard)
        assertEquals(ActionResult.Ok, b.c.syncQuietly(), "bed: the settle sync reaches the server")
        heard.at(AT_SETTLE)
        if (!landsBeforeTheSettle) b.landsLate(heard)
        assertEquals(ActionResult.Ok, b.c.syncQuietly(), "bed: a first sync after the settle")
        heard.at(AT_FIRST_AFTER)
        assertEquals(ActionResult.Ok, b.c.syncQuietly(), "bed: a second sync after the settle")
        heard.at(AT_SECOND_AFTER)

        val password = b.serverDoc(login).login?.password
        assertEquals(MADE, holding(password, made), "bed: the server holds the made password: $heard")

        assertEquals(
            listOf(if (password == made) Meaning.SAVED else Meaning.NOT_SAVED), heard.ends(),
            "the end told by the page and the notices, each once by its key, is saved exactly when the made password is in " +
                "the vault, which holds ${holding(password, made)}: $heard",
        )

        val versions = b.r.server.versions[login]?.size ?: 0
        val row = b.r.server.itemRows.getValue(login)
        assertEquals(versionsBefore + 1, versions, "the server applied the made password once: the login had $versionsBefore versions before the offer and has $versions: $heard")
        assertFalse(row.conflict, "the server applied the made password with no conflict mark; its row at rev ${row.rev} carries one: $heard")

        for (p in heard.points) if (Meaning.SAVED in p.told) {
            assertEquals(MADE, p.copy, "at ${p.name}, where saved was told, this device's copy holds the made password; it holds ${p.copy}: $heard")
        }

        heard.waitingLine(boundAt = if (lockWhileOut) emptyList() else listOf(AT_LOST_ANSWER))

        assertEquals(emptyList(), heard.toldAt(AT_SECOND_AFTER), "a second sync after the settle tells nothing: $heard")
    }

    /**
     * PROVES: an offer's save whose answer was lost to a timeout while its page stands, on a copy that dies with the
     * session, and whose push lands at the server after the settle sync, is told once, as saved: the server applied the
     * made password once, with no conflict mark; the waiting line is said once, at the lost answer; a second sync after
     * the settle tells nothing.
     *
     * RED TODAY: the offer saves through the queue. On a copy that dies with the session the put that got no answer is
     * taken out of the queue and the save answers Failed (ItemEngine.kt:4148-4155, :4160), so the page tells not saved;
     * the push then lands, and the vault holds the made password the person was told was not saved.
     *
     * GREEN: the lost answer is settled at the settle sync, by the server's word: the pull shows the login still at the
     * put's base revision, so the kept put is sent again, as first sent, under its change id; the server takes it and the
     * end is told once, as saved. The push that lands later is answered from the journal and applies nothing. A settle by
     * the pull alone would tell not saved here, before the push lands.
     */
    @Test
    fun anOfferSaveWhoseAnswerATimeoutLost_withItsPageStandingOnACopyThatDiesWithTheSession_landingAfterTheSettle_isToldOnceAsSaved() = scene {
        lateArrival(lockWhileOut = false, landsBeforeTheSettle = false)
    }

    /**
     * PROVES: as the scene before, with the push landing at the server before the settle sync: told once, as saved; the
     * waiting line said once, at the lost answer.
     *
     * RED TODAY: the same: the page tells not saved; the push lands, the settle sync brings the made password to this
     * device, and nothing more is told.
     *
     * GREEN: at the settle the pull brings the login holding the put's own envelope: the end is told once, as saved.
     */
    @Test
    fun anOfferSaveWhoseAnswerATimeoutLost_withItsPageStandingOnACopyThatDiesWithTheSession_landingBeforeTheSettle_isToldOnceAsSaved() = scene {
        lateArrival(lockWhileOut = false, landsBeforeTheSettle = true)
    }

    /**
     * PROVES: an offer's save whose answer was lost to a timeout while a lock came, on a copy kept at rest, and whose push
     * lands at the server after the settle sync, is told once, as saved, after the unlock: the server applied the made
     * password once, with no conflict mark; the waiting line is never said, since the vault closed; a second sync after
     * the settle tells nothing.
     *
     * RED TODAY: on a copy kept at rest the put stays in the queue (ItemEngine.kt:4156-4158), and the settle sync after the
     * unlock sends it and it is applied; the push that lands later is answered from the journal. Nothing tells the end:
     * the page went with the lock, and the lock noted nothing, since the queue held the put.
     *
     * GREEN: at the settle the pull shows the login still at the put's base revision, so the kept put is sent again under
     * its change id and taken: the end is told once, as saved, in the notice. A settle by the pull alone would tell not
     * saved here, before the push lands.
     */
    @Test
    fun anOfferSaveWhoseAnswerATimeoutLost_whileALockCameOnACopyKeptAtRest_landingAfterTheSettle_isToldOnceAsSaved() = scene {
        lateArrival(lockWhileOut = true, landsBeforeTheSettle = false)
    }

    /**
     * PROVES: as the scene before, with the push landing at the server before the settle sync: told once, as saved; the
     * waiting line never said.
     *
     * RED TODAY: the push lands; the settle sync sends the put the queue kept, which the server answers from its journal,
     * applying nothing; nothing tells the end.
     *
     * GREEN: at the settle the pull brings the login holding the put's own envelope: the end is told once, as saved.
     */
    @Test
    fun anOfferSaveWhoseAnswerATimeoutLost_whileALockCameOnACopyKeptAtRest_landingBeforeTheSettle_isToldOnceAsSaved() = scene {
        lateArrival(lockWhileOut = true, landsBeforeTheSettle = true)
    }
}

/** The key of the page's one telling. */
private const val PAGE_KEY = "the page"

/** The points of a scene. */
private const val AT_LOST_ANSWER = "the lost answer, the page standing"
private const val AT_UNLOCK = "the unlock"
private const val AT_LATE = "the late arrival"
private const val AT_SETTLE = "the settle sync"
private const val AT_FIRST_AFTER = "a first sync after the settle"
private const val AT_SECOND_AFTER = "a second sync after the settle"

/** The made password, as [holding] says it. */
private const val MADE = "the made password"

/** What a password read from the server or from this device's copy is, said without its value. */
private fun holding(password: String?, made: String): String = when (password) {
    made -> MADE
    OLD_PASSWORD -> "the old password"
    null -> "no password"
    else -> "another password"
}
