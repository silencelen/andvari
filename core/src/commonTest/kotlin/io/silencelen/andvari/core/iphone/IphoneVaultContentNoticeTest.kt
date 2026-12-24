package io.silencelen.andvari.core.iphone

import io.silencelen.andvari.core.app.AccountSnapshot
import io.silencelen.andvari.core.app.AppApi
import io.silencelen.andvari.core.app.AppSnapshot
import io.silencelen.andvari.core.app.CopyKey
import io.silencelen.andvari.core.app.CopyLine
import io.silencelen.andvari.core.app.LiveUpdates
import io.silencelen.andvari.core.app.LiveUpdatesTrouble
import io.silencelen.andvari.core.app.PayloadSource
import io.silencelen.andvari.core.app.RoleInVault
import io.silencelen.andvari.core.app.SharedVaultRow
import io.silencelen.andvari.core.app.VaultLogState
import io.silencelen.andvari.core.app.content.ContentNoticeKind
import io.silencelen.andvari.core.app.content.ContentState
import io.silencelen.andvari.core.app.content.FakeVaultContent
import io.silencelen.andvari.core.app.content.LockCut
import io.silencelen.andvari.core.app.content.LockCutKind
import io.silencelen.andvari.core.app.content.VaultContent
import io.silencelen.andvari.core.app.fake.FakeAppApi
import io.silencelen.andvari.core.app.fake.FakeScene
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * What the open vault's list draws above its search from the account and the content, as Android's page does: the line
 * while live updates are not connected, one line per vault read only here while a move's deletion waits, and the
 * content's own notice with its Close (for what a lock cut short, each thing on its own line).
 */
class IphoneVaultContentNoticeTest {
    /** The content as handed, its state changed by [change] where one is set, counting the closes of its notice. */
    private class Counting(val inner: VaultContent) : VaultContent by inner {
        var change: ((ContentState) -> ContentState)? = null
        var noticesPutAway = 0

        override val state: ContentState get() = inner.state.let { s -> change?.invoke(s) ?: s }

        override fun dismissNotice() {
            noticesPutAway++
            inner.dismissNotice()
        }
    }

    /** The fake, handing its open content through [Counting] (the same object for the same content), and its account with the live updates and the vaults a case sets. */
    private class Hands(val fake: FakeAppApi) : AppApi by fake {
        var handed: Counting? = null
        var live: LiveUpdates? = null
        var shared: List<SharedVaultRow>? = null

        /** What the model follows: this fake's snapshot as changed here, put in at every [Bed.seen]. */
        val followed = MutableStateFlow(fake.snapshot)

        override val snapshots: StateFlow<AppSnapshot> get() = followed

        override val content: VaultContent?
            get() {
                val c = fake.content ?: return null
                val h = handed
                return if (h != null && h.inner === c) h else Counting(c).also { handed = it }
            }

        override val snapshot: AppSnapshot
            get() {
                val s = fake.snapshot
                val a = s.account ?: return s
                if (live == null && shared == null) return s
                return AppSnapshot(s.phase, s.entry, s.locked, withAccount(a, shared ?: a.vaults, live ?: a.liveUpdates), s.instance, s.oldData, s.busy)
            }
    }

    private class Bed(scene: FakeScene = FakeScene.VAULTS) {
        val crashes = Crashes()
        val fake = fake(scene)
        val api = Hands(fake)
        var now = 60_000L
        val m = model(api, crashes, { now })
        val screens = IphoneScreens(m, crashes.scope, {})

        init {
            seen()
        }

        fun seen() {
            val s = api.snapshot
            api.followed.value = s
            m.onSnapshot(s)
        }

        fun content(): Counting = assertNotNull(api.handed, "the bed: a content is handed")
        fun fakeContent(): FakeVaultContent = assertNotNull(fake.fakeContent, "the bed: the vault is open")
        fun all(): List<IphoneRow> = ArrayList<IphoneRow>().also { out -> IphoneForm.walk(screens.rows.rows) { out += it } }
        fun ids(): List<String> = all().map { it.id }.filter { !it.startsWith("frame.") }

