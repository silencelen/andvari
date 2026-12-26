package io.silencelen.andvari.desktop.trust

import io.silencelen.andvari.core.app.AppPhase
import io.silencelen.andvari.core.app.KeepOffCheck
import io.silencelen.andvari.core.app.content.ContentStores
import io.silencelen.andvari.core.app.content.KeptSwitch
import io.silencelen.andvari.core.client.items.MovePlan
import io.silencelen.andvari.core.model.wire.WireJson
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.test.fail

/** The phases a switch of "Keep me signed in" is met in, for the matrix runs. */
internal enum class MatrixPhase { ENTRY, LOCKED, OPEN, NO_VAULT, STOPPED, REMOVE_IT }

/** Whether the records of work at rest can be read: made on the product's roads, or a folder in place of each file. */
internal enum class MatrixState { READABLE, UNREADABLE }

/** One case of the matrix standing in its phase: the run, the account's key, and the server's item count before the queued change. */
internal class MatrixCase(val r: SparesRun, val key: String, val sent: Int, val phase: MatrixPhase, val state: MatrixState) {
    val what: String get() = "$phase/$state"
}

/**
 * The matrix rig over [SparesRig]: each kind of work put at rest, readable or not, then the app brought to a phase, and
 * the files, the store's held records and the asks read before and after a switch.
 *
 * Kinds made readable here: kept saves with their file set, a kept move, a half-done restore, a loss line said by the
 * content, and the own copy's queue. Offer sends with their marks are made unreadable only: their record is written
 * only when a put went and its answer was lost, and this rig's server answers a push it does not take with no
 * connection, never with a lost answer.
 */
internal object KeepOffMatrix {
    /** A half-done restore record, as the restore writes it: a vault was started and none of its batches came back done. */
    const val RESTORE_RECORD = """{"restore-1":"{\"fileId\":\"file-1\",\"started\":[\"vault-1\"],\"restored\":{},\"refused\":{}}"}"""

    val RECORD_KINDS = listOf(
        ContentStores.KEPT_SAVES, ContentStores.MOVES, ContentStores.FILES, ContentStores.RESTORES,
        ContentStores.OFFER_SENDS, ContentStores.OFFER_MARKS, ContentStores.UNSHOWN_LINES,
    )
    val READABLE_KINDS = listOf(ContentStores.KEPT_SAVES, ContentStores.FILES, ContentStores.MOVES, ContentStores.RESTORES, ContentStores.UNSHOWN_LINES)

    /** What the locked, stopped and Remove-it yes name besides the copy: every kind of record but the loss lines. */
    val NAMED = RECORD_KINDS - ContentStores.UNSHOWN_LINES

    fun kinds(state: MatrixState): List<String> = if (state == MatrixState.READABLE) READABLE_KINDS else RECORD_KINDS

    fun rec(key: String, kind: String) = "kept-$key$kind"

    /** Runs [body] for each state; every state runs, and the failures of all are given together, each naming its case. */
    suspend fun matrix(states: List<MatrixState>, body: suspend (MatrixState) -> Unit) {
        val failed = ArrayList<String>()
        for (s in states) {
            try {
                body(s)
            } catch (e: AssertionError) {
                failed += "[$s] ${e.message}"
            }
        }
        if (failed.isNotEmpty()) throw AssertionError(failed.joinToString("\n"))
    }

    private fun sha256(b: ByteArray): String = java.security.MessageDigest.getInstance("SHA-256").digest(b).joinToString("") { "%02x".format(it) }

    /** Every file and folder under the app's folder, by path (a folder ends in a slash), each file with its bytes' sha256. */
    fun SparesRun.disk(): Map<String, String> =
        dir.walkTopDown().filter { it != dir }.associate { f ->
            (f.relativeTo(dir).invariantSeparatorsPath + if (f.isDirectory) "/" else "") to (if (f.isFile) sha256(f.readBytes()) else "")
        }.toSortedMap()

