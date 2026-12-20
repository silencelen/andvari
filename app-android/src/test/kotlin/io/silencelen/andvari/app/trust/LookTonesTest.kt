package io.silencelen.andvari.app.trust

import io.silencelen.andvari.core.app.HealthTilesView
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The presses that give a vault up ("Leave this vault", "Delete this vault") are drawn in the app's danger colour with
 * no chevron, each still on its own; the password health counts take one tone each: the ok green at nought, red for a
 * fault above nought, and the quiet tone for a count that is no fault (Not checked) or not known yet (Breached before
 * any scan, drawn as a dash while the screen reader keeps its words).
 */
class LookTonesTest {
    private fun src(name: String) = File("src/main/kotlin/io/silencelen/andvari/app/trust/$name").readText()

    private fun body(text: String, head: String): String {
        assertTrue(head in text, head)
        return text.substringAfter(head).substringBefore("\n}\n")
    }

    @Test
    fun leaveAndDeleteAreDrawnInTheDangerColourWithNoChevron() {
        val actions = body(src("VaultScreens.kt"), "private fun VaultSettingsHead(")
        assertTrue("DropdownMenuItem(text = { Say(UiText.ph(Placeholder.VAULT_DELETE)) }, enabled = !s.busy, colors = MenuDefaults.itemColors(textColor = MaterialTheme.colorScheme.error), onClick = { menu = false; model.run({ vaults.deleteVault(v) }) })" in actions, "Delete this vault")
        assertTrue("DropdownMenuItem(text = { Say(UiText.ph(Placeholder.VAULT_LEAVE)) }, enabled = !s.busy, colors = MenuDefaults.itemColors(textColor = MaterialTheme.colorScheme.error), onClick = { menu = false; leaving.press() })" in actions, "Leave this vault")
        assertFalse("Quieter(UiText.ph(Placeholder.VAULT_DELETE)" in actions, "no longer the gold press")
        assertFalse("Quieter(UiText.ph(Placeholder.VAULT_LEAVE)" in actions, "no longer the gold press")
        assertFalse("leadingIcon" in actions || "trailingIcon" in actions, "no icon or chevron on a menu item")
        val press = body(src("TrustUi.kt"), "internal fun GiveUpPress(")
        assertTrue("TextButton(" in press && "contentColor = MaterialTheme.colorScheme.error" in press, press)
        for (mark in listOf("Icon", "Chevron", "Arrow", "→", "›")) assertFalse(mark in press, "no $mark")
    }

    @Test
    fun aCountAtNoughtIsGoodAndGoodIsTheOkGreen() {
        val clean = healthTiles(HealthTilesView(logins = 4, weak = 0, reused = 0, breached = 0, breachedHint = null, duplicates = 0, unchecked = 0, failing = 0))
        assertNull(clean[0].bad, "the logins count is no verdict")
        assertEquals(List(6) { false }, clean.drop(1).map { it.bad }, "every nought is good")
        val tiles = body(src("VaultHealthScreens.kt"), "private fun HealthTiles(")
        assertTrue("false -> MaterialTheme.colorScheme.tertiary" in tiles, "good is the ok green")
        assertFalse("colorScheme.primary" in tiles, "good is no longer the gold")
        assertTrue("true -> MaterialTheme.colorScheme.error" in tiles && "null -> MaterialTheme.colorScheme.onSurfaceVariant" in tiles)
    }

    @Test
    fun notCheckedAboveNoughtIsQuietNeverAFault() {
        val tiles = healthTiles(HealthTilesView(logins = 4, weak = 0, reused = 0, breached = 0, breachedHint = null, duplicates = 0, unchecked = 3, failing = 0))
        val notChecked = tiles.single { it.label == Placeholder.HEALTH_TILE_UNCHECKED }
        assertEquals("3", notChecked.value)
        assertNull(notChecked.bad, "a login not yet checked is not at fault: the quiet tone")
        val none = healthTiles(HealthTilesView(4, 0, 0, 0, null, 0, 0, 0)).single { it.label == Placeholder.HEALTH_TILE_UNCHECKED }
        assertEquals(false, none.bad, "nought is good")
        assertEquals(true, healthTiles(HealthTilesView(4, 0, 0, 0, null, 0, 0, 2)).single { it.label == Placeholder.HEALTH_TILE_FAILING }.bad, "Not working stays a fault")
    }

    @Test
    fun breachedNotKnownYetDrawsADashAndKeepsItsSpokenWords() {
        val tile = healthTiles(HealthTilesView(4, 0, 0, null, "run a scan", 0, 0, 0)).single { it.label == Placeholder.HEALTH_TILE_BREACHED }
        assertEquals("—", tile.value, "a dash, not a question mark")
        assertNull(tile.bad, "the quiet tone")
        assertEquals("run a scan", tile.hint)
        val made = body(src("VaultHealthScreens.kt"), "internal fun healthTiles(")
        assertTrue("breached?.toString() ?: \"—\"" in made, "drawn")
        assertTrue("spoken = breached?.toString() ?: \"?\"" in made, "the screen reader's words are today's")
        val tiles = body(src("VaultHealthScreens.kt"), "private fun HealthTiles(")
        assertTrue("contentDescription = label.shown() + \": \" + tile.spoken + (tile.hint?.let { \" · \$it\" } ?: \"\")" in tiles, "one announcement per tile, from the spoken value")
        assertTrue("Text(tile.value, style = MaterialTheme.typography.titleMedium, color = tone)" in tiles, "the drawn value")
    }
}
