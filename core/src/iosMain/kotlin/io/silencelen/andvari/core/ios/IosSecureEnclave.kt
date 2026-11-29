@file:OptIn(ExperimentalForeignApi::class, BetaInteropApi::class)

package io.silencelen.andvari.core.ios

import kotlinx.cinterop.BetaInteropApi
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.ObjCObjectVar
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.alloc
import kotlinx.cinterop.convert
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.ptr
import kotlinx.cinterop.reinterpret
import kotlinx.cinterop.usePinned
import kotlinx.cinterop.value
import kotlinx.coroutines.suspendCancellableCoroutine
import platform.CoreFoundation.CFDataGetBytePtr
import platform.CoreFoundation.CFDataGetLength
import platform.CoreFoundation.CFDataRef
import platform.CoreFoundation.CFDictionaryGetValue
import platform.CoreFoundation.CFErrorGetCode
import platform.CoreFoundation.CFErrorRefVar
import platform.CoreFoundation.CFRelease
import platform.CoreFoundation.CFRetain
import platform.CoreFoundation.CFTypeRefVar
import platform.CoreFoundation.kCFAllocatorDefault
import platform.CoreFoundation.kCFBooleanTrue
import platform.Foundation.CFBridgingRelease
import platform.Foundation.NSData
import platform.Foundation.NSError
import platform.Foundation.NSMakeRange
import platform.Foundation.NSMutableData
import platform.Foundation.NSNumber
import platform.Foundation.NSString
import platform.Foundation.NSUTF8StringEncoding
import platform.Foundation.appendBytes
import platform.Foundation.create
import platform.Foundation.numberWithInt
import platform.Foundation.resetBytesInRange
import platform.LocalAuthentication.LAContext
import platform.LocalAuthentication.LAPolicyDeviceOwnerAuthenticationWithBiometrics
import platform.Security.SecAccessControlCreateWithFlags
import platform.Security.SecItemCopyMatching
import platform.Security.SecItemDelete
import platform.Security.SecKeyCopyAttributes
import platform.Security.SecKeyCopyPublicKey
import platform.Security.SecKeyCreateDecryptedData
import platform.Security.SecKeyCreateEncryptedData
import platform.Security.SecKeyCreateRandomKey
import platform.Security.SecKeyRef
import platform.Security.errSecItemNotFound
import platform.Security.errSecSuccess
import platform.Security.kSecAccessControlBiometryCurrentSet
import platform.Security.kSecAccessControlPrivateKeyUsage
import platform.Security.kSecAttrAccessControl
import platform.Security.kSecAttrAccessibleWhenPasscodeSetThisDeviceOnly
import platform.Security.kSecAttrApplicationTag
import platform.Security.kSecAttrIsPermanent
import platform.Security.kSecAttrKeySizeInBits
import platform.Security.kSecAttrKeyType
import platform.Security.kSecAttrKeyTypeECSECPrimeRandom
import platform.Security.kSecAttrTokenID
import platform.Security.kSecAttrTokenIDSecureEnclave
import platform.Security.kSecClass
import platform.Security.kSecClassKey
import platform.Security.kSecKeyAlgorithmECIESEncryptionCofactorX963SHA256AESGCM
import platform.Security.kSecMatchLimit
import platform.Security.kSecMatchLimitAll
import platform.Security.kSecPrivateKeyAttrs
import platform.Security.kSecReturnAttributes
import platform.Security.kSecReturnRef
import platform.Security.kSecUseAuthenticationContext
import platform.posix.memcpy
import platform.posix.memset
import kotlin.coroutines.resume

/**
 * The iPhone's Secure Enclave calls for the new path's quick unlock ([FaceIdKeyWrap] decides everything else): one
 * P-256 key per tag, made in the Secure Enclave with `biometryCurrentSet` and `privateKeyUsage`, usable only while a
 * passcode is set and on this device only, so enrolling another face removes it. The keys are in the Keychain group
 * [accessGroup], the new app's own App Group ([IosHostChoices.APP_GROUP]), which its two extensions share; the app of
 * today's keys are in its own group and are never reached from here. Encryption is ECIES (cofactor X9.63, SHA-256,
 * AES-GCM) with the public key and needs no prompt; decryption is behind the Face ID prompt, whose context the key
 * lookup is handed so the decryption asks nothing again. The calls are taken from the app of today's
 * `IosQuickUnlockKeys`, which stays as it is.
 *
 * Only tags of [FaceIdTags.isNewPath] are made, used or deleted here, as in the shared wrap.
 *
 * COMPILED, NEVER RUN: everything here compiles for both iPhone targets on Linux against Apple's interfaces; nothing of
 * it has been linked or run. Each MAC DAY note says what the first run must check.
 */
