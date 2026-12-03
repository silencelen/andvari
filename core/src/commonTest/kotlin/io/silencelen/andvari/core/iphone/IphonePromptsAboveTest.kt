package io.silencelen.andvari.core.iphone

import io.silencelen.andvari.core.app.AccountPrompt
import io.silencelen.andvari.core.app.AccountSnapshot
import io.silencelen.andvari.core.app.AppApi
import io.silencelen.andvari.core.app.AppSnapshot
import io.silencelen.andvari.core.app.CompareScreen
import io.silencelen.andvari.core.app.ContactsApi
import io.silencelen.andvari.core.app.CopyKey
import io.silencelen.andvari.core.app.CopyLine
import io.silencelen.andvari.core.app.PlainResult
import io.silencelen.andvari.core.app.SharedVaultsApi
import io.silencelen.andvari.core.app.UncomparedShareWarning
import io.silencelen.andvari.core.app.VaultActionResult
import io.silencelen.andvari.core.app.content.ItemText
import io.silencelen.andvari.core.app.fake.FakeAppApi
import io.silencelen.andvari.core.app.fake.FakeScene
import io.silencelen.andvari.core.trust.MemberRole
import kotlinx.coroutines.CompletableDeferred
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

/**
 * The prompts drawn above the vault's pages: a shared vault offered to the account and a contact's changed key, in one
 * section at the top of every page that builds it.
 */
class IphonePromptsAboveTest {
    /**
     * The fake, whose snapshot can say busy and carry the case's own prompts, comparison and warning before a share,
     * which records each opening of a comparison for a new key, each answer to an offered vault and each create, at once
     * or when a case lets them.
     */
    private class Api(val fake: FakeAppApi) : AppApi by fake {
        var busy = false
        var prompts: List<AccountPrompt>? = null
        var comparing: CompareScreen? = null
        var warning: UncomparedShareWarning? = null
        val compared = ArrayList<AccountPrompt.KeyChanged>()
        val answered = ArrayList<Pair<Boolean, AccountPrompt.IncomingVault>>()
        var created = 0
        var compareGate: CompletableDeferred<PlainResult>? = null
        var createGate: CompletableDeferred<VaultActionResult>? = null
        var compareAnswer = PlainResult.DONE

        inner class Contacts(inner: ContactsApi) : ContactsApi by inner {
            override suspend fun openCompareForNewKey(prompt: AccountPrompt.KeyChanged): PlainResult {
                compared += prompt
                val r = compareGate?.await() ?: compareAnswer
                if (r == PlainResult.DONE) comparing = CompareScreen.Waiting(prompt.userId, prompt.label)
                return r
            }
        }

        inner class Vaults(inner: SharedVaultsApi) : SharedVaultsApi by inner {
            override suspend fun acceptIncoming(prompt: AccountPrompt.IncomingVault): VaultActionResult {
                answered += true to prompt
                return VaultActionResult.DONE
            }

            override suspend fun declineIncoming(prompt: AccountPrompt.IncomingVault): VaultActionResult {
                answered += false to prompt
                return VaultActionResult.DONE
            }

            override suspend fun createVault(name: String): VaultActionResult {
                created++
                return createGate?.await() ?: VaultActionResult.DONE
            }
        }

        override val contacts: ContactsApi get() = Contacts(fake.contacts)

        override val vaults: SharedVaultsApi get() = Vaults(fake.vaults)

        override val snapshot: AppSnapshot
            get() {
                val s = fake.snapshot
                val a = s.account
                val account = if (a != null) withParts(a, prompts ?: a.prompts, comparing ?: a.comparing, warning ?: a.shareWarning) else null
                return AppSnapshot(s.phase, s.entry, s.locked, account, s.instance, s.oldData, busy || s.busy)
            }
    }

    private class Bed {
        val crashes = Crashes()
        val api = Api(fake(FakeScene.VAULTS))
        val m = model(api, crashes)
        val screens = IphoneScreens(m, crashes.scope, {})

        init {
            seen()
        }

