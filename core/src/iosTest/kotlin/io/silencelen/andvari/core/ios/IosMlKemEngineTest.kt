package io.silencelen.andvari.core.ios

import io.silencelen.andvari.core.crypto.CryptoException
import io.silencelen.andvari.core.crypto.MlKemEngine
import io.silencelen.andvari.core.crypto.createCryptoProvider
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertSame

/** The iOS ML-KEM-768 engine over libsodium, reached as the product reaches it, below the shared wrapper's checks. */
class IosMlKemEngineTest {

    private fun engine(): MlKemEngine = createCryptoProvider().mlKem768().engine

    private fun counting(size: Int): ByteArray = ByteArray(size) { it.toByte() }

    @Test
    fun aSeedOneByteShortIsRefused() {
        assertFailsWith<CryptoException> { engine().keypairFromSeed(ByteArray(63)) }
    }

    @Test
    fun aSeedOneByteLongIsRefused() {
        assertFailsWith<CryptoException> { engine().keypairFromSeed(ByteArray(65)) }
    }

    @Test
    fun anEncapsulationKeyOneByteShortIsRefused() {
        assertFailsWith<CryptoException> { engine().encaps(ByteArray(1183), ByteArray(32)) }
    }

    @Test
    fun aMessageOneByteShortIsRefused() {
        val ek = engine().keypairFromSeed(counting(64)).publicKey
        assertEquals(1184, ek.size)
        assertFailsWith<CryptoException> { engine().encaps(ek, ByteArray(31)) }
    }

    @Test
    fun aDecapsulationKeyOneByteShortIsRefused() {
        assertFailsWith<CryptoException> { engine().decaps(ByteArray(2399), ByteArray(1088)) }
    }

    @Test
    fun aCiphertextOneByteShortIsRefused() {
        assertFailsWith<CryptoException> { engine().decaps(ByteArray(2400), ByteArray(1087)) }
    }

    @Test
    fun theProviderHoldsOneEngine() {
        val provider = createCryptoProvider()
        assertSame(provider.mlKem768().engine, provider.mlKem768().engine)
    }

    @Test
    fun aKeyPairEncapsulatesAndDecapsulatesToTheSameSharedValue() {
        val kem = engine()
        val pair = kem.keypairFromSeed(counting(64))
        assertEquals(1184, pair.publicKey.size)
        assertEquals(2400, pair.privateKey.size)

        val e = kem.encaps(pair.publicKey, counting(32))
        assertEquals(1088, e.ciphertext.size)
        assertEquals(32, e.sharedSecret.size)

        val shared = kem.decaps(pair.privateKey, e.ciphertext)
        assertContentEquals(e.sharedSecret, shared)
    }

    @Test
    fun aDamagedCiphertextGivesAnotherValueAndNoError() {
        val kem = engine()
        val pair = kem.keypairFromSeed(counting(64))
        val e = kem.encaps(pair.publicKey, counting(32))
        val damaged = e.ciphertext.copyOf()
        damaged[0] = (damaged[0].toInt() xor 0x01).toByte()

        val rejected = kem.decaps(pair.privateKey, damaged)
        assertEquals(32, rejected.size)
        assertFalse(rejected.contentEquals(e.sharedSecret))
    }
}
