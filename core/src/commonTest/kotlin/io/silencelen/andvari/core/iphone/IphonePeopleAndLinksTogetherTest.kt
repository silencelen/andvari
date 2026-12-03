package io.silencelen.andvari.core.iphone

import io.silencelen.andvari.core.app.AccountSnapshot
import io.silencelen.andvari.core.app.AppApi
import io.silencelen.andvari.core.app.AppPhase
import io.silencelen.andvari.core.app.AppSnapshot
import io.silencelen.andvari.core.app.ContactsApi
import io.silencelen.andvari.core.app.LinkCreateResult
import io.silencelen.andvari.core.app.LinkLifetimes
import io.silencelen.andvari.core.app.LinksApi
import io.silencelen.andvari.core.app.MembersScreen
import io.silencelen.andvari.core.app.PlainResult
import io.silencelen.andvari.core.app.RoleInVault
import io.silencelen.andvari.core.app.SharedVaultRow
import io.silencelen.andvari.core.app.VaultLogState
import io.silencelen.andvari.core.app.fake.FakeAppApi
import io.silencelen.andvari.core.app.fake.FakeScene
import io.silencelen.andvari.core.app.fake.FakeScenes
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The account's contacts with no members list and its links standing at once: the Links page is drawn, never the
 * fallback line and never both pages, and the model closes the contacts by its own act. A members list over the contacts
 * is another state and keeps its drawing.
 */
class IphonePeopleAndLinksTogetherTest {
    /** The fake world, noting the closes of the contacts and the links and the engine's lock, in the order asked. */
    private class Api(val fake: FakeAppApi) : AppApi by fake {
        val calls = ArrayList<String>()

        /** A members list standing over whatever the engine shows, while set. */
        var membersOver: MembersScreen? = null

        inner class Contacts(val inner: ContactsApi) : ContactsApi by inner {
            override suspend fun openContacts(): PlainResult {
                calls += "contacts.open"
                return inner.openContacts()
            }

            override fun closeContacts() {
                calls += "contacts.close"
                inner.closeContacts()
            }
        }

        inner class Links(val inner: LinksApi) : LinksApi by inner {
            override fun closeLinks() {
                calls += "links.close"
                inner.closeLinks()
            }
        }

        override val contacts: ContactsApi
            get() = Contacts(fake.contacts)

        override val links: LinksApi
            get() = Links(fake.links)

        override fun lock() {
            calls += "lock"
            fake.lock()
        }

        /** The pictures handed, as Swift is handed them: only when the bed says so. */
        val shown = MutableStateFlow(fake.snapshot)

        override val snapshots: StateFlow<AppSnapshot>
            get() = shown

        override val snapshot: AppSnapshot
            get() {
                val s = fake.snapshot
                val a = s.account
                val over = membersOver
                if (a == null || over == null) return s
                return AppSnapshot(s.phase, s.entry, s.locked, withMembers(a, over), s.instance, s.oldData, s.busy)
            }
    }

    /** The open vault with the Sharing page standing. */
    private class Bed {
        val crashes = Crashes()
        val api = Api(fake(FakeScene.VAULTS))
        val m = model(api, crashes)
        val screens = IphoneScreens(m, crashes.scope, {})
        val actions: IphoneActions get() = screens.actions

        init {
            seen()
            actions.openSharing()
            seen()
            assertTrue(m.sharingOnShow(), "the bed: the Sharing page")
            api.calls.clear()
        }

        /** One picture handed: the engine's state now. */
        fun seen() {
            api.shown.value = api.snapshot
            m.onSnapshot(api.shown.value)
        }

        fun all(): List<IphoneRow> = ArrayList<IphoneRow>().also { out -> IphoneForm.walk(screens.rows.rows) { out += it } }
        fun ids(): List<String> = all().map { it.id }.filter { !it.startsWith("frame.") }
        fun press(id: String): IphoneRow.Press = assertIs<IphoneRow.Press>(all().single { it.id == id }, id)

        fun tap(id: String) {
            press(id).tap.press(emptyMap())
            seen()
        }

        /** The page of the people, opened by the Sharing page's own press. */
        fun people() {
            tap(IphoneSharingRows.PEOPLE_OPEN)
            assertNotNull(api.snapshot.account?.contacts, "the bed: the contacts open")
            assertTrue(IphonePeopleRows.TITLE in ids(), "the bed: the page of the people: ${ids()}")
            api.calls.clear()
        }

        /** A link made by the engine, which opens its links screen with it; no picture is handed. */
        fun linkMade(): String {
            var answer: LinkCreateResult? = null
            crashes.scope.launch { answer = api.fake.links.createConnectLink(emptyList(), LinkLifetimes.SHORTEST_MINUTES) }
            assertEquals(LinkCreateResult.DONE, answer, "the bed: a link made")
            return assertNotNull(api.snapshot.account?.links, "the bed: the links stand").links.single().linkId
        }