        fun set(change: (ContentState) -> ContentState) {
            content().change = change
            seen()
        }

        fun lockCut(kind: LockCutKind, name: String, target: String) {
            fakeContent().raiseLockCut(kind, name, target, 1, 2)
            seen()
        }
    }

    private fun ContentState.withNotice(
        notice: String?,
        kind: ContentNoticeKind?,
        mark: Long?,
        error: String? = this.error,
        lockCut: List<LockCut> = emptyList(),
    ): ContentState = ContentState(
        revision = revision, items = items, query = query, vaults = vaults, vaultNotices = vaultNotices, sync = sync,
        queued = queued, serverStopped = serverStopped, syncing = syncing, busy = busy, error = error, notice = notice,
        trash = trash, history = history, attachmentDraft = attachmentDraft, upload = upload, held = held, copying = copying,
        csvImport = csvImport, exporting = exporting, health = health, pendingSaves = pendingSaves, appliedSaves = appliedSaves,
        deletedVaults = deletedVaults, space = space, storage = storage, noticeKind = kind, lockCut = lockCut,
        noticeToken = mark, removingLine = removingLine,
    )

    private fun noticeIds(ids: List<String>): List<String> = ids.filter { it.startsWith(NOTICE_PREFIX) }
    private fun line(rows: List<IphoneRow>, id: String): IphoneRow.Line = assertIs<IphoneRow.Line>(rows.single { it.id == id }, id)
    private fun press(rows: List<IphoneRow>, id: String): IphoneRow.Press = assertIs<IphoneRow.Press>(rows.single { it.id == id }, id)

    private fun assertClose(p: IphoneRow.Press, what: String) {
        assertEquals(IphonePressStyle.QUIET, p.style, what)
        assertEquals(IphonePlaceholder.CLOSE, assertIs<IphoneText.Ph>(p.label, what).placeholder, what)
        assertTrue(p.enabled, "$what: enabled")
    }

    /** Attack: a kind drawn in the other look, a notice without its text or its Close, or a lock's lines merged, lost or reordered. */
    @Test
    fun eachKindOfNoticeIsDrawnWithItsTextItsLookAndItsClose() {
        val b = Bed()
        val information = setOf(ContentNoticeKind.DONE, ContentNoticeKind.QUEUED, ContentNoticeKind.KEPT_SAVE, ContentNoticeKind.IN_TRASH_AGAIN)
        for ((i, kind) in ContentNoticeKind.entries.withIndex()) {
            val mark = 40L + i
            val text = "k9-notice-$i"
            b.set { it.withNotice(text, kind, mark) }
            val rows = b.all()
            val lineId = "$NOTICE_PREFIX$mark.0"
            assertEquals(listOf(lineId, "$NOTICE_PREFIX$mark.close"), noticeIds(rows.map { it.id }), "$kind")
            val l = line(rows, lineId)
            assertEquals(text, assertIs<IphoneText.Plain>(l.text, "$kind").text, "$kind: the content's own text")
            assertEquals(if (kind in information) IphoneLineLook.PLAIN else IphoneLineLook.ERROR, l.look, "$kind")
            assertClose(press(rows, "$NOTICE_PREFIX$mark.close"), "$kind")
        }
        b.crashes.none()

        // What a lock cut short: each thing on its own line, in the data's order, as a warning, with one Close after them.
        val c = Bed()
        val cuts = listOf(
            LockCut(LockCutKind.SAVE, "k9-item-one", "", 0, 0),
            LockCut(LockCutKind.MOVE, "k9-item-two", "k9-vault-two", 0, 0),
            LockCut(LockCutKind.CSV_IMPORT, "", "", 3, 9),
        )
        c.set { it.withNotice(cuts.joinToString(" ") { cut -> cut.line }, ContentNoticeKind.LOCK, 77L, lockCut = cuts) }
        val st = c.content().state
        assertEquals(ContentNoticeKind.LOCK, st.noticeKind, "the bed: a lock's notice")
        assertEquals(3, st.lockCut.size, "the bed: three things cut short")
        val mark = assertNotNull(st.noticeToken)
        val rows = c.all()
        val want = st.lockCut.indices.map { "$NOTICE_PREFIX$mark.$it" } + "$NOTICE_PREFIX$mark.close"
        assertEquals(want, noticeIds(rows.map { it.id }))
        for ((i, cut) in st.lockCut.withIndex()) {
            val l = line(rows, "$NOTICE_PREFIX$mark.$i")
            assertEquals(cut.line, assertIs<IphoneText.Plain>(l.text).text, "line $i: the data's line, alone")
            assertEquals(IphoneLineLook.ERROR, l.look, "line $i")
        }
        assertClose(press(rows, "$NOTICE_PREFIX$mark.close"), "the lock's close")
        assertTrue(rows.none { it is IphoneRow.Line && it.text.shown() == st.notice }, "the joined notice is not drawn beside its lines")

        // The data's own lock cut, through the fake's content: the same lines, from the shared code.
        c.content().change = null
        c.lockCut(LockCutKind.SAVE, "k9-item-three", "")
        val real = c.content().state
        val realMark = assertNotNull(real.noticeToken)
        assertEquals(ContentNoticeKind.LOCK, real.noticeKind, "the bed: the fake's lock notice")
        val realRows = c.all()
        assertEquals(real.lockCut.indices.map { "$NOTICE_PREFIX$realMark.$it" } + "$NOTICE_PREFIX$realMark.close", noticeIds(realRows.map { it.id }))
        for ((i, cut) in real.lockCut.withIndex()) assertEquals(cut.line, line(realRows, "$NOTICE_PREFIX$realMark.$i").text.shown())
        c.crashes.none()
    }