        fun seen() = m.onSnapshot(api.snapshot)
        fun all(): List<IphoneRow> = ArrayList<IphoneRow>().also { out -> IphoneForm.walk(drawn().rows) { out += it } }
        fun ids(): List<String> = all().map { it.id }.filter { !it.startsWith("frame.") }
        fun row(id: String): IphoneRow = all().single { it.id == id }
        fun press(id: String): IphoneRow.Press = assertIs<IphoneRow.Press>(row(id), id)

        /** The rows of the vault's pages, drawn from this bed's own snapshot. */
        fun drawn(): IphoneRowList {
            val s = api.snapshot
            return IphoneVaultRows.open(IphoneForm(m, null, {}, {}), m, "case", { s }, screens.actions) { it }
        }

        fun tap(id: String) {
            press(id).tap.press(emptyMap())
            seen()
        }

        fun offer(vararg p: AccountPrompt) {
            api.prompts = p.toList()
            seen()
        }

        fun open() {
            tap(SHARING)
            assertTrue(m.sharingOnShow(), "the bed: the Sharing page")
        }

        fun keyIds(): List<String> = ids().filter { it.startsWith(KEY_AT) }
        fun compares(): List<String> = keyIds().filter { it.endsWith(".compare") }
        fun saids(): List<String> = keyIds().filter { it.endsWith(".said") }
        fun offerIds(): List<String> = ids().filter { it.startsWith(INCOMING_AT) }
        fun sectionPresses(): List<IphoneRow.Press> =
            all().filterIsInstance<IphoneRow.Press>().filter { it.id.startsWith(KEY_AT) || it.id.startsWith(INCOMING_AT) }
    }

    private companion object {
        const val SHARING = "vault.sharing"
        const val CREATE = "vault.sharing.create"
        const val NAME = "vault.sharing.create.name"
        const val TITLE = "vault.above.prompts.title"
        const val KEY_AT = "vault.above.prompts.key."
        const val INCOMING_AT = "vault.sharing.incoming."

        fun lineOf(p: AccountPrompt.KeyChanged): String =
            IphoneText.of(CopyLine(CopyKey.CONTACT_KEY_CHANGED, listOf(ItemText.label(p.label)))).shown()

        fun withParts(a: AccountSnapshot, p: List<AccountPrompt>, comparing: CompareScreen?, warning: UncomparedShareWarning?) = AccountSnapshot(
            email = a.email,
            accountId = a.accountId,
            operatorAccount = a.operatorAccount,
            serverStopped = a.serverStopped,
            prompts = p,
            vaults = a.vaults,
            contacts = a.contacts,
            comparing = comparing,
            links = a.links,
            opened = a.opened,
            members = a.members,
            shareWarning = warning,
            moving = a.moving,
            devices = a.devices,
            deviceLink = a.deviceLink,
            recovery = a.recovery,
            kit = a.kit,
            deletion = a.deletion,
            quickUnlock = a.quickUnlock,
            policy = a.policy,
            twoStep = a.twoStep,
            kitAfterMove = a.kitAfterMove,
            contentRevision = a.contentRevision,
            signedOutByServer = a.signedOutByServer,
            sessionNotConfirmed = a.sessionNotConfirmed,
            endLine = a.endLine,
            inviteNotUsed = a.inviteNotUsed,
            liveUpdates = a.liveUpdates,
            unfinishedMoves = a.unfinishedMoves,
            movesStoredOutside = a.movesStoredOutside,
            signInNotice = a.signInNotice,
            kitDueAtOpening = a.kitDueAtOpening,
            moveNotes = a.moveNotes,
            waitingNotices = a.waitingNotices,
            restoredStop = a.restoredStop,
        )
    }

