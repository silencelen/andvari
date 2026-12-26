package io.silencelen.andvari.desktop.trust

import io.silencelen.andvari.core.app.content.ContentStores
import io.silencelen.andvari.core.app.engine.SqliteVaultCacheFiles
import io.silencelen.andvari.core.client.items.CopyDeletion
import io.silencelen.andvari.core.client.items.ItemCacheNames
import io.silencelen.andvari.core.client.openSqlBox
import io.silencelen.andvari.core.crypto.createCryptoProvider
import io.silencelen.andvari.core.model.Mutation
import java.io.File
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * "Keep me signed in" turned off, and a start that finds it off, delete the copy at rest of the account the switch
 * belongs to (its queue carried to memory first) as before. A copy of another account goes, with its kept records, only
 * where it holds no change that was never sent; one that holds such changes, or whose changes cannot be told, stays as
 * it is until its own account signs out or forgets the server on this computer.
 */
class KeepOffSparesUnsentCopiesTest {
    private companion object {
        const val ORIGIN = "https://vault.example"

        /** The other account with a change not sent. */
        const val USER_A = "0a0a0a0a-0000-4000-8000-00000000000a"

        /** The account the switch belongs to at the switch-off. */
        const val USER_B = "0a0a0a0a-0000-4000-8000-00000000000b"

        /** Another account with nothing waiting. */
        const val USER_C = "0a0a0a0a-0000-4000-8000-00000000000c"

        /** Another account whose copy has no queue to read. */
        const val USER_D = "0a0a0a0a-0000-4000-8000-00000000000d"

        /** Another account with an empty queue and one kept record. */
        const val USER_E = "0a0a0a0a-0000-4000-8000-00000000000e"
        const val FILE_ID = "bbbbbbbb-bbbb-4bbb-8bbb-bbbbbbbbbbbb"
        const val ACCOUNT_A = "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa"
        const val ACCOUNT_B = "bbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbb"
        const val ITEM = "aaaaaaaa-aaaa-4aaa-8aaa-aaaaaaaaaaaa"
    }

    private val crypto = createCryptoProvider()

    private fun name(user: String) = ItemCacheNames.fileName(crypto, ORIGIN, user)

    private fun moves(user: String) = ItemCacheNames.keptPrefix(crypto, ORIGIN, user) + ContentStores.MOVES

    private fun root(): File = Files.createTempDirectory("andvari-keep-off-unsent").toFile()

    private fun home(root: File) = DesktopHome(root, TestKeyStore(), log = {}, keyStorePause = {})

    /** The account's copy made at rest as core makes it (opened through the home's files), with [changes] queued. */
    private fun copy(h: DesktopHome, user: String, changes: Int) {
        val cache = h.cacheFiles.open(name(user), user)
        try {
            repeat(changes) { n -> cache.enqueue(Mutation("m-$user-$n", "delete", ITEM, "vault-$user", 3)) }
        } finally {
            cache.close()
        }
    }

    /** The changes waiting in the account's copy on disk (the copy is there). */
    private fun waiting(h: DesktopHome, user: String): Int {
        val cache = SqliteVaultCacheFiles(h.cacheDir.absolutePath) { true }.open(name(user), user)
        try {
            return cache.pending().size
        } finally {
            cache.close()
        }
    }

    private fun copyOf(h: DesktopHome, user: String) = File(h.cacheDir, name(user))

    /**
     * The kept record each account of the bed has: a kept move, but C's, which is the list of automatic saves (it holds
     * no change waiting to be sent).
     */
    private fun recordName(user: String) = if (user == USER_C) ItemCacheNames.keptPrefix(crypto, ORIGIN, user) + ContentStores.APPLIED else moves(user)

    private fun recordOf(h: DesktopHome, user: String) = File(h.dir, "content/" + recordName(user))

    private fun kept(user: String, kind: String) = ItemCacheNames.keptPrefix(crypto, ORIGIN, user) + kind

