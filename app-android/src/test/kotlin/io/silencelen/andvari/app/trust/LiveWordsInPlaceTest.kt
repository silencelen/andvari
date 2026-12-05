package io.silencelen.andvari.app.trust

import io.silencelen.andvari.core.app.AppPlatform
import io.silencelen.andvari.core.app.InviteResult
import io.silencelen.andvari.core.app.PayloadSource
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
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Lines whose proposed words were changed on the wording page, carrying the new words byte for byte as the fixture
 * holds them (one line per name: the placeholder's name, or `Approved.` and the constant's name, a tab, its words;
 * written by the wording tool from the page, never retyped), and the two places that said a link's or a sender's
 * line where no line was true.
 */
class LiveWordsInPlaceTest {
    private val rows: List<Pair<String, String>> =
        File("src/test/resources/proposed-words-6.tsv").readText(Charsets.UTF_8).split('\n').filter { it.isNotEmpty() }.map {
            val tab = it.indexOf('\t')
            it.substring(0, tab) to it.substring(tab + 1)
        }

    private fun approved(name: String): String = when (name) {
        "CARD_OTHER_ADDRESS_TITLE" -> Approved.CARD_OTHER_ADDRESS_TITLE
        "CARD_OTHER_ADDRESS_BODY" -> Approved.CARD_OTHER_ADDRESS_BODY
        else -> error(name)
    }

    @Test
    fun everyChangedLineCarriesThePagesWordsByteForByte() {
        assertEquals(41, rows.size, "one fixture row per line put in")
        for ((name, words) in rows) {
            val inCode = if (name.startsWith("Approved.")) approved(name.removePrefix("Approved.")) else Placeholder.valueOf(name).words
            assertTrue(words.toByteArray(Charsets.UTF_8).contentEquals(inCode?.toByteArray(Charsets.UTF_8)), name)
            if (!name.startsWith("Approved.")) {
                val shown = UiText.ph(Placeholder.valueOf(name), "a", "b", "c")
                assertFalse(shown.isPlaceholder, name)
                assertFalse('⟦' in shown.shown(), name)
            }
        }
    }

    @Test
    fun theAddressMismatchSaysTheAddressDialedFirstAndTheCardsAddressSecond() {
        val body = Approved.CARD_OTHER_ADDRESS_BODY
        assertTrue(body.indexOf("{0}") in 0 until body.indexOf("{1}"), "the slots in the order the screen fills them")
        val filled = UiText.approved(body, "https://typed.example", "https://card.example").shown()
        assertTrue(filled.indexOf("https://typed.example") < filled.indexOf("https://card.example"))
        val code = File("src/main/kotlin/io/silencelen/andvari/app/trust/EntryScreens.kt").readText()
        assertTrue(code.contains("UiText.approved(Approved.CARD_OTHER_ADDRESS_BODY, screen.dialed, screen.cardNames)"))
    }

    private var now = 0L

    private fun at(scene: FakeScene): Pair<FakeAppApi, TrustModel> {
        val api = FakeScenes.onPlatform(AppPlatform.ANDROID, scene)
        return api to TrustModel(api, CoroutineScope(Dispatchers.Unconfined), BuildConstants.JOIN_BASE, { now })
    }

    @Test
    fun aLinkForTheServerSignedInToIsSaidOnceOnTheLinksScreen() {
        val (api, m) = at(FakeScene.LINKS)
        // Before any link is opened the account screen has no line of its own: the result's words are the page's.
        assertEquals(OutcomePageWords.words[InviteResult.NOT_USABLE_SIGNED_IN], m.wordsFor(InviteResult.NOT_USABLE_SIGNED_IN)?.shown())
        val link = api.script.invitation(api.script.publicInstance, "Cy")
        var answer: InviteResult? = null
        m.run({ links.openInvite(link, PayloadSource.PASTED) }) { answer = it }
        assertEquals(InviteResult.NOT_USABLE_SIGNED_IN, answer)
        assertNotNull(api.snapshot.account?.inviteNotUsed, "the account screen says it, with the server's name")
        assertNull(m.saidOn(api.snapshot)?.text, "the result adds no second line beside it")
    }

    @Test
    fun aSenderTheServerNamesNotIsSaidAsSomeone() {
        val (api, _) = at(FakeScene.VAULTS)
        val unnamed = assertNotNull(api.script.strangerSharesVault("Mallory"))
        unnamed.sharedByServerName = null
        val waiting = assertNotNull(api.script.strangerSharesVault("Eve"))
        waiting.sharedByServerName = null
        waiting.log = VaultLogState.CONFIRM_FIRST
        // A third sharing makes the fake publish the two rows as changed above.
        assertNotNull(api.script.strangerSharesVault("Mallory"))
        val rows = assertNotNull(api.snapshot.account).vaults
        val connect = rows.single { it.log == VaultLogState.CONNECT_FIRST && it.sharedBy?.serverName == null }
        assertEquals(OutcomePageWords.words[VaultLogState.CONNECT_FIRST], logStateLine(connect)?.shown())
        val confirm = rows.single { it.log == VaultLogState.CONFIRM_FIRST && it.sharedBy?.serverName == null }
        assertEquals(OutcomePageWords.words[VaultLogState.CONFIRM_FIRST], logStateLine(confirm)?.shown())
        val named = rows.single { it.log == VaultLogState.CONNECT_FIRST && it.sharedBy?.serverName == "Mallory" }
        assertTrue(logStateLine(named)!!.shown().startsWith("Mallory "), "a named sender keeps the line that names them")
    }
}