    /** The entry of the content's or the copies' folder a path lies in (a record, a file set, a copy, a journal); null for any other path. */
    fun entryOf(path: String): String? {
        val parts = path.trimEnd('/').split('/')
        val i = parts.indexOfFirst { it == "content" || it == "vault-cache" }
        return if (i >= 0 && i + 1 < parts.size) parts[i + 1] else null
    }

    fun entries(disk: Map<String, String>): Set<String> = disk.keys.mapNotNull { entryOf(it) }.toSet()

    /** The entries any path was removed from. */
    fun removed(before: Map<String, String>, after: Map<String, String>): Set<String> = (before.keys - after.keys).mapNotNull { entryOf(it) }.toSet()

    fun isJournal(name: String) = listOf("-wal", "-shm", "-journal").any { name.endsWith(it) }

    fun assertInSet(gone: Set<String>, set: Set<String>, what: String) =
        assertEquals(emptySet(), gone - set, "$what: every path removed is in the switch's set; removed $gone, set $set")

    /**
     * The records and file sets this computer's store holds for the run, read from its two holders by their field names
     * through reflection: each by name, with the holder's identity and whether it is carried in memory.
     */
    fun SparesRun.held(): Map<String, Pair<Int, Any?>> {
        val c = home.content
        fun of(field: String): Map<String, Pair<Int, Any?>> =
            (c.javaClass.getDeclaredField(field).apply { isAccessible = true }.get(c) as Map<*, *>).entries.associate { (k, v) ->
                "$field:$k" to (System.identityHashCode(v) to v?.javaClass?.methods?.firstOrNull { it.name == "getCarried" }?.invoke(v))
            }
        return of("records") + of("blobSets")
    }

    fun SparesRun.key(): String = assertNotNull(KeptSwitch.keyOf(assertNotNull(files.last, "bed: a copy was opened").first), "bed: the copy's key")

    /**
     * A move into another vault kept to finish, as a lock that cut it short leaves it. The bed only: the content's move
     * store is reached by its field names through reflection, since no road makes a move stop half way.
     */
    fun SparesRun.keepAMove() {
        val content = assertNotNull(api.content, "bed: the vault is open")
        val controller = content.javaClass.getDeclaredField("controller").apply { isAccessible = true }.get(content)
        val moves = controller.javaClass.getDeclaredField("moves").apply { isAccessible = true }.get(controller)
        val plan = MovePlan("plan-1", "item-1", "vault-1", 1L, "vault-2", "item-2", true, emptyList())
        val mint: () -> MovePlan? = { plan }
        val prepared = moves.javaClass.methods.first { it.name == "prepare" }.invoke(moves, "item-1", 1L, "vault-2", true, false, mint)
        assertEquals("Run", prepared?.javaClass?.simpleName, "bed: the move is prepared")
        assertEquals(1, content.movesWaiting(), "bed: the move is kept to finish")
    }

    /** Readable work of every kind the rig reaches, the vault open: a kept save and its file, a move, a half-done restore, a loss line. */
    suspend fun SparesRun.placeReadable(key: String, lines: Boolean = true) {
        with(SparesRig) {
            keepASave()
            keepAMove()
            assertTrue(home.content.storage.record(rec(key, ContentStores.RESTORES)).write(RESTORE_RECORD.encodeToByteArray()), "bed: the restore's record is written")
            if (lines) sayALossLine()
        }
    }

    /**
     * The loss lines' record made a folder at rest while the vault is locked, so the next opening meets it as a damaged
     * record: the open content owns that record and rewrites it from what it carries, so one made behind its back while
     * it is open would be its to replace at the next lock.
     */
    fun SparesRun.unreadableLinesAtRest(key: String) {
        val folder = assertNotNull(dir.walkTopDown().firstOrNull { it.name == rec(key, ContentStores.KEPT_SAVES) }?.parentFile, "bed: the content's folder")
        val f = java.io.File(folder, rec(key, ContentStores.UNSHOWN_LINES))
        if (f.isFile) assertTrue(f.delete(), "bed: the lines' file is removed")
        assertTrue(f.isDirectory || f.mkdir(), "bed: a folder stands in place of the loss lines' record")
    }

