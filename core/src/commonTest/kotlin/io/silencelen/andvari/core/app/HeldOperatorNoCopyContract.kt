package io.silencelen.andvari.core.app

import io.silencelen.andvari.core.app.engine.RestoredStopRig
import io.silencelen.andvari.core.app.engine.RestoredStopRig.login
import io.silencelen.andvari.core.app.engine.RestoredStopRig.signUp
import io.silencelen.andvari.core.app.engine.RestoredStopRig.unlock
import io.silencelen.andvari.core.app.fake.FakeAppApi
import io.silencelen.andvari.core.app.fake.FakeScene
import io.silencelen.andvari.core.app.fake.FakeScenes
import io.silencelen.andvari.core.crypto.Bytes
import io.silencelen.andvari.core.crypto.createCryptoProvider
import io.silencelen.andvari.core.trust.CardFields
import io.silencelen.andvari.core.trust.InstanceCard
import io.silencelen.andvari.core.trust.SignedFrame
import io.silencelen.andvari.core.model.wire.WireRoute
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The first screen of a phone whose account a handover made its server's operator (decided on 16 November 2026: the
 * phone stops using it, and the person removes it), on a phone that keeps no copy because the server's rules allow none
 * on devices (decided on 26 November 2026): the card says that this phone kept none, then what it counted was lost when
 * it stopped (many, one, or that it could not count; nothing more where it counted none), and the question before the
 * removal says that it kept no copy. A phone that keeps its copy shows the lines it showed before. Run against the engine
 * and against the stand-in engine the screens' tests run on; the cases read only what the app interface hands a screen.
 */
abstract class HeldOperatorNoCopyContract {
    /** A phone's app signed in and open, with the hooks a case needs that no screen has. */
    protected abstract class Bed {
        abstract val app: AppApi

        /** A login saved in the open vault that does not reach the server. */
        abstract suspend fun saveNotSent(name: String)

        /** A handover makes the signed-in account its server's operator, and this phone checks the newest card. */
        abstract suspend fun handover()
    }

    /** A phone at the open vault of an account whose server's rules allow a copy on devices where [copyAllowed]. */
    protected abstract suspend fun opened(copyAllowed: Boolean): Bed

    protected fun Bed.held(): HeldOperatorAccount =
        assertNotNull(assertIs<EntryScreen.FirstRun>(app.snapshot.entry, "on ${app.snapshot.entry}").heldAsOperator, "the account is held")

    /**
     * One change made before the stop: on the stand-in it waits with no push in flight, and is counted
     * ([HeldOperatorNoCopyOnFakeTest.aPhoneThatKeptNoCopySaysSoAndThatTheOneChangeItCountedWasLost]); on the engine's rig
     * the stop comes while the server holds its push, which the server may have taken, so the phone could not count
     * ([HeldOperatorNoCopyOnEngineTest.aStopWhileThePushIsInFlightCannotCount]).
     */
    protected suspend fun Bed.oneChangeThenTheStop(): HeldOperatorAccount {
        saveNotSent("Shop")
        handover()
        val held = held()
        assertTrue(held.keptNoCopy, "this phone kept no copy")
        assertEquals(CopyKey.OPERATOR_HELD_REMOVE_NO_COPY, held.removeLine.key)
        return held
    }

    /**
     * More than one counted: their number. The form as the model chooses it from a count; the stand-in reaches it through
     * its handover too ([HeldOperatorNoCopyOnFakeTest.aPhoneThatKeptNoCopySaysHowManyChangesWereLost]). The engine's rig
     * cannot hold two changes unsent in a vault kept in memory (a save the server does not take is not kept there).
     */
    @Test fun moreThanOneChangeCountedIsSaidWithItsNumber() {
        val label = InstanceLabel("Home", "https://h.example", ServerKind.PRIVATE_SERVER, false)
        val held = HeldOperatorAccount("alice@example.com", label, 2, keptNoCopy = true)
        assertEquals(CopyKey.OPERATOR_HELD_ON_PHONE_NO_COPY_LOST_MANY, held.line.key)
        assertEquals(listOf("alice@example.com", "Home", "https://h.example", "2"), held.line.values)
        assertEquals(CopyKey.OPERATOR_HELD_REMOVE_NO_COPY, held.removeLine.key)
        val kept = HeldOperatorAccount("alice@example.com", label, 2)
        assertEquals(CopyKey.OPERATOR_HELD_ON_PHONE, kept.line.key, "twin: a phone that keeps its copy")
        assertEquals(CopyKey.OPERATOR_HELD_REMOVE_LOSES, kept.removeLine.key)
    }

