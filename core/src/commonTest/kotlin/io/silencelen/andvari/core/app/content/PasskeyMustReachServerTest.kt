package io.silencelen.andvari.core.app.content

import io.silencelen.andvari.core.app.ActionResult
import io.silencelen.andvari.core.app.AttachmentRules
import io.silencelen.andvari.core.app.LoginInput
import io.silencelen.andvari.core.client.ItemDoc
import io.silencelen.andvari.core.client.LoginData
import io.silencelen.andvari.core.client.PasskeyRecord
import io.silencelen.andvari.core.client.items.DurableCache
import io.silencelen.andvari.core.client.items.ItemResult
import io.silencelen.andvari.core.client.items.ItemRig
import io.silencelen.andvari.core.client.items.Written
import io.silencelen.andvari.core.crypto.KdfParams
import io.silencelen.andvari.core.model.wire.SyncItem
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue

/**
 * A passkey save that must reach the server: on a device whose copy keeps a durable queue of changes, the ordinary save
 * of a passkey waits in that queue when the server cannot be reached and answers Ok, while a save in the must-reach mode
 * answers Failed and keeps nothing (no waiting change, no new login, the earlier passkey of that account as it was). Every
 * other save waits in the queue as before.
 */
class PasskeyMustReachServerTest {
    private class Host(val r: ItemRig) : ContentHost {
        override fun wallMs(): Long = r.now
        override fun attachmentLimits() = AttachmentRules.limits(null, null)
        override fun origin(): String = "https://vault.example.com"
        override fun userId(): String = r.userId
        override fun accountId(): String = "0123456789abcdef0123456789abcdef"
        override fun backupKdfParams(): KdfParams? = null
        override fun offlineCacheAllowed(): Boolean = true
    }

    private val cred = "Y3JlZC1vbmUtc2l4dGVlbg"
    private val newCred = "bmV3LWNyZWQtc2l4dGVlbg"
    private val thirdCred = "dGhpcmQtY3JlZC1zaXh0ZWVu"
    private val handle = "dXNlci1oYW5kbGU"

    private fun record(id: String = cred, at: Long = 1_000L) = PasskeyRecord(
        credentialId = id, rpId = "example.com", rpName = "Example", userHandle = handle, userName = "ana@example.com",
        userDisplayName = "Ana", alg = -7, privateKey = "S0VZLUJZVEVTLU5PVC1QUklOVEVE", createdAt = at,
    )

    private fun login(pk: PasskeyRecord) = ItemDoc(
        type = "login", name = "Example", notes = "n",
        login = LoginData(username = "ana", password = "pw-1", uris = listOf("https://example.com"), passkey = pk),
    )

    /** A device's copy (durable queue) with [personal] read from the server, opened as the content. */
    private fun content(r: ItemRig, personal: List<SyncItem>): EngineVaultContent {
        for (row in personal) r.server.itemRows[row.itemId] = row
        r.server.queue.add(r.response(maxOf(r.server.rev, 50L) + 1, items = personal))
        runBlocking { check(r.engine.sync() is ItemResult.Ok) }
        r.server.echo = true
        val c = EngineVaultContent(r.engine, r.crypto, Host(r))
        runBlocking { c.syncQuietly() }
        return c
    }

    private fun waiting(r: ItemRig): List<String> = r.cache.pending().map { it.mutationId }

    private fun shown(r: ItemRig): List<Pair<String, PasskeyRecord?>> = r.engine.items().map { it.itemId to r.engine.open(it.itemId)?.doc?.login?.passkey }.sortedBy { it.first }

    @Test
    fun theOrdinarySave_waitsInTheDurableQueue_andAnswersOk_whenTheServerCannotBeReached() = runBlocking<Unit> {
        val r = ItemRig(DurableCache())
        val c = content(r, emptyList())
        r.server.offline = true
        assertEquals(ActionResult.Ok, c.savePasskey(record(id = newCred), null, mustReachServer = false))
        assertEquals(1, waiting(r).size, "the write waits on the device")
        assertEquals(listOf(record(id = newCred)), r.engine.items().mapNotNull { r.engine.open(it.itemId)?.doc?.login?.passkey })
    }

    @Test
    fun aMustReachSave_ofANewLogin_answersFailed_andKeepsNothing_whenTheServerCannotBeReached() = runBlocking<Unit> {
        val r = ItemRig(DurableCache())
        val c = content(r, emptyList())
        val pushes = r.server.pushes.size
        r.server.offline = true
        assertIs<ActionResult.Failed>(c.savePasskey(record(id = newCred), null, mustReachServer = true))
        assertEquals(emptyList(), waiting(r), "no change waits")
        assertEquals(emptyList(), r.engine.items(), "no login was made")
        assertEquals(emptyList(), c.state.items)
        assertEquals(emptyList(), c.passkeyExcludes("example.com"))
        assertEquals(pushes, r.server.pushes.size)
        r.server.offline = false
        assertEquals(ActionResult.Ok, c.refresh())
        assertEquals(emptyList(), r.engine.items(), "nothing lands later")
    }

