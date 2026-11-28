package io.silencelen.andvari.app.trust

import io.silencelen.andvari.core.app.ActionResult
import io.silencelen.andvari.core.app.AppPhase
import io.silencelen.andvari.core.app.AppPlatform
import io.silencelen.andvari.core.app.AppSnapshot
import io.silencelen.andvari.core.app.CopyKey
import io.silencelen.andvari.core.app.ExportKind
import io.silencelen.andvari.core.app.InstanceCardState
import io.silencelen.andvari.core.app.content.ContentVaultState
import io.silencelen.andvari.core.app.content.FakeVaultContent
import io.silencelen.andvari.core.app.fake.FakeAppApi
import io.silencelen.andvari.core.app.fake.FakeScene
import io.silencelen.andvari.core.app.fake.FakeScenes
import io.silencelen.andvari.core.client.items.VaultAccess
import io.silencelen.andvari.core.client.items.VaultStanding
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
 * The three lines of a copy stopped at a jump of the server's change counter, above the open vault on every signed-in
 * page: as the shared code hands them and in its order, only where neither a fork nor a session the server ended is said
 * (those keep their own lines), through a lock and an unlock, and gone after a sign-out and a sign-in again.
 */
class RestoredStopLinesTest {
    private fun at(scene: FakeScene): Pair<FakeAppApi, TrustModel> {
        val api = FakeScenes.onPlatform(AppPlatform.ANDROID, scene)
        val m = TrustModel(api, CoroutineScope(Dispatchers.Unconfined), BuildConstants.JOIN_BASE, { 0L })
        m.onSnapshot(api.snapshot)
        return api to m
    }

