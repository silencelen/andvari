package io.silencelen.andvari.core.app.content

import io.silencelen.andvari.core.app.ActionResult
import io.silencelen.andvari.core.app.AttachmentRules
import io.silencelen.andvari.core.app.InMemoryBlobs
import io.silencelen.andvari.core.app.InMemoryFillSnapshots
import io.silencelen.andvari.core.app.InMemorySaveQueue
import io.silencelen.andvari.core.client.ItemDoc
import io.silencelen.andvari.core.client.LoginData
import io.silencelen.andvari.core.client.PasskeyRecord
import io.silencelen.andvari.core.client.PasswordHistoryEntry
import io.silencelen.andvari.core.client.items.ItemResult
import io.silencelen.andvari.core.client.items.ItemRig
import io.silencelen.andvari.core.client.items.LogHeadStamp
import io.silencelen.andvari.core.client.items.VaultAccess
import io.silencelen.andvari.core.client.items.VaultStanding
import io.silencelen.andvari.core.client.onboard.OpenedAccount
import io.silencelen.andvari.core.crypto.Bytes
import io.silencelen.andvari.core.crypto.KdfParams
import io.silencelen.andvari.core.model.wire.Mutation
import io.silencelen.andvari.core.model.wire.MutationOp
import io.silencelen.andvari.core.model.wire.SyncGrant
import io.silencelen.andvari.core.model.wire.SyncItem
import io.silencelen.andvari.core.model.wire.SyncVault
import io.silencelen.andvari.core.trust.GenesisFieldsRig
import io.silencelen.andvari.core.trust.VerifiedGenesis
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonPrimitive
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * A login's passkey and the border of a vault (spec 08 §10): out of the personal vault a login with a typed record is
 * neither moved nor copied, and nothing is written; into the personal vault from a shared one the copy comes without
 * the record; between two shared vaults the record is carried untouched; a kept value that is no record travels as any
 * unknown key. A vault's kind is told by its type: every shared vault here bears the personal vault's name.
 */
class PasskeyVaultBorderTest {
    private class Host(val r: ItemRig) : ContentHost {
        override fun wallMs(): Long = r.now
        override fun attachmentLimits() = AttachmentRules.limits(null, null)
        override fun origin(): String = "https://vault.example.com"
        override fun userId(): String = r.userId
        override fun accountId(): String = "0123456789abcdef0123456789abcdef"
        override fun backupKdfParams(): KdfParams? = null
    }

    private class Stores {
        val moves = InMemoryFillSnapshots()
        val keptSaves = InMemoryFillSnapshots()
        val files = InMemoryBlobs()
        val applied = InMemoryFillSnapshots()
        val queue = InMemorySaveQueue()
    }

    private val otherShared = "dddddddd-dddd-4ddd-8ddd-dddddddddddd"
    private val otherKey = ByteArray(32) { 11 }
    private val cred = "Y3JlZC1vbmUtc2l4dGVlbg"
    private val keyDer = "S0VZLUJZVEVTLU5PVC1QUklOVEVE"
    private val word = "pw-1"

    private fun record() = PasskeyRecord(
        credentialId = cred, rpId = "example.com", rpName = "Example", userHandle = "dXNlci1oYW5kbGU", userName = "ana@example.com",
        userDisplayName = "Ana", alg = -7, privateKey = keyDer, createdAt = 1_000L, extras = mapOf("later" to JsonPrimitive("kept")),
    )

    private fun login(name: String, pk: PasskeyRecord?, loginExtras: Map<String, JsonElement> = mapOf("loginLater" to JsonPrimitive("on"))) = ItemDoc(
        type = "login", name = name, notes = "a note", favorite = true,
        login = LoginData(
            username = "ana", password = word, uris = listOf("https://example.com", "https://login.example.com"), totp = "JBSWY3DPEHPK3PXP",
            passwordHistory = listOf(PasswordHistoryEntry("pw-0", 5L)), passkey = pk, extras = loginExtras,
        ),
        extras = mapOf("docLater" to JsonPrimitive(3)),
    )

    /** One unlock of the rig's account, so the content keeps its plans sealed where the test can see them. */
    private fun unlock(r: ItemRig): OpenedAccount {
        val seed = ByteArray(32) { 4 }
        val identity = r.crypto.boxKeypairFromSeed(seed)
        val genesis = VerifiedGenesis(GenesisFieldsRig.of(r.userId, Bytes.toB64(identity.publicKey), "instance", r.personal, 0), "00".repeat(32))
        return OpenedAccount(r.userId, ByteArray(32) { 1 }, identity, r.crypto.signKeypairFromSeed(seed), genesis, r.personal, ByteArray(32) { 7 })
    }

