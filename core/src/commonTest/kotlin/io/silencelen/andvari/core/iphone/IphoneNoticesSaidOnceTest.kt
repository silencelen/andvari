package io.silencelen.andvari.core.iphone

import io.silencelen.andvari.core.app.AccountPrompt
import io.silencelen.andvari.core.app.AccountSnapshot
import io.silencelen.andvari.core.app.AppApi
import io.silencelen.andvari.core.app.AppPhase
import io.silencelen.andvari.core.app.AppPlatform
import io.silencelen.andvari.core.app.AppSnapshot
import io.silencelen.andvari.core.app.CopyKey
import io.silencelen.andvari.core.app.CopyLine
import io.silencelen.andvari.core.app.KitWipedNotice
import io.silencelen.andvari.core.app.MoveNote
import io.silencelen.andvari.core.app.MoveStoredNotice
import io.silencelen.andvari.core.app.OperatorHelpStage
import io.silencelen.andvari.core.app.PersonName
import io.silencelen.andvari.core.app.PolicyWipeNotice
import io.silencelen.andvari.core.app.RecoveryRequestRow
import io.silencelen.andvari.core.app.WaitingKind
import io.silencelen.andvari.core.app.WaitingNotice
import io.silencelen.andvari.core.app.content.ContentNoticeKind
import io.silencelen.andvari.core.app.content.ContentState
import io.silencelen.andvari.core.app.content.FakeVaultContent
import io.silencelen.andvari.core.app.content.HeldVaultRow
import io.silencelen.andvari.core.app.content.LockCut
import io.silencelen.andvari.core.app.content.LockCutKind
import io.silencelen.andvari.core.app.content.VaultContent
import io.silencelen.andvari.core.app.fake.FakeAppApi
import io.silencelen.andvari.core.app.fake.FakeScene
import io.silencelen.andvari.core.app.fake.FakeScenes
import io.silencelen.andvari.core.client.items.ItemNotice
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * A notice that comes up by itself, after a sync for example, stands on the page while the person is somewhere else on it.
 * Someone who does not see it finds it only by chance, so a screen reader says it once while the app runs
 * ([IphoneRow.Line.onceKey]). Each case takes one kind of notice through its drawings: its lines keep their keys while
 * it says the same, on every page and through a lock, and a line that says something else has another key. Only the
 * open vault's own notice gets new keys after a lock, because its words are not kept that long.
 */
class IphoneNoticesSaidOnceTest {
    /** The fake, whose picture and content carry what a case puts there. */
    private class Put(val fake: FakeAppApi) : AppApi by fake {
        var prompts: List<AccountPrompt>? = null
        var stored: List<MoveStoredNotice>? = null
        var notes: List<MoveNote>? = null
        var waiting: List<WaitingNotice>? = null
        var policy: PolicyWipeNotice? = null
        var wiped: KitWipedNotice? = null

        /** The lines of a copy that stopped after a restore of the server, in place of the fake's own. */
        var stop: List<CopyLine>? = null

        /** Another screen on show, in place of the fake's. */
        var away: AppSnapshot? = null
        var shape: (ContentState) -> ContentState = { it }
        private var handed: Content? = null

        inner class Content(val inner: VaultContent) : VaultContent by inner {
            override val state: ContentState get() = shape(inner.state)

            override fun observe(listener: (ContentState) -> Unit) = inner.observe { listener(shape(it)) }
        }

        override val content: VaultContent?
            get() {
                val c = fake.content ?: return null
                val h = handed
                return if (h != null && h.inner === c) h else Content(c).also { handed = it }
            }

        override val snapshot: AppSnapshot
            get() {
                away?.let { return it }
                val s = fake.snapshot
                return AppSnapshot(
                    s.phase, s.entry, s.locked, s.account?.let { withParts(it) }, s.instance, s.oldData, s.busy,
                    kitWiped = wiped ?: s.kitWiped, policyWipe = policy ?: s.policyWipe,
                )
            }

