package io.silencelen.andvari.core.model.wire

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/**
 * The number of the server's last jump of its change counter on every sync answer (`lastJumpRev`, beside
 * `accountStateSeq`), as the shared code reads it: a whole number from 0 to 2^53 - 1 is the number; absent is "not served"
 * (an older server), and a value that cannot be one is read as absent, never as a failure of the answer that carries it.
 */
class ServedLastJumpTest {
    private val sync = """{"rev":7,"full":false,"vaults":[],"grants":[],"items":[],"removedGrants":[],"removedGrantsInfo":[],"linkAnswers":0,"recoveryRequests":0,"accountStateSeq":3"""

    private fun syncWith(field: String?): SyncResponse =
        WireJson.json.decodeFromString(SyncResponse.serializer(), sync + (field?.let { ",\"lastJumpRev\":$it" } ?: "") + "}")

    private val largest = (1L shl 53) - 1

    @Test fun theNumberOfTheLastJumpIsReadFromEverySyncAnswer() {
        assertEquals(0L, syncWith("0").lastJumpRev, "a server whose restore command never ran")
        assertEquals(1L, syncWith("1").lastJumpRev)
        assertEquals(1_000_000_007L, syncWith("1000000007").lastJumpRev)
        assertEquals(largest, syncWith(largest.toString()).lastJumpRev, "2^53 - 1, the largest")
        assertEquals(3L, syncWith("41").accountStateSeq, "the counter beside it is read as before")
    }

    @Test fun anAnswerWithoutTheFieldIsReadAndTheFieldIsNotServed() {
        val r = syncWith(null)
        assertNull(r.lastJumpRev, "an older server")
        assertEquals(7L, r.rev)
        assertEquals(3L, r.accountStateSeq)
    }

    @Test fun anythingButAWholeNumberFrom0To2To53Minus1IsNotServedAndTheAnswerIsStillRead() {
        val bad = listOf(
            "null", "\"41\"", "\"\"", "1.5", "0.5", "1.0", "4.1e1", "-1", "-9223372036854775808",
            (largest + 1).toString(), (largest + 2).toString(), Long.MAX_VALUE.toString(), "99999999999999999999",
            "{}", """{"rev":41}""", "[]", "[41]", "true", "false",
        )
        for (value in bad) {
            val r = syncWith(value)
            assertNull(r.lastJumpRev, value)
            assertEquals(7L, r.rev, "the rest of the answer is read: $value")
            assertEquals(3L, r.accountStateSeq, "the counter beside it is read: $value")
        }
    }

    @Test fun anAnswerWrittenWithTheFieldReadsBackTheSameAndWithoutItCarriesNoKey() {
        val base = syncWith(null)
        val with = base.copy(lastJumpRev = 1_000_000_007L)
        val text = WireJson.json.encodeToString(SyncResponse.serializer(), with)
        assertEquals(with, WireJson.json.decodeFromString(SyncResponse.serializer(), text))
        val without = WireJson.json.encodeToString(SyncResponse.serializer(), base)
        assertEquals(false, "lastJumpRev" in without, without)
    }
}
