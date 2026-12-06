package io.silencelen.andvari.desktop.trust

import io.silencelen.andvari.core.app.PreCutoverStore
import io.silencelen.andvari.core.app.fake.FakeDesktopAppApi
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import java.io.File
import java.nio.file.Files
import java.sql.DriverManager
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The first start of this version and the earlier version's offline copy: a copy whose queue still holds changes that
 * had not synced (or whose queue cannot be counted) is moved aside whole, never deleted, and the person is told once
 * where; one with none is deleted, with no notice.
 */
class OldQueueKeptTest {
    private val root: File = Files.createTempDirectory("andvari-old-queue").toFile()
    private val user = File(root, "ns/0123456789abcdef/u1")
    private val kept = File(root, "kept-earlier-version")

    /**
     * An offline copy as the earlier version made it: plain SQLite in WAL mode, its `queue` and `held` tables as its
     * migrations made them (`staged` and `held` added by the second), [unsent] rows waiting (staged=0), [denied] rows
     * refused by the server and waiting for its verdict (staged=1), and one `held` row per entry of [parked] holding
     * that many changes taken out of the queue when their vault was removed.
     */
    private fun oldDb(at: File, unsent: Int, denied: Int = 0, parked: List<Int> = emptyList()): ByteArray {
        at.parentFile.mkdirs()
        DriverManager.getConnection("jdbc:sqlite:" + at.absolutePath).use { c ->
            c.createStatement().use { st ->
                st.execute("PRAGMA journal_mode=WAL")
                st.execute("CREATE TABLE kv(key TEXT PRIMARY KEY, value TEXT NOT NULL)")
                st.execute(
                    "CREATE TABLE queue(seq INTEGER PRIMARY KEY AUTOINCREMENT, mutationId TEXT NOT NULL UNIQUE, vaultId TEXT NOT NULL, json TEXT NOT NULL)",
                )
                st.execute("CREATE TABLE held(vaultId TEXT PRIMARY KEY, json TEXT NOT NULL, expungeAt INTEGER NOT NULL)")
                st.execute("CREATE TABLE consumed_delete_ids(deleteId TEXT PRIMARY KEY)")
                st.execute("CREATE TABLE transfer_seq(vaultId TEXT PRIMARY KEY, seq INTEGER NOT NULL)")
                st.execute("ALTER TABLE queue ADD COLUMN staged INTEGER NOT NULL DEFAULT 0")
                st.execute("PRAGMA user_version = 3")
            }
            c.prepareStatement("INSERT INTO held(vaultId,json,expungeAt) VALUES(?,?,0)").use { p ->
                parked.forEachIndexed { h, n ->
                    val changes = (0 until n).joinToString(",") { "{\"mutationId\":\"p$h-$it\",\"vaultId\":\"h$h\"}" }
                    p.setString(1, "h$h")
                    p.setString(
                        2,
                        "{\"vault\":{\"vaultId\":\"h$h\"},\"grant\":null,\"items\":[],\"reason\":\"removed\",\"verified\":true," +
                            "\"purgeAt\":null,\"deleteId\":null,\"parked\":[$changes],\"expungeAt\":0}",
                    )
                    p.executeUpdate()
                }
            }
            c.prepareStatement("INSERT INTO queue(mutationId,vaultId,json,staged) VALUES(?,?,?,?)").use { p ->
                for (i in 0 until unsent + denied) {
                    p.setString(1, "m$i")
                    p.setString(2, "v1")
                    p.setString(3, "{\"mutationId\":\"m$i\"}")
                    p.setInt(4, if (i < unsent) 0 else 1)
                    p.executeUpdate()
                }
            }
        }
        return at.readBytes()
    }

    private fun bytesOf(f: File): ByteArray {
        assertTrue(f.isFile, "${f.path} is there")
        return f.readBytes()
    }

