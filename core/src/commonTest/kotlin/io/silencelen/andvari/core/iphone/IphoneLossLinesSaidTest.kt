package io.silencelen.andvari.core.iphone

import io.silencelen.andvari.core.app.AppApi
import io.silencelen.andvari.core.app.DeletionBlockerKind
import io.silencelen.andvari.core.app.DeletionBlockerRow
import io.silencelen.andvari.core.app.DeletionPlan
import io.silencelen.andvari.core.app.DeletionScreen
import io.silencelen.andvari.core.app.EarlierAccountKnown
import io.silencelen.andvari.core.app.EntryScreen
import io.silencelen.andvari.core.app.ForgetServerCheck
import io.silencelen.andvari.core.app.InstanceApi
import io.silencelen.andvari.core.app.InstanceCardState
import io.silencelen.andvari.core.app.InstanceLabel
import io.silencelen.andvari.core.app.InstanceSnapshot
import io.silencelen.andvari.core.app.LinkDeviceEnd
import io.silencelen.andvari.core.app.SendFirstResult
import io.silencelen.andvari.core.app.ServerKind
import io.silencelen.andvari.core.app.SignOutCheck
import io.silencelen.andvari.core.app.fake.FakeAppApi
import io.silencelen.andvari.core.app.fake.FakeScene
import io.silencelen.andvari.core.client.items.ItemNotice
import io.silencelen.andvari.core.client.items.VaultAccess
import io.silencelen.andvari.core.client.items.VaultStanding
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * The screens drawn over the made-up engine, made ready by [ready], and the ways to the iPhone's questions whose yes
 * would lose something; [wrap] may stand between the engine and the model.
 */
internal class LossBed(scene: FakeScene = FakeScene.VAULTS, wrap: (FakeAppApi) -> AppApi = { it }, ready: (FakeAppApi) -> Unit = {}) {
    val crashes = Crashes()
    val engine: FakeAppApi = fake(scene).also(ready)
    val api: AppApi = wrap(engine)
    val m = model(api, crashes)
    val screens = IphoneScreens(m, crashes.scope, {})

    init {
        seen()
    }

    fun seen() = m.onSnapshot(api.snapshot)
    fun all(): List<IphoneRow> = ArrayList<IphoneRow>().also { out -> IphoneForm.walk(screens.rows.rows) { out += it } }

    fun tap(id: String) {
        assertIs<IphoneRow.Press>(all().single { it.id == id }, id).tap.press(emptyMap<String, String>())
        seen()
    }

    /** The rows [build] makes, as a list of their own. */
    fun drawn(build: (IphoneForm) -> List<IphoneRow>): List<IphoneRow> {
        val form = IphoneForm(m, null, {}, {})
        val list = form.list("case", false, false, false) { build(form) }
        return ArrayList<IphoneRow>().also { out -> IphoneForm.walk(list.rows) { out += it } }
    }

    val step: SignOutStep get() = m.signOutAskShown.value.step

    /** Settings' sign-out question opens. */
    fun askToSignOut() {
        tap("vault.settings")
        tap("vault.settings.signOut")
    }

    /** The lock screen's sign-out question opens over a copy that can't be opened. */
    fun askToSignOutOverACopyThatCannotBeOpened() {
        engine.script.openingFails(true)
        screens.actions.lock()
        seen()
        tap("lock.signOut")
        assertEquals(1, all().count { it.id == "$LOCK_ASK.yes.delete" }, "the bed: the copy can't be opened")
    }

    /** The account's deletion got no answer: its card in Settings offers to forget the account on this phone. */
    fun openTheUnansweredDeletion() {
        screens.actions.openSettings()
        seen()
        tap("vault.settings.deletion.open")
        assertNotNull(engine.session, "the bed: a session").deletionUnknown = true
        engine.script.deletionOutcomeUnknown = true
        engine.publish()
        seen()
    }

    /**
     * The open deletion card of an account whose deletion takes [unsent] unsent changes and [held] kept vaults with it;
     * where [blocked], something stands in its way.
     */
    fun deletionCard(unsent: Int?, held: Int?, blocked: Boolean = false): List<IphoneRow> =
        drawn { IphoneDeletionRows.card(it, deletion(unsent, held, blocked), false, false, false, null, screens.actions) }

    /** The rows of the earlier account's offer, or of its second step where [confirming]. */
    fun earlierAccount(confirming: Boolean): List<IphoneRow> {
        val offer = EarlierAccountKnown(
            "ada@example.com", InstanceLabel("Server", HOME, ServerKind.PUBLIC_SERVER, false),
            true, 2, confirming, HOME, "ada@example.com", "earlier:ada", assertNotNull(api.snapshot.entry), "served:ada",
        )
        return drawn { IphoneAskRows.earlierAccount(offer, api.snapshot, "case", it, screens.actions) }
    }

