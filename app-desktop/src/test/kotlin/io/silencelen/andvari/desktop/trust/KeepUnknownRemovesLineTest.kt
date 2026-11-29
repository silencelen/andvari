package io.silencelen.andvari.desktop.trust

import io.silencelen.andvari.core.app.AppPhase
import io.silencelen.andvari.core.app.EntryScreen
import io.silencelen.andvari.core.app.fake.FakeDesktopAppApi
import io.silencelen.andvari.core.app.fake.FakeScene
import io.silencelen.andvari.core.app.fake.FakeScenes
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue

/**
 * The question over settings that cannot be read says, under "Remove it from this computer", what that answer removes,
 * while no copy that andvari stopped using is kept here, and only then. Over the fake app interface; the real stores'
 * cases are in [RestoredStopUnreadableSettingsSignOutTest].
 */
class KeepUnknownRemovesLineTest {
    private val EVE = "eve@example.com"

    /** The settings as a test sees them: unreadable at the start where [unknownAtStart], until an answer is set. */
    private class Switch(val unknownAtStart: Boolean = true, var copy: Boolean = true, var stoppedAtRest: Boolean = false) {
        val sets = ArrayList<Boolean>()
        val keeping = object : SignInKeeping {
            override val on: Boolean get() = sets.lastOrNull() ?: false
            override val unknown: Boolean get() = unknownAtStart && sets.isEmpty()
            override val keptFor: String? get() = null
            override val copyAtRest: Boolean get() = copy
            override val stoppedCopyAtRest: Boolean get() = stoppedAtRest
            override fun set(on: Boolean, account: String?) {
                if (!on && stoppedAtRest) return
                sets += on
            }
        }
    }

    private class At(val api: FakeDesktopAppApi, val m: TrustModel, val sw: Switch)

    private fun at(scene: FakeScene, sw: Switch = Switch()): At {
        val api = FakeScenes.desktopAt(scene)
        val m = TrustModel(api, CoroutineScope(Dispatchers.Unconfined), { 0L }, sw.keeping)
        m.onSnapshot(api.snapshot)
        return At(api, m, sw)
    }

    private fun At.signIn() {
        api.script.publicInstance.addAccount(EVE, FakeScenes.PASSWORD)
        m.run({ entry.submitSignIn(assertIs<EntryScreen.SignIn>(api.snapshot.entry), EVE, FakeScenes.PASSWORD) })
        m.onSnapshot(api.snapshot)
        assertEquals(AppPhase.UNLOCKED, api.snapshot.phase)
    }

    private val removes = Placeholder.KEEP_UNKNOWN_NO_REMOVES
    private val before = Placeholder.KEEP_UNKNOWN_BEFORE_SIGN_IN
    private val after = Placeholder.KEEP_UNKNOWN
    private val no = UiText.ph(Placeholder.KEEP_UNKNOWN_NO).shown()

    private fun At.lines(): List<String> {
        val d = RestoreTestKit.Drawn { TrustApp(m, null, "log") }
        try {
            return d.lines()
        } finally {
            d.close()
        }
    }

    private fun At.drawsTheLine() {
        val lines = lines()
        val line = UiText.ph(removes).shown()
        assertTrue(line in lines, "the line is drawn: $lines")
        assertEquals(lines.indexOf(no) + 1, lines.indexOf(line), "directly under the second answer: $lines")
        assertTrue(m.keepUnknownRemoves.value)
    }

    private fun At.doesNotDrawTheLine() {
        val lines = lines()
        assertFalse(UiText.ph(removes).shown() in lines, "the line is not drawn: $lines")
        assertFalse(m.keepUnknownRemoves.value)
    }

    @Test
    fun withNoCopyAtRestTheLineIsDrawnUnderTheSecondAnswer() {
        at(FakeScene.SIGN_IN, Switch(copy = false)).drawsTheLine()
    }

    @Test
    fun withACopyThatIsNotStoppedTheLineIsDrawnUnderTheSecondAnswer() {
        at(FakeScene.SIGN_IN, Switch(copy = true, stoppedAtRest = false)).drawsTheLine()
    }

    @Test
    fun withAStoppedCopyKeptHereTheLineIsNotDrawn() {
        at(FakeScene.SIGN_IN, Switch(copy = true, stoppedAtRest = true)).doesNotDrawTheLine()
    }

    @Test
    fun theLineFollowsTheStateWhileTheQuestionStands() {
        val a = at(FakeScene.SIGN_IN, Switch(stoppedAtRest = true))
        a.doesNotDrawTheLine()
        a.sw.stoppedAtRest = false
        a.m.onSnapshot(a.api.snapshot)
        a.drawsTheLine()
        a.sw.stoppedAtRest = true
        a.m.onSnapshot(a.api.snapshot)
        a.doesNotDrawTheLine()
    }

    @Test
    fun withReadableSettingsTheLineIsNeverDrawn() {
        at(FakeScene.SIGN_IN, Switch(unknownAtStart = false, copy = false)).doesNotDrawTheLine()
        at(FakeScene.SIGN_IN, Switch(unknownAtStart = false, copy = true)).doesNotDrawTheLine()
    }

    @Test
    fun eitherAnswerThatEndsTheQuestionTakesTheLineWithIt() {
        for (answer in listOf(true, false)) {
            val a = at(FakeScene.SIGN_IN)
            a.drawsTheLine()
            a.m.answerKeepUnknown(answer)
            assertFalse(a.m.keepUnknown.value)
            a.doesNotDrawTheLine()
        }
    }

    @Test
    fun beforeAndAfterASignInTheLineFollowsOnlyItsOwnCondition() {
        for (stopped in listOf(false, true)) {
            val a = at(FakeScene.SIGN_IN, Switch(stoppedAtRest = stopped))
            assertEquals(before, a.m.keepUnknownLine.value)
            if (stopped) a.doesNotDrawTheLine() else a.drawsTheLine()
            a.signIn()
            assertEquals(after, a.m.keepUnknownLine.value)
            if (stopped) a.doesNotDrawTheLine() else a.drawsTheLine()
        }
        val none = at(FakeScene.SIGN_IN, Switch(copy = false))
        assertEquals(after, none.m.keepUnknownLine.value)
        none.drawsTheLine()
    }

    @Test
    fun theKeyHasWordsWithoutASlot() {
        assertFalse(UiText.ph(removes).isPlaceholder, "the line has its words")
        val shown = UiText.ph(removes).shown()
        assertTrue(shown.isNotBlank())
        assertFalse("{" in shown)
    }
}
