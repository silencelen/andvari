package io.silencelen.andvari.desktop.trust

import java.io.File
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * The presses that give a vault up ("Leave this vault", "Delete this vault") are drawn in the app's danger colour with
 * no chevron, keep their place among the vault's presses, and carry the focus mark and the press guard every control
 * of the path has.
 */
class LookTonesTest {
    private val dir = "src/main/kotlin/io/silencelen/andvari/desktop/trust/"
    private fun src(name: String) = File(dir + name).readText()

    private fun body(text: String, head: String): String {
        assertTrue(head in text, head)
        return text.substringAfter(head).substringBefore("\n}\n")
    }

    @Test
    fun leaveAndDeleteAreDrawnInTheDangerColourWithNoChevron() {
        val actions = body(src("VaultScreens.kt"), "private fun VaultActions(")
        assertTrue("GiveUpPress(UiText.ph(Placeholder.VAULT_DELETE), enabled = !s.busy) { model.run({ vaults.deleteVault(v) }) }" in actions, "Delete this vault")
        assertTrue("GiveUpPress(UiText.ph(Placeholder.VAULT_LEAVE), enabled = !s.busy) { leaving.press() }" in actions, "Leave this vault")
        assertFalse("Quieter(UiText.ph(Placeholder.VAULT_DELETE)" in actions, "no longer the gold press")
        assertFalse("Quieter(UiText.ph(Placeholder.VAULT_LEAVE)" in actions, "no longer the gold press")
        val press = body(src("TrustUi.kt"), "internal fun GiveUpPress(")
        assertTrue("TextButton(" in press && "contentColor = MaterialTheme.colorScheme.error" in press, press)
        assertTrue("focusMark(" in press && "interactionSource = source" in press && "guarded(onClick = onClick)" in press, press)
        for (mark in listOf("Icon", "Chevron", "Arrow", "→", "›")) assertFalse(mark in press, "no $mark")
    }
}
