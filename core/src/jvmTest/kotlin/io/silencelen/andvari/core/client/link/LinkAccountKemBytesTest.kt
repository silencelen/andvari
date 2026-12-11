package io.silencelen.andvari.core.client.link

import io.silencelen.andvari.core.crypto.KeyPairBytes
import java.lang.reflect.Field
import java.lang.reflect.Modifier
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * The account a link engine acts for holds the account's ML-KEM key as public bytes alone. No field of it has the guarded
 * pair's type for that key, so the decapsulation key never reaches link code; the only guarded pairs it holds are the
 * identity and signing pairs it seals and signs with. The classes are read by name, so the check does not lean on a
 * field the product may rename.
 */
class LinkAccountKemBytesTest {
    private val linkAccount: Class<*> = Class.forName("io.silencelen.andvari.core.client.link.LinkAccount")
    private val guardedPair: Class<*> = Class.forName("io.silencelen.andvari.core.client.onboard.GuardedKeyPair")

    private fun fields(): List<Field> =
        linkAccount.declaredFields.filter { !Modifier.isStatic(it.modifiers) && !it.isSynthetic }

    @Test fun theOnlyGuardedPairsAreTheIdentityAndSigningPairs() {
        val pairs = fields().filter { guardedPair.isAssignableFrom(it.type) }.map { it.name }.toSet()
        assertEquals(setOf("identity", "signing"), pairs, "the fields of the guarded pair's type")
    }

    @Test fun noFieldHoldsAWholeKeyPair() {
        val whole = fields().filter { KeyPairBytes::class.java.isAssignableFrom(it.type) }.map { it.name }
        assertEquals(emptyList(), whole, "a field holding a whole key pair, private half included")
    }

    @Test fun theKemKeyIsHeldAsItsPublicBytesAlone() {
        val ek = ByteArray(1184) { 0x5A }
        val dk = ByteArray(2400) { 0x3C }
        val account = LinkAccount(
            "https://vault.example.org", "kem@example.org", "11111111-1111-4111-8111-111111111111",
            "dddddddd-dddd-4ddd-8ddd-dddddddddddd", "Kem", ByteArray(32) { 1 },
            KeyPairBytes(ByteArray(32) { 2 }, ByteArray(32) { 3 }), KeyPairBytes(ByteArray(32) { 4 }, ByteArray(64) { 5 }),
            KeyPairBytes(ek, dk), MemoryAccountState(),
        )
        var ekFields = 0
        for (field in fields()) {
            field.isAccessible = true
            val value = field.get(account) ?: continue
            if (guardedPair.isInstance(value)) {
                val pub = guardedPair.getMethod("getPublicKey").invoke(value) as ByteArray
                assertFalse(pub.contentEquals(ek), "${field.name}: a guarded pair over the ML-KEM key")
            }
            if (value is ByteArray) {
                assertFalse(value.contentEquals(dk), "${field.name}: the ML-KEM private key")
                if (value.contentEquals(ek)) ekFields++
            }
        }
        assertTrue(ekFields == 1, "one field holds the ML-KEM public key as bytes ($ekFields)")
    }
}
