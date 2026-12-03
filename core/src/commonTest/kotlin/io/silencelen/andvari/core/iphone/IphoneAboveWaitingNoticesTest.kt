package io.silencelen.andvari.core.iphone

import io.silencelen.andvari.core.app.AppApi
import io.silencelen.andvari.core.app.AppPhase
import io.silencelen.andvari.core.app.AppPlatform
import io.silencelen.andvari.core.app.ContactRow
import io.silencelen.andvari.core.app.CopyKey
import io.silencelen.andvari.core.app.KitReason
import io.silencelen.andvari.core.app.KitStep
import io.silencelen.andvari.core.app.MemberRow
import io.silencelen.andvari.core.app.MembersScreen
import io.silencelen.andvari.core.app.MoveStoredNotice
import io.silencelen.andvari.core.app.PersonName
import io.silencelen.andvari.core.app.RoleInVault
import io.silencelen.andvari.core.app.SharedVaultRow
import io.silencelen.andvari.core.app.SharedVaultsApi
import io.silencelen.andvari.core.app.VaultActionResult
import io.silencelen.andvari.core.app.WaitingChanges
import io.silencelen.andvari.core.app.WaitingKind
import io.silencelen.andvari.core.app.WaitingNotice
import io.silencelen.andvari.core.app.WaitingUndo
import io.silencelen.andvari.core.app.await
import io.silencelen.andvari.core.app.content.VaultContent
import io.silencelen.andvari.core.app.fake.FakeAppApi
import io.silencelen.andvari.core.app.fake.FakeHostLink
import io.silencelen.andvari.core.app.fake.FakeKitState
import io.silencelen.andvari.core.app.fake.FakeScene
import io.silencelen.andvari.core.app.fake.FakeScenes
import io.silencelen.andvari.core.app.fake.FakeScript
import io.silencelen.andvari.core.trust.MemberRole
import kotlinx.coroutines.CompletableDeferred
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The notices of changes that waited, drawn above the iPhone's vault list over the engine's fake. */
class IphoneAboveWaitingNoticesTest {
    /** The fake's shared vaults, counting the calls the notices' presses can make; a restore or a cancel may be given its answer or held. */
    private class Vaults(val inner: SharedVaultsApi) : SharedVaultsApi by inner, WaitingChanges by (inner as WaitingChanges) {
        val restored = ArrayList<String>()
        val cancelled = ArrayList<String>()
        var dismissals = 0
        var memberCalls = 0
        var answer: VaultActionResult? = null
        var gate: CompletableDeferred<Unit>? = null

        /** The fake restores as it does, then this refusal is answered: an undo refused after it changed the vault. */
        var partialThen: VaultActionResult? = null

        override suspend fun restoreVault(vault: SharedVaultRow): VaultActionResult {
            restored += vault.vaultId
            gate?.await()
            answer?.let { return it }
            val r = inner.restoreVault(vault)
            return partialThen ?: r
        }

        override suspend fun cancelOffer(vault: SharedVaultRow): VaultActionResult {
            cancelled += vault.vaultId
            gate?.await()
            return answer ?: inner.cancelOffer(vault)
        }

        override suspend fun openMembers(vault: SharedVaultRow): VaultActionResult {
            memberCalls++
            return inner.openMembers(vault)
        }

        override suspend fun removeMember(member: MemberRow): VaultActionResult {
            memberCalls++
            return inner.removeMember(member)
        }

        override suspend fun addMember(screen: MembersScreen, contact: ContactRow, role: MemberRole): VaultActionResult {
            memberCalls++
            return inner.addMember(screen, contact, role)
        }

        override suspend fun changeRole(member: MemberRow, role: MemberRole): VaultActionResult {
            memberCalls++
            return inner.changeRole(member, role)
        }

        override fun dismissWaitingNotice(notice: WaitingNotice) {
            dismissals++
            (inner as WaitingChanges).dismissWaitingNotice(notice)
        }

        /** Copies of a stored move's late items asked. */
        var copies = 0

