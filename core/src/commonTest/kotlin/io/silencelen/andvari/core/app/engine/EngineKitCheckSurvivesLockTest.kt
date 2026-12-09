package io.silencelen.andvari.core.app.engine

import io.silencelen.andvari.core.app.AppPhase
import io.silencelen.andvari.core.app.AppPlatform
import io.silencelen.andvari.core.app.CodeResult
import io.silencelen.andvari.core.app.CopyKey
import io.silencelen.andvari.core.app.CreateAccountResult
import io.silencelen.andvari.core.app.EntryScreen
import io.silencelen.andvari.core.app.KitConfirmResult
import io.silencelen.andvari.core.app.KitReason
import io.silencelen.andvari.core.app.KitScreen
import io.silencelen.andvari.core.app.KitStep
import io.silencelen.andvari.core.app.NewAccountInput
import io.silencelen.andvari.core.app.PlainResult
import io.silencelen.andvari.core.app.RecoveryChangeResult
import io.silencelen.andvari.core.app.ServerResult
import io.silencelen.andvari.core.app.SignUpStartResult
import io.silencelen.andvari.core.app.VaultUnlockResult
import io.silencelen.andvari.core.client.MemoryDeviceState
import io.silencelen.andvari.core.client.onboard.FakeInstance
import io.silencelen.andvari.core.client.session.BearerTransport
import io.silencelen.andvari.core.crypto.createCryptoProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The kit check over the real engine: three wrong entries void the kit and the next kit is a new one, and a kit made in
 * Settings that reached its check comes back to that check after a lock and an unlock, sealed while locked.
 */
class EngineKitCheckSurvivesLockTest {
    private val crypto = createCryptoProvider()
    private val strong = "correct horse Battery 9 staple"

    private fun app(server: FakeInstance, transport: BearerTransport): EngineAppApi = EngineAppApi(
        AppEngine(AppPlatform.ANDROID, "Pixel", transport, MemoryDeviceState(), MemoryDeviceState(), crypto, { server.now }, baked = null, storeBuild = false,
            stores = null, main = Dispatchers.Unconfined, work = Dispatchers.Unconfined),
    ).also { it.start() }

    private inline fun <reified T : EntryScreen> EngineAppApi.at(): T = assertIs<T>(snapshot.entry, "on ${snapshot.entry}")

    private suspend fun confirmEntryKit(a: EngineAppApi) {
        val kit = a.at<EntryScreen.Kit>()
        val doc = assertNotNull(a.kit.kitDocument(kit.kit))
        a.kit.proceedToConfirm(kit.kit)
        val confirm = a.at<EntryScreen.Kit>().kit
        assertEquals(KitConfirmResult.DONE, a.kit.confirmKit(confirm, confirm.groupsToType.map { doc.groups[it - 1] }))
    }

    private suspend fun signUp(server: FakeInstance): EngineAppApi {
        val a = app(server, BearerTransport(mapOf(server.origin to server)))
        a.entry.openOwnServer(a.at())
        assertEquals(ServerResult.DONE, a.entry.submitServerAddress(a.at(), "h.example"))
        assertEquals(ServerResult.DONE, a.entry.confirmTrustGate(a.at()))
        assertEquals(ServerResult.DONE, a.entry.createAccountHere(a.at()))
        assertEquals(SignUpStartResult.DONE, a.entry.startSignUp(a.at(), "alice@example.com", true))
        assertEquals(CodeResult.DONE, a.entry.verifySignUpCode(a.at(), "482915"))
        assertEquals(CreateAccountResult.DONE, a.entry.createAccount(a.at(), NewAccountInput("", "Alice", strong, true)))
        confirmEntryKit(a)
        assertEquals(AppPhase.UNLOCKED, a.snapshot.phase)
        return a
    }

    private fun settingsKit(a: EngineAppApi): KitScreen = assertNotNull(a.snapshot.account?.kit, "a kit on show in Settings")

    /** A new kit made in Settings, revealed: its groups. */
    private suspend fun makeSettingsKit(a: EngineAppApi): List<String> {
        assertEquals(RecoveryChangeResult.DONE, a.recovery.makeKit(strong))
        val kit = settingsKit(a)
        assertEquals(KitStep.REVEAL, kit.step)
        return assertNotNull(a.kit.kitDocument(kit)).groups
    }

    /** Groups that are never the ones asked: each asked group answered with its neighbour. */
    private fun wrongFor(screen: KitScreen, groups: List<String>): List<String> = screen.groupsToType.map { groups[it % groups.size] }