        private val followed = MutableStateFlow(fake.snapshot)

        override val snapshots: StateFlow<AppSnapshot> get() = followed

        fun hand(): AppSnapshot = snapshot.also { followed.value = it }

        private fun withParts(a: AccountSnapshot) = AccountSnapshot(
            a.email, a.accountId, a.operatorAccount, a.serverStopped, prompts ?: a.prompts, a.vaults, a.contacts, a.comparing, a.links, a.opened,
            a.members, a.shareWarning, a.moving, a.devices, a.deviceLink, a.recovery, a.kit, a.deletion, a.quickUnlock, a.policy,
            a.twoStep, a.kitAfterMove, a.contentRevision, a.signedOutByServer, a.sessionNotConfirmed, a.endLine, a.inviteNotUsed,
            a.liveUpdates, a.unfinishedMoves, stored ?: a.movesStoredOutside, a.signInNotice, a.kitDueAtOpening, notes ?: a.moveNotes,
            waiting ?: a.waitingNotices, stop ?: a.restoredStop,
        )
    }

    private class Bed(scene: FakeScene = FakeScene.VAULTS) {
        val crashes = Crashes()
        val api = Put(fake(scene))
        val m = model(api, crashes)
        val screens = IphoneScreens(m, crashes.scope, {})

        init {
            seen()
        }

        fun seen() = m.onSnapshot(api.hand())
        fun content(): FakeVaultContent = assertNotNull(api.fake.fakeContent, "the bed: the vault is open")
        fun lines(at: String): List<IphoneRow.Line> {
            val rows = ArrayList<IphoneRow>()
            IphoneForm.walk(screens.rows.rows) { rows += it }
            return rows.filterIsInstance<IphoneRow.Line>().filter { it.id.startsWith(at) }
        }

        /**
         * The key of each line said once whose id starts with [at], in the order drawn. No two lines share a key, or one of
         * them would never be said; and a key outlives a lock, so it holds no name of the case's own.
         */
        fun once(at: String): Map<String, String> {
            val said = lines(at).filter { it.onceKey != null }.associate { it.id to assertNotNull(it.onceKey) }
            assertEquals(said.size, said.values.toSet().size, "each line has a key of its own: $said")
            for (key in said.values) assertFalse(MINE in key, "a key outlives a lock and holds no word of the vault: $key")
            return said
        }

        fun keys(at: String): Set<String> = once(at).values.toSet()

        /** The key of the only line under [at] that is said once; the case fails unless there is exactly one. */
        fun key(at: String): String {
            val keys = keys(at)
            assertEquals(1, keys.size, "exactly one line is said")
            return keys.single()
        }

        /** The notice is on show with [lines] lines, said or not. */
        fun drawn(at: String, lines: Int) = assertEquals(lines, lines(at).size, "the bed: drawn")

        /** The content's state changed to [change] and published, as the content publishes each of its states. */
        fun shape(change: (ContentState) -> ContentState) {
            api.shape = change
            content().setQuery("")
            seen()
        }

        /** A lock, [during] it, and the unlock with the master password. */
        fun lockAndOpen(during: () -> Unit = {}) {
            api.fake.lock()
            seen()
            during()
            m.run({ unlock(assertNotNull(snapshot.locked), FakeScenes.PASSWORD) })
            seen()
            assertEquals(AppPhase.UNLOCKED, api.snapshot.phase, "the bed: opened again")
        }

        fun waiting(vararg n: WaitingNotice) {
            api.waiting = n.toList()
            seen()
        }

        fun stored(vararg n: MoveStoredNotice) {
            api.stored = n.toList()
            seen()
        }

        fun note(n: MoveNote) {
            api.notes = listOf(n)
            seen()
        }

        fun asked(p: AccountPrompt.RecoveryRequest) {
            api.prompts = listOf(p)
            seen()
        }

        fun policy(n: PolicyWipeNotice) {
            api.policy = n
            seen()
        }

