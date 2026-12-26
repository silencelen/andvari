package io.silencelen.andvari.core.iphone

import io.silencelen.andvari.core.app.AppApi
import io.silencelen.andvari.core.app.CompareScreen
import io.silencelen.andvari.core.app.ComparisonResult
import io.silencelen.andvari.core.app.ContactRow
import io.silencelen.andvari.core.app.ContactsApi
import io.silencelen.andvari.core.app.CopyKey
import io.silencelen.andvari.core.app.PlainResult
import io.silencelen.andvari.core.app.content.ItemText
import io.silencelen.andvari.core.app.fake.FakeAppApi
import io.silencelen.andvari.core.app.fake.FakeContact
import io.silencelen.andvari.core.app.fake.FakeScene
import io.silencelen.andvari.core.app.fake.FakeScenes
import io.silencelen.andvari.core.trust.MemberRole
import kotlinx.coroutines.CompletableDeferred
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

/** Comparing codes with a contact: the page by kind, Verify, Close, and the Sharing page's press that opens it. */
class IphoneCompareCodesTest {
    /** The engine's contacts, counting every ask a page could make. */
    private class Counted(val inner: ContactsApi) : ContactsApi by inner {
        val opens = ArrayList<String>()
        val submits = ArrayList<Pair<CompareScreen.Ready, String>>()
        var closes = 0

        /** While set, an opening waits for it before it asks the engine. */
        var openGate: CompletableDeferred<Unit>? = null

        /** While set, a submit waits for it before it asks the engine. */
        var submitGate: CompletableDeferred<Unit>? = null

        override suspend fun openCompare(contact: ContactRow): PlainResult {
            opens += contact.userId
            openGate?.await()
            return inner.openCompare(contact)
        }

        override suspend fun submitComparison(screen: CompareScreen.Ready, digits: String): ComparisonResult {
            submits += screen to digits
            submitGate?.await()
            return inner.submitComparison(screen, digits)
        }

        override fun closeCompare() {
            closes++
            inner.closeCompare()
        }
    }

    private class Api(val fake: FakeAppApi) : AppApi by fake {
        val counted = Counted(fake.contacts)
        override val contacts: ContactsApi get() = counted
    }

    private class Bed(scene: FakeScene) {
        val crashes = Crashes()
        val api = Api(fake(scene))
        val m = model(api, crashes)
        val screens = IphoneScreens(m, crashes.scope, {})
        val asks: Counted get() = api.counted
        val actions: IphoneActions get() = screens.actions

        init {
            seen()
        }

        fun seen() = m.onSnapshot(api.snapshot)
        fun all(): List<IphoneRow> = ArrayList<IphoneRow>().also { out -> IphoneForm.walk(screens.rows.rows) { out += it } }
        fun ids(): List<String> = all().map { it.id }.filter { !it.startsWith("frame.") }
        fun page(): List<String> = ids().filter { it.startsWith(IphoneCompareRows.ROOT) }
        fun row(id: String): IphoneRow = all().single { it.id == id }
        fun press(id: String): IphoneRow.Press = assertIs<IphoneRow.Press>(row(id), id)
        fun line(id: String): IphoneRow.Line = assertIs<IphoneRow.Line>(row(id), id)
        fun field(): IphoneRow.Input = assertIs<IphoneRow.Input>(row(IphoneCompareRows.FIELD))
        fun comparing(): CompareScreen? = api.snapshot.account?.comparing
        fun ready(): CompareScreen.Ready = assertIs<CompareScreen.Ready>(comparing(), "the bed: the codes are ready")
        fun number(): Long = assertNotNull(m.compareNumberNow, "the bed: the comparison has a number")

        fun verify(typed: String) {
            press(IphoneCompareRows.VERIFY).tap.press(mapOf(IphoneCompareRows.FIELD to typed))
            seen()
        }

        fun tap(id: String) {
            press(id).tap.press(emptyMap())
            seen()
        }

        /** Every text the drawn rows show, as shown. */
        fun texts(): List<String> = all().flatMap { r ->
            when (r) {
                is IphoneRow.Title -> listOf(r.text.shown())
                is IphoneRow.Line -> listOf(r.text.shown())
                is IphoneRow.Press -> listOfNotNull(r.label.shown(), r.under?.shown())
                is IphoneRow.Input -> listOfNotNull(r.label.shown(), r.described?.shown())
                is IphoneRow.Naming -> listOfNotNull(r.account, r.origin, r.spokenAccount?.shown(), r.spokenServer.shown())
                else -> emptyList()
            }
        }

        /** A contact of the account whose codes are ready, made at run time, with its own code. */
        fun addReady(label: String, code: String): FakeContact {
            val me = assertNotNull(api.fake.session, "the bed: signed in").account
            val c = me.addContact(label, compared = false)
            c.codesReady = true
            c.code = code
            api.fake.script.changed()
            seen()
            return c
        }

