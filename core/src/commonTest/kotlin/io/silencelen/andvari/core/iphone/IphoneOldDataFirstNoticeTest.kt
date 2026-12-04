package io.silencelen.andvari.core.iphone

import io.silencelen.andvari.core.app.AppApi
import io.silencelen.andvari.core.app.AppSnapshot
import io.silencelen.andvari.core.app.EntryScreen
import io.silencelen.andvari.core.app.OldDataLeft
import io.silencelen.andvari.core.app.PreCutoverStore
import io.silencelen.andvari.core.app.fake.FakeAppApi
import io.silencelen.andvari.core.app.fake.FakeScene
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue

/**
 * The first notice that old data an earlier version left is still on this device: drawn above every screen, first of
 * the frame's rows, while the engine says the person is still to be told, with its retry and its acknowledge; the
 * Settings note takes its place once the person was told.
 */
class IphoneOldDataFirstNoticeTest {
    /** The fake, its snapshot with the old data and the busy flag a case sets; the retries and acknowledges counted. */
    private class Api(val fake: FakeAppApi) : AppApi by fake {
        var old: OldDataLeft? = null
        var busy = false

        /** A retry deletes every store that is left. */
        var retryClears = false

        /** The engine takes an acknowledge: the notice it held is told from then on. */
        var ackTaken = true
        val retried = ArrayList<OldDataLeft>()
        val acknowledged = ArrayList<OldDataLeft>()
        val followed = MutableStateFlow(fake.snapshot)

        override val snapshots: StateFlow<AppSnapshot> get() = followed

        override val snapshot: AppSnapshot
            get() {
                val s = fake.snapshot
                if (old == null && !busy) return s
                return AppSnapshot(s.phase, s.entry, s.locked, s.account, s.instance, old, busy || s.busy)
            }

        override fun retryOldDataRemoval(notice: OldDataLeft): Boolean {
            retried += notice
            if (old !== notice) return false
            if (retryClears) old = null
            return old == null
        }

        override fun acknowledgeOldData(notice: OldDataLeft) {
            acknowledged += notice
            if (old === notice && ackTaken) old = OldDataLeft(notice.stores, false)
        }
    }

    private class Bed(scene: FakeScene) {
        val crashes = Crashes()
        val api = Api(fake(scene))
        val m = model(api, crashes)
        val screens = IphoneScreens(m, crashes.scope, {})
        val actions = screens.actions

        init {
            seen()
        }

        fun seen() {
            val s = api.snapshot
            api.followed.value = s
            m.onSnapshot(s)
        }

        fun top(): List<IphoneRow> = screens.rows.rows
        fun ids(): List<String> = top().map { it.id }
        fun all(): List<IphoneRow> = ArrayList<IphoneRow>().also { out -> IphoneForm.walk(screens.rows.rows) { out += it } }
        fun allIds(): List<String> = all().map { it.id }
        /** The press of [id], or of the notice's press whose id is [id] and the notice's mark. */
        fun press(id: String): IphoneRow.Press = assertIs<IphoneRow.Press>(all().single { it.id == id || it.id.startsWith("$id.") }, id)
        fun noticeIds(): List<String> = allIds().filter { it.startsWith(PREFIX) }
        fun noteIds(): List<String> = allIds().filter { it == NOTE || it == NOTE_TRY }

        fun oldData(tellNow: Boolean): OldDataLeft = OldDataLeft(listOf(PreCutoverStore.OFFLINE_CACHE), tellNow).also {
            api.old = it
            seen()
        }

        fun settings() {
            actions.openSettings()
            seen()
            assertTrue(m.settingsOnShow(), "the bed: Settings stands")
        }
    }

    /** [ids] with the notice's mark taken off its presses' ids; an id of a press with no mark stays as it is. */
    private fun unmarked(ids: List<String>): List<String> =
        ids.map { id -> listOf(TRY, GO_ON).firstOrNull { id.startsWith("$it.") && id.length > it.length + 1 } ?: id }

