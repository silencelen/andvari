package io.silencelen.andvari.core.client.onboard

import io.silencelen.andvari.core.crypto.AccountKem
import io.silencelen.andvari.core.crypto.KeyPairBytes
import io.silencelen.andvari.core.crypto.createCryptoProvider
import io.silencelen.andvari.core.trust.VerifiedGenesis

/**
 * An account made directly from its X25519 and Ed25519 keys, for a test that holds no identity seed: its ML-KEM pair is
 * derived, as an open derives it, from a stand-in seed (the SHA-256 of the identity public key), so the account holds a
 * consistent pair of its own. The arrays are taken, as by the account's constructor.
 */
internal fun OpenedAccount(
    userId: String,
    uvk: ByteArray,
    identity: KeyPairBytes,
    signing: KeyPairBytes,
    genesis: VerifiedGenesis,
    personalVaultId: String?,
    personalVk: ByteArray?,
): OpenedAccount {
    val crypto = createCryptoProvider()
    val standIn = crypto.sha256(identity.publicKey)
    val kem = try {
        AccountKem.fromIdentitySeed(crypto, standIn)
    } finally {
        standIn.fill(0)
    }
    return OpenedAccount(userId, uvk, identity, signing, kem, genesis, personalVaultId, personalVk)
}