        /** The engine opens the comparison with [userId] itself, as from another screen. */
        fun openByEngine(userId: String) {
            val row = assertNotNull(api.snapshot.account?.contacts?.contacts?.firstOrNull { it.userId == userId }, "the bed: the contact is listed")
            m.run({ contacts.openCompare(row) })
            seen()
        }

        fun lock() {
            actions.lock()
            seen()
        }

        fun unlock() {
            m.run({ unlock(assertNotNull(snapshot.locked), FakeScenes.PASSWORD) })
            seen()
        }

        /** The Sharing page with Family's members open and the contacts opened by the page's own press. */
        fun sharingWithContacts() {
            actions.openSharing()
            seen()
            assertTrue(m.sharingOnShow(), "the bed: the Sharing page")
            val family = assertNotNull(api.snapshot.account?.vaults?.firstOrNull { it.name == "Family" }, "the bed: Family")
            actions.openMembers(family.vaultId) {}
            seen()
            assertNotNull(api.snapshot.account?.members, "the bed: Family's members")
            actions.addSomeone {}
            seen()
            assertNotNull(api.snapshot.account?.contacts, "the bed: the contacts open")
        }

        fun comparePresses(): List<String> = ids().filter { it.startsWith(COMPARE_AT) }

        /** The ids of the group's Compare codes presses, in the order drawn. */
        fun compareTaps(): List<String> = comparePresses().filter { it != COMPARE_TITLE && !it.endsWith(".$WHO") }

        /** The id of the Compare codes press drawn under the line that shows [label]. */
        fun compareIdOf(label: String): String {
            val who = all().filterIsInstance<IphoneRow.Line>().single {
                it.id.startsWith("$COMPARE_AT.") && it.id.endsWith(".$WHO") && it.text.shown() == ItemText.label(label)
            }
            return who.id.removeSuffix(".$WHO")
        }

        /** The contacts the group offers now, in the snapshot's order. */
        fun offered(): List<ContactRow> = assertNotNull(api.snapshot.account?.contacts, "the bed: the contacts open").contacts.filter { it.canCompare && !it.compared }

        /** The contact of [userId] is compared on another device: it leaves the group. */
        fun comparedElsewhere(userId: String) {
            assertNotNull(api.fake.session).account.contacts.first { it.userId == userId }.compared = true
            api.fake.script.changed()
            seen()
        }
    }

    /** A six-digit text that is neither this side's code nor the other side's. */
    private fun wrongCode(own: String, theirs: String): String =
        listOf("000000", "111111", "222222").first { it != own && it != theirs }

    private fun grouped(code: String): String = code.substring(0, 3) + " " + code.substring(3)

    @Test
    fun eachKindDrawsItsRowsInAndroidsOrderAndOnlyReadyHoldsTheCode() {
        val kinds = listOf(FakeScene.COMPARE_WAITING, FakeScene.COMPARE_READY, FakeScene.COMPARE_LINK_FAILED, FakeScene.COMPARE_MATCHED)
        for (scene in kinds) {
            val b = Bed(scene)
            // A link opened on the way stands in front of the comparison, as on Android: it is put away first.
            if (b.api.snapshot.account?.opened != null) {
                b.api.fake.links.dismissOpened()
                b.seen()
            }
            val c = assertNotNull(b.comparing(), "$scene: the bed: a comparison stands")
            val own = (c as? CompareScreen.Ready)?.code
            val expected = when (c) {
                is CompareScreen.Waiting -> listOf(IphoneCompareRows.LABEL, IphoneCompareRows.WAITING, IphoneCompareRows.CLOSE)
                is CompareScreen.Ready -> listOf(
                    IphoneCompareRows.LABEL, IphoneCompareRows.READ_THIS, IphoneCompareRows.CODE, IphoneCompareRows.TYPE_THEIRS,
                    IphoneCompareRows.FIELD, IphoneCompareRows.VERIFY, IphoneCompareRows.CLOSE,
                )
                is CompareScreen.LinkFailed -> listOf(IphoneCompareRows.LABEL, IphoneCompareRows.LINK_FAILED, IphoneCompareRows.CLOSE)
                is CompareScreen.Matched -> listOf(IphoneCompareRows.LABEL, IphoneCompareRows.MATCHED, IphoneCompareRows.CLOSE)
            }
            assertEquals(expected, b.page(), "$scene")
            assertTrue(b.ids().all { it.startsWith(IphoneCompareRows.ROOT) }, "$scene: only the page's rows: ${b.ids()}")
            assertEquals(ItemText.label(c.label), b.line(IphoneCompareRows.LABEL).text.shown(), "$scene: the label as a label")
            val close = b.press(IphoneCompareRows.CLOSE)
            assertEquals(IphonePressStyle.QUIET, close.style)
            assertEquals(IphoneSentences.placeholder(IphonePlaceholder.CLOSE).shown(), close.label.shown())
            when (c) {
                is CompareScreen.Waiting -> assertEquals(IphoneSentences.placeholder(IphonePlaceholder.COMPARE_WAITING).shown(), b.line(IphoneCompareRows.WAITING).text.shown())
                is CompareScreen.LinkFailed -> assertEquals(IphoneSentences.placeholder(IphonePlaceholder.COMPARE_LINK_FAILED).shown(), b.line(IphoneCompareRows.LINK_FAILED).text.shown())
                is CompareScreen.Matched -> assertEquals(IphoneSentences.placeholder(IphonePlaceholder.COMPARE_MATCHED).shown(), b.line(IphoneCompareRows.MATCHED).text.shown())
                is CompareScreen.Ready -> {
                    val code = b.line(IphoneCompareRows.CODE)
                    assertEquals(grouped(c.code), code.text.shown(), "two groups of three")
                    assertEquals(IphoneLineLook.MONO, code.look)
                    val verify = b.press(IphoneCompareRows.VERIFY)
                    assertEquals(IphonePressStyle.MAIN, verify.style)
                    assertEquals(IphoneSentences.placeholder(IphonePlaceholder.VERIFY_CODE).shown(), verify.label.shown())
                    assertTrue(verify.enabled)
                    val field = b.field()
                    assertEquals(IphoneInputKind.ONE_TIME_CODE, field.kind)
                    assertEquals(IphoneCompareRows.VERIFY, field.returnKey)
                    assertTrue(field.mono)
                }
            }
            // The code stands in one row's text only; no id, key or press label holds it, the user id or the label.
            val texts = b.texts()
            if (own != null) {
                assertEquals(1, texts.count { it.contains(grouped(own)) || it.contains(own) }, "$scene: the code in one row")
            }
            val key = b.screens.rows.screenKey
            val labels = b.all().filterIsInstance<IphoneRow.Press>().map { it.label.shown() }
            assertTrue(c.label.isNotEmpty(), "$scene: the bed: a label")
            for (s in listOf(key) + b.ids() + labels) {
                assertFalse(s.contains(c.userId), "$scene: no user id in $s")
                assertFalse(s.contains(c.label), "$scene: no label in $s")
                if (own != null) assertFalse(s.contains(own) || s.contains(grouped(own)), "$scene: no code in $s")
            }
            b.crashes.none()
        }
    }

