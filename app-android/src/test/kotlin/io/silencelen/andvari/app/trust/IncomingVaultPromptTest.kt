package io.silencelen.andvari.app.trust

import io.silencelen.andvari.core.app.AccountPrompt
import io.silencelen.andvari.core.app.AppPlatform
import io.silencelen.andvari.core.app.SharedVaultRow
import io.silencelen.andvari.core.app.Trouble
import io.silencelen.andvari.core.app.VaultLogState
import io.silencelen.andvari.core.app.fake.FakeAppApi
import io.silencelen.andvari.core.app.fake.FakeScene
import io.silencelen.andvari.core.app.fake.FakeScenes
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * A vault someone shares with this account shows on the account screen as a line with Accept and Decline once the
 * sender is known here. A stranger's vault waits for a connection, a known sender's for a confirmation on this device.
 * Nothing is taken in unasked, and what a press leaves behind is the screen's to show.
 */
class IncomingVaultPromptTest {
    private fun at(scene: FakeScene): Pair<FakeAppApi, TrustModel> {
        val fake = FakeScenes.onPlatform(AppPlatform.ANDROID, scene)
        val m = TrustModel(fake, CoroutineScope(Dispatchers.Unconfined), BuildConstants.JOIN_BASE, { 0L })
        m.onSnapshot(fake.snapshot)
        return fake to m
    }

    private fun account(api: FakeAppApi) = assertNotNull(api.snapshot.account)

    private fun incoming(api: FakeAppApi) = account(api).prompts.filterIsInstance<AccountPrompt.IncomingVault>()

    private fun row(api: FakeAppApi, name: String): SharedVaultRow? = account(api).vaults.firstOrNull { it.name == name }

    @Test
    fun acceptingTheWaitingVaultTakesItInAndTheLineLeavesTheScreen() {
        val (api, m) = at(FakeScene.PROMPTS)
        val p = incoming(api).single { it.vaultName == "Holiday" }
        assertEquals("Bo", p.from)
        assertNull(row(api, "Holiday"), "not taken in before the person says so")
        m.run({ vaults.acceptIncoming(p) })
        m.onSnapshot(api.snapshot)
        assertTrue(incoming(api).none { it.vaultName == "Holiday" }, "the line is gone")
        assertEquals(VaultLogState.VERIFIED, assertNotNull(row(api, "Holiday"), "the vault is listed").log)
        assertNull(m.saidOn(api.snapshot), "nothing refused")
    }

    @Test
    fun decliningTheWaitingVaultKeepsItOffTheListAndSaysNothingWrong() {
        val (api, m) = at(FakeScene.PROMPTS)
        val p = incoming(api).single { it.vaultName == "Holiday" }
        m.run({ vaults.declineIncoming(p) })
        m.onSnapshot(api.snapshot)
        assertTrue(incoming(api).none { it.vaultName == "Holiday" }, "the line is gone")
        assertNull(row(api, "Holiday"), "the vault is not listed")
        assertNull(m.saidOn(api.snapshot), "nothing refused")
    }

    @Test
    fun aStrangersVaultOffersNoAcceptAndAnAnswerToAnOldLineIsRefused() {
        val (api, m) = at(FakeScene.VAULT_STATES)
        val stranger = account(api).vaults.single { it.log == VaultLogState.CONNECT_FIRST }
        assertNotNull(stranger.connectFirstLine, "the row says to connect first")
        assertNull(stranger.senderToConfirm, "no one to confirm here")
        assertTrue(incoming(api).none { it.from == "Mallory" }, "no accept line for a stranger")
        // A line that was answered once is not answerable again: nothing happens the second time.
        val (api2, m2) = at(FakeScene.PROMPTS)
        val p = incoming(api2).single { it.vaultName == "Holiday" }
        m2.run({ vaults.declineIncoming(p) })
        m2.onSnapshot(api2.snapshot)
        m2.run({ vaults.acceptIncoming(p) })
        m2.onSnapshot(api2.snapshot)
        assertNull(row(api2, "Holiday"), "the old line did not take the vault in")
        assertNotNull(m2.saidOn(api2.snapshot), "the person is told it was not done")
    }

    @Test
    fun confirmingTheSenderOnThisDeviceTurnsTheRowIntoALineThatCanBeAccepted() {
        val (api, m) = at(FakeScene.VAULT_STATES)
        val waiting = account(api).vaults.single { it.log == VaultLogState.CONFIRM_FIRST }
        val sender = assertNotNull(waiting.senderToConfirm, "the row names who to confirm")
        assertEquals("Dee", sender.label)
        assertTrue(incoming(api).none { it.from == "Dee" }, "no accept line before the confirming")
        m.run({ contacts.confirmOnThisDevice(sender) })
        m.onSnapshot(api.snapshot)
        val p = assertNotNull(incoming(api).singleOrNull { it.from == "Dee" }, "the row became a line")
        assertEquals("Trips", p.vaultName)
        m.run({ vaults.acceptIncoming(p) })
        m.onSnapshot(api.snapshot)
        assertTrue(incoming(api).none { it.from == "Dee" })
        assertEquals(VaultLogState.VERIFIED, assertNotNull(row(api, "Trips")).log)
    }

    @Test
    fun aRefusedAcceptKeepsTheLineAndTheVaultOutAndTheScreenSaysSo() {
        val (api, m) = at(FakeScene.PROMPTS)
        val p = incoming(api).single { it.vaultName == "Holiday" }
        api.script.failNext(Trouble.FAILED)
        m.run({ vaults.acceptIncoming(p) })
        m.onSnapshot(api.snapshot)
        assertNotNull(m.saidOn(api.snapshot), "the refusal is said")
        assertTrue(incoming(api).any { it.vaultName == "Holiday" }, "the line stays to be answered again")
        assertNull(row(api, "Holiday"))
        // Asked again, it goes through.
        m.run({ vaults.acceptIncoming(incoming(api).single { it.vaultName == "Holiday" }) })
        m.onSnapshot(api.snapshot)
        assertNotNull(row(api, "Holiday"))
    }

    @Test
    fun bothButtonsAreOnTheLineAndWaitWhileTheAppIsBusy() {
        val src = File("src/main/kotlin/io/silencelen/andvari/app/trust/PeopleScreens.kt").readText()
        val branch = src.substringAfter("is AccountPrompt.IncomingVault -> {").substringBefore("\n        }")
        assertTrue("UiText.of(CopyKey.INCOMING_ACCEPT), enabled = !s.busy) { model.run({ vaults.acceptIncoming(p) }) }" in branch)
        assertTrue("UiText.of(CopyKey.INCOMING_DECLINE), enabled = !s.busy) { model.run({ vaults.declineIncoming(p) }) }" in branch)
    }
}