    /**
     * The rig's account with [personal] rows in its personal vault, the shared vault (role [sharedRole]) with [shared]
     * rows and, when [other] is set, a second shared vault with those rows. Both shared vaults bear the name "Personal".
     */
    private fun content(r: ItemRig, s: Stores, personal: List<SyncItem>, sharedRole: String = "writer", shared: List<SyncItem> = emptyList(), other: List<SyncItem>? = null): EngineVaultContent {
        r.keys.put(r.shared, r.sharedKey, sharedRole, VaultStanding.VERIFIED, LogHeadStamp(3, "ab".repeat(32)))
        val vaults = mutableListOf<SyncVault>(r.vaultRow(r.shared, r.sharedKey, "shared", "Personal"))
        val grants = mutableListOf<SyncGrant>(r.grantRow(r.shared, sharedRole))
        if (other != null) {
            r.keys.put(otherShared, otherKey, "writer", VaultStanding.VERIFIED, LogHeadStamp(3, "cd".repeat(32)))
            vaults += r.vaultRow(otherShared, otherKey, "shared", "Personal")
            grants += r.grantRow(otherShared, "writer")
        }
        val rows = personal + shared + other.orEmpty()
        for (row in rows) r.server.itemRows[row.itemId] = row
        r.server.queue.add(r.response(r.server.rev + 1, vaults = vaults, grants = grants, items = shared + other.orEmpty()))
        runBlocking { check(r.engine.sync() is ItemResult.Ok) }
        r.server.queue.add(r.response(maxOf(r.server.rev, 50L) + 1, items = personal))
        runBlocking { check(r.engine.sync() is ItemResult.Ok) }
        r.server.echo = true
        val c = EngineVaultContent(r.engine, r.crypto, Host(r), ContentKeeping(unlock(r), s.moves, s.keptSaves, s.files, s.applied, s.queue))
        runBlocking { c.syncQuietly() }
        return c
    }

    private fun puts(r: ItemRig, from: Int): List<Mutation> = r.server.pushes.drop(from).flatten().filter { it.op == MutationOp.PUT }

    /** The login as the copy must carry it: everything of [d] but its typed record. */
    private fun withoutRecord(d: ItemDoc): ItemDoc = d.copy(login = d.login!!.copy(passkey = null))

    private fun assertSameButRecord(expected: ItemDoc, got: ItemDoc, what: String) {
        assertEquals(expected.type, got.type, what)
        assertEquals(expected.name, got.name, what)
        assertEquals(expected.notes, got.notes, what)
        assertEquals(expected.favorite, got.favorite, what)
        assertEquals(expected.login, got.login, what)
        assertEquals(expected.login?.extras, got.login?.extras, what)
        assertEquals(expected.extras, got.extras, what)
    }

    @Test
    fun aPersonalLoginWithARecord_isNeitherMovedNorCopied_intoASharedVault_andNothingIsWritten() = runBlocking<Unit> {
        for (role in listOf(VaultAccess.ROLE_OWNER, VaultAccess.ROLE_WRITER)) {
            val r = ItemRig()
            val s = Stores()
            val id = r.id()
            val original = login("Site", record())
            val c = content(r, s, listOf(r.itemRow(id, r.personal, r.personalKey, original, rev = 20)), sharedRole = role)
            for (move in listOf(true, false)) {
                val pushes = r.server.pushes.size
                val uploads = r.server.uploadsTried.size
                val made = c.moveOrCopyItemWithId(id, r.shared, move)
                val failed = assertIs<ActionResult.Failed>(made.result, "$role $move")
                assertEquals(if (move) ContentCopy.PASSKEY_STAYS_MOVE else ContentCopy.PASSKEY_STAYS_COPY, failed.message, "$role $move")
                assertNull(made.madeItemId, "$role $move")
                assertEquals(pushes, r.server.pushes.size, "$role $move: nothing sent")
                assertEquals(uploads, r.server.uploadsTried.size, "$role $move: no file sent")
                assertTrue(r.engine.pendingSyncItemIds().isEmpty(), "$role $move")
                assertNull(s.moves.bytes, "$role $move: no plan kept")
                val src = assertNotNull(r.engine.open(id), "$role $move")
                assertEquals(r.personal, src.vaultId)
                assertEquals(original, src.doc, "$role $move: the source as it was, its record too")
                assertEquals(emptyList(), r.engine.items().filter { it.vaultId == r.shared }, "$role $move: nothing in the target")
                assertEquals(listOf(id), c.offerablePasskeys(null).map { it.itemId }, "$role $move")
            }
        }
    }

