package io.silencelen.andvari.desktop.trust

import io.silencelen.andvari.core.app.CopyKey
import io.silencelen.andvari.core.app.RoleInVault
import io.silencelen.andvari.core.app.SharedVaultRow
import io.silencelen.andvari.core.app.VaultLogState
import io.silencelen.andvari.core.app.fake.FakeDesktopAppApi
import io.silencelen.andvari.core.app.fake.FakeScene
import io.silencelen.andvari.core.app.fake.FakeScenes
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * "Leave this vault" on the Sharing page asks first, drawn as the window draws it and pressed through the drawn buttons
 * over the stand-in: the press only opens the question; Cancel closes it with nothing changed; only the question's
 * "Leave vault" leaves, and once. The question names the vault where its name is known.
 */
class LeaveAsksFirstTest {
    private fun at(): Pair<FakeDesktopAppApi, TrustModel> {
        val api = FakeScenes.desktopAt(FakeScene.VAULTS)
        val m = TrustModel(api, CoroutineScope(Dispatchers.Unconfined), { 0L })
        m.onSnapshot(api.snapshot)
        return api to m
    }

    private fun work(api: FakeDesktopAppApi): SharedVaultRow = assertNotNull(api.snapshot.account).vaults.single { it.name == "Work" }

    private fun page(api: FakeDesktopAppApi, m: TrustModel): RestoreTestKit.Drawn {
        m.onSnapshot(api.snapshot)
        val s = api.snapshot
        val account = assertNotNull(s.account)
        return RestoreTestKit.Drawn { SharedVaultsSection(m, s, account) }
    }

    private val leave = UiText.ph(Placeholder.VAULT_LEAVE).shown()
    private val question = "Leave “Work”?"
    private val line =
        "You'll lose access to it on all your devices, and changes to it that haven't synced are lost. Everyone else keeps it, and only its owner can add you back."
    private val yes = "Leave vault"
    private val cancel = UiText.of(CopyKey.CANCEL).shown()

    private fun src(name: String) = File("src/main/kotlin/io/silencelen/andvari/desktop/trust/$name").readText()

    @Test
    fun pressingLeaveAsksAndLeavesNothing() {
        val (api, m) = at()
        val d = page(api, m)
        try {
            assertTrue(d.press(leave), "a button reads: $leave")
            val asked = d.topLayerLines()
            assertTrue(question in asked && line in asked, "the question and its line are drawn: $asked")
            assertTrue(yes in asked && cancel in asked, "the yes and Cancel are drawn: $asked")
        } finally {
            d.close()
        }
        assertEquals(RoleInVault.WRITER, work(api).role, "asking leaves nothing")
    }

    @Test
    fun cancelChangesNothing() {
        val (api, m) = at()
        val d = page(api, m)
        try {
            assertTrue(d.press(leave))
            assertTrue(d.pressLast(cancel), "the question's Cancel")
            assertTrue(d.lines().none { it == question || it == yes }, "Cancel closes the question")
        } finally {
            d.close()
        }
        assertEquals(RoleInVault.WRITER, work(api).role, "Cancel leaves nothing")
        assertTrue(work(api).log != VaultLogState.REMOVED)
    }

    @Test
    fun leaveVaultLeavesOnce() {
        val (api, m) = at()
        val d = page(api, m)
        try {
            assertTrue(d.press(leave))
            assertTrue(d.pressLast(yes), "the question's yes")
            assertTrue(d.lines().none { it == question || it == yes }, "the question closes")
        } finally {
            d.close()
        }
        assertEquals(null, work(api).role, "this account left the vault")
        assertEquals(VaultLogState.REMOVED, work(api).log)
        val ask = LeaveAsk()
        var left = 0
        ask.press()
        ask.yes { left++ }
        ask.yes { left++ }
        assertEquals(1, left, "the yes leaves once")
    }

    @Test
    fun theWordsAreTheApprovedOnes() {
        assertEquals(question, leaveQuestion("Work").shown())
        assertEquals("Leave this vault?", leaveQuestion(null).shown())
        assertEquals(line, UiText.ph(Placeholder.VAULT_LEAVE_LINE).shown())
        assertEquals(yes, UiText.ph(Placeholder.VAULT_LEAVE_YES).shown())
        assertEquals("Cancel", cancel)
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
    fun aDismissClosesAndTheYesIsInTheDangerLook() {
        val page = src("VaultScreens.kt")
        assertTrue(page.contains("onDismissRequest = { leaving.cancel() }"), "a dismiss closes the question")
        assertTrue(
            page.contains("colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error)) { Say(Placeholder.VAULT_LEAVE_YES) }"),
            "the yes is in the danger look",
        )
    }
}
