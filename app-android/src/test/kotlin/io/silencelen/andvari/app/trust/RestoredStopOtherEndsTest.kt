package io.silencelen.andvari.app.trust

import io.silencelen.andvari.core.app.AppPhase
import io.silencelen.andvari.core.app.AppPlatform
import io.silencelen.andvari.core.app.CopyKey
import io.silencelen.andvari.core.app.InstanceCardState
import io.silencelen.andvari.core.app.PlainResult
import io.silencelen.andvari.core.app.content.FakeVaultContent
import io.silencelen.andvari.core.app.fake.FakeAppApi
import io.silencelen.andvari.core.app.fake.FakeScene
import io.silencelen.andvari.core.app.fake.FakeScenes
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The other ends of a copy stopped at a jump of the server's change counter, and what its Settings and its items offer:
 * "Forget this server" and the forgetting after a deletion of unknown outcome as they are; the cards of Settings that
 * would ask the server (the account's deletion and the password's section among them) left out; an item's attached files.
 */
class RestoredStopOtherEndsTest {
    private fun stopped(): Pair<FakeAppApi, TrustModel> {
        val api = FakeScenes.onPlatform(AppPlatform.ANDROID, FakeScene.LOCKED)
        val m = TrustModel(api, CoroutineScope(Dispatchers.Unconfined), BuildConstants.JOIN_BASE, { 0L })
        m.run({ unlock(assertNotNull(snapshot.locked), FakeScenes.PASSWORD) })
        assertEquals(AppPhase.UNLOCKED, api.snapshot.phase)
        api.script.jumpStopsTheCopy()
        m.onSnapshot(api.snapshot)
        assertTrue(assertNotNull(api.snapshot.account).restoredStop.isNotEmpty())
        return api to m
    }

    private fun src(name: String) = File("src/main/kotlin/io/silencelen/andvari/app/trust/$name").readText()

    private fun body(file: String, start: String): String = src(file).substringAfter(start).substringBefore("\n}\n")

    /** Offered in Settings (the card says nothing of a stop), asked with its own question, and the stop is over after it. */
    @Test
    fun forgetThisServerIsOfferedAsksItsOwnQuestionAndEndsTheStop() {
        val (api, m) = stopped()
        assertIs<InstanceCardState.Ok>(api.snapshot.instance?.card, "so Settings' server section offers it")
        val server = body("AccountScreens.kt", "private fun ServerSection(")
        assertTrue("if (instance.card !is InstanceCardState.Stopped && instance.card !is InstanceCardState.Damaged) {\n        ForgetServerButton(model, s, instance, quiet = true)" in server)
        val forget = body("EntryScreens.kt", "internal fun ForgetServerButton(")
        assertTrue("model.forgetServerRoad(instance, check)" in forget, "the confirmation goes the one road")
        assertEquals(PlainResult.UNSENT_NOT_CONFIRMED, runBlocking { api.instance.forgetServer(assertNotNull(api.snapshot.instance)) })
        assertEquals(AppPhase.UNLOCKED, api.snapshot.phase, "the plain call forgets nothing")
        assertTrue(assertNotNull(api.snapshot.account).restoredStop.isNotEmpty(), "the stop still holds")
        val check = assertNotNull(api.instance.forgetServerCheck(assertNotNull(api.snapshot.instance)))
        assertTrue(check.restoredStop)
        val (lines, backupOffered) = forgetCheckLines(check)
        assertEquals(listOf(CopyKey.RESTORED_KEEP_SAVES_FORGET), lines.map { it.key }, "the question about the backup file, and nothing waits")
        assertTrue(backupOffered, "the vault is open")
        m.forgetServerRoad(assertNotNull(api.snapshot.instance), check) { }
        assertEquals(AppPhase.ENTRY, api.snapshot.phase)
        api.script.signedInAs(api.script.publicInstance.accounts.values.single())
        assertEquals(emptyList(), assertNotNull(api.snapshot.account).restoredStop, "the stop is over")
    }

