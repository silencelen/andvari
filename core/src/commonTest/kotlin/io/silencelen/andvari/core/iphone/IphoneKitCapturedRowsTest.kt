package io.silencelen.andvari.core.iphone

import io.silencelen.andvari.core.app.EntryScreen
import io.silencelen.andvari.core.app.fake.FakeScene
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * While the phone's screen is captured (recorded, mirrored or shown over AirPlay), the shared code does not build the
 * kit at all: the reveal's rows hold no code row (the groups) and no picture row (the QR), and no press that prints the
 * kit (the print panel's preview draws the kit's page); they hold the line that stands in the kit's place, word for
 * word. The state goes into the rows themselves: nothing of the kit is handed to the phone to be covered over there.
 * When the capture ends, the same kit is built again, with its print press, and the line goes.
 *
 * At every place a kit is revealed: before the vault opens, after sign-up and after a recovery, and over the open
 * vault, made in Settings.
 */
class IphoneKitCapturedRowsTest {
    private val coverLine = "Your recovery kit is hidden while your screen is recorded or shown on another screen."

    /** A made-up kit on its reveal, with the screens drawn over the model. */
    private class Bed(scene: FakeScene) {
        val b = KitBed(scene)
        val screens = IphoneScreens(b.m, b.crashes.scope, {})

        /** The prefix of the kit's ids: before the vault opens, or over the open vault. */
        val prefix: String get() = if (b.api.snapshot.entry is EntryScreen.Kit) IphoneKitRows.ENTRY else IphoneKitRows.VAULT

        /** Every row of the screen on show, those inside a question or a notice included, read anew. */
        fun rows(): List<IphoneRow> {
            b.seen()
            return ArrayList<IphoneRow>().also { out -> IphoneForm.walk(screens.rows.rows) { out += it } }
        }

        /** The groups of the kit on show, read through the model's hold. */
        fun heldGroups(): List<String> {
            val kit = assertNotNull(b.kit, "the bed: a kit")
            assertTrue(b.m.kitHold.reveal(kit), "the bed: the kit may be drawn")
            return (0 until b.m.kitHold.groupCount).map { assertNotNull(b.m.kitHold.group(it)).concatToString() }
        }
    }

    @Test
    fun whileTheScreenIsCapturedTheKitIsNotBuiltAndTheLineIs() {
        // Bounded: the three scenes that reveal a kit, each with its place's prefix.
        val places = listOf(
            FakeScene.KIT_REVEAL to IphoneKitRows.ENTRY,
            FakeScene.KIT_AFTER_RECOVERY to IphoneKitRows.ENTRY,
            FakeScene.KIT_IN_SETTINGS to IphoneKitRows.VAULT,
        )
        for ((scene, prefix) in places) {
            val bed = Bed(scene)
            assertEquals(prefix, bed.prefix, "$scene: the bed: the kit's place")
            val groups = bed.heldGroups()

            // Control: the kit as it is built uncaptured.
            val before = bed.rows()
            val code = assertIs<IphoneRow.Code>(before.single { it.id == prefix + "groups" }, "$scene: the bed: the groups")
            assertEquals(groups, code.groups, "$scene: the bed: the groups are the kit's")
            assertIs<IphoneRow.Picture>(before.single { it.id == prefix + "picture" }, "$scene: the bed: the picture")
            assertIs<IphoneRow.Press>(before.single { it.id == prefix + "print" }, "$scene: the bed: the print press")
            assertEquals(0, lines(before).count { it == coverLine }, "$scene: the bed: no line before the capture")

            KitCaptureCoreSeam.captured(bed.b.m, true)
            val during = bed.rows()
            assertEquals(emptyList<String>(), during.filterIsInstance<IphoneRow.Code>().map { it.id }, "$scene: a code row is built while the screen is captured")
            assertEquals(emptyList<String>(), during.filterIsInstance<IphoneRow.Picture>().map { it.id }, "$scene: a picture row is built while the screen is captured")
            assertEquals(emptyList<String>(), during.filter { it.id == prefix + "print" }.map { it.id }, "$scene: the print press is offered while the screen is captured")
            for ((index, group) in groups.withIndex()) {
                assertTrue(texts(during).none { it.contains(group) }, "$scene: group ${index + 1} of the kit is in a row's words while the screen is captured")
            }
            assertEquals(1, lines(during).count { it == coverLine }, "$scene: not one line, word for word, in the kit's place")
            // The kit is still the one on show: the capture made no new kit and ended nothing.
            assertNotNull(bed.b.kit, "$scene: the kit's step ended while the screen was captured")

            KitCaptureCoreSeam.captured(bed.b.m, false)
            val after = bed.rows()
            val back = assertIs<IphoneRow.Code>(after.single { it.id == prefix + "groups" }, "$scene: the groups are not back once the capture ended")
            assertEquals(groups, back.groups, "$scene: the kit that came back is not the kit that was shown")
            assertIs<IphoneRow.Picture>(after.single { it.id == prefix + "picture" }, "$scene: the picture is not back once the capture ended")
            assertIs<IphoneRow.Press>(after.single { it.id == prefix + "print" }, "$scene: the print press is not back once the capture ended")
            assertEquals(0, lines(after).count { it == coverLine }, "$scene: the line stayed once the capture ended")
            bed.b.crashes.none()
        }
    }

    /** The words of every line row, as shown. */
    private fun lines(rows: List<IphoneRow>): List<String> = rows.filterIsInstance<IphoneRow.Line>().map { it.text.shown() }

    /** The words of every line and title, and every group of a code row. */
    private fun texts(rows: List<IphoneRow>): List<String> = rows.flatMap { row ->
        when (row) {
            is IphoneRow.Line -> listOf(row.text.shown())
            is IphoneRow.Title -> listOf(row.text.shown())
            is IphoneRow.Code -> row.groups
            else -> emptyList()
        }
    }
}
