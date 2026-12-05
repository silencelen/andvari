package io.silencelen.andvari.core.app.engine

import io.silencelen.andvari.core.app.ActionResult
import io.silencelen.andvari.core.app.AppPhase
import io.silencelen.andvari.core.app.InstanceCardState
import io.silencelen.andvari.core.app.VaultUnlockResult
import io.silencelen.andvari.core.app.engine.RestoredStopRig.Env
import io.silencelen.andvari.core.app.engine.RestoredStopRig.STRONG
import io.silencelen.andvari.core.app.engine.RestoredStopRig.account
import io.silencelen.andvari.core.app.engine.RestoredStopRig.cacheName
import io.silencelen.andvari.core.app.engine.RestoredStopRig.copyAtRest
import io.silencelen.andvari.core.app.engine.RestoredStopRig.login
import io.silencelen.andvari.core.client.net.NoAnswerKind
import io.silencelen.andvari.core.client.net.WireResult
import io.silencelen.andvari.core.client.pin.PinStore
import io.silencelen.andvari.core.client.session.BearerTransport
import io.silencelen.andvari.core.client.session.PolicyWipeMarks
import io.silencelen.andvari.core.crypto.createCryptoProvider
import io.silencelen.andvari.core.model.wire.WireError
import io.silencelen.andvari.core.model.wire.WireRoute
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * A rule against copies served while this run cannot verify the server's identity card: it is not acted on until the
 * card verifies, and then it is read again. A removal owed while the card verified, whose one try is held back on the
 * device because the card no longer verifies, waits (closed for writing) and tries again once the card verifies: a try
 * the card held back never counts a change as not sent.
 *
 * The bed: a copy at rest with "Bank" synced and "Shop" waiting.
 */
class EnginePolicyWipeWaitsForCardTest {
    private val crypto = createCryptoProvider()