    @Test
    fun aReplacedKeyPutsTheEnginesLineFirst() {
        val b = Bed(FakeScene.COMPARE_READY)
        val first = b.ready()
        val cy = assertNotNull(b.api.fake.session).account.contacts.first { it.userId == first.userId }
        cy.keyChangeWaiting = true
        b.api.fake.script.changed()
        b.seen()
        assertTrue(b.ready().replacesKey, "the bed: a match replaces the key")
        assertEquals(
            listOf(
                IphoneCompareRows.LABEL, IphoneCompareRows.KEY_CHANGED, IphoneCompareRows.READ_THIS, IphoneCompareRows.CODE,
                IphoneCompareRows.TYPE_THEIRS, IphoneCompareRows.FIELD, IphoneCompareRows.VERIFY, IphoneCompareRows.CLOSE,
            ),
            b.page(),
        )
        b.crashes.none()
    }

    @Test
    fun aLabelWithADirectionMarkIsDrawnCleaned() {
        val b = Bed(FakeScene.COMPARE_READY)
        val mark = Char(0x202E)
        val hostile = "Dee" + mark.toString() + "lavE"
        val d = b.addReady(hostile, "161803")
        b.api.fake.contacts.closeCompare()
        b.seen()
        b.openByEngine(d.userId)
        val c = b.ready()
        assertEquals(d.userId, c.userId, "the bed: the hostile contact's comparison")
        assertEquals(ItemText.label(hostile), b.line(IphoneCompareRows.LABEL).text.shown())
        for (t in b.texts()) assertFalse(t.contains(mark), "no direction mark drawn: $t")
        for (id in b.ids()) assertFalse(id.contains(d.userId) || id.contains("Dee"), "nothing of the contact in an id: $id")
        b.crashes.none()
    }

    @Test
    fun verifySendsTheTextAsTypedWithTheStandingReadyOnceAndNothingElse() {
        val b = Bed(FakeScene.COMPARE_READY)
        val c = b.ready()
        val theirs = assertNotNull(b.api.fake.script.codeTheyReadOut(c.userId))
        val wrong = wrongCode(c.code, theirs)
        b.verify(wrong)
        assertEquals(1, b.asks.submits.size)
        assertSame(c, b.asks.submits[0].first, "the Ready of the snapshot at the tap")
        assertEquals(wrong, b.asks.submits[0].second)
        val spaced = grouped(wrong)
        b.verify(spaced)
        assertEquals(2, b.asks.submits.size)
        assertSame(b.ready(), b.asks.submits[1].first)
        assertEquals(spaced, b.asks.submits[1].second, "handed as typed")
        // A second tap while one is awaited asks nothing.
        b.asks.submitGate = CompletableDeferred()
        b.verify(wrong)
        assertEquals(3, b.asks.submits.size)
        b.verify(wrong)
        b.actions.verifyCompare(c.userId, b.number(), wrong) {}
        b.seen()
        assertEquals(3, b.asks.submits.size, "nothing while one is awaited")
        assertNotNull(b.asks.submitGate).complete(Unit)
        b.asks.submitGate = null
        b.seen()
        // Five digits, seven, letters, other spaces: nothing is asked.
        for (typed in listOf(wrong.dropLast(1), wrong + "1", "12a456", "12345 ", "1234\t56", "")) {
            b.verify(typed)
            b.actions.verifyCompare(c.userId, b.number(), typed) {}
            b.seen()
        }
        assertEquals(3, b.asks.submits.size, "nothing for a text that is not six digits")
        b.crashes.none()
    }

