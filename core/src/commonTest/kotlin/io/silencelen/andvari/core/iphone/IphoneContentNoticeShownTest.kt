package io.silencelen.andvari.core.iphone

import io.silencelen.andvari.core.app.AppApi
import io.silencelen.andvari.core.app.AppPhase
import io.silencelen.andvari.core.app.content.ContentNoticeKind
import io.silencelen.andvari.core.app.content.ContentState
import io.silencelen.andvari.core.app.content.FakeVaultContent
import io.silencelen.andvari.core.app.content.LockCutKind
import io.silencelen.andvari.core.app.content.VaultContent
import io.silencelen.andvari.core.app.fake.FakeAppApi
import io.silencelen.andvari.core.app.fake.FakeScene
import io.silencelen.andvari.core.app.fake.FakeScenes
import kotlinx.coroutines.launch
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The Close of the content's own notice is the proof that the notice stood on the person's screen: the iPhone reports
 * that notice shown ([VaultContent.noticeShown]) and then puts it away, so what a lock cut short is not said again at the
 * next unlock. Nothing else reports it, and a Close kept from an earlier notice reports nothing. The content here is the
 * shared code's own, which keeps what a lock cut short across a lock as the engine does.
 */
class IphoneContentNoticeShownTest {
    /** The content as handed, writing down, in order, each report of a notice shown and each putting away. */
    private class Recording(val inner: VaultContent, val calls: MutableList<String>) : VaultContent by inner {
        override fun noticeShown(token: Long) {
            calls += "$SHOWN$token"
            inner.noticeShown(token)
        }

        override fun dismissNotice() {
            calls += PUT_AWAY
            inner.dismissNotice()
        }
    }

    /** The fake, handing each open content through [Recording] (the same object for the same content). */
    private class Hands(val fake: FakeAppApi) : AppApi by fake {
        val calls = ArrayList<String>()
        private var over: VaultContent? = null
        private var handed: VaultContent? = null

        override val content: VaultContent?
            get() {
                val c = fake.content ?: return null
                if (over !== c) {
                    over = c
                    handed = Recording(c, calls)
                }
                return handed
            }
    }

    private class Bed {
        val crashes = Crashes()
        val fake = fake(FakeScene.VAULTS)
        val api = Hands(fake)
        var now = 60_000L
        val m = model(api, crashes, { now })
        val screens = IphoneScreens(m, crashes.scope, {})

        init {
            seen()
        }

        fun seen() = m.onSnapshot(api.snapshot)
        fun state(): ContentState = assertNotNull(m.content.value, "the bed: a content is handed").state
        fun all(): List<IphoneRow> = ArrayList<IphoneRow>().also { out -> IphoneForm.walk(screens.rows.rows) { out += it } }
        fun noticeIds(): List<String> = all().map { it.id }.filter { it.startsWith(NOTICE_PREFIX) }

        /** The Close of the notice [mark], a second after it is drawn: when it can put the notice away. */
        fun close(mark: Long): IphoneRow.Press =
            assertIs<IphoneRow.Press>(all().single { it.id == "$NOTICE_PREFIX$mark.close" }, "the Close of $mark").also { now += 1_000 }

        /** A save that a lock overtook, to be said by the content. */
        fun cut(name: String) {
            assertNotNull(fake.fakeContent, "the bed: the vault is open").raiseLockCut(LockCutKind.SAVE, name, "", 0, 0)
            seen()
        }

        fun lockAndUnlock() = relock(m, fake, crashes) { seen() }

        /** The names of what the notice on show says a lock cut short, after checking that it is drawn line by line. */
        fun cutsDrawn(): List<String> {
            val st = state()
            assertEquals(ContentNoticeKind.LOCK, st.noticeKind, "a lock's notice")
            val mark = assertNotNull(st.noticeToken, "a lock's notice has its token")
            assertEquals(st.lockCut.indices.map { "$NOTICE_PREFIX$mark.$it" } + "$NOTICE_PREFIX$mark.close", noticeIds(), "drawn with its Close")
            return st.lockCut.map { it.name }
        }

        fun nothingDrawn(what: String) {
            assertNull(state().notice, "$what: the content holds no notice")
            assertEquals(emptyList(), noticeIds(), "$what: no line of a notice is drawn")
        }
    }

    /** Attack: the lines of a lock come back at the next unlock after the person closed them. */
    @Test
    fun aClosedLockNoticeIsReportedShownAndItsLinesDoNotComeBack() {
        val b = Bed()
        b.cut(ONE)
        b.lockAndUnlock()
        assertEquals(listOf(ONE), b.cutsDrawn(), "the lines of the lock at the opening")
        val mark = assertNotNull(b.state().noticeToken)
        b.api.calls.clear()
        b.close(mark).tap.press(emptyMap())
        b.seen()
        assertEquals(listOf("$SHOWN$mark", PUT_AWAY), b.api.calls, "reported shown with the Close's own token, then put away, each once")
        b.nothingDrawn("closed")
        for (round in 1..3) {
            b.lockAndUnlock()
            b.nothingDrawn("opening $round after the Close")
        }
        assertEquals(listOf("$SHOWN$mark", PUT_AWAY), b.api.calls, "nothing reported by a lock, an unlock or a drawing")
        b.crashes.none()
    }