        /** The contacts opened by the engine, by no press of a page; no picture is handed. */
        fun contactsCame() {
            var answer: PlainResult? = null
            crashes.scope.launch { answer = api.fake.contacts.openContacts() }
            assertEquals(PlainResult.DONE, answer, "the bed: the contacts opened")
        }

        fun contactsStand(): Boolean = api.fake.snapshot.account?.contacts != null

        fun closesOfContacts(): Int = api.calls.count { it == "contacts.close" }

        /** The Links page is drawn with the rows of [linkId], alone: no row of the page of the people, no fallback line. */
        fun linksPageAlone(linkId: String) {
            val ids = ids()
            assertTrue(IphoneLinksRows.TITLE in ids, "the Links page: $ids")
            assertTrue(IphoneLinksRows.linkRowId(linkId, IphoneLinksRows.KIND) in ids, "the link's rows: $ids")
            assertTrue(IphoneLinksRows.linkRowId(linkId, IphoneLinksRows.REVOKE) in ids, "the link's rows: $ids")
            assertEquals(IphoneLinksRows.CLOSE, ids.last(), "$ids")
            assertTrue(ids.none { it.startsWith(IphonePeopleRows.ROOT) }, "no row of the page of the people: $ids")
            assertTrue(ids.none { it.startsWith("notDrawn.") }, "no fallback line: $ids")
            assertTrue(IphoneSharingRows.TITLE !in ids, "the Sharing page under it: $ids")
        }
    }

    private companion object {
        const val VAULT_A = "vault-a"
        const val BOUND = 5

        fun vault(vaultId: String) = SharedVaultRow(
            vaultId = vaultId,
            name = "Team",
            role = RoleInVault.OWNER,
            log = VaultLogState.VERIFIED,
            owner = null,
            sharedBy = null,
            senderToConfirm = null,
            historyHint = false,
            ownerOutOfSpace = false,
            purgeAtMs = 0L,
            heldUntilMs = 0L,
            removedByOwner = false,
            offer = null,
            changeWaiting = false,
            writable = true,
            canSaveElsewhere = true,
            canRemoveFromDevice = true,
            deleted = false,
        )

        fun withMembers(a: AccountSnapshot, m: MembersScreen) = AccountSnapshot(
            email = a.email, accountId = a.accountId, operatorAccount = a.operatorAccount, serverStopped = a.serverStopped,
            prompts = a.prompts, vaults = a.vaults, contacts = a.contacts, comparing = a.comparing, links = a.links,
            opened = a.opened, members = m, shareWarning = a.shareWarning, moving = a.moving, devices = a.devices,
            deviceLink = a.deviceLink, recovery = a.recovery, kit = a.kit, deletion = a.deletion, quickUnlock = a.quickUnlock,
            policy = a.policy, twoStep = a.twoStep, kitAfterMove = a.kitAfterMove, contentRevision = a.contentRevision,
            signedOutByServer = a.signedOutByServer, sessionNotConfirmed = a.sessionNotConfirmed, endLine = a.endLine,
            inviteNotUsed = a.inviteNotUsed, liveUpdates = a.liveUpdates, unfinishedMoves = a.unfinishedMoves,
            movesStoredOutside = a.movesStoredOutside, signInNotice = a.signInNotice, kitDueAtOpening = a.kitDueAtOpening,
            moveNotes = a.moveNotes, waitingNotices = a.waitingNotices, restoredStop = a.restoredStop,
        )
    }

    /** Attack: the picture where the links came over the page of the people drawn as the fallback line or as that page. */
    @Test
    fun linksComingOverThePeoplePageDrawTheLinksPageAndTheContactsClose() {
        val b = Bed()
        b.people()
        val link = b.linkMade()
        b.seen()
        b.linksPageAlone(link)
        assertFalse(b.contactsStand(), "the contacts closed by the model")
        assertEquals(1, b.closesOfContacts(), "${b.api.calls}")
        // The engine's next picture, after the close.
        b.seen()
        b.linksPageAlone(link)
        assertTrue(b.press(IphoneLinksRows.linkRowId(link, IphoneLinksRows.REVOKE)).enabled, "the page's presses are on")
        assertEquals(1, b.closesOfContacts(), "${b.api.calls}")
        b.crashes.none()
    }

