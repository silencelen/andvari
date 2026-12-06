package io.silencelen.andvari.core.crypto

import java.math.BigInteger
import java.security.KeyFactory
import java.security.KeyPairGenerator
import java.security.SecureRandom
import java.security.Signature
import java.security.SignatureException
import java.security.interfaces.ECPrivateKey
import java.security.interfaces.ECPublicKey
import java.security.spec.ECFieldFp
import java.security.spec.ECGenParameterSpec
import java.security.spec.ECParameterSpec
import java.security.spec.ECPoint
import java.security.spec.ECPrivateKeySpec
import java.security.spec.ECPublicKeySpec

/**
 * P-256 through JCA, the same on the JVM and on Android: `KeyPairGenerator("EC")` on secp256r1 and
 * `Signature("SHA256withECDSA")`, which reads and writes DER. No library beyond the platform's own.
 */
internal actual object P256Platform {
    /** The curve's parameters as the platform's provider names them, taken from a key it made itself. */
    private val params: ECParameterSpec by lazy { (pairGenerator().generateKeyPair().public as ECPublicKey).params }

    private fun pairGenerator(): KeyPairGenerator =
        KeyPairGenerator.getInstance("EC").apply { initialize(ECGenParameterSpec("secp256r1"), SecureRandom()) }

    actual fun generate(): Array<ByteArray> {
        val pair = pairGenerator().generateKeyPair()
        val w = (pair.public as ECPublicKey).w
        return arrayOf(fixed32((pair.private as ECPrivateKey).s), fixed32(w.affineX), fixed32(w.affineY))
    }

    actual fun sign(d: ByteArray, x: ByteArray, y: ByteArray, message: ByteArray): ByteArray {
        val key = KeyFactory.getInstance("EC").generatePrivate(ECPrivateKeySpec(BigInteger(1, d), params))
        return Signature.getInstance("SHA256withECDSA").run {
            initSign(key)
            update(message)
            sign()
        }
    }

    actual fun verify(x: ByteArray, y: ByteArray, message: ByteArray, derSignature: ByteArray): Boolean {
        val px = BigInteger(1, x)
        val py = BigInteger(1, y)
        if (!onCurve(px, py)) return false
        val key = KeyFactory.getInstance("EC").generatePublic(ECPublicKeySpec(ECPoint(px, py), params))
        return try {
            Signature.getInstance("SHA256withECDSA").run {
                initVerify(key)
                update(message)
                verify(derSignature)
            }
        } catch (e: SignatureException) {
            false // a signature the provider cannot read is not a valid one
        }
    }

    /** y² = x³ + ax + b (mod p), with both coordinates below p. */
    private fun onCurve(x: BigInteger, y: BigInteger): Boolean {
        val curve = params.curve
        val p = (curve.field as ECFieldFp).p
        if (x >= p || y >= p) return false
        val left = y.multiply(y).mod(p)
        val right = x.multiply(x).multiply(x).add(curve.a.multiply(x)).add(curve.b).mod(p)
        return left == right
    }

    /** A non-negative number as exactly 32 big-endian bytes. */
    private fun fixed32(n: BigInteger): ByteArray {
        val b = n.toByteArray()
        val out = ByteArray(32)
        val len = minOf(b.size, 32)
        b.copyInto(out, 32 - len, b.size - len, b.size)
        b.fill(0)
        return out
    }
}
