package io.silencelen.andvari.core.app.fake

import io.silencelen.andvari.core.app.AccountPrompt
import io.silencelen.andvari.core.app.VaultActionResult
import io.silencelen.andvari.core.app.account
import io.silencelen.andvari.core.app.await
import io.silencelen.andvari.core.app.hasPrompt
import io.silencelen.andvari.core.app.prompt
import io.silencelen.andvari.core.app.scriptServer
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/** The fake's accept that waits for this device's read of the vault's history, as the engine's. */
class FakeAcceptWaitsTest {

    /** The account the fake is signed in to, as the world holds it. */
    private fun FakeAppApi.me(): FakeAccount =
        assertNotNull(scriptServer(assertNotNull(snapshot.instance).label.origin).accounts[account.email])

    private fun FakeAppApi.listed(vaultId: String): Boolean = account.vaults.any { it.vaultId == vaultId }

    /** An invitation on show, accepted while the read waits: the answer waits, and nothing of the vault is shown. */
    private fun waiting(): Pair<FakeAppApi, String> {
        val app = FakeScenes.at(FakeScene.PROMPTS)
        val prompt = app.prompt<AccountPrompt.IncomingVault>()
        app.script.acceptWaitsForRead = true
        assertEquals(VaultActionResult.ACCEPT_WAITS, await { app.vaults.acceptIncoming(prompt) }, "the accept waits for its read")
        assertFalse(app.hasPrompt<AccountPrompt.IncomingVault>(), "the invitation is gone")
        assertFalse(app.listed(prompt.vaultId), "the vault is not listed while it waits")
        return app to prompt.vaultId
    }

    @Test
    fun aWaitingAcceptIsListedOnceItsReadCompletes() {
        val (app, vaultId) = waiting()
        app.script.acceptReadCompletes()
        assertTrue(app.listed(vaultId), "listed after the read")
        assertFalse(app.hasPrompt<AccountPrompt.IncomingVault>(), "and nothing is asked")
    }

    /** A vault the account declined and the owner then added it to again: accepted while the read waits, it is listed once the read completes. */
    @Test
    fun aWaitingAcceptOfAVaultTheOwnerAddedAgainIsListedOnceItsReadCompletes() {
        val app = FakeScenes.at(FakeScene.PROMPTS)
        val first = app.prompt<AccountPrompt.IncomingVault>()
        assertEquals(VaultActionResult.DONE, await { app.vaults.declineIncoming(first) })
        val me = app.me()
        app.script.ownerAddsAgain(me.vaults.first { it.vaultId == first.vaultId })
        val second = app.prompt<AccountPrompt.IncomingVault>()
        app.script.acceptWaitsForRead = true
        assertEquals(VaultActionResult.ACCEPT_WAITS, await { app.vaults.acceptIncoming(second) }, "the accept waits for its read")
        assertFalse(app.listed(first.vaultId), "not listed while it waits")
        app.script.acceptReadCompletes()
        assertFalse(app.hasPrompt<AccountPrompt.IncomingVault>(), "nothing is asked")
        assertTrue(app.listed(first.vaultId), "an accepted vault the account was added to again is listed after the read")
    }

    /** The owner removed the account from the vault while its accept waited: the completed read takes nothing. */
    @Test
    fun aVaultTheAccountWasRemovedFromWhileItsAcceptWaitedIsNotListedAfterTheRead() {
        val (app, vaultId) = waiting()
        val me = app.me()
        val vault = me.vaults.first { it.vaultId == vaultId }
        vault.members.removeAll { it.userId == me.userId }
        app.script.acceptReadCompletes()
        assertFalse(app.listed(vaultId), "a vault the account is no longer in is not listed")
        assertFalse(app.hasPrompt<AccountPrompt.IncomingVault>(), "and nothing is asked")
    }
}
