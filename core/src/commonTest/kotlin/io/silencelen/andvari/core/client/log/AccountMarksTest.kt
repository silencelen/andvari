package io.silencelen.andvari.core.client.log

import io.silencelen.andvari.core.client.MemoryDeviceState
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs

/**
 * The marks that tell a read from a request still on its way are the account's, not one engine's: a lock and an unlock
 * build a new engine over the same records, and a request of the earlier engine that is still out keeps that new engine's
 * first read from freeing the place. Over an honest server.
 */
class AccountMarksTest : SentPlaceBed() {
    /**
     * A change lost on the way; the first engine sends it again, and while that request is out a second engine over the
     * same records withdraws it and makes a new change. The first engine's request has not ended when the second engine's
     * read begins, so that read frees nothing: one entry is signed for the place.
     */
    @Test fun aRequestOfAnEarlierEngineStillOutKeepsTheNextEnginesReadFromFreeingThePlace() = runBlocking<Unit> {
        val server = Server()
        val v = family(server)
        val device = MemoryDeviceState()
        val account = SharedState()
        val first = reading(server, v, device, account)
        server.dropAppends = 1
        now += 1000
        assertEquals(AppendOutcome.Pending, first.append(v, LogAction.Role(bob.userId, "writer")))
        val held = assertIs<String>(first.heldEntryHash(v))
        var inner = ""
        server.onAppend = {
            val second = engine(server, alice, account, mapOf(bob.userId to bob.pub), device)
            val w = second.withdraw(v, held)
            now += 1000
            val n = second.append(v, LogAction.Role(bob.userId, "reader"))
            inner = "withdraw ${w::class.simpleName}, new change $n"
        }
        val resent = first.resendHeld()
        assertEquals(1, signedAt(server, v, 3), "entries signed for seq 3 ($inner; the first engine's re-send $resent)")
    }
}
