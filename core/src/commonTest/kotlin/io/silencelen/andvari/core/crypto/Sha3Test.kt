package io.silencelen.andvari.core.crypto

import kotlin.test.Test
import kotlin.test.assertEquals

/** SHA3-256 (FIPS 202) of the shared code, which the ML-KEM dk hash check uses on every engine. */
class Sha3Test {
    private fun hex(data: ByteArray): String = Bytes.toHexLower(Sha3.digest256(data))

    @Test
    fun knownAnswers() {
        assertEquals("a7ffc6f8bf1ed76651c14756a061d662f580ff4de43b49fa82d80a4b80f8434a", hex(ByteArray(0)))
        assertEquals("3a985da74fe225b2045c172d6bd390bd855f086e3e9d525b46bfe24511431532", hex("abc".encodeToByteArray()))
        // 448 bits: one block.
        assertEquals(
            "41c0dba2a9d6240849100376a8235e2c82e1b9998a999e21db32dd97496d3376",
            hex("abcdbcdecdefdefgefghfghighijhijkijkljklmklmnlmnomnopnopq".encodeToByteArray()),
        )
        // 896 bits: crosses the 136-byte rate.
        assertEquals(
            "916f6061fe879741ca6469b43971dfdb28b1a32dc36cb3254e812be27aad1d18",
            hex(
                ("abcdefghbcdefghicdefghijdefghijkefghijklfghijklmghijklmnhijklmnoijklmnopjklmnopqklmnopqrlmnopqrs" +
                    "mnopqrstnopqrstu").encodeToByteArray(),
            ),
        )
    }

    @Test
    fun exactlyOneRateAndOneByteEitherSide() {
        // The pad byte lands in a fresh block when the message fills the rate: each length gives its own digest.
        val seen = (135..137).map { hex(ByteArray(it) { 0x61 }) }.toSet()
        assertEquals(3, seen.size)
    }
}
