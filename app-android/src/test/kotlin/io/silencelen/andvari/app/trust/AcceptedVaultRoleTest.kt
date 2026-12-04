package io.silencelen.andvari.app.trust

import io.silencelen.andvari.core.app.AccountPrompt
import io.silencelen.andvari.core.app.ActionResult
import io.silencelen.andvari.core.app.AppPlatform
import io.silencelen.andvari.core.app.LoginInput
import io.silencelen.andvari.core.app.RoleInVault
import io.silencelen.andvari.core.app.SharedVaultRow
import io.silencelen.andvari.core.app.content.FakeVaultContent
import io.silencelen.andvari.core.app.content.VaultContent
import io.silencelen.andvari.core.app.fake.FakeAccount
import io.silencelen.andvari.core.app.fake.FakeAppApi
import io.silencelen.andvari.core.app.fake.FakeScene
import io.silencelen.andvari.core.app.fake.FakeScenes
import io.silencelen.andvari.core.client.items.VaultAccess
import io.silencelen.andvari.core.client.items.VaultStanding
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * A vault someone shares, once accepted on the phone, takes changes only as the role it was shared with allows. A reader
 * is offered no Edit, no Delete and not the vault for a new item, and a change sent anyway reaches nothing: nothing is
 * written and nothing waits to be sent. A writer is offered all three, and an edit and a new item reach the vault.
 *
 * The fake's account and its content are two pretend layers: the vault the account accepted is put into the content with
 * the accepted row's id, name and role, as the engine composes the open vault from the account's vaults.
 */
class AcceptedVaultRoleTest {
    private class Accepted(val api: FakeAppApi, val m: TrustModel, val row: SharedVaultRow, val fake: FakeVaultContent, val c: VaultContent, val itemId: String)

    private fun accepted(role: RoleInVault): Accepted {
        val api = FakeScenes.onPlatform(AppPlatform.ANDROID, FakeScene.PROMPTS)
        val me: FakeAccount = assertNotNull(assertNotNull(api.script.server(FakeScenes.FAMILY_ORIGIN)).accounts[FakeScenes.EMAIL])
        val shared = me.vaults.single { it.name == "Holiday" }
        shared.role = role
        shared.members.single { it.userId == me.userId }.role = role
        api.script.changed()
        val m = TrustModel(api, CoroutineScope(Dispatchers.Unconfined), BuildConstants.JOIN_BASE, { 0L })
        m.onSnapshot(api.snapshot)
        val prompt = assertNotNull(api.snapshot.account).prompts.filterIsInstance<AccountPrompt.IncomingVault>().single { it.vaultName == "Holiday" }
        m.run({ vaults.acceptIncoming(prompt) })
        m.onSnapshot(api.snapshot)
        assertNull(m.saidOn(api.snapshot), "the accept went through")
        val row = assertNotNull(assertNotNull(api.snapshot.account).vaults.singleOrNull { it.name == "Holiday" }, "the vault is listed")
        assertEquals(role, row.role, "with the role it was shared with")
        val fake = assertNotNull(api.fakeContent, "the vault is open")
        val access = if (role == RoleInVault.READER) VaultAccess.ROLE_READER else VaultAccess.ROLE_WRITER
        fake.addSharedVault(row.vaultId, assertNotNull(row.name), access, VaultStanding.VERIFIED)
        val itemId = fake.seedLogin(row.vaultId, "Router", "admin", "pw-first", "https://router.example")
        return Accepted(api, m, row, fake, assertNotNull(m.content.value), itemId)
    }

    private fun Accepted.inVault(): List<String> = c.state.items.filter { it.vaultId == row.vaultId }.map { it.name }

