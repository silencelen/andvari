@file:OptIn(BetaInteropApi::class)

package io.silencelen.andvari.core.client

import kotlinx.cinterop.BetaInteropApi
import platform.Foundation.NSCharacterSet
import platform.Foundation.NSString
import platform.Foundation.create
import platform.Foundation.precomposedStringWithCompatibilityMapping

/** NFKC for [NoteWords]; the note-words vectors pin it against the JVM's java.text.Normalizer. */
internal actual fun nfkcText(text: String): String = NSString.create(string = text).precomposedStringWithCompatibilityMapping

/** Foundation's alphanumeric set is the Unicode general classes L, M and N: letters, combining marks and digits. */
internal actual fun isWordCodePoint(cp: Int): Boolean = NSCharacterSet.alphanumericCharacterSet.longCharacterIsMember(cp.toUInt())
