@file:OptIn(ExperimentalForeignApi::class, BetaInteropApi::class)

package io.silencelen.andvari.core.crypto

import io.silencelen.andvari.core.ios.CfOwned
import io.silencelen.andvari.core.ios.toByteArray
import io.silencelen.andvari.core.ios.toNSData
import kotlinx.cinterop.BetaInteropApi
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.alloc
import kotlinx.cinterop.convert
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.ptr
import kotlinx.cinterop.reinterpret
import kotlinx.cinterop.usePinned
import kotlinx.cinterop.value
import platform.CoreFoundation.CFDataGetBytePtr
import platform.CoreFoundation.CFDataGetLength
import platform.CoreFoundation.CFDataRef
import platform.CoreFoundation.CFErrorRefVar
import platform.CoreFoundation.CFRelease
import platform.CoreFoundation.kCFBooleanFalse
import platform.Foundation.CFBridgingRelease
import platform.Foundation.NSData
import platform.Foundation.NSMakeRange
import platform.Foundation.NSMutableData
import platform.Foundation.NSNumber
import platform.Foundation.appendBytes
import platform.Foundation.numberWithInt
import platform.Foundation.resetBytesInRange
import platform.Security.SecKeyCopyExternalRepresentation
import platform.Security.SecKeyCreateRandomKey
import platform.Security.SecKeyCreateSignature
import platform.Security.SecKeyCreateWithData
import platform.Security.SecKeyRef
import platform.Security.SecKeyVerifySignature
import platform.Security.kSecAttrIsPermanent
import platform.Security.kSecAttrKeyClass
import platform.Security.kSecAttrKeyClassPrivate
import platform.Security.kSecAttrKeyClassPublic
import platform.Security.kSecAttrKeySizeInBits
import platform.Security.kSecAttrKeyType
import platform.Security.kSecAttrKeyTypeECSECPrimeRandom
import platform.Security.kSecKeyAlgorithmECDSASignatureMessageX962SHA256
import platform.posix.memcpy
import platform.posix.memset

/**
 * P-256 through the Security framework: SecKeyCreateRandomKey for a new key (in memory, never in the Keychain),
 * SecKeyCopyExternalRepresentation and SecKeyCreateWithData in the X9.63 form (`04 ‖ x ‖ y` for a public key, then
 * `‖ d` for a private one), and SecKeyCreateSignature / SecKeyVerifySignature with
 * ecdsaSignatureMessageX962SHA256, which hashes with SHA-256 and reads and writes DER.
 *
 * Not yet run on a device or the simulator: it is compiled for the iPhone targets and is to be tested there
 * (the shared vectors in spec/test-vectors/passkey.json run on every target).
 */
