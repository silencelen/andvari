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
 * passkey: it is an unknown key and is stored as one, but over an item that holds a record, in any vault, which keeps
 * its record ([notHeld]).
 */
internal object PasskeyBoundary {
    const val PUT_REFUSED =
        "This login has a passkey, and passkeys stay in your personal vault, so it wasn't stored. Store it in your personal vault (andvari-cli item put personal), or take login.passkey out of it first."

    /** `item put personal` left out a passkey the put brought ([notHeld], not [kept]): `{0}` the passkey's site id. */
    const val PUT_LEFT_OUT = "The passkey for {0} wasn't saved: andvari keeps a passkey only when it makes it itself, at the site's request. The rest of the item was saved."

    /** `item put` kept the record the item holds, as the put brought no other passkey ([kept]): `{0}` its site id. */
    const val PUT_KEPT = "The item keeps its passkey for {0}, unchanged."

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

    /** The record [held] (an item's document as the vault holds it) holds under `login.passkey`, or null when it holds none. */
    private fun recordOf(held: JsonObject?): JsonObject? =
        if (held != null && holdsPasskey(held)) (held["login"] as JsonObject)["passkey"] as JsonObject else null

    /**
     * `item put` (spec 08 §10; into the personal vault as a copy from a shared vault into the personal one): the site id
     * to name when what [doc] holds under `login.passkey` is not stored there, the item keeping what it holds
     * ([keepingHeld]); null when there is nothing to leave out. [held] is the item's document as the vault holds it now
     * (null for a new item).
     *
     * When the item holds a record, in any vault, anything else under `login.passkey` is left out and the record stays,
     * byte for byte: another record (the site id it names), or a record with a part missing or of the wrong type, another
     * value, null, or no value at all (the site id of the item's own record). The tool has no command that takes a record
     * off an item. Otherwise, a record ([holdsPasskey]) the item does not hold is left out (its site id); null for the
     * very record the item holds, put back after an edit, and for a value that is no record. (Into a shared vault a put
     * that brings a record is refused before: [PUT_REFUSED].)
     */
    fun notHeld(doc: JsonObject, held: JsonObject?): String? {
        val given = (doc["login"] as? JsonObject)?.get("passkey")
        val own = recordOf(held)
        if (own != null) {
            if (given == own) return null
            val site = if (holdsPasskey(doc)) given as JsonObject else own
            return (site["rpId"] as JsonPrimitive).content
        }
        if (!holdsPasskey(doc)) return null
        val p = given as JsonObject
        val kept = (held?.get("login") as? JsonObject)?.get("passkey")
        if (kept != null && kept == p) return null
        return (p["rpId"] as JsonPrimitive).content
    }

    /**
     * Whether what [notHeld] left out kept the item's own record ([held]) as the put brought no other passkey: no value,
     * null, another value, a record with a part missing or of the wrong type, or the item's own record written another way
     * or with an extra part ([sameRecord]). The line is then [PUT_KEPT]. False when the item holds no record, and when
     * [doc] brings a different well-typed record, which is left out with [PUT_LEFT_OUT].
     */
    fun kept(doc: JsonObject, held: JsonObject?): Boolean {
        val own = recordOf(held) ?: return false
        if (!holdsPasskey(doc)) return true
        return sameRecord((doc["login"] as JsonObject)["passkey"] as JsonObject, own)
    }

    /**
     * Whether the well-typed records [a] and [b] are one record: the same texts, the same numbers however they are
     * written (1764979200000 and 1.7649792E12 alike), and the same names, an absent name and a null one alike. A part
     * that is none of a record's is not asked.
     */
    private fun sameRecord(a: JsonObject, b: JsonObject): Boolean =
        listOf("credentialId", "rpId", "userHandle", "userName", "privateKey").all { (a[it] as JsonPrimitive).content == (b[it] as JsonPrimitive).content } &&
            listOf("alg", "createdAt").all { (a[it] as JsonPrimitive).content.toDouble() == (b[it] as JsonPrimitive).content.toDouble() } &&
            listOf("rpName", "userDisplayName").all { name(a[it]) == name(b[it]) }

    /** A record's optional name: its text, or null when it is absent or null. */
    private fun name(e: JsonElement?): String? = (e as? JsonPrimitive)?.takeIf { it !is JsonNull }?.content

    /**
     * Whether [doc] has a `login` that is no object (a text, a number, null) while the item ([held], in any vault) holds a
     * record: `item put` refuses it as a bad item, as it refuses any `login` that is no object, so that the item's login
     * is never stored without its fields.
     */
    fun loginNoObject(doc: JsonObject, held: JsonObject?): Boolean =
        recordOf(held) != null && "login" in doc && doc["login"] !is JsonObject

    /** [doc] without its `login.passkey`: everything else as given. */
    fun withoutPasskey(doc: JsonObject): JsonObject {
        val login = doc["login"] as? JsonObject ?: return doc
        return JsonObject(doc + ("login" to JsonObject(login - "passkey")))
    }

    /**
     * What is stored for [doc] when [notHeld] left out what it holds under `login.passkey`: everything else as given, and
     * under `login.passkey` the value the item holds there now ([held], the item's document as the vault holds it; null
     * for a new item), unchanged, or nothing when it holds none. Nothing put under `login.passkey` takes the place of the
     * item's own record: another record (a changed display name or site name, a number written another way), a record
     * with a part missing or of the wrong type, another value, null, or no value at all. (A `login` that is no object over
     * an item that holds a record is refused before: [loginNoObject].) The person's private key stays byte for byte.
     */
    fun keepingHeld(doc: JsonObject, held: JsonObject?): JsonObject {
        val own = recordOf(held)
        if (own != null) {
            val login = doc["login"] as? JsonObject ?: JsonObject(emptyMap())
            return JsonObject(doc + ("login" to JsonObject(login + ("passkey" to own))))
        }
        val kept = (held?.get("login") as? JsonObject)?.get("passkey")
        if (kept == null || kept is JsonNull) return withoutPasskey(doc)
        val login = doc["login"] as? JsonObject ?: return doc
        return JsonObject(doc + ("login" to JsonObject(login + ("passkey" to kept))))
    }
}