    /** Another account E whose copy at rest has an empty queue and one kept record of [kind]. */
    private fun withOnlyAKeptRecord(h: DesktopHome, kind: String) {
        h.setForeign(true)
        h.setKeepSignIn(true, "eeeeeeeeeeeeeeeeeeeeeeeeeeeeeeee")
        copy(h, USER_E, 0)
        assertTrue(h.content.storage.record(kept(USER_E, kind)).write(byteArrayOf(5)), "bed: E's kept record")
        h.setForeign(true)
        h.setKeepSignIn(true, ACCOUNT_B)
        copy(h, USER_B, 0)
    }

    /** E's copy and its kept record of [kind] stay at the switch-off, at a start with it off and at a third account's opening. */
    private fun anotherAccountsCopyWithOnlyAKeptRecordStays(kind: String) {
        val root = root()
        val h = bed(root)
        withOnlyAKeptRecord(h, kind)
        val record = { x: DesktopHome -> File(x.dir, "content/" + kept(USER_E, kind)) }
        h.setKeepSignIn(false)
        assertTrue(copyOf(h, USER_E).exists(), "the switch-off leaves E's copy")
        assertTrue(record(h).exists(), "and its record")
        val again = home(root)
        assertEquals(Keep.OFF, again.keepAtStart)
        assertTrue(copyOf(again, USER_E).exists(), "a start with the switch off leaves E's copy")
        assertTrue(record(again).exists(), "and its record")
        again.cacheFiles.open(name(USER_C), USER_C).close()
        assertTrue(copyOf(again, USER_E).exists() && record(again).exists(), "a third account's opening leaves both")
        assertFalse(copyOf(again, USER_C).exists(), "guard: the copy with nothing waiting still goes")
    }

    /** A's kept save and file written beside its move with the switch on; then the switch off and a new start with it off. */
    private fun startedOffWithAsRecords(root: File): DesktopHome {
        val h = bed(root)
        h.setForeign(true)
        h.setKeepSignIn(true, ACCOUNT_A)
        assertTrue(h.content.storage.record(kept(USER_A, ContentStores.KEPT_SAVES)).write(byteArrayOf(7)), "bed: A's kept save")
        assertTrue(h.content.storage.blobs(kept(USER_A, ContentStores.FILES)).put(FILE_ID, byteArrayOf(8)), "bed: its file")
        h.setForeign(true)
        h.setKeepSignIn(true, ACCOUNT_B)
        h.setKeepSignIn(false)
        val again = home(root)
        assertEquals(Keep.OFF, again.keepAtStart)
        assertTrue(copyOf(again, USER_A).exists() && atRest(again, ContentStores.KEPT_SAVES).exists(), "bed: A's copy and records stayed")
        return again
    }

    private fun atRest(h: DesktopHome, kind: String) = File(h.dir, "content/" + kept(USER_A, kind))

