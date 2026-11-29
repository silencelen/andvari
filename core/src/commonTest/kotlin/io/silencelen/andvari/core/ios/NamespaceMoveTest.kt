package io.silencelen.andvari.core.ios

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The iPhone's side of a followed server move ([NamespaceMove]) over an in-memory file system whose renames never
 * replace, as `renamex_np` with `RENAME_EXCL` does, and which can be told to fail a rename or to end the process at a
 * chosen step. The per-(server, account) folders move idempotently, are never merged, and never leave `<base>/ns/`.
 *
 * Every case runs here over a file system whose removal of a folder takes it only when it is empty, and in
 * [NamespaceMoveOverTheIphonesRemovalTest] over one whose removal takes the whole tree, as the iPhone's
 * (`NSFileManager.removeItemAtPath`) does.
 */
open class NamespaceMoveTest {
    /** How this class's file system removes the emptied old folder (a getter: it is read while the class is made). */
    protected open val removal: Removal get() = Removal.EMPTY_FOLDER_ONLY

    /** How the test's file system removes the emptied old folder. */
    enum class Removal {
        /** Only a folder with nothing in it goes. */
        EMPTY_FOLDER_ONLY,

        /** The folder goes with everything under it, as `NSFileManager.removeItemAtPath` does on the iPhone. */
        WHOLE_TREE,
    }

    private class ProcessEnded : RuntimeException("the process ended")

    /** Folders and files by absolute path; "" is the root. */
    private class MemoryFiles(var removal: Removal) : NamespaceFiles {
        val dirs = HashSet<String>().apply { add("") }
        val files = HashMap<String, String>()

        /** Renames tried, made or not. */
        var renames = 0

        /** Folders asked for ([makeDir] calls). */
        var makeDirs = 0

        /** Called after each rename that was made, with its number (counted from 1). */
        var afterRename: (Int) -> Unit = {}

        /** The removal of the emptied old folder answers as usual and removes nothing. */
        var removalDoesNothing = false

        /** Renames from this number on (counted from 1) answer false. */
        var failRenamesFrom: Int? = null

        /** The process ends at this rename (counted from 1), before it is made. */
        var endAtRename: Int? = null

        /** The process ends when the emptied old folder is to go. */
        var endBeforeRemove = false

        private fun parent(p: String) = p.substringBeforeLast('/', "")

        override fun exists(path: String): Boolean = path in dirs || path in files

        override fun isDir(path: String): Boolean = path in dirs

        override fun list(dir: String): List<String>? {
            if (dir !in dirs) return null
            return (dirs + files.keys).filter { it != "" && it != dir && parent(it) == dir }.map { it.substringAfterLast('/') }.sorted()
        }

        override fun makeDir(path: String) {
            makeDirs++
            mkdirs(path)
        }

        /** The folders of [path] made, as a test's own setup (not counted). */
        fun mkdirs(path: String) {
            val parts = path.split('/')
            for (i in 1..parts.size) {
                val p = parts.take(i).joinToString("/")
                if (p in files) return
                dirs += p
            }
        }

        override fun renameNoReplace(from: String, to: String): Boolean {
            renames++
            if (endAtRename == renames) throw ProcessEnded()
            failRenamesFrom?.let { if (renames >= it) return false }
            if (!exists(from) || exists(to) || parent(to) !in dirs) return false
            fun moved(p: String) = to + p.removePrefix(from)
            val ds = dirs.filter { it == from || it.startsWith("$from/") }
            val fs = files.keys.filter { it == from || it.startsWith("$from/") }
            dirs.removeAll(ds.toSet())
            dirs.addAll(ds.map(::moved))
            for (f in fs) files[moved(f)] = files.remove(f)!!
            afterRename(renames)
            return true
        }

        override fun removeEmptiedDir(path: String) {
            if (endBeforeRemove) throw ProcessEnded()
            if (removalDoesNothing || path !in dirs) return
            when (removal) {
                Removal.EMPTY_FOLDER_ONLY -> if (list(path)?.isEmpty() == true) dirs -= path
                Removal.WHOLE_TREE -> {
                    val inside = { p: String -> p == path || p.startsWith("$path/") }
                    dirs.removeAll { inside(it) }
                    files.keys.removeAll { inside(it) }
                }
            }
        }

