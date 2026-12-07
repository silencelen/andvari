package io.silencelen.andvari.core.iphone

import io.silencelen.andvari.core.app.ActionResult
import io.silencelen.andvari.core.app.AppApi
import io.silencelen.andvari.core.app.AppPhase
import io.silencelen.andvari.core.app.ItemHistoryView
import io.silencelen.andvari.core.app.ItemVersionView
import io.silencelen.andvari.core.app.content.ContentState
import io.silencelen.andvari.core.app.content.FakeVaultContent
import io.silencelen.andvari.core.app.content.VaultContent
import io.silencelen.andvari.core.app.content.VaultSyncState
import io.silencelen.andvari.core.app.content.emptyLine
import io.silencelen.andvari.core.app.fake.FakeAppApi
import io.silencelen.andvari.core.app.fake.FakeScene
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.CompletableDeferred

/**
 * An item's earlier versions on its own page on the iPhone: a quiet press opens them through the engine; open, each
 * version stands with when it was archived, its name and its detail, and a press hides them; a restore asks first and
 * restores only the version it asked for; leaving the page closes them in the engine.
 */
class IphoneItemVersionsTest {
    /** The fake, its content holding the history chosen here, its open, close and restore counted and answered as chosen. */
    private class Versions(val fake: FakeAppApi) : AppApi by fake {
        var history: ItemHistoryView? = null
        /** The versions the open puts in the state for the item asked; none where null. */
        var onOpen: List<ItemVersionView>? = null
        var canRestore = true
        var openAnswer: ActionResult = ActionResult.Ok
        var restoreAnswer: ActionResult = ActionResult.Ok
        var engineBusy = false
        var serverStopped = false
        var syncStopped = false
        /** Every read of the state throws while set, as a fault of the engine would. */
        var stateThrows = false
        /** While set, the open waits for it before it answers: the engine answers late. */
        var gate: CompletableDeferred<Unit>? = null
        val opens = ArrayList<String>()
        var closes = 0
        val restores = ArrayList<Pair<String, Long>>()
        /** The item whose detail the content no longer gives, as after a delete elsewhere; null for none. */
        var gone: String? = null
        private var handed: Content? = null

        /** The next read of [content] hands a new content over the same vault, as a composition with no lock between does. */
        fun recompose() {
            handed = null
        }

        inner class Content(val inner: VaultContent) : VaultContent by inner {
            override fun itemDetail(itemId: String) = if (itemId == gone) null else inner.itemDetail(itemId)

            override val state: ContentState
                get() = if (stateThrows) throw IllegalStateException("v9-state") else inner.state.let { s ->
                    ContentState(
                        revision = s.revision, items = s.items, query = s.query, vaults = s.vaults, vaultNotices = s.vaultNotices,
                        sync = if (syncStopped) VaultSyncState.STOPPED else s.sync, queued = s.queued,
                        serverStopped = serverStopped || s.serverStopped, syncing = s.syncing, busy = engineBusy || s.busy,
                        error = s.error, notice = s.notice, trash = s.trash, history = history, attachmentDraft = s.attachmentDraft,
                        upload = s.upload, held = s.held, copying = s.copying, csvImport = s.csvImport, exporting = s.exporting,
                        health = s.health, pendingSaves = s.pendingSaves, appliedSaves = s.appliedSaves, deletedVaults = s.deletedVaults,
                        space = s.space, storage = s.storage, noticeKind = s.noticeKind, lockCut = s.lockCut, noticeToken = s.noticeToken,
                        removingLine = s.removingLine,
                    )
                }

            override suspend fun openItemHistory(itemId: String): ActionResult {
                opens += itemId
                gate?.await()
                val r = openAnswer
                if (r == ActionResult.Ok) history = onOpen?.let { ItemHistoryView(itemId, it, canRestore) }
                return r
            }

            override fun closeItemHistory() {
                closes++
                history = null
            }

            override suspend fun restoreItemVersion(itemId: String, rev: Long): ActionResult {
                restores += itemId to rev
                return restoreAnswer
            }
        }

