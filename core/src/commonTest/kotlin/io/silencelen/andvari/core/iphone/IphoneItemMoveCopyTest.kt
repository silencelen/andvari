package io.silencelen.andvari.core.iphone

import io.silencelen.andvari.core.app.ActionResult
import io.silencelen.andvari.core.app.AppApi
import io.silencelen.andvari.core.app.ItemDetail
import io.silencelen.andvari.core.app.ItemHistoryView
import io.silencelen.andvari.core.app.VaultChoiceView
import io.silencelen.andvari.core.app.content.ContentState
import io.silencelen.andvari.core.app.content.FakeVaultContent
import io.silencelen.andvari.core.app.content.VaultContent
import io.silencelen.andvari.core.app.fake.FakeAppApi
import io.silencelen.andvari.core.app.fake.FakeScene
import io.silencelen.andvari.core.client.ItemDoc
import io.silencelen.andvari.core.client.LoginData
import kotlinx.coroutines.CompletableDeferred
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

/**
 * Moving or copying an item to another vault from its own page on the iPhone: offered where Android offers it, the
 * engine's targets in its order, Move only where the engine allows it, each try asked once of the engine for the item
 * and the opening of the choices on show, every way out of the person's own cancelling an unfinished try once, and a
 * lock, the model's close or a new content closing the choices without a cancel, so that a try again after the unlock
 * repeats the same plan.
 */
class IphoneItemMoveCopyTest {
    /** The fake, its content answering the targets, the moves and the cancels chosen here, and counting them. */
    private class Moves(val fake: FakeAppApi) : AppApi by fake {
        var targets: List<VaultChoiceView> = emptyList()
        var targetsThrow = false
        var movable = true
        var engineBusy = false
        var holding = false
        var throwing = false
        var answer: ActionResult = ActionResult.Ok
        val asked = ArrayList<Triple<String, String, Boolean>>()
        val cancels = ArrayList<String>()
        val viewOnly = HashSet<String>()
        var history: ItemHistoryView? = null
        var historyCloses = 0
        private var gate: CompletableDeferred<Unit>? = null
        private var handed: Content? = null

        /** The move or copy held now answers. */
        fun release() {
            val g = assertNotNull(gate, "the bed: a try is held")
            gate = null
            g.complete(Unit)
        }

        inner class Content(val inner: VaultContent) : VaultContent by inner {
            override val state: ContentState
                get() = inner.state.let { s ->
                    ContentState(
                        revision = s.revision, items = s.items, query = s.query, vaults = s.vaults, vaultNotices = s.vaultNotices,
                        sync = s.sync, queued = s.queued,
                        serverStopped = s.serverStopped, syncing = s.syncing, busy = engineBusy || s.busy,
                        error = s.error, notice = s.notice, trash = s.trash, history = history, attachmentDraft = s.attachmentDraft,
                        upload = s.upload, held = s.held, copying = s.copying, csvImport = s.csvImport, exporting = s.exporting,
                        health = s.health, pendingSaves = s.pendingSaves, appliedSaves = s.appliedSaves, deletedVaults = s.deletedVaults,
                        space = s.space, storage = s.storage, noticeKind = s.noticeKind, lockCut = s.lockCut, noticeToken = s.noticeToken,
                        removingLine = s.removingLine,
                    )
                }

            override fun itemDetail(itemId: String): ItemDetail? {
                val d = inner.itemDetail(itemId) ?: return null
                return if (itemId in viewOnly) d.copy(editable = false) else d
            }

            override fun moveTargets(itemId: String): List<VaultChoiceView> {
                check(!targetsThrow) { "the bed: a read that fails" }
                return targets
            }

            override fun canMoveOut(itemId: String): Boolean = movable

            override fun cancelMove(itemId: String) {
                cancels += itemId
            }

            override suspend fun moveOrCopyItem(itemId: String, targetVaultId: String, move: Boolean): ActionResult {
                asked += Triple(itemId, targetVaultId, move)
                if (holding) CompletableDeferred<Unit>().also { gate = it }.await()
                check(!throwing) { "the bed: the engine throws" }
                return answer
            }

            override suspend fun openItemHistory(itemId: String): ActionResult {
                history = ItemHistoryView(itemId, emptyList(), false)
                return ActionResult.Ok
            }

            override fun closeItemHistory() {
                historyCloses++
                history = null
            }
        }

