package io.silencelen.andvari.core.app.engine

import io.silencelen.andvari.core.app.ActionResult
import io.silencelen.andvari.core.app.AppPhase
import io.silencelen.andvari.core.app.InMemoryBlobs
import io.silencelen.andvari.core.app.InMemoryFillSnapshots
import io.silencelen.andvari.core.app.PlainResult
import io.silencelen.andvari.core.app.engine.RestoredStopRig.account
import io.silencelen.andvari.core.app.engine.RestoredStopRig.cacheName
import io.silencelen.andvari.core.app.engine.RestoredStopRig.copyAtRest
import io.silencelen.andvari.core.app.engine.RestoredStopRig.login
import io.silencelen.andvari.core.app.engine.RestoredStopRig.unlock
import io.silencelen.andvari.core.client.items.ItemCacheNames
import io.silencelen.andvari.core.crypto.createCryptoProvider
import io.silencelen.andvari.core.model.Mutation
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * An opening while the platform's consent to keep a copy at rest is off, over the account's own copy at rest left from
 * before with no queue carried into it. A copy that holds changes never sent gives them to the opening in memory, in
 * order, and only then goes; one that cannot be read stays as it is, and the opening goes on in memory beside it. A copy
 * with nothing waiting goes as before. A vault open in memory beside such a copy counts what waits in it before an end
 * that deletes it.
 */
class EngineConsentOffKeepsUnsentCopyTest {
    private val crypto = createCryptoProvider()

    /** A copy at rest with [changes] queued in it, locked, the app ended; started again with the consent off. */
    private fun restartedOff(changes: Int): Pair<RestoredStopRig.Env, String> = runBlocking {
        val before = RestoredStopRig.env(crypto)
        before.copyAtRest()
        val vaultId = before.server.items.first().vaultId
        val name = before.cacheName()
        before.app.lock()
        val cache = assertNotNull(before.files.caches[name])
        repeat(changes) { n -> cache.enqueue(Mutation("m-left-$n", "delete", "aaaaaaaa-aaaa-4aaa-8aaa-aaaaaaaaaaa$n", vaultId, 3)) }
        before.app.close()
        before.consent.on = false
        val e = RestoredStopRig.env(crypto, from = before)
        assertEquals(AppPhase.LOCKED, e.app.snapshot.phase)
        e.server.pushedIds.clear()
        e to name
    }

    /** The changes of the copy left from before that reached the server, in order, each time one came. */
    private fun RestoredStopRig.Env.leftPushed(): List<String> = server.pushedIds.filter { it.startsWith("m-left-") }

    /** The changes of the copy left from before that the server took, each once, in the order it took them. */
    private fun RestoredStopRig.Env.leftTaken(): List<String> = server.takenIds.filter { it.startsWith("m-left-") }

    @Test fun aCopyWithChangesNotSentGivesThemToItsOwnAccountsOpeningAndThenGoes() = runBlocking<Unit> {
        val (e, name) = restartedOff(2)
        e.server.down = true
        e.unlock()
        assertFalse(assertNotNull(e.app.vault).keptAtRest, "the opening is in memory")
        assertEquals(listOf("m-left-0", "m-left-1"), assertNotNull(e.app.vault).queued().pending.map { it.mutationId }, "its changes, in order")
        assertFalse(name in e.files.deleted, "the copy stays while they are not sent")
        e.server.down = false
        assertEquals(ActionResult.Ok, assertNotNull(e.app.content).syncQuietly())
        assertEquals(ActionResult.Ok, assertNotNull(e.app.content).syncQuietly())
        assertEquals(listOf("m-left-0", "m-left-1"), e.leftPushed(), "both changes reach the server once, in order")
        assertTrue(name in e.files.deleted, "then the copy goes")
        assertNull(e.files.caches[name], "nothing of it is left")
    }