    @Test
    fun aReaderIsOfferedNoEditNoDeleteAndNotTheVaultForANewItem() {
        val a = accepted(RoleInVault.READER)
        assertFalse(a.row.writable, "the accepted row is not writable")
        val listed = a.c.state.items.single { it.itemId == a.itemId }
        assertFalse(listed.editable, "the list row is view only")
        val detail = assertNotNull(a.c.itemDetail(a.itemId))
        assertFalse(detail.editable, "the detail is view only")
        assertFalse(canDelete(detail, a.c.state), "neither Edit nor Delete is drawn")
        assertTrue(a.c.vaultsForNewItems().none { it.vaultId == a.row.vaultId }, "a new item cannot be put there")
        assertTrue(a.c.vaultsForNewItems().isNotEmpty(), "the personal vault is still offered")
        // The detail draws Edit and Delete only behind that answer, and the editor's choices are the content's.
        val src = File("src/main/kotlin/io/silencelen/andvari/app/trust/VaultItemsScreens.kt").readText()
        val detailView = src.substringAfter("private fun ItemDetailView(").substringBefore("\n}\n")
        assertTrue(detailView.contains("if (canDelete(d, c.state)) {"))
        assertTrue(detailView.substringAfter("if (canDelete(d, c.state)) {").contains("DeleteItem(c, d, onBack)"))
        assertTrue(src.substringAfter("private fun ItemEditor(").contains("c.vaultsForNewItems()"))
    }

    @Test
    fun aReadersEditAddAndDeleteSentAnywayReachNothing() = runBlocking<Unit> {
        val a = accepted(RoleInVault.READER)
        // Offline, a write that got past the rules would wait in the copy's queue: none may.
        a.fake.setOffline(true)
        val edit = a.c.saveLogin(a.itemId, LoginInput("Router", "root", "pw-second", listOf("https://router.example"), "", "", false), a.row.vaultId)
        assertFalse(edit is ActionResult.Ok, "the edit is refused: $edit")
        val add = a.c.saveLogin(null, LoginInput("Camera", "cam", "pw-third", listOf("https://camera.example"), "", "", false), a.row.vaultId)
        assertFalse(add is ActionResult.Ok, "the new item is refused: $add")
        val delete = a.c.deleteItem(a.itemId)
        assertFalse(delete is ActionResult.Ok, "the delete is refused: $delete")
        assertTrue(a.fake.waitingChanges(a.row.vaultId).isEmpty(), "nothing waits to be sent")
        assertEquals(0, a.c.state.queued, "nothing is queued")
        a.fake.setOffline(false)
        assertEquals(listOf("Router"), a.inVault(), "the vault holds what it held")
        assertEquals("admin", assertNotNull(a.c.itemDetail(a.itemId)).username, "the item is as it was")
    }

    @Test
    fun aWriterIsOfferedTheChangesAndAnEditAndANewItemReachTheVault() = runBlocking<Unit> {
        val a = accepted(RoleInVault.WRITER)
        assertTrue(a.row.writable, "the accepted row is writable")
        val detail = assertNotNull(a.c.itemDetail(a.itemId))
        assertTrue(detail.editable)
        assertTrue(canDelete(detail, a.c.state), "Edit and Delete are drawn")
        assertTrue(a.c.vaultsForNewItems().any { it.vaultId == a.row.vaultId }, "a new item can be put there")
        val edit = a.c.saveLogin(a.itemId, LoginInput("Router", "root", "pw-second", listOf("https://router.example"), "", "", false), a.row.vaultId)
        assertEquals(ActionResult.Ok, edit)
        assertEquals("root", assertNotNull(a.c.itemDetail(a.itemId)).username, "the edit reached the vault")
        assertEquals(ActionResult.Ok, a.c.saveLogin(null, LoginInput("Camera", "cam", "pw-third", listOf("https://camera.example"), "", "", false), a.row.vaultId))
        assertEquals(listOf("Camera", "Router"), a.inVault().sorted(), "the new item is in the vault")
        assertTrue(a.fake.waitingChanges(a.row.vaultId).isEmpty(), "both were sent, none waits")
    }
}
