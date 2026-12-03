package io.silencelen.andvari.desktop.trust

import io.silencelen.andvari.core.app.AccountPrompt
import io.silencelen.andvari.core.app.SharedVaultRow
import io.silencelen.andvari.core.app.VaultActionResult
import io.silencelen.andvari.core.app.VaultLogState
import io.silencelen.andvari.core.app.fake.FakeDesktopAppApi
import io.silencelen.andvari.core.app.fake.FakeScene
import io.silencelen.andvari.core.app.fake.FakeScenes
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Being added to a vault, on the desktop, over the stand-in: the invitation card's Accept and Decline, as the screen
 * runs them (the same intents through the same model), and the row of a vault from a sender not yet confirmed here.
 */
class IncomingVaultPressTest {

    private fun at(): Pair<FakeDesktopAppApi, TrustModel> {
        val api = FakeScenes.desktopAt(FakeScene.VAULTS)
        val m = TrustModel(api, CoroutineScope(Dispatchers.Unconfined), { 0L })
        m.onSnapshot(api.snapshot)
        return api to m
    }

    /** A contact the account is connected with on this device shares a vault named [name]. */
    private fun invited(api: FakeDesktopAppApi, name: String = "Holiday"): AccountPrompt.IncomingVault {
        val sender = assertNotNull(api.script.otherDeviceAddsContact("Eli", "iPad"))
        runBlocking { api.contacts.openContacts() }
        val row = assertNotNull(api.snapshot.account?.contacts).contacts.first { it.label == "Eli" }
        api.contacts.closeContacts()
        assertEquals(io.silencelen.andvari.core.app.PlainResult.DONE, runBlocking { api.contacts.confirmOnThisDevice(row) })
        assertNotNull(api.script.contactSharesVault(sender, name))
        return prompt(api, name)
    }

    private fun prompt(api: FakeDesktopAppApi, name: String): AccountPrompt.IncomingVault =
        assertNotNull(
            assertNotNull(api.snapshot.account).prompts.filterIsInstance<AccountPrompt.IncomingVault>().firstOrNull { it.vaultName == name },
            "an invitation to $name is on show",
        )

    private fun press(m: TrustModel, job: Job) = runBlocking { job.join() }

    private fun rows(api: FakeDesktopAppApi, name: String): List<SharedVaultRow> = assertNotNull(api.snapshot.account).vaults.filter { it.name == name }

    private fun cards(api: FakeDesktopAppApi): List<AccountPrompt.IncomingVault> =
        assertNotNull(api.snapshot.account).prompts.filterIsInstance<AccountPrompt.IncomingVault>()

    @Test
    fun acceptOnTheCardLeavesTheVaultInTheListAndNoCard() {
        val (api, m) = at()
        val p = invited(api)
        assertTrue(rows(api, "Holiday").isEmpty(), "not listed before the answer")
        press(m, m.run({ vaults.acceptIncoming(p) }))
        assertTrue(cards(api).none { it.vaultId == p.vaultId }, "the card is gone")
        assertEquals(1, rows(api, "Holiday").size, "the vault is listed")
        assertNull(m.saidOn(api.snapshot), "nothing is said: it was done")
    }

    @Test
    fun declineOnTheCardLeavesNoRowAndNoCard() {
        val (api, m) = at()
        val p = invited(api)
        press(m, m.run({ vaults.declineIncoming(p) }))
        assertTrue(cards(api).none { it.vaultId == p.vaultId }, "the card is gone")
        assertTrue(rows(api, "Holiday").isEmpty(), "no row for a vault that was declined")
        assertNull(m.saidOn(api.snapshot), "nothing is said: it was done")
    }

    @Test
    fun anAcceptThatWaitsForItsReadIsSaidByItsOwnLineAndShowsNoRowYet() {
        val (api, m) = at()
        val p = invited(api)
        api.script.acceptWaitsForRead = true
        press(m, m.run({ vaults.acceptIncoming(p) }))
        val said = assertIs<UiText.Ph>(assertNotNull(m.saidOn(api.snapshot), "the wait is said").text)
        assertEquals(Placeholder.INCOMING_ACCEPT_WAITS, said.placeholder)
        assertTrue(rows(api, "Holiday").isEmpty(), "not listed while it waits")
        assertTrue(cards(api).none { it.vaultId == p.vaultId }, "the invitation is answered")
        api.script.acceptReadCompletes()
        assertEquals(1, rows(api, "Holiday").size, "listed once the read completes")
    }

    @Test
    fun anAcceptOfAnInvitationThatIsNoLongerThereIsSaidAndAddsNoRow() {
        val (api, m) = at()
        val p = invited(api)
        press(m, m.run({ vaults.declineIncoming(p) }))
        press(m, m.run({ vaults.acceptIncoming(p) }))
        val said = assertNotNull(m.saidOn(api.snapshot), "the answer is said")
        assertEquals(VaultActionResult.STALE, said.result)
        assertTrue(saidAsTrouble(said.result), "drawn as a trouble")
        assertTrue(rows(api, "Holiday").isEmpty(), "still no row")
    }

    @Test
    fun aVaultFromAnUnconfirmedSenderAsksToConfirmThemAndTheCardComesAfter() {
        val (api, m) = at()
        val dee = assertNotNull(api.script.otherDeviceAddsContact("Dee", "iPad"))
        assertNotNull(api.script.contactSharesVault(dee, "Trips"))
        val row = assertNotNull(api.snapshot.account).vaults.single { it.log == VaultLogState.CONFIRM_FIRST }
        assertEquals(VaultLogState.CONFIRM_FIRST, row.log)
        val line = assertNotNull(logStateLine(row), "the row says why")
        assertEquals(ApprovedCopy.words("INCOMING_CONFIRM_FIRST.body", "Dee"), line.shown())
        val sender = assertNotNull(row.senderToConfirm, "the row offers the sender to confirm")
        assertTrue(cards(api).none { it.vaultName == "Trips" }, "no card before the confirmation")
        press(m, m.run({ contacts.confirmOnThisDevice(sender) }))
        assertEquals("Dee", prompt(api, "Trips").from, "the card comes once they are confirmed")
        assertFalse(assertNotNull(api.snapshot.account).vaults.any { it.log == VaultLogState.CONFIRM_FIRST },"the row no longer waits on them")
    }
}
