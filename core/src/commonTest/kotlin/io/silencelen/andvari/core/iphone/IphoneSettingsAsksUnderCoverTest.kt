package io.silencelen.andvari.core.iphone

import io.silencelen.andvari.core.app.AppPhase
import io.silencelen.andvari.core.app.ExportKind
import io.silencelen.andvari.core.app.fake.FakeHostLink
import io.silencelen.andvari.core.app.fake.FakeScene
import io.silencelen.andvari.core.client.items.ItemFailure
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Settings' two questions that guard an act that cannot be taken back (the sign-out's second step, the forget question
 * after a deletion of unknown outcome) go the moment another page is drawn over Settings, as they go at Back: by the
 * model's own act for the export's page, on the snapshot that brings a page of the engine. Between the cover coming and
 * going no case hands a snapshot of its own, as the phone hands none at a press.
 */
class IphoneSettingsAsksUnderCoverTest {
    private class Bed {
        val crashes = Crashes()
        val api = Ends(fake(FakeScene.VAULTS))
        var t = 5_000L
        val m = model(api, crashes, clock = { t })
        val screens = IphoneScreens(m, crashes.scope, {})
        val a = screens.actions

        fun seen() = m.onSnapshot(api.snapshot)
        fun all(): List<IphoneRow> = ArrayList<IphoneRow>().also { out -> IphoneForm.walk(screens.rows.rows) { out += it } }
        fun ids(): List<String> = all().map { it.id }
        fun press(id: String): IphoneRow.Press = assertIs<IphoneRow.Press>(all().single { it.id == id }, id)
        fun tap(id: String) {
            press(id).tap.press(emptyMap())
            seen()
        }

        fun settings() {
            a.openSettings()
            seen()
            assertTrue(m.settingsOnShow(), "the bed: Settings")
        }

        fun exporting(): Boolean = assertNotNull(m.content.value).state.exporting != null

        /** Whether either question stands. */
        fun asked(): Boolean = a.signOutAskShown.step != SignOutStep.CLOSED || a.forgetUnknownAsked != null

        /** The sign-out's second step open on Settings, a change waiting: its yes as drawn. */
        fun signOutSecond(): IphoneRow.Press {
            api.fake.offlineSave("Bank")
            seen()
            settings()
            a.openSignOutAsk()
            seen()
            a.confirmSignOutAsk()
            seen()
            assertEquals(SignOutStep.SECOND, a.signOutAskShown.step, "the bed: the second step")
            return press(SIGN_OUT_YES)
        }

        /** The forget question of the card Delete account after a deletion of unknown outcome: its yes as drawn. */
        fun forgetAsked(): IphoneRow.Press {
            settings()
            val session = assertNotNull(api.fake.session, "the bed: a session")
            for (v in session.account.vaults) v.purgeAtMs = 1L
            session.account.isOperator = false
            tap(OPEN)
            assertNotNull(api.snapshot.account?.deletion, "the bed: the card open")
            session.deletionUnknown = true
            api.fake.script.deletionOutcomeUnknown = true
            api.fake.publish()
            seen()
            assertNotNull(m.forgetUnknownCheck(), "the bed: the engine's offer")
            tap(OFFER)
            assertNotNull(a.forgetUnknownAsked, "the bed: the question open")
            return press(YES)
        }

        /** The engine brings a device link's page over the vault's pages, and the phone draws it. */
        fun linkComes() {
            val session = assertNotNull(api.fake.session, "the bed: a session")
            session.hostLink = FakeHostLink("bed-link", Long.MAX_VALUE / 4, "246810")
            api.fake.publish()
            seen()
            assertNotNull(api.snapshot.account?.deviceLink, "the bed: the link's page")
        }

        /** The device link's page goes, and the phone draws what stands under it. */
        fun linkGoes() {
            assertNotNull(api.fake.session, "the bed: a session").hostLink = null
            api.fake.publish()
            seen()
            assertNull(api.snapshot.account?.deviceLink, "the bed: the link gone")
        }

        /** A kept yes of either question, and the sign-out's yes by its action too, act on nothing. */
        fun keptYesDoesNothing(kept: IphoneRow.Press, what: String) {
            kept.tap.press(emptyMap())
            a.confirmSignOutAsk()
            assertEquals(0, api.count("signOut"), "$what: nobody signed out")
            assertEquals(0, api.count("forgetUnknown"), "$what: nothing forgotten")
            assertEquals(AppPhase.UNLOCKED, api.snapshot.phase, "$what: the vault stays open")
        }

        /** Settings is the page drawn again, with neither question and with both of their presses. */
        fun settingsWithNoQuestion(what: String, forget: Boolean) {
            assertTrue(m.settingsOnShow(), "$what: Settings again")
            assertFalse(asked(), "$what: no question stands")
            val ids = ids()
            assertFalse(SIGN_OUT_ASK in ids, "$what: the sign-out question is not drawn")
            assertFalse(FORGET in ids, "$what: the forget question is not drawn")
            press(SIGN_OUT)
            if (forget) press(OFFER)
        }
    }

    private companion object {
        const val HOLD = IphoneTrustModel.SIGN_OUT_SECOND_YES_HOLD_MS
        const val SIGN_OUT = "vault.settings.signOut"
        const val SIGN_OUT_ASK = "vault.settings.signOutAsk"
        const val SIGN_OUT_YES = "vault.settings.signOutAsk.yes.second"
        const val OPEN = "vault.settings.deletion.open"
        const val FORGET = "vault.settings.deletion.forget"
        const val OFFER = "vault.settings.deletion.forget.offer"
        const val YES = "vault.settings.deletion.forget.yes"
        val QUESTIONS = listOf("signOut", "forget")
    }