        override val content: VaultContent?
            get() {
                val c = fake.content ?: return null
                val h = handed
                return if (h != null && h.inner === c) h else Content(c).also { handed = it }
            }
    }

    private class Bed {
        val crashes = Crashes()
        val api = Moves(fake(FakeScene.VAULTS))
        val m: IphoneTrustModel = model(api, crashes, HandClock(1_000L).read)
        val screens = IphoneScreens(m, crashes.scope, {})
        val actions: IphoneActions get() = screens.actions
        var first = ""
        var second = ""

        init {
            val f = fake()
            val v = FakeVaultContent.PERSONAL_VAULT_ID
            first = f.seed(v, ItemDoc(type = "login", name = "Bank", login = LoginData("m7-user", "m7-held-word", listOf("https://m7.example"))))
            second = f.seed(v, ItemDoc(type = "login", name = "Mail", login = LoginData("m7-other", "m7-other-word", listOf("https://mail.m7.example"))))
            api.targets = listOf(PERSONAL, SHARED)
            seen()
        }

        fun fake(): FakeVaultContent = assertNotNull(api.fake.fakeContent, "the bed: the vault is open")
        fun seen() = m.onSnapshot(api.snapshot)
        fun rows(): List<IphoneRow> = ArrayList<IphoneRow>().also { out -> IphoneForm.walk(screens.rows.rows) { out += it } }
        fun ids(): List<String> = rows().map { it.id }.filter { !it.startsWith("frame.") }

        /** The ids of the item page's own rows, without the list's rows around them. */
        fun itemIds(): List<String> = ids().filter { it.startsWith("vault.item.") }
        fun row(id: String): IphoneRow = rows().single { it.id == id }
        fun press(id: String): IphoneRow.Press = assertIs(row(id), id)
        fun tap(id: String) = press(id).tap.press(emptyMap())

        fun open(item: String) {
            actions.openItem(item)
            assertEquals(item, m.itemOnShow.value?.itemId, "the bed: the page of $item")
        }

        /** The choices opened on the page of [item]: the token of this opening of them. */
        fun choose(item: String): Any {
            tap("$MOVE.$item")
            return assertNotNull(m.itemOnShow.value?.moveOpen, "the bed: the choices are open")
        }

        fun choicesOpen(): Boolean = m.itemOnShow.value?.moveOpen != null

        /** A move or copy asked straight of the layer, the way a press kept from earlier would ask it. */
        fun ask(item: String, choices: Any, target: String, move: Boolean): ActionResult? {
            val got = ArrayList<ActionResult?>()
            actions.moveOrCopyItem(item, choices, target, move) { got += it }
            return got.singleOrNull()
        }
    }

    private companion object {
        const val MOVE = "vault.item.move"
        const val BACK = "vault.item.move.back"
        const val NONE = "vault.item.move.none"
        const val SAID = "vault.item.move.said"
        const val SHARED_ID = "00000000-0000-4000-8000-0000000000a7"
        val PERSONAL = VaultChoiceView(FakeVaultContent.PERSONAL_VAULT_ID, "m7-own", personal = true)
        val SHARED = VaultChoiceView(SHARED_ID, "m7-team", personal = false)
        fun to(vault: String, part: String) = "$MOVE.to.$vault.$part"
    }

    private fun label(r: IphoneRow): IphonePlaceholder = when (r) {
        is IphoneRow.Press -> assertIs<IphoneText.Ph>(r.label).placeholder
        is IphoneRow.Line -> assertIs<IphoneText.Ph>(r.text).placeholder
        else -> error("no label: ${r.id}")
    }

