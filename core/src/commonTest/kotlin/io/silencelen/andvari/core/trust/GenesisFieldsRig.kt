package io.silencelen.andvari.core.trust

import io.silencelen.andvari.core.crypto.AccountKem
import io.silencelen.andvari.core.crypto.CryptoProvider

/**
 * The one way a test builds [GenesisFields] by hand. A genesis that is signed and later checked at an unlock names the
 * hash of the ML-KEM key its identity seed derives ([ofSeed], or [ofEk] when the test holds the key); a stand-in
 * [VerifiedGenesis] that no check reads takes [STAND_IN_KEM_KEY] through [of].
 */
object GenesisFieldsRig {
    /** A well-formed `kemKey` for a genesis no check compares with a key. */
    val STAND_IN_KEM_KEY: String = "00".repeat(32)

    /** The ML-KEM key hash an unlock hands the check for a genesis that names [STAND_IN_KEM_KEY]. */
    val STAND_IN_EK_SHA256: ByteArray get() = ByteArray(32)

    fun of(
        userId: String,
        identityKey: String,
        instanceId: String,
        personalVaultId: String,
        createdAt: Long,
        kemKey: String = STAND_IN_KEM_KEY,
    ): GenesisFields = GenesisFields(userId, identityKey, kemKey, instanceId, personalVaultId, createdAt)

    /** The fields with the `kemKey` of [ek], made by the product's one maker. */
    fun ofEk(
        crypto: CryptoProvider,
        ek: ByteArray,
        userId: String,
        identityKey: String,
        instanceId: String,
        personalVaultId: String,
        createdAt: Long,
    ): GenesisFields = of(userId, identityKey, instanceId, personalVaultId, createdAt, AccountGenesis.kemKeyOf(crypto, ek))

    /** The fields with the `kemKey` of the ML-KEM key [seed] derives. [seed] is left as it was; the derived private key is wiped. */
    fun ofSeed(
        crypto: CryptoProvider,
        seed: ByteArray,
        userId: String,
        identityKey: String,
        instanceId: String,
        personalVaultId: String,
        createdAt: Long,
    ): GenesisFields = ofEk(crypto, ekOfSeed(crypto, seed), userId, identityKey, instanceId, personalVaultId, createdAt)

    /** The ML-KEM public key [seed] derives, as an unlock derives it. [seed] is left as it was. */
    fun ekOfSeed(crypto: CryptoProvider, seed: ByteArray): ByteArray {
        val copy = seed.copyOf()
        try {
            val kem = AccountKem.fromIdentitySeed(crypto, copy)
            kem.privateKey.fill(0)
            return kem.publicKey
        } finally {
            copy.fill(0)
        }
    }
}
