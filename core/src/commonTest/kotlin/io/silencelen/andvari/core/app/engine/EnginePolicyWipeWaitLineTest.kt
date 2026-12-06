package io.silencelen.andvari.core.app.engine

import io.silencelen.andvari.core.app.ActionResult
import io.silencelen.andvari.core.app.AppPhase
import io.silencelen.andvari.core.app.CopyKey
import io.silencelen.andvari.core.app.VaultUnlockResult
import io.silencelen.andvari.core.app.engine.RestoredStopRig.Env
import io.silencelen.andvari.core.app.engine.RestoredStopRig.STRONG
import io.silencelen.andvari.core.app.engine.RestoredStopRig.account
import io.silencelen.andvari.core.app.engine.RestoredStopRig.cacheName
import io.silencelen.andvari.core.app.engine.RestoredStopRig.copyAtRest
import io.silencelen.andvari.core.app.engine.RestoredStopRig.login
import io.silencelen.andvari.core.client.net.NoAnswerKind
import io.silencelen.andvari.core.client.net.WireResult
import io.silencelen.andvari.core.client.session.KeptPolicies
import io.silencelen.andvari.core.client.session.PolicyWipeMarks
import io.silencelen.andvari.core.crypto.createCryptoProvider
import io.silencelen.andvari.core.model.wire.WireRoute
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * While a rule against copies owes the removal of this device's copy, the vault's line and the refusal of a change say
 * why the removal waits, each in its own words:
 * - its run is under way: it is being removed, in a moment;
 * - its one try is held until the server's card verifies: nothing is removed until then, however long;
 * - the run could not finish checking with the server: it is tried again at the next opening.
 * A held removal whose card then verifies says the run's line while its one try is made, and no line once the copy is
 * gone; a device offline and then online goes the same way.
 *
 * The keys are looked up by name, so that these cases run against an engine that does not have them yet.
 *
 * The bed: a copy at rest with "Bank" synced and "Shop" waiting.
 */
class EnginePolicyWipeWaitLineTest {
    private val crypto = createCryptoProvider()

    private val noAnswer = WireResult.NoAnswer(NoAnswerKind.TRANSPORT)

    private val heldLine =
        "Your server's rules say this device can't keep a copy of your vault, but andvari couldn't confirm this server is genuine, so it hasn't removed the copy. You can read and copy what's here but can't change it; once the server's confirmed, if its rules still say so, andvari sends what's waiting here, removes the copy and tells you what happened to changes that hadn't synced."

    private val uncheckedLine =
        "Your server's rules say this device can't keep a copy of your vault, but andvari couldn't finish checking with the server, so it hasn't removed the copy yet. You can read and copy what's here but can't change it, and andvari tries again the next time you open your vault."

    private val heldRefusal =
        "This change wasn't made: your server's rules say this device can't keep a copy of your vault, but andvari couldn't confirm this server is genuine, so the copy stays here, closed for changes. You can still read and copy what's here."

    private val uncheckedRefusal =
        "This change wasn't made: your server's rules say this device can't keep a copy of your vault, but andvari couldn't finish checking with the server, so the copy stays here, closed for changes. You can still read and copy what's here."

    private fun key(name: String): CopyKey? = CopyKey.entries.firstOrNull { it.name == name }

    @Test fun eachWaitHasItsOwnKeyWithItsWordsByteForByte() {
        assertEquals(heldLine, key("POLICY_COPY_REMOVAL_HELD")?.english, "the held line")
        assertEquals(uncheckedLine, key("POLICY_COPY_REMOVAL_UNCHECKED")?.english, "the unchecked line")
        assertEquals(heldRefusal, key("SAVE_COPY_REMOVAL_HELD")?.english, "the held refusal")
        assertEquals(uncheckedRefusal, key("SAVE_COPY_REMOVAL_UNCHECKED")?.english, "the unchecked refusal")
        for (k in listOf("POLICY_COPY_REMOVAL_HELD", "POLICY_COPY_REMOVAL_UNCHECKED", "SAVE_COPY_REMOVAL_HELD", "SAVE_COPY_REMOVAL_UNCHECKED")) {
            assertFalse(key(k)?.awaitingOwner ?: true, "$k carries words, not a placeholder")
        }
    }

    private suspend fun shopWaiting(): Env {
        val e = RestoredStopRig.env(crypto)
        e.copyAtRest()
        e.server.down = true
        assertEquals(ActionResult.Ok, assertNotNull(e.app.content).saveLogin(null, login("Shop"), null))
        assertEquals(1, e.server.items.size, "Bank reached the server")
        return e
    }

