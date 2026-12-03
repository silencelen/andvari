package io.silencelen.andvari.desktop.trust

import io.silencelen.andvari.core.app.VaultLogState
import io.silencelen.andvari.core.app.fake.FakeDesktopAppApi
import io.silencelen.andvari.core.app.fake.FakeScene
import io.silencelen.andvari.core.app.fake.FakeScenes
import java.io.File
import java.text.DateFormat
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * A vault in the holding area whose copy holds changes not saved elsewhere has no end date: its row draws no day there,
 * and stays a held row (a copy out of it still warns first). With nothing waiting, its day is drawn as before.
 */
class HeldRowDateTest {
    private val date = DateFormat.getDateInstance(DateFormat.MEDIUM)

    private fun row(api: FakeDesktopAppApi, log: VaultLogState) = assertNotNull(api.snapshot.account).vaults.first { it.log == log }

    @Test
    fun aHeldRowWithUnsavedChangesDrawsNoDate_andOneWithNoneDrawsItsDay() {
        val api = FakeScenes.desktopAt(FakeScene.VAULT_STATES)
        for (log in listOf(VaultLogState.REMOVED, VaultLogState.PURGED)) {
            val dated = row(api, log)
            assertTrue(dated.heldUntilMs > 0 && !dated.heldKeepsUnsaved, log.name)
            assertEquals(Placeholder.VAULT_HELD_UNTIL, assertIs<UiText.Ph>(assertNotNull(heldUntilLine(dated, date), log.name)).placeholder)
        }

        api.script.publicInstance.accounts.values.flatMap { it.vaults }.first { it.log == VaultLogState.REMOVED }.heldKeepsUnsaved = true
        api.script.changed()
        val unsaved = row(api, VaultLogState.REMOVED)
        assertTrue(unsaved.heldKeepsUnsaved)
        assertNull(heldUntilLine(unsaved, date), "no day where the shared code gives none")
        assertTrue(mustWarnBeforeCopy(unsaved), "still a held row")
        assertNotNull(heldUntilLine(row(api, VaultLogState.PURGED), date), "the other held row keeps its day")

        // The row's lines draw the day only through that function.
        val screens = File("src/main/kotlin/io/silencelen/andvari/desktop/trust/VaultScreens.kt").readText()
        assertTrue(screens.contains("heldUntilLine(v, date)?.let { Quiet(it) }"))
        assertEquals(1, Regex("Placeholder\\.VAULT_HELD_UNTIL").findAll(screens).count(), "the day is drawn in one place")
    }
}