    /** Attack: Close reaches no content, leaves the notice drawn, or a Close kept from one notice puts away the next. */
    @Test
    fun closeTellsTheContentAndAnotherNoticeIsDrawnAgain() {
        val b = Bed()
        b.lockCut(LockCutKind.SAVE, "k9-item-one", "")
        val first = assertNotNull(b.content().state.noticeToken, "the bed: a notice")
        val close = press(b.all(), "$NOTICE_PREFIX$first.close")
        b.now += 1_000
        close.tap.press(emptyMap())
        b.seen()
        assertEquals(1, b.content().noticesPutAway, "told once")
        assertNull(b.content().state.notice, "the content holds no notice")
        assertEquals(emptyList(), noticeIds(b.ids()), "the next drawing has none")

        b.lockCut(LockCutKind.SAVE, "k9-item-two", "")
        val second = assertNotNull(b.content().state.noticeToken, "the bed: another notice")
        assertTrue(second != first, "the bed: another token")
        val ids = noticeIds(b.ids())
        assertEquals(listOf("$NOTICE_PREFIX$second.0", "$NOTICE_PREFIX$second.close"), ids, "drawn again")
        // The Close drawn for the first notice, pressed now, puts the second away neither through the list nor the call.
        b.now += 1_000
        close.tap.press(emptyMap())
        b.screens.actions.dismissContentNotice(first)
        b.seen()
        assertEquals(1, b.content().noticesPutAway, "a kept Close of another notice tells nothing")
        assertEquals(second, b.content().state.noticeToken, "the second still stands")
        press(b.all(), "$NOTICE_PREFIX$second.close").tap.press(emptyMap())
        b.seen()
        assertEquals(2, b.content().noticesPutAway)
        assertEquals(emptyList(), noticeIds(b.ids()))

        // With no content handed the call reaches nothing.
        b.lockCut(LockCutKind.SAVE, "k9-item-three", "")
        val third = assertNotNull(b.content().state.noticeToken)
        val held = b.content()
        b.m.lock()
        b.seen()
        assertNull(b.m.content.value, "the bed: no content")
        b.screens.actions.dismissContentNotice(third)
        assertEquals(2, held.noticesPutAway, "nothing told with no content")
        b.crashes.none()
    }