    /** Attack: no section, the line or the press missing or in other words, another prompt or no prompt asked, or twice. */
    @Test
    fun aChangedKeyStandsAboveTheListWithItsLineAndOnePressThatOpensItsComparison() {
        val b = Bed()
        val p = AccountPrompt.KeyChanged("user-k", "Kim")
        b.offer(p)
        val ids = b.ids()
        val key = b.keyIds()
        assertEquals(2, key.size, "$ids")
        val start = ids.indexOf(TITLE)
        assertTrue(start >= 0, "the section's title: $ids")
        assertEquals(listOf(TITLE) + key, ids.subList(start, start + 3), "the title, then the prompt")
        assertTrue(start < ids.indexOf(IphoneVaultRows.SEARCH), "above the search: $ids")
        val title = assertIs<IphoneRow.Title>(b.row(TITLE))
        assertEquals(IphonePlaceholder.PROMPTS, assertIs<IphoneText.Ph>(title.text).placeholder)
        val line = assertIs<IphoneRow.Line>(b.row(key[0]))
        assertEquals(lineOf(p), line.text.shown())
        val press = b.press(key[1])
        assertEquals(IphoneText.of(CopyKey.COMPARE_CODES).shown(), press.label.shown())
        assertEquals(IphonePressStyle.SECOND, press.style)
        assertTrue(press.enabled && !press.busy, "free")
        assertEquals(emptyList(), press.sends)

        b.tap(key[1])
        assertEquals(1, b.api.compared.size, "once")
        assertSame(p, b.api.compared.single())
        assertEquals("user-k", b.api.snapshot.account?.comparing?.userId, "the comparison of the person the line names")
        b.crashes.none()
    }

    /** Attack: one press for two people, a press that asks for the other person, a person's id carried in a row's id. */
    @Test
    fun twoChangedKeysForTwoPeopleHaveTheirOwnLinesAndPressesAndNoIdNamesAPerson() {
        val b = Bed()
        val first = AccountPrompt.KeyChanged("user-first-q7", "Ann")
        val second = AccountPrompt.KeyChanged("user-second-q7", "Bo")
        b.offer(first, second)
        val key = b.keyIds()
        assertEquals(4, key.size, "$key")
        val lines = key.filter { it.endsWith(".line") }
        val presses = b.compares()
        assertEquals(2, lines.size, "$key")
        assertEquals(2, presses.size, "$key")
        assertEquals(2, presses.toSet().size, "two ids")
        assertEquals(listOf(lineOf(first), lineOf(second)), lines.map { assertIs<IphoneRow.Line>(b.row(it)).text.shown() }, "the snapshot's order")
        for (id in b.ids()) assertFalse("q7" in id || "user-" in id, id)

        b.tap(presses[1])
        assertEquals(1, b.api.compared.size)
        assertSame(second, b.api.compared.single())
        b.crashes.none()
    }

    /** Attack: a press kept from an earlier picture that asks after its prompt was renewed or answered, a number reused. */
    @Test
    fun aKeptPressAsksNothingOnceItsPromptWasAnsweredOrRenewedAndTheRenewedOneGetsANewNumber() {
        val b = Bed()
        val p = AccountPrompt.KeyChanged("user-k", "Kim")
        b.offer(p)
        val earlier = b.keyIds()
        val kept = b.press(b.compares().single()).tap

        // Renewed by the engine: a new object for the same person.
        val renewed = AccountPrompt.KeyChanged("user-k", "Kim")
        b.offer(renewed)
        kept.press(emptyMap())
        b.seen()
        var answered: PlainResult? = PlainResult.DONE
        b.screens.actions.compareNewKey(p) { answered = it }
        assertNull(answered, "nothing asked: null")
        assertEquals(emptyList(), b.api.compared, "renewed")
        val renewedIds = b.keyIds()
        assertEquals(2, renewedIds.size, "$renewedIds")
        assertTrue(renewedIds.none { it in earlier }, "a new number: $earlier $renewedIds")

        // Answered: it no longer stands.
        val keptRenewed = b.press(b.compares().single()).tap
        b.offer()
        keptRenewed.press(emptyMap())
        kept.press(emptyMap())
        b.seen()
        b.screens.actions.compareNewKey(renewed) {}
        assertEquals(emptyList(), b.api.compared, "answered")
        assertEquals(emptyList(), b.keyIds(), "nothing drawn")

        // The same object back: numbered anew, and the press kept from before it went asks nothing.
        b.offer(renewed)
        val back = b.keyIds()
        assertTrue(back.none { it in earlier || it in renewedIds }, "a number never given twice: $back")
        keptRenewed.press(emptyMap())
        b.seen()
        assertEquals(emptyList(), b.api.compared, "kept from before it went")
        b.tap(b.compares().single())
        assertSame(renewed, b.api.compared.single())
        b.crashes.none()
    }

