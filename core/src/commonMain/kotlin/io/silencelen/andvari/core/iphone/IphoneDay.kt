package io.silencelen.andvari.core.iphone

/**
 * The day of [ms] (milliseconds since the start of 1970) as the phone's language writes it: the medium date style, in
 * the phone's language and time zone, with no time of day. Each platform writes it with its own date formatter.
 */
internal expect fun platformDay(ms: Long): String

/**
 * The date and time of [ms] (milliseconds since the start of 1970) as the phone's language writes it: the medium date
 * style and the short time style, to the minute, in the phone's language and time zone. Each platform writes it with
 * its own date formatter.
 */
internal expect fun platformDayTime(ms: Long): String

/**
 * A day for a sentence's slot, as Android's screens fill theirs: the day of [ms] where the time is known; for 0 or
 * less, which the shared code gives for a time it does not know, the words that say so, never a day of 1969 or 1970.
 */
internal fun daySlot(ms: Long): String =
    if (ms > 0) platformDay(ms) else IphoneText.ph(IphonePlaceholder.TIME_NOT_KNOWN).shown()

/**
 * A date and time for a sentence's slot, as Android's screens fill theirs: the date and time of day of [ms] where the
 * time is known; for 0 or less, which the shared code gives for a time it does not know, the words that say so, never
 * a time of 1969 or 1970.
 */
internal fun dayTimeSlot(ms: Long): String =
    if (ms > 0) platformDayTime(ms) else IphoneText.ph(IphonePlaceholder.TIME_NOT_KNOWN).shown()
