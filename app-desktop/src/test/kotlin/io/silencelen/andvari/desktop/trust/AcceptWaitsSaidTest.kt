package io.silencelen.andvari.desktop.trust

import io.silencelen.andvari.core.app.VaultActionResult
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue

/** An accept saved whose vault waits for this computer's read of its history is said by its own line, never as a failure. */
class AcceptWaitsSaidTest {

    @Test
    fun anAcceptThatWaitsIsSaidByItsOwnLineAndNotAsTheRefusal() {
        val said = assertIs<UiText.Ph>(UiText.forResult(VaultActionResult.ACCEPT_WAITS, 0))
        assertEquals(Placeholder.INCOMING_ACCEPT_WAITS, said.placeholder)
        assertTrue(said.placeholder !in setOf(Placeholder.REFUSAL, Placeholder.TROUBLE_STALE, Placeholder.TROUBLE_FAILED), "not the refusal: ${said.placeholder}")
    }

    @Test
    fun onlyAnAcceptThatWaitsIsNotDrawnAsATrouble() {
        val entries = VaultActionResult.entries
        assertTrue(entries.size in 1..500, "a bounded list of answers: ${entries.size}")
        assertFalse(saidAsTrouble(VaultActionResult.ACCEPT_WAITS), "an accept that waits is not a trouble")
        for (r in entries.take(500)) {
            if (r.done || r == VaultActionResult.ACCEPT_WAITS) continue
            assertTrue(saidAsTrouble(r), "$r is drawn as a trouble, as before")
        }
    }
}