        override suspend fun bringLateIntoMove(notice: MoveStoredNotice): VaultActionResult {
            copies++
            return inner.bringLateIntoMove(notice)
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
        val m = model(api, crashes)
        val screens = IphoneScreens(m, crashes.scope, {})
        val actions = screens.actions
        val calls get() = api.counted

        fun seen() = m.onSnapshot(api.snapshot)
        fun account() = assertNotNull(api.snapshot.account, "the bed: signed in")
        fun all(): List<IphoneRow> = ArrayList<IphoneRow>().also { out -> IphoneForm.walk(screens.rows.rows) { out += it } }
        fun ids(): List<String> = all().map { it.id }.filter { !it.startsWith("frame.") }
        fun press(id: String): IphoneRow.Press = assertIs<IphoneRow.Press>(all().single { it.id == id }, id)
        fun line(id: String): IphoneRow.Line = assertIs<IphoneRow.Line>(all().single { it.id == id }, id)
        fun tap(id: String) {
            press(id).tap.press(emptyMap())
            seen()
        }

        fun row(name: String): SharedVaultRow = account().vaults.first { it.name == name }
        fun notice(vaultId: String): WaitingNotice = account().waitingNotices.single { it.vaultId == vaultId }
        fun at(n: WaitingNotice): String = "vault.above.waiting.${actions.waitingNoticeNumber(n)}"

        fun unlock() {
            m.run({ unlock(assertNotNull(snapshot.locked), FakeScenes.PASSWORD) })
            seen()
            assertEquals(AppPhase.UNLOCKED, api.snapshot.phase, "the bed: opened")
        }

        /** A notice of [name] with [undo], found after no change waited: it names no member. */
        fun found(name: String, undo: WaitingUndo?) {
            assertTrue(fake.script.waitingFound(name, CopyKey.WAITING_FOUND_MADE_AFTER_ALL, undo), "the bed: found")
            seen()
        }

        /** A notice of [name] with [undo], found after a change of [kind] naming the member [memberId] waited. */
        fun foundFor(name: String, kind: WaitingKind, memberId: String, role: RoleInVault?, undo: WaitingUndo) {
            assertTrue(fake.script.changeWaits(name, kind, memberId = memberId, role = role), "the bed: a change waits")
            found(name, undo)
        }

        /** A member of [name] the account knows as a contact, read from its members' page through the fake alone. */
        fun contactMember(name: String): MemberRow {
            assertEquals(VaultActionResult.DONE, await { fake.vaults.openMembers(row(name)) }, "the bed: members open")
            val member = assertNotNull(account().members).members.first { it.who is PersonName.Contact }
            fake.vaults.closeMembers()
            seen()
            return member
        }

        /** A deleted vault with a restore to offer, and a vault the account does not own with an offer's cancel. */
        fun twoUndos(): Pair<WaitingNotice, WaitingNotice> {
            assertEquals(VaultActionResult.DONE, await { fake.vaults.deleteVault(row("Family")) }, "the bed: deleted")
            seen()
            found("Family", WaitingUndo.RESTORE_VAULT)
            found("Work", WaitingUndo.CANCEL_OFFER)
            val restore = notice(row("Family").vaultId)
            val cancel = notice(row("Work").vaultId)
            assertEquals(WaitingUndo.RESTORE_VAULT, restore.undo, "the bed: a restore offered")
            assertEquals(WaitingUndo.CANCEL_OFFER, cancel.undo, "the bed: a cancel offered")
            return restore to cancel
        }

        /** The notice that stands now with the id [noticeId]. */
        fun standing(noticeId: String): WaitingNotice = account().waitingNotices.single { it.noticeId == noticeId }

        fun noticeRows(): List<String> = ids().filter { it.startsWith("vault.above.waiting") }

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
            assertEquals(emptyList(), calls.restored, "$what: no restore")
            assertEquals(emptyList(), calls.cancelled, "$what: no cancel")
            assertEquals(0, calls.dismissals, "$what: no close")
            assertEquals(0, calls.memberCalls, "$what: nothing on a member")
        }
    }