    /** The app as it starts: the shared code's first-start wipe over [stores], and the window's model following it. */
    private fun started(stores: DesktopOldStores): Pair<FakeDesktopAppApi, TrustModel> {
        val api = FakeDesktopAppApi(stores)
        val m = TrustModel(api, CoroutineScope(Dispatchers.Unconfined), { 0L }, oldQueueKeptNow = { stores.kept })
        api.start()
        m.onSnapshot(api.snapshot)
        return api to m
    }

    private fun lineOf(m: TrustModel): UiText.Ph = assertIs<UiText.Ph>(oldQueueKeptLine(assertNotNull(m.oldQueueKept.value, "the notice is shown")))

    @Test
    fun twoUnsentChangesAreKeptByteForByteCountedAndTold() {
        val nsDb = oldDb(File(user, "vault-u1.db"), unsent = 2, denied = 1)
        val rootDb = oldDb(File(root, "vault-u2.db"), unsent = 0)

        val stores = DesktopOldStores(root)
        val (api, m) = started(stores)

        assertNull(api.snapshot.oldData, "the store is gone from where the old app kept it")
        assertFalse(File(user, "vault-u1.db").exists())
        assertFalse(File(root, "vault-u2.db").exists())
        assertContentEquals(nsDb, bytesOf(File(kept, "ns/0123456789abcdef/u1/vault-u1.db")), "kept byte for byte")
        assertContentEquals(rootDb, bytesOf(File(kept, "vault-u2.db")), "the whole copy goes with it")
        assertEquals(3, assertNotNull(stores.kept).unsent, "the refused row waits for a verdict, so it counts; the files are summed")

        val line = lineOf(m)
        assertEquals(Placeholder.OLD_QUEUE_KEPT_MANY, line.placeholder)
        assertEquals(listOf("3", kept.absolutePath), line.args, "the count and where the copy is")
        m.acknowledgeOldQueue()
        m.onSnapshot(api.snapshot)
        assertNull(m.oldQueueKept.value, "told once")
    }

    @Test
    fun noUnsentChangeIsDeletedAsBeforeWithNoNotice() {
        // A held vault whose parked list is empty holds no change.
        oldDb(File(user, "vault-u1.db"), unsent = 0, parked = listOf(0))
        oldDb(File(root, "vault-u2.db"), unsent = 0)

        val stores = DesktopOldStores(root)
        val (api, m) = started(stores)

        assertNull(api.snapshot.oldData)
        assertFalse(File(user, "vault-u1.db").exists())
        assertFalse(File(root, "vault-u2.db").exists())
        assertFalse(kept.exists(), "nothing kept")
        assertNull(stores.kept)
        assertNull(m.oldQueueKept.value, "no notice")
    }

    @Test
    fun anOldCopyThatCannotBeReadIsKeptAndTheNoticeSaysTheCountCannotBeTold() {
        val db = "not a database at all".toByteArray()
        val wal = "half a log".toByteArray()
        File(user, "vault-u1.db").apply { parentFile.mkdirs() }.writeBytes(db)
        File(user, "vault-u1.db-wal").writeBytes(wal)

        val stores = DesktopOldStores(root)
        val (api, m) = started(stores)

        assertNull(api.snapshot.oldData)
        assertFalse(File(user, "vault-u1.db").exists())
        assertContentEquals(db, bytesOf(File(kept, "ns/0123456789abcdef/u1/vault-u1.db")))
        assertContentEquals(wal, bytesOf(File(kept, "ns/0123456789abcdef/u1/vault-u1.db-wal")))
        assertNull(assertNotNull(stores.kept).unsent, "unknown, never none")
        val line = lineOf(m)
        assertEquals(Placeholder.OLD_QUEUE_KEPT_UNKNOWN, line.placeholder)
        assertEquals(kept.absolutePath, line.args[1])
    }

