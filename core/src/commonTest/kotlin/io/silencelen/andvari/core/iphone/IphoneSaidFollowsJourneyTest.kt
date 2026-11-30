package io.silencelen.andvari.core.iphone

import io.silencelen.andvari.core.app.EntryScreen
import io.silencelen.andvari.core.app.ServerKind
import io.silencelen.andvari.core.app.SignInAnswer
import io.silencelen.andvari.core.app.fake.FakeScene
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.launch
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNotSame
import kotlin.test.assertNull
import kotlin.test.assertSame

/**
 * A line said in place for work asked on a screen of one journey (one server's sign-in, say) is shown only while a
 * screen of that same journey is on show; once another journey, or none, is shown, the line is let go. A contained
 * fault is the model's own line, not an answer: it is said on the screen on show when it is contained, with that
 * screen's journey, and never dropped.
 */
class IphoneSaidFollowsJourneyTest {
    private class Bed(scene: FakeScene = FakeScene.SIGN_IN) {
        val crashes = Crashes()
        val faulty = FaultyEngine(fake(scene))
        val api = faulty
        val m = model(api, crashes)

        init {
            faulty.fake.script.addServer(ONE, "one", ServerKind.PRIVATE_SERVER)
            faulty.fake.script.addServer(OTHER, "other", ServerKind.PRIVATE_SERVER)
        }

        fun signIn(): EntryScreen.SignIn = assertIs(api.snapshot.entry, "bed: a sign-in is on show")

        /** Back to the server choice, then to the sign-in of [origin]: a new journey. */
        fun moveTo(origin: String): EntryScreen.SignIn {
            crashes.scope.launch { api.entry.back() }
            m.onSnapshot(api.snapshot)
            val server = assertIs<EntryScreen.SignInServer>(api.snapshot.entry, "bed: the server choice is on show")
            crashes.scope.launch {
                api.entry.chooseOwnServer(server, origin)
                val gate = api.snapshot.entry as? EntryScreen.TrustGate
                if (gate != null) api.entry.confirmTrustGate(gate)
            }
            m.onSnapshot(api.snapshot)
            return signIn()
        }

        /** [screen] put on show by the engine, as a refusal that keeps the screen or a return to it does. */
        fun publish(screen: EntryScreen) {
            faulty.fake.entryScreen = screen
            faulty.fake.publish()
            m.onSnapshot(api.snapshot)
        }

        /** A sign-in answered WRONG once [hold] completes, asked on the screen on show now. */
        fun askWrong(hold: CompletableDeferred<Unit>, section: SaidSection? = null) {
            if (section == null) {
                m.run<SignInAnswer>({ hold.await(); SignInAnswer.WRONG })
            } else {
                m.runIn<SignInAnswer>(section, { hold.await(); SignInAnswer.WRONG })
            }
        }

        fun saidHere(): Said? = m.saidOn(api.snapshot)

        companion object {
            const val ONE = "https://one.example"
            const val OTHER = "https://other.example"
        }
    }

    @Test
    fun anAnswerForOneSignInIsNotSaidOnTheSignInOfAnotherJourney() {
        val b = Bed()
        val a = b.signIn()
        val hold = CompletableDeferred<Unit>()
        b.askWrong(hold)
        val other = b.moveTo(Bed.OTHER)
        assertNotSame(a.journey, other.journey, "bed: another journey")
        assertNotNull(a.journey, "bed: the first sign-in has a journey")
        hold.complete(Unit)
        assertNull(b.saidHere(), "nothing is said on the other journey's sign-in")
        assertNull(b.m.said.value, "the line is let go, not kept hidden")
        b.crashes.none()
    }

