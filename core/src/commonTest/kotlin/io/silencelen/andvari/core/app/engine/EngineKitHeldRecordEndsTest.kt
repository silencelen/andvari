package io.silencelen.andvari.core.app.engine

import io.silencelen.andvari.core.app.AppPhase
import io.silencelen.andvari.core.app.AppPlatform
import io.silencelen.andvari.core.app.CodeResult
import io.silencelen.andvari.core.app.CreateAccountResult
import io.silencelen.andvari.core.app.EntryScreen
import io.silencelen.andvari.core.app.KitAside
import io.silencelen.andvari.core.app.KitConfirmResult
import io.silencelen.andvari.core.app.KitScreen
import io.silencelen.andvari.core.app.KitStep
import io.silencelen.andvari.core.app.NewAccountInput
import io.silencelen.andvari.core.app.PasswordChangeResult
import io.silencelen.andvari.core.app.RecoveryChangeResult
import io.silencelen.andvari.core.app.ServerResult
import io.silencelen.andvari.core.app.SignUpStartResult
import io.silencelen.andvari.core.client.MemoryDeviceState
import io.silencelen.andvari.core.client.onboard.FakeInstance
import io.silencelen.andvari.core.client.session.BearerTransport
import io.silencelen.andvari.core.crypto.createCryptoProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * The record of a Settings kit kept on the device ends where the kit can no longer be kept: when the account's keys are
 * gone at the moment the kit moves on to its check, and when the master password is changed on this device.
 */
class EngineKitHeldRecordEndsTest {
    private val crypto = createCryptoProvider()
    private val strong = "correct horse Battery 9 staple"

    private fun app(server: FakeInstance, state: MemoryDeviceState): EngineAppApi = EngineAppApi(
        AppEngine(AppPlatform.ANDROID, "Pixel", BearerTransport(mapOf(server.origin to server)), state, MemoryDeviceState(), crypto, { server.now },
            baked = null, storeBuild = false, stores = null, main = Dispatchers.Unconfined, work = Dispatchers.Unconfined),
    ).also { it.start() }

    private inline fun <reified T : EntryScreen> EngineAppApi.at(): T = assertIs<T>(snapshot.entry, "on ${snapshot.entry}")

    private suspend fun signUp(server: FakeInstance, state: MemoryDeviceState): EngineAppApi {
        val a = app(server, state)
        a.entry.openOwnServer(a.at())
        assertEquals(ServerResult.DONE, a.entry.submitServerAddress(a.at(), "h.example"))
        assertEquals(ServerResult.DONE, a.entry.confirmTrustGate(a.at()))
        assertEquals(ServerResult.DONE, a.entry.createAccountHere(a.at()))
        assertEquals(SignUpStartResult.DONE, a.entry.startSignUp(a.at(), "alice@example.com", true))
        assertEquals(CodeResult.DONE, a.entry.verifySignUpCode(a.at(), "482915"))
        assertEquals(CreateAccountResult.DONE, a.entry.createAccount(a.at(), NewAccountInput("", "Alice", strong, true)))
        val kit = a.at<EntryScreen.Kit>()
        val doc = assertNotNull(a.kit.kitDocument(kit.kit))
        a.kit.proceedToConfirm(kit.kit)
        val confirm = a.at<EntryScreen.Kit>().kit
        assertEquals(KitConfirmResult.DONE, a.kit.confirmKit(confirm, confirm.groupsToType.map { doc.groups[it - 1] }))
        assertEquals(AppPhase.UNLOCKED, a.snapshot.phase)
        return a
    }

    private fun settingsKit(a: EngineAppApi): KitScreen = assertNotNull(a.snapshot.account?.kit, "a kit on show in Settings")

    private fun records(state: MemoryDeviceState): List<String> = state.keys().filter { it.startsWith(EngineKit.HELD_KEY) }

    @Test fun aKitTakenToItsCheckWhenTheAccountsKeysAreGoneLeavesNoRecordOfItsReveal() = runBlocking<Unit> {
        val server = FakeInstance(crypto)
        val state = MemoryDeviceState()
        val a = signUp(server, state)
        assertEquals(RecoveryChangeResult.DONE, a.recovery.makeKit(strong))
        val reveal = settingsKit(a)
        assertEquals(KitStep.REVEAL, reveal.step)
        assertEquals(1, records(state).size, "the kit is kept from its making")
        // The keys go under the kit without the engine's own lock: nothing can be sealed at the check now.
        a.keeper.lock()
        a.kit.proceedToConfirm(reveal)
        assertEquals(emptyList(), records(state), "no record that could bring the reveal back is left")
    }

    @Test fun aMasterPasswordChangeOnThisDeviceWipesTheKeptKit() = runBlocking<Unit> {
        val server = FakeInstance(crypto)
        val state = MemoryDeviceState()
        val a = signUp(server, state)
        assertEquals(RecoveryChangeResult.DONE, a.recovery.makeKit(strong))
        assertEquals(KitAside.REVEAL_HELD, a.kit.setKitAside(settingsKit(a)))
        assertEquals(1, records(state).size, "the kit set aside is kept on the device")
        assertEquals(PasswordChangeResult.DONE, a.settings.changeMasterPassword(strong, "another Battery 7 horse staple"))
        assertEquals(emptyList(), records(state), "the kept kit goes with the old password")
        assertTrue(a.snapshot.account?.heldKitWaiting != true, "nothing waits in Settings")
    }
}
