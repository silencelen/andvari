package io.silencelen.andvari.core.iphone

import io.silencelen.andvari.core.app.AccountSettingsApi
import io.silencelen.andvari.core.app.AppApi
import io.silencelen.andvari.core.app.AppPhase
import io.silencelen.andvari.core.app.DeletionResult
import io.silencelen.andvari.core.app.DeletionScreen
import io.silencelen.andvari.core.app.DevicesApi
import io.silencelen.andvari.core.app.PasswordChangeResult
import io.silencelen.andvari.core.app.PlainResult
import io.silencelen.andvari.core.app.RecoveryApi
import io.silencelen.andvari.core.app.SendFirstResult
import io.silencelen.andvari.core.app.SignOutCheck
import io.silencelen.andvari.core.app.fake.FakeAppApi
import io.silencelen.andvari.core.app.fake.FakeScene
import kotlin.test.Test
import kotlin.test.assertTrue
import kotlin.test.fail

/**
 * A press kept from an earlier drawing of Settings' own page does nothing while one of Settings' four cards (Two-step
 * sign-in, Your devices, Change master password and Recovery) stands as its own page: no act runs, nothing is asked of
 * the engine, and the card's page still stands. The card page's own Back then acts, and Settings' own page stands again.
 */
class IphoneSettingsCardPageKeptPressTest {
    /** The engine's account settings, naming each counted call in [calls]. */
    private class CountedSettings(val inner: AccountSettingsApi, val calls: MutableList<String>) : AccountSettingsApi by inner {
        override suspend fun changeMasterPassword(current: String, replacement: String): PasswordChangeResult {
            calls += "settings.changeMasterPassword"
            return inner.changeMasterPassword(current, replacement)
        }

        override suspend fun openDeletion(): PlainResult {
            calls += "settings.openDeletion"
            return inner.openDeletion()
        }

        override fun closeDeletion() {
            calls += "settings.closeDeletion"
            inner.closeDeletion()
        }

        override suspend fun deleteAccount(screen: DeletionScreen, typedEmail: String, password: String, code: String?): DeletionResult {
            calls += "settings.deleteAccount"
            return inner.deleteAccount(screen, typedEmail, password, code)
        }

        override suspend fun checkDeletion(screen: DeletionScreen): PlainResult {
            calls += "settings.checkDeletion"
            return inner.checkDeletion(screen)
        }

        override suspend fun openTwoStep(): PlainResult {
            calls += "settings.openTwoStep"
            return inner.openTwoStep()
        }

        override fun closeTwoStep() {
            calls += "settings.closeTwoStep"
            inner.closeTwoStep()
        }
    }

    /** The engine's devices, naming each counted call in [calls]. */
    private class CountedDevices(val inner: DevicesApi, val calls: MutableList<String>) : DevicesApi by inner {
        override suspend fun openDevices(): PlainResult {
            calls += "devices.openDevices"
            return inner.openDevices()
        }

        override fun closeDevices() {
            calls += "devices.closeDevices"
            inner.closeDevices()
        }

        override suspend fun startDeviceLink(): PlainResult {
            calls += "devices.startDeviceLink"
            return inner.startDeviceLink()
        }
    }

    /** The engine's recovery, naming each counted call in [calls]. */
    private class CountedRecovery(val inner: RecoveryApi, val calls: MutableList<String>) : RecoveryApi by inner {
        override suspend fun openRecovery(): PlainResult {
            calls += "recovery.openRecovery"
            return inner.openRecovery()
        }

        override fun closeRecovery() {
            calls += "recovery.closeRecovery"
            inner.closeRecovery()
        }
    }

    /** The fake, naming in [calls] each call of the lock, the sign-out and the counted calls of its settings' parts. */
    private class Api(val fake: FakeAppApi) : AppApi by fake {
        val calls = ArrayList<String>()
        private val countedSettings = CountedSettings(fake.settings, calls)
        private val countedDevices = CountedDevices(fake.devices, calls)
        private val countedRecovery = CountedRecovery(fake.recovery, calls)

        override val settings: AccountSettingsApi get() = countedSettings
        override val devices: DevicesApi get() = countedDevices
        override val recovery: RecoveryApi get() = countedRecovery

        override fun lock() {
            calls += "lock"
            fake.lock()
        }

        override suspend fun signOut(): PlainResult {
            calls += "signOut"
            return fake.signOut()
        }

        override fun signOutCheck(): SignOutCheck? {
            calls += "signOutCheck"
            return fake.signOutCheck()
        }