    private fun ask(b: Bed, question: String): IphoneRow.Press = when (question) {
        "signOut" -> b.signOutSecond()
        "forget" -> b.forgetAsked()
        else -> error(question)
    }

    /** The export's page opened from Settings and closed again, no snapshot handed between. */
    private fun underTheExportPage(question: String) {
        val b = Bed()
        val kept = ask(b, question)
        b.a.openExport(ExportKind.BACKUP) {}
        assertTrue(b.exporting(), "the bed: the export's page over Settings")
        assertFalse(b.asked(), "$question: gone at the press")
        b.t += HOLD * 2
        b.a.closeExport()
        assertFalse(b.exporting(), "the bed: the export closed")
        b.settingsWithNoQuestion(question, question == "forget")
        b.keptYesDoesNothing(kept, question)
        b.crashes.none()
    }

    @Test
    fun theSignOutsSecondStepGoesUnderTheExportPageAndItsKeptYesSignsNobodyOut() = underTheExportPage("signOut")

    @Test
    fun theForgetQuestionGoesUnderTheExportPageAndItsKeptYesForgetsNothing() = underTheExportPage("forget")

    @Test
    fun anItemsPageOrTheTrashOpenedOverSettingsTakesTheQuestionAtThePress() {
        for (road in listOf("item", "trash")) {
            val b = Bed()
            val kept = b.signOutSecond()
            if (road == "item") {
                b.a.openItem(assertNotNull(b.m.content.value).state.items.first().itemId)
            } else {
                b.a.openTrash {}
            }
            assertFalse(b.asked(), "$road: gone at the press")
            b.t += HOLD * 2
            if (road == "item") b.a.closeItem() else b.a.closeTrash()
            b.settingsWithNoQuestion(road, forget = false)
            b.keptYesDoesNothing(kept, road)
            b.crashes.none()
        }
    }

    @Test
    fun aDeviceLinkOverSettingsClosesEachQuestionOnItsSnapshotAndAKeptYesDoesNothing() {
        for (question in QUESTIONS) {
            val b = Bed()
            val kept = ask(b, question)
            b.linkComes()
            assertFalse(b.asked(), "$question: closed on the snapshot that brings the link")
            b.t += HOLD * 2
            b.linkGoes()
            b.settingsWithNoQuestion(question, question == "forget")
            b.keptYesDoesNothing(kept, question)
            b.crashes.none()
        }
    }

    @Test
    fun anExportTheEngineRefusesLeavesSettingsWithNoQuestionThatCanBeAskedAgain() {
        val b = Bed()
        val kept = b.forgetAsked()
        assertNotNull(b.api.fake.fakeContent, "the bed: the vault is open").failNextWith(ItemFailure.Refused("forbidden", 403))
        b.a.openExport(ExportKind.BACKUP) {}
        assertFalse(b.exporting(), "the bed: the export refused")
        assertNotNull(b.m.backupSaid, "the bed: the refusal said")
        assertNull(b.a.forgetUnknownAsked, "gone at the press")
        b.t += HOLD * 2
        b.settingsWithNoQuestion("refused", forget = true)
        b.keptYesDoesNothing(kept, "refused")

        b.tap(OFFER)
        assertNotNull(b.a.forgetUnknownAsked, "asked again")
        b.t += HOLD
        b.press(YES).tap.press(emptyMap())
        assertEquals(1, b.api.count("forgetUnknown"), "answered once")
        b.crashes.none()
    }

    @Test
    fun whileSettingsStaysDrawnANewSnapshotKeepsEachQuestionAndItsYesActsOnceAfterItsWait() {
        for (question in QUESTIONS) {
            val b = Bed()
            val kept = ask(b, question)
            b.seen()
            b.seen()
            assertTrue(b.asked(), "$question: still stands")
            kept.tap.press(emptyMap())
            val calls = if (question == "signOut") "signOut" else "forgetUnknown"
            assertEquals(0, b.api.count(calls), "$question: nothing before the wait")
            b.t += HOLD
            b.seen()
            assertTrue(b.asked(), "$question: stands after the wait")
            val yes = b.press(if (question == "signOut") SIGN_OUT_YES else YES)
            yes.tap.press(emptyMap())
            assertEquals(1, b.api.count(calls), "$question: acted")
            yes.tap.press(emptyMap())
            kept.tap.press(emptyMap())
            assertEquals(1, b.api.count(calls), "$question: once")
            b.crashes.none()
        }
    }

    /** The sign-out question's Back, lock and new content are pinned in [IphoneSettingsSignOutTest]. */
    @Test
    fun backAndALockCloseTheForgetQuestionAsBefore() {
        for (road in listOf("back", "lock")) {
            val b = Bed()
            val kept = b.forgetAsked()
            if (road == "back") b.a.closeSettings() else b.a.lock()
            b.seen()
            assertNull(b.a.forgetUnknownAsked, "$road: closed")
            b.t += HOLD * 2
            kept.tap.press(emptyMap())
            assertEquals(0, b.api.count("forgetUnknown"), "$road: nothing forgotten")
            b.crashes.none()
        }
    }
}