    @Test
    fun anAnswerIsSaidWhenTheSameJourneyPublishesItsScreenAgain() {
        val b = Bed()
        val a = b.signIn()
        val hold = CompletableDeferred<Unit>()
        b.askWrong(hold)
        val again = EntryScreen.SignIn(a.flow!!, a.prompt, false)
        b.publish(again)
        assertNotSame<EntryScreen>(a, b.api.snapshot.entry!!, "bed: a new screen object")
        hold.complete(Unit)
        assertEquals(SignInAnswer.WRONG, b.saidHere()?.result, "said on the same journey's screen")
        assertSame(a.journey, b.saidHere()?.journey, "the line goes with the engine's journey, the object itself")
        b.publish(EntryScreen.SignIn(a.flow!!, a.prompt, false))
        assertEquals(SignInAnswer.WRONG, b.saidHere()?.result, "still said once the screen is published once more")
        b.crashes.none()
    }

    @Test
    fun aLineOnTheFirstScreenIsSaidAsBefore() {
        val b = Bed(FakeScene.FIRST_RUN)
        assertIs<EntryScreen.FirstRun>(b.api.snapshot.entry, "bed: the first screen")
        assertNull(b.api.snapshot.entry!!.journey, "bed: the first screen has no journey")
        b.m.say(ModelLine.WENT_WRONG)
        assertEquals(ModelLine.WENT_WRONG, b.saidHere()?.words?.own, "said on the first screen")
        b.m.onSnapshot(b.api.snapshot)
        assertEquals(ModelLine.WENT_WRONG, b.saidHere()?.words?.own, "and stays through a snapshot of it")
        b.m.act { throw IllegalStateException("a fault of the shared code") }
        assertEquals(ModelLine.WENT_WRONG, b.saidHere()?.words?.own, "a contained fault is said there too")
        b.crashes.none()
    }

    @Test
    fun aLineBySayFollowsItsJourney() {
        val b = Bed()
        val a = b.signIn()
        b.m.say(ModelLine.WENT_WRONG)
        assertEquals(ModelLine.WENT_WRONG, b.saidHere()?.words?.own, "said on the sign-in it was said on")
        b.moveTo(Bed.OTHER)
        assertNull(b.saidHere(), "not said on another journey's sign-in")
        assertNull(b.m.said.value, "let go")
        b.publish(a)
        assertNull(b.saidHere(), "not said again when the first journey's screen is back")
        b.crashes.none()
    }

    @Test
    fun aContainedFaultIsSaidOnTheScreenOnShowAndEndsWithThatScreensJourney() {
        val b = Bed()
        val a = b.signIn()
        val other = b.moveTo(Bed.OTHER)
        b.publish(a)
        b.m.act {
            // The work moves the engine to the other journey's screen, then fails.
            b.faulty.fake.entryScreen = other
            b.faulty.fake.publish()
            throw IllegalStateException("a fault of the shared code")
        }
        assertSame<EntryScreen>(other, b.api.snapshot.entry!!, "bed: the other journey is on show")
        assertEquals(ModelLine.WENT_WRONG, b.saidHere()?.words?.own, "the fault is said on the screen on show")
        assertSame(other.journey, b.m.said.value?.journey, "with the journey of the screen on show")
        b.m.onSnapshot(b.api.snapshot)
        assertEquals(ModelLine.WENT_WRONG, b.saidHere()?.words?.own, "and stays while that journey is on show")
        b.crashes.scope.launch { b.api.entry.back() }
        b.m.onSnapshot(b.api.snapshot)
        assertIs<EntryScreen.SignInServer>(b.api.snapshot.entry, "bed: the server choice is on show")
        assertNull(b.m.said.value, "let go once that journey ends")
        b.crashes.none()
    }

    @Test
    fun aContainedFaultOfARunIsSaidOnTheOtherSignInOnShow() {
        val b = Bed()
        b.signIn()
        val hold = CompletableDeferred<Unit>()
        b.m.run<SignInAnswer>({ hold.await(); throw IllegalStateException("a fault of the shared code") })
        val other = b.moveTo(Bed.OTHER)
        hold.complete(Unit)
        assertEquals(ModelLine.WENT_WRONG, b.saidHere()?.words?.own, "said on the sign-in on show")
        assertSame(other.journey, b.m.said.value?.journey, "with the journey of the screen on show")
        b.crashes.none()
    }

