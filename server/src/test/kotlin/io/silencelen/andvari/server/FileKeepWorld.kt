package io.silencelen.andvari.server

import io.ktor.client.HttpClient
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsBytes
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpMethod
import io.ktor.server.testing.testApplication
import io.silencelen.andvari.core.model.wire.MutationResult
import io.silencelen.andvari.core.model.wire.WireJson
import io.silencelen.andvari.core.trust.LogEntry
import io.silencelen.andvari.core.trust.MemberRole
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** One uploaded file: its id and the exact body the device sent (the 24-byte header, then the ciphertext). */
class SentFile(val id: String, val bytes: ByteArray)

/** Whether [f]'s row is stored on [s]. */
fun fileRowStored(s: Services, f: SentFile): Boolean = s.db.read { db -> s.attachments.rowById(db, f.id) } != null

/** Whether [f]'s file is on [s]'s disk. */
fun fileOnDisk(s: Services, f: SentFile): Boolean = s.attachments.file(f.id).isFile

/** [f] is still stored on [s]: its row and its file on disk. */
fun assertFileKept(s: Services, f: SentFile, why: String) {
    assertTrue(fileRowStored(s, f), "$why: the file's row must still be stored")
    assertTrue(fileOnDisk(s, f), "$why: the file must still be on disk")
}

/** [f] is gone from [s]: no row and no file on disk. */
fun assertFileGone(s: Services, f: SentFile, why: String) {
    assertTrue(!fileRowStored(s, f), "$why: the file's row must be removed")
    assertTrue(!fileOnDisk(s, f), "$why: the file must be removed from disk")
}

/** Every attachment row on [s] has its file on disk: no download can find a row without its bytes. */
fun assertRowsHaveFiles(s: Services, why: String) {
    val ids = s.db.read { db -> db.queryAll("SELECT attachmentId FROM attachments") { it.getString(1) } }
    assertEquals(emptyList(), ids.filter { !s.attachments.file(it).isFile }, "$why: every stored row has its file on disk")
}

/**
 * One server for one test, on a clock the test moves by hand, driven through its real routes. People made with
 * [member] get a fresh access token whenever [later] moves the clock (an access token lives one hour).
 */
class FileKeepWorld(val s: Services, val clock: MutableClock, val c: HttpClient) {
    private val people = ArrayList<Me>()

    /** The grace a released or never-named file keeps. */
    val grace: Long get() = FileKeepSeam.graceMs(s)

    suspend fun member(email: String): Me = Flow.member(c, s, email).also { people += it }

    /** [me] is gone (its account was deleted): no fresh token for it any more. */
    fun forget(me: Me) {
        people.remove(me)
    }

    /** Move the clock by [ms] and give every person a fresh access token on the same device. */
    fun later(ms: Long) {
        clock.advance(ms)
        for (me in people) {
            val token = s.db.tx { db -> s.sessions.issue(db, me.userId, me.deviceId, "linux", passwordLogin = true).accessToken }
            me.session = me.session!!.copy(accessToken = token)
        }
    }

    /** A shared vault owned by [owner], with each of [writers] added as a writer. */
    suspend fun sharedVault(owner: Me, vararg writers: Me): SharedVault =
        SharedVault(c, s, owner).create().also { v -> for (w in writers) v.add(w, MemberRole.WRITER) }

    /** The owner deletes [v] (its grace starts). */
    suspend fun deleteVault(v: SharedVault) {
        v.ok(v.owner, LogEntry.Delete(v.vaultId, v.next, v.head, v.owner.userId, v.at, b16()))
    }

    /** Upload a file of [cipher] ciphertext bytes filled with [fill], bound to [itemId] in [vaultId]; it must be taken. */
    suspend fun send(me: Me, vaultId: String, itemId: String, fill: Byte, cipher: Int = 64, id: String = uuid()): SentFile {
        val bytes = attachmentBytes(cipher, fill)
        val r = c.upload(me.token, id, vaultId, itemId, bytes)
        assertEquals(200, r.status.value, r.bodyAsText())
        return SentFile(id, bytes)
    }

    /** One put of [itemId] naming [files]. */
    suspend fun put(me: Me, vaultId: String, itemId: String, files: List<SentFile>, base: Long, blob: String = "QUJD"): MutationResult =
        c.putItem(me, vaultId, itemId = itemId, attachmentIds = files.map { it.id }, blob = blob, base = base)