    @Test
    fun theSameLoginAfterItsRecordIsRemoved_movesAsAnyLogin() = runBlocking<Unit> {
        val r = ItemRig()
        val s = Stores()
        val id = r.id()
        val c = content(r, s, listOf(r.itemRow(id, r.personal, r.personalKey, login("Site", record()), rev = 20)))
        assertEquals(ActionResult.Ok, c.removePasskey(id))
        val from = r.server.pushes.size
        val made = c.moveOrCopyItemWithId(id, r.shared, true)
        assertEquals(ActionResult.Ok, made.result)
        val copyId = assertNotNull(made.madeItemId)
        assertEquals(ContentCopy.moved("Personal"), c.state.notice)
        val put = puts(r, from).single()
        assertEquals(r.shared to copyId, put.vaultId to put.itemId)
        // Sealed into a shared vault, the document also carries that vault's log head; the login is the stored one.
        val pushed = r.pushedDoc(put, r.sharedKey)
        assertEquals(withoutRecord(login("Site", record())).login, pushed.login)
        assertEquals(JsonPrimitive(3), pushed.extras["docLater"])
        assertNull(r.engine.item(id))
        assertNull(s.moves.bytes)
    }

    @Test
    fun aSharedLoginWithARecord_copiedOrMovedIntoThePersonalVault_comesWithoutItsRecord_andWithEverythingElse() = runBlocking<Unit> {
        for (move in listOf(false, true)) {
            val r = ItemRig()
            val s = Stores()
            val id = r.id()
            val original = login("Ours", record())
            val c = content(r, s, emptyList(), shared = listOf(r.itemRow(id, r.shared, r.sharedKey, original, rev = 21)))
            val from = r.server.pushes.size
            val made = c.moveOrCopyItemWithId(id, r.personal, move)
            assertEquals(ActionResult.Ok, made.result, "$move")
            val copyId = assertNotNull(made.madeItemId, "$move")
            val put = puts(r, from).single()
            assertEquals(r.personal to copyId, put.vaultId to put.itemId)
            val pushed = r.pushedDoc(put)
            assertNull(pushed.login?.passkey, "$move: no record sent")
            assertSameButRecord(withoutRecord(original), pushed, "$move: what was sent")
            val kept = assertNotNull(r.engine.open(copyId), "$move").doc
            assertNull(kept.login?.passkey, "$move")
            assertSameButRecord(withoutRecord(original), kept, "$move: what this device holds")
            assertNull(c.itemDetail(copyId)?.passkey, "$move")
            assertEquals(emptyList(), c.offerablePasskeys(null), "$move")
            assertEquals(emptyList(), c.offerablePasskeys("example.com"), "$move")
            if (move) {
                assertNull(r.engine.item(id), "a move still takes the source away")
            } else {
                assertEquals(original, assertNotNull(r.engine.open(id)).doc, "the source keeps its record")
            }
        }
    }

    @Test
    fun aCopyOfASharedVaultsItemsIntoThePersonalVault_leavesEveryRecordBehind_andCountsAsThreePlainLogins() = runBlocking<Unit> {
        val r = ItemRig()
        val s = Stores()
        val ids = List(3) { r.id() }
        val docs = listOf(login("One", null), login("Two", record()), login("Three", null))
        val c = content(r, s, emptyList(), shared = ids.indices.map { r.itemRow(ids[it], r.shared, r.sharedKey, docs[it], rev = 21L + it) })
        val from = r.server.pushes.size
        assertEquals(ActionResult.Ok, c.saveVaultItemsToPersonal(r.shared))
        assertEquals(ContentCopy.copiedToPersonal(3), c.state.notice)
        assertNull(c.state.copying)
        val sent = puts(r, from)
        assertEquals(3, sent.size)
        assertTrue(sent.all { it.vaultId == r.personal })
        val pushed = sent.map { r.pushedDoc(it) }
        assertTrue(pushed.all { it.login?.passkey == null })
        assertEquals(docs.map { it.name }.toSet(), pushed.map { it.name }.toSet())
        assertSameButRecord(withoutRecord(docs[1]), pushed.single { it.name == "Two" }, "the login that held a record")
        val copies = r.engine.items().filter { it.vaultId == r.personal }
        assertEquals(3, copies.size)
        assertTrue(copies.all { it.doc.login?.passkey == null })
        assertEquals(record(), r.engine.open(ids[1])?.doc?.login?.passkey, "the source keeps its record")
        assertEquals(emptyList(), c.offerablePasskeys(null))

        // The engine's own count of the same copy, step by step, as for three plain logins.
        val r2 = ItemRig()
        val ids2 = List(3) { r2.id() }
        content(r2, Stores(), emptyList(), shared = ids2.indices.map { r2.itemRow(ids2[it], r2.shared, r2.sharedKey, docs[it], rev = 21L + it) })
        val steps = ArrayList<Pair<Int, Int>>()
        assertEquals(3, (r2.engine.rescueToPersonal(r2.shared) { done, total -> steps += done to total } as ItemResult.Ok).value)
        assertEquals(listOf(1 to 3, 2 to 3, 3 to 3), steps)
    }