        override val content: VaultContent?
            get() {
                val c = fake.content ?: return null
                val h = handed
                return if (h != null && h.inner === c) h else Content(c).also { handed = it }
            }
    }

    private class Bed(scene: FakeScene = FakeScene.VAULTS) {
        val crashes = Crashes()
        val api = Versions(fake(scene))
        val m: IphoneTrustModel = model(api, crashes, HandClock(1_000L).read)
        val screens = IphoneScreens(m, crashes.scope, {})
        val v = FakeVaultContent.PERSONAL_VAULT_ID
        var login = ""
        var other = ""

        init {
            seen()
        }

        /** The model's own calls, past the form and its guards, as a kept or forged call from the screen would make them. */
        val a get() = screens.actions

        fun opening(): Any = assertNotNull(m.itemOnShow.value, "the bed: a page on show").opening

        fun fake(): FakeVaultContent = assertNotNull(api.fake.fakeContent, "the bed: the vault is open")
        fun seen() = m.onSnapshot(api.snapshot)

        fun seed() {
            val f = fake()
            login = f.seedLogin(v, "Bank", "v9-user", "v9-held-word", "https://v9.example")
            other = f.seedLogin(v, "Mail", "v9-other", "v9-other-word", "https://mail.v9.example")
            seen()
        }

        fun rows(list: IphoneRowList = screens.rows): List<IphoneRow> = ArrayList<IphoneRow>().also { out -> IphoneForm.walk(list.rows) { out += it } }
        fun ids(list: IphoneRowList = screens.rows): List<String> = rows(list).map { it.id }.filter { !it.startsWith("frame.") }
        fun row(id: String): IphoneRow = rows().single { it.id == id }
        fun press(id: String): IphoneRow.Press = assertIs(row(id), id)
        fun tap(id: String) = press(id).tap.press(emptyMap())
        fun ask(): IphoneRow.Ask? = rows().singleOrNull { it.id == ASK } as IphoneRow.Ask?

        fun open(item: String) {
            screens.actions.openItem(item)
            assertEquals(item, m.itemOnShow.value?.itemId, "the bed: the page of $item")
        }

        /** The page of the login with its history open on [versions]. */
        fun opened(versions: List<ItemVersionView>) {
            seed()
            open(login)
            api.onOpen = versions
            tap("$OPEN.$login")
            assertEquals(login, api.history?.itemId, "the bed: the history is open")
        }
    }

    private fun ph(t: IphoneText): IphoneText.Ph = assertIs(t)

    private companion object {
        const val ROOT = "vault.item.history"
        const val OPEN = "vault.item.history.open"
        const val LABEL = "vault.item.history.label"
        const val EMPTY = "vault.item.history.empty"
        const val HIDE = "vault.item.history.hide"
        const val ASK = "vault.item.history.restore.ask"
        const val SAID = "vault.item.history.said"
        const val EDIT = IphoneItemEditRows.ROOT
        val NEWER = ItemVersionView(rev = 7, archivedAtMs = 1_700_000_000_000L, name = "Bank v7", detail = "v9-user-7", hasPassword = true)
        val OLDER = ItemVersionView(rev = 3, archivedAtMs = 1_600_000_000_000L, name = "Bank v3", detail = null, hasPassword = false)
    }

