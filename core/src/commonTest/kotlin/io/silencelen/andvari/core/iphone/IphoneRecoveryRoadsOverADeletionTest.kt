package io.silencelen.andvari.core.iphone

import io.silencelen.andvari.core.app.AccountPrompt
import io.silencelen.andvari.core.app.AccountSettingsApi
import io.silencelen.andvari.core.app.AccountSnapshot
import io.silencelen.andvari.core.app.AppApi
import io.silencelen.andvari.core.app.AppSnapshot
import io.silencelen.andvari.core.app.DeletionResult
import io.silencelen.andvari.core.app.DeletionScreen
import io.silencelen.andvari.core.app.PlainResult
import io.silencelen.andvari.core.app.RecoveryApi
import io.silencelen.andvari.core.app.fake.FakeAppApi
import io.silencelen.andvari.core.app.fake.FakeScene
import kotlinx.coroutines.CompletableDeferred
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlin.test.fail

/**
 * The two roads to Settings' card Recovery that start from presses above the vault's pages rather than from Settings'
 * own rows: the way to Recovery's settings under a recovery request, and Make a new kit on the card of a kit due after a
 * server's move. While the account's deletion is under way on the Settings page, neither may open the card's page: that
 * page would stand in place of Settings' own rows and take the running deletion and its rows out of sight.
 */
class IphoneRecoveryRoadsOverADeletionTest {
    /** The engine's account settings, able to hold the account's deletion unanswered. */
    private class HeldDeletion(val inner: AccountSettingsApi) : AccountSettingsApi by inner {
        /** Where set, the account's deletion waits on it, so that a case can hold the deletion under way. */
        var deletionGate: CompletableDeferred<DeletionResult>? = null

        override suspend fun deleteAccount(screen: DeletionScreen, typedEmail: String, password: String, code: String?): DeletionResult {
            deletionGate?.let { return it.await() }
            return inner.deleteAccount(screen, typedEmail, password, code)
        }
    }

    /**
     * The fake, whose account settings can hold the deletion, which counts each open of the recovery screen and answers
     * it at once, and whose snapshot carries the case's own prompts where the case sets them.
     */
    private class Api(val fake: FakeAppApi) : AppApi by fake {
        val held = HeldDeletion(fake.settings)
        var opens = 0
        var prompts: List<AccountPrompt>? = null

        inner class Recovery(private val inner: RecoveryApi) : RecoveryApi by inner {
            override suspend fun openRecovery(): PlainResult {
                opens++
                return inner.openRecovery()
            }
        }

        override val settings: AccountSettingsApi get() = held
        override val recovery: RecoveryApi get() = Recovery(fake.recovery)

        override val snapshot: AppSnapshot
            get() {
                val s = fake.snapshot
                val a = s.account
                val p = prompts
                if (a == null || p == null) return s
                return AppSnapshot(s.phase, s.entry, s.locked, withPrompts(a, p), s.instance, s.oldData, s.busy)
            }
    }

    /** What a case found missing, gathered so that one run names them all. */
    private class Misses {
        val said = ArrayList<String>()

        fun check(ok: Boolean, what: () -> String) {
            if (!ok) said += what()
        }

        fun none() {
            if (said.isNotEmpty()) fail(said.joinToString("\n"))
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
        fun account() = assertNotNull(api.snapshot.account, "the bed: signed in")
        fun mark(): String = screens.rows.pageMark
        fun all(): List<IphoneRow> = ArrayList<IphoneRow>().also { out -> IphoneForm.walk(screens.rows.rows) { out += it } }
        fun ids(): List<String> = all().map { it.id }.filter { !it.startsWith("frame.") }
        fun row(id: String): IphoneRow? = all().singleOrNull { it.id == id }

        fun tap(id: String) {
            val press = row(id) as? IphoneRow.Press ?: fail("the bed: no press $id in ${ids()}")
            press.tap.press(emptyMap())
            seen()
        }

        /** Whether the engine's recovery screen stands, so that Settings' card Recovery is open. */
        fun recoveryOpen(): Boolean = api.snapshot.account?.recovery != null

        /** Settings from the list, its own page drawn with its email line. */
        fun openSettings() {
            tap(SETTINGS)
            assertTrue(m.settingsOnShow(), "the bed: Settings is on show")
            assertTrue(mark().endsWith(SETTINGS_PAGE), "the bed: Settings' own mark, seen ${mark()}")
            assertTrue(EMAIL in ids(), "the bed: Settings draws $EMAIL, seen ${ids()}")
        }

        /** A recovery request whose requests could not be read, which offers the way to Recovery's settings, standing. */
        fun requestStands(): AccountPrompt.RecoveryRequest {
            val p = AccountPrompt.RecoveryRequest(emptyList(), unreadable = true)
            assertTrue(p.offersRecoverySettings, "the bed: the request offers the way to Recovery's settings")
            api.prompts = listOf(p)
            seen()
            assertTrue(account().prompts.any { it === p }, "the bed: the request stands")
            return p
        }

        /** The server this account is on has moved and this device followed: a new kit is due. */
        fun kitDue() {
            val s = assertNotNull(api.fake.session, "the bed: a session")
            api.fake.newKitDue += s.server.origin
            api.fake.publish()
            seen()
            assertNotNull(account().kitAfterMove, "the bed: a kit due")
        }

        /**
         * The account's deletion asked from Settings' card Delete account, held under way by [gate]; Settings is on show
         * with no card open.
         */
        fun deletionUnderWay(gate: CompletableDeferred<DeletionResult>) {
            val session = assertNotNull(api.fake.session, "the bed: a session")
            // The scene's shared vaults stand in the way; marked as going, they no longer do.
            for (v in session.account.vaults) v.purgeAtMs = 1L
            session.account.isOperator = false
            api.fake.publish()
            seen()
            tap(DELETION_OPEN)
            val screen = assertNotNull(api.snapshot.account?.deletion, "the bed: the deletion screen")
            assertTrue(assertNotNull(screen.plan, "the bed: the plan").canProceed, "the bed: no blocker")
            api.held.deletionGate = gate
            screens.actions.deleteAccount(screen.email, DELETION_WORD, null) {}
            seen()
            assertTrue(m.deletionUnderWay, "the bed: the deletion under way")
            assertTrue(mark().endsWith(SETTINGS_PAGE), "the bed: Settings' own mark during the deletion, seen ${mark()}")
        }

        /** The ids of the deletion's own rows drawn now. */
        fun deletionIds(): List<String> = ids().filter { it.startsWith(DELETION_ROOT) }
    }

