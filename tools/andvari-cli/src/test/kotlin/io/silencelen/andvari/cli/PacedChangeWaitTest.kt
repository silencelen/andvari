package io.silencelen.andvari.cli

import io.silencelen.andvari.cli.e2e.TestServer
import io.silencelen.andvari.core.model.wire.WireRoute
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * A change to a shared vault the server paces (`429 rate_limited` with a wait) is an answer given before the server looked
 * at the entry: the change stays held. The tool waits the server's time out and sends the same bytes again, as often as
 * before (three more times); nothing is signed for a send again. Over the real server, the pacing made by a proxy.
 */
class PacedChangeWaitTest {
    /** The proxy paces the first [paced] log appends (nothing stored) and forwards the rest; every append's body is kept. */
    private fun pace(p: LyingProxy, paced: Int): MutableList<String> {
        val bodies = java.util.Collections.synchronizedList(ArrayList<String>())
        p.answerRetryAfter = "1"
        p.answer = mapOf(WireRoute.LOG_APPEND to { body, forward ->
            bodies += String(body)
            if (bodies.size <= paced) 429 to """{"error":"rate_limited","message":"slow down"}"""
            else forward().let { (status, bytes) -> status to String(bytes) }
        })
        return bodies
    }

    private fun clear(p: LyingProxy) {
        p.answer = emptyMap()
        p.answerRetryAfter = null
    }

    @Test fun aNewVaultTheServerPacesIsSentAgainWithTheSameBytesAndMade() {
        TestServer().use { s -> LyingProxy(s).use { p ->
            val w = CliWorld(s)
            val me = w.account("paced@example.org")
            val bodies = pace(p, 1)
            val made = w.run(me, "vault", "create", "Paced", dial = p.address)
            clear(p)
            val names = Json.parseToJsonElement(w.run(me, "vault", "list", "--json").ok()).jsonArray.map { it.jsonObject.getValue("name").jsonPrimitive.content }
            assertEquals(
                listOf("code" to 0, "sends" to 2, "different bodies" to 1, "made" to 1).toString(),
                listOf("code" to made.code, "sends" to bodies.size, "different bodies" to bodies.toSet().size, "made" to names.count { it == "Paced" }).toString(),
                made.out + made.err,
            )
        } }
    }

    @Test fun aChangeOfAVaultTheServerPacesIsSentAgainWithTheSameBytesAndMade() {
        TestServer().use { s -> LyingProxy(s).use { p ->
            val w = CliWorld(s)
            val me = w.account("pacing@example.org")
            val bo = w.account("paced-bo@example.org")
            val (_, boId) = w.connect(me, bo)
            val shared = CliWorld.vaultId(w.run(me, "vault", "create", "Shared").ok())
            val bodies = pace(p, 1)
            val add = w.run(me, "vault", "add", shared, boId, dial = p.address)
            clear(p)
            assertEquals(
                listOf("code" to 0, "sends" to 2, "different bodies" to 1).toString(),
                listOf("code" to add.code, "sends" to bodies.size, "different bodies" to bodies.toSet().size).toString(),
                add.out + add.err,
            )
        } }
    }

    @Test fun aChangeOfAVaultPacedPastTheLastTryIsSentFourTimesWithTheSameBytesAndSaidToWait() {
        TestServer().use { s -> LyingProxy(s).use { p ->
            val w = CliWorld(s)
            val me = w.account("pacing-long@example.org")
            val bo = w.account("paced-long-bo@example.org")
            val (_, boId) = w.connect(me, bo)
            val shared = CliWorld.vaultId(w.run(me, "vault", "create", "Shared").ok())
            val bodies = pace(p, 100)
            val add = w.run(me, "vault", "add", shared, boId, dial = p.address)
            clear(p)
            assertEquals(
                listOf("code" to 1, "sends" to 4, "different bodies" to 1, "said" to true).toString(),
                listOf("code" to add.code, "sends" to bodies.size, "different bodies" to bodies.toSet().size,
                    "said" to add.err.contains("[$KEY_CHANGE_WAITS]")).toString(),
                add.out + add.err,
            )
        } }
    }

    @Test fun aNewVaultPacedPastTheLastTryIsSentFourTimesWithTheSameBytesAndSaidToWait() {
        TestServer().use { s -> LyingProxy(s).use { p ->
            val w = CliWorld(s)
            val me = w.account("paced-long@example.org")
            val bodies = pace(p, 100)
            val made = w.run(me, "vault", "create", "Paced", dial = p.address)
            clear(p)
            assertEquals(
                listOf("code" to 1, "sends" to 4, "different bodies" to 1, "said" to true).toString(),
                listOf("code" to made.code, "sends" to bodies.size, "different bodies" to bodies.toSet().size,
                    "said" to made.err.contains("[$KEY_CHANGE_WAITS]")).toString(),
                made.out + made.err,
            )
        } }
    }
}
