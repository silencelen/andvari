package io.silencelen.andvari.core.iphone

import io.silencelen.andvari.core.app.fake.FakeScene
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toInstant
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull

/** The date on the recovery kit's printed page, under a fixed clock and a fixed time zone of the device. */
class IphoneKitPrintDayTest {
    /** The page the reveal's print press makes for a kit made at [at], with the device's zone set to [zoneId]. */
    private fun dateLine(at: Long, zoneId: String): String {
        val before = java.util.TimeZone.getDefault()
        java.util.TimeZone.setDefault(java.util.TimeZone.getTimeZone(zoneId))
        try {
            val b = KitBed(FakeScene.KIT_REVEAL)
            b.fake.nowMs = at
            val screens = IphoneScreens(b.m, b.crashes.scope, {})
            val all = ArrayList<IphoneRow>().also { out -> IphoneForm.walk(screens.rows.rows) { out += it } }
            val press = assertIs<IphoneRow.Press>(all.single { it.id == IphoneKitRows.ENTRY + "print" }, "the bed: the print press")
            val page = assertNotNull(press.tap.page(), "the bed: a page")
            assertEquals(at, b.m.kitHold.madeAtMs, "the bed: the kit was made at the fixed moment")
            b.crashes.none()
            return page.lines[4]
        } finally {
            java.util.TimeZone.setDefault(before)
        }
    }

    private fun said(day: String): String = IphoneSentences.kitMadeOn(day).shown()

    /**
     * Attack: the page counts the day in UTC, or in any zone but the device's. A minute before and a minute after
     * midnight on the device, in a zone west of UTC and one east of it: a page counted in UTC says the wrong day on one
     * side of each midnight.
     */
    @Test
    fun theDateIsTheDevicesDayEitherSideOfMidnight() {
        for (id in listOf("America/Los_Angeles", "Asia/Tokyo")) {
            val midnight = LocalDateTime(2027, 1, 15, 0, 0).toInstant(TimeZone.of(id)).toEpochMilliseconds()
            assertEquals(said("2027-01-14"), dateLine(midnight - 60_000, id), "$id: a minute before midnight")
            assertEquals(said("2027-01-15"), dateLine(midnight + 60_000, id), "$id: a minute after midnight")
        }
    }
}
