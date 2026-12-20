package io.silencelen.andvari.core.iphone

import io.silencelen.andvari.core.app.CopyKey
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/** The words of the first two entry screens' lines are the Android app's words, letter for letter. */
class IphoneEntrySentencesMatchPhoneTest {
    private val entries = listOf(
        IphonePlaceholder.BACK,
        IphonePlaceholder.DISMISS,
        IphonePlaceholder.RESUME_OPERATOR_HELP,
        IphonePlaceholder.OPERATOR_HELD_REMOVE,
        IphonePlaceholder.NOTICE_SIGNED_OUT_BY_SERVER,
        IphonePlaceholder.NOTICE_OPERATOR_NEEDS_COMPUTER,
        IphonePlaceholder.RECOVERY_CHECK_STOPPED,
        IphonePlaceholder.NOTICE_SIGN_OUT_NOT_CONFIRMED,
        IphonePlaceholder.FIRST_SIGNUP_CLOSED,
        IphonePlaceholder.FIRST_SIGNUP_CLOSED_LINE,
        IphonePlaceholder.FIRST_SIGNUP_INVITATION_ONLY,
        IphonePlaceholder.FIRST_SIGNUP_INVITATION_ONLY_LINE,
    )

    /** The Android app's file, read from the repository; the tests run in the `core` module's folder. */
    private fun phoneFile(): String {
        val relative = "app-android/src/main/kotlin/io/silencelen/andvari/app/trust/UiText.kt"
        val file = generateSequence(File("").absoluteFile) { it.parentFile }.map { File(it, relative) }.firstOrNull { it.isFile }
        return assertNotNull(file, "the Android app's UiText.kt").readText()
    }

    /**
     * The words the Android app has for the entry of this name: `NAME("gloss", words = "…")` in its placeholder enum, or
     * `const val NAME = "…"` in its approved words (the text may stand on the line after the name).
     */
    private fun phoneWordsOf(phone: String, name: String): List<String> {
        val inEnum = Regex("""(?m)^\s*$name\(\s*"(?:[^"\\]|\\.)*"\s*,\s*words\s*=\s*"((?:[^"\\]|\\.)*)"""")
        val asConstant = Regex("""(?m)^\s*(?:internal\s+|private\s+)?const val $name\s*=\s*"((?:[^"\\]|\\.)*)"""")
        return (inEnum.findAll(phone) + asConstant.findAll(phone)).map { it.groupValues[1] }.toList()
    }

    @Test
    fun everyEntryHasWords() {
        for (e in entries) assertNotNull(e.words, "${e.name} has words")
    }

    @Test
    fun everyEntryHasTheAndroidAppsWordsLetterForLetter() {
        val phone = phoneFile()
        for (e in entries) {
            val words = assertNotNull(e.words, "${e.name} has words")
            val theirs = phoneWordsOf(phone, e.name)
            assertTrue(theirs.isNotEmpty(), "${e.name}: the Android app has an entry of this name with words")
            assertTrue(words in theirs, "${e.name}: its words are the words of the Android app's entry of the same name (${theirs})")
        }
    }

    @Test
    fun noEntryShowsAPartMarkToAPerson() {
        for (p in IphonePlaceholder.entries) {
            assertFalse("{" in IphoneSentences.placeholder(p).shown(), "${p.name}: shown with no part mark")
        }
    }

    @Test
    fun anEntryThatTakesAPartIsAMarkedPlaceholderWhenAskedForBare() {
        assertTrue(IphoneSentences.placeholder(IphonePlaceholder.FIRST_SIGNUP_INVITATION_ONLY_LINE).isPlaceholder)
    }

    @Test
    fun theInvitationOnlyLineUsesTheFirstButtonsSharedSentence() {
        val shown = IphoneSentences.firstSignupInvitationOnlyLine().shown()
        val label = IphoneSentences.key(CopyKey.FIRST_SCAN_INVITE).shown()
        assertEquals("If someone sent you an invitation link, use $label.", shown)
        assertFalse("{" in shown)
    }
}
