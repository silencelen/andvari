package io.silencelen.andvari.core.iphone

import io.silencelen.andvari.core.app.AppApi
import io.silencelen.andvari.core.app.AppPhase
import io.silencelen.andvari.core.app.AppSnapshot
import io.silencelen.andvari.core.app.ItemSummary
import io.silencelen.andvari.core.app.content.ContentState
import io.silencelen.andvari.core.app.content.FakeVaultContent
import io.silencelen.andvari.core.app.content.VaultContent
import io.silencelen.andvari.core.app.fake.FakeAppApi
import io.silencelen.andvari.core.app.fake.FakeScene
import io.silencelen.andvari.core.app.fake.FakeScenes
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The open vault's sort and its filter by kind, drawn directly after its search and held by the model for one opening. */
class IphoneVaultSortAndKindTest {
    /** The content as handed, its state changed by [change] where one is set. */
    private class Changed(val inner: VaultContent) : VaultContent by inner {
        var change: ((ContentState) -> ContentState)? = null
        override val state: ContentState get() = inner.state.let { s -> change?.invoke(s) ?: s }
    }

    /** The fake, handing its open content through [Changed], the same object for the same content. */
    private class Hands(val fake: FakeAppApi) : AppApi by fake {
        var handed: Changed? = null

        override val content: VaultContent?
            get() {
                val c = fake.content ?: return null
                val h = handed
                return if (h != null && h.inner === c) h else Changed(c).also { handed = it }
            }
    }

    private class Bed(scene: FakeScene = FakeScene.VAULTS) {
        val crashes = Crashes()
        val fake = fake(scene)
        val api = Hands(fake)
        val m = model(api, crashes)
        val screens = IphoneScreens(m, crashes.scope, {})

        init {
            seen()
        }

        fun seen() = m.onSnapshot(api.snapshot)
        fun snapshot(): AppSnapshot = api.snapshot
        fun all(list: IphoneRowList = screens.rows): List<IphoneRow> = ArrayList<IphoneRow>().also { out -> IphoneForm.walk(list.rows) { out += it } }
        fun ids(list: IphoneRowList = screens.rows): List<String> = all(list).map { it.id }.filter { !it.startsWith("frame.") }
        fun press(id: String, list: IphoneRowList = screens.rows): IphoneRow.Press = assertIs<IphoneRow.Press>(all(list).single { it.id == id }, id)
        fun tap(id: String) {
            press(id).tap.press(emptyMap())
            seen()
        }

        /** The ids of the entries on the list, in their order; none where the list draws none. */
        fun shown(): List<String> = all().filterIsInstance<IphoneRow.Many>().singleOrNull { it.id == IphoneVaultRows.ITEMS }?.entries?.map { it.id }.orEmpty()

        fun items(list: List<ItemSummary>) {
            assertNotNull(api.handed, "the bed: a content is handed").change = { it.withItems(list) }
            seen()
        }

        fun fakeContent(): FakeVaultContent = assertNotNull(fake.fakeContent, "the bed: the vault is open")

        fun unlock() {
            m.run({ unlock(assertNotNull(snapshot.locked), FakeScenes.PASSWORD) })
            seen()
            assertEquals(AppPhase.UNLOCKED, snapshot().phase, "the bed: opened")
        }
    }

    private companion object {
        const val SORT = "vault.sort"
        const val KIND = "vault.kind"
        val CHOICES = listOf("all", "login", "note", "card")
        val WORDS = mapOf(
            "all" to IphonePlaceholder.LIST_ALL_TYPES,
            "login" to IphonePlaceholder.LIST_LOGINS,
            "note" to IphonePlaceholder.LIST_NOTES,
            "card" to IphonePlaceholder.LIST_CARDS,
        )

        fun ContentState.withItems(list: List<ItemSummary>): ContentState = ContentState(
            revision = revision, items = list, query = query, vaults = vaults, vaultNotices = vaultNotices, sync = sync,
            queued = queued, serverStopped = serverStopped, syncing = syncing, busy = busy, error = error, notice = notice,
            trash = trash, history = history, attachmentDraft = attachmentDraft, upload = upload, held = held, copying = copying,
            csvImport = csvImport, exporting = exporting, health = health, pendingSaves = pendingSaves, appliedSaves = appliedSaves,
            deletedVaults = deletedVaults, space = space, storage = storage, noticeKind = noticeKind, lockCut = lockCut,
            noticeToken = noticeToken, removingLine = removingLine,
        )

        fun item(id: String, type: String, at: Long) = ItemSummary(id, "k9-name-$id", type, null, null, false, false, false, updatedAt = at)

        /** Four items in name order; two of them changed at the same time. */
        val FOUR = listOf(item("a", "login", 5), item("b", "note", 9), item("c", "card", 5), item("d", "login", 1))
    }

