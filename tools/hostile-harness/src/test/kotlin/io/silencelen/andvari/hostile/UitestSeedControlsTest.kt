package io.silencelen.andvari.hostile

import io.silencelen.andvari.cli.AccountSession
import io.silencelen.andvari.cli.Host
import io.silencelen.andvari.cli.e2e.Steps
import io.silencelen.andvari.cli.e2e.doc
import io.silencelen.andvari.cli.e2e.synced
import io.silencelen.andvari.core.client.log.VaultLogStatus
import io.silencelen.andvari.core.trust.VaultRole
import io.silencelen.andvari.uitestseed.runControl
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.io.ByteArrayOutputStream
import java.io.PrintStream
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The UI-test seed tool's `vault` and `share` commands (tools/uitest-seed), run against the real server exactly as the
 * test site runs them, with their outcome read by ANOTHER device of the test account: a device of the shared engines
 * that syncs, never the tool's own word.
 */
class UitestSeedControlsTest {
    private val email = "alice@example.org"

    private class Rig(val world: World, val origin: String, val card0: String, val device: Host) {
        val account: AccountSession get() = world.account(device)

        /** The folder of the seed tool's records of deleted vaults: a new one for each case. */
        val state: java.io.File = java.nio.file.Files.createTempDirectory("uitest-seed-state").toFile()
    }

    private class Ran(val code: Int, val output: String)

    /** The server, its operator, the test account (enrolled on [Rig.device]) and the origin the seed tool dials. */
    private fun rig(block: suspend Rig.() -> Unit) = World().use { w ->
        runBlocking {
            w.operator()
            val device = w.member("alice", email)
            val card0 = assertNotNull(device.trust.pinFor(w.origin), "the test account's device pinned the server").card0Hash
            val origin = w.originListener("seed")
            Rig(w, origin, card0, device).block()
        }
    }

    /** One run of the seed tool's command, as the test site makes it; everything it prints, both streams. */
    private fun Rig.seed(vararg args: String, beforeAccept: () -> Unit = {}): Ran {
        val argv = args.toList()
        val full = listOf(argv[0]) + (if (argv[0] == "vault") listOf(argv[1]) else emptyList()) +
            listOf(origin, email, Steps.PASSWORD) + argv.drop(if (argv[0] == "vault") 2 else 1)
        val buffer = ByteArrayOutputStream()
        val code = synchronized(System::class.java) {
            val out = System.out
            val err = System.err
            val both = PrintStream(buffer, true, Charsets.UTF_8)
            System.setOut(both)
            System.setErr(both)
            try {
                runControl(full, card0, beforeAccept, state)
            } finally {
                System.setOut(out)
                System.setErr(err)
            }
        }
        val text = buffer.toString(Charsets.UTF_8)
        assertFalse(text.contains(Steps.PASSWORD), "the account's password is never printed")
        return Ran(code, text)
    }

    private fun AccountSession.named(name: String): List<String> =
        vaultIds().filter { it != personalVaultId && vaultName(it) == name }

    private fun AccountSession.state(vaultId: String) =
        assertIs<VaultLogStatus.Verified>(logs.status(vaultId), "the vault's log checks out").state

    private fun AccountSession.itemNames(vaultId: String): List<String> =
        items(vaultId).map { it.doc["name"]!!.jsonPrimitive.content }

    private fun AccountSession.snapshot(): Map<String, String> = vaultIds().associateWith { id ->
        val st = logs.status(id)
        "${vaultName(id)} ${(st as? VaultLogStatus.Verified)?.state?.headSeq} ${(st as? VaultLogStatus.Verified)?.state?.deletedId} ${itemNames(id)}"
    }

    @Test
    fun createMakesASharedVaultThatAnotherDeviceSees() = rig {
        val ran = seed("vault", "create", "Team vault")
        assertEquals(0, ran.code, ran.output)
        account.synced()
        val id = account.named("Team vault").single()
        val st = account.state(id)
        assertEquals(account.userId, st.owner, "the test account owns the vault")
        assertNull(st.deletedId, "the vault is live")
    }