    @Test
    fun aWrongCodeIsSaidTheFieldEmptiesAndAnotherTryAsksAgain() {
        val b = Bed(FakeScene.COMPARE_READY)
        val c = b.ready()
        val theirs = assertNotNull(b.api.fake.script.codeTheyReadOut(c.userId))
        val wrong = wrongCode(c.code, theirs)
        val reset = b.field().reset
        b.verify(wrong)
        assertEquals(CopyKey.CODES_DO_NOT_MATCH, b.m.saidOn(b.api.snapshot)?.words?.key, "the engine's mismatch sentence")
        assertTrue(b.field().reset > reset, "the field is emptied")
        assertTrue(IphoneCompareRows.VERIFY in b.page(), "the page stays")
        assertSame(c, b.comparing())
        b.verify(wrong)
        assertEquals(2, b.asks.submits.size, "a new try asks again")
        // The page's own code typed back, as it stands and with its space.
        for (own in listOf(c.code, grouped(c.code))) {
            val before = b.field().reset
            b.verify(own)
            assertEquals(IphonePlaceholder.COMPARE_OWN_CODE_REFUSED, b.m.saidOn(b.api.snapshot)?.words?.placeholder, "the own-code sentence")
            assertTrue(b.field().reset > before)
        }
        assertEquals(4, b.asks.submits.size, "the own code is asked too: the engine decides")
        // The right digits that the account could not record.
        b.api.fake.script.comparisonNotSaved = true
        val before = b.field().reset
        b.verify(theirs)
        val said = assertNotNull(b.m.saidOn(b.api.snapshot))
        assertEquals(ComparisonResult.NOT_SAVED, said.result)
        assertEquals(IphoneText.forResult(ComparisonResult.NOT_SAVED, 0)?.shown(), IphoneSentences.said(said)?.shown())
        assertTrue(b.field().reset > before)
        b.crashes.none()
    }

    /** A kept Verify and a kept Close, and the actions called with what they were drawn for: nothing is asked. */
    private fun keptAskNothing(b: Bed, verify: IphoneRow.Press, close: IphoneRow.Press, userId: String, number: Long, digits: String) {
        val submits = b.asks.submits.size
        val closes = b.asks.closes
        verify.tap.press(mapOf(IphoneCompareRows.FIELD to digits))
        b.seen()
        close.tap.press(emptyMap())
        b.seen()
        b.actions.verifyCompare(userId, number, digits) {}
        b.seen()
        b.actions.closeCompare(userId, number)
        b.seen()
        assertEquals(submits, b.asks.submits.size, "a kept Verify submits nothing")
        assertEquals(closes, b.asks.closes, "a kept Close closes nothing")
    }

    private class Kept(val verify: IphoneRow.Press, val close: IphoneRow.Press, val userId: String, val number: Long, val theirs: String)

    private fun kept(b: Bed): Kept {
        val c = b.ready()
        return Kept(b.press(IphoneCompareRows.VERIFY), b.press(IphoneCompareRows.CLOSE), c.userId, b.number(), assertNotNull(b.api.fake.script.codeTheyReadOut(c.userId)))
    }

    @Test
    fun keptPressesAskNothingOnceTheComparisonClosed() {
        val b = Bed(FakeScene.COMPARE_READY)
        val k = kept(b)
        b.tap(IphoneCompareRows.CLOSE)
        assertEquals(1, b.asks.closes)
        assertNull(b.comparing(), "the bed: closed")
        keptAskNothing(b, k.verify, k.close, k.userId, k.number, k.theirs)
        b.crashes.none()
    }

    @Test
    fun keptPressesAskNothingOnAnotherContactsComparison() {
        val b = Bed(FakeScene.COMPARE_READY)
        val k = kept(b)
        val d = b.addReady("Dee", "141421")
        b.openByEngine(d.userId)
        assertEquals(d.userId, b.ready().userId, "the bed: the other contact's comparison")
        keptAskNothing(b, k.verify, k.close, k.userId, k.number, k.theirs)
        // Not with the first contact's number for the second contact either.
        b.actions.verifyCompare(d.userId, k.number, assertNotNull(b.api.fake.script.codeTheyReadOut(d.userId))) {}
        b.seen()
        assertTrue(b.asks.submits.isEmpty(), "the first contact's digits never reach the second")
        assertTrue(IphoneCompareRows.VERIFY in b.page(), "the second page is drawn")
        b.crashes.none()
    }

