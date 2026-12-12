package io.silencelen.andvari.server

import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpMethod
import io.ktor.server.testing.testApplication
import io.silencelen.andvari.core.model.wire.WireJson
import io.silencelen.andvari.server.BackupFixture.NIGHT_1
import io.silencelen.andvari.server.BackupFixture.connect
import io.silencelen.andvari.server.BackupFixture.copyAside
import io.silencelen.andvari.server.BackupFixture.server
import io.silencelen.andvari.server.PutBackWorld.nightly
import io.silencelen.andvari.server.PutBackWorld.putBack
import io.silencelen.andvari.server.PutBackWorld.restored
import io.silencelen.andvari.server.PutBackWorld.services
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull

/**
 * Control: what `andvari admin restored` does for the devices is unchanged by the refusals around it. On a put-back
 * nightly snapshot, a correct run moves the change counter to the number [RestoredStart.target] works out from the
 * database's own counter and this run's clock, records it as the last jump, and ends every session the snapshot held;
 * the server then started on the file serves that number to every device, in its rules' answer and in every sync.
 */
class PutBackJumpUnchangedTest {
    @Test
    fun control_afterACorrectRestored_theStartServesTheJump_andEverySessionOfTheSnapshotHasEnded() = testApplication {
        val s = server()
        val first = services(s)
        val token = try {
            TestKit.session(first, TestKit.seedAccount(first, "member@example.com"))
        } finally {
            first.close()
        }
        nightly(s)
        putBack(s)
        val counterBefore = connect(copyAside(s.db)).use { c -> c.queryOne("SELECT COALESCE(MAX(rev),0) FROM changes") { it.getLong(1) } ?: 0L }

        val r = restored(s)
        assertEquals(0, r.code, "${r.out} ${r.err}")
        val said = assertNotNull(Regex("change counter raised from (\\d+) to (\\d+)").find(r.out), r.out)
        val from = said.groupValues[1].toLong()
        val to = said.groupValues[2].toLong()
        assertFalse(from < counterBefore, "the jump starts from at least the counter the snapshot held ($counterBefore): ${r.out}")
        assertEquals(RestoredStart.Target.To(to), RestoredStart.target(from, NIGHT_1), "the number is the one the documented rule gives at this run's clock")

        val run = services(s)
        try {
            assertEquals(to, run.db.read { c -> RestoredStart.lastJump(c) }, "recorded as the last jump")
            assertEquals(
                0L,
                run.db.read { c -> c.queryOne("SELECT at FROM changes WHERE rev=? AND kind='counter' AND entityId='jump'", to) { it.getLong(1) } },
                "one row of the counter at the new number, at time 0",
            )
            application { andvariModule(run) }
            val policy = client.call(HttpMethod.Get, "/api/v1/client-policy")
            assertEquals(200, policy.status.value)
            val served = assertNotNull(
                WireJson.json.parseToJsonElement(policy.bodyAsText()).jsonObject["lastJumpRev"]?.jsonPrimitive,
                "the rules' answer serves lastJumpRev",
            )
            assertFalse(served.isString, "as a JSON number: $served")
            assertEquals(to, served.long, "the rules' answer serves the jump")
            assertEquals(401, client.call(HttpMethod.Get, "/api/v1/sync?since=0", token = token).status.value, "a session the snapshot held has ended")
        } finally {
            run.close()
        }
    }
}
