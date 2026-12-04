package io.silencelen.andvari.core.iphone

import io.silencelen.andvari.core.app.AccountSnapshot
import io.silencelen.andvari.core.app.AppApi
import io.silencelen.andvari.core.app.AppSnapshot
import io.silencelen.andvari.core.app.CopyKey
import io.silencelen.andvari.core.app.CopyLine
import io.silencelen.andvari.core.app.OldDataLeft
import io.silencelen.andvari.core.app.PreCutoverStore
import io.silencelen.andvari.core.app.RoleInVault
import io.silencelen.andvari.core.app.SharedVaultRow
import io.silencelen.andvari.core.app.VaultLogState
import io.silencelen.andvari.core.app.WaitingKind
import io.silencelen.andvari.core.app.WaitingNotice
import io.silencelen.andvari.core.app.WaitingUndo
import io.silencelen.andvari.core.app.content.FakeVaultContent
import io.silencelen.andvari.core.app.fake.FakeAppApi
import io.silencelen.andvari.core.app.fake.FakeScene
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * Settings draws the note that old data was not removed with its Try again where Android draws it, and no line that
 * stands for something not drawn; a read-only vault is said once on the Sharing page, in its own block; every undo of a
 * waiting change's notice draws its own label.
 */
class IphoneLastNotDrawnLinesTest {
    /** The fake, its snapshot with the old data, the busy flag, the vaults and the notices a case sets; the retries counted. */
    private class Api(val fake: FakeAppApi) : AppApi by fake {
        var old: OldDataLeft? = null
        var busy = false
        var shared: List<SharedVaultRow>? = null
        var notices: List<WaitingNotice>? = null
        val retried = ArrayList<OldDataLeft>()
        val followed = MutableStateFlow(fake.snapshot)

        override val snapshots: StateFlow<AppSnapshot> get() = followed

        override val snapshot: AppSnapshot
            get() {
                val s = fake.snapshot
                if (old == null && !busy && shared == null && notices == null) return s
                val a = s.account?.let { withAccount(it, shared ?: it.vaults, notices ?: it.waitingNotices) }
                return AppSnapshot(s.phase, s.entry, s.locked, a, s.instance, old ?: s.oldData, busy || s.busy)
            }

        override fun retryOldDataRemoval(notice: OldDataLeft): Boolean {
            retried += notice
            return false
        }
    }

    private class Bed {
        val crashes = Crashes()
        val fake = fake(FakeScene.VAULTS)
        val api = Api(fake)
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

        fun all(): List<IphoneRow> = ArrayList<IphoneRow>().also { out -> IphoneForm.walk(screens.rows.rows) { out += it } }
        fun ids(): List<String> = all().map { it.id }.filter { !it.startsWith("frame.") }
        fun press(id: String): IphoneRow.Press = assertIs<IphoneRow.Press>(all().single { it.id == id }, id)
        fun line(id: String): IphoneRow.Line = assertIs<IphoneRow.Line>(all().single { it.id == id }, id)

        fun settings() {
            actions.openSettings()
            seen()
            assertTrue(m.settingsOnShow(), "the bed: Settings stands")
        }

        fun sharing() {
            actions.openSharing()
            seen()
            assertTrue(m.sharingOnShow(), "the bed: Sharing stands")
        }

        fun oldData(tellNow: Boolean): OldDataLeft = OldDataLeft(listOf(PreCutoverStore.OFFLINE_CACHE), tellNow).also {
            api.old = it
            seen()
        }

        fun readOnlyVaults() {
            api.shared = listOf(row(VAULT_ONE, CopyLine.of(CopyKey.MOVE_WAITING_READ_ONLY, NAME_ONE, NAME_ONE)), row(VAULT_TWO, null))
            seen()
        }
    }

    /** Attack: the note missing, out of Android's place, in another look, with another press, or the pinned rows moved. */
    @Test
    fun theOldDataNoteAndItsPressStandBeforeTheLockWhereAndroidDrawsThem() {
        val b = Bed()
        b.settings()
        val without = b.ids()
        assertFalse(OLD in without || OLD_TRY in without, "no old data: neither row: $without")
        val old = b.oldData(tellNow = false)
        val ids = b.ids()
        val lock = ids.indexOf(IphoneVaultRows.SETTINGS_LOCK)
        assertEquals(listOf(OLD, OLD_TRY), ids.subList(lock - 2, lock), "right before the lock, after every section: $ids")
        assertEquals(IphoneDeletionRows.OPEN, ids[lock - 3], "after the last section: $ids")
        assertEquals(without, ids.filter { it != OLD && it != OLD_TRY }, "nothing else moved")
        assertEquals(1, ids.count { it == OLD }, "the note once: $ids")
        assertEquals(1, ids.count { it == OLD_TRY }, "the press once: $ids")

        val line = b.line(OLD)
        assertEquals(IphoneLineLook.PLAIN, line.look)
        assertEquals(IphoneText.Plain(IphoneApproved.OLD_DATA_NOT_REMOVED_TITLE).shown(), line.text.shown())
        val press = b.press(OLD_TRY)
        assertEquals(IphonePressStyle.QUIET, press.style)
        assertEquals(IphonePlaceholder.TRY_AGAIN, assertIs<IphoneText.Ph>(press.label, "label").placeholder)
        assertTrue(press.enabled, "free: enabled")

        press.tap.press(emptyMap())
        b.seen()
        assertEquals(1, b.api.retried.size, "one press, one retry")
        assertTrue(b.api.retried.single() === old, "the notice the snapshot holds")
        b.crashes.none()
    }