        fun kit(n: KitWipedNotice) {
            api.wiped = n
            seen()
        }

        fun notice(token: Long, words: String?) = shape { it.with(token.takeIf { words != null }, words, ContentNoticeKind.RECORDS) }
        fun cut(token: Long, vararg cuts: LockCut) = shape { it.with(token, cuts.joinToString(" ") { c -> c.line }, ContentNoticeKind.LOCK, cuts.toList()) }
        fun held(row: HeldVaultRow) = shape { it.with(null, null, null, held = listOf(row)) }
    }

    /** Attack: a change found made after all is met only by chance, or is said again at every sync and after every lock. */
    @Test
    fun whatBecameOfAChangeToASharedVaultIsSaidOnce() {
        val b = Bed()
        b.waiting(found("n-1"))
        b.drawn("$WAITING.", 2)
        val first = b.keys(WAITING)
        assertEquals(2, first.size, "the line, and the person it names")
        b.waiting(found("n-1"))
        assertEquals(first, b.keys(WAITING), "the same notice, handed again")
        b.lockAndOpen()
        assertEquals(first, b.keys(WAITING), "the same notice after a lock")
        b.waiting(found("n-2"))
        assertTrue(b.keys(WAITING).none { it in first }, "another change found, though in the same words")
        assertEquals(2, b.keys(WAITING).size, "the other change found is said too: its line and its person")
        // The engine keeps a notice's id when its line changes.
        b.waiting(found("n-3", CopyKey.WAITING_FOUND_DELETED_NO_RESTORE))
        val deleted = b.keys(WAITING)
        assertEquals(2, deleted.size, "the deletion is said: its line, and the person it names")
        b.waiting(found("n-3", CopyKey.WAITING_FOUND_DELETED))
        assertTrue(b.keys(WAITING).none { it in deleted }, "the same notice, now that the vault can be restored")
        assertEquals(2, b.keys(WAITING).size, "that it can be restored is said too: its line, and the person it names")
        b.crashes.none()
    }

    /** Attack: a line that tells of nothing lost, of nobody with access and of nothing to do is said; or another is left out. */
    @Test
    fun ofTheChangesThatWaitedOnlyThreeEndsAreNotSaid() {
        val silent = setOf(CopyKey.WAITING_FOUND_NOT_MADE, CopyKey.WAITING_FOUND_NOT_MADE_YET, CopyKey.WAITING_FOUND_DELETED_RESTORED_SINCE)
        val ends = CopyKey.entries.filter { it.name.startsWith("WAITING_FOUND_") }
        assertTrue(ends.containsAll(silent) && ends.size > silent.size, "the bed: $ends")
        val b = Bed()
        for (end in ends) {
            b.waiting(found("n-${end.ordinal}", end))
            assertEquals(2, b.lines("$WAITING.").size, "the bed: ${end.name} is drawn")
            assertEquals(if (end in silent) 0 else 2, b.once(WAITING).size, end.name)
        }
        b.crashes.none()
    }

    /** Attack: a notice drawn on the list and on a page over it is said twice. */
    @Test
    fun aNoticeKeepsItsKeysOnEveryPage() {
        val b = Bed()
        b.waiting(found("n-1"))
        b.drawn("$WAITING.", 2)
        val list = b.keys(WAITING)
        assertEquals(2, list.size, "said on the list")
        b.screens.actions.openSettings()
        b.seen()
        assertTrue(b.m.settingsOnShow(), "the bed: Settings")
        assertEquals(list, b.keys(WAITING), "the same keys on Settings")
        b.crashes.none()
    }