    @Test
    fun itsOwnAccountsOpeningTakesTheKeptRecordsIntoMemoryAndTheirFilesStayUntilEachIsDone() {
        val h = startedOffWithAsRecords(root())
        val s = h.content.storage
        assertNull(s.record(kept(USER_A, ContentStores.KEPT_SAVES)).read(), "bed: unread with the switch off")
        assertTrue(h.content.stores.unreadAtRest(ORIGIN, USER_A), "they lie at rest unread")
        assertTrue(h.content.stores.carryIntoRun(ORIGIN, USER_A), "the opening takes them")
        assertContentEquals(byteArrayOf(7), s.record(kept(USER_A, ContentStores.KEPT_SAVES)).read(), "the kept save is in this run's records")
        assertContentEquals(byteArrayOf(1), s.record(moves(USER_A)).read(), "and the move")
        assertContentEquals(byteArrayOf(8), s.blobs(kept(USER_A, ContentStores.FILES)).get(FILE_ID), "and the file")
        for (kind in listOf(ContentStores.KEPT_SAVES, ContentStores.MOVES, ContentStores.FILES)) assertTrue(atRest(h, kind).exists(), "$kind stays on disk until it is done")
        assertFalse(h.content.stores.unreadAtRest(ORIGIN, USER_A), "nothing is left at rest unread")
        assertTrue(copyOf(h, USER_A).exists(), "the copy is left for the shared code")
        assertTrue(copyOf(h, USER_D).exists() && recordOf(h, USER_D).exists(), "another account's copy and record are not touched")
        // Done one by one: each leaves the disk then, and what is left on disk follows what is left to do.
        var allDone = 0
        h.content.stores.whenNoneHeld(ORIGIN, USER_A) { allDone++ }
        s.record(moves(USER_A)).delete()
        assertFalse(atRest(h, ContentStores.MOVES).exists(), "the move done: its record leaves the disk")
        assertTrue(atRest(h, ContentStores.KEPT_SAVES).exists() && atRest(h, ContentStores.FILES).exists(), "the save not yet")
        assertTrue(s.record(kept(USER_A, ContentStores.KEPT_SAVES)).write(byteArrayOf(9)), "the save's record changes in the run")
        assertContentEquals(byteArrayOf(7), atRest(h, ContentStores.KEPT_SAVES).readBytes(), "its file does not")
        assertTrue(s.heldFile(kept(USER_A, ContentStores.KEPT_SAVES))!!.write(byteArrayOf(9)), "the file is written through its hold only")
        assertContentEquals(byteArrayOf(9), atRest(h, ContentStores.KEPT_SAVES).readBytes())
        s.blobs(kept(USER_A, ContentStores.FILES)).delete(FILE_ID)
        assertFalse(atRest(h, ContentStores.FILES).exists(), "the file stored: it leaves the disk, its folder with it")
        assertEquals(0, allDone, "the copy waits while the save is not done")
        s.record(kept(USER_A, ContentStores.KEPT_SAVES)).delete()
        assertFalse(atRest(h, ContentStores.KEPT_SAVES).exists(), "the save done: its record leaves the disk")
        assertEquals(1, allDone, "case (4): with the last done, the copy may go")
        assertFalse(h.content.stores.heldAtRest(ORIGIN, USER_A), "nothing is held at rest")
        assertTrue(keptEntries(File(h.dir, "content"), ItemCacheNames.keptPrefix(crypto, ORIGIN, USER_A)).isEmpty(), "nothing of A's is left on disk")
    }

    /** Cases (1) and (3): an end of the app before a taken kept save or move is done loses neither; the next opening takes each once, as it was left. */
    @Test
    fun anEndOfTheAppBeforeATakenKeptSaveOrMoveIsDoneLosesNeither() {
        for (kind in listOf(ContentStores.KEPT_SAVES, ContentStores.MOVES)) {
            val root = root()
            val h = startedOffWithAsRecords(root)
            assertTrue(h.content.stores.carryIntoRun(ORIGIN, USER_A))
            assertTrue(h.content.storage.record(kept(USER_A, kind)).write(byteArrayOf(5)), "$kind: the run went on with it")
            // Core narrows the held file to what is left of the taken entries, as the run left them.
            assertTrue(h.content.storage.heldFile(kept(USER_A, kind))!!.write(byteArrayOf(5)), "$kind: its file narrowed")
            // The app ends here.
            val next = home(root)
            assertEquals(Keep.OFF, next.keepAtStart)
            assertTrue(copyOf(next, USER_A).exists() && atRest(next, kind).exists(), "$kind: the copy and the record stay at the start")
            assertTrue(next.content.stores.unreadAtRest(ORIGIN, USER_A), "$kind: unread by the new run")
            assertTrue(next.content.stores.carryIntoRun(ORIGIN, USER_A))
            assertTrue(next.content.stores.carryIntoRun(ORIGIN, USER_A), "$kind: a second opening of the run")
            assertContentEquals(byteArrayOf(5), next.content.storage.record(kept(USER_A, kind)).read(), "$kind: one record, as the run left it")
        }
    }