        override suspend fun signOutConfirmed(check: SignOutCheck): PlainResult {
            calls += "signOutConfirmed"
            return fake.signOutConfirmed(check)
        }

        override suspend fun sendBeforeSignOut(check: SignOutCheck): SendFirstResult {
            calls += "sendBeforeSignOut"
            return fake.sendBeforeSignOut(check)
        }

        override suspend fun tryOpeningAgain(check: SignOutCheck): PlainResult {
            calls += "tryOpeningAgain"
            return fake.tryOpeningAgain(check)
        }
    }

    /** One of Settings' four cards, named by the word its ids and its page carry. */
    private enum class Card(val word: String) {
        TWO_STEP("twoStep"),
        DEVICES("devices"),
        PASS_CHANGE("passChange"),
        RECOVERY("recovery");

        val root: String get() = "vault.settings.$word"
        val open: String get() = "$root.open"
        val back: String get() = "$root.back"
        val page: String get() = "$SETTINGS_PAGE.$word"
    }

    /** One press of Settings' own page to keep: its id, and the words a message names it by. */
    private class Keep(val id: String, val what: String)

    /** What a case found missing, gathered over every card so that one run names them all. */
    private class Misses {
        val said = ArrayList<String>()

        fun check(ok: Boolean, what: () -> String) {
            if (!ok) said += what()
        }

        fun miss(what: String) {
            said += what
        }

        fun none() {
            if (said.isNotEmpty()) fail(said.joinToString("\n"))
        }
    }

    private class Bed {
        val crashes = Crashes()
        val api = Api(fake(FakeScene.VAULTS))
        val m = model(api, crashes)

        /** How many times the form told a change of its own, so that Swift reads the list again. */
        var formChanges = 0
        val screens = IphoneScreens(m, crashes.scope, { part ->
            if (part == IphoneScreenPart.FORM) formChanges++
        })

        init {
            seen()
        }

        fun seen() = m.onSnapshot(api.snapshot)
        fun mark(): String = screens.rows.pageMark
        fun all(list: IphoneRowList = screens.rows): List<IphoneRow> = ArrayList<IphoneRow>().also { out -> IphoneForm.walk(list.rows) { out += it } }
        fun ids(list: IphoneRowList = screens.rows): List<String> = all(list).map { it.id }.filter { !it.startsWith("frame.") }
        fun row(id: String): IphoneRow? = all().singleOrNull { it.id == id }

        /** The press [id] of a list read now, tapped. */
        fun tap(id: String) {
            val press = row(id) as? IphoneRow.Press ?: fail("the bed: no press $id in ${ids()}")
            press.tap.press(emptyMap())
            seen()
        }

        /** Settings from the list, its own page drawn. */
        fun openSettings() {
            tap(SETTINGS)
            assertTrue(m.settingsOnShow(), "the bed: Settings is on show")
            val mark = mark()
            assertTrue(mark.endsWith(SETTINGS_PAGE), "the bed: Settings' own mark, seen $mark")
        }

        /** Whether [card] is open: the engine's screen for three of them, the model's flag for Change password. */
        fun isOpen(card: Card): Boolean {
            val account = api.snapshot.account
            return when (card) {
                Card.TWO_STEP -> account?.twoStep != null
                Card.DEVICES -> account?.devices != null
                Card.PASS_CHANGE -> m.passwordChangeOpen
                Card.RECOVERY -> account?.recovery != null
            }
        }

        /**
         * [card] opened by its press, from a list read of Settings' own page, the engine answering at once. No list is read
         * after the press here: the message of the check reads none.
         */
        fun openCard(card: Card) {
            tap(card.open)
            assertTrue(isOpen(card), "the bed: ${card.word} is open after ${card.open}")
        }
    }

    private companion object {
        /** The start of each line this file prints, so that a run's output can be searched for them. */
        const val LOG = "KEPT-PRESS"
        const val SETTINGS = "vault.settings"
        const val SETTINGS_PAGE = "/page:settings"
        const val DELETION_OPEN = "vault.settings.deletion.open"

        val BACKUP = Keep(IphoneVaultRows.SETTINGS_BACKUP_BACKUP, "backup export")
        val CSV = Keep(IphoneVaultRows.SETTINGS_BACKUP_CSV, "CSV export")
        val DELETION = Keep(DELETION_OPEN, "account deletion's open")
        val SIGN_OUT = Keep(IphoneVaultRows.SETTINGS_SIGN_OUT, "sign-out")
        val LOCK = Keep(IphoneVaultRows.SETTINGS_LOCK, "Lock")
        val DONE = Keep(IphoneVaultRows.SETTINGS_BACK, "Settings' Done")

        /** The cards in Settings' order. */
        val ORDER = listOf(Card.TWO_STEP, Card.DEVICES, Card.PASS_CHANGE, Card.RECOVERY)
    }