    /** Attack: a press kept from one notice reaches another notice once the first went. */
    @Test
    fun aPressKeptFromOneNoticeActsOnNoOther() {
        val b = Bed()
        val (first, second) = b.twoUndos()
        val firstAt = b.at(first)
        val secondAt = b.at(second)
        val ids = b.ids()
        assertEquals(ids.size, ids.toSet().size, "no id twice: $ids")
        assertTrue(firstAt != secondAt, "each notice its own ids")
        val keptClose = b.press("$firstAt.close")
        val keptUndo = b.press("$firstAt.undo")
        val number = b.actions.waitingNoticeNumber(first)
        b.tap("$firstAt.close")
        assertEquals(1, b.calls.dismissals, "the first closed once")
        assertTrue(b.account().waitingNotices.none { it === first }, "the first went")
        assertTrue(b.ids().none { it.startsWith("$firstAt.") }, "none of the first's rows")
        keptClose.tap.press(emptyMap())
        b.seen()
        keptUndo.tap.press(emptyMap())
        b.seen()
        b.actions.dismissWaitingNotice(number)
        b.actions.undoWaitingNotice(number) {}
        b.seen()
        assertEquals(1, b.calls.dismissals, "the kept Close closed nothing")
        assertEquals(emptyList(), b.calls.restored, "the kept undo restored nothing")
        assertEquals(emptyList(), b.calls.cancelled, "the kept undo cancelled nothing")
        assertTrue(b.account().waitingNotices.single() === second, "the second stands as it was")
        b.tap("$secondAt.close")
        assertEquals(2, b.calls.dismissals, "its own Close, once")
        b.crashes.none()
    }

    /** Attack: the undo acts on the vault at the notice's place in the list, or acts where the notice's vault is gone. */
    @Test
    fun theUndoActsOnTheVaultTheNoticeNames() {
        val b = Bed()
        val (restore, cancel) = b.twoUndos()
        val press = b.press("${b.at(restore)}.undo")
        val before = b.account().vaults.indexOfFirst { it.vaultId == restore.vaultId }
        assertEquals(VaultActionResult.DONE, await { b.fake.vaults.createVault("Aa") }, "the bed: a vault listed first")
        b.seen()
        assertTrue(b.account().vaults.indexOfFirst { it.vaultId == restore.vaultId } != before, "the bed: the list reordered")
        assertTrue(b.account().waitingNotices.any { it === restore }, "the bed: the notice as drawn")
        press.tap.press(emptyMap())
        b.seen()
        assertEquals(listOf(restore.vaultId), b.calls.restored, "the restore, on the notice's vault")
        assertTrue(b.account().waitingNotices.none { it === restore }, "the bed: the notice changed after the restore")
        press.tap.press(emptyMap())
        b.actions.undoWaitingNotice(b.actions.waitingNoticeNumber(restore)) {}
        b.seen()
        assertEquals(1, b.calls.restored.size, "the kept press of the changed notice restores nothing")

        assertEquals(VaultActionResult.DONE, await { b.fake.vaults.leaveVault(b.row("Work")) }, "the bed: left")
        b.seen()
        b.fake.vaults.removeFromThisDevice(b.account().vaults.first { it.vaultId == cancel.vaultId })
        b.seen()
        assertTrue(b.account().vaults.none { it.vaultId == cancel.vaultId }, "the bed: the vault is gone")
        val gone = b.notice(cancel.vaultId)
        assertEquals(WaitingUndo.CANCEL_OFFER, gone.undo, "the bed: the notice still offers it")
        val at = b.at(gone)
        var goneAnswered = 0
        var goneAnswer: VaultActionResult? = VaultActionResult.DONE
        b.actions.undoWaitingNotice(b.actions.waitingNoticeNumber(gone)) { goneAnswered++; goneAnswer = it }
        b.seen()
        assertEquals(emptyList(), b.calls.cancelled, "nothing called")
        assertEquals(0, b.calls.memberCalls)
        assertEquals(1, goneAnswered)
        assertNull(goneAnswer, "nothing was asked")
        val said = b.line("$at.said")
        assertEquals(IphoneLineLook.ERROR, said.look)
        assertEquals(IphoneText.ph(IphonePlaceholder.WAITING_UNDO_VAULT_GONE).shown(), said.text.shown())
        b.tap("$at.undo")
        assertEquals(emptyList(), b.calls.cancelled, "nor by the press")
        b.crashes.none()
    }

