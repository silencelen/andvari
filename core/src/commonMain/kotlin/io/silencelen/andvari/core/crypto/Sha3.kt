package io.silencelen.andvari.core.crypto

/**
 * SHA3-256 (FIPS 202), in the shared code so that the ML-KEM decapsulation key check is the same on every platform,
 * whether or not its libraries carry SHA-3. It hashes public keys only, so it needs no care for secrets.
 */
internal object Sha3 {
    private const val RATE = 136 // bytes: 1600 - 2 * 256 bits

    private val ROUND_CONSTANTS = longArrayOf(
        0x0000000000000001L, 0x0000000000008082L, 0x800000000000808AuL.toLong(), 0x8000000080008000uL.toLong(),
        0x000000000000808BL, 0x0000000080000001L, 0x8000000080008081uL.toLong(), 0x8000000000008009uL.toLong(),
        0x000000000000008AL, 0x0000000000000088L, 0x0000000080008009L, 0x000000008000000AL,
        0x000000008000808BL, 0x800000000000008BuL.toLong(), 0x8000000000008089uL.toLong(), 0x8000000000008003uL.toLong(),
        0x8000000000008002uL.toLong(), 0x8000000000000080uL.toLong(), 0x000000000000800AL, 0x800000008000000AuL.toLong(),
        0x8000000080008081uL.toLong(), 0x8000000000008080uL.toLong(), 0x0000000080000001L, 0x8000000080008008uL.toLong(),
    )

    /** The rotation of the 64-bit state word (x, y), at index x + 5y. */
    private val ROTATIONS = intArrayOf(
        0, 1, 62, 28, 27,
        36, 44, 6, 55, 20,
        3, 10, 43, 25, 39,
        41, 45, 15, 21, 8,
        18, 2, 61, 56, 14,
    )

    fun digest256(data: ByteArray): ByteArray {
        val state = LongArray(25)
        // The message, then the pad 0x06 … 0x80 (SHA-3's domain bits 01 and the pad10*1), absorbed block by block.
        val padded = ByteArray(((data.size / RATE) + 1) * RATE)
        data.copyInto(padded)
        padded[data.size] = (padded[data.size].toInt() xor 0x06).toByte()
        padded[padded.size - 1] = (padded[padded.size - 1].toInt() xor 0x80).toByte()
        var block = 0
        while (block < padded.size) {
            for (w in 0 until RATE / 8) {
                state[w] = state[w] xor readWord(padded, block + w * 8)
            }
            keccakF(state)
            block += RATE
        }
        val out = ByteArray(32)
        for (i in 0 until 32) out[i] = (state[i / 8] ushr (8 * (i % 8))).toByte()
        return out
    }

    private fun readWord(b: ByteArray, at: Int): Long {
        var v = 0L
        for (i in 7 downTo 0) v = (v shl 8) or (b[at + i].toLong() and 0xff)
        return v
    }

    private fun keccakF(a: LongArray) {
        val c = LongArray(5)
        val b = LongArray(25)
        for (round in 0 until 24) {
            // theta
            for (x in 0 until 5) c[x] = a[x] xor a[x + 5] xor a[x + 10] xor a[x + 15] xor a[x + 20]
            for (x in 0 until 5) {
                val d = c[(x + 4) % 5] xor c[(x + 1) % 5].rotateLeft(1)
                for (y in 0 until 5) a[x + 5 * y] = a[x + 5 * y] xor d
            }
            // rho and pi: B[y, 2x + 3y] = rot(A[x, y])
            for (x in 0 until 5) {
                for (y in 0 until 5) {
                    b[y + 5 * ((2 * x + 3 * y) % 5)] = a[x + 5 * y].rotateLeft(ROTATIONS[x + 5 * y])
                }
            }
            // chi
            for (x in 0 until 5) {
                for (y in 0 until 5) {
                    a[x + 5 * y] = b[x + 5 * y] xor (b[(x + 1) % 5 + 5 * y].inv() and b[(x + 2) % 5 + 5 * y])
                }
            }
            // iota
            a[0] = a[0] xor ROUND_CONSTANTS[round]
        }
    }
}