    @Test
    fun theClosedPressStandsLastWhereAndroidOffersIt() {
        val b = Bed()
        b.open(b.first)
        val ids = b.itemIds()
        assertEquals("$MOVE.${b.first}", ids.last(), "the closed press is the page's last row")
        assertEquals(IphonePlaceholder.MOVE_OR_COPY, label(b.press("$MOVE.${b.first}")))
        assertEquals(IphonePressStyle.QUIET, b.press("$MOVE.${b.first}").style)
        assertTrue(ids.indexOf("$MOVE.${b.first}") > ids.indexOf("vault.item.delete.${b.first}"), "after Delete")
        assertTrue(ids.none { it == BACK }, "closed: no choices")
        assertTrue(b.api.asked.isEmpty() && b.api.cancels.isEmpty(), "nothing asked of the engine")

        // Under the Delete question: no closed press.
        b.tap("vault.item.delete.${b.first}")
        assertTrue(b.ids().none { it.startsWith(MOVE) }, "under the Delete question")

        // A view-only item: offered as Android offers it (copy out only, as the engine allows).
        val viewOnly = Bed()
        viewOnly.api.viewOnly += viewOnly.first
        viewOnly.api.movable = false
        viewOnly.open(viewOnly.first)
        assertTrue(viewOnly.ids().none { it.startsWith("vault.item.delete") }, "the bed: view only")
        viewOnly.choose(viewOnly.first)
        assertTrue(viewOnly.ids().contains(to(SHARED_ID, "copy")), "view only: copy")
        assertTrue(viewOnly.ids().none { it.endsWith(".move") }, "view only: no Move where the engine says no")

        // The server stopped: nothing is offered.
        val stopped = Bed()
        stopped.fake().stopServer()
        stopped.seen()
        stopped.open(stopped.first)
        assertTrue(assertNotNull(stopped.m.content.value).state.serverStopped, "the bed: the server stopped")
        assertTrue(stopped.ids().none { it.startsWith(MOVE) }, "stopped server: not offered")

        for (bed in listOf(b, viewOnly, stopped)) bed.crashes.none()
    }

    @Test
    fun theOpenChoicesListTheEngineTargetsInItsOrder() {
        val b = Bed()
        b.open(b.first)
        val before = b.ids().toSet()
        b.choose(b.first)
        val added = b.ids().filter { it !in before }
        assertTrue(added.isNotEmpty() && added.all { it.startsWith("vault.item.move") }, "every new id is the item's move: $added")
        val ids = b.ids().filter { it.startsWith(MOVE) }
        assertEquals(
            listOf(
                BACK,
                to(FakeVaultContent.PERSONAL_VAULT_ID, "name"), to(FakeVaultContent.PERSONAL_VAULT_ID, "copy"), to(FakeVaultContent.PERSONAL_VAULT_ID, "move"),
                to(SHARED_ID, "name"), to(SHARED_ID, "shared"), to(SHARED_ID, "copy"), to(SHARED_ID, "move"),
            ),
            ids,
        )
        assertEquals(IphonePlaceholder.ITEM_BACK, label(b.row(BACK)))
        assertEquals("m7-team", assertIs<IphoneText.Plain>(assertIs<IphoneRow.Line>(b.row(to(SHARED_ID, "name"))).text).text)
        assertEquals(IphonePlaceholder.ITEM_SHARED_VAULT_SEES, label(b.row(to(SHARED_ID, "shared"))))
        assertEquals(IphonePlaceholder.COPY_TO_VAULT, label(b.row(to(SHARED_ID, "copy"))))
        assertEquals(IphonePlaceholder.MOVE_TO_VAULT, label(b.row(to(SHARED_ID, "move"))))
        assertEquals(ids.size, ids.toSet().size, "no id stands twice")
        assertEquals(ids.last(), b.itemIds().last(), "the choices are the page's last rows")

        // Move only where the engine allows it.
        b.api.movable = false
        assertTrue(b.ids().none { it.endsWith(".move") }, "no Move where the engine says no")

        // No target: the line that says so.
        b.api.targets = emptyList()
        assertEquals(listOf(BACK, NONE), b.ids().filter { it.startsWith(MOVE) })
        assertEquals(IphonePlaceholder.MOVE_NO_TARGETS, label(b.row(NONE)))
        b.crashes.none()
    }

