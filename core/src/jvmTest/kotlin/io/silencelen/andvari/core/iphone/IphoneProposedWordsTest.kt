package io.silencelen.andvari.core.iphone

import io.silencelen.andvari.core.app.AccountPrompt
import io.silencelen.andvari.core.app.AccountSnapshot
import io.silencelen.andvari.core.app.AppApi
import io.silencelen.andvari.core.app.AppSnapshot
import io.silencelen.andvari.core.app.ConnectResult
import io.silencelen.andvari.core.app.EntryScreen
import io.silencelen.andvari.core.app.Trouble
import io.silencelen.andvari.core.app.content.ItemText
import io.silencelen.andvari.core.app.fake.FakeAppApi
import io.silencelen.andvari.core.app.fake.FakeScene
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Lines of the iPhone's screens that were given approved words in one step, read from a fixture of names and words: each
 * holds exactly those words, every slot of them is filled where the line is drawn, and no other line gained words.
 */
class IphoneProposedWordsTest {

    private class Given(val name: String, val words: String)

    /** The fixture's rows, header left out. */
    private fun given(): List<Given> {
        val text = assertNotNull(IphoneProposedWordsTest::class.java.getResource(FIXTURE), "the fixture").readText(Charsets.UTF_8)
        val lines = text.split("\n").filter { it.isNotEmpty() }
        assertTrue(lines.size in 2..MAX_ROWS, "the fixture's size: ${lines.size}")
        assertEquals(listOf("name", "words"), lines.first().split("\t"), "the fixture's header")
        return lines.drop(1).map { line ->
            val cells = line.split("\t")
            assertEquals(2, cells.size, "two cells: $line")
            Given(cells[0], cells[1])
        }
    }

    private fun entry(name: String): IphonePlaceholder =
        assertNotNull(IphonePlaceholder.entries.firstOrNull { it.name == name }, "an entry of the iPhone's lines: $name")

    private fun slots(words: String): Set<Int> = SLOT.findAll(words).map { it.groupValues[1].toInt() }.toSet()

    private fun occurrences(text: String, part: String): Int {
        var n = 0
        var at = text.indexOf(part)
        while (at >= 0 && n <= text.length) {
            n++
            at = text.indexOf(part, at + part.length)
        }
        return n
    }

    /** Text as a person reads it once drawn: no slot left open and no placeholder's mark. */
    private fun assertWhole(text: String, what: String) {
        assertFalse(text.contains('{'), "$what: no open slot in $text")
        assertFalse(text.contains('⟦') || text.contains('⟧'), "$what: no placeholder in $text")
    }

    /** Attack: one byte of a line's words other than the fixture's; a name of the fixture that is no line here. */
    @Test
    fun everyLineOfTheFixtureHoldsItsWordsByteForByte() {
        val rows = given()
        assertEquals(rows.size, rows.map { it.name }.toSet().size, "each name once")
        for (g in rows) {
            val words = assertNotNull(entry(g.name).words, "${g.name}: words")
            assertEquals(g.words, words, g.name)
            assertTrue(g.words.encodeToByteArray().contentEquals(words.encodeToByteArray()), "${g.name}: the same bytes")
        }
    }

    /** Attack: a slot numbered past what a caller can fill (a gap in the numbers). */
    @Test
    fun theSlotsOfEveryLineAreNumberedFromZeroWithoutAGap() {
        for (g in given()) {
            val s = slots(g.words)
            assertEquals((0 until s.size).toSet(), s, "${g.name}: slots ${g.words}")
        }
    }

    /**
     * Attack: a line lost its words. The count is a floor and not a total: a later piece may bring a new line with
     * its words, and a total would then fail for a reason that is no fault.
     */
    @Test
    fun noLineLostItsWords() {
        val rows = given()
        val worded = IphonePlaceholder.entries.count { it.words != null }
        assertTrue(worded >= WORDS_BEFORE + rows.size, "lines with words: $worded")
    }

    /** Attack: a row of the fixture lost or added. */
    @Test
    fun theFixtureHoldsItsRows() {
        assertEquals(FIXTURE_ROWS, given().size, "the fixture's rows")
    }

    /** Attack: words for a line that keeps none; a line that went still an entry, or named in the fixture. */
    @Test
    fun theLinesThatKeepNoWordsStillHaveNone() {
        val names = given().map { it.name }.toSet()
        for (p in listOf(IphonePlaceholder.DEVICE_LINK_APPROVE, IphonePlaceholder.SCREEN_NOT_DRAWN)) {
            assertNull(p.words, p.name)
            assertFalse(p.name in names, "${p.name}: not in the fixture")
        }
        for (gone in listOf("SIGN_IN_BUTTON", "HEALTH_VERDICT")) {
            assertTrue(IphonePlaceholder.entries.none { it.name == gone }, "$gone: not an entry")
            assertFalse(gone in names, "$gone: not in the fixture")
        }
    }

    /**
     * Attack: an answer of the check run given another answer's words: the fixture holds the four in the order of the
     * page's parts, and the rows draw the codes in that same order, each with the entry of its own name.
     */
    @Test
    fun theCheckRunsAnswersTakeThePagesPartsInTheCodesOrder() {
        val verdicts = given().filter { it.name.startsWith(VERDICT) }
        assertEquals(IphoneHealthRows.VERDICTS.size, verdicts.size, "one row for each code: ${verdicts.map { it.name }}")
        assertEquals(IphoneHealthRows.VERDICTS.map { VERDICT + it.uppercase() }, verdicts.map { it.name }, "the page's order is the codes' order")
        for (g in verdicts) {
            val words = assertNotNull(entry(g.name).words, g.name)
            assertTrue(g.words.encodeToByteArray().contentEquals(words.encodeToByteArray()), "${g.name}: the same bytes")
            assertWhole(words, g.name)
        }
        assertEquals(verdicts.size, verdicts.map { it.words }.toSet().size, "four different texts")
    }