    @Test
    fun keptPressesAskNothingAfterALockAndAnUnlock() {
        val b = Bed(FakeScene.COMPARE_READY)
        val k = kept(b)
        val row = assertNotNull(b.api.snapshot.account?.contacts?.contacts?.firstOrNull { it.userId == k.userId }, "the bed: the contact is listed")
        b.lock()
        b.unlock()
        b.m.run({ contacts.openCompare(row) })
        b.seen()
        assertEquals(k.userId, b.ready().userId, "the bed: the same contact's comparison opened again")
        keptAskNothing(b, k.verify, k.close, k.userId, k.number, k.theirs)
        b.crashes.none()
    }

    @Test
    fun keptPressesAskNothingWhileARecoveryKitStandsInFront() {
        val b = Bed(FakeScene.COMPARE_READY)
        val k = kept(b)
        b.m.run({ recovery.makeKit(FakeScenes.PASSWORD) })
        b.seen()
        assertNotNull(b.api.snapshot.account?.kit, "the bed: a kit stands")
        assertEquals(k.userId, b.ready().userId, "the bed: the comparison stands behind")
        assertTrue(b.page().isEmpty(), "no row of the page")
        keptAskNothing(b, k.verify, k.close, k.userId, k.number, k.theirs)
        b.crashes.none()
    }

    @Test
    fun keptPressesAskNothingWhileADeviceLinkStandsInFront() {
        val b = Bed(FakeScene.VAULTS)
        b.sharingWithContacts()
        b.tap(b.compareTaps().first())
        val k = kept(b)
        b.m.run({ devices.startDeviceLink() })
        b.seen()
        assertNotNull(b.api.snapshot.account?.deviceLink, "the bed: a device link runs")
        assertEquals(k.userId, b.ready().userId, "the bed: the comparison stands behind")
        assertTrue(b.page().isEmpty(), "no row of the page")
        assertTrue(b.ids().any { it.startsWith(IphoneDeviceLinkRows.ROOT) }, "the device link is drawn in front: ${b.ids()}")
        keptAskNothing(b, k.verify, k.close, k.userId, k.number, k.theirs)
        b.crashes.none()
    }

    @Test
    fun closeAsksOnceAndTheSharingPageStandsAgain() {
        val b = Bed(FakeScene.VAULTS)
        b.sharingWithContacts()
        b.tap(b.comparePresses().single { it != COMPARE_TITLE && !it.endsWith(".who") })
        assertNotNull(b.comparing(), "the bed: the comparison opened")
        assertTrue(IphoneCompareRows.CLOSE in b.page())
        b.tap(IphoneCompareRows.CLOSE)
        assertEquals(1, b.asks.closes)
        assertNull(b.comparing())
        assertTrue(IphoneSharingRows.TITLE in b.ids(), "the Sharing page: ${b.ids()}")
        assertTrue(b.page().isEmpty())
        assertTrue(b.asks.submits.isEmpty())
        b.crashes.none()
    }

    @Test
    fun theSharingPressStandsOnlyForContactsToCompareAndOpensOnce() {
        val b = Bed(FakeScene.VAULTS)
        b.actions.openSharing()
        b.seen()
        assertTrue(b.comparePresses().isEmpty(), "no press while the contacts are not open")
        b.sharingWithContacts()
        val people = assertNotNull(b.api.snapshot.account?.contacts).contacts
        val offered = people.filter { it.canCompare && !it.compared }
        assertTrue(offered.isNotEmpty() && offered.size < people.size, "the bed: some to compare, some not")
        val numbers = offered.map { b.actions.compareNumber(it) }
        val expected = listOf(COMPARE_TITLE) + numbers.flatMap { listOf("$COMPARE_AT.$it.who", "$COMPARE_AT.$it") }
        assertEquals(expected, b.comparePresses())
        assertEquals(IphoneSentences.placeholder(IphonePlaceholder.PEOPLE).shown(), assertIs<IphoneRow.Title>(b.row(COMPARE_TITLE)).text.shown())
        offered.forEachIndexed { i, c ->
            assertEquals(ItemText.label(c.label), b.line("$COMPARE_AT.${numbers[i]}.who").text.shown())
            assertEquals(IphoneText.of(CopyKey.COMPARE_CODES).shown(), b.press("$COMPARE_AT.${numbers[i]}").label.shown())
        }
        for (id in b.comparePresses()) for (c in people) assertFalse(id.contains(c.userId) || id.contains(c.label), id)
        val ids = b.ids()
        assertEquals(ids.indexOf(IphoneSharingRows.LINKS) - 1, ids.indexOf("$COMPARE_AT.${numbers.last()}"), "the group stands just before the links' press")
        assertTrue(ids.none { it.startsWith("vault.sharing.") && it.endsWith(".notDrawn") }, "no quiet line of the page: $ids")
        assertFalse(IphoneSharingRows.PEOPLE_OPEN in ids, "the people's press stands before the links' press only while the contacts are not open: $ids")
        // One ask while it is awaited.
        val first = offered.first()
        b.asks.openGate = CompletableDeferred()
        val press = b.press("$COMPARE_AT.${numbers.first()}")
        press.tap.press(emptyMap())
        b.seen()
        press.tap.press(emptyMap())
        b.actions.openCompare(numbers.first()) {}
        b.seen()
        assertEquals(listOf(first.userId), b.asks.opens, "one ask, for that contact")
        assertNotNull(b.asks.openGate).complete(Unit)
        b.asks.openGate = null
        b.seen()
        assertEquals(first.userId, b.comparing()?.userId)
        b.crashes.none()
    }