    /** Attack: the items to copy out of a vault deleted early are never said, or a later count is not. */
    @Test
    fun aVaultDeletedBeforeItsMoveFinishedIsSaidOnceWithItsCounts() {
        val b = Bed()
        b.stored(stored(2, 1, carried = 1, kept = 1))
        b.drawn("$STORED.", 3)
        val first = b.keys(STORED)
        assertEquals(3, first.size, "what happened, what was carried and what was kept")
        b.stored(stored(2, 1, carried = 1, kept = 1))
        assertEquals(first, b.keys(STORED), "the same notice, handed again")
        for (more in listOf(stored(3, 1, carried = 1, kept = 1), stored(2, 2, carried = 1, kept = 1), stored(2, 1, carried = 2, kept = 1), stored(2, 1, carried = 1, kept = 2))) {
            b.stored(more)
            assertEquals(2, b.keys(STORED).count { it in first }, "only the line with the new count is said again")
            assertEquals(3, b.keys(STORED).size, "the line with the new count is said too")
        }
        b.stored(stored(2, 1, carried = 0, kept = 0, copied = CopyLine.of(CopyKey.CANCEL)))
        assertEquals(1, b.keys(STORED).size, "the answer to a press of the person's own is not said by itself")
        b.crashes.none()
    }

    /** Attack: a vault that takes no more changes is read as one that works, because nobody was told. */
    @Test
    fun aCopyStoppedAfterARestoreSaysEachOfItsLinesOnce() {
        val b = Bed()
        b.api.fake.script.jumpStopsTheCopy()
        b.seen()
        val lines = assertNotNull(b.api.snapshot.account, "the bed: signed in").restoredStop
        assertEquals(3, lines.size, "the bed: stopped")
        b.drawn("$RESTORED.", 3)
        val first = b.keys(RESTORED)
        assertEquals(3, first.size, "each of the three lines is said")
        b.lockAndOpen()
        assertEquals(first, b.keys(RESTORED), "not again after a lock")
        // Signed out and in again, the vault works. Then the server is restored a second time.
        b.api.stop = emptyList()
        b.seen()
        b.drawn("$RESTORED.", 0)
        b.api.stop = null
        b.seen()
        assertTrue(b.keys(RESTORED).none { it in first }, "a second stop, though in the same words")
        assertEquals(3, b.keys(RESTORED).size, "the second stop is said too")
        b.crashes.none()
    }

    /** Attack: someone the move removed can still open a vault and nobody is told; or every note of a move interrupts. */
    @Test
    fun aMovesNoteIsSaidOnlyWhereSomeoneCanStillOpenAVault() {
        val b = Bed()
        for ((n, holds) in listOf(CopyKey.MOVE_HALF_MADE_KEPT_MEMBER_HOLDS, CopyKey.MOVE_HALF_MADE_FROZEN_MEMBER_HOLDS).withIndex()) {
            fun note() = MoveNote(
                "old-$n", "new-$n", listOf(CopyLine.of(CopyKey.MOVE_HALF_MADE_FROZEN, "$MINE-Family 2"), CopyLine.of(holds, "$MINE-Family 2")),
                PersonName.Contact("$MINE-Ann"),
            )
            b.note(note())
            b.drawn("$NOTE.", 3)
            val first = b.keys(NOTE)
            assertEquals(3, first.size, "$holds: both lines and the person")
            b.note(note())
            assertEquals(first, b.keys(NOTE), "$holds: the same note, handed again")
        }
        b.note(MoveNote("old-1", "new-1", listOf(CopyLine.of(CopyKey.MOVE_KEPT_BESIDE_CHANGED, "2", "$MINE-Family 2")), null))
        assertEquals(1, b.lines("$NOTE.").size, "the bed: drawn")
        assertEquals(emptySet(), b.keys(NOTE), "a note of copies kept beside is only drawn")
        b.crashes.none()
    }

