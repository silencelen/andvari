package io.silencelen.andvari.core.iphone

import io.silencelen.andvari.core.app.ActionResult
import io.silencelen.andvari.core.app.AppApi
import io.silencelen.andvari.core.app.AppPhase
import io.silencelen.andvari.core.app.AppSnapshot
import io.silencelen.andvari.core.app.ExportKind
import io.silencelen.andvari.core.app.ForgetServerCheck
import io.silencelen.andvari.core.app.InstanceApi
import io.silencelen.andvari.core.app.InstanceCardState
import io.silencelen.andvari.core.app.InstanceSnapshot
import io.silencelen.andvari.core.app.OpenedInvite
import io.silencelen.andvari.core.app.PlainResult
import io.silencelen.andvari.core.app.SignOutCheck
import io.silencelen.andvari.core.app.content.ContentState
import io.silencelen.andvari.core.app.content.VaultContent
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
 * The sign-out question of the open vault's Settings page over a copy stopped at a jump of the server's counter: under
 * the line about the backup file, the press that opens the backup export, as Android draws it.
 */
class IphoneSignOutBackupPressTest {
    /**
     * The fake, its ends counted: the snapshot and the content can say busy, the check can be replaced by another, every
     * export opened and every forgetting of a server is counted.
     */
    private class Api(val ends: Ends) : AppApi by ends {
        var busy = false
        var stateBusy = false
        var checkOver: SignOutCheck? = null
        val exports = ArrayList<ExportKind>()
        var forgets = 0
        private var wrapped: Wrapped? = null

        inner class Wrapped(val inner: VaultContent) : VaultContent by inner {
            override val state: ContentState get() = if (stateBusy) busyContentState(inner.state) else inner.state

            override suspend fun openExport(kind: ExportKind): ActionResult {
                exports += kind
                return inner.openExport(kind)
            }
        }

        override val snapshot: AppSnapshot
            get() {
                val s = ends.snapshot
                return if (busy) AppSnapshot(s.phase, s.entry, s.locked, s.account, s.instance, s.oldData, true) else s
            }

        override val content: VaultContent?
            get() {
                val c = ends.content ?: return null
                val w = wrapped
                return if (w != null && w.inner === c) w else Wrapped(c).also { wrapped = it }
            }

        override fun signOutCheck(): SignOutCheck? = checkOver ?: ends.signOutCheck()

        override val instance: InstanceApi = object : InstanceApi by ends.instance {
            override suspend fun forgetServer(instance: InstanceSnapshot): PlainResult {
                forgets++
                return ends.instance.forgetServer(instance)
            }

            override suspend fun forgetServerConfirmed(check: ForgetServerCheck): PlainResult {
                forgets++
                return ends.instance.forgetServerConfirmed(check)
            }

            override suspend fun forgetServerAtNewAddress(card: InstanceCardState.Moved): PlainResult {
                forgets++
                return ends.instance.forgetServerAtNewAddress(card)
            }

            override suspend fun forgetServerAtNewAddressConfirmed(check: ForgetServerCheck): PlainResult {
                forgets++
                return ends.instance.forgetServerAtNewAddressConfirmed(check)
            }
        }
    }

    private class Bed(scene: FakeScene = FakeScene.VAULTS, stopped: Boolean = true, waiting: Boolean = false) {
        val crashes = Crashes()
        val ends = Ends(fake(scene))
        val api = Api(ends)
        var now = 0L
        val m = model(api, crashes, { now })
        val screens = IphoneScreens(m, crashes.scope, {})
        val actions = screens.actions

        init {
            if (waiting) ends.fake.offlineSave("Bank")
            if (stopped) assertNotNull(ends.fake.fakeContent, "the bed: the vault is open").stopAtJump()
            seen()
        }

        fun seen() = m.onSnapshot(api.snapshot)
        fun all(list: IphoneRowList = screens.rows): List<IphoneRow> = ArrayList<IphoneRow>().also { out -> IphoneForm.walk(list.rows) { out += it } }
        fun ids(list: IphoneRowList = screens.rows): List<String> = all(list).map { it.id }.filter { !it.startsWith("frame.") }
        fun press(id: String, list: IphoneRowList = screens.rows): IphoneRow.Press = assertIs<IphoneRow.Press>(all(list).single { it.id == id }, id)
        fun ask(): IphoneRow.Ask = assertIs<IphoneRow.Ask>(all().single { it.id == ASK }, ASK)
        fun tap(id: String) = tap(press(id))
        fun tap(p: IphoneRow.Press) {
            p.tap.press(emptyMap())
            seen()
        }

