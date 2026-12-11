package io.silencelen.andvari.core.client.items

import io.silencelen.andvari.core.client.ItemDoc
import io.silencelen.andvari.core.client.PasskeyBlankKey

/**
 * What a copy or a move between two vaults does with a login's typed passkey record (spec 08 §10), the one rule every
 * road between vaults applies: the item engine's plan and copy leg, and the fake content's. Each vault's kind is its
 * type (personal or not), never its name. A kept value under `login.passkey` that is no typed record is no record here
 * and travels as any unknown key.
 */
internal enum class PasskeyBorder {
    /** The document goes as it is: no typed record, or both vaults of one kind (two shared vaults keep it, never offered). */
    CARRY,

    /** From a shared vault into the personal one: the copy is written without the record; everything else goes. */
    DROP,

    /** Out of the personal vault into any other: refused before anything is written. */
    REFUSE;

    companion object {
        // A record that cannot sign ([PasskeyBlankKey]) is no passkey here: such a login crosses like one without, and the
        // push leaves the record out. A closed form's record is never read as one (its key is left out, not blank).
        fun of(doc: ItemDoc, fromPersonal: Boolean, toPersonal: Boolean): PasskeyBorder = when {
            doc.login?.passkey == null || PasskeyBlankKey.holdsDead(doc) || fromPersonal == toPersonal -> CARRY
            fromPersonal -> REFUSE
            else -> DROP
        }

        /** The refusal for [REFUSE]: a move's, or a copy's. */
        fun refusal(deleteSource: Boolean): ItemRefusal = if (deleteSource) ItemRefusal.PASSKEY_STAYS_MOVE else ItemRefusal.PASSKEY_STAYS_COPY

        /** [doc] as it crosses with [border]; null for [REFUSE], which writes nothing. */
        fun crossed(doc: ItemDoc, border: PasskeyBorder): ItemDoc? = when (border) {
            CARRY -> doc
            DROP -> doc.copy(login = doc.login?.copy(passkey = null))
            REFUSE -> null
        }
    }
}