    /** The app ends after the server took the changes and before the copy lost them: the next opening sends them under their ids. */
    @Test fun anEndAfterTheSendAndBeforeTheCopyGoesTakesNothingTwice() = runBlocking<Unit> {
        val (e, name) = restartedOff(2)
        e.server.down = true
        e.unlock()
        // The end of the app falls between the server's answer and the copy's change: neither is written.
        e.files.openFails = true
        e.files.failDelete = true
        e.server.down = false
        assertEquals(ActionResult.Ok, assertNotNull(e.app.content).syncQuietly())
        assertEquals(listOf("m-left-0", "m-left-1"), e.leftTaken(), "the server took both")
        e.app.close()
        e.files.openFails = false
        e.files.failDelete = false
        assertEquals(2, assertNotNull(e.files.caches[name]).pending().size, "bed: the copy still holds both")
        val again = RestoredStopRig.env(crypto, from = e)
        again.unlock()
        assertEquals(ActionResult.Ok, assertNotNull(again.app.content).syncQuietly())
        assertEquals(ActionResult.Ok, assertNotNull(again.app.content).syncQuietly())
        assertEquals(listOf("m-left-0", "m-left-1"), again.leftTaken(), "the server holds each change once")
        assertTrue(name in again.files.deleted, "and the copy goes")
    }

    /** The app ends after the opening took the changes and before they were sent: the copy still holds them. */
    @Test fun anEndBeforeTheSendLosesNothing() = runBlocking<Unit> {
        val (e, name) = restartedOff(2)
        e.server.down = true
        e.unlock()
        e.app.close()
        e.server.down = false
        assertEquals(2, assertNotNull(e.files.caches[name]).pending().size, "the copy still holds both")
        val again = RestoredStopRig.env(crypto, from = e)
        again.unlock()
        assertEquals(ActionResult.Ok, assertNotNull(again.app.content).syncQuietly())
        assertEquals(listOf("m-left-0", "m-left-1"), again.leftPushed(), "each is sent once, in order")
        assertTrue(name in again.files.deleted, "and the copy goes")
    }

    @Test fun aCopyThatCannotBeReadStaysAndTheOpeningGoesOnInMemory() = runBlocking<Unit> {
        val (e, name) = restartedOff(2)
        e.files.openFails = true
        e.unlock()
        assertFalse(assertNotNull(e.app.vault).keptAtRest, "the opening is in memory")
        e.files.openFails = false
        assertFalse(name in e.files.deleted, "the copy is not deleted")
        assertEquals(2, assertNotNull(e.files.caches[name]).pending().size, "with its changes")
        assertEquals(ActionResult.Ok, assertNotNull(e.app.content).syncQuietly())
        assertEquals(emptyList(), e.leftPushed(), "none of them is sent from here")
    }

    @Test fun aCopyThatCannotBeDeletedLosesEachChangeAsItIsSentAndNoneIsSentTwice() = runBlocking<Unit> {
        val (e, name) = restartedOff(2)
        e.files.failDelete = true
        e.unlock()
        assertEquals(ActionResult.Ok, assertNotNull(e.app.content).syncQuietly())
        assertEquals(listOf("m-left-0", "m-left-1"), e.leftPushed(), "both are sent")
        assertEquals(0, assertNotNull(e.files.caches[name], "the copy that could not be deleted stays").pending().size, "without them")
        e.files.failDelete = false
        e.app.lock()
        e.unlock()
        assertTrue(name in e.files.deleted, "the next opening finds nothing to take and the copy goes")
        assertEquals(ActionResult.Ok, assertNotNull(e.app.content).syncQuietly())
        assertEquals(listOf("m-left-0", "m-left-1"), e.leftPushed(), "none is sent again")
    }

    @Test fun aCopyWithNothingWaitingGoesAtAnOpeningWithTheConsentOff() = runBlocking<Unit> {
        val (e, name) = restartedOff(0)
        e.unlock()
        assertTrue(name in e.files.deleted, "the copy goes as before")
    }

