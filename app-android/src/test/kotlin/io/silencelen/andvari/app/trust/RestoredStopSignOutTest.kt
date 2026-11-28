package io.silencelen.andvari.app.trust

import io.silencelen.andvari.core.app.ActionResult
import io.silencelen.andvari.core.app.AppPhase
import io.silencelen.andvari.core.app.AppPlatform
import io.silencelen.andvari.core.app.CopyKey
import io.silencelen.andvari.core.app.ExportKind
import io.silencelen.andvari.core.app.LoginInput
import io.silencelen.andvari.core.app.OpenedInvite
import io.silencelen.andvari.core.app.PlainResult
import io.silencelen.andvari.core.app.ServerResult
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
 * The sign-out of a copy stopped at a jump of the server's change counter asks about the backup file first (decided on
 * 23 November 2026): the shared code's line stands first in every first confirmation, unlocked and locked, with the way to
 * the backup screen while the vault is open; where the stop is all it asks about, that one confirmation signs out.
 */
class RestoredStopSignOutTest {
    private fun at(scene: FakeScene): Pair<FakeAppApi, TrustModel> {
        val api = FakeScenes.onPlatform(AppPlatform.ANDROID, scene)
        val m = TrustModel(api, CoroutineScope(Dispatchers.Unconfined), BuildConstants.JOIN_BASE, { 0L })
        m.onSnapshot(api.snapshot)
        return api to m
    }

    /** The lock screen, then the master password: the vault is open, with one item. */
    private fun unlocked(): Pair<FakeAppApi, TrustModel> {
        val (api, m) = at(FakeScene.LOCKED)
        unlock(api, m)
        assertNotNull(api.fakeContent).seedLogin(FakeVaultContent.PERSONAL_VAULT_ID, "Bank", "me", "pw", "https://bank.example")
        return api to m
    }

    private fun unlock(api: FakeAppApi, m: TrustModel) {
        m.run({ unlock(assertNotNull(snapshot.locked), FakeScenes.PASSWORD) })
        assertEquals(AppPhase.UNLOCKED, api.snapshot.phase)
        m.onSnapshot(api.snapshot)
    }

    /** The copy stops, as at its first sync after the server's restore. */
    private fun FakeAppApi.stops(m: TrustModel) {
        script.jumpStopsTheCopy()
        m.onSnapshot(snapshot)
    }

    /** A login saved while the server does not answer: one change waits on this phone. */
    private fun FakeAppApi.offlineSave(name: String) {
        val c = assertNotNull(fakeContent)
        c.setOffline(true)
        assertEquals(ActionResult.Ok, runBlocking { c.saveLogin(null, LoginInput(name, "me", "pw-$name", listOf("https://$name.test"), "", "", false), null) })
    }

    /** The line about the backup file, as the phone draws it, named by its key. */
    private val keepSaves: List<String> get() = listOf(UiText.of(CopyKey.RESTORED_KEEP_SAVES).shown())

    private fun said(ask: SignOutAsk): List<String> = restoredLines(ask.check).map { it.shown() }

    private fun src(name: String) = File("src/main/kotlin/io/silencelen/andvari/app/trust/$name").readText()

    private fun body(file: String, start: String): String = src(file).substringAfter(start).substringBefore("\n}\n")

    @Test
    fun settingsAsksAboutTheBackupFileFirstAndItsOneConfirmationSignsOut() {
        val (api, m) = unlocked()
        api.stops(m)
        // Unconfirmed, the sign-out is refused and deletes nothing.
        assertEquals(PlainResult.UNSENT_NOT_CONFIRMED, runBlocking { api.signOut() })
        assertEquals(AppPhase.UNLOCKED, api.snapshot.phase)
        assertEquals(listOf("Bank"), assertNotNull(m.content.value).state.items.map { it.name })

        val ask = m.signOutAsk()
        ask.open()
        assertEquals(SignOutAsk.Step.FIRST, ask.step)
        assertEquals(keepSaves, said(ask), "the backup file's line first")
        assertNull(ask.check?.line, "no count's line: nothing waits")
        ask.confirm()
        assertEquals(AppPhase.ENTRY, api.snapshot.phase, "the one confirmation signs out")
        assertEquals(SignOutAsk.Step.CLOSED, ask.step)
    }

