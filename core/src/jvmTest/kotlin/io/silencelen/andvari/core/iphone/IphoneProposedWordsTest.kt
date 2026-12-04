package io.silencelen.andvari.core.iphone

import io.silencelen.andvari.core.app.AccountPrompt
import io.silencelen.andvari.core.app.AccountSnapshot
import io.silencelen.andvari.core.app.AppApi
import io.silencelen.andvari.core.app.AppPlatform
import io.silencelen.andvari.core.app.AppSnapshot
import io.silencelen.andvari.core.app.ConnectResult
import io.silencelen.andvari.core.app.DeviceLinkHost
import io.silencelen.andvari.core.app.EntryScreen
import io.silencelen.andvari.core.app.Trouble
import io.silencelen.andvari.core.app.content.ItemText
import io.silencelen.andvari.core.app.fake.FakeAppApi
import io.silencelen.andvari.core.app.fake.FakeHostStep
import io.silencelen.andvari.core.app.fake.FakeScene
import io.silencelen.andvari.core.client.Strength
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

    /** The first fixture's rows, header left out. */
    private fun given(): List<Given> = given(FIXTURE)

    /** The second fixture's rows (the lines under a new master password and the approve line of a device link). */
    private fun second(): List<Given> = given(FIXTURE_2)

    private fun words2(name: String): String = second().single { it.name == name }.words

    /** A fixture's rows, header left out. */
    private fun given(fixture: String): List<Given> {
        val text = assertNotNull(IphoneProposedWordsTest::class.java.getResource(fixture), "the fixture $fixture").readText(Charsets.UTF_8)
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
     * its words, and a total would then fail for a reason that is no fault. The floor is the count before the second
     * fixture's lines were given words, the first fixture's lines among them, and then each line of the second.
     */
    @Test
    fun noLineLostItsWords() {
        val rows = second()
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
        for (p in listOf(IphonePlaceholder.SCREEN_NOT_DRAWN)) {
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

    /** Attack: one byte of a line's words other than the second fixture's; a name of it that is no line here; a row lost. */
    @Test
    fun everyLineOfTheSecondFixtureHoldsItsWordsByteForByte() {
        val rows = second()
        assertEquals(FIXTURE_2_ROWS, rows.size, "the second fixture's rows")
        assertEquals(rows.size, rows.map { it.name }.toSet().size, "each name once")
        assertTrue(rows.none { it.name in given().map { g -> g.name } }, "no name of the first fixture")
        for (g in rows) {
            val words = assertNotNull(entry(g.name).words, "${g.name}: words")
            assertTrue(g.words.encodeToByteArray().contentEquals(words.encodeToByteArray()), "${g.name}: the same bytes")
            val s = slots(g.words)
            assertEquals((0 until s.size).toSet(), s, "${g.name}: slots numbered from zero")
        }
    }

    /** Attack: a line under a new master password drawn as a placeholder, with its slot open, or with another value in it. */
    @Test
    fun theStrengthLinesSayTheStrengthInTheirWords() {
        val eAcute = Char(0xE9).toString()
        val cases = listOf(
            "zqxjv" to IphonePlaceholder.STRENGTH_TOO_WEAK,
            "Password1!Password1!" to IphonePlaceholder.STRENGTH_WEAKER_THAN_IT_LOOKS,
            "Tq7#mZ2!vR9xLp4%" to IphonePlaceholder.STRENGTH_LABEL,
            "Tq7#mZ2!vR9xLp4%$eAcute" to IphonePlaceholder.STRENGTH_LABEL,
        )
        var wide = 0
        for ((typed, first) in cases) {
            val label = Strength.label(Strength.estimateStrength(typed))
            val lines = IphoneStrengthLines.lines(typed)
            assertTrue(lines.size in 1..3, "the bed: lines for a text of ${typed.length} characters")
            val head = assertIs<IphoneText.Ph>(lines.first().text, "the first line")
            assertEquals(first, head.placeholder, "the bed: the branch for a text of ${typed.length} characters")
            assertEquals(listOf(label), head.args, "${first.name}: the label and nothing more")
            val text = head.shown()
            assertWhole(text, first.name)
            assertEquals(words2(first.name).replace("{0}", label), text, first.name)
            for (line in lines) assertWhole(line.text.shown(), "${first.name}: every line")
            val nonAscii = lines.mapNotNull { it.text as? IphoneText.Ph }.filter { it.placeholder == IphonePlaceholder.STRENGTH_NON_ASCII }
            assertEquals(if (typed.endsWith(eAcute)) 1 else 0, nonAscii.size, "the caution about characters outside ASCII")
            for (ph in nonAscii) {
                wide++
                assertTrue(ph.args.isEmpty(), "no value for a line with no slot")
                assertEquals(words2(IphonePlaceholder.STRENGTH_NON_ASCII.name), ph.shown())
            }
        }
        assertEquals(1, wide, "the bed: one text outside ASCII")
    }

    /** Attack: the press of fingerprint or face named on a page that does not draw it; its slots left open. */
    @Test
    fun theApproveLineWithoutTheFingerprintPressSaysTheMasterPasswordOnly() {
        val b = LinkBed()
        b.start("Ada's tablet", AppPlatform.ANDROID, offered = false)
        assertFalse(b.bioDrawn(), "the bed: no press of fingerprint or face")
        val line = b.approveLine()
        assertEquals(IphonePlaceholder.DEVICE_LINK_APPROVE, line.placeholder)
        val text = line.shown()
        assertWhole(text, "the approve line")
        val name = ItemText.label("Ada's tablet")
        val platform = ItemText.label(AppPlatform.ANDROID.wireName)
        assertEquals(words2(IphonePlaceholder.DEVICE_LINK_APPROVE.name).replace("{1}", platform).replace("{0}", name), text)
        assertTrue(name in text && platform in text, "the name and the platform: $text")
        val press = assertNotNull(IphonePlaceholder.DEVICE_LINK_APPROVE_BIOMETRIC.words, "the press's words")
        assertFalse(press in text, "the press it does not draw is not named: $text")
        b.crashes.none()
    }

    /** Attack: the line of the master password only on a page that draws the press of fingerprint or face; a second source of the choice. */
    @Test
    fun theApproveLineWithTheFingerprintPressNamesIt() {
        val b = LinkBed()
        b.start("Ada's tablet", AppPlatform.IOS, offered = true)
        assertTrue(b.bioDrawn(), "the bed: the press of fingerprint or face")
        val name = ItemText.label("Ada's tablet")
        val platform = ItemText.label(AppPlatform.IOS.wireName)
        val line = b.approveLine()
        assertEquals(WITH_BIOMETRIC, line.placeholder.name)
        assertEquals(listOf(name, platform), line.args)
        val text = line.shown()
        assertWhole(text, "the approve line")
        assertEquals(words2(WITH_BIOMETRIC).replace("{1}", platform).replace("{0}", name), text)
        val press = assertNotNull(IphonePlaceholder.DEVICE_LINK_APPROVE_BIOMETRIC.words, "the press's words")
        assertTrue(press in text, "the press it draws is named: $text")
        // The same standing state turned off and on again: the line follows the press each time.
        for (round in 0 until 4) {
            val on = round % 2 == 1
            b.offer(on)
            assertEquals(on, b.bioDrawn(), "round $round: the press")
            assertEquals(if (on) WITH_BIOMETRIC else IphonePlaceholder.DEVICE_LINK_APPROVE.name, b.approveLine().placeholder.name, "round $round: the line")
        }
        b.crashes.none()
    }

    /** Attack: a device's name taken for a slot or for a template's dollar sign, or cut, when it holds them itself. */
    @Test
    fun aDeviceNameWithASlotOrADollarIsDrawnAsItIs() {
        val names = listOf("dev {0} ice", "phone {1}", "a\$1b \$0", "{0}{1}\$")
        for (offered in listOf(false, true)) {
            val b = LinkBed()
            b.start("first", AppPlatform.WEB, offered)
            val platform = ItemText.label(AppPlatform.WEB.wireName)
            for (name in names) {
                b.rename(name)
                assertEquals(name, ItemText.label(name), "the bed: the name stays as it is in a label")
                val line = b.approveLine()
                val words = words2(line.placeholder.name)
                val text = line.shown()
                assertEquals(words.replace("{1}", platform).replace("{0}", name), text, "$offered: $name")
                assertEquals(1, occurrences(text, name), "$offered: the name once: $text")
                assertFalse(text.contains('⟦') || text.contains('⟧'), "$offered: no placeholder in $text")
            }
            b.crashes.none()
        }
    }

    /** The page of a device link on its step of approval, from the card's press, on the iPhone's fake. */
    private class LinkBed {
        val crashes = Crashes()
        val api = fake(FakeScene.VAULTS)
        val m = model(api, crashes, { 1_000L })
        val screens = IphoneScreens(m, crashes.scope, {})

        fun seen() = m.onSnapshot(api.snapshot)
        fun all(): List<IphoneRow> = ArrayList<IphoneRow>().also { out -> IphoneForm.walk(screens.rows.rows) { out += it } }
        fun tap(id: String) {
            assertIs<IphoneRow.Press>(all().single { it.id == id }, id).tap.press(emptyMap())
            seen()
        }

        fun publish() {
            api.publish()
            seen()
        }

        fun start(name: String, platform: AppPlatform, offered: Boolean) {
            if (!m.settingsOnShow()) tap(SETTINGS)
            if (api.snapshot.account?.devices == null) tap(OPEN)
            tap(ADD)
            assertIs<DeviceLinkHost.Shown>(api.snapshot.account?.deviceLink, "the bed: a link stands")
            val link = assertNotNull(api.session?.hostLink, "the bed: the engine's link")
            link.step = FakeHostStep.APPROVABLE
            link.name = name
            link.platform = platform
            offer(offered)
        }

        fun offer(on: Boolean) {
            api.script.quickUnlock = on
            publish()
            assertEquals(on, assertIs<DeviceLinkHost.Approvable>(api.snapshot.account?.deviceLink, "the bed: approvable").biometricsOffered, "the bed: offered $on")
        }

        fun rename(name: String) {
            assertNotNull(api.session?.hostLink, "the bed: the engine's link").name = name
            publish()
        }

        fun bioDrawn(): Boolean = all().any { it is IphoneRow.Press && it.id.startsWith(BIOMETRIC) }
        fun approveLine(): IphoneText.Ph =
            assertIs<IphoneText.Ph>(assertIs<IphoneRow.Line>(all().single { it.id == APPROVE_LINE }, APPROVE_LINE).text, APPROVE_LINE)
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
        const val FIXTURE_2 = "/iphone-proposed-words-2.tsv"
        const val MAX_ROWS = 200

        /** The fixture's rows, header left out. */
        const val FIXTURE_ROWS = 58

        /** The second fixture's rows, header left out. */
        const val FIXTURE_2_ROWS = 6

        /** The start of the names of the check run's four answers. */
        const val VERDICT = "HEALTH_VERDICT_"

        /** The lines of [IphonePlaceholder] that had words before the second fixture's were given. */
        const val WORDS_BEFORE = 525

        /** The approve line of a device link on a page that also draws the press of fingerprint or face. */
        const val WITH_BIOMETRIC = "DEVICE_LINK_APPROVE_WITH_BIOMETRIC"

        const val SETTINGS = "vault.settings"
        const val OPEN = "vault.settings.devices.open"
        const val ADD = "vault.settings.devices.add"
        const val APPROVE_LINE = "vault.deviceLink.approve.line"
        const val BIOMETRIC = "vault.deviceLink.approveBiometric."
        val SLOT = Regex("""\{(\d+)\}""")
    }
}
