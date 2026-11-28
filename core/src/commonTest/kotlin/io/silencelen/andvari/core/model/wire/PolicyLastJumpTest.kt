package io.silencelen.andvari.core.model.wire

import io.silencelen.andvari.core.crypto.KdfParams
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/**
 * The number of the server's last jump of its change counter on the answer of `GET /client-policy` (`lastJumpRev`,
 * decided on 26 November 2026), as the shared code reads it: by the same rule as on the sync's answer, a whole number
 * from 0 to 2^53 - 1 is the number; absent is "not served" (an older server), and a value that cannot be one is read as
 * absent, never as a failure of the answer that carries it.
 *
 * The field is read back through the class's own encoding, so that each case names the field by its wire name.
 */
class PolicyLastJumpTest {
    private val policy = ClientPolicy(
        minVersion = mapOf("linux" to "1.0.0"),
        kdfParams = KdfParams(ops = 3, memBytes = 67_108_864),
        autoLockSeconds = 300,
        clipboardClearSeconds = 30,
        offlineCacheAllowed = false,
        sessionAccessTtlSeconds = 900,
        sessionRefreshTtlDays = 30,
        attachmentMaxBytes = 10_485_760,
        itemAttachmentsMaxBytes = 52_428_800,
        serverTime = 1_800_000_000_000L,
        signup = SignupPolicy("links", false, false, 0),
        totpRequired = false,
        instanceName = "Home",
    )

    /** The policy's answer as an older server writes it: every field but the jump's number. */
    private val older: String = WireJson.json.encodeToString(ClientPolicy.serializer(), policy)

    private fun policyWith(value: String?): ClientPolicy =
        WireJson.json.decodeFromString(ClientPolicy.serializer(), if (value == null) older else older.dropLast(1) + ",\"lastJumpRev\":$value}")

    /** What the decoded policy holds, written again: its fields by their wire names. */
    private fun fields(p: ClientPolicy): JsonObject = WireJson.json.parseToJsonElement(WireJson.json.encodeToString(ClientPolicy.serializer(), p)) as JsonObject

    /** The jump's number the decoded answer holds, null where it holds none. */
    private fun lastJumpOf(value: String?): Long? = fields(policyWith(value))["lastJumpRev"]?.jsonPrimitive?.content?.toLong()

    private val largest = (1L shl 53) - 1

    @Test fun theNumberOfTheLastJumpIsReadFromThePolicysAnswer() {
        assertEquals(0L, lastJumpOf("0"), "a server whose restore command never ran")
        assertEquals(1L, lastJumpOf("1"))
        assertEquals(1_000_000_007L, lastJumpOf("1000000007"))
        assertEquals(largest, lastJumpOf(largest.toString()), "2^53 - 1, the largest")
    }

    @Test fun anAnswerWithoutTheFieldIsReadAsBeforeAndTheFieldIsNotServed() {
        val p = policyWith(null)
        assertNull(lastJumpOf(null), "an older server")
        assertEquals(policy, p, "every other field is read as it was served")
    }

    @Test fun anythingButAWholeNumberFrom0To2To53Minus1IsNotServedAndTheAnswerIsStillRead() {
        val bad = listOf(
            "null", "\"41\"", "\"\"", "1.5", "0.5", "1.0", "4.1e1", "-1", "-9223372036854775808",
            (largest + 1).toString(), (largest + 2).toString(), Long.MAX_VALUE.toString(), "99999999999999999999",
            "{}", """{"rev":41}""", "[]", "[41]", "true", "false",
        )
        for (value in bad) {
            assertNull(lastJumpOf(value), value)
            assertEquals(policy, policyWith(value), "the rest of the answer is read: $value")
        }
    }

    @Test fun theRestOfTheAnswerIsReadTheSameWithTheField() {
        val served = fields(policyWith("1000000007"))
        val before = fields(policyWith(null))
        assertEquals(before, JsonObject(served - "lastJumpRev"), "nothing else of the answer changes")
    }
}
