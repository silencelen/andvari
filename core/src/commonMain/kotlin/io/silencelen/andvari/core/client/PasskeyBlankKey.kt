package io.silencelen.andvari.core.client

/**
 * A passkey record whose private key is a blank text (empty, white space, or padding with nothing before it) cannot
 * sign. It is no passkey on every read: never offered, never handed out for a signature, never in the way of a record
 * of the same credential id that has its key. A save never adds one and never changes a passkey into one; a save of a
 * login that already holds one drops it, so the login can always be saved. A record with no key at all or a null key
 * is no passkey by the shape rule already and travels as written.
 */
object PasskeyBlankKey {
    private val BLANK = setOf("", " ", "\t\n", "\u00A0", "=", "==")

    /** Whether [key] is a blank text that cannot sign. */
    fun isBlank(key: String): Boolean = key in BLANK

    /** Whether [record] is a typed record whose private key is blank. */
    fun isDead(record: PasskeyRecord?): Boolean = record != null && isBlank(record.privateKey)

    /**
     * Whether [doc] is a whole document whose login holds a dead record. A closed form ([ItemClosed]) leaves every key
     * out, so its record is never read as dead here.
     */
    fun holdsDead(doc: ItemDoc): Boolean = !ItemClosed.isClosed(doc) && isDead(doc.login?.passkey)

    /**
     * [doc] as an outgoing seal sends it: without a dead record it holds, every other field kept; otherwise as it is, a
     * closed form included. Never refuses and never throws: every push drops a stored dead record, whatever its road.
     */
    fun withoutDead(doc: ItemDoc): ItemDoc = if (holdsDead(doc)) doc.copy(login = doc.login?.copy(passkey = null)) else doc

    /**
     * The document a save writes for [doc] over [stored] (the item as it is held now, null for a new item): [doc] as it
     * is, or without a dead record that [stored] already holds. Null when the save would add a dead record or change a
     * passkey into one: such a save is refused.
     */
    fun ruled(doc: ItemDoc, stored: ItemDoc?): ItemDoc? {
        val login = doc.login ?: return doc
        if (!isDead(login.passkey)) return doc
        if (!isDead(stored?.login?.passkey)) return null
        return doc.copy(login = login.copy(passkey = null))
    }
}