    /** Attack: lines marked as told that no Close ended: without one, they come again at each opening, and nothing reports. */
    @Test
    fun withoutACloseTheLinesComeAgainAtEveryOpening() {
        val b = Bed()
        b.cut(ONE)
        for (round in 1..3) {
            b.lockAndUnlock()
            assertEquals(listOf(ONE), b.cutsDrawn(), "opening $round: the same lines")
        }
        assertTrue(b.api.calls.none { it.startsWith(SHOWN) }, "nothing reported without a Close: ${b.api.calls}")
        b.crashes.none()
    }

    /** Attack: a Close kept from an earlier notice reports that notice, or puts away the one on show. */
    @Test
    fun aCloseOfAnOlderNoticeReportsNothingAndItsLinesComeAgain() {
        val b = Bed()
        b.cut(ONE)
        val older = assertNotNull(b.state().noticeToken, "the bed: the first notice")
        val kept = b.close(older)
        b.cut(TWO)
        val onShow = assertNotNull(b.state().noticeToken, "the bed: a later notice")
        assertTrue(onShow != older, "the bed: another token")
        assertEquals(listOf(TWO), b.cutsDrawn(), "the bed: the later notice on show")
        b.api.calls.clear()
        b.now += 1_000
        kept.tap.press(emptyMap())
        b.screens.actions.dismissContentNotice(older)
        b.seen()
        assertEquals(emptyList(), b.api.calls, "a kept Close reports nothing and puts nothing away")
        assertEquals(onShow, b.state().noticeToken, "the later notice still stands")
        b.lockAndUnlock()
        assertEquals(listOf(ONE, TWO), b.cutsDrawn().sorted(), "both come again at the next opening")
        b.crashes.none()
    }

    /** Attack: a later lock's lines swallowed by the Close of an earlier one, or drawn twice. */
    @Test
    fun aLaterLockBringsItsOwnLinesOnceAfterAClose() {
        val b = Bed()
        b.cut(ONE)
        b.lockAndUnlock()
        b.close(assertNotNull(b.state().noticeToken)).tap.press(emptyMap())
        b.seen()
        b.nothingDrawn("the first closed")
        b.cut(TWO)
        b.lockAndUnlock()
        assertEquals(listOf(TWO), b.cutsDrawn(), "the later lock's line, once, and not the closed one")
        b.close(assertNotNull(b.state().noticeToken)).tap.press(emptyMap())
        b.seen()
        b.lockAndUnlock()
        b.nothingDrawn("both closed")
        b.crashes.none()
    }

    /** Attack: the Close drawn on another page of the open vault reports nothing, or the lines come back after it. */
    @Test
    fun theCloseOnTheItemsPageReportsAsTheListsDoes() {
        val b = Bed()
        assertNotNull(b.fake.fakeContent).seedNote(FakeVaultContent.PERSONAL_VAULT_ID, "k9-note", "k9-body")
        b.seen()
        b.cut(ONE)
        b.lockAndUnlock()
        b.screens.actions.openItem(assertNotNull(b.m.contentState.value).items.single().itemId)
        b.seen()
        assertNotNull(b.m.itemOnShow.value, "the bed: the item's page is on show")
        assertEquals(listOf(ONE), b.cutsDrawn(), "the lines on the item's page")
        val mark = assertNotNull(b.state().noticeToken)
        b.api.calls.clear()
        b.close(mark).tap.press(emptyMap())
        b.seen()
        assertEquals(listOf("$SHOWN$mark", PUT_AWAY), b.api.calls, "reported, then put away")
        assertNotNull(b.m.itemOnShow.value, "the item's page still stands")
        b.nothingDrawn("closed on the item's page")
        b.lockAndUnlock()
        b.nothingDrawn("the next opening")
        b.crashes.none()
    }