    /** None counted: only that it kept none. */
    @Test fun aPhoneThatKeptNoCopyAndCountedNoneSaysOnlyThatItKeptNone() = runBlocking<Unit> {
        val b = opened(copyAllowed = false)
        b.handover()
        val held = b.held()
        assertEquals(0, held.unsentChanges)
        assertEquals(CopyKey.OPERATOR_HELD_ON_PHONE_NO_COPY, held.line.key)
        assertEquals(CopyKey.OPERATOR_HELD_REMOVE_NO_COPY, held.removeLine.key)
    }

    /** The stop came while the phone was locked: it could not count. */
    @Test fun aPhoneThatKeptNoCopyAndStoppedWhileLockedSaysItCannotTell() = runBlocking<Unit> {
        val b = opened(copyAllowed = false)
        b.app.lock()
        b.handover()
        val held = b.held()
        assertTrue(held.keptNoCopy)
        assertNull(held.unsentChanges, "not counted while locked")
        assertEquals(CopyKey.OPERATOR_HELD_ON_PHONE_NO_COPY_LOST_UNKNOWN, held.line.key)
        assertEquals(CopyKey.OPERATOR_HELD_REMOVE_NO_COPY, held.removeLine.key)
    }

    /** The twin: a phone that keeps its copy shows the lines it showed before, open and locked. */
    @Test fun aPhoneThatKeepsItsCopyShowsTheCardAndQuestionAsBefore() = runBlocking<Unit> {
        val b = opened(copyAllowed = true)
        b.handover()
        val held = b.held()
        assertFalse(held.keptNoCopy, "the copy stays here")
        assertEquals(CopyKey.OPERATOR_HELD_ON_PHONE, held.line.key)
        assertEquals(CopyKey.OPERATOR_HELD_REMOVE_LOSES, held.removeLine.key)

        val locked = opened(copyAllowed = true)
        locked.app.lock()
        locked.handover()
        val heldLocked = locked.held()
        assertFalse(heldLocked.keptNoCopy)
        assertEquals(CopyKey.OPERATOR_HELD_ON_PHONE, heldLocked.line.key)
        assertEquals(CopyKey.OPERATOR_HELD_REMOVE_UNKNOWN, heldLocked.removeLine.key)
    }
}

/** [HeldOperatorNoCopyContract] on the engine, over [RestoredStopRig] (a phone with cache files). */
class HeldOperatorNoCopyOnEngineTest : HeldOperatorNoCopyContract() {
    private val crypto = createCryptoProvider()