    @Test
    fun aCopyIsAskedOnceAndDoneClosesTheChoices() {
        val b = Bed()
        b.open(b.first)
        b.choose(b.first)
        b.api.holding = true
        b.tap(to(SHARED_ID, "copy"))
        assertEquals(listOf(Triple(b.first, SHARED_ID, false)), b.api.asked, "asked once, a copy")
        val choices = b.rows().filter { it.id.startsWith(MOVE) && (it is IphoneRow.Press) }
        assertTrue(choices.isNotEmpty(), "the bed: presses stand")
        assertTrue(choices.all { !(it as IphoneRow.Press).enabled }, "in flight: every press of the choices is disabled")
        b.tap(to(SHARED_ID, "copy"))
        assertEquals(1, b.api.asked.size, "in flight: not asked again")
        b.api.release()
        assertEquals(b.first, b.m.itemOnShow.value?.itemId, "the page stays")
        assertFalse(b.choicesOpen(), "the choices closed")
        assertEquals("$MOVE.${b.first}", b.itemIds().last(), "the closed press again")
        assertTrue(b.api.cancels.isEmpty(), "a copy done cancels nothing")
        b.crashes.none()
    }

    @Test
    fun aMoveDoneLeavesThePageAndAFailureIsShownInPlace() {
        val b = Bed()
        b.open(b.first)
        b.tap("vault.item.history.open.${b.first}")
        assertNotNull(b.api.history, "the bed: the earlier versions are open")
        b.choose(b.first)
        b.tap(to(SHARED_ID, "move"))
        assertEquals(listOf(Triple(b.first, SHARED_ID, true)), b.api.asked, "asked once, a move")
        assertNull(b.m.itemOnShow.value, "the page is left")
        assertNull(b.api.history, "the earlier versions are closed")
        assertEquals(1, b.api.historyCloses)
        b.crashes.none()

        val f = Bed()
        f.open(f.first)
        f.choose(f.first)
        f.api.answer = ActionResult.Failed("m7-refused")
        f.tap(to(SHARED_ID, "move"))
        val said = assertIs<IphoneRow.Line>(f.row(SAID))
        assertEquals(IphoneLineLook.ERROR, said.look)
        assertEquals("m7-refused", assertIs<IphoneText.Plain>(said.text).text)
        val ids = f.ids()
        assertTrue(ids.indexOf(SAID) < ids.indexOf(BACK), "above the choices")
        assertTrue(f.choicesOpen(), "the choices stay open")
        assertEquals(f.first, f.m.itemOnShow.value?.itemId, "the page stays")

        // A not-done with a message is said the same way.
        f.api.answer = ActionResult.NotDone("m7-not-now")
        f.tap(to(SHARED_ID, "copy"))
        assertEquals("m7-not-now", assertIs<IphoneText.Plain>(assertIs<IphoneRow.Line>(f.row(SAID)).text).text)
        assertTrue(f.choicesOpen(), "the choices stay open")
        f.crashes.none()
    }

