package io.silencelen.andvari.core.crypto.passkey

/**
 * A P-256 private key as PKCS#8 DER (RFC 5208 with the RFC 5915 ECPrivateKey inside), in the one 138-byte shape
 * that WebCrypto's `exportKey("pkcs8")` and OpenSSL write: version 0, algorithm id-ecPublicKey with the prime256v1
 * curve, and inside it version 1, the 32-byte scalar d and the public key `04 ‖ x ‖ y`, with no curve parameters
 * repeated. Only that shape is read, byte for byte; a key without its public half is refused, since a passkey
 * needs x and y at creation and the platforms are asked for them with d.
 */
object P256Pkcs8 {
    private val HEAD = byteArrayOf(
        0x30, 0x81.toByte(), 0x87.toByte(), 0x02, 0x01, 0x00,
        0x30, 0x13, 0x06, 0x07, 0x2a, 0x86.toByte(), 0x48, 0xce.toByte(), 0x3d, 0x02, 0x01,
        0x06, 0x08, 0x2a, 0x86.toByte(), 0x48, 0xce.toByte(), 0x3d, 0x03, 0x01, 0x07,
        0x04, 0x6d, 0x30, 0x6b, 0x02, 0x01, 0x01, 0x04, 0x20,
    )
    private val MIDDLE = byteArrayOf(0xa1.toByte(), 0x44, 0x03, 0x42, 0x00, 0x04)
    private const val D_AT = 36
    private const val X_AT = D_AT + 32 + 6
    const val SIZE = X_AT + 64

    /** The order n of the P-256 group, big-endian: a scalar d must lie in 1 until n. */
    private val ORDER = byteArrayOf(
        -1, -1, -1, -1, 0, 0, 0, 0, -1, -1, -1, -1, -1, -1, -1, -1,
        0xbc.toByte(), 0xe6.toByte(), 0xfa.toByte(), 0xad.toByte(), 0xa7.toByte(), 0x17, 0x9e.toByte(), 0x84.toByte(),
        0xf3.toByte(), 0xb9.toByte(), 0xca.toByte(), 0xc2.toByte(), 0xfc.toByte(), 0x63, 0x25, 0x51,
    )

    /** The scalar and the public point of a key; the holder wipes [d]. */
    class Parts internal constructor(val d: ByteArray, val x: ByteArray, val y: ByteArray)

    fun encode(d: ByteArray, x: ByteArray, y: ByteArray): ByteArray {
        require(d.size == 32 && x.size == 32 && y.size == 32) { "d, x and y are 32 bytes each" }
        val out = ByteArray(SIZE)
        HEAD.copyInto(out, 0)
        d.copyInto(out, D_AT)
        MIDDLE.copyInto(out, D_AT + 32)
        x.copyInto(out, X_AT)
        y.copyInto(out, X_AT + 32)
        return out
    }

    /** The parts of a key in exactly the shape [encode] writes, with d in range, or null. */
    fun decode(pkcs8: ByteArray): Parts? {
        if (pkcs8.size != SIZE) return null
        for (i in HEAD.indices) if (pkcs8[i] != HEAD[i]) return null
        for (i in MIDDLE.indices) if (pkcs8[D_AT + 32 + i] != MIDDLE[i]) return null
        val d = pkcs8.copyOfRange(D_AT, D_AT + 32)
        if (!scalarInRange(d)) {
            d.fill(0)
            return null
        }
        return Parts(d, pkcs8.copyOfRange(X_AT, X_AT + 32), pkcs8.copyOfRange(X_AT + 32, SIZE))
    }

    /** 0 < d < n, compared as big-endian unsigned numbers. */
    internal fun scalarInRange(d: ByteArray): Boolean {
        if (d.size != 32 || d.all { it.toInt() == 0 }) return false
        for (i in 0 until 32) {
            val a = d[i].toInt() and 0xFF
            val b = ORDER[i].toInt() and 0xFF
            if (a != b) return a < b
        }
        return false // d == n
    }
}
