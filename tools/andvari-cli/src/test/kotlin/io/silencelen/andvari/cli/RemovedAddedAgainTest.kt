package io.silencelen.andvari.cli

import io.silencelen.andvari.cli.e2e.TestServer
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * A member removed from a shared vault can no longer read it; added again by its owner, the vault is accepted again at
 * the command line and reads again, what was written while the member was out included.
 */
class RemovedAddedAgainTest {
    private fun item(name: String) = CliRun.lines("""{"type":"login","name":"$name","login":{"username":"u","password":"p-$name"}}""")

    @Test fun aRemovedMemberAddedAgainAcceptsAndReadsTheVaultAgain() {
        TestServer().use { s ->
            val w = CliWorld(s)
            val me = w.account("me@example.org")
            val bob = w.account("bob@example.org")
            val (_, bobId) = w.connect(me, bob)
            val v = CliWorld.vaultId(w.run(me, "vault", "create", "Family").ok())
            w.run(me, "vault", "add", v, bobId).ok()
            w.run(bob, "vault", "incoming", v, "--accept").ok()
            w.run(me, "item", "put", v, stdin = item("Thing")).ok()
            assertTrue(w.run(bob, "item", "list", v).ok().contains("Thing"))

            w.run(me, "vault", "remove", v, bobId).ok()
            val removed = w.run(bob, "item", "list", v)
            assertEquals(1, removed.code, removed.out + removed.err)
            assertFalse(removed.out.contains("Thing"), removed.out)
            w.run(me, "item", "put", v, stdin = item("WhileOut")).ok()

            w.run(me, "vault", "add", v, bobId).ok()
            w.run(bob, "vault", "incoming", v, "--accept").ok()
            val back = w.run(bob, "item", "list", v).ok()
            assertTrue(back.contains("Thing") && back.contains("WhileOut"), back)
            w.run(bob, "item", "put", v, stdin = item("BobBack")).ok()
            assertTrue(w.run(me, "item", "list", v).ok().contains("BobBack"), "a writer again: the owner reads what was written")
            assertTrue(w.run(bob, "vault", "list").ok().lines().first { it.startsWith(v) }.contains("2 members"))
        }
    }
}
