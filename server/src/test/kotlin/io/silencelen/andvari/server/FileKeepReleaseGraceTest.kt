package io.silencelen.andvari.server

import io.ktor.server.testing.testApplication
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * A file stays while anything stored names it: a live item, or a version the server keeps in an item's history
 * (spec 02 sections 6 and 7). Its day of grace runs from its RELEASE, the moment the last of those stops naming it,
 * never from its upload: a file uploaded days ago that a put drops is not swept within the hour while its version is
 * kept, and a version restored from the history comes back with its files. A file no item ever named keeps the day from
 * its upload, as before.
 */
class FileKeepReleaseGraceTest {
    private val hour = Clock.HOUR_MS
    private val day = Clock.DAY_MS

    @Test
    fun control_aFileNoItemEverNamed_goesADayAfterItsUpload() = fileKeepTest {
        assertEquals(day, grace, "the grace is one day")
        val me = member("me@example.com")
        val f = send(me, me.personalVaultId, uuid(), 1)
        later(grace - hour); sweep()
        assertKept(f, "23 hours after its upload, never named")
        later(2 * hour); sweep()
        assertGone(f, "25 hours after its upload, never named")
        assertEveryRowHasItsFile("after the sweep")
    }

    @Test
    fun control_aFileALiveItemNames_isNeverSwept() = fileKeepTest {
        val me = member("me@example.com")
        val pv = me.personalVaultId
        val x = uuid()
        val f = send(me, pv, x, 2)
        assertEquals("applied", put(me, pv, x, listOf(f), base = 0).status)
        later(3 * day); sweep()
        assertKept(f, "three days old, named by a live item")
        assertDownloads(me, f, "named by a live item")
    }

    @Test
    fun aFileAPlainEditDropped_isKeptWithItsVersion_andRestoringThatVersionBringsItBack() = dropThenRestore(conflicting = false)

    @Test
    fun aFileAConflictingPutDropped_isKeptWithTheDisplacedVersion_andRestoringThatVersionBringsItBack() = dropThenRestore(conflicting = true)

    /**
     * Alice attaches a file to a shared item. Two days later the file is dropped from the item: by Alice's own edit, or
     * by Bob's put from an older rev (a conflict whose loser is Alice's version). The version that names the file is in
     * the item's history, so the file stays; restoring that version (a put of its blob naming its files, on the current
     * rev, which is how a device restores from the history) is applied and the file downloads unchanged.
     */
    private fun dropThenRestore(conflicting: Boolean) = fileKeepTest {
        val alice = member("alice@example.com")
        val bob = member("bob@example.com")
        val v = sharedVault(alice, bob)
        val x = uuid()
        val firstRev = put(alice, v.vaultId, x, emptyList(), base = 0).newItemRev!!
        val f = send(alice, v.vaultId, x, 3)
        val namedRev = put(alice, v.vaultId, x, listOf(f), base = firstRev, blob = "QWxpY2U").newItemRev!!
        later(2 * day)

        val drop = if (conflicting) put(bob, v.vaultId, x, emptyList(), base = firstRev, blob = "Qm9i")
        else put(alice, v.vaultId, x, emptyList(), base = namedRev, blob = "RWRpdA")
        assertEquals(if (conflicting) "conflict" else "applied", drop.status, "the put that drops the file: ${drop.reason}")
        assertTrue(versions(alice, x).any { it.first == namedRev }, "the version that names the file is in the history")

        later(hour); sweep()
        assertKept(f, "an hour after a put dropped it, while a kept version names it")
        later(3 * day); sweep()
        assertKept(f, "three days after a put dropped it, while a kept version names it")

        val blob = versions(alice, x).single { it.first == namedRev }.second
        val back = put(alice, v.vaultId, x, listOf(f), base = rev(x), blob = blob)
        assertEquals("applied", back.status, "restoring the version that names the file: ${back.reason}")
        assertEquals(listOf(f.id), item(x)!!.attachmentIds)
        later(grace + hour); sweep()
        assertDownloads(alice, f, "after the restore")
        assertDownloads(bob, f, "after the restore, the co-member")
        assertEveryRowHasItsFile("after the restore")
    }

