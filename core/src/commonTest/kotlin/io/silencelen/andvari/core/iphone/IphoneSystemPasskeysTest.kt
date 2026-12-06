package io.silencelen.andvari.core.iphone

import io.silencelen.andvari.core.app.ActionResult
import io.silencelen.andvari.core.app.PasskeyOffer
import io.silencelen.andvari.core.app.content.FakeVaultContent
import io.silencelen.andvari.core.app.fake.FakeAppApi
import io.silencelen.andvari.core.client.ItemDoc
import io.silencelen.andvari.core.client.LoginData
import io.silencelen.andvari.core.client.PasskeyRecord
import io.silencelen.andvari.core.client.items.VaultAccess
import io.silencelen.andvari.core.client.items.VaultStanding
import kotlinx.coroutines.runBlocking
import kotlin.io.encoding.Base64
import kotlin.io.encoding.ExperimentalEncodingApi
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/** The passkeys the model says the system's list should hold beside the logins, over the iPhone's engine fake. */
@OptIn(ExperimentalEncodingApi::class)
class IphoneSystemPasskeysTest {
    private class Bed {
        val crashes = Crashes()
        val api: FakeAppApi
        val m: IphoneTrustModel

        init {
            val (a, model) = openVault(crashes)
            api = a
            m = model
            // The system's list holds passkeys only while the policy allows keeping data on this device.
            fake.keepDataOnDevice(true)
            // The unlock's first read, after which the content offers its passkeys.
            runBlocking { fake.refresh() }
            seen()
        }

        val fake: FakeVaultContent get() = assertNotNull(api.fakeContent, "the bed: a vault is open")

        fun seen() = m.onSnapshot(api.snapshot)

        fun seed(vaultId: String, name: String, pk: PasskeyRecord?): String = fake.seed(vaultId, login(name, pk)).also { seen() }

        fun held(): IphoneSystemLogins.Hold = assertIs<IphoneSystemLogins.Hold>(m.systemLogins(), "held")
    }

    private companion object {
        const val SAMPLE_WORD = "Rv8-meadow-copper-53"
        const val PERSONAL = FakeVaultContent.PERSONAL_VAULT_ID
        const val TEAM = "00000000-0000-4000-8000-0000000000b7"
        const val CRED = "Y3JlZC1vbmUtc2l4dGVlbg"
        const val CRED_STANDARD = "Y3JlZC1vbmUtc2l4dGVlbg=="
        const val HANDLE = "dXNlci1oYW5kbGU"
        const val HANDLE_STANDARD = "dXNlci1oYW5kbGU="

        fun record(cred: String = CRED, handle: String = HANDLE, rp: String = "example.com", user: String = "ana@example.com") = PasskeyRecord(
            credentialId = cred, rpId = rp, rpName = "Example", userHandle = handle,
            userName = user, userDisplayName = "Ana", alg = -7, privateKey = "S0VZLUJZVEVTLU5PVC1QUklOVEVE",
            createdAt = 1_000L,
        )

        fun login(name: String, pk: PasskeyRecord?) = ItemDoc(
            type = "login", name = name,
            login = LoginData(username = "ana", password = SAMPLE_WORD, uris = listOf("https://example.com"), passkey = pk),
        )

        fun offer(cred: String, handle: String) = PasskeyOffer("item-1", cred, "example.com", handle, "ana@example.com", "Ana", 1_000L)
    }

    /** Attack: a passkey dropped, given another item's id or site, or the password identities changed by its coming. */
    @Test
    fun anOpenPersonalVaultHoldsTheLoginsPasskeyBesideItsPasswordIdentity() {
        val b = Bed()
        val id = b.seed(PERSONAL, "With key", record())
        val hold = b.held()
        val one = hold.passkeys.single()
        assertEquals(IphonePasskeyIdentity(id, "example.com", "ana@example.com", CRED_STANDARD, HANDLE_STANDARD), one)
        assertEquals(b.fake.credentialIdentities(), hold.list, "the password identities as the content gives them")
        b.crashes.none()
    }

    /** Attack: the url alphabet or the missing padding handed on, so the phone's plain decoding refuses or misreads it. */
    @Test
    fun everyCredentialIdIsHandedInTheStandardPaddedForm() {
        val cases = listOf(
            Triple(byteArrayOf(0xFB.toByte(), 0xEF.toByte(), 0xFF.toByte()), "--__", "++//"),
            Triple(byteArrayOf(0xFB.toByte(), 0xEF.toByte(), 0xFF.toByte(), 0xFB.toByte(), 0xFF.toByte()), "--__-_8", "++//+/8="),
            Triple(byteArrayOf(0xFB.toByte(), 0xEF.toByte(), 0xFF.toByte(), 0xFB.toByte()), "--__-w", "++//+w=="),
        )
        val b = Bed()
        val ids = cases.mapIndexed { n, (_, url, _) -> b.seed(PERSONAL, "Key $n", record(cred = url, user = "user$n")) }
        val got = b.held().passkeys
        assertEquals(cases.size, got.size, "one identity each: $got")
        cases.forEachIndexed { n, (bytes, _, standard) ->
            val identity = got.single { it.itemId == ids[n] }
            assertEquals(standard, identity.credentialId, "case $n")
            assertContentEquals(bytes, Base64.Default.decode(identity.credentialId), "case $n decodes to the same bytes")
            assertEquals(HANDLE_STANDARD, identity.userHandle, "case $n")
        }
        b.crashes.none()
    }

