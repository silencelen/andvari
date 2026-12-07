package io.silencelen.andvari.app.passkey

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import java.util.Base64

/**
 * The parts of a sign-in request (WebAuthn PublicKeyCredentialRequestOptions as JSON) that andvari acts on, read
 * strictly: a request that is not this shape is not answered at all.
 */
internal class PasskeyGetJson private constructor(
    val rpId: String,
    challenge: ByteArray,
    allowCredentials: List<ByteArray>,
    /** "required", "preferred", "discouraged", or null when the request does not say. */
    val userVerification: String?,
    /**
     * True when the site sent an allow list that is not empty but holds no entry of a type andvari knows: no passkey
     * of andvari's is on it, so nothing is offered and no pick is answered. An absent or empty list is the
     * discoverable case instead.
     */
    val offersNothing: Boolean,
) {
    private val challengeBytes = challenge.copyOf()
    private val allow = allowCredentials.map { it.copyOf() }

    val challenge: ByteArray get() = challengeBytes.copyOf()
    val allowCredentials: List<ByteArray> get() = allow.map { it.copyOf() }

    /**
     * False when the request [offersNothing]; else true when the request names no credential, or names [credentialId]
     * (base64url) among its public keys.
     */
    fun allows(credentialId: String): Boolean {
        if (offersNothing) return false
        if (allow.isEmpty()) return true
        val id = b64url(credentialId) ?: return false
        return allow.any { it.contentEquals(id) }
    }

    companion object {
        private val B64URL = Regex("^[A-Za-z0-9_-]+$")

        /** Unpadded base64url, canonical (it encodes back to the same text), not empty; null for anything else. */
        fun b64url(s: String): ByteArray? {
            if (!B64URL.matches(s) || s.length % 4 == 1) return null
            val bytes = try {
                Base64.getUrlDecoder().decode(s)
            } catch (e: IllegalArgumentException) {
                return null
            }
            return bytes.takeIf { Base64.getUrlEncoder().withoutPadding().encodeToString(it) == s }
        }

        /**
         * The request, or null when it is not a JSON object with a base64url `challenge`, an `rpId` that is a host
         * name andvari would sign for ([CallerOrigin.validRpId]), an `allowCredentials` that is absent or a list of
         * objects with a string `type` and, for each `public-key` one, a base64url `id`, and a `userVerification` that
         * is absent or a string. Entries of other types are left out, as WebAuthn says; a list that held only such
         * entries [offersNothing].
         */
        fun parse(json: String?): PasskeyGetJson? = try {
            val o = Json.parseToJsonElement(json ?: return null) as? JsonObject ?: return null
            val challenge = o.string("challenge")?.let(::b64url) ?: return null
            val rpId = o.string("rpId") ?: return null
            if (!CallerOrigin.validRpId(rpId)) return null
            var sent = 0
            val allow = when (val a = o["allowCredentials"]) {
                null, JsonNull -> emptyList()
                is JsonArray -> a.map { e ->
                    val entry = e as? JsonObject ?: return null
                    val type = entry.string("type") ?: return null
                    if (type != "public-key") null else entry.string("id")?.let(::b64url) ?: return null
                }.also { sent = it.size }.filterNotNull()
                else -> return null
            }
            val uv = when (val u = o["userVerification"]) {
                null, JsonNull -> null
                else -> (u as? JsonPrimitive)?.takeIf { it.isString }?.content ?: return null
            }
            PasskeyGetJson(rpId, challenge, allow, uv, offersNothing = sent > 0 && allow.isEmpty())
        } catch (e: Exception) {
            null
        }

        private fun JsonObject.string(key: String): String? = (this[key] as? JsonPrimitive)?.takeIf { it.isString }?.content
    }
}
