package io.silencelen.andvari.core.app.content

import io.silencelen.andvari.core.app.ActionResult
import io.silencelen.andvari.core.app.AttachmentRules
import io.silencelen.andvari.core.app.LoginInput
import io.silencelen.andvari.core.client.ItemDoc
import io.silencelen.andvari.core.client.LoginData
import io.silencelen.andvari.core.client.PasskeyRecord
import io.silencelen.andvari.core.client.PasswordHistoryEntry
import io.silencelen.andvari.core.client.items.ItemResult
import io.silencelen.andvari.core.client.items.ItemRig
import io.silencelen.andvari.core.client.items.LogHeadStamp
import io.silencelen.andvari.core.client.items.VaultStanding
import io.silencelen.andvari.core.crypto.KdfParams
import io.silencelen.andvari.core.model.wire.SyncItem
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Which passkeys the shared code offers, what the detail and the row show of one, and its removal (spec 08 §6, §8):
 * only a typed ES256 record of a login of the personal vault, told by the vault's kind, is offered, one per credential
 * id; every typed record is shown in any vault; a removal is one write that changes nothing else of the login.
 */
class PasskeyOffersTest {
    private class Host(val r: ItemRig) : ContentHost {
        override fun wallMs(): Long = r.now
        override fun attachmentLimits() = AttachmentRules.limits(null, null)
        override fun origin(): String = "https://vault.example.com"
        override fun userId(): String = r.userId
        override fun accountId(): String = "0123456789abcdef0123456789abcdef"
        override fun backupKdfParams(): KdfParams? = null
    }

    private val cred = "Y3JlZC1vbmUtc2l4dGVlbg"
    private val otherCred = "Y3JlZC10d28tc2l4dGVlbg"
    private val keyDer = "S0VZLUJZVEVTLU5PVC1QUklOVEVE"

    private fun record(id: String = cred, rp: String = "example.com", at: Long = 1_000L, alg: Long = -7) = PasskeyRecord(
        credentialId = id, rpId = rp, rpName = "Example", userHandle = "dXNlci1oYW5kbGU", userName = "ana@example.com",
        userDisplayName = "Ana", alg = alg, privateKey = keyDer, createdAt = at, extras = mapOf("later" to JsonPrimitive("kept")),
    )

    private fun login(name: String, pk: PasskeyRecord?, extras: Map<String, JsonElement> = emptyMap()) = ItemDoc(
        type = "login", name = name, notes = "n", favorite = true,
        login = LoginData(
            username = "ana", password = "pw-1", uris = listOf("https://example.com", "https://login.example.com"),
            passwordHistory = listOf(PasswordHistoryEntry("pw-0", 5L)), passkey = pk, extras = extras,
        ),
    )

    private fun personalRow(r: ItemRig, id: String, d: ItemDoc, rev: Long, updatedAt: Long = rev): SyncItem =
        r.itemRow(id, r.personal, r.personalKey, d, rev = rev).copy(updatedAt = updatedAt)

    /** The rig's account with [personal] rows in its personal vault and, when [sharedRole] is set, a shared vault named like a personal one. */
    private fun content(r: ItemRig, personal: List<SyncItem>, sharedRole: String? = null, shared: List<SyncItem> = emptyList(), open: Boolean = true): EngineVaultContent {
        if (sharedRole != null) {
            r.keys.put(r.shared, r.sharedKey, sharedRole, VaultStanding.VERIFIED, LogHeadStamp(3, "ab".repeat(32)))
            r.server.queue.add(r.response(r.server.rev + 1, vaults = listOf(r.vaultRow(r.shared, r.sharedKey, "shared", "Personal")), grants = listOf(r.grantRow(r.shared, sharedRole)), items = shared))
            runBlocking { check(r.engine.sync() is ItemResult.Ok) }
        }
        for (row in personal + shared) r.server.itemRows[row.itemId] = row
        r.server.queue.add(r.response(maxOf(r.server.rev, 50L) + 1, items = personal))
        runBlocking { check(r.engine.sync() is ItemResult.Ok) }
        r.server.echo = true
        val c = EngineVaultContent(r.engine, r.crypto, Host(r))
        if (open) runBlocking { c.syncQuietly() }
        return c
    }

