package io.silencelen.andvari.core.crypto.passkey

/**
 * ECDSA P-256 signatures in their two forms: ASN.1 DER `SEQUENCE { INTEGER r, INTEGER s }`, which WebAuthn's ES256
 * uses (and JCA and the Security framework produce), and raw r ‖ s of 32 bytes each, which WebCrypto produces.
 * Only strict DER is read: definite short-form lengths, each integer positive, non-zero, in its shortest form, at
 * most 32 bytes of value, and nothing after the sequence.
 */
object EcdsaSignature {
    private const val SIZE = 32

    /** r ‖ s (64 bytes) of a strict DER signature, or null. */
    fun derToRaw(der: ByteArray): ByteArray? {
        if (der.size < 8 || der[0] != 0x30.toByte()) return null
        val len = der[1].toInt() and 0xFF
        if (len >= 0x80 || len != der.size - 2) return null
        val out = ByteArray(2 * SIZE)
        var pos = 2
        for (part in 0 until 2) {
            if (pos + 2 > der.size || der[pos] != 0x02.toByte()) return null
            val n = der[pos + 1].toInt() and 0xFF
            pos += 2
            if (n == 0 || n >= 0x80 || pos + n > der.size) return null
            val first = der[pos].toInt() and 0xFF
            if (first and 0x80 != 0) return null // negative
            if (first == 0 && (n == 1 || der[pos + 1].toInt() and 0x80 == 0)) return null // zero, or a needless 0x00
            val start = if (first == 0) pos + 1 else pos
            val valueLen = pos + n - start
            if (valueLen > SIZE) return null
            der.copyInto(out, part * SIZE + SIZE - valueLen, start, pos + n)
            pos += n
        }
        return if (pos == der.size) out else null
    }

    /** The strict DER form of r ‖ s (64 bytes, neither half zero), or null. */
    fun rawToDer(raw: ByteArray): ByteArray? {
        if (raw.size != 2 * SIZE) return null
        val r = integer(raw, 0) ?: return null
        val s = integer(raw, SIZE) ?: return null
        val body = r + s
        return byteArrayOf(0x30, body.size.toByte()) + body
    }

    /** One DER INTEGER of the 32-byte unsigned value at [from], or null when it is zero. */
    private fun integer(raw: ByteArray, from: Int): ByteArray? {
        var start = from
        while (start < from + SIZE && raw[start].toInt() == 0) start++
        if (start == from + SIZE) return null
        val value = raw.copyOfRange(start, from + SIZE)
        val pad = value[0].toInt() and 0x80 != 0
        val n = value.size + if (pad) 1 else 0
        return byteArrayOf(0x02, n.toByte()) + (if (pad) byteArrayOf(0) else ByteArray(0)) + value
    }
}
