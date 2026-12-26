package io.silencelen.andvari.core.iphone

import io.silencelen.andvari.core.app.AppApi
import io.silencelen.andvari.core.app.AppPhase
import io.silencelen.andvari.core.app.WhoCanRecover
import io.silencelen.andvari.core.app.CopyKey
import io.silencelen.andvari.core.app.KitReason
import io.silencelen.andvari.core.app.KitStep
import io.silencelen.andvari.core.app.MoveNote
import io.silencelen.andvari.core.app.MoveNotes
import io.silencelen.andvari.core.app.MoveStoredNotice
import io.silencelen.andvari.core.app.SharedVaultsApi
import io.silencelen.andvari.core.app.VaultActionResult
import io.silencelen.andvari.core.app.await
import io.silencelen.andvari.core.app.content.VaultContent
import io.silencelen.andvari.core.app.fake.FakeAppApi
import io.silencelen.andvari.core.app.fake.FakeHostLink
import io.silencelen.andvari.core.app.fake.FakeKitState
import io.silencelen.andvari.core.app.fake.FakeScene
import io.silencelen.andvari.core.app.fake.FakeScenes
import io.silencelen.andvari.core.app.fake.FakeScript
import kotlinx.coroutines.CompletableDeferred
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The notices of a move stored outside it and the notes of a move, drawn above the iPhone's vault list over the engine's fake. */
class IphoneAboveMoveNoticesTest {
    /** The fake's shared vaults, counting the calls the notices' presses make; a copy may be given its answer or held. */
    private class Vaults(val inner: SharedVaultsApi) : SharedVaultsApi by inner, MoveNotes {
        var copies = 0
        var storedDismissals = 0
        var noteDismissals = 0
        var answer: VaultActionResult? = null
        var gate: CompletableDeferred<Unit>? = null

        /** The fake copies as it does, then this refusal is answered: a copy that copied some items and was refused. */
        var partialThen: VaultActionResult? = null

        override suspend fun bringLateIntoMove(notice: MoveStoredNotice): VaultActionResult {
            copies++
            gate?.await()
            answer?.let { return it }
            val r = inner.bringLateIntoMove(notice)
            return partialThen ?: r
        }

        override fun dismissMoveStored(notice: MoveStoredNotice) {
            storedDismissals++
            inner.dismissMoveStored(notice)
        }

        override fun dismissMoveNote(note: MoveNote) {
            noteDismissals++
            (inner as MoveNotes).dismissMoveNote(note)
        }
    }

    private class Counts(val fake: FakeAppApi) : AppApi by fake {
        val counted = Vaults(fake.vaults)
        override val vaults: SharedVaultsApi = counted

        /** While set, the vault is open but no content is handed. */
        var noContent = false
        override val content: VaultContent? get() = if (noContent) null else fake.content
    }

    private class Bed {
        val crashes = Crashes()
        val fake = fake(FakeScene.VAULTS)
        val api = Counts(fake)
        var now = 60_000L
        val m = model(api, crashes, { now })
        val screens = IphoneScreens(m, crashes.scope, {})
        val actions = screens.actions
        val calls get() = api.counted

        fun seen() = m.onSnapshot(api.snapshot)
        fun account() = assertNotNull(api.snapshot.account, "the bed: signed in")
        fun all(): List<IphoneRow> = ArrayList<IphoneRow>().also { out -> IphoneForm.walk(screens.rows.rows) { out += it } }
        fun ids(): List<String> = all().map { it.id }.filter { !it.startsWith("frame.") }
        fun press(id: String): IphoneRow.Press = assertIs<IphoneRow.Press>(all().single { it.id == id }, id)
        fun line(id: String): IphoneRow.Line = assertIs<IphoneRow.Line>(all().single { it.id == id }, id)
        /** A touch on the row [id], [after] milliseconds after it is drawn here: a second where none is given, when a Close can act. */
        fun tap(id: String, after: Long = 1_000) {
            val row = press(id)
            now += after
            row.tap.press(emptyMap())
            seen()
        }

        fun stored(i: Int): MoveStoredNotice = account().movesStoredOutside[i]
        fun at(n: MoveStoredNotice): String = "vault.above.moveStored.${actions.moveStoredNumber(n)}"
        fun at(n: MoveNote): String = "vault.above.moveNote.${actions.moveNoteNumber(n)}"

