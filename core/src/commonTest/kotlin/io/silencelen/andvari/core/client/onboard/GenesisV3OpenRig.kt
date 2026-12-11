package io.silencelen.andvari.core.client.onboard

import io.silencelen.andvari.core.crypto.Ad
import io.silencelen.andvari.core.crypto.Bytes
import io.silencelen.andvari.core.crypto.CryptoProvider
import io.silencelen.andvari.core.crypto.Envelope
import io.silencelen.andvari.core.crypto.KdfParams
import io.silencelen.andvari.core.crypto.KemEncapsulation
import io.silencelen.andvari.core.crypto.KeyPairBytes
import io.silencelen.andvari.core.crypto.MlKemEngine
import io.silencelen.andvari.core.crypto.MlKemEngineAccess
import io.silencelen.andvari.core.model.wire.AccountKeys
import io.silencelen.andvari.core.model.wire.PersonalWrap
import io.silencelen.andvari.core.trust.G3
import kotlin.test.assertNotNull

/*
 * Support for the version-3 genesis tests at unlock and at registration. No placeholder: every name here exists (the seam,
 * GenesisV3TestSeam, holds the rest).
 */

/** Served account keys built by the test, with the genesis frame it chose, and the UVK that opens them. */
internal class G3Served(val keys: AccountKeys, private val uvk: ByteArray) {
    /** A fresh copy of the UVK (the open takes the array it is given and wipes it on a refusal). */
    fun uvk(): ByteArray = uvk.copyOf()
}

internal object G3OpenRig {
    const val PASSWORD = "correct horse Battery 9 staple"
    const val EMAIL = "alice@example.com"

    /**
     * The keys an account of identity seed [seed] is served with, as an honest registration would leave them, except that
     * the genesis is [genesisFrame] as given. Built with [base], never with a spy. With [password], the UVK is wrapped under
     * that password's keys at the default cost.
     */
    fun served(base: CryptoProvider, seed: ByteArray, genesisFrame: ByteArray, password: String? = null): G3Served {
        val uvk = base.randomBytes(32)
        val vk = base.randomBytes(32)
        val identity = base.boxKeypairFromSeed(seed.copyOf())
        try {
            val wrap = PersonalWrap(G3.VAULT, Envelope.sealB64(base, uvk, vk, Ad.vkPersonal(G3.VAULT, G3.USER)))
            val salt = base.randomBytes(KdfParams.SALT_BYTES)
            val wrappedUvk: String
            val params: KdfParams
            if (password != null) {
                val pk = assertNotNull(PasswordKeys.derive(base, password.toCharArray(), salt, KdfParams.DEFAULT, served = false))
                try {
                    wrappedUvk = Envelope.sealB64(base, pk.wrapKey, uvk, Ad.uvk(G3.USER))
                    params = pk.params
                } finally {
                    pk.wipe()
                }
            } else {
                val other = base.randomBytes(32)
                wrappedUvk = Envelope.sealB64(base, other, uvk, Ad.uvk(G3.USER))
                other.fill(0)
                params = KdfParams.DEFAULT
            }
            val keys = AccountKeys(
                Bytes.toB64(salt), params, wrappedUvk, Envelope.sealB64(base, uvk, seed, Ad.idkey(G3.USER)), Bytes.toB64(identity.publicKey),
                true, wrap, Bytes.toB64(genesisFrame),
            )
            return G3Served(keys, uvk.copyOf())
        } finally {
            uvk.fill(0)
            vk.fill(0)
            identity.privateKey.fill(0)
        }
    }
}

/**
 * A provider that keeps every array an account's secrets pass through on the way in, so a test can see each zeroed:
 * - every seed handed to `boxKeypairFromSeed` and `signKeypairFromSeed`, and the private key each made;
 * - every 32-byte plaintext an AEAD opened (an envelope's: the identity seed);
 * - every ML-KEM key pair the engine made (its dk) and the 64-byte seed it was made from.
 * [seedUses] keeps a copy of each X25519 seed with the public key it gave, so a test can find a registration's seed.
 */
internal class G3OpenSpy(private val base: CryptoProvider) : CryptoProvider by base {
    class Seen(val what: String, val array: ByteArray)

    class SeedUse(val seed: ByteArray, val identityPub: ByteArray)

    val seen = ArrayList<Seen>()
    val seedUses = ArrayList<SeedUse>()
    val kemKeygens = ArrayList<KeyPairBytes>()

    /** What still holds something: the names of the arrays that are not all zero. */
    fun notWiped(): List<String> = seen.filter { !G3.allZero(it.array) }.map { it.what }

    fun seedOf(identityPub: ByteArray): ByteArray =
        assertNotNull(seedUses.firstOrNull { it.identityPub.contentEquals(identityPub) }, "the product derived this identity key from a seed").seed.copyOf()

    override fun boxKeypairFromSeed(seed: ByteArray): KeyPairBytes {
        val pair = base.boxKeypairFromSeed(seed)
        if (seed.size == 32) {
            seedUses += SeedUse(seed.copyOf(), pair.publicKey.copyOf())
            seen += Seen("X25519 seed", seed)
            seen += Seen("X25519 private key", pair.privateKey)
        }
        return pair
    }

    override fun signKeypairFromSeed(seed: ByteArray): KeyPairBytes {
        val pair = base.signKeypairFromSeed(seed)
        if (seed.size == 32) {
            seen += Seen("Ed25519 seed", seed)
            seen += Seen("Ed25519 private key", pair.privateKey)
        }
        return pair
    }

    override fun aeadDecrypt(key: ByteArray, nonce: ByteArray, ciphertext: ByteArray, ad: ByteArray): ByteArray {
        val out = base.aeadDecrypt(key, nonce, ciphertext, ad)
        if (out.size == 32) seen += Seen("opened envelope", out)
        return out
    }

    override fun mlKem768(): MlKemEngineAccess {
        val inner = base.mlKem768().engine
        val spy = this
        return MlKemEngineAccess(object : MlKemEngine {
            override fun keypairFromSeed(seed: ByteArray): KeyPairBytes {
                val pair = inner.keypairFromSeed(seed)
                spy.kemKeygens += pair
                spy.seen += Seen("ML-KEM seed", seed)
                spy.seen += Seen("ML-KEM dk", pair.privateKey)
                return pair
            }

            override fun encaps(ek: ByteArray, m: ByteArray): KemEncapsulation = inner.encaps(ek, m)

            override fun decaps(dk: ByteArray, ct: ByteArray): ByteArray = inner.decaps(dk, ct)
        })
    }
}
