package io.silencelen.andvari.core.crypto

import io.silencelen.andvari.core.trust.AccountGenesis
import io.silencelen.andvari.core.trust.GenesisFieldsRig

/**
 * A test account's identity file as the server serves it beside a recovery copy (spec 04 §4 "Reading an escrow"): the
 * account's stored version-3 genesis, signed by its own key, and the account ID (F3, spec 01 §5.6) an anchor is a prefix
 * of (spec 04 §4 step 2). The account ID is made from the seed's own keys, not read back from the genesis.
 */
object EscrowAnchorRig {
    private const val INSTANCE_ID = "5d1f0c2e-7a3b-4c4d-9e5f-6a7b8c9d0e1f"
    private const val PERSONAL_VAULT_ID = "0f1e2d3c-4b5a-4968-8776-655443322110"
    private const val CREATED_AT = 1_791_590_400_000L

    /** The honest version-3 genesis of the account of [identitySeed] and [userId], base64url as the server keeps it. */
    fun genesisB64(crypto: CryptoProvider, identitySeed: ByteArray, userId: String): String {
        val identityPub = crypto.boxKeypairFromSeed(identitySeed.copyOf()).publicKey
        val signer = crypto.signKeypairFromSeed(identitySeed.copyOf())
        try {
            val fields = GenesisFieldsRig.ofSeed(crypto, identitySeed, userId, Bytes.toB64(identityPub), INSTANCE_ID, PERSONAL_VAULT_ID, CREATED_AT)
            return Bytes.toB64(AccountGenesis.sign(crypto, signer, fields))
        } finally {
            signer.privateKey.fill(0)
        }
    }

    /** The account ID of [identitySeed] in lowercase hex: F3 of its identity key and its ML-KEM key, with the empty place. */
    fun accountF3(crypto: CryptoProvider, identitySeed: ByteArray): String {
        val identityPub = crypto.boxKeypairFromSeed(identitySeed.copyOf()).publicKey
        return Bytes.toHexLower(IdentityF3.ofEmptyPlace(crypto, identityPub, GenesisFieldsRig.ekOfSeed(crypto, identitySeed)))
    }

    /** The identity seed an identity file holds, opened under the account's [uvk] (Ad.idkey of [userId]). */
    fun seedOf(crypto: CryptoProvider, uvk: ByteArray, userId: String, encryptedIdentitySeedB64: String): ByteArray =
        Envelope.openB64(crypto, uvk, encryptedIdentitySeedB64, Ad.idkey(userId))

    /** The identity file of [identitySeed] with the account's honest genesis beside it. */
    fun check(crypto: CryptoProvider, identitySeed: ByteArray, userId: String, encryptedIdentitySeedB64: String): IdentityCheck =
        IdentityCheck(encryptedIdentitySeedB64, Bytes.toB64(crypto.boxKeypairFromSeed(identitySeed.copyOf()).publicKey), genesisB64(crypto, identitySeed, userId))
}