    @Test
    fun withOneChangeQueuedItSaysTheBackupLineThenTheCountAndAsksTwice() {
        val (api, m) = unlocked()
        api.offlineSave("Shop")
        api.stops(m)
        val ask = m.signOutAsk()
        ask.open()
        val check = assertNotNull(ask.check)
        assertEquals(keepSaves, said(ask), "the backup file's line, before the count's")
        assertEquals(CopyKey.RESTORED_UNSENT_ONE, check.line?.key)
        assertEquals(emptyList(), check.line?.values)
        assertNull(check.sendFirstLabel, "no \"Try sending them first\"")
        assertFalse(check.canSendFirst)
        ask.confirm()
        assertEquals(SignOutAsk.Step.SECOND, ask.step)
        assertEquals(AppPhase.UNLOCKED, api.snapshot.phase)
        assertEquals(CopyKey.RESTORED_UNSENT_ONE, ask.check?.line?.key, "the second confirmation says the count")
        ask.confirm()
        assertEquals(AppPhase.ENTRY, api.snapshot.phase)
    }

    @Test
    fun lockedItSaysTheBackupLineThenCannotTellOffersNoBackupAndAsksTwice() {
        val (api, m) = unlocked()
        api.stops(m)
        m.act { lock() }
        assertEquals(AppPhase.LOCKED, api.snapshot.phase)
        m.onSnapshot(api.snapshot)
        val ask = m.signOutAsk()
        ask.open()
        assertEquals(keepSaves, said(ask))
        assertEquals(CopyKey.RESTORED_UNSENT_UNKNOWN, ask.check?.line?.key)
        assertFalse(ask.offersBackup, "the backup screen needs the open vault")
        ask.confirm()
        assertEquals(SignOutAsk.Step.SECOND, ask.step)
        assertEquals(AppPhase.LOCKED, api.snapshot.phase)
        ask.confirm()
        assertEquals(AppPhase.ENTRY, api.snapshot.phase)
    }

    /** Locked: "Stay signed in" returns to the lock screen, whose Unlock leads to Settings and its "Vault backup". */
    @Test
    fun lockedTheWayOutLeadsThroughTheUnlockToTheBackup() {
        val (api, m) = unlocked()
        api.stops(m)
        m.act { lock() }
        m.onSnapshot(api.snapshot)
        val ask = m.signOutAsk()
        ask.open()
        assertFalse(ask.offersBackup)
        ask.close()
        assertEquals(AppPhase.LOCKED, api.snapshot.phase, "nothing deleted")
        unlock(api, m)
        val c = assertNotNull(m.content.value, "Settings' \"Vault backup\" is drawn")
        assertEquals(ActionResult.Ok, runBlocking { c.openExport(ExportKind.BACKUP) })
        assertEquals(ExportKind.BACKUP, c.state.exporting?.kind)
        val again = m.signOutAsk().also { it.open() }
        assertTrue(again.offersBackup, "and the sign-out offers it, now that the vault is open")
    }

    /**
     * The backup button acts only where it is offered: open, it closes the confirmation and opens the backup once; on the
     * lock screen of the same stopped copy, where it is not offered, it opens nothing and the first confirmation stays.
     */
    @Test
    fun theBackupButtonOpensNothingWhereItIsNotOffered() {
        val (api, m) = unlocked()
        api.stops(m)
        val open = m.signOutAsk()
        open.open()
        assertTrue(open.offersBackup)
        var opened = 0
        open.backupFirst { opened++ }
        assertEquals(1, opened, "offered: the backup opens")
        assertEquals(SignOutAsk.Step.CLOSED, open.step)

        m.act { lock() }
        assertEquals(AppPhase.LOCKED, api.snapshot.phase)
        m.onSnapshot(api.snapshot)
        val locked = m.signOutAsk()
        locked.open()
        assertFalse(locked.offersBackup)
        var lockedOpened = 0
        locked.backupFirst { lockedOpened++ }
        assertEquals(0, lockedOpened, "not offered: nothing opens")
        assertEquals(SignOutAsk.Step.FIRST, locked.step, "the first confirmation stays")
        assertEquals(AppPhase.LOCKED, api.snapshot.phase, "nothing deleted")
    }