    @Test
    fun aMoveThatFailsMidwayLeavesEveryByteWhereItWasAndIsTriedAgain() {
        val nsDb = oldDb(File(user, "vault-u1.db"), unsent = 1)
        val rootDb = oldDb(File(root, "vault-u2.db"), unsent = 1)
        // Something already stands where the second file would go: its move fails after the first one's worked.
        val blocker = File(kept, "vault-u2.db").apply { parentFile.mkdirs() }
        blocker.writeText("in the way")

        val stores = DesktopOldStores(root)
        val (api, m) = started(stores)

        assertContentEquals(nsDb, bytesOf(File(user, "vault-u1.db")), "the first file is back where it was")
        assertContentEquals(rootDb, bytesOf(File(root, "vault-u2.db")))
        assertFalse(File(kept, "ns/0123456789abcdef/u1/vault-u1.db").exists())
        assertEquals("in the way", blocker.readText(), "nothing replaced")
        val left = assertNotNull(api.snapshot.oldData, "the store is reported as left, as a file that could not be deleted")
        assertEquals(listOf(PreCutoverStore.OFFLINE_CACHE), left.stores)
        assertNull(stores.kept)
        assertNull(m.oldQueueKept.value, "nothing was kept, so nothing is told")

        // Once the way is clear, the next try moves both.
        assertTrue(blocker.renameTo(File(root, "moved-out-of-the-way")))
        assertTrue(api.retryOldDataRemoval(left))
        assertNull(api.snapshot.oldData)
        assertContentEquals(nsDb, bytesOf(File(kept, "ns/0123456789abcdef/u1/vault-u1.db")))
        assertContentEquals(rootDb, bytesOf(File(kept, "vault-u2.db")))
        m.onSnapshot(api.snapshot)
        assertEquals(listOf("2", kept.absolutePath), lineOf(m).args)
    }

    @Test
    fun aChangeTheServerRefusedAndHasNotJudgedIsKeptAndCounted() {
        val db = oldDb(File(user, "vault-u1.db"), unsent = 0, denied = 1)

        val stores = DesktopOldStores(root)
        val (api, m) = started(stores)

        assertNull(api.snapshot.oldData)
        assertFalse(File(user, "vault-u1.db").exists())
        assertContentEquals(db, bytesOf(File(kept, "ns/0123456789abcdef/u1/vault-u1.db")), "kept, not deleted")
        assertEquals(1, assertNotNull(stores.kept).unsent)
        assertEquals(Placeholder.OLD_QUEUE_KEPT_ONE, lineOf(m).placeholder)
    }

    @Test
    fun changesParkedWithARemovedVaultAreKeptAndCounted() {
        val db = oldDb(File(user, "vault-u1.db"), unsent = 0, parked = listOf(2, 0))

        val stores = DesktopOldStores(root)
        val (api, m) = started(stores)

        assertNull(api.snapshot.oldData)
        assertFalse(File(user, "vault-u1.db").exists())
        assertContentEquals(db, bytesOf(File(kept, "ns/0123456789abcdef/u1/vault-u1.db")), "kept, not deleted")
        assertEquals(2, assertNotNull(stores.kept).unsent, "the parked changes are counted")
        assertEquals(listOf("2", kept.absolutePath), lineOf(m).args)
    }

    @Test
    fun aDatabaseWhoseLogAlreadyLiesInTheKeptFolderCannotBeCountedAndIsKept() {
        // An earlier start moved the log and ended before the database followed it.
        val db = oldDb(File(user, "vault-u1.db"), unsent = 0)
        val log = File(kept, "ns/0123456789abcdef/u1/vault-u1.db-wal").apply { parentFile.mkdirs() }
        log.writeText("a log moved earlier")

        val stores = DesktopOldStores(root)
        val (api, m) = started(stores)

        assertNull(api.snapshot.oldData)
        assertFalse(File(user, "vault-u1.db").exists())
        assertContentEquals(db, bytesOf(File(kept, "ns/0123456789abcdef/u1/vault-u1.db")), "joins its log, not deleted")
        assertEquals("a log moved earlier", log.readText())
        assertNull(assertNotNull(stores.kept).unsent, "unknown, never none")
        assertEquals(Placeholder.OLD_QUEUE_KEPT_UNKNOWN, lineOf(m).placeholder)
    }

