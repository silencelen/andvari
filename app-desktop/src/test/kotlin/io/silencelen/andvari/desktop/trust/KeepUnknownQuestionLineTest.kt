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
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

/**
 * The question over settings that cannot be read says one line before anyone has signed in in this run, while this
 * computer keeps a copy of a vault at rest, and the other from a sign-in on (a sign-up counts), for the rest of the run:
 * after a lock, a sign-out or the first screen again. Where no copy is kept at rest it says the second line from the
 * start. Over the fake app interface; the real stores' cases are in [RestoredStopUnreadableSettingsSignOutTest].
 */
class KeepUnknownQuestionLineTest {
    private val EVE = "eve@example.com"

    /** The settings as a test sees them: unreadable at the start where [unknownAtStart], until an answer is set. */
    private class Switch(val unknownAtStart: Boolean = true, var copy: Boolean = true) {
        val sets = ArrayList<Boolean>()
        val keeping = object : SignInKeeping {
            override val on: Boolean get() = sets.lastOrNull() ?: false
            override val unknown: Boolean get() = unknownAtStart && sets.isEmpty()
            override val keptFor: String? get() = null
            override val copyAtRest: Boolean get() = copy
            override fun set(on: Boolean, account: String?) {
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

    private val before = Placeholder.KEEP_UNKNOWN_BEFORE_SIGN_IN
    private val after = Placeholder.KEEP_UNKNOWN
    private val yes = UiText.ph(Placeholder.KEEP_UNKNOWN_YES).shown()
    private val no = UiText.ph(Placeholder.KEEP_UNKNOWN_NO).shown()

    private fun At.lines(): List<String> {
        val d = RestoreTestKit.Drawn { TrustApp(m, null, "log") }
        try {
            return d.lines()
        } finally {
            d.close()
        }
    }

    private fun At.drawsOnly(key: Placeholder, other: Placeholder) {
        val lines = lines()
        assertTrue(UiText.ph(key).shown() in lines, "the line of $key is drawn: $lines")
        assertFalse(UiText.ph(other).shown() in lines, "the line of $other is not: $lines")
        assertTrue(yes in lines && no in lines, "both answers are drawn: $lines")
        assertTrue(lines.indexOf(UiText.ph(key).shown()) < lines.indexOf(yes), "the answers are below the line")
    }

    private fun At.drawsNeither() {
        val lines = lines()
        assertFalse(UiText.ph(before).shown() in lines, "$lines")
        assertFalse(UiText.ph(after).shown() in lines, "$lines")
        assertFalse(yes in lines || no in lines, "$lines")
    }

    @Test
    fun beforeAnySignInWhileACopyIsKeptTheQuestionSaysTheBeforeLine() {
        val a = at(FakeScene.SIGN_IN)
        assertTrue(a.m.keepUnknown.value)
        assertEquals(before, a.m.keepUnknownLine.value)
    }

    @Test
    fun anOpenAccountMakesItTheAfterLine() {
        val a = at(FakeScene.SIGN_IN)
        a.signIn()
        assertEquals(after, a.m.keepUnknownLine.value)
    }

    @Test
    fun aLockLeavesTheAfterLineAndSoDoesASignOutToTheFirstScreen() {
        val a = at(FakeScene.SIGN_IN)
        a.signIn()
        a.api.lock()
        a.m.onSnapshot(a.api.snapshot)
        assertEquals(AppPhase.LOCKED, a.api.snapshot.phase)
        assertEquals(after, a.m.keepUnknownLine.value, "locked")

        val b = at(FakeScene.SIGN_IN)
        b.signIn()
        b.m.run({ signOut() })
        b.m.onSnapshot(b.api.snapshot)
        assertEquals(AppPhase.ENTRY, b.api.snapshot.phase, "back at the first screen")
        assertEquals(after, b.m.keepUnknownLine.value, "signed out")
        b.m.onSnapshot(b.api.snapshot)
        assertEquals(after, b.m.keepUnknownLine.value, "and on the next snapshot")
    }

    @Test
    fun theLockScreenAtTheStartCountsAsHavingStood() {
        val a = at(FakeScene.LOCKED)
        assertEquals(after, a.m.keepUnknownLine.value)
    }

    @Test
    fun whereNoCopyIsKeptAtRestItIsTheAfterLineFromTheStart() {
        val a = at(FakeScene.SIGN_IN, Switch(copy = false))
        assertTrue(a.m.keepUnknown.value)
        assertEquals(after, a.m.keepUnknownLine.value)
    }

    @Test
    fun theLineFollowsTheCopyAtRestWhileNobodyHasSignedIn() {
        val a = at(FakeScene.SIGN_IN, Switch(copy = false))
        assertEquals(after, a.m.keepUnknownLine.value)
        a.sw.copy = true
        a.m.onSnapshot(a.api.snapshot)
        assertEquals(before, a.m.keepUnknownLine.value, "a copy is kept now")
        a.sw.copy = false
        a.m.onSnapshot(a.api.snapshot)
        assertEquals(after, a.m.keepUnknownLine.value, "none is kept now")
    }

    @Test
    fun afterASignInTheCopyAtRestChangesNothing() {
        val a = at(FakeScene.SIGN_IN, Switch(copy = false))
        a.signIn()
        a.sw.copy = true
        a.m.onSnapshot(a.api.snapshot)
        assertEquals(after, a.m.keepUnknownLine.value)
    }

    @Test
    fun theBeforeLineIsDrawnBeforeASignInAndTheAfterLineAfterOneWithBothAnswersBelow() {
        val a = at(FakeScene.SIGN_IN)
        a.drawsOnly(before, after)
        a.signIn()
        a.drawsOnly(after, before)
        a.api.lock()
        a.m.onSnapshot(a.api.snapshot)
        a.drawsOnly(after, before)
    }

    @Test
    fun whereNoCopyIsKeptTheAfterLineIsDrawnFromTheStart() {
        at(FakeScene.SIGN_IN, Switch(copy = false)).drawsOnly(after, before)
    }

    @Test
    fun readableSettingsDrawNeitherLineBeforeOrAfterASignIn() {
        val a = at(FakeScene.SIGN_IN, Switch(unknownAtStart = false))
        assertFalse(a.m.keepUnknown.value)
        a.drawsNeither()
        a.signIn()
        a.drawsNeither()
    }

    @Test
    fun eitherAnswerTakesTheQuestionAwayWhicheverLineItSaid() {
        for (answer in listOf(true, false)) {
            val a = at(FakeScene.SIGN_IN)
            a.m.answerKeepUnknown(answer)
            assertFalse(a.m.keepUnknown.value)
            a.drawsNeither()
            a.signIn()
            a.drawsNeither()

            val b = at(FakeScene.SIGN_IN)
            b.signIn()
            b.m.answerKeepUnknown(answer)
            assertFalse(b.m.keepUnknown.value)
            b.drawsNeither()
        }
    }

    @Test
    fun bothLinesHaveWordsWithoutASlotAndTheyDiffer() {
        assertFalse(UiText.ph(before).isPlaceholder, "the line before a sign-in has its words")
        assertFalse(UiText.ph(after).isPlaceholder, "the line after a sign-in has its words")
        val b = UiText.ph(before).shown()
        val a = UiText.ph(after).shown()
        assertTrue(b.isNotBlank())
        assertTrue(a.isNotBlank())
        assertFalse("{" in b)
        assertFalse("{" in a)
        assertNotEquals(a, b)
    }
}