    override suspend fun opened(copyAllowed: Boolean): Bed {
        val e = RestoredStopRig.env(crypto)
        e.server.offlineCache = copyAllowed
        e.signUp()
        // Opened again, so that the copy is composed under the rules as read (a file only where they allow one).
        e.app.lock()
        e.unlock()
        assertEquals(copyAllowed, assertNotNull(e.app.vault).keptAtRest, "a copy at rest only where the rules allow one")
        // The account's public signing key, for a card that names it (the keys are wiped at a lock).
        val me = assertNotNull(e.app.keeper.session).userId
        val signing = assertNotNull(e.app.keeper.established).account.signing.publicKey
        return object : Bed() {
            override val app: AppApi get() = e.app

            private val waiting = ArrayList<String>()

            // A vault held in memory keeps no change the server did not take: the save is made in [handover], and the
            // handover comes while the server holds its push, so the change waits in the queue when it comes.
            override suspend fun saveNotSent(name: String) {
                assertTrue(waiting.isEmpty(), "this rig holds one change unsent")
                waiting += name
            }

            override suspend fun handover() {
                if (waiting.isEmpty()) return cardNamesMe()
                val c = assertNotNull(e.app.content)
                e.server.during[WireRoute.PUSH] = { withTimeout(10_000) { cardNamesMe() } }
                c.saveLogin(null, login(waiting.first()), null)
            }

            suspend fun cardNamesMe() {
                val s = e.instance
                s.cards += InstanceCard.sign(
                    crypto, s.operatorSign,
                    CardFields(s.instanceId, s.cards.size.toLong(), SignedFrame.hash(crypto, s.cards.last()), s.origin, "Home", s.kind,
                        me, Bytes.toB64(signing), s.recoveryFp, s.now - 10_000 + s.cards.size * 1_000L),
                )
                // The newest card is checked: a refresh of the card on show, which this phone makes open or locked.
                e.app.instancePart.refresh()
            }
        }
    }

    /** The stop came while the server held the push of the one change, and took it: the card says it could not count. */
    @Test fun aStopWhileThePushIsInFlightCannotCount() = runBlocking<Unit> {
        val held = opened(copyAllowed = false).oneChangeThenTheStop()
        assertNull(held.unsentChanges, "a push in flight may have been taken")
        assertEquals(CopyKey.OPERATOR_HELD_ON_PHONE_NO_COPY_LOST_UNKNOWN, held.line.key)
    }
}

/** [HeldOperatorNoCopyContract] on the stand-in engine ([FakeAppApi]), as the screens' tests drive it. */
class HeldOperatorNoCopyOnFakeTest : HeldOperatorNoCopyContract() {
    override suspend fun opened(copyAllowed: Boolean): Bed {
        val f: FakeAppApi = FakeScenes.at(FakeScene.VAULTS)
        val s = assertNotNull(f.session)
        s.server.offlineCacheAllowed = copyAllowed
        f.publish()
        return object : Bed() {
            override val app: AppApi get() = f

            override suspend fun saveNotSent(name: String) {
                // No answer from the server: the save is queued in the open vault.
                assertNotNull(f.fakeContent).setOffline(true)
                assertNotNull(f.content).saveLogin(null, LoginInput(name, "me", "pw-$name", listOf("https://$name.test"), "", "", false), null)
            }

            override suspend fun handover() = f.script.handoverMadeThisAccountTheOperator()
        }
    }

    /** One change waiting with no push in flight, counted while the vault was open: the card says it was lost when the phone stopped. */
    @Test fun aPhoneThatKeptNoCopySaysSoAndThatTheOneChangeItCountedWasLost() = runBlocking<Unit> {
        val held = opened(copyAllowed = false).oneChangeThenTheStop()
        assertEquals(1, held.unsentChanges, "the count kept when the stop came while the vault was open")
        assertEquals(CopyKey.OPERATOR_HELD_ON_PHONE_NO_COPY_LOST_ONE, held.line.key)
    }

    /** More than one counted at the handover: their number. */
    @Test fun aPhoneThatKeptNoCopySaysHowManyChangesWereLost() = runBlocking<Unit> {
        val b = opened(copyAllowed = false)
        b.saveNotSent("Shop")
        b.saveNotSent("Bank")
        b.handover()
        val held = assertNotNull(assertIs<EntryScreen.FirstRun>(b.app.snapshot.entry).heldAsOperator)
        assertEquals(2, held.unsentChanges)
        assertEquals(CopyKey.OPERATOR_HELD_ON_PHONE_NO_COPY_LOST_MANY, held.line.key)
        assertEquals("2", held.line.values.last(), "the number")
        assertEquals(CopyKey.OPERATOR_HELD_REMOVE_NO_COPY, held.removeLine.key)
    }
}
