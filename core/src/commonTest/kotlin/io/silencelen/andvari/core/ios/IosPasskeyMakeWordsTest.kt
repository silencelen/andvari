package io.silencelen.andvari.core.ios

import io.silencelen.andvari.core.app.CopyKey
import io.silencelen.andvari.core.app.CopyLine
import io.silencelen.andvari.core.app.PasskeyAnswer
import io.silencelen.andvari.core.app.PasskeyMade
import io.silencelen.andvari.core.app.SaveNotQueued
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The words of making a passkey in the iPhone's AutoFill extension: the Face ID reason names the site id, cut as a
 * login's name is cut for a prompt, and how making ended has a line for exactly the three answers a person can act on.
 */
class IosPasskeyMakeWordsTest {
    private fun c(code: Int): String = Char(code).toString()

    private fun line(siteId: String): String = CopyLine.of(CopyKey.PASSKEY_MAKE_UNLOCK, siteId).english

    @Test
    fun theMakeReasonPutsTheCutSiteIdIntoItsOneSlot() {
        assertTrue("{0}" in CopyKey.PASSKEY_MAKE_UNLOCK.english, "the key has a slot")
        assertEquals(2, CopyKey.PASSKEY_MAKE_UNLOCK.english.split("{0}").size, "one slot")
        val plain = IosHostChoices.makePasskeyReason("example.com")
        assertEquals(line("example.com"), plain)
        assertTrue(plain != null && "example.com" in plain && "{0}" !in plain, "$plain")
        assertEquals(line("example.com"), IosHostChoices.makePasskeyReason("exa" + c(0x200B) + "mple" + c(0x202E) + ".com" + c(0x0A)))
        assertEquals(line("x".repeat(IosHostChoices.PROMPT_NAME_MAX)), IosHostChoices.makePasskeyReason("x".repeat(IosHostChoices.PROMPT_NAME_MAX + 40)))
        assertEquals(line("{0}"), IosHostChoices.makePasskeyReason("{0}"), "a site id that reads as the slot is shown as it is")
        assertNotEquals(IosHostChoices.namedUnlockReason("example.com"), plain, "making asks in its own words")
    }

    @Test
    fun aSiteIdWithNothingToShowHasNoReason() {
        val empty = listOf("", "   ", c(0x200B) + c(0x202E) + c(0x0A) + c(0x2028) + c(0xFEFF), c(0xD800), " " + c(0x200E) + " ")
        for (siteId in empty) assertNull(IosHostChoices.makePasskeyReason(siteId), "length ${siteId.length}")
    }

    @Test
    fun aPasskeyNotMadeHasItsLine_andAMadeOrMalformedOneHasNone() {
        assertEquals(CopyKey.PASSKEY_NOT_MADE_EXCLUDED.english, IosExtensionWords.of(PasskeyAnswer.EXCLUDED))
        assertEquals(CopyKey.PASSKEY_NOT_MADE_NOT_SUPPORTED.english, IosExtensionWords.of(PasskeyAnswer.NOT_SUPPORTED))
        assertEquals(CopyKey.PASSKEY_NOT_MADE_NOT_KEPT.english, IosExtensionWords.of(PasskeyAnswer.NOT_KEPT))
        assertNull(IosExtensionWords.of(PasskeyAnswer.MADE))
        assertNull(IosExtensionWords.of(PasskeyAnswer.INVALID))
        val lines = PasskeyAnswer.entries.mapNotNull { IosExtensionWords.of(it) }
        assertEquals(3, lines.size, "a line for exactly three answers")
        assertEquals(3, lines.toSet().size, "each its own line")
    }

    @Test
    fun aPasskeyNotKeptSaysOneLineWhateverItsReason_andNotASavesLine() {
        val notKept = IosExtensionWords.of(PasskeyAnswer.NOT_KEPT)
        var walked = 0
        for (reason in SaveNotQueued.entries) {
            walked++
            assertTrue(walked <= 50, "reason walk bound")
            assertEquals(notKept, IosExtensionWords.of(PasskeyMade.NotKept(reason).answer), "reason $reason")
            assertFalse(notKept == IosExtensionWords.of(reason), "reason $reason")
        }
    }
}
