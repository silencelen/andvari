package io.silencelen.andvari.app.autofill

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * The unlock card that the fill unlock and both passkey unlocks draw: its title and account line stay centred when they
 * wrap at a large font, the notice above the field reads as information rather than as an error, and the busy spinner
 * in the Unlock button is square.
 */
class UnlockCardLookTest {
    private val card: String = File("src/main/kotlin/io/silencelen/andvari/app/autofill/AutofillUnlockActivity.kt").readText()
        .substringAfter("internal fun UnlockCard(").substringBefore("\n}\n")

    /** The one line of the card that holds [mark]. */
    private fun line(mark: String): String {
        val found = card.lines().filter { mark in it }
        assertEquals(1, found.size, "one line of the card holds $mark")
        return found.single()
    }

    @Test
    fun theTitleAndTheAccountLineAreCentredWhenTheyWrap() {
        assertTrue("textAlign = TextAlign.Center" in line("MaterialTheme.typography.titleLarge"), "the title")
        assertTrue("textAlign = TextAlign.Center" in line("Text(email,"), "the account line")
        assertTrue("textAlign = TextAlign.Center" in line("Text(error, color"), "the error line under the field")
    }

    @Test
    fun theNoticeIsInTheQuietColourAndErrorsStayInTheErrorColour() {
        val notice = line("Text(notice,")
        assertTrue("color = MaterialTheme.colorScheme.onSurfaceVariant" in notice, "the notice is information")
        assertFalse("colorScheme.error" in notice, "the notice is not drawn as an error")
        assertTrue("color = MaterialTheme.colorScheme.error" in line("Text(error,"), "an error keeps the error colour")
    }

    @Test
    fun theBusySpinnerIsSquare() {
        val spinner = line("CircularProgressIndicator(")
        assertTrue("CircularProgressIndicator(Modifier.size(18.dp)" in spinner, "width and height both set")
        assertFalse("Modifier.height(" in spinner, "not the height alone")
    }
}
