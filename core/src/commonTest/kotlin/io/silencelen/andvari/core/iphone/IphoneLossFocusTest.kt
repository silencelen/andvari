package io.silencelen.andvari.core.iphone

import io.silencelen.andvari.core.app.CsvImportView
import io.silencelen.andvari.core.app.KeptWayOut
import io.silencelen.andvari.core.app.VaultLogState
import io.silencelen.andvari.core.app.fake.FakeScene
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * Where a question's yes would lose something, a screen reader's own focus is moved to the first line that says so
 * ([IphoneRow.Line.focusKey]), at each step that comes up on the page on show, as the system moves it into its own
 * alerts. The yes of a question drawn in place stands in one spot through both steps, so a person who double-taps there
 * twice could lose something without hearing what. The step's other lines are said after it
 * ([IphoneRow.Line.announceKey]). The plan of an account's deletion and the line on how an import ended take the focus
 * the same way.
 */
class IphoneLossFocusTest {
    /**
     * What takes a screen reader's focus when it comes up in [rows]: the line's id, or the question's for its own
     * words, and the key.
     */
    private fun metIn(rows: List<IphoneRow>): Map<String, String> = rows.mapNotNull { r ->
        val key = when (r) {
            is IphoneRow.Line -> r.focusKey
            is IphoneRow.Ask -> r.focusKey
            else -> null
        }
        key?.let { r.id to it }
    }.toMap()

    private fun LossBed.met(): Map<String, String> = metIn(all())

    /** [first] is marked to take the focus at the first step, and [second] at the second, under a key of its own. */
    private fun assertMetAtBothSteps(b: LossBed, first: String, yes: String, second: String) {
        val before = b.met()
        assertEquals(setOf(first), before.keys, "the first step")
        b.seen()
        assertEquals(before, b.met(), "drawn again, the focus is not moved again")
        b.tap(yes)
        assertEquals(SignOutStep.SECOND, b.step, "the bed: the second step")
        val after = b.met()
        assertEquals(setOf(second), after.keys, "the second step")
        assertNotEquals(before[first], after[second], "the second step moves the focus again")
        b.crashes.none()
    }

    @Test
    fun aSignOutMovesTheFocusToItsFirstLossLineAtBothSteps() {
        val b = LossBed { LossBed.waitingAndKept(it) }
        b.tap("vault.settings")
        assertEquals(emptyMap<String, String>(), b.met(), "nothing takes the focus before the question")
        b.tap("vault.settings.signOut")
        assertMetAtBothSteps(b, "${LossBed.ASK}.line.0", "${LossBed.ASK}.yes.first", "${LossBed.ASK}.line.0")
    }

    @Test
    fun aSignOutThatLosesNothingMovesNoFocus() {
        val b = LossBed()
        b.askToSignOut()
        assertEquals(1, b.all().count { it.id == "${LossBed.ASK}.yes.first" }, "the bed: the question is open")
        assertEquals(emptyMap<String, String>(), b.met())
        b.crashes.none()
    }

    @Test
    fun aNewCountLeavesTheFocusWhereItIs() {
        val b = LossBed { LossBed.waitingAndKept(it) }
        b.askToSignOut()
        val before = b.met()
        assertEquals(setOf("${LossBed.ASK}.line.0"), before.keys, "the first step")
        val said = LossBed.saidOf(b.all())
        b.engine.offlineSave("Shop")
        b.seen()
        assertNotEquals(said, LossBed.saidOf(b.all()), "the bed: another count is said")
        assertEquals(before, b.met(), "the focus is not moved again")
        b.crashes.none()
    }

    @Test
    fun aCopyThatCannotBeOpenedMovesTheFocusToItsOneLine() {
        val b = LossBed()
        b.askToSignOutOverACopyThatCannotBeOpened()
        assertEquals(setOf("${LossBed.LOCK_ASK}.line.0"), b.met().keys)
        b.crashes.none()
    }

    @Test
    fun theKeptAccountsWarningTakesTheFocusBeforeTheLinesUnderIt() {
        val b = LossBed { LossBed.endedLink(it) }
        b.tap("${LossBed.WAY_OUT}.signOut")
        val ask = "${LossBed.WAY_OUT}.ask"
        assertMetAtBothSteps(b, "$ask.warning", "$ask.yes.first", "$ask.line.0")
    }

