package io.silencelen.andvari.core.crypto

import io.silencelen.andvari.core.readVector
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/*
 * Support for the hybrid seal's tests: the spec's constants as the tests hold them, and the loaders of
 * spec/test-vectors/hybrid-seal.json (shape in the README of these tests). It names no API of the seal: every
 * product call goes through HybridSealTestSeam.
 */

/** Spec 01 §6.8, as written there. The tests hold these; the product's own constants are compared to them. */
object HybridSpec {
    const val ID = 0x02
    const val OLD_ID = 0x01
    const val LABEL = "andvari/v2|seal|x25519mlkem768"
    const val EPH_BYTES = 32
    const val CT_BYTES = 1088
    const val TAG_BYTES = 16
    const val OVERHEAD = 1 + EPH_BYTES + CT_BYTES + TAG_BYTES // 1,137
    const val OKM_BYTES = 56
    const val KEY_BYTES = 32
    const val NONCE_BYTES = 24
    const val EK_BYTES = 1184
    const val DK_BYTES = 2400
    const val Q = 3329

    /** The closed table of spec 01 §6.8, "Purposes". */
    val PURPOSES = listOf("grant", "recovery-copy", "recovery-answer", "device-link-outer")

    /** Where each part starts in a blob. */
    const val AT_EPH = 1
    const val AT_CT = AT_EPH + EPH_BYTES // 33
    const val AT_AEAD = AT_CT + CT_BYTES // 1,121

    /** The X25519 base point u = 9. */
    val BASE_POINT: ByteArray get() = ByteArray(32).also { it[0] = 9 }

    fun ascii(s: String): ByteArray = s.encodeToByteArray().also { b -> require(b.all { it in 0x20..0x7e }) { "not printable ASCII: $s" } }

    /** `0x02 ‖ ASCII(purpose)`. */
    fun ad(purpose: String, id: Int = ID): ByteArray = byteArrayOf(id.toByte()) + ascii(purpose)

    /** `ASCII(label) ‖ 0x00 ‖ ct ‖ eph ‖ SHA-256(ek) ‖ pkX ‖ ASCII(purpose)`, built here from the parts, independently. */
    fun info(crypto: CryptoProvider, ct: ByteArray, eph: ByteArray, ek: ByteArray, pkX: ByteArray, purpose: String): ByteArray =
        ascii(LABEL) + byteArrayOf(0) + ct + eph + crypto.sha256(ek) + pkX + ascii(purpose)

    fun blob(eph: ByteArray, ct: ByteArray, aead: ByteArray, id: Int = ID): ByteArray = byteArrayOf(id.toByte()) + eph + ct + aead
}

fun hexOf(s: String): ByteArray = requireNotNull(Bytes.fromHexLower(s)) { "not lowercase hex: ${s.take(40)}" }

fun ByteArray.flipBit(index: Int, bit: Int = 0): ByteArray = copyOf().also { it[index] = (it[index].toInt() xor (1 shl bit)).toByte() }

fun ByteArray.withByte(index: Int, value: Int): ByteArray = copyOf().also { it[index] = value.toByte() }

/** [ek] with its 12-bit coefficient number [i] (0..767, FIPS 203 ByteEncode12 order) set to [value]. */
fun withCoefficient(ek: ByteArray, i: Int, value: Int): ByteArray {
    require(i in 0 until 768 && value in 0..4095)
    val out = ek.copyOf()
    val g = (i / 2) * 3
    if (i % 2 == 0) {
        out[g] = (value and 0xff).toByte()
        out[g + 1] = ((out[g + 1].toInt() and 0xf0) or ((value shr 8) and 0x0f)).toByte()
    } else {
        out[g + 1] = ((out[g + 1].toInt() and 0x0f) or ((value and 0x0f) shl 4)).toByte()
        out[g + 2] = ((value shr 4) and 0xff).toByte()
    }
    return out
}

/** One recipient of hybrid-seal.json. */
class HRecipient(o: JsonObject) {
    val name = o.text("name")
    val skX = o.hex("skX")
    val pkX = o.hex("pkX")
    val kemSeed = o.hex("kemSeed")
    val ek = o.hex("ek")
    val dk = o.hex("dk")
    val ekSha256 = o.hex("ekSha256")
}

/** One seal row of hybrid-seal.json. Every field is required. */
class HSealRow(o: JsonObject) {
    val name = o.text("name")
    val purpose = o.text("purpose")
    val size = o.text("size") // "typical" | "empty" | "largest"
    val recipient = o.text("recipient")
    val ephPriv = o.hex("ephPriv")
    val eph = o.hex("eph")
    val m = o.hex("m")
    val plaintext = o.hex("plaintext")
    val ssK = o.hex("ssK")
    val ct = o.hex("ct")
    val ssX = o.hex("ssX")
    val ikm = o.hex("ikm")
    val info = o.hex("info")
    val infoLength = o["infoLength"]!!.jsonPrimitive.int
    val okm = o.hex("okm")
    val key = o.hex("key")
    val nonce = o.hex("nonce")
    val ad = o.hex("ad")
    val aead = o.hex("aead")
    val blob = o.hex("blob")
    val blobLength = o["blobLength"]!!.jsonPrimitive.int
}

/** One open row of hybrid-seal.json. */
class HOpenRow(o: JsonObject) {
    val name = o.text("name")
    val case = o.text("case")
    val from = o.text("from")
    val purpose = o.text("purpose")
    val keys = o["keys"]!!.jsonObject.let { k -> listOf("skX", "pkX", "dk", "ek").associateWith { k.text(it) } }
    val blob = o.hex("blob")
    val expect = o.text("expect") // "opens" | "old_seal" | "needs_newer_andvari" | "unopenable"
    val plaintext: ByteArray? = if (o.containsKey("plaintext")) o.hex("plaintext") else null
}

private fun JsonObject.text(key: String): String = requireNotNull(this[key]) { "missing field $key" }.jsonPrimitive.content
private fun JsonObject.hex(key: String): ByteArray = hexOf(text(key))

/** spec/test-vectors/hybrid-seal.json, loaded once per test class. */
class HybridSealFile {
    val json: JsonObject = Json.parseToJsonElement(readVector("hybrid-seal.json")).jsonObject
    val recipients: Map<String, HRecipient> = json["recipients"]!!.jsonArray.map { HRecipient(it.jsonObject) }.associateBy { it.name }
    val seals: List<HSealRow> = json["seal"]!!.jsonArray.map { HSealRow(it.jsonObject) }
    val opens: List<HOpenRow> = json["open"]!!.jsonArray.map { HOpenRow(it.jsonObject) }

    fun recipient(name: String): HRecipient = requireNotNull(recipients[name]) { "no recipient $name" }
    fun seal(name: String): HSealRow = seals.single { it.name == name }
    fun row(purpose: String, size: String): HSealRow = seals.single { it.purpose == purpose && it.size == size }
    fun recipientOf(row: HSealRow): HRecipient = recipient(row.recipient)

    /** A recipient other than [row]'s. */
    fun other(row: HSealRow): HRecipient = recipients.values.first { it.name != row.recipient }
}

/** The 7 X25519 points of small order, from ml-kem-768.json (refusals.x25519): every one gives an all-zero result. */
fun smallOrderPoints(): List<ByteArray> {
    val v = Json.parseToJsonElement(readVector("ml-kem-768.json")).jsonObject
    return v["refusals"]!!.jsonObject["x25519"]!!.jsonArray.map { hexOf(it.jsonObject["pk"]!!.jsonPrimitive.content) }
}