    @Test
    fun aPressTheModelRefusesAsksNothing() {
        // A press kept from an earlier opening of the page.
        val b = Bed()
        b.open(b.first)
        val old = b.choose(b.first)
        val kept = b.press(to(SHARED_ID, "copy"))
        b.actions.closeItem()
        b.open(b.first)
        b.choose(b.first)
        kept.tap.press(emptyMap())
        assertNull(b.ask(b.first, old, SHARED_ID, false), "an earlier opening")
        assertTrue(b.api.asked.isEmpty(), "an earlier opening: nothing asked")

        // Another item's.
        val now = assertNotNull(b.m.itemOnShow.value?.moveOpen)
        assertNull(b.ask(b.second, now, SHARED_ID, false), "another item")
        b.open(b.second)
        b.choose(b.second)
        assertNull(b.ask(b.first, now, SHARED_ID, false), "a press of the item before")
        assertTrue(b.api.asked.isEmpty(), "another item: nothing asked")

        // A target the engine no longer offers.
        val t = Bed()
        t.open(t.first)
        val c = t.choose(t.first)
        t.api.targets = listOf(PERSONAL)
        assertNull(t.ask(t.first, c, SHARED_ID, false), "a target no longer offered")
        assertNull(t.ask(t.first, c, SHARED_ID, true), "a target no longer offered, a move")
        assertTrue(t.api.asked.isEmpty(), "a target no longer offered: nothing asked")

        // A move the engine now refuses.
        t.api.targets = listOf(PERSONAL, SHARED)
        t.api.movable = false
        assertNull(t.ask(t.first, c, SHARED_ID, true), "a move the engine refuses")
        assertTrue(t.api.asked.isEmpty(), "a move the engine refuses: nothing asked")

        // Busy.
        t.api.movable = true
        t.api.engineBusy = true
        assertNull(t.ask(t.first, c, SHARED_ID, false), "busy")
        assertTrue(t.api.asked.isEmpty(), "busy: nothing asked")
        t.api.engineBusy = false

        // Under the Delete question.
        t.actions.askDeleteItem(t.first)
        assertTrue(assertNotNull(t.m.itemOnShow.value).deleteAsked, "the bed: the question stands")
        assertNull(t.ask(t.first, c, SHARED_ID, false), "under the Delete question")
        assertTrue(t.api.asked.isEmpty(), "under the Delete question: nothing asked")
        t.actions.keepItem(t.first)

        // An editor standing.
        t.actions.openItemEditor(t.first)
        assertNotNull(t.m.itemOnShow.value?.editor, "the bed: the editor stands")
        assertNull(t.ask(t.first, c, SHARED_ID, false), "an editor stands")
        t.actions.openMoveChoices(t.first)
        assertFalse(t.choicesOpen(), "no choices open under an editor")
        assertTrue(t.api.asked.isEmpty(), "an editor stands: nothing asked")

        // The same press, with nothing in the way, is asked: the refusals above were the model's.
        val ok = Bed()
        ok.open(ok.first)
        val oc = ok.choose(ok.first)
        assertSame(ActionResult.Ok, ok.ask(ok.first, oc, SHARED_ID, false))
        assertEquals(1, ok.api.asked.size)

        for (bed in listOf(b, t, ok)) bed.crashes.none()
    }

    @Test
    fun backCancelsOnceAndEveryWayOffThePageCancelsOnlyWhileOpen() {
        val b = Bed()
        b.open(b.first)
        b.choose(b.first)
        b.tap(BACK)
        assertEquals(listOf(b.first), b.api.cancels, "back cancels once")
        assertFalse(b.choicesOpen(), "and closes")
        b.actions.closeItem()
        assertEquals(1, b.api.cancels.size, "the way back with the choices closed cancels nothing")

        val roads: List<Pair<String, (Bed) -> Unit>> = listOf(
            "the way back" to { x -> x.actions.closeItem() },
            "another item" to { x -> x.actions.openItem(x.second) },
            "the same item again" to { x -> x.actions.openItem(x.first) },
            "a delete done" to { x ->
                x.tap("vault.item.delete.${x.first}")
                x.tap("vault.item.delete.yes.${x.first}")
            },
            "Edit" to { x -> x.actions.openItemEditor(x.first) },
        )
        assertEquals(5, roads.size, "the bound of the loop")
        for ((name, road) in roads.take(5)) {
            val open = Bed()
            open.open(open.first)
            open.choose(open.first)
            road(open)
            assertEquals(listOf(open.first), open.api.cancels, "$name: cancelled once while open")
            assertFalse(open.choicesOpen(), "$name: the choices closed")
            open.crashes.none()

            val closed = Bed()
            closed.open(closed.first)
            road(closed)
            assertTrue(closed.api.cancels.isEmpty(), "$name: nothing cancelled while closed")
            closed.crashes.none()
        }

        // After a cancel the page opens with the choices closed.
        val again = Bed()
        again.open(again.first)
        again.choose(again.first)
        again.actions.closeItem()
        again.open(again.first)
        assertFalse(again.choicesOpen(), "opened again: closed")
        assertEquals("$MOVE.${again.first}", again.itemIds().last())
        again.crashes.none()
    }

