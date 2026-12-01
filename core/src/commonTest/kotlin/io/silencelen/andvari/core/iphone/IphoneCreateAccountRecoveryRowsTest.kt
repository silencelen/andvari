package io.silencelen.andvari.core.iphone

import io.silencelen.andvari.core.app.AppApi
import io.silencelen.andvari.core.app.AppPhase
import io.silencelen.andvari.core.app.AppSnapshot
import io.silencelen.andvari.core.app.CopyKey
import io.silencelen.andvari.core.app.CreateAccountResult
import io.silencelen.andvari.core.app.EntryApi
import io.silencelen.andvari.core.app.EntryScreen
import io.silencelen.andvari.core.app.NewAccountInput
import io.silencelen.andvari.core.app.PayloadSource
import io.silencelen.andvari.core.app.RecoveryQuestion
import io.silencelen.andvari.core.app.WhoCanRecover
import io.silencelen.andvari.core.app.fake.FakeScene
import io.silencelen.andvari.core.app.fake.FakeScenes
import kotlinx.coroutines.launch
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNotSame
import kotlin.test.assertSame
import kotlin.test.assertTrue

/** One request to make an account: the screen it was asked for and the password as handed in. */
private class MadeAccount(val screen: EntryScreen.CreateAccount, val typed: String)

/**
 * The engine's fake, counting each call of the recovery choice and the warning, and keeping each request to make an
 * account (answered as too weak, so the form stays). Where [refuse] is set, the warning is asked for but not opened.
 */
private class RecoveryChoiceRecorder(val inner: FaultyEngine) : AppApi by inner {
    var onlyMe = 0
    var review = 0
    var accept = 0
    var refuse = false
    val made = ArrayList<MadeAccount>()

    override val entry: EntryApi = object : EntryApi by inner.entry {
        override fun chooseOnlyMe(screen: EntryScreen.CreateAccount) {
            onlyMe++
            inner.entry.chooseOnlyMe(screen)
        }

        override fun reviewOperatorRecovery(screen: EntryScreen.CreateAccount) {
            review++
            if (!refuse) inner.entry.reviewOperatorRecovery(screen)
        }

        override fun acceptOperatorRecovery(screen: EntryScreen.RecoveryWarning, understood: Boolean): Boolean {
            accept++
            return inner.entry.acceptOperatorRecovery(screen, understood)
        }

        override suspend fun createAccount(screen: EntryScreen.CreateAccount, input: NewAccountInput): CreateAccountResult {
            made += MadeAccount(screen, input.password)
            return CreateAccountResult.WEAK_PASSWORD
        }
    }
}

/** The iPhone's model and screens over the new account's form where the server asks who can recover the account. */
private class RecoveryChoiceBed {
    val crashes = Crashes()
    val faulty = FaultyEngine(fake(FakeScene.CREATE_ACCOUNT_RECOVERY_CHOICE))
    val api = RecoveryChoiceRecorder(faulty)
    val m = model(api, crashes)
    val screens = IphoneScreens(m, crashes.scope, {})

    fun seen() = m.onSnapshot(api.snapshot)

    fun all(list: IphoneRowList = screens.rows): List<IphoneRow> = ArrayList<IphoneRow>().also { out -> IphoneForm.walk(list.rows) { out += it } }

    fun ids(list: IphoneRowList = screens.rows): List<String> = all(list).map { it.id }.filter { it.startsWith(PREFIX) }

    inline fun <reified T : IphoneRow> row(id: String, list: IphoneRowList = screens.rows): T = assertIs<T>(all(list).single { it.id == id }, id)

    fun pick(id: String, list: IphoneRowList = screens.rows): IphoneRow.Pick = row(id, list)

    fun shown(): EntryScreen.CreateAccount = assertIs(api.snapshot.entry, "the bed: the new account's form is on show")

    fun warning(): EntryScreen.RecoveryWarning = assertIs(api.snapshot.entry, "the bed: the warning is on show")

    /** The marks as the newest list draws them: only me, then the operator. */
    fun marks(): Pair<Boolean, Boolean> {
        val list = screens.rows
        return pick(ONLY_ME, list).chosen to pick(OPERATOR, list).chosen
    }

