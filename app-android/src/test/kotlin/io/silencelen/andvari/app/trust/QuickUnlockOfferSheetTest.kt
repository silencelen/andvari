package io.silencelen.andvari.app.trust

import io.silencelen.andvari.core.app.AppPhase
import io.silencelen.andvari.core.app.AppPlatform
import io.silencelen.andvari.core.app.QuickUnlockState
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
import kotlin.test.assertSame
import kotlin.test.assertTrue

/**
 * The quick unlock question in front of the vault after its first opening on this phone: when the sheet comes to the
 * front, what its presses do, and its words, byte for byte as the fixture holds them (written by a script from the
 * wording page, never retyped).
 */
class QuickUnlockOfferSheetTest {
    private fun at(scene: FakeScene, askInFront: Boolean = true): Pair<FakeAppApi, TrustModel> {
        val api = FakeScenes.onPlatform(AppPlatform.ANDROID, scene)
        api.script.quickUnlock = false
        api.script.quickAskInFront = askInFront
        api.script.changed()
        return api to TrustModel(api, CoroutineScope(Dispatchers.Unconfined), BuildConstants.JOIN_BASE, { 0L }, { false }, {})
    }

    private fun src(name: String) = File("src/main/kotlin/io/silencelen/andvari/app/trust/$name").readText()

    @Test
    fun theSheetComesToTheFrontOverTheOpenVaultWhenAskedInFront() {
        val (api, _) = at(FakeScene.VAULTS)
        assertEquals(AppPhase.UNLOCKED, api.snapshot.phase)
        val setting = assertNotNull(quickUnlockOfferInFront(api.snapshot, otherInFront = false))
        assertSame(api.snapshot.account!!.quickUnlock, setting)
        assertEquals(QuickUnlockState.OFF, setting.state)
    }

    @Test
    fun theSheetStaysAwayWhenNotAskedInFrontOrQuickUnlockIsOn() {
        val (api, _) = at(FakeScene.VAULTS, askInFront = false)
        assertNull(quickUnlockOfferInFront(api.snapshot, otherInFront = false), "no question in front: the app as before")
        api.script.quickAskInFront = true
        api.script.quickUnlock = true
        api.script.changed()
        assertNull(quickUnlockOfferInFront(api.snapshot, otherInFront = false), "already on")
    }

    @Test
    fun theSheetNeverComesOverTheKitAWarningOrAnotherQuestion() {
        val (kitApi, _) = at(FakeScene.KIT_IN_SETTINGS)
        assertNotNull(kitApi.snapshot.account?.kit, "the kit is on show")
        assertNull(quickUnlockOfferInFront(kitApi.snapshot, otherInFront = false), "the kit step")
        val (api, _) = at(FakeScene.VAULTS)
        assertNull(quickUnlockOfferInFront(api.snapshot, otherInFront = true), "a warning or a question already in front")
        val app = src("TrustApp.kt")
        assertTrue(app.contains("QuickUnlockOfferInFront(model, s, otherInFront = model.updateNoticeOn(s))"), "the app's frame asks for the sheet over the open vault")
        val sheet = src("QuickUnlockOfferSheet.kt")
        for (guard in listOf("account.kit != null", "s.kitWiped != null", "s.policyWipe != null", "account.signInNotice != null", "s.busy")) {
            assertTrue(sheet.contains(guard), guard)
        }
    }

    @Test
    fun theSheetWaitsBehindAContainedFaultsNotice() {
        val (api, m) = at(FakeScene.VAULTS)
        fun held() = appHoldsTheFront(updateNotice = false, nameAsk = m.nameAsk.value, wentWrong = m.wentWrong.value)
        assertFalse(held(), "nothing of the app's own in front")
        assertNotNull(quickUnlockOfferInFront(api.snapshot, held()))
        m.fault(null)
        assertTrue(held(), "the notice of a fault the app contained")
        assertNull(quickUnlockOfferInFront(api.snapshot, held()))
        m.dismissWentWrong()
        assertFalse(held(), "the notice closed")
        assertNotNull(quickUnlockOfferInFront(api.snapshot, held()))
        assertTrue(appHoldsTheFront(updateNotice = true, nameAsk = null, wentWrong = null), "the update notice")
        assertTrue(src("QuickUnlockOfferSheet.kt").contains("appHoldsTheFront(otherInFront, nameAsk, wentWrong)"))
    }