    @Test
    fun aRecordInASharedVault_isNeverOffered_whateverTheRole_butIsShownAsNotUsable() = runBlocking<Unit> {
        for (role in listOf("owner", "writer", "reader")) {
            val r = ItemRig()
            val ours = r.id()
            val mine = r.id()
            val c = content(
                r, listOf(personalRow(r, mine, login("Mine", record(id = otherCred)), rev = 20)),
                sharedRole = role, shared = listOf(r.itemRow(ours, r.shared, r.sharedKey, login("Ours", record(at = 9_000L)), rev = 21)),
            )
            assertEquals(listOf(mine), c.offerablePasskeys(null).map { it.itemId }, role)
            assertEquals(emptyList(), c.offerablePasskeys("example.com").filter { it.itemId == ours }, role)
            assertNull(c.passkeyForSigning(ours, cred), role)
            val shown = assertNotNull(assertNotNull(c.itemDetail(ours), role).passkey, role)
            assertFalse(shown.usable, role)
            assertEquals("example.com", shown.rpId)
            assertEquals("ana@example.com", shown.userName)
            assertEquals(9_000L, shown.createdAt)
            assertTrue(c.state.items.single { it.itemId == ours }.hasPasskey, role)
            assertTrue(assertNotNull(c.itemDetail(mine)?.passkey).usable, role)
        }
    }

    @Test
    fun oneCredentialIdInTwoLogins_isOfferedOnce_newestRecordThenTheItemChangedLast() = runBlocking<Unit> {
        val r = ItemRig()
        val older = r.id()
        val newer = r.id()
        val stale = r.id()
        val fresh = r.id()
        val c = content(
            r,
            listOf(
                personalRow(r, older, login("Older", record(at = 1_000L)), rev = 20, updatedAt = 900),
                personalRow(r, newer, login("Newer", record(at = 2_000L)), rev = 21, updatedAt = 100),
                personalRow(r, stale, login("Stale", record(id = otherCred, at = 3_000L)), rev = 22, updatedAt = 200),
                personalRow(r, fresh, login("Fresh", record(id = otherCred, at = 3_000L)), rev = 23, updatedAt = 300),
            ),
        )
        val offers = c.offerablePasskeys(null)
        assertEquals(listOf(fresh, newer), offers.map { it.itemId }, "one per id, newest record first")
        assertEquals(listOf(otherCred, cred), offers.map { it.credentialId })
        assertNull(c.passkeyForSigning(older, cred))
        assertNull(c.passkeyForSigning(stale, otherCred))
        assertNull(c.passkeyForSigning(newer, otherCred), "an id the item does not hold")
        assertEquals(record(at = 2_000L), c.passkeyForSigning(newer, cred))
        assertEquals(record(id = otherCred, at = 3_000L), c.passkeyForSigning(fresh, otherCred))
        assertFalse(assertNotNull(c.itemDetail(older)?.passkey).usable)
        assertTrue(assertNotNull(c.itemDetail(newer)?.passkey).usable)
        assertFalse(assertNotNull(c.itemDetail(stale)?.passkey).usable)
        assertTrue(c.state.items.single { it.itemId == older }.hasPasskey)
    }

    @Test
    fun aValueThatIsNoRecord_isNoPasskey_andTheLoginReadsAsAnyLogin() = runBlocking<Unit> {
        val r = ItemRig()
        val number = r.id()
        val typedWrong = r.id()
        val wrong = buildJsonObject {
            put("credentialId", cred); put("rpId", "example.com"); put("userHandle", "dXNlcg"); put("userName", "ana")
            put("privateKey", keyDer); put("alg", "-7"); put("createdAt", 1_000L)
        }
        val c = content(
            r,
            listOf(
                personalRow(r, number, login("Number", null, mapOf("passkey" to JsonPrimitive(5))), rev = 20),
                personalRow(r, typedWrong, login("Typed wrong", null, mapOf("passkey" to wrong)), rev = 21),
            ),
        )
        assertEquals(emptyList(), c.offerablePasskeys(null))
        assertEquals(emptyList(), c.offerablePasskeys("example.com"))
        for (id in listOf(number, typedWrong)) {
            val d = assertNotNull(c.itemDetail(id))
            assertNull(d.passkey)
            assertEquals("login", d.type)
            assertEquals("ana", d.username)
            assertTrue(d.hasPassword)
            assertEquals(1, d.previousPasswords)
            assertNull(c.passkeyForSigning(id, cred))
            val row = c.state.items.single { it.itemId == id }
            assertFalse(row.hasPasskey)
            assertEquals("login", row.type)
        }
    }