    /** Attack: a press drawn on or a kept press that asks while busy, while another ask runs, or under another screen. */
    @Test
    fun thePressesAreOffAndAKeptPressAsksNothingWhileBusyWhileAnotherAskRunsAndUnderAnotherScreen() {
        val b = Bed()
        val p = AccountPrompt.KeyChanged("user-k", "Kim")
        val offer = AccountPrompt.IncomingVault("vault-in", "Ann", "Team", 3L)
        b.offer(offer, p)
        assertEquals(3, b.sectionPresses().size, "the bed: three presses")
        assertTrue(b.sectionPresses().all { it.enabled }, "free")
        val kept = b.press(b.compares().single()).tap
        val keptAccept = b.press(b.offerIds().single { it.endsWith(".accept") }).tap
        fun keptAsk() {
            kept.press(emptyMap())
            keptAccept.press(emptyMap())
            b.seen()
            b.screens.actions.compareNewKey(p) {}
            b.screens.actions.acceptIncomingVault(offer) {}
        }

        // Busy.
        b.api.busy = true
        b.seen()
        assertTrue(b.sectionPresses().none { it.enabled }, "off while busy")
        keptAsk()
        assertEquals(emptyList(), b.api.compared, "busy")
        assertEquals(emptyList(), b.api.answered, "busy")
        b.api.busy = false
        b.seen()
        assertTrue(b.sectionPresses().all { it.enabled }, "free again")

        // An ask of the section awaited.
        val gate = CompletableDeferred<PlainResult>()
        b.api.compareGate = gate
        b.tap(b.compares().single())
        assertEquals(1, b.api.compared.size, "the bed: asked")
        assertTrue(b.sectionPresses().none { it.enabled }, "off while the comparison is awaited")
        keptAsk()
        assertEquals(1, b.api.compared.size, "one at a time")
        assertEquals(emptyList(), b.api.answered, "nothing beside it")
        b.api.compareGate = null
        gate.complete(PlainResult.STALE)
        b.seen()
        assertTrue(b.sectionPresses().all { it.enabled }, "after the answer")

        // A create of the Sharing page awaited.
        b.open()
        val createGate = CompletableDeferred<VaultActionResult>()
        b.api.createGate = createGate
        b.press(CREATE).tap.press(mapOf(NAME to "Team"))
        b.seen()
        assertEquals(1, b.api.created, "the bed: the create asked")
        assertTrue(b.sectionPresses().none { it.enabled }, "off while the create is awaited")
        keptAsk()
        assertEquals(1, b.api.compared.size, "the create")
        assertEquals(emptyList(), b.api.answered, "the create")
        createGate.complete(VaultActionResult.DONE)
        b.seen()
        assertTrue(b.sectionPresses().all { it.enabled }, "after the create")
        b.screens.actions.closeSharing()
        b.seen()

        // The comparison's own page in front.
        b.tap(b.compares().single())
        assertEquals(2, b.api.compared.size, "the bed: opened")
        assertNotNull(b.api.snapshot.account?.comparing, "the bed: the comparison stands")
        assertTrue(b.sectionPresses().none { it.enabled }, "off under the comparison")
        keptAsk()
        assertEquals(2, b.api.compared.size, "the comparison")
        assertEquals(emptyList(), b.api.answered, "the comparison")
        b.api.comparing = null
        b.seen()

        // The page of the people in front.
        b.open()
        b.screens.actions.openPeople {}
        b.seen()
        val s = b.api.snapshot
        assertFalse(IphoneVaultRows.shows(b.m.placeOf(s), s), "the bed: the page of the people stands")
        keptAsk()
        assertEquals(2, b.api.compared.size, "the people")
        assertEquals(emptyList(), b.api.answered, "the people")
        b.crashes.none()
    }