        /** Settings, and its sign-out question opened at its first step. */
        fun openAsk() {
            tap(SETTINGS)
            assertTrue(m.settingsOnShow(), "the bed: the page")
            tap(SIGN_OUT)
            assertEquals(SignOutStep.FIRST, actions.signOutAskShown.step, "the bed: the first step")
        }

        fun lock() {
            actions.lock()
            seen()
        }

        fun unlock() {
            m.run({ unlock(assertNotNull(snapshot.locked), FakeScenes.PASSWORD) })
            seen()
            assertEquals(AppPhase.UNLOCKED, api.snapshot.phase, "the bed: opened")
        }

        fun busyList(): IphoneRowList {
            api.busy = true
            val s = api.snapshot
            api.busy = false
            return IphoneVaultRows.open(IphoneForm(m, null, {}, {}), m, "case", { s }, actions) { it }
        }

        /** Nothing ended, nothing forgotten. */
        fun noEnd(what: String) {
            assertEquals(0, ends.count("signOut"), "$what: no sign-out asked")
            assertEquals(0, ends.count("switch"), "$what: no switch asked")
            assertEquals(0, api.forgets, "$what: no server forgotten")
            assertEquals(0, ends.count("forgetUnknown") + ends.count("forgetEarlier") + ends.count("removeHeld"), "$what: nothing forgotten")
            assertEquals(AppPhase.UNLOCKED, api.snapshot.phase, "$what: the vault stays open")
        }
    }

    private companion object {
        const val SETTINGS = "vault.settings"
        const val SIGN_OUT = "vault.settings.signOut"
        const val ASK = "vault.settings.signOutAsk"
        const val BACKUP = "vault.settings.signOutAsk.backup"
        const val RESTORED = "vault.settings.signOutAsk.line.0"
        const val LOCK_SIGN_OUT = "lock.signOut"
        const val LOCK_ASK = "lock.signOutAsk"
    }

    private fun isBackupPress(r: IphoneRow): Boolean =
        r is IphoneRow.Press && (r.label as? IphoneText.Ph)?.placeholder == IphonePlaceholder.EXPORT_BACKUP

    /** Attack: the press drawn without the line about the backup file, with the phone locked, at the second step, or for a switch. */
    @Test
    fun thePressStandsOnlyOverTheRestoredLineAtTheFirstStepWithTheVaultOpen() {
        val b = Bed()
        b.openAsk()
        assertNotNull(b.actions.signOutAskShown.check?.restoredLine, "the bed: the line about the backup file")
        val ids = b.ids()
        assertTrue(RESTORED in ids, "the line: $ids")
        assertEquals(1, ids.count { it == BACKUP }, "drawn once: $ids")
        b.crashes.none()

        // No line about the backup file: no press.
        val plain = Bed(stopped = false)
        plain.openAsk()
        assertNull(plain.actions.signOutAskShown.check?.restoredLine, "the bed: no stop")
        assertFalse(BACKUP in plain.ids(), "no stop: ${plain.ids()}")
        assertFalse(plain.all().any { it.id.startsWith(ASK) && isBackupPress(it) }, "no stop: no backup press in the question")
        plain.crashes.none()

        // The second step: the line stays, the press does not.
        val second = Bed()
        second.openAsk()
        second.tap(second.ask().yes)
        assertEquals(SignOutStep.SECOND, second.actions.signOutAskShown.step, "the bed: the second step")
        assertNotNull(second.actions.signOutAskShown.check?.restoredLine, "the bed: still stopped")
        assertFalse(BACKUP in second.ids(), "the second step: ${second.ids()}")
        assertFalse(second.all().any { it.id.startsWith(ASK) && isBackupPress(it) }, "the second step: no backup press")
        second.noEnd("the second step")
        second.crashes.none()

        // The phone locked: the lock screen's question says the line, with no press.
        val locked = Bed()
        locked.lock()
        locked.tap(LOCK_SIGN_OUT)
        assertEquals(SignOutStep.FIRST, locked.actions.signOutAskShown.step, "the bed: open on the lock screen")
        assertNotNull(locked.actions.signOutAskShown.check?.restoredLine, "the bed: the line while locked")
        val lockIds = locked.ids()
        assertTrue("$LOCK_ASK.line.0" in lockIds, "the line: $lockIds")
        assertFalse(lockIds.any { it.startsWith(LOCK_ASK) && it.contains("backup") }, "locked: $lockIds")
        assertFalse(locked.all().any { isBackupPress(it) }, "locked: no backup press")
        locked.crashes.none()

        // A switch's question over a stopped copy: no press anywhere.
        val sw = Bed(FakeScene.OPENED_OTHER_INSTANCE, stopped = false)
        sw.ends.fake.fakeContent?.stopAtJump()
        sw.seen()
        val opened = assertIs<OpenedInvite.OtherInstance>(sw.api.snapshot.account?.opened)
        sw.m.switchAsk(opened).open()
        assertTrue(sw.actions.signOutAskShown.switching, "the bed: the switch's question")
        assertFalse(sw.all().any { isBackupPress(it) }, "a switch: no backup press: ${sw.ids()}")
        assertFalse(sw.ids().any { it.contains("signOutAsk.backup") }, "a switch: ${sw.ids()}")
        sw.crashes.none()
    }

