package io.silencelen.andvari.cli

import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/**
 * A login's passkey stays in the personal vault (spec 08): `item put` of a login holding one into any other vault is
 * refused before anything is stored. Which vault is the personal one comes from the account, never from a name.
 *
 * A passkey is a WELL-TYPED `login.passkey` record (spec 02 §3.3, the shape rule of
 * `spec/test-vectors/itemdoc-passkey.json`): an object whose `credentialId`, `rpId`, `userHandle`, `userName` and
 * `privateKey` are strings, whose `alg` and `createdAt` are integers (within 2^53, as the web reads them), and whose
 * `rpName` and `userDisplayName` are absent, null or strings. Values are never judged. Any other value there is no
 * passkey: it is an unknown key and is stored as one.
 */
internal object PasskeyBoundary {
    const val PUT_REFUSED =
        "This login has a passkey, and passkeys stay in your personal vault, so it wasn't stored. Store it in your personal vault (andvari-cli item put personal), or take login.passkey out of it first."

    private const val SAFE = 9_007_199_254_740_991.0

    /** A JSON number as written (no sign but a leading minus, no hex, no suffix): the only texts [int] reads. */
    private val NUMBER = Regex("-?(0|[1-9][0-9]*)(\\.[0-9]+)?([eE][+-]?[0-9]+)?")

    private fun str(e: JsonElement?): Boolean = e is JsonPrimitive && e.isString

    private fun optStr(e: JsonElement?): Boolean = e == null || e is JsonNull || str(e)

    /**
     * Whether [e] is an integer as the web reads it: the JSON number's value as a double (so `-7.0` and `-7e0` are -7)
     * is a whole number within 2^53 - 1 either way, the rule of `Number.isSafeInteger`. The shared engine reads only a
     * number written without a fraction or an exponent as an integer, so this counts more records as passkeys than the
     * engine does: more are kept in the personal vault, the safe side.
     */
    private fun int(e: JsonElement?): Boolean {
        if (e !is JsonPrimitive || e.isString || e is JsonNull) return false
        if (!NUMBER.matches(e.content)) return false
        val n = e.content.toDoubleOrNull() ?: return false
        return n.isFinite() && n == kotlin.math.floor(n) && n in -SAFE..SAFE
    }

    /**
     * Whether [doc]'s `login.passkey` is a well-typed record. The item's type is not asked: any item may hold a `login`,
     * and the shared engine reads a record there on every type, so this does too.
     */
    fun holdsPasskey(doc: JsonObject): Boolean {
        val p = (doc["login"] as? JsonObject)?.get("passkey") as? JsonObject ?: return false
        return listOf("credentialId", "rpId", "userHandle", "userName", "privateKey").all { str(p[it]) } &&
            int(p["alg"]) && int(p["createdAt"]) &&
            optStr(p["rpName"]) && optStr(p["userDisplayName"])
    }
}
