package io.silencelen.andvari.core.iphone

import io.silencelen.andvari.core.app.AppApi
import io.silencelen.andvari.core.app.AppPhase
import io.silencelen.andvari.core.app.AppSnapshot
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
import kotlin.test.assertTrue

/** [s] as the content says it while it is busy, all else as it was. */
internal fun busyContentState(s: ContentState): ContentState = ContentState(
    revision = s.revision, items = s.items, query = s.query, vaults = s.vaults, vaultNotices = s.vaultNotices, sync = s.sync,
    queued = s.queued, serverStopped = s.serverStopped, syncing = s.syncing, busy = true, error = s.error, notice = s.notice,
    trash = s.trash, history = s.history, attachmentDraft = s.attachmentDraft, upload = s.upload, held = s.held, copying = s.copying,
    csvImport = s.csvImport, exporting = s.exporting, health = s.health, pendingSaves = s.pendingSaves, appliedSaves = s.appliedSaves,
    deletedVaults = s.deletedVaults, space = s.space, storage = s.storage, noticeKind = s.noticeKind, lockCut = s.lockCut,
    noticeToken = s.noticeToken, removingLine = s.removingLine,
)

/** The open vault's Settings page signs out as the lock screen does: the same press, the same question, the same calls. */
class IphoneSettingsSignOutTest {
    /**
     * The fake, its ends counted; its snapshot can say busy, its content can say busy (one wrapper per content, so the
     * content handed stays the same object until [gen] moves, when a new one is handed while the vault stays open), and this
     * phone's copy can be one that cannot be opened.
     */
    private class Api(val ends: Ends) : AppApi by ends {
        var busy = false
        var stateBusy = false
        var unopenable = false
        var gen = 0
        private var wrapped: Wrapped? = null
        private var wrappedGen = 0

        private val stuck: SignOutCheck by lazy {
            val c = assertNotNull(ends.fake.signOutCheck(), "the bed: the fake's check")
            SignOutCheck(1, false, c.origin, c.userId, unopenableCopy = true)
        }

        inner class Wrapped(val inner: VaultContent) : VaultContent by inner {
            override val state: ContentState get() = if (stateBusy) busyContentState(inner.state) else inner.state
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
                return if (w != null && w.inner === c && wrappedGen == gen) w else Wrapped(c).also {
                    wrapped = it
                    wrappedGen = gen
                }
            }

        override fun signOutCheck(): SignOutCheck? = if (unopenable) stuck else ends.signOutCheck()
    }

    private class Bed {
        val crashes = Crashes()
        val ends = Ends(fake(FakeScene.VAULTS))
        val api = Api(ends)
        var now = 0L
        val m = model(api, crashes, { now })
        val screens = IphoneScreens(m, crashes.scope, {})
        val actions = screens.actions

        init {
            seen()
        }

        fun seen() = m.onSnapshot(api.snapshot)
        fun all(list: IphoneRowList = screens.rows): List<IphoneRow> = ArrayList<IphoneRow>().also { out -> IphoneForm.walk(list.rows) { out += it } }
        fun ids(list: IphoneRowList = screens.rows): List<String> = all(list).map { it.id }.filter { !it.startsWith("frame.") }
        fun press(id: String, list: IphoneRowList = screens.rows): IphoneRow.Press = assertIs<IphoneRow.Press>(all(list).single { it.id == id }, id)
        fun ask(id: String = ASK): IphoneRow.Ask = assertIs<IphoneRow.Ask>(all().single { it.id == id }, id)
        fun tap(id: String) {
            press(id).tap.press(emptyMap())
            seen()
        }

        fun tap(p: IphoneRow.Press) {
            p.tap.press(emptyMap())
            seen()
        }

        fun open() {
            tap(SETTINGS)
            assertTrue(m.settingsOnShow(), "the bed: the page")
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

        /** The lock screen's snapshot, read over a lock and an unlock: the vault is open again after it. */
        fun lockedSnapshot(): AppSnapshot {
            lock()
            val s = api.snapshot
            assertNotNull(s.locked, "the bed: locked")
            unlock()
            return s
        }

        /** The lock screen built over [locked] with the model as it stands now: its sign-out's rows. */
        fun lockSignOut(locked: AppSnapshot): List<IphoneRow> {
            val l = IphoneLockRows.locked(IphoneForm(m, null, {}, {}), m, "case", { locked }, actions)
            return all(l).filter { it.id.startsWith(LOCK_SIGN_OUT) && it.id != "lock.signOutGap" }
        }

        /** The page's sign-out's rows. */
        fun pageSignOut(): List<IphoneRow> = all().filter { it.id.startsWith(SIGN_OUT) }

        fun busyList(): IphoneRowList {
            api.busy = true
            val s = api.snapshot
            api.busy = false
            return IphoneVaultRows.open(IphoneForm(m, null, {}, {}), m, "case", { s }, actions) { it }
        }
    }