    /** Attack: the press out of place, of another weight or worded otherwise than Android's. */
    @Test
    fun thePressStandsDirectlyUnderTheRestoredLineInTheSecondWeight() {
        for (waiting in listOf(false, true)) {
            val b = Bed(waiting = waiting)
            b.openAsk()
            val ask = b.ask()
            val body = ask.body.map { it.id }
            val at = body.indexOf(RESTORED)
            assertTrue(at >= 0, "waiting $waiting: the line: $body")
            assertEquals(at + 1, body.indexOf(BACKUP), "waiting $waiting: directly under the line: $body")
            // Every other line of the words and every other press of the question stands under it.
            val after = body.drop(at + 2)
            assertEquals(body.filter { it.startsWith("$ASK.line.") && it != RESTORED }, after.filter { it.startsWith("$ASK.line.") }, "waiting $waiting: $body")
            assertEquals(body.filter { it == "$ASK.sendFirst" || it == "$ASK.tryAgain" }, after.filter { it == "$ASK.sendFirst" || it == "$ASK.tryAgain" }, "waiting $waiting: $body")
            val p = b.press(BACKUP)
            assertEquals(IphonePressStyle.SECOND, p.style, "waiting $waiting: the second weight")
            assertEquals(IphonePlaceholder.EXPORT_BACKUP, assertIs<IphoneText.Ph>(p.label, "waiting $waiting: its words").placeholder)
            assertTrue(p.enabled, "waiting $waiting: enabled")
            assertEquals(1, b.all().count { it.id.startsWith(ASK) && isBackupPress(it) }, "waiting $waiting: one press")
            assertEquals(IphonePressStyle.DANGER, ask.yes.style, "waiting $waiting: the yes as before")
            b.crashes.none()
        }
    }

    /** Attack: the tap leaving the question open, asking an end or a forgetting, or asking the export twice or of another kind. */
    @Test
    fun theTapClosesTheQuestionAsksNoEndAndOpensTheBackupOnce() {
        val b = Bed()
        b.openAsk()
        val p = b.press(BACKUP)
        b.tap(p)
        assertEquals(listOf(ExportKind.BACKUP), b.api.exports, "the backup export, once")
        assertNotNull(b.m.contentState.value?.exporting, "the export's page, as Settings' own Backup opens it")
        assertEquals(SignOutStep.CLOSED, b.actions.signOutAskShown.step, "the question closed")
        assertNull(b.m.signOutAskOpenNow, "no question open")
        assertFalse(b.ids().any { it.startsWith(ASK) }, "${b.ids()}")
        b.noEnd("the tap")
        b.tap(p)
        b.actions.confirmSignOutAsk()
        b.seen()
        assertEquals(listOf(ExportKind.BACKUP), b.api.exports, "still once")
        b.noEnd("a second tap")
        b.crashes.none()
    }

    /** Attack: the press pressable while the engine or the content is busy, or a tap then asking anything. */
    @Test
    fun thePressIsOffWhileTheEngineOrTheContentIsBusy() {
        val b = Bed()
        b.openAsk()
        assertTrue(b.press(BACKUP).enabled, "the bed: free")
        assertFalse(b.press(BACKUP, b.busyList()).enabled, "the engine busy: off")
        b.api.stateBusy = true
        assertTrue(b.m.settingsOnShow(), "the bed: the same content")
        val off = b.press(BACKUP)
        assertFalse(off.enabled, "the content busy: off")
        b.tap(off)
        assertTrue(b.api.exports.isEmpty(), "nothing asked while busy")
        assertEquals(SignOutStep.FIRST, b.actions.signOutAskShown.step, "the question stays")
        b.api.stateBusy = false
        assertTrue(b.press(BACKUP).enabled, "free again")
        b.noEnd("busy")
        b.crashes.none()
    }