    /** Attack: rows drawn with no notice, no live-updates line and no read-only vault, or the quiet line left on the list. */
    @Test
    fun withNothingToSayTheListDrawsNoneOfTheseRowsAndNoQuietLine() {
        val b = Bed()
        val before = b.ids()
        assertTrue(before.none { it.startsWith(NOTICE_PREFIX) || it == LIVE || it.startsWith(READ_ONLY_PREFIX) }, "$before")
        assertFalse(QUIET_LINE in before, "nothing left undrawn on the list: $before")
        b.set { it.withNotice("k9-notice", ContentNoticeKind.DONE, 7L) }
        assertTrue(b.ids().any { it.startsWith(NOTICE_PREFIX) }, "the bed: a notice drawn")
        b.set { it.withNotice(null, null, null) }
        assertEquals(before, b.ids(), "the page as before")
        b.crashes.none()
    }

    /** Attack: the live-updates line drawn where the shared code hands none, missing where it hands one, or in other words. */
    @Test
    fun theLiveUpdatesLineIsDrawnExactlyWhileTheDataHandsIt() {
        val b = Bed()
        val cases = listOf(
            LiveUpdates.NOT_RUNNING to false,
            LiveUpdates(running = true, connected = true, trouble = null) to false,
            LiveUpdates(running = true, connected = false, trouble = null) to false,
            LiveUpdates(running = true, connected = false, trouble = LiveUpdatesTrouble.SERVER_STOPPED) to false,
            LiveUpdates(running = true, connected = false, trouble = LiveUpdatesTrouble.NOT_OPENED) to true,
            LiveUpdates(running = true, connected = false, trouble = LiveUpdatesTrouble.TOO_LARGE) to true,
            LiveUpdates(running = true, connected = false, trouble = LiveUpdatesTrouble.BROKEN) to true,
            LiveUpdates(running = false, connected = false, trouble = LiveUpdatesTrouble.BROKEN) to false,
        )
        for ((live, drawn) in cases) {
            b.api.live = live
            b.seen()
            val rows = b.all()
            assertEquals(drawn, rows.any { it.id == LIVE }, "$live")
            if (drawn) {
                val l = line(rows, LIVE)
                assertEquals(IphoneLineLook.QUIET, l.look, "$live")
                assertEquals(IphoneSentences.line(assertNotNull(live.line)).shown(), l.text.shown(), "$live: the data's line")
            }
        }
        b.crashes.none()
    }

    /** Attack: a read-only vault's line lost, drawn for a vault that is not read-only, out of the data's order, or in other words. */
    @Test
    fun oneReadOnlyLinePerSuchVaultInTheDataOrder() {
        val b = Bed()
        val one = CopyLine.of(CopyKey.MOVE_WAITING_READ_ONLY, "k9-vault-one", "k9-vault-one")
        val three = CopyLine.of(CopyKey.MOVE_WAITING_READ_ONLY, "k9-vault-three", "k9-vault-three")
        b.api.shared = listOf(row("k9-v1", one), row("k9-v2", null), row("k9-v3", three))
        b.seen()
        val rows = b.all()
        val ids = rows.map { it.id }.filter { it.startsWith(READ_ONLY_PREFIX) }
        assertEquals(listOf("${READ_ONLY_PREFIX}0", "${READ_ONLY_PREFIX}1"), ids)
        for ((id, want) in ids.zip(listOf(one, three))) {
            val l = line(rows, id)
            assertEquals(IphoneLineLook.QUIET, l.look, id)
            assertEquals(IphoneSentences.line(want).shown(), l.text.shown(), id)
        }
        b.api.shared = listOf(row("k9-v1", null), row("k9-v2", null))
        b.seen()
        assertTrue(b.ids().none { it.startsWith(READ_ONLY_PREFIX) }, "none read-only: no line")
        b.crashes.none()
    }

