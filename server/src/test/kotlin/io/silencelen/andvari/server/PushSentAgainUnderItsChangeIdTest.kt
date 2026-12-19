package io.silencelen.andvari.server

import io.ktor.client.HttpClient
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpMethod
import io.ktor.server.testing.testApplication
import io.silencelen.andvari.core.model.wire.WireErrors
import io.silencelen.andvari.core.model.wire.WireJson
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * Spec 03 §5: a put sent again under its journaled change id. A device that got no answer to a push sends the same put
 * again, as first sent, under the same change id. Whichever copy reaches the server first decides; the other is answered
 * from the journal (the first answer's status and rev) and applies nothing, whatever the login became meanwhile. A put
 * refused for its own bytes is never journaled: the same change arriving late is weighed again, and refused again for
 * the same reason, storing nothing. On the rig of [PushJournalTest].
 */
class PushSentAgainUnderItsChangeIdTest {
    private val post = HttpMethod.Post

    private suspend fun HttpClient.push(me: Me, muts: List<String>): List<JsonObject> {
        val r = call(post, "/api/v1/sync/push", """{"mutations":${muts.joinToString(",", "[", "]")}}""", me.token)
        assertEquals(200, r.status.value, r.bodyAsText().take(300))
        return WireJson.json.parseToJsonElement(r.bodyAsText()).jsonObject["results"]!!.jsonArray.map { it.jsonObject }
    }

    private fun put(pv: String, id: String, blob: String, base: Long = 0, ids: String = "[]", mid: String = uuid()) =
        """{"mutationId":"$mid","op":"put","itemId":"$id","vaultId":"$pv","baseItemRev":$base,"item":{"formatVersion":2,"attachmentIds":$ids,"blob":"$blob"}}"""

    /** A stored item row: its rev, its conflict mark and its blob. */
    private data class Row(val rev: Long, val conflict: Boolean, val blob: String?)

    private fun row(s: Services, id: String): Row? =
        s.db.read { db -> db.queryOne("SELECT rev, conflict, blob FROM items WHERE itemId=?", id) { Row(it.getLong(1), it.getInt(2) != 0, it.getString(3)) } }

    private fun versions(s: Services, id: String): Long = s.db.read { it.count("SELECT COUNT(*) FROM item_versions WHERE itemId=?", id) }

    private fun journalRows(s: Services, me: Me, mid: String): Long =
        s.db.read { it.count("SELECT COUNT(*) FROM mutations WHERE deviceId=? AND mutationId=?", me.deviceId, mid) }

    private fun JsonObject.text(field: String): String? = this[field]?.jsonPrimitive?.content

    private fun JsonObject.rev(): Long? = this["newItemRev"]?.jsonPrimitive?.long

    /**
     * The same put sent again under its journaled change id: answered applied with the first answer's rev; the row's rev
     * and the login's versions are as the first copy left them, the row has no conflict mark, and the change id has one
     * journal row.
     */
    @Test
    fun thePutSentAgainUnderItsJournaledChangeId_isAnsweredAppliedAtItsFirstRev_andAppliesNothing() = testApplication {
        val s = TestKit.services()
        application { andvariModule(s) }
        val c = client
        Flow.finishSetup(c, s)
        val me = Flow.member(c, s, "me@example.com")
        val pv = me.personalVaultId
        val id = uuid()
        val base = c.putItem(me, pv, itemId = id, blob = "QUJD").newItemRev!!
        val mid = uuid()
        val change = put(pv, id, "RUZH", base = base, mid = mid)
        val first = c.push(me, listOf(change)).single()
        assertEquals("applied", first.text("status"), "bed: the put is applied: $first")
        val firstRev = first.rev()
        val versionsBefore = versions(s, id)

        val again = c.push(me, listOf(change)).single()
        assertEquals("applied", again.text("status"), "the put sent again is answered applied: $again")
        assertEquals(firstRev, again.rev(), "the put sent again is answered with the first answer's rev: $again")
        val after = row(s, id)
        assertEquals(firstRev, after?.rev, "the row's rev is the first answer's: $after")
        assertEquals(versionsBefore, versions(s, id), "the login's versions are as the first copy left them, $versionsBefore")
        assertEquals(false, after?.conflict, "the row has no conflict mark: $after")
        assertEquals(1L, journalRows(s, me, mid), "the change id has one journal row")
    }

    /**
     * The copy sent again is applied first, a later change then moves the login, and then the original arrives: answered
     * applied at the rev of the copy sent again, applying nothing; the later change stays the row, unmarked.
     */
    @Test
    fun theOriginalArrivingAfterItsCopySentAgainAndALaterChange_isAnsweredAtTheCopysRev_andTheLaterChangeStaysTheRow() = testApplication {
        val s = TestKit.services()
        application { andvariModule(s) }
        val c = client
        Flow.finishSetup(c, s)
        val me = Flow.member(c, s, "me@example.com")
        val pv = me.personalVaultId
        val id = uuid()
        val base = c.putItem(me, pv, itemId = id, blob = "QUJD").newItemRev!!
        val mid = uuid()
        val change = put(pv, id, "RUZH", base = base, mid = mid)
        val sentAgain = c.push(me, listOf(change)).single()
        assertEquals("applied", sentAgain.text("status"), "bed: the copy sent again is applied first: $sentAgain")
        val sentAgainRev = sentAgain.rev()
        val later = c.putItem(me, pv, itemId = id, blob = "SUpL", base = sentAgainRev!!)
        assertEquals("applied", later.status, "bed: a later change moves the login: $later")
        val versionsBefore = versions(s, id)

        val original = c.push(me, listOf(change)).single()
        assertEquals("applied", original.text("status"), "the original is answered applied: $original")
        assertEquals(sentAgainRev, original.rev(), "the original is answered at the rev of the copy sent again: $original")
        assertEquals(Row(later.newItemRev!!, false, "SUpL"), row(s, id), "the later change stays the row, unmarked")
        assertEquals(versionsBefore, versions(s, id), "the original applies nothing: the login keeps its $versionsBefore versions")
    }

    /**
     * A put refused for its own bytes (a file id that is not an id), the login then moving on, and the same change
     * arriving late: refused again with the same reason; nothing is stored, and the change id has no journal row.
     */
    @Test
    fun aPutRefusedForItsOwnBytes_arrivingLateAfterTheLoginMovedOn_isRefusedForTheSameReason_storingNothing() = testApplication {
        val s = TestKit.services()
        application { andvariModule(s) }
        val c = client
        Flow.finishSetup(c, s)
        val me = Flow.member(c, s, "me@example.com")
        val pv = me.personalVaultId
        val id = uuid()
        val base = c.putItem(me, pv, itemId = id, blob = "QUJD").newItemRev!!
        val mid = uuid()
        val change = put(pv, id, "RUZH", base = base, ids = """["x"]""", mid = mid)
        val first = c.push(me, listOf(change)).single()
        assertEquals("rejected", first.text("status"), "bed: the put is refused: $first")
        assertEquals(WireErrors.BAD_ATTACHMENT_ID, first.text("reason"), "bed: the put is refused for its own bytes: $first")
        val later = c.putItem(me, pv, itemId = id, blob = "SUpL", base = base)
        assertEquals("applied", later.status, "bed: the login moves on: $later")
        val versionsBefore = versions(s, id)

        val late = c.push(me, listOf(change)).single()
        assertEquals("rejected", late.text("status"), "the change arriving late is refused: $late")
        assertEquals(first.text("reason"), late.text("reason"), "the change arriving late is refused with the same reason: $late")
        assertEquals(Row(later.newItemRev!!, false, "SUpL"), row(s, id), "the change arriving late stores nothing: the row is the login's later change")
        assertEquals(versionsBefore, versions(s, id), "the change arriving late stores no version: the login keeps its $versionsBefore")
        assertEquals(0L, journalRows(s, me, mid), "the refused change has no journal row")
    }
}