    /** The question before this phone's own copy of the account is removed, where that copy stands in the way. */
    @Test
    fun removingAKeptAccountsCopyMovesTheFocusToItsWarning() {
        val b = LossBed { LossBed.endedLink(it) }
        fun rows() = b.drawn { IphoneAskRows.wayOut(KeptWayOut.REMOVE_THIS_COPY, b.api.snapshot, "case", it, b.screens.actions) }
        fun tap(id: String) {
            assertIs<IphoneRow.Press>(rows().single { it.id == id }, id).tap.press(emptyMap<String, String>())
            b.seen()
        }
        assertEquals(emptyMap<String, String>(), metIn(rows()), "nothing takes the focus before the question")
        tap("case.removeCopy")
        val before = metIn(rows())
        assertEquals(setOf("case.ask.warning"), before.keys, "the first step")
        tap("case.ask.yes.first")
        assertEquals(SignOutStep.SECOND, b.step, "the bed: the second step")
        val after = metIn(rows())
        assertEquals(setOf("case.ask.line.0"), after.keys, "the second step")
        assertNotEquals(before.values.single(), after.values.single(), "the second step moves the focus again")
        b.crashes.none()
    }

    /**
     * The first step comes with the page that the link opens. Its line is marked too, but the focus is not moved: a
     * screen reader starts at the top of that page. The second step is a question on the page, and its line takes the
     * focus.
     */
    @Test
    fun aSwitchToAnotherServerMarksItsFirstLossLineAtBothSteps() {
        val b = LossBed(FakeScene.OPENED_OTHER_INSTANCE) { it.script.heldCopiesAtSignOut(1) }
        assertMetAtBothSteps(b, "${IphoneOpenedRows.UNSENT}.line.0", IphoneOpenedRows.SWITCH, "${IphoneOpenedRows.SWITCH_ASK}.line.0")
    }

    /** Settings can show both: the plan of the account's deletion keeps its key while the sign-out's question opens below it. */
    @Test
    fun aSignOutUnderAnOpenDeletionMovesTheFocusToItsOwnLine() {
        val b = LossBed { it.script.heldCopiesAtSignOut(1) }
        b.tap("vault.settings")
        b.tap("vault.settings.deletion.open")
        assertEquals(1, b.all().count { it.id == IphoneDeletionRows.WHAT_GOES }, "the bed: the plan is open")
        val plan = b.met()
        b.tap("vault.settings.signOut")
        val first = b.met()
        assertEquals(listOf(IphoneDeletionRows.WHAT_GOES, "${LossBed.ASK}.line.0"), first.keys.toList(), "both stand, the plan's line first")
        assertEquals(plan, first - "${LossBed.ASK}.line.0", "the plan's line does not move the focus again")
        b.tap("${LossBed.ASK}.yes.first")
        assertEquals(SignOutStep.SECOND, b.step, "the bed: the second step")
        val second = b.met()
        assertEquals(first.keys, second.keys, "both stand at the second step")
        assertNotEquals(first["${LossBed.ASK}.line.0"], second["${LossBed.ASK}.line.0"], "the second step moves the focus again")
        b.crashes.none()
    }

    /** The vault's list can show both: a server's card asks above, and the question on a kept vault's copy opens below it. */
    @Test
    fun aKeptVaultsQuestionUnderAServersMovesTheFocusToItsOwnLine() {
        val b = LossBed(FakeScene.CARD_STOPPED, wrap = { LossBed.forgettingThisServerLoses(it) }) { LossBed.keptInTheList(it) }
        b.tap("${LossBed.CARD_FORGET}.forget")
        assertEquals(1, b.all().count { it.id == "${LossBed.CARD_FORGET}.line.1" }, "the bed: the server's question is open")
        val server = b.met()
        b.tap("${LossBed.KEPT_AT}.remove")
        val both = b.met()
        assertEquals(listOf("${LossBed.CARD_FORGET}.line.1", "${LossBed.KEPT_AT}.ask.line"), both.keys.toList(), "both stand, the server's line first")
        assertEquals(server, both - "${LossBed.KEPT_AT}.ask.line", "the server's line does not move the focus again")
        b.crashes.none()
    }