    /**
     * With the switch off and a taken record held, what this run writes to it and every file it sets aside are this run's
     * memory only: the files on disk keep what was taken from them, and an end of the app leaves just that.
     */
    @Test
    fun theRunsNewEntriesOfATakenRecordStayInMemoryAndOffTheDisk() {
        val root = root()
        val h = startedOffWithAsRecords(root)
        val s = h.content.storage
        assertTrue(h.content.stores.carryIntoRun(ORIGIN, USER_A))
        assertTrue(s.record(kept(USER_A, ContentStores.KEPT_SAVES)).write(byteArrayOf(7, 9)), "the run keeps a new save beside the taken one")
        assertTrue(s.blobs(kept(USER_A, ContentStores.FILES)).put("f-new", byteArrayOf(4)), "and sets its file aside")
        assertContentEquals(byteArrayOf(7, 9), s.record(kept(USER_A, ContentStores.KEPT_SAVES)).read(), "the run reads what it wrote")
        assertContentEquals(byteArrayOf(4), s.blobs(kept(USER_A, ContentStores.FILES)).get("f-new"))
        assertContentEquals(byteArrayOf(7), atRest(h, ContentStores.KEPT_SAVES).readBytes(), "the file on disk holds only what was taken")
        assertFalse(File(atRest(h, ContentStores.FILES), "f-new").exists(), "the new file is not on disk")
        // The app ends here.
        val next = home(root)
        assertTrue(next.content.stores.carryIntoRun(ORIGIN, USER_A))
        assertContentEquals(byteArrayOf(7), next.content.storage.record(kept(USER_A, ContentStores.KEPT_SAVES)).read(), "the next run takes only what was taken")
        assertNull(next.content.storage.blobs(kept(USER_A, ContentStores.FILES)).get("f-new"), "and no file of the run before")
    }

    /** Cases (2) and (3): a kept save or move done in one run is gone at the next start; nothing takes it again. */
    @Test
    fun aKeptSaveOrMoveDoneBeforeAnEndOfTheAppIsNotTakenAgain() {
        for (kind in listOf(ContentStores.KEPT_SAVES, ContentStores.MOVES)) {
            val root = root()
            val h = startedOffWithAsRecords(root)
            assertTrue(h.content.stores.carryIntoRun(ORIGIN, USER_A))
            h.content.storage.record(kept(USER_A, kind)).delete()
            // The app ends here.
            val next = home(root)
            assertFalse(atRest(next, kind).exists(), "$kind: its record is not at rest")
            assertTrue(next.content.stores.carryIntoRun(ORIGIN, USER_A))
            assertNull(next.content.storage.record(kept(USER_A, kind)).read(), "$kind: the next run has nothing of it to do again")
        }
    }

    @Test
    fun aRecordTakenOnceIsNotTakenAgainInTheSameRunAndTheNextRunTakesItOnce() {
        val root = root()
        val h = startedOffWithAsRecords(root)
        val save = h.content.storage.record(kept(USER_A, ContentStores.KEPT_SAVES))
        assertTrue(h.content.stores.carryIntoRun(ORIGIN, USER_A))
        // The run finished the save since: its record holds none.
        save.delete()
        // Its file is there again, as a deletion that did not happen leaves it.
        atRest(h, ContentStores.KEPT_SAVES).writeBytes(byteArrayOf(7))
        assertTrue(h.content.stores.carryIntoRun(ORIGIN, USER_A), "the next opening of the run")
        assertNull(save.read(), "does not take it again over what the run did with it")
        assertFalse(atRest(h, ContentStores.KEPT_SAVES).exists(), "and deletes its file")
        // The app ended after the carry and before the file went: the next run takes the record once.
        atRest(h, ContentStores.KEPT_SAVES).writeBytes(byteArrayOf(7))
        val next = home(root)
        assertTrue(next.content.stores.carryIntoRun(ORIGIN, USER_A))
        assertTrue(next.content.stores.carryIntoRun(ORIGIN, USER_A), "a second opening of that run")
        assertContentEquals(byteArrayOf(7), next.content.storage.record(kept(USER_A, ContentStores.KEPT_SAVES)).read(), "one record, as it was")
    }