    /** Open in memory beside the account's own copy at rest that holds one change not sent (its carry failed). */
    private fun besideCopy(): Pair<RestoredStopRig.Env, String> = runBlocking {
        val (e, name) = restartedOff(1)
        e.files.openFails = true
        e.unlock()
        e.files.openFails = false
        assertFalse(assertNotNull(e.app.vault).keptAtRest, "bed: in memory")
        assertEquals(1, assertNotNull(e.files.caches[name]).pending().size, "bed: the copy beside it holds one change")
        e to name
    }

    @Test fun theSignOutCountsTheChangeInTheCopyBesideAndAsks() = runBlocking<Unit> {
        val (e, name) = besideCopy()
        val check = assertNotNull(e.app.signOutCheck())
        assertEquals(1, check.unsentChanges, "the copy's change is counted")
        assertEquals(PlainResult.UNSENT_NOT_CONFIRMED, e.app.signOut())
        assertFalse(name in e.files.deleted, "not confirmed: the copy stays")
        assertEquals(PlainResult.DONE, e.app.signOutConfirmed(assertNotNull(e.app.signOutCheck())))
        assertTrue(name in e.files.deleted, "confirmed: the copy goes")
    }

    @Test fun theSignOutCannotTellWhereTheCopyBesideCannotBeRead() = runBlocking<Unit> {
        val (e, name) = besideCopy()
        e.files.openFails = true
        val check = assertNotNull(e.app.signOutCheck())
        assertNull(check.unsentChanges, "cannot tell, never none")
        assertEquals(PlainResult.UNSENT_NOT_CONFIRMED, e.app.signOut())
        assertFalse(name in e.files.deleted, "not confirmed: the copy stays")
        assertEquals(PlainResult.DONE, e.app.signOutConfirmed(assertNotNull(e.app.signOutCheck())))
        assertTrue(name in e.files.deleted, "confirmed: the copy goes")
    }

    @Test fun forgettingTheServerCountsTheChangeInTheCopyBesideAndAsks() = runBlocking<Unit> {
        val (e, name) = besideCopy()
        val card = assertNotNull(e.app.snapshot.instance, "the server's card")
        val check = assertNotNull(e.app.instance.forgetServerCheck(card))
        assertEquals(1, check.unsentChanges, "the copy's change is counted")
        assertEquals(PlainResult.UNSENT_NOT_CONFIRMED, e.app.instance.forgetServer(card))
        assertFalse(name in e.files.deleted, "not confirmed: the copy stays")
        assertEquals(PlainResult.DONE, e.app.instance.forgetServerConfirmed(assertNotNull(e.app.instance.forgetServerCheck(card))))
        assertTrue(name in e.files.deleted, "confirmed: the copy goes")
    }

    /**
     * As [restartedOff], with a save kept to finish as well (its file got no answer): its records lie at rest where the
     * run does not read them, as the platform keeps them with its consent off.
     */
    private fun restartedOffWithKeptSave(changes: Int): Triple<RestoredStopRig.Env, String, String> = runBlocking {
        val before = RestoredStopRig.env(crypto).also { it.server.fileMaxBytes = 1_000_000 }
        before.copyAtRest()
        val c = assertNotNull(before.app.content)
        val id = c.state.items.single { it.name == "Bank" }.itemId
        c.openAttachmentDraft(id)
        assertEquals(ActionResult.Ok, c.addAttachment("a.txt", "bytes of a".encodeToByteArray()))
        assertIs<ActionResult.Failed>(c.saveLogin(id, login("Bank"), null))
        assertEquals(1, c.keptSavesWaiting(), "bed: a save kept to finish")
        val vaultId = before.server.items.first().vaultId
        val name = before.cacheName()
        val prefix = before.account().let { (o, u) -> ItemCacheNames.keptPrefix(crypto, o, u) }
        before.app.lock()
        val cache = assertNotNull(before.files.caches[name])
        repeat(changes) { n -> cache.enqueue(Mutation("m-left-$n", "delete", "aaaaaaaa-aaaa-4aaa-8aaa-aaaaaaaaaaa$n", vaultId, 3)) }
        before.app.close()
        before.consent.on = false
        before.records.setAside(prefix)
        assertTrue(before.records.unreadAtRest(prefix), "bed: the kept records lie at rest, unread")
        val e = RestoredStopRig.env(crypto, from = before)
        e.server.pushedIds.clear()
        Triple(e, name, prefix)
    }

