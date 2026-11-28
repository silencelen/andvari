package io.silencelen.andvari.core.app.content

import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertNull

/**
 * The stand-in content answers an attached file as the engine does on a copy stopped at a jump of the server's change
 * counter: the halted item engine fetches no file from that server, so the read says the stopped server's line and
 * hands no bytes. The same file on the copy before the stop is read.
 */
class FakeRestoredStopAttachmentTest {
    @Test
    fun aStoppedCopysAttachedFileIsNotRead() = runBlocking<Unit> {
        val c = FakeVaultContent()
        val itemId = c.seedLogin(FakeVaultContent.PERSONAL_VAULT_ID, "Bank", "me", "pw", "https://bank.example")
        val fileId = c.seedAttachment(itemId, "a.bin", byteArrayOf(1, 2, 3))

        val before = c.readAttachment(itemId, fileId)
        assertNull(before.error, "not stopped: read")
        assertContentEquals(byteArrayOf(1, 2, 3), before.bytes)

        c.stopAtJump()
        val after = c.readAttachment(itemId, fileId)
        assertEquals(ContentCopy.SERVER_STOPPED, after.error, "stopped: the stopped server's line")
        assertNull(after.bytes, "and no bytes")
    }
}
