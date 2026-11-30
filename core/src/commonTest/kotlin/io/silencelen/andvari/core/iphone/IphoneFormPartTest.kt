package io.silencelen.andvari.core.iphone

import io.silencelen.andvari.core.crypto.KeysGoneException
import kotlin.coroutines.cancellation.CancellationException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

/** The roads on which a form changes, the part each is told as, and the guard on a form's line. */
class IphoneFormPartTest {
    private fun t(s: String) = IphoneText.Plain(s)

    private fun saidOf(f: IphoneForm): String? = (f.said as? IphoneText.Plain)?.text

    private fun all(list: IphoneRowList): List<IphoneRow> = ArrayList<IphoneRow>().also { out -> IphoneForm.walk(list.rows) { out += it } }

    private inline fun <reified T : IphoneRow> row(list: IphoneRowList, id: String): T = assertIs<T>(all(list).single { it.id == id }, id)

    private class Told(val parts: ArrayList<String> = ArrayList()) {
        fun told(what: String, expected: List<String>, act: () -> Unit) {
            parts.clear()
            act()
            assertEquals(expected, parts, what)
        }
    }

    @Test
    fun theScreensOwnFormIsToldAsTheFormOnEveryRoad() {
        val crashes = Crashes()
        val (api, m) = openVault(crashes)
        val k = Told()
        val screens = IphoneScreens(m, crashes.scope, { k.parts += it.name })
        val form = screens.form
        val key = screens.rows.screenKey
        var held: IphoneRun? = null
        var heldLate: IphoneRun? = null
        var heldAcross: IphoneRun? = null
        fun mine() = form.list(key, false, false, false) {
            listOf(
                form.tickRow("t", t("t"), true),
                form.input("e", t("e"), IphoneInputKind.PLAIN, false, false, false, true, null),
                form.press("s", t("s"), null, IphonePressStyle.MAIN, true, false, emptyList()) { _, r -> form.say(t("said")); r.done() },
                form.press("p", t("p"), null, IphonePressStyle.MAIN, true, false, emptyList()) { _, r -> held = r },
                form.press("late", t("late"), null, IphonePressStyle.MAIN, true, false, emptyList()) { _, r -> heldLate = r },
                form.press("across", t("across"), null, IphonePressStyle.MAIN, true, false, emptyList()) { _, r -> heldAcross = r },
                form.pick("k1", "k", t("k1"), null, true),
                form.filePress("f", t("f"), IphonePressStyle.SECOND, true, emptyList()) { _ -> IphoneFile(byteArrayOf(1), "f") },
                form.scan("c", t("c"), true) { text -> form.say(t("read $text")) },
            )
        }
        val l = mine()
        k.told("a tick", listOf("FORM")) { screens.tick("t", true) }
        k.told("an echoed text", listOf("FORM")) { screens.typed("e", "x") }
        k.told("a press that says: start, line, end", listOf("FORM", "FORM", "FORM")) { row<IphoneRow.Press>(l, "s").tap.press(emptyMap()) }
        assertEquals("said", saidOf(form))
        k.told("a held press's start", listOf("FORM")) { row<IphoneRow.Press>(l, "p").tap.press(emptyMap()) }
        k.told("its answer with a reset", listOf("FORM")) { assertNotNull(held).answered(listOf("e")) }
        assertEquals(1, form.resetOf("e"), "the reset number moved")
        assertEquals("", form.echoed("e"), "the echo is spent")
        val l2 = mine()
        k.told("a pick", listOf("FORM", "FORM", "FORM")) { row<IphoneRow.Pick>(l2, "k1").tap.press(emptyMap()) }
        k.told("a file press changes no form", emptyList()) { assertNotNull(row<IphoneRow.Press>(l2, "f").tap.file(emptyMap())) }
        k.told("a scan that says", listOf("FORM")) { row<IphoneRow.Scan>(l2, "c").read.read("abc") }
        k.told("a list read again", emptyList()) { mine() }
        val l3 = mine()
        k.told("a run held across a drop: start", listOf("FORM")) { row<IphoneRow.Press>(l3, "across").tap.press(emptyMap()) }
        k.told("the form dropped by another key, then its key read again", emptyList()) {
            form.list("other-key", false, false, false) { emptyList() }
            mine()
        }
        k.told("the dropped run ends while its key is on show", listOf("FORM")) { assertNotNull(heldAcross).done() }
        val l4 = mine()
        k.told("a run held over the lock: start", listOf("FORM")) { row<IphoneRow.Press>(l4, "late").tap.press(emptyMap()) }

        k.parts.clear()
        api.lock()
        val lockParts = k.parts.toList()
        assertTrue("SNAPSHOT" in lockParts, "the lock is told as the snapshot: $lockParts")
        assertFalse("FORM" in lockParts, "and not as the form: $lockParts")
        assertEquals(1, lockParts.count { it == "SNAPSHOT" }, "once: $lockParts")
        k.told("the new screen's rows read: the drop calls nothing", emptyList()) { screens.rows }
        assertFalse(key == screens.rows.screenKey, "the key moved: $key")
        k.told("the old key's run ends off its key", emptyList()) { assertNotNull(heldLate).done() }
        crashes.none()
    }

