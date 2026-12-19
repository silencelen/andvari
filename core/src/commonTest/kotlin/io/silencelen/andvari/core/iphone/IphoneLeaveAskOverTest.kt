package io.silencelen.andvari.core.iphone

import io.silencelen.andvari.core.app.AppApi
import io.silencelen.andvari.core.app.AskAgainApi
import io.silencelen.andvari.core.app.content.FakeVaultContent
import io.silencelen.andvari.core.app.fake.FakeAppApi
import io.silencelen.andvari.core.app.fake.FakeScene
import io.silencelen.andvari.core.client.ItemDoc
import io.silencelen.andvari.core.client.LoginData
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlin.test.fail

/**
 * The item editors' question for leaving, raised by the bar's Cancel after a change was typed, stands over the screen as
 * the system's own question: a top-level ask of the editor's list, over the screen and not a sheet, and the only such ask
 * there, so that the iPhone presents it where the person sees it. Its title, its one body line, its danger yes and its
 * keep stay as they were, both answers enabled. Each test gathers every miss into one message.
 */
class IphoneLeaveAskOverTest {
    /** The fake with its ask, as the existing item's editor is tested; the bed switches the ask off. */
    private class EditApi(val fake: FakeAppApi) : AppApi by fake, AskAgainApi by fake

    /** The fake without its ask, as a new item's editor is tested. */
    private class NewApi(val fake: FakeAppApi) : AppApi by fake

    /** A vault open with one login, whose page opens the item's editor. */
    private class EditBed {
        val crashes = Crashes()
        val clock = HandClock(1_000L)
        val api = EditApi(fake(FakeScene.VAULTS))
        val m: IphoneTrustModel = model(api, crashes, clock.read)
        val screens = IphoneScreens(m, crashes.scope, {})
        val login: String

        init {
            login = content().seed(
                FakeVaultContent.PERSONAL_VAULT_ID,
                ItemDoc(type = "login", name = "Bank", login = LoginData("rowan-k", "k7-held-word", listOf("https://bank.example"))),
            )
            // These cases are of leaving the editor, not of the ask before an edit, so the ask is off.
            api.fake.askOff()
            seen()
        }

        fun content(): FakeVaultContent = assertNotNull(api.fake.fakeContent, "the bed: the vault is open")
        fun seen() = m.onSnapshot(api.snapshot)
        fun top(): List<IphoneRow> = screens.rows.rows
        fun rows(): List<IphoneRow> = ArrayList<IphoneRow>().also { out -> IphoneForm.walk(screens.rows.rows) { out += it } }
        fun row(id: String): IphoneRow = rows().single { it.id == id }

        /** The editor standing now; null for none. */
        fun editor(): IphoneTrustModel.ItemEditor? = m.itemOnShow.value?.editor

        /** The page of [item] opened from the vault's list and its Edit pressed: the root of the editor's ids. */
        fun edit(item: String): String {
            val many = assertIs<IphoneRow.Many>(row(IphoneVaultRows.ITEMS), "the bed: the vault's list")
            many.entries.single { it.id == item }.tap.press(emptyMap())
            assertEquals(item, m.itemOnShow.value?.itemId, "the bed: the page of $item")
            assertIs<IphoneRow.Press>(row("$EDIT$item"), "the bed: the page's Edit").tap.press(emptyMap())
            return "$EDIT${assertNotNull(editor(), "the bed: an editor stands").number}"
        }
    }

    /** A vault open with one note, whose list's New menu opens a new item's editor. */
    private class NewBed {
        val crashes = Crashes()
        val api = NewApi(fake(FakeScene.VAULTS))
        val m: IphoneTrustModel = model(api, crashes, HandClock(1_000L).read)
        val screens = IphoneScreens(m, crashes.scope, {})

        init {
            content().seedNote(FakeVaultContent.PERSONAL_VAULT_ID, "Plans", "k9-note-text")
            seen()
        }

        fun content(): FakeVaultContent = assertNotNull(api.fake.fakeContent, "the bed: the vault is open")
        fun seen() = m.onSnapshot(api.snapshot)
        fun top(): List<IphoneRow> = screens.rows.rows
        fun rows(): List<IphoneRow> = ArrayList<IphoneRow>().also { out -> IphoneForm.walk(screens.rows.rows) { out += it } }
        fun row(id: String): IphoneRow = rows().single { it.id == id }

        /** The kind's press of the bar's New menu: the root of the ids of the editor it opened. */
        fun add(kind: String): String {
            assertIs<IphoneRow.Press>(row("$NEW_MENU.$kind"), "the bed: the New menu's $kind").tap.press(emptyMap())
            return "$NEW${assertNotNull(m.addingItem, "the bed: a new item's editor stands").number}"
        }
    }

    /** Every check of one question: each miss is kept, and all of them are said in one message at the end. */
    private class Misses(val what: String) {
        private val said = ArrayList<String>()
        private var checks = 0

        fun check(ok: Boolean, miss: () -> String) {
            checks++
            if (!ok) said += miss()
        }

        fun end() {
            if (said.isNotEmpty()) fail("$what: ${said.size} of $checks checks missed: ${said.joinToString(" | ")}")
        }
    }

