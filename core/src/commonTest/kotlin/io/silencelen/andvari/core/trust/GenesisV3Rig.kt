package io.silencelen.andvari.core.trust

import io.silencelen.andvari.core.crypto.AccountKem
import io.silencelen.andvari.core.crypto.Bytes
import io.silencelen.andvari.core.crypto.CryptoProvider
import io.silencelen.andvari.core.crypto.KeyPairBytes
import io.silencelen.andvari.core.readVector
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlin.test.assertEquals
import kotlin.test.assertNotNull

/*
 * Support for the version-3 genesis tests. No placeholder: every name here exists (the seam holds the rest). The test's
 * own work is done here with the plain provider and raw bytes, never through the product's genesis code, so a frame a test
 * hands in is exactly the bytes it wrote.
 */

/** An account's public keys and signing pair, made from its identity seed as spec 01 §5 and §5.6 make them. */
internal class G3Keys(
    val seed: ByteArray,
    val identityPub: ByteArray,
    val signing: KeyPairBytes,
    val ek: ByteArray,
    val ekSha256: ByteArray,
) {
    val identityB64: String get() = Bytes.toB64(identityPub)
    val signPub: ByteArray get() = signing.publicKey.copyOf()

    /** `hexLower(SHA-256(ek))`: what the account's version-3 genesis names as `kemKey`. */
    val kemKey: String get() = Bytes.toHexLower(ekSha256)
}

/** One seed row of spec/test-vectors/f3.json (made by Bouncy Castle and Python, not by this engine). */
internal class G3F3Row(
    val name: String,
    val identitySeed: ByteArray,
    val identityPub: ByteArray,
    val ekSha256: ByteArray,
    val f3: ByteArray,
    val shortForm: String,
)

/**
 * A statement's fields in their order, each with its value as the JSON text it has in the statement (a string with its
 * quotes, a number bare). The test writes statements byte for byte this way, malformed ones included.
 */
internal class G3Fields(val list: List<Pair<String, String>>) {
    fun render(): String = list.joinToString(",", "{", "}") { "\"${it.first}\":${it.second}" }

    /** [name]'s value replaced by the raw JSON text [raw]. */
    fun with(name: String, raw: String): G3Fields {
        require(list.any { it.first == name })
        return G3Fields(list.map { if (it.first == name) name to raw else it })
    }

    fun without(name: String): G3Fields {
        require(list.any { it.first == name })
        return G3Fields(list.filter { it.first != name })
    }

    /** [name] taken out and put back right after [after]. */
    fun moved(name: String, after: String): G3Fields {
        val f = list.first { it.first == name }
        val rest = list.filter { it.first != name }
        val at = rest.indexOfFirst { it.first == after }
        require(at >= 0)
        return G3Fields(rest.subList(0, at + 1) + f + rest.subList(at + 1, rest.size))
    }

    /** [name] written twice in a row, with the same value. */
    fun doubled(name: String): G3Fields {
        val at = list.indexOfFirst { it.first == name }
        require(at >= 0)
        return G3Fields(list.subList(0, at + 1) + list[at] + list.subList(at + 1, list.size))
    }

    /** One more field [name] with raw value [raw], right after [after] (at the end when null). */
    fun plus(name: String, raw: String, after: String? = null): G3Fields {
        if (after == null) return G3Fields(list + (name to raw))
        val at = list.indexOfFirst { it.first == after }
        require(at >= 0)
        return G3Fields(list.subList(0, at + 1) + (name to raw) + list.subList(at + 1, list.size))
    }
}

internal object G3 {
    const val USER = "11111111-1111-4111-8111-111111111111"
    const val OTHER_USER = "22222222-2222-4222-8222-222222222222"
    const val INSTANCE = "eeeeeeee-eeee-4eee-8eee-eeeeeeeeeeee"
    const val OTHER_INSTANCE = "dddddddd-dddd-4ddd-8ddd-dddddddddddd"
    const val VAULT = "33333333-3333-4333-8333-333333333333"
    const val CREATED = 1_794_744_000_000L

    /** Spec 01 §5.1, the `pqsig` grammar: a filled place is refused with this verdict, never read as empty. */
    const val NEEDS_NEWER = "needs_newer_andvari"

    fun q(text: String): String = "\"$text\""

    /** The version-3 template of spec 01 §5.1, in its order. [v] is the `v` value as written. */
    fun v3(
        userId: String, identityKey: String, kemKey: String, pqSig: String = "none", instanceId: String = INSTANCE,
        personalVaultId: String = VAULT, createdAt: Long = CREATED, v: String = "3",
    ): G3Fields = G3Fields(
        listOf(
            "v" to v, "purpose" to q("account-genesis"), "userId" to q(userId), "identityKey" to q(identityKey), "kemKey" to q(kemKey),
            "pqSig" to q(pqSig), "instanceId" to q(instanceId), "personalVaultId" to q(personalVaultId), "createdAt" to createdAt.toString(),
        ),
    )