    /** One delete of [itemId]; it must be applied. */
    suspend fun delete(me: Me, vaultId: String, itemId: String, base: Long) {
        val r = c.deleteItem(me, vaultId, itemId, base)
        assertEquals("applied", r.status, "the delete is applied: ${r.reason}")
    }

    /** "Delete forever" of a tombstoned item; it must be taken. */
    suspend fun deleteForever(me: Me, itemId: String) {
        val r = c.call(HttpMethod.Post, "/api/v1/items/$itemId/purge", null, me.token)
        assertEquals(200, r.status.value, r.bodyAsText())
    }

    /** The item's current rev on the server. */
    fun rev(itemId: String): Long = s.db.read { db -> Items.byId(db, itemId)!!.rev }

    /** The item's stored row, or null when it is gone. */
    fun item(itemId: String) = s.db.read { db -> Items.byId(db, itemId) }

    fun sweep() = FileKeepSeam.sweepFiles(s)

    fun stored(f: SentFile): Boolean = fileRowStored(s, f)

    fun assertKept(f: SentFile, why: String) = assertFileKept(s, f, why)

    fun assertGone(f: SentFile, why: String) = assertFileGone(s, f, why)

    fun assertEveryRowHasItsFile(why: String) = assertRowsHaveFiles(s, why)

    suspend fun download(me: Me, f: SentFile): HttpResponse = c.call(HttpMethod.Get, "/api/v1/attachments/${f.id}", token = me.token)

    /** [me] downloads [f] and gets exactly the bytes that were uploaded. */
    suspend fun assertDownloads(me: Me, f: SentFile, why: String) {
        val r = download(me, f)
        assertEquals(200, r.status.value, "$why: the download is served (${r.bodyAsText().take(200)})")
        assertContentEquals(f.bytes, r.bodyAsBytes(), "$why: the download is the upload, byte for byte")
    }

    /** The kept versions of [itemId] as [me] reads them: rev to blob, newest first. */
    suspend fun versions(me: Me, itemId: String): List<Pair<Long, String>> {
        val r = c.call(HttpMethod.Get, "/api/v1/items/$itemId/versions", token = me.token)
        assertEquals(200, r.status.value, r.bodyAsText())
        return WireJson.json.parseToJsonElement(r.bodyAsText()).jsonObject["versions"]!!.jsonArray.map {
            val o = it.jsonObject
            o["rev"]!!.jsonPrimitive.long to o["blob"]!!.jsonPrimitive.content
        }
    }

    /** The storage [me] is shown as used, as `GET /sync` reports it (`quota.accountBytes.used`). */
    suspend fun shownUsedBytes(me: Me): Long {
        val r = c.call(HttpMethod.Get, "/api/v1/sync?since=0", token = me.token)
        assertEquals(200, r.status.value, r.bodyAsText().take(200))
        val quota = assertNotNull(WireJson.json.parseToJsonElement(r.bodyAsText()).jsonObject["quota"] as? JsonObject, "the sync answer carries the meters")
        return quota["accountBytes"]!!.jsonObject["used"]!!.jsonPrimitive.long
    }

    /** No attachment row is left in [vaultId]. */
    fun assertNoRowsIn(vaultId: String, why: String) {
        assertNull(
            s.db.read { db -> db.queryOne("SELECT attachmentId FROM attachments WHERE vaultId=? LIMIT 1", vaultId) { it.getString(1) } },
            "$why: no attachment row is left in the vault",
        )
    }
}

/** A restore body (`POST /items/{id}/restore`). */
fun fileKeepRestoreBody(files: List<SentFile>, blob: String = "UmVz", fv: Int = 2): String =
    """{"formatVersion":$fv,"attachmentIds":${files.joinToString(",", "[", "]") { "\"${it.id}\"" }},"blob":"$blob"}"""

/** One test on a fresh server whose instance is set up, with a clock at a fixed start. */
fun fileKeepTest(body: suspend FileKeepWorld.() -> Unit) = testApplication {
    val clock = MutableClock(1_800_000_000_000L)
    val s = TestKit.services(clock = clock)
    application { andvariModule(s) }
    Flow.finishSetup(client, s)
    FileKeepWorld(s, clock, client).body()
}
