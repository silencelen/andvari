package io.silencelen.andvari.core.client.items

/**
 * The names the tests of blank-key passkey records take from the product. Only the right-hand side of an entry may be
 * replaced, by one that keeps what the entry says it MEANS; nothing else in this file changes without a written security
 * review.
 */
object PasskeyKeptTestSeam {
    /**
     * S2. Whether [why] is the item engine's own refusal of a save that would add a blank-key record or change a passkey
     * to one, made before anything is sealed into the queue or sent. Today: any [ItemFailure.NotAllowed], whatever its
     * reason.
     */
    fun isEngineRefusal(why: ItemFailure): Boolean = why is ItemFailure.NotAllowed
}
