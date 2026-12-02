package io.silencelen.andvari.core.iphone

import java.text.DateFormat
import java.util.Date
import kotlin.test.Test
import kotlin.test.assertEquals

/** On the JVM and Android the day is written as the app's own dates are: the medium date style of the default locale. */
class IphoneDayJvmTest {

    /** Attack: another style, a time of day added, or another time zone than the default one. */
    @Test
    fun theDayIsTheMediumDateOfTheDefaultLocale() {
        for (t in listOf(1_764_000_000_000L, 1_600_000_000_000L, 1L)) {
            assertEquals(DateFormat.getDateInstance(DateFormat.MEDIUM).format(Date(t)), daySlot(t), "time $t")
        }
    }
}
