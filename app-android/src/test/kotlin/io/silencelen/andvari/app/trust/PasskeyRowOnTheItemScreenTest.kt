package io.silencelen.andvari.app.trust

import io.silencelen.andvari.app.store.ROBOLECTRIC_SDK
import io.silencelen.andvari.core.app.ActionResult
import io.silencelen.andvari.core.app.content.FakeVaultContent
import io.silencelen.andvari.core.client.ItemDoc
import io.silencelen.andvari.core.client.LoginData
import io.silencelen.andvari.core.client.PasskeyRecord
import io.silencelen.andvari.core.client.items.VaultStanding
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * A login's passkey on its item screen: the row (its label, the site id, the user name, the date it was created), the
 * line that andvari can't sign in with it (only once the vault was read since the unlock, and only where the record is
 * not one the signer may offer), and the Remove press, offered exactly where Delete is, which asks first and writes
 * only on Yes. Over the shared code's fake content; every wait is bounded.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [ROBOLECTRIC_SDK])
class PasskeyRowOnTheItemScreenTest {
    private val personal = FakeVaultContent.PERSONAL_VAULT_ID
    private val team = "v-team-1"
    private val created = 1_700_000_000_000L

    private fun record(id: String) = PasskeyRecord(
        credentialId = id, rpId = "example.com", userHandle = "dXNlci1oYW5kbGU", userName = "ana@example.com",
        alg = -7, privateKey = "S0VZLUJZVEVT", createdAt = created,
    )

    private fun login(name: String, pk: PasskeyRecord?) = ItemDoc(
        type = "login", name = name,
        login = LoginData(username = "ana", password = "pw-1", uris = listOf("https://example.com"), passkey = pk),
    )

    private class Seeded(val c: FakeVaultContent, val mine: String, val ours: String, val bare: String)

    /** A personal login with a record, a login of a shared vault ([role]) with one, and a personal login without one. */
    private fun seeded(role: String = "writer", read: Boolean = true): Seeded {
        val c = FakeVaultContent()
        c.addSharedVault(team, "Team", role, VaultStanding.VERIFIED)
        val mine = c.seed(personal, login("Mine", record("Y3JlZC1vbmU")))
        val ours = c.seed(team, login("Ours", record("Y3JlZC10d28")))
        val bare = c.seed(personal, login("Bare", null))
        if (read) runBlocking { withTimeout(10_000) { c.syncQuietly() } }
        return Seeded(c, mine, ours, bare)
    }

    @Test
    fun theRowShowsOnAPersonalAndASharedLoginWithARecord_andNotOnOneWithout() {
        val s = seeded()
        for (id in listOf(s.mine, s.ours)) {
            val row = assertNotNull(passkeyRow(assertNotNull(s.c.itemDetail(id)), s.c.state), id)
            assertEquals(Placeholder.ITEM_PASSKEY, assertIs<UiText.Ph>(row.label).placeholder)
        }
        assertNull(passkeyRow(assertNotNull(s.c.itemDetail(s.bare)), s.c.state))
    }

    @Test
    fun theDataLinesAreTheSiteThenTheUserName_andTheCreatedDateUnderThem() {
        val s = seeded()
        val row = assertNotNull(passkeyRow(assertNotNull(s.c.itemDetail(s.mine)), s.c.state))
        assertEquals("example.com", row.site)
        assertEquals("ana@example.com", row.user)
        val date = assertIs<UiText.Ph>(row.created)
        assertEquals(Placeholder.ITEM_PASSKEY_CREATED, date.placeholder)
        assertEquals(listOf(Dates.date(created)), date.args)
    }

    @Test
    fun removeIsOfferedExactlyWhereDeleteIs() {
        val writer = seeded(role = "writer")
        for (id in listOf(writer.mine, writer.ours)) {
            val d = assertNotNull(writer.c.itemDetail(id))
            assertTrue(canDelete(d, writer.c.state), id)
            assertTrue(passkeyRemoveOffered(d, writer.c.state), id)
        }
        val bare = assertNotNull(writer.c.itemDetail(writer.bare))
        assertTrue(canDelete(bare, writer.c.state))
        assertFalse(passkeyRemoveOffered(bare, writer.c.state), "no record, nothing to remove")

        val reader = seeded(role = "reader")
        val ours = assertNotNull(reader.c.itemDetail(reader.ours))
        assertFalse(canDelete(ours, reader.c.state))
        assertFalse(passkeyRemoveOffered(ours, reader.c.state), "a reader may not change the login")

        val stopped = seeded()
        stopped.c.stopServer()
        val mine = assertNotNull(stopped.c.itemDetail(stopped.mine))
        assertFalse(canDelete(mine, stopped.c.state))
        assertFalse(passkeyRemoveOffered(mine, stopped.c.state), "nothing can be saved while the server is stopped")
    }

    @Test
    fun theQuestionIsTitledWithTheItemsName_andAnswersRemoveOrKeep() {
        val s = seeded()
        val q = passkeyQuestion(assertNotNull(s.c.itemDetail(s.mine)))
        assertEquals("Mine", q.title)
        assertEquals(Placeholder.ITEM_PASSKEY_REMOVE_CONFIRM, assertIs<UiText.Ph>(q.line).placeholder)
        assertEquals(Placeholder.ITEM_PASSKEY_REMOVE, assertIs<UiText.Ph>(q.yes).placeholder)
        assertEquals(Placeholder.ITEM_KEEP, assertIs<UiText.Ph>(q.no).placeholder)
    }

    @Test
    fun theRecordIsRemovedOnYesOnly_andNothingElseOfTheLoginChanges() = runBlocking<Unit> {
        val s = seeded()
        assertNull(withTimeout(10_000) { answerPasskeyQuestion(s.c, s.mine, yes = false) }, "No asks nothing of the vault")
        assertNotNull(s.c.itemDetail(s.mine)?.passkey, "No keeps the record")
        assertIs<ActionResult.Ok>(withTimeout(10_000) { answerPasskeyQuestion(s.c, s.mine, yes = true) })
        val after = assertNotNull(s.c.itemDetail(s.mine))
        assertNull(after.passkey, "Yes removes the record")
        assertEquals("ana", after.username)
        assertTrue(after.hasPassword)
        assertEquals(listOf("https://example.com"), after.uris)
    }

    @Test
    fun theCantSignInLineShowsOnlyWhereTheRecordIsNotUsable_onAReadVault() {
        val unread = seeded(read = false)
        for (id in listOf(unread.mine, unread.ours)) {
            val d = assertNotNull(unread.c.itemDetail(id))
            assertFalse(assertNotNull(d.passkey).usable, "nothing is offered before the vault is read")
            assertNull(assertNotNull(passkeyRow(d, unread.c.state)).notUsable, "$id: no line that would show for a moment")
        }
        val read = seeded()
        val mine = assertNotNull(read.c.itemDetail(read.mine))
        assertTrue(assertNotNull(mine.passkey).usable)
        assertNull(assertNotNull(passkeyRow(mine, read.c.state)).notUsable)
        val ours = assertNotNull(read.c.itemDetail(read.ours))
        assertFalse(assertNotNull(ours.passkey).usable, "a shared vault's record is never offered")
        val line = assertIs<UiText.Ph>(assertNotNull(passkeyRow(ours, read.c.state)).notUsable)
        assertEquals(Placeholder.ITEM_PASSKEY_NOT_USABLE, line.placeholder)
    }
}
