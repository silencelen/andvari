package io.silencelen.andvari.core.client.onboard

import io.silencelen.andvari.core.crypto.Bytes
import io.silencelen.andvari.core.crypto.CryptoProvider
import io.silencelen.andvari.core.crypto.Fingerprint
import io.silencelen.andvari.core.crypto.IdentityF3

/*
 * Support for the account ID tests. No placeholder: every name here exists. The seeds, served keys and spy provider are
 * the account key tests' own ([F3Vectors], [KeysRig], [KemSpy]), used as they are.
 */

internal object AccountIdRig {
    /** The account ID spec 01 §5 and §5.6 require: the short form of F3 over the seed-derived keys. */
    fun accountIdOf(base: CryptoProvider, seed: ByteArray): String {
        val pub = base.boxKeypairFromSeed(seed.copyOf()).let { p -> p.privateKey.fill(0); p.publicKey }
        val kem = KeysRig.kemOf(base, seed)
        try {
            return IdentityF3.shortForm(KeysRig.f3Of(base, pub, kem.publicKey))
        } finally {
            kem.privateKey.fill(0)
        }
    }

    /** The account ID's old form, `SHA-256(identityPub)` cut to 32 hex: what no account shows any more. */
    fun oldAccountId(base: CryptoProvider, identityPub: ByteArray): String = Fingerprint.shortForm(Bytes.toHexLower(base.sha256(identityPub)))
}