    fun holdBusy() {
        faulty.fake.script.holdNext()
        crashes.scope.launch { faulty.fake.openAppLink("andvari://held") }
        seen()
        assertTrue(api.snapshot.busy, "the bed: the engine is busy")
    }

    /** Through the warning's own press, with its tick, back to the form with the operator's recovery turned on. */
    fun turnOn() {
        pick(OPERATOR).tap.press(emptyMap())
        seen()
        warning()
        screens.rows
        screens.tick(UNDERSTAND, true)
        row<IphoneRow.Press>(TURN_ON).tap.press(emptyMap())
        seen()
        assertEquals(WhoCanRecover.ME_OR_OPERATOR, shown().whoCanRecover, "the bed: turned on through the warning")
    }

    /** The rows of a screen made from the shown one with [recovery], under the list's own key. */
    fun made(recovery: RecoveryQuestion?): Pair<EntryScreen.CreateAccount, IphoneRowList> {
        val s = api.snapshot
        val on = shown()
        val key = screens.rows.screenKey
        val screen = EntryScreen.CreateAccount(assertNotNull(on.flow, "the bed: a journey"), on.via, on.instance, on.fixedEmail, on.invitedBy, on.ageConfirmRequired, recovery, on.whoCanRecover)
        val snap = AppSnapshot(AppPhase.ENTRY, screen, null, null, s.instance, s.oldData, false)
        return screen to IphoneEntryRows.createAccount(screens.form, key, { snap }, screens.actions)
    }

    /** Back to the first screen, then a new journey by an invitation to the family server, to its form. */
    fun anotherJourney() {
        screens.actions.startOver()
        seen()
        faulty.fake.entry.openInviteEntry(assertIs(api.snapshot.entry, "the bed: the first screen"))
        seen()
        val invite = assertIs<EntryScreen.InviteEntry>(api.snapshot.entry, "the bed: the invitation's screen")
        val family = assertNotNull(faulty.fake.script.server(FakeScenes.FAMILY_ORIGIN), "the bed: the family server")
        val link = faulty.fake.script.invitation(family, "Bo")
        crashes.scope.launch { faulty.fake.entry.submitInvite(invite, link, PayloadSource.SCANNED) }
        seen()
        assertNotNull(shown().recovery, "the bed: the other journey's form asks too")
    }

    fun typed(first: String, second: String): Map<String, String> = mapOf(EMAIL to ADDRESS, NEW to first, AGAIN to second)

    companion object {
        const val PREFIX = "createAccount."
        const val FIELDS_GAP = "createAccount.fieldsGap"
        const val QUESTION = "createAccount.recovery.question"
        const val TAKEOVER = "createAccount.recovery.takeover"
        const val TAKEOVER_BODY = "createAccount.recovery.takeoverBody"
        const val ONLY_ME = "createAccount.recovery.onlyMe"
        const val OPERATOR = "createAccount.recovery.operator"
        const val RECOVERY_GAP = "createAccount.recovery.gap"
        const val KIT_ONLY = "createAccount.kitOnly"
        const val KIT_ONLY_GAP = "createAccount.kitOnlyGap"
        const val CREATE = "createAccount.create"
        const val GAP = "createAccount.gap"
        const val BACK = "createAccount.back"
        const val EMAIL = "createAccount.email"
        const val NAME = "createAccount.name"
        const val NEW = "createAccount.new"
        const val AGAIN = "createAccount.again"
        const val UNDERSTAND = "recoveryWarning.understand"
        const val TURN_ON = "recoveryWarning.turnOn"
        const val KEEP = "recoveryWarning.keepPrivate"
        const val ADDRESS = "ada@example.com"
    }
}

/**
 * Who can recover the new account, as rows: the question, the takeover's lines where the key changed unsigned, the two
 * choices whose mark is the engine's alone, then the create; the operator's recovery is turned on only by the warning's
 * own press with its tick, never from the form.
 */
class IphoneCreateAccountRecoveryRowsTest {
    private val password = "  correct horse  "

    /** The ids after the fields' gap. */
    private fun tail(b: RecoveryChoiceBed, list: IphoneRowList): List<String> {
        val ids = b.ids(list)
        return ids.drop(ids.indexOf(RecoveryChoiceBed.FIELDS_GAP) + 1)
    }

