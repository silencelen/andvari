package io.silencelen.andvari.core.iphone

import io.silencelen.andvari.core.app.content.FakeVaultContent
import io.silencelen.andvari.core.app.fake.FakeScene
import io.silencelen.andvari.core.client.ItemDoc
import io.silencelen.andvari.core.client.LoginData
import java.util.IdentityHashMap
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/** What the presses of an item's secret rows reach: none of them holds the text of a secret that is shown. */
class IphoneItemPressesKeepNoTextTest {
    private class Bed {
        val crashes = Crashes()
        val clock = HandClock()
        val api = fake(FakeScene.VAULTS)
        val m: IphoneTrustModel = model(api, crashes, clock.read)
        val screens = IphoneScreens(m, crashes.scope, { })
        val word = "held-text-7"
        val login: String

        init {
            val f = assertNotNull(api.fakeContent)
            login = f.seedLogin(FakeVaultContent.PERSONAL_VAULT_ID, "Bank", "rowan-k", word, "https://bank.example")
            m.onSnapshot(api.snapshot)
        }

        fun rows(list: IphoneRowList = screens.rows): List<IphoneRow> = ArrayList<IphoneRow>().also { out -> IphoneForm.walk(list.rows) { out += it } }
        fun press(id: String, list: IphoneRowList = screens.rows): IphoneRow.Press = assertIs(rows(list).single { it.id == id }, id)

        fun open(): IphoneRowList {
            val many = assertIs<IphoneRow.Many>(rows().single { it.id == IphoneVaultRows.ITEMS })
            many.entries.single { it.id == login }.tap.press(emptyMap())
            return screens.rows
        }
    }

    /**
     * What a closure reaches, walked by reflection with bounds: the form and the model are not walked (the model holds
     * the item on show by design), and an item on show is a hit when it holds a shown text; one that holds none is walked
     * as any other object, so the mark of a copy it holds is looked at too.
     */
    private fun keeps(root: Any?, word: String): String? {
        val seen = IdentityHashMap<Any, Boolean>()
        fun walk(o: Any?, depth: Int, path: String): String? {
            if (o == null || depth > 8 || seen.size > 5_000) return null
            if (o is String) return if (o == word) "$path (the text)" else null
            if (o is IphoneTrustModel.ItemOnShow && o.shown.isNotEmpty()) return "$path (an item on show holding ${o.shown.keys})"
            if (o is IphoneForm || o is IphoneTrustModel || o is Number || o is Boolean || o is Enum<*>) return null
            if (seen.put(o, true) != null) return null
            if (o is Map<*, *>) { for ((k, v) in o) { walk(k, depth + 1, "$path[k]")?.let { return it }; walk(v, depth + 1, "$path[v]")?.let { return it } }; return null }
            if (o is Collection<*>) { for (e in o) walk(e, depth + 1, "$path[e]")?.let { return it }; return null }
            if (o.javaClass.name.startsWith("java.")) return null
            var c: Class<*>? = o.javaClass
            while (c != null && c != Any::class.java) {
                for (fl in c.declaredFields) {
                    if (java.lang.reflect.Modifier.isStatic(fl.modifiers) || !fl.trySetAccessible()) continue
                    walk(fl.get(o), depth + 1, "$path.${fl.name}")?.let { return it }
                }
                c = c.superclass
            }
            return null
        }
        return walk(root, 0, "root")
    }

    @Test
    fun withAValueShownTheHidePressAndTheCopyPressKeepNoText() {
        val b = Bed()
        val f = IphoneItemRows.PASSWORD_ROW
        b.press("$f.show.${b.login}", b.open()).tap.press(emptyMap())
        val shown = b.screens.rows
        val hide = b.press("$f.hide.${b.login}", shown).tap
        val copy = b.press("$f.copy.${b.login}", shown).tap
        assertEquals(null, keeps(hide.action, b.word), "the hide press keeps no text")
        assertEquals(null, keeps(copy.makeClip, b.word), "the copy press keeps no text")
    }

    @Test
    fun withAValueHiddenTheShowPressAndTheCopyPressKeepNoText() {
        val b = Bed()
        val f = IphoneItemRows.PASSWORD_ROW
        val hidden = b.open()
        val show = b.press("$f.show.${b.login}", hidden).tap
        val copy = b.press("$f.copy.${b.login}", hidden).tap
        assertEquals(null, keeps(show.action, b.word), "the show press keeps no text")
        assertEquals(null, keeps(copy.makeClip, b.word), "the copy press keeps no text")
        // A copy changes nothing but its own sign: the item on show then holds the press's mark and no copied text.
        assertEquals(b.word, assertNotNull(copy.clip(), "the bed: a clip").text)
        val held = assertNotNull(b.m.itemOnShow.value, "the item on show")
        assertEquals("$f.copy", held.copied, "the press's mark")
        assertEquals(null, keeps(held, b.word), "the item on show keeps no copied text")
        assertEquals(null, keeps(copy.makeClip, b.word), "after the copy the press keeps no text")
        for ((part, flow) in watchedOf(b.m)) assertFalse(flow.value.toString().contains(b.word), "$part holds no copied text")
    }

    @Test
    fun afterACopyOfAPlainFieldAndOfTheCodeTheItemOnShowKeepsNoCopiedText() {
        val b = Bed()
        val coded = assertNotNull(b.api.fakeContent).seed(
            FakeVaultContent.PERSONAL_VAULT_ID,
            ItemDoc(type = "login", name = "Mail", login = LoginData("rowan-c", "held-text-8", listOf("https://mail.example"), "otpauth://totp/x?secret=JBSWY3DPEHPK3PXP")),
        )
        b.m.onSnapshot(b.api.snapshot)
        val many = assertIs<IphoneRow.Many>(b.rows().single { it.id == IphoneVaultRows.ITEMS })
        many.entries.single { it.id == coded }.tap.press(emptyMap())
        assertEquals(coded, b.m.itemOnShow.value?.itemId, "the bed: the page with a code")
        val copied = ArrayList<String>()
        for (mark in listOf("vault.item.username.copy", "vault.item.code.copy")) {
            val clip = assertNotNull(b.press("$mark.$coded").tap.clip(), "$mark: the bed: a clip")
            assertTrue(clip.text.isNotEmpty(), "$mark: the bed: a copied text")
            copied += clip.text
            val held = assertNotNull(b.m.itemOnShow.value, "$mark: the item on show")
            assertEquals(mark, held.copied, "$mark: the press's mark")
            for (text in copied) assertEquals(null, keeps(held, text), "$mark: the item on show keeps no copied text")
        }
        b.crashes.none()
    }

    /** The walker's own bed: it finds a text that a closure does hold. */
    @Test
    fun theWalkerFindsAHeldText() {
        val held = listOf("held-text-7")
        val closure = { held.size }
        assertFalse(keeps(closure, "held-text-7") == null)
        assertTrue(keeps({ 1 }, "held-text-7") == null)
    }
}
