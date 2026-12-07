package io.silencelen.andvari.core.app.content

import io.silencelen.andvari.core.app.ActionResult
import io.silencelen.andvari.core.app.PasskeyQueue
import io.silencelen.andvari.core.app.SaveQueueStore
import io.silencelen.andvari.core.app.WaitingPasskey
import io.silencelen.andvari.core.client.OriginCanon
import io.silencelen.andvari.core.client.PasskeyRecord
import io.silencelen.andvari.core.crypto.Bytes
import kotlinx.coroutines.CancellationException

/**
 * The content's reader of the passkeys the iPhone's AutoFill extension made ([PasskeyQueue]), called where the queue of
 * saves is read (after a completed sync, at a return to the foreground) while the content is open and read since the
 * unlock. The site already holds the other half of each one, so an entry is removed only once the personal vault holds
 * its passkey as the server took it; every doubt keeps the entry as it is:
 *  - a listing that cannot be read changes nothing;
 *  - another account's entry, or this account's at another server, is never opened, judged or removed;
 *  - an entry of this account that does not open or does not read back stays, and the next one is read;
 *  - while locked nothing is judged; a save that cannot be made now ends the read, one refused keeps its entry.
 * This account's entries go oldest first by the time they were made ([WaitingPasskey.madeAtMs]), so of two passkeys for
 * the same user at one site the newer stands in the login and the older is in its earlier version.
 */
internal class ContentPasskeys(private val store: SaveQueueStore, private val records: LocalRecords) {
    /** Where the personal vault stands for one passkey: its credential id with its own private key. */
    enum class Held {
        /** No login of the personal vault holds it. */
        NO,

        /** A login holds it, with a change this device has not yet had taken by the server. */
        WAITING,

        /** A login holds it as the server took it. */
        TAKEN,
    }

    /** What opening one entry came to. */
    sealed interface Opened {
        class Ours(val waiting: WaitingPasskey) : Opened

        /** The account is locked: nothing can be told about any entry now. */
        object Locked : Opened

        /** Another account's, or another server's, by its outside or by its seal. */
        object NotOurs : Opened

        /** Ours by its outside, but it does not open, or what it holds does not read back. */
        object Broken : Opened
    }

    /**
     * Read the store as this account at [origin]. [alive] says whether the content is still open; [held] says where the
     * personal vault stands for a passkey (the same credential id with the same private key); [save] writes one passkey
     * with the page it was made on. A throw of [held] or [save] ends the read with every entry still waiting. Never
     * throws but for a cancellation.
     */
    suspend fun read(origin: String, alive: () -> Boolean, held: (PasskeyRecord) -> Held, save: suspend (PasskeyRecord, String?) -> ActionResult) {
        if (!alive()) return
        val here = runCatching { OriginCanon.canonicalOrigin(origin) }.getOrNull() ?: return
        val entries = try {
            store.entriesStrict()
        } catch (c: CancellationException) {
            throw c
        } catch (e: Exception) {
            return
        }
        val ours = ArrayList<Pair<String, WaitingPasskey>>()
        for ((id, bytes) in entries) {
            when (val o = open(here, bytes)) {
                Opened.Locked -> return
                Opened.NotOurs, Opened.Broken -> Unit
                is Opened.Ours -> ours += id to o.waiting
            }
        }
        ours.sortWith(compareBy<Pair<String, WaitingPasskey>> { it.second.madeAtMs }.thenBy { it.first })
        // A user at a site (site id and user handle) whose earlier entry of this read waits for the server: their later
        // entries would replace it in the same login, so they wait for a later read.
        val behind = HashSet<Pair<String, String>>()
        for ((id, waiting) in ours) {
            if (!alive()) return
            val passkey = waiting.passkey
            val user = passkey.rpId to passkey.userHandle
            if (user in behind) continue
            val waitsForServer = try {
                when (held(passkey)) {
                    // Written before and taken: only the entry is left to go (a write whose removal a process end cut short).
                    Held.TAKEN -> {
                        runCatching { store.remove(id) }
                        false
                    }
                    // Written and not yet taken: kept until the server has it.
                    Held.WAITING -> true
                    Held.NO -> when (save(passkey, waiting.site)) {
                        is ActionResult.Ok -> if (alive() && held(passkey) == Held.TAKEN) {
                            runCatching { store.remove(id) }
                            false
                        } else {
                            true
                        }
                        // Not now (locked, not read, another passkey save under way): the next read tries again.
                        is ActionResult.NotDone -> return
                        // Refused (stopped, no personal vault, read-only, a write that failed): the entry stays, the next is read.
                        else -> false
                    }
                }
            } catch (c: CancellationException) {
                throw c
            } catch (e: Throwable) {
                // Nothing can be told now: every entry left stays as it is.
                return
            }
            if (waitsForServer) behind += user
        }
    }

    /** One entry as this account at [here] (a canonical origin): the outside is judged before the seal is touched. */
    fun open(here: String, bytes: ByteArray): Opened {
        val outside = PasskeyQueue.outside(bytes) ?: return Opened.NotOurs
        if (outside.userId != records.userId || outside.origin != here) return Opened.NotOurs
        val sealed = runCatching { Bytes.fromB64(outside.sealed) }.getOrNull() ?: return Opened.Broken
        return when (val o = records.openQueued(sealed)) {
            Unsealed.Locked -> Opened.Locked
            Unsealed.NotOurs -> Opened.NotOurs
            Unsealed.Failed -> Opened.Broken
            is Unsealed.Plain -> try {
                PasskeyQueue.inside(o.bytes, here, records.userId)?.let { Opened.Ours(it) } ?: Opened.Broken
            } finally {
                o.bytes.fill(0)
            }
        }
    }
}
