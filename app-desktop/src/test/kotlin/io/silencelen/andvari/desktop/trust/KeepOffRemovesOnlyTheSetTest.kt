package io.silencelen.andvari.desktop.trust

import io.silencelen.andvari.core.app.content.ContentStores
import io.silencelen.andvari.core.app.content.KeptSwitch
import io.silencelen.andvari.core.app.content.SwitchAsk
import kotlinx.coroutines.runBlocking
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * Every path a switch removes is in the one may-delete set ([KeptSwitch.mayDelete]), on each road: the journey's
 * "Don't keep me signed in", "Remove it from this computer", the plain switch-off with the vault open, and the stopped
 * line's yes. And the set itself, by kind, for each ask. This class names the new symbols, so it cannot compile before
 * the change: it is the guard, not a red.
 */
class KeepOffRemovesOnlyTheSetTest {
    private val key = "0123456789abcdef0123456789abcdef"
    private val other = "fedcba9876543210fedcba9876543210"
    private fun rec(k: String, kind: String) = "kept-$k$kind"
    private val kinds = listOf(ContentStores.KEPT_SAVES, ContentStores.MOVES, ContentStores.FILES, ContentStores.RESTORES, ContentStores.OFFER_SENDS, ContentStores.OFFER_MARKS)
    private val all: Set<String> = (listOf(key, other).flatMap { k ->
        kinds.map { rec(k, it) } + listOf(rec(k, ContentStores.UNSHOWN_LINES), rec(k, ContentStores.UNSAVED), rec(k, ContentStores.APPLIED))
    } + listOf("vault-$key.db", "vault-$key.db-wal")).toSet()

    /** The removed paths' file names, each in [set]. */
    private fun assertInSet(removed: Set<String>, set: Set<String>, road: String) {
        removed.map { it.substringAfterLast('/') }.forEach { assertTrue(it in set, "$road: removed $it is not in the set $set") }
    }

    @Test
    fun theSetByKindForEachAsk() {
        val none = KeptSwitch.mayDelete(all, emptySet(), SwitchAsk.NONE, null, { true }, emptySet())
        assertEquals(emptySet(), none, "nothing read, nothing asked: every work record and the copy stay")
        val stopped = KeptSwitch.mayDelete(all, emptySet(), SwitchAsk.STOPPED_COPY, key, { true }, emptySet())
        assertEquals((kinds.map { rec(key, it) } + rec(key, ContentStores.APPLIED) + "vault-$key.db" + "vault-$key.db-wal").toSet(), stopped,
            "the stopped line's yes: the copy and its records, not the lines, the lock note or another account's")
        val every = KeptSwitch.mayDelete(all, emptySet(), SwitchAsk.EVERY_COPY, null, { true }, emptySet())
        assertEquals(stopped, every, "Remove it: every copy and the records of each copy's key; records with no copy here stay")
        val locked = KeptSwitch.mayDelete(all, emptySet(), SwitchAsk.LOCKED_WORK, key, { true }, emptySet())
        // The locked and the open line name the loss lines as "messages": their yes deletes the lines record too.
        assertEquals(stopped + rec(key, ContentStores.UNSHOWN_LINES), locked, "the locked yes: the account's work, its copy's queue and its loss lines")
        val open = KeptSwitch.mayDelete(all, emptySet(), SwitchAsk.OPEN_WORK, key, { true }, emptySet())
        assertEquals((kinds.map { rec(key, it) } + rec(key, ContentStores.UNSHOWN_LINES)).toSet(), open, "the open yes: the account's records and its loss lines, not its copy or applied saves")
        val read = KeptSwitch.mayDelete(all, setOf("vault-$key.db", rec(key, ContentStores.UNSHOWN_LINES)), SwitchAsk.NONE, null, { true }, emptySet())
        assertEquals(setOf("vault-$key.db", "vault-$key.db-wal", rec(key, ContentStores.UNSHOWN_LINES), rec(key, ContentStores.APPLIED)), read, "what was read goes, the copy with its journal and its applied saves")
        val idle = KeptSwitch.mayDelete(all, emptySet(), SwitchAsk.NONE, null, { false }, emptySet())
        assertEquals(setOf("vault-$key.db", "vault-$key.db-wal", rec(key, ContentStores.APPLIED)), idle, "a copy that holds no work goes, with its applied saves")
    }

    @Test
    fun inTheJourneyDontKeepMeSignedInRemovesOnlyTheSet() = runBlocking<Unit> {
        with(SparesRig) {
            val r = fresh("set-entry")
            r.copyAtRest()
            r.keepASave()
            r.sayALossLine()
            r.serverEndsThenSignInAgain()
            val before = r.work()
            r.dontKeepMeSignedIn()
            assertInSet(before - r.work(), r.home.switchDeletes, "journey")
        }
    }

    @Test
    fun withTheVaultOpenThePlainSwitchOffRemovesOnlyTheSetAndTheCarriedCopyIsInIt() = runBlocking<Unit> {
        with(SparesRig) {
            val r = fresh("set-open")
            r.copyAtRest()
            val name = r.copyName()
            val before = r.work()
            r.m.setKeepSignIn(false)
            r.m.onSnapshot(r.api.snapshot)
            assertTrue(name in r.home.switchDeletes, "the copy the open vault carried is in the set")
            assertInSet(before - r.work(), r.home.switchDeletes, "open")
            assertTrue(!File(r.home.cacheDir, name).exists(), "the carried copy is gone")
        }
    }

    @Test
    fun removeItRemovesOnlyTheSet() = runBlocking<Unit> {
        with(SparesRig) {
            val r = fresh("set-removeit")
            r.copyAtRest()
            r.keepASave()
            r.sayALossLine()
            val s = r.restartWithDamagedSettings()
            val before = s.work()
            s.m.answerKeepUnknown(false)
            assertInSet(before - s.work(), s.home.switchDeletes, "remove it")
            s.api.close()
        }
    }

    @Test
    fun theStoppedLinesYesRemovesOnlyTheSet() = runBlocking<Unit> {
        with(SparesRig) {
            val r = fresh("set-stopped")
            r.copyAtRest()
            r.keepASave()
            val (name, user) = assertNotNull(r.files.last)
            r.lock()
            r.markStopped(name, user)
            r.unlock()
            r.sayALossLine()
            val before = r.work()
            val k = assertNotNull(KeptSwitch.keyOf(name))
            val core = KeptSwitch.mayDelete(before.map { it.substringAfterLast('/') }.toSet(), emptySet(), SwitchAsk.STOPPED_COPY, k, { true }, emptySet())
            r.m.setKeepSignIn(false)
            r.m.onSnapshot(r.api.snapshot)
            r.m.keepOffConfirmed()?.join()
            r.m.onSnapshot(r.api.snapshot)
            assertInSet(before - r.work(), core + r.home.switchDeletes, "stopped yes")
        }
    }
}
