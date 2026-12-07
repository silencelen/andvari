package io.silencelen.andvari.app.trust

import io.silencelen.andvari.core.app.ActionResult
import io.silencelen.andvari.core.app.content.FakeVaultContent
import io.silencelen.andvari.core.app.content.VaultContent
import io.silencelen.andvari.core.client.ItemDoc
import io.silencelen.andvari.core.client.LoginData
import io.silencelen.andvari.core.client.PasskeyRecord
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs

/**
 * The app's guarded content carries the create side of passkeys through, and an exception that escapes it is contained
 * as any other: the exclude list answers empty, the save answers the general refusal (so the site gets no credential),
 * and nothing of the exception is shown.
 */
class GuardedPasskeyCreateTest {
    private val quietText = "the-text-of-the-exception"

    private fun record(id: String, handle: String) = PasskeyRecord(
        credentialId = id, rpId = "example.com", userHandle = handle, userName = "ana@example.com", alg = -7,
        privateKey = "S0VZLUJZVEVTLU5PVC1QUklOVEVE", createdAt = 1_000L,
    )

    private class Throwing(val inner: VaultContent, val text: String) : VaultContent by inner {
        override fun passkeyExcludes(rpId: String): List<String> = throw IllegalStateException(text)
        override suspend fun savePasskey(record: PasskeyRecord, siteUrl: String?, mustReachServer: Boolean): ActionResult = throw IllegalStateException(text)
    }

    @Test
    fun theTwoCallsReachTheContent() = runBlocking<Unit> {
        val fake = FakeVaultContent()
        fake.seed(FakeVaultContent.PERSONAL_VAULT_ID, ItemDoc(type = "login", name = "Bank", login = LoginData(passkey = record("Y3JlZC1vbmU", "dXNlcg"))))
        val g = GuardedContent(fake, onFault = { })
        g.refresh()
        assertEquals(listOf("Y3JlZC1vbmU"), g.passkeyExcludes("example.com"))
        assertEquals(ActionResult.Ok, g.savePasskey(record("Y3JlZC10d28", "b3RoZXI"), null, mustReachServer = true))
        assertEquals(2, fake.state.items.size)
    }

    @Test
    fun anExceptionInEither_isContained() = runBlocking<Unit> {
        val faults = ArrayList<String?>()
        val g = GuardedContent(Throwing(FakeVaultContent(), quietText), onFault = { faults += it })
        assertEquals(emptyList(), g.passkeyExcludes("example.com"))
        assertEquals(listOf<String?>(null), faults)
        val saved = assertIs<ActionResult.Failed>(g.savePasskey(record("Y3JlZC10d28", "b3RoZXI"), null, mustReachServer = true))
        assertFalse(saved.message.contains(quietText))
    }
}