    @Test
    fun theGallerysFormIsToldAsTheFormOnTheRoadsOfItsPages() {
        val crashes = Crashes()
        val (_, m) = openVault(crashes)
        val k = Told()
        val screens = IphoneScreens(m, crashes.scope, { k.parts += it.name })
        val inputs = screens.gallery(3)
        k.told("an answer that says and resets", listOf("FORM", "FORM", "FORM")) {
            row<IphoneRow.Press>(inputs, "inputs.reset.answer").tap.press(mapOf("inputs.reset" to "x"))
        }
        assertEquals(1, screens.galleryForm.resetOf("inputs.reset"))
        val inputs2 = screens.gallery(3)
        k.told("a scan's read", listOf("FORM")) { row<IphoneRow.Scan>(inputs2, "inputs.scan").read.read("abc") }
        val notices = screens.gallery(1)
        k.told("a notice closed: start, flag, end", listOf("FORM", "FORM", "FORM")) { row<IphoneRow.Press>(notices, "notices.plain.dismiss").tap.press(emptyMap()) }
        val presses = screens.gallery(2)
        k.told("a file press", emptyList()) { assertNotNull(row<IphoneRow.Press>(presses, "presses.file").tap.file(emptyMap())) }
        val words = screens.gallery(0)
        k.told("back: start, line, end", listOf("FORM", "FORM", "FORM")) { row<IphoneRow.Back>(words, "words.back").tap.press(emptyMap()) }
        k.told("another page read", emptyList()) { screens.gallery(4) }
        crashes.none()
    }

    @Test
    fun aLineSaidInsideATapIsSaidAndTheGuardIsShutAgainAfterEveryRoadOut() {
        val b = RowsBed()
        val f = b.form
        var inner: IphoneRow.Press? = null
        fun list() = f.list("guard-key", false, false, false) {
            listOf(
                f.press("throws", t("x"), null, IphonePressStyle.MAIN, true, false, emptyList()) { _, _ -> throw IllegalStateException("thrown") },
                f.press("cancels", t("x"), null, IphonePressStyle.MAIN, true, false, emptyList()) { _, _ -> throw CancellationException("cancelled") },
                f.press("locks", t("x"), null, IphonePressStyle.MAIN, true, false, emptyList()) { _, _ -> throw KeysGoneException() },
                f.press("inner", t("x"), null, IphonePressStyle.MAIN, true, false, emptyList()) { _, r -> f.say(t("inner")); r.done() },
                f.press("outer", t("x"), null, IphonePressStyle.MAIN, true, false, emptyList()) { _, r ->
                    assertNotNull(inner).tap.press(emptyMap())
                    f.say(t("outer after inner"))
                    r.done()
                },
                f.filePress("file", t("x"), IphonePressStyle.SECOND, true, emptyList()) { _ -> f.say(t("file")); IphoneFile(byteArrayOf(1), "f") },
            )
        }
        fun outside(what: String) {
            val before = f.said
            f.say(t("outside $what"))
            assertSame(before, f.said, "a line outside a tap is not said after $what")
        }
        outside("nothing")
        row<IphoneRow.Press>(list(), "throws").tap.press(emptyMap())
        outside("a throw")
        val l = list()
        assertFailsWith<CancellationException> { row<IphoneRow.Press>(l, "cancels").tap.press(emptyMap()) }
        outside("a cancellation")
        row<IphoneRow.Press>(list(), "locks").tap.press(emptyMap())
        outside("the lock")
        val l2 = list()
        inner = row(l2, "inner")
        row<IphoneRow.Press>(l2, "outer").tap.press(emptyMap())
        assertEquals("outer after inner", saidOf(f), "a line said in the outer tap after the inner one returned")
        outside("a nested tap")
        assertNotNull(row<IphoneRow.Press>(list(), "file").tap.file(emptyMap()))
        assertEquals("file", saidOf(f), "a file's maker says")
        outside("a file")
        b.crashes.none()
    }
}