        /** Every file and its text: what a move may neither lose, duplicate nor change. */
        fun contents(): Map<String, String> = files.toMap()
    }

    private val base = "/var/app"
    private val fs = MemoryFiles(removal)
    private val mover = NamespaceMove(base, fs)
    private val from = "https://vault.family.example"
    private val to = "https://new.family.example"

    private fun put(origin: String, userId: String, name: String, text: String) {
        val path = "${mover.accountDir(origin, userId)}/$name"
        fs.mkdirs(path.substringBeforeLast('/'))
        fs.files[path] = text
    }

    private fun read(origin: String, userId: String, name: String): String? = fs.files["${mover.accountDir(origin, userId)}/$name"]

    // ---- Android's eight cases (NamespaceMoverTest), over the shared rule (N6) ----

    /** (N6) Every account's folder moves, and nothing is left at the old address. */
    @Test fun everyAccountsFolderMovesAndNothingIsLeftAtTheOldAddress() {
        put(from, "u1", "kept.json", "one")
        put(from, "u2", "kept.json", "two")
        assertTrue(mover.onMoved(from, to))
        assertEquals("one", read(to, "u1", "kept.json"))
        assertEquals("two", read(to, "u2", "kept.json"))
        assertFalse(fs.exists(mover.originDir(from)), "nothing left at the old address")
    }

    /** (N6) Called again after it succeeded (after a crash): success, and nothing changes. */
    @Test fun calledAgainAfterItSucceededIsSuccessAndChangesNothing() {
        put(from, "u1", "kept.json", "one")
        assertTrue(mover.onMoved(from, to))
        val after = fs.contents()
        val renames = fs.renames
        assertTrue(mover.onMoved(from, to), "already there, nothing left at the old one: success")
        assertEquals(after, fs.contents())
        assertEquals(renames, fs.renames, "nothing renamed the second time")
        assertEquals("one", read(to, "u1", "kept.json"))
    }

    /** (N6) Nothing ever kept at the old address is success, and nothing is made for nothing. */
    @Test fun nothingEverKeptAtTheOldAddressIsSuccess() {
        assertTrue(mover.onMoved(from, to))
        assertFalse(fs.exists(mover.originDir(to)), "nothing is made for nothing")
        assertEquals(0, fs.renames)
        // In the same bed, something at the old address is moved.
        put(from, "u1", "kept.json", "one")
        assertTrue(mover.onMoved(from, to))
        assertEquals("one", read(to, "u1", "kept.json"))
    }

    /** (N6) A part-done move (one account moved, the app stopped) is finished from where it stopped. */
    @Test fun aPartDoneMoveIsFinishedFromWhereItStopped() {
        put(from, "u2", "kept.json", "two")
        put(to, "u1", "kept.json", "one")
        assertTrue(mover.onMoved(from, to))
        assertEquals("one", read(to, "u1", "kept.json"))
        assertEquals("two", read(to, "u2", "kept.json"))
        assertFalse(fs.exists(mover.originDir(from)))
    }

    /** (N6) An account at both addresses is never merged or overwritten: a failure, both copies untouched. */
    @Test fun anAccountAtBothAddressesIsNeverMergedOrOverwritten() {
        put(from, "u1", "kept.json", "old")
        put(to, "u1", "kept.json", "new")
        assertFalse(mover.onMoved(from, to), "a failure: the new address stays closed")
        assertEquals("old", read(from, "u1", "kept.json"), "the old copy is untouched")
        assertEquals("new", read(to, "u1", "kept.json"), "the new copy is untouched")
    }

    /** (N6) The same address written two ways is no move. */
    @Test fun theSameAddressWrittenTwoWaysIsNoMove() {
        put(from, "u1", "kept.json", "one")
        assertTrue(mover.onMoved(from, "$from:443"))
        assertEquals("one", read(from, "u1", "kept.json"))
    }

    /** (N6) A file where the new address's folder should be is a failure, and the old copy stays. */
    @Test fun aFileWhereTheFolderShouldBeIsAFailure() {
        put(from, "u1", "kept.json", "one")
        fs.mkdirs("$base/ns")
        fs.files[mover.originDir(to)] = "not a folder"
        assertFalse(mover.onMoved(from, to))
        assertEquals("one", read(from, "u1", "kept.json"))
    }

