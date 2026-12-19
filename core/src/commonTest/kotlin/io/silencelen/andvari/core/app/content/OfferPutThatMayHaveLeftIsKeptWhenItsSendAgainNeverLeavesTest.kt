package io.silencelen.andvari.core.app.content

import io.silencelen.andvari.core.app.content.EditorDraftBed.Companion.NAME
import io.silencelen.andvari.core.app.content.EditorDraftBed.Companion.OLD_PASSWORD
import io.silencelen.andvari.core.app.content.EditorDraftBed.Companion.bounded
import io.silencelen.andvari.core.app.content.EditorDraftBed.Companion.takeNewPasswordOffer
import io.silencelen.andvari.core.app.content.OfferLateAnswerSeam.Meaning
import io.silencelen.andvari.core.model.wire.MutationOp
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * The weak-password offer's save whose first send may have left, when the next sync reaches the server but nothing it
 * sends leaves this device, on the bed of this set ([EditorDraftBed], the copy kept at rest). What the content tells is
 * read through [OfferLateAnswerSeam], and the put it keeps through [OfferSaveSettleSeam].
 */
class OfferPutThatMayHaveLeftIsKeptWhenItsSendAgainNeverLeavesTest {
    /**
     * What the content tells of the offer's save of [NAME], its ends and the line that says it still waits, read after
     * each step: each telling is counted once, by its key.
     */
    private class Tellings(private val b: EditorDraftBed) {
        private val seen = HashSet<String>()
        private val steps = ArrayList<String>()

        /** The tellings since the last read, read after [step]. */
        fun at(step: String): List<Meaning> {
            val ends = OfferLateAnswerSeam.notices(b.c.state, NAME).map { "end ${it.key}" to it.meaning }
            val waiting = OfferLateAnswerSeam.waitingTold(b.c.state, NAME).map { "waiting ${it.key}" to it.meaning }
            val fresh = (ends + waiting).filter { seen.add(it.first) }.map { it.second }
            steps += "$step: $fresh"
            return fresh
        }

        override fun toString(): String = steps.joinToString("; ")
    }

    /**
     * PROVES: an offer's put whose first send got no answer that says it never left, so it may have reached the server,
     * waits through a sync whose pull reaches the server but whose every push meets no connection (an answer that says
     * the request never left this device): the sync tells nothing, the save is never told not saved, and the content
     * keeps its put as sent, under its change id, for the next sync; the login on the server keeps its password. Only
     * the offer's first send of a put may end its save as not saved on such an answer: a put sent again only waits.
     *
     * GREEN TODAY: nothing sends a kept put again yet, so the sync sends nothing of it, and nothing ends a save whose
     * first send may have left. [OfferSaveSettleSeam.keptChangeId] is a placeholder: it reads nothing yet.
     *
     * STAYS GREEN: the settle finds the login still at the put's base and sends the kept put again; the answer says the
     * request never left, which for a put sent again only says to try again at the next sync: the record stays, as
     * sent, and nothing is told.
     */
    @Test
    fun anOfferPutThatMayHaveLeft_whoseSendAgainMeetsNoConnection_staysKeptAndUntold_andIsNeverToldNotSaved() = bounded {
        val b = EditorDraftBed(durable = true)
        val login = b.serveLogin()
        var sends = 0
        b.r.server.hold = { route -> if (route == "push") sends++ }
        b.r.server.offline = true
        val (_, answer) = takeNewPasswordOffer(b.c, login)
        b.r.server.offline = false
        b.r.server.hold = null
        assertTrue(sends > 0, "bed: the offer's put was sent, and got no answer that says it never left ($answer)")
        assertEquals(OLD_PASSWORD, b.serverDoc(login).login?.password, "bed: the server never took the offer's put")

        val told = Tellings(b)
        assertEquals(emptyList(), told.at("the offer's save, its answer lost ($answer)").filter { it == Meaning.NOT_SAVED }, "a save whose first send may have left was told not saved: $told")
        val kept = assertNotNull(OfferSaveSettleSeam.keptChangeId(b.c, login), "bed: the content keeps the offer's put as sent, under its change id")

        val pulls = b.r.server.syncs
        var pushesTried = 0
        b.r.server.hold = { route ->
            if (route == "push") pushesTried++
            b.r.server.noConnection = route == "push"
        }
        val handedBefore = b.r.server.pushesHanded.size
        val sync = b.c.syncQuietly()
        assertTrue(b.r.server.syncs > pulls, "bed: the sync's pull reached the server ($sync)")
        assertTrue(pushesTried >= 1, "the sync sends the kept put again (change id $kept): $pushesTried push(es) were tried; told: $told")
        assertEquals(emptyList(), told.at("a sync whose $pushesTried push(es) met no connection ($sync)"), "the sync tells nothing while the put waits: $told")
        assertEquals(kept, OfferSaveSettleSeam.keptChangeId(b.c, login), "the content keeps the put as sent, under its change id, after a sync whose $pushesTried push(es) met no connection: it is never dropped; told: $told")
        assertEquals(OLD_PASSWORD, b.serverDoc(login).login?.password, "the login keeps its password: nothing of the offer's put left this device")
        assertEquals(listOf(kept), b.r.server.pushesHanded.drop(handedBefore).flatten().filter { it.itemId == login && it.op == MutationOp.PUT }.map { it.mutationId }.distinct(), "the put sent again is the kept one: told: $told")
    }
}
