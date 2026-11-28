package io.silencelen.andvari.app.trust

import io.silencelen.andvari.core.app.AppPhase
import io.silencelen.andvari.core.app.AppPlatform
import io.silencelen.andvari.core.app.fake.FakeScene
import io.silencelen.andvari.core.app.fake.FakeScenes
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * What a copy stopped at a jump of the server's change counter says at an attached file's Save (the file's own
 * reason, not the vault's) and in Settings (that the cards which would ask the server are left out, and why).
 */
class StoppedCopyFileAndSettingsLinesTest {
    private fun model(): Pair<io.silencelen.andvari.core.app.fake.FakeAppApi, TrustModel> {
        val api = FakeScenes.onPlatform(AppPlatform.ANDROID, FakeScene.LOCKED)
        val m = TrustModel(api, CoroutineScope(Dispatchers.Unconfined), BuildConstants.JOIN_BASE, { 0L })
        m.run({ unlock(assertNotNull(snapshot.locked), FakeScenes.PASSWORD) })
        assertEquals(AppPhase.UNLOCKED, api.snapshot.phase)
        return api to m
    }

    private fun src(name: String) = File("src/main/kotlin/io/silencelen/andvari/app/trust/$name").readText()

    private fun body(file: String, start: String): String = src(file).substringAfter(start).substringBefore("\n}\n")

    @Test
    fun theFilesSaveOnAStoppedCopySaysTheFilesOwnLineAndNotTheVaults() {
        val button = body("VaultItemsScreens.kt", "private fun AttachmentsOnDetail(")
            .substringAfter("Quieter(UiText.ph(Placeholder.ATTACHMENT_SAVE)) {")
        val refused = button.substringAfter("if (!attachmentSaveOpensPicker(copyStopped)) {").substringBefore("} else {")
        assertTrue("answer = UiText.ph(Placeholder.ATTACHMENT_SAVE_COPY_STOPPED).shown()" in refused, "the file's own line at the tap")
        assertFalse("ContentCopy.SERVER_STOPPED" in refused, "never the vault's line there")
        assertFalse("saver.launch" in refused || "ExternalExcursion" in refused)
    }

    @Test
    fun theFilesSaveOnACopyThatIsNotStoppedOpensThePickerAndSetsNoLine() {
        val (api, _) = model()
        val before = restoredStopHolds(assertNotNull(api.snapshot.account))
        assertFalse(before)
        assertTrue(attachmentSaveOpensPicker(before))
        val button = body("VaultItemsScreens.kt", "private fun AttachmentsOnDetail(")
            .substringAfter("Quieter(UiText.ph(Placeholder.ATTACHMENT_SAVE)) {")
        val opens = button.substringAfter("} else {").substringBefore("\n            }")
        assertTrue("saver.launch(a.name)" in opens)
        assertFalse("answer =" in opens, "no line is set where the picker opens")
    }

    @Test
    fun settingsDrawsTheLeftOutLineWhereTheSectionsAreLeftOutAndNotOtherwise() {
        val (api, m) = model()
        val before = assertNotNull(api.snapshot.account)
        assertTrue(askingSectionsOffered(before))
        assertNull(askingSectionsLeftOutNote(before), "not stopped: no line")
        api.script.jumpStopsTheCopy()
        m.onSnapshot(api.snapshot)
        val after = assertNotNull(api.snapshot.account)
        assertFalse(askingSectionsOffered(after))
        assertEquals(UiText.ph(Placeholder.SETTINGS_ASKING_LEFT_OUT).shown(), askingSectionsLeftOutNote(after)?.shown(), "stopped: the line")

        val sections = body("SettingsScreens.kt", "internal fun SettingsSections(")
        val note = sections.indexOf("askingSectionsLeftOutNote(account)")
        assertTrue(note >= 0, "the screen draws it")
        assertEquals(1, Regex("askingSectionsLeftOutNote\\(").findAll(sections).count(), "drawn once")
        assertTrue(note < sections.indexOf("TwoStepSection("), "above the first section that is left out")
        val line = sections.lines().single { "askingSectionsLeftOutNote(" in it }
        for (card in listOf("TwoStepSection(", "DevicesSection(", "RecoverySection(", "ChangePasswordSection(", "DeleteAccountSection(")) {
            assertFalse(card in line, "the line holds no $card")
        }
    }

    @Test
    fun theTwoNewEntriesHaveWordsWithNoSlotThatDifferFromEachOtherAndFromSaveQueued() {
        val save = assertNotNull(Placeholder.ATTACHMENT_SAVE_COPY_STOPPED.words)
        val settings = assertNotNull(Placeholder.SETTINGS_ASKING_LEFT_OUT.words)
        assertFalse("{" in save)
        assertFalse("{" in settings)
        assertNotEquals(save, settings)
        val queued = assertNotNull(Placeholder.SAVE_QUEUED.words)
        assertNotEquals(queued, save)
        assertNotEquals(queued, settings)
    }
}