    @Test
    fun deleteTakesTheVaultAwayAndRestoreBringsItBackWithItsItem() = rig {
        assertEquals(0, seed("vault", "create", "Short lived").code)
        account.synced()
        val id = account.named("Short lived").single()
        assertNull(account.putItem(id, doc("Kept login")).second, "the device saves an item into the vault")
        account.synced()

        val deleted = seed("vault", "delete", "Short lived")
        assertEquals(0, deleted.code, deleted.output)
        account.synced()
        assertNotNull(account.state(id).deletedId, "after the deletion the vault is no longer live")
        val record = state.listFiles().orEmpty().toList()
        assertEquals(1, record.size, "the deletion left one record")
        assertTrue(Regex("[0-9a-f]{64}").matches(record.single().name), "the record's name is a hash: ${record.single().name}")
        assertEquals(id, record.single().readText().trim(), "the record holds the deleted vault's id and nothing else")

        val restored = seed("vault", "restore", "Short lived")
        assertEquals(0, restored.code, restored.output)
        account.synced()
        assertNull(account.state(id).deletedId, "after the restore the vault is live again")
        assertEquals(listOf("Kept login"), account.itemNames(id), "the restored vault holds what it held")
        assertTrue(state.listFiles().orEmpty().isEmpty(), "the restore took the record away")
    }

    @Test
    fun shareGivesTheTestAccountAReadOnlyVaultWithOneLogin() = rig {
        val ran = seed("share", "Read only", "Shared login")
        assertEquals(0, ran.code, ran.output)
        account.synced()
        val id = account.named("Read only").single()
        val items = account.items(id)
        assertEquals(listOf("Shared login"), items.map { it.doc["name"]!!.jsonPrimitive.content })
        assertEquals("login", items.single().doc["type"]!!.jsonPrimitive.content)
        assertNotNull(items.single().doc["login"]?.jsonObject, "the item is a login")
        assertNotNull(account.putItem(id, doc("Not allowed")).second, "a save by a reader is refused")
        account.synced()
        assertEquals(listOf("Shared login"), account.itemNames(id), "the refused save left the vault as it was")
    }

    @Test
    fun theSharerIsAnotherAccountAndOwnsTheVault() = rig {
        assertEquals(0, seed("share", "From a friend", "Friend login").code)
        account.synced()
        val st = account.state(account.named("From a friend").single())
        assertNotEquals(account.userId, st.owner, "the sharer is another account")
        assertEquals(VaultRole.OWNER.literal, st.members.getValue(st.owner).role, "the sharer is a member with the owner's role")
        assertEquals(VaultRole.READER.literal, st.members.getValue(account.userId).role, "the test account only reads")
        assertEquals(setOf(st.owner, account.userId), st.members.keys, "nobody else is a member")
    }

    @Test
    fun deletingANameThatDoesNotExistFailsAndChangesNothing() = rig {
        assertEquals(0, seed("vault", "create", "Stays").code)
        account.synced()
        val before = account.snapshot()
        val ran = seed("vault", "delete", "Never made")
        assertNotEquals(0, ran.code, ran.output)
        assertTrue(ran.output.isNotBlank(), "the failure says why")
        account.synced()
        assertEquals(before, account.snapshot(), "nothing changed")

        val restore = seed("vault", "restore", "Never made")
        assertNotEquals(0, restore.code, restore.output)
        account.synced()
        assertEquals(before, account.snapshot(), "a restore with no record changed nothing")
    }

    @Test
    fun aSecondCreateOfTheSameNameMakesASecondVault() = rig {
        assertEquals(0, seed("vault", "create", "Twice").code)
        val second = seed("vault", "create", "Twice")
        assertEquals(0, second.code, second.output)
        account.synced()
        val ids = account.named("Twice")
        assertEquals(2, ids.size, "the server keeps two vaults of one name")
        assertTrue(ids.all { account.state(it).deletedId == null })
        // A deletion by that name would not know which one: it deletes neither and leaves no record.
        assertNotEquals(0, seed("vault", "delete", "Twice").code)
        account.synced()
        assertTrue(ids.all { account.state(it).deletedId == null }, "both vaults are still live")
        assertTrue(state.listFiles().orEmpty().isEmpty(), "no record was left")
    }

    @Test
    fun theTestAccountHoldsTheVaultOnlyOnceItAcceptedWithTheSharersCode() = rig {
        var checkedBefore = false
        val ran = seed("share", "Waiting", "Waiting login", beforeAccept = {
            runBlocking {
                account.synced()
                assertTrue(account.named("Waiting").isEmpty(), "before the acceptance the test account holds no such vault")
            }
            checkedBefore = true
        })
        assertEquals(0, ran.code, ran.output)
        assertTrue(checkedBefore, "the check before the acceptance ran")
        account.synced()
        val id = account.named("Waiting").single()
        val sharer = account.state(id).owner
        account.readAccountStateOnce()
        assertTrue(account.store.local().contacts.getValue(sharer).compared, "the sharer's identity code was compared")
        assertEquals(listOf("Waiting login"), account.itemNames(id), "the vault holds the shared login")
    }
}
