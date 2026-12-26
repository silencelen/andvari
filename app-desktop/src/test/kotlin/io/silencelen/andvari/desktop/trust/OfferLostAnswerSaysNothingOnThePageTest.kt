package io.silencelen.andvari.desktop.trust

import io.silencelen.andvari.core.app.ActionResult
import io.silencelen.andvari.core.app.AskAgainApi
import io.silencelen.andvari.core.app.DesktopAppApi
import io.silencelen.andvari.core.app.GeneratorSettings
import io.silencelen.andvari.core.app.LoginInput
import io.silencelen.andvari.core.app.content.FakeVaultContent
import io.silencelen.andvari.core.app.content.VaultContent
import io.silencelen.andvari.core.app.fake.FakeDesktopAppApi
import io.silencelen.andvari.core.app.fake.FakeScene
import io.silencelen.andvari.core.app.fake.FakeScenes
import io.silencelen.andvari.core.client.ItemDoc
import io.silencelen.andvari.core.client.LoginData
import io.silencelen.andvari.desktop.trust.EditorGenerateRig.showing
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * Vault health's offer of a new password, taken with no editor open, whose save the content answers "not done" with no
 * words: the answer was lost, and the end is the content's to tell. The computer's drawn vault page shows nothing for
 * it: no page step, no editor holding the password the offer made, and no words of a failure.
 */
class OfferLostAnswerSaysNothingOnThePageTest {
    private val newPassword = UiText.ph(Placeholder.HEALTH_NEW_PASSWORD).shown()
    private val save = UiText.ph(Placeholder.ITEM_SAVE).shown()

    /** The page step a save that reached the server draws over the login's detail. */
    private val savedStep = UiText.ph(Placeholder.HEALTH_NEW_PASSWORD_SAVED).shown()

    /** The words a failed offer is said with when it has none of its own. */
    private val wentWrong = UiText.ph(Placeholder.SOMETHING_WENT_WRONG).shown()

    /**
     * [inner] as the page sees it, but a login's save answers "not done" with no words and writes nothing, as a save whose
     * answer was lost: each such save is counted in [saves]. Each password the content makes is kept in [made]. Every
     * other call is passed through.
     */
    private class LosesTheAnswer(private val inner: VaultContent) : VaultContent by inner {
        var saves = 0
        val made = ArrayList<String>()

        override fun generatePassword(settings: GeneratorSettings): String = inner.generatePassword(settings).also { made += it }

        override suspend fun saveLogin(itemId: String?, input: LoginInput, vaultId: String?): ActionResult {
            saves++
            return ActionResult.NotDone(null)
        }
    }

    /** The fake desktop interface with [own] as its open vault's content. */
    private class Own(private val inner: FakeDesktopAppApi, private val own: VaultContent) : DesktopAppApi by inner, AskAgainApi by inner {
        override val content: VaultContent? get() = inner.content?.let { own }
    }

    /** The open vault of the fake app with one login, X, drawn as the computer draws it, its content [lost]. */
    private class Open {
        val api: FakeDesktopAppApi = FakeScenes.desktopAt(FakeScene.VAULTS)
        val fake: FakeVaultContent = assertNotNull(api.fakeContent, "bed: the vault is open")
        val x: String = fake.seed(FakeVaultContent.PERSONAL_VAULT_ID, ItemDoc(type = "login", name = X, login = LoginData(username = "ana", password = X_PW, uris = listOf("https://bank.example"))))
        val lost = LosesTheAnswer(fake)
        val m = TrustModel(Own(api, lost), CoroutineScope(Dispatchers.Unconfined), { 0L }).also { it.onSnapshot(api.snapshot) }
        val d = RestoreTestKit.Drawn { VaultItemsSection(m) }

        /** Vault health open, its verdict that the site refused X's password recorded: the offer of a new password for X stands. */
        fun offerForX() {
            fake.openHealth()
            fake.checkLogin(x)
            assertFalse(runBlocking { fake.recordCheck(x, "bad") } is ActionResult.Failed, "bed: the verdict is recorded")
            assertEquals(x, fake.state.health?.offerBad?.itemId, "bed: the offer stands for X")
        }

        fun close() = d.close()
    }

    @Test
    fun anOfferWhoseSaveIsAnsweredNotDoneWithNoWordsShowsNothingOnThePage() {
        val o = Open()
        try {
            assertFalse(save in o.d.lines(), "control: no editor is open: ${o.d.lines()}")
            o.offerForX()
            assertTrue(newPassword in showing(o.d, newPassword), "control: the offer is on show: ${o.d.lines()}")
            assertTrue(o.d.press(newPassword), "control: the offer takes the press")
            assertEquals(1, o.lost.saves, "rig: the offer's save was called once")
            assertEquals(X_PW, o.fake.revealSecret(o.x, io.silencelen.andvari.core.app.SecretField.PASSWORD), "rig: the stored password is unchanged")
            val made = assertNotNull(o.lost.made.lastOrNull(), "control: the offer made a password")
            val shown = showing(o.d, save)
            assertTrue(
                save !in shown && shown.none { made in it } && wentWrong !in shown && savedStep !in shown,
                "the page shows nothing for the lost answer: no step, no editor holding the made password, no failure words: $shown",
            )
        } finally {
            o.close()
        }
    }
}

/** The offered login's name. */
private const val X = "Bank X1"

/** The offered login's password before the offer: a seeded secret of seven characters. */
private const val X_PW = "xpw4417"
