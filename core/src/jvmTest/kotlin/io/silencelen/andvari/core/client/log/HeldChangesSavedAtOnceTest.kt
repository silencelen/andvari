package io.silencelen.andvari.core.client.log

import io.silencelen.andvari.core.client.DeviceState
import kotlinx.coroutines.runBlocking
import java.util.concurrent.ConcurrentHashMap
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.fail

/**
 * Two changes held at the same moment, for two vaults, on two threads: the list of held changes (the index the resend
 * and the waiting list walk) keeps both. The forced order: the first thread's save of its held change reads the list;
 * before that read answers, a second thread runs a whole change of the other vault; then the first save goes on. While
 * the list's read and its write are one step, the second thread waits for the first save to end instead.
 */
class HeldChangesSavedAtOnceTest : SentPlaceBed() {

    /** A device store that runs [between] once, on [armThread]'s next read of [indexKey] after it wrote [armAfterSetOf]. */
    private class HookStore : DeviceState {
        private val map = ConcurrentHashMap<String, String>()
        @Volatile var armThread: Thread? = null
        @Volatile var armAfterSetOf: String? = null
        @Volatile var indexKey: String? = null
        @Volatile private var armed = false
        @Volatile var between: (() -> Unit)? = null

        override fun get(key: String): String? {
            val v = map[key]
            if (armed && key == indexKey && Thread.currentThread() === armThread) {
                armed = false
                armThread = null
                between?.let { between = null; it() }
            }
            return v
        }

        override fun set(key: String, value: String?) {
            if (value == null) map.remove(key) else map[key] = value
            if (key == armAfterSetOf && value != null && Thread.currentThread() === armThread) { armAfterSetOf = null; armed = true }
        }

        override fun keys(): Set<String> = map.keys.toSet()
    }

    @Test fun twoChangesHeldAtOnceAreBothListedAndSentAgain() {
        val server = Server()
        val store = HookStore()
        val a = engine(server, alice, SharedState(), mapOf(bob.userId to bob.pub), store)
        val (va, vb) = runBlocking {
            val x = assertIs<AppendOutcome.Appended>(a.append(null, LogAction.Create("A"))).state.vaultId
            now += 1000
            val y = assertIs<AppendOutcome.Appended>(a.append(null, LogAction.Create("B"))).state.vaultId
            now += 1000
            x to y
        }
        fun name(id: String) = if (id == va) "A" else if (id == vb) "B" else id
        store.indexKey = "ovh.log|${alice.userId}|pending-index"
        server.dropAppends = 2
        var bOut: AppendOutcome? = null
        var bFail: Throwable? = null
        val other = Thread({
            try { bOut = runBlocking { a.append(vb, LogAction.Add(bob.userId, "writer")) } } catch (e: Throwable) { bFail = e }
        }, "vault-b")
        // The second thread either ends here (no lock between the read and the write) or waits for the first save.
        store.between = { other.start(); other.join(3_000) }
        store.armThread = Thread.currentThread()
        store.armAfterSetOf = StoredVaultLogs.recordKey(alice.userId, va, "pending")
        val aOut = runBlocking { a.append(va, LogAction.Add(bob.userId, "writer")) }
        other.join(20_000)
        if (other.isAlive) fail("the change of vault B did not end")
        bFail?.let { throw it }
        assertIs<AppendOutcome.Pending>(aOut)
        assertIs<AppendOutcome.Pending>(bOut)
        assertEquals(listOf("A", "B"), a.heldChanges().map { name(it.vaultId) }.sorted(), "both held changes are listed")
        server.dropAppends = 0
        val postsBefore = server.appends
        runBlocking { a.resendHeld() }
        assertEquals(2, server.appends - postsBefore, "the resend posts both held changes")
        assertEquals(emptyList<String>(), a.heldChanges().map { name(it.vaultId) }, "nothing is held after both are stored")
    }
}