    @Test
    fun theSharingPressAsksNothingWhileTheWarningOrAnotherScreenHidesThePage() {
        val b = Bed(FakeScene.VAULTS)
        b.sharingWithContacts()
        val cy = assertNotNull(b.api.snapshot.account?.contacts).contacts.first { it.canCompare && !it.compared }
        // The engine's warning before a share with that person.
        val members = assertNotNull(b.api.snapshot.account?.members)
        b.m.run({ vaults.addMember(members, cy, MemberRole.READER) })
        b.seen()
        assertNotNull(b.api.snapshot.account?.shareWarning, "the bed: the warning stands")
        b.actions.openCompare(b.actions.compareNumber(cy)) {}
        b.seen()
        assertTrue(b.asks.opens.isEmpty(), "nothing under the warning")
        assertFalse(b.press("$COMPARE_AT.${b.actions.compareNumber(cy)}").enabled, "the press is off under the warning")
        val w = assertNotNull(b.api.snapshot.account?.shareWarning)
        b.m.act { vaults.cancelUncomparedShare(w) }
        b.seen()
        assertNull(b.api.snapshot.account?.shareWarning, "the bed: the warning is gone")
        // Another screen of the account hides the page.
        b.m.run({ links.openLinks() })
        b.seen()
        assertNotNull(b.api.snapshot.account?.links, "the bed: the links screen")
        b.actions.openCompare(b.actions.compareNumber(cy)) {}
        b.seen()
        assertTrue(b.asks.opens.isEmpty(), "nothing while the page is hidden")
        b.crashes.none()
    }

    @Test
    fun aMatchIsDrawnAndTheSharingPageNoLongerOffersThatContact() {
        val b = Bed(FakeScene.VAULTS)
        b.sharingWithContacts()
        b.tap(b.compareTaps().first())
        val c = b.ready()
        b.verify(assertNotNull(b.api.fake.script.codeTheyReadOut(c.userId)))
        assertIs<CompareScreen.Matched>(b.comparing())
        assertEquals(listOf(IphoneCompareRows.LABEL, IphoneCompareRows.MATCHED, IphoneCompareRows.CLOSE), b.page())
        b.tap(IphoneCompareRows.CLOSE)
        assertNull(b.comparing())
        assertTrue(IphoneSharingRows.TITLE in b.ids(), "the Sharing page: ${b.ids()}")
        val people = assertNotNull(b.api.snapshot.account?.contacts).contacts
        val row = people.first { it.userId == c.userId }
        assertTrue(row.compared, "the bed: compared")
        val left = people.filter { it.canCompare && !it.compared }
        assertEquals(left.size, b.comparePresses().count { it.startsWith("$COMPARE_AT.") && !it.endsWith(".who") && it != COMPARE_TITLE })
        // A share with them asks no warning.
        val members = assertNotNull(b.api.snapshot.account?.members)
        b.m.run({ vaults.addMember(members, row, MemberRole.READER) })
        b.seen()
        assertNull(b.api.snapshot.account?.shareWarning, "no warning")
        b.crashes.none()
    }

    @Test
    fun aNewerComparisonOfTheSameContactGetsANewKeyAndAKeptVerifyHandsItNothing() {
        val b = Bed(FakeScene.COMPARE_READY)
        val first = b.ready()
        val oldTheirs = assertNotNull(b.api.fake.script.codeTheyReadOut(first.userId))
        val key0 = b.screens.rows.screenKey
        val keptVerify = b.press(IphoneCompareRows.VERIFY)
        val number0 = b.number()
        // The contact's key changed: the engine publishes a newer comparison of the same contact.
        val fc = assertNotNull(b.api.fake.session).account.contacts.first { it.userId == first.userId }
        fc.code = listOf("918273", "828384").first { it != first.code }
        fc.keyChangeWaiting = true
        b.api.fake.script.changed()
        b.seen()
        val second = b.ready()
        assertTrue(second !== first && second.replacesKey && second.userId == first.userId, "the bed: a newer comparison of the same contact")
        assertNotEquals(key0, b.screens.rows.screenKey, "the page's key changes, so the typed text goes")
        assertNotEquals(number0, b.number())
        keptVerify.tap.press(mapOf(IphoneCompareRows.FIELD to oldTheirs))
        b.seen()
        b.actions.verifyCompare(first.userId, number0, oldTheirs) {}
        b.seen()
        assertTrue(b.asks.submits.isEmpty(), "digits typed for the older comparison are never handed over")
        val theirs = assertNotNull(b.api.fake.script.codeTheyReadOut(second.userId))
        b.verify(theirs)
        assertEquals(1, b.asks.submits.size, "the newer comparison's own Verify asks once")
        assertSame(second, b.asks.submits[0].first)
        assertEquals(theirs, b.asks.submits[0].second)
        b.crashes.none()
    }