    private companion object {
        const val SETTINGS = "vault.settings"
        const val BACK = "vault.settings.back"
        const val LOCK = "vault.settings.lock"
        const val SIGN_OUT = "vault.settings.signOut"
        const val ASK = "vault.settings.signOutAsk"
        const val LOCK_SIGN_OUT = "lock.signOut"
        const val LOCK_ASK = "lock.signOutAsk"
        const val HOLD_MS = IphoneTrustModel.SIGN_OUT_SECOND_YES_HOLD_MS
    }

    /** What a row shows and does, its id left out. */
    private fun shape(r: IphoneRow): String = when (r) {
        is IphoneRow.Ask -> "ask|${r.question.shown()}|${r.over}|${shape(r.yes)}|${shape(r.no)}|${r.body.map { shape(it) }}"
        is IphoneRow.Line -> "line|${r.text.shown()}|${r.look}"
        is IphoneRow.Press -> "press|${r.label.shown()}|${r.style}|${r.enabled}"
        else -> "other|${r::class.simpleName}"
    }

    private fun shapes(rows: List<IphoneRow>): List<String> = rows.map { shape(it) }

    /** Attack: the press missing, twice, out of place, worded otherwise than the lock screen's, or pressable while busy. */
    @Test
    fun thePressStandsDirectlyAfterTheLockAsTheLockScreensPress() {
        val b = Bed()
        val locked = b.lockedSnapshot()
        b.open()
        val ids = b.ids()
        assertEquals(1, ids.count { it == SIGN_OUT }, "once: $ids")
        assertEquals(ids.indexOf(LOCK) + 1, ids.indexOf(SIGN_OUT), "directly after the lock: $ids")
        assertEquals(SIGN_OUT, ids.last(), "the page's last row: $ids")
        val lockScreen = b.lockSignOut(locked)
        assertEquals(listOf(LOCK_SIGN_OUT), lockScreen.map { it.id }, "the bed: the lock screen's press")
        assertEquals(shapes(lockScreen), shapes(b.pageSignOut()), "the lock screen's press")
        assertTrue(b.press(SIGN_OUT).enabled, "free: enabled")

        assertFalse(b.press(SIGN_OUT, b.busyList()).enabled, "the app busy: not enabled")
        b.api.stateBusy = true
        assertTrue(b.m.settingsOnShow(), "the bed: the same content")
        assertFalse(b.press(SIGN_OUT).enabled, "the content busy: not enabled")
        b.api.stateBusy = false
        assertTrue(b.press(SIGN_OUT).enabled, "free again")
        b.crashes.none()
    }

    /** Attack: the question drawn otherwise than the lock screen draws it, elsewhere than in the press's place, or under another id. */
    @Test
    fun pressedTheQuestionStandsInThePressesPlaceAsOnTheLockScreen() {
        val b = Bed()
        val locked = b.lockedSnapshot()
        b.open()
        val before = b.ids()
        b.tap(SIGN_OUT)
        assertEquals(SignOutStep.FIRST, b.actions.signOutAskShown.step, "open")
        val ids = b.ids()
        assertFalse(SIGN_OUT in ids, "the press is gone: $ids")
        assertEquals(before.indexOf(SIGN_OUT), ids.indexOf(ASK), "in the press's place: $ids")
        assertEquals(before.filter { it != SIGN_OUT }, ids.filter { !it.startsWith(SIGN_OUT) }, "the rest as it was")
        val lockScreen = b.lockSignOut(locked)
        assertEquals(LOCK_ASK, lockScreen.first().id, "the bed: the lock screen's question")
        assertEquals(shapes(lockScreen), shapes(b.pageSignOut()), "the lock screen's question")
        for (id in ids) assertTrue(id.startsWith("vault."), id)
        assertEquals(ids.distinct(), ids, "$ids")
        b.crashes.none()
    }

