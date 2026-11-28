package io.silencelen.andvari.core.app.engine

import io.silencelen.andvari.core.app.AccountPrompt
import io.silencelen.andvari.core.app.VaultActionResult
import io.silencelen.andvari.core.app.fake.FakeDesktopAppApi
import io.silencelen.andvari.core.app.fake.FakeScene
import io.silencelen.andvari.core.app.fake.FakeScenes
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * The stand-in engine's shared vaults over a copy stopped at a jump of its server's change counter answer as the
 * engine's do: an ask refused before any request answers the stop's own member and changes nothing, while any other
 * stop (a fork, a damaged pin) answers FAILED as before, and a copy that is not stopped goes on as before.
 */
class StandInSharedVaultsOverAStopTest {
    /** The scene of [StoppedCopyWalkOnFakeTest], before its stop. */
    private suspend fun vaultsScene(): FakeDesktopAppApi {
        val f = FakeScenes.desktopAt(FakeScene.VAULTS)
        assertEquals(VaultActionResult.DONE, f.vaults.createVault("Family"))
        return f
    }

    private fun rows(f: FakeDesktopAppApi) = f.snapshot.account?.vaults.orEmpty()

    private fun held(f: FakeDesktopAppApi) = assertNotNull(f.session).account.vaults.map { it.vaultId }

    private fun incoming(f: FakeDesktopAppApi): AccountPrompt.IncomingVault =
        assertNotNull(f.snapshot.account?.prompts?.filterIsInstance<AccountPrompt.IncomingVault>()?.singleOrNull())

    @Test fun aVaultCreatedOverACopyStoppedAtAJumpAnswersTheStopAndMakesNothing() = runBlocking<Unit> {
        val f = vaultsScene()
        f.script.jumpStopsTheCopy()
        val shown = rows(f)
        val kept = held(f)
        assertEquals(VaultActionResult.SERVER_STOPPED, f.vaults.createVault("Travel"))
        assertEquals(shown, rows(f), "no vault a screen would draw")
        assertEquals(kept, held(f), "no vault made")
        assertTrue(rows(f).none { it.name == "Travel" })
    }

    @Test fun aVaultCreatedOverACopyStoppedAtAJumpLeavesTheWholeSnapshotAsItWas() = runBlocking<Unit> {
        val f = vaultsScene()
        f.script.jumpStopsTheCopy()
        val before = f.snapshot
        val kept = held(f)
        assertEquals(VaultActionResult.SERVER_STOPPED, f.vaults.createVault("Travel"))
        assertEquals(before, f.snapshot, "the whole snapshot a screen draws is unchanged")
        assertEquals(kept, held(f))
    }

    @Test fun aVaultCreatedOverAJumpStopWithTheClockAheadAnswersTheStopAndMakesNothing() = runBlocking<Unit> {
        val f = vaultsScene()
        f.script.jumpStopsTheCopy()
        f.script.clockAhead = true
        val kept = held(f)
        assertEquals(VaultActionResult.SERVER_STOPPED, f.vaults.createVault("Travel"))
        assertEquals(kept, held(f))
    }

    @Test fun aVaultCreatedOverAJumpStopWithNoSpaceForVaultsAnswersTheStopAndMakesNothing() = runBlocking<Unit> {
        val f = vaultsScene()
        f.script.jumpStopsTheCopy()
        f.script.noSpaceForVaults = true
        val kept = held(f)
        assertEquals(VaultActionResult.SERVER_STOPPED, f.vaults.createVault("Travel"))
        assertEquals(kept, held(f))
    }

    @Test fun aVaultCreatedAfterAJumpStopEndsBecauseKeepingSignedInIsOffIsMade() = runBlocking<Unit> {
        val f = vaultsScene()
        f.script.jumpStopsTheCopy()
        f.script.keepSignedInTurnedOff()
        val before = held(f).size
        assertEquals(VaultActionResult.DONE, f.vaults.createVault("Travel"))
        assertEquals(before + 1, held(f).size)
    }

    @Test fun aVaultCreatedOverACopyNotStoppedIsMade() = runBlocking<Unit> {
        val f = vaultsScene()
        val before = held(f).size
        assertEquals(VaultActionResult.DONE, f.vaults.createVault("Travel"))
        assertEquals(before + 1, held(f).size)
        assertTrue(rows(f).any { it.name == "Travel" })
    }

    @Test fun aVaultCreatedOverAForkOrADamagedPinAnswersFailedAndMakesNothing() = runBlocking<Unit> {
        val forked = vaultsScene()
        forked.script.cardForked()
        val forkedKept = held(forked)
        assertEquals(VaultActionResult.FAILED, forked.vaults.createVault("Travel"))
        assertEquals(forkedKept, held(forked))
        assertTrue(rows(forked).none { it.name == "Travel" })

        val damaged = vaultsScene()
        damaged.script.pinRecordDamaged(null)
        val damagedKept = held(damaged)
        assertEquals(VaultActionResult.FAILED, damaged.vaults.createVault("Travel"))
        assertEquals(damagedKept, held(damaged))
        assertTrue(rows(damaged).none { it.name == "Travel" })
    }

    @Test fun anIncomingVaultAnsweredOverACopyStoppedAtAJumpAnswersTheStopAndTheInvitationStays() = runBlocking<Unit> {
        val f = FakeScenes.desktopAt(FakeScene.PROMPTS)
        f.script.jumpStopsTheCopy()
        val prompt = incoming(f)
        val shown = rows(f)
        assertEquals(VaultActionResult.SERVER_STOPPED, f.vaults.acceptIncoming(prompt))
        assertEquals(prompt, incoming(f), "the invitation stays")
        assertEquals(VaultActionResult.SERVER_STOPPED, f.vaults.declineIncoming(prompt))
        assertEquals(prompt, incoming(f), "the invitation stays")
        assertEquals(shown, rows(f))
    }

    @Test fun anIncomingVaultAnsweredOverAForkAnswersFailedAndTheInvitationStays() = runBlocking<Unit> {
        val f = FakeScenes.desktopAt(FakeScene.PROMPTS)
        f.script.cardForked()
        val prompt = incoming(f)
        assertEquals(VaultActionResult.FAILED, f.vaults.acceptIncoming(prompt))
        assertEquals(VaultActionResult.FAILED, f.vaults.declineIncoming(prompt))
        assertEquals(prompt, incoming(f), "the invitation stays")
    }
}