    /** The account's deletion is not offered on a stopped copy: it would ask the server. */
    @Test
    fun theAccountsDeletionIsLeftOutOnAStoppedCopy() {
        val (api, _) = stopped()
        val sections = body("SettingsScreens.kt", "internal fun SettingsSections(")
        assertTrue("\n    if (askingSectionsOffered(account)) SettingsCard { DeleteAccountSection(model, s, account) }\n" in sections)
        assertFalse(askingSectionsOffered(assertNotNull(api.snapshot.account)))
        assertNull(assertNotNull(api.snapshot.account).deletion)
    }

    /**
     * The password's section is left out under the server's stop of a fork or an ended session, and now also on a copy
     * stopped at a jump of the counter, where the server is not "stopped" as a fork's is.
     */
    @Test
    fun thePasswordsSectionIsLeftOutOnAStoppedCopy() {
        val (api, _) = stopped()
        val account = assertNotNull(api.snapshot.account)
        assertFalse(account.serverStopped)
        assertFalse(askingSectionsOffered(account))
        val sections = body("SettingsScreens.kt", "internal fun SettingsSections(")
        assertTrue("if (askingSectionsOffered(account) && !account.serverStopped) SettingsCard { ChangePasswordSection(model, s, account) }" in sections)
    }

    /** The five cards of Settings that would ask the server. */
    private val askingCards = listOf("TwoStepSection(", "DevicesSection(", "RecoverySection(", "ChangePasswordSection(", "DeleteAccountSection(")

    /** The sections' line that draws [card]. */
    private fun cardLine(sections: String, card: String): String = sections.lines().single { card in it }.trim()

    /**
     * Settings of a stopped copy leaves out what would ask the server: two-step sign-in, devices, recovery, the password
     * change and the account's deletion, each drawn only where the function allows. The same copy before the stop offers
     * them. The backup, the storage, autofill, quick unlock and the policy are drawn under no condition of the stop.
     */
    @Test
    fun settingsOfAStoppedCopyLeavesOutWhatWouldAskTheServer() {
        val api = FakeScenes.onPlatform(AppPlatform.ANDROID, FakeScene.LOCKED)
        val m = TrustModel(api, CoroutineScope(Dispatchers.Unconfined), BuildConstants.JOIN_BASE, { 0L })
        m.run({ unlock(assertNotNull(snapshot.locked), FakeScenes.PASSWORD) })
        assertEquals(AppPhase.UNLOCKED, api.snapshot.phase)
        assertTrue(askingSectionsOffered(assertNotNull(api.snapshot.account)), "before the stop: offered")
        api.script.jumpStopsTheCopy()
        m.onSnapshot(api.snapshot)
        val account = assertNotNull(api.snapshot.account)
        assertTrue(account.restoredStop.isNotEmpty())
        assertFalse(account.serverStopped)
        assertFalse(askingSectionsOffered(account), "stopped: left out")

        val sections = body("SettingsScreens.kt", "internal fun SettingsSections(")
        for (card in askingCards) {
            assertTrue(cardLine(sections, card).startsWith("if (askingSectionsOffered(account)"), "$card: asks the function first")
        }
        for (card in listOf("VaultBackupSection(model)", "StorageSection(model)", "AutofillTrustSection()", "QuickUnlockSection(", "PolicySection(")) {
            assertFalse("askingSectionsOffered" in cardLine(sections, card), "$card: under no condition of the stop")
        }
    }

    /**
     * A fork, or a session the server ended, over a stopped copy: the copy still carries the stop, so Settings leaves out
     * the same five cards (the password change is also left out by the server's own stop there).
     */
    @Test
    fun aForkOrAnEndedSessionWithTheStopLeavesOutTheSameCards() {
        val (forked, fm) = stopped()
        forked.script.cardForked()
        fm.onSnapshot(forked.snapshot)
        assertIs<InstanceCardState.Stopped>(forked.snapshot.instance?.card)
        assertFalse(askingSectionsOffered(assertNotNull(forked.snapshot.account)), "a fork with the stop")

        val (ended, em) = stopped()
        ended.script.sessionEndedByServer()
        em.onSnapshot(ended.snapshot)
        em.run({ unlock(assertNotNull(snapshot.locked), FakeScenes.PASSWORD) })
        em.onSnapshot(ended.snapshot)
        val account = assertNotNull(ended.snapshot.account)
        assertTrue(account.signedOutByServer, "open read-only")
        assertFalse(askingSectionsOffered(account), "an ended session with the stop")
    }

