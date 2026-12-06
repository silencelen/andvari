package io.silencelen.andvari.desktop.trust

import java.io.File
import java.io.IOException
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.StandardCopyOption
import java.sql.DriverManager
import java.util.Properties

/**
 * The earlier version's offline copy, moved aside at the first start of this version instead of deleted, because its
 * queue held changes that had not synced ([unsent]) or could not be counted (null). The copy is kept whole in [folder],
 * which nothing of this version deletes, prunes or opens again.
 */
class OldQueueKept internal constructor(val unsent: Int?, val folder: File)

/** Moves one file to a place where nothing stands yet; false when it did not, with the source as it was. */
fun interface OldFileMove {
    fun move(from: File, to: File): Boolean
}

/**
 * How the first start reads the earlier version's queue and keeps its copy.
 *
 * The earlier version kept its offline copy in plain SQLite (`vault-<user>.db`, with `-wal` and `-shm` beside it). Every
 * change the server never took lies in it: in its `queue` table, whatever `staged` says (`staged = 1` is a change the
 * server refused and has not judged yet, which a restored vault sends again), and in the `parked` list of a `held` row
 * (changes taken out of the queue when their vault was removed, sent again if it is restored). A count needs no key.
 * The item contents in the copy stay sealed under the earlier account's keys, which this version does not have, so it
 * can neither read nor send them.
 */
internal object OldQueue {
    /** The folder in the desktop's data folder that holds a kept copy; outside `ns/` and the new path's `v2/`. */
    const val KEPT_DIR = "kept-earlier-version"

    /**
     * The changes in [db] the server never took (every `queue` row, and every change in a `held` row's `parked` list),
     * read through a read-only connection; null when the file cannot be opened, is not whole, lacks either table, or
     * holds a `held` row whose `parked` list cannot be read. Null is never taken as none.
     */
    fun unsent(db: File): Int? {
        if (!SafeDelete.isRealFile(db)) return null
        return try {
            val readOnly = Properties().apply { setProperty("open_mode", "1") }
            DriverManager.getConnection("jdbc:sqlite:" + db.absolutePath, readOnly).use { c ->
                if (!c.isReadOnly) return null
                c.createStatement().use { st ->
                    val whole = st.executeQuery("PRAGMA quick_check").use { r -> r.next() && r.getString(1) == "ok" && !r.next() }
                    if (!whole) return null
                    val queued = st.executeQuery("SELECT count(*) FROM queue").use { r -> if (r.next()) r.getInt(1) else null } ?: return null
                    var parked = 0
                    st.executeQuery("SELECT json_type(json, '$.parked'), json_array_length(json, '$.parked') FROM held").use { r ->
                        while (r.next()) {
                            if (r.getString(1) != "array") return null
                            parked += r.getInt(2)
                        }
                    }
                    queued + parked
                }
            }
        } catch (e: Exception) {
            null
        } catch (e: LinkageError) {
            // The database library did not load: nothing could be counted.
            null
        }
    }

    /** The database a file of the old copy belongs to: itself, or the one its `-wal` or `-shm` sits beside. */
    private fun family(f: File): File = File(f.parentFile, f.name.substringBefore(".db") + ".db")

    /**
     * The sum over every old database in [files] (each under [root]); null when any of them cannot be counted, when a
     * file beside one (a `-wal`, a `-shm`) has no database of its own among them or is not a plain file, or when
     * [folder] already holds any file of a database's family at its place (an earlier start moved part of it).
     */
    fun unsentIn(files: List<File>, root: File, folder: File): Int? {
        val paths = files.map { it.path }.toSet()
        var sum = 0
        for (f in files) {
            if (f.name.endsWith(".db")) {
                val rel = root.toPath().relativize(f.toPath())
                if (rel.startsWith("..")) return null
                val at = File(folder, rel.toString())
                if (listOf("", "-wal", "-shm").any { SafeDelete.exists(File(at.path + it)) }) return null
                sum += unsent(f) ?: return null
            } else if (!SafeDelete.isRealFile(f) || family(f).path !in paths) {
                return null
            }
        }
        return sum
    }

    /** Each database first, then the files beside it, so an end between two moves leaves no log without its database. */
    private fun databaseFirst(files: List<File>): List<File> =
        files.sortedWith(compareBy<File>({ family(it).path }, { if (it.name.endsWith(".db")) 0 else 1 }, { it.name }))

    /**
     * Moves every one of [files] (each under [root]) to the same place under [folder], each database before the files
     * beside it. All or none: where one move fails, those this pass made go back, newest first, and the answer is
     * false, so the store is reported as left and tried again at the next start. The going back stops at the first move
     * back that fails, which leaves that file and every one moved before it in [folder], whole.
     */
    fun keep(files: List<File>, root: File, folder: File, move: OldFileMove): Boolean {
        val done = ArrayList<Pair<File, File>>()
        for (f in databaseFirst(files)) {
            val rel = root.toPath().relativize(f.toPath())
            val to = File(folder, rel.toString())
            val moved = !rel.startsWith("..") && !SafeDelete.exists(to) && try {
                move.move(f, to)
            } catch (e: Exception) {
                false
            }
            if (!moved) {
                for ((from, at) in done.asReversed()) {
                    val back = !SafeDelete.exists(from) && runCatching { move.move(at, from) }.getOrDefault(false)
                    if (!back) break
                }
                return false
            }
            done += f to to
        }
        return true
    }

    /**
     * A rename where both places are on one volume (as the data folder's own are). Where they are not, a copy, compared
     * byte for byte with its source before the source is removed; a copy that differs, or a source that cannot be
     * removed, takes the copy away again and leaves the source. Nothing standing at the target is ever replaced.
     */
    val renameOrCopy = OldFileMove { from, to ->
        if (SafeDelete.exists(to)) return@OldFileMove false
        to.parentFile?.let { ownerOnlyDir(it) }
        try {
            Files.move(from.toPath(), to.toPath(), StandardCopyOption.ATOMIC_MOVE)
            true
        } catch (e: AtomicMoveNotSupportedException) {
            copyThenRemove(from, to)
        } catch (e: IOException) {
            false
        }
    }

    internal fun copyThenRemove(from: File, to: File): Boolean {
        if (!SafeDelete.isRealFile(from) || SafeDelete.exists(to)) return false
        val made = try {
            Files.copy(from.toPath(), to.toPath(), LinkOption.NOFOLLOW_LINKS)
            true
        } catch (e: IOException) {
            false
        }
        if (!made) return false
        val kept = sameBytes(from, to) && runCatching { Files.delete(from.toPath()) }.isSuccess
        if (!kept) runCatching { Files.deleteIfExists(to.toPath()) }
        return kept
    }

    private fun sameBytes(a: File, b: File): Boolean = try {
        a.inputStream().buffered().use { x ->
            b.inputStream().buffered().use { y ->
                var same = true
                while (same) {
                    val i = x.read()
                    same = i == y.read()
                    if (i < 0) break
                }
                same
            }
        }
    } catch (e: IOException) {
        false
    }
}