    /** Attack: a row missing, out of order or twice, the kit-only line beside the question, words other than the question's or the key's. */
    @Test
    fun theLists() {
        val b = RecoveryChoiceBed()
        val q = assertNotNull(b.shown().recovery, "the bed: a question")
        val list = b.screens.rows
        val all = b.all(list).map { it.id }
        assertEquals(all.size, all.toSet().size, "no id twice: $all")
        assertEquals(
            listOf(RecoveryChoiceBed.QUESTION, RecoveryChoiceBed.ONLY_ME, RecoveryChoiceBed.OPERATOR, RecoveryChoiceBed.RECOVERY_GAP, RecoveryChoiceBed.CREATE, RecoveryChoiceBed.GAP, RecoveryChoiceBed.BACK),
            tail(b, list),
            "with a question: the order",
        )
        assertTrue(all.none { it == RecoveryChoiceBed.KIT_ONLY || it == RecoveryChoiceBed.KIT_ONLY_GAP }, "no kit-only line")
        b.crashes.none()

        for (takeover in listOf(false, true)) {
            val c = RecoveryChoiceBed()
            val question = RecoveryQuestion(q.instance, takeover)
            val (_, made) = c.made(question)
            val ids = c.all(made).map { it.id }
            assertEquals(ids.size, ids.toSet().size, "takeover $takeover: no id twice: $ids")
            val lines = if (takeover) listOf(RecoveryChoiceBed.TAKEOVER, RecoveryChoiceBed.TAKEOVER_BODY) else emptyList()
            assertEquals(
                listOf(RecoveryChoiceBed.QUESTION) + lines + listOf(RecoveryChoiceBed.ONLY_ME, RecoveryChoiceBed.OPERATOR, RecoveryChoiceBed.RECOVERY_GAP, RecoveryChoiceBed.CREATE, RecoveryChoiceBed.GAP, RecoveryChoiceBed.BACK),
                tail(c, made),
                "takeover $takeover: the order",
            )
            val title = c.row<IphoneRow.Title>(RecoveryChoiceBed.QUESTION, made)
            assertEquals(IphoneSentences.key(question.question).shown(), title.text.shown(), "takeover $takeover: the question")
            assertTrue(title.small, "takeover $takeover: a small heading")
            if (takeover) {
                val t = c.row<IphoneRow.Line>(RecoveryChoiceBed.TAKEOVER, made)
                assertEquals(IphoneSentences.line(assertNotNull(question.takeoverTitle)).shown(), t.text.shown(), "the takeover's title")
                assertEquals(IphoneLineLook.ERROR, t.look, "the takeover in the error look")
                assertEquals(IphoneSentences.key(CopyKey.RECOVERY_KEY_CHANGED_BODY).shown(), c.row<IphoneRow.Line>(RecoveryChoiceBed.TAKEOVER_BODY, made).text.shown(), "the takeover's body")
            }
            val me = c.pick(RecoveryChoiceBed.ONLY_ME, made)
            assertEquals(IphoneSentences.key(question.onlyMe).shown(), me.label.shown(), "takeover $takeover: only me")
            assertEquals(IphoneSentences.key(question.onlyMeDetail).shown(), me.detail?.shown(), "takeover $takeover: only me's detail")
            val op = c.pick(RecoveryChoiceBed.OPERATOR, made)
            assertEquals(IphoneSentences.line(question.meOrOperator).shown(), op.label.shown(), "takeover $takeover: the operator")
            assertEquals(IphoneSentences.key(question.meOrOperatorDetail).shown(), op.detail?.shown(), "takeover $takeover: the operator's detail")
            assertTrue(me.enabled && op.enabled, "takeover $takeover: both enabled while not busy")
            val create = c.row<IphoneRow.Press>(RecoveryChoiceBed.CREATE, made)
            assertEquals(IphoneSentences.placeholder(IphonePlaceholder.CREATE_ACCOUNT_BUTTON).shown(), create.label.shown(), "takeover $takeover: the create's label")
            assertEquals(IphonePressStyle.MAIN, create.style, "takeover $takeover: the main press")
            c.crashes.none()
        }

        val n = RecoveryChoiceBed()
        val (_, none) = n.made(null)
        assertEquals(listOf(RecoveryChoiceBed.KIT_ONLY, RecoveryChoiceBed.KIT_ONLY_GAP, RecoveryChoiceBed.CREATE, RecoveryChoiceBed.GAP, RecoveryChoiceBed.BACK), tail(n, none), "without a question: as before")
        assertTrue(n.all(none).none { it is IphoneRow.Pick || it.id == RecoveryChoiceBed.QUESTION }, "without a question: no choice")
        n.crashes.none()
    }