    /** Attack: a tap kept from a list that showed another question reaching the export, a sign-out or a forgetting. */
    @Test
    fun aTapKeptFromAnotherQuestionAsksNothing() {
        // The check changed before the question read it again: nothing is asked, and the question shows the new check.
        val c = Bed()
        c.openAsk()
        val keptC = c.press(BACKUP)
        val was = assertNotNull(c.actions.signOutAskShown.check)
        val other = SignOutCheck(was.unsentChanges, was.canSendFirst, was.origin, was.userId, restoredStop = true)
        c.api.checkOver = other
        keptC.tap.press(emptyMap())
        assertTrue(c.api.exports.isEmpty(), "a changed check: no export")
        assertEquals(SignOutStep.FIRST, c.actions.signOutAskShown.step, "a changed check: the first step again")
        assertSame(other, c.actions.signOutAskShown.check, "a changed check: shown")
        c.noEnd("a changed check")
        c.crashes.none()

        // The line about the backup file gone: no press, and the kept tap asks nothing.
        val g = Bed()
        g.openAsk()
        val keptG = g.press(BACKUP)
        val w = assertNotNull(g.actions.signOutAskShown.check)
        g.api.checkOver = SignOutCheck(w.unsentChanges, w.canSendFirst, w.origin, w.userId)
        g.seen()
        g.m.signOutAskOpenNow?.refresh()
        assertFalse(BACKUP in g.ids(), "the line gone: ${g.ids()}")
        g.tap(keptG)
        assertTrue(g.api.exports.isEmpty(), "the line gone: no export")
        g.noEnd("the line gone")
        g.crashes.none()

        // The question moved to its second step.
        val s = Bed()
        s.openAsk()
        val keptS = s.press(BACKUP)
        s.tap(s.ask().yes)
        assertEquals(SignOutStep.SECOND, s.actions.signOutAskShown.step, "the bed: the second step")
        s.tap(keptS)
        assertTrue(s.api.exports.isEmpty(), "the second step: no export")
        assertEquals(SignOutStep.SECOND, s.actions.signOutAskShown.step, "the second step stays")
        s.noEnd("the second step")
        s.crashes.none()

        // The question closed by its no.
        val n = Bed()
        n.openAsk()
        val keptN = n.press(BACKUP)
        n.tap(n.ask().no)
        n.tap(keptN)
        assertTrue(n.api.exports.isEmpty(), "closed: no export")
        assertNull(n.m.signOutAskOpenNow, "closed: none open")
        n.noEnd("closed")
        n.crashes.none()

        // The phone locked in between, opened again, Settings and its question opened again.
        val l = Bed()
        l.openAsk()
        val keptL = l.press(BACKUP)
        l.lock()
        l.unlock()
        l.openAsk()
        assertTrue(BACKUP in l.ids(), "the bed: the new question's press")
        keptL.tap.press(emptyMap())
        l.seen()
        assertTrue(l.api.exports.isEmpty(), "a lock in between: no export")
        assertEquals(SignOutStep.FIRST, l.actions.signOutAskShown.step, "a lock in between: the new question stays")
        l.noEnd("a lock in between")
        l.crashes.none()
    }

    /** Attack: the sign-out question standing again by itself once the backup's page is closed. */
    @Test
    fun theQuestionIsNotOpenAgainAfterTheBackupsPageCloses() {
        val b = Bed()
        b.openAsk()
        b.tap(BACKUP)
        assertNotNull(b.m.contentState.value?.exporting, "the bed: the export's page")
        b.actions.closeExport()
        b.seen()
        assertNull(b.m.contentState.value?.exporting, "the bed: the export closed")
        assertEquals(SignOutStep.CLOSED, b.actions.signOutAskShown.step, "no question")
        assertNull(b.m.signOutAskOpenNow, "none open")
        val ids = b.ids()
        assertFalse(ids.any { it.startsWith(ASK) }, "no question drawn: $ids")
        b.noEnd("after the export")
        b.crashes.none()
    }
}
