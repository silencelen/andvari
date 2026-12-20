package io.silencelen.andvari.app.trust

import io.silencelen.andvari.core.app.AppPlatform
import io.silencelen.andvari.core.app.CopyKey
import io.silencelen.andvari.core.app.RoleInVault
import io.silencelen.andvari.core.app.SharedVaultRow
import io.silencelen.andvari.core.app.VaultLogState
import io.silencelen.andvari.core.app.fake.FakeAppApi
import io.silencelen.andvari.core.app.fake.FakeScene
import io.silencelen.andvari.core.app.fake.FakeScenes
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * "Leave this vault" on a shared vault's page asks first: the press only opens the question; Cancel and a dismiss close
 * it with nothing changed; only the question's "Leave vault" leaves, and once. The question names the vault where its
 * name is known.
 */
class LeaveAsksFirstTest {
    private fun at(): Pair<FakeAppApi, TrustModel> {
        val api = FakeScenes.onPlatform(AppPlatform.ANDROID, FakeScene.VAULTS)
        val m = TrustModel(api, CoroutineScope(Dispatchers.Unconfined), BuildConstants.JOIN_BASE, { 0L })
        m.onSnapshot(api.snapshot)
        return api to m
    }

    private fun work(api: FakeAppApi): SharedVaultRow = assertNotNull(api.snapshot.account).vaults.single { it.name == "Work" }

    private fun src(name: String) = File("src/main/kotlin/io/silencelen/andvari/app/trust/$name").readText()

    @Test
    fun pressingLeaveAsksAndLeavesNothing() {
        val (api, _) = at()
        val ask = LeaveAsk()
        assertFalse(ask.open)
        ask.press()
        assertTrue(ask.open, "the press opens the question")
        assertEquals(RoleInVault.WRITER, work(api).role, "asking leaves nothing")
    }

    @Test
    fun cancelAndDismissChangeNothing() {
        val (api, m) = at()
        val ask = LeaveAsk()
        var left = 0
        ask.press()
        ask.cancel()
        assertFalse(ask.open, "Cancel closes the question")
        ask.yes { left++; m.run({ vaults.leaveVault(work(api)) }) }
        assertEquals(0, left, "a yes after Cancel does nothing")
        assertEquals(RoleInVault.WRITER, work(api).role)
        assertTrue(work(api).log != VaultLogState.REMOVED)
    }

    @Test
    fun leaveVaultLeavesOnce() {
        val (api, m) = at()
        val ask = LeaveAsk()
        var left = 0
        ask.press()
        ask.yes { left++; m.run({ vaults.leaveVault(work(api)) }) }
        assertFalse(ask.open, "the question closes")
        ask.yes { left++ }
        assertEquals(1, left, "the yes leaves once")
        assertEquals(null, work(api).role, "this account left the vault")
        assertEquals(VaultLogState.REMOVED, work(api).log)
    }

    @Test
    fun theWordsAreTheApprovedOnes() {
        assertEquals("Leave “Work”?", leaveQuestion("Work").shown())
        assertEquals("Leave this vault?", leaveQuestion(null).shown())
        assertEquals(
            "You'll lose access to it on all your devices, and changes to it that haven't synced are lost. Everyone else keeps it, and only its owner can add you back.",
            UiText.ph(Placeholder.VAULT_LEAVE_LINE).shown(),
        )
        assertEquals("Leave vault", UiText.ph(Placeholder.VAULT_LEAVE_YES).shown())
        assertEquals("Cancel", UiText.of(CopyKey.CANCEL).shown())
    }

    @Test
    fun aNamedVaultIsNamedInTheQuestion() {
        val (api, _) = at()
        val named = assertIs<UiText.Ph>(leaveQuestion(work(api).name))
        assertEquals(Placeholder.VAULT_LEAVE_QUESTION, named.placeholder)
        assertEquals(listOf("Work"), named.args)
        assertEquals(Placeholder.VAULT_LEAVE_QUESTION_UNNAMED, assertIs<UiText.Ph>(leaveQuestion(null)).placeholder)
    }

    @Test
    fun aBlankNameIsAskedAboutWithoutQuotes() {
        for (blank in listOf("", "  ")) {
            assertEquals(Placeholder.VAULT_LEAVE_QUESTION_UNNAMED, assertIs<UiText.Ph>(leaveQuestion(blank)).placeholder, "name '$blank'")
            assertEquals("Leave this vault?", leaveQuestion(blank).shown(), "name '$blank'")
        }
    }

    @Test
    fun thePageWiresThePressThroughTheQuestion() {
        val page = src("VaultScreens.kt")
        assertTrue(page.contains("DropdownMenuItem(text = { Say(UiText.ph(Placeholder.VAULT_LEAVE)) }, enabled = !s.busy, colors = MenuDefaults.itemColors(textColor = MaterialTheme.colorScheme.error), onClick = { menu = false; leaving.press() })"), "the press only asks")
        assertTrue(
            page.contains("if (leaving.open) LeaveQuestionDialog(v.name, s.busy, onCancel = { leaving.cancel() }) { leaving.yes { model.run({ vaults.leaveVault(v) }) } }"),
            "Cancel and a dismiss close the question; only the yes leaves",
        )
        val dialog = page.substringAfter("internal fun LeaveQuestionDialog(").substringBefore("\n}\n")
        assertTrue(dialog.contains("onDismissRequest = onCancel,"), "a dismiss is Cancel")
        assertTrue(dialog.contains("TextButton(onClick = onCancel) { Say(CopyKey.CANCEL) }"), "Cancel closes the question")
        assertTrue(
            dialog.contains("TextButton(onClick = onYes, enabled = !busy, colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error)) { Say(Placeholder.VAULT_LEAVE_YES) }"),
            "the yes is in the danger look",
        )
        assertTrue(dialog.contains("title = { Say(leaveQuestion(name)) }") && dialog.contains("text = { Say(Placeholder.VAULT_LEAVE_LINE) }"), "the question and the line under it")
    }
}