internal class IosSecureEnclave(private val accessGroup: String = IosHostChoices.APP_GROUP) : SecureEnclaveCalls {
    override fun biometricUsable(): Boolean = runCatching {
        memScoped {
            val error = alloc<ObjCObjectVar<NSError?>>()
            LAContext().canEvaluatePolicy(LAPolicyDeviceOwnerAuthenticationWithBiometrics, error.ptr)
        }
    }.getOrDefault(false)

    override fun makeKey(tag: String): Boolean {
        if (!FaceIdTags.isNewPath(tag)) return false
        // Replacing: the tag's earlier key goes first, so the Keychain never holds two under one tag.
        if (!deleteKey(tag)) return false
        // The second key exists only in a simulator build ([simulatorQuickUnlockKey]); on a device it is always null.
        val key = createKey(tag) ?: simulatorQuickUnlockKey(tag, accessGroup) ?: return false
        try {
            if (!acceptable(key)) {
                deleteKey(tag)
                return false
            }
            return true
        } finally {
            CFRelease(key)
        }
    }

    override suspend fun consent(words: PromptWords): Consent {
        val context = LAContext()
        context.localizedFallbackTitle = words.fallbackButton
        val code = evaluate(context, words.reason) ?: return Consent.Given
        return Consent.Declined(code)
    }

    override fun encrypt(tag: String, plain: ByteArray): ByteArray? {
        if (!FaceIdTags.isNewPath(tag)) return null
        // Only a reference is looked up, and only its public half is used: no prompt may be shown for it.
        // MAC DAY: that this lookup of a key made with `biometryCurrentSet` answers the reference with no prompt and
        // no `errSecInteractionNotAllowed` (else the seal fails, and enrolment says so).
        val context = LAContext()
        context.interactionNotAllowed = true
        val found = copyKey(tag, context) as? Lookup.Found ?: return null
        try {
            if (!acceptable(found.key)) return null
            val publicKey = SecKeyCopyPublicKey(found.key) ?: return null
            try {
                return encryptWith(publicKey, plain)
            } finally {
                CFRelease(publicKey)
            }
        } finally {
            CFRelease(found.key)
        }
    }

    override suspend fun decrypt(tag: String, sealed: ByteArray, words: PromptWords): EnclaveDecrypt {
        if (!FaceIdTags.isNewPath(tag)) return EnclaveDecrypt.NoKey
        val context = LAContext()
        context.localizedFallbackTitle = words.fallbackButton
        evaluate(context, words.reason)?.let { return EnclaveDecrypt.Declined(it) }
        // MAC DAY: which answer a key whose faces changed gives here: `errSecItemNotFound` (NoKey) or a failed
        // decryption (Undecryptable). Both are Invalidated in the shared wrap.
        return when (val found = copyKey(tag, context)) {
            Lookup.NotFound -> EnclaveDecrypt.NoKey
            Lookup.Failed -> EnclaveDecrypt.Unavailable
            is Lookup.Found -> try {
                // Outside the simulator a key that is not the Secure Enclave's is never used.
                if (!acceptable(found.key)) EnclaveDecrypt.NotInSecureEnclave else decryptWith(found.key, sealed)
            } finally {
                CFRelease(found.key)
            }
        }
    }

    override fun deleteKey(tag: String): Boolean {
        if (!FaceIdTags.isNewPath(tag)) return false
        val owned = CfOwned()
        try {
            val status = SecItemDelete(
                owned.dictionary(
                    kSecClass to kSecClassKey,
                    kSecAttrKeyType to kSecAttrKeyTypeECSECPrimeRandom,
                    kSecAttrApplicationTag to owned.retain(tag.encodeToByteArray().toNSData()),
                    *owned.group(accessGroup),
                ),
            )
            return status == errSecSuccess || status == errSecItemNotFound
        } finally {
            owned.release()
        }
    }

