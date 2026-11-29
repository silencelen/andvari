package io.silencelen.andvari.core.app.content

import io.silencelen.andvari.core.client.CalendarDay
import io.silencelen.andvari.core.client.LifecycleNoticeCopy
import io.silencelen.andvari.core.client.items.ItemNotice
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlinx.datetime.UtcOffset
import kotlinx.datetime.asTimeZone
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * The day a line names for a time that is handed in (by the server, a file or another device), whatever the time is.
 * Kotlin/Native's calendar holds fewer years than the JVM's and throws past its end, so a far time is held to the
 * years 1 to 9999 before it is named: a time beyond either end names that end's day, on every platform alike.
 */
class FarTimeDayTest {
    private val utc = TimeZone.UTC
    private val east = UtcOffset(hours = 14).asTimeZone()
    private val west = UtcOffset(hours = -12).asTimeZone()
    private val zones = listOf(utc, east, west)

    /** 0001-01-01T00:00:00.000Z and 9999-12-31T23:59:59.999Z: the first and last millisecond a day is named for. */
    private val first = -62_135_596_800_000L
    private val last = 253_402_300_799_999L

    /** The first milliseconds of the years 999999, 1000000 and -1000000. */
    private val year999999 = 31_494_753_244_800_000L
    private val year1000000 = 31_494_784_780_800_000L
    private val yearMinus1000000 = -31_619_119_219_200_000L

    private val beyondTheLast = listOf(Long.MAX_VALUE, last + 1, year999999, year1000000)
    private val beforeTheFirst = listOf(Long.MIN_VALUE, first - 1, yearMinus1000000)

    // ---- a: the day of every time, in UTC, +14:00 and -12:00 ----

    @Test fun theLongestTimeNamesTheLastDayInEveryZone() {
        assertEquals("December 31", ContentCopy.day(Long.MAX_VALUE, utc))
        assertEquals("January 1", ContentCopy.day(Long.MAX_VALUE, east))
        assertEquals("December 31", ContentCopy.day(Long.MAX_VALUE, west))
    }

    @Test fun aTimeBeyondTheLastNamesTheLastDay() {
        for (zone in zones) for (ms in beyondTheLast) assertEquals(ContentCopy.day(last, zone), ContentCopy.day(ms, zone), "$ms in $zone")
        assertEquals(listOf("December 31", "January 1", "December 31"), zones.map { ContentCopy.day(last, it) })
    }

    @Test fun aTimeBeforeTheFirstNamesTheFirstDay() {
        for (zone in zones) for (ms in beforeTheFirst) assertEquals(ContentCopy.day(first, zone), ContentCopy.day(ms, zone), "$ms in $zone")
        assertEquals(listOf("January 1", "January 1", "December 31"), zones.map { ContentCopy.day(first, it) })
    }

    @Test fun theTotalDayHoldsEveryTimeToTheYearsOneTo9999() {
        assertEquals(first, CalendarDay.FIRST_MS)
        assertEquals(last, CalendarDay.LAST_MS)
        for (ms in beyondTheLast) assertEquals(last, CalendarDay.held(ms))
        for (ms in beforeTheFirst) assertEquals(first, CalendarDay.held(ms))
        assertEquals(listOf(LocalDate(9999, 12, 31), LocalDate(10000, 1, 1), LocalDate(9999, 12, 31)), zones.map { CalendarDay.of(Long.MAX_VALUE, it) })
        assertEquals(listOf(LocalDate(1, 1, 1), LocalDate(1, 1, 1), LocalDate(0, 12, 31)), zones.map { CalendarDay.of(Long.MIN_VALUE, it) })
        assertEquals(LocalDate(2024, 2, 29), CalendarDay.of(1_709_208_000_000L, utc))
    }

    @Test fun theEpochAndTheMillisecondBeforeIt() {
        assertEquals(listOf("January 1", "January 1", "December 31"), zones.map { ContentCopy.day(0, it) })
        assertEquals(listOf("December 31", "January 1", "December 31"), zones.map { ContentCopy.day(-1, it) })
    }

    @Test fun eachEndAndTheMillisecondInsideIt() {
        assertEquals(listOf("December 31", "January 1", "December 31"), zones.map { ContentCopy.day(last - 1, it) })
        assertEquals(listOf("January 1", "January 1", "December 31"), zones.map { ContentCopy.day(first + 1, it) })
    }

    @Test fun theNoticesDayOfTheLongestTimeIsTheLastDay() {
        assertEquals("December 31", LifecycleNoticeCopy.englishDay(Long.MAX_VALUE))
        for (ms in beyondTheLast) assertEquals("December 31", LifecycleNoticeCopy.englishDay(ms), "$ms")
        assertEquals("soon", LifecycleNoticeCopy.englishDay(Long.MIN_VALUE))
    }

    // ---- b: inside the range the days are the ones named before ----

    @Test fun ordinaryDaysAndLeapDays() {
        assertEquals(listOf("November 19", "November 20", "November 18"), zones.map { ContentCopy.day(1_795_082_400_000L, it) })
        assertEquals(listOf("February 29", "March 1", "February 29"), zones.map { ContentCopy.day(1_709_208_000_000L, it) })
        assertEquals(listOf("February 29", "February 29", "February 28"), zones.map { ContentCopy.day(951_782_400_000L, it) })
        assertEquals("November 19", LifecycleNoticeCopy.englishDay(1_795_082_400_000L))
    }

    @Test fun theFirstAndLastMillisecondOfADayInAnOffsetThatCrossesMidnight() {
        // July 1 2026 in +14:00 runs from June 30 10:00 UTC; in -12:00 from July 1 12:00 UTC.
        val eastStart = 1_782_813_600_000L
        val eastEnd = 1_782_899_999_999L
        assertEquals(listOf("June 30", "July 1", "July 1", "July 2"), listOf(eastStart - 1, eastStart, eastEnd, eastEnd + 1).map { ContentCopy.day(it, east) })
        val westStart = 1_782_907_200_000L
        val westEnd = 1_782_993_599_999L
        assertEquals(listOf("June 30", "July 1", "July 1", "July 2"), listOf(westStart - 1, westStart, westEnd, westEnd + 1).map { ContentCopy.day(it, west) })
    }

    // ---- c: the holding area's line for a far time is the line for the range's end ----

    @Test fun theHeldLineOfAFarTimeIsTheLineOfTheEnd() {
        val reasons = listOf(ItemNotice.DELETED, ItemNotice.PURGED, ItemNotice.LEFT, "removed")
        val far = beyondTheLast.map { it to last } + beforeTheFirst.map { it to first }
        var lines = 0
        for ((ms, end) in far) for (zone in zones) for (reason in reasons) for (owned in listOf(false, true))
            for (declined in listOf(false, true)) for (again in listOf(false, true)) {
                val line = ContentCopy.heldLine(reason, ms, owned, again, "Family", zone, declined)
                assertEquals(ContentCopy.heldLine(reason, end, owned, again, "Family", zone, declined), line, "$reason $ms $zone owned=$owned again=$again declined=$declined")
                lines++
            }
        assertEquals(far.size * zones.size * reasons.size * 8, lines)
    }
}
