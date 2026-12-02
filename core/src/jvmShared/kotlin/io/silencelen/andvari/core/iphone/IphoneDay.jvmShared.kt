package io.silencelen.andvari.core.iphone

import java.text.DateFormat
import java.util.Date

internal actual fun platformDay(ms: Long): String = DateFormat.getDateInstance(DateFormat.MEDIUM).format(Date(ms))
