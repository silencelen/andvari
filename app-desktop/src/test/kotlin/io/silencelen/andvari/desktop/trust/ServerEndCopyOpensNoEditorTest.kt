package io.silencelen.andvari.desktop.trust

import io.silencelen.andvari.core.app.AppPhase
import io.silencelen.andvari.core.app.LoginInput
import io.silencelen.andvari.core.app.content.FakeVaultContent
import io.silencelen.andvari.core.app.fake.FakeScene
import io.silencelen.andvari.core.app.fake.FakeScenes
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * "Sign in again" and "Sign out" stand on the card of a session the server ended, above the copy opened read-only. No
 * item editor can hold work there: the server's end locks (an editor open then goes with the lock), and the copy opened
 * after it is read-only, so the login's detail draws no Edit and the list draws no New. Drawn whole in the kit's window
 * over the fake's own content, which goes read-only at the server's end as the engine's does. The control: the same
 * login in the open copy before the end offers both.
 */
class ServerEndCopyOpensNoEditorTest {
    private val edit = UiText.ph(Placeholder.ITEM_EDIT_BUTTON).shown()
    private val save = UiText.ph(Placeholder.ITEM_SAVE).shown()
    private val signInAgain = UiText.ph(Placeholder.SIGN_IN_AGAIN).shown()
    private val newWords = "+ New"
    private val item = "Book club"

    private fun showing(d: RestoreTestKit.Drawn, text: String): List<String> {
        var l = d.lines()
        var n = 0
        while (text !in l && n++ < 20) l = d.lines()
        return l
    }

    @Test
    fun theCopyTheServerEndedOffersNoEditorWhereTheOpenCopyDid() {
        val api = FakeScenes.desktopAt(FakeScene.VAULTS)
        val c = assertNotNull(api.fakeContent)
        runBlocking {
            c.saveLogin(null, LoginInput(item, "jordan", "pw-a1", listOf("https://club.example"), "", "", false), FakeVaultContent.PERSONAL_VAULT_ID)
            c.syncQuietly()
        }
        val m = TrustModel(api, CoroutineScope(Dispatchers.Unconfined), { 0L }).also { it.onSnapshot(api.snapshot) }
        val d = RestoreTestKit.Drawn { TrustApp(m, null, "log") }
        try {
            assertTrue(item in showing(d, item), "control: the login is listed: ${d.lines()}")
            assertTrue(newWords in d.lines(), "control: the open copy's list offers New: ${d.lines()}")
            assertTrue(d.press(item), "control: its row opens it")
            assertTrue(edit in showing(d, edit), "control: the open copy offers Edit on the login: ${d.lines()}")

            api.script.sessionEndedByServer()
            m.onSnapshot(api.snapshot)
            assertTrue(api.snapshot.locked?.signedOutByServer == true, "the server's end locks: ${api.snapshot.phase}")
            m.run({ unlock(assertNotNull(snapshot.locked), FakeScenes.PASSWORD) })
            m.onSnapshot(api.snapshot)
            assertEquals(AppPhase.UNLOCKED, api.snapshot.phase, "the ended copy opens")
            assertTrue(api.snapshot.account?.signedOutByServer == true, "the account is still the one the server ended")
            assertTrue(signInAgain in showing(d, signInAgain), "the server-end card with Sign in again stands above the copy: ${d.lines()}")

            assertTrue(item in showing(d, item), "the login is still listed in the ended copy: ${d.lines()}")
            val list = d.lines()
            d.press(item)
            val opened = showing(d, "jordan")
            assertTrue(
                edit !in opened && save !in opened && newWords !in list,
                "the copy the server ended: expected no Edit on the login, no editor and no New in the list; instead: Edit drawn " +
                    "${edit in opened}, Save drawn ${save in opened}, New drawn ${newWords in list}; drawn $opened",
            )
            assertTrue(assertNotNull(api.fakeContent).state.serverStopped, "the content of the ended copy says it is read-only")
        } finally {
            d.close()
        }
    }
}