    @Test
    fun aKeptComparePressOpensNothingOnceItsContactLeavesTheGroup() {
        val b = Bed(FakeScene.VAULTS)
        b.sharingWithContacts()
        b.addReady("Aaron", "314159")
        b.addReady("Abby", "271828")
        val offered = b.offered()
        assertTrue(offered.size >= 2, "the bed: two offered")
        val a = offered[0]
        val other = offered[1]
        assertTrue(a.label != other.label, "the bed: two labels")
        val kept = b.press(b.compareIdOf(a.label))
        b.comparedElsewhere(a.userId)
        assertTrue(b.offered().none { it.userId == a.userId }, "the bed: the first contact left the group")
        kept.tap.press(emptyMap())
        b.seen()
        assertTrue(b.asks.opens.isEmpty(), "a press drawn for one contact opens nobody else")
        assertNull(b.comparing())
        b.tap(b.compareIdOf(other.label))
        assertEquals(listOf(other.userId), b.asks.opens, "the fresh press opens its own contact, once")
        assertEquals(other.userId, b.comparing()?.userId)
        b.crashes.none()
    }

    @Test
    fun anUnchangedComparisonKeepsItsNumberAndKeyOverManySnapshots() {
        val b = Bed(FakeScene.COMPARE_READY)
        val c = b.ready()
        val key = b.screens.rows.screenKey
        val n = b.number()
        repeat(20) {
            b.api.fake.script.changed()
            b.seen()
            assertSame(c, b.ready(), "the bed: the engine keeps the same comparison")
            assertEquals(key, b.screens.rows.screenKey)
            assertEquals(n, b.number())
        }
        val wrong = wrongCode(c.code, assertNotNull(b.api.fake.script.codeTheyReadOut(c.userId)))
        b.asks.submitGate = CompletableDeferred()
        b.verify(wrong)
        b.verify(wrong)
        assertEquals(1, b.asks.submits.size, "Verify asks once")
        assertSame(c, b.asks.submits[0].first)
        assertNotNull(b.asks.submitGate).complete(Unit)
        b.asks.submitGate = null
        b.seen()
        b.crashes.none()
    }

    @Test
    fun theGroupsIdsHoldNoPlaceNoIdNoLabelAndAKeptPressOpensNothingAfterALock() {
        val b = Bed(FakeScene.VAULTS)
        b.sharingWithContacts()
        b.addReady("Aaron", "314159")
        b.addReady("Abby", "271828")
        val offered = b.offered()
        assertTrue(offered.size >= 3, "the bed: three offered")
        assertEquals(offered.size, offered.map { it.label }.toSet().size, "the bed: one label each")
        val before = offered.associate { it.userId to b.compareIdOf(it.label) }
        assertEquals(before.size, before.values.toSet().size, "two contacts never share a number")
        val people = assertNotNull(b.api.snapshot.account?.contacts).contacts
        for (id in b.comparePresses()) for (c in people) assertFalse(id.contains(c.userId) || id.contains(c.label), id)
        // The first contact leaves the group: every other contact keeps its id, and the id that went names nobody.
        val gone = offered.first()
        b.comparedElsewhere(gone.userId)
        val left = b.offered()
        assertEquals(offered.size - 1, left.size, "the bed: one left the group")
        for (c in left) assertEquals(before[c.userId], b.compareIdOf(c.label), "an id follows its contact, not its place")
        assertFalse(before[gone.userId] in b.compareTaps(), "the id that went names nobody")
        // A press kept from before a lock opens nothing after the unlock, nor once the page and its contacts open again.
        val kept = b.press(b.compareIdOf(left.first().label))
        b.lock()
        b.unlock()
        kept.tap.press(emptyMap())
        b.seen()
        b.sharingWithContacts()
        kept.tap.press(emptyMap())
        b.seen()
        assertTrue(b.asks.opens.isEmpty(), "a kept press opens nothing after a lock")
        assertNull(b.comparing())
        b.crashes.none()
    }