    @Test
    fun aLockTheModelsCloseAndANewContentCloseTheChoicesAndCancelNothing() {
        val roads: List<Pair<String, (Bed) -> Unit>> = listOf(
            "the model's lock" to { x -> x.actions.lock(); x.seen() },
            "the engine's lock" to { x -> x.api.fake.lock(); x.seen() },
            "the model's close" to { x -> x.m.close() },
        )
        assertEquals(3, roads.size, "the bound of the loop")
        for ((name, road) in roads.take(3)) {
            val open = Bed()
            open.open(open.first)
            open.choose(open.first)
            road(open)
            assertTrue(open.api.cancels.isEmpty(), "$name: the engine is asked no cancel")
            assertFalse(open.choicesOpen(), "$name: the choices closed")
            assertTrue(open.ids().none { it.startsWith(MOVE) }, "$name: nothing of the choices is drawn")
            open.crashes.none()

            // After a failed try the plan the engine keeps is not cancelled either.
            val failed = Bed()
            failed.open(failed.first)
            failed.choose(failed.first)
            failed.api.answer = ActionResult.Failed("m7-refused")
            failed.tap(to(SHARED_ID, "copy"))
            assertTrue(failed.ids().contains(SAID), "$name: the bed: the failure is shown")
            road(failed)
            assertTrue(failed.api.cancels.isEmpty(), "$name: after a failure, no cancel")
            assertFalse(failed.choicesOpen(), "$name: after a failure, the choices closed")
            failed.crashes.none()
        }
    }

    @Test
    fun aWayOffThePageWhileATryRunsAsksNoCancel() {
        val roads: List<Pair<String, (Bed) -> Unit>> = listOf(
            "the way back" to { x -> x.actions.closeItem() },
            "another item" to { x -> x.actions.openItem(x.second) },
            "the same item again" to { x -> x.actions.openItem(x.first) },
            "Edit" to { x -> x.actions.openItemEditor(x.first) },
            "the model's lock" to { x -> x.actions.lock(); x.seen() },
            "the engine's lock" to { x -> x.api.fake.lock(); x.seen() },
            "the model's close" to { x -> x.m.close() },
        )
        assertEquals(7, roads.size, "the bound of the loop")
        for ((name, road) in roads.take(7)) {
            val b = Bed()
            b.open(b.first)
            b.choose(b.first)
            b.api.holding = true
            b.tap(to(SHARED_ID, "copy"))
            assertEquals(1, b.api.asked.size, "$name: the bed: the try runs")
            road(b)
            assertTrue(b.api.cancels.isEmpty(), "$name: no cancel while the try runs")
            b.api.release()
            assertTrue(b.api.cancels.isEmpty(), "$name: no cancel once it answered")
            assertEquals(1, b.api.asked.size, "$name: asked once")
            assertFalse(b.choicesOpen(), "$name: the choices are closed")
            assertTrue(b.ids().none { it == SAID }, "$name: the answer draws nothing")
            b.crashes.none()
        }
    }

    @Test
    fun aHeldMoveThatAnswersAfterThePageWasOpenedAgainLeavesTheNewChoicesAlone() {
        val b = Bed()
        b.open(b.first)
        b.choose(b.first)
        b.api.holding = true
        b.tap(to(SHARED_ID, "move"))
        assertEquals(1, b.api.asked.size, "the bed: the try runs")
        b.actions.closeItem()
        b.open(b.first)
        val now = b.choose(b.first)
        b.api.release()
        assertEquals(b.first, b.m.itemOnShow.value?.itemId, "the page opened again stays")
        assertSame(now, b.m.itemOnShow.value?.moveOpen, "its choices stay")
        assertFalse(b.m.itemOnShow.value?.moving ?: true, "no try of theirs runs")
        assertTrue(b.ids().none { it == SAID }, "nothing is said")
        b.crashes.none()
    }

    @Test
    fun aContainedFaultIsSaidOnceAndDrawsNoEmptyLine() {
        val b = Bed()
        b.open(b.first)
        b.choose(b.first)
        b.api.throwing = true
        b.tap(to(SHARED_ID, "copy"))
        assertEquals(1, b.api.asked.size)
        assertEquals(ModelLine.VAULT_WENT_WRONG, ownSaid(b.api, b.m), "the went-wrong line is said")
        assertTrue(b.ids().none { it == SAID }, "no empty line")
        assertTrue(b.choicesOpen(), "the choices stay open")
        assertEquals(b.first, b.m.itemOnShow.value?.itemId, "the page stays")
        b.crashes.none()

        // A throwing read of the targets: the no-targets line, no crash.
        val r = Bed()
        r.open(r.first)
        r.choose(r.first)
        r.api.targetsThrow = true
        assertTrue(r.ids().contains(NONE), "the no-targets line")
        r.crashes.none()
    }
}
