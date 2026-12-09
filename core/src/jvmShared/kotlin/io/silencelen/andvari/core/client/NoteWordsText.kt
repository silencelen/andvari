package io.silencelen.andvari.core.client

import java.text.Normalizer

/** NFKC for [NoteWords]; the note-words vectors pin it. */
internal actual fun nfkcText(text: String): String = Normalizer.normalize(text, Normalizer.Form.NFKC)

/** Letters, combining marks and digits by the JVM's Unicode tables, for [NoteWords]. */
internal actual fun isWordCodePoint(cp: Int): Boolean = when (Character.getType(cp)) {
    Character.UPPERCASE_LETTER.toInt(), Character.LOWERCASE_LETTER.toInt(), Character.TITLECASE_LETTER.toInt(),
    Character.MODIFIER_LETTER.toInt(), Character.OTHER_LETTER.toInt(),
    Character.NON_SPACING_MARK.toInt(), Character.COMBINING_SPACING_MARK.toInt(), Character.ENCLOSING_MARK.toInt(),
    Character.DECIMAL_DIGIT_NUMBER.toInt(), Character.LETTER_NUMBER.toInt(), Character.OTHER_NUMBER.toInt(),
    -> true
    else -> false
}
