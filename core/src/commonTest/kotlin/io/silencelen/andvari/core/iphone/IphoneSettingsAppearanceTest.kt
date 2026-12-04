package io.silencelen.andvari.core.iphone

import io.silencelen.andvari.core.app.fake.FakeScene
import kotlinx.coroutines.launch
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

/**
 * Settings' part Appearance: the device's own choice of Auto, Light or Dark, read from the phone at each drawing and
 * handed straight back to the phone at a press, never to the engine or the account.
 */
class IphoneSettingsAppearanceTest {
    /** The phone's store of the choice: what it keeps, every write it took, and a read or a write that throws. */
    private class Store(var kept: String?) {
        val written = ArrayList<String>()
        var readThrows = false
        var writeThrows = false

        fun read(): String? {
            if (readThrows) throw IllegalStateException("the store cannot be read")
            return kept
        }

        fun write(value: String) {
            if (writeThrows) throw IllegalStateException("the store cannot be written")
            written += value
            kept = value
        }
    }

    /** The open vault over the engine's fake with Settings on show, the model reading and writing [store]. */
    private class Bed(kept: String?) {
        val crashes = Crashes()
        val store = Store(kept)
        val api = FaultyEngine(fake(FakeScene.VAULTS))
        val m = model(api, crashes, keptAppearance = { store.read() }, keepAppearance = { store.write(it) })
        val screens = IphoneScreens(m, crashes.scope, {})

        /** Every line said above the screen, in the order it was said. */
        val faultsSaid = ArrayList<WentWrong>()

        init {
            crashes.scope.launch { m.wentWrong.collect { if (it != null) faultsSaid += it } }
            seen()
        }

        fun seen() = m.onSnapshot(api.snapshot)
        fun all(): List<IphoneRow> = ArrayList<IphoneRow>().also { out -> IphoneForm.walk(screens.rows.rows) { out += it } }
        fun ids(): List<String> = all().map { it.id }.filter { !it.startsWith("frame.") }
        fun pick(id: String): IphoneRow.Pick = assertIs<IphoneRow.Pick>(all().single { it.id == id }, id)

        fun open() {
            assertIs<IphoneRow.Press>(all().single { it.id == SETTINGS }, SETTINGS).tap.press(emptyMap())
            seen()
            assertTrue(m.settingsOnShow(), "the bed: Settings on show")
        }

        fun press(id: String) {
            pick(id).tap.press(emptyMap())
            seen()
        }

        /** The one choice drawn marked; fails where none or more than one is. */
        fun marked(): String {
            val marks = CHOICES.filter { pick(it).chosen }
            assertEquals(1, marks.size, "exactly one marked: $marks")
            return marks.single()
        }
    }

    private companion object {
        const val SETTINGS = "vault.settings"
        const val TITLE = "vault.settings.appearance.title"
        const val LINE = "vault.settings.appearance.line"
        const val AUTO = "vault.settings.appearance.auto"
        const val LIGHT = "vault.settings.appearance.light"
        const val DARK = "vault.settings.appearance.dark"
        val CHOICES = listOf(AUTO, LIGHT, DARK)
        val PART = listOf(TITLE, LINE) + CHOICES
        const val SERVER_LAST = "vault.settings.server.forget.forget"
        const val POLICY_FIRST = "vault.settings.policy.0"

        /** The values the phone keeps for each choice, as its earlier screens keep them. */
        val KEPT = mapOf(AUTO to "system", LIGHT to "light", DARK to "dark")
    }

    private fun ph(text: IphoneText?, what: String): IphonePlaceholder = assertIs<IphoneText.Ph>(text, what).placeholder

    /** Attack: a row missing, out of order or in another look; two choices marked, or none, or the wrong one. */
    @Test
    fun thePartDrawsItsFiveRowsAndMarksTheKeptChoice() {
        for ((id, kept) in KEPT) {
            val b = Bed(kept)
            b.open()
            val ids = b.ids()
            val at = ids.indexOf(TITLE)
            assertTrue(at >= 0, "$kept: the title: $ids")
            assertEquals(PART, ids.subList(at, at + PART.size), "$kept: the rows in order")
            PART.forEach { p -> assertEquals(1, ids.count { it == p }, "$kept: $p once") }

            val title = assertIs<IphoneRow.Title>(b.all().single { it.id == TITLE })
            assertEquals(IphonePlaceholder.APPEARANCE, ph(title.text, "title"))
            assertTrue(title.small, "$kept: a section's title")
            val line = assertIs<IphoneRow.Line>(b.all().single { it.id == LINE })
            assertEquals(IphonePlaceholder.APPEARANCE_LINE, ph(line.text, "line"))
            assertEquals(IphoneLineLook.QUIET, line.look)
            val words = mapOf(AUTO to IphonePlaceholder.APPEARANCE_AUTO, LIGHT to IphonePlaceholder.APPEARANCE_LIGHT, DARK to IphonePlaceholder.APPEARANCE_DARK)
            for (c in CHOICES) {
                val p = b.pick(c)
                assertEquals(words.getValue(c), ph(p.label, c))
                assertNull(p.detail, "$c: no second line")
                assertTrue(p.enabled, "$c: enabled")
            }
            assertEquals(id, b.marked(), "$kept: its own choice marked")
            assertEquals(emptyList(), b.store.written, "$kept: drawing writes nothing")
            assertTrue(b.faultsSaid.isEmpty(), "$kept: nothing said")
            b.crashes.none()
        }
    }