        fun unlock() {
            m.run({ unlock(assertNotNull(snapshot.locked), FakeScenes.PASSWORD) })
            seen()
            assertEquals(AppPhase.UNLOCKED, api.snapshot.phase, "the bed: opened")
        }

        /**
         * A "Move everything" of the vault [name] into [into]; with [storedLater] its deletion waits and the server stores it
         * later, outside the move, with items to copy. A member who cannot be added is removed by the move.
         */
        fun move(name: String, into: String, storedLater: Boolean) {
            val v = fake.vaults
            fake.script.moveDeleteUnanswered = storedLater
            assertEquals(VaultActionResult.DONE, await { v.openMoveEverything(account().vaults.first { it.name == name }) }, "the bed: the move opens")
            val cannot = assertNotNull(account().moving).members.firstOrNull { !it.canBeAdded }?.userId
            if (cannot != null) {
                v.closeMoveEverything()
                assertEquals(VaultActionResult.DONE, await { v.openMembers(account().vaults.first { it.name == name }) })
                assertEquals(VaultActionResult.DONE, await { v.openMoveEverythingRemoving(assertNotNull(account().members).members.first { it.userId == cannot }) })
                v.closeMembers()
            }
            val want = if (storedLater) VaultActionResult.SENT_PENDING else VaultActionResult.DONE
            assertEquals(want, await { v.moveEverything(assertNotNull(account().moving), into) }, "the bed: the move ran")
            v.closeMoveEverything()
            if (storedLater) assertTrue(fake.script.serverStoresMoveDeleteLater(added = 2, changed = 1), "the bed: stored outside")
            fake.script.moveDeleteUnanswered = false
            seen()
        }

        /** Two notices of moves stored outside, each with something to copy. */
        fun twoStored() {
            move("Family", "Family 2", true)
            assertEquals(VaultActionResult.DONE, await { fake.vaults.createVault("Solo") }, "the bed: a second vault")
            seen()
            move("Solo", "Solo 2", true)
            val notices = account().movesStoredOutside
            assertEquals(2, notices.size, "the bed: two notices")
            assertTrue(notices.all { it.canCopy && it.copiedLine == null }, "the bed: both can copy")
        }

        /** A notice of a stored move and a move's note, both standing. */
        fun storedAndNoted() {
            fake.script.nextMoveKeptBeside = FakeScript.KeptBeside(1, 0, 0)
            assertEquals(VaultActionResult.DONE, await { fake.vaults.createVault("Solo") })
            seen()
            move("Solo", "Solo 2", false)
            move("Family", "Family 2", true)
            assertEquals(1, account().movesStoredOutside.size, "the bed: one stored notice")
            assertEquals(1, account().moveNotes.size, "the bed: one note")
        }

        /** The notice that stands now for the old vault [oldVaultId]. */
        fun standing(oldVaultId: String): MoveStoredNotice = account().movesStoredOutside.single { it.oldVaultId == oldVaultId }

        /** What the list says for [r], by the Sharing page's rule. */
        fun said(r: VaultActionResult): String = assertNotNull(IphoneSentences.said(Said(m.placeOf(api.snapshot), r, assertNotNull(m.wordsFor(r))))).shown()

        fun noticeRows(): List<String> = ids().filter { it.startsWith("vault.above.move") }

        /** One recovery kit's page stands in front of the vault. */
        fun kitInFront() {
            val s = assertNotNull(fake.session, "the bed: a session")
            s.kit = FakeKitState(s.account, KitReason.FIRST_KIT, KitStep.REVEAL, inEntry = false) {}
            fake.publish()
            seen()
            assertNotNull(account().kit, "the bed: the kit's page")
        }

        /** One device link's page stands in front of the vault. */
        fun deviceLinkInFront() {
            val s = assertNotNull(fake.session, "the bed: a session")
            s.hostLink = FakeHostLink("k9-link", Long.MAX_VALUE / 4, "k9-code")
            fake.publish()
            seen()
            assertNotNull(account().deviceLink, "the bed: the link's page")
        }

        /** A comparison of codes with a contact stands in front of the vault. */
        fun comparingInFront() {
            val s = assertNotNull(fake.session, "the bed: a session")
            s.comparing = assertNotNull(s.account.contacts.firstOrNull(), "the bed: a contact").userId
            fake.publish()
            seen()
            assertNotNull(account().comparing, "the bed: the comparison")
        }