    /** The lock screen, then the master password: the vault is open. */
    private fun unlocked(): Pair<FakeAppApi, TrustModel> {
        val (api, m) = at(FakeScene.LOCKED)
        unlock(api, m)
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

    private val stopKeys = listOf(CopyKey.RESTORED_STOPPED, CopyKey.RESTORED_KEEP_SAVES, CopyKey.RESTORED_ASK_OPERATOR)

    /** The three lines as the phone draws them, named by their keys. */
    private val stopShown: List<String> get() = stopKeys.map { UiText.of(it).shown() }

    private fun lines(s: AppSnapshot): List<String> = restoredStopLines(s, assertNotNull(s.account)).map { it.shown() }

    private fun src(name: String) = File("src/main/kotlin/io/silencelen/andvari/app/trust/$name").readText()

    @Test
    fun aStoppedCopySaysTheThreeLinesAboveTheVaultInTheirOrder() {
        val (api, m) = unlocked()
        api.stops(m)
        val s = api.snapshot
        val account = assertNotNull(s.account)
        assertEquals(stopKeys, account.restoredStop.map { it.key }, "the shared code hands the three")
        assertEquals(stopShown, lines(s))
        assertFalse(account.serverStopped)
        assertNull(stoppedLine(m, s, account), "no line of a fork or of an ended session")
        val c = assertNotNull(m.content.value)
        assertEquals(Placeholder.SYNC_STOPPED, assertIs<UiText.Ph>(syncLine(c.state)).placeholder)
        assertFalse(canSave(c.state))
    }

    @Test
    fun aForkSaysItsOwnLineAndNotTheStops() {
        val (api, m) = unlocked()
        api.stops(m)
        api.script.cardForked()
        m.onSnapshot(api.snapshot)
        val s = api.snapshot
        val account = assertNotNull(s.account)
        assertEquals(stopKeys, account.restoredStop.map { it.key }, "the stop still holds")
        assertIs<InstanceCardState.Stopped>(s.instance?.card, "the card says the fork (CARD_FORK)")
        assertTrue(account.serverStopped)
        assertNull(stoppedLine(m, s, account), "the card says it already")
        assertEquals(emptyList(), lines(s))
    }

    @Test
    fun aSessionTheServerEndedSaysItsOwnLineAndNotTheStops() {
        val (api, m) = unlocked()
        api.stops(m)
        api.script.sessionEndedByServer()
        assertTrue(assertNotNull(api.snapshot.locked).signedOutByServer)
        unlock(api, m)
        val s = api.snapshot
        val account = assertNotNull(s.account)
        assertTrue(account.signedOutByServer)
        assertEquals(stopKeys, account.restoredStop.map { it.key }, "the stop still holds")
        val ended = assertNotNull(stoppedLine(m, s, account), "the ended session's line")
        assertEquals((account.endLine?.let { UiText.of(it) } ?: UiText.ph(Placeholder.SIGNED_OUT_BY_SERVER_OPEN)).shown(), ended.shown())
        assertEquals(emptyList(), lines(s))
    }

    /** Each thing said before the stop keeps it from being said, by itself. */
    @Test
    fun eachStopSaidFirstHoldsTheLinesBackByItself() {
        assertTrue(restoredStopSaid(serverStopped = false, signedOutByServer = false, card = null))
        assertFalse(restoredStopSaid(serverStopped = true, signedOutByServer = false, card = null))
        assertFalse(restoredStopSaid(serverStopped = false, signedOutByServer = true, card = null))
        // The cards, as the fake's scenes make them.
        val (forked, fm) = unlocked()
        forked.script.cardForked()
        fm.onSnapshot(forked.snapshot)
        val stopped = assertIs<InstanceCardState.Stopped>(forked.snapshot.instance?.card)
        assertFalse(restoredStopSaid(serverStopped = false, signedOutByServer = false, card = stopped))
        val (damaged, dm) = unlocked()
        damaged.script.pinRecordDamaged(null)
        dm.onSnapshot(damaged.snapshot)
        val bad = assertIs<InstanceCardState.Damaged>(damaged.snapshot.instance?.card)
        assertFalse(restoredStopSaid(serverStopped = false, signedOutByServer = false, card = bad))
        // A card that says nothing of a stop lets the lines be said.
        val (plain, _) = unlocked()
        assertTrue(restoredStopSaid(serverStopped = false, signedOutByServer = false, card = assertNotNull(plain.snapshot.instance).card))
    }

    /** A damaged pin record over a stopped copy: the card's own lines, and not the stop's. */
    @Test
    fun aDamagedRecordSaysItsOwnLinesAndNotTheStops() {
        val (api, m) = unlocked()
        api.stops(m)
        api.script.pinRecordDamaged(null)
        m.onSnapshot(api.snapshot)
        val s = api.snapshot
        val account = assertNotNull(s.account)
        assertEquals(stopKeys, account.restoredStop.map { it.key }, "the stop still holds")
        assertIs<InstanceCardState.Damaged>(s.instance?.card)
        assertTrue(account.serverStopped, "the fake's damaged record sets the stop of the server")
        assertFalse(account.signedOutByServer)
        assertEquals(emptyList(), lines(s))
    }

    @Test
    fun aCopyThatIsNotStoppedSaysNoLine() {
        val (stopped, sm) = unlocked()
        stopped.stops(sm)
        assertEquals(stopShown, lines(stopped.snapshot), "the same scene with the stop says the three")
        val (api, _) = unlocked()
        assertEquals(emptyList(), assertNotNull(api.snapshot.account).restoredStop)
        assertEquals(emptyList(), lines(api.snapshot))
    }

    @Test
    fun theLinesStandThroughALockAndAnUnlock() {
        val (api, m) = unlocked()
        api.stops(m)
        m.act { lock() }
        assertEquals(AppPhase.LOCKED, api.snapshot.phase)
        unlock(api, m)
        assertEquals(stopShown, lines(api.snapshot))
        assertTrue(assertNotNull(m.content.value).state.serverStopped, "the copy opens stopped again")
    }

    /**
     * A shared vault whose history forked, in a stopped copy: the lines stand, its items read, and the backup and the
     * sign-out are reached. Under the stop the content says the vault is stopped, which says more than its fork.
     */
    @Test
    fun aForkedSharedVaultInAStoppedCopy() {
        val (api, m) = unlocked()
        val fake = assertNotNull(api.fakeContent)
        fake.addSharedVault("v-family", "Family", VaultAccess.ROLE_WRITER, VaultStanding.FROZEN)
        val id = fake.seedLogin("v-family", "Garage", "me", "pw", "https://garage.example")
        val c = assertNotNull(m.content.value)
        assertEquals(ContentVaultState.FROZEN, c.state.vaults.single { it.vaultId == "v-family" }.access, "its history forked")
        api.stops(m)
        assertEquals(stopShown, lines(api.snapshot))
        assertEquals(ContentVaultState.STOPPED, c.state.vaults.single { it.vaultId == "v-family" }.access)
        assertTrue("Garage" in c.state.items.map { it.name })
        assertNotNull(c.itemDetail(id), "its items read")
        assertEquals(ActionResult.Ok, runBlocking { c.openExport(ExportKind.BACKUP) })
        assertNotNull(c.state.exporting, "the backup screen opens")
        c.closeExport()
        val ask = m.signOutAsk()
        ask.open()
        assertNotNull(ask.check, "the sign-out is asked")
        assertEquals(SignOutAsk.Step.FIRST, ask.step)
    }

    @Test
    fun afterASignOutAndASignInAgainNoLine() {
        val (api, m) = unlocked()
        api.stops(m)
        assertEquals(stopShown, lines(api.snapshot))
        m.act { lock() }
        val ask = m.signOutAsk()
        ask.open()
        ask.confirm()
        ask.confirm()
        assertEquals(AppPhase.ENTRY, api.snapshot.phase)
        api.script.signedInAs(api.script.publicInstance.accounts.values.single())
        m.onSnapshot(api.snapshot)
        assertEquals(AppPhase.UNLOCKED, api.snapshot.phase)
        assertEquals(emptyList(), assertNotNull(api.snapshot.account).restoredStop)
        assertEquals(emptyList(), lines(api.snapshot))
    }

    @Test
    fun theAccountsLinesDrawTheStopsRightAfterTheStoppedLine() {
        val lines = src("AccountScreens.kt").substringAfter("private fun AccountLines(").substringBefore("\n}\n")
        val stopped = lines.indexOf("stoppedLine(model, s, account)?.let { Say(it, color = MaterialTheme.colorScheme.error) }")
        val restored = lines.indexOf("for (line in restoredStopLines(s, account)) Say(line, color = MaterialTheme.colorScheme.error)")
        assertTrue(stopped > 0 && restored > stopped, "after the line of a fork or an ended session")
        assertTrue(restored < lines.indexOf("SaidHere(model, s)"), "and before what an intent answered")
        val fn = src("AccountScreens.kt").substringAfter("internal fun restoredStopLines(").substringBefore("\n\n")
        assertTrue("account.restoredStop.map { UiText.of(it) }" in fn, "each line as the shared code hands it")
    }

    /** Already so: a stopped copy's Settings holds "Vault backup" and "Sign out", and its lock screen "Sign out". */
    @Test
    fun settingsAndTheLockScreenOfAStoppedCopyHoldTheBackupAndTheSignOut() {
        val (api, m) = unlocked()
        api.stops(m)
        assertNotNull(m.content.value, "Settings' \"Vault backup\" is drawn while the vault is open")
        val screens = src("AccountScreens.kt")
        val settings = screens.substringAfter("private fun AccountSettingsPage(").substringBefore("\n}\n")
        assertTrue("SettingsSections(model, s, account)" in settings && "SignOutButton(model, s)" in settings)
        val sections = src("SettingsScreens.kt").substringAfter("internal fun SettingsSections(").substringBefore("\n}\n")
        assertTrue("\n    VaultBackupSection(model)\n" in sections, "the backup, under no condition of the stop")
        val backup = src("VaultHome.kt").substringAfter("internal fun VaultBackupSection(").substringBefore("\n}\n")
        assertTrue("val c = content ?: return" in backup && "t.export(ExportKind.BACKUP)" in backup)
        val lock = screens.substringAfter("internal fun LockScreen(").substringBefore("\n}\n")
        assertTrue(lock.trimEnd().removeSuffix("}").trimEnd().endsWith("\n        SignOutButton(model, s)"), "the lock screen's last button, under no condition")
    }
}