    private fun assertLabel(press: IphoneRow.Press, p: IphonePlaceholder, what: String) {
        val ph = assertIs<IphoneText.Ph>(press.label, what)
        assertEquals(p, ph.placeholder, what)
        assertEquals(emptyList(), ph.args, what)
        assertEquals(IphonePressStyle.QUIET, press.style, what)
    }

    private fun emptyWords(b: Bed): IphonePlaceholder =
        assertIs<IphoneText.Ph>(assertIs<IphoneRow.Line>(b.all().single { it.id == IphoneVaultRows.EMPTY }).text).placeholder

    /** Attack: the presses out of place, with other words, on an item's page or in the new item's editor. */
    @Test
    fun theSortAndTheKindStandDirectlyAfterTheSearchOnTheListOnly() {
        val b = Bed()
        b.fakeContent().seedNote(FakeVaultContent.PERSONAL_VAULT_ID, "Plans", "k9-body")
        b.seen()
        val ids = b.ids()
        val at = ids.indexOf(IphoneVaultRows.SEARCH)
        assertEquals(listOf(SORT, KIND, IphoneVaultRows.ADD), ids.subList(at + 1, at + 4), "$ids")
        assertLabel(b.press(SORT), IphonePlaceholder.LIST_SORT_NAME, "the sort")
        assertLabel(b.press(KIND), IphonePlaceholder.LIST_ALL_TYPES, "the kind")
        assertTrue(b.press(SORT).enabled && b.press(KIND).enabled, "free: enabled")

        b.screens.actions.openItem(assertNotNull(b.m.contentState.value).items.single().itemId)
        assertNotNull(b.m.itemOnShow.value, "the bed: the page")
        assertTrue(b.ids().none { it == SORT || it.startsWith(KIND) }, "the page: ${b.ids()}")
        b.screens.actions.closeItem()
        b.screens.actions.askAddKinds()
        b.screens.actions.openAddingItem(IphoneItemNewRows.KINDS.first())
        assertNotNull(b.m.addingOnShow(), "the bed: the editor")
        assertTrue(b.ids().none { it == SORT || it.startsWith(KIND) }, "the editor: ${b.ids()}")

        // Busy: not enabled, as the cancel of Add's kinds; the choices too.
        val c = Bed()
        c.tap(KIND)
        val s = c.snapshot()
        val busy = AppSnapshot(s.phase, s.entry, s.locked, s.account, s.instance, s.oldData, true)
        val l = IphoneVaultRows.open(IphoneForm(c.m, null, {}, {}), c.m, "case", { busy }, c.screens.actions) { it }
        assertFalse(c.press(SORT, l).enabled, "busy: the sort")
        for (k in CHOICES) assertFalse(c.press("$KIND.$k", l).enabled, "busy: $k")
        assertFalse(c.press("$KIND.cancel", l).enabled, "busy: the cancel")
        b.crashes.none()
        c.crashes.none()
    }

    /** Attack: the sort does not change, orders the other way, loses the name order of a tie, or keeps its label. */
    @Test
    fun theSortTurnsToTheLastChangeAndBack() {
        val b = Bed()
        b.items(FOUR)
        assertEquals(listOf("a", "b", "c", "d"), b.shown(), "the bed: name order")
        b.tap(SORT)
        assertTrue(b.m.listByRecent)
        assertLabel(b.press(SORT), IphonePlaceholder.LIST_SORT_RECENT, "pressed")
        assertEquals(listOf("b", "a", "c", "d"), b.shown(), "newest first, a tie in name order")
        b.tap(SORT)
        assertFalse(b.m.listByRecent)
        assertLabel(b.press(SORT), IphonePlaceholder.LIST_SORT_NAME, "pressed again")
        assertEquals(listOf("a", "b", "c", "d"), b.shown(), "name order again")
        b.crashes.none()
    }