    @Test
    fun aMustReachSave_overAnEarlierPasskey_answersFailed_andLeavesTheEarlierOneAsItWas() = runBlocking<Unit> {
        val r = ItemRig(DurableCache())
        val id = r.id()
        val c = content(r, listOf(r.itemRow(id, r.personal, r.personalKey, login(record()), rev = 20)))
        val before = shown(r)
        r.server.offline = true
        assertIs<ActionResult.Failed>(c.savePasskey(record(id = newCred, at = 2_000L), null, mustReachServer = true))
        assertEquals(emptyList(), waiting(r))
        assertEquals(before, shown(r))
        assertEquals(record(), r.engine.open(id)?.doc?.login?.passkey)
        assertEquals(listOf(cred), c.passkeyExcludes("example.com"))
        r.server.offline = false
        assertEquals(ActionResult.Ok, c.refresh())
        assertEquals(record(), r.engine.open(id)?.doc?.login?.passkey, "nothing lands later")
    }

    @Test
    fun aMustReachSave_overAPasskeyThatStillWaits_putsTheWaitingChangeBackAsItWas() = runBlocking<Unit> {
        val r = ItemRig(DurableCache())
        val c = content(r, emptyList())
        r.server.offline = true
        assertEquals(ActionResult.Ok, c.savePasskey(record(id = newCred), null, mustReachServer = false))
        val queued = waiting(r)
        val before = shown(r)
        assertEquals(1, queued.size)
        assertIs<ActionResult.Failed>(c.savePasskey(record(id = thirdCred, at = 2_000L), null, mustReachServer = true))
        assertEquals(queued, waiting(r), "the change that waited before is back, as it was")
        assertEquals(before, shown(r))
        r.server.offline = false
        assertEquals(ActionResult.Ok, c.refresh())
        assertEquals(listOf(record(id = newCred)), r.engine.items().mapNotNull { r.engine.open(it.itemId)?.doc?.login?.passkey })
    }

    @Test
    fun aMustReachSave_thatTheServerRefuses_answersFailed_andKeepsNothing() = runBlocking<Unit> {
        for (refusal in listOf(503 to "server_error", 429 to "rate_limited")) {
            val r = ItemRig(DurableCache())
            val id = r.id()
            val c = content(r, listOf(r.itemRow(id, r.personal, r.personalKey, login(record()), rev = 20)))
            r.server.refuseWith = refusal
            assertIs<ActionResult.Failed>(c.savePasskey(record(id = newCred, at = 2_000L), null, mustReachServer = true), "$refusal")
            assertIs<ActionResult.Failed>(c.savePasskey(record(id = thirdCred).copy(userHandle = "b3RoZXI"), null, mustReachServer = true), "$refusal")
            assertEquals(emptyList(), waiting(r), "$refusal")
            assertEquals(listOf(id to record()), shown(r), "$refusal")
        }
        val r = ItemRig(DurableCache())
        val c = content(r, emptyList())
        r.server.rejectIf = { "invalid_item" }
        assertIs<ActionResult.Failed>(c.savePasskey(record(id = newCred), null, mustReachServer = true))
        assertEquals(emptyList(), waiting(r))
        assertEquals(emptyList(), r.engine.items())
    }

    @Test
    fun aMustReachSave_thatTheServerTakes_answersOk_andTheLoginHoldsIt() = runBlocking<Unit> {
        val r = ItemRig(DurableCache())
        val c = content(r, emptyList())
        assertEquals(ActionResult.Ok, c.savePasskey(record(id = newCred), null, mustReachServer = true))
        assertEquals(emptyList(), waiting(r))
        val saved = r.engine.open(r.engine.items().single().itemId)!!
        assertTrue(saved.itemId in r.server.itemRows, "the server holds it")
        assertEquals(record(id = newCred), saved.doc.login?.passkey)
    }

    @Test
    fun everyOtherSave_stillWaitsInTheDurableQueue_whenTheServerCannotBeReached() = runBlocking<Unit> {
        val r = ItemRig(DurableCache())
        val c = content(r, emptyList())
        r.server.offline = true
        assertEquals(ActionResult.Ok, c.saveLogin(null, LoginInput("Bank", "ana", "pw-a1", listOf("https://bank.example.com"), "", "", false), null))
        assertEquals(1, waiting(r).size)
        val outcome = r.engine.save(null, ItemDoc(type = "login", name = "Shop", login = LoginData(username = "ana", password = "pw-b2")))
        assertEquals(Written.QUEUED, assertIs<ItemResult.Ok<*>>(outcome).let { (it.value as io.silencelen.andvari.core.client.items.SavedItem).outcome })
        assertEquals(2, waiting(r).size)
        assertEquals(2, r.engine.items().size)
    }

    @Test
    fun theFakeContent_answersAMustReachSaveAsTheEngineDoes() = runBlocking<Unit> {
        val f = FakeVaultContent()
        f.seed(FakeVaultContent.PERSONAL_VAULT_ID, login(record()))
        assertEquals(ActionResult.Ok, f.refresh())
        f.setOffline(true)
        assertIs<ActionResult.Failed>(f.savePasskey(record(id = newCred, at = 2_000L), null, mustReachServer = true))
        assertIs<ActionResult.Failed>(f.savePasskey(record(id = thirdCred).copy(userHandle = "b3RoZXI"), null, mustReachServer = true))
        assertEquals(emptySet(), f.waitingChanges(FakeVaultContent.PERSONAL_VAULT_ID))
        assertEquals(listOf(cred), f.passkeyExcludes("example.com"))
        assertEquals(1, f.state.items.size, "no login was made")
        assertEquals(ActionResult.Ok, f.savePasskey(record(id = newCred, at = 2_000L), null, mustReachServer = false))
        assertEquals(1, f.waitingChanges(FakeVaultContent.PERSONAL_VAULT_ID).size, "the ordinary save waits")
    }
}
