package io.silencelen.andvari.server

import io.ktor.client.statement.bodyAsText
import io.ktor.utils.io.ByteReadChannel
import kotlinx.coroutines.runBlocking
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Sending a file again (the same id, the same bytes, the same item) is answered with the stored file and never
 * shortens its life: a file nothing names gets a fresh day from the new upload, as a device that uploads again within
 * half a day expects (spec 03 section 5). An upload bound to a deleted item meets the kept file: it is answered
 * with it, the bytes on disk stay the same, and no row is ever left without its file.
 */
class FileKeepReuploadTest {
    private val hour = Clock.HOUR_MS
    private val day = Clock.DAY_MS

    @Test
    fun sendingANeverNamedFileAgain_givesItAFreshDay() = fileKeepTest {
        val me = member("me@example.com")
        val pv = me.personalVaultId
        val x = uuid()
        val f = send(me, pv, x, 40)
        later(13 * hour)
        val again = c.upload(me.token, f.id, pv, x, f.bytes)
        assertEquals(200, again.status.value, "the same file again is answered with the stored one: ${again.bodyAsText()}")
        later(12 * hour); sweep()
        assertKept(f, "25 hours after the first upload, 12 hours after it was sent again")
        later(13 * hour); sweep()
        assertGone(f, "25 hours after it was sent again, never named")
        assertEveryRowHasItsFile("after the sweeps")
    }

    @Test
    fun sendingAReleasedFileAgain_neverShortensItsLife() = fileKeepTest {
        val me = member("me@example.com")
        val pv = me.personalVaultId
        val x = uuid()
        val f = send(me, pv, x, 41)
        val namedRev = put(me, pv, x, listOf(f), base = 0).newItemRev!!
        later(2 * day)
        delete(me, pv, x, namedRev)
        deleteForever(me, x)
        later(hour); sweep()
        assertKept(f, "an hour after delete forever released it")

        later(19 * hour)
        val again = c.upload(me.token, f.id, pv, x, f.bytes)
        assertEquals(200, again.status.value, "the same file again: ${again.bodyAsText()}")
        later(5 * hour); sweep()
        assertKept(f, "25 hours after its release, 5 hours after it was sent again")
        later(20 * hour); sweep()
        assertGone(f, "25 hours after it was sent again")
        assertEveryRowHasItsFile("after the sweeps")
    }

    @Test
    fun anUploadBoundToADeletedItem_meetsTheKeptFile_andNoRowIsLeftWithoutItsFile() = fileKeepTest {
        val alice = member("alice@example.com")
        val bob = member("bob@example.com")
        val v = sharedVault(alice, bob)
        val x = uuid()
        val f = send(alice, v.vaultId, x, 42)
        val namedRev = put(alice, v.vaultId, x, listOf(f), base = 0).newItemRev!!
        later(2 * day)
        delete(bob, v.vaultId, x, namedRev)
        assertKept(f, "right after the delete")

        // Alice's device sends the file again, bound to the item it does not know is deleted.
        val again = c.upload(alice.token, f.id, v.vaultId, x, f.bytes)
        assertEquals(200, again.status.value, "the same file again, bound to the deleted item: ${again.bodyAsText()}")
        assertKept(f, "after it was sent again")
        assertEveryRowHasItsFile("after it was sent again")
        assertDownloads(bob, f, "the kept file, for a member")

        // Other bytes under the kept id are refused, and the stored bytes stay.
        val other = c.upload(alice.token, f.id, v.vaultId, x, attachmentBytes(64, 43))
        assertEquals(400, other.status.value, other.bodyAsText())
        assertEquals("attachment_id_taken", other.errorCode())
        later(grace + hour); sweep()
        assertKept(f, "a day later, the tombstone names it")
        assertDownloads(alice, f, "the kept file is unchanged")
        assertEveryRowHasItsFile("after the sweep")
    }

    /**
     * The sweep removes a released file while a device sends the same file again. Whatever the order, no stored row is
     * left without its file: at the race point, right before the file leaves the disk, the upload sent then either waits
     * for the removal to finish (and is then stored whole) or was never seen by it. The upload is given two seconds to
     * land inside the race point; a removal that holds the store's lock makes it wait instead.
     */
    @Test
    fun aFileSentAgainWhileTheSweepRemovesIt_neverLeavesARowWithoutItsFile() = fileKeepTest {
        val me = member("me@example.com")
        val pv = me.personalVaultId
        val x = uuid()
        val f = send(me, pv, x, 44)
        val namedRev = put(me, pv, x, listOf(f), base = 0).newItemRev!!
        delete(me, pv, x, namedRev)
        deleteForever(me, x)
        later(grace + hour)

        val fired = AtomicBoolean(false)
        val sent = AtomicReference<Result<Any>?>(null)
        val racer = AtomicReference<Thread?>(null)
        s.raceHook = { point ->
            if (point == FileKeepSeam.fileRemovalRacePoint && fired.compareAndSet(false, true)) {
                val t = Thread {
                    sent.set(runCatching { runBlocking { s.attachments.store(me.userId, f.id, x, pv, ByteReadChannel(f.bytes), f.bytes.size.toLong()) } })
                }
                racer.set(t)
                t.start()
                t.join(2_000)
            }
        }
        try {
            sweep()
        } finally {
            s.raceHook = null
        }
        racer.get()?.join(10_000)
        assertTrue(fired.get(), "the sweep passes the race point right before a released file leaves the disk")
        assertTrue(sent.get()?.isSuccess == true, "the file sent again at that moment is taken: ${sent.get()}")
        assertEveryRowHasItsFile("after the race")
        if (stored(f)) assertDownloads(me, f, "the file sent again during the sweep")
    }
}