    @Test
    fun theBackupButtonClosesTheConfirmationDeletesNothingAndOpensTheBackup() {
        val (api, m) = unlocked()
        api.stops(m)
        val c = assertNotNull(m.content.value)
        val ask = m.signOutAsk()
        ask.open()
        assertTrue(ask.offersBackup)
        assertTrue(ask.backupContent === c, "Settings' own content")
        var opened = false
        ask.backupFirst {
            opened = true
            assertEquals(ActionResult.Ok, runBlocking { c.openExport(ExportKind.BACKUP) })
        }
        assertTrue(opened)
        assertEquals(SignOutAsk.Step.CLOSED, ask.step)
        assertEquals(ExportKind.BACKUP, c.state.exporting?.kind)
        assertEquals(AppPhase.UNLOCKED, api.snapshot.phase)
        assertEquals(listOf("Bank"), c.state.items.map { it.name }, "the copy is still there")
        // It opens through Settings' own export, from outside the confirmation, which closes.
        val confirm = body("SignOutConfirm.kt", "internal fun SignOutConfirm(")
        assertTrue("rememberTransferActions(" in confirm.substringBefore("when (ask.step)"))
        assertTrue("ask.backupFirst { backup.export(ExportKind.BACKUP) }" in confirm)
        assertTrue("Placeholder.EXPORT_BACKUP" in confirm)
    }

    /** No such button where the vault is open but the check says no stop. */
    @Test
    fun aCopyThatIsNotStoppedAsksAsBefore() {
        val (stopped, sm) = unlocked()
        stopped.stops(sm)
        assertEquals(keepSaves, said(sm.signOutAsk().also { it.open() }), "the same scene with the stop says the line")

        val (api, m) = unlocked()
        val ask = m.signOutAsk()
        ask.open()
        assertEquals(emptyList(), said(ask))
        assertFalse(ask.offersBackup)
        assertFalse(assertNotNull(ask.check).needsConfirmation)
        ask.confirm()
        assertEquals(AppPhase.ENTRY, api.snapshot.phase, "one confirmation, as before")

        val (queued, qm) = unlocked()
        queued.offlineSave("Shop")
        val twice = qm.signOutAsk()
        twice.open()
        assertEquals(emptyList(), said(twice))
        assertFalse(twice.offersBackup)
        assertEquals(CopyKey.SIGN_OUT_SEND_FIRST, twice.check?.sendFirstLabel?.key)
        twice.confirm()
        assertEquals(SignOutAsk.Step.SECOND, twice.step, "a count asks twice, as before")
    }

    @Test
    fun aCheckTakenBeforeTheStopAndConfirmedAfterItIsRefusedAndAskedAgainWithTheLine() {
        val (api, m) = unlocked()
        val ask = m.signOutAsk()
        ask.open()
        assertEquals(emptyList(), said(ask))
        assertFalse(assertNotNull(ask.check).needsConfirmation)
        api.stops(m)
        ask.confirm()
        assertEquals(AppPhase.UNLOCKED, api.snapshot.phase, "refused: nothing deleted")
        assertEquals(SignOutAsk.Step.FIRST, ask.step, "the first confirmation again")
        assertEquals(keepSaves, said(ask), "with the new check's line")
        ask.confirm()
        assertEquals(AppPhase.ENTRY, api.snapshot.phase)
    }

    @Test
    fun aLockBetweenTheFirstStepAndTheConfirmationIsRefusedAndTheNewCheckHoldsTheLine() {
        val (api, m) = unlocked()
        api.stops(m)
        val ask = m.signOutAsk()
        ask.open()
        assertNull(ask.check?.line)
        api.lock()
        m.onSnapshot(api.snapshot)
        ask.confirm()
        assertEquals(AppPhase.LOCKED, api.snapshot.phase, "refused: nothing deleted")
        assertEquals(SignOutAsk.Step.FIRST, ask.step)
        assertEquals(keepSaves, said(ask))
        assertEquals(CopyKey.RESTORED_UNSENT_UNKNOWN, ask.check?.line?.key)
        ask.confirm()
        ask.confirm()
        assertEquals(AppPhase.ENTRY, api.snapshot.phase)
    }

    /** The account its server signed out, kept here: its first confirmation says the line too, and it asks twice. */
    @Test
    fun theKeptAccountsSignOutSaysTheBackupLineAndAsksTwice() {
        val (api, m) = unlocked()
        api.stops(m)
        api.script.sessionEndedByServer()
        api.signInAgain(assertNotNull(api.snapshot.locked))
        assertNotNull(api.snapshot.keptSignedOut)
        m.onSnapshot(api.snapshot)
        val ask = m.signOutAsk()
        ask.open()
        assertEquals(keepSaves, said(ask))
        assertEquals(CopyKey.RESTORED_UNSENT_UNKNOWN, ask.check?.line?.key)
        assertFalse(ask.offersBackup, "its copy is not open")
        ask.confirm()
        assertEquals(SignOutAsk.Step.SECOND, ask.step)
        ask.confirm()
        assertNull(api.snapshot.keptSignedOut)
    }