    /** (N6) A hostile user id never leaves its server's folder. */
    @Test fun aHostileUserIdNeverLeavesTheNamespace() {
        val dir = mover.accountDir(from, "../../escape")
        assertTrue(dir.startsWith(mover.originDir(from) + "/"))
        assertFalse(dir.removePrefix(mover.originDir(from) + "/").contains('/'))
        assertFalse(dir.split('/').any { it == ".." || it == "." })
    }

    // ---- the attacks ----

    /**
     * (N1) An account at both addresses: false, and both copies untouched, while another account of the same move may
     * already have gone. In the same bed, once the copy at the new address is settled away, the same call moves it.
     */
    @Test fun anAccountAtBothAddressesFailsWithBothCopiesUntouched() {
        put(from, "u1", "kept.json", "old one")
        put(from, "u1", "files/a", "old file")
        put(to, "u1", "kept.json", "new one")
        assertFalse(mover.onMoved(from, to))
        assertEquals("old one", read(from, "u1", "kept.json"))
        assertEquals("old file", read(from, "u1", "files/a"))
        assertEquals("new one", read(to, "u1", "kept.json"))
        assertNull(read(to, "u1", "files/a"), "nothing merged into the new copy")
        // The person settles it ("Forget this server" there): the new address's copy is gone, and the move is made.
        fs.files.remove("${mover.accountDir(to, "u1")}/kept.json")
        fs.dirs.remove(mover.accountDir(to, "u1"))
        assertTrue(mover.onMoved(from, to))
        assertEquals("old one", read(to, "u1", "kept.json"))
        assertEquals("old file", read(to, "u1", "files/a"))
    }

    /** (N2) A file where the new address's folder should be: false, and nothing moves. */
    @Test fun aFileWhereTheNewFolderShouldBeFails() {
        put(from, "u1", "kept.json", "one")
        fs.files[mover.originDir(to)] = "a file"
        val before = fs.contents()
        assertFalse(mover.onMoved(from, to))
        assertEquals(before, fs.contents())
        assertEquals(0, fs.renames)
    }

    /** (N2) A file where the old address's folder should be: false, and the file stays. */
    @Test fun aFileWhereTheOldFolderShouldBeFails() {
        fs.mkdirs("$base/ns")
        fs.files[mover.originDir(from)] = "a file"
        assertFalse(mover.onMoved(from, to))
        assertEquals("a file", fs.files[mover.originDir(from)])
        assertFalse(fs.exists(mover.originDir(to)))
        assertEquals(0, fs.renames)
    }

    /**
     * (N3) The same origin spelt two ways (a default port, other letter case, a trailing slash) is no move: nothing is
     * renamed. In the same bed, another origin is a move.
     */
    @Test fun theSameOriginSpeltTwoWaysIsNoMove() {
        put(from, "u1", "kept.json", "one")
        val before = fs.contents()
        for (same in listOf("$from:443", "https://VAULT.Family.example", "$from/", "HTTPS://vault.family.example:443/")) {
            assertEquals(mover.originDir(from), mover.originDir(same), same)
            assertTrue(mover.onMoved(from, same), same)
            assertTrue(mover.onMoved(same, from), same)
        }
        assertEquals(0, fs.renames, "nothing renamed")
        assertEquals(before, fs.contents())
        assertTrue(mover.onMoved(from, to))
        assertEquals(1, fs.renames, "another origin is a move")
        assertEquals("one", read(to, "u1", "kept.json"))
    }

    /** (N4) An origin or an account id made to climb out (`..`, `/`, `%2e`) never names a folder outside `<base>/ns/`. */
    @Test fun aClimbingOriginOrAccountIdNeverNamesAFolderOutsideNs() {
        val origins = listOf(
            "https://a.example/../../..", "..", "../..", "/", "", "%2e%2e", "https://%2e%2e/", "https://a.example/%2e%2e/%2f",
            "file:///etc/passwd", "https://a.example\\..\\..",
        )
        val users = listOf("..", ".", "../../escape", "a/b", "/", "", "%2e%2e", "%2e%2e%2f..", "x".repeat(65), "..\\..", "u\u0000")
        for (o in origins) {
            val od = mover.originDir(o)
            val seg = od.removePrefix("$base/ns/")
            assertTrue(od.startsWith("$base/ns/"), o)
            assertTrue(seg.isNotEmpty() && '/' !in seg && seg != "." && seg != "..", "$o names $od")
            for (u in users) {
                val ad = mover.accountDir(o, u)
                assertTrue(ad.startsWith("$od/"), "$o / $u")
                val us = ad.removePrefix("$od/")
                assertTrue(us.isNotEmpty() && '/' !in us && us != "." && us != ".." && '\\' !in us && '%' !in us, "$o / $u names $ad")
            }
        }
    }