    @Test
    fun anotherAlgorithm_anItemInTheTrash_orAnotherSpellingOfTheSite_isNotOffered() = runBlocking<Unit> {
        val r = ItemRig()
        val other = r.id()
        val trashed = r.id()
        val site = r.id()
        val c = content(
            r,
            listOf(
                personalRow(r, other, login("Other alg", record(id = "b3RoZXItYWxn", alg = -8)), rev = 20),
                personalRow(r, trashed, login("Trashed", record(id = "dHJhc2hlZA")), rev = 21),
                personalRow(r, site, login("Site", record()), rev = 22),
            ),
        )
        assertEquals(setOf(trashed, site), c.offerablePasskeys(null).map { it.itemId }.toSet())
        assertFalse(assertNotNull(c.itemDetail(other)?.passkey).usable)
        assertNull(c.passkeyForSigning(other, "b3RoZXItYWxn"))
        assertEquals(ActionResult.Ok, c.deleteItem(trashed))
        assertEquals(listOf(site), c.offerablePasskeys(null).map { it.itemId })
        assertNull(c.passkeyForSigning(trashed, "dHJhc2hlZA"))
        assertEquals(listOf(site), c.offerablePasskeys("example.com").map { it.itemId })
        for (rp in listOf("Example.com", "EXAMPLE.COM", "www.example.com", "example.com.", ".example.com", "com", "")) {
            assertEquals(emptyList(), c.offerablePasskeys(rp), rp)
        }
    }

    @Test
    fun anEditorsSave_keepsTheWholeRecord_andTheHistoryAsTheEditorLeavesIt() = runBlocking<Unit> {
        val r = ItemRig()
        val id = r.id()
        val c = content(r, listOf(personalRow(r, id, login("Site", record()), rev = 20)))
        val uris = listOf("https://example.com", "https://login.example.com")
        // The editor's save adds no history entry of its own (only an automatic save does), on a password change too.
        val history = listOf(PasswordHistoryEntry("pw-0", 5L))
        val steps = listOf(
            LoginInput("Site renamed", "ana", "pw-1", uris, "n", "", true),
            LoginInput("Site renamed", "ana", "pw-2", uris, "n", "", true),
            LoginInput("Site renamed", "ana", "pw-2", uris + "https://example.org", "n", "", true),
        )
        for (input in steps) {
            val before = r.server.pushes.size
            assertEquals(ActionResult.Ok, c.saveLogin(id, input, null))
            assertEquals(before + 1, r.server.pushes.size)
            val pushed = r.pushedDoc(r.server.pushes.last().single { it.itemId == id })
            assertEquals(record(), pushed.login?.passkey, "the record as it was, its unknown keys too")
            assertEquals(mapOf("later" to JsonPrimitive("kept")), pushed.login?.passkey?.extras)
            assertEquals(history, pushed.login?.passwordHistory, input.password)
            assertEquals(input.password, pushed.login?.password)
            assertEquals(input.uris, pushed.login?.uris)
            assertTrue(pushed.favorite)
            assertEquals(record(), r.engine.open(id)?.doc?.login?.passkey)
            assertEquals(listOf(id), c.offerablePasskeys("example.com").map { it.itemId })
        }
    }