    /** Attack: a refusal said nowhere, said twice, said in the place of the prompt, or a prompt that goes with it. */
    @Test
    fun aRefusalIsSaidUnderThePromptAndThePromptStaysDrawn() {
        val b = Bed()
        val p = AccountPrompt.KeyChanged("user-k", "Kim")
        b.offer(p)
        b.api.compareAnswer = PlainResult.FAILED
        b.tap(b.compares().single())
        assertEquals(1, b.api.compared.size, "the bed: asked")
        val key = b.keyIds()
        assertEquals(listOf("line", "said", "compare"), key.map { it.substringAfterLast('.') }, "$key")
        val said = assertIs<IphoneRow.Line>(b.row(key[1]))
        assertEquals(IphoneLineLook.ERROR, said.look)
        val s = b.api.snapshot
        val words = b.m.wordsFor(PlainResult.FAILED) ?: Words.ofResult()
        val expected = assertNotNull(IphoneSentences.said(Said(b.m.placeOf(s), PlainResult.FAILED, words)))
        assertEquals(expected.shown(), said.text.shown())
        assertNull(b.m.saidOn(s), "said once, under the prompt")
        assertEquals(lineOf(p), assertIs<IphoneRow.Line>(b.row(key[0])).text.shown(), "the prompt stays")
        assertTrue(b.press(key[2]).enabled, "and can be pressed again")

        // A lock lets the line go.
        b.m.lock()
        b.seen()
        assertTrue(b.ids().none { it.endsWith(".said") && it.startsWith(KEY_AT) }, "gone with the lock")
        b.crashes.none()
    }

    /** Attack: an offer drawn twice on the Sharing page, missing on a page that builds the top, or answered from nowhere. */
    @Test
    fun theOfferedVaultIsDrawnOnceOnEveryPageThatBuildsTheTopAndIsAcceptedFromTheList() {
        val b = Bed()
        val offer = AccountPrompt.IncomingVault("vault-in", "Ann", "Team", 3L)
        b.offer(offer)
        val listIds = b.offerIds()
        assertEquals(listOf("line", "accept", "decline"), listIds.map { it.substringAfterLast('.') }, "$listIds")
        for (id in listIds) assertTrue(id.startsWith("vault.sharing.incoming.vault-in.3."), id)
        assertEquals(1, b.ids().count { it == TITLE }, "one title")
        assertTrue(b.ids().indexOf(TITLE) < b.ids().indexOf(listIds[0]), "the title first")

        b.open()
        assertEquals(listIds, b.offerIds(), "the Sharing page: the same rows, once")
        assertEquals(1, b.ids().count { it == TITLE }, "one title on the Sharing page")
        b.screens.actions.closeSharing()
        b.seen()

        b.screens.actions.openSettings()
        b.seen()
        assertTrue(b.m.settingsOnShow(), "the bed: Settings")
        assertEquals(listIds, b.offerIds(), "Settings")
        b.screens.actions.closeSettings()
        b.seen()

        b.tap(listIds[1])
        assertEquals(1, b.api.answered.size, "accepted from the list")
        assertTrue(b.api.answered.single().first)
        assertSame(offer, b.api.answered.single().second)
        b.crashes.none()
    }

    /** Attack: the quiet line kept for the two drawn kinds, or dropped while another kind waits, or the two kinds hidden by it. */
    @Test
    fun theQuietLineStandsOnlyForAKindNotDrawnYet() {
        val b = Bed()
        val a = assertNotNull(b.api.snapshot.account)
        assertTrue(a.kitAfterMove == null && a.unfinishedMoves.isEmpty(), "the bed: no kit due and no unfinished move")
        val offer = AccountPrompt.IncomingVault("vault-in", "Ann", "Team", 3L)
        val key = AccountPrompt.KeyChanged("user-k", "Kim")
        b.offer(offer, key)
        val ids = b.ids()
        assertFalse(IphoneVaultRows.ABOVE_MORE in ids, "$ids")
        fun drawnKinds(l: List<String>) = l.filter { it == TITLE || it.startsWith(KEY_AT) || it.startsWith(INCOMING_AT) }
        assertEquals(6, drawnKinds(ids).size, "$ids")

        b.offer(offer, AccountPrompt.NewPerson("user-n", "Dee", "iPad"), key)
        val withPerson = b.ids()
        assertEquals(1, withPerson.count { it == IphoneVaultRows.ABOVE_MORE }, "$withPerson")
        assertEquals(drawnKinds(ids), drawnKinds(withPerson), "the two drawn kinds beside it")
        b.crashes.none()
    }