    private companion object {
        const val SETTINGS = "vault.settings"
        const val SETTINGS_PAGE = "/page:settings"
        const val EMAIL = "vault.settings.email"
        const val DELETION_ROOT = "vault.settings.deletion."
        const val DELETION_OPEN = "vault.settings.deletion.open"
        const val DELETION_WORD = "word-sample-c"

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

    /**
     * With the deletion held under way by [gate], a road to Settings' card Recovery is held: [free] (named [freeName]),
     * the look its press is drawn by, reads false, and its act [act] (named [call]), taken with the fake ready to answer,
     * opens no recovery screen and leaves Settings' own mark, every row of the deletion drawn at its start, and the
     * deletion under way. Every miss is gathered into one message; the gate is released before it is told.
     */
    private fun Bed.heldWhileTheDeletionRuns(
        gate: CompletableDeferred<DeletionResult>,
        freeName: String,
        call: String,
        free: () -> Boolean,
        act: ((PlainResult?) -> Unit) -> Unit,
    ) {
        assertTrue(m.deletionUnderWay, "the bed: the deletion under way")
        val deletion = deletionIds()
        assertTrue(deletion.isNotEmpty(), "the bed: the deletion's rows drawn while it is under way, seen ${ids()}")
        assertFalse(recoveryOpen(), "the bed: no recovery screen as the deletion runs")
        val misses = Misses()
        misses.check(!free()) { "$freeName is false while a deletion is under way, seen it true" }
        val opensBefore = api.opens
        val answers = ArrayList<PlainResult?>()
        act { answers += it }
        seen()
        misses.check(!recoveryOpen()) {
            "account.recovery stays null after $call during a deletion, seen the recovery screen open " +
                "(the engine asked to open it ${api.opens - opensBefore} time(s), answered $answers)"
        }
        misses.check(mark().endsWith(SETTINGS_PAGE)) { "the page mark still ends with $SETTINGS_PAGE after $call during a deletion, seen ${mark()}" }
        val gone = deletion.filter { it !in ids() }
        misses.check(gone.isEmpty()) { "the deletion's own rows stay drawn after $call, seen $gone no longer drawn" }
        misses.check(m.deletionUnderWay) { "the deletion still under way after $call, seen it ended" }
        gate.complete(DeletionResult.WRONG_PASSWORD)
        seen()
        crashes.none()
        misses.none()
    }

    /**
     * Attack: the way to Recovery's settings under a recovery request, drawn free or taken while the account's deletion
     * is under way, so that the card's page stands over Settings' own and the running deletion goes out of sight.
     */
    @Test
    fun aRecoveryRequestsWayToRecoveryIsHeldWhileADeletionIsUnderWay() {
        val b = Bed()
        val prompt = b.requestStands()
        b.openSettings()
        assertTrue(b.m.recoverySettingsFree(prompt), "the bed: the way to Recovery's settings is free on Settings before the deletion")
        val gate = CompletableDeferred<DeletionResult>()
        b.deletionUnderWay(gate)
        assertTrue(b.account().prompts.any { it === prompt }, "the bed: the request still stands as the deletion runs")
        b.heldWhileTheDeletionRuns(gate, "recoverySettingsFree(prompt)", "openRecoveryFromPrompt", { b.m.recoverySettingsFree(prompt) }) { answer ->
            b.screens.actions.openRecoveryFromPrompt(prompt, answer)
        }
    }

    /**
     * Attack: Make a new kit on the card of a kit due after a server's move, drawn free or taken while the account's
     * deletion is under way, so that the card's page stands over Settings' own and the running deletion goes out of sight.
     */
    @Test
    fun theKitAfterMovesWayToRecoveryIsHeldWhileADeletionIsUnderWay() {
        val b = Bed()
        b.kitDue()
        b.openSettings()
        val before = assertNotNull(b.account().kitAfterMove, "the bed: the kit due on Settings")
        assertTrue(b.m.kitAfterMoveFree(before), "the bed: Make a new kit is free on Settings before the deletion")
        val gate = CompletableDeferred<DeletionResult>()
        b.deletionUnderWay(gate)
        // The engine hands its snapshot again as the deletion starts, so the card is read as it stands now.
        val prompt = assertNotNull(b.account().kitAfterMove, "the bed: the kit still due as the deletion runs")
        b.heldWhileTheDeletionRuns(gate, "kitAfterMoveFree(prompt)", "openKitAfterMove", { b.m.kitAfterMoveFree(prompt) }) { answer ->
            b.screens.actions.openKitAfterMove(prompt, answer)
        }
    }
}