    /** Attack: the choices out of order or beside the kind press, a choice not applied or left open, a cancel that changes the kind. */
    @Test
    fun theKindIsChosenFromItsChoices() {
        val b = Bed()
        b.items(FOUR)
        b.tap(KIND)
        assertTrue(b.m.listKindsAsked)
        val ids = b.ids()
        val at = ids.indexOf(IphoneVaultRows.SEARCH)
        assertEquals(listOf(SORT) + CHOICES.map { "$KIND.$it" } + "$KIND.cancel" + IphoneVaultRows.ADD, ids.subList(at + 1, at + 8), "$ids")
        assertFalse(KIND in ids, "the kind press gives way")
        for (k in CHOICES) assertLabel(b.press("$KIND.$k"), WORDS.getValue(k), k)
        val cancel = b.press("$KIND.cancel")
        assertEquals(IphonePlaceholder.ITEM_CANCEL, assertIs<IphoneText.Ph>(cancel.label).placeholder)
        assertEquals(IphonePressStyle.QUIET, cancel.style)

        b.tap("$KIND.login")
        assertEquals(listOf("a", "d"), b.shown(), "only logins")
        assertLabel(b.press(KIND), IphonePlaceholder.LIST_LOGINS, "login chosen")
        assertFalse(b.m.listKindsAsked, "the choices close")
        assertTrue(b.ids().none { it.startsWith("$KIND.") }, "${b.ids()}")

        b.tap(KIND)
        b.tap("$KIND.cancel")
        assertFalse(b.m.listKindsAsked)
        assertEquals("login", b.m.listKind, "a cancel keeps the kind")
        assertEquals(listOf("a", "d"), b.shown(), "a cancel keeps the list")
        assertLabel(b.press(KIND), IphonePlaceholder.LIST_LOGINS, "after the cancel")

        b.tap(SORT)
        b.tap(KIND)
        b.tap("$KIND.card")
        assertEquals(listOf("c"), b.shown(), "only cards")
        b.tap(KIND)
        b.tap("$KIND.all")
        assertEquals(listOf("b", "a", "c", "d"), b.shown(), "everything again, by the last change")
        assertLabel(b.press(KIND), IphonePlaceholder.LIST_ALL_TYPES, "all chosen")

        // A choice that is not asked, or not one of the four, changes nothing.
        b.screens.actions.chooseListKind("note")
        assertEquals("all", b.m.listKind, "not asked")
        b.tap(KIND)
        b.screens.actions.chooseListKind("k9-kind")
        assertEquals("all", b.m.listKind, "not a kind")
        b.crashes.none()
    }

    /** Attack: the kind and the search not cut together, or an empty list said as the other one. */
    @Test
    fun theKindAndTheSearchCutTogetherAndTheEmptyLineSaysWhich() {
        val b = Bed()
        assertEquals(IphonePlaceholder.VAULT_EMPTY, emptyWords(b), "the bed: empty")
        b.tap(KIND)
        b.tap("$KIND.note")
        assertEquals(IphonePlaceholder.VAULT_EMPTY, emptyWords(b), "an empty vault, a kind chosen")

        val f = b.fakeContent()
        f.seedLogin(FakeVaultContent.PERSONAL_VAULT_ID, "Train", "k9-user", "k9-unseen-word", "https://train.example")
        f.seedCard(FakeVaultContent.PERSONAL_VAULT_ID, "Travel", "4111111111114242", "12", "2031")
        f.seedLogin(FakeVaultContent.PERSONAL_VAULT_ID, "Bank", "k9-user-two", "k9-unseen-word", "https://bank.example")
        b.seen()
        assertEquals(IphonePlaceholder.VAULT_NO_MATCH, emptyWords(b), "a kind that leaves nothing")
        assertFalse(IphoneVaultRows.ITEMS in b.ids())

        b.tap(KIND)
        b.tap("$KIND.login")
        b.screens.typed(IphoneVaultRows.SEARCH, "Tra")
        val names = assertNotNull(b.m.contentState.value).items.associate { it.itemId to it.name }
        assertEquals(listOf("Train"), b.shown().map { names[it] }, "a login matching the search")
        b.tap(KIND)
        b.tap("$KIND.note")
        assertEquals(IphonePlaceholder.VAULT_NO_MATCH, emptyWords(b), "searched and cut to nothing")
        b.crashes.none()
    }

    /** Attack: a sort, a kind or open choices of one opening still in force in the next. */
    @Test
    fun anUnlockStartsByNameWithAllKindsAndTheChoicesClosed() {
        val b = Bed()
        b.items(FOUR)
        b.tap(SORT)
        b.tap(KIND)
        b.tap("$KIND.card")
        b.tap(KIND)
        assertTrue(b.m.listByRecent && b.m.listKindsAsked && b.m.listKind == "card", "the bed: all three changed")
        b.press(IphoneVaultRows.LOCK).tap.press(emptyMap())
        b.seen()
        assertTrue(b.snapshot().phase != AppPhase.UNLOCKED, "the bed: locked")
        assertFalse(b.m.listByRecent || b.m.listKindsAsked, "locked: let go")
        assertEquals("all", b.m.listKind, "locked: let go")
        b.unlock()
        assertFalse(b.m.listByRecent, "by name")
        assertEquals("all", b.m.listKind, "all kinds")
        assertFalse(b.m.listKindsAsked, "the choices closed")
        assertLabel(b.press(SORT), IphonePlaceholder.LIST_SORT_NAME, "after the unlock")
        assertLabel(b.press(KIND), IphonePlaceholder.LIST_ALL_TYPES, "after the unlock")

        val c = Bed()
        c.items(FOUR)
        c.tap(SORT)
        c.tap(KIND)
        c.tap("$KIND.card")
        c.tap(KIND)
        assertTrue(c.m.listKind == "card" && c.m.listKindsAsked, "the bed: a kind in force, the choices asked")
        c.m.close()
        assertFalse(c.m.listByRecent || c.m.listKindsAsked, "closed: let go")
        assertEquals("all", c.m.listKind, "closed: the kind let go")
        b.crashes.none()
        c.crashes.none()
    }

