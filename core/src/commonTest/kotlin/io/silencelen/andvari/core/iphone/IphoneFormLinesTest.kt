package io.silencelen.andvari.core.iphone

import io.silencelen.andvari.core.app.fake.FakeScene
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * An input of many lines: its text reaches a press exactly as typed, line breaks kept, and a start with line breaks is
 * answered unchanged. Such a row has no eye, no strength and no return key, and a hidden kind is never of many lines.
 */
class IphoneFormLinesTest {
    private val inputsPage = 3

    private fun t(s: String) = IphoneText.Plain(s)

    private fun lines(id: String, list: IphoneRowList, b: RowsBed): IphoneRow.Input = b.row(list, id)

    // ---- 1: the row ----

    /** Attack: a many-line input keeping an eye, a strength or a return key; a hidden kind drawn of many lines. */
    @Test
    fun aManyLineInputHasNoEyeNoStrengthAndNoReturnKey() {
        val b = RowsBed()
        val list = b.form.list("lines:row", false, false, false) {
            listOf(
                b.form.input("m", t("m"), IphoneInputKind.PLAIN, true, true, true, false, "one", lines = true),
                b.form.input("one", t("one"), IphoneInputKind.PLAIN, true, true, true, false, "m"),
                b.form.input("pw", t("pw"), IphoneInputKind.PASSWORD, false, true, false, false, "m", lines = true),
                b.form.input("npw", t("npw"), IphoneInputKind.NEW_PASSWORD, false, true, true, false, "m", lines = true),
            )
        }
        val many = lines("m", list, b)
        assertTrue(many.lines, "of many lines")
        assertFalse(many.eye, "no eye although one was asked")
        assertFalse(many.strength, "no strength although it was asked")
        assertNull(many.returnKey, "no return key although one was asked")
        assertTrue(many.mono, "the face asked is kept")

        val one = lines("one", list, b)
        assertFalse(one.lines, "made without: one line")
        assertTrue(one.eye, "the eye asked is kept")
        assertTrue(one.strength, "the strength asked is kept")
        assertEquals("m", one.returnKey, "the return key asked is kept")

        val pw = lines("pw", list, b)
        assertFalse(pw.lines, "a password is of one line")
        assertTrue(pw.eye)
        assertEquals("m", pw.returnKey)
        val npw = lines("npw", list, b)
        assertFalse(npw.lines, "a new password is of one line")
        assertTrue(npw.eye)
        assertTrue(npw.strength)
        assertEquals("m", npw.returnKey)
        b.crashes.none()
    }

    // ---- 2: a press gets the text as typed ----

    /** Attack: line breaks inside, at the start or at the end trimmed or folded on their way to a press. */
    @Test
    fun aPressGetsAManyLineTextExactlyAsTyped() {
        val b = RowsBed()
        val sent = ArrayList<Map<String, String>>()
        val taken = ArrayList<Map<String, String>>()
        val list = b.form.list("lines:press", false, false, false) {
            listOf(
                b.form.input("n", t("n"), IphoneInputKind.PLAIN, false, false, false, false, null, lines = true),
                b.form.press("s", t("s"), null, IphonePressStyle.MAIN, true, false, listOf("n")) { typed, run ->
                    sent += typed
                    run.done()
                },
                b.form.press("e", t("e"), null, IphonePressStyle.MAIN, true, false, emptyList(), listOf("n")) { typed, run ->
                    taken += typed
                    run.done()
                },
            )
        }
        val texts = listOf("k9 one\nk9 two", "\nk9 lead", "k9 tail\n", "\n\n k9 \n\nk9\n\n", "k9\r\nk9 crlf\n")
        for (text in texts) {
            b.row<IphoneRow.Press>(list, "s").tap.press(mapOf("n" to text))
            b.row<IphoneRow.Press>(list, "e").tap.press(mapOf("n" to text))
        }
        assertEquals(texts.map { mapOf("n" to it) }, sent.toList(), "in sends: as typed")
        assertEquals(texts.map { mapOf("n" to it) }, taken.toList(), "may be empty: as typed")

        b.row<IphoneRow.Press>(list, "s").tap.press(mapOf("n" to "\n \n  \n"))
        b.row<IphoneRow.Press>(list, "s").tap.press(mapOf("n" to "\n"))
        assertEquals(texts.size, sent.size, "line breaks and spaces only: a blank text runs nothing")
        b.row<IphoneRow.Press>(list, "e").tap.press(mapOf("n" to "\n \n"))
        assertEquals(mapOf("n" to "\n \n"), taken.last(), "may be empty: kept as typed")
        assertFalse(b.form.running("s"), "every run ended")
        assertFalse(b.form.running("e"), "every run ended")
        b.crashes.none()
    }