    /** Attack: a refusal said under a new object the engine hands for the same person, or under another person's prompt. */
    @Test
    fun aRefusalIsSaidOnlyUnderThePromptObjectItWasAskedFor() {
        val b = Bed()
        val first = AccountPrompt.KeyChanged("user-k", "Kim")
        val other = AccountPrompt.KeyChanged("user-o", "Lee")
        b.offer(first, other)
        val firstAt = b.compares()[0].removeSuffix("compare")
        b.api.compareAnswer = PlainResult.FAILED
        b.tap(b.compares()[0])
        assertEquals(listOf(first), b.api.compared, "the bed: asked for the first")
        assertEquals(listOf(firstAt + "said"), b.saids(), "under the first only: ${b.ids()}")

        val renewed = AccountPrompt.KeyChanged("user-k", "Kim Two")
        b.offer(renewed, other)
        assertEquals(2, b.compares().size, "the bed: the renewed prompt drawn")
        assertEquals(emptyList(), b.saids(), "nothing under the renewed object: ${b.ids()}")
        assertNull(b.m.keyChangedSaid(renewed))
        assertNull(b.m.keyChangedSaid(other))
        b.crashes.none()
    }

    /** Attack: a refusal kept by the person and said under an equal object that stands after its own object went. */
    @Test
    fun aRefusalGoesWithItsObjectAndIsNotSaidUnderAnEqualObjectThatStandsLater() {
        val b = Bed()
        val p = AccountPrompt.KeyChanged("user-k", "Kim")
        b.offer(p)
        b.api.compareAnswer = PlainResult.FAILED
        b.tap(b.compares().single())
        assertEquals(1, b.saids().size, "the bed: said")

        // The page hidden for a moment while its object stands: still said when the page is back.
        b.open()
        b.screens.actions.openPeople {}
        b.seen()
        val s = b.api.snapshot
        assertFalse(IphoneVaultRows.shows(b.m.placeOf(s), s), "the bed: the page of the people stands")
        b.screens.actions.closePeople()
        b.seen()
        assertEquals(1, b.saids().size, "kept while its object stands: ${b.ids()}")

        // The object goes while nothing of the section is drawn; an equal object stands later.
        b.offer()
        val equal = AccountPrompt.KeyChanged("user-k", "Kim")
        b.offer(equal)
        assertEquals(1, b.compares().size, "the bed: the equal object drawn")
        assertEquals(emptyList(), b.saids(), "nothing under the equal object: ${b.ids()}")

        // Nor under the first object when it stands again.
        b.offer(p)
        assertEquals(emptyList(), b.saids(), "nothing once its object went: ${b.ids()}")
        b.crashes.none()
    }

    /** Attack: an answer that arrives after its object went, kept and said under a prompt that stands then or later. */
    @Test
    fun aRefusalThatArrivesAfterItsObjectWentIsKeptNowhere() {
        val b = Bed()
        val p = AccountPrompt.KeyChanged("user-k", "Kim")
        b.offer(p)

        // By the model's own act.
        val gate = CompletableDeferred<PlainResult>()
        b.api.compareGate = gate
        var answer: PlainResult? = null
        assertNotNull(b.m.openCompareForNewKeyAnswering(p) { answer = it }, "the bed: asked")
        assertEquals(listOf(p), b.api.compared, "the bed: asked for it")
        b.offer()
        b.api.compareGate = null
        gate.complete(PlainResult.FAILED)
        b.seen()
        assertEquals(PlainResult.FAILED, answer, "the bed: the answer arrived")
        b.offer(p)
        assertEquals(emptyList(), b.saids(), "nothing under the same object back: ${b.ids()}")
        val equal = AccountPrompt.KeyChanged("user-k", "Kim")
        b.offer(equal)
        assertEquals(emptyList(), b.saids(), "nothing under an equal object: ${b.ids()}")

        // By a tap, the object renewed while the answer is awaited.
        val tapGate = CompletableDeferred<PlainResult>()
        b.api.compareGate = tapGate
        b.tap(b.compares().single())
        assertEquals(listOf(p, equal), b.api.compared, "the bed: asked by the tap")
        val renewed = AccountPrompt.KeyChanged("user-k", "Kim Two")
        b.offer(renewed)
        b.api.compareGate = null
        tapGate.complete(PlainResult.FAILED)
        b.seen()
        assertEquals(emptyList(), b.saids(), "nothing under the renewed object: ${b.ids()}")
        b.offer(equal)
        assertEquals(emptyList(), b.saids(), "nothing later: ${b.ids()}")
        b.crashes.none()
    }

