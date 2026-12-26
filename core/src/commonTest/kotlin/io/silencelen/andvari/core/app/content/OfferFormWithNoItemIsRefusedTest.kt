package io.silencelen.andvari.core.app.content

import io.silencelen.andvari.core.app.ActionResult
import io.silencelen.andvari.core.app.LoginInput
import io.silencelen.andvari.core.app.content.EditorDraftBed.Companion.SITE
import io.silencelen.andvari.core.app.content.EditorDraftBed.Companion.USERNAME
import io.silencelen.andvari.core.app.content.EditorDraftBed.Companion.bounded
import io.silencelen.andvari.core.app.fromOffer
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * The offer's form ([fromOffer]) saves a new password over a login the vault already holds: its save is sent first and
 * its end is kept by that login's id. A form so marked with no item to save over is refused by
 * [VaultContent.saveLogin] before anything is sent: no put reaches the server, nothing waits to be sent later, and the
 * server holds no new login.
 */
class OfferFormWithNoItemIsRefusedTest {
    @Test
    fun anOfferFormWithNoItem_isRefused_andNothingOfItReachesTheServer() = bounded {
        val b = EditorDraftBed(durable = true)
        b.serveLogin()
        val rowsBefore = b.r.server.itemRows.keys.toSet()
        val putsBefore = b.r.server.pushes.flatten().size

        val form = LoginInput(
            name = "Shop", username = USERNAME, password = "Made-p1", uris = listOf(SITE), notes = "", totp = "", favorite = false,
        ).fromOffer()
        val answer = b.c.saveLogin(null, form, null)

        assertTrue(answer is ActionResult.Failed, "saveLogin took an offer form with no item; it answered $answer")
        assertEquals(putsBefore, b.r.server.pushes.flatten().size, "the refused form's put was sent to the server")
        assertEquals(ActionResult.Ok, b.c.syncQuietly(), "bed: a sync after the refusal")
        assertEquals(putsBefore, b.r.server.pushes.flatten().size, "the refused form's put was sent at the sync after it")
        assertEquals(rowsBefore, b.r.server.itemRows.keys.toSet(), "the server holds a login the refused form made")
        assertEquals(0, b.c.keptSavesWaiting(), "the refused form was kept")
    }
}