    /** Attack: the open press missing, misplaced after Edit, not quiet, without the item's id, or calling another item; another item's history drawn open. */
    @Test
    fun closedTheOpenPressStandsBeforeEditAndOpensThisItem() {
        val b = Bed()
        b.seed()
        b.open(b.login)
        val ids = b.ids()
        val open = "$OPEN.${b.login}"
        assertEquals(ids.indexOf(open) + 1, ids.indexOf("$EDIT.${b.login}"), "directly before Edit")
        val p = b.press(open)
        assertEquals(IphonePressStyle.QUIET, p.style)
        assertEquals(IphonePlaceholder.HISTORY, ph(p.label).placeholder)
        assertTrue(p.enabled)
        assertTrue(ids.none { it == LABEL || it == HIDE }, "closed: no history rows")
        b.tap(open)
        assertEquals(listOf(b.login), b.api.opens, "the engine's open, once, for this item")

        // A history of another item in the state: the closed form.
        val c = Bed()
        c.seed()
        c.open(c.login)
        c.api.history = ItemHistoryView(c.other, listOf(NEWER), true)
        val cIds = c.ids()
        assertTrue("$OPEN.${c.login}" in cIds, "another item's history: the open press")
        assertTrue(cIds.none { it == LABEL || it.startsWith("$ROOT.7.") || it == HIDE }, "another item's history: nothing of it drawn")
        b.crashes.none()
        c.crashes.none()
    }

    /** Attack: versions out of order, a time lost, a detail drawn for none, an id without its rev, the hide not last or not closing once, an empty history drawing a version. */
    @Test
    fun openTheVersionsStandInTheStatesOrderAndHideCloses() {
        val b = Bed()
        b.opened(listOf(NEWER, OLDER))
        val ids = b.ids()
        val at = ids.indexOf(LABEL)
        assertTrue(at > 0, "the label")
        assertTrue("$OPEN.${b.login}" !in ids, "open: no open press")
        val want = listOf(
            LABEL,
            "$ROOT.7.at", "$ROOT.7.name", "$ROOT.7.detail",
            "$ROOT.7.password", "$ROOT.7.password.show.${b.login}", "$ROOT.7.password.copy.${b.login}",
            "$ROOT.7.restore",
            "$ROOT.3.at", "$ROOT.3.name", "$ROOT.3.restore",
            HIDE, "$EDIT.${b.login}",
        )
        assertEquals(want, ids.subList(at, at + want.size))
        assertEquals("$ROOT.7.password.value", assertIs<IphoneRow.Field>(b.row("$ROOT.7.password")).valueId)
        val label = assertIs<IphoneRow.Line>(b.row(LABEL))
        assertEquals(IphonePlaceholder.HISTORY, ph(label.text).placeholder)
        assertEquals(IphoneLineLook.QUIET, label.look)
        for (v in listOf(NEWER, OLDER)) {
            val moment = assertIs<IphoneRow.Moment>(b.row("$ROOT.${v.rev}.at"))
            assertEquals(v.archivedAtMs, moment.atMs)
            assertEquals("", assertIs<IphoneText.Plain>(moment.label).text)
            assertEquals(v.name, assertIs<IphoneText.Plain>(assertIs<IphoneRow.Line>(b.row("$ROOT.${v.rev}.name")).text).text)
            val r = b.press("$ROOT.${v.rev}.restore")
            assertEquals(IphonePressStyle.QUIET, r.style)
            assertEquals(IphonePlaceholder.TRASH_RESTORE, ph(r.label).placeholder)
        }
        val detail = assertIs<IphoneRow.Line>(b.row("$ROOT.7.detail"))
        assertEquals(NEWER.detail, assertIs<IphoneText.Plain>(detail.text).text)
        assertEquals(IphoneLineLook.QUIET, detail.look)
        val hide = b.press(HIDE)
        assertEquals(IphonePressStyle.QUIET, hide.style)
        assertEquals(IphonePlaceholder.HISTORY_HIDE, ph(hide.label).placeholder)
        b.tap(HIDE)
        assertEquals(1, b.api.closes, "the engine's close, once")
        assertTrue("$OPEN.${b.login}" in b.ids(), "closed again")

        val e = Bed()
        e.opened(emptyList())
        val eIds = e.ids()
        val empty = assertIs<IphoneRow.Line>(e.row(EMPTY))
        assertEquals(IphoneText.of(assertNotNull(e.api.history?.emptyLine)).shown(), empty.text.shown())
        assertEquals(IphoneLineLook.QUIET, empty.look)
        assertEquals(listOf(LABEL, EMPTY, HIDE), eIds.filter { it.startsWith(ROOT) })
        b.crashes.none()
        e.crashes.none()
    }