    /** Attack: a loss is said again at every sync, a new one is not, or the words of one stay in memory through a lock. */
    @Test
    fun theContentsNoticeIsSaidOnceAndThenOnlyWhatIsNewInIt() {
        val b = Bed()
        b.notice(1, "$MINE one")
        b.drawn(CONTENT, 1)
        val one = b.key(CONTENT)
        b.notice(1, "$MINE one")
        assertEquals(one, b.key(CONTENT), "drawn again")
        b.notice(2, "$MINE one")
        assertEquals(one, b.key(CONTENT), "the same words after the next sync")
        b.notice(3, "$MINE two")
        val two = b.key(CONTENT)
        assertNotEquals(one, two, "other words")
        b.notice(4, null)
        b.drawn(CONTENT, 0)
        b.notice(5, "$MINE two")
        assertNotEquals(two, b.key(CONTENT), "the same words once the notice had gone")

        val save = LockCut(LockCutKind.SAVE, "$MINE-note", "", 0, 0)
        val move = LockCut(LockCutKind.MOVE, "$MINE-door", "$MINE-Family", 0, 0)
        b.cut(6, save)
        val saved = b.key(CONTENT)
        b.cut(7, save, move)
        val both = b.once(CONTENT).values.toList()
        assertEquals(2, both.size, "each line of what a lock cut short")
        assertEquals(saved, both[0], "the line that stood keeps its key")
        b.cut(8, move)
        assertEquals(both[1], b.key(CONTENT), "the one that stays keeps its own")
        b.cut(9, move, move)
        assertEquals(listOf(both[1]), b.keys(CONTENT).filter { it in both }, "the same words a second time are a second line")
        assertEquals(2, b.keys(CONTENT).size, "each of the two equal lines has a key of its own")

        b.lockAndOpen { b.api.shape = { it.with(10, "${move.line} ${move.line}", ContentNoticeKind.LOCK, listOf(move, move)) } }
        assertEquals(2, b.keys(CONTENT).size, "the bed: the same words after a lock")
        assertTrue(b.keys(CONTENT).none { it in both }, "nothing of a notice's words is kept through a lock")
        b.crashes.none()
    }

    /** Attack: changes lost with a copy that the server's rules removed are not said, or a removal that lost nothing is. */
    @Test
    fun aRemovedCopyIsSaidWhereAChangeIsLostMayBeOrWaits() {
        val b = Bed()
        var said = 0
        for (lost in 0..2) for (unsure in 0..2) for (cannotTell in listOf(false, true)) for (moves in 0..2) for (held in 0..2) for (parked in 0..2) {
            b.policy(PolicyWipeNotice.of("https://example.test", "$MINE-server", lost, unsure, cannotTell, unfinishedMoves = moves, held = held, parked = parked))
            val tells = cannotTell || lost + unsure + moves + held + parked > 0
            val drawn = b.lines(POLICY).size
            assertTrue(drawn > 0, "the bed: drawn")
            assertEquals(if (tells) drawn else 0, b.once(POLICY).size, "lost $lost, unsure $unsure, cannot tell $cannotTell, moves $moves, held $held, parked $parked")
            if (tells) said++
        }
        assertEquals(485, said, "the bed: every way but one")
        val first = b.keys(POLICY)
        b.seen()
        assertEquals(first, b.keys(POLICY), "drawn again")
        b.lockAndOpen()
        assertEquals(first, b.keys(POLICY), "not again after a lock")
        b.policy(PolicyWipeNotice.of("https://example.test", "$MINE-server", 3, 0, false))
        assertTrue(b.keys(POLICY).none { it in first }, "another removal, or other counts")
        b.crashes.none()
    }

    /** Attack: the kit in the person's drawer opens nothing any more, and nobody tells them. */
    @Test
    fun aHiddenRecoveryKitIsSaidOnce() {
        val b = Bed()
        fun kit() = KitWipedNotice("$MINE@example.com", CopyKey.KIT_WIPED_AFTER_RECOVERY_NOT_HERE, CopyKey.KIT_NOT_HERE_WHY_ANOTHER_KEPT)
        b.kit(kit())
        b.drawn(KIT, 2)
        val first = b.keys(KIT)
        assertEquals(2, first.size, "what became of the kit, and why not here")
        b.seen()
        assertEquals(first, b.keys(KIT), "drawn again")
        b.kit(kit())
        assertTrue(b.keys(KIT).none { it in first }, "another kit")
        b.crashes.none()
    }

