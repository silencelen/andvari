package io.silencelen.andvari.app.trust

import io.silencelen.andvari.core.app.AppPhase
import io.silencelen.andvari.core.app.AppPlatform
import io.silencelen.andvari.core.app.VaultLogState
import io.silencelen.andvari.core.app.fake.FakeAppApi
import io.silencelen.andvari.core.app.fake.FakeScene
import io.silencelen.andvari.core.app.fake.FakeScenes
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import java.io.File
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
    private fun unlocked(): FakeAppApi {
        val api = FakeScenes.onPlatform(AppPlatform.ANDROID, FakeScene.VAULT_STATES)
        val m = TrustModel(api, CoroutineScope(Dispatchers.Unconfined), BuildConstants.JOIN_BASE, { 0L }, { false }, {}).also { it.onSnapshot(api.snapshot) }
        if (api.snapshot.phase == AppPhase.LOCKED) m.run({ unlock(assertNotNull(snapshot.locked), FakeScenes.PASSWORD) })
        assertEquals(AppPhase.UNLOCKED, api.snapshot.phase)
        return api
    }

    private fun row(api: FakeAppApi, log: VaultLogState) = assertNotNull(api.snapshot.account).vaults.first { it.log == log }

    @Test
    fun aHeldRowWithUnsavedChangesDrawsNoDate_andOneWithNoneDrawsItsDay() {
        val api = unlocked()
        for (log in listOf(VaultLogState.REMOVED, VaultLogState.PURGED)) {
            val dated = row(api, log)
            assertTrue(dated.heldUntilMs > 0 && !dated.heldKeepsUnsaved, log.name)
            assertEquals(Placeholder.VAULT_HELD_UNTIL, assertIs<UiText.Ph>(assertNotNull(heldUntilLine(dated), log.name)).placeholder)
        }

        api.script.publicInstance.accounts.values.flatMap { it.vaults }.first { it.log == VaultLogState.REMOVED }.heldKeepsUnsaved = true
        api.script.changed()
        val unsaved = row(api, VaultLogState.REMOVED)
        assertTrue(unsaved.heldKeepsUnsaved)
        assertNull(heldUntilLine(unsaved), "no day where the shared code gives none")
        assertTrue(mustWarnBeforeCopy(unsaved), "still a held row")
        assertNotNull(heldUntilLine(row(api, VaultLogState.PURGED)), "the other held row keeps its day")

        // The row's lines draw the day only through that function.
        val screens = File("src/main/kotlin/io/silencelen/andvari/app/trust/VaultScreens.kt").readText()
        assertTrue(screens.contains("heldUntilLine(v)?.let { Quiet(it) }"))
        assertEquals(1, Regex("Placeholder\\.VAULT_HELD_UNTIL").findAll(screens).count(), "the day is drawn in one place")
    }
}
