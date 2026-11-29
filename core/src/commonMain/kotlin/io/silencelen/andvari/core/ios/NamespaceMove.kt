package io.silencelen.andvari.core.ios

import io.silencelen.andvari.core.client.OriginCanon
import io.silencelen.andvari.core.client.pin.NamespaceMover

/** The file calls a followed server move needs on the iPhone ([NamespaceMove]). Paths are absolute, joined with `/`. */
internal interface NamespaceFiles {
    /** Something (a file or a folder) is at [path]. */
    fun exists(path: String): Boolean

    /** A folder is at [path]. */
    fun isDir(path: String): Boolean

    /** The names in the folder [dir], or null when it cannot be listed. */
    fun list(dir: String): List<String>?

    /** A folder is made at [path], with the folders above it. Whether it is there is asked afterwards with [isDir]. */
    fun makeDir(path: String)

    /** [from] is renamed to [to]; never replaces what is at [to]. True when the rename was made. */
    fun renameNoReplace(from: String, to: String): Boolean

    /** The folder at [path], found empty just before, goes. Whether it went is asked afterwards with [exists]. */
    fun removeEmptiedDir(path: String)
}

/**
 * The host's side of a followed server move on the iPhone (design §4.4, [NamespaceMover]): Android's
 * `AndroidNamespaceMover`, rule for rule, over `<base>/ns/<originKey>/<userId>/`. Every account folder under the old
 * address's folder is moved into the new address's folder (one rename each: whole or not at all), then the emptied old
 * folder goes. It is called again after a crash or a failure, so nothing at the old address is success, a part-done move
 * is finished from where it stopped, and an account folder at BOTH addresses is never merged or overwritten: that is a
 * failure, and the new address stays closed.
 *
 * Where it differs from Android, and why: every rename is one that never replaces what is at the target
 * ([NamespaceFiles.renameNoReplace]); Java's `File.renameTo` replaces an EMPTY folder there, which Android's code avoids
 * by looking first. A file system that refuses answers false here, and false is the failure.
 *
 * Folder names: the origin is canonicalised and hashed ([OriginCanon.originKey]), so one origin spelt two ways is one
 * folder and no origin climbs out of `ns/`; an account id is passed through [OriginCanon.pathSafe], which keeps a plain
 * id and turns anything else into a digest.
 */
internal class NamespaceMove(private val base: String, private val files: NamespaceFiles) : NamespaceMover {
    /** The folder of [origin]'s accounts. */
    fun originDir(origin: String): String = "$base/ns/${OriginCanon.pathSafe(OriginCanon.originKey(origin))}"

    /** The folder of [userId]'s things at [origin]. */
    fun accountDir(origin: String, userId: String): String = "${originDir(origin)}/${OriginCanon.pathSafe(userId)}"

    override fun onMoved(from: String, to: String): Boolean {
        val old = originDir(from)
        val new = originDir(to)
        if (old == new) return true
        if (!files.exists(old)) return true
        if (!files.isDir(old)) return false
        if (files.exists(new) && !files.isDir(new)) return false
        // The usual case: nothing at the new address yet, and the whole folder moves in one rename.
        if (!files.exists(new) && files.renameNoReplace(old, new)) return true
        if (!files.isDir(new)) {
            files.makeDir(new)
            if (!files.isDir(new)) return false
        }
        val children = files.list(old) ?: return false
        for (child in children) {
            val target = "$new/$child"
            if (files.exists(target)) return false
            if (!files.renameNoReplace("$old/$child", target)) return false
        }
        // Everything moved: the old folder must be gone for the move to count (a later call then sees nothing there).
        if (files.list(old)?.isEmpty() != true) return false
        files.removeEmptiedDir(old)
        return !files.exists(old)
    }
}