    /** Attack: someone tries to reset the account while its owner is on the page and hears nothing; or a second try is not said. */
    @Test
    fun aRequestToResetTheAccountIsSaidOnceAndSoIsWhatChangesInIt() {
        val b = Bed()
        b.asked(AccountPrompt.RecoveryRequest(listOf(request("r-1"))))
        b.drawn("$RECOVERY.", 2)
        val alert = b.key(RECOVERY)
        b.asked(AccountPrompt.RecoveryRequest(listOf(request("r-1"))))
        assertEquals(alert, b.key(RECOVERY), "the same request, handed again")
        b.lockAndOpen()
        assertEquals(alert, b.key(RECOVERY), "not again after a lock")

        b.asked(AccountPrompt.RecoveryRequest(listOf(request("r-1", answered = true))))
        val flagged = b.keys(RECOVERY)
        assertEquals(2, flagged.size, "the alert, and that whoever asked can go on now")
        assertTrue(alert in flagged, "the alert keeps its key, so only the flag is said")

        b.asked(AccountPrompt.RecoveryRequest(listOf(request("r-1", answered = true), request("r-2"))))
        val two = b.keys(RECOVERY)
        assertFalse(alert in two, "a second request is said")
        assertEquals(1, two.count { it in flagged }, "what was said of the first is not said again")
        b.asked(AccountPrompt.RecoveryRequest(listOf(request("r-2"), request("r-1", answered = true))))
        assertEquals(two, b.keys(RECOVERY), "the same two, listed in another order")

        b.asked(AccountPrompt.RecoveryRequest(emptyList(), unreadable = true, stoppedLine = CopyKey.RECOVERY_REQUEST_CANCEL_OVER_STOP))
        assertEquals(3, b.keys(RECOVERY).size, "a request that can't be read, and what a stopped copy can still do")
        assertFalse(alert in b.keys(RECOVERY), "a request that can't be read is a notice of its own")
        b.crashes.none()
    }

    /** Attack: changes the server refused, a version that waits or a vault that went are met only by chance. */
    @Test
    fun everyNoticeAboutAVaultIsSaidOnce() {
        val b = Bed()
        val kinds = listOf(
            ItemNotice.WRITE_DENIED, ItemNotice.CONFLICT_COPY_WAITS, ItemNotice.CONFLICT_COPY_GIVEN_UP, ItemNotice.REMOVED, ItemNotice.DELETED,
            ItemNotice.WITHHELD, ItemNotice.RESTORED, ItemNotice.ROLLBACK, ItemNotice.PERSONAL_KEPT,
        )
        for (kind in kinds) b.content().raiseNotice("v-1", "$MINE-Family", kind, 2)
        b.seen()
        assertEquals(kinds.size, b.lines(VAULT).size, "the bed: each is drawn")
        val first = b.keys(VAULT)
        assertEquals(kinds.size, first.size, "each is said")
        b.lockAndOpen()
        assertEquals(first, b.keys(VAULT), "not again after a lock")
        b.content().raiseNotice("v-1", "$MINE-Family", ItemNotice.WRITE_DENIED, 2)
        b.seen()
        assertEquals(1, b.keys(VAULT).count { it !in first }, "a second refusal in the same words is said")
        b.crashes.none()
    }

