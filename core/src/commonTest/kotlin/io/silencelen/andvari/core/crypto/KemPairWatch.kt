package io.silencelen.andvari.core.crypto

/**
 * A provider like [base] that hands each ML-KEM key pair it makes to [onMade], the very pair the caller gets, so a test
 * outside the crypto code can see whether a key pair made from a seed was wiped. With no [onMade] it is [base].
 */
internal class KemPairWatch(private val base: CryptoProvider) : CryptoProvider by base {
    var onMade: ((KeyPairBytes) -> Unit)? = null

    override fun mlKem768(): MlKemEngineAccess {
        val real = base.mlKem768()
        val watch = onMade ?: return real
        return MlKemEngineAccess(object : MlKemEngine by real.engine {
            override fun keypairFromSeed(seed: ByteArray): KeyPairBytes = real.engine.keypairFromSeed(seed).also(watch)
        })
    }
}
