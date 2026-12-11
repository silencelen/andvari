package io.silencelen.andvari.server

import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpMethod
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * A delete keeps the item's files (spec 03 sections 5 and 5.1): the tombstone names them, so their rows and files stay
 * until the tombstone itself is purged ("Delete forever", emptying the trash) or removed by the janitor's cleanup.
 * An edit made offline before the device learned of the delete still names those files, and edit beats delete: it is
 * stored, never rejected and dropped, and the files download. A restore from the trash brings the files back.
 */
class FileKeepDeleteTest {
    private val hour = Clock.HOUR_MS
    private val day = Clock.DAY_MS

    @Test
    fun aDeleteKeepsTheFiles_andAnOfflineEditNamingThemBringsTheItemBackWithThem() = fileKeepTest {
        val alice = member("alice@example.com")
        val bob = member("bob@example.com")
        val eve = member("eve@example.com")
        val v = sharedVault(alice, bob)
        val x = uuid()
        val f = send(alice, v.vaultId, x, 7)
        val namedRev = put(alice, v.vaultId, x, listOf(f), base = 0, blob = "T2xk").newItemRev!!
        later(2 * day)

        // Bob deletes the item; Alice's other device, offline, still has it at namedRev.
        delete(bob, v.vaultId, x, namedRev)
        assertKept(f, "right after the delete")
        later(hour); sweep()
        assertKept(f, "an hour after the delete, the tombstone names it")
        later(grace); sweep()
        assertKept(f, "25 hours after the delete, the tombstone names it")

        // Someone outside the vault cannot take the kept id for a file of their own.
        val taken = c.upload(eve.token, f.id, eve.personalVaultId, uuid(), attachmentBytes(64, 9))
        assertEquals(403, taken.status.value, taken.bodyAsText())
        assertEquals("no_grant", taken.errorCode())

        // The offline edit arrives, naming the file: edit beats delete.
        val edit = put(alice, v.vaultId, x, listOf(f), base = namedRev, blob = "TmV3")
        assertTrue(edit.status == "applied" || edit.status == "conflict", "edit beats delete, never rejected: ${edit.status} ${edit.reason}")
        val row = item(x)!!
        assertEquals(false, row.deleted, "the item is back")
        assertEquals("TmV3", row.blob, "with the offline edit")
        assertEquals(listOf(f.id), row.attachmentIds, "naming its file")
        later(grace + hour); sweep()
        assertDownloads(alice, f, "after the edit brought the item back")
        assertDownloads(bob, f, "after the edit brought the item back, the co-member")
        assertEveryRowHasItsFile("after the revive")
    }

    @Test
    fun aRestoreFromTheTrashBringsTheFilesBack() = fileKeepTest {
        val me = member("me@example.com")
        val pv = me.personalVaultId
        val x = uuid()
        val fileA = send(me, pv, x, 10)
        val fileB = send(me, pv, x, 11, cipher = 200)
        val namedRev = put(me, pv, x, listOf(fileA, fileB), base = 0).newItemRev!!
        later(2 * day)
        delete(me, pv, x, namedRev)
        assertKept(fileA, "right after the delete")
        assertKept(fileB, "right after the delete")
        later(10 * day); sweep()
        assertKept(fileA, "ten days in the trash")
        assertKept(fileB, "ten days in the trash")

        val r = c.call(HttpMethod.Post, "/api/v1/items/$x/restore", fileKeepRestoreBody(listOf(fileA, fileB)), me.token)
        assertEquals(200, r.status.value, "the restore from the trash naming its files: ${r.bodyAsText()}")
        val row = item(x)!!
        assertEquals(false, row.deleted)
        assertEquals(listOf(fileA.id, fileB.id), row.attachmentIds)
        later(grace + hour); sweep()
        assertDownloads(me, fileA, "after the restore from the trash")
        assertDownloads(me, fileB, "after the restore from the trash")
        assertEveryRowHasItsFile("after the restore")
    }

    /** A file a deleted item named is kept while the tombstone stands, the last day before its cleanup included. */
    @Test
    fun theFilesStayUntilTheTombstoneCleanupIsDue() = fileKeepTest {
        val me = member("me@example.com")
        val pv = me.personalVaultId
        val x = uuid()
        val f = send(me, pv, x, 12)
        val namedRev = put(me, pv, x, listOf(f), base = 0).newItemRev!!
        delete(me, pv, x, namedRev)
        later(FileKeepSeam.tombstoneRetentionMs - day); sweep()
        FileKeepSeam.cleanTombstones(s, clock.now())
        assertTrue(item(x)?.deleted == true, "the tombstone is not due yet")
        sweep()
        assertKept(f, "a day before the tombstone's cleanup")
    }
}