    /** Attack: a missing, empty or unknown kept value leaving no mark, or marking another choice than Auto. */
    @Test
    fun anUnknownOrMissingKeptValueMarksAuto() {
        for (kept in listOf(null, "", "Light", "DARK", "auto", "sepia", " light")) {
            val b = Bed(kept)
            b.open()
            assertEquals(AUTO, b.marked(), "kept <$kept>")
            assertEquals(emptyList(), b.store.written, "kept <$kept>: nothing written")
            assertTrue(b.faultsSaid.isEmpty(), "kept <$kept>: nothing said")
            b.crashes.none()
        }
    }

    /** Attack: a press that writes on every drawing, writes another value, writes the chosen value again, or leaves the old mark. */
    @Test
    fun aPressWritesOnceAndTheNextDrawingMarksIt() {
        val b = Bed("system")
        b.open()
        b.press(LIGHT)
        assertEquals(listOf("light"), b.store.written, "one write, Light's value")
        assertEquals(LIGHT, b.marked(), "the next drawing marks Light")
        repeat(3) { b.all() }
        assertEquals(listOf("light"), b.store.written, "drawing again writes nothing")

        b.press(LIGHT)
        assertEquals(listOf("light"), b.store.written, "the chosen one again writes nothing")
        assertEquals(LIGHT, b.marked())

        b.press(DARK)
        b.press(AUTO)
        assertEquals(listOf("light", "dark", "system"), b.store.written, "each press its own value, once")
        assertEquals(AUTO, b.marked())
        assertTrue(b.faultsSaid.isEmpty(), "nothing said")
        b.crashes.none()
    }

    /** Attack: a write that throws escapes, moves the mark, or is said once per press. */
    @Test
    fun aWriteThatThrowsKeepsTheMarkAndIsSaidOnce() {
        val b = Bed("dark")
        b.open()
        b.store.writeThrows = true
        b.press(LIGHT)
        b.press(AUTO)
        assertEquals(DARK, b.marked(), "the mark where it was")
        assertEquals(1, b.faultsSaid.size, "said once: ${b.faultsSaid.map { it.line }}")
        assertEquals(ModelLine.WENT_WRONG, b.faultsSaid.single().line)
        assertNull(b.faultsSaid.single().vaultId, "about no vault")
        b.crashes.none()

        // The store answers again: the next press writes.
        b.store.writeThrows = false
        b.press(LIGHT)
        assertEquals(listOf("light"), b.store.written)
        assertEquals(LIGHT, b.marked())
        b.crashes.none()
    }

    /** Attack: a read that throws escapes, leaves the part without a mark, or is said at every drawing. */
    @Test
    fun aReadThatThrowsMarksAutoAndIsSaidOnce() {
        val b = Bed("dark")
        b.store.readThrows = true
        b.open()
        repeat(3) { assertEquals(AUTO, b.marked(), "Auto marked") }
        assertEquals(1, b.faultsSaid.size, "said once: ${b.faultsSaid.map { it.line }}")
        assertEquals(ModelLine.WENT_WRONG, b.faultsSaid.single().line)
        assertEquals(emptyList(), b.store.written, "nothing written")
        b.crashes.none()

        b.store.readThrows = false
        assertEquals(DARK, b.marked(), "the store answers again: its choice marked")
        b.crashes.none()
    }

    /** Attack: the choice reaching the engine, the account or the server. */
    @Test
    fun nothingOfTheChoiceReachesTheEngine() {
        val b = Bed("system")
        b.open()
        b.api.asked.clear()
        val before = b.api.fake.snapshot
        for (c in listOf(LIGHT, DARK, AUTO, AUTO)) b.press(c)
        b.store.writeThrows = true
        b.press(LIGHT)
        b.store.readThrows = true
        b.press(DARK)
        b.all()
        assertEquals(emptyList(), b.api.asked, "the engine was asked nothing")
        assertSame(before, b.api.fake.snapshot, "the engine's state is as it was")
        b.crashes.none()
    }

    /** Attack: the part out of its place: Android draws it after the server's card, before the sections that follow. */
    @Test
    fun thePartStandsAfterTheServersSectionAndBeforeThePolicy() {
        val b = Bed("light")
        val list = b.ids()
        PART.forEach { assertFalse(it in list, "not on the vault's list: $it") }
        b.open()
        val ids = b.ids()
        val at = ids.indexOf(SERVER_LAST)
        assertTrue(at >= 0, "the bed: the server's section: $ids")
        assertEquals(PART + POLICY_FIRST, ids.subList(at + 1, at + 2 + PART.size), "after the server's section: $ids")
        b.crashes.none()
    }

    /** Attack: the new press of the layer missing from the table of faults. */
    @Test
    fun theNewCallHasItsFaultRow() {
        assertEquals(1, faultRows.count { it.name == "actions.chooseAppearance" })
    }
}
