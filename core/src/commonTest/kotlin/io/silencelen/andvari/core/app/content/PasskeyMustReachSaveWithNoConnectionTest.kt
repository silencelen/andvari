package io.silencelen.andvari.core.app.content

import io.silencelen.andvari.core.app.ActionResult
import io.silencelen.andvari.core.app.content.EditorDraftBed.Companion.bounded
import io.silencelen.andvari.core.client.PasskeyRecord
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * A passkey's save that must reach the server ([VaultContent.savePasskey] with mustReachServer) is sent first, as the
 * weak-password offer's is, but only the offer's end reads whether a request that got no answer never left this device.
 * With no connection to the server (the request never left), the passkey's save ends as it does for any request that
 * got no answer: it fails with the offline line, nothing of it reaches the server, nothing waits to be sent later, and
 * the server's login stays as it was.
 */
class PasskeyMustReachSaveWithNoConnectionTest {
    private val handle = "dXNlcjE"

    private fun record(id: String, rpId: String) = PasskeyRecord(
        credentialId = id, rpId = rpId, rpName = "Bank", userHandle = handle, userName = "ana@example.com",
        userDisplayName = "Ana", alg = -7, privateKey = "S0VZMQ", createdAt = 1_000L,
    )

    @Test
    fun aMustReachSaveOfANewPasskeyLogin_withNoConnection_failsWithTheOfflineLine_andNothingOfItLandsLater() = bounded {
        val b = EditorDraftBed(durable = true)
        b.serveLogin()
        val rowsBefore = b.r.server.itemRows.keys.toSet()
        val putsBefore = b.r.server.pushes.flatten().size

        b.r.server.noConnection = true
        val answer = b.c.savePasskey(record("Y3JlZDE", "shop.example.com"), null, mustReachServer = true)
        b.r.server.noConnection = false

        assertEquals(ActionResult.Failed(ContentCopy.SAVE_FAILED_OFFLINE), answer, "the save's answer")
        assertEquals(putsBefore, b.r.server.pushes.flatten().size, "a put of the save reached the server")
        assertEquals(ActionResult.Ok, b.c.syncQuietly(), "bed: a sync with the server back")
        assertEquals(putsBefore, b.r.server.pushes.flatten().size, "a put of the save was sent at the next sync")
        assertEquals(rowsBefore, b.r.server.itemRows.keys.toSet(), "the server holds a login of the save")
        assertEquals(0, b.c.keptSavesWaiting(), "a save was kept")
    }

    @Test
    fun aMustReachSaveOverAHeldPasskeyLogin_withNoConnection_failsWithTheOfflineLine_andTheLoginKeepsItsPasskey() = bounded {
        val b = EditorDraftBed(durable = true)
        val login = b.serveLogin(passkey = record("Y3JlZDE", "bank.example.com"))
        val putsBefore = b.r.server.pushes.flatten().size

        b.r.server.noConnection = true
        val answer = b.c.savePasskey(record("Y3JlZDI", "bank.example.com"), null, mustReachServer = true)
        b.r.server.noConnection = false

        assertEquals(ActionResult.Failed(ContentCopy.SAVE_FAILED_OFFLINE), answer, "the save's answer")
        assertEquals(putsBefore, b.r.server.pushes.flatten().size, "a put of the save reached the server")
        assertEquals(ActionResult.Ok, b.c.syncQuietly(), "bed: a sync with the server back")
        assertEquals(putsBefore, b.r.server.pushes.flatten().size, "a put of the save was sent at the next sync")
        assertEquals("Y3JlZDE", b.serverDoc(login).login?.passkey?.credentialId, "the server's login holds another passkey")
        assertEquals(0, b.c.keptSavesWaiting(), "a save was kept")
    }
}