    /** Attack: a drawing that waits for a picture after the close, or contacts left for such a picture to close. */
    @Test
    fun withNoPictureAfterTheLinksCameTheModelClosesTheContactsItself() {
        val b = Bed()
        b.people()
        val link = b.linkMade()
        b.seen()
        assertNotNull(b.api.shown.value.account?.contacts, "the picture drawn holds the contacts")
        assertNotNull(b.api.shown.value.account?.links, "and the links")
        b.linksPageAlone(link)
        assertFalse(b.contactsStand(), "the contacts closed by the model, with no picture after")
        assertEquals(listOf("contacts.close"), b.api.calls)
        assertTrue(b.press(IphoneLinksRows.linkRowId(link, IphoneLinksRows.REVOKE)).enabled, "the page's presses are on")
        b.crashes.none()
    }

    /** Attack: contacts that come over a standing Links page hiding it, or left standing behind it. */
    @Test
    fun contactsComingOverTheLinksPageKeepItDrawnAndAreClosed() {
        val b = Bed()
        val link = b.linkMade()
        b.seen()
        b.linksPageAlone(link)
        b.api.calls.clear()
        b.contactsCame()
        b.seen()
        assertNotNull(b.api.shown.value.account?.contacts, "the picture drawn holds the contacts")
        b.linksPageAlone(link)
        assertFalse(b.contactsStand(), "the contacts closed by the model")
        assertEquals(listOf("contacts.close"), b.api.calls)
        b.seen()
        b.linksPageAlone(link)
        assertEquals(listOf("contacts.close"), b.api.calls, "closed once")
        b.crashes.none()
    }

    /** Attack: Close of the Links page bringing back the page of the people, or asking anything of the contacts again. */
    @Test
    fun closeOfTheLinksPageBringsTheSharingPageAndAsksNothingOfTheContacts() {
        val b = Bed()
        b.people()
        b.linkMade()
        b.seen()
        b.seen()
        assertFalse(b.contactsStand(), "the bed: closed by the model")
        b.api.calls.clear()
        b.tap(IphoneLinksRows.CLOSE)
        val ids = b.ids()
        assertTrue(IphoneSharingRows.TITLE in ids, "the Sharing page: $ids")
        assertTrue(ids.none { it.startsWith(IphonePeopleRows.ROOT) }, "not the page of the people: $ids")
        assertTrue(IphoneLinksRows.TITLE !in ids, "the links closed: $ids")
        var bounded = 0
        while (bounded < BOUND) {
            bounded += 1
            b.seen()
        }
        assertEquals(listOf("links.close"), b.api.calls, "nothing of the contacts")
        assertFalse(b.contactsStand())
        b.crashes.none()
    }

    /** Attack: a members list over the contacts drawn otherwise, or its contacts closed, once the links come. */
    @Test
    fun aMembersListOverTheContactsKeepsItsDrawingWhenTheLinksCome() {
        val b = Bed()
        b.api.membersOver = MembersScreen(vault(VAULT_A), emptyList(), false, true)
        b.contactsCame()
        b.seen()
        b.api.calls.clear()
        val link = b.linkMade()
        var bounded = 0
        while (bounded < BOUND) {
            bounded += 1
            b.seen()
        }
        val drawn = b.ids()
        assertTrue(IphoneLinksRows.TITLE in drawn, "$drawn")
        assertTrue(IphoneLinksRows.linkRowId(link, IphoneLinksRows.REVOKE) in drawn, "$drawn")
        assertTrue(b.contactsStand(), "the contacts kept under the members list")
        assertEquals(emptyList(), b.api.calls, "nothing closed")
        // The same links with no members list and no contacts draw the very same rows.
        b.api.membersOver = null
        b.api.fake.contacts.closeContacts()
        b.seen()
        assertEquals(drawn, b.ids())
        b.crashes.none()
    }

    /** Attack: a lock leaving the links unseen behind it, or a page drawn after the unlock with no press. */
    @Test
    fun aLockWhileBothStandClosesTheLinksFirstAndNeitherPageComesBack() {
        val b = Bed()
        b.people()
        b.linkMade()
        assertTrue(b.contactsStand(), "the bed: both stand")
        b.actions.lock()
        val calls = b.api.calls.toList()
        assertTrue("links.close" in calls && "lock" in calls, "$calls")
        assertTrue(calls.indexOf("links.close") < calls.indexOf("lock"), "the links close before the lock: $calls")
        b.seen()
        b.m.run({ unlock(assertNotNull(snapshot.locked), FakeScenes.PASSWORD) })
        b.seen()
        assertEquals(AppPhase.UNLOCKED, b.api.snapshot.phase, "the bed: opened")
        var bounded = 0
        while (bounded < BOUND) {
            bounded += 1
            b.seen()
        }
        val ids = b.ids()
        assertNull(b.api.snapshot.account?.links, "no links after the unlock")
        assertTrue(IphoneLinksRows.TITLE !in ids, "no Links page: $ids")
        assertTrue(ids.none { it.startsWith(IphonePeopleRows.ROOT) }, "no page of the people: $ids")
        b.crashes.none()
    }
}