    /**
     * Every kind of record but the loss lines ([unreadableLinesAtRest]), written through this computer's store, then made
     * a folder in place of its file (a file set: of one of its files).
     */
    fun SparesRun.placeUnreadable(key: String) {
        for (suffix in RECORD_KINDS - ContentStores.UNSHOWN_LINES) {
            val name = rec(key, suffix)
            val f = if (suffix == ContentStores.FILES) {
                val id = java.util.UUID.randomUUID().toString()
                assertTrue(home.content.storage.blobs(name).put(id, byteArrayOf(1, 2, 3)), "bed: a file of the set is written")
                assertNotNull(dir.walkTopDown().firstOrNull { it.name == id && it.isFile && it.parentFile.name == name }, "bed: the set's file is on disk")
            } else {
                home.content.storage.record(name).write(byteArrayOf(1, 2, 3))
                assertNotNull(dir.walkTopDown().firstOrNull { it.name == name && it.isFile }, "bed: the $suffix record's file is on disk")
            }
            assertTrue(f.delete(), "bed: the $suffix file is removed")
            assertTrue(f.mkdir(), "bed: a folder stands in its place")
        }
    }

    fun SparesRun.assertPlaced(key: String, state: MatrixState, what: String) {
        val now = entries(disk())
        for (k in kinds(state)) assertTrue(rec(key, k) in now, "bed: $what: the $k work is at rest; at rest: $now")
        assertTrue(KeptSwitch.copyName(key) in now, "bed: $what: the copy is at rest; at rest: $now")
    }

    /** A fresh world with work of every kind at rest in [state], the own copy's queue among it, brought to [phase]. */
    suspend fun setUp(phase: MatrixPhase, state: MatrixState): MatrixCase = with(SparesRig) {
        val what = "$phase/$state"
        val r = fresh("k-${phase.name.lowercase()}-${state.name.lowercase()}")
        r.copyAtRest()
        val sent = r.queueAChange()
        val (name, user) = assertNotNull(r.files.last, "bed: a copy was opened")
        val key = r.key()
        if (phase == MatrixPhase.STOPPED) {
            if (state == MatrixState.READABLE) r.placeReadable(key, lines = false) else r.placeUnreadable(key)
            r.lock()
            r.markStopped(name, user)
            if (state == MatrixState.UNREADABLE) r.unreadableLinesAtRest(key)
            r.unlock()
            if (state == MatrixState.READABLE) r.sayALossLine()
        } else if (state == MatrixState.READABLE) {
            r.placeReadable(key)
        } else {
            r.placeUnreadable(key)
            r.lock()
            r.unreadableLinesAtRest(key)
            r.unlock()
        }
        r.assertPlaced(key, state, what)
        val run = when (phase) {
            MatrixPhase.ENTRY -> r.also { it.serverEndsThenSignInAgain() }
            MatrixPhase.OPEN, MatrixPhase.STOPPED -> r
            MatrixPhase.LOCKED -> {
                r.lock()
                r.api.close()
                start(r.dir, r.instance, r.server).also { s ->
                    assertEquals(AppPhase.LOCKED, s.api.snapshot.phase, "bed: $what: the restart opens on the lock screen")
                    assertTrue(s.m.keepSignIn.value, "bed: $what: the switch reads on, the account's own")
                }
            }
            MatrixPhase.NO_VAULT -> {
                r.lock()
                r.state.set(POLICY_KEY + r.instance.origin, "not a policy")
                r.server.policyDown = true
                r.unlock()
                assertNull(r.api.content, "bed: $what: the kept policy cannot be read, so no vault is composed")
                r
            }
            MatrixPhase.REMOVE_IT -> r.restartWithDamagedSettings().also { s -> assertTrue(s.m.keepUnknown.value, "bed: $what: the settings cannot be read") }
        }
        MatrixCase(run, key, sent, phase, state)
    }

    suspend fun MatrixCase.switchOff() {
        r.m.setKeepSignIn(false)?.join()
        r.m.onSnapshot(r.api.snapshot)
    }