        fun nothingCalled(what: String) {
            assertEquals(0, calls.copies, "$what: no copy")
            assertEquals(0, calls.storedDismissals, "$what: no close of a stored notice")
            assertEquals(0, calls.noteDismissals, "$what: no close of a note")
        }
    }

    /** Attack: on the bare list drawn while no content is handed, a Copy or a Close is drawn on and acts on nothing. */
    @Test
    fun withNoContentHandedTheNoticesPressesAreDrawnOff() {
        val b = Bed()
        b.storedAndNoted()
        b.api.noContent = true
        b.seen()
        assertNull(b.m.content.value, "the bed: no content handed")
        val ids = { listOf("${b.at(b.stored(0))}.copy", "${b.at(b.stored(0))}.close", "${b.at(b.account().moveNotes.single())}.close") }
        for (id in ids()) {
            assertFalse(b.press(id).enabled, "$id: drawn off")
            b.press(id).tap.press(emptyMap())
        }
        b.seen()
        b.nothingCalled("no content handed")
        b.api.noContent = false
        b.seen()
        for (id in ids()) assertTrue(b.press(id).enabled, "$id: on again")
        b.crashes.none()
    }

    /** Attack: a touch meant for what stood there before puts a move's notice away unread. */
    @Test
    fun inItsFirstSecondANoticesCloseDoesNothing() {
        val b = Bed()
        b.storedAndNoted()
        val stored = "${b.at(b.stored(0))}.close"
        b.tap(stored, after = 200)
        assertEquals(0, b.calls.storedDismissals, "a touch 200 ms after it came up leaves it")
        b.tap(stored, after = 800)
        assertEquals(1, b.calls.storedDismissals, "a touch a second after it came up puts it away")
        b.crashes.none()
    }

    /** Attack: the second touch of a double tap on the notice's Close puts away the note that moves up into its place. */
    @Test
    fun theNoteThatMovesUpTakesNoCloseForASecond() {
        val b = Bed()
        b.storedAndNoted()
        val stored = "${b.at(b.stored(0))}.close"
        val noted = "${b.at(b.account().moveNotes.single())}.close"
        assertTrue(b.ids().indexOf(stored) < b.ids().indexOf(noted), "the bed: the notice stands above the note")
        b.tap(stored)
        assertEquals(1, b.calls.storedDismissals, "the bed: the notice is put away")
        b.tap(noted, after = 200)
        assertEquals(0, b.calls.noteDismissals, "a touch 200 ms after it moved up leaves it")
        b.tap(noted, after = 800)
        assertEquals(1, b.calls.noteDismissals, "a touch a second after it moved up puts it away")
        b.crashes.none()
    }

    /** Attack: a press kept from one notice reaches another notice once the first went. */
    @Test
    fun aPressKeptFromOneNoticeActsOnNoOther() {
        val b = Bed()
        b.twoStored()
        val first = b.stored(0)
        val second = b.stored(1)
        val firstAt = b.at(first)
        val secondAt = b.at(second)
        val ids = b.ids()
        assertEquals(ids.size, ids.toSet().size, "no id twice: $ids")
        assertTrue(firstAt != secondAt, "each notice its own ids")
        val keptClose = b.press("$firstAt.close")
        val keptCopy = b.press("$firstAt.copy")
        b.tap("$firstAt.close")
        assertEquals(1, b.calls.storedDismissals, "the first closed once")
        assertTrue(b.account().movesStoredOutside.none { it === first }, "the first went")
        assertTrue(b.ids().none { it.startsWith("$firstAt.") }, "none of the first's rows")
        keptClose.tap.press(emptyMap())
        b.seen()
        keptCopy.tap.press(emptyMap())
        b.seen()
        assertEquals(1, b.calls.storedDismissals, "the kept Close closed nothing")
        assertEquals(0, b.calls.copies, "the kept Copy copied nothing")
        assertTrue(b.account().movesStoredOutside.single() === second, "the second stands as it was")
        b.tap("$secondAt.close")
        assertEquals(2, b.calls.storedDismissals, "its own Close, once")
        b.crashes.none()
    }