    /** Attack: the operator marked at its tap, by a warning not opened, by keep-private or the way back, or before the warning's own press. */
    @Test
    fun theMarkFollowsTheEngineOnly() {
        val b = RecoveryChoiceBed()
        assertEquals(WhoCanRecover.ONLY_ME, b.shown().whoCanRecover, "the bed: only me at the start")
        assertEquals(true to false, b.marks(), "only me is the chosen one at the start")
        b.crashes.none()

        val r = RecoveryChoiceBed()
        r.api.refuse = true
        r.pick(RecoveryChoiceBed.OPERATOR).tap.press(emptyMap())
        r.seen()
        assertEquals(1, r.api.review, "the bed: the warning asked for")
        r.shown()
        assertEquals(true to false, r.marks(), "the warning not opened: nothing marked")
        r.crashes.none()

        for (keep in listOf(true, false)) {
            val c = RecoveryChoiceBed()
            c.pick(RecoveryChoiceBed.OPERATOR).tap.press(emptyMap())
            c.seen()
            c.warning()
            if (keep) {
                c.row<IphoneRow.Press>(RecoveryChoiceBed.KEEP).tap.press(emptyMap())
            } else {
                c.screens.actions.back()
            }
            c.seen()
            assertEquals(WhoCanRecover.ONLY_ME, c.shown().whoCanRecover, "keep $keep: the engine")
            assertEquals(true to false, c.marks(), "keep $keep: only me still the chosen one")
            c.crashes.none()
        }

        val d = RecoveryChoiceBed()
        d.pick(RecoveryChoiceBed.OPERATOR).tap.press(emptyMap())
        d.seen()
        d.screens.rows
        d.screens.tick(RecoveryChoiceBed.UNDERSTAND, true)
        assertEquals(0, d.api.accept, "ticked only: nothing asked")
        d.row<IphoneRow.Press>(RecoveryChoiceBed.TURN_ON).tap.press(emptyMap())
        d.seen()
        assertEquals(WhoCanRecover.ME_OR_OPERATOR, d.shown().whoCanRecover, "turned on by the warning's own press")
        assertEquals(false to true, d.marks(), "only then the operator is the chosen one")
        d.crashes.none()
    }

    /** Attack: the operator's recovery turned on by any tap, a double tap or a kept tap on the form, or an account made with it after the way back. */
    @Test
    fun nothingIsTurnedOnFromTheForm() {
        val tappable = RecoveryChoiceBed().let { b -> b.all().filter { it.id.startsWith(RecoveryChoiceBed.PREFIX) && (it is IphoneRow.Pick || it is IphoneRow.Press) }.map { it.id } }
        assertTrue(RecoveryChoiceBed.ONLY_ME in tappable && RecoveryChoiceBed.OPERATOR in tappable && RecoveryChoiceBed.CREATE in tappable, "the bed: the rows to tap: $tappable")
        for (id in tappable) for (times in 1..2) for (kept in listOf(false, true)) {
            val what = "$id, $times taps, kept $kept"
            val b = RecoveryChoiceBed()
            val row = b.all().single { it.id == id }
            if (kept) {
                b.faulty.fake.entry.reviewOperatorRecovery(b.shown())
                b.seen()
                b.screens.rows
                b.screens.actions.back()
                b.seen()
                b.screens.rows
            }
            repeat(times) {
                when (row) {
                    is IphoneRow.Pick -> row.tap.press(emptyMap())
                    is IphoneRow.Press -> row.tap.press(b.typed(password, password))
                    else -> error("$what: not a row to tap")
                }
            }
            b.seen()
            if (b.api.snapshot.entry is EntryScreen.RecoveryWarning) {
                b.screens.rows
                b.screens.actions.back()
                b.seen()
            }
            assertEquals(WhoCanRecover.ONLY_ME, b.shown().whoCanRecover, "$what: only me")
            assertEquals(true to false, b.marks(), "$what: only me marked")
            assertEquals(0, b.api.accept, "$what: the warning's press never asked")
            assertTrue(b.api.made.all { it.screen.whoCanRecover == WhoCanRecover.ONLY_ME }, "$what: made with only me")
            b.crashes.none()
        }

        val c = RecoveryChoiceBed()
        c.pick(RecoveryChoiceBed.OPERATOR).tap.press(emptyMap())
        c.seen()
        c.warning()
        c.screens.rows
        c.screens.actions.back()
        c.seen()
        c.row<IphoneRow.Press>(RecoveryChoiceBed.CREATE).tap.press(c.typed(password, password))
        c.seen()
        val made = c.api.made.single()
        assertEquals(WhoCanRecover.ONLY_ME, made.screen.whoCanRecover, "made right after the way back: only me")
        assertEquals(password, made.typed, "the bed: the password as handed in")
        c.crashes.none()

        val d = RecoveryChoiceBed()
        d.row<IphoneRow.Press>(RecoveryChoiceBed.CREATE).tap.press(d.typed(password, "$password "))
        d.seen()
        assertTrue(d.api.made.isEmpty(), "two passwords that differ: nothing asked")
        assertEquals(ModelLine.PASSWORDS_DIFFER, d.m.saidOn(d.api.snapshot)?.words?.own, "two passwords that differ: said")
        d.crashes.none()
    }