    /** Attack: a Restore where none is possible, a Restore that restores at once, the day of another version, the yes restoring another rev or twice, the no restoring. */
    @Test
    fun theRestoreAsksFirstAndRestoresOnlyTheVersionAsked() {
        val none = Bed()
        none.api.canRestore = false
        none.opened(listOf(NEWER, OLDER))
        assertTrue(none.ids().none { it.endsWith(".restore") }, "no restore where none is possible")

        val b = Bed()
        b.opened(listOf(NEWER, OLDER))
        b.tap("$ROOT.3.restore")
        assertEquals(emptyList(), b.api.restores, "the press restores nothing")
        val ask = assertNotNull(b.ask(), "the question stands")
        assertEquals(IphonePlaceholder.HISTORY_RESTORE_CONFIRM, ph(ask.question).placeholder)
        val body = ph(assertIs<IphoneRow.Line>(ask.body.single()).text)
        assertEquals(IphonePlaceholder.HISTORY_RESTORE_CONFIRM_BODY, body.placeholder)
        assertEquals(listOf(daySlot(OLDER.archivedAtMs)), body.args, "the day of the version asked")
        assertEquals(IphonePlaceholder.TRASH_RESTORE, ph(ask.yes.label).placeholder)
        assertEquals(IphonePlaceholder.ITEM_KEEP, ph(ask.no.label).placeholder)
        assertTrue(ask.yes.id.endsWith(".3"), "the yes carries the rev")
        assertTrue(ask.yes.enabled)
        ask.yes.tap.press(emptyMap())
        assertEquals(listOf(b.login to 3L), b.api.restores, "restored once, this item, this rev")
        assertNull(b.ask(), "the question went")
        ask.yes.tap.press(emptyMap())
        assertEquals(1, b.api.restores.size, "a kept yes restores nothing more")

        // The no.
        b.tap("$ROOT.7.restore")
        val no = assertNotNull(b.ask()).no
        no.tap.press(emptyMap())
        assertNull(b.ask(), "the no lets it go")
        assertEquals(1, b.api.restores.size, "the no restores nothing")

        // A question asked for the first version never restores the second.
        b.tap("$ROOT.7.restore")
        val first = assertNotNull(b.ask()).yes
        b.tap("$ROOT.3.restore")
        first.tap.press(emptyMap())
        assertEquals(listOf(b.login to 3L), b.api.restores, "the first's yes, kept while the second is asked, restores nothing")
        assertNotNull(b.ask()).yes.tap.press(emptyMap())
        assertEquals(listOf(b.login to 3L, b.login to 3L), b.api.restores, "the second's own yes restores the second")
        b.crashes.none()
        none.crashes.none()
    }

    /** Attack: a yes enabled while the server or the sync is stopped or the engine busy. */
    @Test
    fun theYesIsNotEnabledWhileNoSaveIsPossible() {
        for (what in listOf("server", "sync", "busy")) {
            val b = Bed()
            b.opened(listOf(NEWER))
            b.tap("$ROOT.7.restore")
            when (what) {
                "server" -> b.api.serverStopped = true
                "sync" -> b.api.syncStopped = true
                else -> b.api.engineBusy = true
            }
            val yes = assertNotNull(b.ask(), what).yes
            assertFalse(yes.enabled, what)
            yes.tap.press(emptyMap())
            assertEquals(emptyList(), b.api.restores, "$what: nothing restored")
            b.crashes.none()
        }
    }