    @Test
    fun anotherAccountsCopyWithAnEmptyQueueAndAKeptSaveStays() = anotherAccountsCopyWithOnlyAKeptRecordStays(ContentStores.KEPT_SAVES)

    @Test
    fun anotherAccountsCopyWithAnEmptyQueueAndAKeptMoveStays() = anotherAccountsCopyWithOnlyAKeptRecordStays(ContentStores.MOVES)

    /** A database whose stop mark reads as none but which holds no queue: what waits in it cannot be told. */
    private fun copyWithNoQueue(h: DesktopHome, user: String) {
        val db = openSqlBox(copyOf(h, user).absolutePath)
        try {
            db.exec("CREATE TABLE kv(key TEXT PRIMARY KEY, value TEXT NOT NULL)")
            db.exec("INSERT INTO kv(key,value) VALUES('userId',?)", user)
        } finally {
            db.close()
        }
    }

    /**
     * A kept the sign-in: copies at rest of A (one change not sent), C (nothing waiting) and D (no queue to read), each
     * with a kept record. Then another account signed in beside it, B ticked the switch and has a copy with a change
     * and a record of its own.
     */
    private fun bed(root: File): DesktopHome {
        val h = home(root)
        h.setKeepSignIn(true, ACCOUNT_A)
        copy(h, USER_A, 1)
        copy(h, USER_C, 0)
        copyWithNoQueue(h, USER_D)
        for ((u, b) in listOf(USER_A to 1, USER_C to 3, USER_D to 4)) assertTrue(h.content.storage.record(recordName(u)).write(byteArrayOf(b.toByte())), "bed: a record of $u")
        h.setForeign(true)
        h.setKeepSignIn(true, ACCOUNT_B)
        copy(h, USER_B, 1)
        assertTrue(h.content.storage.record(moves(USER_B)).write(byteArrayOf(2)), "bed: B's record")
        for (u in listOf(USER_A, USER_B, USER_C, USER_D)) assertTrue(copyOf(h, u).exists() && recordOf(h, u).exists(), "bed: $u's copy and record at rest")
        return h
    }

    /** (a) and (e) at the switch-off. */
    @Test
    fun theSwitchOffLeavesAnotherAccountsCopyThatHoldsAChangeNotSent() {
        val h = bed(root())
        h.setKeepSignIn(false)
        assertTrue(copyOf(h, USER_A).exists(), "the other account's copy with a change not sent stays")
        assertEquals(1, waiting(h, USER_A), "with that change")
        assertTrue(recordOf(h, USER_A).exists(), "and its kept record")
        assertTrue(copyOf(h, USER_D).exists() && recordOf(h, USER_D).exists(), "a copy whose waiting changes cannot be told stays, with its record")
    }

    /** (b) at the switch-off, and the guard: the switch's own account's copy goes after core was told. */
    @Test
    fun theSwitchOffDeletesAnotherAccountsCopyWithNothingWaitingAndItsOwnAccountsCopy() {
        val h = bed(root())
        var seen: List<Boolean>? = null
        h.consentWithdrawn = { seen = listOf(h.keepsAtRest(), copyOf(h, USER_B).exists()) }
        // A switch-off deletes what the run carried into memory: core's answer names B's copy as the one its open vault carries.
        h.setKeepOff(io.silencelen.andvari.core.app.content.SwitchAsk.NONE, null, spareStopped = false) { name(USER_B) }
        assertFalse(copyOf(h, USER_C).exists(), "another account's copy with nothing waiting goes")
        assertFalse(recordOf(h, USER_C).exists(), "with its kept record")
        assertEquals(listOf(false, true), seen, "off, and the switch's account's copy still there when core is told")
        assertFalse(copyOf(h, USER_B).exists(), "then the switch's account's copy goes, its change though not sent")
        assertFalse(recordOf(h, USER_B).exists(), "with its record")
    }