    /** Attack: a tap on the chosen one asking the engine, or only me asked twice when the operator is the chosen one. */
    @Test
    fun aTapOnTheChosenOneAsksNothing() {
        val b = RecoveryChoiceBed()
        val me = b.pick(RecoveryChoiceBed.ONLY_ME)
        me.tap.press(emptyMap())
        me.tap.press(emptyMap())
        b.seen()
        assertEquals(0, b.api.onlyMe, "only me chosen: a tap on it asks nothing")
        assertEquals(0, b.api.review, "only me chosen: nothing else asked")
        b.crashes.none()

        val c = RecoveryChoiceBed()
        c.turnOn()
        val reviewed = c.api.review
        c.pick(RecoveryChoiceBed.OPERATOR).tap.press(emptyMap())
        c.seen()
        assertEquals(reviewed, c.api.review, "the operator chosen: a tap on it asks nothing")
        c.shown()
        c.pick(RecoveryChoiceBed.ONLY_ME).tap.press(emptyMap())
        c.seen()
        assertEquals(1, c.api.onlyMe, "the operator chosen: a tap on only me asks once")
        assertEquals(WhoCanRecover.ONLY_ME, c.shown().whoCanRecover, "the engine: only me again")
        assertEquals(true to false, c.marks(), "the mark moved back")
        c.pick(RecoveryChoiceBed.ONLY_ME).tap.press(emptyMap())
        c.seen()
        assertEquals(1, c.api.onlyMe, "then a tap on only me asks nothing")
        c.crashes.none()
    }

    /** Attack: a choice enabled or acting while the engine is busy. */
    @Test
    fun nothingWhileBusy() {
        for (turnedOn in listOf(false, true)) {
            val b = RecoveryChoiceBed()
            if (turnedOn) b.turnOn()
            val before = b.screens.rows
            val keptMe = b.pick(RecoveryChoiceBed.ONLY_ME, before)
            val keptOp = b.pick(RecoveryChoiceBed.OPERATOR, before)
            val reviewed = b.api.review
            b.holdBusy()
            val busy = b.screens.rows
            val me = b.pick(RecoveryChoiceBed.ONLY_ME, busy)
            val op = b.pick(RecoveryChoiceBed.OPERATOR, busy)
            assertFalse(me.enabled, "turned on $turnedOn: only me disabled while busy")
            assertFalse(op.enabled, "turned on $turnedOn: the operator disabled while busy")
            for (tap in listOf(keptMe.tap, keptOp.tap, me.tap, op.tap)) tap.press(emptyMap())
            assertEquals(0, b.api.onlyMe, "turned on $turnedOn: only me not asked")
            assertEquals(reviewed, b.api.review, "turned on $turnedOn: the warning not asked")
            b.crashes.none()
        }
    }