    /**
     * After the app is ended with the sheet up, it must not come again: the sheet's own "up" is kept in memory only, never
     * in the state a restart brings back (the app takes configuration changes itself, so nothing else needs it kept).
     * The unit tests have no Compose test rule to end and restore the app, so this reads the source.
     */
    @Test
    fun theSheetsUpIsNotBroughtBackAfterTheAppIsEnded() {
        val sheet = src("QuickUnlockOfferSheet.kt")
        assertFalse(sheet.contains("rememberSaveable"), "kept in the restored state, it comes up again after a restart")
        assertTrue(sheet.contains("var up by remember(s.account?.accountId)"))
        val manifest = File("src/main/AndroidManifest.xml").readText()
        assertTrue(manifest.contains("android:configChanges="), "the app takes configuration changes itself")
    }

    @Test
    fun showingTheSheetMarksItShownSoItComesOnlyOnce() {
        val (api, m) = at(FakeScene.VAULTS)
        val setting = assertNotNull(quickUnlockOfferInFront(api.snapshot, otherInFront = false))
        m.act { settings.quickUnlockAskedInFront(setting) }
        assertNull(quickUnlockOfferInFront(api.snapshot, otherInFront = false), "never again, whatever the answer")
        assertTrue(api.snapshot.account!!.quickUnlock.offerNow, "Settings still offers it")
    }

    @Test
    fun turnOnDoesWhatTheSettingsSwitchDoes() {
        val (api, m) = at(FakeScene.VAULTS)
        val setting = assertNotNull(quickUnlockOfferInFront(api.snapshot, otherInFront = false))
        m.act { settings.quickUnlockAskedInFront(setting) }
        quickUnlockOfferTurnOn(m, api.snapshot)
        assertEquals(QuickUnlockState.ON, api.snapshot.account!!.quickUnlock.state)
        assertTrue(src("QuickUnlockOfferSheet.kt").contains("settings.turnOnQuickUnlock(setting)"))
    }

    @Test
    fun notNowAndASwipeEndTheOfferAlike() {
        val (api, m) = at(FakeScene.VAULTS)
        val setting = assertNotNull(quickUnlockOfferInFront(api.snapshot, otherInFront = false))
        m.act { settings.quickUnlockAskedInFront(setting) }
        quickUnlockOfferNotNow(m, api.snapshot)
        assertFalse(api.snapshot.account!!.quickUnlock.offerNow, "the offer is put off for good")
        assertEquals(QuickUnlockState.OFF, api.snapshot.account!!.quickUnlock.state)
        val sheet = src("QuickUnlockOfferSheet.kt")
        assertTrue(sheet.contains("onDismissRequest = { answer(false) }"), "a swipe down or a tap outside is Not now")
    }

    @Test
    fun theSheetsWordsAreTheProposedWordsByteForByte() {
        val rows = File("src/test/resources/quick-unlock-offer-words.tsv").readText(Charsets.UTF_8).split('\n').filter { it.isNotEmpty() }
        assertEquals(4, rows.size)
        for (row in rows) {
            val tab = row.indexOf('\t')
            val p = Placeholder.valueOf(row.substring(0, tab))
            val words = row.substring(tab + 1)
            assertTrue(words.toByteArray(Charsets.UTF_8).contentEquals(assertNotNull(p.words).toByteArray(Charsets.UTF_8)), p.name)
        }
        val sheet = src("QuickUnlockOfferSheet.kt")
        for (name in listOf("QUICK_UNLOCK_OFFER_QUESTION", "TURN_ON", "NOT_NOW", "QUICK_UNLOCK_OFFER_CHANGE_LATER")) {
            assertTrue(sheet.contains("Placeholder.$name"), name)
        }
    }
}
