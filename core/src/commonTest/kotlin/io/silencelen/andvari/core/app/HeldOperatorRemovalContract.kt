package io.silencelen.andvari.core.app

import io.silencelen.andvari.core.app.engine.EngineVault
import io.silencelen.andvari.core.app.engine.RestoredStopRig
import io.silencelen.andvari.core.app.engine.RestoredStopRig.account
import io.silencelen.andvari.core.app.engine.RestoredStopRig.cacheName
import io.silencelen.andvari.core.app.engine.RestoredStopRig.copyAtRest
import io.silencelen.andvari.core.app.engine.RestoredStopRig.login
import io.silencelen.andvari.core.app.engine.RestoredStopRig.signInAgain
import io.silencelen.andvari.core.app.fake.FakeAppApi
import io.silencelen.andvari.core.app.fake.FakeScene
import io.silencelen.andvari.core.app.fake.FakeScenes
import io.silencelen.andvari.core.app.content.FakeVaultContent
import io.silencelen.andvari.core.client.InMemoryVaultCache
import io.silencelen.andvari.core.client.items.ItemStore
import io.silencelen.andvari.core.crypto.Bytes
import io.silencelen.andvari.core.crypto.createCryptoProvider
import io.silencelen.andvari.core.model.wire.WireRoute
import io.silencelen.andvari.core.trust.CardFields
import io.silencelen.andvari.core.trust.InstanceCard
import io.silencelen.andvari.core.trust.SignedFrame
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The removal of an account a phone holds as its server's operator (decided on 16 November 2026: the phone stops using it,
 * and the person removes it), where its copy at rest stopped at a jump of the server's change counter: the confirmation
 * says that the removal deletes this phone's copy, so the stopped copy goes with it, and a sign-in of the same account
 * afterwards finds no copy. A copy that is not stopped goes as before. Where the copy's file cannot be deleted, the removal
 * does not answer as if it were gone: it answers FAILED, and the card stays on show for another try. Run against the
 * engine and against the stand-in engine the screens' tests run on; the cases read only what the app interface hands a
 * screen.
 */
abstract class HeldOperatorRemovalContract {
    protected abstract class Bed {
        abstract val app: AppApi

        /** The next deletions of a copy's file fail where [fails]. */
        abstract fun deletionFails(fails: Boolean)

        /** The same account signs in again on this phone: whether that sign-in finds a stopped copy of it. */
        abstract suspend fun stoppedCopyFoundAtSignIn(): Boolean
    }

    /** A phone whose account, its copy at rest holding "Bank", is held as its server's operator; its copy stopped where [stopped]. */
    protected abstract suspend fun held(stopped: Boolean): Bed

    protected fun Bed.card(): HeldOperatorAccount? = assertIs<EntryScreen.FirstRun>(app.snapshot.entry, "on ${app.snapshot.entry}").heldAsOperator

    /** The stopped copy goes with the removal: DONE, the card goes, and the next sign-in finds no stopped copy. */
    @Test fun theRemovalOfAHeldAccountDeletesItsStoppedCopy() = runBlocking<Unit> {
        val b = held(stopped = true)
        val card = assertNotNull(b.card(), "the account is held")
        assertNotEquals(CopyKey.OPERATOR_HELD_REMOVE_NO_COPY, card.removeLine.key, "the confirmation says the copy is deleted")
        assertEquals(PlainResult.DONE, b.app.entry.removeHeldOperatorAccount(card))
        assertNull(b.card(), "the card goes")
        assertFalse(b.stoppedCopyFoundAtSignIn(), "no stopped copy comes back")
    }

    /** The twin: a copy that is not stopped is removed as before. */
    @Test fun theRemovalOfAHeldAccountWhoseCopyIsNotStoppedIsAsBefore() = runBlocking<Unit> {
        val b = held(stopped = false)
        val card = assertNotNull(b.card())
        assertEquals(PlainResult.DONE, b.app.entry.removeHeldOperatorAccount(card))
        assertNull(b.card())
        assertFalse(b.stoppedCopyFoundAtSignIn())
    }

    /** The twin: where the stopped copy's file cannot be deleted, the removal says so, and the card stays for another try. */
    @Test fun aStoppedCopyWhoseFileCannotBeDeletedIsNotRemovedAsIfItWereGone() = runBlocking<Unit> {
        val b = held(stopped = true)
        val card = assertNotNull(b.card())
        b.deletionFails(true)
        assertEquals(PlainResult.FAILED, b.app.entry.removeHeldOperatorAccount(card))
        val still = assertNotNull(b.card(), "the card stays")
        assertEquals(card.email, still.email)
        assertEquals(card.removeLine.key, still.removeLine.key, "it says what it said")
        b.deletionFails(false)
        assertEquals(PlainResult.DONE, b.app.entry.removeHeldOperatorAccount(still), "the next try, once the file can be deleted")
        assertNull(b.card())
    }
}

/** [HeldOperatorRemovalContract] on the engine, over [RestoredStopRig] (a phone with cache files). */
class HeldOperatorRemovalOnEngineTest : HeldOperatorRemovalContract() {
    private val crypto = createCryptoProvider()