    @Test
    fun theSwitchSaysTheBackupLineOffersNoBackupAndWithNothingQueuedSwitchesInOneStep() {
        val (api, m) = at(FakeScene.OPENED_OTHER_INSTANCE)
        api.stops(m)
        val opened = assertIs<OpenedInvite.OtherInstance>(assertNotNull(api.snapshot.account).opened)
        assertEquals(ServerResult.UNSENT_NOT_CONFIRMED, runBlocking { api.links.switchInstance(opened) }, "unconfirmed, refused")
        assertNotNull(api.snapshot.account)
        val ask = m.switchAsk(opened).also { it.open() }
        assertEquals(keepSaves, said(ask))
        assertNull(ask.check?.line)
        assertNotNull(m.content.value, "the vault is open under the invitation")
        assertFalse(ask.offersBackup, "the invitation is the whole screen: a backup opened from it would not be seen")
        ask.confirm()
        assertNull(api.snapshot.account, "one step switches")
    }

    /** The invitation's Cancel returns to the account's pages, whose Settings hold "Vault backup". */
    @Test
    fun theSwitchsWayOutLeadsToTheAccountsPagesAndTheBackup() {
        val (api, m) = at(FakeScene.OPENED_OTHER_INSTANCE)
        api.stops(m)
        assertNotNull(assertNotNull(api.snapshot.account).opened)
        m.act { links.dismissOpened() }
        m.onSnapshot(api.snapshot)
        val account = assertNotNull(api.snapshot.account)
        assertNull(account.opened, "the account's pages are on show again")
        assertEquals(listOf(CopyKey.RESTORED_STOPPED, CopyKey.RESTORED_KEEP_SAVES, CopyKey.RESTORED_ASK_OPERATOR), account.restoredStop.map { it.key })
        val c = assertNotNull(m.content.value)
        assertEquals(ActionResult.Ok, runBlocking { c.openExport(ExportKind.BACKUP) })
        val ask = m.signOutAsk().also { it.open() }
        assertTrue(ask.offersBackup, "Settings' sign-out offers the backup")
        val switch = body("LinksScreens.kt", "private fun OpenedInviteBody(").substringAfter("is OpenedInvite.OtherInstance ->").substringBefore("is OpenedInvite.TrustGate ->")
        assertFalse("EXPORT_BACKUP" in switch, "no backup button on the switch's screen")
    }

    @Test
    fun theBackupLineStandsFirstInEveryFirstConfirmation() {
        val first = body("SignOutConfirm.kt", "internal fun SignOutConfirm(").substringAfter("SignOutAsk.Step.FIRST -> AlertDialog(").substringBefore("SignOutAsk.Step.SECOND ->")
        val restored = first.indexOf("for (line in restoredLines(ask.check)) Say(line, color = MaterialTheme.colorScheme.error)")
        val button = first.indexOf("if (backup != null && ask.offersBackup)")
        assertTrue(restored >= 0 && restored < button, "the line, then the backup right under it")
        assertTrue(button < first.indexOf("body?.let { Say(it) }"), "both before the body")
        assertTrue(first.indexOf("body?.let { Say(it) }") < first.indexOf("warning?.let") && first.indexOf("warning?.let") < first.indexOf("UnsentLines(ask, s)"))
        val switch = body("LinksScreens.kt", "private fun OpenedInviteBody(").substringAfter("is OpenedInvite.OtherInstance ->").substringBefore("is OpenedInvite.TrustGate ->")
        val line = switch.indexOf("for (line in restoredLines(ask.check)) Say(line, color = MaterialTheme.colorScheme.error)")
        assertTrue(line >= 0 && line < switch.indexOf("UnsentLines(ask, s)"), "right before the unsent lines on the switch's screen")
        assertTrue(switch.indexOf("Quiet(UiText.of(opened.signOutLine))") < line)
        val fn = src("SignOutConfirm.kt").substringAfter("internal fun restoredLines(").substringBefore("\n\n")
        assertTrue("check?.restoredLine?.let { UiText.of(it) }" in fn, "the shared code's line as handed")
        // What stays as it was.
        val second = body("SignOutConfirm.kt", "internal fun SecondSignOutConfirm(")
        assertTrue("val line = ask.check?.line ?: return" in second)
        assertTrue("UnsentLines(ask, s)" in switch)
    }
}
