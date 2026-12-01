package io.silencelen.andvari.core.iphone

import io.silencelen.andvari.core.app.ActionResult
import io.silencelen.andvari.core.app.AppApi
import io.silencelen.andvari.core.app.content.FakeVaultContent
import io.silencelen.andvari.core.app.content.VaultContent
import io.silencelen.andvari.core.app.fake.FakeAppApi
import io.silencelen.andvari.core.app.fake.FakeScene
import io.silencelen.andvari.core.client.ItemDoc
import io.silencelen.andvari.core.client.LoginData
import io.silencelen.andvari.core.client.items.ItemFailure
import kotlinx.coroutines.CompletableDeferred
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Attack: where a late delete answer lands, and whether the running mark always goes. */
class IphoneItemDeleteAnswerPlaceTest {
    private class Holding(val fake: FakeAppApi) : AppApi by fake {
        val deletes = ArrayList<String>()
        var holding = false
        private var gate: CompletableDeferred<Unit>? = null
        private var handed: Content? = null

        fun release() {
            val g = assertNotNull(gate, "the bed: a delete is held")
            gate = null
            g.complete(Unit)
        }

        inner class Content(val inner: VaultContent) : VaultContent by inner {
            override suspend fun deleteItem(itemId: String): ActionResult {
                deletes += itemId
                if (holding) CompletableDeferred<Unit>().also { gate = it }.await()
                return inner.deleteItem(itemId)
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
        val clock = HandClock(1_000L)
        val api = Holding(fake(FakeScene.VAULTS))
        val m: IphoneTrustModel = model(api, crashes, clock.read)
        val screens = IphoneScreens(m, crashes.scope, {})
        val actions = IphoneActions(m)
        var first = ""
        var second = ""

        init {
            val f = fake()
            val v = FakeVaultContent.PERSONAL_VAULT_ID
            first = f.seed(v, ItemDoc(type = "login", name = "Bank", login = LoginData("rowan-k", "k7-held-word", listOf("https://bank.example"))))
            second = f.seed(v, ItemDoc(type = "login", name = "Mail", login = LoginData("rowan-m", "k7-other-word", listOf("https://mail.example"))))
            seen()
        }

        fun fake(): FakeVaultContent = assertNotNull(api.fake.fakeContent, "the bed: the vault is open")
        fun seen() = m.onSnapshot(api.snapshot)
        fun rows(): List<IphoneRow> = ArrayList<IphoneRow>().also { out -> IphoneForm.walk(screens.rows.rows) { out += it } }
        fun ids(): List<String> = rows().map { it.id }
        fun row(id: String): IphoneRow = rows().single { it.id == id }
        fun open(id: String) {
            val many = assertIs<IphoneRow.Many>(row(IphoneVaultRows.ITEMS))
            many.entries.single { it.id == id }.tap.press(emptyMap())
            assertEquals(id, m.itemOnShow.value?.itemId, "the bed: the page of $id")
        }
        fun back() {
            assertIs<IphoneRow.Back>(row(IphoneItemRows.BACK)).tap.press(emptyMap())
            assertNull(m.itemOnShow.value, "the bed: back")
        }
        fun ask(item: String) {
            assertIs<IphoneRow.Press>(row("vault.item.delete.$item")).tap.press(emptyMap())
            assertNotNull(rows().singleOrNull { it.id == "vault.item.delete.ask" }, "the bed: the question stands on $item")
        }
        fun yesNow(answers: MutableList<ActionResult?>) {
            val page = assertNotNull(m.itemOnShow.value)
            actions.deleteItem(page.itemId, page.opening) { answers += it }
        }
    }

    /** A held failing delete of the first; back; the second opened; the answer comes: the second's page is untouched. */
    @Test
    fun aFailedAnswerAfterAnotherItemWasOpenedLeavesThatPageAlone() {
        val b = Bed()
        b.open(b.first)
        b.ask(b.first)
        b.api.holding = true
        b.fake().failNextWith(ItemFailure.Refused("forbidden", 403))
        val answers = ArrayList<ActionResult?>()
        b.yesNow(answers)
        b.back()
        b.open(b.second)
        val before = b.ids()
        b.api.holding = false
        b.api.release()
        assertEquals(b.second, b.m.itemOnShow.value?.itemId, "another item on show, a failure: the second stays on show")
        assertNull(b.m.itemOnShow.value?.deleteSaid, "another item on show, a failure: no message held on the second")
        assertEquals(before, b.ids(), "another item on show, a failure: the second's page unchanged")
        assertNull(b.m.saidOn(b.api.snapshot), "another item on show, a failure: nothing said")
        // The mark went: the second may be deleted now, once.
        b.ask(b.second)
        b.yesNow(ArrayList())
        assertEquals(listOf(b.first, b.second), b.api.deletes, "another item on show, a failure: one each")
        assertNull(b.m.itemOnShow.value, "another item on show, a failure: the second's page goes")
        assertNull(b.fake().itemDetail(b.second), "another item on show, a failure: second deleted")
        assertNotNull(b.fake().itemDetail(b.first), "another item on show, a failure: first stands")
        b.crashes.none()
    }

    /** A held done delete of the first; back; the second opened; the answer comes: the second's page stays. */
    @Test
    fun aDoneAnswerAfterAnotherItemWasOpenedLeavesThatPageOnShow() {
        val b = Bed()
        b.open(b.first)
        b.ask(b.first)
        b.api.holding = true
        b.yesNow(ArrayList())
        b.back()
        b.open(b.second)
        b.api.holding = false
        b.api.release()
        assertEquals(b.second, b.m.itemOnShow.value?.itemId, "another item on show, done: the second stays on show")
        assertNull(b.fake().itemDetail(b.first), "another item on show, done: first deleted")
        assertNotNull(b.fake().itemDetail(b.second), "another item on show, done: second stands")
        assertEquals(listOf(b.first), b.api.deletes)
        b.crashes.none()
    }

    /** A held failing delete; the same item opened again (a new page); the answer comes: no message there, the mark goes. */
    @Test
    fun aFailedAnswerOnTheSameItemOpenedAgainSaysNothingThere() {
        val b = Bed()
        b.open(b.first)
        b.ask(b.first)
        b.api.holding = true
        b.fake().failNextWith(ItemFailure.Refused("forbidden", 403))
        b.yesNow(ArrayList())
        b.back()
        b.open(b.first)
        // While the first delete runs, the new page cannot ask.
        b.actions.askDeleteItem(b.first)
        assertTrue(b.m.itemOnShow.value?.deleteAsked != true, "the same item opened again: no question while a delete runs")
        b.api.holding = false
        b.api.release()
        assertNull(b.m.itemOnShow.value?.deleteSaid, "the same item opened again: no message on the new page")
        assertNull(b.m.saidOn(b.api.snapshot), "the same item opened again: nothing said")
        b.ask(b.first)
        b.yesNow(ArrayList())
        assertEquals(listOf(b.first, b.first), b.api.deletes, "the same item opened again: the retry asked once")
        assertNull(b.fake().itemDetail(b.first), "the same item opened again: deleted at the retry")
        b.crashes.none()
    }

    /** The question closed while its delete runs (the app went away): a kept yes does nothing; the failure still lands. */
    @Test
    fun aQuestionClosedWhileItsDeleteRunsLaunchesNothingMore() {
        val b = Bed()
        b.open(b.first)
        b.ask(b.first)
        b.api.holding = true
        b.fake().failNextWith(ItemFailure.Refused("forbidden", 403))
        val kept = assertIs<IphoneRow.Ask>(b.row("vault.item.delete.ask")).yes
        b.yesNow(ArrayList())
        b.m.wentAway()
        b.seen()
        b.m.returnedToForeground()
        b.seen()
        if (b.m.itemOnShow.value != null) {
            assertTrue(b.m.itemOnShow.value?.deleteAsked != true, "the question closed while running: question closed")
            kept.tap.press(emptyMap())
            val again = ArrayList<ActionResult?>()
            b.yesNow(again)
            assertEquals(listOf<ActionResult?>(null), again, "the question closed while running: nothing launched")
        }
        b.api.holding = false
        b.api.release()
        assertEquals(listOf(b.first), b.api.deletes, "the question closed while running: once")
        if (b.m.itemOnShow.value != null) {
            assertNotNull(b.m.itemOnShow.value?.deleteSaid, "the question closed while running: the engine's message held")
            b.ask(b.first)
        }
        b.crashes.none()
    }
}