    /** The question before leaving the shared vault Work opens; its id. */
    fun askToLeaveWork(): String {
        screens.actions.openSharing()
        seen()
        val work = assertNotNull(api.snapshot.account).vaults.single { it.name == "Work" }.vaultId
        tap(IphoneSharingRows.vaultRowId(work, "leave"))
        return IphoneSharingRows.vaultRowId(work, "leaveAsk")
    }

    companion object {
        const val ASK = "vault.settings.signOutAsk"
        const val LOCK_ASK = "lock.signOutAsk"
        const val WAY_OUT = "linkEnded.wayOut"
        const val FORGET_UNKNOWN = "vault.settings.deletion.forget"
        const val FORGET_SERVER = "serverChanged.forget"
        const val FORGET_THERE = "serverChanged.forgetOther"
        const val CARD_FORGET = "vault.card.forget"
        const val HOME = "https://server.example.com"
        const val THERE = "https://family.example"
        const val KEPT = "00000000-0000-4000-8000-0000000000a1"
        val KEPT_AT = "vault.held." + IphoneImportRows.idPart(KEPT)

        /** What a screen reader says by itself of [rows], in their order: each line's id and its key. */
        fun saidOf(rows: List<IphoneRow>): Map<String, String> =
            rows.filterIsInstance<IphoneRow.Line>().mapNotNull { l -> l.announceKey?.let { l.id to it } }.toMap()

        /** A change waits to be sent, and one vault is kept under Recently removed. */
        fun waitingAndKept(engine: FakeAppApi) {
            engine.offlineSave("Bank")
            engine.script.heldCopiesAtSignOut(1)
        }

        /** A device link that ended because this phone still keeps an account: the way out is that account's sign-out. */
        fun endedLink(engine: FakeAppApi) {
            engine.script.sessionEndedByServer()
            engine.signInAgain(assertNotNull(engine.snapshot.locked, "the bed: locked"))
            engine.entryScreen = EntryScreen.LinkDeviceEnded(LinkDeviceEnd.ANOTHER_SESSION_KEPT, null)
            engine.publish()
        }

        /** A vault no longer shared with this account, kept in the vault's list with a note in it. */
        fun keptInTheList(engine: FakeAppApi) {
            val content = assertNotNull(engine.fakeContent, "the bed: the open vault")
            content.addSharedVault(KEPT, "k9-Alpha", VaultAccess.ROLE_WRITER, VaultStanding.VERIFIED)
            content.seedNote(KEPT, "k9-note", "k9-body")
            content.holdVault(KEPT, ItemNotice.DELETED, readable = true)
        }

        fun deletion(unsent: Int?, held: Int?, blocked: Boolean = false): DeletionScreen {
            val blockers = if (blocked) listOf(DeletionBlockerRow(DeletionBlockerKind.OPERATOR_ACCOUNT, null, 0)) else emptyList()
            return DeletionScreen("ada@example.com", DeletionPlan(listOf("vault-a"), emptyList(), blockers, false), false, false, unsent, held)
        }

        /** The engine's check before a server is forgotten: a backup file is asked about, and two changes would be lost. */
        private fun losesTwoChanges(origin: String): ForgetServerCheck {
            val check = ForgetServerCheck(origin, true, 2, false)
            assertEquals(2, listOfNotNull(check.restoredLine, check.countLine).size, "the bed: two lines")
            return check
        }

        /** Forgetting the server on show would lose something. */
        fun forgettingThisServerLoses(engine: FakeAppApi): AppApi {
            val check = losesTwoChanges(HOME)
            return object : AppApi by engine {
                override val instance: InstanceApi = object : InstanceApi by engine.instance {
                    override fun forgetServerCheck(instance: InstanceSnapshot): ForgetServerCheck = check
                }
            }
        }

        /** This phone already knows a server at the address that the server on show moved to. */
        fun aServerIsKnownThere(engine: FakeAppApi) {
            engine.script.thisDevicePins(engine.script.addServer(THERE, "Family", ServerKind.PRIVATE_SERVER))
            engine.publish()
            val card = assertIs<EntryScreen.ServerChanged>(engine.snapshot.entry, "the bed: a changed server").instance.card
            assertEquals(THERE, assertIs<InstanceCardState.Moved>(card, "the bed: a moved server").toOrigin, "the bed: where it moved to")
            assertTrue(card.alreadyPinnedThere, "the bed: a server is known there")
        }

        /** Forgetting the server at the new address would lose something. */
        fun forgettingTheServerThereLoses(engine: FakeAppApi): AppApi {
            val check = losesTwoChanges(THERE)
            return object : AppApi by engine {
                override val instance: InstanceApi = object : InstanceApi by engine.instance {
                    override fun forgetServerAtNewAddressCheck(card: InstanceCardState.Moved): ForgetServerCheck = check
                }
            }
        }
    }
}

