package io.silencelen.andvari.core.iphone

import platform.Foundation.*

/** Foundation's date formatter: the medium date style, no time style, the phone's current locale and time zone. */
internal actual fun platformDay(ms: Long): String {
    val formatter = NSDateFormatter()
    formatter.dateStyle = NSDateFormatterMediumStyle
    formatter.timeStyle = NSDateFormatterNoStyle
    formatter.locale = NSLocale.currentLocale
    formatter.timeZone = NSTimeZone.localTimeZone
    return formatter.stringFromDate(NSDate.dateWithTimeIntervalSince1970(ms / 1000.0))
}

/** Foundation's date formatter: the medium date style and the short time style, the phone's current locale and time zone. */
internal actual fun platformDayTime(ms: Long): String {
    val formatter = NSDateFormatter()
    formatter.dateStyle = NSDateFormatterMediumStyle
    formatter.timeStyle = NSDateFormatterShortStyle
    formatter.locale = NSLocale.currentLocale
    formatter.timeZone = NSTimeZone.localTimeZone
    return formatter.stringFromDate(NSDate.dateWithTimeIntervalSince1970(ms / 1000.0))
}
