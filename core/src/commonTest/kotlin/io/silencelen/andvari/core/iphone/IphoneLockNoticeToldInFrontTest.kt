package io.silencelen.andvari.core.iphone

import io.silencelen.andvari.core.app.AppApi
import io.silencelen.andvari.core.app.AppPhase
import io.silencelen.andvari.core.app.AppSnapshot
import io.silencelen.andvari.core.app.LockedScreen
import io.silencelen.andvari.core.app.MasterPasswordPrompt
import io.silencelen.andvari.core.app.fake.FakeAppApi
import io.silencelen.andvari.core.app.fake.FakeScene
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull

/**
 * The lock screen's paragraph that an editor's work was not kept is reported to the engine only while the app is in
 * front. Rows built while the app is away or in the background stand under the privacy cover, unseen, and a process the
 * system ends there must still find the note kept. Back in front, one report, with or without a new build; none at later
 * builds, and none without the paragraph.
 */
class IphoneLockNoticeToldInFrontTest {
    /** The engine's fake on the lock screen this test sets, the same one for the rows and the model, counting the reports. */
    private class Told(val fake: FakeAppApi) : AppApi by fake {
        var told = 0
        var set: AppSnapshot? = null

        override val snapshot: AppSnapshot get() = set ?: fake.snapshot

        override fun editorNotKeptShown() {
            told++
        }
    }

    private class Bed {
        val crashes = Crashes()
        val api = Told(fake(FakeScene.LOCKED))
        val m = model(api, crashes)
        val screens = IphoneScreens(m, crashes.scope, {})
        val form = IphoneForm(m, null, {}, {})

        /** The server's end on the lock screen, with the paragraph where [notKept]. */
        fun lockWith(notKept: Boolean) {
            val s = api.fake.snapshot
            val p = assertNotNull(s.locked, "the bed: the lock screen is on show").prompt
            val locked = LockedScreen(
                MasterPasswordPrompt(p.email, p.instance, ""),
                quickUnlock = false,
                signedOutByServer = true,
                editorNotKept = notKept,
            )
            api.set = AppSnapshot(AppPhase.LOCKED, null, locked, null, s.instance, s.oldData, false)
        }

        /** The lock screen's rows built for show, as the app builds them. */
        fun rows(): List<IphoneRow> {
            val list = IphoneLockRows.locked(form, m, "case", { api.snapshot }, screens.actions)
            return ArrayList<IphoneRow>().also { out -> IphoneForm.walk(list.rows) { out += it } }
        }
    }

    /** Attack: the report made at a build under the cover of a scene that is not active (Notification Center, the switcher). */
    @Test
    fun rowsBuiltWhileAwayReportNothingUntilTheReturn() {
        val b = Bed()
        b.lockWith(notKept = true)
        b.m.wentAway()
        b.rows()
        // Expected red before this fix: the build reports at once (1).
        assertEquals(0, b.api.told, "built under the cover while away: nothing reported")
        b.rows()
        assertEquals(0, b.api.told, "nor at a second build away")
        b.m.returnedToForeground()
        assertEquals(1, b.api.told, "back in front with no new build: reported once")
        b.rows()
        b.rows()
        assertEquals(1, b.api.told, "no second report at rebuilds in front")
        b.crashes.none()
    }

    /** Attack: the report made at a build in the background, from which the system may end the process. */
    @Test
    fun rowsBuiltInTheBackgroundReportNothingUntilTheReturn() {
        val b = Bed()
        b.lockWith(notKept = true)
        b.m.backgrounded()
        b.rows()
        // Expected red before this fix: the build reports at once (1).
        assertEquals(0, b.api.told, "built under the cover in the background: nothing reported")
        b.m.returnedToForeground()
        assertEquals(1, b.api.told, "back in front with no new build: reported once")
        b.rows()
        assertEquals(1, b.api.told, "no second report at a rebuild in front")
        // A second trip in the same stretch of lock screens, the way the phone takes it: away, then the background.
        b.m.wentAway()
        b.m.backgrounded()
        b.rows()
        b.m.returnedToForeground()
        b.rows()
        assertEquals(1, b.api.told, "already reported: nothing at a second trip")
        b.crashes.none()
    }

    /** Attack: a return that reports rows never built, or a build in front after it that reports again. */
    @Test
    fun aReturnReportsOnlyRowsBuiltUnderTheCover() {
        val b = Bed()
        b.lockWith(notKept = true)
        b.m.wentAway()
        b.m.returnedToForeground()
        assertEquals(0, b.api.told, "nothing built while away: nothing reported at the return")
        b.rows()
        assertEquals(1, b.api.told, "the first build in front reports once")
        b.rows()
        assertEquals(1, b.api.told, "no second report at a rebuild")
        b.crashes.none()
    }

    /** Attack: a report without the paragraph, at a build away, at the return or at a build in front. */
    @Test
    fun withoutTheParagraphNothingIsReported() {
        val b = Bed()
        b.lockWith(notKept = false)
        b.m.wentAway()
        b.rows()
        b.m.returnedToForeground()
        b.rows()
        assertEquals(0, b.api.told, "no paragraph: no report")
        // Built in the background with the paragraph, which no longer stands at the return.
        b.lockWith(notKept = true)
        b.m.backgrounded()
        b.rows()
        assertEquals(0, b.api.told, "built under the cover: nothing reported")
        b.lockWith(notKept = false)
        b.m.returnedToForeground()
        assertEquals(0, b.api.told, "the paragraph gone by the return: nothing reported")
        b.rows()
        assertEquals(0, b.api.told, "nor at a build in front without it")
        b.crashes.none()
    }
}
