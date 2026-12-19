package io.silencelen.andvari.core.iphone

import io.silencelen.andvari.core.app.AccountSettingsApi
import io.silencelen.andvari.core.app.AppApi
import io.silencelen.andvari.core.app.PlainResult
import io.silencelen.andvari.core.app.TwoStepEnrolment
import io.silencelen.andvari.core.app.TwoStepKey
import io.silencelen.andvari.core.app.TwoStepResult
import io.silencelen.andvari.core.app.TwoStepScreen
import io.silencelen.andvari.core.app.fake.FakeAppApi
import io.silencelen.andvari.core.app.fake.FakeScene
import io.silencelen.andvari.core.app.fake.FakeScenes
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

/**
 * A trip away from Settings and back while the card Two-step sign-in is open: the set-up started by Turn on keeps its key,
 * and the Settings press on the list opens the page again; so it does after the set-up was closed or confirmed.
 */
class IphoneTwoStepTripTest {
    /** The engine's account settings, counting every call of the card. */
    private class Counted(val inner: AccountSettingsApi) : AccountSettingsApi by inner {
        var opens = 0
        var starts = 0
        var confirms = 0
        var closes = 0

        override suspend fun openTwoStep(): PlainResult {
            opens++
            return inner.openTwoStep()
        }

        override suspend fun startTwoStep(screen: TwoStepScreen, password: String): TwoStepResult {
            starts++
            return inner.startTwoStep(screen, password)
        }

        override suspend fun confirmTwoStep(enrolment: TwoStepEnrolment, code: String): TwoStepResult {
            confirms++
            return inner.confirmTwoStep(enrolment, code)
        }

        override fun closeTwoStep() {
            closes++
            inner.closeTwoStep()
        }
    }

    private class Api(val fake: FakeAppApi) : AppApi by fake {
        val counted = Counted(fake.settings)
        override val settings: AccountSettingsApi get() = counted
    }

    private class Bed {
        val crashes = Crashes()
        val api = Api(fake(FakeScene.VAULTS))
        var now = 1_000_000L
        val m = model(api, crashes, { now })
        val screens = IphoneScreens(m, crashes.scope, {})
        val asks: Counted get() = api.counted

        init {
            seen()
        }

        fun seen() = m.onSnapshot(api.snapshot)
        fun all(): List<IphoneRow> = ArrayList<IphoneRow>().also { out -> IphoneForm.walk(screens.rows.rows) { out += it } }
        fun ids(): List<String> = all().map { it.id }.filter { !it.startsWith("frame.") }
        fun press(id: String): IphoneRow.Press = assertIs<IphoneRow.Press>(all().single { it.id == id }, id)
        fun line(id: String): IphoneRow.Line = assertIs<IphoneRow.Line>(all().single { it.id == id }, id)
        fun twoStep(): TwoStepScreen? = assertNotNull(api.snapshot.account).twoStep
        fun fakeKey(enrolment: TwoStepEnrolment): TwoStepKey = assertNotNull(api.fake.settings.twoStepKey(enrolment), "the bed: a key")

        fun tap(id: String, typed: Map<String, String> = emptyMap()) {
            press(id).tap.press(typed)
            seen()
        }

        /** The Settings press on the list, as a person taps it: it reads enabled first. */
        fun pressSettings() {
            val settings = press(SETTINGS)
            assertTrue(settings.enabled, "the Settings press reads enabled")
            settings.tap.press(emptyMap())
            seen()
        }

        /** The page's way back, as a person taps it: the list stands. */
        fun back() {
            assertIs<IphoneRow.Back>(all().single { it.id == BACK }, BACK).tap.press(emptyMap())
            seen()
            assertFalse(m.settingsOnShow(), "the list stands")
            assertTrue(SETTINGS in ids(), "the Settings press is drawn on the list")
            assertFalse(ids().any { it.startsWith(ROOT) }, "no card on the list")
        }

        /** Settings drawn, the card opened by its press and Turn on pressed with the master password: the key stands. */
        fun turnOn(): TwoStepEnrolment {
            pressSettings()
            assertTrue(m.settingsOnShow(), "the bed: the page")
            tap(OPEN)
            val screen = assertNotNull(twoStep(), "the bed: the card is open")
            assertFalse(screen.enabled, "the bed: off")
            assertNull(screen.enrolment, "the bed: no set-up yet")
            tap(TURN_ON, mapOf(TURN_ON_FIELD to FakeScenes.PASSWORD))
            val enrolment = assertNotNull(twoStep()?.enrolment, "the bed: a set-up under way")
            assertEquals(fours(fakeKey(enrolment).secret), line(KEY).text.shown(), "the bed: the key stands")
            assertEquals(1, asks.starts, "the bed: one start")
            return enrolment
        }
    }

    private companion object {
        const val ROOT = "vault.settings.twoStep."
        const val SETTINGS = "vault.settings"
        const val BACK = "vault.settings.back"
        const val OPEN = "vault.settings.twoStep.open"
        const val TURN_ON_FIELD = "vault.settings.twoStep.turnOnPassword"
        const val TURN_ON = "vault.settings.twoStep.turnOn"
        const val KEY = "vault.settings.twoStep.key"
        const val VERIFY_FIELD = "vault.settings.twoStep.verifyCode"
        const val VERIFY = "vault.settings.twoStep.verify"

        fun fours(text: String): String = text.chunked(4).joinToString(" ")
    }

