package io.silencelen.andvari.core.app.engine

import io.silencelen.andvari.core.client.DeviceState
import io.silencelen.andvari.core.crypto.Bytes
import io.silencelen.andvari.core.crypto.CryptoProvider
import kotlinx.atomicfu.locks.SynchronizedObject
import kotlinx.atomicfu.locks.synchronized

/**
 * The records of what a lock overtook ([io.silencelen.andvari.core.app.content.ContentStores.UNSAVED]) that outlast an
 * end of their account on this device: a sign-out, or a policy's removal of the copy. After a sign-out the account is
 * no longer among the ones the device holds ([EngineAppApi.HELD_KEY]), so "Forget this server" finds such a record only
 * here ([namesAt]), and takes it with everything else of that server.
 *
 * Kept in the device state under [KEY], one line per record: the record's own name before its suffix (`kept-` and 32
 * hex digits, as [io.silencelen.andvari.core.client.items.ItemCacheNames.keptPrefix] makes it from the server's address
 * and the account's id) and, after a space, a tag of 32 hex digits: the start of a SHA-256 of the server's address and
 * that name. No account name, user id or address stands there. A line goes when its record goes ([gone]: the server or
 * the account forgotten, the account deleted, or the line told and reported), and the key goes with its last line.
 * A state that cannot be read or written keeps nothing here, and nothing throws.
 */
internal class EngineUnsavedKept(private val state: DeviceState, private val crypto: CryptoProvider) {
    private val lock = SynchronizedObject()

    private fun tag(origin: String, name: String): String =
        Bytes.toHexLower(crypto.sha256("$TAG_CONTEXT|$origin|$name".encodeToByteArray())).take(32)

    /**
     * [name], a record kept at [origin], is noted. A line whose record no longer holds anything ([holds] false) goes
     * at the same time; [holds] is asked outside this class's lock.
     */
    fun note(origin: String, name: String, holds: (String) -> Boolean) {
        if (!isName(name)) return
        val stale = lines().map { it.first }.filter { it != name && !runCatching { holds(it) }.getOrDefault(true) }.toSet()
        val line = name to tag(origin, name)
        edit { all -> all.filterNot { it.first in stale || it.first == name } + line }
    }

    /** The records noted at [origin]; another server's stay where they are. */
    fun namesAt(origin: String): List<String> = lines().filter { it.second == tag(origin, it.first) }.map { it.first }

    /** The record [name] is gone: its line goes. */
    fun gone(name: String) = edit { all -> all.filterNot { it.first == name } }

    private fun lines(): List<Pair<String, String>> = runCatching { read() }.getOrDefault(emptyList())

    private fun read(): List<Pair<String, String>> = state.get(KEY).orEmpty().split('\n').mapNotNull { line ->
        val parts = line.split(' ')
        if (parts.size == 2 && isName(parts[0]) && isHex32(parts[1])) parts[0] to parts[1] else null
    }

    private fun edit(change: (List<Pair<String, String>>) -> List<Pair<String, String>>) {
        synchronized(lock) {
            runCatching {
                val now = read()
                val next = change(now).distinctBy { it.first }
                if (next != now) state.set(KEY, next.joinToString("\n") { "${it.first} ${it.second}" }.ifEmpty { null })
            }
        }
    }

    internal companion object {
        /** The device state's key of these lines. */
        const val KEY = "ovh.content.unsaved-kept"

        private const val TAG_CONTEXT = "andvari-unsaved-kept-v1"
        private const val NAME_START = "kept-"

        private fun isHex32(s: String): Boolean = s.length == 32 && s.all { it in '0'..'9' || it in 'a'..'f' }

        /** A record's name as the content's stores make it: `kept-` and 32 hex digits. */
        fun isName(s: String): Boolean = s.startsWith(NAME_START) && isHex32(s.removePrefix(NAME_START))
    }
}
