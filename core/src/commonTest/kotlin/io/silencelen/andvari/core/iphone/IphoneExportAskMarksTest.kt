package io.silencelen.andvari.core.iphone

import io.silencelen.andvari.core.app.ActionResult
import io.silencelen.andvari.core.app.AppApi
import io.silencelen.andvari.core.app.ExportKind
import io.silencelen.andvari.core.app.ExportVaultView
import io.silencelen.andvari.core.app.ExportView
import io.silencelen.andvari.core.app.content.ContentState
import io.silencelen.andvari.core.app.content.VaultContent
import io.silencelen.andvari.core.app.fake.FakeScene
import kotlinx.coroutines.CompletableDeferred
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue

private fun exportState(s: ContentState, export: ExportView?): ContentState = ContentState(
    revision = s.revision, items = s.items, query = s.query, vaults = s.vaults, vaultNotices = s.vaultNotices, sync = s.sync,
    queued = s.queued, serverStopped = s.serverStopped, syncing = s.syncing, busy = s.busy, error = s.error, notice = s.notice,
    trash = s.trash, history = s.history, attachmentDraft = s.attachmentDraft, upload = s.upload, held = s.held, copying = s.copying,
    csvImport = s.csvImport, exporting = export, health = s.health, pendingSaves = s.pendingSaves, appliedSaves = s.appliedSaves,
    deletedVaults = s.deletedVaults, space = s.space, storage = s.storage, noticeKind = s.noticeKind, lockCut = s.lockCut,
    noticeToken = s.noticeToken, removingLine = s.removingLine,
)

/** The export's asks: an older ask's end against a newer mark, and a late answer into a new opening. */
class IphoneExportAskMarksTest {
    private class Api(val ends: Ends) : AppApi by ends {
        var view: ExportView? = null
        var gate: CompletableDeferred<ActionResult>? = null
        var throwing = false
        val kinds = ArrayList<ExportKind>()
        val vaultCalls = ArrayList<Pair<String, Boolean>>()
        var gen = 0
        private var wrapped: Wrapped? = null
        private var wrappedGen = 0

        inner class Wrapped(val inner: VaultContent) : VaultContent by inner {
            override val state: ContentState
                get() = if (view == null) inner.state else exportState(inner.state, view)

            override suspend fun openExport(kind: ExportKind): ActionResult {
                kinds += kind
                if (throwing) throw IllegalStateException("bed")
                val g = gate
                return g?.await() ?: ActionResult.Ok
            }

            override fun setExportVault(vaultId: String, included: Boolean) {
                vaultCalls += vaultId to included
            }
        }

        override val content: VaultContent?
            get() {
                val c = ends.content ?: return null.also { wrapped = null }
                val w = wrapped
                return if (w != null && w.inner === c && wrappedGen == gen) w else Wrapped(c).also {
                    if (w != null) view = null
                    wrapped = it
                    wrappedGen = gen
                }
            }
    }

    private class Bed {
        val crashes = Crashes()
        val ends = Ends(fake(FakeScene.VAULTS))
        val api = Api(ends)
        val m = model(api, crashes)
        val screens = IphoneScreens(m, crashes.scope, {})
        val actions = screens.actions

        init {
            seen()
        }

        fun seen() = m.onSnapshot(api.snapshot)
        fun all(): List<IphoneRow> = ArrayList<IphoneRow>().also { out -> IphoneForm.walk(screens.rows.rows) { out += it } }
        fun ids(): List<String> = all().map { it.id }
        fun row(id: String): IphoneRow = all().single { it.id == id }
        fun press(id: String): IphoneRow.Press = assertIs<IphoneRow.Press>(row(id), id)
        fun pick(id: String): IphoneRow.Pick = assertIs<IphoneRow.Pick>(row(id), id)
        fun settings() {
            actions.openSettings()
            seen()
            assertTrue("vault.settings.title" in ids(), "bed: settings")
        }
        fun tap(id: String) {
            press(id).tap.press(emptyMap())
            seen()
        }
        fun show(v: ExportView?) {
            api.view = v
            seen()
        }
    }

    private companion object {
        const val SAID = "vault.settings.backup.said"
        const val BACKUP = "vault.settings.backup.backup"
        const val CSV = "vault.settings.backup.csv"
        const val BOUND = 4
        val personal = ExportVaultView("v-one", "name-one", true, 2, true)
        val shared = ExportVaultView("v-two", "name-two", false, 5, false)
        fun view(vaults: List<ExportVaultView> = listOf(personal, shared), busy: Boolean = false, error: String? = null, done: String? = null) = ExportView(
            kind = ExportKind.CSV, vaults = vaults, offlineNote = null, count = 3, warnings = emptyList(), formulaCells = emptyList(),
            includeAttachments = false, attachmentBytes = 0L, attachmentsLeftOut = emptyList(), busy = busy, error = error, done = done,
        )
    }

    @Test
    fun anOlderAsksEndKeepsTheNewerMark() {
        val b = Bed()
        b.settings()
        val older = CompletableDeferred<ActionResult>()
        b.api.gate = older
        b.tap(BACKUP)
        b.api.gen++
        b.seen()
        b.settings()
        val newer = CompletableDeferred<ActionResult>()
        b.api.gate = newer
        b.tap(CSV)
        assertEquals(2, b.api.kinds.size)
        older.complete(ActionResult.Failed("older"))
        b.seen()
        assertFalse(SAID in b.ids(), "the older answer is said under the newer content")
        repeat(BOUND) {
            b.actions.openExport(ExportKind.BACKUP) {}
            b.press(CSV).tap.press(emptyMap())
        }
        b.seen()
        assertEquals(2, b.api.kinds.size, "the older end cleared the newer mark")
        newer.complete(ActionResult.Failed("newer"))
        b.seen()
        assertEquals("newer", (assertIs<IphoneRow.Line>(b.row(SAID)).text as IphoneText.Plain).text)
        b.api.gate = null
        b.tap(CSV)
        assertEquals(3, b.api.kinds.size)
        b.crashes.none()
    }

    @Test
    fun aLateAnswerIntoANewOpeningOfTheSameContentSaysNothing() {
        val b = Bed()
        b.settings()
        val late = CompletableDeferred<ActionResult>()
        b.api.gate = late
        b.tap(CSV)
        b.actions.closeSettings()
        b.seen()
        b.settings()
        // Still awaited: the new opening's presses ask nothing.
        b.tap(BACKUP)
        assertEquals(1, b.api.kinds.size)
        late.complete(ActionResult.Failed("late"))
        b.seen()
        assertFalse(SAID in b.ids(), "a late answer stands in a new opening")
        b.api.gate = null
        b.tap(BACKUP)
        assertEquals(2, b.api.kinds.size)
        b.crashes.none()
    }
}
