package io.silencelen.andvari.core.client.passkey

import io.silencelen.andvari.core.crypto.Bytes
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject

/**
 * The response JSON a platform hands back to the browser or app: on Android, the registrationResponseJson of
 * CreatePublicKeyCredentialResponse and the authenticationResponseJson of a PublicKeyCredential in
 * GetCredentialResponse. The members are those of W3C WebAuthn Level 3 RegistrationResponseJSON and
 * AuthenticationResponseJSON, written in their IDL order, compact, binary values as base64url without padding.
 * [clientDataJson] is the exact client data JSON the request's hash was taken of (the caller's: the platform builds
 * it, or passes the placeholder its browser rules ask for).
 *
 * Nothing here checks [clientDataJson] against the hash that was signed: the platform passes the matching bytes. A
 * caller that passes other bytes gets a response the relying party refuses (it hashes the JSON it receives), a
 * failed sign-in, not a forged one.
 */
object PasskeyResponseJson {
    private const val PUBLIC_KEY = "public-key"
    private const val PLATFORM = "platform"

    /** The answer to a creation: transports internal and hybrid, the SPKI public key, alg -7, credProps rk true. */
    fun registration(created: PasskeyCreateOutcome.Created, clientDataJson: ByteArray): String {
        val id = Bytes.toB64(created.record.credentialId)
        return buildJsonObject {
            put("id", id)
            put("rawId", id)
            putJsonObject("response") {
                put("clientDataJSON", Bytes.toB64(clientDataJson))
                put("authenticatorData", Bytes.toB64(created.authenticatorData))
                putJsonArray("transports") {
                    add("internal")
                    add("hybrid")
                }
                put("publicKey", Bytes.toB64(created.publicKeySpki()))
                put("publicKeyAlgorithm", PasskeyAuthenticator.ALG_ES256)
                put("attestationObject", Bytes.toB64(created.attestationObject))
            }
            put("authenticatorAttachment", PLATFORM)
            putJsonObject("clientExtensionResults") {
                putJsonObject("credProps") { put("rk", true) }
            }
            put("type", PUBLIC_KEY)
        }.toString()
    }

    /** The answer to a sign-in: the user handle is always given (every passkey here is discoverable). */
    fun authentication(signed: PasskeyGetOutcome.Signed, clientDataJson: ByteArray): String {
        val id = Bytes.toB64(signed.credentialId)
        return buildJsonObject {
            put("id", id)
            put("rawId", id)
            putJsonObject("response") {
                put("clientDataJSON", Bytes.toB64(clientDataJson))
                put("authenticatorData", Bytes.toB64(signed.authenticatorData))
                put("signature", Bytes.toB64(signed.signature))
                put("userHandle", Bytes.toB64(signed.userHandle))
            }
            put("authenticatorAttachment", PLATFORM)
            put("clientExtensionResults", JsonObject(emptyMap()))
            put("type", PUBLIC_KEY)
        }.toString()
    }
}