    /** Attack: the Settings press does nothing after a trip away inside a set-up, or the trip starts a new set-up. */
    @Test
    fun aTwoStepTripKeepsTheSetUpsKeyAndSettingsOpensAgain() {
        val b = Bed()
        val enrolment = b.turnOn()
        val key = b.fakeKey(enrolment)
        val opens = b.asks.opens

        // The set-up's page draws no way out of Settings but its Back, which closes the card and the set-up with it: the
        // model's own call leaves Settings while the set-up stands.
        b.m.closeSettings()
        b.seen()
        assertFalse(b.m.settingsOnShow(), "the list stands")
        assertTrue(SETTINGS in b.ids(), "the Settings press is drawn on the list")
        assertFalse(b.ids().any { it.startsWith(ROOT) }, "no card on the list")
        // A few seconds on the list, the clock's beat running, before the press.
        for (second in 0 until 3) {
            b.now += 1000
            b.m.tick()
            b.seen()
            assertFalse(b.m.settingsOnShow(), "the list stays at second $second")
        }
        b.pressSettings()
        assertTrue(b.m.settingsOnShow(), "Settings opens again")
        assertSame(enrolment, b.twoStep()?.enrolment, "the same set-up stands")
        assertEquals(fours(key.secret), b.line(KEY).text.shown(), "the same key stands on the card")
        assertEquals(1, b.asks.starts, "the trip starts nothing")
        assertEquals(opens, b.asks.opens, "the trip opens nothing of the engine")
        assertEquals(0, b.asks.confirms, "the trip confirms nothing")
        assertEquals(0, b.asks.closes, "the trip closes nothing")
        b.crashes.none()
    }

    /** Attack: the same trip by the model's own calls, without the rows. */
    @Test
    fun aTwoStepTripByTheModelsCallsOpensSettingsAgain() {
        val b = Bed()
        val enrolment = b.turnOn()
        b.m.closeSettings()
        b.seen()
        assertFalse(b.m.settingsOnShow(), "the list stands")
        b.m.openSettings()
        b.seen()
        assertTrue(b.m.settingsOnShow(), "Settings opens again")
        assertSame(enrolment, b.twoStep()?.enrolment, "the same set-up stands")
        assertEquals(fours(b.fakeKey(enrolment).secret), b.line(KEY).text.shown(), "the same key")
        assertEquals(1, b.asks.starts, "the trip starts nothing")
        b.crashes.none()
    }

    /** Attack: after the set-up was closed, the trip back does not open Settings, or brings a set-up back. */
    @Test
    fun aTwoStepTripAfterTheSetUpWasClosedOpensSettingsWithNoKey() {
        val b = Bed()
        b.turnOn()
        assertIs<IphoneRow.Back>(b.all().single { it.id == IphoneTwoStepRows.BACK }, IphoneTwoStepRows.BACK).tap.press(emptyMap())
        b.seen()
        assertNull(b.twoStep(), "the bed: the card closed")
        val closes = b.asks.closes

        b.back()
        b.pressSettings()
        assertTrue(b.m.settingsOnShow(), "Settings opens again")
        assertNull(b.twoStep(), "no set-up comes back")
        assertFalse(KEY in b.ids(), "no key drawn")
        assertTrue(OPEN in b.ids(), "the card's open press stands")
        assertEquals(1, b.asks.starts, "the trip starts nothing")
        assertEquals(closes, b.asks.closes, "the trip closes nothing more")
        b.crashes.none()
    }

    /** Attack: after the set-up was confirmed, the trip back does not open Settings, or draws a key again. */
    @Test
    fun aTwoStepTripAfterTheSetUpWasConfirmedOpensSettingsOnWithNoKey() {
        val b = Bed()
        b.turnOn()
        val verify = assertIs<IphoneRow.Press>(b.all().single { it.id.startsWith("$VERIFY.") }, VERIFY)
        verify.tap.press(mapOf(VERIFY_FIELD to b.api.fake.script.authenticatorCode))
        b.seen()
        assertEquals(1, b.asks.confirms, "the bed: one confirm")
        val on = assertNotNull(b.twoStep(), "the bed: the card stands")
        assertTrue(on.enabled && on.enrolment == null, "the bed: on")

        // The card's page draws no way out of Settings but its Back, which closes the card: the model's own call leaves
        // Settings while the card stands.
        b.m.closeSettings()
        b.seen()
        assertFalse(b.m.settingsOnShow(), "the list stands")
        assertTrue(SETTINGS in b.ids(), "the Settings press is drawn on the list")
        assertFalse(b.ids().any { it.startsWith(ROOT) }, "no card on the list")
        b.pressSettings()
        assertTrue(b.m.settingsOnShow(), "Settings opens again")
        val again = assertNotNull(b.twoStep(), "the card stands")
        assertTrue(again.enabled && again.enrolment == null, "still on, no set-up")
        assertFalse(KEY in b.ids(), "no key drawn")
        assertEquals(1, b.asks.starts, "the trip starts nothing")
        assertEquals(1, b.asks.confirms, "the trip confirms nothing more")
        b.crashes.none()
    }
}
