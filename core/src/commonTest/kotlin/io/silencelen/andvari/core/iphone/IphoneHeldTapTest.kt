package io.silencelen.andvari.core.iphone

import io.silencelen.andvari.core.app.AppSnapshot
import io.silencelen.andvari.core.app.fake.FakeScene
import io.silencelen.andvari.core.app.fake.FakeScenes
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * A press held from the last drawing still opens Settings after a two-step set-up was started and the page was left,
 * with idle time between. The rows are read as Swift reads them: again only when the watcher called since the last
 * read, and a press acts with the tap of that read.
 */
class IphoneHeldTapTest {
    /** The model followed as Swift follows it. */
    private class HeldTapBed {
        val crashes = Crashes()
        val api = fake(FakeScene.VAULTS)
        var now = 1_000_000L
        val m = model(api, crashes, { now })

        /** The watcher's calls so far, and the count at the last read of the rows. */
        var calls = 0
        private var readAt = -1
        private var drawnSnapshot: AppSnapshot? = null
        private var pending: AppSnapshot? = null
        val screens = IphoneScreens(m, crashes.scope, {
            calls++
            // What the app's change handler asks of the model at each call.
            pending = m.api.snapshot
            m.systemLogins()
            m.takeAutofillSettingsAsk()
        })

        /** The list of the last read: the rows Swift has drawn, and the taps its presses hold. */
        var drawn: IphoneRowList = screens.rows
            private set

        init {
            draw()
        }

        /**
         * A drawing: the rows are read again only when the watcher called since the last read; after such a read the
         * model hears a snapshot it has not heard yet, once.
         */
        fun draw() {
            var rounds = 0
            while (readAt != calls) {
                rounds++
                assertTrue(rounds <= 20, "the bed: the drawing settles")
                readAt = calls
                drawn = screens.rows
                // A drawing reads each picture and each input's start text.
                for (r in all()) {
                    if (r is IphoneRow.Picture) r.read()
                    if (r is IphoneRow.Input) r.start?.start()
                }
                val s = pending ?: m.api.snapshot
                pending = null
                if (s !== drawnSnapshot) {
                    drawnSnapshot = s
                    m.onSnapshot(s)
                }
            }
        }

        fun all(): List<IphoneRow> = ArrayList<IphoneRow>().also { out -> IphoneForm.walk(drawn.rows) { out += it } }
        fun ids(): List<String> = all().map { it.id }.filter { !it.startsWith("frame.") }
        fun line(id: String): IphoneRow.Line = assertIs<IphoneRow.Line>(all().single { it.id == id }, id)

        /** The tap of [id] in the drawn list, pressed as a person presses it: it reads enabled; then Swift draws. */
        fun pressHeld(id: String, typed: Map<String, String> = emptyMap()) {
            val row = all().single { it.id == id }
            val tap = when (row) {
                is IphoneRow.Press -> {
                    assertTrue(row.enabled, "$id reads enabled")
                    row.tap
                }
                is IphoneRow.Back -> row.tap
                else -> error("the bed: $id is no press")
            }
            m.touched()
            tap.press(typed)
            draw()
        }

        /** [seconds] idle seconds on the screen: the clock moves, the beat runs, and Swift draws only where told. */
        fun idle(seconds: Int) {
            for (second in 0 until seconds) {
                now += 1000
                m.tick()
                draw()
            }
        }

        /** Settings, the card, Turn on with the password: the key stands on the drawn page. */
        fun turnOn() {
            pressHeld(SETTINGS)
            assertTrue(m.settingsOnShow(), "the bed: the page")
            pressHeld(OPEN)
            pressHeld(TURN_ON, mapOf(TURN_ON_FIELD to FakeScenes.PASSWORD))
            val enrolment = assertNotNull(api.snapshot.account?.twoStep?.enrolment, "the bed: a set-up under way")
            assertNotNull(api.settings.twoStepKey(enrolment), "the bed: a key")
            assertTrue(KEY in ids(), "the bed: the key is drawn")
        }

        /** The page's way back, held from the drawn page: the list is drawn with its Settings press. */
        fun back() {
            pressHeld(BACK)
            assertFalse(m.settingsOnShow(), "the list stands")
            assertTrue(SETTINGS in ids(), "the Settings press is drawn on the list")
            assertFalse(ids().any { it.startsWith(ROOT) }, "no card on the list")
        }

        /** The held Settings press: Settings must be on show and drawn. */
        fun settingsOpens() {
            pressHeld(SETTINGS)
            assertTrue(m.settingsOnShow(), "the held Settings press opens Settings")
            assertTrue(BACK in ids(), "the page is drawn")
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
    }

    @Test
    fun aHeldTapOfSettingsOpensItAfterATwoStepTripAndThreeIdleSeconds() {
        val b = HeldTapBed()
        b.turnOn()
        b.pressHeld(IphoneTwoStepRows.BACK)
        b.back()
        b.idle(3)
        b.settingsOpens()
        b.crashes.none()
    }

    @Test
    fun aHeldTapOfSettingsOpensItAfterATwoStepTripAndThirtyFiveIdleSeconds() {
        val b = HeldTapBed()
        b.turnOn()
        b.pressHeld(IphoneTwoStepRows.BACK)
        b.back()
        b.idle(35)
        b.settingsOpens()
        b.crashes.none()
    }

    @Test
    fun aHeldTapOfSettingsOpensItAfterATripWithNoSetUp() {
        val b = HeldTapBed()
        b.pressHeld(SETTINGS)
        assertTrue(b.m.settingsOnShow(), "the bed: the page")
        b.back()
        b.idle(3)
        b.settingsOpens()
        b.crashes.none()
    }

    @Test
    fun aHeldTapOfSettingsOpensItAfterTheSetUpWasClosedOnTheCard() {
        val b = HeldTapBed()
        b.turnOn()
        b.pressHeld(IphoneTwoStepRows.BACK)
        assertNull(b.api.snapshot.account?.twoStep, "the bed: the card closed")
        b.back()
        b.idle(3)
        b.settingsOpens()
        b.crashes.none()
    }

    @Test
    fun aHeldTapOfSettingsOpensItAfterATwoStepTripWithNoIdleTime() {
        val b = HeldTapBed()
        b.turnOn()
        b.pressHeld(IphoneTwoStepRows.BACK)
        b.back()
        b.settingsOpens()
        b.crashes.none()
    }
}
