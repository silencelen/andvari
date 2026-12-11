package io.silencelen.andvari.core.client.onboard

import io.silencelen.andvari.core.client.onboard.KeysAccountIdTestSeam as Seam
import io.silencelen.andvari.core.crypto.KeyPairBytes
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * The account's dk never leaves its account through a public member (spec 01 §5.6: held for the session like
 * `identityPriv`). Read from the compiled class, so a rename cannot slip past it: no public member of [OpenedAccount] hands
 * out a guarded key, a guarded pair or a key pair, and the public members that hand out bytes are exactly the ones the
 * account has always had (each a public key, a seal, an opened record or a signature) plus, where the change adds one, a
 * copy of the public ek named in the seam.
 *
 * Kotlin `internal` members compile to public JVM methods with a `$` in their name; they are core's own and are left to
 * the source guards. Change a list or assertion only with a written security review.
 */
class OpenedAccountSurfaceTest {
    /** The public members returning bytes before the change: none of them hands out a private key. */
    private val publicByteMembersBefore = setOf(
        "identityPub", "openQueuedSave", "sealLocalRecord", "openLocalRecord", "sealUnderVaultKey", "openUnderVaultKey", "signInstanceCard",
    )

    private fun publicMembers() = OpenedAccount::class.java.methods
        .filter { m -> m.declaringClass == OpenedAccount::class.java && !m.isSynthetic && !m.isBridge && '$' !in m.name }

    @Test fun noPublicMemberHandsOutAKeyHolder() {
        val holders = setOf(GuardedKeyPair::class.java, GuardedKey::class.java, KeyPairBytes::class.java, KeyGuard::class.java)
        val bad = publicMembers().filter { it.returnType in holders }.map { "${it.name}: ${it.returnType.simpleName}" }
        assertEquals(emptyList(), bad, "a public member of OpenedAccount hands out a key holder")
    }

    @Test fun thePublicMembersThatReturnBytesAreAClosedList() {
        val bytes = publicMembers().filter { it.returnType == ByteArray::class.java }.map { it.name }.toSet()
        assertEquals(publicByteMembersBefore + Seam.PUBLIC_BYTEARRAY_MEMBERS_ADDED, bytes, "the public members of OpenedAccount that return bytes")
        for (name in Seam.PUBLIC_BYTEARRAY_MEMBERS_ADDED) {
            assertTrue(!name.contains("dk", ignoreCase = true) && !name.contains("private", ignoreCase = true) && !name.contains("secret", ignoreCase = true),
                "a public member named $name reads as the private key")
        }
    }
}