    /** The notice's four rows as drawn, checked for their kinds, words, looks and presses. */
    private fun checkRows(b: Bed, where: String) {
        val rows = b.top()
        val title = assertIs<IphoneRow.Title>(rows[0], "$where: the title")
        assertEquals(IphoneText.Plain(IphoneApproved.OLD_DATA_NOT_REMOVED_TITLE).shown(), title.text.shown(), "$where: the title's words")
        val body = assertIs<IphoneRow.Line>(rows[1], "$where: the body")
        assertEquals(IphoneText.Plain(IphoneApproved.OLD_DATA_NOT_REMOVED_BODY).shown(), body.text.shown(), "$where: the body's words")
        assertEquals(IphoneLineLook.PLAIN, body.look, "$where: the body's look")
        val retry = assertIs<IphoneRow.Press>(rows[2], "$where: the retry")
        assertEquals(IphonePressStyle.QUIET, retry.style, "$where: the retry is quiet")
        assertEquals(IphonePlaceholder.TRY_AGAIN, assertIs<IphoneText.Ph>(retry.label, "$where: the retry's label").placeholder)
        assertTrue(retry.enabled, "$where: free: the retry is enabled")
        val goOn = assertIs<IphoneRow.Press>(rows[3], "$where: the acknowledge")
        assertEquals(IphonePressStyle.QUIET, goOn.style, "$where: the acknowledge is quiet")
        assertEquals(IphonePlaceholder.CONTINUE, assertIs<IphoneText.Ph>(goOn.label, "$where: the acknowledge's label").placeholder)
        assertTrue(goOn.enabled, "$where: free: the acknowledge is enabled")
    }

    /** Attack: old data on the device and nothing told before sign-in or above the list, or the frame changed beyond the notice. */
    @Test
    fun theNoticeIsTheFirstRowsOfTheFrameBeforeSignInAndAboveTheList() {
        for (scene in listOf(FakeScene.FIRST_RUN, FakeScene.VAULTS)) {
            val b = Bed(scene)
            val without = b.ids()
            assertTrue(without.none { it.startsWith(PREFIX) }, "$scene: no old data, no notice: $without")
            b.oldData(tellNow = true)
            val ids = b.ids()
            assertEquals(NOTICE, unmarked(ids.take(4)), "$scene: the first rows: $ids")
            assertEquals(without, ids.drop(4), "$scene: the rows under it are what they were")
            checkRows(b, scene.name)
            assertTrue(b.noteIds().isEmpty(), "$scene: never the Settings note beside it")
            b.crashes.none()
        }
        val entry = Bed(FakeScene.FIRST_RUN)
        assertIs<EntryScreen.FirstRun>(entry.api.snapshot.entry, "the bed: the first screen before sign-in")
        val list = Bed(FakeScene.VAULTS)
        val s = list.api.snapshot
        assertTrue(IphoneVaultRows.shows(list.m.placeOf(s), s) && !list.m.settingsOnShow(), "the bed: the open vault's list")
    }

    /** Attack: the notice and the Settings note both on show or neither, on Settings itself. */
    @Test
    fun onSettingsTheNoticeStandsAboveAndTheNoteOnlyOnceTold() {
        val b = Bed(FakeScene.VAULTS)
        b.settings()
        val without = b.ids()
        b.oldData(tellNow = true)
        assertEquals(NOTICE, unmarked(b.ids().take(4)), "Settings: the first rows")
        assertEquals(without, b.ids().drop(4), "Settings: the rows under it are what they were")
        assertTrue(b.noteIds().isEmpty(), "still to be told: no note: ${b.allIds()}")
        b.press(GO_ON).tap.press(emptyMap())
        b.seen()
        assertEquals(1, b.api.acknowledged.size, "one acknowledge")
        assertTrue(b.noticeIds().isEmpty(), "told: the notice is gone: ${b.allIds()}")
        assertEquals(listOf(NOTE, NOTE_TRY), b.noteIds(), "told: the note and its press")
        b.crashes.none()
    }