    /** A row as a message names it: its id, its kind, and whether it is enabled. */
    private fun seenOf(r: IphoneRow?): String = when (r) {
        null -> "no row"
        is IphoneRow.Press -> "${r.id} (Press, enabled=${r.enabled})"
        is IphoneRow.Back -> "${r.id} (Back, enabled=${r.enabled})"
        else -> "${r.id} (${r::class.simpleName})"
    }

    /**
     * The taps [list] draws enabled for the presses kept against [card]'s page: the two exports, the deletion's open,
     * the other three cards' opens, sign-out, Lock and Settings' Done, in that order, each as [list] gave it. A press
     * drawn not exactly once, or not enabled, is left out and named in [leftOut].
     */
    private fun keep(b: Bed, list: IphoneRowList, card: Card, leftOut: MutableList<String>): List<Pair<Keep, IphoneTap>> {
        val rows = b.all(list)
        val others = ORDER.filter { it != card }.map { Keep(it.open, "${it.word}'s open") }
        val wanted = listOf(BACKUP, CSV, DELETION) + others + listOf(SIGN_OUT, LOCK, DONE)
        val out = ArrayList<Pair<Keep, IphoneTap>>()
        for (k in wanted) {
            val found = rows.filter { it.id == k.id }
            val tap = when (val r = found.singleOrNull()) {
                is IphoneRow.Press -> if (r.enabled) r.tap else null
                is IphoneRow.Back -> if (r.enabled) r.tap else null
                else -> null
            }
            if (tap != null) {
                out += k to tap
            } else {
                leftOut += "${k.what} (${k.id}): " + if (found.isEmpty()) "not drawn" else "drawn as ${found.map { seenOf(it) }}"
            }
        }
        assertTrue(out.any { it.first === DONE }, "the bed: ${card.word}: Settings' Done is kept, left out $leftOut")
        return out
    }

    /**
     * Gathers in [misses] what the kept tap [what] changed, read from the model and the engine only, never from a list:
     * [card] still open, no export, no sign-out question, no deletion card, the vault still in [phase], Settings still on
     * show, no other card open, and nothing in [asked], the engine calls made at the tap.
     */
    private fun quiet(b: Bed, card: Card, phase: AppPhase, what: String, asked: List<String>, misses: Misses) {
        val w = card.word
        misses.check(b.isOpen(card)) { "$w: after $what, the card is still open, seen it closed" }
        val exporting = b.m.contentState.value?.exporting
        misses.check(exporting == null) { "$w: after $what, no export runs, seen $exporting" }
        val step = b.screens.actions.signOutAskShown.step
        misses.check(step == SignOutStep.CLOSED && b.m.signOutAskOpenNow == null) { "$w: after $what, no sign-out question is open, seen the step $step" }
        misses.check(b.api.snapshot.account?.deletion == null) { "$w: after $what, the deletion card is not open, seen it open" }
        val now = b.api.snapshot.phase
        misses.check(now == phase) { "$w: after $what, the vault is not locked, seen the phase $now where it was $phase" }
        misses.check(b.m.settingsOnShow()) { "$w: after $what, Settings is not left, seen it left" }
        for (other in ORDER) {
            if (other != card) misses.check(!b.isOpen(other)) { "$w: after $what, ${other.word} is not open, seen it open" }
        }
        misses.check(asked.isEmpty()) { "$w: after $what, nothing is asked of the engine, seen $asked" }
    }

