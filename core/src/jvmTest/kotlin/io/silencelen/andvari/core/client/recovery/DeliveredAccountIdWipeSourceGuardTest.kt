package io.silencelen.andvari.core.client.recovery

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * An assisted pick-up wipes what it opened when any step between opening the answer and handing it over throws
 * anything at all, not only a crypto refusal: the account check, the commit hash, the kept account's key check, the
 * known identity, the session keeper and the account ID step. The opened answer holds its key in a private copy that
 * no caller can reach once the throw leaves the pick-up, so the rule is held on the source: every call from the opened
 * answer to its hand-off sits in ONE try whose catch of every Throwable wipes the opened answer and throws on, and the
 * hand-off is the last step inside it, so nothing handed over is wiped and nothing is wiped twice on success.
 */
class DeliveredAccountIdWipeSourceGuardTest {
    private val repo = File(System.getProperty("andvari.vectors.dir") ?: error("andvari.vectors.dir not set")).resolve("../..").canonicalFile
    private val source = repo.resolve("core/src/commonMain/kotlin/io/silencelen/andvari/core/client/recovery/WireAssistedRecovery.kt").readText()

    private val pickUp: String = run {
        val start = source.indexOf("private fun pickUp(")
        check(start >= 0) { "pickUp is in the source" }
        val end = source.indexOf("\n    private fun ", start + 1)
        source.substring(start, if (end < 0) source.length else end)
    }

    // From the end of the open's answer, past comments only, to one try whose body ends with the hand-off and whose
    // value is the handed-over account ID; its one catch wipes the opened answer and throws on; then the step returns.
    private val guarded = Regex(
        """is Checked\.Refused -> return AssistedStep\.Stopped\(opened\.verdict\.code\)\s*\}\s*(?://[^\n]*\s*)*""" +
            """val accountId = try \{(.*)\n\s*delivered\[k\.origin\] = Delivered\(k\.requestId, ok, (\w+), identityPub\)\s*\2\s*""" +
            """\} catch \(e: Throwable\) \{\s*ok\.wipe\(\)\s*throw e\s*\}\s*return AssistedStep\.CheckAccount\(""",
        RegexOption.DOT_MATCHES_ALL,
    )

    private fun guardedBody(): String {
        val m = guarded.find(pickUp)
        assertNotNull(m, "every step from the opened answer to its hand-off sits in one try { } catch (e: Throwable) { ok.wipe(); throw e }")
        return m.groupValues[1]
    }

    @Test fun theAccountIdStepIsCalledOnce() {
        assertEquals(1, Regex("""(?<!fun )deliveredAccountId\(""").findAll(source).count(), "one call of the account ID step")
    }

    @Test fun anyThrowOfTheAccountIdStepWipesTheOpenedAnswerAndThrowsOn() {
        assertTrue("deliveredAccountId(ok, seedText, identityPub)" in guardedBody(), "the account ID step sits inside the guarded stretch")
    }

    @Test fun everyCallFromTheOpenedAnswerToItsHandOffSitsInsideTheGuard() {
        val body = guardedBody()
        listOf(
            "namesAnotherThanKept(",
            "Assisted.commitHashOf(",
            "KeptAccountCheck.recoveredKeyRefusal(",
            "sink.keptForSignIn(",
            "knownIdentity(",
            "sink.wouldRefuse(",
            "anotherServed(",
            "deliveredAccountId(",
            "delivered.remove(",
        ).forEach { call -> assertTrue(call in body, "$call sits inside the guarded stretch") }
        // No catch inside could close the stretch early or keep a throw from reaching the wipe.
        assertFalse(Regex("""\bcatch\b""").containsMatchIn(body), "no catch inside the guarded stretch")
    }

    @Test fun theOpenedAnswerIsHandedOverOnce() {
        assertEquals(1, Regex("""Delivered\(k\.requestId, ok,""").findAll(source).count(), "one hand-off of the opened answer")
    }
}