    @Test fun threeWrongEntriesVoidTheKitAndTheNextKitIsANewOneThatSaysSo() = runBlocking<Unit> {
        val server = FakeInstance(crypto)
        val a = signUp(server)
        val first = makeSettingsKit(a)
        a.kit.proceedToConfirm(settingsKit(a))
        repeat(2) {
            val s = settingsKit(a)
            assertEquals(KitConfirmResult.MISMATCH, a.kit.confirmKit(s, wrongFor(s, first)))
            assertEquals(KitStep.CONFIRM, settingsKit(a).step)
        }
        val third = settingsKit(a)
        assertEquals(KitConfirmResult.MISMATCH, a.kit.confirmKit(third, wrongFor(third, first)))
        // The old kit is never on show again: no reveal of it, no way back to it.
        val after = settingsKit(a)
        assertEquals(KitStep.NOT_MADE, after.step)
        assertTrue(after.checkFailed)
        assertNull(a.kit.kitDocument(after))
        a.kit.showKitAgain(after)
        assertNull(a.kit.kitDocument(settingsKit(a)))
        // The new kit replaces the old one at the server the moment it is made, and its reveal says so.
        assertEquals(KitConfirmResult.DONE, a.kit.retryKit(settingsKit(a), strong))
        val fresh = settingsKit(a)
        assertEquals(KitStep.REVEAL, fresh.step)
        assertFalse(fresh.checkFailed)
        assertEquals(CopyKey.KIT_NEW_AFTER_THREE_WRONG, fresh.earlierKitVoidLine)
        val second = assertNotNull(a.kit.kitDocument(fresh)).groups
        assertNotEquals(first, second)
        // The old kit's groups do not pass the new kit's check; the new kit's do.
        a.kit.proceedToConfirm(fresh)
        val check = settingsKit(a)
        assertEquals(KitConfirmResult.MISMATCH, a.kit.confirmKit(check, check.groupsToType.map { first[it - 1] }))
        val again = settingsKit(a)
        assertEquals(KitConfirmResult.DONE, a.kit.confirmKit(again, again.groupsToType.map { second[it - 1] }))
        assertTrue(a.keeper.session!!.recoveryConfirmed)
    }

    @Test fun aSettingsKitAtTheCheckComesBackToTheSameCheckAfterALockAndAnUnlock() = runBlocking<Unit> {
        val server = FakeInstance(crypto)
        val a = signUp(server)
        val groups = makeSettingsKit(a)
        a.kit.proceedToConfirm(settingsKit(a))
        val s = settingsKit(a)
        assertEquals(KitConfirmResult.MISMATCH, a.kit.confirmKit(s, wrongFor(s, groups)))
        val asked = settingsKit(a).groupsToType
        a.lock()
        assertEquals(AppPhase.LOCKED, a.snapshot.phase)
        assertNull(a.snapshot.account?.kit)
        assertNull(a.snapshot.entry as? EntryScreen.Kit)
        assertEquals(VaultUnlockResult.DONE, a.unlock(a.snapshot.locked!!, strong))
        // Back at the check of the same kit, before the vault: the same groups asked, the wrong entry still counted.
        val back = a.at<EntryScreen.Kit>().kit
        assertEquals(AppPhase.ENTRY, a.snapshot.phase)
        assertEquals(KitStep.CONFIRM, back.step)
        assertEquals(KitReason.MADE_IN_SETTINGS, back.reason)
        assertEquals(asked, back.groupsToType)
        assertEquals(1, back.failedTries)
        assertEquals(CopyKey.KIT_CHECK_RESUMED, back.resumedLine)
        assertNull(back.earlierKitVoidLine)
        assertNull(a.kit.kitDocument(back), "the check never reveals the kit")
        assertEquals(KitConfirmResult.DONE, a.kit.confirmKit(back, asked.map { groups[it - 1] }))
        assertEquals(AppPhase.UNLOCKED, a.snapshot.phase)
        assertTrue(a.keeper.session!!.recoveryConfirmed)
        assertNull(a.kitFlow.heldSealed)
    }

