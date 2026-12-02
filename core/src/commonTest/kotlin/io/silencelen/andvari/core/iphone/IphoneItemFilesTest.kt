package io.silencelen.andvari.core.iphone

import io.silencelen.andvari.core.app.AppApi
import io.silencelen.andvari.core.app.AttachmentContent
import io.silencelen.andvari.core.app.ItemDetail
import io.silencelen.andvari.core.app.content.ContentState
import io.silencelen.andvari.core.app.content.FakeVaultContent
import io.silencelen.andvari.core.app.content.VaultContent
import io.silencelen.andvari.core.app.fake.FakeAppApi
import io.silencelen.andvari.core.app.fake.FakeScene
import io.silencelen.andvari.core.client.ItemDoc
import io.silencelen.andvari.core.client.LoginData
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.launch
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * An item's files on its own page on the iPhone: listed as Android lists them, before the earlier versions, each with a
 * press that reads it once from the engine for that item and that file and hands the phone one file to save; a stopped
 * copy reads nothing; an answer that may no longer be shown hands nothing, says nothing and has its bytes zeroed.
 */
class IphoneItemFilesTest {
    /** The fake, its content answering the reads of files as chosen here, and counting them. */
    private class Files(val fake: FakeAppApi) : AppApi by fake {
        var engineBusy = false
        var holding = false
        var throwing = false
        var answer: ((String, ByteArray?) -> AttachmentContent)? = null
        val asked = ArrayList<Pair<String, String>>()
        val answered = ArrayList<ByteArray>()
        private var gate: CompletableDeferred<Unit>? = null
        private var handed: Content? = null

        /** The read held now answers. */
        fun release() {
            val g = assertNotNull(gate, "the bed: a read is held")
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
                        error = s.error, notice = s.notice, trash = s.trash, history = s.history, attachmentDraft = s.attachmentDraft,
                        upload = s.upload, held = s.held, copying = s.copying, csvImport = s.csvImport, exporting = s.exporting,
                        health = s.health, pendingSaves = s.pendingSaves, appliedSaves = s.appliedSaves, deletedVaults = s.deletedVaults,
                        space = s.space, storage = s.storage, noticeKind = s.noticeKind, lockCut = s.lockCut, noticeToken = s.noticeToken,
                        removingLine = s.removingLine,
                    )
                }

            override fun itemDetail(itemId: String): ItemDetail? = inner.itemDetail(itemId)