    private class EngineBed(val e: RestoredStopRig.Env, val name: String, val origin: String, val userId: String) : Bed() {
        override val app: AppApi get() = e.app
        override fun deletionFails(fails: Boolean) {
            e.files.failDelete = fails
        }

        // The server's card still names the account as its operator, so the sign-in itself is refused on a phone: what it
        // would find is the copy at rest, read underneath, and the stop the engine knows of it.
        override suspend fun stoppedCopyFoundAtSignIn(): Boolean {
            runCatching { e.signInAgain() }
            return file()?.clientState(ItemStore.RESTORED_STOP) != null || e.app.copyStopped(origin, userId)
        }

        /** The held account's copy as it lies at rest now; null once its file is gone. */
        fun file() = e.files.caches[name]
    }

    /** A newer card that names [userId] as the operator (or the instance's first operator where null), checked by this phone. */
    private suspend fun RestoredStopRig.Env.cardNames(userId: String?, signing: ByteArray?) {
        val s = instance
        s.cards += InstanceCard.sign(
            crypto, s.operatorSign,
            CardFields(s.instanceId, s.cards.size.toLong(), SignedFrame.hash(crypto, s.cards.last()), s.origin, "Home", s.kind,
                userId ?: "99999999-9999-4999-8999-999999999999", Bytes.toB64(signing ?: s.operatorSign.publicKey), s.recoveryFp,
                s.now - 10_000 + s.cards.size * 1_000L),
        )
        app.instancePart.refresh()
    }

    private suspend fun bed(stopped: Boolean): EngineBed {
        val e = RestoredStopRig.env(crypto)
        e.copyAtRest()
        val (o, u) = e.account()
        val signing = assertNotNull(e.app.keeper.established).account.signing.publicKey
        val name = e.cacheName()
        if (stopped) {
            // The course: the card is checked while a pull is held, and that pull meets the jump.
            val c = assertNotNull(e.app.content)
            e.server.rev += RestoredStopRig.JUMP
            e.server.lastJumpRev = e.server.rev
            e.server.during[WireRoute.SYNC] = { withTimeout(10_000) { e.cardNames(u, signing) } }
            runCatching { c.syncQuietly() }
            assertNotNull(e.files.caches[name]?.clientState(ItemStore.RESTORED_STOP), "PRE: the copy at rest is stopped and marked")
        } else {
            e.cardNames(u, signing)
            assertNull(e.files.caches[name]?.clientState(ItemStore.RESTORED_STOP), "PRE: not stopped")
        }
        assertNotNull(e.files.caches[name], "PRE: the copy is at rest")
        return EngineBed(e, name, o, u)
    }

    override suspend fun held(stopped: Boolean): Bed = bed(stopped)

    /**
     * The course on the engine, looked at underneath: the copy's file and its mark are gone after DONE, the removal sends
     * nothing, another account's copy on the phone stays, and the sign-in afterwards opens no stopped copy.
     */
    @Test fun theStoppedCopysFileAndMarkGoAndNothingElse() = runBlocking<Unit> {
        val b = bed(stopped = true)
        val e = b.e
        // Another account's copy at rest on this phone.
        val other = "88888888-8888-4888-8888-888888888888"
        val otherName = EngineVault.cacheName(e.app, b.origin, other)
        e.files.caches[otherName] = InMemoryVaultCache()
        e.app.noteHeld(b.origin, other)
        e.server.seen.clear()
        val card = assertNotNull(b.card())
        assertEquals(PlainResult.DONE, e.app.entry.removeHeldOperatorAccount(card))
        assertTrue(e.server.seen.isEmpty(), "the removal sends nothing: ${e.server.seen}")
        assertNull(b.file(), "the stopped copy's file is gone, and its mark with it")
        assertTrue(b.name in e.files.deleted)
        assertFalse(e.app.copyStopped(b.origin, b.userId), "nothing of its stop is kept")
        assertTrue((b.origin to b.userId) !in e.app.heldCopies(), "it is not held")
        assertNotNull(e.files.caches[otherName], "another account's copy stays")
        assertTrue((b.origin to other) in e.app.heldCopies(), "and stays held")
        assertFalse(b.stoppedCopyFoundAtSignIn(), "a sign-in afterwards finds no stopped copy")
    }

    /** Where the file cannot be deleted: the copy and its mark stay at rest, held, and nothing is sent. */
    @Test fun aFileThatCannotBeDeletedKeepsTheCopyItsMarkAndTheCard() = runBlocking<Unit> {
        val b = bed(stopped = true)
        val e = b.e
        e.server.seen.clear()
        b.deletionFails(true)
        assertEquals(PlainResult.FAILED, e.app.entry.removeHeldOperatorAccount(assertNotNull(b.card())))
        assertTrue(e.server.seen.isEmpty(), "nothing is sent: ${e.server.seen}")
        assertNotNull(b.file()?.clientState(ItemStore.RESTORED_STOP), "the copy stays at rest with its mark")
        assertTrue((b.origin to b.userId) in e.app.heldCopies(), "and stays held")
        assertTrue(e.app.copyStopped(b.origin, b.userId), "its stop is still known")
        assertNotNull(b.card(), "the card stays")
    }