    /** Attack: the no leaving the question open, asking an end, or leaving the page otherwise than it stood. */
    @Test
    fun theNoClosesTheQuestionAndThePageStandsAsBefore() {
        val b = Bed()
        b.open()
        val before = b.ids()
        b.tap(SIGN_OUT)
        b.tap(b.ask().no)
        assertEquals(SignOutStep.CLOSED, b.actions.signOutAskShown.step)
        assertNull(b.m.signOutAskOpenNow)
        assertEquals(before, b.ids(), "the page as before")
        assertTrue(b.press(SIGN_OUT).enabled)
        assertEquals(0, b.ends.count("signOut"))
        b.crashes.none()
    }

    /** Attack: an end asked twice or before its hold, a page or a list left after the end, or a question back after a new sign-in. */
    @Test
    fun theYesInItsStepsSignsOutOnceAndANewSignInDrawsTheList() {
        val b = Bed()
        b.ends.fake.offlineSave("Bank")
        b.seen()
        b.open()
        b.tap(SIGN_OUT)
        b.tap(b.ask().yes)
        assertEquals(SignOutStep.SECOND, b.actions.signOutAskShown.step, "the second step")
        assertEquals(0, b.ends.count("signOut"), "nothing asked at the first yes")
        val second = b.ask().yes
        b.tap(second)
        assertEquals(0, b.ends.count("signOut"), "nothing before the hold")
        assertEquals(SignOutStep.SECOND, b.actions.signOutAskShown.step)
        b.now += HOLD_MS
        b.tap(b.ask().yes)
        assertEquals(1, b.ends.count("signOut"), "asked once")
        b.tap(second)
        assertEquals(1, b.ends.count("signOut"), "once")
        assertTrue(b.api.snapshot.phase != AppPhase.UNLOCKED, "signed out")
        assertFalse(b.m.settingsHeld, "the page is let go")
        val after = b.ids()
        assertFalse(after.any { it.startsWith(SETTINGS) }, "no page: $after")
        assertFalse(IphoneVaultRows.SEARCH in after, "no list: $after")

        signInThroughTheModel(b.ends.fake, b.m)
        b.seen()
        val ids = b.ids()
        assertTrue(IphoneVaultRows.SEARCH in ids, "the list: $ids")
        assertFalse(BACK in ids || ASK in ids, "$ids")
        assertEquals(SignOutStep.CLOSED, b.actions.signOutAskShown.step, "no question")
        assertNull(b.m.signOutAskOpenNow)
        b.crashes.none()
    }

    /** Attack: the changes' rows drawn otherwise than on the lock screen, or send first asking anything but one send. */
    @Test
    fun withChangesWaitingSendFirstAsksOneSendAsOnTheLockScreen() {
        val b = Bed()
        val locked = b.lockedSnapshot()
        b.ends.fake.offlineSave("Bank")
        b.seen()
        b.open()
        b.tap(SIGN_OUT)
        assertNotNull(b.actions.signOutAskShown.check?.sendFirstLabel, "the bed: a send is offered")
        assertEquals(shapes(b.lockSignOut(locked)), shapes(b.pageSignOut()), "the lock screen's rows")
        b.tap("$ASK.sendFirst")
        assertEquals(1, b.ends.count("sendFirst"), "one send")
        assertEquals(0, b.ends.count("signOut"), "no end")
        assertEquals(SignOutStep.FIRST, b.actions.signOutAskShown.step)
        assertEquals(shapes(b.lockSignOut(locked)), shapes(b.pageSignOut()), "the lock screen's rows after the send")
        b.crashes.none()
    }

    /** Attack: the copy that cannot be opened drawn otherwise than on the lock screen, or try again asking anything but one try. */
    @Test
    fun overACopyThatCannotBeOpenedTryAgainAsksOneTryAsOnTheLockScreen() {
        val b = Bed()
        val locked = b.lockedSnapshot()
        b.api.unopenable = true
        b.open()
        b.tap(SIGN_OUT)
        assertEquals(shapes(b.lockSignOut(locked)), shapes(b.pageSignOut()), "the lock screen's rows")
        b.tap("$ASK.tryAgain")
        assertEquals(1, b.ends.count("tryOpening"), "one try")
        assertEquals(0, b.ends.count("signOut"), "no end")
        b.crashes.none()
    }