    /** Attack: a Copy kept from before a copy acts on the notice the copy left, or stays drawn. */
    @Test
    fun aKeptCopyAfterTheNoticeChangedSendsNothing() {
        val b = Bed()
        b.move("Family", "Family 2", true)
        val before = b.stored(0)
        val at = b.at(before)
        assertEquals(IphoneLineLook.PLAIN, b.line("$at.line").look)
        assertEquals(IphoneText.of(before.line).shown(), b.line("$at.line").text.shown())
        val kept = b.press("$at.copy")
        assertTrue(kept.enabled, "enabled while not busy")
        b.tap("$at.copy")
        assertEquals(1, b.calls.copies, "copied once")
        val after = b.stored(0)
        assertTrue(after !== before && after.copiedLine != null, "the bed: a new notice after the copy")
        val now = b.at(after)
        assertTrue(now != at, "a new number for the new notice")
        assertTrue(b.ids().none { it.endsWith(".copy") }, "no Copy once copied")
        assertEquals(IphoneLineLook.QUIET, b.line("$now.copied").look)
        assertEquals(IphoneText.of(assertNotNull(after.copiedLine)).shown(), b.line("$now.copied").text.shown())
        kept.tap.press(emptyMap())
        b.seen()
        b.actions.bringLateIntoMove(b.actions.moveStoredNumber(before)) {}
        assertEquals(1, b.calls.copies, "the kept Copy sends nothing")
        b.crashes.none()
    }

    /** Attack: a second Copy, of the same notice or of another, while one runs. */
    @Test
    fun oneCopyAtATimeForAllNotices() {
        val b = Bed()
        b.twoStored()
        val first = b.stored(0)
        val second = b.stored(1)
        val g = CompletableDeferred<Unit>()
        b.calls.gate = g
        b.press("${b.at(first)}.copy").tap.press(emptyMap())
        b.press("${b.at(first)}.copy").tap.press(emptyMap())
        b.actions.bringLateIntoMove(b.actions.moveStoredNumber(first)) {}
        b.press("${b.at(second)}.copy").tap.press(emptyMap())
        b.actions.bringLateIntoMove(b.actions.moveStoredNumber(second)) {}
        assertEquals(1, b.calls.copies, "one call while one runs")
        b.calls.gate = null
        g.complete(Unit)
        b.seen()
        b.tap("${b.at(b.account().movesStoredOutside.first { it.oldVaultId == second.oldVaultId })}.copy")
        assertEquals(2, b.calls.copies, "the next copy once the first ended")
        b.crashes.none()
    }

    /** Attack: a press of a notice acts under a page of the account that hides the vault, while locked, or by a number never handed out. */
    @Test
    fun nothingActsUnderACoverWhileLockedOrForANumberNeverHandedOut() {
        val covers = listOf<Pair<String, (Bed) -> Unit>>(
            "kit" to { it.kitInFront() },
            "device link" to { it.deviceLinkInFront() },
            "comparing" to { it.comparingInFront() },
            "locked" to { it.actions.lock(); it.seen() },
        )
        assertTrue(covers.size < 10, "the bed: a bounded walk")
        for ((what, cover) in covers) {
            val b = Bed()
            b.storedAndNoted()
            val notice = b.stored(0)
            val note = b.account().moveNotes.single()
            val stored = b.actions.moveStoredNumber(notice)
            val noted = b.actions.moveNoteNumber(note)
            val kept = listOf("${b.at(notice)}.copy", "${b.at(notice)}.close", "${b.at(note)}.close").map { b.press(it) }

            b.actions.bringLateIntoMove(999_999L) {}
            b.actions.dismissMoveStored(999_999L)
            b.actions.dismissMoveNote(999_999L)
            b.nothingCalled("$what: a number never handed out")

            cover(b)
            assertEquals(emptyList(), b.noticeRows(), "$what: no row of the notices drawn")
            b.now += 1_000
            for (k in kept) k.tap.press(emptyMap())
            b.actions.bringLateIntoMove(stored) {}
            b.actions.dismissMoveStored(stored)
            b.actions.dismissMoveNote(noted)
            b.seen()
            b.nothingCalled(what)
            b.crashes.none()
        }
    }