    private fun Env.describe(how: String): String {
        val (o, u) = account()
        val n = app.snapshot.policyWipe
        return "$how: seen ${server.seen}, deleted ${files.deleted}, mark ${PolicyWipeMarks(state).mark(o, u)?.count?.let { "counted" } ?: "uncounted or none"}, " +
            "rule ${app.policies.get(o)?.offlineCacheAllowed}, notice notSent=${n?.notSent} unsure=${n?.unsure}, line ${app.content?.state?.removingLine}"
    }

    /** Nothing is counted or removed: Shop still waits, the removal is owed and not counted, and there is no notice. */
    private fun Env.assertWaiting(name: String, what: String) {
        val (o, u) = account()
        assertEquals(1, server.items.size, "Shop did not reach the server: $what")
        assertFalse(name in files.deleted, "the copy is not removed: $what")
        assertEquals(1, assertNotNull(files.caches[name], "the copy stays: $what").pending().size, "Shop still waits: $what")
        assertNull(assertNotNull(PolicyWipeMarks(state).mark(o, u), "the removal stays owed: $what").count, "and is not counted: $what")
        assertNull(app.snapshot.policyWipe, "no notice: $what")
        assertTrue(assertNotNull(app.vault, "the vault stays open to read: $what").wipeOwed, "closed for writing: $what")
    }

    /** The vault's line, a change's refusal and a shared vault's answer, each for why the removal waits. */
    private suspend fun Env.assertSaid(line: String, refusal: String, result: String, sentence: String, what: String) {
        val c = assertNotNull(app.content, what)
        assertEquals(line, c.state.removingLine, "the vault's line: $what")
        assertEquals(ActionResult.Failed(refusal), c.saveLogin(null, login("Late"), null), "a change is refused: $what")
        val r = app.vaults.createVault("Family")
        assertEquals(result, r.name, "a shared vault's change: $what")
        assertEquals(sentence, r.sentence?.name, "and its sentence: $what")
        assertEquals(refusal, r.sentence?.english, "in the same words: $what")
    }

    /**
     * In front of each push from now on: why the open vault's removal waits, and the vault's line (none where an opening
     * has not composed its content yet).
     */
    private fun Env.linesAtPush(): List<Pair<String?, String?>> {
        val seen = ArrayList<Pair<String?, String?>>()
        server.during[WireRoute.PUSH] = { seen += app.vault?.wipeWait?.name to app.content?.state?.removingLine }
        return seen
    }

    /** The copy is gone after its one try, with Shop sent and the true count, and no line speaks of a removal. */
    private fun Env.assertGoneAfterTheRunsLine(name: String, seen: List<Pair<String?, String?>>, what: String) {
        assertEquals(2, server.items.size, "Shop reached the server: $what")
        assertTrue(name in files.deleted, "the copy is removed after its one try: $what")
        val notice = assertNotNull(app.snapshot.policyWipe, what)
        assertEquals(0, notice.notSent, what)
        assertEquals(0, notice.unsure, what)
        assertTrue(seen.isNotEmpty(), "a push was made: $what")
        assertEquals(listOf<String?>("RUNNING"), seen.map { it.first }.distinct(), "the run is under way while its try is made: $what")
        val lines = seen.mapNotNull { it.second }.distinct()
        assertTrue(lines.all { it == CopyKey.POLICY_COPY_BEING_REMOVED.english }, "only the run's line while its try is made: $what")
        assertNull(app.content?.state?.removingLine, "no line once the copy is gone: $what")
    }

    /**
     * A server whose card verified in this start; the rules forbid the copy, and from the run's own read of them on its
     * card route gives no answer, so the try is held until the card verifies.
     */
    private suspend fun provenThenCardNotRead(): Env {
        val e = shopWaiting()
        val (o, _) = e.account()
        e.server.down = false
        e.server.offlineCache = false
        e.server.during[WireRoute.CLIENT_POLICY] = {
            e.server.during[WireRoute.CLIENT_POLICY] = {
                e.server.override[WireRoute.INSTANCE] = noAnswer
                e.app.instancePart.refresh()
            }
        }
        e.server.seen.clear()
        assertNotNull(e.app.policies.fetch(e.app.clientFor(o), e.instance.now), "the rules were read with the card verified")
        e.app.policyWipe.running?.join()
        assertTrue(e.app.trust.cardVerifiedThisStart(o), "a card verified in this start")
        return e
    }