    private enum class Owed { RECORDED_WHILE_LOCKED, RUN_CUT_SHORT }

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
            "notice notSent=${n?.notSent} unsure=${n?.unsure} cannotTell=${n?.cannotTell} lines=${n?.lines?.map { it.key }}"
    }

    /** The card served now is withheld, and the engine has read it so: nothing that carries a credential goes from here on. */
    private suspend fun Env.withholdCard(): List<ByteArray> {
        val kept = instance.cards.toList()
        instance.cards.clear()
        app.instancePart.refresh()
        assertIs<InstanceCardState.Withheld>(app.snapshot.instance?.card, "the card is withheld: ${app.snapshot.instance?.card}")
        return kept
    }

    /** The card is served again as before, and the engine reads it: it verifies. */
    private suspend fun Env.serveCardAgain(cards: List<ByteArray>) {
        instance.cards.addAll(cards)
        app.instancePart.refresh()
        app.policyWipe.running?.join()
        assertTrue(app.trust.checkedHere(instance.origin), "the card verifies again")
    }

    /** The probe's bed in an opening: the card verified at the opening, then a read of it is withheld, then a forbidding rule is read. */
    private suspend fun forbiddenWhileWithheld(): Pair<Env, List<ByteArray>> {
        val e = shopWaiting()
        val cards = e.withholdCard()
        e.server.down = false
        e.server.offlineCache = false
        e.server.seen.clear()
        e.app.policies.fetch(e.app.clientFor(e.instance.origin), e.instance.now)
        e.app.policyWipe.running?.join()
        return e to cards
    }

    /** Owed while locked (or by a run cut short), then a new start: the opening itself needs the card, so nothing runs. */
    @Test fun atANewStartTheOpeningWaitsForTheCard() = runBlocking<Unit> {
        for (how in Owed.values()) {
            val first = shopWaiting()
            first.app.lock()
            val name = first.cacheName()
            val (o, u) = first.account()
            first.server.offlineCache = false
            assertNotNull(first.app.policies.fetch(first.app.clientFor(o), first.instance.now), "the rules were read while locked")
            first.app.policyWipe.running?.join()
            if (how == Owed.RUN_CUT_SHORT) PolicyWipeMarks(first.state).owe(o, u)
            first.app.close()
            val e = RestoredStopRig.env(crypto, from = first)
            assertEquals(AppPhase.LOCKED, e.app.snapshot.phase)
            assertNull(assertNotNull(PolicyWipeMarks(e.state).mark(o, u), "the removal is owed ($how)").count, "and not counted")
            e.instance.cards.clear()
            e.server.down = false
            e.server.seen.clear()
            val opened = e.app.unlock(e.app.snapshot.locked!!, STRONG)
            e.app.policyWipe.running?.join()
            val what = e.describe("$how, opened $opened")
            assertEquals(VaultUnlockResult.KEYS_AT_SERVER_UNREACHABLE, opened, what)
            assertFalse(name in e.files.deleted, "the copy is not removed: $what")
            assertEquals(1, assertNotNull(e.files.caches[name], "the copy stays: $what").pending().size, "Shop still waits: $what")
        }
    }

    /**
     * Open, the card verified at the opening; then the card is read again and is withheld, and a rule against copies is
     * read by a request that carries no credential: it owes nothing, and nothing is removed or sent.
     */
    @Test fun aRuleReadWhileTheCardIsWithheldOwesNothingAndKeepsWhatWaits() = runBlocking<Unit> {
        val (e, _) = forbiddenWhileWithheld()
        val name = e.cacheName()
        val (o, u) = e.account()
        val what = e.describe("withheld")
        assertTrue(WireRoute.CLIENT_POLICY in e.server.seen, "the rules were read: $what")
        assertTrue(e.server.seen.none { !it.credentialFree }, "no request that carries a credential reached the server: $what")
        assertEquals(1, e.server.items.size, "Shop did not reach the server: $what")
        assertFalse(name in e.files.deleted, "the copy is not removed while the card cannot be checked: $what")
        assertEquals(1, assertNotNull(e.files.caches[name], "the copy stays: $what").pending().size, "Shop still waits in the copy: $what")
        assertNull(PolicyWipeMarks(e.state).mark(o, u), "no removal is owed on the word of a server whose card does not verify: $what")
        assertFalse(e.app.snapshot.policyWipeOwed, "the app says no removal is owed: $what")
        assertNull(e.app.snapshot.policyWipe, "no notice: $what")
        assertEquals(AppPhase.UNLOCKED, e.app.snapshot.phase, what)
    }

    /** Then the card verifies in the same run: the rules are read again, the one try sends Shop, and the copy goes with nothing lost. */
    @Test fun whenTheCardVerifiesTheRuleIsReadAgainAndTheTrySendsWhatWaits() = runBlocking<Unit> {
        val (e, cards) = forbiddenWhileWithheld()
        val name = e.cacheName()
        e.server.seen.clear()
        e.serveCardAgain(cards)
        val what = e.describe("verified again")
        assertTrue(WireRoute.CLIENT_POLICY in e.server.seen, "the rules were read again once the card verified: $what")
        assertEquals(2, e.server.items.size, "Shop reached the server: $what")
        assertTrue(name in e.files.deleted, "the copy is removed after its one try: $what")
        val notice = assertNotNull(e.app.snapshot.policyWipe, "the person is told the copy went: $what")
        assertEquals(0, notice.notSent, what)
        assertEquals(0, notice.unsure, what)
    }

    /** Then the card verifies and the server's rules now allow the copy: nothing is owed, and the copy stays. */
    @Test fun whenTheCardVerifiesUnderRulesThatAllowTheCopyItStays() = runBlocking<Unit> {
        val (e, cards) = forbiddenWhileWithheld()
        val name = e.cacheName()
        val (o, u) = e.account()
        e.server.offlineCache = true
        e.server.seen.clear()
        e.serveCardAgain(cards)
        val what = e.describe("verified again, allowed")
        assertTrue(WireRoute.CLIENT_POLICY in e.server.seen, "the rules were read again once the card verified: $what")
        assertFalse(name in e.files.deleted, "the copy stays: $what")
        assertNull(PolicyWipeMarks(e.state).mark(o, u), "nothing is owed: $what")
        assertNull(e.app.snapshot.policyWipe, "no notice: $what")
        assertEquals(true, e.app.policies.get(o)?.offlineCacheAllowed, "the rules kept allow the copy: $what")
    }

    /**
     * A removal owed while the card verified; the card is read again and withheld before the run's one try: the try is
     * held back on the device, nothing is counted and nothing removed; the open vault stays closed for writing. Once the
     * card verifies, the run tries again, sends Shop, and the copy goes with nothing lost.
     */
    @Test fun aRemovalOwedWhileTheCardVerifiedWaitsWhenTheCardIsWithheldBeforeItsTry() = runBlocking<Unit> {
        val e = shopWaiting()
        val name = e.cacheName()
        val (o, u) = e.account()
        e.server.down = false
        e.server.offlineCache = false
        var cards: List<ByteArray> = emptyList()
        // The first read records the rule with the card verified; the run's own read of the rules meets a withheld card.
        e.server.during[WireRoute.CLIENT_POLICY] = {
            e.server.during[WireRoute.CLIENT_POLICY] = { cards = e.withholdCard() }
        }
        e.server.seen.clear()
        assertNotNull(e.app.policies.fetch(e.app.clientFor(o), e.instance.now), "the rules were read with the card verified")
        e.app.policyWipe.running?.join()
        val what = e.describe("held")
        assertTrue(cards.isNotEmpty(), "the card was withheld during the run's read: $what")
        assertEquals(2, e.server.seen.count { it == WireRoute.CLIENT_POLICY }, "the run read the rules: $what")
        assertTrue(e.server.seen.none { !it.credentialFree }, "no request that carries a credential reached the server: $what")
        assertEquals(1, e.server.items.size, "Shop did not reach the server: $what")
        assertFalse(name in e.files.deleted, "the copy is not removed while the card cannot be checked: $what")
        assertEquals(1, assertNotNull(e.files.caches[name], "the copy stays: $what").pending().size, "Shop still waits: $what")
        assertNull(assertNotNull(PolicyWipeMarks(e.state).mark(o, u), "the removal stays owed: $what").count, "and is not counted: $what")
        assertTrue(e.app.snapshot.policyWipeOwed, "the app says a removal is owed: $what")
        assertTrue(assertNotNull(e.app.vault, "the vault stays open to read: $what").wipeOwed, "closed for writing: $what")
        assertNull(e.app.snapshot.policyWipe, "no notice yet: $what")

        e.serveCardAgain(cards)
        val after = e.describe("verified again")
        assertEquals(2, e.server.items.size, "Shop reached the server: $after")
        assertTrue(name in e.files.deleted, "the copy is removed after its one try: $after")
        val notice = assertNotNull(e.app.snapshot.policyWipe, after)
        assertEquals(0, notice.notSent, after)
        assertEquals(0, notice.unsure, after)
    }

    /**
     * A removal owed while the card verified; a fork of the card is found while the run's own read of the rules is out:
     * the try meets a card that does not verify, so nothing is counted, nothing removed, and nothing that carries a
     * credential leaves. The removal stays owed, the open vault stays closed for writing, and Shop still waits.
     */
    @Test fun aForkFoundWhileTheRemovalReadsTheRulesHoldsItsTry() = runBlocking<Unit> {
        val e = shopWaiting()
        val name = e.cacheName()
        val (o, u) = e.account()
        e.server.down = false
        e.server.offlineCache = false
        var forked = false
        // The first read records the rule with the card verified; during the run's own read a fork of the card is found.
        e.server.during[WireRoute.CLIENT_POLICY] = {
            e.server.during[WireRoute.CLIENT_POLICY] = {
                val store = PinStore(e.state)
                forked = store.markForked(assertNotNull(store.get(o)))
            }
        }
        e.server.seen.clear()
        assertNotNull(e.app.policies.fetch(e.app.clientFor(o), e.instance.now), "the rules were read with the card verified")
        e.app.policyWipe.running?.join()
        val what = e.describe("forked")
        assertTrue(forked, "the fork was found during the run's read: $what")
        assertEquals(2, e.server.seen.count { it == WireRoute.CLIENT_POLICY }, "the run read the rules: $what")
        assertTrue(e.server.seen.none { !it.credentialFree }, "no request that carries a credential reached the server: $what")
        assertEquals(1, e.server.items.size, "Shop did not reach the server: $what")
        assertFalse(name in e.files.deleted, "the copy is not removed while the card does not verify: $what")
        assertEquals(1, assertNotNull(e.files.caches[name], "the copy stays: $what").pending().size, "Shop still waits: $what")
        assertNull(assertNotNull(PolicyWipeMarks(e.state).mark(o, u), "the removal stays owed: $what").count, "and is not counted: $what")
        assertTrue(e.app.snapshot.policyWipeOwed, "the app says a removal is owed: $what")
        assertTrue(assertNotNull(e.app.vault, "the vault stays open to read: $what").wipeOwed, "closed for writing: $what")
        assertNull(e.app.snapshot.policyWipe, "no notice: $what")
    }

    /**
     * A removal owed while the card verified; its push leaves with the card verified and is answered 401 (the access
     * token expired), and the one refresh that follows meets a withheld card and is held back on the device. The 401 took
     * nothing: nothing is counted, nothing removed, Shop still waits and the removal stays owed. Once the card verifies,
     * the refresh goes, Shop is sent, and the copy goes with nothing lost.
     */
    @Test fun aPushAnswered401WhoseRefreshTheCardHoldsBackKeepsTheQueue() = runBlocking<Unit> {
        val e = shopWaiting()
        val name = e.cacheName()
        val (o, u) = e.account()
        e.server.down = false
        e.server.offlineCache = false
        val bt = e.app.engine.transport as BearerTransport
        bt.expired += assertNotNull(bt.sent.lastOrNull { it.bearer != null }?.bearer, "a bearer was sent before")
        var cards: List<ByteArray> = emptyList()
        // The refresh's record is written just before its request goes: the card is read again there, and is withheld.
        e.stop.after = { _, value ->
            if (cards.isEmpty() && value != null && Regex("\"refreshLostAt\":[0-9]").containsMatchIn(value)) {
                runBlocking { cards = e.withholdCard() }
            }
            false
        }
        bt.sent.clear()
        e.server.seen.clear()
        assertNotNull(e.app.policies.fetch(e.app.clientFor(o), e.instance.now), "the rules were read with the card verified")
        e.app.policyWipe.running?.join()
        val what = e.describe("refresh held") + " transport ${bt.sent.map { it.route }}"
        assertTrue(cards.isNotEmpty(), "the card was withheld at the refresh: $what")
        assertTrue(bt.sent.any { it.route == WireRoute.PUSH }, "the push left and was answered 401: $what")
        assertTrue(bt.sent.none { it.route == WireRoute.REFRESH }, "the refresh was held back on the device: $what")
        assertEquals(1, e.server.items.size, "Shop did not reach the server: $what")
        assertFalse(name in e.files.deleted, "the copy is not removed while the card does not verify: $what")
        assertEquals(1, assertNotNull(e.files.caches[name], "the copy stays: $what").pending().size, "Shop still waits: $what")
        assertNull(assertNotNull(PolicyWipeMarks(e.state).mark(o, u), "the removal stays owed: $what").count, "and is not counted: $what")
        assertTrue(assertNotNull(e.app.vault, "the vault stays open to read: $what").wipeOwed, "closed for writing: $what")
        assertNull(e.app.snapshot.policyWipe, "no notice: $what")

        e.serveCardAgain(cards)
        val after = e.describe("verified again") + " transport ${bt.sent.map { it.route }}"
        assertEquals(2, e.server.items.size, "Shop reached the server: $after")
        assertTrue(name in e.files.deleted, "the copy is removed after its one try: $after")
        val notice = assertNotNull(e.app.snapshot.policyWipe, after)
        assertEquals(0, notice.notSent, after)
        assertEquals(0, notice.unsure, after)
    }

    /**
     * A sync's own read of the card finds it withheld: a rule against copies read then owes nothing either. The next sync
     * whose read of the card verifies reads the rules again, and the removal sends Shop before the copy goes.
     */
    @Test fun aSyncsOwnReadOfAWithheldCardOwesNothingUntilItVerifies() = runBlocking<Unit> {
        val e = shopWaiting()
        val name = e.cacheName()
        val (o, u) = e.account()
        val cards = e.instance.cards.toList()
        e.instance.cards.clear()
        e.server.down = false
        e.server.seen.clear()
        assertNotNull(e.app.content).syncQuietly()
        assertIs<InstanceCardState.Withheld>(e.app.snapshot.instance?.card, "the sync read the card, withheld: ${e.describe("synced")}")
        e.server.offlineCache = false
        e.app.policies.fetch(e.app.clientFor(o), e.instance.now)
        e.app.policyWipe.running?.join()
        val what = e.describe("withheld at the sync")
        assertTrue(e.server.seen.none { !it.credentialFree }, "no request that carries a credential reached the server: $what")
        assertFalse(name in e.files.deleted, "the copy is not removed: $what")
        assertNull(PolicyWipeMarks(e.state).mark(o, u), "nothing is owed: $what")
        assertEquals(1, assertNotNull(e.files.caches[name], "the copy stays: $what").pending().size, "Shop still waits: $what")

        e.instance.cards.addAll(cards)
        e.server.seen.clear()
        assertNotNull(e.app.content).syncQuietly()
        e.app.policyWipe.running?.join()
        val after = e.describe("verified at the next sync")
        assertTrue(WireRoute.CLIENT_POLICY in e.server.seen, "the rules were read again: $after")
        assertEquals(2, e.server.items.size, "Shop reached the server: $after")
        assertTrue(name in e.files.deleted, "the copy is removed after its one try: $after")
        assertEquals(0, assertNotNull(e.app.snapshot.policyWipe, after).notSent, after)
    }

    /** The removal is held: nothing counted or removed, Shop still waits, the removal owed, the vault closed for writing. */
    private fun Env.assertHeld(name: String, what: String, vaultOpen: Boolean = true) {
        val (o, u) = account()
        assertEquals(1, server.items.size, "Shop did not reach the server: $what")
        assertFalse(name in files.deleted, "the copy is not removed while the card does not verify: $what")
        assertEquals(1, assertNotNull(files.caches[name], "the copy stays: $what").pending().size, "Shop still waits: $what")
        assertNull(assertNotNull(PolicyWipeMarks(state).mark(o, u), "the removal stays owed: $what").count, "and is not counted: $what")
        assertTrue(app.snapshot.policyWipeOwed, "the app says a removal is owed: $what")
        if (vaultOpen) assertTrue(assertNotNull(app.vault, "the vault stays open to read: $what").wipeOwed, "closed for writing: $what")
        assertNull(app.snapshot.policyWipe, "no notice: $what")
    }

    /**
     * A removal owed while the card verified; its push is answered 401, and while the one refresh is out the engine's own
     * read finds the card withheld (the card check in front of credentials made no record of it). The try ended with no
     * answer for its changes while the card no longer verifies: nothing is counted, nothing removed, Shop still waits.
     */
    @Test fun aPushAnswered401WhileTheCardTurnsUnverifiedDuringItsRefreshKeepsTheQueue() = runBlocking<Unit> {
        val e = shopWaiting()
        val name = e.cacheName()
        val (o, _) = e.account()
        e.server.down = false
        e.server.offlineCache = false
        val bt = e.app.engine.transport as BearerTransport
        bt.expired += assertNotNull(bt.sent.lastOrNull { it.bearer != null }?.bearer, "a bearer was sent before")
        var cards: List<ByteArray> = emptyList()
        bt.refreshAnswer = {
            if (cards.isEmpty()) runBlocking { cards = e.withholdCard() }
            WireResult.Refused(401, WireError("refresh_reuse", "refresh_reuse"))
        }
        e.server.seen.clear()
        assertNotNull(e.app.policies.fetch(e.app.clientFor(o), e.instance.now), "the rules were read with the card verified")
        e.app.policyWipe.running?.join()
        val what = e.describe("withheld while the refresh was out") + " transport ${bt.sent.map { it.route }}"
        assertTrue(cards.isNotEmpty(), "the card was withheld while the refresh was out: $what")
        assertTrue(bt.sent.any { it.route == WireRoute.PUSH }, "the push left and was answered 401: $what")
        // The refresh was refused (a reused refresh token), so the session is not renewed and the open vault may close;
        // what is held is the copy at rest and its queue.
        e.assertHeld(name, what, vaultOpen = false)
    }

    /**
     * A removal owed while the card verified; its push leaves and hangs, the engine's own read finds the card withheld
     * meanwhile, and the push ends with no answer. Nothing is counted or removed; once the card verifies again the try
     * is made again, Shop is sent, and the copy goes with nothing lost.
     */
    @Test fun aPushThatHangsWhileTheCardTurnsUnverifiedKeepsTheQueueUntilTheCardVerifies() = runBlocking<Unit> {
        val e = shopWaiting()
        val name = e.cacheName()
        val (o, _) = e.account()
        e.server.down = false
        e.server.offlineCache = false
        var cards: List<ByteArray> = emptyList()
        e.server.override[WireRoute.PUSH] = WireResult.NoAnswer(NoAnswerKind.TRANSPORT)
        e.server.during[WireRoute.PUSH] = { if (cards.isEmpty()) cards = e.withholdCard() }
        e.server.seen.clear()
        assertNotNull(e.app.policies.fetch(e.app.clientFor(o), e.instance.now), "the rules were read with the card verified")
        e.app.policyWipe.running?.join()
        val what = e.describe("withheld while the push hung")
        assertTrue(cards.isNotEmpty(), "the card was withheld while the push was out: $what")
        assertTrue(WireRoute.PUSH in e.server.seen, "the push left: $what")
        e.assertHeld(name, what)

        e.server.override.remove(WireRoute.PUSH)
        e.server.during.remove(WireRoute.PUSH)
        e.serveCardAgain(cards)
        val after = e.describe("verified again")
        assertEquals(2, e.server.items.size, "Shop reached the server: $after")
        assertTrue(name in e.files.deleted, "the copy is removed after its one try: $after")
        val notice = assertNotNull(e.app.snapshot.policyWipe, after)
        assertEquals(0, notice.notSent, after)
        assertEquals(0, notice.unsure, after)
    }

    /**
     * A removal owed while the card verified; the run's own read of the rules finds the card no longer verifies and a
     * fork of it, so its try waits. The fork is mended (the server pinned again to the card it serves) and the card then
     * verifies: the removal it owed is taken up, Shop is sent, and only then does the copy go, with nothing lost.
     */
    @Test fun aForkMendedByAPinAgainResumesTheRemovalAndSendsBeforeTheCopyGoes() = runBlocking<Unit> {
        val e = shopWaiting()
        val name = e.cacheName()
        val (o, _) = e.account()
        e.server.down = false
        e.server.offlineCache = false
        val pin = assertNotNull(PinStore(e.state).get(o), "the server is pinned")
        var cards: List<ByteArray> = emptyList()
        e.server.during[WireRoute.CLIENT_POLICY] = {
            e.server.during[WireRoute.CLIENT_POLICY] = {
                cards = e.withholdCard()
                assertTrue(PinStore(e.state).markForked(pin), "the fork is recorded")
            }
        }
        e.server.seen.clear()
        assertNotNull(e.app.policies.fetch(e.app.clientFor(o), e.instance.now), "the rules were read with the card verified")
        e.app.policyWipe.running?.join()
        val what = e.describe("forked")
        assertTrue(cards.isNotEmpty(), "the card read did not verify during the run's read: $what")
        assertTrue(e.server.seen.none { !it.credentialFree }, "no request that carries a credential reached the server: $what")
        e.assertHeld(name, what)

        val store = PinStore(e.state)
        store.remove(o)
        assertTrue(store.put(pin), "the server is pinned again")
        e.server.seen.clear()
        e.serveCardAgain(cards)
        val after = e.describe("mended")
        assertTrue(WireRoute.CLIENT_POLICY in e.server.seen, "the rules were read again: $after")
        assertEquals(2, e.server.items.size, "Shop reached the server before the copy went: $after")
        assertTrue(name in e.files.deleted, "the copy is removed after its one try: $after")
        val notice = assertNotNull(e.app.snapshot.policyWipe, after)
        assertEquals(0, notice.notSent, after)
        assertEquals(0, notice.unsure, after)
    }

    /**
     * A removal owed while the card verified; its push hangs, the engine's own read finds the card withheld, and a later
     * read of the card gets no answer at all before the try ends. A card served that did not verify stays held until a
     * read verifies it: a read with no answer does not lift that, so a server cannot withhold its card and then cut the
     * network to force the removal. Nothing is counted or removed; once the card verifies, Shop is sent and the copy goes.
     */
    @Test fun aWithheldCardThenAReadWithNoAnswerDuringTheTryKeepsTheQueue() = runBlocking<Unit> {
        val e = shopWaiting()
        val name = e.cacheName()
        val (o, _) = e.account()
        e.server.down = false
        e.server.offlineCache = false
        var cards: List<ByteArray> = emptyList()
        e.server.override[WireRoute.PUSH] = WireResult.NoAnswer(NoAnswerKind.TRANSPORT)
        e.server.during[WireRoute.PUSH] = {
            if (cards.isEmpty()) {
                cards = e.withholdCard()
                e.server.override[WireRoute.INSTANCE] = WireResult.NoAnswer(NoAnswerKind.TRANSPORT)
                e.app.instancePart.refresh()
            }
        }
        e.server.seen.clear()
        assertNotNull(e.app.policies.fetch(e.app.clientFor(o), e.instance.now), "the rules were read with the card verified")
        e.app.policyWipe.running?.join()
        val what = e.describe("withheld, then no answer for the card, while the push hung")
        assertTrue(cards.isNotEmpty(), "the card was withheld while the push was out: $what")
        assertTrue(WireRoute.PUSH in e.server.seen, "the push left: $what")
        assertFalse(e.app.trust.checkedHere(o), "the card is not verified: $what")
        e.assertHeld(name, what)

        e.server.override.remove(WireRoute.PUSH)
        e.server.override.remove(WireRoute.INSTANCE)
        e.server.during.remove(WireRoute.PUSH)
        e.serveCardAgain(cards)
        val after = e.describe("verified again")
        assertEquals(2, e.server.items.size, "Shop reached the server: $after")
        assertTrue(name in e.files.deleted, "the copy is removed after its one try: $after")
        val notice = assertNotNull(e.app.snapshot.policyWipe, after)
        assertEquals(0, notice.notSent, after)
        assertEquals(0, notice.unsure, after)
    }

    /**
     * A removal held because the card was withheld during the run's read of the rules; the device then goes offline (the
     * next read of the card gets no answer) and the removal is started again. It stays held: nothing is counted or
     * removed, Shop still waits. Back online with the card verified, Shop is sent and the copy goes with nothing lost.
     */
    @Test fun aRemovalHeldForAWithheldCardStaysHeldWhenTheDeviceGoesOffline() = runBlocking<Unit> {
        val e = shopWaiting()
        val name = e.cacheName()
        val (o, _) = e.account()
        e.server.down = false
        e.server.offlineCache = false
        var cards: List<ByteArray> = emptyList()
        e.server.override[WireRoute.PUSH] = WireResult.NoAnswer(NoAnswerKind.TRANSPORT)
        e.server.during[WireRoute.CLIENT_POLICY] = {
            e.server.during[WireRoute.CLIENT_POLICY] = { if (cards.isEmpty()) cards = e.withholdCard() }
        }
        e.server.seen.clear()
        assertNotNull(e.app.policies.fetch(e.app.clientFor(o), e.instance.now), "the rules were read with the card verified")
        e.app.policyWipe.running?.join()
        val what = e.describe("held for the withheld card")
        assertTrue(cards.isNotEmpty(), "the card was withheld during the run's read of the rules: $what")
        e.assertHeld(name, what)

        e.server.override[WireRoute.INSTANCE] = WireResult.NoAnswer(NoAnswerKind.TRANSPORT)
        e.app.instancePart.refresh()
        e.app.policyWipe.startIfOwed()
        e.app.policyWipe.running?.join()
        val offline = e.describe("then offline, started again")
        assertFalse(e.app.trust.checkedHere(o), "the card is not verified: $offline")
        e.assertHeld(name, offline)

        e.server.override.remove(WireRoute.PUSH)
        e.server.override.remove(WireRoute.INSTANCE)
        e.server.during.remove(WireRoute.CLIENT_POLICY)
        e.serveCardAgain(cards)
        val after = e.describe("back online, verified")
        assertEquals(2, e.server.items.size, "Shop reached the server: $after")
        assertTrue(name in e.files.deleted, "the copy is removed after its one try: $after")
        val notice = assertNotNull(e.app.snapshot.policyWipe, after)
        assertEquals(0, notice.notSent, after)
        assertEquals(0, notice.unsure, after)
    }

    /** The ordinary road: the card verifies throughout, the try sends Shop, and the copy goes with nothing lost. */
    @Test fun withTheCardVerifiedTheRemovalSendsAndRemovesAsBefore() = runBlocking<Unit> {
        val e = shopWaiting()
        val name = e.cacheName()
        val (o, _) = e.account()
        e.server.down = false
        e.server.offlineCache = false
        assertNotNull(e.app.policies.fetch(e.app.clientFor(o), e.instance.now))
        e.app.policyWipe.running?.join()
        val what = e.describe("verified")
        assertEquals(2, e.server.items.size, "Shop reached the server: $what")
        assertTrue(name in e.files.deleted, "the copy is removed: $what")
        val notice = assertNotNull(e.app.snapshot.policyWipe, what)
        assertEquals(0, notice.notSent, what)
        assertEquals(0, notice.unsure, what)
    }
}