    suspend fun MatrixCase.yes() {
        assertNotNull(r.m.keepOffAsked.value, "$what: the switch-off asks")
        r.m.keepOffConfirmed()?.join()
        r.m.onSnapshot(r.api.snapshot)
    }

    /** The switch turned off: its question [which] is up, nothing changes while it is; Cancel leaves every file and the switch as they were. */
    suspend fun MatrixCase.askThenCancel(before: Map<String, String>, which: String, expect: (KeepOffCheck) -> Boolean) {
        switchOff()
        val ask = assertNotNull(r.m.keepOffAsked.value, "$what: the switch-off asks first")
        assertTrue(expect(ask), "$what: the question is the $which one (locked ${ask.locked}, stopped ${ask.stoppedAtJump})")
        assertTrue(r.m.keepSignIn.value, "$what: the switch stays on while it asks")
        assertEquals(before, r.disk(), "$what: nothing changes while it asks")
        r.m.keepOffStay()
        r.m.onSnapshot(r.api.snapshot)
        assertNull(r.m.keepOffAsked.value, "$what: Cancel puts the question away")
        assertTrue(r.m.keepSignIn.value, "$what: Cancel leaves the switch on")
        assertEquals(before, r.disk(), "$what: Cancel changes no file, by path and sha256")
    }

    /** No ask and nothing read: the switch is off and every work file of the account stays at rest. */
    fun MatrixCase.assertSparedUnasked(before: Map<String, String>) {
        assertFalse(r.m.keepSignIn.value, "$what: the switch is off")
        assertNull(r.m.keepOffAsked.value, "$what: nothing is asked")
        val after = r.disk()
        val gone = removed(before, after)
        assertEquals(emptySet(), gone.filter { KeptSwitch.keyOf(it) != null }.toSet(), "$what: with no ask and nothing read, no work file is removed")
        assertInSet(gone, r.home.switchDeletes, what)
        val now = entries(after)
        for (k in kinds(state)) assertTrue(rec(key, k) in now, "$what: the $k work stays at rest")
        assertTrue(KeptSwitch.copyName(key) in now, "$what: the copy with its queue stays at rest")
    }

    /** No ask: what left the disk is in the set and was READ: it reads in this run, and the content carries it. */
    fun MatrixCase.assertGoneOnlyRead(before: Map<String, String>) {
        val after = r.disk()
        val gone = removed(before, after)
        assertInSet(gone, r.home.switchDeletes, what)
        val storage = r.home.content.storage
        for (e in gone.filter { KeptSwitch.keyOf(it) == key }) {
            when {
                e.startsWith("vault-") || e == rec(key, ContentStores.APPLIED) -> {}
                e == rec(key, ContentStores.UNSAVED) -> fail("$what: the lock note never goes")
                e == rec(key, ContentStores.FILES) -> assertTrue(storage.blobs(e).ids().isNotEmpty(), "$what: the file set left the disk READ: it reads in this run")
                else -> assertNotNull(storage.record(e).read(), "$what: $e left the disk READ: it reads in this run")
            }
        }
        val content = assertNotNull(r.api.content, "$what: the vault stays composed")
        assertEquals(1, content.keptSavesWaiting(), "$what: the kept save is carried into the run")
        assertEquals(1, content.movesWaiting(), "$what: the kept move is carried into the run")
        assertEquals(RESTORE_RECORD, storage.record(rec(key, ContentStores.RESTORES)).read()?.decodeToString(), "$what: the half-done restore is carried as it was")
        assertTrue(SparesRig.LOSS_LINE in r.carried(), "$what: the loss line is carried; carried: ${r.carried()}")
    }

    /** The copy's queue was READ: with the server back, its change is sent. */
    suspend fun MatrixCase.assertQueueSent() {
        r.server.pushDown = false
        assertNotNull(r.api.content, "$what: a vault is composed").syncQuietly()
        assertTrue(r.server.items.size > sent, "$what: the copy's queue was READ: its change is sent; ${r.server.items.size} items, $sent before")
    }

