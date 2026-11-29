package io.silencelen.andvari.core.client

import kotlinx.datetime.Instant
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toLocalDateTime

/**
 * The calendar day of a time in a time zone, for every time a caller can hand in. A time can come from the server, from a
 * file or from another device, and the platforms' calendars hold different spans of years: Kotlin/Native's ends near the
 * year 1000000 and throws past it, where the JVM's goes on. So the milliseconds are first held to [FIRST_MS] .. [LAST_MS],
 * the years 1 to 9999 in UTC, which every platform's calendar holds with room to spare for any zone's offset; a time
 * beyond either end is named by that end's day, alike on every platform. The shared code turns an instant into a
 * calendar date only here.
 */
object CalendarDay {
    /** 0001-01-01T00:00:00.000Z, the first millisecond a day is named for. */
    const val FIRST_MS: Long = -62_135_596_800_000L

    /** 9999-12-31T23:59:59.999Z, the last millisecond a day is named for. */
    const val LAST_MS: Long = 253_402_300_799_999L

    /** [ms] held to [FIRST_MS] .. [LAST_MS]. */
    fun held(ms: Long): Long = ms.coerceIn(FIRST_MS, LAST_MS)

    /** The day of [ms] in [zone], for every [ms] and every zone; it never throws. */
    fun of(ms: Long, zone: TimeZone): LocalDate = Instant.fromEpochMilliseconds(held(ms)).toLocalDateTime(zone).date
}