    /** Attack: a second undo, of the same notice or of another, while one runs. */
    @Test
    fun oneUndoAtATimeForAllNotices() {
        val b = Bed()
        val (restore, cancel) = b.twoUndos()
        val g = CompletableDeferred<Unit>()
        b.calls.gate = g
        b.press("${b.at(restore)}.undo").tap.press(emptyMap())
        b.press("${b.at(restore)}.undo").tap.press(emptyMap())
        b.actions.undoWaitingNotice(b.actions.waitingNoticeNumber(restore)) {}
        b.press("${b.at(cancel)}.undo").tap.press(emptyMap())
        b.actions.undoWaitingNotice(b.actions.waitingNoticeNumber(cancel)) {}
        assertEquals(1, b.calls.restored.size + b.calls.cancelled.size, "one call while one runs")
        b.calls.gate = null
        g.complete(Unit)
        b.seen()
        b.tap("${b.at(b.notice(cancel.vaultId))}.undo")
        assertEquals(listOf(cancel.vaultId), b.calls.cancelled, "the next undo once the first ended")
        b.crashes.none()
    }

    /** Attack: an undo that needs the members' page acts from a notice, or a notice draws an undo where it offers none. */
    @Test
    fun onlyARestoreAndACancelAct() {
        val b = Bed()
        val member = b.contactMember("Family")
        val other = if (member.role == RoleInVault.READER) RoleInVault.WRITER else RoleInVault.READER
        b.foundFor("Family", WaitingKind.ADD, member.userId, null, WaitingUndo.REMOVE_MEMBER)
        b.foundFor("Family", WaitingKind.REMOVE, member.userId, null, WaitingUndo.ADD_MEMBER)
        b.foundFor("Family", WaitingKind.ROLE, member.userId, other, WaitingUndo.CHANGE_ROLE_BACK)
        b.found("Work", null)
        b.found("Work", WaitingUndo.REMOVE_MEMBER)
        val notices = b.account().waitingNotices
        assertEquals(5, notices.size, "the bed: five notices")
        val needPage = notices.filter { it.memberId != null }
        assertEquals(setOf(WaitingUndo.REMOVE_MEMBER, WaitingUndo.ADD_MEMBER, WaitingUndo.CHANGE_ROLE_BACK), needPage.map { it.undo }.toSet(), "the bed: three that need the page")
        assertNotNull(needPage.single { it.undo == WaitingUndo.CHANGE_ROLE_BACK }.roleBack, "the bed: a role to go back to")
        val quiet = IphoneSentences.placeholder(IphonePlaceholder.SCREEN_NOT_DRAWN).shown()
        for (n in needPage) {
            val at = b.at(n)
            val l = b.line("$at.undo.notDrawn")
            assertEquals(IphoneLineLook.QUIET, l.look, "${n.undo}")
            assertEquals(quiet, l.text.shown(), "${n.undo}")
            assertTrue(b.ids().none { it == "$at.undo" }, "${n.undo}: no undo press")
            b.press("$at.close")
            var answered = 0
            var answer: VaultActionResult? = VaultActionResult.DONE
            b.actions.undoWaitingNotice(b.actions.waitingNoticeNumber(n)) { answered++; answer = it }
            b.seen()
            assertEquals(1, answered, "${n.undo}")
            assertNull(answer, "${n.undo}: nothing asked")
        }
        for (n in notices.filter { it.memberId == null }) {
            val at = b.at(n)
            assertTrue(b.ids().none { it == "$at.undo" || it == "$at.undo.notDrawn" }, "${n.undo}: neither")
            b.press("$at.close")
            b.actions.undoWaitingNotice(b.actions.waitingNoticeNumber(n)) {}
            b.seen()
        }
        val ids = b.ids()
        assertEquals(ids.size, ids.toSet().size, "no id twice: $ids")
        b.nothingCalled("the undos that need the members' page")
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
            val (restore, cancel) = b.twoUndos()
            val numbers = listOf(restore, cancel).map { b.actions.waitingNoticeNumber(it) }
            val kept = listOf(restore, cancel).flatMap { listOf("${b.at(it)}.undo", "${b.at(it)}.close") }.map { b.press(it) }

            b.actions.undoWaitingNotice(999_999L) {}
            b.actions.dismissWaitingNotice(999_999L)
            b.nothingCalled("$what: a number never handed out")

            cover(b)
            assertEquals(emptyList(), b.noticeRows(), "$what: no row of the notices drawn")
            for (k in kept) k.tap.press(emptyMap())
            for (n in numbers) {
                b.actions.undoWaitingNotice(n) {}
                b.actions.dismissWaitingNotice(n)
            }
            b.seen()
            b.nothingCalled(what)
            b.crashes.none()
        }
    }

    /** Attack: the undo and Close drawn above the Sharing and the Settings page stand enabled and act on nothing. */
    @Test
    fun aDrawnPressActsOnTheSharingAndTheSettingsPage() {
        val pages = listOf<Pair<String, (Bed) -> Unit>>("sharing" to { it.actions.openSharing() }, "settings" to { it.actions.openSettings() })
        assertTrue(pages.size < 5, "the bed: a bounded walk")
        for ((page, open) in pages) {
            val b = Bed()
            val (restore, cancel) = b.twoUndos()
            open(b)
            b.seen()
            assertTrue(IphoneVaultRows.SEARCH !in b.ids(), "$page: the bed: the bare list is not on show")
            val undo = b.press("${b.at(restore)}.undo")
            assertTrue(undo.enabled, "$page: the undo enabled")
            b.tap(undo.id)
            assertEquals(listOf(restore.vaultId), b.calls.restored, "$page: restored once")
            b.tap("${b.at(cancel)}.close")
            assertEquals(1, b.calls.dismissals, "$page: closed once")
            assertTrue(b.account().waitingNotices.none { it.noticeId == cancel.noticeId }, "$page: the notice went")
            assertTrue(IphoneVaultRows.SEARCH !in b.ids(), "$page: still on that page")
            b.crashes.none()
        }
    }

    /** Attack: an undo refused after it changed the vault renews its notice, and the refusal is said nowhere. */
    @Test
    fun aRefusedUndoThatRenewedItsNoticeIsSaidUnderTheNoticeThatStands() {
        val b = Bed()
        val (restore, cancel) = b.twoUndos()
        b.calls.partialThen = VaultActionResult.OUT_OF_SPACE
        b.tap("${b.at(restore)}.undo")
        assertEquals(listOf(restore.vaultId), b.calls.restored, "the bed: asked")
        val now = b.standing(restore.noticeId)
        assertTrue(now !== restore, "the bed: the undo renewed the notice")
        val said = b.line("${b.at(now)}.said")
        assertEquals(IphoneLineLook.ERROR, said.look)
        val r = VaultActionResult.OUT_OF_SPACE
        val want = assertNotNull(IphoneSentences.said(Said(b.m.placeOf(b.api.snapshot), r, assertNotNull(b.m.wordsFor(r))))).shown()
        assertEquals(want, said.text.shown())
        assertEquals(1, b.ids().count { it.endsWith(".said") }, "under that notice only")
        assertTrue("${b.at(b.standing(cancel.noticeId))}.said" !in b.ids())
        b.seen()
        assertTrue("${b.at(now)}.said" in b.ids(), "stands while that notice stands")
        b.tap("${b.at(now)}.close")
        assertTrue(b.ids().none { it.endsWith(".said") }, "gone at Close")
        b.crashes.none()
    }

    /** Attack: a refusal said under another notice, kept once its notice went, or said by a late answer after a lock. */
    @Test
    fun aRefusalIsSaidUnderItsNoticeOnly() {
        val b = Bed()
        val (restore, cancel) = b.twoUndos()
        b.calls.answer = VaultActionResult.OUT_OF_SPACE
        b.tap("${b.at(cancel)}.undo")
        assertEquals(listOf(cancel.vaultId), b.calls.cancelled)
        val said = b.line("${b.at(cancel)}.said")
        assertEquals(IphoneLineLook.ERROR, said.look)
        val r = VaultActionResult.OUT_OF_SPACE
        val want = assertNotNull(IphoneSentences.said(Said(b.m.placeOf(b.api.snapshot), r, assertNotNull(b.m.wordsFor(r))))).shown()
        assertEquals(want, said.text.shown())
        assertEquals(1, b.ids().count { it.endsWith(".said") }, "under its notice only")
        assertTrue(b.ids().none { it == "${b.at(restore)}.said" })
        b.seen()
        assertTrue("${b.at(cancel)}.said" in b.ids(), "stands while its notice stands")

        b.tap("${b.at(cancel)}.close")
        assertTrue(b.ids().none { it.endsWith(".said") }, "gone with its notice")

        val g = CompletableDeferred<Unit>()
        b.calls.gate = g
        b.tap("${b.at(restore)}.undo")
        assertEquals(1, b.calls.restored.size, "the bed: asked")
        b.actions.lock()
        b.seen()
        g.complete(Unit)
        b.unlock()
        assertTrue(b.account().waitingNotices.any { it.vaultId == restore.vaultId }, "the bed: the notice still stands")
        assertTrue(b.ids().none { it.endsWith(".said") }, "a late answer says nothing")
        b.crashes.none()
    }

    /** Attack: the quiet line stands for notices that are drawn, is dropped beside a prompt, or the notices leave Android's order. */
    @Test
    fun theQuietLineStandsOnlyForTheKindsNotDrawn() {
        val b = Bed()
        b.fake.script.nextMoveKeptBeside = FakeScript.KeptBeside(1, 0, 0)
        assertEquals(VaultActionResult.DONE, await { b.fake.vaults.createVault("Solo") })
        b.seen()
        moveEverything(b, "Solo", "Solo 2", false)
        moveEverything(b, "Family", "Family 2", true)
        b.found("Work", null)
        val a = b.account()
        assertTrue(a.movesStoredOutside.isNotEmpty() && a.moveNotes.isNotEmpty() && a.waitingNotices.isNotEmpty(), "the bed: three kinds")
        assertTrue(a.kitAfterMove == null && a.unfinishedMoves.isEmpty() && a.prompts.isEmpty(), "the bed: no other kind")
        val ids = b.ids()
        assertTrue(IphoneVaultRows.ABOVE_MORE !in ids, "no quiet line for these kinds: $ids")
        val stored = ids.indexOfFirst { it.startsWith("vault.above.moveStored.") }
        val noted = ids.indexOfFirst { it.startsWith("vault.above.moveNote.") }
        val waiting = ids.indexOfFirst { it.startsWith("vault.above.waiting.") }
        assertTrue(stored in 0 until noted && noted < waiting && waiting < ids.indexOf(IphoneVaultRows.SEARCH), "stored, notes, then waiting, above the search: $ids")

        assertNotNull(b.fake.script.someoneAsksOperator(AppPlatform.ANDROID), "the bed: a prompt")
        b.seen()
        val withPrompt = b.ids()
        assertEquals(1, withPrompt.count { it == IphoneVaultRows.ABOVE_MORE }, "$withPrompt")
        assertTrue(withPrompt.indexOfLast { it.startsWith("vault.above.waiting.") }.let { it >= 0 && it < withPrompt.indexOf(IphoneVaultRows.ABOVE_MORE) }, "the notices before the quiet line")
        b.crashes.none()
    }

    /** Attack: while one undo runs, another notice's Undo or a stored move's Copy is drawn on, and its tap does nothing and says nothing. */
    @Test
    fun whileOneUndoRunsTheOtherUndoAndTheCopyAreDrawnOff() {
        val b = Bed()
        assertEquals(VaultActionResult.DONE, await { b.fake.vaults.createVault("Solo") }, "the bed: a vault to move")
        b.seen()
        moveEverything(b, "Solo", "Solo 2", storedLater = true)
        val (restore, cancel) = b.twoUndos()
        val copyAt = { "vault.above.moveStored.${b.actions.moveStoredNumber(b.account().movesStoredOutside.single())}.copy" }
        val otherUndoAt = { "${b.at(b.notice(cancel.vaultId))}.undo" }
        assertTrue(b.press(copyAt()).enabled && b.press(otherUndoAt()).enabled, "the bed: both on before")
        val g = CompletableDeferred<Unit>()
        b.calls.gate = g
        b.press("${b.at(restore)}.undo").tap.press(emptyMap())
        b.seen()
        assertEquals(listOf(restore.vaultId), b.calls.restored, "the bed: one undo runs")
        for (id in listOf(otherUndoAt(), copyAt())) {
            assertFalse(b.press(id).enabled, "$id: drawn off while one runs")
            b.press(id).tap.press(emptyMap())
        }
        b.seen()
        assertEquals(emptyList(), b.calls.cancelled, "no other undo")
        assertEquals(0, b.calls.copies, "no copy")
        b.calls.gate = null
        g.complete(Unit)
        b.seen()
        assertTrue(b.press(copyAt()).enabled, "the copy on again once the run ended")
        assertTrue(b.press(otherUndoAt()).enabled, "the other undo on again once the run ended")
        b.crashes.none()
    }

    /** Attack: on the bare list drawn while no content is handed, a notice's Undo or Close is drawn on and acts on nothing. */
    @Test
    fun withNoContentHandedTheNoticesPressesAreDrawnOff() {
        val b = Bed()
        val (restore, cancel) = b.twoUndos()
        b.api.noContent = true
        b.seen()
        assertNull(b.m.content.value, "the bed: no content handed")
        val ids = listOf(restore, cancel).flatMap { n -> listOf("${b.at(b.notice(n.vaultId))}.undo", "${b.at(b.notice(n.vaultId))}.close") }
        for (id in ids) {
            assertFalse(b.press(id).enabled, "$id: drawn off")
            b.press(id).tap.press(emptyMap())
        }
        b.seen()
        b.nothingCalled("no content handed")
        b.api.noContent = false
        b.seen()
        for (id in listOf(restore, cancel).map { n -> "${b.at(b.notice(n.vaultId))}.undo" }) assertTrue(b.press(id).enabled, "$id: on again")
        b.crashes.none()
    }

    /** A "Move everything" of the vault [name] into [into], as the bed of the move notices runs one. */
    private fun moveEverything(b: Bed, name: String, into: String, storedLater: Boolean) {
        val v = b.fake.vaults
        b.fake.script.moveDeleteUnanswered = storedLater
        assertEquals(VaultActionResult.DONE, await { v.openMoveEverything(b.row(name)) }, "the bed: the move opens")
        val cannot = assertNotNull(b.account().moving).members.firstOrNull { !it.canBeAdded }?.userId
        if (cannot != null) {
            v.closeMoveEverything()
            assertEquals(VaultActionResult.DONE, await { v.openMembers(b.row(name)) })
            assertEquals(VaultActionResult.DONE, await { v.openMoveEverythingRemoving(assertNotNull(b.account().members).members.first { it.userId == cannot }) })
            v.closeMembers()
        }
        val want = if (storedLater) VaultActionResult.SENT_PENDING else VaultActionResult.DONE
        assertEquals(want, await { v.moveEverything(assertNotNull(b.account().moving), into) }, "the bed: the move ran")
        v.closeMoveEverything()
        if (storedLater) assertTrue(b.fake.script.serverStoresMoveDeleteLater(added = 2, changed = 1), "the bed: stored outside")
        b.fake.script.moveDeleteUnanswered = false
        b.seen()
    }
}
