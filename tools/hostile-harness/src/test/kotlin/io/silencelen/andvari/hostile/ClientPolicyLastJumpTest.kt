package io.silencelen.andvari.hostile

import io.silencelen.andvari.cli.Host
import io.silencelen.andvari.cli.e2e.Steps
import io.silencelen.andvari.cli.e2e.doc
import io.silencelen.andvari.cli.e2e.synced
import io.silencelen.andvari.core.client.onboard.SignIn
import io.silencelen.andvari.core.client.pin.FirstPin
import io.silencelen.andvari.core.client.pin.TrustGateWording
import io.silencelen.andvari.core.model.wire.ClientPolicy
import io.silencelen.andvari.core.model.wire.WireErrors
import io.silencelen.andvari.core.model.wire.WireJson
import io.silencelen.andvari.server.HostCli
import io.silencelen.andvari.server.RestoredStart
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.sql.DriverManager
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The answer that carries the server's rules carries the number of the last jump too (decided on 26 November 2026),
 * over the real server and the real host tool's `andvari admin restored`: `GET /client-policy`, which needs no session,
 * serves `lastJumpRev`, the number a sync's answer serves at that moment, as a JSON number. The command ends every
 * session, so after a restore a device's kept token gets no sync's answer at all; the policy's answer reaches it all
 * the same, to a caller with no token and to one whose token the command ended. A second restore raises the number and
 * the answer follows it; nothing else of the answer changes.
 *
 * What a device does with the number is the devices' own, and is held by their tests.
 */
class ClientPolicyLastJumpTest {
    private val email = "alice@example.org"
    private val password get() = Steps.PASSWORD.toCharArray()

    private val http: HttpClient = HttpClient.newHttpClient()

    /** One GET of [path] straight at the real server, with [token] as a bearer token or none: (status, body). */
    private fun World.get(path: String, token: String? = null): Pair<Int, String> {
        val b = HttpRequest.newBuilder(URI.create(server.serverAddress + path)).GET().header("X-Andvari-Client", "linux/1.0.0")
        if (token != null) b.header("Authorization", "Bearer $token")
        val res = http.send(b.build(), HttpResponse.BodyHandlers.ofString())
        return res.statusCode() to res.body()
    }

    /** The policy's answer, which must be a `200`, with [token] or none: its fields, read by the core type too. */
    private fun World.policy(token: String? = null): JsonObject {
        val (status, text) = get("/api/v1/client-policy", token)
        assertEquals(200, status, "the policy's answer (token: ${token != null}): $text")
        WireJson.json.decodeFromString(ClientPolicy.serializer(), text)
        return WireJson.json.parseToJsonElement(text).jsonObject
    }

    /** The `lastJumpRev` of [o], which must be served as a JSON number. */
    private fun lastJumpOf(o: JsonObject, what: String): Long {
        val served = assertNotNull(o["lastJumpRev"]?.jsonPrimitive, "$what serves lastJumpRev: $o")
        assertFalse(served.isString, "$what: lastJumpRev is a JSON number: $served")
        return served.long
    }

    /** The `lastJumpRev` of a full sync with [token], which must be a `200`. */
    private fun World.syncLastJump(token: String): Long {
        val (status, text) = get("/api/v1/sync?since=0", token)
        assertEquals(200, status, "the sync: $text")
        return lastJumpOf(WireJson.json.parseToJsonElement(text).jsonObject, "the sync")
    }

    /** The number of the last jump the server's own settings hold, null where they hold none. */
    private fun World.lastJumpRow(): Long? =
        DriverManager.getConnection("jdbc:sqlite:${HostCli.configFrom(server.envFile).dbPath}").use { c ->
            c.prepareStatement("SELECT value FROM meta WHERE key=?").use { st ->
                st.setString(1, RestoredStart.LAST_JUMP_KEY)
                st.executeQuery().use { rs -> if (rs.next()) rs.getString(1).toLong() else null }
            }
        }

    private fun World.token(h: Host): String = assertNotNull(h.session(origin)?.accessToken, "${h.deviceName} holds a session")

    /** A device that keeps its copy at rest (as an app does), its person through the Trust Gate and signed in. */
    private suspend fun World.signedIn(name: String): Host = server.switchedDevice(name).also { h ->
        val gate = assertIs<FirstPin.NeedsTrustGate>(h.trust.beginTrustGate(origin, TrustGateWording.TYPED_ADDRESS))
        assertIs<FirstPin.Pinned>(h.trust.confirmTrustGate(gate.confirm))
        assertIs<SignIn.SignedIn>(h.onboarding(origin).signIn(email, password))
    }

