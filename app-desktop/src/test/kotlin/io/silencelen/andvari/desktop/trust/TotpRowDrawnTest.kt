package io.silencelen.andvari.desktop.trust

import io.silencelen.andvari.core.app.content.FakeVaultContent
import io.silencelen.andvari.core.client.ItemDoc
import io.silencelen.andvari.core.client.LoginData
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The one-time code row of the item view, drawn over the fake with a fixed clock, and Copy pressed as a person presses it. */
class TotpRowDrawnTest {
    private val rfcKey = "GEZDGNBVGY3TQOJQGEZDGNBVGY3TQOJQ"
    private val copyWords = UiText.ph(Placeholder.ITEM_COPY).shown()
    private val labelWords = UiText.ph(Placeholder.ITEM_CODE).shown()

    private fun content(totp: String): Pair<FakeVaultContent, String> {
        val c = FakeVaultContent()
        val id = c.seed(FakeVaultContent.PERSONAL_VAULT_ID, ItemDoc(type = "login", name = "T", login = LoginData(password = "pw", totp = totp)))
        c.nowMs = 1_111_111_111_000
        return c to id
    }

    @Test
    fun withAKeyTheRowDrawsTheGroupedDigitsAndTheSecondsLeft() {
        val (c, id) = content("otpauth://totp/x?secret=$rfcKey")
        val copied = ArrayList<String>()
        val w = RestoreTestKit.Drawn { OneTimeCodeRow(c, id) { copied += it } }
        try {
            val lines = w.lines()
            assertTrue(lines.contains(labelWords), lines.toString())
            assertTrue(lines.contains("050 471"), "the six digits in two groups: $lines")
            assertTrue(lines.contains("29s"), "the seconds left: $lines")
            assertTrue(lines.contains(copyWords), lines.toString())
            assertTrue(!lines.contains(TOTP_URI_UNREADABLE), lines.toString())
            assertTrue(copied.isEmpty(), "drawing copies nothing")
        } finally {
            w.close()
        }
    }

    @Test
    fun pressingCopyHandsOverTheDigitsWithNoSpaces() {
        val (c, id) = content("otpauth://totp/x?secret=$rfcKey&digits=8")
        val code = assertNotNull(c.oneTimeCode(id)).code
        val copied = ArrayList<String>()
        val w = RestoreTestKit.Drawn { OneTimeCodeRow(c, id) { copied += it } }
        try {
            val grouped = code.chunked(3).joinToString(" ")
            assertTrue(w.lines().contains(grouped), "drawn grouped: $grouped in ${w.lines()}")
            assertTrue(grouped.contains(' '))
            assertTrue(w.press(copyWords), "Copy is a button that takes the press")
            assertEquals(listOf(code), copied)
            assertTrue(code.length == 8 && code.all { it.isDigit() }, code)
        } finally {
            w.close()
        }
    }

    @Test
    fun whereTheKeyCannotBeReadTheRepairLineIsDrawnAndNoCopy() {
        val (c, id) = content("otpauth://totp/x?secret=")
        assertNull(c.oneTimeCode(id))
        val copied = ArrayList<String>()
        val w = RestoreTestKit.Drawn { OneTimeCodeRow(c, id) { copied += it } }
        try {
            val lines = w.lines()
            assertTrue(lines.contains(labelWords), lines.toString())
            assertTrue(lines.contains(TOTP_URI_UNREADABLE), lines.toString())
            assertFalse(lines.contains(copyWords), "no Copy: $lines")
            assertFalse(w.press(copyWords))
            assertTrue(lines.none { l -> l.endsWith("s") && l.dropLast(1).all { it.isDigit() } }, "no seconds: $lines")
            assertTrue(copied.isEmpty())
        } finally {
            w.close()
        }
    }
}