    /**
     * (R3) A move stopped after some of the accounts were renamed: a second call finishes it, with nothing duplicated,
     * overwritten or lost.
     */
    @Test fun aMoveStoppedAfterSomeAccountsIsFinishedByASecondCall() {
        put(to, "u0", "kept.json", "zero")
        put(from, "u1", "kept.json", "one")
        put(from, "u2", "kept.json", "two")
        put(from, "u3", "kept.json", "three")
        val expected = fs.contents().mapKeys { (k, _) -> k.replace(mover.originDir(from), mover.originDir(to)) }
        fs.endAtRename = 2
        assertFailsWith<ProcessEnded> { mover.onMoved(from, to) }
        assertEquals("one", read(to, "u1", "kept.json"), "one account had moved")
        assertEquals("two", read(from, "u2", "kept.json"))
        fs.endAtRename = null
        assertTrue(mover.onMoved(from, to))
        assertEquals(expected, fs.contents(), "nothing duplicated, overwritten or lost")
        assertFalse(fs.exists(mover.originDir(from)))
    }

    /**
     * (R3) A move stopped after the last rename but before the old folder went: the move did not count yet, and a second
     * call finishes it; success only once the old folder is empty and gone.
     */
    @Test fun aMoveStoppedBeforeTheOldFolderWentIsFinishedByASecondCall() {
        put(to, "u0", "kept.json", "zero")
        put(from, "u1", "kept.json", "one")
        val expected = fs.contents().mapKeys { (k, _) -> k.replace(mover.originDir(from), mover.originDir(to)) }
        fs.endBeforeRemove = true
        assertFailsWith<ProcessEnded> { mover.onMoved(from, to) }
        assertTrue(fs.isDir(mover.originDir(from)), "the emptied old folder is still there")
        fs.endBeforeRemove = false
        assertTrue(mover.onMoved(from, to))
        assertEquals(expected, fs.contents())
        assertFalse(fs.exists(mover.originDir(from)))
    }

    /**
     * (R4) A rename that fails part-way answers false and leaves the rest at the old address; a second call with a
     * working file system finishes the move.
     */
    @Test fun aRenameThatFailsPartWayAnswersFalseAndASecondCallFinishes() {
        put(to, "u0", "kept.json", "zero")
        put(from, "u1", "kept.json", "one")
        put(from, "u2", "kept.json", "two")
        put(from, "u3", "kept.json", "three")
        val expected = fs.contents().mapKeys { (k, _) -> k.replace(mover.originDir(from), mover.originDir(to)) }
        fs.failRenamesFrom = 2
        assertFalse(mover.onMoved(from, to))
        assertEquals("one", read(to, "u1", "kept.json"))
        assertEquals("two", read(from, "u2", "kept.json"), "the rest stays at the old address")
        assertEquals("three", read(from, "u3", "kept.json"))
        assertNull(read(to, "u2", "kept.json"))
        fs.failRenamesFrom = null
        assertTrue(mover.onMoved(from, to))
        assertEquals(expected, fs.contents())
        assertFalse(fs.exists(mover.originDir(from)))
    }

    // ---- each guard of the move, seen alone ----

    /**
     * A file where the new address's folder should be fails before anything is asked of the file system: no folder is
     * made and nothing is renamed there. In the same bed, once the file is gone, the move is made.
     */
    @Test fun aFileAtTheNewAddressFailsBeforeAnythingIsMadeOrRenamed() {
        put(from, "u1", "kept.json", "one")
        fs.files[mover.originDir(to)] = "a file"
        assertFalse(mover.onMoved(from, to))
        assertEquals(0, fs.makeDirs, "no folder asked for over the file")
        assertEquals(0, fs.renames, "nothing renamed")
        fs.files.remove(mover.originDir(to))
        assertTrue(mover.onMoved(from, to))
        assertEquals(1, fs.renames, "the move is made once the file is gone")
        assertEquals("one", read(to, "u1", "kept.json"))
    }