    /**
     * After a yes: exactly what the line names is gone (the copy with its journals, every named kind, the applied saves),
     * every other entry of the account stays, the loss lines too unless [linesAsked] (checked on their own then), and
     * every path removed is in [set].
     */
    fun MatrixCase.assertYes(before: Map<String, String>, set: Set<String>, linesAsked: Boolean) {
        assertNull(r.m.keepOffAsked.value, "$what: yes puts the question away")
        assertFalse(r.m.keepSignIn.value, "$what: yes turns the switch off")
        val after = r.disk()
        val was = entries(before).filter { KeptSwitch.keyOf(it) == key }.toSet()
        val now = entries(after)
        val named = NAMED.map { rec(key, it) }.toSet() + rec(key, ContentStores.APPLIED)
        val gone = was.filter { it.startsWith("vault-") || it in named }.toSet()
        assertTrue(KeptSwitch.copyName(key) in gone, "bed: $what: the copy was at rest")
        for (e in gone) assertFalse(e in now, "$what: yes deletes $e, which its line names; left: $now")
        val lines = rec(key, ContentStores.UNSHOWN_LINES)
        for (e in was - gone - (if (linesAsked) setOf(lines) else emptySet())) assertTrue(e in now, "$what: yes leaves $e, which its line does not name; left: $now")
        if (!linesAsked) assertTrue(lines in now, "$what: the loss lines are spared at rest")
        assertInSet(removed(before, after), set, what)
    }

    /** The locked and open lines name "messages": on their yes the loss lines' record is deleted and the lock note's mark drops them. */
    fun MatrixCase.assertLinesAsked() {
        val now = entries(r.disk())
        assertFalse(rec(key, ContentStores.UNSHOWN_LINES) in now, "$what: the yes names the loss lines (\"messages\"), so their record is deleted; left: $now")
        assertEquals(0, r.markOnDisk(key), "$what: the lock note's mark drops the deleted lines")
    }

    /** The mark of unshown lines in the account's lock note on disk: 0 with no note; null where the note does not read as plain JSON. */
    fun SparesRun.markOnDisk(key: String): Int? {
        val f = dir.walkTopDown().firstOrNull { it.isFile && it.name == rec(key, ContentStores.UNSAVED) } ?: return 0
        return runCatching { WireJson.json.parseToJsonElement(f.readText()).jsonObject["unshown"]?.jsonPrimitive?.intOrNull ?: 0 }.getOrNull()
    }

    /** The lines of loss the open content carries until shown, reached by their field name through reflection. */
    fun SparesRun.carried(): List<String> {
        val content = assertNotNull(api.content, "the vault is open")
        val controller = content.javaClass.getDeclaredField("controller").apply { isAccessible = true }.get(content)
        val field = controller.javaClass.getDeclaredField("carriedLines").apply { isAccessible = true }
        return (field.get(controller) as Collection<*>).map { it.toString() }
    }

    /** The opening says the loss line itself, once, and no other line for it. */
    fun SparesRun.assertSaidOnce(what: String) {
        val lines = carried()
        assertEquals(1, lines.count { it == SparesRig.LOSS_LINE }, "$what: the line is carried once; carried: $lines")
        assertEquals(emptyList(), lines.filter { it != SparesRig.LOSS_LINE }, "$what: no other line is said for it; carried: $lines")
        assertEquals(SparesRig.LOSS_LINE, api.content?.state?.notice, "$what: the opening tells the line itself")
    }

    /** The spared line is counted: in its record at rest, or by the lock note's mark (which counts lines with no record at rest). */
    fun SparesRun.assertLineCounted(key: String, what: String) {
        val atRest = rec(key, ContentStores.UNSHOWN_LINES) in entries(disk())
        val mark = markOnDisk(key)
        assertTrue(atRest, "$what: the line is spared at rest; mark: $mark")
        assertTrue(atRest || (mark ?: 0) >= 1, "$what: the spared line is counted, in its record at rest or by the mark; at rest: $atRest, mark: $mark")
    }
}