    /** Attack: a fault thrown, a message lost or not in the error look, the open's fault drawing the open form. */
    @Test
    fun faultsAreSaidOnThePage() {
        val b = Bed()
        b.seed()
        b.open(b.login)
        b.api.onOpen = listOf(NEWER)
        b.api.openAnswer = ActionResult.Failed("v9-open-refused")
        b.tap("$OPEN.${b.login}")
        val said = assertIs<IphoneRow.Line>(b.row(SAID))
        assertEquals("v9-open-refused", assertIs<IphoneText.Plain>(said.text).text)
        assertEquals(IphoneLineLook.ERROR, said.look)
        assertTrue("$OPEN.${b.login}" in b.ids() && LABEL !in b.ids(), "the closed form")

        val r = Bed()
        r.opened(listOf(NEWER))
        r.api.restoreAnswer = ActionResult.NotDone("v9-restore-refused")
        r.tap("$ROOT.7.restore")
        assertNotNull(r.ask()).yes.tap.press(emptyMap())
        val rSaid = assertIs<IphoneRow.Line>(r.row(SAID))
        assertEquals("v9-restore-refused", assertIs<IphoneText.Plain>(rSaid.text).text)
        assertEquals(IphoneLineLook.ERROR, rSaid.look)

        val ok = Bed()
        ok.opened(listOf(NEWER))
        ok.tap("$ROOT.7.restore")
        assertNotNull(ok.ask()).yes.tap.press(emptyMap())
        assertTrue(SAID !in ok.ids(), "an Ok says nothing")
        b.crashes.none()
        r.crashes.none()
        ok.crashes.none()
    }

    /** Attack: the question outliving the hide, another question, the way back or its version; a close missing at leaving, or made with no history held. */
    @Test
    fun theQuestionAndTheHistoryAreLetGo() {
        val hide = Bed()
        hide.opened(listOf(NEWER))
        hide.tap("$ROOT.7.restore")
        hide.tap(HIDE)
        assertNull(hide.ask(), "after the hide")
        assertNull(hide.m.itemOnShow.value?.versionAsk, "after the hide: no hold")

        val delete = Bed()
        delete.opened(listOf(NEWER))
        delete.tap("$ROOT.7.restore")
        delete.screens.actions.askDeleteItem(delete.login)
        assertNull(delete.ask(), "after another question of the page")
        assertNotNull(delete.rows().singleOrNull { it.id == IphoneItemRows.DELETE_ASK }, "the other question stands")

        val gone = Bed()
        gone.opened(listOf(NEWER, OLDER))
        gone.tap("$ROOT.7.restore")
        gone.api.history = ItemHistoryView(gone.login, listOf(OLDER), true)
        assertNull(gone.ask(), "its version gone from the state")
        assertNull(gone.m.itemOnShow.value?.versionAsk, "its version gone: no hold")

        val back = Bed()
        back.opened(listOf(NEWER))
        back.tap("$ROOT.7.restore")
        assertIs<IphoneRow.Back>(back.row(IphoneItemRows.BACK)).tap.press(emptyMap())
        assertNull(back.m.itemOnShow.value)
        assertEquals(1, back.api.closes, "the way back closes the history")
        back.open(back.login)
        assertNull(back.ask(), "after the way back")

        val lock = Bed()
        lock.opened(listOf(NEWER))
        lock.screens.actions.lock()
        assertEquals(1, lock.api.closes, "a lock closes the history")

        val another = Bed()
        another.opened(listOf(NEWER))
        another.open(another.other)
        assertEquals(1, another.api.closes, "another item's opening closes the history")

        val nothing = Bed()
        nothing.seed()
        nothing.open(nothing.login)
        nothing.open(nothing.other)
        nothing.screens.actions.closeItem()
        nothing.open(nothing.login)
        nothing.screens.actions.lock()
        assertEquals(0, nothing.api.closes, "no history held: no close")
        for (x in listOf(hide, delete, gone, back, lock, another, nothing)) x.crashes.none()
    }