    /**
     * Taps each of [kept] in turn while [card]'s page stands, gathering in [misses] whatever it changed. Where [read],
     * the list is read after each tap and its mark must still be the card's page; otherwise no list is read between the
     * taps. Each tap prints whether it was refused or acted, and how many changes the form told at the tap: none where
     * the tap was refused before any build (a tap of an older generation, or one the newest list read does not offer),
     * one where the list built at the tap no longer offers it.
     */
    private fun tapEach(b: Bed, card: Card, kept: List<Pair<Keep, IphoneTap>>, read: Boolean, misses: Misses) {
        val w = card.word
        val how = if (read) "read" else "unread"
        val phase = b.api.snapshot.phase
        val control = b.api.calls.size
        b.seen()
        val bare = b.api.calls.drop(control)
        assertTrue(bare.isEmpty(), "the bed: $w: a read of the snapshot alone asks nothing of the engine, seen $bare")
        for ((k, tap) in kept) {
            val what = "the kept ${k.what} (${k.id})"
            val before = misses.said.size
            val calls = b.api.calls.size
            val changes = b.formChanges
            tap.press(emptyMap())
            val told = b.formChanges - changes
            b.seen()
            val asked = b.api.calls.drop(calls)
            if (read) {
                val mark = b.mark()
                misses.check(mark.endsWith(card.page)) { "$w: after $what, the page mark still ends with ${card.page}, seen $mark" }
            }
            quiet(b, card, phase, what, asked, misses)
            val verdict = if (misses.said.size > before) "ACTED" else "refused"
            println("$LOG $how $w ${k.id}: $verdict; form changes told at the tap $told; engine calls $asked")
        }
    }

    /** The card page's own Back, tapped from a list read now: the card closes and Settings' own page stands again. */
    private fun backToSettings(b: Bed, card: Card, misses: Misses) {
        val w = card.word
        val back = b.row(card.back) as? IphoneRow.Back
        if (back == null) {
            misses.miss("$w: a Back row ${card.back} on the card's page, seen ${seenOf(b.row(card.back))} in ${b.ids()}")
            return
        }
        back.tap.press(emptyMap())
        b.seen()
        misses.check(!b.isOpen(card)) { "$w: ${card.back} closes the card, seen it still open" }
        misses.check(b.m.settingsOnShow()) { "$w: after ${card.back}, Settings is still on show, seen it left" }
        val mark = b.mark()
        misses.check(mark.endsWith(SETTINGS_PAGE)) { "$w: after ${card.back}, the page mark ends with $SETTINGS_PAGE, seen $mark" }
        val ids = b.ids()
        misses.check(IphoneVaultRows.SETTINGS_BACK in ids) { "$w: after ${card.back}, Settings' Done ${IphoneVaultRows.SETTINGS_BACK} is drawn, seen $ids" }
        misses.check(ids.none { it.startsWith(IphoneVaultRows.SETTINGS_SIGN_OUT_ASK) }) {
            "$w: after ${card.back}, no sign-out question is drawn on Settings' page, seen $ids"
        }
        misses.check(b.api.snapshot.account?.deletion == null) { "$w: after ${card.back}, the deletion card is not open, seen it open" }
    }

    /**
     * Attack: a press kept from Settings' own page (an export, the deletion's open, another card's open, sign-out, Lock or
     * Done) that acts, asks the engine, or moves the page, tapped while a card's page stands and has been read.
     */
    @Test
    fun aPressKeptFromSettingsOwnPageDoesNothingWhileACardsPageStands() {
        val misses = Misses()
        for (card in ORDER) {
            val b = Bed()
            b.openSettings()
            val w = card.word
            val leftOut = ArrayList<String>()
            val kept = keep(b, b.screens.rows, card, leftOut)
            println("$LOG read $w: kept ${kept.map { it.first.id }}; left out $leftOut")
            b.openCard(card)
            val mark = b.mark()
            if (!mark.endsWith(card.page)) {
                misses.miss("$w: the page mark ends with ${card.page} once the card opened, seen $mark")
                continue
            }
            tapEach(b, card, kept, true, misses)
            backToSettings(b, card, misses)
            b.crashes.none()
        }
        misses.none()
    }

    /**
     * Attack: the same kept presses tapped after the card opened but before any list of its page was read, so that only
     * the list built at the tap stands between a kept press and its act.
     */
    @Test
    fun aPressKeptFromSettingsOwnPageDoesNothingBeforeTheCardsPageIsRead() {
        val misses = Misses()
        for (card in ORDER) {
            val b = Bed()
            b.openSettings()
            val w = card.word
            val leftOut = ArrayList<String>()
            val kept = keep(b, b.screens.rows, card, leftOut)
            println("$LOG unread $w: kept ${kept.map { it.first.id }}; left out $leftOut")
            b.openCard(card)
            tapEach(b, card, kept, false, misses)
            val mark = b.mark()
            misses.check(mark.endsWith(card.page)) { "$w: once every kept press was tapped unread, the page mark ends with ${card.page}, seen $mark" }
            backToSettings(b, card, misses)
            b.crashes.none()
        }
        misses.none()
    }
}
