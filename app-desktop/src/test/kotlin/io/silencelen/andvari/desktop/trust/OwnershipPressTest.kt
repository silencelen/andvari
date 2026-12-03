package io.silencelen.andvari.desktop.trust

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import io.silencelen.andvari.core.app.MemberRow
import io.silencelen.andvari.core.app.PersonName
import io.silencelen.andvari.core.app.RoleInVault
import io.silencelen.andvari.core.app.SharedVaultRow
import io.silencelen.andvari.core.app.VaultActionResult
import io.silencelen.andvari.core.app.fake.FakeAccount
import io.silencelen.andvari.core.app.fake.FakeDesktopAppApi
import io.silencelen.andvari.core.app.fake.FakeScene
import io.silencelen.andvari.core.app.fake.FakeScenes
import io.silencelen.andvari.core.app.fake.FakeVault
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import java.text.DateFormat
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Handing a vault to a new owner, on the desktop's Sharing page as it is drawn, over the stand-in: the owner offers
 * ownership from a member's row after the dialog's question (and can walk away from it), withdraws the offer, and the
 * member it was made to accepts; an offer that ran out says so in place. Every press is on the drawn page.
 */
class OwnershipPressTest {
    private val date = DateFormat.getDateInstance(DateFormat.MEDIUM)
    private val day = 24L * 60 * 60 * 1000

    private fun at(): Pair<FakeDesktopAppApi, TrustModel> {
        val api = FakeScenes.desktopAt(FakeScene.VAULTS)
        val m = TrustModel(api, CoroutineScope(Dispatchers.Unconfined), { 0L })
        m.onSnapshot(api.snapshot)
        return api to m
    }

    private fun me(api: FakeDesktopAppApi): FakeAccount = assertNotNull(api.script.publicInstance.accounts[FakeScenes.EMAIL])

    private fun vault(api: FakeDesktopAppApi, name: String): FakeVault = me(api).vaults.single { it.name == name }

    private fun row(api: FakeDesktopAppApi, name: String): SharedVaultRow = assertNotNull(api.snapshot.account).vaults.first { it.name == name }

    /** The Sharing page's vault section, drawn from whatever snapshot [refresh] last handed it. */
    private class Page(private val api: FakeDesktopAppApi, private val m: TrustModel) {
        private var snap by mutableStateOf(api.snapshot)
        val drawn = RestoreTestKit.Drawn {
            val s = snap
            SharedVaultsSection(m, s, assertNotNull(s.account))
        }

        fun refresh() {
            m.onSnapshot(api.snapshot)
            snap = api.snapshot
        }

        fun lines(): List<String> = drawn.lines()

        /** The page's lines once [text] is drawn: refreshes and redraws up to 40 times (no sleep), then answers what is drawn. */
        fun linesShowing(text: String): List<String> {
            var l = drawn.lines()
            var n = 0
            while (text !in l && n++ < 40) {
                refresh()
                l = drawn.lines()
            }
            return l
        }

        /** Presses what draws [text] and brings the page up to date with what the press did. */
        fun press(text: String, last: Boolean = false): Boolean {
            val hit = if (last) drawn.pressLast(text) else drawn.press(text)
            refresh()
            return hit
        }

        fun close() = drawn.close()
    }

    private fun page(api: FakeDesktopAppApi, m: TrustModel): Page = Page(api, m).also { it.refresh() }

    private fun offerLabel() = UiText.ph(Placeholder.VAULT_OFFER_OWNERSHIP).shown()
    private fun cancelLabel() = UiText.ph(Placeholder.VAULT_CANCEL_OFFER).shown()
    private fun acceptLabel() = UiText.ph(Placeholder.VAULT_ACCEPT_OWNERSHIP).shown()
    private fun membersLabel() = UiText.ph(Placeholder.VAULT_MEMBERS).shown()

    /** The member of Family the first offer button on the page belongs to: the first row that is not this account and not an owner. */
    private fun firstOfferable(api: FakeDesktopAppApi): MemberRow =
        assertNotNull(api.snapshot.account?.members).members.first { it.who !is PersonName.You && it.role != RoleInVault.OWNER }

    /** Opens Family's members from the drawn page, as its Members button does. */
    private fun openFamilyMembers(api: FakeDesktopAppApi, p: Page) {
        assertTrue(p.press(membersLabel()), "Family's Members button is drawn and takes the press")
        assertNotNull(api.snapshot.account?.members, "the members view is open")
    }

