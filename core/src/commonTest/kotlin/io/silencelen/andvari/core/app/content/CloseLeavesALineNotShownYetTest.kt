package io.silencelen.andvari.core.app.content

import io.silencelen.andvari.core.app.ActionResult
import io.silencelen.andvari.core.app.AttachmentRules
import io.silencelen.andvari.core.app.LoginInput
import io.silencelen.andvari.core.client.items.ItemRig
import io.silencelen.andvari.core.crypto.KdfParams
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

/**
 * A Close puts away the notice that a screen shows ([VaultContent.dismissNotice]). A line said since the last state went
 * out is on no screen yet: a restore of an earlier version says that it left a file out, reads the item's history again,
 * and only then answers. The Close of the notice before it, pressed in between, leaves that line: nothing else tells it.
 * Over the real item engine.
 */
class CloseLeavesALineNotShownYetTest {
    private class Host(val r: ItemRig) : ContentHost {
        override fun wallMs(): Long = r.now
        override fun attachmentLimits() = AttachmentRules.limits(null, null)
        override fun origin(): String = "https://vault.example.com"
        override fun userId(): String = r.userId
        override fun accountId(): String = "0123456789abcdef0123456789abcdef"
        override fun backupKdfParams(): KdfParams? = null
    }

    /** What the restore says: the one file of the earlier version isn't on the server any more. */
    private val leftOut = assertNotNull(ContentCopy.restoreLeftOut(RestoreKind.VERSION, "Doc", 1, 1), "bed: there is a line for it")

    private fun login(password: String) = LoginInput("Doc", "me", password, listOf("https://example.com"), "", "", false)

    /** An open vault, the login in it, and the number of its earlier version, whose file the server no longer has. */
    private class Bed(val r: ItemRig, val c: EngineVaultContent, val itemId: String, val rev: Long) {
        fun notice(): String? = c.state.notice
    }

    /** The [Bed] with the login's history open and an older notice on show. */
    private suspend fun beforeTheRestore(): Bed {
        val r = ItemRig()
        r.server.echo = true
        val c = EngineVaultContent(r.engine, r.crypto, Host(r))
        c.openAttachmentDraft(null)
        assertEquals(ActionResult.Ok, c.addAttachment("scan.pdf", "scan".encodeToByteArray()), "bed: a file is added")
        assertEquals(ActionResult.Ok, c.saveLogin(null, login("pw"), null), "bed: the login is saved with it")
        val id = c.state.items.single().itemId
        val file = assertNotNull(c.itemDetail(id), "bed: the login is there").attachments.single().id
        c.openAttachmentDraft(id)
        c.removeAttachment(file)
        assertEquals(ActionResult.Ok, c.saveLogin(id, login("pw2"), null), "bed: and saved again without it")
        r.server.attachments.remove(file)
        assertEquals(ActionResult.Ok, c.openItemHistory(id), "bed: its history opens")
        val rev = assertNotNull(c.state.history, "bed: its history is open").versions.single().rev
        assertEquals(ActionResult.Ok, c.refresh(), "bed: a sync")
        assertEquals(ContentCopy.SYNCED, c.state.notice, "bed: an older notice is on show")
        return Bed(r, c, id, rev)
    }

    @Test
    fun theCloseOfTheNoticeBeforeItLeavesARestoresLineThatNoScreenHasShown() = runBlocking<Unit> {
        withTimeout(60_000) {
            val b = beforeTheRestore()
            val reading = CompletableDeferred<Unit>()
            val answered = CompletableDeferred<Unit>()
            var sent = false
            b.r.server.hold = { route ->
                if (route == "push") sent = true
                if (route == "versions" && sent && reading.complete(Unit)) answered.await()
            }
            val restore = async { b.c.restoreItemVersion(b.itemId, b.rev) }
            try {
                reading.await()
                assertEquals(ContentCopy.SYNCED, b.notice(), "bed: the version is restored and the history is read again, with the older notice still on show")

                b.c.dismissNotice()
                assertEquals(leftOut, b.notice(), "the older notice's Close leaves the line that a file was left out, and it comes up")
            } finally {
                // Also after a failed check: a restore can't be cancelled, and the test would wait for it without end.
                answered.complete(Unit)
            }
            assertEquals(ActionResult.Ok, restore.await(), "bed: the restore ends")
            assertEquals(leftOut, b.notice(), "it stands")
            assertEquals(1, b.c.state.restoreFilesLeftOut, "with the number of files it names")
            assertEquals(ActionResult.Ok, b.c.refresh(), "bed: a sync")
            assertEquals("$leftOut ${ContentCopy.SYNCED}", b.notice(), "the next line carries it: no screen has said yet that it was shown")

            b.c.dismissNotice()
            assertNull(b.notice(), "until its own Close")
        }
    }

    /** A line on show goes with its own Close, and no later line tells it again. */
    @Test
    fun aRestoresLineOnShowGoesWithItsOwnClose() = runBlocking<Unit> {
        withTimeout(60_000) {
            val b = beforeTheRestore()
            assertEquals(ActionResult.Ok, b.c.restoreItemVersion(b.itemId, b.rev), "bed: the version is restored")
            assertEquals(leftOut, b.notice(), "bed: its line is on show")

            b.c.dismissNotice()
            assertNull(b.notice(), "its Close puts it away")
            assertEquals(ActionResult.Ok, b.c.refresh(), "bed: a sync")
            assertEquals(ContentCopy.SYNCED, b.notice(), "and the next line doesn't carry it")
        }
    }

    @Test
    fun aCloseWithNothingSaidSinceLeavesNoNotice() = runBlocking<Unit> {
        withTimeout(60_000) {
            val b = beforeTheRestore()
            b.c.dismissNotice()
            assertNull(b.notice(), "the notice on show goes, and none comes up")
            b.c.dismissNotice()
            assertNull(b.notice(), "nor does a second press bring one")
        }
    }
}
