package io.silencelen.andvari.core.iphone

import io.silencelen.andvari.core.app.AppApi
import io.silencelen.andvari.core.app.AppPhase
import io.silencelen.andvari.core.app.ConnectResult
import io.silencelen.andvari.core.app.CopyKey
import io.silencelen.andvari.core.app.LinksApi
import io.silencelen.andvari.core.app.OpenedInvite
import io.silencelen.andvari.core.app.PayloadSource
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

/** The question for the person's own name that Connect on an opened link's page opens, drawn over the screen. */
class IphoneLinkNameAskTest {
    /** The engine's links, counting the connects asked. */
    private class Counted(val inner: LinksApi) : LinksApi by inner {
        var connects = 0

        override suspend fun connect(prompt: OpenedInvite.Connect): ConnectResult {
            connects++
            return inner.connect(prompt)
        }
    }

    private class Api(val fake: FakeAppApi) : AppApi by fake {
        val counted = Counted(fake.links)
        override val links: LinksApi get() = counted
    }

    private class Bed(scene: FakeScene) {
        val crashes = Crashes()
        val api = Api(fake(scene))
        val m = model(api, crashes)
        val screens = IphoneScreens(m, crashes.scope, {})

        init {
            seen()
        }

        fun seen() = m.onSnapshot(api.snapshot)
        fun all(): List<IphoneRow> = ArrayList<IphoneRow>().also { out -> IphoneForm.walk(screens.rows.rows) { out += it } }
        fun top(): List<String> = screens.rows.rows.map { it.id }
        fun page(): List<String> = all().map { it.id }.filter { it.startsWith(IphoneOpenedRows.ROOT) }
        fun press(id: String): IphoneRow.Press = assertIs<IphoneRow.Press>(all().single { it.id == id }, id)
        fun ask(): IphoneRow.Ask = assertIs<IphoneRow.Ask>(all().single { it.id == IphoneNameAskRows.ASK })
        fun tap(id: String) {
            press(id).tap.press(emptyMap())
            seen()
        }

        /** The name typed into the field, then the press that gives it. */
        fun give(name: String) {
            all()
            screens.typed(IphoneNameAskRows.FIELD, name)
            press(IphoneNameAskRows.GIVE).tap.press(mapOf(IphoneNameAskRows.FIELD to name))
            seen()
        }

        fun opened(): OpenedInvite? = api.snapshot.account?.opened

        /** This phone keeps no name for the account. */
        fun noName() {
            assertNotNull(api.fake.session).account.nameHere = null
            assertNull(api.links.ownName(), "the bed: no name")
        }

        fun nameKept(): String? = api.links.ownName()

        fun openConnect(from: String) {
            val script = api.fake.script
            val engine = api.fake.links
            val invite = script.connectInvite(script.publicInstance, from)
            m.run({ engine.openInvite(invite, PayloadSource.SCANNED) })
            seen()
        }

        fun lock() {
            screens.actions.lock()
            seen()
        }

        fun unlock() {
            m.run({ unlock(assertNotNull(snapshot.locked), FakeScenes.PASSWORD) })
            seen()
        }
    }

    private fun Bed.askOpen(): NameAsk {
        tap(IphoneOpenedRows.CONNECT)
        return assertNotNull(m.nameAsk.value, "the question is open")
    }

    @Test
    fun connectWithNoNameAsksForItFirst() {
        val b = Bed(FakeScene.OPENED_CONNECT)
        b.noName()
        val pageBefore = b.page()
        assertTrue(b.top().none { it.startsWith(IphoneNameAskRows.ASK) }, "no question yet")
        b.askOpen()
        assertEquals(0, b.api.counted.connects, "the engine is asked nothing yet")
        val ask = b.ask()
        assertTrue(ask.over, "drawn over the screen")
        assertEquals(IphoneText.of(CopyKey.LINK_NAME_NEEDED).shown(), ask.question.shown())
        val field = assertIs<IphoneRow.Input>(ask.body.single { it.id == IphoneNameAskRows.FIELD })
        assertEquals(IphoneInputKind.NAME, field.kind)
        assertTrue(field.echo)
        assertFalse(field.kind.secret)
        assertEquals(IphoneNameAskRows.GIVE, ask.yes.id)
        assertEquals(IphoneNameAskRows.CANCEL, ask.no.id)
        assertEquals(IphoneSentences.key(CopyKey.CANCEL).shown(), ask.no.label.shown())
        assertEquals(IphoneSentences.placeholder(IphonePlaceholder.CONTINUE).shown(), ask.yes.label.shown())
        assertFalse(ask.yes.enabled, "off while the field is empty")
        assertTrue(ask.no.enabled)
        // In front of the page: the question comes before the page's rows.
        val top = b.top()
        assertTrue(top.indexOf(IphoneNameAskRows.ASK) in 0 until top.indexOfFirst { it.startsWith(IphoneOpenedRows.ROOT) }, "$top")
        assertEquals(pageBefore, b.page(), "the page stands under it")
        // Cancel: nothing runs, and the page stands as before.
        b.tap(IphoneNameAskRows.CANCEL)
        assertNull(b.m.nameAsk.value)
        assertTrue(b.all().none { it.id.startsWith(IphoneNameAskRows.ASK) })
        assertEquals(pageBefore, b.page())
        assertEquals(0, b.api.counted.connects)
        assertNull(b.nameKept())
        // Asked again, a name given runs the connect once.
        b.askOpen()
        b.all()
        b.screens.typed(IphoneNameAskRows.FIELD, "Ada")
        val give = b.press(IphoneNameAskRows.GIVE)
        assertTrue(give.enabled, "on once a name is typed")
        give.tap.press(mapOf(IphoneNameAskRows.FIELD to "Ada"))
        b.seen()
        assertEquals(1, b.api.counted.connects, "connected once")
        assertIs<OpenedInvite.Connected>(b.opened())
        assertNull(b.m.nameAsk.value)
        give.tap.press(mapOf(IphoneNameAskRows.FIELD to "Ada"))
        b.seen()
        assertEquals(1, b.api.counted.connects, "a kept press runs nothing more")
        b.crashes.none()
    }

