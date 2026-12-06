package io.silencelen.andvari.core.crypto.passkey

/**
 * The small part of CBOR (RFC 8949) a passkey authenticator writes: integers, byte strings, text strings, arrays and
 * maps, all of definite length. Encoding is canonical in the CTAP2 sense: every length and integer in its shortest
 * form, and map keys sorted by their encoded bytes (shorter first, then byte by byte). Decoding takes exactly that and
 * nothing else: an indefinite length, a tag, a float or simple value, a non-shortest form, keys out of order or twice,
 * text that is not UTF-8, nesting deeper than [MAX_DEPTH], or a byte after the value is refused with null.
 */
internal sealed class CborValue {
    data class Int(val value: Long) : CborValue()

    class Bytes(val value: ByteArray) : CborValue() {
        override fun equals(other: Any?): Boolean = other is Bytes && value.contentEquals(other.value)

        override fun hashCode(): kotlin.Int = value.contentHashCode()
    }

    data class Text(val value: String) : CborValue()

    data class Array(val items: List<CborValue>) : CborValue()

    /** Entries in any order; [Cbor.encode] writes them in canonical order and refuses a key given twice. */
    data class Map(val entries: List<Pair<CborValue, CborValue>>) : CborValue()
}

internal object Cbor {
    const val MAX_DEPTH = 8

    fun encode(value: CborValue): ByteArray {
        val out = ArrayList<Byte>()
        write(value, out, 0)
        return out.toByteArray()
    }

    /** The one value [bytes] hold in canonical form, or null. */
    fun decode(bytes: ByteArray): CborValue? {
        val reader = Reader(bytes)
        val value = reader.value(0) ?: return null
        if (reader.pos != bytes.size) return null
        // Canonical form is checked once, whole: the value must encode back to exactly the bytes read.
        val again = runCatching { encode(value) }.getOrNull() ?: return null
        return if (again.contentEquals(bytes)) value else null
    }

    private fun write(value: CborValue, out: MutableList<Byte>, depth: kotlin.Int) {
        require(depth <= MAX_DEPTH) { "CBOR nested too deep" }
        when (value) {
            is CborValue.Int -> if (value.value >= 0) head(0, value.value, out) else head(1, -1 - value.value, out)
            is CborValue.Bytes -> {
                head(2, value.value.size.toLong(), out)
                value.value.forEach { out.add(it) }
            }
            is CborValue.Text -> {
                val utf8 = value.value.encodeToByteArray()
                head(3, utf8.size.toLong(), out)
                utf8.forEach { out.add(it) }
            }
            is CborValue.Array -> {
                head(4, value.items.size.toLong(), out)
                value.items.forEach { write(it, out, depth + 1) }
            }
            is CborValue.Map -> {
                val encoded = value.entries.map { (k, v) -> encode(k) to v }
                val sorted = encoded.sortedWith(Comparator { a, b -> compareKeys(a.first, b.first) })
                for (i in 1 until sorted.size) {
                    require(compareKeys(sorted[i - 1].first, sorted[i].first) != 0) { "CBOR map key given twice" }
                }
                head(5, sorted.size.toLong(), out)
                for ((k, v) in sorted) {
                    k.forEach { out.add(it) }
                    write(v, out, depth + 1)
                }
            }
        }
    }

    /** CTAP2 canonical key order: the shorter encoding first, then the lower byte first. */
    private fun compareKeys(a: ByteArray, b: ByteArray): kotlin.Int {
        if (a.size != b.size) return a.size - b.size
        for (i in a.indices) {
            val d = (a[i].toInt() and 0xFF) - (b[i].toInt() and 0xFF)
            if (d != 0) return d
        }
        return 0
    }

    /** A major type and its argument in the shortest form. [arg] is never negative here. */
    private fun head(major: kotlin.Int, arg: Long, out: MutableList<Byte>) {
        val m = major shl 5
        when {
            arg < 24 -> out.add((m or arg.toInt()).toByte())
            arg < 0x100 -> {
                out.add((m or 24).toByte())
                out.add(arg.toByte())
            }
            arg < 0x10000 -> {
                out.add((m or 25).toByte())
                for (s in intArrayOf(8, 0)) out.add((arg shr s).toByte())
            }
            arg < 0x100000000L -> {
                out.add((m or 26).toByte())
                for (s in intArrayOf(24, 16, 8, 0)) out.add((arg shr s).toByte())
            }
            else -> {
                out.add((m or 27).toByte())
                for (s in intArrayOf(56, 48, 40, 32, 24, 16, 8, 0)) out.add((arg shr s).toByte())
            }
        }
    }

    private class Reader(val bytes: ByteArray) {
        var pos = 0

        fun value(depth: kotlin.Int): CborValue? {
            if (depth > MAX_DEPTH || pos >= bytes.size) return null
            val first = bytes[pos++].toInt() and 0xFF
            val major = first shr 5
            val arg = argument(first and 31) ?: return null
            return when (major) {
                0 -> CborValue.Int(arg)
                1 -> CborValue.Int(-1 - arg)
                2 -> take(arg)?.let { CborValue.Bytes(it) }
                3 -> take(arg)?.let { utf8(it) }?.let { CborValue.Text(it) }
                4 -> {
                    if (arg > bytes.size - pos) return null // each item takes at least one byte
                    val items = ArrayList<CborValue>(arg.toInt())
                    for (i in 0 until arg.toInt()) items.add(value(depth + 1) ?: return null)
                    CborValue.Array(items)
                }
                5 -> {
                    if (arg > (bytes.size - pos) / 2) return null // each entry takes at least two bytes
                    val entries = ArrayList<Pair<CborValue, CborValue>>(arg.toInt())
                    for (i in 0 until arg.toInt()) {
                        val k = value(depth + 1) ?: return null
                        val v = value(depth + 1) ?: return null
                        entries.add(k to v)
                    }
                    CborValue.Map(entries)
                }
                else -> null // tags, floats and simple values are not written by an authenticator here
            }
        }

        /** The argument of a head, or null for an indefinite length, a reserved value, or one past [Long.MAX_VALUE]. */
        private fun argument(info: kotlin.Int): Long? {
            val n = when (info) {
                in 0..23 -> return info.toLong()
                24 -> 1
                25 -> 2
                26 -> 4
                27 -> 8
                else -> return null
            }
            if (bytes.size - pos < n) return null
            var x = 0L
            for (i in 0 until n) x = (x shl 8) or (bytes[pos++].toLong() and 0xFF)
            return if (x < 0) null else x
        }

        private fun take(n: Long): ByteArray? {
            if (n > bytes.size - pos) return null
            val out = bytes.copyOfRange(pos, pos + n.toInt())
            pos += n.toInt()
            return out
        }

        private fun utf8(b: ByteArray): String? = runCatching { b.decodeToString(throwOnInvalidSequence = true) }.getOrNull()
    }
}