            override suspend fun readAttachment(itemId: String, attachmentId: String): AttachmentContent {
                asked += itemId to attachmentId
                // Read before the hold, so that the answer carries bytes whatever closed the content meanwhile.
                val real = inner.readAttachment(itemId, attachmentId)
                if (holding) CompletableDeferred<Unit>().also { gate = it }.await()
                check(!throwing) { "the bed: the engine throws" }
                val got = answer?.invoke(real.name, real.bytes) ?: real
                got.bytes?.let { answered += it }
                return got
            }
        }

        override val content: VaultContent?
            get() {
                val c = fake.content ?: return null
                val h = handed
                return if (h != null && h.inner === c) h else Content(c).also { handed = it }
            }
    }

    private class Bed(stopped: Boolean = false) {
        val crashes = Crashes()
        val api = Files(fake(FakeScene.VAULTS))
        val m: IphoneTrustModel = model(api, crashes, HandClock(1_000L).read)
        val screens = IphoneScreens(m, crashes.scope, {})
        val actions: IphoneActions get() = screens.actions
        var first = ""
        var second = ""
        var plain = ""
        var a = ""
        var b = ""

        init {
            if (stopped) {
                api.fake.script.jumpStopsTheCopy()
                seen()
            }
            val f = fake()
            val v = FakeVaultContent.PERSONAL_VAULT_ID
            first = f.seed(v, ItemDoc(type = "login", name = "Bank", login = LoginData("f3-user", "f3-held-word", listOf("https://f3.example"))))
            second = f.seed(v, ItemDoc(type = "login", name = "Mail", login = LoginData("f3-other", "f3-other-word", listOf("https://mail.f3.example"))))
            plain = f.seed(v, ItemDoc(type = "login", name = "Plain", login = LoginData("f3-plain", "f3-plain-word", listOf("https://plain.f3.example"))))
            a = f.seedAttachment(first, A_NAME, A_BYTES)
            b = f.seedAttachment(first, B_NAME, B_BYTES)
            f.seedAttachment(second, B_NAME, B_BYTES)
            seen()
        }

        fun fake(): FakeVaultContent = assertNotNull(api.fake.fakeContent, "the bed: the vault is open")
        fun seen() = m.onSnapshot(api.snapshot)
        fun rows(): List<IphoneRow> = ArrayList<IphoneRow>().also { out -> IphoneForm.walk(screens.rows.rows) { out += it } }
        fun ids(): List<String> = rows().map { it.id }.filter { !it.startsWith("frame.") }
        fun itemIds(): List<String> = ids().filter { it.startsWith("vault.item.") }
        fun row(id: String): IphoneRow = rows().single { it.id == id }
        fun press(id: String): IphoneRow.Press = assertIs(row(id), id)
        fun tap(id: String) = press(id).tap.press(emptyMap())
        fun taken(): IphoneFile? = screens.rows.takeFile()

        fun open(item: String) {
            actions.openItem(item)
            assertEquals(item, m.itemOnShow.value?.itemId, "the bed: the page of $item")
        }

        fun opening(): Any = assertNotNull(m.itemOnShow.value).files.opening

        /** A save asked straight of the layer, the way a press kept from earlier would ask it. */
        fun ask(item: String, opening: Any, file: String): IphoneFile? {
            val got = ArrayList<IphoneFile?>()
            actions.saveItemFile(item, opening, file) { got += it }
            return got.singleOrNull()
        }

        fun saidRows(): List<IphoneRow> = rows().filter { it.id == SAID }
    }

    private companion object {
        const val FILES = "vault.item.files"
        const val SAID = "vault.item.files.said"
        const val A_NAME = "f3-first.txt"
        const val B_NAME = "f3-second.pdf"
        val A_BYTES = "f3 first file".encodeToByteArray()
        val B_BYTES = "f3 the second file, longer".encodeToByteArray()
        fun line(id: String) = "vault.item.file.$id.name"
        fun save(id: String) = "vault.item.file.$id.save"
    }

    private fun label(r: IphoneRow): IphonePlaceholder = when (r) {
        is IphoneRow.Press -> assertIs<IphoneText.Ph>(r.label).placeholder
        is IphoneRow.Line -> assertIs<IphoneText.Ph>(r.text).placeholder
        else -> error("no label: ${r.id}")
    }

    private fun plainText(r: IphoneRow): String = assertIs<IphoneText.Plain>(assertIs<IphoneRow.Line>(r).text).text

    @Test
    fun theSizeTextIsAndroidsForEveryEdge() {
        val expected = listOf(
            0L to "0 B", 1023L to "1023 B", 1024L to "1 KB", 1025L to "2 KB", 1048575L to "1024 KB",
            1048576L to "1.0 MB", 1572864L to "1.5 MB", 1100000L to "1.0 MB", 26214400L to "25.0 MB",
        )
        assertEquals(9, expected.size, "the bound of the loop")
        for ((bytes, text) in expected.take(9)) assertEquals(text, IphoneItemRows.sizeText(bytes), "$bytes bytes")
        // Half a tenth of a megabyte rounds up, as Android's format does.
        assertEquals("1.1 MB", IphoneItemRows.sizeText(1048576L + 52429L))
        assertEquals("1.0 MB", IphoneItemRows.sizeText(1048576L + 52428L))
    }

    @Test
    fun theFilesStandBeforeTheEarlierVersionsInTheDetailsOrder() {
        val x = Bed()
        x.open(x.plain)
        assertTrue(x.itemIds().none { it.startsWith(FILES) || it.startsWith("vault.item.file.") }, "no file, no row")

        x.open(x.first)
        val ids = x.itemIds()
        val files = ids.filter { it.startsWith(FILES) || it.startsWith("vault.item.file.") }
        assertEquals(listOf(FILES, line(x.a), save(x.a), line(x.b), save(x.b)), files)
        assertTrue(ids.indexOf(save(x.b)) + 1 == ids.indexOf("vault.item.history.open.${x.first}"), "directly before the earlier versions")
        assertEquals(ids.size, ids.toSet().size, "no id stands twice")
        assertTrue(files.all { it.startsWith("vault.") })
        assertEquals(IphonePlaceholder.ATTACHMENTS, label(x.row(FILES)))
        assertEquals("$A_NAME  ·  ${IphoneItemRows.sizeText(A_BYTES.size.toLong())}", plainText(x.row(line(x.a))))
        assertEquals(IphoneLineLook.PLAIN, assertIs<IphoneRow.Line>(x.row(line(x.a))).look)
        assertEquals(IphonePlaceholder.ATTACHMENT_SAVE, label(x.press(save(x.a))))
        assertEquals(IphonePressStyle.QUIET, x.press(save(x.a)).style)
        assertTrue(x.press(save(x.a)).enabled)

        // Not while an editor stands.
        x.actions.openItemEditor(x.first)
        assertNotNull(x.m.itemOnShow.value?.editor, "the bed: the editor stands")
        assertTrue(x.ids().none { it.startsWith(FILES) || it.startsWith("vault.item.file.") }, "not under an editor")
        assertTrue(x.api.asked.isEmpty())
        x.crashes.none()
    }

    @Test
    fun aSaveReadsOnceAndHandsTheFileUnderItsName() {
        val x = Bed()
        x.open(x.first)
        x.api.holding = true
        x.tap(save(x.b))
        assertEquals(listOf(x.first to x.b), x.api.asked, "asked once, this item and that file")
        val presses = x.rows().filter { it.id.startsWith("vault.item.file.") && it is IphoneRow.Press }
        assertEquals(2, presses.size, "the bed: two presses")
        assertTrue(presses.all { !(it as IphoneRow.Press).enabled }, "in flight: every Save is disabled")
        x.tap(save(x.a))
        assertNull(x.ask(x.first, x.opening(), x.a), "in flight: refused")
        assertEquals(1, x.api.asked.size, "in flight: not asked again")
        x.api.release()
        val file = assertNotNull(x.taken(), "a file was handed")
        assertContentEquals(B_BYTES, file.bytes)
        assertEquals(B_NAME, file.name)
        assertTrue(x.saidRows().isEmpty(), "nothing said")
        assertNull(ownSaid(x.api, x.m))
        assertTrue(x.press(save(x.a)).enabled, "enabled again")

        // Once the first read ended, the next is asked.
        x.api.holding = false
        assertNotNull(x.ask(x.first, x.opening(), x.a))
        assertEquals(2, x.api.asked.size)
        x.crashes.none()
    }

    @Test
    fun aStoppedCopySaysItsLineAndAsksNothing() {
        val x = Bed(stopped = true)
        assertTrue(assertNotNull(x.api.snapshot.account).restoredStop.isNotEmpty(), "the bed: the stop")
        x.open(x.first)
        x.tap(save(x.a))
        assertTrue(x.api.asked.isEmpty(), "nothing asked")
        assertNull(x.taken(), "no file")
        val said = assertIs<IphoneRow.Line>(x.row(SAID))
        assertEquals(IphonePlaceholder.ATTACHMENT_SAVE_COPY_STOPPED, label(said))
        assertEquals(IphoneLineLook.ERROR, said.look)
        val ids = x.itemIds()
        assertTrue(ids.indexOf(FILES) + 1 == ids.indexOf(SAID), "under the label")
        x.crashes.none()
    }

    @Test
    fun aPressTheModelRefusesAsksNothing() {
        val x = Bed()
        x.open(x.first)
        val old = x.opening()
        x.actions.closeItem()
        x.open(x.first)
        assertNull(x.ask(x.first, old, x.a), "an earlier opening")
        assertNull(x.taken())
        assertTrue(x.api.asked.isEmpty(), "an earlier opening: nothing asked")

        assertNull(x.ask(x.second, x.opening(), x.a), "another item than the one on show")
        assertNull(x.ask(x.first, x.opening(), "00000000-0000-4000-8000-0000000000f3"), "a file the detail does not list")
        x.api.engineBusy = true
        assertNull(x.ask(x.first, x.opening(), x.a), "busy")
        assertTrue(x.rows().filter { it.id.startsWith("vault.item.file.") && it is IphoneRow.Press }.none { (it as IphoneRow.Press).enabled }, "busy: disabled")
        x.api.engineBusy = false
        val now = x.opening()
        x.actions.openItemEditor(x.first)
        assertNotNull(x.m.itemOnShow.value?.editor, "the bed: the editor stands")
        assertNull(x.ask(x.first, now, x.a), "an editor stands")
        assertTrue(x.api.asked.isEmpty(), "nothing asked")

        // The same press, with nothing in the way, is asked: the refusals above were the model's.
        val ok = Bed()
        ok.open(ok.first)
        assertNotNull(ok.ask(ok.first, ok.opening(), ok.a))
        assertEquals(1, ok.api.asked.size)
        for (bed in listOf(x, ok)) bed.crashes.none()
    }

    @Test
    fun aLateAnswerHandsNothingSaysNothingAndIsZeroed() {
        val roads: List<Pair<String, (Bed) -> Unit>> = listOf(
            "the way back" to { y -> y.actions.closeItem() },
            "another item" to { y -> y.actions.openItem(y.second) },
            "the same item again" to { y -> y.actions.closeItem(); y.actions.openItem(y.first) },
            "Edit" to { y -> y.actions.openItemEditor(y.first) },
            "the model's lock" to { y -> y.actions.lock(); y.seen() },
            "a new content" to { y -> y.api.fake.lock(); y.seen() },
            "the model's close" to { y -> y.m.close() },
        )
        assertEquals(7, roads.size, "the bound of the loop")
        for ((name, road) in roads.take(7)) {
            val x = Bed()
            x.open(x.first)
            x.api.holding = true
            x.tap(save(x.a))
            assertEquals(1, x.api.asked.size, "$name: the bed: the read runs")
            road(x)
            x.api.release()
            assertNull(x.taken(), "$name: no file handed")
            assertNull(ownSaid(x.api, x.m), "$name: nothing said above")
            assertTrue(x.saidRows().isEmpty(), "$name: nothing said in place")
            val bytes = x.api.answered.single()
            assertTrue(bytes.isNotEmpty() && bytes.all { it == 0.toByte() }, "$name: the answered bytes are zeroed")
            x.crashes.none()
        }
    }

    @Test
    fun aMessageStandsUntilTheNextPressOrTheWayOff() {
        val x = Bed()
        x.open(x.first)
        x.api.answer = { n, bytes -> bytes?.fill(0); AttachmentContent(n, null, "f3-refused") }
        x.tap(save(x.a))
        val said = assertIs<IphoneRow.Line>(x.row(SAID))
        assertEquals("f3-refused", plainText(said))
        assertEquals(IphoneLineLook.ERROR, said.look)
        assertNull(x.taken())
        x.api.answer = null
        x.api.holding = true
        x.tap(save(x.b))
        assertTrue(x.saidRows().isEmpty(), "gone at the next Save press")
        x.api.release()
        assertNotNull(x.taken())

        x.api.holding = false
        x.api.answer = { n, bytes -> bytes?.fill(0); AttachmentContent(n, null, "f3-refused") }
        x.tap(save(x.a))
        assertEquals(1, x.saidRows().size, "the bed: said again")
        x.actions.closeItem()
        x.open(x.first)
        assertTrue(x.saidRows().isEmpty(), "gone when the page was left")
        x.tap(save(x.a))
        assertEquals(1, x.saidRows().size, "the bed: said again")
        x.actions.openItemEditor(x.first)
        assertNotNull(x.m.itemOnShow.value?.editor, "the bed: the editor stands")
        assertNull(x.m.itemOnShow.value?.files?.said, "gone when the editor opened")

        // A contained fault: said once above, no empty line.
        val f = Bed()
        f.open(f.first)
        f.api.throwing = true
        f.tap(save(f.a))
        assertEquals(ModelLine.VAULT_WENT_WRONG, ownSaid(f.api, f.m))
        assertTrue(f.saidRows().isEmpty(), "no empty line")
        assertNull(f.taken())

        // No bytes and no message: nothing.
        val n = Bed()
        n.open(n.first)
        n.api.answer = { name, bytes -> bytes?.fill(0); AttachmentContent(name, null, null) }
        n.tap(save(n.a))
        assertTrue(n.saidRows().isEmpty())
        assertNull(ownSaid(n.api, n.m))
        assertNull(n.taken())
        for (bed in listOf(x, f, n)) bed.crashes.none()
    }

    @Test
    fun aReadForAnotherPageEndingDrawsThePageOnShowAgain() {
        val x = Bed()
        x.open(x.first)
        x.api.holding = true
        x.tap(save(x.a))
        assertEquals(1, x.api.asked.size, "the bed: the read runs")
        x.open(x.second)
        val file = assertNotNull(x.m.content.value?.itemDetail(x.second)).attachments.single().id
        assertTrue(!x.press(save(file)).enabled, "the bed: disabled while the read runs")
        var handed = 0
        val watch = x.crashes.scope.launch { x.m.itemOnShow.collect { handed++ } }
        assertEquals(1, handed, "the bed: the page on show, handed once")
        x.api.release()
        assertEquals(2, handed, "told to draw again once")
        assertEquals(x.second, x.m.itemOnShow.value?.itemId)
        assertTrue(x.press(save(file)).enabled, "enabled once the read ended")
        assertNull(x.taken(), "no file handed")
        watch.cancel()
        x.crashes.none()
    }

    @Test
    fun thePageHoldsOnlyTheLineAndTheMarks() {
        val x = Bed()
        x.open(x.first)
        x.tap(save(x.a))
        assertNotNull(x.taken())
        val files = assertNotNull(x.m.itemOnShow.value).files
        assertNull(files.asked, "no read runs")
        assertNull(files.said)
        assertTrue(!files.stopped)
        x.crashes.none()
    }
}