    private class EndsHere : Error("the process ends here")

    @Test
    fun theDatabaseMovesBeforeTheFilesBesideItSoAnEndBetweenLosesNothing() {
        val db = File(user, "vault-u1.db").apply { parentFile.mkdirs() }.apply { writeText("db") }
        val wal = File(user, "vault-u1.db-wal").apply { writeText("wal") }
        val shm = File(user, "vault-u1.db-shm").apply { writeText("shm") }
        val moved = ArrayList<String>()
        val endsAfterOne = OldFileMove { from, to ->
            if (moved.size == 1) throw EndsHere()
            moved += from.name
            to.parentFile.mkdirs()
            from.renameTo(to)
        }

        // Listed with the files beside it first, as a folder listing may give them.
        assertFailsWith<EndsHere> { OldQueue.keep(listOf(wal, shm, db), root, kept, endsAfterOne) }
        assertEquals(listOf("vault-u1.db"), moved, "the database goes first")
        assertEquals("wal", wal.readText())
        assertEquals("shm", shm.readText())

        // The next start finds the files beside it with no database of their own and keeps them too.
        val stores = DesktopOldStores(root)
        val (api, _) = started(stores)
        assertNull(api.snapshot.oldData)
        assertEquals("db", File(kept, "ns/0123456789abcdef/u1/vault-u1.db").readText())
        assertEquals("wal", File(kept, "ns/0123456789abcdef/u1/vault-u1.db-wal").readText())
        assertEquals("shm", File(kept, "ns/0123456789abcdef/u1/vault-u1.db-shm").readText())
        assertFalse(wal.exists())
        assertNull(assertNotNull(stores.kept).unsent)
    }

    @Test
    fun aRollbackStopsAtTheFirstMoveBackThatFails() {
        val a = File(root, "vault-a.db").apply { writeText("a") }
        val b = File(root, "vault-b.db").apply { writeText("b") }
        val c = File(root, "vault-c.db").apply { writeText("c") }
        val forward = ArrayList<String>()
        val back = ArrayList<String>()
        val move = OldFileMove { from, to ->
            if (from.parentFile == kept) {
                back += from.name
                false
            } else if (forward.size == 2) {
                false
            } else {
                forward += from.name
                to.parentFile.mkdirs()
                from.renameTo(to)
            }
        }

        assertFalse(OldQueue.keep(listOf(a, b, c), root, kept, move))
        assertEquals(listOf("vault-a.db", "vault-b.db"), forward)
        assertEquals(listOf("vault-b.db"), back, "no move back after the one that failed")
        assertEquals("a", File(kept, "vault-a.db").readText(), "left beside the one that could not go back")
        assertEquals("b", File(kept, "vault-b.db").readText())
        assertEquals("c", c.readText())
    }

    @Test
    fun oneUnsentChangeHasItsOwnLine() {
        val line = assertIs<UiText.Ph>(oldQueueKeptLine(OldQueueKept(1, kept)))
        assertEquals(Placeholder.OLD_QUEUE_KEPT_ONE, line.placeholder)
        assertEquals(kept.absolutePath, line.args[1])
    }

    @Test
    fun aCopyAcrossVolumesIsComparedBeforeItsSourceGoesAndNeverReplaces() {
        val from = File(root, "a.db").apply { writeBytes(byteArrayOf(1, 2, 3)) }
        val to = File(root, "b/a.db").apply { parentFile.mkdirs() }
        assertTrue(OldQueue.copyThenRemove(from, to))
        assertFalse(from.exists())
        assertContentEquals(byteArrayOf(1, 2, 3), bytesOf(to))

        val again = File(root, "c.db").apply { writeBytes(byteArrayOf(4)) }
        assertFalse(OldQueue.copyThenRemove(again, to), "something stands there")
        assertContentEquals(byteArrayOf(4), bytesOf(again))
        assertContentEquals(byteArrayOf(1, 2, 3), bytesOf(to))
    }
}