    /**
     * Two files leave an item's history when the version that names them is evicted (the put after the kept number of
     * versions). Each keeps a day from that eviction, not from its two-day-old upload. One is named again before its day
     * ends and stays; the other goes after the day.
     */
    @Test
    fun filesAnEvictedVersionNamed_keepADayFromTheEviction_andANewNameBeforeItEndsKeepsTheFile() = fileKeepTest {
        val me = member("me@example.com")
        val pv = me.personalVaultId
        val x = uuid()
        val fileA = send(me, pv, x, 4)
        val fileB = send(me, pv, x, 5)
        val named = put(me, pv, x, listOf(fileA, fileB), base = 0).newItemRev!!
        later(2 * day)

        // The first put without them: the version that names them is kept.
        assertEquals("applied", put(me, pv, x, emptyList(), base = rev(x)).status)
        later(hour); sweep()
        assertKept(fileA, "an hour after a put dropped it, while a kept version names it")
        assertKept(fileB, "an hour after a put dropped it, while a kept version names it")

        // Up to the kept number of versions: still the oldest kept one.
        repeat(FileKeepSeam.versionsKept - 1) { assertEquals("applied", put(me, pv, x, emptyList(), base = rev(x)).status) }
        assertTrue(versions(me, x).any { it.first == named }, "still the oldest kept version")
        later(hour); sweep()
        assertKept(fileA, "while the oldest kept version names it")
        assertKept(fileB, "while the oldest kept version names it")

        // One more put evicts it: both files are released now.
        assertEquals("applied", put(me, pv, x, emptyList(), base = rev(x)).status)
        assertFalse(versions(me, x).any { it.first == named }, "the version that named the files was evicted")
        later(hour); sweep()
        assertKept(fileA, "an hour after its release")
        assertKept(fileB, "an hour after its release")
        later(grace - 2 * hour); sweep()
        assertKept(fileA, "23 hours after its release")
        assertKept(fileB, "23 hours after its release")

        // The item names fileB again before its day ends.
        assertEquals("applied", put(me, pv, x, listOf(fileB), base = rev(x)).status, "naming a released file again before its sweep")
        later(2 * hour); sweep()
        assertGone(fileA, "25 hours after its release")
        assertKept(fileB, "named again before its day ended")
        later(2 * day); sweep()
        assertKept(fileB, "named by the live item")
        assertDownloads(me, fileB, "named again")
        assertEveryRowHasItsFile("after the sweeps")
    }

    /** The release is stored with the data: a server started again over the same files keeps the day from the release. */
    @Test
    fun theReleaseIsStored_andAServerStartedAgainKeepsTheDayFromIt() {
        val dir = TestKit.tempDir()
        val clock = MutableClock(1_800_000_000_000L)
        val before = TestKit.services(TestKit.config(dir), clock = clock)
        lateinit var f: SentFile
        testApplication {
            application { andvariModule(before) }
            Flow.finishSetup(client, before)
            with(FileKeepWorld(before, clock, client)) {
                val me = member("me@example.com")
                val pv = me.personalVaultId
                val x = uuid()
                f = send(me, pv, x, 6)
                val r = put(me, pv, x, listOf(f), base = 0).newItemRev!!
                later(2 * Clock.DAY_MS)
                delete(me, pv, x, r)
                deleteForever(me, x)
            }
        }
        before.db.close()

        val after = TestKit.services(TestKit.config(dir), clock = clock)
        try {
            clock.advance(hour)
            FileKeepSeam.sweepFiles(after)
            assertFileKept(after, f, "an hour after its release, on the server started again")
            clock.advance(FileKeepSeam.graceMs(after))
            FileKeepSeam.sweepFiles(after)
            assertFileGone(after, f, "25 hours after its release, on the server started again")
            assertRowsHaveFiles(after, "after the sweeps")
        } finally {
            after.db.close()
        }
    }
}