    /** Attack: the presses drawn above the Sharing and the Settings page stand enabled and act on nothing. */
    @Test
    fun aDrawnPressActsOnTheSharingAndTheSettingsPage() {
        val pages = listOf<Pair<String, (Bed) -> Unit>>("sharing" to { it.actions.openSharing() }, "settings" to { it.actions.openSettings() })
        assertTrue(pages.size < 5, "the bed: a bounded walk")
        for ((page, open) in pages) {
            val b = Bed()
            b.storedAndNoted()
            open(b)
            b.seen()
            assertTrue(IphoneVaultRows.SEARCH !in b.ids(), "$page: the bed: the bare list is not on show")
            val copy = b.press("${b.at(b.stored(0))}.copy")
            assertTrue(copy.enabled, "$page: Copy enabled")
            b.tap(copy.id)
            assertEquals(1, b.calls.copies, "$page: copied once")
            val now = b.stored(0)
            assertNotNull(now.copiedLine, "$page: the count stands")
            assertTrue("${b.at(now)}.copied" in b.ids(), "$page: the count drawn")
            b.tap("${b.at(now)}.close")
            assertEquals(1, b.calls.storedDismissals, "$page: closed once")
            assertTrue(b.account().movesStoredOutside.isEmpty(), "$page: the notice went")
            b.tap("${b.at(b.account().moveNotes.single())}.close")
            assertEquals(1, b.calls.noteDismissals, "$page: the note closed once")
            assertTrue(b.account().moveNotes.isEmpty(), "$page: the note went")
            assertTrue(IphoneVaultRows.SEARCH !in b.ids(), "$page: still on that page")
            b.crashes.none()
        }
    }

    /** Attack: the notices' wider gate lets the captured logins' presses act off the bare list too. */
    @Test
    fun theCapturedLoginsStillActOnlyOnTheBareList() {
        val b = Bed()
        b.storedAndNoted()
        assertNotNull(b.m.pendingSavesOpening(), "the bare list: the logins act")
        val pages = listOf<Pair<String, (Bed) -> Unit>>("sharing" to { it.actions.openSharing() }, "settings" to { it.actions.openSettings() })
        for ((page, open) in pages) {
            open(b)
            b.seen()
            assertNull(b.m.pendingSavesOpening(), "$page: the logins act on nothing")
            val note = b.account().moveNotes.firstOrNull()
            if (note != null) {
                b.tap("${b.at(note)}.close")
                assertEquals(1, b.calls.noteDismissals, "$page: while a notice acts")
            }
            assertNull(b.m.pendingSavesOpening(), "$page: still nothing")
            if (page == "sharing") b.actions.closeSharing() else b.actions.closeSettings()
            b.seen()
        }
        assertNotNull(b.m.pendingSavesOpening(), "the bare list again")
        b.crashes.none()
    }

    /** Attack: a copy that copied some items and was then refused renews its notice, and the refusal is said nowhere. */
    @Test
    fun aRefusalAfterAPartialCopyIsSaidUnderTheNoticeOfItsVault() {
        val b = Bed()
        b.twoStored()
        val first = b.stored(0)
        val second = b.stored(1)
        b.calls.partialThen = VaultActionResult.OUT_OF_SPACE
        b.tap("${b.at(second)}.copy")
        assertEquals(1, b.calls.copies, "the bed: asked")
        val now = b.standing(second.oldVaultId)
        assertTrue(now !== second && now.copiedLine != null, "the bed: the copy renewed the notice")
        val said = b.line("${b.at(now)}.said")
        assertEquals(IphoneLineLook.ERROR, said.look)
        assertEquals(b.said(VaultActionResult.OUT_OF_SPACE), said.text.shown())
        assertTrue("${b.at(now)}.copied" in b.ids(), "the count stands too")
        assertEquals(1, b.ids().count { it.endsWith(".said") }, "under that notice only")
        assertTrue("${b.at(b.standing(first.oldVaultId))}.said" !in b.ids())
        b.seen()
        assertTrue("${b.at(now)}.said" in b.ids(), "stands while that notice stands")
        b.tap("${b.at(now)}.close")
        assertTrue(b.ids().none { it.endsWith(".said") }, "gone at Close")
        b.crashes.none()
    }