    @Test
    fun forgettingAServerMovesTheFocusToItsFirstLine() {
        val here = LossBed(FakeScene.SERVER_STOPPED, wrap = { LossBed.forgettingThisServerLoses(it) })
        val there = LossBed(FakeScene.SERVER_CHANGED, wrap = { LossBed.forgettingTheServerThereLoses(it) }) { LossBed.aServerIsKnownThere(it) }
        for ((b, at) in listOf(here to LossBed.FORGET_SERVER, there to LossBed.FORGET_THERE)) {
            assertEquals(1, b.all().count { it.id == "$at.forget" }, "$at: the bed: the press that asks")
            assertEquals(emptyMap<String, String>(), b.met(), "$at: nothing takes the focus before the question")
            b.tap("$at.forget")
            assertEquals(setOf("$at.line.1"), b.met().keys, at)
            b.crashes.none()
        }
    }

    @Test
    fun forgettingAnAccountMovesTheFocusToItsFirstLine() {
        val unknown = LossBed()
        unknown.openTheUnansweredDeletion()
        assertEquals(emptyMap<String, String>(), unknown.met(), "nothing takes the focus before the question")
        unknown.tap("${LossBed.FORGET_UNKNOWN}.offer")
        assertEquals(setOf("${LossBed.FORGET_UNKNOWN}.line.0"), unknown.met().keys, "after a deletion with no answer")
        unknown.crashes.none()

        val earlier = LossBed { LossBed.endedLink(it) }
        assertEquals(emptyMap<String, String>(), metIn(earlier.earlierAccount(confirming = false)), "the earlier account's offer forgets nothing")
        assertEquals(setOf("case.line.1"), metIn(earlier.earlierAccount(confirming = true)).keys, "the earlier account, second step")
        earlier.crashes.none()
    }

    @Test
    fun leavingAVaultMovesTheFocusToTheLineThatUnsentChangesAreLost() {
        val b = LossBed()
        val ask = b.askToLeaveWork()
        assertEquals(setOf("$ask.under"), b.met().keys)
        b.crashes.none()
    }

    @Test
    fun removingAKeptVaultsCopyMovesTheFocusToWhatItLoses() {
        val list = LossBed { LossBed.keptInTheList(it) }
        list.tap("${LossBed.KEPT_AT}.copy")
        assertEquals(emptyMap<String, String>(), list.met(), "copying loses nothing")
        list.tap("${LossBed.KEPT_AT}.ask.back")
        list.tap("${LossBed.KEPT_AT}.remove")
        assertEquals(setOf("${LossBed.KEPT_AT}.ask.line"), list.met().keys, "in the vault's list")
        list.crashes.none()

        // On the Sharing page the question's own words say it: they take the focus, and another count is said again.
        val b = LossBed(FakeScene.VAULT_STATES)
        b.screens.actions.openSharing()
        b.seen()
        assertEquals(emptyMap<String, String>(), b.met(), "nothing takes the focus before the question")
        val keys = listOf(VaultLogState.FROZEN to 2, VaultLogState.WITHHELD to 1).map { (log, lost) ->
            val vault = assertNotNull(b.api.snapshot.account).vaults.first { it.log == log }
            assertEquals(lost, vault.lostWithCopy, "the bed: how many changes go with the copy")
            b.tap(IphoneSharingRows.vaultRowId(vault.vaultId, "removeFromDevice"))
            val at = IphoneSharingRows.vaultRowId(vault.vaultId, "removeAsk")
            assertEquals(setOf(at), b.met().keys, "on the Sharing page")
            val key = assertNotNull(b.all().filterIsInstance<IphoneRow.Ask>().single { it.id == at }.announceKey, "the question is said")
            b.tap("$at.cancel")
            key
        }
        assertEquals(2, keys.toSet().size, "another count is another key")
        b.crashes.none()
    }

    @Test
    fun theAccountsDeletionMovesTheFocusToTheFirstLineOfItsPlan() {
        val b = LossBed()
        assertEquals(setOf(IphoneDeletionRows.WHAT_GOES), metIn(b.deletionCard(2, 1)).keys, "with counts")
        assertEquals(setOf(IphoneDeletionRows.WHAT_GOES), metIn(b.deletionCard(0, 0)).keys, "with none")
        b.crashes.none()
    }

