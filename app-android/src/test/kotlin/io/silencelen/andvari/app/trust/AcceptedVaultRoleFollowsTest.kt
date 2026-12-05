package io.silencelen.andvari.app.trust

import io.silencelen.andvari.core.app.AccountPrompt
import io.silencelen.andvari.core.app.ActionResult
import io.silencelen.andvari.core.app.AppPlatform
import io.silencelen.andvari.core.app.LoginInput
import io.silencelen.andvari.core.app.RoleInVault
import io.silencelen.andvari.core.app.SharedVaultRow
import io.silencelen.andvari.core.app.content.ContentCopy
import io.silencelen.andvari.core.app.content.FakeVaultContent
import io.silencelen.andvari.core.app.content.VaultContent
import io.silencelen.andvari.core.app.fake.FakeAccount
import io.silencelen.andvari.core.app.fake.FakeAppApi
import io.silencelen.andvari.core.app.fake.FakeScene
import io.silencelen.andvari.core.app.fake.FakeScenes
import io.silencelen.andvari.core.app.fake.FakeVault
import io.silencelen.andvari.core.client.items.VaultAccess
import io.silencelen.andvari.core.client.items.VaultStanding
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * A vault someone shares, once accepted on the phone, is read and written as its role allows, and the phone follows the
 * role when the vault's owner changes it later. A reader opens the items, and an edit or a delete sent anyway is refused
 * with the shared code's read-only line (a new item with its line for a vault it cannot go into), which the editor
 * shows; nothing reaches the server. A reader made a writer is
 * offered Edit at the next read and the change reaches the server; a writer made a reader loses Edit and is refused.
 *
 * As in the accept test beside this one, the account and the open content are two pretend layers: the accepted vault is
 * put into the content with the row's id, name and role, and the owner's change of role is made on both.
 */