    /** Attack: a question left open behind the page's way back, or one outliving a lock. */
    @Test
    fun theWayBackShutsTheQuestionAndALockClosesIt() {
        val b = Bed()
        b.open()
        b.tap(SIGN_OUT)
        assertIs<IphoneRow.Back>(b.all().single { it.id == BACK }, BACK).tap.press(emptyMap())
        b.seen()
        assertFalse(b.m.settingsOnShow(), "the list")
        assertEquals(SignOutStep.CLOSED, b.actions.signOutAskShown.step, "the way back shuts it")
        assertNull(b.m.signOutAskOpenNow)
        assertFalse(b.ids().any { it.contains("signOutAsk") }, "${b.ids()}")
        b.lock()
        val lockIds = b.ids()
        assertTrue(LOCK_SIGN_OUT in lockIds && LOCK_ASK !in lockIds, "the lock screen's press: $lockIds")
        b.unlock()
        b.open()
        assertTrue(SIGN_OUT in b.ids(), "the page's press again: ${b.ids()}")

        // A lock with the question open: the model closes it, and the lock screen shows its press.
        val c = Bed()
        c.open()
        c.tap(SIGN_OUT)
        c.lock()
        assertEquals(SignOutStep.CLOSED, c.actions.signOutAskShown.step, "the lock closes it")
        assertNull(c.m.signOutAskOpenNow)
        val ids = c.ids()
        assertTrue(LOCK_SIGN_OUT in ids && LOCK_ASK !in ids, "the lock screen's press: $ids")
        c.unlock()
        assertTrue(IphoneVaultRows.SEARCH in c.ids() && BACK !in c.ids(), "the list: ${c.ids()}")
        assertEquals(SignOutStep.CLOSED, c.actions.signOutAskShown.step)

        // The lock screen's own question does the same over an unlock and a new lock.
        val d = Bed()
        d.lock()
        d.tap(LOCK_SIGN_OUT)
        assertTrue(LOCK_ASK in d.ids(), "the bed: open on the lock screen")
        d.unlock()
        assertEquals(SignOutStep.CLOSED, d.actions.signOutAskShown.step, "the unlock closes it")
        d.lock()
        assertTrue(LOCK_SIGN_OUT in d.ids() && LOCK_ASK !in d.ids(), "${d.ids()}")
        b.crashes.none()
        c.crashes.none()
        d.crashes.none()
    }

    /**
     * Attack: the page let go by a new content while the vault stays open, its question left open at its second step and
     * drawn by no screen, so that Settings opened again shows it with the hold long over and one yes signs out.
     */
    @Test
    fun aNewContentLetsThePageGoAndShutsItsQuestion() {
        val b = Bed()
        b.ends.fake.offlineSave("Bank")
        b.seen()
        b.open()
        b.tap(SIGN_OUT)
        b.tap(b.ask().yes)
        assertEquals(SignOutStep.SECOND, b.actions.signOutAskShown.step, "the bed: the second step")
        val second = b.ask().yes
        b.now += HOLD_MS * 100

        b.api.gen++
        b.seen()
        assertEquals(AppPhase.UNLOCKED, b.api.snapshot.phase, "the bed: the vault stays open")
        assertFalse(b.m.settingsHeld, "the bed: the page is let go")
        assertEquals(SignOutStep.CLOSED, b.actions.signOutAskShown.step, "shut with the page")
        assertNull(b.m.signOutAskOpenNow, "no question open")

        b.open()
        val ids = b.ids()
        assertTrue(b.press(SIGN_OUT).enabled, "the press stands: $ids")
        assertFalse(ids.any { it.startsWith(ASK) }, "no question: $ids")
        b.tap(second)
        b.actions.confirmSignOutAsk()
        b.seen()
        assertEquals(0, b.ends.count("signOut"), "nobody signed out")
        assertEquals(AppPhase.UNLOCKED, b.api.snapshot.phase, "the vault stays open")
        b.crashes.none()
    }

    /** Attack: an id twice on either screen, at any step. */
    @Test
    fun noIdStandsTwiceOnEitherScreen() {
        val b = Bed()
        b.ends.fake.offlineSave("Bank")
        b.seen()
        b.open()
        val pageIds = ArrayList<List<String>>()
        pageIds += b.ids()
        b.tap(SIGN_OUT)
        pageIds += b.ids()
        b.tap(b.ask().yes)
        pageIds += b.ids()
        for (ids in pageIds) {
            assertEquals(ids.distinct(), ids, "$ids")
            for (id in ids) assertTrue(id.startsWith("vault."), id)
        }
        b.tap(b.ask().no)
        b.lock()
        val closed = b.ids()
        b.tap(LOCK_SIGN_OUT)
        val open = b.ids()
        for (ids in listOf(closed, open)) assertEquals(ids.distinct(), ids, "$ids")
        assertTrue(LOCK_ASK in open, "$open")
        b.crashes.none()
    }
}
