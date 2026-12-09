package io.silencelen.andvari.core.iphone

import io.silencelen.andvari.core.app.fake.FakeScene
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

/**
 * The eye beside a hidden field has a spoken name for each of its two states, made of the field's own label as drawn
 * and nothing else; an input without an eye, or one of many lines, has neither name.
 */
class IphoneInputEyeNameTest {
    private val lockField = "lock.password"

    private fun t(s: String) = IphoneText.Plain(s)

    /** The field's label as the lock screen draws it, from the shared copy. */
    private val masterLabel: IphoneText = IphoneSentences.placeholder(IphonePlaceholder.PASSWORD_FIELD)

    private fun one(id: String, list: IphoneRowList, b: RowsBed): IphoneRow.Input = b.row(list, id)

    /** Both names are the two sentences with the label's own words, and nothing else, as their one part. */
    private fun assertNames(input: IphoneRow.Input, label: IphoneText) {
        val show = assertIs<IphoneText.Ph>(assertNotNull(input.eyeShow, "a name while hidden"))
        val hide = assertIs<IphoneText.Ph>(assertNotNull(input.eyeHide, "a name while shown"))
        assertSame(IphonePlaceholder.SHOW_FIELD_NAMED, show.placeholder)
        assertSame(IphonePlaceholder.HIDE_FIELD_NAMED, hide.placeholder)
        assertEquals(listOf(label.shown()), show.args, "the label's words are the one part")
        assertEquals(listOf(label.shown()), hide.args, "the label's words are the one part")
    }

    @Test
    fun anInputWithAnEyeHasBothNamesInTheLabelsOwnWords() {
        val b = RowsBed()
        val list = b.form.list("eye:with", false, false, false) {
            listOf(b.form.input("pw", masterLabel, IphoneInputKind.PASSWORD, false, true, false, false, null))
        }
        val input = one("pw", list, b)
        assertTrue(input.eye)
        assertNames(input, masterLabel)
        assertEquals("Show " + masterLabel.shown(), assertNotNull(input.eyeShow).shown())
        assertEquals("Hide " + masterLabel.shown(), assertNotNull(input.eyeHide).shown())
        b.crashes.none()
    }

    @Test
    fun anInputWithoutAnEyeHasNeitherName() {
        val b = RowsBed()
        val list = b.form.list("eye:without", false, false, false) {
            listOf(b.form.input("plain", t("Notes"), IphoneInputKind.PLAIN, false, false, false, false, null))
        }
        val input = one("plain", list, b)
        assertFalse(input.eye)
        assertNull(input.eyeShow, "no name while hidden")
        assertNull(input.eyeHide, "no name while shown")
        b.crashes.none()
    }

    @Test
    fun anInputOfManyLinesAskedWithAnEyeHasNeitherName() {
        val b = RowsBed()
        val list = b.form.list("eye:lines", false, false, false) {
            listOf(b.form.input("m", t("Notes"), IphoneInputKind.PLAIN, false, true, false, false, null, lines = true))
        }
        val input = one("m", list, b)
        assertTrue(input.lines, "the bed: of many lines")
        assertFalse(input.eye, "the form drops the eye")
        assertNull(input.eyeShow, "no name while hidden")
        assertNull(input.eyeHide, "no name while shown")
        b.crashes.none()
    }

    @Test
    fun theNamesHoldNothingOfTheStartText() {
        val b = RowsBed()
        val startWords = "words to start with"
        val list = b.form.list("eye:start", false, false, false) {
            listOf(b.form.input("s", masterLabel, IphoneInputKind.PASSWORD, false, true, false, false, null, start = { startWords }))
        }
        val input = one("s", list, b)
        assertNotNull(input.start, "the bed: the input has a start text")
        assertNames(input, masterLabel)
        for (name in listOf(input.eyeShow, input.eyeHide)) {
            assertFalse(assertNotNull(name).shown().contains(startWords), "no start text in the name")
        }
        b.crashes.none()
    }

    @Test
    fun theLockScreensPasswordInputHasBothNames() {
        val b = RowsBed(FakeScene.LOCKED)
        val form = IphoneForm(b.m, null, {}, {})
        val list = IphoneLockRows.locked(form, b.m, "case", { b.api.snapshot }, b.screens.actions)
        val input = one(lockField, list, b)
        assertTrue(input.eye, "the bed: the field has an eye")
        assertNames(input, input.label)
        b.crashes.none()
    }
}