    /** After the command, [h] finds its session ended and its person signs in again (through the Trust Gate where asked). */
    private suspend fun World.signInAgain(h: Host) {
        h.account(origin)!!.sync()
        val ended = h.endedByServer(origin)?.code
        assertTrue(ended == WireErrors.SESSION_REVOKED || ended == WireErrors.INVALID_REFRESH, "${h.deviceName}: its session ended ($ended)")
        var r = h.onboarding(origin).signIn(email, password)
        if (r is SignIn.TrustGateFirst) {
            val gate = assertIs<FirstPin.NeedsTrustGate>(h.trust.beginTrustGate(origin, TrustGateWording.TYPED_ADDRESS))
            assertIs<FirstPin.Pinned>(h.trust.confirmTrustGate(gate.confirm))
            r = h.onboarding(origin).signIn(email, password)
        }
        assertIs<SignIn.SignedIn>(r, "${h.deviceName} signs in again")
    }

    /** The snapshot is put back and the host tool's command runs once on it before the server starts. */
    private fun World.restoreWithTheCommand(snapshot: Snapshot) = restoreFrom(snapshot) { env ->
        adminRestored(env).also { assertEquals(0, it.code, "${it.out} ${it.err}") }
    }

    @Test fun thePolicyServesTheJumpOfEachRestore_toAnyCaller_andNothingElseOfItChanges() = world {
        operator()
        member("alice")
        originListener("kept copies")
        val h = signedIn("phone")
        val a = h.account(origin)!!
        val v = assertNotNull(a.personalVaultId)
        assertNull(a.putItem(v, doc("before")).second)
        a.synced()

        // Before any restore: what a sync serves then, in the same form.
        val first = token(h)
        val never = syncLastJump(first)
        assertNull(lastJumpRow(), "the command never ran on this database")
        val before = policy()
        assertEquals(never, lastJumpOf(before, "the policy before any restore"), "the same number as the sync")
        assertEquals(0L, never, "0 where the command never ran")

        val snapshot = takeSnapshot()
        assertNull(a.putItem(v, doc("after")).second)
        a.synced()

        // The first restore: the kept token is ended, and the policy serves the jump to it and to a caller with none.
        restoreWithTheCommand(snapshot)
        val jump1 = assertNotNull(lastJumpRow(), "the command wrote the jump's number")
        assertEquals(401, get("/api/v1/sync?since=0", first).first, "the command ended the kept token")
        val after = policy()
        assertEquals(jump1, lastJumpOf(after, "the policy with no token after the restore"))
        assertEquals(jump1, lastJumpOf(policy(first), "the policy with the token the restore ended"))
        assertEquals(after, policy(first), "an ended token changes nothing of the answer")
        signInAgain(h)
        val second = token(h)
        assertEquals(jump1, syncLastJump(second), "the sync serves the same number at that moment")
        assertEquals(jump1, lastJumpOf(policy(second), "the policy with a live token"))

        // Nothing else of the answer changes: every field it had is there, with the value it had.
        assertEquals(JsonObject(before - "lastJumpRev"), JsonObject(after - "lastJumpRev"), "the rest of the answer")
        assertEquals(before.keys, after.keys, "the same fields")

        // A second restore, from a snapshot taken after the first: the number rises and the answer follows.
        val snapshot2 = takeSnapshot()
        restoreWithTheCommand(snapshot2)
        val jump2 = assertNotNull(lastJumpRow(), "the second run wrote its number")
        assertTrue(jump2 > jump1, "the second restore raises the number: $jump2 > $jump1")
        assertEquals(401, get("/api/v1/sync?since=0", second).first, "the second run ended the token of the sign-in between")
        assertEquals(jump2, lastJumpOf(policy(), "the policy with no token after the second restore"))
        assertEquals(jump2, lastJumpOf(policy(second), "the policy with the token the second restore ended"))
        signInAgain(h)
        assertEquals(jump2, syncLastJump(token(h)), "the sync serves the same number after the second restore")
        assertEquals(JsonObject(before - "lastJumpRev"), JsonObject(policy() - "lastJumpRev"), "still nothing else changes")
    }
}
