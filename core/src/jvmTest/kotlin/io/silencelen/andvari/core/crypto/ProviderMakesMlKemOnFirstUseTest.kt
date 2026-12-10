package io.silencelen.andvari.core.crypto

import com.goterl.lazysodium.LazySodiumJava
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * The provider makes its ML-KEM engine holder only when ML-KEM is first asked for, so a Bouncy Castle that is missing
 * or fails to load cannot fail the provider's construction or its other crypto.
 */
class ProviderMakesMlKemOnFirstUseTest {
    @Test
    fun x25519AndAeadWorkWithoutTheMlKemEngineBeingMade() {
        val p = LazySodiumCryptoProvider(LazySodiumJava(loadSodium(null)))
        assertFalse(p.mlKemMade, "made with the provider")

        val box = p.boxKeypairFromSeed(ByteArray(32) { (it + 1).toByte() })
        val sealed = p.sealTo(box.publicKey, byteArrayOf(1, 2, 3))
        assertContentEquals(byteArrayOf(1, 2, 3), p.sealOpen(box.publicKey, box.privateKey, sealed))
        val key = ByteArray(32) { 7 }
        val nonce = ByteArray(24) { 9 }
        val boxed = p.aeadEncrypt(key, nonce, byteArrayOf(4, 5), byteArrayOf(6))
        assertContentEquals(byteArrayOf(4, 5), p.aeadDecrypt(key, nonce, boxed, byteArrayOf(6)))
        assertFalse(p.mlKemMade, "made by X25519 or AEAD work")

        // The first ML-KEM call through the checked wrapper makes it.
        val pair = MlKem768.keypairFromSeed(p, ByteArray(64) { it.toByte() })
        assertEquals(1184, pair.publicKey.size)
        assertTrue(p.mlKemMade)
    }

    @Test
    fun aBouncyCastleThatFailsToLoadIsNotAvailableOnEveryCall() {
        var tries = 0
        // The way the virtual machine fails a class whose loading threw: first the error itself, then a plain one.
        val p = LazySodiumCryptoProvider(LazySodiumJava(loadSodium(null))) {
            tries++
            if (tries == 1) throw ExceptionInInitializerError("first load") else throw NoClassDefFoundError("Could not initialize class")
        }
        repeat(2) { n ->
            val e = assertFailsWith<CryptoException>("call ${n + 1}") { MlKem768.keypairFromSeed(p, ByteArray(64) { it.toByte() }) }
            assertFalse(e is MlKemRefusedException, "call ${n + 1} became the input refusal")
            assertEquals(ML_KEM_NOT_AVAILABLE, e.message, "call ${n + 1}")
        }
        assertEquals(2, tries)
        assertFalse(p.mlKemMade)
    }
}