    /** Attack: a changed key's press on or asking under a warning before a share; the offered vault's presses touched. */
    @Test
    fun aChangedKeysPressIsOffWhileAWarningBeforeAShareStandsAndTheOfferedVaultIsAsBefore() {
        val b = Bed()
        val p = AccountPrompt.KeyChanged("user-k", "Kim")
        val offer = AccountPrompt.IncomingVault("vault-in", "Ann", "Team", 3L)
        b.offer(offer, p)
        assertTrue(b.sectionPresses().all { it.enabled }, "the bed: free")
        val kept = b.press(b.compares().single()).tap

        b.api.warning = UncomparedShareWarning("vault-w", "Home", "user-w", "Bo", MemberRole.READER)
        b.seen()
        assertNotNull(b.api.snapshot.account?.shareWarning, "the bed: the warning stands")
        assertFalse(b.press(b.compares().single()).enabled, "off while the warning stands")
        kept.press(emptyMap())
        b.seen()
        b.screens.actions.compareNewKey(p) {}
        assertNull(b.m.openCompareForNewKeyAnswering(p) {}, "the act refuses")
        assertEquals(emptyList(), b.api.compared, "nothing asked while the warning stands")

        val offerPresses = b.sectionPresses().filter { it.id.startsWith(INCOMING_AT) }
        assertEquals(2, offerPresses.size, "the bed: the offered vault's two presses")
        assertTrue(offerPresses.all { it.enabled }, "the offered vault's presses as before")
        b.tap(b.offerIds().single { it.endsWith(".accept") })
        assertEquals(listOf(true to offer), b.api.answered, "accepting as before")
        b.tap(b.offerIds().single { it.endsWith(".decline") })
        assertEquals(listOf(true to offer, false to offer), b.api.answered, "declining as before")

        b.api.warning = null
        b.seen()
        assertTrue(b.press(b.compares().single()).enabled, "on once the warning went")
        b.tap(b.compares().single())
        assertEquals(listOf(p), b.api.compared, "asked once the warning went")
        b.crashes.none()
    }

    /** Attack: a kept press of the section that asks the engine while the Links page stands in front. */
    @Test
    fun underTheLinksPageAKeptPressOfEachKindAsksNothing() {
        val b = Bed()
        val p = AccountPrompt.KeyChanged("user-k", "Kim")
        val offer = AccountPrompt.IncomingVault("vault-in", "Ann", "Team", 3L)
        b.offer(offer, p)
        val compare = b.press(b.compares().single()).tap
        val accept = b.press(b.offerIds().single { it.endsWith(".accept") }).tap
        val decline = b.press(b.offerIds().single { it.endsWith(".decline") }).tap

        b.open()
        b.screens.actions.openLinks {}
        b.seen()
        val s = b.api.snapshot
        assertNotNull(s.account?.links, "the bed: the links stand")
        assertFalse(IphoneVaultRows.shows(b.m.placeOf(s), s), "the bed: the Links page stands")
        compare.press(emptyMap())
        accept.press(emptyMap())
        decline.press(emptyMap())
        b.seen()
        b.screens.actions.compareNewKey(p) {}
        b.screens.actions.acceptIncomingVault(offer) {}
        b.screens.actions.declineIncomingVault(offer) {}
        assertEquals(emptyList(), b.api.compared, "the changed key's press under the links")
        assertEquals(emptyList(), b.api.answered, "the offered vault's presses under the links")
        b.crashes.none()
    }
}