    /** Attack: a refusal kept past a new Copy, a lock or its notice's going, or said under another vault's notice. */
    @Test
    fun aRefusalGoesAtANewCopyALockAndWithItsNotice() {
        val b = Bed()
        b.twoStored()
        val firstVault = b.stored(0).oldVaultId
        val secondVault = b.stored(1).oldVaultId
        fun saidAt(vault: String) = "${b.at(b.standing(vault))}.said"
        b.calls.answer = VaultActionResult.FAILED
        b.tap("${b.at(b.standing(firstVault))}.copy")
        assertTrue(saidAt(firstVault) in b.ids(), "the bed: said")
        assertEquals(1, b.ids().count { it.endsWith(".said") }, "never under the other vault's notice")

        val g = CompletableDeferred<Unit>()
        b.calls.gate = g
        b.tap("${b.at(b.standing(firstVault))}.copy")
        assertEquals(2, b.calls.copies, "the bed: asked again")
        assertTrue(b.ids().none { it.endsWith(".said") }, "gone at a new Copy")
        b.calls.gate = null
        g.complete(Unit)
        b.seen()
        assertTrue(saidAt(firstVault) in b.ids(), "the bed: said again")

        b.actions.lock()
        b.seen()
        b.unlock()
        assertTrue(b.ids().none { it.endsWith(".said") }, "gone at a lock")

        b.calls.answer = null
        b.calls.partialThen = VaultActionResult.FAILED
        b.tap("${b.at(b.standing(secondVault))}.copy")
        assertEquals(3, b.calls.copies, "the bed: asked a third time")
        assertTrue(saidAt(secondVault) in b.ids(), "the bed: said under the renewed notice")
        assertEquals(1, b.ids().count { it.endsWith(".said") }, "under that vault's notice only")
        b.fake.vaults.dismissMoveStored(b.standing(secondVault))
        b.seen()
        assertTrue(b.account().movesStoredOutside.none { it.oldVaultId == secondVault }, "the bed: that notice went")
        assertTrue(b.ids().none { it.endsWith(".said") }, "gone with its notice")
        b.crashes.none()
    }

    /** Attack: a refusal said under another notice, kept once its notice went, or said by a late answer after a lock. */
    @Test
    fun aRefusalIsSaidUnderItsNoticeOnly() {
        val b = Bed()
        b.twoStored()
        val first = b.stored(0)
        val second = b.stored(1)
        b.calls.answer = VaultActionResult.OUT_OF_SPACE
        b.tap("${b.at(second)}.copy")
        assertEquals(1, b.calls.copies)
        val said = b.line("${b.at(second)}.said")
        assertEquals(IphoneLineLook.ERROR, said.look)
        val r = VaultActionResult.OUT_OF_SPACE
        val want = assertNotNull(IphoneSentences.said(Said(b.m.placeOf(b.api.snapshot), r, assertNotNull(b.m.wordsFor(r))))).shown()
        assertEquals(want, said.text.shown())
        assertEquals(1, b.ids().count { it.endsWith(".said") }, "under its notice only")
        assertTrue(b.ids().none { it == "${b.at(first)}.said" })
        b.seen()
        assertTrue("${b.at(second)}.said" in b.ids(), "stands while its notice stands")

        b.tap("${b.at(second)}.close")
        assertTrue(b.ids().none { it.endsWith(".said") }, "gone with its notice")

        val g = CompletableDeferred<Unit>()
        b.calls.gate = g
        b.tap("${b.at(first)}.copy")
        assertEquals(2, b.calls.copies, "the bed: asked")
        b.actions.lock()
        b.seen()
        g.complete(Unit)
        b.unlock()
        assertTrue(b.account().movesStoredOutside.any { it.oldVaultId == first.oldVaultId }, "the bed: the notice still stands")
        assertTrue(b.ids().none { it.endsWith(".said") }, "a late answer says nothing")
        b.crashes.none()
    }

