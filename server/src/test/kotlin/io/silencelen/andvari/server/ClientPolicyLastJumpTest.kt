package io.silencelen.andvari.server

import io.ktor.client.HttpClient
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpMethod
import io.ktor.server.testing.testApplication
import io.silencelen.andvari.core.model.wire.ClientPolicy
import io.silencelen.andvari.core.model.wire.WireJson
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull

/**
 * The answer that carries the server's rules carries the number of the last jump too (decided on 26 November 2026):
 * `GET /client-policy`, which needs no session, serves `lastJumpRev` from the same row of the server's own settings as
 * every sync answer, in the same form (a JSON whole number, 0 where `andvari admin restored` never ran on this
 * database), so that a device can see a jump before it follows a rule that forbids copies. Nothing else of the answer
 * changes. That the real command's number is served, also to a token the command ended, is held by the hostile
 * harness's `ClientPolicyLastJumpTest`.
 */
class ClientPolicyLastJumpTest {
    /** The key of that row in `meta`. */
    private val lastJumpKey = "lastJumpRev"

    /** The policy's answer, which must be a `200`, with [token] or none: its fields, read by the core type too. */
    private suspend fun policy(c: HttpClient, token: String? = null): JsonObject {
        val res = c.call(HttpMethod.Get, "/api/v1/client-policy", token = token)
        assertEquals(200, res.status.value, "the policy's answer")
        val text = res.bodyAsText()
        WireJson.json.decodeFromString(ClientPolicy.serializer(), text)
        return WireJson.json.parseToJsonElement(text).jsonObject
    }

    /** The `lastJumpRev` of [o], which must be served as a JSON number. */
    private fun lastJumpOf(o: JsonObject, what: String): Long {
        val served = assertNotNull(o["lastJumpRev"]?.jsonPrimitive, "$what serves lastJumpRev: $o")
        // A JSON whole number, as the sync's: a device reads a string as not served.
        assertFalse(served.isString, "$what: lastJumpRev is a JSON number: $served")
        return served.long
    }

    /** The `lastJumpRev` of a full sync of [token]. */
    private suspend fun syncLastJump(c: HttpClient, token: String): Long {
        val res = c.call(HttpMethod.Get, "/api/v1/sync?since=0", token = token)
        assertEquals(200, res.status.value, "the sync")
        return lastJumpOf(WireJson.json.parseToJsonElement(res.bodyAsText()).jsonObject, "the sync")
    }

    @Test
    fun thePolicyServesTheSameNumberAsTheSync_beforeAndAfterTheRow_withoutASession() = testApplication {
        val s = TestKit.services()
        application { andvariModule(s) }
        val c = client
        Flow.finishSetup(c, s)
        val me = Flow.member(c, s, "me@example.com")

        // Before any restore: what a sync serves then, 0, in the same form.
        val before = policy(c)
        assertEquals(0L, syncLastJump(c, me.token), "the sync where the command never ran")
        assertEquals(0L, lastJumpOf(before, "the policy where the command never ran"), "the same number as the sync")

        // The row the command writes, put in place: the policy serves its number, as the sync does at that moment.
        val jump = 123_456_789_012L
        s.db.tx { db -> db.exec("INSERT INTO meta(key,value) VALUES(?,?)", lastJumpKey, jump.toString()) }
        assertEquals(jump, syncLastJump(c, me.token), "the sync serves the row's number")
        val after = policy(c)
        assertEquals(jump, lastJumpOf(after, "the policy with no token"), "the policy serves the same number")
        assertEquals(jump, lastJumpOf(policy(c, me.token), "the policy with a live token"))

        // A token that ended: the answer needs no session, so it is the same.
        assertEquals(200, c.call(HttpMethod.Post, "/api/v1/auth/logout", token = me.token).status.value)
        assertEquals(401, c.call(HttpMethod.Get, "/api/v1/sync?since=0", token = me.token).status.value, "the token ended")
        assertEquals(after, policy(c, me.token), "the policy with an ended token is the answer without one")

        // A later row replaces it, and the answer follows.
        val second = jump + 1_000_000_000L
        s.db.tx { db -> db.exec("UPDATE meta SET value=? WHERE key=?", second.toString(), lastJumpKey) }
        assertEquals(second, lastJumpOf(policy(c), "the policy after a second run"))

        // Nothing else of the answer changes: every field it had is there, with the value it had.
        assertEquals(JsonObject(before - "lastJumpRev"), JsonObject(after - "lastJumpRev"), "the rest of the answer")
        assertEquals(before.keys, after.keys, "the same fields")
    }
}