    /**
     * The tags of every EC key in [accessGroup], the new app's own group (only its attributes are asked for: no reference
     * and no data). MAC DAY: that listing keys made with `biometryCurrentSet` raises no prompt (as for the old path's
     * listing in `IosOldStores`).
     */
    override fun tags(): List<String>? = memScoped {
        val owned = CfOwned()
        try {
            val query = owned.dictionary(
                kSecClass to kSecClassKey,
                kSecAttrKeyType to kSecAttrKeyTypeECSECPrimeRandom,
                kSecReturnAttributes to kCFBooleanTrue,
                kSecMatchLimit to kSecMatchLimitAll,
                *owned.group(accessGroup),
            )
            val out = alloc<CFTypeRefVar>()
            val status = SecItemCopyMatching(query, out.ptr)
            if (status == errSecItemNotFound) return@memScoped emptyList()
            if (status != errSecSuccess) return@memScoped null
            val rows = CFBridgingRelease(out.value) as? List<*> ?: return@memScoped null
            val tagKey = CFBridgingRelease(CFRetain(kSecAttrApplicationTag)) as? String ?: return@memScoped null
            rows.mapNotNull { row ->
                val tag = (row as? Map<*, *>)?.get(tagKey) as? NSData ?: return@mapNotNull null
                NSString.create(data = tag, encoding = NSUTF8StringEncoding)?.toString()
            }
        } finally {
            owned.release()
        }
    }

    private sealed class Lookup {
        class Found(val key: SecKeyRef) : Lookup()

        data object NotFound : Lookup()

        data object Failed : Lookup()
    }

    /** [tag]'s private key, as a reference the caller releases, looked up with [context] (a prompt's, once it released). */
    private fun copyKey(tag: String, context: LAContext): Lookup = memScoped {
        val owned = CfOwned()
        try {
            val query = owned.dictionary(
                kSecClass to kSecClassKey,
                kSecAttrKeyType to kSecAttrKeyTypeECSECPrimeRandom,
                kSecAttrApplicationTag to owned.retain(tag.encodeToByteArray().toNSData()),
                kSecReturnRef to kCFBooleanTrue,
                kSecUseAuthenticationContext to owned.retain(context),
                *owned.group(accessGroup),
            )
            val out = alloc<CFTypeRefVar>()
            val status = SecItemCopyMatching(query, out.ptr)
            if (status == errSecItemNotFound) return@memScoped Lookup.NotFound
            val key: SecKeyRef = out.value?.reinterpret() ?: return@memScoped Lookup.Failed
            if (status != errSecSuccess) {
                CFRelease(key)
                return@memScoped Lookup.Failed
            }
            Lookup.Found(key)
        } finally {
            owned.release()
        }
    }

    /**
     * [sealed] decrypted under [key] (already authorised by the prompt's context). The plaintext Apple hands back is
     * copied into a new array for the shared wrap, which zeroes it, and Apple's own buffer is zeroed before it is
     * released.
     */
    private fun decryptWith(key: SecKeyRef, sealed: ByteArray): EnclaveDecrypt = memScoped {
        val owned = CfOwned()
        val error = alloc<CFErrorRefVar>()
        try {
            val cipher: CFDataRef? = owned.retain(sealed.toNSData())?.reinterpret()
            val plain = SecKeyCreateDecryptedData(key, kSecKeyAlgorithmECIESEncryptionCofactorX963SHA256AESGCM, cipher, error.ptr)
            if (plain == null) {
                val code = error.value?.let { CFErrorGetCode(it) }
                // A cancel at the decryption's own prompt is a cancel; anything else is a record that does not open.
                return@memScoped if (code == USER_CANCELED) EnclaveDecrypt.Declined(LA_USER_CANCEL) else EnclaveDecrypt.Undecryptable
            }
            try {
                EnclaveDecrypt.Plain(copyThenZero(plain))
            } finally {
                CFRelease(plain)
            }
        } finally {
            error.value?.let { CFRelease(it) }
            owned.release()
        }
    }