    /** Attack: a note's lines out of order, the member drawn after the wrong line, or drawn where the note names nobody. */
    @Test
    fun aNotesLinesStandInOrderWithTheMemberAfterItsLine() {
        val holds = setOf(CopyKey.MOVE_HALF_MADE_KEPT_MEMBER_HOLDS, CopyKey.MOVE_HALF_MADE_FROZEN_MEMBER_HOLDS)
        for (frozen in listOf(false, true)) {
            val b = Bed()
            if (frozen) b.fake.script.nextMoveHalfMadeFrozen = true else b.fake.script.nextMoveKeepsHalfMade = 3
            b.fake.script.nextMoveKeptBeside = FakeScript.KeptBeside(1, 2, 0)
            b.move("Family", "Family 2", false)
            val notes = b.account().moveNotes
            assertEquals(2, notes.size, "frozen=$frozen: the bed: two notes")
            assertTrue(notes.any { it.member != null } && notes.any { it.member == null }, "frozen=$frozen: the bed: one names a member")
            for (note in notes) {
                val at = b.at(note)
                val want = ArrayList<Pair<String, String>>()
                note.lines.forEachIndexed { i, line ->
                    want += "$at.line.$i" to IphoneText.of(line).shown()
                    val member = note.member
                    if (member != null && line.key in holds) want += "$at.member.$i" to IphoneSharingRows.personLine(member)
                }
                val rows = b.all().filter { it.id.startsWith("$at.") }
                assertEquals(want.map { it.first } + "$at.close", rows.map { it.id }, "frozen=$frozen")
                assertEquals(want.map { it.second }, rows.dropLast(1).map { (it as IphoneRow.Line).text.shown() }, "frozen=$frozen")
                assertTrue(rows.dropLast(1).all { (it as IphoneRow.Line).look == IphoneLineLook.PLAIN }, "frozen=$frozen: plain")
                if (note.member == null) assertTrue(rows.none { ".member." in it.id }, "frozen=$frozen: nobody named")
                else assertEquals(1, rows.count { ".member." in it.id }, "frozen=$frozen: the member once")
            }
            val keep = notes.first()
            val kept = b.press("${b.at(keep)}.close")
            b.tap("${b.at(keep)}.close")
            assertEquals(1, b.calls.noteDismissals, "frozen=$frozen: closed once")
            assertTrue(b.account().moveNotes.none { it === keep }, "frozen=$frozen: gone")
            kept.tap.press(emptyMap())
            b.seen()
            assertEquals(1, b.calls.noteDismissals, "frozen=$frozen: the kept Close closes nothing")
            assertEquals(1, b.account().moveNotes.size, "frozen=$frozen: the other note stands")
            b.crashes.none()
        }
    }

    /** Attack: the quiet line stands for these notices alone, is dropped beside a prompt, or the notices leave Android's order. */
    @Test
    fun theQuietLineStandsOnlyForTheKindsNotDrawn() {
        val b = Bed()
        b.fake.script.nextMoveKeptBeside = FakeScript.KeptBeside(1, 0, 0)
        assertEquals(VaultActionResult.DONE, await { b.fake.vaults.createVault("Solo") })
        b.seen()
        b.move("Solo", "Solo 2", false)
        b.move("Family", "Family 2", true)
        val a = b.account()
        assertTrue(a.movesStoredOutside.isNotEmpty() && a.moveNotes.isNotEmpty(), "the bed: both kinds")
        assertTrue(a.kitAfterMove == null && a.unfinishedMoves.isEmpty() && a.waitingNotices.isEmpty() && a.prompts.isEmpty(), "the bed: no other kind")
        val ids = b.ids()
        assertTrue(IphoneVaultRows.ABOVE_MORE !in ids, "no quiet line for these two kinds: $ids")
        val stored = ids.indexOfFirst { it.startsWith("vault.above.moveStored.") }
        val noted = ids.indexOfFirst { it.startsWith("vault.above.moveNote.") }
        assertTrue(stored in 0 until noted && noted < ids.indexOf(IphoneVaultRows.SEARCH), "stored, then notes, above the search: $ids")

        // A prompt the section draws: the recovery key changed with no statement the old key signed.
        val server = assertNotNull(b.fake.sessionServer)
        server.kind = io.silencelen.andvari.core.app.ServerKind.PRIVATE_SERVER
        server.recoveryKey = true
        assertNotNull(b.fake.session).account.whoCanRecover = WhoCanRecover.ME_OR_OPERATOR
        b.fake.script.recoveryKeyChangesUnsigned()
        b.seen()
        assertTrue(b.account().prompts.any { it is io.silencelen.andvari.core.app.AccountPrompt.RecoveryKeyChanged }, "the bed: a prompt")
        val withPrompt = b.ids()
        assertEquals(0, withPrompt.count { it == IphoneVaultRows.ABOVE_MORE }, "$withPrompt")
        val section = withPrompt.indexOfFirst { it.startsWith(IphoneVaultRows.RECOVERY_KEY_PROMPT) }
        assertTrue(withPrompt.indexOfLast { it.startsWith("vault.above.move") }.let { it >= 0 && it < section }, "the notices before the section: $withPrompt")
        assertNull(withPrompt.firstOrNull { it.startsWith("vault.above.moveStored.") && it.endsWith(".said") })
        b.crashes.none()
    }
}