    /** Attack: a retry while the engine is busy, with no old data, or off the page while the person was told already. */
    @Test
    fun theRetryActsOnlyFromSettingsWithTheNoteOnShowAndNothingBusy() {
        val b = Bed()
        b.oldData(tellNow = false)
        b.actions.retryOldDataRemoval()
        b.seen()
        assertEquals(0, b.api.retried.size, "the list: nothing asked")
        b.settings()
        b.api.busy = true
        b.seen()
        assertFalse(b.press(OLD_TRY).enabled, "busy: not enabled")
        b.actions.retryOldDataRemoval()
        b.seen()
        assertEquals(0, b.api.retried.size, "busy: nothing asked")
        b.api.busy = false
        b.oldData(tellNow = true)
        assertFalse(b.ids().any { it == OLD || it == OLD_TRY }, "still to be told: neither row: ${b.ids()}")
        b.actions.retryOldDataRemoval()
        b.seen()
        assertEquals(1, b.api.retried.size, "still to be told: the first notice's retry, once")
        b.api.old = null
        b.seen()
        assertFalse(b.ids().any { it == OLD || it == OLD_TRY }, "no old data: neither row")
        b.actions.retryOldDataRemoval()
        b.seen()
        assertEquals(1, b.api.retried.size, "no old data: nothing asked")
        b.oldData(tellNow = false)
        b.actions.retryOldDataRemoval()
        b.seen()
        assertEquals(2, b.api.retried.size, "free: once")
        b.crashes.none()
    }

    /** Attack: the fault row of the retry never reaching the engine's member. */
    @Test
    fun theRetrysFaultRowReachesTheEnginesMember() {
        val row = faultRows.single { it.name == "actions.retryOldDataRemoval" }
        val b = FaultBed(row)
        row.arm(b)
        row.bind(b)({})
        assertEquals(listOf("retryOldDataRemoval"), b.api.asked, "the member is asked")
        b.crashes.none()
    }

    /** Attack: a line that stands for something not drawn on Settings in any state, or on Sharing beside its own one. */
    @Test
    fun settingsDrawsNoNotDrawnLineAndSharingOnlyItsOwn() {
        val b = Bed()
        b.settings()
        assertTrue(b.ids().none { it.endsWith(NOT_DRAWN) }, "Settings: ${b.ids()}")
        b.oldData(tellNow = false)
        assertTrue(b.ids().none { it.endsWith(NOT_DRAWN) }, "Settings with old data: ${b.ids()}")
        b.api.busy = true
        b.seen()
        assertTrue(b.ids().none { it.endsWith(NOT_DRAWN) }, "Settings busy: ${b.ids()}")
        b.api.busy = false
        b.readOnlyVaults()
        assertTrue(b.ids().none { it.endsWith(NOT_DRAWN) }, "Settings with a read-only vault: ${b.ids()}")
        b.actions.closeSettings()
        b.sharing()
        assertTrue(b.ids().none { it.endsWith(NOT_DRAWN) }, "Sharing: ${b.ids()}")
        b.crashes.none()
    }

    /** Attack: a read-only vault said twice on the Sharing page, nowhere there, or no longer said above the other pages. */
    @Test
    fun aReadOnlyVaultIsSaidOnceOnSharingAndAboveTheOtherPagesAsBefore() {
        val b = Bed()
        b.readOnlyVaults()
        val sentence = IphoneSentences.line(assertNotNull(b.api.shared?.first()?.readOnlyLine)).shown()
        fun above(page: String) {
            val ids = b.ids()
            assertEquals(listOf(READ_ONLY_FIRST), ids.filter { it.startsWith(READ_ONLY_PREFIX) }, "$page: one line above: $ids")
            val l = b.line(READ_ONLY_FIRST)
            assertEquals(IphoneLineLook.QUIET, l.look, page)
            assertEquals(sentence, l.text.shown(), page)
        }
        above("the list")

        b.fakeContentSeed()
        val item = assertNotNull(b.fake.fakeContent).state.items.single().itemId
        b.actions.openItem(item)
        b.seen()
        assertTrue(b.ids().contains(IphoneItemRows.BACK), "the bed: the item's page: ${b.ids()}")
        above("the item's page")
        b.actions.closeItem()
        b.seen()

        b.settings()
        above("Settings")
        b.actions.closeSettings()
        b.seen()

        b.sharing()
        val ids = b.ids()
        assertTrue(ids.none { it.startsWith(READ_ONLY_PREFIX) }, "Sharing: none above: $ids")
        val saying = b.all().filterIsInstance<IphoneRow.Line>().filter { it.text.shown() == sentence }
        assertEquals(listOf(IphoneSharingRows.vaultRowId(VAULT_ONE, IphoneSharingRows.READ_ONLY)), saying.map { it.id }, "Sharing: once, in the vault's block")
        assertEquals(IphoneLineLook.PLAIN, saying.single().look)
        b.crashes.none()
    }