    @Test
    fun aContainedFaultOfActIsSaidOnTheScreenOfNoJourneyThePersonWentBackTo() {
        val b = Bed()
        val a = b.signIn()
        assertNotNull(a.journey, "bed: the sign-in has a journey")
        b.m.act {
            b.api.entry.back()
            throw IllegalStateException("a fault of the shared code")
        }
        val now = assertIs<EntryScreen.SignInServer>(b.api.snapshot.entry, "bed: the server choice is on show")
        assertNull(now.journey, "bed: the server choice has no journey")
        assertEquals(ModelLine.WENT_WRONG, b.saidHere()?.words?.own, "said on the screen on show")
        b.m.onSnapshot(b.api.snapshot)
        assertEquals(ModelLine.WENT_WRONG, b.saidHere()?.words?.own, "and kept through a snapshot of it")
        b.crashes.none()
    }

    @Test
    fun aContainedFaultOfARunIsSaidOnTheScreenOfNoJourneyThePersonWentBackTo() {
        val b = Bed()
        b.signIn()
        val hold = CompletableDeferred<Unit>()
        b.m.run<SignInAnswer>({ hold.await(); throw IllegalStateException("a fault of the shared code") })
        b.crashes.scope.launch { b.api.entry.back() }
        b.m.onSnapshot(b.api.snapshot)
        assertIs<EntryScreen.SignInServer>(b.api.snapshot.entry, "bed: the server choice is on show")
        hold.complete(Unit)
        assertEquals(ModelLine.WENT_WRONG, b.saidHere()?.words?.own, "said on the screen on show")
        b.m.onSnapshot(b.api.snapshot)
        assertEquals(ModelLine.WENT_WRONG, b.saidHere()?.words?.own, "and kept through a snapshot of it")
        b.crashes.none()
    }

    @Test
    fun aContainedFaultOfWorkAskedThroughASectionIsSaidOnTheScreenOfNoJourneyThePersonWentBackTo() {
        val b = Bed()
        b.signIn()
        val hold = CompletableDeferred<Unit>()
        b.m.runIn<SignInAnswer>(SaidSection.TWO_STEP, { hold.await(); throw IllegalStateException("a fault of the shared code") })
        b.crashes.scope.launch { b.api.entry.back() }
        b.m.onSnapshot(b.api.snapshot)
        assertIs<EntryScreen.SignInServer>(b.api.snapshot.entry, "bed: the server choice is on show")
        hold.complete(Unit)
        assertEquals(ModelLine.WENT_WRONG, b.m.saidIn(b.api.snapshot, SaidSection.TWO_STEP)?.words?.own, "said in its section on the screen on show")
        b.crashes.none()
    }

    @Test
    fun aContainedFaultOfAnAnswersScreenStepIsSaidOnTheScreenOfNoJourneyAndNoAnswerIsSaid() {
        val b = Bed()
        b.signIn()
        val hold = CompletableDeferred<Unit>()
        b.m.run<SignInAnswer>({ hold.await(); SignInAnswer.WRONG }, after = { throw IllegalStateException("a fault of the screen's step") })
        b.crashes.scope.launch { b.api.entry.back() }
        b.m.onSnapshot(b.api.snapshot)
        hold.complete(Unit)
        assertIs<EntryScreen.SignInServer>(b.api.snapshot.entry, "bed: the server choice is on show")
        assertEquals(ModelLine.WENT_WRONG, b.saidHere()?.words?.own, "the fault is said on the screen on show")
        assertNull(b.m.said.value?.result, "the answer itself is not said there")
        b.crashes.none()
    }

    @Test
    fun aContainedFaultOfAnAnswersWordsInASectionIsSaidThereOnTheOtherSignInOnShowAndEndsWithItsJourney() {
        val b = Bed()
        b.signIn()
        val hold = CompletableDeferred<Unit>()
        b.m.runIn<SignInAnswer>(SaidSection.TWO_STEP, { hold.await(); SignInAnswer.WRONG }, words = { throw IllegalStateException("a fault of the words") })
        val other = b.moveTo(Bed.OTHER)
        hold.complete(Unit)
        val said = b.m.saidIn(b.api.snapshot, SaidSection.TWO_STEP)
        assertEquals(ModelLine.WENT_WRONG, said?.words?.own, "said in its section on the screen on show")
        assertNull(said?.result, "no answer rides on it")
        assertSame(other.journey, b.m.said.value?.journey, "with the journey of the screen on show")
        b.crashes.scope.launch { b.api.entry.back() }
        b.m.onSnapshot(b.api.snapshot)
        assertNull(b.m.said.value, "let go once that journey ends")
        b.crashes.none()
    }

