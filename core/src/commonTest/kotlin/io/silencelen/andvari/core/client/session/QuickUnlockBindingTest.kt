package io.silencelen.andvari.core.client.session

import io.silencelen.andvari.core.crypto.createCryptoProvider
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

/**
 * What quick unlock's record is bound to: the associated data ([quickUnlockAad]) and the platform key's slot
 * ([quickUnlockSlot]) join the origin and the account with "|" and write no length, so they are unambiguous only while
 * the origin is a pinned origin and the account a uuid. Both refuse anything else, and the bytes of a pair that passes
 * are those of 26 November 2026, so no record kept before then changes its binding.
 */
class QuickUnlockBindingTest {
    private val crypto = createCryptoProvider()
    private val origin = "https://vault.example"
    private val user = "123e4567-e89b-42d3-a456-426614174000"

    /**
     * Two different pairs that once gave one value (an origin ending in "|x" with an account, and the origin with "x|"
     * before the account), so a record sealed for one opened for the other: both are refused, for the associated data
     * and for the slot. In the same bed, the pair they were made from passes.
     */
    @Test fun twoPairsThatGaveOneValueAreBothRefused() {
        val pairs = listOf("$origin|x" to user, origin to "x|$user")
        for ((o, u) in pairs) {
            assertNull(quickUnlockAad(o, u), "the associated data of ($o, $u)")
            assertNull(quickUnlockSlot(crypto, o, u), "the slot of ($o, $u)")
        }
        assertNotNull(quickUnlockAad(origin, user))
        assertNotNull(quickUnlockSlot(crypto, origin, user))
    }

    /**
     * An origin or an account with the joining character, or outside the grammar in any other way (a path, an upper-case
     * host, plain http to another host, an account that is not a lowercase uuid, an empty one), is refused by both.
     */
    @Test fun anOriginOrAccountOutsideTheGrammarIsRefused() {
        val origins = listOf("https://va|ult.example", "https://vault.example/", "https://Vault.example", "http://vault.example", "vault.example", "")
        val users = listOf("123e4567|e89b-42d3-a456-426614174000", "123e4567-e89b-42d3-a456-42661417400|", "user-1", user.uppercase(), "", "$user|")
        for (o in origins) {
            assertNull(quickUnlockAad(o, user), "origin $o")
            assertNull(quickUnlockSlot(crypto, o, user), "origin $o")
        }
        for (u in users) {
            assertNull(quickUnlockAad(origin, u), "account $u")
            assertNull(quickUnlockSlot(crypto, origin, u), "account $u")
        }
        assertNotNull(quickUnlockAad("http://localhost:8080", user), "the development origin passes")
    }

    /** A pair that passes gives exactly the bytes and the slot it gave before the grammar was checked here. */
    @Test fun aPairThatPassesKeepsItsBytes() {
        assertContentEquals("andvari/ovh|quick-unlock|https://vault.example|123e4567-e89b-42d3-a456-426614174000".encodeToByteArray(), quickUnlockAad(origin, user))
        assertEquals("andvari.ovh.3db2cae77b173117a8dd3f8c0ca0932f.qk", quickUnlockSlot(crypto, origin, user))
        assertNotEquals(quickUnlockSlot(crypto, origin, user), quickUnlockSlot(crypto, "https://other.example", user))
    }
}
