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
import kotlin.test.assertTrue

/**
 * The weak-password offer's save whose answer was lost, when this device's id changes before the next sync reaches
 * the server, on the bed of this set ([EditorDraftBed], the copy kept at rest). The ends are read through
 * [OfferSaveEndSeam], and the device id is changed through [OfferSaveSettleSeam].
 */
class OfferPutSentUnderAFormerDeviceIdEndsUnknownOnceTest {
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
     * once this device's id has changed since that send: the first sync that reaches the server again sends nothing of
     * it, and tells the end once, as unknown; a second sync sends nothing and tells nothing more.
     *
     * RED TODAY: the settle is not built: the first sync with the server back tells no end of the save. The device id's
     * change is a placeholder too: [OfferSaveSettleSeam.takeAnotherDeviceId] changes nothing yet.
     *
     * GREEN: the settle finds the login still at the put's base, but the put was sent under a device id this session no
     * longer has. The server keys a change by the device id and the change id together, so the change sent again under
     * another id could be applied a second time: the settle sends nothing, and tells the end as unknown, once.
     */
    @Test
    fun anOfferPutThatMayHaveLeft_sentUnderADeviceIdThatChangesBeforeTheNextSync_isNotSentAgain_andEndsUnknownOnceTheServerIsHeardAgain() = bounded {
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

        val ends = Ends(b)
        assertEquals(emptyList(), ends.at("the offer's save, its answer lost ($answer)"), "an end was told before this device heard from the server again: $ends")

        OfferSaveSettleSeam.takeAnotherDeviceId(b)
        val pushesBefore = b.r.server.pushes.size
        assertEquals(ActionResult.Ok, b.c.syncQuietly(), "bed: the first sync with the server back")
        val first = ends.at("the first sync with the server back")
        assertEquals(emptyList(), b.putsRead(login, pushesBefore), "the first sync sends nothing of the offer's put, sent under a device id this session no longer has; told: $ends")
        assertEquals(listOf(End.MAY_HAVE_BEEN_SAVED), first, "the first sync with the server back tells the end once, as unknown: $ends")

        assertEquals(ActionResult.Ok, b.c.syncQuietly(), "bed: a second sync")
        assertEquals(emptyList(), ends.at("a second sync"), "a second sync tells nothing more: $ends")
        assertEquals(emptyList(), b.putsRead(login, pushesBefore), "nor does a second sync send anything of the offer's put: $ends")
    }
}
