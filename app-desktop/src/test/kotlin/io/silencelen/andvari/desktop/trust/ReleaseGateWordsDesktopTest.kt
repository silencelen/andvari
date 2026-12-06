package io.silencelen.andvari.desktop.trust

import io.silencelen.andvari.core.app.ComparisonResult
import io.silencelen.andvari.core.app.CopyKey
import io.silencelen.andvari.core.app.EntryScreen
import io.silencelen.andvari.core.app.IntentResult
import io.silencelen.andvari.core.app.LinkPasswordResult
import io.silencelen.andvari.core.app.MoveResult
import io.silencelen.andvari.core.app.OperatorHelpStage
import io.silencelen.andvari.core.app.OperatorResult
import io.silencelen.andvari.core.app.SignInAnswer
import io.silencelen.andvari.core.app.Trouble
import io.silencelen.andvari.core.app.VaultActionResult
import io.silencelen.andvari.core.app.fake.FakeScene
import io.silencelen.andvari.core.app.fake.FakeScenes
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The desktop's lines that a release build refuses to ship without words: each carries the wording page's words byte
 * for byte (the fixture is written from the page by a script, one line per entry: its name, a tab, its words), each
 * split line is drawn where its state is, and the entries nothing draws are gone.
 */
class ReleaseGateWordsDesktopTest {
    private val rows: List<Pair<String, String>> =
        File("src/test/resources/release-gate-words-desktop.tsv").readText(Charsets.UTF_8).split('\n').filter { it.isNotEmpty() }.map {
            val tab = it.indexOf('\t')
            it.substring(0, tab) to it.substring(tab + 1)
        }

    private fun words(name: String): String = rows.single { it.first == name }.second

    private fun entry(name: String): Placeholder = assertNotNull(Placeholder.entries.singleOrNull { it.name == name }, "$name is an entry")

    private fun src(name: String): String = File("src/main/kotlin/io/silencelen/andvari/desktop/trust/$name").readText()

    private fun body(file: String, start: String): String = src(file).substringAfter(start).substringBefore("\n}\n")

    @Test
    fun everyLineCarriesThePageWordsByteForByte() {
        assertEquals(35, rows.size, "one fixture row per line")
        assertEquals(rows.size, rows.map { it.first }.toSet().size, "each line once")
        for ((name, words) in rows) {
            val p = entry(name)
            assertEquals(words, p.words, name)
            assertTrue(words.toByteArray(Charsets.UTF_8).contentEquals(p.words!!.toByteArray(Charsets.UTF_8)), name)
        }
    }

    @Test
    fun noEntryOfTheDesktopIsLeftWithoutWords() {
        val without = Placeholder.entries.filter { it.words.isNullOrBlank() }.map { it.name }
        assertEquals(emptyList(), without, "every entry has words")
        for (gone in listOf("RESERVED_COPY", "TROUBLE", "NOT_BUILT_YET", "KEEP_STAYS_ON_STOPPED", "OPERATOR_HELP_STAGE", "VAULT_OFFER", "INVITE_NOT_USED_DISMISS", "OP_SIGNUP_MODE")) {
            assertTrue(Placeholder.entries.none { it.name == gone }, "$gone is gone")
        }
        assertFalse("fun NotBuilt(" in src("EntryScreens.kt"), "no screen for a slice not built")
        assertTrue(CopyKey.entries.none { it.reserved }, "no shared key is reserved, so no line routes to a reserved placeholder")
    }

    @Test
    fun aStaleScreenAndAFailureEachSayTheirOwnLine() {
        val results: List<IntentResult> =
            VaultActionResult.entries + SignInAnswer.entries + LinkPasswordResult.entries + ComparisonResult.entries + MoveResult.entries + OperatorResult.entries
        var stale = 0
        var failed = 0
        for (r in results) {
            if (r.done || r.sentence != null) continue
            val said = UiText.forResult(r, 0)
            when (r.trouble) {
                Trouble.STALE -> {
                    stale++
                    assertEquals("TROUBLE_STALE", assertIs<UiText.Ph>(said, "$r").placeholder.name, "$r")
                    assertEquals(words("TROUBLE_STALE"), said.shown(), "$r")
                }
                Trouble.FAILED -> {
                    failed++
                    assertEquals("TROUBLE_FAILED", assertIs<UiText.Ph>(said, "$r").placeholder.name, "$r")
                    assertEquals(words("TROUBLE_FAILED"), said.shown(), "$r")
                }
                Trouble.SERVER_STOPPED -> assertEquals(UiText.of(CopyKey.RESTORED_NOT_ASKED).shown(), assertNotNull(said).shown(), "$r")
                else -> {}
            }
        }
        assertTrue(stale > 0 && failed > 0, "both troubles met: stale $stale, failed $failed")
    }

    @Test
    fun eachStageOfAnAdminRecoveryRequestSaysItsOwnLine() {
        val scenes = listOf(FakeScene.OPERATOR_HELP_CODE_NEEDED, FakeScene.OPERATOR_HELP_HOLDING, FakeScene.OPERATOR_HELP_AWAITING, FakeScene.OPERATOR_HELP_NOT_GENUINE)
        val met = HashSet<OperatorHelpStage>()
        for (scene in scenes) {
            val screen = assertIs<EntryScreen.OperatorHelp>(FakeScenes.desktopAt(scene).snapshot.entry, scene.name)
            assertNull(screen.endedLine, scene.name)
            met += screen.stage
            val line = operatorHelpStageLine(screen)
            assertEquals(words("OPERATOR_HELP_" + screen.stage.name), line.shown(), scene.name)
            assertFalse(line.isPlaceholder, scene.name)
        }
        assertEquals(setOf(OperatorHelpStage.CODE_NEEDED, OperatorHelpStage.HOLDING, OperatorHelpStage.AWAITING_OPERATOR, OperatorHelpStage.DID_NOT_CHECK_OUT), met)
        // No scene holds an expired request: its branch draws its own line.
        assertTrue("OperatorHelpStage.EXPIRED -> UiText.ph(Placeholder.OPERATOR_HELP_EXPIRED)" in src("LinkAndRecoveryScreens.kt"))
        assertEquals(words("OPERATOR_HELP_EXPIRED"), UiText.ph(entry("OPERATOR_HELP_EXPIRED")).shown())
    }