    /** Attack: the percent said twice, or the slot left open, in the note of sign-up's work. */
    @Test
    fun theWorkOfSignUpSaysItsPercentOnce() {
        val words = given().single { it.name == IphonePlaceholder.PROVING_WORK.name }.words
        val crashes = Crashes()
        val api = fake(FakeScene.SIGN_UP_PROVING_WORK)
        val m = model(api, crashes)
        val screens = IphoneScreens(m, crashes.scope, {})
        val shown = assertIs<EntryScreen.SignUpEmail>(api.snapshot.entry, "the bed: the first step of sign-up")
        assertTrue(shown.provingWork, "the bed: the work runs")
        val text = drawn(screens.rows).filterIsInstance<IphoneRow.Waiting>()
            .single { (it.text as? IphoneText.Ph)?.placeholder == IphonePlaceholder.PROVING_WORK }.text.shown()
        assertWhole(text, "the work")
        assertEquals(1, occurrences(text, "%"), "one percent sign: $text")
        assertEquals(1, occurrences(text, "${shown.workPercent}%"), "the percent once: $text")
        assertEquals(words.replace("{0}", shown.workPercent.toString()), text)
        crashes.none()
    }

    /** Attack: an answer not made drawn with its slot open, the person twice, or a value the words have no place for. */
    @Test
    fun aConnectionNotMadeSaysThePersonOnce() {
        val rows = given()
        for (retry in listOf(true, false)) {
            val p = if (retry) IphonePlaceholder.CONNECTION_NOT_MADE_RETRY else IphonePlaceholder.CONNECTION_NOT_MADE
            val words = rows.single { it.name == p.name }.words
            val person = "Ada"
            val prompt = AccountPrompt.ConnectionNotMade(person, if (retry) ConnectResult.UNREACHABLE else ConnectResult.EXPIRED, retry)
            val crashes = Crashes()
            val api = Prompts(fake(FakeScene.VAULTS), listOf(prompt))
            val m = model(api, crashes)
            val screens = IphoneScreens(m, crashes.scope, {})
            val s = api.snapshot
            val list = IphoneVaultRows.open(IphoneForm(m, null, {}, {}), m, "case", { s }, screens.actions) { it }
            val line = drawn(list).filterIsInstance<IphoneRow.Line>().single { (it.text as? IphoneText.Ph)?.placeholder == p }
            val text = line.text.shown()
            assertWhole(text, p.name)
            assertEquals(1, occurrences(text, ItemText.label(person)), "${p.name}: the person once: $text")
            assertEquals(words.replace("{0}", ItemText.label(person)), text, p.name)
            assertEquals(listOf(ItemText.label(person)), (line.text as IphoneText.Ph).args, "${p.name}: the person and nothing more")
            crashes.none()
        }
    }

    /** Attack: a wait the server did not name drawn with its slot open. */
    @Test
    fun aWaitWithNoLengthIsSaidWhole() {
        val text = IphoneOutcomeWords.trouble(Trouble.RATE_LIMITED, 0).shown()
        assertWhole(text, "no length of wait")
        val words = given().single { it.name == IphonePlaceholder.TROUBLE_RATE_LIMITED_NO_WAIT.name }.words
        assertEquals(words.replace("{0}", IphoneOutcomeWords.waitLength(0).shown()), text)
    }

    private fun drawn(list: IphoneRowList): List<IphoneRow> = ArrayList<IphoneRow>().also { out -> IphoneForm.walk(list.rows) { out += it } }

    /** The fake with the account's prompts replaced by [prompts]. */
    private class Prompts(val fake: FakeAppApi, val prompts: List<AccountPrompt>) : AppApi by fake {
        override val snapshot: AppSnapshot
            get() {
                val s = fake.snapshot
                val a = s.account
                val account = if (a != null) withPrompts(a, prompts) else null
                return AppSnapshot(s.phase, s.entry, s.locked, account, s.instance, s.oldData, s.busy)
            }

        fun withPrompts(a: AccountSnapshot, p: List<AccountPrompt>) = AccountSnapshot(
            email = a.email,
            accountId = a.accountId,
            operatorAccount = a.operatorAccount,
            serverStopped = a.serverStopped,
            prompts = p,
            vaults = a.vaults,
            contacts = a.contacts,
            comparing = a.comparing,
            links = a.links,
            opened = a.opened,
            members = a.members,
            shareWarning = a.shareWarning,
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

    private companion object {
        const val FIXTURE = "/iphone-proposed-words-1.tsv"
        const val MAX_ROWS = 200

        /** The fixture's rows, header left out. */
        const val FIXTURE_ROWS = 58

        /** The start of the names of the check run's four answers. */
        const val VERDICT = "HEALTH_VERDICT_"

        /** The lines of [IphonePlaceholder] that had words before this fixture's were given. */
        const val WORDS_BEFORE = 451
        val SLOT = Regex("""\{(\d+)\}""")
    }
}