    /** Attack: an id twice on the page in any form, a scene whose list no longer builds. */
    @Test
    fun noIdTwiceAndEverySceneBuilds() {
        val b = Bed()
        b.opened(listOf(NEWER, OLDER))
        for (step in listOf("open", "asked")) {
            if (step == "asked") b.tap("$ROOT.3.restore")
            val all = b.ids()
            assertEquals(all.toSet().size, all.size, "$step: no id twice")
        }
        b.crashes.none()

        for (scene in FakeScene.entries) {
            val c = Bed(scene)
            val content = c.api.fake.fakeContent
            if (content != null && c.api.snapshot.phase == AppPhase.UNLOCKED) {
                val id = content.seedLogin(FakeVaultContent.PERSONAL_VAULT_ID, "Bank", "v9-user", "v9-held-word", "https://v9.example")
                c.seen()
                c.screens.actions.openItem(id)
                c.api.history = ItemHistoryView(id, listOf(NEWER, OLDER), true)
            }
            val l = c.screens.rows
            assertTrue(l.rows.isNotEmpty(), "$scene: a list")
            val all = c.ids(l)
            assertTrue(all.none { it.startsWith("drawFailed") }, "$scene: built")
            assertEquals(all.toSet().size, all.size, "$scene: no id twice")
        }
    }

    // ---- the model's own refusals, called past the form ----

    /** Attack: the model restoring a version other than the one asked, after Keep, or twice for one question. */
    @Test
    fun theModelRestoresOnlyTheVersionAskedAndOnlyOnce() {
        val other = Bed()
        other.opened(listOf(NEWER, OLDER))
        other.a.askRestoreVersion(other.login, 7)
        assertEquals(7L, other.m.itemOnShow.value?.versionAsk?.rev, "the question stands for the version asked")
        other.a.restoreVersion(other.login, other.opening(), 3) {}
        assertEquals(emptyList(), other.api.restores, "a yes for another version than the one asked")

        val kept = Bed()
        kept.opened(listOf(NEWER, OLDER))
        kept.a.askRestoreVersion(kept.login, 7)
        kept.a.keepVersion(kept.login)
        kept.a.restoreVersion(kept.login, kept.opening(), 7) {}
        assertEquals(emptyList(), kept.api.restores, "a yes kept after Keep")

        val twice = Bed()
        twice.opened(listOf(NEWER, OLDER))
        twice.a.askRestoreVersion(twice.login, 7)
        val o = twice.opening()
        twice.a.restoreVersion(twice.login, o, 7) {}
        twice.a.restoreVersion(twice.login, o, 7) {}
        assertEquals(listOf(twice.login to 7L), twice.api.restores, "two yes, one restore")
        for (x in listOf(other, kept, twice)) x.crashes.none()
    }

    /** Attack: the model restoring while the engine is busy. */
    @Test
    fun theModelRestoresNothingWhileTheEngineIsBusy() {
        val b = Bed()
        b.opened(listOf(NEWER, OLDER))
        b.a.askRestoreVersion(b.login, 7)
        b.api.engineBusy = true
        b.a.restoreVersion(b.login, b.opening(), 7) {}
        assertEquals(emptyList(), b.api.restores)
        b.crashes.none()
    }

    /** Attack: a yes of a page let go restoring on the same item's page opened again. */
    @Test
    fun anOldYesAfterTheWayBackAndAReopenRestoresNothing() {
        val b = Bed()
        b.opened(listOf(NEWER, OLDER))
        b.a.askRestoreVersion(b.login, 7)
        val o = b.opening()
        b.a.closeItem()
        b.a.openItem(b.login)
        b.api.history = ItemHistoryView(b.login, listOf(NEWER, OLDER), true)
        b.a.restoreVersion(b.login, o, 7) {}
        assertEquals(emptyList(), b.api.restores)
        b.crashes.none()
    }