    /**
     * An account at both addresses is found by looking, before any rename is tried: the move never leans on the file
     * system to refuse a rename onto a folder that is there. In the same bed, once the new address's copy is settled
     * away, the account is renamed.
     */
    @Test fun anAccountAtBothAddressesIsFoundByLookingBeforeAnyRenameIsTried() {
        put(from, "u1", "kept.json", "old")
        put(to, "u1", "kept.json", "new")
        assertFalse(mover.onMoved(from, to))
        assertEquals(0, fs.renames, "no rename tried")
        fs.files.remove("${mover.accountDir(to, "u1")}/kept.json")
        fs.dirs.remove(mover.accountDir(to, "u1"))
        assertTrue(mover.onMoved(from, to))
        assertEquals(1, fs.renames, "renamed once settled")
        assertEquals("old", read(to, "u1", "kept.json"))
    }

    /**
     * A rename that fails stops the move at once: no other account's rename is tried after it, and the answer is false.
     * In the same bed, with a working file system, every account is renamed.
     */
    @Test fun aFailedRenameStopsTheMoveAtOnce() {
        put(to, "u0", "kept.json", "zero")
        put(from, "u1", "kept.json", "one")
        put(from, "u2", "kept.json", "two")
        put(from, "u3", "kept.json", "three")
        val expected = fs.contents().mapKeys { (k, _) -> k.replace(mover.originDir(from), mover.originDir(to)) }
        fs.failRenamesFrom = 1
        assertFalse(mover.onMoved(from, to))
        assertEquals(1, fs.renames, "no rename tried after the one that failed")
        for ((u, text) in listOf("u1" to "one", "u2" to "two", "u3" to "three")) assertEquals(text, read(from, u, "kept.json"), "$u at the old address")
        fs.failRenamesFrom = null
        assertTrue(mover.onMoved(from, to))
        assertEquals(4, fs.renames, "with a working file system the three accounts are renamed")
        assertEquals(expected, fs.contents())
    }

    /**
     * Over the iPhone's removal (the whole tree goes), an account that appears at the old address while the move runs
     * (written there after the first rename) is never removed with the old folder: the move answers false and the
     * account is still there. A second call moves it too, with nothing lost.
     */
    @Test fun anAccountThatAppearsAtTheOldAddressDuringTheMoveIsNeverRemovedWithTheFolder() {
        fs.removal = Removal.WHOLE_TREE
        put(to, "u0", "kept.json", "zero")
        put(from, "u1", "kept.json", "one")
        fs.afterRename = { n -> if (n == 1) put(from, "u9", "kept.json", "late") }
        assertFalse(mover.onMoved(from, to), "the old folder is not empty: no success")
        assertEquals("late", read(from, "u9", "kept.json"), "the late account is still at the old address")
        assertEquals("one", read(to, "u1", "kept.json"))
        fs.afterRename = {}
        val expected = fs.contents().mapKeys { (k, _) -> k.replace(mover.originDir(from), mover.originDir(to)) }
        assertTrue(mover.onMoved(from, to))
        assertEquals(expected, fs.contents(), "nothing lost")
        assertFalse(fs.exists(mover.originDir(from)))
    }

    /**
     * A removal of the emptied old folder that did nothing is no success: the old folder is still there, and the next
     * call tries again. In the same bed, a removal that works makes it a success.
     */
    @Test fun aRemovalThatDidNothingIsNoSuccess() {
        put(to, "u0", "kept.json", "zero")
        put(from, "u1", "kept.json", "one")
        fs.removalDoesNothing = true
        assertFalse(mover.onMoved(from, to))
        assertTrue(fs.isDir(mover.originDir(from)), "the old folder is still there")
        fs.removalDoesNothing = false
        assertTrue(mover.onMoved(from, to))
        assertFalse(fs.exists(mover.originDir(from)))
    }
}

/**
 * Every case of [NamespaceMoveTest] again, over a file system whose removal of the old folder takes the whole tree, as
 * the iPhone's `NSFileManager.removeItemAtPath` does.
 */
class NamespaceMoveOverTheIphonesRemovalTest : NamespaceMoveTest() {
    override val removal: Removal get() = Removal.WHOLE_TREE
}
