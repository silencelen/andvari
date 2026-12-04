package io.silencelen.andvari.core.app

import io.silencelen.andvari.core.client.CalendarDay
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toInstant
import kotlin.test.Test
import kotlin.test.assertEquals

/** The day of an instant in this device's time zone, as the iPhone's shared code names it. */
class DeviceDayTest {
    private fun midnight(zone: TimeZone): Long = LocalDateTime(2027, 1, 15, 0, 0).toInstant(zone).toEpochMilliseconds()

    /**
     * Attack: the day is counted in UTC, or a minute either side of midnight falls on the wrong day. In a zone west of
     * UTC and one east of it, a minute before midnight is the 14th and a minute after is the 15th, which UTC counts
     * otherwise on one side of each.
     */
    @Test
    fun theDayTurnsAtTheZonesMidnightNotAtUtcs() {
        for (id in listOf("America/Los_Angeles", "Asia/Tokyo")) {
            val zone = TimeZone.of(id)
            val at = midnight(zone)
            assertEquals("2027-01-14", deviceDay(at - 60_000, zone), "$id: a minute before")
            assertEquals("2027-01-15", deviceDay(at + 60_000, zone), "$id: a minute after")
        }
        val west = midnight(TimeZone.of("America/Los_Angeles"))
        assertEquals("2027-01-15", deviceDay(west - 60_000, TimeZone.UTC), "the bed: UTC says another day before LA midnight")
        val east = midnight(TimeZone.of("Asia/Tokyo"))
        assertEquals("2027-01-14", deviceDay(east + 60_000, TimeZone.UTC), "the bed: UTC says another day after Tokyo midnight")
    }

    /** Attack: without a zone the day is not this device's, or not written yyyy-mm-dd. */
    @Test
    fun withoutAZoneItIsThisDevicesDay() {
        for (ms in listOf(0L, 1_800_000_000_000L, 1_800_000_000_000L + 12 * 3_600_000L)) {
            val day = deviceDay(ms)
            assertEquals(CalendarDay.of(ms, TimeZone.currentSystemDefault()).toString(), day, "$ms")
            assertEquals(true, Regex("[0-9]{4}-[0-9]{2}-[0-9]{2}").matches(day), "$ms: $day")
        }
    }
}