    /**
     * Attack: the new rows out of Android's order: the account's lines, then the live-updates line, the read-only lines,
     * the notice with its Close, then the content's state lines, the search and the items.
     */
    @Test
    fun theRowsStandInAndroidsOrderAndHoldNoIdOrName() {
        val b = Bed()
        val link = b.fake.script.enrolLink(b.fake.script.publicInstance, null)
        b.crashes.scope.launch { b.fake.links.openInvite(link, PayloadSource.PASTED) }
        b.seen()
        assertNotNull(b.api.snapshot.account?.inviteNotUsed, "the bed: a line of the account above")
        b.fakeContent().seedNote(FakeVaultContent.PERSONAL_VAULT_ID, "k9-item-name", "k9-body")
        b.api.live = LiveUpdates(running = true, connected = false, trouble = LiveUpdatesTrouble.BROKEN)
        b.api.shared = listOf(
            row("k9-v1", CopyLine.of(CopyKey.MOVE_WAITING_READ_ONLY, "k9-vault-name", "k9-vault-name")),
            row("k9-v2", CopyLine.of(CopyKey.MOVE_WAITING_READ_ONLY, "k9-other-name", "k9-other-name")),
        )
        b.set { it.withNotice("k9-notice", ContentNoticeKind.REFUSED, 9L, error = "k9-error") }
        val ids = b.ids()
        val want = listOf(
            IphoneVaultRows.LINK_NOT_USED, LIVE, "${READ_ONLY_PREFIX}0", "${READ_ONLY_PREFIX}1", "${NOTICE_PREFIX}9.0",
            "${NOTICE_PREFIX}9.close", IphoneVaultRows.ERROR, IphoneVaultRows.SEARCH, IphoneVaultRows.ITEMS,
        )
        val at = want.map { ids.indexOf(it) }
        assertTrue(at.none { it < 0 }, "each stands: $ids")
        assertEquals(at.sorted(), at, "in Android's order: $ids")
        assertEquals(listOf(LIVE, "${READ_ONLY_PREFIX}0", "${READ_ONLY_PREFIX}1", "${NOTICE_PREFIX}9.0", "${NOTICE_PREFIX}9.close"), ids.subList(at[1], at[5] + 1), "together: $ids")
        assertEquals(ids.size, ids.toSet().size, "no id twice: $ids")

        // No id of these rows holds a vault's id, a vault's or an item's name; ids hold the notice's token and a count.
        val shape = Regex("^(${Regex.escape(LIVE)}|${Regex.escape(READ_ONLY_PREFIX)}[0-9]+|${Regex.escape(NOTICE_PREFIX)}[0-9]+\\.([0-9]+|close))$")
        val mine = ids.filter { it == LIVE || it.startsWith(READ_ONLY_PREFIX) || it.startsWith(NOTICE_PREFIX) }
        assertEquals(5, mine.size, "$mine")
        for (id in mine) {
            assertTrue(shape.matches(id), id)
            for (held in listOf("k9-v1", "k9-v2", "k9-vault-name", "k9-other-name", "k9-item-name", "k9-notice")) assertFalse(held in id, "$id holds $held")
        }
        b.crashes.none()
    }

    private companion object {
        const val NOTICE_PREFIX = "vault.contentNotice."
        const val LIVE = "vault.liveUpdates"
        const val READ_ONLY_PREFIX = "vault.readOnly."
        const val QUIET_LINE = "vault.more.notDrawn"

        fun withAccount(a: AccountSnapshot, rows: List<SharedVaultRow>, live: LiveUpdates) = AccountSnapshot(
            a.email, a.accountId, a.operatorAccount, a.serverStopped, a.prompts, rows, a.contacts, a.comparing, a.links, a.opened,
            a.members, a.shareWarning, a.moving, a.devices, a.deviceLink, a.recovery, a.kit, a.deletion, a.quickUnlock, a.policy,
            a.twoStep, a.kitAfterMove, a.contentRevision, a.signedOutByServer, a.sessionNotConfirmed, a.endLine, a.inviteNotUsed,
            live, a.unfinishedMoves, a.movesStoredOutside, a.signInNotice, a.kitDueAtOpening, a.moveNotes, a.waitingNotices,
            a.restoredStop,
        )

        fun row(id: String, readOnlyLine: CopyLine?) = SharedVaultRow(
            id, "Team", RoleInVault.WRITER, VaultLogState.VERIFIED, null, null, null, false, false, 0L, 0L, false, null,
            false, true, true, false, readOnlyLine = readOnlyLine,
        )
    }
}
