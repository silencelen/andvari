package io.silencelen.andvari.core.crypto.passkey

import io.silencelen.andvari.core.crypto.P256PublicKey

/**
 * The COSE_Key (RFC 9052/9053) of an ES256 passkey's public key, as an authenticator puts it into the attested
 * credential data: the canonical CBOR map `{1: 2, 3: -7, -1: 1, -2: x, -3: y}` (kty EC2, alg ES256, crv P-256),
 * always 77 bytes.
 */
object CoseKey {
    private const val KTY = 1L
    private const val ALG = 3L
    private const val CRV = -1L
    private const val X = -2L
    private const val Y = -3L
    private const val KTY_EC2 = 2L
    private const val ALG_ES256 = -7L
    private const val CRV_P256 = 1L

    fun encodeEs256(key: P256PublicKey): ByteArray = Cbor.encode(
        CborValue.Map(
            listOf(
                CborValue.Int(KTY) to CborValue.Int(KTY_EC2),
                CborValue.Int(ALG) to CborValue.Int(ALG_ES256),
                CborValue.Int(CRV) to CborValue.Int(CRV_P256),
                CborValue.Int(X) to CborValue.Bytes(key.x),
                CborValue.Int(Y) to CborValue.Bytes(key.y),
            ),
        ),
    )

    /**
     * The key [bytes] hold, or null unless they are exactly the canonical encoding of an ES256 P-256 key: those five
     * entries and no other, x and y of 32 bytes each. Whether the point lies on the curve is checked where the key is
     * used ([P256PublicKey.verify]).
     */
    fun decodeEs256(bytes: ByteArray): P256PublicKey? {
        val map = Cbor.decode(bytes) as? CborValue.Map ?: return null
        if (map.entries.size != 5) return null
        val byKey = HashMap<Long, CborValue>()
        for ((k, v) in map.entries) {
            val key = (k as? CborValue.Int)?.value ?: return null
            byKey[key] = v
        }
        if (byKey[KTY] != CborValue.Int(KTY_EC2)) return null
        if (byKey[ALG] != CborValue.Int(ALG_ES256)) return null
        if (byKey[CRV] != CborValue.Int(CRV_P256)) return null
        val x = (byKey[X] as? CborValue.Bytes)?.value ?: return null
        val y = (byKey[Y] as? CborValue.Bytes)?.value ?: return null
        if (x.size != 32 || y.size != 32) return null
        return P256PublicKey(x, y)
    }
}
