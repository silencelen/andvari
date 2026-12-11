package io.silencelen.andvari.core.client.onboard

import io.silencelen.andvari.core.crypto.AccountKem
import io.silencelen.andvari.core.crypto.Ad
import io.silencelen.andvari.core.crypto.Bytes
import io.silencelen.andvari.core.crypto.CryptoProvider
import io.silencelen.andvari.core.crypto.Envelope
import io.silencelen.andvari.core.crypto.F3Verdict
import io.silencelen.andvari.core.crypto.IdentityF3
import io.silencelen.andvari.core.crypto.KdfParams
import io.silencelen.andvari.core.crypto.KemEncapsulation
import io.silencelen.andvari.core.crypto.KeyPairBytes
import io.silencelen.andvari.core.crypto.MlKemEngine
import io.silencelen.andvari.core.crypto.MlKemEngineAccess
import io.silencelen.andvari.core.model.wire.AccountKeys
import io.silencelen.andvari.core.model.wire.PersonalWrap
import io.silencelen.andvari.core.readVector
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull

/*
 * Support for the account key tests. No placeholder: every name here exists (the seam holds the rest). The account ID
 * tests of the version-3 genesis use [F3Vectors], [KeysRig] and [KemSpy] too.
 */

/** One row of spec/test-vectors/f3.json's `cases`: an identity seed and everything spec 01 §5.6 derives from it. */
internal class F3Row(
    val name: String,
    val identitySeed: ByteArray,
    val identityPub: ByteArray,
    val kemSeed: ByteArray,
    val ek: ByteArray,
    val ekSha256: ByteArray,
    val place: ByteArray,
    val f3: ByteArray,
    val shortForm: String,
)

internal object F3Vectors {
    private fun JsonObject.text(key: String): String = this[key]!!.jsonPrimitive.content
    private fun JsonObject.hex(key: String): ByteArray = assertNotNull(Bytes.fromHexLower(text(key)), "hex $key")

    /** Every seed row, parsed afresh (a test may wipe what it was handed). */
    fun rows(): List<F3Row> {
        val cases = Json.parseToJsonElement(readVector("f3.json")).jsonObject["cases"]!!.jsonArray.map { it.jsonObject }
        assertEquals(2, cases.size, "f3.json has its two seed rows")
        return cases.map {
            F3Row(
                it.text("name"), it.hex("identitySeed"), it.hex("identityPub"), it.hex("kemSeed"), it.hex("ek"), it.hex("ekSha256"),
                it.hex("pqSigPlace"), it.hex("f3"), it.text("shortForm"),
            )
        }
    }
}

/** Keys an account of a given identity seed is served with, made by the test playing an honest registration. */
internal class BuiltKeys(val keys: AccountKeys, private val uvk: ByteArray) {
    /** A fresh copy of the account's UVK (the open takes the array it is given). */
    fun uvk(): ByteArray = uvk.copyOf()
}

internal object KeysRig {
    const val USER = "11111111-1111-4111-8111-111111111111"
    const val INSTANCE = "eeeeeeee-eeee-4eee-8eee-eeeeeeeeeeee"
    const val OTHER_INSTANCE = "dddddddd-dddd-4ddd-8ddd-dddddddddddd"
    const val VAULT = "33333333-3333-4333-8333-333333333333"
    const val CREATED = 1_794_744_000_000L
    const val STRONG = "correct horse Battery 9 staple"
    const val EMAIL = "alice@example.com"

    /**
     * The served keys of an account whose identity seed is [seed], built with [base] (never a spy: the test's own work is
     * not the product's). With [password], the UVK is wrapped under that password's keys at the default cost; otherwise
     * under a random key (an open with the UVK in hand does not read the wrap).
     */
    fun keysFor(base: CryptoProvider, seed: ByteArray, password: String? = null): BuiltKeys {
        val uvk = base.randomBytes(32)
        val identity = base.boxKeypairFromSeed(seed)
        val signing = base.signKeypairFromSeed(seed)
        val kem = AccountKem.fromIdentitySeed(base, seed)
        val vk = base.randomBytes(32)
        try {
            val identityB64 = Bytes.toB64(identity.publicKey)
            val frame = KeysAccountIdTestSeam.genesisFrame(base, signing, USER, identityB64, INSTANCE, VAULT, CREATED, base.sha256(kem.publicKey))
            val wrap = PersonalWrap(VAULT, Envelope.sealB64(base, uvk, vk, Ad.vkPersonal(VAULT, USER)))
            val salt = base.randomBytes(KdfParams.SALT_BYTES)
            val saltB64 = Bytes.toB64(salt)
            val wrappedUvk: String
            val params: KdfParams
            if (password != null) {
                val pk = assertNotNull(PasswordKeys.derive(base, password.toCharArray(), salt, KdfParams.DEFAULT, served = false))
                try {
                    wrappedUvk = Envelope.sealB64(base, pk.wrapKey, uvk, Ad.uvk(USER))
                    params = pk.params
                } finally {
                    pk.wipe()
                }
            } else {
                val other = base.randomBytes(32)
                wrappedUvk = Envelope.sealB64(base, other, uvk, Ad.uvk(USER))
                other.fill(0)
                params = KdfParams.DEFAULT
            }
            val keys = AccountKeys(
                saltB64, params, wrappedUvk, Envelope.sealB64(base, uvk, seed, Ad.idkey(USER)), identityB64, true, wrap, Bytes.toB64(frame),
            )
            return BuiltKeys(keys, uvk.copyOf())
        } finally {
            uvk.fill(0)
            vk.fill(0)
            identity.privateKey.fill(0)
            signing.privateKey.fill(0)
            kem.privateKey.fill(0)
        }
    }