    /** Attack: a kept choice acting on the warning or another journey's form, or a kept press of the warning acting on the form. */
    @Test
    fun keptTapsActNowhereElse() {
        val b = RecoveryChoiceBed()
        val list = b.screens.rows
        val keptMe = b.pick(RecoveryChoiceBed.ONLY_ME, list)
        val keptOp = b.pick(RecoveryChoiceBed.OPERATOR, list)
        b.faulty.fake.entry.reviewOperatorRecovery(b.shown())
        b.seen()
        val warning = b.warning()
        b.screens.rows
        keptMe.tap.press(emptyMap())
        keptOp.tap.press(emptyMap())
        b.seen()
        assertEquals(0, b.api.onlyMe + b.api.review, "kept choices on the warning ask nothing")
        assertSame(warning, b.api.snapshot.entry, "the warning stays")
        b.crashes.none()

        val c = RecoveryChoiceBed()
        val first = c.shown()
        val kept = c.screens.rows
        val otherMe = c.pick(RecoveryChoiceBed.ONLY_ME, kept)
        val otherOp = c.pick(RecoveryChoiceBed.OPERATOR, kept)
        c.anotherJourney()
        assertNotSame(first.flow, c.shown().flow, "the bed: another journey")
        c.screens.rows
        otherMe.tap.press(emptyMap())
        otherOp.tap.press(emptyMap())
        c.seen()
        assertEquals(0, c.api.onlyMe + c.api.review, "kept choices on another journey's form ask nothing")
        c.shown()
        c.crashes.none()

        val d = RecoveryChoiceBed()
        d.pick(RecoveryChoiceBed.OPERATOR).tap.press(emptyMap())
        d.seen()
        d.screens.rows
        d.screens.tick(RecoveryChoiceBed.UNDERSTAND, true)
        val keptOn = d.row<IphoneRow.Press>(RecoveryChoiceBed.TURN_ON)
        assertTrue(keptOn.enabled, "the bed: ticked")
        d.screens.actions.back()
        d.seen()
        d.screens.rows
        keptOn.tap.press(emptyMap())
        d.seen()
        assertEquals(0, d.api.accept, "a press kept from the warning asks nothing on the form")
        assertEquals(WhoCanRecover.ONLY_ME, d.shown().whoCanRecover, "only me still")
        d.crashes.none()
    }

    /** Attack: a password sent that its field no longer holds after the warning, or kept in the form across it. */
    @Test
    fun whatWasTypedBeforeTheWarning() {
        val name = "  Ada  "
        val b = RecoveryChoiceBed()
        b.screens.rows
        b.screens.typed(RecoveryChoiceBed.EMAIL, RecoveryChoiceBed.ADDRESS)
        b.screens.typed(RecoveryChoiceBed.NAME, name)
        b.screens.typed(RecoveryChoiceBed.NEW, password)
        b.screens.typed(RecoveryChoiceBed.AGAIN, password)
        val keptCreate = b.row<IphoneRow.Press>(RecoveryChoiceBed.CREATE)
        b.pick(RecoveryChoiceBed.OPERATOR).tap.press(emptyMap())
        b.seen()
        b.warning()
        b.screens.rows
        assertTrue(b.screens.form.keptTexts.values.none { it.contains(password.trim()) }, "on the warning: no password kept")
        b.screens.actions.back()
        b.seen()
        val back = b.screens.rows
        val heldName = b.screens.form.echoed(RecoveryChoiceBed.NAME)
        assertTrue(heldName == "" || heldName == name, "the name: as typed or nothing: '$heldName'")
        assertEquals("", heldName, "the name: the form holds nothing of it")
        assertTrue(b.screens.form.keptTexts.values.none { it.contains(password.trim()) }, "back: no password kept")
        for (id in listOf(RecoveryChoiceBed.NEW, RecoveryChoiceBed.AGAIN)) assertFalse(b.row<IphoneRow.Input>(id, back).echo, "$id: never echoed")
        keptCreate.tap.press(b.typed(password, password))
        b.seen()
        assertTrue(b.api.made.isEmpty(), "the create kept from before the warning asks nothing")
        b.row<IphoneRow.Press>(RecoveryChoiceBed.CREATE, back).tap.press(b.typed("", ""))
        b.seen()
        assertTrue(b.api.made.isEmpty(), "empty fields: nothing asked")
        b.row<IphoneRow.Press>(RecoveryChoiceBed.CREATE).tap.press(b.typed(password, password))
        b.seen()
        assertEquals(password, b.api.made.single().typed, "only what the fields hand at the tap")
        b.crashes.none()
    }
}
