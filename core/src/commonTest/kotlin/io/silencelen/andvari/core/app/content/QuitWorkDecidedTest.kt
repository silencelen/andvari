package io.silencelen.andvari.core.app.content

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Every kind of unsent work on the one work list ([ContentStores.WORK_RECORDS]) is decided for the quit's question:
 * either the quit counts it, or it is named in the quit's exceptions ([ContentStores.QUIT_NOT_COUNTED]) with why. A kind
 * added to the list without that decision fails here.
 */
class QuitWorkDecidedTest {
    /** The kinds the quit counts, as decided: the quit's question has a count for each of them. */
    private val counted = setOf(ContentStores.KEPT_SAVES, ContentStores.MOVES, ContentStores.RESTORES, ContentStores.OFFER_SENDS)

    @Test fun everyKindOfTheWorkListIsCountedByTheQuitOrNamedInItsExceptions() {
        for (kind in ContentStores.WORK_RECORDS) {
            val decided = listOf(kind in counted, kind in ContentStores.QUIT_NOT_COUNTED).count { it }
            assertEquals(1, decided, "$kind: counted by the quit or named in its exceptions, exactly one of the two")
        }
        assertTrue(ContentStores.WORK_RECORDS.containsAll(counted), "every kind the quit counts is on the work list")
        assertEquals(counted, ContentStores.QUIT_WORK.toSet(), "the quit's kinds are the work list less its exceptions")
    }

    @Test fun everyExceptionIsOnTheWorkListAndSaysWhy() {
        for ((kind, why) in ContentStores.QUIT_NOT_COUNTED) {
            assertTrue(kind in ContentStores.WORK_RECORDS, "$kind: an exception names a kind of the work list")
            assertTrue(why.isNotBlank(), "$kind: an exception says why the quit does not count it")
        }
    }
}