    /** Attack: another item's history in the state asking, restoring or drawing on this item's page. */
    @Test
    fun anotherItemsHistoryNeitherAsksNorRestores() {
        val b = Bed()
        b.seed()
        b.open(b.login)
        b.api.history = ItemHistoryView(b.other, listOf(NEWER), true)
        b.a.askRestoreVersion(b.login, 7)
        assertNull(b.m.itemOnShow.value?.versionAsk, "no question")
        b.a.restoreVersion(b.login, b.opening(), 7) {}
        b.a.restoreVersion(b.other, b.opening(), 7) {}
        assertEquals(emptyList(), b.api.restores)
        assertTrue(b.ids().none { it.startsWith("$ROOT.7") }, "nothing of it drawn")
        b.crashes.none()
    }

    /** Attack: a question for a version not listed, where no restore is allowed, or outliving the editor's opening. */
    @Test
    fun noQuestionForAnUnlistedVersionOrWithoutRestoreAndTheEditorClosesIt() {
        val unlisted = Bed()
        unlisted.opened(listOf(NEWER, OLDER))
        unlisted.a.askRestoreVersion(unlisted.login, 99)
        assertNull(unlisted.m.itemOnShow.value?.versionAsk, "a version not listed")

        val readOnly = Bed()
        readOnly.api.canRestore = false
        readOnly.opened(listOf(NEWER, OLDER))
        readOnly.a.askRestoreVersion(readOnly.login, 7)
        assertNull(readOnly.m.itemOnShow.value?.versionAsk, "no restore allowed")

        val editor = Bed()
        editor.opened(listOf(NEWER, OLDER))
        editor.a.askRestoreVersion(editor.login, 7)
        editor.a.openItemEditor(editor.login)
        assertNull(editor.m.itemOnShow.value?.versionAsk, "the editor closes the question")
        editor.a.restoreVersion(editor.login, editor.opening(), 7) {}
        assertEquals(emptyList(), editor.api.restores, "nothing restored under the editor")
        for (x in listOf(unlisted, readOnly, editor)) x.crashes.none()
    }

    /** Attack: the open's message following to another item's page. */
    @Test
    fun anOpensMessageDoesNotFollowToAnotherItem() {
        val b = Bed()
        b.seed()
        b.open(b.login)
        b.api.openAnswer = ActionResult.Failed("v9-open-refused")
        b.a.openItemHistory(b.login, b.opening()) {}
        assertTrue(SAID in b.ids(), "said on its page")
        b.a.openItem(b.other)
        assertTrue(SAID !in b.ids(), "not on another item's page")
        b.crashes.none()
    }

    /** Attack: a state read that throws escaping the way back, the restore's question or its yes, or keeping the page. */
    @Test
    fun aStateReadThatThrowsOnTheVersionsRoadsIsContained() {
        val back = Bed()
        back.opened(listOf(NEWER))
        back.api.stateThrows = true
        back.a.closeItem()
        back.api.stateThrows = false
        assertNull(back.m.itemOnShow.value, "the way back lets the page go")

        val ask = Bed()
        ask.opened(listOf(NEWER))
        ask.api.stateThrows = true
        ask.a.askRestoreVersion(ask.login, 7)
        ask.api.stateThrows = false
        assertNull(ask.m.itemOnShow.value?.versionAsk, "nothing asked")

        val yes = Bed()
        yes.opened(listOf(NEWER))
        yes.a.askRestoreVersion(yes.login, 7)
        yes.api.stateThrows = true
        yes.a.restoreVersion(yes.login, yes.opening(), 7) {}
        yes.api.stateThrows = false
        assertEquals(emptyList(), yes.api.restores, "nothing restored")
        for (x in listOf(back, ask, yes)) x.crashes.none()
    }