/**
 * A question whose yes would lose something says what in lines of its own, and a screen reader says each of them once
 * by itself ([IphoneRow.Line.announceKey]): when the question opens, again at its next step, and again when a count in
 * it changes. So a person who does not see the question hears what it would lose. No other line of the page is said with
 * them.
 */
class IphoneLossLinesSaidTest {
    private fun LossBed.said(): Map<String, String> = LossBed.saidOf(all())

    /** The first step's lines are [first], the second step's [second], and the second step says every line of its own again. */
    private fun assertSaidAtBothSteps(b: LossBed, first: List<String>, yes: String, second: List<String>) {
        val before = b.said()
        assertEquals(first, before.keys.toList(), "the first step")
        b.seen()
        assertEquals(before, b.said(), "drawn again, the question is not said again")
        b.tap(yes)
        assertEquals(SignOutStep.SECOND, b.step, "the bed: the second step")
        val after = b.said()
        assertEquals(second, after.keys.toList(), "the second step")
        for ((id, key) in after) assertNotEquals(before[id], key, "$id: said again at the second step")
        b.crashes.none()
    }

    @Test
    fun aSignOutSaysWhatItLosesAtBothSteps() {
        val b = LossBed { LossBed.waitingAndKept(it) }
        b.tap("vault.settings")
        assertEquals(emptyMap<String, String>(), b.said(), "the bed: nothing is said before the question")
        b.tap("vault.settings.signOut")
        val lines = listOf("${LossBed.ASK}.line.0", "${LossBed.ASK}.line.1")
        assertSaidAtBothSteps(b, lines, "${LossBed.ASK}.yes.first", lines)
    }

    @Test
    fun aNewCountIsSaidAndALineThatStaysIsNotSaidAgain() {
        val b = LossBed { LossBed.waitingAndKept(it) }
        b.askToSignOut()
        val before = b.said()
        val (unsent, kept) = listOf("${LossBed.ASK}.line.0", "${LossBed.ASK}.line.1")
        assertEquals(listOf(unsent, kept), before.keys.toList(), "both lines are said")
        b.engine.offlineSave("Shop")
        b.seen()
        val after = b.said()
        assertEquals(before.keys, after.keys, "the same lines")
        assertNotEquals(before[unsent], after[unsent], "two changes wait now: said again")
        assertEquals(before[kept], after[kept], "the kept vault's line is as it was: not said again")
        b.crashes.none()
    }

    /** The made-up engine, whose send before a sign-out leaves changes behind. */
    private class SendsNotAll(val fake: FakeAppApi) : AppApi by fake {
        override suspend fun sendBeforeSignOut(check: SignOutCheck): SendFirstResult = SendFirstResult.NOT_ALL_SENT
    }

    @Test
    fun whatSendingFirstAnsweredSaysNoLoss() {
        val b = LossBed(wrap = { SendsNotAll(it) }) { it.offlineSave("Bank") }
        b.askToSignOut()
        val before = b.said()
        b.tap("${LossBed.ASK}.sendFirst")
        assertEquals(2, b.all().count { it.id.startsWith("${LossBed.ASK}.line.") }, "the bed: the answer stands under the unsent line")
        assertEquals(listOf("${LossBed.ASK}.line.0"), b.said().keys.toList(), "only the line on what would be lost")
        assertEquals(before, b.said(), "and it is not said again")
        b.crashes.none()
    }

    @Test
    fun aCopyThatCannotBeOpenedSaysItsOneLine() {
        val b = LossBed()
        b.askToSignOutOverACopyThatCannotBeOpened()
        assertEquals(listOf("${LossBed.LOCK_ASK}.line.0"), b.said().keys.toList())
        b.crashes.none()
    }

    @Test
    fun theKeptAccountsSignOutSaysItsWarningToo() {
        val b = LossBed { LossBed.endedLink(it) }
        b.tap("${LossBed.WAY_OUT}.signOut")
        val ask = "${LossBed.WAY_OUT}.ask"
        assertSaidAtBothSteps(b, listOf("$ask.warning", "$ask.line.0"), "$ask.yes.first", listOf("$ask.line.0"))
    }