    @Test fun theOwnAccountsKeptRecordsComeIntoTheOpeningBeforeTheCopyGoes() = runBlocking<Unit> {
        val (e, name, prefix) = restartedOffWithKeptSave(1)
        var copyThereAtCarry: Boolean? = null
        e.records.onCarry = { copyThereAtCarry = name !in e.files.deleted && e.files.caches[name] != null }
        e.server.down = true
        e.unlock()
        assertEquals(true, copyThereAtCarry, "the records are carried while the copy is still there")
        assertFalse(e.records.unreadAtRest(prefix), "nothing of them is left at rest unread")
        assertEquals(1, assertNotNull(e.app.content).keptSavesWaiting(), "the kept save is the opening's")
        assertFalse(name in e.files.deleted, "the copy stays while its change is not sent")
        e.server.down = false
        assertEquals(ActionResult.Ok, assertNotNull(e.app.content).syncQuietly())
        assertEquals(ActionResult.Ok, assertNotNull(e.app.content).syncQuietly())
        assertEquals(listOf("m-left-0"), e.leftPushed(), "its change is sent once")
        assertFalse(name in e.files.deleted, "the copy stays while the kept save is not done")
        // A kept save is finished after an unlock's first sync.
        e.server.filesAnswer = true
        e.app.lock()
        e.unlock()
        assertEquals(ActionResult.Ok, assertNotNull(e.app.content).syncQuietly())
        assertEquals(0, assertNotNull(e.app.content).keptSavesWaiting(), "the kept save is done")
        assertTrue(name in e.files.deleted, "then the copy goes")
    }

    /** Cases (1) and (4) through the engine: the copy stays beside the kept records until the last is done, then goes. */
    @Test fun theOwnAccountsKeptRecordsComeIntoTheOpeningWhereNothingIsQueued() = runBlocking<Unit> {
        val (e, name, prefix) = restartedOffWithKeptSave(0)
        var copyThereAtCarry: Boolean? = null
        e.records.onCarry = { copyThereAtCarry = name !in e.files.deleted }
        e.unlock()
        assertEquals(true, copyThereAtCarry, "the records are carried before the copy goes")
        assertFalse(e.records.unreadAtRest(prefix), "nothing of them is left at rest unread")
        assertEquals(1, assertNotNull(e.app.content).keptSavesWaiting(), "the kept save is the opening's")
        assertFalse(name in e.files.deleted, "the copy stays beside the kept save until it is done")
        assertTrue(e.records.heldAtRest(prefix), "and so does the record")
        e.server.filesAnswer = true
        e.app.lock()
        e.unlock()
        assertEquals(ActionResult.Ok, assertNotNull(e.app.content).syncQuietly())
        assertEquals(0, assertNotNull(e.app.content).keptSavesWaiting(), "the kept save is done")
        assertFalse(e.records.heldAtRest(prefix), "its record and file are gone")
        assertTrue(name in e.files.deleted, "then the copy goes")
    }

