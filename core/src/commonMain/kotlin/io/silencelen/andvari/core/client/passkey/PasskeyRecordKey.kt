package io.silencelen.andvari.core.client.passkey

import io.silencelen.andvari.core.client.PasskeyRecord
import io.silencelen.andvari.core.crypto.Bytes
import io.silencelen.andvari.core.crypto.P256

/** The longest credential id WebAuthn allows, in bytes. */
private const val CREDENTIAL_ID_MAX_BYTES = 1023

/** A user handle's bounds, in bytes (spec 02 §3.3). */
private const val USER_HANDLE_MAX_BYTES = 64

/** COSE ES256, the only algorithm a passkey is used with (spec 08 §1). */
private const val ALG_ES256 = -7L

/**
 * This vault record as the authenticator's value ([PasskeyAuthenticator]), or null where the authenticator cannot use
 * it: the credential id, the user handle or the private key not strict base64url, a credential id that is empty or
 * longer than 1023 bytes, a user handle that is not 1 to 64 bytes, an algorithm other than ES256 (-7), or a key that
 * does not parse as this pair. The record itself stays as it is (spec 02 §3.3: values are not judged when read); null
 * only means this client does not offer or sign with it. Never throws. The decoded key bytes are wiped here; the
 * caller wipes the answer ([PasskeyKeyRecord.wipe]) once it has used it.
 */
fun PasskeyRecord.toKeyRecord(): PasskeyKeyRecord? {
    if (alg != ALG_ES256) return null
    val id = Bytes.fromB64Canonical(credentialId) ?: return null
    if (id.isEmpty() || id.size > CREDENTIAL_ID_MAX_BYTES) return null
    val handle = Bytes.fromB64Canonical(userHandle) ?: return null
    if (handle.isEmpty() || handle.size > USER_HANDLE_MAX_BYTES) return null
    val pkcs8 = Bytes.fromB64Canonical(privateKey) ?: return null
    try {
        val probe = pkcs8.copyOf()
        val parsed = try {
            runCatching { P256.fromPkcs8(probe) }.getOrNull()
        } finally {
            probe.fill(0)
        }
        val key = parsed ?: return null
        key.wipe()
        return PasskeyKeyRecord(id, rpId, handle, pkcs8, alg)
    } finally {
        pkcs8.fill(0)
    }
}