    @Test
    fun theServersSignOutSaysTheLockScreensLineThereAndTheOpenCopysLineAboveAnOpenVault() {
        val locked = FakeScenes.desktopAt(FakeScene.LOCKED).snapshot
        val lockedOut = rebuilt(locked, "locked" to rebuilt(assertNotNull(locked.locked), "signedOutByServer" to true))
        assertEquals(words("SIGNED_OUT_BY_SERVER"), serverEndText(lockedOut).shown(), "lock screen")
        val open = FakeScenes.desktopAt(FakeScene.VAULTS).snapshot
        assertNull(open.locked)
        val openOut = rebuilt(open, "account" to rebuilt(assertNotNull(open.account), "signedOutByServer" to true))
        assertNull(openOut.account?.endLine)
        assertEquals(words("SIGNED_OUT_BY_SERVER_OPEN"), serverEndText(openOut).shown(), "above an open vault")
        assertEquals(words("SIGN_IN_AGAIN"), UiText.ph(entry("SIGN_IN_AGAIN")).shown())
    }

    @Test
    fun anOwnershipOfferMadeToThisAccountSaysTheLineForTheOneAsked() {
        val line = body("VaultScreens.kt", "internal fun offerLine(")
        assertTrue("UiText.ph(Placeholder.VAULT_OFFER_TO_YOU)" in line, "the offer to this account, with no name in it")
        assertEquals(words("VAULT_OFFER_TO_YOU"), UiText.ph(entry("VAULT_OFFER_TO_YOU")).shown())
    }

    @Test
    fun theMissingKeyStoreQuestionSaysItsTitleThenItsBodyThenItsTwoButtons() {
        val q = body("TrustApp.kt", "private fun NoKeyStoreQuestion(")
        val order = listOf("Say(Placeholder.KEEP_NO_KEY_STORE, style = MaterialTheme.typography.titleSmall)","Placeholder.KEEP_NO_KEY_STORE_BODY)", "Placeholder.KEEP_NO_KEY_STORE_FILE)", "Placeholder.KEEP_NO_KEY_STORE_NOT)")
        val at = order.map { q.indexOf(it) }
        assertTrue(at.all { it >= 0 } && at == at.sorted(), "drawn in the page's order: $at")
    }

    @Test
    fun anUpdateListWithNoDateIsSaidInItsOwnWholeLine() {
        val fmt: (Long) -> String = { "T$it" }
        val line = updateStatusLines(null, 9L to "gh", fmt, signedAt = "").single()
        assertEquals(words("UPDATE_SIGNED_NOT_GIVEN").replace("{2}", "T9").replace("{0}", "gh"), line.shown())
        val dated = updateStatusLines(null, 9L to "gh", fmt, signedAt = "1970-01-01T00:00:00.005Z").single()
        assertEquals(UiText.ph(Placeholder.UPDATE_LAST_CHECKED, "gh", "T5", "T9").shown(), dated.shown())
    }

    @Test
    fun theUnusedInviteNoticeClosesWithClose() {
        val links = src("LinksScreens.kt")
        assertFalse("INVITE_NOT_USED_DISMISS" in links)
        assertTrue("Quieter(UiText.ph(Placeholder.DISMISS), enabled = !s.busy) { model.act { links.dismissOpened() } }" in links)
        assertEquals(words("DISMISS"), UiText.ph(Placeholder.DISMISS).shown())
    }

    @Test
    fun anAccountRowSaysEachCountWithItsNounAndOneAsOne() {
        val rows = body("OperatorScreens.kt", "private fun AccountRows(")
        for (bare in listOf("a.itemCount.toString()", "a.ownedVaultCount.toString()", "a.liveDeviceCount.toString()")) assertFalse(bare in rows, bare)
        for ((n, one, many) in listOf(Triple("itemCount", "OP_COUNT_ITEMS_ONE", "OP_COUNT_ITEMS"), Triple("ownedVaultCount", "OP_COUNT_VAULTS_ONE", "OP_COUNT_VAULTS"), Triple("liveDeviceCount", "OP_COUNT_DEVICES_ONE", "OP_COUNT_DEVICES"))) {
            assertTrue("opCount(a.$n, Placeholder.$one, Placeholder.$many)" in rows, n)
            assertEquals(words(one), opCount(1L, entry(one), entry(many)), "$n: one")
            assertEquals(words(many).replace("{0}", "3"), opCount(3, entry(one), entry(many)), "$n: three")
            assertEquals(words(many).replace("{0}", "0"), opCount(0L, entry(one), entry(many)), "$n: none")
        }
    }

    @Test
    fun eachSignUpChoiceSaysItsOwnWords() {
        val f = src("OperatorScreens.kt")
        assertFalse("Placeholder.OP_SIGNUP_MODE," in f, "never the raw mode")
        for ((m, name) in listOf("open" to "OP_SIGNUP_MODE_OPEN", "links" to "OP_SIGNUP_MODE_LINKS", "closed" to "OP_SIGNUP_MODE_CLOSED")) {
            assertTrue("\"$m\" to Placeholder.$name," in f, m)
        }
    }
}