    // ---- 3: a start with line breaks ----

    /** Attack: a start's line breaks trimmed or folded. */
    @Test
    fun aStartWithLineBreaksIsAnsweredUnchanged() {
        val b = RowsBed()
        val text = "\nk9 first\n\nk9 second\n"
        val list = b.form.list("lines:start", false, false, false) {
            listOf(b.form.input("n", t("n"), IphoneInputKind.PLAIN, false, false, false, false, null, true) { text })
        }
        val row = lines("n", list, b)
        assertTrue(row.lines)
        assertEquals(text, assertNotNull(row.start, "a start").start())
        b.crashes.none()
    }

    // ---- 4: every older input is of one line ----

    /** Attack: an older input of the gallery, of an entry screen or of the open vault drawn of many lines. */
    @Test
    fun everyOtherInputIsOfOneLine() {
        val b = RowsBed()
        for (page in b.pages()) {
            for (input in b.all(page).filterIsInstance<IphoneRow.Input>()) {
                if (input.id != "inputs.lines") assertFalse(input.lines, input.id)
            }
        }
        var inputs = 0
        var search = 0
        assertTrue(FakeScene.entries.size in 1..500, "the bed: a bounded walk")
        for (scene in FakeScene.entries) {
            val each = RowsBed(scene)
            for (input in each.all(each.screens.rows).filterIsInstance<IphoneRow.Input>()) {
                inputs++
                if (input.id == IphoneVaultRows.SEARCH) search++
                assertFalse(input.lines, "$scene: ${input.id}")
            }
            each.crashes.none()
        }
        val crashes = Crashes()
        val (_, m) = openVault(crashes)
        val open = IphoneScreens(m, crashes.scope, { })
        for (input in b.all(open.rows).filterIsInstance<IphoneRow.Input>()) {
            inputs++
            if (input.id == IphoneVaultRows.SEARCH) search++
            assertFalse(input.lines, "the opened vault: ${input.id}")
        }
        crashes.none()
        assertTrue(inputs > 1, "the bed: inputs were seen")
        assertTrue(search > 0, "the bed: the open vault was drawn")
    }

    // ---- 5: the gallery ----

    /** Attack: the gallery's many-line input missing, out of its place, drawn twice, or its start without its line break. */
    @Test
    fun theGalleryDrawsTheManyLineInputOnceInItsPlace() {
        val b = RowsBed()
        for ((n, other) in b.pages().withIndex()) {
            if (n == inputsPage) continue
            assertTrue(b.all(other).none { it.id == "inputs.lines" || it.id == "inputs.gap.lines" }, "page $n: only on the inputs' page")
        }
        // Read last, so that its start's tap stands in the newest list read.
        val page = b.screens.gallery(inputsPage)
        val ids = b.all(page).map { it.id }
        assertEquals(ids.size, ids.toSet().size, "no id twice")
        val at = ids.indexOf("inputs.empty.send")
        assertEquals(listOf("inputs.empty.send", "inputs.gap.lines", "inputs.lines", "inputs.gap.tick"), ids.subList(at, at + 4))
        val row = b.row<IphoneRow.Input>(page, "inputs.lines")
        assertTrue(row.lines, "of many lines")
        assertEquals(IphoneInputKind.PLAIN, row.kind)
        assertFalse(row.echo, "not echoed")
        assertNull(row.tap, "no echo's tap")
        assertFalse(row.eye)
        assertFalse(row.strength)
        assertNull(row.returnKey)
        val start = assertNotNull(row.start, "a start").start()
        assertEquals(IphoneGallery.LINES_TEXT, start, "the gallery's own text")
        assertEquals(1, IphoneGallery.LINES_TEXT.count { it == '\n' }, "one line break")
        b.row<IphoneRow.Gap>(page, "inputs.gap.lines")
        b.crashes.none()
    }
}