internal actual object P256Platform {
    actual fun generate(): Array<ByteArray> = memScoped {
        val owned = CfOwned()
        val error = alloc<CFErrorRefVar>()
        var key: SecKeyRef? = null
        try {
            val attrs = owned.dictionary(
                kSecAttrKeyType to kSecAttrKeyTypeECSECPrimeRandom,
                kSecAttrKeySizeInBits to owned.retain(NSNumber.numberWithInt(256)),
                // Said outright, not left to the default: the key lives in memory only, never in the Keychain.
                kSecAttrIsPermanent to kCFBooleanFalse,
            )
            key = SecKeyCreateRandomKey(attrs, error.ptr) ?: kotlin.error("the Security framework made no P-256 key")
            val external = SecKeyCopyExternalRepresentation(key, error.ptr) ?: kotlin.error("the Security framework gave no key bytes")
            // The framework's buffer holds d: it is copied out and zeroed before it is released.
            val bytes = try {
                copyThenZero(external)
            } finally {
                CFRelease(external)
            }
            try {
                check(bytes.size == 97 && bytes[0].toInt() == 4) { "unexpected P-256 key bytes" }
                arrayOf(bytes.copyOfRange(65, 97), bytes.copyOfRange(1, 33), bytes.copyOfRange(33, 65))
            } finally {
                bytes.fill(0)
            }
        } finally {
            key?.let { CFRelease(it) }
            error.value?.let { CFRelease(it) }
            owned.release()
        }
    }

    actual fun sign(d: ByteArray, x: ByteArray, y: ByteArray, message: ByteArray): ByteArray = memScoped {
        val owned = CfOwned()
        val error = alloc<CFErrorRefVar>()
        // A mutable buffer, so the copy of d the framework reads can be zeroed afterwards.
        val buffer = NSMutableData()
        val x963 = byteArrayOf(4) + x + y + d
        x963.usePinned { buffer.appendBytes(it.addressOf(0), x963.size.convert()) }
        x963.fill(0)
        var key: SecKeyRef? = null
        try {
            val keyData: CFDataRef? = owned.retain(buffer)?.reinterpret()
            key = SecKeyCreateWithData(keyData, keyAttributes(owned, isPrivate = true), error.ptr)
                ?: kotlin.error("the Security framework refused the P-256 private key")
            val data: CFDataRef? = owned.retain(message.toNSData())?.reinterpret()
            val signature = SecKeyCreateSignature(key, kSecKeyAlgorithmECDSASignatureMessageX962SHA256, data, error.ptr)
                ?: kotlin.error("the Security framework did not sign")
            (CFBridgingRelease(signature) as NSData).toByteArray()
        } finally {
            buffer.resetBytesInRange(NSMakeRange(0u, buffer.length))
            key?.let { CFRelease(it) }
            error.value?.let { CFRelease(it) }
            owned.release()
        }
    }

    actual fun verify(x: ByteArray, y: ByteArray, message: ByteArray, derSignature: ByteArray): Boolean = memScoped {
        val owned = CfOwned()
        val error = alloc<CFErrorRefVar>()
        var key: SecKeyRef? = null
        try {
            val keyData: CFDataRef? = owned.retain((byteArrayOf(4) + x + y).toNSData())?.reinterpret()
            // A point that is not on the curve is refused here: no key, so no valid signature.
            key = SecKeyCreateWithData(keyData, keyAttributes(owned, isPrivate = false), error.ptr) ?: return@memScoped false
            val data: CFDataRef? = owned.retain(message.toNSData())?.reinterpret()
            val signature: CFDataRef? = owned.retain(derSignature.toNSData())?.reinterpret()
            // Darwin's Boolean comes through as kotlin.Boolean or as an unsigned byte; either way only "true" counts.
            val answer: Any = SecKeyVerifySignature(key, kSecKeyAlgorithmECDSASignatureMessageX962SHA256, data, signature, error.ptr)
            answer == true || answer == 1.toUByte()
        } finally {
            key?.let { CFRelease(it) }
            error.value?.let { CFRelease(it) }
            owned.release()
        }
    }

    /**
     * A copy of [data]'s bytes, then those bytes zeroed in place. CoreFoundation hands out an immutable CFData and
     * has no call that clears one, so its byte pointer is written through (Kotlin/Native maps it without the const),
     * as the Secure Enclave code does. The buffer is the CFData's own, held only here and released right after.
     * Still to be seen on a device: that the bytes read back as zero before the release and the write does not fault.
     */
    private fun copyThenZero(data: CFDataRef): ByteArray {
        val n = CFDataGetLength(data).toInt()
        val bytes = CFDataGetBytePtr(data) ?: return ByteArray(0)
        val out = ByteArray(n)
        if (n > 0) {
            out.usePinned { memcpy(it.addressOf(0), bytes, n.convert()) }
            memset(bytes, 0, n.convert())
        }
        return out
    }

    private fun keyAttributes(owned: CfOwned, isPrivate: Boolean) = owned.dictionary(
        kSecAttrKeyType to kSecAttrKeyTypeECSECPrimeRandom,
        kSecAttrKeyClass to if (isPrivate) kSecAttrKeyClassPrivate else kSecAttrKeyClassPublic,
        kSecAttrKeySizeInBits to owned.retain(NSNumber.numberWithInt(256)),
    )
}
