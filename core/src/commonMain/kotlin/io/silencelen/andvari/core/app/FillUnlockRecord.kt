package io.silencelen.andvari.core.app

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/**
 * What the app hands its extensions (the iPhone's AutoFill extension and the Safari extension's native handler) so that
 * they can run quick unlock under the app's own gates and open the fill snapshot (decided on 24 November 2026: the
 * extensions get what the app of earlier versions shared, and never the session's tokens). It holds exactly these, and
 * nothing else:
 *
 * - its version [v] and its own [kind];
 * - the canonical [origin], the account [userId] and the kept session's [emailNorm] (the extension says who is signed in);
 * - quick unlock's [slot] and its [sealed] record, as the app keeps them (base64): the account's key sealed under the
 *   platform key that only a strong biometric releases;
 * - the stamp of the last use of the full master password ([stampWallMs], [stampMonotonicMs], [stampBootRefMs],
 *   [stampBootId]) and the wall clock's high water ([highWaterWallMs]);
 * - the kept policy's [offlineCacheAllowed] and when it was read ([policyFetchedAtMs]).
 *
 * No token, no device secret, no identity or signing key, no vault key, no pin, no request key and nothing derived from
 * the password is in it. The app only writes and deletes it, and never reads it: anything in the shared storage can
 * replace it, so the app's own gates and records never depend on it. The extension trusts it only as far as the
 * platform key's release: a forged record opens nothing without the person's own biometric over the real key.
 */
@Serializable
internal class FillUnlockRecord(
    val v: Int,
    val kind: String,
    val origin: String,
    val userId: String,
    val emailNorm: String,
    val slot: String,
    val sealed: String,
    val stampWallMs: Long,
    val stampMonotonicMs: Long,
    val stampBootRefMs: Long,
    val stampBootId: String?,
    val highWaterWallMs: Long,
    val offlineCacheAllowed: Boolean,
    val policyFetchedAtMs: Long,
) {
    fun encode(): ByteArray = json.encodeToString(serializer(), this).encodeToByteArray()

    companion object {
        const val VERSION = 1
        const val KIND = "andvari-fill-unlock"

        /** Strict: every key must be there, no other key may be, and the version and kind must be these. */
        private val json = Json { ignoreUnknownKeys = false; encodeDefaults = true; explicitNulls = true; isLenient = false }

        /** Null for anything that is not a record of this version and kind: an unknown shape is no record, never trusted. */
        fun decode(bytes: ByteArray): FillUnlockRecord? =
            runCatching { json.decodeFromString(serializer(), bytes.decodeToString()) }.getOrNull()
                ?.takeIf { it.v == VERSION && it.kind == KIND && it.origin.isNotEmpty() && it.userId.isNotEmpty() && it.slot.isNotEmpty() }
    }
}