    /** Attack: an undo kind drawn as a quiet line, or with a label other than its own. */
    @Test
    fun everyUndoKindDrawsItsOwnLabel() {
        val b = Bed()
        val vaultId = assertNotNull(b.api.snapshot.account).vaults.first().vaultId
        val made = listOf(
            notice(1, vaultId, WaitingKind.DELETION, WaitingUndo.RESTORE_VAULT, null, null),
            notice(2, vaultId, WaitingKind.OFFER, WaitingUndo.CANCEL_OFFER, null, null),
            notice(3, vaultId, WaitingKind.ADD, WaitingUndo.REMOVE_MEMBER, MEMBER, null),
            notice(4, vaultId, WaitingKind.REMOVE, WaitingUndo.ADD_MEMBER, MEMBER, null),
            notice(5, vaultId, WaitingKind.ROLE, WaitingUndo.CHANGE_ROLE_BACK, MEMBER, RoleInVault.WRITER),
        )
        assertEquals(WaitingUndo.entries.toSet(), made.mapNotNull { it.undo }.toSet(), "the bed: every kind")
        b.api.notices = made
        b.seen()
        val ids = b.ids()
        assertTrue(ids.none { it.endsWith(NOT_DRAWN) }, "no quiet line: $ids")
        for (n in made) {
            val at = "${IphoneVaultRows.WAITING}.${b.actions.waitingNoticeNumber(n)}"
            val want = when (n.undo) {
                WaitingUndo.RESTORE_VAULT -> IphoneSentences.placeholder(IphonePlaceholder.VAULT_RESTORE)
                WaitingUndo.CANCEL_OFFER -> IphoneSentences.placeholder(IphonePlaceholder.VAULT_CANCEL_OFFER)
                WaitingUndo.REMOVE_MEMBER -> IphoneSentences.placeholder(IphonePlaceholder.VAULT_REMOVE_MEMBER)
                WaitingUndo.CHANGE_ROLE_BACK -> IphoneSentences.placeholder(IphonePlaceholder.ROLE_CHANGE_CONFIRM)
                WaitingUndo.ADD_MEMBER -> IphoneText.ph(IphonePlaceholder.VAULT_ADD_THIS_PERSON, CopyKey.MEMBER_UNVERIFIED.english)
                null -> null
            }
            assertEquals(assertNotNull(want, "${n.undo}").shown(), b.press("$at.undo").label.shown(), "${n.undo}: its label")
            assertFalse("$at.undo$NOT_DRAWN" in ids, "${n.undo}: no quiet line")
        }
        b.crashes.none()
    }

    private fun Bed.fakeContentSeed() {
        assertNotNull(fake.fakeContent, "the bed: the vault is open").seedNote(FakeVaultContent.PERSONAL_VAULT_ID, "k9-item", "k9-body")
        seen()
    }

    private companion object {
        const val OLD = "vault.settings.oldData"
        const val OLD_TRY = "vault.settings.oldData.tryAgain"
        const val NOT_DRAWN = ".notDrawn"
        const val READ_ONLY_PREFIX = "vault.readOnly."
        const val READ_ONLY_FIRST = "vault.readOnly.0"
        const val VAULT_ONE = "k9-v1"
        const val VAULT_TWO = "k9-v2"
        const val NAME_ONE = "k9-vault-one"
        const val MEMBER = "k9-member"

        fun withAccount(a: AccountSnapshot, rows: List<SharedVaultRow>, notices: List<WaitingNotice>) = AccountSnapshot(
            a.email, a.accountId, a.operatorAccount, a.serverStopped, a.prompts, rows, a.contacts, a.comparing, a.links, a.opened,
            a.members, a.shareWarning, a.moving, a.devices, a.deviceLink, a.recovery, a.kit, a.deletion, a.quickUnlock, a.policy,
            a.twoStep, a.kitAfterMove, a.contentRevision, a.signedOutByServer, a.sessionNotConfirmed, a.endLine, a.inviteNotUsed,
            a.liveUpdates, a.unfinishedMoves, a.movesStoredOutside, a.signInNotice, a.kitDueAtOpening, a.moveNotes, notices,
            a.restoredStop,
        )

        fun row(id: String, readOnlyLine: CopyLine?) = SharedVaultRow(
            id, "Team", RoleInVault.WRITER, VaultLogState.VERIFIED, null, null, null, false, false, 0L, 0L, false, null,
            false, true, true, false, readOnlyLine = readOnlyLine,
        )

        fun notice(n: Int, vaultId: String, kind: WaitingKind, undo: WaitingUndo, memberId: String?, roleBack: RoleInVault?) =
            WaitingNotice("k9-notice-$n", vaultId, kind, null, CopyLine.of(CopyKey.CANCEL), undo, memberId, roleBack)
    }
}