    /** Attack: a copy the person can still get back goes on its day, and they never heard of the day. */
    @Test
    fun aKeptCopyWhosePersonWasAddedAgainIsSaidOnceForItsDay() {
        fun row(day: Long, addedAgain: Boolean = true, unsaved: Boolean = false) =
            HeldVaultRow("v-1", "$MINE-Family", "$MINE line", 3, false, day, keepsUnsaved = unsaved, addedAgain = addedAgain)
        val b = Bed()
        b.held(row(1_800_000_000_000L))
        assertTrue(b.lines(HELD).isNotEmpty(), "the bed: drawn")
        val first = b.key(HELD)
        b.held(row(1_800_000_000_000L))
        assertEquals(first, b.key(HELD), "the same day")
        b.held(row(1_900_000_000_000L))
        val later = b.key(HELD)
        assertNotEquals(first, later, "another day")
        b.held(row(1_900_000_000_000L, unsaved = true))
        assertNotEquals(later, b.key(HELD), "no day while changes are kept with it")
        b.held(row(1_800_000_000_000L, addedAgain = false))
        assertTrue(b.lines(HELD).isNotEmpty(), "the bed: drawn")
        assertEquals(emptySet(), b.keys(HELD), "a copy that waits for nobody's answer is only drawn")
        b.crashes.none()
    }

    /** Attack: what the person did came to nothing, and the line that says so stands on another screen than the press did. */
    @Test
    fun anAnswerAboveTheScreenIsSaidOncePerAnswer() {
        val b = Bed(FakeScene.SIGN_IN_CHOICE)
        b.m.say(ModelLine.LOCK_OVERTOOK)
        b.drawn(SAID, 1)
        val first = b.key(SAID)
        b.seen()
        assertEquals(first, b.key(SAID), "drawn again")
        b.m.say(ModelLine.LOCK_OVERTOOK)
        val second = b.key(SAID)
        assertNotEquals(first, second, "the same words, answered a second time")
        b.api.away = fake(FakeScene.FIRST_RUN).snapshot
        b.seen()
        b.drawn(SAID, 0)
        b.api.away = null
        b.seen()
        assertEquals(second, b.key(SAID), "back on its own screen, it is no new answer")
        b.crashes.none()
    }

    /**
     * Attack: the kit goes while its person copies it to paper, because nobody said that a touch keeps it. The warning
     * asks for a touch each time, so it is a status line ([IphoneRow.Line.announceKey]): said whenever it comes up.
     */
    @Test
    fun theWarningBeforeAKitsLockIsSaidWheneverItComesUp() {
        val b = KitBed(FakeScene.CREATE_ACCOUNT)
        val screens = IphoneScreens(b.m, b.crashes.scope, {})
        b.createAccount()
        b.seen()
        fun warning(): IphoneRow.Line? {
            val rows = ArrayList<IphoneRow>()
            IphoneForm.walk(screens.rows.rows) { rows += it }
            return rows.filterIsInstance<IphoneRow.Line>().singleOrNull { it.id == IphoneKitRows.ENTRY + "idle" }
        }
        val kit = assertNotNull(b.kit, "the bed: a kit")
        val until = assertNotNull(kit.idleLockAfterMs) - assertNotNull(kit.idleWarnBeforeMs)
        assertNull(warning(), "the bed: no warning yet")
        b.clock.now = until
        b.m.tick()
        val key = assertNotNull(assertNotNull(warning(), "the bed: the warning").announceKey, "said as it comes up")
        b.clock.now += 1_000
        b.m.tick()
        assertEquals(key, assertNotNull(warning()).announceKey, "not again at each second it counts down")
        b.m.touched()
        b.m.tick()
        assertNull(warning(), "a touch takes it away, so its return is a new appearance")
        b.clock.now += until
        b.m.tick()
        assertNotNull(assertNotNull(warning(), "the bed: the warning again").announceKey, "said again")
        b.crashes.none()
    }