    /** A copy that is not stopped and whose file cannot be deleted: FAILED, the copy stays at rest, held, and the card stays. */
    @Test fun aFileNotStoppedThatCannotBeDeletedKeepsTheCopyAndTheCard() = runBlocking<Unit> {
        val b = bed(stopped = false)
        val e = b.e
        e.server.seen.clear()
        b.deletionFails(true)
        val card = assertNotNull(b.card())
        assertEquals(PlainResult.FAILED, e.app.entry.removeHeldOperatorAccount(card))
        assertTrue(e.server.seen.isEmpty(), "nothing is sent: ${e.server.seen}")
        assertNotNull(b.file(), "the copy stays at rest")
        assertTrue((b.origin to b.userId) in e.app.heldCopies(), "and stays held")
        val still = assertNotNull(b.card(), "the card stays")
        assertEquals(card.removeLine.key, still.removeLine.key)
        b.deletionFails(false)
        assertEquals(PlainResult.DONE, e.app.entry.removeHeldOperatorAccount(still))
        assertNull(b.file())
    }

    /**
     * FAILED, then the app starts again: the card is back with the same count of what was not sent, and a second try
     * answers DONE once the file can be deleted.
     */
    @Test fun aFailedRemovalThenARestartShowsTheSameCardAndTheNextTryIsDone() = runBlocking<Unit> {
        val e = RestoredStopRig.env(crypto)
        e.copyAtRest()
        val (o, u) = e.account()
        val signing = assertNotNull(e.app.keeper.established).account.signing.publicKey
        val name = e.cacheName()
        e.server.down = true
        withTimeout(30_000) { runCatching { assertNotNull(e.app.content).saveLogin(null, login("Shop"), null) } }
        e.server.down = false
        e.cardNames(u, signing)
        val b = EngineBed(e, name, o, u)
        val card = assertNotNull(b.card(), "the account is held")
        assertEquals(1, card.unsentChanges, "PRE: one change waits")
        b.deletionFails(true)
        assertEquals(PlainResult.FAILED, e.app.entry.removeHeldOperatorAccount(card))
        val again = EngineBed(RestoredStopRig.env(crypto, from = e), name, o, u)
        val back = assertNotNull(again.card(), "the card is back after the restart")
        assertEquals(card.email, back.email)
        assertEquals(1, back.unsentChanges, "with the same count")
        assertEquals(card.removeLine.key, back.removeLine.key)
        assertEquals(card.removeLine.values, back.removeLine.values)
        assertNotNull(again.file(), "the copy is still at rest")
        again.deletionFails(false)
        assertEquals(PlainResult.DONE, again.e.app.entry.removeHeldOperatorAccount(back))
        assertNull(again.card())
        assertNull(again.file())
    }
}

/** [HeldOperatorRemovalContract] on the stand-in engine ([FakeAppApi]), as the screens' tests drive it. */
class HeldOperatorRemovalOnFakeTest : HeldOperatorRemovalContract() {
    override suspend fun held(stopped: Boolean): Bed {
        val f: FakeAppApi = FakeScenes.at(FakeScene.VAULTS)
        assertNotNull(f.fakeContent).seedLogin(FakeVaultContent.PERSONAL_VAULT_ID, "Bank", "me", "pw-Bank", "https://Bank.test")
        if (stopped) f.script.jumpStopsTheCopy()
        val account = assertNotNull(f.session).account
        f.script.handoverMadeThisAccountTheOperator()
        return object : Bed() {
            override val app: AppApi get() = f
            override fun deletionFails(fails: Boolean) {
                f.script.undeletableCopyAtRest = fails
            }
            override suspend fun stoppedCopyFoundAtSignIn(): Boolean {
                f.script.signedInAs(account)
                assertEquals(AppPhase.UNLOCKED, f.snapshot.phase)
                return assertNotNull(f.snapshot.account).restoredStop.isNotEmpty()
            }
        }
    }

    /** After the hold the stand-in keeps the stopped copy, as the engine keeps it at rest, until the removal. */
    @Test fun theStoppedCopyIsKeptAfterTheHoldUntilTheRemoval() = runBlocking<Unit> {
        val f: FakeAppApi = FakeScenes.at(FakeScene.VAULTS)
        assertNotNull(f.fakeContent).seedLogin(FakeVaultContent.PERSONAL_VAULT_ID, "Bank", "me", "pw-Bank", "https://Bank.test")
        f.script.jumpStopsTheCopy()
        f.script.handoverMadeThisAccountTheOperator()
        assertTrue(f.keptCopyStoppedAtJump(), "the stopped copy is kept after the hold")
        val card = assertNotNull(assertIs<EntryScreen.FirstRun>(f.snapshot.entry, "on ${f.snapshot.entry}").heldAsOperator)
        assertEquals(PlainResult.DONE, f.entry.removeHeldOperatorAccount(card))
        assertFalse(f.keptCopyStoppedAtJump(), "and goes with the removal")
    }
}