    /** Attack: the engine's late answer to an open, after the page was left, holding the versions it read or saying something. */
    @Test
    fun anOpenAnsweredAfterThePageWasLeftIsClosedAndNothingIsSaid() {
        for (how in listOf("back", "another")) {
            val b = Bed()
            b.seed()
            b.open(b.login)
            b.api.onOpen = listOf(NEWER)
            val gate = CompletableDeferred<Unit>()
            b.api.gate = gate
            b.tap("$OPEN.${b.login}")
            assertEquals(listOf(b.login), b.api.opens, "$how: the engine's open asked")
            if (how == "back") b.a.closeItem() else b.open(b.other)
            assertEquals(0, b.api.closes, "$how: nothing to close yet")
            b.api.gate = null
            gate.complete(Unit)
            assertEquals(1, b.api.closes, "$how: the late answer is closed, once")
            assertNull(b.api.history, "$how: the history let go")
            assertTrue(SAID !in b.ids(), "$how: nothing said")
            if (how == "another") assertEquals(b.other, b.m.itemOnShow.value?.itemId, "$how: the other page stays")
            b.open(b.login)
            assertTrue(b.ids().none { it == LABEL || it.startsWith("$ROOT.7") }, "$how: the page again: nothing of it drawn")
            b.crashes.none()
        }
    }

    /** Attack: the late answer of an open taken by a new page of the same item, opened after the way back. */
    @Test
    fun anOpenAnsweredAfterTheSameItemWasOpenedAgainBelongsToNoPage() {
        val b = Bed()
        b.seed()
        b.open(b.login)
        b.api.onOpen = listOf(NEWER)
        val gate = CompletableDeferred<Unit>()
        b.api.gate = gate
        b.tap("$OPEN.${b.login}")
        b.a.closeItem()
        b.open(b.login)
        b.api.gate = null
        gate.complete(Unit)
        assertEquals(1, b.api.closes, "the late answer is closed, once")
        assertNull(b.api.history, "the history let go")
        val ids = b.ids()
        assertTrue(ids.none { it == LABEL || it.startsWith("$ROOT.7") }, "nothing of the versions drawn on the new page")
        assertTrue(SAID !in ids, "nothing said")
        assertEquals(b.login, b.m.itemOnShow.value?.itemId, "the new page stays")
        b.crashes.none()
    }

    /** Attack: the late answer of an open after a lock holding a page or throwing. */
    @Test
    fun anOpenAnsweredAfterALockHoldsNothing() {
        val b = Bed()
        b.seed()
        b.open(b.login)
        b.api.onOpen = listOf(NEWER)
        val gate = CompletableDeferred<Unit>()
        b.api.gate = gate
        b.tap("$OPEN.${b.login}")
        b.a.lock()
        b.api.gate = null
        gate.complete(Unit)
        assertNull(b.m.itemOnShow.value, "no page after the lock")
        b.crashes.none()
    }

    /** Attack: the item on show gone from the content, the page dropped while the engine keeps its earlier versions. */
    @Test
    fun theItemGoneClosesTheEnginesEarlierVersions() {
        val b = Bed()
        b.opened(listOf(NEWER))
        b.api.gone = b.login
        b.ids()
        assertNull(b.m.itemOnShow.value, "the page goes")
        assertEquals(1, b.api.closes, "the engine's earlier versions closed")
        assertNull(b.api.history, "the state holds no history")
        b.crashes.none()
    }

    /** Attack: a new content handed with no lock between, the page dropped while the old content keeps its earlier versions. */
    @Test
    fun aNewContentClosesTheEarlierVersionsOfTheOldOne() {
        val b = Bed()
        b.opened(listOf(NEWER))
        b.api.recompose()
        b.seen()
        assertNull(b.m.itemOnShow.value, "the page goes")
        assertEquals(1, b.api.closes, "the old content's earlier versions closed")
        assertNull(b.api.history, "the state holds no history")
        b.crashes.none()
    }

    /** Attack: the model's close dropping the page while the engine keeps its earlier versions. */
    @Test
    fun theModelsCloseClosesTheEnginesEarlierVersions() {
        val b = Bed()
        b.opened(listOf(NEWER))
        b.m.close()
        assertNull(b.m.itemOnShow.value, "the page goes")
        assertEquals(1, b.api.closes, "the engine's earlier versions closed")
        assertNull(b.api.history, "the state holds no history")
        b.crashes.none()
    }
}