    /** Attack: an acknowledge that calls nothing, calls twice, or leaves the notice beside the note or neither of them. */
    @Test
    fun theAcknowledgePressTellsTheEngineOnceAndTheNoteTakesItsPlace() {
        val b = Bed(FakeScene.VAULTS)
        val old = b.oldData(tellNow = true)
        b.press(GO_ON).tap.press(emptyMap())
        b.seen()
        assertEquals(1, b.api.acknowledged.size, "one press, one acknowledge")
        assertTrue(b.api.acknowledged.single() === old, "the notice on show")
        assertTrue(b.api.retried.isEmpty(), "no retry")
        assertTrue(b.noticeIds().isEmpty(), "the notice is gone: ${b.allIds()}")
        assertTrue(b.noteIds().isEmpty(), "the list: no note")
        b.settings()
        assertTrue(b.noticeIds().isEmpty(), "Settings: no notice: ${b.allIds()}")
        assertEquals(listOf(NOTE, NOTE_TRY), b.noteIds(), "Settings: the note and its press")
        b.press(NOTE_TRY).tap.press(emptyMap())
        b.seen()
        assertEquals(1, b.api.retried.size, "the note's press still retries")
        assertEquals(1, b.api.acknowledged.size, "no second acknowledge")
        b.crashes.none()
    }

    /** Attack: a retry on the notice that calls nothing or twice, or rows left once nothing is left. */
    @Test
    fun tryAgainOnTheNoticeRetriesOnceAndNothingStandsOnceNothingIsLeft() {
        val b = Bed(FakeScene.VAULTS)
        val old = b.oldData(tellNow = true)
        b.press(TRY).tap.press(emptyMap())
        b.seen()
        assertEquals(1, b.api.retried.size, "one press, one retry")
        assertTrue(b.api.retried.single() === old, "the notice on show")
        assertTrue(b.api.acknowledged.isEmpty(), "no acknowledge")
        assertEquals(NOTICE, unmarked(b.ids().take(4)), "still there: the notice stays")

        b.api.retryClears = true
        b.press(TRY).tap.press(emptyMap())
        b.seen()
        assertEquals(2, b.api.retried.size, "a second press, a second retry")
        assertTrue(b.noticeIds().isEmpty(), "nothing left: no notice: ${b.allIds()}")
        assertTrue(b.noteIds().isEmpty(), "nothing left: no note")
        b.settings()
        assertTrue(b.noticeIds().isEmpty() && b.noteIds().isEmpty(), "Settings, nothing left: neither: ${b.allIds()}")
        b.crashes.none()
    }

    /** Attack: a row of the notice with no old data, or with old data the person was told of already. */
    @Test
    fun noOldDataOrToldAlreadyDrawsNoNoticeAndLeavesTheFrame() {
        for (scene in listOf(FakeScene.FIRST_RUN, FakeScene.VAULTS)) {
            val b = Bed(scene)
            val without = b.ids()
            assertTrue(b.noticeIds().isEmpty(), "$scene: no old data: ${b.allIds()}")
            b.oldData(tellNow = false)
            assertTrue(b.noticeIds().isEmpty(), "$scene: told already: ${b.allIds()}")
            assertEquals(without, b.ids(), "$scene: the frame's rows as they were")
            b.actions.acknowledgeOldData()
            b.seen()
            assertTrue(b.api.acknowledged.isEmpty(), "$scene: told already: nothing acknowledged")
            b.api.old = null
            b.seen()
            b.actions.acknowledgeOldData()
            b.actions.retryOldDataRemoval()
            b.seen()
            assertTrue(b.api.acknowledged.isEmpty() && b.api.retried.isEmpty(), "$scene: no old data: nothing asked")
            b.crashes.none()
        }
    }

    /** Attack: a press of the notice that acts while the engine is busy. */
    @Test
    fun busyNeitherPressIsEnabledAndATapCallsNothing() {
        val b = Bed(FakeScene.VAULTS)
        b.oldData(tellNow = true)
        b.api.busy = true
        b.seen()
        assertEquals(NOTICE, unmarked(b.ids().take(4)), "busy: the notice stays on show")
        val retry = b.press(TRY)
        val goOn = b.press(GO_ON)
        assertFalse(retry.enabled, "busy: the retry is not enabled")
        assertFalse(goOn.enabled, "busy: the acknowledge is not enabled")
        retry.tap.press(emptyMap())
        goOn.tap.press(emptyMap())
        b.actions.retryOldDataRemoval()
        b.actions.acknowledgeOldData()
        b.seen()
        assertTrue(b.api.retried.isEmpty(), "busy: no retry")
        assertTrue(b.api.acknowledged.isEmpty(), "busy: no acknowledge")
        b.api.busy = false
        b.seen()
        assertTrue(b.press(TRY).enabled && b.press(GO_ON).enabled, "free again: both enabled")
        b.crashes.none()
    }