    /** The forgetting after a deletion of unknown outcome, on the lock screen of a stopped copy: offered, and it ends the copy. */
    @Test
    fun theForgettingAfterAnUnknownDeletionIsOfferedAndEndsTheStop() {
        val (api, m) = stopped()
        m.act { lock() }
        api.script.deletionOutcomeUnknown = true
        api.script.changed()
        m.onSnapshot(api.snapshot)
        assertTrue(assertNotNull(api.snapshot.locked).deletionOutcomeUnknown, "the lock screen offers it")
        val check = assertNotNull(api.forgetAfterUnknownDeletionCheck())
        assertNull(check.unsentChanges, "locked: cannot tell")
        assertEquals(PlainResult.DONE, runBlocking { api.forgetAfterUnknownDeletion(check) })
        assertEquals(AppPhase.ENTRY, api.snapshot.phase)
        api.script.signedInAs(api.script.publicInstance.accounts.values.single())
        assertEquals(emptyList(), assertNotNull(api.snapshot.account).restoredStop, "the stop went with the copy")
    }

    /**
     * An attached file's Save on a stopped copy opens no picker (which would leave an empty document behind) and begins no
     * excursion: it says the content's own line for a stopped server at the tap. On a copy that is not stopped it opens
     * the picker as before.
     */
    @Test
    fun anAttachedFilesSaveOnAStoppedCopyOpensNoPicker() {
        val api = FakeScenes.onPlatform(AppPlatform.ANDROID, FakeScene.LOCKED)
        val m = TrustModel(api, CoroutineScope(Dispatchers.Unconfined), BuildConstants.JOIN_BASE, { 0L })
        m.run({ unlock(assertNotNull(snapshot.locked), FakeScenes.PASSWORD) })
        val before = restoredStopHolds(assertNotNull(api.snapshot.account))
        assertFalse(before)
        assertTrue(attachmentSaveOpensPicker(before), "not stopped: the picker opens")
        api.script.jumpStopsTheCopy()
        m.onSnapshot(api.snapshot)
        val after = restoredStopHolds(assertNotNull(api.snapshot.account))
        assertTrue(after, "what the app provides as the stop")
        assertFalse(attachmentSaveOpensPicker(after), "stopped: no picker")

        val detail = body("VaultItemsScreens.kt", "private fun AttachmentsOnDetail(")
        assertTrue("val copyStopped = LocalRestoredStop.current" in detail)
        val button = detail.substringAfter("Quieter(UiText.ph(Placeholder.ATTACHMENT_SAVE)) {")
        val asks = button.indexOf("if (!attachmentSaveOpensPicker(copyStopped)) {")
        assertTrue(asks >= 0, "the button asks the function")
        assertTrue(asks < button.indexOf("ExternalExcursion.begin()") && asks < button.indexOf("saver.launch(a.name)"), "before the excursion and the picker")
        val refused = button.substring(asks).substringBefore("} else {")
        assertTrue("answer = UiText.ph(Placeholder.ATTACHMENT_SAVE_COPY_STOPPED).shown()" in refused, "the file's own line, said at the tap")
        assertFalse("saver.launch" in refused || "ExternalExcursion" in refused)
    }

    /** An item's attached file on a stopped copy is still listed on its detail by name and size; only its Save refuses. */
    @Test
    fun anItemsAttachedFileIsStillListed() {
        val (api, m) = stopped()
        val fake = assertNotNull(api.fakeContent)
        val id = fake.seedLogin(FakeVaultContent.PERSONAL_VAULT_ID, "Bank", "me", "pw", "https://bank.example")
        fake.seedAttachment(id, "a.bin", byteArrayOf(1, 2, 3))
        val d = assertNotNull(assertNotNull(m.content.value).itemDetail(id))
        assertEquals(listOf("a.bin"), d.attachments.map { it.name })
        val detail = body("VaultItemsScreens.kt", "private fun AttachmentsOnDetail(")
        assertTrue("if (d.attachments.isEmpty()) return" in detail && "serverStopped" !in detail && "canSave" !in detail)
        assertTrue("Text(a.name + " in detail && "sizeText(a.size)" in detail, "listed by name and size")
        assertTrue("c.readAttachment(d.itemId, a.id)" in detail)
    }
}