    @Test
    fun anAnswerHeldForOneSignInIsNotShownOnASnapshotOfAnotherSignIn() {
        val b = Bed()
        val a = b.signIn()
        val sB = run {
            b.moveTo(Bed.OTHER)
            b.api.snapshot
        }
        b.publish(a)
        b.m.run<SignInAnswer>({ SignInAnswer.WRONG })
        assertEquals(SignInAnswer.WRONG, b.saidHere()?.result, "bed: said on the first sign-in")
        // A late snapshot of the other sign-in: the first is still the engine's screen, so the line is held.
        b.m.onSnapshot(sB)
        assertNotNull(b.m.said.value, "bed: the line is still held")
        assertNull(b.m.saidOn(sB), "not shown on the other sign-in's snapshot")
        b.crashes.none()
    }

    @Test
    fun aLineForTheFirstJourneyIsNotSaidOnANewJourneyToTheSameServer() {
        val b = Bed()
        val first = b.moveTo(Bed.ONE)
        val hold = CompletableDeferred<Unit>()
        b.askWrong(hold)
        b.moveTo(Bed.OTHER)
        val again = b.moveTo(Bed.ONE)
        assertNotSame(first.journey, again.journey, "bed: a new journey")
        assertEquals(first.prompt.instance.origin, again.prompt.instance.origin, "bed: the same server")
        hold.complete(Unit)
        assertNull(b.saidHere(), "an answer landing on the new journey is not said there")
        val landed = b.moveTo(Bed.ONE)
        val hold2 = CompletableDeferred<Unit>()
        b.askWrong(hold2)
        hold2.complete(Unit)
        assertEquals(SignInAnswer.WRONG, b.saidHere()?.result, "bed: said on the journey it was asked in")
        b.moveTo(Bed.OTHER)
        val newer = b.moveTo(Bed.ONE)
        assertNotSame(landed.journey, newer.journey, "bed: a new journey again")
        assertNull(b.saidHere(), "the line said on the earlier journey is not said on the new one")
        b.crashes.none()
    }

    @Test
    fun aLetGoLineStaysGoneWhenTheFirstJourneysScreenIsShownAgain() {
        val b = Bed()
        val a = b.signIn()
        val hold = CompletableDeferred<Unit>()
        b.askWrong(hold)
        hold.complete(Unit)
        assertEquals(SignInAnswer.WRONG, b.saidHere()?.result, "bed: said on its journey")
        b.moveTo(Bed.OTHER)
        assertNull(b.m.said.value, "let go once another journey is shown")
        b.publish(a)
        assertNull(b.m.said.value, "still let go when the first journey's screen object is back")
        assertNull(b.saidHere(), "and nothing is said there")
        b.crashes.none()
    }

    @Test
    fun aLineSaidInASectionFollowsItsJourney() {
        val b = Bed()
        b.signIn()
        val hold = CompletableDeferred<Unit>()
        b.askWrong(hold, SaidSection.TWO_STEP)
        b.moveTo(Bed.OTHER)
        hold.complete(Unit)
        assertNull(b.m.saidIn(b.api.snapshot, SaidSection.TWO_STEP), "not said in the other journey's section")
        assertNull(b.m.said.value, "let go")
        val hold2 = CompletableDeferred<Unit>()
        b.askWrong(hold2, SaidSection.TWO_STEP)
        hold2.complete(Unit)
        assertEquals(SignInAnswer.WRONG, b.m.saidIn(b.api.snapshot, SaidSection.TWO_STEP)?.result, "said in the section of its own journey")
        b.crashes.none()
    }
}