    /**
     * A removal held for the card says so, in the line and in each refusal, with no "in a moment". Once the card verifies,
     * the run's line shows while its one try is made, and no line once the copy is gone.
     */
    @Test fun aHeldRemovalSaysItIsHeldThenTheRunsLineThenNothing() = runBlocking<Unit> {
        val e = provenThenCardNotRead()
        val name = e.cacheName()
        val (o, _) = e.account()
        val what = e.describe("held for the card")
        assertTrue(WireRoute.PUSH !in e.server.seen, "the push never left: $what")
        e.assertWaiting(name, what)
        e.assertSaid(heldLine, heldRefusal, "REMOVING_COPY_HELD", "SAVE_COPY_REMOVAL_HELD", what)

        val seen = e.linesAtPush()
        e.server.override.remove(WireRoute.INSTANCE)
        e.server.seen.clear()
        e.app.instancePart.refresh()
        e.app.policyWipe.running?.join()
        val after = e.describe("the card verifies")
        assertTrue(e.app.trust.checkedHere(o), "the card verifies: $after")
        e.assertGoneAfterTheRunsLine(name, seen, after)
        // The vault stayed open throughout, so its line was there to read: the run's own.
        assertEquals(listOf(CopyKey.POLICY_COPY_BEING_REMOVED.english), seen.mapNotNull { it.second }.distinct(), "the held line gave way to the run's: $after")
    }

    /**
     * A new start opened on the device's own copy with the server's card not read, under rules that allow the copy; then
     * a rule against copies is kept as an earlier start keeps it, with its removal owed.
     */
    private suspend fun keptFromBeforeThisStart(): Env {
        val first = shopWaiting()
        first.app.lock()
        first.app.close()
        val e = RestoredStopRig.env(crypto, from = first)
        e.server.override[WireRoute.INSTANCE] = noAnswer
        assertEquals(VaultUnlockResult.DONE, e.app.unlock(e.app.snapshot.locked!!, STRONG), "opened on the copy at rest")
        val (o, u) = e.account()
        e.server.offlineCache = false
        assertNotNull(KeptPolicies(e.state).fetch(e.server, e.instance.now), "the rule against copies is kept")
        PolicyWipeMarks(e.state).owe(o, u)
        e.server.down = false
        e.server.seen.clear()
        return e
    }

    /**
     * The device offline: the run's read of the rules gets no answer, so nothing is tried, counted or removed, and the
     * line and each refusal say that andvari couldn't finish checking with the server. At the next opening the server
     * answers: the run's line while its one try is made, then the copy goes and no line speaks of a removal.
     */
    @Test fun anUncheckedRemovalSaysSoThenTheRunsLineAtTheNextOpeningThenNothing() = runBlocking<Unit> {
        val e = keptFromBeforeThisStart()
        val name = e.cacheName()
        e.server.override[WireRoute.CLIENT_POLICY] = noAnswer
        e.server.down = true
        e.app.policyWipe.startIfOwed()
        e.app.policyWipe.running?.join()
        val what = e.describe("offline")
        assertTrue(WireRoute.PUSH !in e.server.seen, "nothing was tried: $what")
        e.assertWaiting(name, what)
        e.assertSaid(uncheckedLine, uncheckedRefusal, "REMOVING_COPY_UNCHECKED", "SAVE_COPY_REMOVAL_UNCHECKED", what)

        e.app.lock()
        e.server.override.clear()
        e.server.down = false
        e.server.seen.clear()
        val seen = e.linesAtPush()
        val opened = e.app.unlock(e.app.snapshot.locked!!, STRONG)
        e.app.policyWipe.running?.join()
        val after = e.describe("opened, the server answers ($opened)")
        assertEquals(AppPhase.UNLOCKED, e.app.snapshot.phase, after)
        e.assertGoneAfterTheRunsLine(name, seen, after)
    }

    /** A removal whose run is under way says the run's line, as before: in a moment. */
    @Test fun aRemovalUnderWaySaysTheRunsLine() = runBlocking<Unit> {
        val e = keptFromBeforeThisStart()
        val name = e.cacheName()
        e.server.override.remove(WireRoute.INSTANCE)
        e.app.instancePart.refresh()
        val seen = e.linesAtPush()
        e.app.policyWipe.startIfOwed()
        e.app.policyWipe.running?.join()
        val what = e.describe("online, the card verified in this start")
        assertTrue(e.app.trust.cardVerifiedThisStart(e.account().first), "a card verified in this start: $what")
        e.assertGoneAfterTheRunsLine(name, seen, what)
    }
}
