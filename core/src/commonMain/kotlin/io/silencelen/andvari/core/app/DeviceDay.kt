package io.silencelen.andvari.core.app

import io.silencelen.andvari.core.client.CalendarDay
import kotlinx.datetime.TimeZone

/**
 * The calendar day of [ms] (milliseconds since the start of 1970) in [zone], this device's time zone unless one is
 * given, written yyyy-mm-dd as an export file's name writes it. The iPhone's shared code names its day through this, so
 * that it reads no time zone of its own.
 */
internal fun deviceDay(ms: Long, zone: TimeZone = TimeZone.currentSystemDefault()): String = CalendarDay.of(ms, zone).toString()
