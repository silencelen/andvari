package io.silencelen.andvari.core.iphone

import io.silencelen.andvari.core.app.ActionResult
import io.silencelen.andvari.core.app.content.FakeVaultContent
import io.silencelen.andvari.core.client.ItemDoc
import io.silencelen.andvari.core.client.LoginData
import io.silencelen.andvari.core.client.PasskeyRecord
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull

/**
 * The phone's guarded content guards the passkey calls as it guards a password: once the model has retired it, no
 * passkey is offered, no record to sign with is handed out and no removal is written, while the content under it may
 * still be open.
 */
class GuardedContentPasskeyTest {
    private val cred = "Y3JlZC1vbmUtc2l4dGVlbg"
    private val word = "pw-1"

    private fun record() = PasskeyRecord(
        credentialId = cred, rpId = "example.com", rpName = "Example", userHandle = "dXNlci1oYW5kbGU",
        userName = "ana@example.com", userDisplayName = "Ana", alg = -7, privateKey = "S0VZLUJZVEVTLU5PVC1QUklOVEVE",
        createdAt = 1_000L,
    )

    private fun login(name: String, pk: PasskeyRecord?) = ItemDoc(
        type = "login", name = name,
        login = LoginData(username = "ana", password = word, uris = listOf("https://example.com"), passkey = pk),
    )

    private class Opened(val fake: FakeVaultContent, val guarded: GuardedContent, val withKey: String, val plain: String)

    private fun opened(): Opened {
        val fake = FakeVaultContent()
        val withKey = fake.seed(FakeVaultContent.PERSONAL_VAULT_ID, login("With key", record()))
        val plain = fake.seed(FakeVaultContent.PERSONAL_VAULT_ID, login("Plain", null))
        val g = GuardedContent(fake) { }
        runBlocking { g.refresh() }
        return Opened(fake, g, withKey, plain)
    }

    @Test
    fun beforeRetiring_theThreePasskeyCallsWork() = runBlocking<Unit> {
        val o = opened()
        assertEquals(listOf(o.withKey), o.guarded.offerablePasskeys(null).map { it.itemId })
        assertEquals(cred, assertNotNull(o.guarded.passkeyForSigning(o.withKey, cred)).credentialId)
        assertEquals(ActionResult.Ok, o.guarded.removePasskey(o.withKey))
        assertNull(assertNotNull(o.fake.serverDoc(o.withKey)).login?.passkey)
    }

    @Test
    fun afterRetiring_noPasskeyIsOfferedHandedOutOrRemoved() = runBlocking<Unit> {
        val o = opened()
        o.guarded.retire()
        // The content under it is still open and would answer.
        assertEquals(listOf(o.withKey), o.fake.offerablePasskeys(null).map { it.itemId })
        assertNotNull(o.fake.passkeyForSigning(o.withKey, cred))

        assertEquals(emptyList(), o.guarded.offerablePasskeys(null))
        assertEquals(emptyList(), o.guarded.offerablePasskeys("example.com"))
        assertNull(o.guarded.passkeyForSigning(o.withKey, cred))
        val deleted = o.guarded.deleteItem(o.plain)
        assertIs<ActionResult.NotDone>(deleted)
        assertEquals(deleted, o.guarded.removePasskey(o.withKey))
        assertEquals(cred, assertNotNull(o.fake.serverDoc(o.withKey)).login?.passkey?.credentialId)
        assertNotNull(o.fake.serverDoc(o.plain))
    }

    @Test
    fun theCreateSide_worksBeforeRetiring_andAfterwardsAnswersNothingAndWritesNothing() = runBlocking<Unit> {
        val o = opened()
        val fresh = record().copy(credentialId = "bmV3LWNyZWQtc2l4dGVlbg", userHandle = "b3RoZXI")
        assertEquals(listOf(cred), o.guarded.passkeyExcludes("example.com"))
        assertEquals(ActionResult.Ok, o.guarded.savePasskey(fresh, null, mustReachServer = false))
        assertEquals(3, o.fake.state.items.size)

        val p = opened()
        p.guarded.retire()
        assertEquals(listOf(cred), p.fake.passkeyExcludes("example.com"))
        assertEquals(emptyList(), p.guarded.passkeyExcludes("example.com"))
        val deleted = p.guarded.deleteItem(p.plain)
        assertIs<ActionResult.NotDone>(deleted)
        assertEquals(deleted, p.guarded.savePasskey(fresh, null, mustReachServer = false))
        assertEquals(deleted, p.guarded.savePasskey(record().copy(credentialId = "bmV3LWNyZWQtc2l4dGVlbg"), null, mustReachServer = false))
        assertEquals(2, p.fake.state.items.size)
        assertEquals(cred, assertNotNull(p.fake.serverDoc(p.withKey)).login?.passkey?.credentialId)
    }
}