    /**
     * The bytes of [data], copied out, then [data]'s own bytes zeroed. Core Foundation hands the plaintext back as an
     * immutable CFData and has no call that clears one, so its byte pointer (`const UInt8 *`) is written through:
     * Kotlin/Native maps it without the `const`. The buffer is the CFData's own heap allocation, which this code holds
     * the only reference to (it was just created and is released right after).
     * MAC DAY: that the write lands in the CFData's storage on a device (read the bytes back as zero before the release)
     * and does not fault.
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

    /** ECIES-wrap [plain] under [publicKey]; the plaintext copy handed to the framework is zeroed afterwards. */
    private fun encryptWith(publicKey: SecKeyRef, plain: ByteArray): ByteArray? = memScoped {
        val owned = CfOwned()
        val error = alloc<CFErrorRefVar>()
        // A mutable buffer, so the plaintext copy the framework reads can be zeroed afterwards.
        val buffer = NSMutableData()
        plain.usePinned { buffer.appendBytes(it.addressOf(0), plain.size.convert()) }
        try {
            val data: CFDataRef? = owned.retain(buffer)?.reinterpret()
            val wrapped = SecKeyCreateEncryptedData(publicKey, kSecKeyAlgorithmECIESEncryptionCofactorX963SHA256AESGCM, data, error.ptr)
                ?: return@memScoped null
            (CFBridgingRelease(wrapped) as NSData).toByteArray()
        } finally {
            buffer.resetBytesInRange(NSMakeRange(0u, buffer.length))
            error.value?.let { CFRelease(it) }
            owned.release()
        }
    }

    /** A Secure Enclave P-256 key, bound to the current biometric set and a set passcode, or null where there is none. */
    private fun createKey(tag: String): SecKeyRef? = memScoped {
        val owned = CfOwned()
        val error = alloc<CFErrorRefVar>()
        try {
            val access = SecAccessControlCreateWithFlags(
                kCFAllocatorDefault,
                kSecAttrAccessibleWhenPasscodeSetThisDeviceOnly,
                kSecAccessControlPrivateKeyUsage or kSecAccessControlBiometryCurrentSet,
                error.ptr,
            ) ?: return@memScoped null
            val privateAttrs = owned.dictionary(
                kSecAttrIsPermanent to kCFBooleanTrue,
                kSecAttrApplicationTag to owned.retain(tag.encodeToByteArray().toNSData()),
                kSecAttrAccessControl to access,
                *owned.group(accessGroup),
            )
            CFRelease(access) // the dictionary holds it now
            val attrs = owned.dictionary(
                kSecAttrKeyType to kSecAttrKeyTypeECSECPrimeRandom,
                kSecAttrKeySizeInBits to owned.retain(NSNumber.numberWithInt(256)),
                kSecAttrTokenID to kSecAttrTokenIDSecureEnclave,
                kSecPrivateKeyAttrs to privateAttrs,
            )
            SecKeyCreateRandomKey(attrs, error.ptr)
        } finally {
            error.value?.let { CFRelease(it) }
            owned.release()
        }
    }

    /**
     * On a device only a key in the Secure Enclave; in a simulator build its stand-in as well. Decided when the target is
     * compiled ([softwareFaceIdKeyAccepted]), never from the process's environment, so a phone's build refuses any other
     * key whatever it is launched with.
     */
    private fun acceptable(key: SecKeyRef): Boolean = softwareFaceIdKeyAccepted || inSecureEnclave(key)

    private fun inSecureEnclave(key: SecKeyRef): Boolean {
        val attributes = SecKeyCopyAttributes(key) ?: return false
        return try {
            val token = CFDictionaryGetValue(attributes, kSecAttrTokenID) ?: return false
            val name = CFBridgingRelease(CFRetain(token)) as? String
            name != null && name == CFBridgingRelease(CFRetain(kSecAttrTokenIDSecureEnclave)) as? String
        } finally {
            CFRelease(attributes)
        }
    }

    /** The LocalAuthentication prompt: null when it released, otherwise its error code. */
    private suspend fun evaluate(context: LAContext, reason: String): Long? =
        suspendCancellableCoroutine { cont ->
            context.evaluatePolicy(LAPolicyDeviceOwnerAuthenticationWithBiometrics, localizedReason = reason) { ok, error ->
                cont.resume(if (ok) null else (error?.code ?: -1L))
            }
            cont.invokeOnCancellation { context.invalidate() }
        }

    private companion object {
        /** errSecUserCanceled. */
        const val USER_CANCELED = -128L

        /** LAError.userCancel, what a cancel at the decryption's own prompt is reported as. */
        const val LA_USER_CANCEL = -2L
    }
}

/**
 * Whether the new path's Face ID wrap may use a key that is not the Secure Enclave's: true only in the simulator's
 * build (`iosSimulatorArm64Main`), where the stand-in key is all there is; false in a phone's build (`iosArm64Main`),
 * as [simulatorQuickUnlockKey] is null there.
 */
internal expect val softwareFaceIdKeyAccepted: Boolean
