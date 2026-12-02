package io.silencelen.andvari.core.iphone

import java.text.DateFormat
import java.util.Date

internal actual fun platformDay(ms: Long): String = DateFormat.getDateInstance(DateFormat.MEDIUM).format(Date(ms))

internal actual fun platformDayTime(ms: Long): String = DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT).format(Date(ms))