    @Test
    fun betweenTwoSharedVaults_theRecordArrivesAsItWas_andIsNotOffered() = runBlocking<Unit> {
        val r = ItemRig()
        val s = Stores()
        val id = r.id()
        val original = login("Ours", record())
        val c = content(r, s, emptyList(), shared = listOf(r.itemRow(id, r.shared, r.sharedKey, original, rev = 21)), other = emptyList())
        val from = r.server.pushes.size
        val made = c.moveOrCopyItemWithId(id, otherShared, false)
        assertEquals(ActionResult.Ok, made.result)
        val put = puts(r, from).single()
        assertEquals(otherShared, put.vaultId)
        val pushed = r.pushedDoc(put, otherKey)
        val pk = assertNotNull(pushed.login?.passkey)
        assertEquals(record(), pk)
        assertEquals(keyDer, pk.privateKey)
        assertEquals(record().extras, pk.extras)
        assertEquals(record(), r.engine.open(assertNotNull(made.madeItemId))?.doc?.login?.passkey)
        assertEquals(emptyList(), c.offerablePasskeys(null))
    }

    @Test
    fun aKeptValueThatIsNoRecord_travelsBothWaysUnchanged_andIsNeverRefused() = runBlocking<Unit> {
        val r = ItemRig()
        val s = Stores()
        val mine = r.id()
        val ours = r.id()
        val number = mapOf("passkey" to JsonPrimitive(5), "loginLater" to JsonPrimitive("on"))
        val c = content(
            r, s, listOf(r.itemRow(mine, r.personal, r.personalKey, login("Mine", null, number), rev = 20)),
            shared = listOf(r.itemRow(ours, r.shared, r.sharedKey, login("Ours", null, number), rev = 21)),
        )
        var from = r.server.pushes.size
        assertEquals(ActionResult.Ok, c.moveOrCopyItem(mine, r.shared, false))
        val out = r.pushedDoc(puts(r, from).single(), r.sharedKey)
        assertNull(out.login?.passkey)
        assertEquals(number, out.login?.extras)
        from = r.server.pushes.size
        assertEquals(ActionResult.Ok, c.moveOrCopyItem(ours, r.personal, true))
        val home = r.pushedDoc(puts(r, from).single())
        assertNull(home.login?.passkey)
        assertEquals(number, home.login?.extras)
        assertEquals(login("Ours", null, number), home)
    }

    @Test
    fun theFakeContent_keepsTheSameBorder() = runBlocking<Unit> {
        val personal = FakeVaultContent.PERSONAL_VAULT_ID
        for (role in listOf(VaultAccess.ROLE_OWNER, VaultAccess.ROLE_WRITER)) {
            val c = FakeVaultContent()
            c.addSharedVault(otherShared, "Personal", role, VaultStanding.VERIFIED)
            val id = c.seed(personal, login("Site", record()))
            for (move in listOf(true, false)) {
                val count = c.state.items.size
                val made = c.moveOrCopyItemWithId(id, otherShared, move)
                val failed = assertIs<ActionResult.Failed>(made.result, "$role $move")
                assertEquals(if (move) ContentCopy.PASSKEY_STAYS_MOVE else ContentCopy.PASSKEY_STAYS_COPY, failed.message, "$role $move")
                assertNull(made.madeItemId)
                assertEquals(count, c.state.items.size, "$role $move: nothing made")
                assertEquals(personal, c.itemDetail(id)?.vaultId)
                assertNotNull(c.itemDetail(id)?.passkey, "$role $move: the source keeps its record")
            }
        }
        for (move in listOf(false, true)) {
            val c = FakeVaultContent()
            c.addSharedVault(otherShared, "Personal", VaultAccess.ROLE_WRITER, VaultStanding.VERIFIED)
            val id = c.seed(otherShared, login("Ours", record()))
            val made = c.moveOrCopyItemWithId(id, personal, move)
            assertEquals(ActionResult.Ok, made.result, "$move")
            val copy = assertNotNull(c.itemDetail(assertNotNull(made.madeItemId)), "$move")
            assertEquals(personal, copy.vaultId)
            assertNull(copy.passkey, "$move: no record in the copy")
            assertEquals("ana", copy.username)
            assertEquals("Ours", copy.name)
            assertEquals(emptyList(), c.offerablePasskeys(null), "$move")
            if (move) assertNull(c.itemDetail(id), "$move") else assertNotNull(c.itemDetail(id)?.passkey, "the source keeps its record")
        }
    }
}