    @Test
    fun readingTheRemovalQuestionWhileAVerifyIsAwaitedLeavesTheVerifyAndTheKey() {
        val b = Bed(FakeScene.VAULTS)
        b.sharingWithContacts()
        val members = assertNotNull(b.api.snapshot.account?.members).members
        var asked: Long? = null
        for (row in members) {
            if (asked != null) break
            b.actions.removeMember(b.actions.memberNumber(row))
            b.seen()
            asked = b.m.memberRemoveAsked()
        }
        assertNotNull(asked, "the bed: a removal question stands")
        val cy = b.offered().first()
        b.openByEngine(cy.userId)
        val c = b.ready()
        assertEquals(asked, b.m.memberRemoveAsked(), "the bed: the question still stands")
        val key = b.screens.rows.screenKey
        b.asks.submitGate = CompletableDeferred()
        b.verify(wrongCode(c.code, assertNotNull(b.api.fake.script.codeTheyReadOut(c.userId))))
        assertTrue(b.m.compareVerifyAwaited(), "the bed: a Verify is awaited")
        b.api.fake.vaults.closeMembers()
        b.seen()
        assertNull(b.m.memberRemoveAsked(), "the bed: the question closes at this read")
        assertTrue(b.m.compareVerifyAwaited(), "the Verify is still awaited")
        assertEquals(key, b.screens.rows.screenKey, "the page's key is as it was")
        b.verify(wrongCode(c.code, assertNotNull(b.api.fake.script.codeTheyReadOut(c.userId))))
        assertEquals(1, b.asks.submits.size, "no second Verify while one is awaited")
        assertNotNull(b.asks.submitGate).complete(Unit)
        b.asks.submitGate = null
        b.seen()
        b.crashes.none()
    }

    @Test
    fun afterCloseAndAfterALockANewOpeningGetsANewNumberAndNoRowHoldsTheCode() {
        val b = Bed(FakeScene.COMPARE_READY)
        val c = b.ready()
        val row = assertNotNull(b.api.snapshot.account?.contacts?.contacts?.firstOrNull { it.userId == c.userId }, "the bed: the contact is listed")
        assertTrue(IphoneCompareRows.CLOSE in b.page(), "the bed: the page is drawn")
        val n0 = b.number()
        b.tap(IphoneCompareRows.CLOSE)
        assertNull(b.comparing(), "the bed: closed")
        assertNull(b.m.compareNumberNow, "no number after Close")
        assertTrue(b.texts().none { it.contains(c.code) || it.contains(grouped(c.code)) }, "no row holds the code after Close")
        b.m.run({ contacts.openCompare(row) })
        b.seen()
        assertTrue(IphoneCompareRows.CLOSE in b.page(), "the bed: the page is drawn again")
        val n1 = b.number()
        assertNotEquals(n0, n1, "a new opening after Close gets a new number")
        val c1 = b.ready()
        b.lock()
        assertNull(b.m.compareNumberNow, "no number after a lock")
        assertTrue(b.texts().none { it.contains(c1.code) || it.contains(grouped(c1.code)) }, "no row holds the code after a lock")
        b.unlock()
        b.m.run({ contacts.openCompare(row) })
        b.seen()
        assertTrue(IphoneCompareRows.CLOSE in b.page(), "the bed: the page is drawn after the unlock")
        val n2 = b.number()
        assertTrue(n2 != n0 && n2 != n1, "a new opening after a lock gets a new number")
        b.crashes.none()
    }

    /** Attack: the number of a comparison the engine ended by itself kept while the vault stays open, or the Sharing presses renumbered for it. */
    @Test
    fun aComparisonTheEngineEndsLeavesNoNumberAndTheSharingPressesKeepTheirIds() {
        val b = Bed(FakeScene.VAULTS)
        b.sharingWithContacts()
        val gone = b.addReady("Aaron", "314159")
        b.addReady("Abby", "271828")
        val before = b.compareTaps()
        assertTrue(before.size >= 2, "the bed: two presses: $before")
        b.openByEngine(gone.userId)
        b.ready()
        assertTrue(IphoneCompareRows.CLOSE in b.page(), "the bed: the comparison is drawn")
        b.number()
        val row =assertNotNull(b.api.snapshot.account?.contacts?.contacts?.firstOrNull { it.userId == gone.userId }, "the bed: listed")
        b.m.run({ contacts.removeContact(row) })
        b.seen()
        assertNull(b.comparing(), "the bed: the engine ended the comparison")
        assertNotNull(b.api.snapshot.account, "the bed: the vault stays open")
        assertNull(b.m.compareNumberNow, "no number held for an ended comparison")
        val stays = b.compareIdOf("Abby")
        repeat(3) {
            b.seen()
            assertEquals(stays, b.compareIdOf("Abby"), "snapshot ${it + 1}: the press keeps its id")
        }
        assertNull(b.m.compareNumberNow, "still none")
        b.crashes.none()
    }

    private companion object {
        const val COMPARE_AT = "vault.sharing.compare"
        const val COMPARE_TITLE = "vault.sharing.compare.title"
        const val WHO = "who"
    }
}