    /** What the deletion removes from this phone is read before what blocks it, the fields and the yes. */
    @Test
    fun theDeletionsCountsAreReadBeforeItsFieldsAndItsYes() {
        val b = LossBed()
        val card = "vault.settings.deletion"
        val counts = listOf("$card.lost.0", "$card.lost.1", "$card.lost.2")
        fun read(blocked: Boolean, parts: List<String>) = b.deletionCard(2, 1, blocked).map { it.id }.filter { it in parts }
        val goesOn = listOf("$card.whatGoes") + counts + listOf("$card.typeEmail", "$card.email", "$card.password", "$card.delete")
        assertEquals(goesOn, read(blocked = false, goesOn), "the counts, then the fields and the yes")
        val blocked = listOf("$card.whatGoes") + counts + listOf("$card.blocker.0.line", "$card.blocker.0.do")
        assertEquals(blocked, read(blocked = true, blocked), "the counts, then what stands in the way")
        b.crashes.none()
    }

    /** The page of an import that stopped with [error] or is [done], or its plan where neither is given. */
    private fun importRows(b: LossBed, error: String? = null, done: String? = null): List<IphoneRow> {
        val state = assertNotNull(b.engine.fakeContent, "the bed: the open vault").state
        return b.drawn { form ->
            val view = CsvImportView(
                source = "source-a", vaultId = "vault-a", vaultName = "name-a", vaultChoices = emptyList(), toImport = 3, counts = emptyList(),
                buckets = emptyList(), errors = emptyList(), note = null, progress = null, busy = false, error = error, retryable = true, done = done,
            )
            IphoneImportRows.rows(form, state, view, b.screens.actions)
        }
    }

    /** What a person can press or type into in [rows] above the line [id], as the page is read. */
    private fun actsAbove(id: String, rows: List<IphoneRow>): List<String> {
        val at = rows.indexOfFirst { it.id == id }
        assertTrue(at >= 0, "$id is on the page")
        return rows.take(at).filter { it !is IphoneRow.Line && it !is IphoneRow.Title && it !is IphoneRow.Gap }.map { it.id }
    }

    /**
     * A line that comes with a whole new page does not move the focus: the page is read in its own order. So on such a
     * page, nothing that confirms stands above the line. In the account's deletion the focus goes to the plan's first
     * line, and nothing that confirms stands above its last count.
     */
    @Test
    fun nothingThatConfirmsStandsAboveWhatIsLost() {
        val b = LossBed()
        assertEquals(emptyList<String>(), actsAbove("vault.settings.deletion.lost.2", b.deletionCard(2, 1)), "the account's deletion, above its last count")
        assertEquals(emptyList<String>(), actsAbove(IphoneImportRows.STOP, importRows(b, error = "stop-a")), "an import that stopped")
        assertEquals(emptyList<String>(), actsAbove(IphoneImportRows.DONE, importRows(b, done = "done-a")), "an import that is done")
        b.crashes.none()

        val switch = LossBed(FakeScene.OPENED_OTHER_INSTANCE) { it.script.heldCopiesAtSignOut(1) }
        val page = switch.all().filter { it.id.startsWith("${IphoneOpenedRows.ROOT}.") }
        assertEquals(emptyList<String>(), actsAbove("${IphoneOpenedRows.UNSENT}.line.0", page), "the switch to another server")
        switch.crashes.none()

        val earlier = LossBed { LossBed.endedLink(it) }
        val second = earlier.earlierAccount(confirming = true)
        assertEquals(emptyList<String>(), actsAbove(second.last { it.id.startsWith("case.line.") }.id, second), "the earlier account, second step")
        earlier.crashes.none()
    }

    @Test
    fun howAnImportEndedTakesTheFocus() {
        val b = LossBed()
        fun met(error: String? = null, done: String? = null) = metIn(importRows(b, error, done))
        assertEquals(emptyMap<String, String>(), met(), "a plan takes no focus")
        val stopped = met(error = "stop-a")
        assertEquals(setOf(IphoneImportRows.STOP), stopped.keys, "the import stopped")
        assertNotEquals(stopped, met(error = "stop-b"), "another stop moves the focus again")
        assertEquals(setOf(IphoneImportRows.DONE), met(done = "done-a").keys, "the import is done")
        b.crashes.none()
    }
}
