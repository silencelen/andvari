package io.silencelen.andvari.core.app.content

import io.silencelen.andvari.core.app.ActionResult
import io.silencelen.andvari.core.app.content.EditorDraftBed.Companion.NAME
import io.silencelen.andvari.core.app.content.EditorDraftBed.Companion.OLD_PASSWORD
import io.silencelen.andvari.core.app.content.EditorDraftBed.Companion.bounded
import io.silencelen.andvari.core.app.content.EditorDraftBed.Companion.takeNewPasswordOffer
import io.silencelen.andvari.core.app.content.OfferSaveEndSeam.End
import io.silencelen.andvari.core.model.wire.MutationOp
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * The weak-password offer's save whose answer was lost, when this device's id is unknown (null) at its send, at the
 * next sync that reaches the server, or at both, on the bed of this set ([EditorDraftBed], the copy kept at rest). Each
 * case sets the engine's device id itself, through its sendDevice, before the send and again before that sync; none
 * takes the bed's. The ends are read through [OfferSaveEndSeam], and the put the content keeps through
 * [OfferSaveSettleSeam].
 *
 * The server keys a change by the device id and the change id together. With an unknown id on either side, the kept
 * put's or the session's, nothing shows that the put would be sent again under the id it was first sent under, so it
 * could be applied a second time: the put is never sent again, and its end is told once, as unknown.
 */
class OfferPutIsNeverSentAgainUnderAnUnknownDeviceIdTest {
    /** A device id this session holds, where a case gives it one. */
    private val anId = "a-phone"

    /**
     * The ends the content tells of the offer's save of [NAME], read after each step: each telling is counted once, by
     * its key.
     */
    private class Ends(private val b: EditorDraftBed) {
        private val seen = HashSet<String>()
        private val steps = ArrayList<String>()

        /** The ends told since the last read, read after [step]. */
        fun at(step: String): List<End> {
            val fresh = OfferSaveEndSeam.told(b.c.state, NAME).filter { seen.add(it.key) }.map { it.end }
            steps += "$step: $fresh"
            return fresh
        }

        override fun toString(): String = steps.joinToString("; ")
    }

    /** The change ids of the puts of [itemId] the server read since its push log held [from] pushes. */
    private fun EditorDraftBed.putsRead(itemId: String, from: Int): List<String> =
        r.server.pushes.drop(from).flatten().filter { it.itemId == itemId && it.op == MutationOp.PUT }.map { it.mutationId }

    /**
     * PROVES: an offer's put whose first send got no answer, so it may have reached the server, is never sent again
     * when this device had no id at that send and still has none at the next sync: two unknown ids are not the same id.
     * The first sync that reaches the server again sends nothing of it, and tells the end once, as unknown; a second
     * sync sends nothing and tells nothing more.
     *
     * THE RULE NOW: the settle reads a null id on either side, the kept put's or the session's, as unsettled for
     * good, so the first sync with the server back sends nothing of the put again.
     *
     * GREEN: a null id on either side reads as unsettled for good: the settle sends nothing, and tells the end as
     * unknown, once.
     */
    @Test
    fun anOfferPutThatMayHaveLeft_sentWithNoDeviceId_isNotSentAgainWhileThisSessionStillHasNoDeviceId_andEndsUnknownOnce() = bounded {
        val b = EditorDraftBed(durable = true)
        b.r.engine.sendDevice = null
        val login = b.serveLogin()
        var sends = 0
        var idAtSend = b.r.engine.sendDevice
        b.r.server.hold = { route -> if (route == "push") { sends++; idAtSend = b.r.engine.sendDevice } }
        b.r.server.offline = true
        val (_, answer) = takeNewPasswordOffer(b.c, login)
        b.r.server.offline = false
        b.r.server.hold = null
        assertTrue(sends > 0, "bed: the offer's put was sent while the server was out of reach ($answer)")
        assertEquals(null, idAtSend?.invoke(), "bed: the offer's put was sent with no device id")
        assertEquals(OLD_PASSWORD, b.serverDoc(login).login?.password, "bed: the offer's put got no answer, and the server never took it ($answer)")
        assertNotNull(OfferSaveSettleSeam.keptChangeId(b.c, login), "bed: the content keeps the offer's put, as it was sent, its end not told")

        b.r.engine.sendDevice = null
        val ends = Ends(b)
        val pushesBefore = b.r.server.pushes.size
        assertEquals(ActionResult.Ok, b.c.syncQuietly(), "bed: the first sync with the server back, this session still with no device id")
        val first = ends.at("the first sync with the server back")
        assertEquals(emptyList(), b.putsRead(login, pushesBefore), "the first sync sends nothing of the offer's put, sent with no device id, to a session that has none either; told: $ends")
        assertEquals(listOf(End.MAY_HAVE_BEEN_SAVED), first, "the first sync with the server back tells the end once, as unknown: $ends")

        assertEquals(ActionResult.Ok, b.c.syncQuietly(), "bed: a second sync")
        assertEquals(emptyList(), ends.at("a second sync"), "a second sync tells nothing more: $ends")
        assertEquals(emptyList(), b.putsRead(login, pushesBefore), "nor does a second sync send anything of the offer's put: $ends")
    }