    /** Attack: a line that always stands, an answer where the person pressed or a count is said by itself. */
    @Test
    fun noOtherLineOfAnyScreenIsSaidByItself() {
        val groups = listOf("$WAITING.", "$STORED.", "$NOTE.", "$RECOVERY.", RESTORED, CONTENT, VAULT, HELD, POLICY, KIT, SAID)
        val found = ArrayList<String>()
        var lines = 0
        fun walk(place: String, list: IphoneRowList) = IphoneForm.walk(list.rows) { row ->
            if (row is IphoneRow.Line) {
                lines++
                if (row.onceKey != null && groups.none { row.id.startsWith(it) }) found += "$place: ${row.id}"
            }
        }
        assertTrue(FakeScene.entries.size in 1..500, "the bed: a bounded walk")
        for (scene in FakeScene.entries) {
            val b = RowsBed(scene)
            walk(scene.name, b.screens.rows)
            b.pages().forEachIndexed { i, page -> walk("${scene.name} gallery $i", page) }
            b.crashes.none()
        }
        val b = Bed()
        walk("open vault", b.screens.rows)
        b.screens.actions.openSettings()
        b.seen()
        walk("Settings", b.screens.rows)
        assertTrue(lines > 0, "the bed: the walk met lines")
        assertEquals(emptyList(), found, "lines of no notice that carry a key")
        b.crashes.none()
    }

    private companion object {
        /** In every name of a case's own: a vault's, a person's, a server's, an item's. */
        const val MINE = "k9"
        const val WAITING = IphoneVaultRows.WAITING
        const val STORED = IphoneVaultRows.MOVE_STORED
        const val NOTE = IphoneVaultRows.MOVE_NOTE
        const val RECOVERY = IphoneVaultRows.RECOVERY_PROMPT
        const val RESTORED = IphoneVaultRows.RESTORED
        const val CONTENT = IphoneVaultRows.CONTENT_NOTICE
        const val VAULT = IphoneVaultRows.NOTICE + "."
        const val HELD = IphoneVaultRows.HELD
        const val POLICY = "frame.policyWipe.line."
        const val KIT = "frame.kitWiped.line."
        const val SAID = "frame.said"

        fun found(id: String, end: CopyKey = CopyKey.WAITING_FOUND_MADE_AFTER_ALL) =
            WaitingNotice(id, "v-1", WaitingKind.ADD, PersonName.Contact("$MINE-Ann"), CopyLine.of(end, "$MINE-Family"), null, null, null)

        fun stored(added: Int, changed: Int, carried: Int, kept: Int, copied: CopyLine? = null) = MoveStoredNotice(
            "old-1", "$MINE-Family", "new-1", "$MINE-Family 2", added, changed, true,
            CopyLine.of(CopyKey.MOVE_STORED_OUTSIDE, "$MINE-Family", "$MINE-Family 2", "$added items", "$changed items"), copied,
            carried, if (carried > 0) CopyLine.of(CopyKey.MOVE_STORED_DELETIONS_CARRIED, "$carried", "$MINE-Family 2") else null,
            kept, if (kept > 0) CopyLine.of(CopyKey.MOVE_STORED_DELETIONS_KEPT, "$kept", "$MINE-Family 2") else null,
        )

        fun request(id: String, answered: Boolean = false) =
            RecoveryRequestRow(id, OperatorHelpStage.HOLDING, 1_800_000_000_000L, 1_800_000_000_000L, 1_800_604_800_000L, AppPlatform.WINDOWS, answered)

        fun ContentState.with(token: Long?, notice: String?, kind: ContentNoticeKind?, lockCut: List<LockCut> = emptyList(), held: List<HeldVaultRow> = this.held) =
            ContentState(
                revision = revision, items = items, query = query, vaults = vaults, vaultNotices = vaultNotices, sync = sync, queued = queued,
                serverStopped = serverStopped, syncing = syncing, busy = busy, error = error, notice = notice, trash = trash, history = history,
                attachmentDraft = attachmentDraft, upload = upload, held = held, copying = copying, csvImport = csvImport, exporting = exporting,
                health = health, pendingSaves = pendingSaves, appliedSaves = appliedSaves, deletedVaults = deletedVaults, space = space,
                storage = storage, noticeKind = kind, lockCut = lockCut, noticeToken = token, removingLine = removingLine,
            )
    }
}