    @Test
    fun aSwitchToAnotherServerSaysWhatItLosesAtBothSteps() {
        val b = LossBed(FakeScene.OPENED_OTHER_INSTANCE) { it.script.heldCopiesAtSignOut(1) }
        assertSaidAtBothSteps(b, listOf("${IphoneOpenedRows.UNSENT}.line.0"), IphoneOpenedRows.SWITCH, listOf("${IphoneOpenedRows.SWITCH_ASK}.line.0"))
    }

    @Test
    fun forgettingAServerSaysItsLines() {
        val here = LossBed(FakeScene.SERVER_STOPPED, wrap = { LossBed.forgettingThisServerLoses(it) })
        val there = LossBed(FakeScene.SERVER_CHANGED, wrap = { LossBed.forgettingTheServerThereLoses(it) }) { LossBed.aServerIsKnownThere(it) }
        for ((b, at) in listOf(here to LossBed.FORGET_SERVER, there to LossBed.FORGET_THERE)) {
            assertEquals(1, b.all().count { it.id == "$at.forget" }, "$at: the bed: the press that asks")
            assertEquals(emptyMap<String, String>(), b.said(), "$at: the bed: nothing is said before the question")
            b.tap("$at.forget")
            assertEquals(listOf("$at.line.1", "$at.line.2"), b.said().keys.toList(), at)
            b.crashes.none()
        }
    }

    @Test
    fun forgettingAnAccountWhoseDeletionGotNoAnswerSaysItsLines() {
        val b = LossBed()
        b.openTheUnansweredDeletion()
        assertEquals(emptyMap<String, String>(), b.said(), "the bed: nothing is said before the question")
        b.tap("${LossBed.FORGET_UNKNOWN}.offer")
        val drawn = b.all().map { it.id }.filter { it.startsWith("${LossBed.FORGET_UNKNOWN}.line.") }
        assertEquals(2, drawn.size, "the bed: what is deleted, and the changes not sent")
        assertEquals(drawn, b.said().keys.toList())
        b.crashes.none()
    }

    @Test
    fun theEarlierAccountIsSaidOnlyAtTheStepThatForgetsIt() {
        val b = LossBed { LossBed.endedLink(it) }
        assertEquals(emptyMap<String, String>(), LossBed.saidOf(b.earlierAccount(confirming = false)), "the offer forgets nothing")
        val asked = b.earlierAccount(confirming = true)
        val lines = asked.filterIsInstance<IphoneRow.Line>().map { it.id }
        assertEquals(listOf("case.line.1", "case.line.2", "case.line.3"), lines, "the bed: the second step's lines")
        assertEquals(lines, LossBed.saidOf(asked).keys.toList(), "the second step")
        b.crashes.none()
    }

    @Test
    fun leavingAVaultSaysThatUnsentChangesAreLost() {
        val b = LossBed()
        val ask = b.askToLeaveWork()
        assertEquals(listOf("$ask.under"), b.said().keys.toList())
        b.crashes.none()
    }

    @Test
    fun removingAKeptVaultsCopySaysItsLineAndCopyingItsItemsSaysNone() {
        val b = LossBed { LossBed.keptInTheList(it) }
        b.tap("${LossBed.KEPT_AT}.copy")
        assertEquals(1, b.all().count { it.id == "${LossBed.KEPT_AT}.ask.line" }, "the bed: the copy's question")
        assertEquals(emptyMap<String, String>(), b.said(), "copying loses nothing")
        b.tap("${LossBed.KEPT_AT}.ask.back")
        b.tap("${LossBed.KEPT_AT}.remove")
        assertEquals(listOf("${LossBed.KEPT_AT}.ask.line"), b.said().keys.toList(), "the removal's question")
        b.crashes.none()
    }

    @Test
    fun deletingTheAccountDrawsAndSaysWhatItRemovesFromThisPhone() {
        val b = LossBed()
        val lost = "vault.settings.deletion.lost."
        assertEquals(emptyList(), b.deletionCard(0, 0).map { it.id }.filter { it.startsWith(lost) }, "nothing to count: no line")
        val counted = LossBed.deletion(2, 1).countLines.map { IphoneText.of(it).shown() }
        assertEquals(3, counted.size, "the bed: the changes, the kept vault, and that nothing of them is sent")
        val card = b.deletionCard(2, 1)
        val under = card.drop(card.indexOfFirst { it.id == IphoneDeletionRows.CANNOT_UNDO } + 1).take(3).filterIsInstance<IphoneRow.Line>()
        assertEquals(counted, under.map { it.text.shown() }, "under the line that it can't be undone")
        assertEquals(setOf(IphoneLineLook.PLAIN), under.map { it.look }.toSet(), "in the look of the page's other lines on what goes")
        assertEquals(under.map { it.id }, LossBed.saidOf(card).keys.toList(), "each of them is said")
        b.crashes.none()
    }
}