    /**
     * Attack: the report throws and the notice is gone all the same, or a second Close reports twice. The notice and its
     * Close stay drawn, the fault is said once; with no second Close its lines come at the next opening, with one they end.
     */
    @Test
    fun theReportThrowingLeavesTheNoticeDrawnAndUnreported() {
        for (closeAgain in listOf(false, true)) {
            val b = FaultBed(faultRows.single { it.name == "actions.dismissContentNotice" })
            val mark = assertNotNull(b.m.contentState.value?.noticeToken, "the bed: a notice stands")
            b.api.throwing = SHOWN_MEMBER
            b.api.asked.clear()
            closeOf(b, mark).tap.press(emptyMap())
            assertEquals(listOf(SHOWN_MEMBER), b.api.asked, "again $closeAgain: the report threw, nothing put away")
            b.api.heal()
            b.seen()
            assertEquals(mark, b.m.contentState.value?.noticeToken, "again $closeAgain: the notice still stands")
            closeOf(b, mark)
            assertEquals(1, b.faultsSaid.size, "again $closeAgain: the fault said once")
            if (closeAgain) {
                b.api.asked.clear()
                closeOf(b, mark).tap.press(emptyMap())
                b.seen()
                assertEquals(listOf(SHOWN_MEMBER, PUT_AWAY_MEMBER), b.api.asked, "the second Close: reported once, then put away")
                assertNull(b.m.contentState.value?.notice, "put away")
                assertEquals(1, b.faultsSaid.size, "nothing more said")
            }
            relock(b.m, b.api.fake, b.crashes) { b.seen() }
            val st = assertNotNull(b.m.contentState.value)
            if (closeAgain) {
                assertNull(st.notice, "after the second Close: nothing at the next opening")
            } else {
                assertEquals(ContentNoticeKind.LOCK, st.noticeKind, "never reported: said again at the next opening")
                assertEquals(listOf(FAULT_ITEM), st.lockCut.map { it.name })
            }
            b.crashes.none()
        }
    }

    /**
     * Attack: the putting away throws after the report went through: the notice gone untold, or a fault that leaves the
     * Close dead. The notice and its Close stay drawn, the fault is said once, and the notice is told: a lock now brings
     * its lines back no more; a second Close puts it away, the engine marking nothing twice.
     */
    @Test
    fun thePuttingAwayThrowingLeavesTheNoticeDrawnAndReported() {
        for (closeAgain in listOf(false, true)) {
            val b = FaultBed(faultRows.single { it.name == "actions.dismissContentNotice" })
            val mark = assertNotNull(b.m.contentState.value?.noticeToken, "the bed: a notice stands")
            b.api.throwing = PUT_AWAY_MEMBER
            b.api.asked.clear()
            closeOf(b, mark).tap.press(emptyMap())
            assertEquals(listOf(SHOWN_MEMBER, PUT_AWAY_MEMBER), b.api.asked, "again $closeAgain: reported, then the putting away threw")
            b.api.heal()
            b.seen()
            assertEquals(mark, b.m.contentState.value?.noticeToken, "again $closeAgain: the notice still stands")
            closeOf(b, mark)
            assertEquals(1, b.faultsSaid.size, "again $closeAgain: the fault said once")
            if (closeAgain) {
                b.api.asked.clear()
                closeOf(b, mark).tap.press(emptyMap())
                b.seen()
                assertEquals(listOf(SHOWN_MEMBER, PUT_AWAY_MEMBER), b.api.asked, "the second Close")
                assertNull(b.m.contentState.value?.notice, "put away")
                assertEquals(1, b.faultsSaid.size, "nothing more said")
            }
            relock(b.m, b.api.fake, b.crashes) { b.seen() }
            assertNull(assertNotNull(b.m.contentState.value).notice, "again $closeAgain: told, so not said at the next opening")
            b.crashes.none()
        }
    }

    /** The Close of the notice [mark], a second after it is drawn: when it can put the notice away. */
    private fun closeOf(b: FaultBed, mark: Long): IphoneRow.Press {
        val rows = ArrayList<IphoneRow>().also { out -> IphoneForm.walk(b.screens.rows.rows) { out += it } }
        b.now += 1_000
        return assertIs<IphoneRow.Press>(rows.single { it.id == "$NOTICE_PREFIX$mark.close" }, "the Close of $mark is drawn")
    }

    private companion object {
        const val NOTICE_PREFIX = "vault.contentNotice."
        const val SHOWN = "shown."
        const val PUT_AWAY = "putAway"
        const val SHOWN_MEMBER = "content.noticeShown"
        const val PUT_AWAY_MEMBER = "content.dismissNotice"
        const val ONE = "k9-item-one"
        const val TWO = "k9-item-two"

        /** The name the fault table's bed gives what a lock cut short. */
        const val FAULT_ITEM = "k9-item"

        /** A lock, then an unlock with the scene's password, each seen by the model. */
        fun relock(m: IphoneTrustModel, fake: FakeAppApi, crashes: Crashes, seen: () -> Unit) {
            m.lock()
            seen()
            assertEquals(AppPhase.LOCKED, fake.snapshot.phase, "the bed: locked")
            val locked = assertNotNull(fake.snapshot.locked, "the bed: a lock screen")
            crashes.scope.launch { fake.unlock(locked, FakeScenes.PASSWORD) }
            seen()
            assertEquals(AppPhase.UNLOCKED, fake.snapshot.phase, "the bed: unlocked")
        }
    }
}
