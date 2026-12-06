package io.silencelen.andvari.core.crypto.passkey

import io.silencelen.andvari.core.crypto.platformSha256

/**
 * The attested credential data of a passkey's creation (WebAuthn, "Attested Credential Data"): the authenticator's
 * AAGUID (16 bytes), the credential id (1 to 1023 bytes) and the credential's public key as a COSE_Key
 * ([CoseKey.encodeEs256]). Which AAGUID to send is the caller's: nothing here chooses one.
 */
class AttestedCredentialData(aaguid: ByteArray, credentialId: ByteArray, coseKey: ByteArray) {
    internal val aaguid: ByteArray = aaguid.copyOf()
    internal val credentialId: ByteArray = credentialId.copyOf()
    internal val coseKey: ByteArray = coseKey.copyOf()

    init {
        require(aaguid.size == 16) { "an AAGUID is 16 bytes" }
        require(credentialId.size in 1..MAX_CREDENTIAL_ID) { "a credential id is 1 to $MAX_CREDENTIAL_ID bytes" }
        require(coseKey.isNotEmpty()) { "the credential public key is missing" }
        require(CoseKey.decodeEs256(coseKey) != null) { "the credential public key is not a canonical ES256 COSE key" }
    }

    companion object {
        const val MAX_CREDENTIAL_ID = 1023
    }
}

/**
 * The authenticator data a passkey signs and returns (WebAuthn, "Authenticator Data"):
 * SHA-256(rpId) ‖ flags ‖ signCount (4 bytes, big-endian) ‖ [AttestedCredentialData] when there is one
 * (AAGUID ‖ credential id length, 2 bytes big-endian ‖ credential id ‖ COSE key).
 *
 * The flags and the count are the caller's choice and are only checked for consistency: AT set exactly when there
 * is attested data, BS only with BE, and neither the reserved bits nor ED (no extensions are written here).
 */
object AuthenticatorData {
    const val FLAG_UP = 0x01
    const val FLAG_UV = 0x04
    const val FLAG_BE = 0x08
    const val FLAG_BS = 0x10
    const val FLAG_AT = 0x40
    private const val FLAG_ED = 0x80
    private const val RESERVED = 0x02 or 0x20

    /** SHA-256 of the relying party id's UTF-8 bytes, exactly as given (no case or IDNA change is made here). */
    fun rpIdHash(rpId: String): ByteArray = platformSha256(rpId.encodeToByteArray())

    /** Throws [IllegalArgumentException] for inputs that do not fit together (see the class comment). */
    fun build(rpIdHash: ByteArray, flags: Int, signCount: Long, attested: AttestedCredentialData?): ByteArray {
        require(rpIdHash.size == 32) { "the rpId hash is 32 bytes" }
        require(flags in 0..0xFF) { "the flags are one byte" }
        require(flags and RESERVED == 0) { "a reserved flag bit is set" }
        require(flags and FLAG_ED == 0) { "no extension data is written" }
        require(flags and FLAG_BS == 0 || flags and FLAG_BE != 0) { "BS needs BE" }
        require((flags and FLAG_AT != 0) == (attested != null)) { "AT is set exactly when there is attested data" }
        require(signCount in 0..0xFFFFFFFFL) { "the count is an unsigned 32-bit number" }
        val size = 37 + if (attested == null) 0 else 18 + attested.credentialId.size + attested.coseKey.size
        val out = ByteArray(size)
        rpIdHash.copyInto(out, 0)
        out[32] = flags.toByte()
        for (i in 0 until 4) out[33 + i] = (signCount shr (24 - 8 * i)).toByte()
        if (attested != null) {
            var o = 37
            attested.aaguid.copyInto(out, o)
            o += 16
            val n = attested.credentialId.size
            out[o++] = (n shr 8).toByte()
            out[o++] = n.toByte()
            attested.credentialId.copyInto(out, o)
            o += n
            attested.coseKey.copyInto(out, o)
        }
        return out
    }
}

/**
 * The client data of a WebAuthn request, as far as an authenticator needs it. The client (the browser, the
 * operating system, or the extension) builds clientDataJSON; the authenticator hashes its exact bytes and never
 * parses or rewrites them.
 */
object ClientData {
    /** SHA-256 of the exact bytes of clientDataJSON. */
    fun hash(clientDataJson: ByteArray): ByteArray = platformSha256(clientDataJson)

    /** What an assertion signs: authenticatorData ‖ SHA-256(clientDataJSON). */
    fun signedBytes(authenticatorData: ByteArray, clientDataHash: ByteArray): ByteArray {
        require(clientDataHash.size == 32) { "the client data hash is 32 bytes" }
        require(authenticatorData.size >= 37) { "authenticator data is at least 37 bytes" }
        return authenticatorData + clientDataHash
    }
}