    @Test
    fun aRefusedNameKeepsTheQuestionWithTheRefusal() {
        val b = Bed(FakeScene.OPENED_CONNECT)
        b.noName()
        b.askOpen()
        assertTrue(b.all().none { it.id == IphoneNameAskRows.REFUSED }, "no refusal yet")
        b.give(" Ada")
        val held = assertNotNull(b.m.nameAsk.value, "the question stays")
        assertEquals(CopyKey.LINK_NAME_NOT_A_NAME, held.refused)
        assertEquals(" Ada", held.typed, "the field as the model holds it")
        val refused = assertIs<IphoneRow.Line>(b.ask().body.single { it.id == IphoneNameAskRows.REFUSED })
        assertEquals(IphoneLineLook.ERROR, refused.look)
        assertEquals(IphoneText.of(CopyKey.LINK_NAME_NOT_A_NAME).shown(), refused.text.shown())
        assertTrue(b.ask().body.any { it.id == IphoneNameAskRows.FIELD })
        assertEquals(0, b.api.counted.connects)
        assertNull(b.nameKept())
        b.give("Ada")
        assertEquals(1, b.api.counted.connects, "a second giving works")
        assertIs<OpenedInvite.Connected>(b.opened())
        assertNull(b.m.nameAsk.value)
        b.crashes.none()
    }

    @Test
    fun theQuestionEndsWithItsPage() {
        val ends: List<Pair<String, (Bed) -> Unit>> = listOf(
            "the way out" to { b -> b.tap(IphoneOpenedRows.OUT) },
            "a lock" to { b ->
                b.lock()
                assertEquals(AppPhase.LOCKED, b.api.snapshot.phase)
                b.unlock()
            },
            "another link" to { b -> b.openConnect("Eve") },
        )
        for ((what, end) in ends) {
            val b = Bed(FakeScene.VAULTS)
            b.openConnect("Eve")
            val first = assertIs<OpenedInvite.Connect>(b.opened(), what)
            b.noName()
            val ask = b.askOpen()
            b.all()
            b.screens.typed(IphoneNameAskRows.FIELD, "Ada")
            val give = b.press(IphoneNameAskRows.GIVE)
            end(b)
            assertNull(b.m.nameAsk.value, "$what: the question is closed")
            assertTrue(b.all().none { it.id.startsWith(IphoneNameAskRows.ASK) }, what)
            assertFalse(b.opened() === first, "$what: the link is not on show")
            give.tap.press(mapOf(IphoneNameAskRows.FIELD to "Ada"))
            b.seen()
            b.screens.actions.giveOwnName(ask, "Ada")
            b.seen()
            assertEquals(0, b.api.counted.connects, "$what: nothing connects")
            assertNull(b.nameKept(), "$what: no name is kept")
            assertNull(b.m.nameAsk.value, what)
            b.crashes.none()
        }
    }

    @Test
    fun theTypedNameStandsInNoIdAndNoLine() {
        val typed = "Qx" + Char(0x0416).toString().repeat(6)
        val b = Bed(FakeScene.OPENED_CONNECT)
        b.noName()
        b.askOpen()
        b.all()
        b.screens.typed(IphoneNameAskRows.FIELD, typed)
        fun nowhere(at: String) {
            for (r in b.all()) {
                assertFalse(typed in r.id, "$at: ${r.id}")
                val text = when (r) {
                    is IphoneRow.Line -> r.text.shown()
                    is IphoneRow.Press -> r.label.shown()
                    is IphoneRow.Ask -> r.question.shown()
                    is IphoneRow.Input -> r.label.shown()
                    else -> ""
                }
                assertFalse(typed.trim() in text, "$at: ${r.id}")
            }
            assertFalse(b.m.said.value?.let { IphoneSentences.said(it)?.shown() }?.contains(typed.trim()) == true, at)
        }
        nowhere("typed")
        // Refused, with what was typed held by the model for the field only.
        b.give(" $typed")
        assertNotNull(b.m.nameAsk.value?.refused, "the bed: refused")
        nowhere("refused")
        b.tap(IphoneNameAskRows.CANCEL)
        nowhere("ended")
        assertNull(b.m.nameAsk.value)
        assertTrue(b.screens.form.keptTexts.values.none { typed in it }, "the form keeps nothing of it")
        assertTrue(b.screens.form.keptTexts.keys.none { it.startsWith(IphoneNameAskRows.ASK) })
        assertEquals(0, b.api.counted.connects)
        b.crashes.none()
    }
}
