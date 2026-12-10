package io.silencelen.andvari.core.app.fake

import io.silencelen.andvari.core.app.AppPlatform
import io.silencelen.andvari.core.app.KitStep
import io.silencelen.andvari.core.client.CalendarDay
import io.silencelen.andvari.core.iphone.Crashes
import io.silencelen.andvari.core.iphone.IphoneForm
import io.silencelen.andvari.core.iphone.IphoneKitRows
import io.silencelen.andvari.core.iphone.IphoneRow
import io.silencelen.andvari.core.iphone.IphoneScreens
import io.silencelen.andvari.core.iphone.model
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull

/**
 * The demo vault's clock: a build given a day stands every date it draws on that day; a build given none stands on the
 * fixed instant the tests use, also after a build on another day in the same process.
 */
class DemoVaultDayTest {
    private val testsNow = 1_800_000_000_000L
    private val demoDay = 1_777_968_000_000L
    private val day = 86_400_000L

    private fun googleChanged(b: DemoVault.Built): Long = b.content.state.items.single { it.name == "Google" }.updatedAt

    private fun googleChecked(b: DemoVault.Built): Long = assertNotNull(assertNotNull(b.content.serverDoc(b.itemId("Google"))).check).at

    /** The made-on instant the iPhone's kit page draws for a kit made in Settings on [b], read from the page's own row. */
    private fun kitMadeOnDrawn(b: DemoVault.Built): Long {
        val crashes = Crashes()
        val m = model(b.api, crashes)
        val screens = IphoneScreens(m, crashes.scope, {})
        val password = assertNotNull(b.api.session).account.password
        m.run({ recovery.makeKit(password) })
        m.onSnapshot(b.api.snapshot)
        val kit = assertNotNull(b.api.snapshot.account?.kit, "a kit with the vault open")
        assertEquals(KitStep.REVEAL, kit.step, "the kit on its reveal")
        val rows = ArrayList<IphoneRow>()
        IphoneForm.walk(screens.rows.rows) { rows += it }
        val madeOn = assertIs<IphoneRow.Moment>(rows.single { it.id == IphoneKitRows.VAULT + "madeOn" }, "the made-on row")
        assertEquals(m.kitHold.madeAtMs, madeOn.atMs, "the row draws the hold's day")
        crashes.none()
        return madeOn.atMs
    }

    @Test
    fun aDemoGivenADayStandsEveryDateOnIt() {
        val b = DemoVault.build(FakeAppApi(AppPlatform.IOS, null), now = demoDay)
        assertEquals(demoDay, b.api.nowMs, "the app's clock")
        assertEquals(demoDay, b.content.nowMs, "the content's clock")
        assertEquals(demoDay - 210 * day, googleChanged(b))
        assertEquals(demoDay - 14 * day, googleChecked(b))
        assertEquals(demoDay, kitMadeOnDrawn(b))
    }

    /** Attack: the default moves, or a demo built on another day before leaves its clock behind for the next one. */
    @Test
    fun aDemoGivenNoDayKeepsTheTestsInstantAfterAnotherDay() {
        DemoVault.build(FakeAppApi(AppPlatform.IOS, null), now = demoDay)
        val b = DemoVault.build(FakeAppApi(AppPlatform.IOS, null))
        assertEquals(testsNow, b.api.nowMs, "the app's clock")
        assertEquals(testsNow, b.content.nowMs, "the content's clock")
        assertEquals(testsNow - 210 * day, googleChanged(b))
        assertEquals(testsNow - 14 * day, googleChecked(b))
        assertEquals(testsNow, kitMadeOnDrawn(b))
    }

    @Test
    fun theKitPageOfTheDemoDayShowsFiveMay2026() {
        val b = DemoVault.build(FakeAppApi(AppPlatform.IOS, null), now = demoDay)
        assertEquals(LocalDate(2026, 5, 5), CalendarDay.of(kitMadeOnDrawn(b), TimeZone.UTC))
    }
}