    /**
     * PROVES: an offer's put whose first send got no answer, sent when this device had no id, is never sent again once
     * the session has taken an id before the next sync: an unknown id at the send is never read as the session's id.
     * The first sync that reaches the server again sends nothing of it, and tells the end once, as unknown; a second
     * sync sends nothing and tells nothing more.
     */
    @Test
    fun anOfferPutThatMayHaveLeft_sentWithNoDeviceId_isNotSentAgainOnceThisSessionHasADeviceId_andEndsUnknownOnce() = bounded {
        val b = EditorDraftBed(durable = true)
        b.r.engine.sendDevice = null
        val login = b.serveLogin()
        var sends = 0
        var idAtSend = b.r.engine.sendDevice
        b.r.server.hold = { route -> if (route == "push") { sends++; idAtSend = b.r.engine.sendDevice } }
        b.r.server.offline = true
        val (_, answer) = takeNewPasswordOffer(b.c, login)
        b.r.server.offline = false
        b.r.server.hold = null
        assertTrue(sends > 0, "bed: the offer's put was sent while the server was out of reach ($answer)")
        assertEquals(null, idAtSend?.invoke(), "bed: the offer's put was sent with no device id")
        assertEquals(OLD_PASSWORD, b.serverDoc(login).login?.password, "bed: the offer's put got no answer, and the server never took it ($answer)")
        assertNotNull(OfferSaveSettleSeam.keptChangeId(b.c, login), "bed: the content keeps the offer's put, as it was sent, its end not told")

        b.r.engine.sendDevice = { anId }
        val ends = Ends(b)
        val pushesBefore = b.r.server.pushes.size
        assertEquals(ActionResult.Ok, b.c.syncQuietly(), "bed: the first sync with the server back, this session now with the device id $anId")
        val first = ends.at("the first sync with the server back")
        assertEquals(emptyList(), b.putsRead(login, pushesBefore), "the first sync sends nothing of the offer's put, sent with no device id, to a session that now has one; told: $ends")
        assertEquals(listOf(End.MAY_HAVE_BEEN_SAVED), first, "the first sync with the server back tells the end once, as unknown: $ends")

        assertEquals(ActionResult.Ok, b.c.syncQuietly(), "bed: a second sync")
        assertEquals(emptyList(), ends.at("a second sync"), "a second sync tells nothing more: $ends")
        assertEquals(emptyList(), b.putsRead(login, pushesBefore), "nor does a second sync send anything of the offer's put: $ends")
    }

    /**
     * PROVES: an offer's put whose first send got no answer, sent under this device's id, is never sent again once the
     * session has no id at the next sync: the session's unknown id is never read as the id the put was sent under. The
     * first sync that reaches the server again sends nothing of it, and tells the end once, as unknown; a second sync
     * sends nothing and tells nothing more.
     */
    @Test
    fun anOfferPutThatMayHaveLeft_sentUnderADeviceId_isNotSentAgainOnceThisSessionHasNoDeviceId_andEndsUnknownOnce() = bounded {
        val b = EditorDraftBed(durable = true)
        b.r.engine.sendDevice = { anId }
        val login = b.serveLogin()
        var sends = 0
        var idAtSend = b.r.engine.sendDevice
        b.r.server.hold = { route -> if (route == "push") { sends++; idAtSend = b.r.engine.sendDevice } }
        b.r.server.offline = true
        val (_, answer) = takeNewPasswordOffer(b.c, login)
        b.r.server.offline = false
        b.r.server.hold = null
        assertTrue(sends > 0, "bed: the offer's put was sent while the server was out of reach ($answer)")
        assertEquals(anId, idAtSend?.invoke(), "bed: the offer's put was sent under the device id $anId")
        assertEquals(OLD_PASSWORD, b.serverDoc(login).login?.password, "bed: the offer's put got no answer, and the server never took it ($answer)")
        assertNotNull(OfferSaveSettleSeam.keptChangeId(b.c, login), "bed: the content keeps the offer's put, as it was sent, its end not told")

        b.r.engine.sendDevice = null
        val ends = Ends(b)
        val pushesBefore = b.r.server.pushes.size
        assertEquals(ActionResult.Ok, b.c.syncQuietly(), "bed: the first sync with the server back, this session now with no device id")
        val first = ends.at("the first sync with the server back")
        assertEquals(emptyList(), b.putsRead(login, pushesBefore), "the first sync sends nothing of the offer's put, sent under the device id $anId, to a session that now has none; told: $ends")
        assertEquals(listOf(End.MAY_HAVE_BEEN_SAVED), first, "the first sync with the server back tells the end once, as unknown: $ends")

        assertEquals(ActionResult.Ok, b.c.syncQuietly(), "bed: a second sync")
        assertEquals(emptyList(), ends.at("a second sync"), "a second sync tells nothing more: $ends")
        assertEquals(emptyList(), b.putsRead(login, pushesBefore), "nor does a second sync send anything of the offer's put: $ends")
    }
}
