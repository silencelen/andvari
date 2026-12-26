package io.silencelen.andvari.core.app.content

import io.silencelen.andvari.core.app.InMemoryFillSnapshots
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * The end of a weak-password offer's save that no screen said is noted for the next opening ([UnsavedAtLock.cut]) with
 * the login's stored name, and in the record at rest by its kind alone. The account's sign-out
 * ([UnsavedAtLock.dropEditors], which [ContentStores.drop] runs for it) ends that session: the note goes, here and at
 * rest, as an editor's note does, and nothing of it is told at a later opening.
 */
class OfferEndNotedForTheNextOpeningGoesAtSignOutTest {
    private val offerEnds = setOf(LockCutKind.OFFER_SAVED, LockCutKind.OFFER_NOT_SAVED, LockCutKind.OFFER_UNKNOWN)

    /**
     * PROVES: offer ends noted for the next opening go at sign-out, in this process's holder and in its record at rest,
     * while a save the lock overtook stays noted, as before.
     */
    @Test
    fun offerEndsNotedForTheNextOpening_goAtSignOut_hereAndAtRest_andASaveTheLockOvertookStays() {
        val rest = InMemoryFillSnapshots()
        val notes = UnsavedAtLock(rest)
        notes.cut(LockCutKind.OFFER_NOT_SAVED, "Bank")
        notes.cut(LockCutKind.OFFER_SAVED, "Mail")
        notes.cut(LockCutKind.OFFER_UNKNOWN, "Shop")
        notes.save("Notes", "item-1")
        val atRestBefore = UnsavedAtLock(rest).taken()?.cuts.orEmpty().map { it.kind }.filter { it in offerEnds }
        assertEquals(3, atRestBefore.size, "bed: the record at rest holds the three offer ends before the sign-out: $atRestBefore")

        notes.dropEditors()

        val here = notes.taken()?.cuts.orEmpty().map { it.kind to it.name }
        assertEquals(listOf(LockCutKind.SAVE to "Notes"), here, "after the sign-out the holder still tells an offer end, or lost the save the lock overtook: $here")
        val atRest = UnsavedAtLock(rest).taken()?.cuts.orEmpty().map { it.kind }
        assertEquals(emptyList(), atRest.filter { it in offerEnds }, "after the sign-out the record at rest still holds an offer end: $atRest")
    }
}