    @Test
    fun theOwnerOffersOwnershipFromTheMembersViewAfterTheDialogAndTheRowSaysSoFor14Days() {
        val (api, m) = at()
        val p = page(api, m)
        try {
            assertNull(row(api, "Family").offer, "no offer to begin with")
            openFamilyMembers(api, p)
            val target = firstOfferable(api)
            val who = personLine(target.who).shown()
            assertTrue(p.press(offerLabel()), "the offer button is drawn on the member's row")
            assertNull(row(api, "Family").offer, "the press only asks: nothing is offered before the dialog is answered")
            val asked = p.lines()
            assertTrue(UiText.Plain(ApprovedCopy.wordsWith("OWNERSHIP_OFFER.title", said(who), vaultSlot("Family"))).shown() in asked, "the dialog asks first")
            assertTrue(ApprovedCopy.words("OWNERSHIP_OFFER.button1") in asked, "and offers the way out")

            // Walking away from the dialog sends nothing.
            assertTrue(p.press(ApprovedCopy.words("OWNERSHIP_OFFER.button1"), last = true))
            assertNull(row(api, "Family").offer, "the way out offers nothing")
            assertFalse(ApprovedCopy.words("OWNERSHIP_OFFER.button0", who) in p.lines(), "the dialog is gone")

            // Asking and confirming offers it.
            assertTrue(p.press(offerLabel()))
            assertTrue(p.press(ApprovedCopy.words("OWNERSHIP_OFFER.button0", who), last = true), "the dialog's confirm button is drawn")
            val offer = assertNotNull(row(api, "Family").offer, "the offer stands on Family")
            assertFalse(offer.toMe, "made by this account, not to it")
            assertEquals(14L * day, offer.expiresAtMs - api.script.nowMs, "for 14 days")
            assertEquals(personLine(target.who).shown(), personLine(offer.to).shown(), "to the member whose row was pressed")
            val said = offerLine(row(api, "Family"), offer, date).shown()
            val drawnAfter = p.linesShowing(said)
            assertTrue(said in drawnAfter, "the row says so, with its day: $said in $drawnAfter")
            assertTrue(cancelLabel() in drawnAfter, "and offers to cancel it: $drawnAfter")
            assertNotNull(vault(api, "Family").offer, "the stand-in holds it too")
        } finally {
            p.close()
        }
    }

    @Test
    fun theOwnerCancelsTheOfferFromItsRowAndTheRowGoesBackToNoOffer() {
        val (api, m) = at()
        val p = page(api, m)
        try {
            openFamilyMembers(api, p)
            val who = personLine(firstOfferable(api).who).shown()
            assertTrue(p.press(offerLabel()))
            assertTrue(p.press(ApprovedCopy.words("OWNERSHIP_OFFER.button0", who), last = true))
            val offer = assertNotNull(row(api, "Family").offer)
            val line = offerLine(row(api, "Family"), offer, date).shown()
            assertTrue(line in p.linesShowing(line), "the row says the offer before it is cancelled: $line")

            assertTrue(p.press(cancelLabel()), "the cancel button is drawn and takes the press")
            assertNull(row(api, "Family").offer, "the offer is gone")
            assertNull(vault(api, "Family").offer, "also in the stand-in")
            assertNull(m.saidOn(api.snapshot), "nothing is said: it was done")
            val after = p.lines()
            assertFalse(line in after, "the row no longer says it")
            assertFalse(cancelLabel() in after, "and no longer offers to cancel")
        } finally {
            p.close()
        }
    }

    @Test
    fun theMemberAnOfferIsMadeToAcceptsFromTheRowAndBecomesOwnerWhileTheOldOwnerIsAWriter() {
        val (api, m) = at()
        api.script.ownerOffersOwnership(vault(api, "Work"), 3)
        val p = page(api, m)
        try {
            val offer = assertNotNull(row(api, "Work").offer, "an offer stands on Work")
            assertTrue(offer.toMe, "it is made to this account")
            assertEquals(RoleInVault.WRITER, row(api, "Work").role)
            val lines = p.lines()
            assertTrue(offerLine(row(api, "Work"), offer, date).shown() in lines, "the row says it is offered to this account")
            assertTrue(acceptLabel() in lines, "and offers to accept")
            assertFalse(cancelLabel() in lines, "a recipient has no cancel on the row")

            assertTrue(p.press(acceptLabel()), "the accept button is drawn and takes the press")
            assertEquals(RoleInVault.OWNER, row(api, "Work").role, "this account is the owner now")
            assertNull(row(api, "Work").offer, "the offer is closed")
            assertNull(m.saidOn(api.snapshot), "nothing is said: it was done")
            assertTrue(vault(api, "Work").members.filter { it.role == RoleInVault.OWNER }.size == 1, "one owner")
            assertTrue(vault(api, "Work").members.any { it.contact?.label == "Bo" && it.role == RoleInVault.WRITER }, "the old owner is a writer")
            assertFalse(acceptLabel() in p.lines(), "no accept button is left")
        } finally {
            p.close()
        }
    }

    @Test
    fun anAcceptPressedOnAPageDrawnBeforeTheOfferWasClearedIsSaidInPlaceAndMakesNoOwner() {
        val (api, m) = at()
        api.script.ownerOffersOwnership(vault(api, "Work"), 1)
        val p = page(api, m)
        try {
            assertTrue(acceptLabel() in p.lines(), "the page was drawn while the offer stood")
            // The offer lapses while the page still shows the old frame: the press goes out with the old row.
            api.script.advance(2L * day)
            assertTrue(p.drawn.press(acceptLabel()), "the stale page's button takes the press")
            val said = assertNotNull(m.saidOn(api.snapshot), "the answer is said")
            assertEquals(VaultActionResult.NOT_ALLOWED, said.result)
            assertTrue(saidAsTrouble(said.result), "drawn as a trouble")
            p.refresh()
            assertNull(row(api, "Work").offer, "no offer is left on the row")
            assertEquals(RoleInVault.WRITER, row(api, "Work").role, "this account did not become owner")
            assertFalse(acceptLabel() in p.lines(), "no accept button is left")
        } finally {
            p.close()
        }
    }
}
