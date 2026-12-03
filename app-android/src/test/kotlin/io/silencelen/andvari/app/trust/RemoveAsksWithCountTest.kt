package io.silencelen.andvari.app.trust

import io.silencelen.andvari.core.app.AppPhase
import io.silencelen.andvari.core.app.AppPlatform
import io.silencelen.andvari.core.app.LoginInput
import io.silencelen.andvari.core.app.fake.FakeAppApi
import io.silencelen.andvari.core.app.fake.FakeScene
import io.silencelen.andvari.core.app.fake.FakeScenes
import io.silencelen.andvari.core.client.items.ItemNotice
import io.silencelen.andvari.core.client.items.VaultAccess
import io.silencelen.andvari.core.client.items.VaultStanding
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * "Remove from this device" asks with the number of changes made on this device that have not reached the server and
 * go with the copy: the shared code counts them on the shared vault's row and on the held copy's, and the question the
 * phone draws names them. With none, the question is the one it always was.
 */
class RemoveAsksWithCountTest {
    private fun at(scene: FakeScene): Pair<FakeAppApi, TrustModel> {
        val api = FakeScenes.onPlatform(AppPlatform.ANDROID, scene)
        val m = TrustModel(api, CoroutineScope(Dispatchers.Unconfined), BuildConstants.JOIN_BASE, { 0L })
        m.onSnapshot(api.snapshot)
        return api to m
    }

    private fun src(name: String) = File("src/main/kotlin/io/silencelen/andvari/app/trust/$name").readText()

    @Test
    fun theSharedVaultsQuestionNamesTwoChangesOneChangeOrNone() {
        val (api, _) = at(FakeScene.VAULT_STATES)
        val rows = assertNotNull(api.snapshot.account).vaults.filter { it.canRemoveFromDevice }
        val two = assertIs<UiText.Ph>(removeQuestion(rows.single { it.lostWithCopy == 2 }.lostWithCopy))
        assertEquals(Placeholder.HELD_REMOVE_CONFIRM_WAITING, two.placeholder)
        assertEquals(listOf("2"), two.args)
        val one = assertIs<UiText.Ph>(removeQuestion(rows.single { it.lostWithCopy == 1 }.lostWithCopy))
        assertEquals(Placeholder.HELD_REMOVE_CONFIRM_WAITING_ONE, one.placeholder)
        assertTrue(one.args.isEmpty())
        val none = assertIs<UiText.Ph>(removeQuestion(rows.first { it.lostWithCopy == 0 }.lostWithCopy))
        assertEquals(Placeholder.HELD_REMOVE_CONFIRM, none.placeholder)
        assertTrue(none.args.isEmpty())
        // The question is drawn from the row it asks about, when it is drawn.
        assertTrue(src("VaultScreens.kt").contains("text = { Say(removeQuestion(v.lostWithCopy)) },"))
    }

    @Test
    fun theHeldCopysQuestionNamesTheChangesParkedWithIt() {
        val (api, m) = at(FakeScene.LOCKED)
        m.run({ unlock(assertNotNull(snapshot.locked), FakeScenes.PASSWORD) })
        assertEquals(AppPhase.UNLOCKED, api.snapshot.phase)
        m.onSnapshot(api.snapshot)
        val fake = assertNotNull(api.fakeContent)
        fake.addSharedVault("shared-1", "Family", VaultAccess.ROLE_WRITER, VaultStanding.VERIFIED)
        fake.addSharedVault("shared-2", "Work", VaultAccess.ROLE_WRITER, VaultStanding.VERIFIED)
        val bank = fake.seedLogin("shared-1", "Bank", "me", "pw", "")
        val mail = fake.seedLogin("shared-1", "Mail", "me", "pw", "")
        val c = assertNotNull(m.content.value)
        fake.setOffline(true)
        runBlocking {
            c.saveLogin(bank, LoginInput("Bank", "me", "pw2", emptyList(), "", "", false), "shared-1")
            c.saveLogin(mail, LoginInput("Mail", "me", "pw2", emptyList(), "", "", false), "shared-1")
        }
        assertEquals(setOf(bank, mail), fake.waitingChanges("shared-1"))
        fake.holdVault("shared-1", ItemNotice.REMOVED, readable = true)
        fake.holdVault("shared-2", ItemNotice.REMOVED, readable = true)
        val family = c.state.held.single { it.vaultId == "shared-1" }
        val work = c.state.held.single { it.vaultId == "shared-2" }
        val two = assertIs<UiText.Ph>(removeQuestion(family.lostWithCopy))
        assertEquals(Placeholder.HELD_REMOVE_CONFIRM_WAITING, two.placeholder)
        assertEquals(listOf("2"), two.args)
        assertEquals(Placeholder.HELD_REMOVE_CONFIRM, assertIs<UiText.Ph>(removeQuestion(work.lostWithCopy)).placeholder)
        assertTrue(src("VaultItemsScreens.kt").contains("if (ask.second) Say(CopyKey.CHECK_WHAT_YOU_COPY) else Say(removeQuestion(h.lostWithCopy))"))
    }
}