class AcceptedVaultRoleFollowsTest {
    private class Accepted(
        val api: FakeAppApi,
        val m: TrustModel,
        val shared: FakeVault,
        val me: FakeAccount,
        val vaultId: String,
        val fake: FakeVaultContent,
        val c: VaultContent,
        val itemId: String,
    )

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
        val row = row(api)
        assertEquals(role, row.role)
        val fake = assertNotNull(api.fakeContent, "the vault is open")
        fake.addSharedVault(row.vaultId, assertNotNull(row.name), access(role), VaultStanding.VERIFIED)
        val itemId = fake.seedLogin(row.vaultId, "Router", "admin", "pw-first", "https://router.example")
        return Accepted(api, m, shared, me, row.vaultId, fake, assertNotNull(m.content.value), itemId)
    }

    private fun row(api: FakeAppApi): SharedVaultRow =
        assertNotNull(assertNotNull(api.snapshot.account).vaults.singleOrNull { it.name == "Holiday" }, "the vault is listed")

    private fun access(role: RoleInVault) = if (role == RoleInVault.READER) VaultAccess.ROLE_READER else VaultAccess.ROLE_WRITER

    /** The vault's owner changes this account's role: on the account's record of the vault and in the open content. */
    private fun Accepted.ownerSetsRole(role: RoleInVault) {
        shared.role = role
        shared.members.single { it.userId == me.userId }.role = role
        api.script.changed()
        m.onSnapshot(api.snapshot)
        fake.addSharedVault(vaultId, "Holiday", access(role), VaultStanding.VERIFIED)
    }

    private fun Accepted.inVault(): List<String> = c.state.items.filter { it.vaultId == vaultId }.map { it.name }.sorted()

    private fun Accepted.serverUsername(): String? = fake.serverDoc(itemId)?.login?.username

    /** The line the editor shows under Save for a result, as its own `when` takes it. */
    private fun shownBy(r: ActionResult): String? = when (r) {
        is ActionResult.Failed -> r.message
        is ActionResult.NotDone -> r.message
        else -> null
    }

    private fun edit(username: String) = LoginInput("Router", username, "pw-next", listOf("https://router.example"), "", "", false)

    private val newLogin = LoginInput("Camera", "cam", "pw-cam", listOf("https://camera.example"), "", "", false)

    @Test
    fun aReaderOpensTheItemsAndASaveIsRefusedWithTheReadOnlyLineAndTheServerKeepsTheItem() = runBlocking<Unit> {
        val a = accepted(RoleInVault.READER)
        assertEquals(listOf("Router"), a.inVault(), "the vault's items are listed")
        val detail = assertNotNull(a.c.itemDetail(a.itemId), "and open")
        assertEquals("admin", detail.username)
        val edit = a.c.saveLogin(a.itemId, edit("root"), a.vaultId)
        assertEquals(ContentCopy.READ_ONLY, shownBy(edit), "the edit is refused with the read-only line: $edit")
        val add = a.c.saveLogin(null, newLogin, a.vaultId)
        assertEquals(ContentCopy.VAULT_NOT_WRITABLE, shownBy(add), "a new item is refused with the line for a vault it cannot go into: $add")
        assertEquals("admin", a.serverUsername(), "the server holds the item as it was")
        assertTrue(a.fake.waitingChanges(a.vaultId).isEmpty(), "nothing waits to be sent")
        assertEquals(listOf("Router"), a.inVault(), "no new item in the vault")
    }

    @Test
    fun aReadersDeleteSentAnywayIsRefusedWithTheReadOnlyLineAndTheItemStays() = runBlocking<Unit> {
        val a = accepted(RoleInVault.READER)
        val delete = a.c.deleteItem(a.itemId)
        assertEquals(ContentCopy.READ_ONLY, shownBy(delete), "the delete is refused with the read-only line: $delete")
        assertTrue(a.itemId !in a.fake.trashedItems, "nothing went to the trash")
        assertNotNull(a.fake.serverDoc(a.itemId), "the server still holds the item")
        assertEquals(listOf("Router"), a.inVault())
    }

    @Test
    fun aReaderMadeWriterByTheOwnerIsOfferedEditAtTheNextReadAndTheSaveReachesTheServer() = runBlocking<Unit> {
        val a = accepted(RoleInVault.READER)
        assertFalse(assertNotNull(a.c.itemDetail(a.itemId)).editable, "view only while a reader")
        a.ownerSetsRole(RoleInVault.WRITER)
        assertTrue(row(a.api).writable, "the account's row follows the new role")
        val detail = assertNotNull(a.c.itemDetail(a.itemId))
        assertTrue(detail.editable, "the detail is editable now")
        assertTrue(canDelete(detail, a.c.state), "Edit and Delete are drawn")
        assertTrue(a.c.vaultsForNewItems().any { it.vaultId == a.vaultId }, "a new item can be put there")
        assertEquals(ActionResult.Ok, a.c.saveLogin(a.itemId, edit("root"), a.vaultId))
        assertEquals("root", assertNotNull(a.c.itemDetail(a.itemId)).username, "the edit reads back")
        assertEquals("root", a.serverUsername(), "and reached the server")
        assertEquals(ActionResult.Ok, a.c.saveLogin(null, newLogin, a.vaultId))
        assertEquals(listOf("Camera", "Router"), a.inVault(), "the new item is in the vault")
        assertTrue(a.fake.waitingChanges(a.vaultId).isEmpty(), "nothing waits")
    }

    @Test
    fun aWriterMadeReaderByTheOwnerLosesEditAtTheNextReadAndALaterSaveIsRefused() = runBlocking<Unit> {
        val a = accepted(RoleInVault.WRITER)
        assertEquals(ActionResult.Ok, a.c.saveLogin(a.itemId, edit("root"), a.vaultId), "a writer's edit goes through")
        assertTrue(canDelete(assertNotNull(a.c.itemDetail(a.itemId)), a.c.state), "Edit is drawn while a writer")
        a.ownerSetsRole(RoleInVault.READER)
        assertFalse(row(a.api).writable, "the account's row follows the new role")
        val detail = assertNotNull(a.c.itemDetail(a.itemId), "the item still opens")
        assertFalse(detail.editable, "the detail is view only now")
        assertFalse(canDelete(detail, a.c.state), "neither Edit nor Delete is drawn")
        assertTrue(a.c.vaultsForNewItems().none { it.vaultId == a.vaultId }, "a new item cannot be put there")
        assertEquals("root", detail.username, "the edit made as a writer stays")
        val late = a.c.saveLogin(a.itemId, edit("guest"), a.vaultId)
        assertEquals(ContentCopy.READ_ONLY, shownBy(late), "a save from an editor opened before is refused: $late")
        assertEquals("root", a.serverUsername(), "the server keeps the writer's edit")
        assertTrue(a.fake.waitingChanges(a.vaultId).isEmpty(), "nothing waits to be sent")
    }

    @Test
    fun aWriterMadeReaderWhileOfflineQueuesNothingAndIsToldWhy() = runBlocking<Unit> {
        val a = accepted(RoleInVault.WRITER)
        a.fake.setOffline(true)
        a.ownerSetsRole(RoleInVault.READER)
        val late = a.c.saveLogin(a.itemId, edit("guest"), a.vaultId)
        assertEquals(ContentCopy.READ_ONLY, shownBy(late), "refused, not queued: $late")
        assertTrue(a.fake.waitingChanges(a.vaultId).isEmpty(), "nothing waits to be sent")
        assertEquals(0, a.c.state.queued, "nothing is queued")
        a.fake.setOffline(false)
        assertEquals("admin", a.serverUsername(), "the server holds the item as it was")
    }
}
