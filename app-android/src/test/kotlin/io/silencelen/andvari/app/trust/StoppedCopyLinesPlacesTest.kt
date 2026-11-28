package io.silencelen.andvari.app.trust

import io.silencelen.andvari.app.autofill.AutofillSave
import io.silencelen.andvari.app.autofill.caughtWords
import io.silencelen.andvari.app.autofill.copyIsStopped
import io.silencelen.andvari.core.app.AppApi
import io.silencelen.andvari.core.app.AppPhase
import io.silencelen.andvari.core.app.AppPlatform
import io.silencelen.andvari.core.app.SignOutCheck
import io.silencelen.andvari.core.app.fake.FakeAppApi
import io.silencelen.andvari.core.app.fake.FakeScene
import io.silencelen.andvari.core.app.fake.FakeScenes
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

/**
 * Where the four lines about a stopped copy are drawn and said, and how the phone reads the stop: each line has one
 * place of use, the settings note stands directly above the first section that is left out, the sign-out line comes
 * after the backup button and only in the first confirmation, a stop that cannot be read is not taken as a stop, and
 * the autofill service's reading of the stop while the question is on show leaves the shown check accepted.
 */
class StoppedCopyLinesPlacesTest {
    private fun unlocked(): Pair<FakeAppApi, TrustModel> {
        val api = FakeScenes.onPlatform(AppPlatform.ANDROID, FakeScene.LOCKED)
        val m = TrustModel(api, CoroutineScope(Dispatchers.Unconfined), BuildConstants.JOIN_BASE, { 0L })
        m.onSnapshot(api.snapshot)
        m.run({ unlock(assertNotNull(snapshot.locked), FakeScenes.PASSWORD) })
        assertEquals(AppPhase.UNLOCKED, api.snapshot.phase)
        return api to m
    }

    private fun FakeAppApi.stops(m: TrustModel) {
        script.jumpStopsTheCopy()
        m.onSnapshot(snapshot)
    }

    private val main = File("src/main/kotlin")
    private fun allMain(): Map<String, String> = main.walkTopDown().filter { it.isFile && it.name.endsWith(".kt") }.associate { it.name to it.readText() }
    private fun uses(token: String): Map<String, Int> =
        allMain().mapValues { (_, t) -> Regex(Regex.escape(token)).findAll(t).count() }.filterValues { it > 0 }

    @Test
    fun eachNewLineIsUsedInItsOnePlaceOnly() {
        assertEquals(mapOf("VaultItemsScreens.kt" to 1), uses("Placeholder.ATTACHMENT_SAVE_COPY_STOPPED"))
        assertEquals(mapOf("SettingsScreens.kt" to 1), uses("Placeholder.SETTINGS_ASKING_LEFT_OUT"))
        assertEquals(mapOf("AndvariAutofillService.kt" to 1), uses("Placeholder.SAVE_QUEUED_COPY_STOPPED"))
        assertEquals(mapOf("SignOutConfirm.kt" to 1), uses("Placeholder.SIGN_OUT_CAUGHT_LOGINS_KEPT"))
        assertEquals(mapOf("SettingsScreens.kt" to 2), uses("askingSectionsLeftOutNote("), "defined once, drawn once")
        assertEquals(mapOf("SignOutConfirm.kt" to 2, "LinksScreens.kt" to 1), uses("caughtLoginsLines("), "defined once, drawn in the two places")
        assertEquals(mapOf("AndvariAutofillService.kt" to 2), uses("caughtWords("), "defined once, said once: the toast")
        assertEquals(mapOf("AndvariAutofillService.kt" to 1), uses("UiText.ph(Placeholder.SAVE_QUEUED)"), "the old line only through saveWords")
    }

    @Test
    fun settingsNoteStandsRightAboveTheFirstLeftOutCardWithNothingBetween() {
        val sections = File(main, "io/silencelen/andvari/app/trust/SettingsScreens.kt").readText()
            .substringAfter("internal fun SettingsSections(").substringBefore("\n}\n").lines().map { it.trim() }
        val at = sections.indexOfFirst { it.startsWith("askingSectionsLeftOutNote(account)") }
        assertTrue(at > 0)
        assertTrue(sections[at + 1].startsWith("if (askingSectionsOffered(account))"), "the next line is the first card that is left out")
        assertTrue(sections.take(at).none { it.startsWith("if (askingSectionsOffered") }, "no card left out above it")
    }

    @Test
    fun theSignOutLineComesAfterTheBackupButtonNotBetweenTheBackupLineAndItsButtonAndOnlyInTheFirstStep() {
        val src = File(main, "io/silencelen/andvari/app/trust/SignOutConfirm.kt").readText()
        val first = src.substringAfter("SignOutAsk.Step.FIRST -> AlertDialog(").substringBefore("SignOutAsk.Step.SECOND ->")
        val restored = first.indexOf("restoredLines(ask.check)")
        val button = first.indexOf("Placeholder.EXPORT_BACKUP")
        val buttonEnd = first.indexOf("}", first.indexOf("ask.backupFirst", button))
        val line = first.indexOf("caughtLoginsLines(")
        assertTrue(restored in 0 until button && buttonEnd < line, "backup line, its button, then the caught logins' line")
        val second = src.substringAfter("internal fun SecondSignOutConfirm(")
        assertFalse("caughtLoginsLines(" in second, "not in the second confirmation")
    }

    @Test
    fun theStopIsReadAsStoppedOpenAndLockedOnTheFakeAndAThrowingReadIsNotStopped() {
        val (api, m) = unlocked()
        assertFalse(copyIsStopped(api))
        api.stops(m)
        assertTrue(copyIsStopped(api), "open and stopped")
        assertEquals(Placeholder.SAVE_QUEUED_COPY_STOPPED, assertIs<UiText.Ph>(caughtWords(AutofillSave.Outcome.QUEUED, copyIsStopped(api))).placeholder)
        val throwing = object : AppApi by api {
            override fun signOutCheck(): SignOutCheck? = error("cannot read")
        }
        assertFalse(copyIsStopped(throwing), "a read that throws: not stopped, the old line")
        val none = object : AppApi by api {
            override fun signOutCheck(): SignOutCheck? = null
        }
        assertFalse(copyIsStopped(none), "nothing read: not stopped")
    }

    /** The service's read of the stop while the question is on show: the check on show stays the one the engine accepts. */
    @Test
    fun theServicesReadWhileTheQuestionIsOnShowLeavesTheShownCheckAcceptedAndChangesNothingElse() {
        val (api, m) = unlocked()
        api.stops(m)
        val ask = m.signOutAsk()
        ask.open()
        val shown = assertNotNull(ask.check)
        assertTrue(shown.restoredStop)
        assertTrue(copyIsStopped(api))
        assertSame(shown, api.signOutCheck(), "the same object: nothing new was remembered")
        ask.confirm()
        m.onSnapshot(api.snapshot)
        if (api.snapshot.phase != AppPhase.ENTRY) assertTrue(copyIsStopped(api), "read again between the two confirmations")
        var taps = 1
        while (api.snapshot.phase != AppPhase.ENTRY && taps < 3) {
            ask.confirm()
            taps++
            m.onSnapshot(api.snapshot)
        }
        assertEquals(AppPhase.ENTRY, api.snapshot.phase, "the person's own confirmation still signs out ($taps taps)")
    }
}