    /** Attack: a press kept from an earlier drawing that acts after the notice was acknowledged or went, or a second acknowledge. */
    @Test
    fun aPressKeptFromBeforeTheAcknowledgeCallsNothing() {
        val b = Bed(FakeScene.VAULTS)
        b.oldData(tellNow = true)
        val keptRetry = b.press(TRY)
        val keptGoOn = b.press(GO_ON)
        keptGoOn.tap.press(emptyMap())
        b.seen()
        assertEquals(1, b.api.acknowledged.size, "the acknowledge")
        keptGoOn.tap.press(emptyMap())
        keptRetry.tap.press(emptyMap())
        b.actions.acknowledgeOldData()
        b.seen()
        assertEquals(1, b.api.acknowledged.size, "kept: no second acknowledge")
        assertTrue(b.api.retried.isEmpty(), "kept: no retry off Settings")

        // The engine has not yet taken the acknowledge: a second tap still asks nothing more.
        val slow = Bed(FakeScene.VAULTS)
        slow.api.ackTaken = false
        slow.oldData(tellNow = true)
        val press = slow.press(GO_ON)
        press.tap.press(emptyMap())
        slow.seen()
        press.tap.press(emptyMap())
        slow.actions.acknowledgeOldData()
        slow.seen()
        assertEquals(1, slow.api.acknowledged.size, "one acknowledge for one notice")

        // A press kept from a notice that went, while another notice stands: nothing.
        val other = Bed(FakeScene.VAULTS)
        other.oldData(tellNow = true)
        val keptOther = other.press(GO_ON)
        val keptOtherRetry = other.press(TRY)
        other.oldData(tellNow = true)
        assertFalse(keptOther.id == other.press(GO_ON).id, "another notice: its press has another id")
        keptOther.tap.press(emptyMap())
        keptOtherRetry.tap.press(emptyMap())
        other.seen()
        assertTrue(other.api.acknowledged.isEmpty(), "another notice: the kept press acknowledges nothing")
        assertTrue(other.api.retried.isEmpty(), "another notice: the kept press retries nothing")
        b.crashes.none()
        slow.crashes.none()
        other.crashes.none()
    }

    /** Attack: a fault row whose engine member is never reached. */
    @Test
    fun theFaultRowsReachTheirMembers() {
        for ((name, member) in listOf("actions.acknowledgeOldData" to "acknowledgeOldData", "actions.retryOldDataRemoval" to "retryOldDataRemoval")) {
            val row = faultRows.single { it.name == name }
            val b = FaultBed(row)
            row.arm(b)
            row.bind(b)({})
            assertEquals(listOf(member), b.api.asked, "$name: the member is asked")
            b.crashes.none()
        }
        val row = faultRows.single { it.name == "actions.acknowledgeOldData" }
        val b = FaultBed(row)
        row.arm(b)
        b.api.membersThrow = true
        row.bind(b)({})
        assertEquals(listOf("acknowledgeOldData"), b.api.asked, "throwing: the member is asked")
        b.crashes.none()
        // The engine threw: the acknowledge was not taken, so the next press is passed on.
        b.api.heal()
        row.bind(b)({})
        assertEquals(listOf("acknowledgeOldData", "acknowledgeOldData"), b.api.asked, "after the fault: asked again")
        b.crashes.none()
    }

    private companion object {
        const val PREFIX = "frame.oldData."
        const val TITLE = PREFIX + "title"
        const val BODY = PREFIX + "body"
        const val TRY = PREFIX + "tryAgain"
        const val GO_ON = PREFIX + "continue"
        val NOTICE = listOf(TITLE, BODY, TRY, GO_ON)
        const val NOTE = IphoneVaultRows.SETTINGS_OLD_DATA
        const val NOTE_TRY = IphoneVaultRows.SETTINGS_OLD_DATA_TRY_AGAIN
    }
}