    @Test
    fun aRemoval_isOneWrite_thatChangesNothingElse_andTheVersionBeforeItBringsTheRecordBack() = runBlocking<Unit> {
        val r = ItemRig()
        val id = r.id()
        val kept = r.id()
        val original = login("Site", record())
        val c = content(
            r,
            listOf(
                personalRow(r, id, original, rev = 20),
                personalRow(r, kept, login("Kept", null, mapOf("passkey" to JsonPrimitive(5))), rev = 21),
            ),
        )
        val before = r.server.pushes.size
        assertEquals(ActionResult.Ok, c.removePasskey(id))
        assertEquals(before + 1, r.server.pushes.size)
        val pushed = r.pushedDoc(r.server.pushes.last().single())
        assertEquals(id, r.server.pushes.last().single().itemId)
        assertEquals(original.copy(login = original.login!!.copy(passkey = null)), pushed)
        assertTrue(r.engine.pendingSyncItemIds().isEmpty())
        assertEquals(emptyList(), c.offerablePasskeys(null))
        assertNull(c.itemDetail(id)?.passkey)
        assertFalse(c.state.items.single { it.itemId == id }.hasPasskey)
        assertEquals(1, c.itemDetail(id)?.previousPasswords)
        assertTrue(assertNotNull(c.itemDetail(id)).favorite)

        // Nothing left to remove: no write, and the answer of a done removal; a kept value that is no record is not touched.
        assertEquals(ActionResult.Ok, c.removePasskey(id))
        assertEquals(ActionResult.Ok, c.removePasskey(kept))
        assertEquals(before + 1, r.server.pushes.size)

        assertEquals(ActionResult.Ok, c.openItemHistory(id))
        val earlier = assertNotNull(r.server.versions[id]).first().rev
        assertEquals(ActionResult.Ok, c.restoreItemVersion(id, earlier))
        assertEquals(record(), r.engine.open(id)?.doc?.login?.passkey)
        assertEquals(listOf(id), c.offerablePasskeys(null).map { it.itemId })
        assertNotNull(c.itemDetail(id)?.passkey)

        // A reader of a shared vault is refused, and nothing is sent.
        val r2 = ItemRig()
        val ours = r2.id()
        val c2 = content(r2, emptyList(), sharedRole = "reader", shared = listOf(r2.itemRow(ours, r2.shared, r2.sharedKey, login("Ours", record()), rev = 21)))
        val sent = r2.server.pushes.size
        assertIs<ActionResult.Failed>(c2.removePasskey(ours))
        assertEquals(sent, r2.server.pushes.size)
        assertTrue(r2.engine.pendingSyncItemIds().isEmpty())
        assertEquals(record(), r2.engine.open(ours)?.doc?.login?.passkey)
    }

    @Test
    fun readingWritesNothing_aClosedOrUnopenedContentAnswersEmpty_andAnOfferHoldsNoKey() = runBlocking<Unit> {
        val r = ItemRig()
        val id = r.id()
        val unopened = content(r, listOf(personalRow(r, id, login("Site", record()), rev = 20)), open = false)
        assertEquals(emptyList(), unopened.offerablePasskeys(null))
        assertNull(unopened.passkeyForSigning(id, cred))

        val c = EngineVaultContent(r.engine, r.crypto, Host(r))
        assertEquals(ActionResult.Ok, c.syncQuietly())
        val pushes = r.server.pushes.size
        val calls = r.server.calls
        val offer = c.offerablePasskeys("example.com").single()
        assertEquals(PasskeyOfferParts(id, cred, "example.com", "dXNlci1oYW5kbGU", "ana@example.com", "Ana", 1_000L), PasskeyOfferParts.of(offer))
        assertEquals(record(), c.passkeyForSigning(id, cred))
        assertNotNull(c.itemDetail(id)?.passkey)
        assertEquals(pushes, r.server.pushes.size)
        assertEquals(calls, r.server.calls)
        assertTrue(r.engine.pendingSyncItemIds().isEmpty())

        val text = offer.toString()
        assertFalse(keyDer in text)
        assertFalse(Regex("[Kk]ey=").containsMatchIn(text), text)

        c.close()
        assertEquals(emptyList(), c.offerablePasskeys(null))
        assertNull(c.passkeyForSigning(id, cred))
        assertEquals(pushes, r.server.pushes.size)
    }

    @Test
    fun anOffersText_namesTheItemAndTheSite_neverTheHandleOrTheCredentialId() {
        val handle = "dXNlci1oYW5kbGU"
        val offer = io.silencelen.andvari.core.app.PasskeyOffer(
            itemId = "item-1", credentialId = cred, rpId = "example.com", userHandle = handle,
            userName = "ana@example.com", userDisplayName = "Ana", createdAt = 1_000L,
        )
        val text = offer.toString()
        assertTrue("item-1" in text, text)
        assertTrue("example.com" in text, text)
        assertFalse(handle in text, text)
        assertFalse(cred in text, text)
    }

    private data class PasskeyOfferParts(
        val itemId: String, val credentialId: String, val rpId: String, val userHandle: String, val userName: String,
        val userDisplayName: String?, val createdAt: Long,
    ) {
        companion object {
            fun of(o: io.silencelen.andvari.core.app.PasskeyOffer) =
                PasskeyOfferParts(o.itemId, o.credentialId, o.rpId, o.userHandle, o.userName, o.userDisplayName, o.createdAt)
        }
    }
}
