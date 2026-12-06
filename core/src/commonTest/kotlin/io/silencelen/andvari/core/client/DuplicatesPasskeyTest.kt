package io.silencelen.andvari.core.client

import io.silencelen.andvari.core.client.Duplicates.duplicateClusters
import io.silencelen.andvari.core.client.Duplicates.planKeep
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * A merge of duplicates, or keeping one copy of a differs cluster, sends the other copies to the
 * trash. A passkey held only by such a copy must not go with it unannounced: the plan carries it
 * onto the copy that stays, or, when the copies hold passkeys that differ, it refuses.
 */
class DuplicatesPasskeyTest {
    private var seq = 0L

    private fun login(
        itemId: String,
        password: String = "hunter2",
        uris: List<String> = listOf("https://example.com"),
        totp: String? = null,
        passkey: PasskeyRecord? = null,
        updatedAt: Long = ++seq,
        docOver: (ItemDoc) -> ItemDoc = { it },
    ): VaultItem = VaultItem(
        itemId = itemId,
        vaultId = "v1",
        rev = 1,
        updatedAt = updatedAt,
        doc = docOver(
            ItemDoc(
                type = "login",
                name = itemId,
                login = LoginData(
                    username = "u@example.com",
                    password = password,
                    uris = uris,
                    totp = totp,
                    passkey = passkey,
                ),
            ),
        ),
    )

    private fun record(credentialId: String) = PasskeyRecord(
        credentialId = credentialId,
        rpId = "example.com",
        userHandle = "dXNlcg",
        userName = "u@example.com",
        alg = -7,
        privateKey = "a2V5LWJ5dGVz",
        createdAt = 1_000,
    )

    private val noRole: (String) -> String? = { null }

    private val passkeysRefusal = Duplicates.REFUSAL_PASSKEYS

    @Test
    fun aMergeWithSplitDataRefusesForTheSplitBeforeThePasskeys() {
        val clusters = duplicateClusters(
            listOf(
                login("a", totp = "otpauth://totp/x?secret=GEZDGNBV", passkey = record("Y3JlZC1vbmU")),
                login("b", passkey = record("Y3JlZC10d28")) { it.copy(notes = "kept elsewhere") },
            ),
            noRole,
        )
        assertNull(clusters[0].merge)
        assertContains(clusters[0].mergeRefusal!!, "merge by hand")
        assertNotEquals(passkeysRefusal, clusters[0].mergeRefusal)
    }

    @Test
    fun mergeCarriesTheRecordOfAMemberThatIsNotTheSurvivor() {
        val held = record("Y3JlZC1vbmU")
        val clusters = duplicateClusters(
            listOf(
                login(
                    "holder",
                    uris = listOf("https://example.com", "https://old.example.com"),
                    passkey = held,
                    updatedAt = 100,
                ) { it.copy(favorite = true) },
                login("newer", uris = listOf("https://example.com/login"), updatedAt = 200),
            ),
            noRole,
        )
        val plan = assertNotNull(clusters[0].merge)
        assertEquals("newer", plan.survivorId)
        assertEquals(listOf("holder"), plan.loserIds)
        assertEquals(held, plan.doc.login?.passkey)
        assertEquals(
            listOf("https://example.com/login", "https://example.com", "https://old.example.com"),
            plan.doc.login?.uris,
        )
        assertTrue(plan.doc.favorite)
    }

    @Test
    fun mergeOfTwoHoldersOfTheSameRecordGoesThrough() {
        val clusters = duplicateClusters(
            listOf(
                login("a", passkey = record("Y3JlZC1vbmU"), updatedAt = 100),
                login("b", passkey = record("Y3JlZC1vbmU"), updatedAt = 200),
                login("c", updatedAt = 50),
            ),
            noRole,
        )
        assertNull(clusters[0].mergeRefusal)
        val plan = assertNotNull(clusters[0].merge)
        assertEquals("b", plan.survivorId)
        assertEquals(record("Y3JlZC1vbmU"), plan.doc.login?.passkey)
    }

    @Test
    fun mergeOfTwoHoldersOfDifferentRecordsRefuses() {
        val clusters = duplicateClusters(
            listOf(
                login("a", passkey = record("Y3JlZC1vbmU")),
                login("b", passkey = record("Y3JlZC10d28")),
            ),
            noRole,
        )
        assertNull(clusters[0].merge)
        assertEquals(passkeysRefusal, clusters[0].mergeRefusal)
    }

    @Test
    fun aMergeRefusedTodayKeepsTheRefusalItHasToday() {
        val bare = listOf(
            login("a", totp = "otpauth://totp/x?secret=GEZDGNBV"),
            login("b", totp = "otpauth://totp/x?secret=JBSWY3DP"),
        )
        val today = duplicateClusters(bare, noRole)[0].mergeRefusal
        assertNotNull(today)
        val withRecords = listOf(
            bare[0].copy(doc = bare[0].doc.copy(login = bare[0].doc.login?.copy(passkey = record("Y3JlZC1vbmU")))),
            bare[1].copy(doc = bare[1].doc.copy(login = bare[1].doc.login?.copy(passkey = record("Y3JlZC10d28")))),
        )
        val clusters = duplicateClusters(withRecords, noRole)
        assertNull(clusters[0].merge)
        assertEquals(today, clusters[0].mergeRefusal)
    }

    @Test
    fun keepWithoutARecordCarriesTheOneAnotherCopyHolds() {
        val held = record("Y3JlZC1vbmU")
        val items = listOf(
            login("kept", password = "pw-new", updatedAt = 20),
            login("other", password = "pw-old", passkey = held, updatedAt = 10),
        )
        val plan = planKeep(items, listOf("kept", "other"), "kept", noRole, 777)
        assertNull(plan.keepRefusal)
        val keep = assertNotNull(plan.keep)
        assertEquals("kept", keep.survivorId)
        assertEquals(listOf("other"), keep.loserIds)
        assertEquals(held, keep.doc.login?.passkey)
    }

    @Test
    fun keepWithItsOwnRecordKeepsItsOwnAgainstADifferentOne() {
        val own = record("Y3JlZC1vbmU")
        val items = listOf(
            login("kept", password = "pw-new", passkey = own, updatedAt = 20),
            login("other", password = "pw-old", passkey = record("Y3JlZC10d28"), updatedAt = 10),
        )
        val plan = planKeep(items, listOf("kept", "other"), "kept", noRole, 777)
        assertNull(plan.keepRefusal)
        assertEquals(own, assertNotNull(plan.keep).doc.login?.passkey)
    }

    @Test
    fun keepWithoutARecordRefusesWhenTheOthersHoldDifferentOnes() {
        val items = listOf(
            login("kept", password = "pw-new", updatedAt = 20),
            login("other", password = "pw-old", passkey = record("Y3JlZC1vbmU"), updatedAt = 10),
            login("older", password = "ancient", passkey = record("Y3JlZC10d28"), updatedAt = 5),
        )
        val plan = planKeep(items, listOf("kept", "other", "older"), "kept", noRole, 777)
        assertNull(plan.keep)
        assertEquals(passkeysRefusal, plan.keepRefusal)
    }
}
