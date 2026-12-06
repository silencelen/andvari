package io.silencelen.andvari.core.iphone

import io.silencelen.andvari.core.app.CopyKey
import io.silencelen.andvari.core.app.CopyLine
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue

/**
 * How the iPhone draws a sentence of the shared code ([IphoneText.of]): every key is drawn with something to read, and
 * a key that waits for its words is drawn as the placeholder that says so, with the key's own gloss.
 */
class IphoneCopyKeyLinesTest {

    /**
     * Attack: a key whose sentence is empty, drawn by the iPhone as an empty line that nobody notices. The iPhone has
     * no line of its own for such a key, so the first one fails here until [IphoneText.of] is given one.
     */
    @Test
    fun noKeyIsReservedAndTheIphoneDrawsEveryKeyWithSomethingToRead() {
        val reserved = CopyKey.entries.filter { it.reserved }
        assertTrue(
            reserved.isEmpty(),
            "keys with an empty sentence: $reserved. The iPhone's IphoneText.of draws such a key as an empty line; " +
                "give IphoneText.of a line for a key whose sentence is empty before any key is left empty",
        )
        for (key in CopyKey.entries) {
            assertTrue(IphoneText.of(key).shown().isNotBlank(), "$key: drawn on the iPhone as an empty line")
            assertTrue(IphoneText.of(key, "a").shown().isNotBlank(), "$key with a value: drawn on the iPhone as an empty line")
        }
    }

    /** Attack: a key of the shared code drawn as anything but its own sentence. */
    @Test
    fun everyKeyIsDrawnAsItsOwnSentence() {
        for (key in CopyKey.entries) {
            assertEquals(key.english, assertIs<IphoneText.Plain>(IphoneText.of(key), key.name).text, key.name)
            assertIs<IphoneText.Plain>(IphoneText.of(key, "a"), key.name)
            assertIs<IphoneText.Plain>(IphoneText.of(CopyLine.of(key, "a")), key.name)
        }
    }
}