    /** The version-2 template of spec 01 §5.1 (what every genesis was before version 3), in its order. */
    fun v2(
        userId: String, identityKey: String, instanceId: String = INSTANCE, personalVaultId: String = VAULT, createdAt: Long = CREATED,
        v: String = "2",
    ): G3Fields = G3Fields(
        listOf(
            "v" to v, "purpose" to q("account-genesis"), "userId" to q(userId), "identityKey" to q(identityKey),
            "instanceId" to q(instanceId), "personalVaultId" to q(personalVaultId), "createdAt" to createdAt.toString(),
        ),
    )

    /** An account's keys from [seed] (the seed is copied; every private key the rig makes but the signing one is wiped). */
    fun keys(base: CryptoProvider, seed: ByteArray): G3Keys {
        val s = seed.copyOf()
        val box = base.boxKeypairFromSeed(s.copyOf())
        box.privateKey.fill(0)
        val signing = base.signKeypairFromSeed(s.copyOf())
        val kem = AccountKem.fromIdentitySeed(base, s.copyOf())
        kem.privateKey.fill(0)
        return G3Keys(s, box.publicKey, signing, kem.publicKey, base.sha256(kem.publicKey))
    }

    /**
     * A signed-statement frame (spec 01 §5.1) of [statement] under [purpose], signed by [signing], made from raw bytes:
     * `avs 0x02`, the purpose, the signer, the Ed25519 signature over `M`, the statement as written.
     */
    fun frame(base: CryptoProvider, signing: KeyPairBytes, statement: String, purpose: Int = 0x05): ByteArray {
        val st = statement.encodeToByteArray()
        val sig = base.signDetached(signing.privateKey, SignedFrame.signedMessage(purpose, signing.publicKey, st))
        return byteArrayOf(0x61, 0x76, 0x73, 0x02, purpose.toByte()) + signing.publicKey + sig + st
    }

    /** [frame] with one bit of its signature flipped. */
    fun flipSignature(frame: ByteArray): ByteArray = frame.copyOf().also {
        val at = SignedFrame.HEADER_BYTES + SignedFrame.SIGNER_BYTES
        it[at] = (it[at].toInt() xor 1).toByte()
    }

    /** The statement text of [frame], or null when it does not split. */
    fun statementOf(frame: ByteArray): String? = (SignedFrame.split(frame) as? Checked.Ok)?.value?.statement?.decodeToString()

    /** A verifier's answer as one word: `ok`, or the verdict's code. */
    fun verdict(r: Checked<VerifiedGenesis, GenesisVerdict>): String = when (r) {
        is Checked.Ok -> "ok"
        is Checked.Refused -> r.verdict.code
    }

    private fun JsonObject.text(key: String): String = this[key]!!.jsonPrimitive.content
    private fun JsonObject.hex(key: String): ByteArray = assertNotNull(Bytes.fromHexLower(text(key)), "hex $key")

    /** f3.json's two seed rows, parsed afresh. */
    fun f3Rows(): List<G3F3Row> {
        val cases = Json.parseToJsonElement(readVector("f3.json")).jsonObject["cases"]!!.jsonArray.map { it.jsonObject }
        assertEquals(2, cases.size, "f3.json has its two seed rows")
        return cases.map { G3F3Row(it.text("name"), it.hex("identitySeed"), it.hex("identityPub"), it.hex("ekSha256"), it.hex("f3"), it.text("shortForm")) }
    }

    /** The ek refusal rows of ml-kem-768.json (a coefficient at q, the last at 4,095, 1,183 and 1,185 bytes), by name. */
    fun refusedEks(): List<Pair<String, ByteArray>> {
        val kem = Json.parseToJsonElement(readVector("ml-kem-768.json")).jsonObject
        val rows = kem["refusals"]!!.jsonObject["mlkem"]!!.jsonArray.map { it.jsonObject }.filter { it.containsKey("ek") }
        assertEquals(
            listOf("ek coefficient 0 equals q (3329)", "ek last coefficient equals 4095", "ek of 1183 bytes", "ek of 1185 bytes"),
            rows.map { it.text("name") },
        )
        return rows.map { it.text("name") to it.hex("ek") }
    }

    fun allZero(a: ByteArray): Boolean = a.all { it == 0.toByte() }
}