    /** Attack: a shared vault's passkey offered by the system, whatever this account's role in it. */
    @Test
    fun aSharedVaultsPasskeyIsNeverHandedForAnyRole() {
        for (role in listOf(VaultAccess.ROLE_OWNER, VaultAccess.ROLE_WRITER, VaultAccess.ROLE_READER)) {
            val b = Bed()
            b.fake.addSharedVault(TEAM, "Team", role, VaultStanding.VERIFIED)
            val shared = b.seed(TEAM, "Shared key", record(cred = "c2hhcmVkLWNyZWQ", user = "team@example.com"))
            val own = b.seed(PERSONAL, "Own key", record())
            val hold = b.held()
            assertEquals(listOf(own), hold.passkeys.map { it.itemId }, "role $role")
            assertTrue(hold.passkeys.none { it.itemId == shared || it.userName == "team@example.com" }, "role $role")
            b.crashes.none()
        }
    }

    /** Attack: one unreadable record throwing out into the phone, or taking the other passkeys with it. */
    @Test
    fun aRecordThatDoesNotDecodeIsLeftOutAndTheOthersStay() {
        val b = Bed()
        val good = b.seed(PERSONAL, "Good", record())
        b.seed(PERSONAL, "Bad id", record(cred = "not base64!", user = "bad@example.com"))
        b.seed(PERSONAL, "No handle", record(cred = "b3RoZXItY3JlZA", handle = "", user = "none@example.com"))
        val hold = b.held()
        assertEquals(listOf(good), hold.passkeys.map { it.itemId })
        assertEquals(b.fake.credentialIdentities(), hold.list, "the password identities as the content gives them")
        b.crashes.none()

        assertEquals(null, iphonePasskeyIdentity(offer("not base64!", HANDLE)), "an id that is no base64url")
        assertEquals(null, iphonePasskeyIdentity(offer("", HANDLE)), "an empty id")
        assertEquals(null, iphonePasskeyIdentity(offer(CRED, "")), "an empty handle")
        assertEquals(null, iphonePasskeyIdentity(offer(CRED, "dXNl+/")), "the standard alphabet")
        assertEquals(null, iphonePasskeyIdentity(offer(CRED, "$HANDLE=")), "padding")
        assertEquals(CRED_STANDARD, assertNotNull(iphonePasskeyIdentity(offer(CRED, HANDLE))).credentialId)
    }

    /** Attack: a passkey handed to the system once the content the model shows was retired. */
    @Test
    fun aRetiredContentHandsNothing() {
        val b = Bed()
        b.seed(PERSONAL, "With key", record())
        assertEquals(1, b.held().passkeys.size, "the bed: handed while open")
        assertIs<GuardedContent>(b.m.content.value, "the bed: the content on show").retire()
        assertEquals(IphoneSystemLogins.Leave, b.m.systemLogins())
        b.crashes.none()
    }

    /** Attack: a passkey handed to the system while the server forbids keeping data on this device. */
    @Test
    fun whileKeepingDataOnTheDeviceIsForbidden_noPasskeyIsHanded() {
        val b = Bed()
        b.seed(PERSONAL, "With key", record())
        assertEquals(1, b.held().passkeys.size, "the bed: handed while allowed")
        b.fake.keepDataOnDevice(false)
        b.seen()
        assertEquals(emptyList(), b.held().passkeys)
        assertEquals(1, b.fake.offerablePasskeys(null).size, "the bed: the content still offers it to a live signer")
        b.fake.keepDataOnDevice(true)
        b.seen()
        assertEquals(1, b.held().passkeys.size, "handed again once allowed")
        b.crashes.none()
    }

    /** Attack: a removed passkey kept in the system's list. */
    @Test
    fun aRemovedPasskeyLeavesTheNextAnswer() {
        val b = Bed()
        val id = b.seed(PERSONAL, "With key", record())
        val other = b.seed(PERSONAL, "Other key", record(cred = "b3RoZXItY3JlZA", user = "bo@example.com"))
        assertEquals(setOf(id, other), b.held().passkeys.map { it.itemId }.toSet(), "the bed: both handed")
        val content = assertNotNull(b.m.content.value, "the bed: content on show")
        assertEquals(ActionResult.Ok, runBlocking { content.removePasskey(id) })
        b.seen()
        val after = b.held()
        assertEquals(listOf(other), after.passkeys.map { it.itemId })
        assertTrue(b.fake.state.items.any { it.itemId == id }, "the login itself stays")
        b.crashes.none()
    }

    /** Attack: the credential id or the account's handle at the site written into a log line. */
    @Test
    fun anIdentitysTextNamesTheItemAndTheSiteOnly() {
        val identity = IphonePasskeyIdentity("item-7", "example.com", "ana@example.com", CRED_STANDARD, HANDLE_STANDARD)
        val text = identity.toString() + IphoneSystemLogins.Hold(emptyList(), listOf(identity)).toString()
        assertTrue("item-7" in text && "example.com" in text, text)
        for (part in listOf(CRED_STANDARD, CRED, HANDLE_STANDARD, HANDLE, "ana@example.com")) {
            assertFalse(part in text, "no $part in the text")
        }
    }
}