    @Test fun aSettingsKitStillAtItsRevealIsHeldSealedAtALockAndComesBackOnItsReveal() = runBlocking<Unit> {
        val server = FakeInstance(crypto)
        val a = signUp(server)
        val groups = makeSettingsKit(a)
        a.lock()
        assertNull(a.kitFlow.accountKit())
        assertFalse(a.kitFlow.holdsKitInTheClear)
        val sealed = assertNotNull(a.kitFlow.heldSealed)
        for (g in groups) assertFalse(contains(sealed, g.encodeToByteArray()), "a group of the kit in the held bytes")
        assertEquals(VaultUnlockResult.DONE, a.unlock(a.snapshot.locked!!, strong))
        val kit = a.at<EntryScreen.Kit>().kit
        assertEquals(KitReason.MADE_IN_SETTINGS, kit.reason)
        assertEquals(KitStep.REVEAL, kit.step)
        assertEquals(CopyKey.KIT_REVEAL_RESUMED, kit.resumedLine)
        assertNull(kit.earlierKitVoidLine)
        assertEquals(groups, assertNotNull(a.kit.kitDocument(kit)).groups)
    }

    @Test fun whileLockedTheEngineHoldsTheKitOnlySealedAndNothingOfItInTheClear() = runBlocking<Unit> {
        val server = FakeInstance(crypto)
        val a = signUp(server)
        val groups = makeSettingsKit(a)
        a.kit.proceedToConfirm(settingsKit(a))
        a.lock()
        assertNull(a.kitFlow.entryScreen)
        assertNull(a.kitFlow.accountKit())
        assertFalse(a.kitFlow.holdsKitInTheClear)
        val sealed = assertNotNull(a.kitFlow.heldSealed)
        for (g in groups) assertFalse(contains(sealed, g.encodeToByteArray()), "a group of the kit in the held bytes")
        assertFalse(contains(sealed, groups.joinToString("").encodeToByteArray()))
    }

    @Test fun aSignOutWipesTheHeldCheck() = runBlocking<Unit> {
        val server = FakeInstance(crypto)
        val a = signUp(server)
        makeSettingsKit(a)
        a.kit.proceedToConfirm(settingsKit(a))
        a.lock()
        assertNotNull(a.kitFlow.heldSealed)
        if (a.signOut() != PlainResult.DONE) a.signOutCheck()?.let { a.signOutConfirmed(it) }
        assertNull(a.kitFlow.heldSealed)
    }

    @Test fun aHeldCheckOlderThanItsBoundIsWipedAndTheUnlockMakesAFreshKit() = runBlocking<Unit> {
        val server = FakeInstance(crypto)
        val a = signUp(server)
        val groups = makeSettingsKit(a)
        a.kit.proceedToConfirm(settingsKit(a))
        a.lock()
        assertNotNull(a.kitFlow.heldSealed)
        server.now += EngineKit.HELD_CHECK_MS + 1
        assertEquals(VaultUnlockResult.DONE, a.unlock(a.snapshot.locked!!, strong))
        val kit = a.at<EntryScreen.Kit>().kit
        assertEquals(KitReason.NEVER_SAVED, kit.reason)
        assertEquals(KitStep.REVEAL, kit.step)
        assertNull(kit.resumedLine)
        assertNull(a.kitFlow.heldSealed)
        assertNotEquals(groups, assertNotNull(a.kit.kitDocument(kit)).groups)
    }

    @Test fun noKitCallMadeAtTheCheckPutsTheKitsGroupsOnAnyScreen() = runBlocking<Unit> {
        val server = FakeInstance(crypto)
        val a = signUp(server)
        val groups = makeSettingsKit(a)
        a.kit.proceedToConfirm(settingsKit(a))
        fun noGroupsOnShow(what: String) {
            val s = settingsKit(a)
            assertEquals(KitStep.CONFIRM, s.step, what)
            assertNull(a.kit.kitDocument(s), what)
            val text = a.snapshot.toString() + s.groupsToType.toString()
            assertTrue(groups.none { text.contains(it) }, what)
        }
        noGroupsOnShow("at the check")
        a.kit.showKitAgain(settingsKit(a))
        noGroupsOnShow("after show again")
        a.kit.proceedToConfirm(settingsKit(a))
        noGroupsOnShow("after proceed")
        assertEquals(KitConfirmResult.STALE, a.kit.retryKit(settingsKit(a), strong))
        noGroupsOnShow("after retry")
        repeat(2) {
            val s = settingsKit(a)
            assertEquals(KitConfirmResult.MISMATCH, a.kit.confirmKit(s, wrongFor(s, groups)))
            noGroupsOnShow("after a wrong entry")
            a.kit.showKitAgain(settingsKit(a))
            noGroupsOnShow("after show again past a wrong entry")
        }
    }

    private fun contains(hay: ByteArray, needle: ByteArray): Boolean {
        if (needle.isEmpty() || needle.size > hay.size) return false
        for (i in 0..hay.size - needle.size) {
            var all = true
            for (j in needle.indices) if (hay[i + j] != needle[j]) { all = false; break }
            if (all) return true
        }
        return false
    }
}
