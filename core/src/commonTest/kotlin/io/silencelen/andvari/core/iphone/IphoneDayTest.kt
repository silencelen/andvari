package io.silencelen.andvari.core.iphone

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

/** A day put into a sentence's slot: the platform's medium date, or the words for a time not known. */
class IphoneDayTest {

    private companion object {
        /** A day in late 2025 in every time zone but the farthest ones: only its year is asserted. */
        const val LATE_2025 = 1_764_000_000_000L
        const val DAY_MS = 86_400_000L
    }

    private fun notKnown(): String = IphoneText.ph(IphonePlaceholder.TIME_NOT_KNOWN).shown()

    /** Attack: an empty day, a year lost, a placeholder in place of a date, a time of day in it. */
    @Test
    fun aKnownTimeGivesItsDayWithNoTimeOfDay() {
        val day = daySlot(LATE_2025)
        assertTrue(day.isNotBlank(), "not empty")
        assertTrue("2025" in day, "the year: $day")
        assertFalse("⟦" in day, "no placeholder: $day")
        assertFalse(":" in day, "no time of day: $day")
        assertEquals(platformDay(LATE_2025), day, "the platform's day")
    }

    /** Attack: one fixed day for every time. */
    @Test
    fun timesFortyDaysApartGiveDifferentDays() {
        for (t in listOf(LATE_2025, 1_600_000_000_000L, 1_000_000_000_000L)) {
            assertNotEquals(daySlot(t), daySlot(t + 40 * DAY_MS), "40 days after $t")
        }
    }

    /** Attack: a time of 0 or below handed to the platform, which writes a day of 1969 or 1970. */
    @Test
    fun zeroAndBelowGiveTheWordsForATimeNotKnown() {
        for (t in listOf(0L, -1L, -DAY_MS, Long.MIN_VALUE)) {
            val day = daySlot(t)
            assertEquals(notKnown(), day, "time $t")
            assertFalse("1969" in day || "1970" in day, "time $t: no day of 1969 or 1970")
        }
    }
}