    /** (c): the same at a start with the switch off. */
    @Test
    fun aStartWithTheSwitchOffKeepsOnlyTheCopiesThatHoldChangesNotSent() {
        val root = root()
        val h = bed(root)
        h.prefs.write(false, null)
        val again = home(root)
        assertEquals(Keep.OFF, again.keepAtStart)
        assertTrue(copyOf(again, USER_A).exists(), "the copy with a change not sent stays at the start")
        assertEquals(1, waiting(again, USER_A), "with that change")
        assertTrue(recordOf(again, USER_A).exists(), "and its kept record")
        assertTrue(copyOf(again, USER_D).exists() && recordOf(again, USER_D).exists(), "the copy that cannot be told stays")
        assertFalse(copyOf(again, USER_C).exists(), "the copy with nothing waiting goes")
        assertFalse(recordOf(again, USER_C).exists(), "with its kept record")
    }

    /** At an opening with the switch off: the copy with a change not sent is not deleted; one with none is. */
    @Test
    fun anOpeningWithTheSwitchOffDeletesOnlyACopyWithNothingWaiting() {
        val h = bed(root())
        h.setKeepSignIn(false)
        h.cacheFiles.open(name(USER_A), USER_A).close()
        assertTrue(copyOf(h, USER_A).exists(), "the copy with a change not sent stays at its opening")
        assertEquals(1, waiting(h, USER_A), "with that change")
        copy(h, USER_C, 0)
        h.cacheFiles.open(name(USER_C), USER_C).close()
        assertFalse(copyOf(h, USER_C).exists(), "a copy with nothing waiting goes at its opening")
    }

    /**
     * Its own account's opening with the switch off reads what waits in the copy that stayed, as it is, so that the shared
     * code carries it into the opening before the copy goes: the copy is opened as it is, not handed over empty, and
     * nothing of it or of another copy is deleted by the reading.
     */
    @Test
    fun theCopyThatStayedIsReadAsItIsForItsOwnAccountsOpeningWithTheSwitchOff() {
        val h = bed(root())
        h.setKeepSignIn(false)
        assertEquals(Keep.OFF, h.keepNow())
        val cache = h.cacheFiles.openToCarry(name(USER_A), USER_A)
        try {
            assertEquals(listOf("m-$USER_A-0"), cache.pending().map { it.mutationId }, "its change, read as it is")
        } finally {
            cache.close()
        }
        assertTrue(copyOf(h, USER_A).exists() && recordOf(h, USER_A).exists(), "the reading deletes nothing of it")
        assertTrue(copyOf(h, USER_D).exists(), "nor of another copy")
        assertEquals(1, waiting(h, USER_A), "its change is still there")
    }

    /** (d): what stayed goes by the roads of its own account's end: the engine's deletion of its names. */
    @Test
    fun theCopyThatStayedGoesAtItsAccountsSignOutAndAtForgettingTheServer() {
        for (why in listOf(CopyDeletion.SIGNED_OUT, CopyDeletion.FORGOT_SERVER)) {
            val h = bed(root())
            h.setKeepSignIn(false)
            assertTrue(copyOf(h, USER_A).exists() && recordOf(h, USER_A).exists(), "$why: the copy stayed")
            assertTrue(ItemCacheNames.delete(crypto, ORIGIN, USER_A, why) { h.cacheFiles.delete(it) }, "$why: the engine's deletion")
            h.content.stores.drop(ORIGIN, USER_A, why)
            assertFalse(copyOf(h, USER_A).exists(), "$why: the copy is gone")
            assertFalse(recordOf(h, USER_A).exists(), "$why: and its kept record")
        }
    }
}