    private companion object {
        const val EDIT = "vault.item.edit."
        const val NEW = "vault.item.new."
        const val NEW_MENU = "vault.new"
    }

    /** The placeholder of [t]; null where it is no placeholder. */
    private fun ph(t: IphoneText?): IphonePlaceholder? = (t as? IphoneText.Ph)?.placeholder

    /**
     * The question of the editor [root] stands over the screen as the system's own question: once in the whole list
     * [all], among its top-level rows [top], an ask that is over and not a sheet with no other such ask beside it at the
     * top level, with its title, its one body line, its danger yes and its keep, both enabled; and nothing escaped.
     */
    private fun standsOver(root: String, top: List<IphoneRow>, all: List<IphoneRow>, crashes: Crashes) {
        val id = "$root.leave.ask"
        val m = Misses(id)
        val atTop = top.filter { it.id == id }
        m.check(atTop.size == 1) { "it stands ${atTop.size} times among the list's top-level rows; wanted once" }
        val everywhere = all.count { it.id == id }
        m.check(everywhere == 1) { "it stands $everywhere times in the whole list; wanted once" }
        val ask = atTop.singleOrNull() as? IphoneRow.Ask
        m.check(ask != null) { "no top-level IphoneRow.Ask to read" }
        if (ask != null) {
            m.check(ask.over) { "over is false, the question drawn in place as a row of the list; wanted true, over the screen as the system's own question" }
            m.check(!ask.sheet) { "sheet is true; wanted false, the system's own question and not a sheet" }
            val others = top.filter { it is IphoneRow.Ask && it.over && !it.sheet && it.id != id }.map { it.id }
            m.check(others.isEmpty()) { "other top-level asks over the screen without a sheet: $others; wanted none" }
            m.check(ph(ask.question) == IphonePlaceholder.ITEM_DISCARD_TITLE) { "the title is ${ph(ask.question)}; wanted ITEM_DISCARD_TITLE" }
            val line = ask.body.singleOrNull() as? IphoneRow.Line
            m.check(ask.body.size == 1 && line != null) { "the body is ${ask.body.map { it.id }}; wanted one Line" }
            m.check(line?.id == "$id.line") { "the body's line is ${line?.id}; wanted $id.line" }
            m.check(ph(line?.text) == IphonePlaceholder.ITEM_DISCARD_BODY) { "the body's line says ${ph(line?.text)}; wanted ITEM_DISCARD_BODY" }
            answer(m, "yes", ask.yes, "$root.leave.yes", IphonePressStyle.DANGER, IphonePlaceholder.ITEM_DISCARD)
            answer(m, "no", ask.no, "$root.leave.keep", IphonePressStyle.SECOND, IphonePlaceholder.ITEM_KEEP_EDITING)
        }
        m.check(crashes.seen.isEmpty()) { "something escaped: ${crashes.seen}" }
        m.end()
    }

    /** One answer of the question: its id, its style, its words and that it is enabled. */
    private fun answer(m: Misses, which: String, p: IphoneRow.Press, id: String, style: IphonePressStyle, words: IphonePlaceholder) {
        m.check(p.id == id) { "the $which is ${p.id}; wanted $id" }
        m.check(p.style == style) { "the $which's style is ${p.style}; wanted $style" }
        m.check(ph(p.label) == words) { "the $which says ${ph(p.label)}; wanted $words" }
        m.check(p.enabled) { "the $which is not enabled; wanted enabled" }
    }

    /** Attack: the item editor's question for leaving drawn in place as the editor's last row, where nothing brings it into sight. */
    @Test
    fun theEditorsLeaveQuestionStandsOverTheScreen() {
        val b = EditBed()
        val root = b.edit(b.login)
        // A change typed into the name, as Swift tells it: the change alone, never the text.
        assertIs<IphoneRow.Input>(b.row("$root.name"), "the bed: the editor's name").changed()
        b.seen()
        assertIs<IphoneRow.Back>(b.row("$root.back"), "the bed: the bar's Cancel").tap.press(emptyMap())
        val editor = assertNotNull(b.editor(), "the bed: Cancel closes nothing")
        assertEquals(root, "$EDIT${editor.number}", "the bed: the same editor stands")
        assertTrue(editor.leaveAsked, "the bed: Cancel after a change raised the question")
        standsOver(root, b.top(), b.rows(), b.crashes)
    }

    /** Attack: a new item's question for leaving drawn in place as the editor's last row, where nothing brings it into sight. */
    @Test
    fun theNewItemsLeaveQuestionStandsOverTheScreen() {
        val b = NewBed()
        val root = b.add("login")
        // A change typed into the name, as Swift tells it: the change alone, never the text.
        assertIs<IphoneRow.Input>(b.row("$root.name"), "the bed: the editor's name").changed()
        b.seen()
        assertIs<IphoneRow.Back>(b.row("$root.back"), "the bed: the bar's Cancel").tap.press(emptyMap())
        val adding = assertNotNull(b.m.addingItem, "the bed: Cancel closes nothing")
        assertEquals(root, "$NEW${adding.number}", "the bed: the same editor stands")
        assertTrue(adding.leaveAsked, "the bed: Cancel after a change raised the question")
        standsOver(root, b.top(), b.rows(), b.crashes)
    }
}
