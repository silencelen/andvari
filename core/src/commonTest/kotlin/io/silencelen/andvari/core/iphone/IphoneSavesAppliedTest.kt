package io.silencelen.andvari.core.iphone

import io.silencelen.andvari.core.app.ActionResult
import io.silencelen.andvari.core.app.AppApi
import io.silencelen.andvari.core.app.AppPhase
import io.silencelen.andvari.core.app.AppliedSaveView
import io.silencelen.andvari.core.app.PendingSaveView
import io.silencelen.andvari.core.app.TrashItemView
import io.silencelen.andvari.core.app.content.ContentState
import io.silencelen.andvari.core.app.content.FakeVaultContent
import io.silencelen.andvari.core.app.content.VaultContent
import io.silencelen.andvari.core.app.fake.FakeAppApi
import io.silencelen.andvari.core.app.fake.FakeScene
import io.silencelen.andvari.core.app.fake.FakeScenes
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.launch
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class IphoneSavesAppliedTest {
    /** The fake, handing its open content with the saved and captured logins this bed chooses, and recording every call on them. */
    private class Saving(val fake: FakeAppApi) : AppApi by fake {
        var applied: List<AppliedSaveView> = emptyList()
        var pending: List<PendingSaveView> = emptyList()
        var trash: List<TrashItemView>? = null

        /** What every call answers; a done one takes its logins off the list. */
        var answer: ActionResult = ActionResult.Ok
        var gate: CompletableDeferred<ActionResult>? = null
        val undos = ArrayList<String>()
        var undoAlls = 0
        var dismisses = 0
        val confirms = ArrayList<String>()
        val discards = ArrayList<String>()
        private var handed: Content? = null

        inner class Content(val inner: VaultContent) : VaultContent by inner {
            override val state: ContentState get() = inner.state.with(applied, pending, trash)

            override fun observe(listener: (ContentState) -> Unit) = inner.observe { listener(it.with(applied, pending, trash)) }

            override suspend fun undoAppliedSave(id: String): ActionResult {
                undos += id
                return acted { applied = applied.filter { it.id != id } }
            }

            override suspend fun undoAllAppliedSaves(): ActionResult {
                undoAlls++
                return acted { applied = emptyList() }
            }

            override suspend fun dismissAppliedSaves(): ActionResult {
                dismisses++
                return acted { applied = emptyList() }
            }

            override suspend fun confirmPendingSave(id: String): ActionResult {
                confirms += id
                return acted { pending = pending.filter { it.id != id } }
            }

            override suspend fun discardPendingSave(id: String): ActionResult {
                discards += id
                return acted { pending = pending.filter { it.id != id } }
            }

            override suspend fun openTrash(): ActionResult {
                trash = emptyList()
                return ActionResult.Ok
            }

            override fun closeTrash() {
                trash = null
            }

            private suspend fun acted(done: () -> Unit): ActionResult {
                val g = gate
                val r = if (g != null) g.await() else answer
                if (r == ActionResult.Ok) done()
                return r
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
        val api = Saving(fake(FakeScene.VAULTS))
        val m = model(api, crashes)
        val screens = IphoneScreens(m, crashes.scope, {})
        val actions = screens.actions
        val saidLines = ArrayList<Any>()

        init {
            crashes.scope.launch { m.said.collect { if (it != null) saidLines += it } }
            crashes.scope.launch { m.wentWrong.collect { if (it != null) saidLines += it } }
            api.fake.fakeContent!!.seedNote(FakeVaultContent.PERSONAL_VAULT_ID, "Plans", "k9-body")
            api.applied = BOTH
            api.pending = CHECK
            seen()
        }

        fun seen() = m.onSnapshot(api.snapshot)
        fun all(): List<IphoneRow> = ArrayList<IphoneRow>().also { out -> IphoneForm.walk(screens.rows.rows) { out += it } }
        fun ids(): List<String> = all().map { it.id }.filter { !it.startsWith("frame.") }
        fun group(): List<IphoneRow> = all().filter { it.id.startsWith(APPLIED) }
        fun press(id: String): IphoneRow.Press = assertIs<IphoneRow.Press>(all().single { it.id == id }, id)
        fun line(id: String): IphoneRow.Line = assertIs<IphoneRow.Line>(all().single { it.id == id }, id)
        fun tap(id: String) {
            press(id).tap.press(emptyMap())
            seen()
        }

        fun opening(): Any = assertNotNull(m.pendingSavesOpening(), "the bed: the list's opening")

        /** The mark the drawn list carries in its logins' ids, read from the first login's row. */
        fun mark(): String = ids().first { it.startsWith("$APPLIED.") && it.endsWith(".0.name") }.removePrefix("$APPLIED.").substringBefore('.')
        fun row(i: Int, part: String) = "$APPLIED.${mark()}.$i.$part"
        fun undo(i: Int) = row(i, "undo")
        fun undoAll() = "$APPLIED.${mark()}.undoAll"
        fun done() = "$APPLIED.${mark()}.done"

        /** A row of the logins to check, under the mark that list carries now. */
        fun pending(i: Int, part: String): String {
            val mark = ids().first { it.startsWith("$PENDING.") && it.endsWith(".0.name") }.removePrefix("$PENDING.").substringBefore('.')
            return "$PENDING.$mark.$i.$part"
        }

        /** The rows of the two logins to check, in order. */
        fun pendingRows(): List<String> = listOf("$PENDING.title") +
            (0 until 2).flatMap { i -> listOf("name", "detail", "show", "save", "discard").map { pending(i, it) } }

        fun unlock() {
            m.run({ unlock(assertNotNull(snapshot.locked), FakeScenes.PASSWORD) })
            seen()
            assertEquals(AppPhase.UNLOCKED, api.snapshot.phase, "the bed: opened")
        }

        fun relock() {
            actions.lock()
            seen()
            unlock()
        }

        fun nothingCalled(what: String) {
            assertEquals(emptyList(), api.undos, "$what: no undo")
            assertEquals(0, api.undoAlls, "$what: no undo of all")
            assertEquals(0, api.dismisses, "$what: no dismissal")
            assertEquals(emptyList(), api.confirms, "$what: no save")
            assertEquals(emptyList(), api.discards, "$what: no discard")
        }
    }

    private companion object {
        const val APPLIED = "vault.saves.applied"
        const val PENDING = "vault.saves.pending"
        const val SAID = "vault.saves.pending.said"
        const val FIRST = "k9-applied-one"
        const val SECOND = "k9-applied-two"
        const val CHECK_ONE = "k9-check-one"
        const val CHECK_TWO = "k9-check-two"
        const val HOST = "k9-host-one.example"
        const val USER = "k9-user"
        val MARKED_HOST = "k9-" + Char(0x202E) + "evil.example"

        val A = AppliedSaveView(FIRST, HOST, USER, replaced = "k9-login", plainHttp = true, appliedAtMs = 1_000, vault = "k9-vault")
        val B = AppliedSaveView(SECOND, MARKED_HOST, "", replaced = null, plainHttp = false, appliedAtMs = 2_000, vault = null)
        val BOTH = listOf(A, B)
        val CHECK = listOf(
            PendingSaveView(CHECK_ONE, "k9-check-host.example", "k9-check-user", replaces = null, plainHttp = false, reason = null, detail = "k9-detail"),
            PendingSaveView(CHECK_TWO, "k9-check-host-two.example", "", replaces = null, plainHttp = false, reason = null, detail = "k9-detail-two"),
        )

        fun ContentState.with(a: List<AppliedSaveView>, p: List<PendingSaveView>, t: List<TrashItemView>?) = ContentState(
            revision = revision, items = items, query = query, vaults = vaults, vaultNotices = vaultNotices,
            sync = sync, queued = queued, serverStopped = serverStopped, syncing = syncing, busy = busy, error = error, notice = notice,
            trash = t, history = history, attachmentDraft = attachmentDraft, upload = upload, held = held, copying = copying,
            csvImport = csvImport, exporting = exporting, health = health, pendingSaves = p, appliedSaves = a,
            deletedVaults = deletedVaults, space = space, storage = storage, noticeKind = noticeKind, lockCut = lockCut,
            noticeToken = noticeToken, removingLine = removingLine,
        )

        val CHANGED = AppliedSaveView("k9-applied-three", "k9-host-three.example", "k9-user", replaced = null, plainHttp = false, appliedAtMs = 3_000, vault = null)
    }

    /** Attack: rows out of order or after the logins to check, a login's host, username or id in an id or a press, a direction mark drawn raw. */
    @Test
    fun theAppliedRowsStandInOrderBeforeTheLoginsToCheck() {
        val b = Bed()
        val ids = b.ids()
        assertEquals(
            listOf(
                "$APPLIED.title",
                b.row(0, "name"), b.row(0, "replaced"), b.row(0, "http"), b.undo(0),
                b.row(1, "name"), b.undo(1),
                b.undoAll(), b.done(),
            ),
            ids.filter { it.startsWith(APPLIED) },
        )
        assertEquals(b.pendingRows(), ids.filter { it.startsWith(PENDING) }, "the logins to check as before")
        assertTrue(ids.indexOf("$APPLIED.title") > ids.indexOf(IphoneVaultRows.ITEMS), "after the items: $ids")
        assertTrue(ids.indexOf(b.done()) < ids.indexOf("$PENDING.title"), "before the logins to check: $ids")
        assertIs<IphoneRow.Title>(b.all().single { it.id == "$APPLIED.title" })
        assertEquals("$HOST  ·  $USER", b.line(b.row(0, "name")).text.shown())
        assertEquals(IphoneLineLook.QUIET, b.line(b.row(0, "http")).look, "quiet, as on Android")
        assertEquals(IphoneLineLook.QUIET, b.line(b.row(0, "replaced")).look)
        val replaced = assertIs<IphoneText.Ph>(b.line(b.row(0, "replaced")).text)
        assertEquals(IphonePlaceholder.APPLIED_SAVE_REPLACED, replaced.placeholder)
        assertEquals(listOf("k9-login"), replaced.args)
        assertEquals(IphonePlaceholder.PENDING_SAVE_HTTP, assertIs<IphoneText.Ph>(b.line(b.row(0, "http")).text).placeholder)
        assertEquals(IphonePlaceholder.APPLIED_SAVE_UNDO, assertIs<IphoneText.Ph>(b.press(b.undo(1)).label).placeholder)
        assertEquals(IphonePlaceholder.APPLIED_SAVES_UNDO_ALL, assertIs<IphoneText.Ph>(b.press(b.undoAll()).label).placeholder)
        assertEquals(IphonePlaceholder.APPLIED_SAVES_DISMISS, assertIs<IphoneText.Ph>(b.press(b.done()).label).placeholder)

        val marked = b.line(b.row(1, "name")).text.shown()
        assertFalse(Char(0x202E) in marked, "the mark is gone")
        assertTrue("evil.example" in marked, "the host stands: $marked")

        val forbidden = listOf(FIRST, SECOND, HOST, USER, MARKED_HOST, "k9-")
        for (r in b.group()) {
            assertTrue(forbidden.none { it in r.id }, "id ${r.id}")
            if (r is IphoneRow.Press) {
                assertTrue(r.enabled, "on: ${r.id}")
                assertTrue(forbidden.none { f -> f in r.label.shown() || r.sends.any { f in it } || r.mayBeEmpty.any { f in it } }, "press ${r.id}")
            }
        }
        b.nothingCalled("the rows")
        b.crashes.none()
    }

    /** Attack: an undo asked for another login, asked twice while the first is awaited, or anything else asked with it. */
    @Test
    fun undoAsksOnceForThatLoginAndNothingWhileAwaited() {
        val b = Bed()
        val g = CompletableDeferred<ActionResult>()
        b.api.gate = g
        val o = b.opening()
        b.tap(b.undo(1))
        assertEquals(listOf(SECOND), b.api.undos)
        b.press(b.undo(1)).tap.press(emptyMap())
        b.press(b.undo(0)).tap.press(emptyMap())
        b.actions.undoAppliedSave(SECOND, o) {}
        b.actions.undoAppliedSave(FIRST, o) {}
        b.seen()
        assertEquals(listOf(SECOND), b.api.undos, "nothing while awaited")
        assertEquals(0, b.api.undoAlls)
        assertEquals(0, b.api.dismisses)
        assertEquals(emptyList(), b.api.confirms)
        assertEquals(emptyList(), b.api.discards)
        b.api.gate = null
        g.complete(ActionResult.Ok)
        b.seen()
        assertEquals(listOf("$APPLIED.title", b.row(0, "name"), b.row(0, "replaced"), b.row(0, "http"), b.undo(0), b.undoAll(), b.done()), b.ids().filter { it.startsWith(APPLIED) })
        assertEquals(emptyList(), b.saidLines)
        b.crashes.none()
    }

    /** Attack: Undo all or Done asking anything else, asked twice, or drawn and asked with an empty list. */
    @Test
    fun undoAllAndDoneAskOnceAndNothingElse() {
        val all = Bed()
        all.tap(all.undoAll())
        assertEquals(1, all.api.undoAlls)
        assertEquals(emptyList(), all.api.undos)
        assertEquals(0, all.api.dismisses)
        assertEquals(emptyList(), all.api.confirms)
        assertEquals(emptyList(), all.api.discards)
        assertTrue(all.ids().none { it.startsWith(APPLIED) }, "the list went: ${all.ids()}")
        all.crashes.none()

        val done = Bed()
        done.tap(done.done())
        assertEquals(1, done.api.dismisses)
        assertEquals(0, done.api.undoAlls)
        assertEquals(emptyList(), done.api.undos)
        assertEquals(emptyList(), done.api.confirms)
        assertEquals(emptyList(), done.api.discards)
        done.crashes.none()

        val empty = Bed()
        empty.api.applied = emptyList()
        empty.seen()
        assertTrue(empty.ids().none { it.endsWith(".undoAll") || it.endsWith(".done") }, "${empty.ids()}")
        val o = empty.opening()
        empty.actions.undoAllAppliedSaves(o) {}
        empty.actions.dismissAppliedSaves(o) {}
        empty.actions.undoAppliedSave(FIRST, o) {}
        empty.seen()
        empty.nothingCalled("an empty list")
        empty.crashes.none()
    }

    /** Attack: a kept press acting on a login gone, on another login at its old position, after a lock, on another page, or in a new opening. */
    @Test
    fun aKeptPressActsNowhereElse() {
        val roads: List<Pair<String, (Bed) -> Unit>> = listOf(
            "left the list" to { b -> b.api.applied = emptyList(); b.seen() },
            "a lock" to { b -> b.relock() },
            "an item" to { b -> b.actions.openItem(assertNotNull(b.m.contentState.value).items.first().itemId); b.seen() },
            "settings" to { b -> b.actions.openSettings(); b.seen() },
            "the trash" to { b -> b.actions.openTrash {}; b.seen() },
        )
        assertTrue(roads.size < 20, "the bed: a bounded walk")
        for ((name, road) in roads) {
            for (which in 0 until 3) {
                val b = Bed()
                val o = b.opening()
                val kept = b.press(listOf(b.undo(0), b.undoAll(), b.done())[which])
                road(b)
                if (name != "left the list" && name != "a lock") assertTrue(b.ids().none { it.startsWith(APPLIED) }, "$name: ${b.ids()}")
                kept.tap.press(emptyMap())
                when (which) {
                    0 -> b.actions.undoAppliedSave(FIRST, o) {}
                    1 -> b.actions.undoAllAppliedSaves(o) {}
                    else -> b.actions.dismissAppliedSaves(o) {}
                }
                b.seen()
                b.nothingCalled("$name, $which")
                b.crashes.none()
            }
        }

        val b = Bed()
        val keptFirst = b.press(b.undo(0))
        val keptSecond = b.press(b.undo(1))
        b.api.applied = listOf(B)
        b.seen()
        keptFirst.tap.press(emptyMap())
        b.actions.undoAppliedSave(FIRST, b.opening()) {}
        b.seen()
        b.nothingCalled("the first login gone")
        keptSecond.tap.press(emptyMap())
        b.seen()
        assertTrue(b.api.undos.all { it == SECOND }, "nothing but the second login: ${b.api.undos}")
        b.ids()
        keptFirst.tap.press(emptyMap())
        b.seen()
        assertTrue(b.api.undos.all { it == SECOND }, "the first press, after the list was read again: ${b.api.undos}")
        b.tap(b.undo(0))
        assertEquals(listOf(SECOND), b.api.undos.distinct(), "the press drawn now: the second login")
        assertTrue(b.api.undos.isNotEmpty())
        b.crashes.none()
    }

    /** Attack: an undo asked while a save of the list is awaited, or a save or a discard asked while an undo is. */
    @Test
    fun oneAtATimeForTheWholeList() {
        val b = Bed()
        val saving = CompletableDeferred<ActionResult>()
        b.api.gate = saving
        val o = b.opening()
        b.tap(b.pending(0, "save"))
        assertEquals(listOf(CHECK_ONE), b.api.confirms)
        b.press(b.undo(0)).tap.press(emptyMap())
        b.press(b.undoAll()).tap.press(emptyMap())
        b.press(b.done()).tap.press(emptyMap())
        b.actions.undoAppliedSave(FIRST, o) {}
        b.actions.undoAllAppliedSaves(o) {}
        b.actions.dismissAppliedSaves(o) {}
        b.seen()
        assertEquals(emptyList(), b.api.undos, "no undo while a save is awaited")
        assertEquals(0, b.api.undoAlls)
        assertEquals(0, b.api.dismisses)
        val undoing = CompletableDeferred<ActionResult>()
        b.api.gate = undoing
        saving.complete(ActionResult.Ok)
        b.seen()

        b.tap(b.undo(0))
        assertEquals(listOf(FIRST), b.api.undos)
        b.press(b.pending(0, "save")).tap.press(emptyMap())
        b.press(b.pending(0, "discard")).tap.press(emptyMap())
        b.actions.confirmPendingSave(CHECK_TWO, o) {}
        b.actions.discardPendingSave(CHECK_TWO, o) {}
        b.seen()
        assertEquals(listOf(CHECK_ONE), b.api.confirms, "no save while an undo is awaited")
        assertEquals(emptyList(), b.api.discards, "no discard while an undo is awaited")
        b.api.gate = null
        undoing.complete(ActionResult.Ok)
        b.seen()
        b.tap(b.pending(0, "discard"))
        assertEquals(listOf(CHECK_TWO), b.api.discards, "asked once the undo answered")
        b.crashes.none()
    }

    /** Attack: the group drawn on a page that is not the list, or a title with nothing under it. */
    @Test
    fun theGroupStandsOnlyOnTheListAndOnlyWithLogins() {
        val pages: List<Pair<String, (Bed) -> Unit>> = listOf(
            "an item" to { b -> b.actions.openItem(assertNotNull(b.m.contentState.value).items.first().itemId); b.seen() },
            "the trash" to { b -> b.actions.openTrash {}; b.seen() },
            "settings" to { b -> b.actions.openSettings(); b.seen() },
            "the import" to { b -> b.actions.openImportSource(); b.seen() },
        )
        assertTrue(pages.size < 20, "the bed: a bounded walk")
        for ((name, open) in pages) {
            val b = Bed()
            assertTrue("$APPLIED.title" in b.ids(), "$name: the bed")
            open(b)
            assertTrue(b.ids().none { it.startsWith(APPLIED) }, "$name: ${b.ids()}")
            b.crashes.none()
        }
        val b = Bed()
        b.api.applied = emptyList()
        b.seen()
        assertTrue(b.ids().none { it.startsWith(APPLIED) }, "empty: ${b.ids()}")
        assertEquals(b.pendingRows(), b.ids().filter { it.startsWith(PENDING) }, "the logins to check as before")
        b.crashes.none()
    }

    /** Attack: a failed undo unsaid, said twice or below a group, taking the login off, or stopping a later try. */
    @Test
    fun aFailedUndoIsSaidOnceAboveBothGroups() {
        val b = Bed()
        b.api.answer = ActionResult.Failed("k9-refused")
        b.tap(b.undo(0))
        assertEquals(listOf(FIRST), b.api.undos)
        val ids = b.ids()
        assertEquals(1, ids.count { it == SAID }, "one said line: $ids")
        assertEquals(1, b.all().count { r -> r is IphoneRow.Line && "k9-refused" in r.text.shown() }, "said once: $ids")
        assertTrue(ids.indexOf(SAID) < ids.indexOf("$APPLIED.title"), "above both groups: $ids")
        assertEquals(IphoneLineLook.ERROR, b.line(SAID).look)
        assertTrue(b.row(0, "name") in ids && b.row(1, "name") in ids, "the login stays")
        assertEquals(emptyList(), b.saidLines, "nothing said elsewhere")
        b.tap(b.undo(0))
        assertEquals(listOf(FIRST, FIRST), b.api.undos, "asked again")
        assertEquals(1, b.ids().count { it == SAID })
        assertEquals(1, b.all().count { r -> r is IphoneRow.Line && "k9-refused" in r.text.shown() })
        b.api.answer = ActionResult.Ok
        b.tap(b.undo(0))
        assertTrue(SAID !in b.ids(), "done says nothing")
        b.crashes.none()
    }

    /** Attack: a kept Undo acting on the login that now stands at its position, or on a list drawn again exactly as at first. */
    @Test
    fun aKeptUndoOfAnEarlierListActsOnNoLogin() {
        val c = Bed()
        val keptFirst = c.press(c.undo(0))
        c.api.applied = listOf(B)
        c.seen()
        c.all()
        keptFirst.tap.press(emptyMap())
        c.seen()
        c.nothingCalled("the first left")
        c.tap(c.undo(0))
        assertEquals(listOf(SECOND), c.api.undos, "the fresh press: the second login, once")
        c.crashes.none()

        val roads: List<Pair<String, List<AppliedSaveView>>> = listOf("the first left" to listOf(B), "both left" to emptyList())
        assertTrue(roads.size < 20, "the bed: a bounded walk")
        for ((name, between) in roads) {
            val b = Bed()
            val first = b.mark()
            val firstIds = b.group().map { it.id }.filter { it.startsWith("$APPLIED.$first.") }
            val kept = listOf(b.undo(0), b.undo(1)).map { b.press(it) }
            b.api.applied = between
            b.seen()
            b.all()
            b.api.applied = BOTH
            b.seen()
            assertTrue(b.mark() != first, "$name: a new mark")
            assertTrue(b.group().none { it.id in firstIds }, "$name: no login's id of the first list")
            for (k in kept) k.tap.press(emptyMap())
            b.seen()
            b.nothingCalled(name)
            b.tap(b.undo(0))
            assertEquals(listOf(FIRST), b.api.undos, "$name: the fresh press, once")
            b.crashes.none()
        }
    }

    /** Attack: a kept Undo all of a list of one login acting on the logins of a list drawn later. */
    @Test
    fun aKeptUndoAllOfAnEarlierListUndoesNothing() {
        val b = Bed()
        b.api.applied = listOf(A)
        b.seen()
        val first = b.mark()
        val kept = b.press(b.undoAll())
        b.api.applied = listOf(CHANGED)
        b.seen()
        b.all()
        assertTrue(b.mark() != first, "a new mark")
        kept.tap.press(emptyMap())
        b.seen()
        assertEquals(0, b.api.undoAlls, "the kept press: nothing undone")
        b.nothingCalled("the kept Undo all")
        b.tap(b.undoAll())
        assertEquals(1, b.api.undoAlls, "the fresh press: once")
        b.crashes.none()
    }

    /** Attack: a kept Done of a list of one login dropping the undo of a list drawn later. */
    @Test
    fun aKeptDoneOfAnEarlierListDismissesNothing() {
        val b = Bed()
        b.api.applied = listOf(A)
        b.seen()
        val first = b.mark()
        val kept = b.press(b.done())
        b.api.applied = listOf(CHANGED)
        b.seen()
        b.all()
        assertTrue(b.mark() != first, "a new mark")
        kept.tap.press(emptyMap())
        b.seen()
        assertEquals(0, b.api.dismisses, "the kept press: nothing dismissed")
        b.nothingCalled("the kept Done")
        b.tap(b.done())
        assertEquals(1, b.api.dismisses, "the fresh press: once")
        b.crashes.none()
    }

    /** Attack: an old failure standing again above a later list, after both groups went in the same opening. */
    @Test
    fun anOldFailureIsLetGoWhenBothGroupsGo() {
        val b = Bed()
        b.api.applied = listOf(A)
        b.seen()
        b.api.answer = ActionResult.Failed("k9-refused")
        b.tap(b.undo(0))
        assertTrue(SAID in b.ids(), "the bed: said")
        b.api.applied = emptyList()
        b.api.pending = emptyList()
        b.api.fake.fakeContent!!.seedNote(FakeVaultContent.PERSONAL_VAULT_ID, "k9-emit-one", "k9-body")
        b.seen()
        assertTrue(SAID !in b.ids(), "no group, no line")
        b.api.pending = CHECK
        b.api.fake.fakeContent!!.seedNote(FakeVaultContent.PERSONAL_VAULT_ID, "k9-emit-two", "k9-body")
        b.seen()
        assertTrue(SAID !in b.ids(), "an old failure above a later list")
        b.api.applied = listOf(A)
        b.seen()
        assertTrue(SAID !in b.ids(), "nor above a later saved login")
        b.crashes.none()
    }

    /** Attack: an answer with a message that arrives once both groups went is held and stands above a later list. */
    @Test
    fun aLateFailureAfterBothGroupsWentHoldsNothing() {
        val b = Bed()
        b.api.applied = listOf(A)
        b.seen()
        val g = CompletableDeferred<ActionResult>()
        b.api.gate = g
        b.tap(b.undo(0))
        b.api.applied = emptyList()
        b.api.pending = emptyList()
        g.complete(ActionResult.Failed("k9-refused"))
        b.api.gate = null
        b.api.pending = CHECK
        b.api.fake.fakeContent!!.seedNote(FakeVaultContent.PERSONAL_VAULT_ID, "k9-emit-one", "k9-body")
        b.seen()
        assertTrue(b.ids().any { it.startsWith("$PENDING.") }, "the bed: a later list")
        assertTrue(SAID !in b.ids(), "no line above the later list")
        b.crashes.none()
    }

    /** Attack: the said line let go while one group still has a login, or by drawing the rows. */
    @Test
    fun theSaidLineStandsWhileOneGroupHasALogin() {
        val b = Bed()
        b.api.answer = ActionResult.Failed("k9-refused")
        b.tap(b.undo(0))
        assertTrue(SAID in b.ids(), "the bed: said")
        b.api.applied = emptyList()
        b.seen()
        for (i in 0 until 3) assertTrue(SAID in b.ids(), "only logins to check, build $i")
        b.api.applied = listOf(A)
        b.api.pending = emptyList()
        b.seen()
        for (i in 0 until 3) assertTrue(SAID in b.ids(), "only saved logins, build $i")
        b.api.applied = BOTH
        b.api.pending = CHECK
        b.seen()
        assertEquals(1, b.ids().count { it == SAID }, "both groups")
        b.crashes.none()
    }

    /** Attack: a login's id, host or name in an id of either group, ids moved by drawing one state twice, a press kept across a lock. */
    @Test
    fun neitherGroupsIdsSayALoginAndOneStateKeepsThem() {
        val b = Bed()
        val first = b.ids().filter { it.startsWith("vault.saves") }
        assertEquals(first, b.ids().filter { it.startsWith("vault.saves") }, "two builds, one state")
        assertEquals(first, b.ids().filter { it.startsWith("vault.saves") }, "three builds, one state")
        val forbidden = listOf(FIRST, SECOND, CHECK_ONE, CHECK_TWO, HOST, USER, MARKED_HOST, "k9-", "example")
        for (id in first) assertTrue(forbidden.none { it in id }, "id $id")
        val kept = first.filter { it.endsWith(".undo") || it.endsWith(".save") || it.endsWith(".discard") }.map { b.press(it) }
        assertTrue(kept.size >= 4, "the bed: presses of both groups: $first")
        b.relock()
        for (k in kept) k.tap.press(emptyMap())
        b.seen()
        b.nothingCalled("after a lock")
        b.crashes.none()
    }
}