    /**
     * Case (2) through the engine: the kept save landed and a newer edit followed, but the app ended before its record
     * left rest. The next opening takes the record again and does not save it a second time: the server's item names
     * every new file of it ([landed], the store's own rule), so it is done, and the newer edit stays.
     */
    @Test fun aKeptSaveThatLandedBeforeAnEndOfTheAppIsNotSavedAgain() = runBlocking<Unit> {
        val before = RestoredStopRig.env(crypto).also { it.server.fileMaxBytes = 1_000_000 }
        before.copyAtRest()
        val c = assertNotNull(before.app.content)
        val id = c.state.items.single { it.name == "Bank" }.itemId
        c.openAttachmentDraft(id)
        assertEquals(ActionResult.Ok, c.addAttachment("a.txt", "bytes of a".encodeToByteArray()))
        assertIs<ActionResult.Failed>(c.saveLogin(id, login("Bank"), null))
        val prefix = before.account().let { (o, u) -> ItemCacheNames.keptPrefix(crypto, o, u) }
        val left = before.records.records.filterKeys { it.startsWith(prefix) }.mapValues { it.value.read() }
        val leftFiles = before.records.blobs.filterKeys { it.startsWith(prefix) }.mapValues { (_, b) -> b.ids().associateWith { b.get(it)!! } }
        before.server.filesAnswer = true
        before.app.lock()
        before.unlock()
        val c2 = assertNotNull(before.app.content)
        assertEquals(ActionResult.Ok, c2.syncQuietly())
        assertEquals(0, c2.keptSavesWaiting(), "bed: the kept save landed")
        assertEquals(ActionResult.Ok, c2.saveLogin(id, login("Bank2"), null))
        assertEquals(ActionResult.Ok, c2.syncQuietly())
        before.app.lock()
        before.app.close()
        // Its record as the end of the app left it: still at rest, naming the save.
        left.forEach { (n, b) -> if (b != null) before.records.records.getOrPut(n) { InMemoryFillSnapshots() }.write(b) }
        leftFiles.forEach { (n, m) -> m.forEach { (fid, b) -> before.records.blobs.getOrPut(n) { InMemoryBlobs() }.put(fid, b) } }
        before.consent.on = false
        before.records.setAside(prefix)
        val e = RestoredStopRig.env(crypto, from = before)
        e.server.pushedIds.clear()
        e.unlock()
        assertEquals(ActionResult.Ok, assertNotNull(e.app.content).syncQuietly())
        assertEquals(0, assertNotNull(e.app.content).keptSavesWaiting(), "the record is done")
        assertEquals(emptyList(), e.server.pushedIds, "nothing is saved a second time")
        assertEquals(listOf("Bank2"), assertNotNull(e.app.content).state.items.map { it.name }, "the newer edit stays")
    }

    @Test fun recordsThatCannotBeCarriedKeepTheCopyAsItIsAndTheSignOutCannotTell() = runBlocking<Unit> {
        val (e, name, prefix) = restartedOffWithKeptSave(1)
        e.records.carryFails = true
        e.server.down = true
        e.unlock()
        e.server.down = false
        assertEquals(ActionResult.Ok, assertNotNull(e.app.content).syncQuietly())
        assertTrue(e.records.unreadAtRest(prefix), "the records stay at rest")
        assertFalse(name in e.files.deleted, "the copy stays")
        assertEquals(1, assertNotNull(e.files.caches[name]).pending().size, "with its change")
        assertEquals(emptyList(), e.leftPushed(), "which is not sent from here")
        assertNull(assertNotNull(e.app.signOutCheck()).unsentChanges, "the sign-out cannot tell, never none")
        assertEquals(PlainResult.UNSENT_NOT_CONFIRMED, e.app.signOut())
        assertFalse(name in e.files.deleted, "not confirmed: the copy stays")
    }

    @Test fun theSignOutCountsTheKeptSaveTheOpeningTookAndAsks() = runBlocking<Unit> {
        val (e, name, _) = restartedOffWithKeptSave(0)
        e.unlock()
        val check = assertNotNull(e.app.signOutCheck())
        assertEquals(1, check.unsentChanges, "the kept save is counted")
        assertEquals(PlainResult.UNSENT_NOT_CONFIRMED, e.app.signOut())
        assertEquals(1, assertNotNull(e.app.content).keptSavesWaiting(), "not confirmed: the save is still kept")
        assertFalse(name in e.files.deleted, "the copy stays beside the kept save, which is not done")
    }
}