    /** Attack: the kind's choices and Add's kinds stand together. */
    @Test
    fun oneSetOfChoicesStandsAtATime() {
        val b = Bed()
        b.tap(IphoneVaultRows.ADD)
        assertTrue(b.m.addKindsAsked, "the bed: Add's kinds")
        b.tap(KIND)
        assertTrue(b.m.listKindsAsked)
        assertFalse(b.m.addKindsAsked, "asking the kinds closes Add's")
        assertTrue(IphoneVaultRows.ADD in b.ids() && IphoneVaultRows.ADD_CANCEL !in b.ids(), "${b.ids()}")
        b.tap(IphoneVaultRows.ADD)
        assertTrue(b.m.addKindsAsked)
        assertFalse(b.m.listKindsAsked, "Add's ask closes the kind's choices")
        assertTrue(KIND in b.ids() && "$KIND.cancel" !in b.ids(), "${b.ids()}")
        b.crashes.none()
    }

    /** Attack: the kind's choices asked, an entry tapped, the page closed: the choices still standing, the kind unsaid. */
    @Test
    fun anOpenedItemClosesTheKindsChoicesAndTheKindStaysInForce() {
        val b = Bed()
        b.fakeContent().seedLogin(FakeVaultContent.PERSONAL_VAULT_ID, "Bank", "k9-user", "k9-word", "https://bank.example")
        b.fakeContent().seedNote(FakeVaultContent.PERSONAL_VAULT_ID, "Plans", "k9-body")
        b.seen()
        b.tap(KIND)
        b.tap("$KIND.login")
        b.tap(KIND)
        assertTrue(b.m.listKindsAsked, "the bed: the choices asked")
        val before = b.shown()
        assertEquals(1, before.size, "the bed: cut to logins")
        val entry = b.all().filterIsInstance<IphoneRow.Many>().single { it.id == IphoneVaultRows.ITEMS }.entries.single()
        entry.tap.press(emptyMap())
        b.seen()
        assertNotNull(b.m.itemOnShow.value, "the bed: the page stands")
        b.screens.actions.closeItem()
        b.seen()
        assertNull(b.m.itemOnShow.value, "the bed: the page closed")
        assertFalse(b.m.listKindsAsked, "the choices closed")
        assertEquals("login", b.m.listKind, "the kind stays in force")
        assertLabel(b.press(KIND), IphonePlaceholder.LIST_LOGINS, "the press of the kind with its label")
        assertTrue(b.ids().none { it.startsWith("$KIND.") }, "${b.ids()}")
        assertEquals(before, b.shown(), "the list is cut as before")
        b.crashes.none()
    }

    /** Attack: an id twice on a list, a scene that builds no list, or a new call missing from the fault table. */
    @Test
    fun noIdTwiceEverySceneBuildsAndTheFaultTableHoldsTheCalls() {
        val b = Bed()
        b.items(FOUR)
        val lists = ArrayList<List<String>>()
        lists += b.ids()
        b.tap(KIND)
        lists += b.ids()
        b.tap(SORT)
        lists += b.ids()
        b.tap(IphoneVaultRows.ADD)
        lists += b.ids()
        for (ids in lists) assertEquals(ids.size, ids.toSet().size, "no id twice: $ids")

        for (scene in FakeScene.entries) {
            val c = Bed(scene)
            val l = c.screens.rows
            assertTrue(l.rows.isNotEmpty(), "$scene: a list")
            assertTrue(c.ids(l).none { it.startsWith("drawFailed") }, "$scene: built")
            assertEquals(c.ids(l).size, c.ids(l).toSet().size, "$scene: no id twice")
        }

        val names = faultRows.map { it.name }.toSet()
        for (call in listOf("toggleListSort", "askListKinds", "chooseListKind", "cancelListKinds")) {
            assertTrue("actions.$call" in names, call)
        }
        b.crashes.none()
    }
}