    /** The account [keys] open to, through the one open every unlock funnels into. */
    fun open(crypto: CryptoProvider, keys: BuiltKeys, instanceId: String = INSTANCE): OpenedAccount =
        assertIs<AccountOpenResult.Opened>(AccountOpen.open(crypto, USER, keys.uvk(), keys.keys, instanceId)).account

    /** The ML-KEM key pair of [seed], as spec 01 §5.6 makes it (the caller wipes its dk). */
    fun kemOf(base: CryptoProvider, seed: ByteArray): KeyPairBytes = AccountKem.fromIdentitySeed(base, seed.copyOf())

    /** F3 of [identityPub] and [ek] with the empty place. */
    fun f3Of(base: CryptoProvider, identityPub: ByteArray, ek: ByteArray): ByteArray =
        assertIs<F3Verdict.Value>(IdentityF3.compute(base, identityPub, ek, IdentityF3.EMPTY_PLACE), "F3 of a key pair made from a seed").f3

    fun allZero(a: ByteArray): Boolean = a.all { it == 0.toByte() }
}

/**
 * A provider that watches what an account's keys go through on their way in and out of the product. It records, as the
 * arrays themselves (so a test can see them zeroed later) together with a copy of what they held when they passed:
 * - every seed handed to `boxKeypairFromSeed` and `signKeypairFromSeed`, with the X25519 public key it gave;
 * - every 32-byte input key of an HKDF with an empty salt (`hmacSha256` keyed with 32 zero bytes: HKDF's extract step,
 *   which every derivation from the identity seed starts with, `AccountKem` included);
 * - every 32-byte plaintext an AEAD opened (an envelope's: the identity seed, the UVK);
 * - every ML-KEM key pair the engine made, and the 64-byte seed it was made from.
 * [mark] is read at each engine call and each seed derivation (a test sets it to count what the server has seen).
 * [hashes], when set, collects a copy of every SHA-256 input (the account ID's refusal test reads it).
 */
internal class KemSpy(private val base: CryptoProvider) : CryptoProvider by base {
    class Held(val what: String, val array: ByteArray, val then: ByteArray)

    class Keygen(val ek: ByteArray, val dk: ByteArray, val seed: ByteArray, val mark: Int)

    class SeedUse(val seed: ByteArray, val identityPub: ByteArray, val mark: Int)

    var mark: () -> Int = { 0 }
    var hashes: MutableList<ByteArray>? = null

    val held = ArrayList<Held>()
    val keygens = ArrayList<Keygen>()
    val seedUses = ArrayList<SeedUse>()

    /** Every recorded array that held exactly [value] when it passed, by what it was. */
    fun arraysThatHeld(value: ByteArray): List<Held> = held.filter { it.then.contentEquals(value) }

    /** The identity seed (a copy) that gave [identityPub], as the product handed it to `boxKeypairFromSeed`. */
    fun seedOf(identityPub: ByteArray): ByteArray =
        assertNotNull(seedUses.firstOrNull { it.identityPub.contentEquals(identityPub) }, "the product derived this identity key from a seed").seed.copyOf()

    /** The dk arrays the engine made that are not all zero now, other than [except] (compared by identity). */
    fun liveDks(vararg except: ByteArray): List<Keygen> =
        keygens.filter { k -> except.none { it === k.dk } && !KeysRig.allZero(k.dk) }

    override fun boxKeypairFromSeed(seed: ByteArray): KeyPairBytes {
        val pair = base.boxKeypairFromSeed(seed)
        if (seed.size == 32) {
            held += Held("boxKeypairFromSeed seed", seed, seed.copyOf())
            seedUses += SeedUse(seed.copyOf(), pair.publicKey.copyOf(), mark())
        }
        return pair
    }

    override fun signKeypairFromSeed(seed: ByteArray): KeyPairBytes {
        if (seed.size == 32) held += Held("signKeypairFromSeed seed", seed, seed.copyOf())
        return base.signKeypairFromSeed(seed)
    }

    override fun hmacSha256(key: ByteArray, data: ByteArray): ByteArray {
        if (key.size == 32 && KeysRig.allZero(key) && data.size == 32) held += Held("HKDF input key", data, data.copyOf())
        return base.hmacSha256(key, data)
    }

    override fun aeadDecrypt(key: ByteArray, nonce: ByteArray, ciphertext: ByteArray, ad: ByteArray): ByteArray {
        val out = base.aeadDecrypt(key, nonce, ciphertext, ad)
        if (out.size == 32) held += Held("opened envelope", out, out.copyOf())
        return out
    }

    override fun sha256(data: ByteArray): ByteArray {
        hashes?.add(data.copyOf())
        return base.sha256(data)
    }

    override fun mlKem768(): MlKemEngineAccess {
        val inner = base.mlKem768().engine
        val spy = this
        return MlKemEngineAccess(object : MlKemEngine {
            override fun keypairFromSeed(seed: ByteArray): KeyPairBytes {
                val pair = inner.keypairFromSeed(seed)
                spy.keygens += Keygen(pair.publicKey.copyOf(), pair.privateKey, seed, spy.mark())
                return pair
            }

            override fun encaps(ek: ByteArray, m: ByteArray): KemEncapsulation = inner.encaps(ek, m)

            override fun decaps(dk: ByteArray, ct: ByteArray): ByteArray = inner.decaps(dk, ct)
        })
    }
}
