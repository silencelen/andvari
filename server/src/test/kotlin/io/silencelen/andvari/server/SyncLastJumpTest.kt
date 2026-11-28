package io.silencelen.andvari.server

import io.ktor.client.HttpClient
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpMethod
import io.ktor.server.testing.testApplication
import io.silencelen.andvari.core.model.wire.SyncResponse
import io.silencelen.andvari.core.model.wire.WireJson
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse

/**
 * The sync answer serves the number of the last jump of `andvari admin restored` on this database (decided on
 * 24 November 2026): `lastJumpRev`, on every sync, full or delta, is the value of one row of the server's own settings
 * (`meta`), which only that command writes, and 0 where the command never ran on this database.
 */
class SyncLastJumpTest {
    /** The key of that row in `meta`. */
    private val lastJumpKey = "lastJumpRev"

    /** One sync from [since], which must be a `200`: its `rev` and the `lastJumpRev` it serves (null where it serves none). */
    private suspend fun sync(c: HttpClient, token: String, since: Long): Pair<Long, Long?> {
        val res = c.call(HttpMethod.Get, "/api/v1/sync?since=$since", token = token)
        assertEquals(200, res.status.value, "the sync from $since")
        val text = res.bodyAsText()
        val o = WireJson.json.parseToJsonElement(text).jsonObject
        // The core type still reads the answer as it is.
        WireJson.json.decodeFromString(SyncResponse.serializer(), text)
        val served = o["lastJumpRev"]?.jsonPrimitive
        // A JSON whole number: a device reads a string as not served.
        if (served != null) assertFalse(served.isString, "lastJumpRev is a JSON number: $served")
        return o["rev"]!!.jsonPrimitive.long to served?.long
    }

    @Test
    fun everySync_servesTheLastJump_andZeroWhereTheCommandNeverRan() = testApplication {
        val s = TestKit.services()
        application { andvariModule(s) }
        val c = client
        Flow.finishSetup(c, s)
        val me = Flow.member(c, s, "me@example.com")
        val (rev, never) = sync(c, me.token, 0)
        assertEquals(0L, never, "a full answer where the command never ran")
        assertEquals(0L, sync(c, me.token, rev).second, "a delta where the command never ran")
        // The row the command writes, put in place: both answers serve its number.
        val jump = 123_456_789_012L
        s.db.tx { db -> db.exec("INSERT INTO meta(key,value) VALUES(?,?)", lastJumpKey, jump.toString()) }
        assertEquals(jump, sync(c, me.token, 0).second, "a full answer serves the row's number")
        assertEquals(jump, sync(c, me.token, rev).second, "a delta serves the row's number")
    }
}
