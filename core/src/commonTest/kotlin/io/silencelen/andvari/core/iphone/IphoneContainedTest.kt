package io.silencelen.andvari.core.iphone

import io.silencelen.andvari.core.app.ActionResult
import io.silencelen.andvari.core.app.AppApi
import io.silencelen.andvari.core.app.AppPhase
import io.silencelen.andvari.core.app.ItemDetail
import io.silencelen.andvari.core.app.ItemSummary
import io.silencelen.andvari.core.app.LockedScreen
import io.silencelen.andvari.core.app.LoginInput
import io.silencelen.andvari.core.app.SecretField
import io.silencelen.andvari.core.app.Subscription
import io.silencelen.andvari.core.app.VaultActionResult
import io.silencelen.andvari.core.app.VaultChoiceView
import io.silencelen.andvari.core.app.VaultUnlockResult
import io.silencelen.andvari.core.app.content.ContentState
import io.silencelen.andvari.core.app.content.FakeVaultContent
import io.silencelen.andvari.core.app.content.VaultContent
import io.silencelen.andvari.core.app.fake.FakeAppApi
import io.silencelen.andvari.core.app.fake.FakeScene
import io.silencelen.andvari.core.app.fake.FakeScenes
import io.silencelen.andvari.core.client.items.VaultAccess
import io.silencelen.andvari.core.client.items.VaultStanding
import io.silencelen.andvari.core.crypto.KeysGoneException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

/**
 * A fault of the shared code under the iPhone's model never takes the app down: it is contained, said with one of the
 * model's own lines and nothing of the exception, and the rest goes on. And the content the model hands its screens is
 * the open vault's only.
 */
class IphoneContainedTest {
    /** A secret-looking message, to show it never reaches a value. */
    private val secret = "hunter2-the-vault-key-text"

    /** The fake's content, with one vault ([bad]) whose reads and sync throw while [failing] is set. */
    private class OneBadVault(val inner: VaultContent, val bad: String, val secret: String) : VaultContent by inner {
        var failing = true

        private fun boom(): Nothing = throw IllegalStateException(secret)

        override fun vaultName(vaultId: String): String? = if (failing && vaultId == bad) boom() else inner.vaultName(vaultId)
        override fun heldItems(vaultId: String): List<ItemSummary> = if (failing && vaultId == bad) boom() else inner.heldItems(vaultId)
        override suspend fun renameSharedVault(vaultId: String, name: String): ActionResult =
            if (failing && vaultId == bad) boom() else inner.renameSharedVault(vaultId, name)
        override suspend fun refresh(): ActionResult = if (failing) boom() else inner.refresh()
        override suspend fun syncQuietly(): ActionResult = if (failing) boom() else inner.syncQuietly()
    }

    /** The fake app API, whose content is [OneBadVault], whose next unlock can throw, and whose content read can throw. */
    private class Faulty(val fake: FakeAppApi, val bad: String, val secret: String) : AppApi by fake {
        var unlockThrows = false
        var contentThrows = false
        private var wrapped: OneBadVault? = null

        override val content: VaultContent?
            get() {
                if (contentThrows) throw IllegalStateException(secret)
                val c = fake.content ?: return null
                val w = wrapped
                return if (w != null && w.inner === c) w else OneBadVault(c, bad, secret).also { wrapped = it }
            }

        val bad0: OneBadVault get() = assertNotNull(content as? OneBadVault)

        override suspend fun unlock(screen: LockedScreen, password: String): VaultUnlockResult {
            if (unlockThrows) throw IllegalStateException(secret)
            return fake.unlock(screen, password)
        }
    }

    private fun openWithVaults(crashes: Crashes = Crashes()): Triple<Faulty, IphoneTrustModel, FakeVaultContent> {
        val fake = fake(FakeScene.LOCKED)
        val api = Faulty(fake, BAD, secret)
        val m = model(api, crashes)
        m.run({ unlock(assertNotNull(snapshot.locked), FakeScenes.PASSWORD) })
        m.onSnapshot(api.snapshot)
        assertEquals(AppPhase.UNLOCKED, api.snapshot.phase)
        val fc = assertNotNull(fake.fakeContent)
        fc.addSharedVault(BAD, "Family", VaultAccess.ROLE_OWNER, VaultStanding.VERIFIED)
        fc.addSharedVault(GOOD, "Work", VaultAccess.ROLE_OWNER, VaultStanding.VERIFIED)
        fc.seedNote(GOOD, "Door code", "1234")
        return Triple(api, m, fc)
    }

    /**
     * Attack: a fault the shared code throws in an intent or a plain act crashes the app, or is said with its message.
     * It is said in place with the general line (an intent is the account's, not one vault's), on the lock screen too,
     * nothing after it runs, and the next unlock opens the vault.
     */
    @Test
    fun aFaultInAnIntentOrAPlainActIsContainedAndSaidInPlace() {
        val crashes = Crashes()
        val (api, m, _) = openWithVaults(crashes)
        m.act { throw IllegalStateException(secret) }
        crashes.none()
        assertEquals(ModelLine.WENT_WRONG, ownSaid(api, m), "a plain act names no vault: the general line")
        m.act { lock() }
        m.onSnapshot(api.snapshot)
        assertEquals(AppPhase.LOCKED, api.snapshot.phase)
        api.unlockThrows = true
        var after = false
        m.run({ unlock(assertNotNull(snapshot.locked), FakeScenes.PASSWORD) }) { after = true }
        crashes.none()
        assertFalse(after, "nothing after it runs: the field keeps what was typed")
        assertEquals(ModelLine.WENT_WRONG, ownSaid(api, m), "the lock screen says it")
        assertEquals(AppPhase.LOCKED, api.snapshot.phase, "still there, at the lock screen")
        api.unlockThrows = false
        m.run({ unlock(assertNotNull(snapshot.locked), FakeScenes.PASSWORD) })
        m.onSnapshot(api.snapshot)
        assertEquals(AppPhase.UNLOCKED, api.snapshot.phase)
        assertNull(m.saidOn(api.snapshot))
        // Signed out, the line is the general one too.
        val first = fake(FakeScene.FIRST_RUN)
        val m2 = model(first, crashes)
        m2.act { throw IllegalStateException(secret) }
        assertEquals(ModelLine.WENT_WRONG, ownSaid(first, m2))
        crashes.none()
    }

    /**
     * Attack: a redraw of one vault that throws takes the vault list down, or is said as the general line, or more
     * than once. Its reads answer nothing, the fault is said once above the screen with the vault's line and its id,
     * and every other vault draws and works as before.
     */
    @Test
    fun aRedrawOfOneVaultThatThrowsIsSaidOnceAboveAsTheVaultsLine() {
        val crashes = Crashes()
        val (api, m, _) = openWithVaults(crashes)
        val c = assertNotNull(m.content.value)
        assertNull(m.wentWrong.value, "nothing went wrong yet")
        assertNull(c.vaultName(BAD))
        val w = assertNotNull(m.wentWrong.value)
        assertEquals(BAD, w.vaultId, "about that vault")
        assertEquals(ModelLine.VAULT_WENT_WRONG, w.line)
        assertEquals(emptyList(), c.heldItems(BAD))
        assertEquals("Work", c.vaultName(GOOD))
        assertEquals("Personal", c.vaultName(FakeVaultContent.PERSONAL_VAULT_ID))
        assertIs<ActionResult.Ok>(runBlocking { c.renameSharedVault(GOOD, "Office") })
        assertEquals("Office", c.vaultName(GOOD))
        m.dismissWentWrong()
        assertNull(m.wentWrong.value)
        m.act { lock() }
        m.onSnapshot(api.snapshot)
        assertEquals(AppPhase.LOCKED, api.snapshot.phase)
        // While locked, a fault naming a vault is the general line: nothing is open.
        m.fault(BAD)
        assertEquals(ModelLine.WENT_WRONG, assertNotNull(m.wentWrong.value).line)
        crashes.none()
    }

    /**
     * Attack: one step of following a snapshot throws (reading the content), and the steps after it are skipped: a
     * kept link is never opened, the unreadable sign-in never replaced. The fault is said once above the screen with
     * the general line, and the other steps of the same snapshot still run.
     */
    @Test
    fun aFaultInOneStepOfASnapshotLeavesTheOtherStepsRunning() {
        val crashes = Crashes()
        val (api, _, _) = openWithVaults(crashes)
        val counting = CountingLinks(api.fake)
        var replaced = 0
        var unreadable = true
        api.contentThrows = true
        val m = IphoneTrustModel(object : AppApi by api {
            override suspend fun openAppLink(url: String) = counting.openAppLink(url)
        }, crashes.scope, JOIN_BASE, { 0L }, { unreadable }, { replaced++; unreadable = false })
        val link = api.fake.script.connectInvite(api.fake.script.addServer("https://vault.friends.example", "Friends", io.silencelen.andvari.core.app.ServerKind.PRIVATE_SERVER), "Cy")
        m.dismissWentWrong()
        m.openLink(link)
        m.onSnapshot(api.snapshot)
        crashes.none()
        assertEquals(ModelLine.WENT_WRONG, assertNotNull(m.wentWrong.value, "said above the screen").line)
        assertEquals(null, m.wentWrong.value?.vaultId)
        assertEquals(listOf(link), counting.opened, "the kept link was still opened")
        assertEquals(1, replaced, "the unreadable sign-in's step still ran")
        assertNull(m.content.value, "nothing was handed from a read that threw")
        api.contentThrows = false
        m.dismissWentWrong()
        m.onSnapshot(api.snapshot)
        assertNotNull(m.content.value, "the next snapshot reads it")
        assertNull(m.wentWrong.value)
    }

    /**
     * Attack: the lock or a cancellation is contained as a fault (the lock said as "something went wrong", a
     * cancellation swallowed so work never ends). Through the model and through the content, the lock is the lock and a
     * cancellation propagates; the work launcher and the engine scope's handler say a fault, and only a fault.
     */
    @Test
    fun theLockAndACancellationAreNeverContained() {
        val crashes = Crashes()
        val (api, m, _) = openWithVaults(crashes)
        val inner = object : VaultContent by assertNotNull(m.content.value as? GuardedContent).inner {
            override fun vaultName(vaultId: String): String? = throw KeysGoneException()
            override fun heldItems(vaultId: String): List<ItemSummary> = throw kotlinx.coroutines.CancellationException("ended")
        }
        val g = GuardedContent(inner) { m.fault(it) }
        assertFailsWith<KeysGoneException> { g.vaultName(GOOD) }
        assertFailsWith<kotlinx.coroutines.CancellationException> { g.heldItems(GOOD) }
        assertNull(m.wentWrong.value, "neither is said as a fault")
        assertFalse(Contained.isFault(IllegalStateException("x", KeysGoneException())), "a wrapped lock is the lock")
        assertTrue(Contained.isFault(IllegalStateException("x")))

        var said = 0
        val engineScope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined + Contained.handler { said++ })
        engineScope.launch { throw KeysGoneException() }
        engineScope.launch { throw IllegalArgumentException(secret) }
        assertEquals(1, said)

        var locked = false
        var faults = 0
        crashes.scope.launchOvertakable(onLock = { locked = true }, onFault = { faults++ }) { throw KeysGoneException() }
        assertTrue(locked)
        assertEquals(0, faults, "the lock is not a fault")
        locked = false
        crashes.scope.launchOvertakable(onLock = { locked = true }, onFault = { faults++ }) { throw IllegalArgumentException("not a lock") }
        assertEquals(1, faults)
        assertFalse(locked)
        crashes.scope.launchOvertakable(onLock = { locked = true }, onFault = { faults++ }) { throw kotlinx.coroutines.CancellationException("ended") }
        assertEquals(1, faults)
        assertFalse(locked)
        assertEquals(7, Overtaken.orLocked({ 7 }) { throw KeysGoneException() })

        // Through the model: a plain act that throws the lock is the lock, never the fault line.
        m.act { throw KeysGoneException() }
        assertEquals(ModelLine.LOCK_OVERTOOK, ownSaid(api, m))
        assertEquals(AppPhase.LOCKED, api.snapshot.phase)
        crashes.none()
    }

    /**
     * Attack: a sync that throws answers "done", or carries the exception's message to the screen. It answers the
     * model's own failure, whose message is empty and whose line the model names; a failure the engine answers is not
     * taken for it; the engine's own sync names no vault and says the general line above the screen.
     */
    @Test
    fun aContainedActAnswersTheModelsOwnFailure() {
        val crashes = Crashes()
        val (api, m, fc) = openWithVaults(crashes)
        val c = assertNotNull(m.content.value)
        var answer: ActionResult? = null
        crashes.scope.launchOvertakable(onFault = { m.fault(null) }) { answer = c.refresh() }
        crashes.none()
        val failed = assertIs<ActionResult.Failed>(answer, "said in place, never done")
        assertEquals("", failed.message, "nothing of the exception, and no sentence")
        assertEquals(ModelLine.VAULT_WENT_WRONG, m.containedLine(failed), "the line a screen says for it")
        assertNull(m.containedLine(ActionResult.Failed("")), "an engine's failure is not the model's")
        assertNull(m.containedLine(ActionResult.Ok))
        val engineScope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined + Contained.handler { m.fault(null) })
        engineScope.launch { api.bad0.syncQuietly() }
        assertEquals(ModelLine.WENT_WRONG, assertNotNull(m.wentWrong.value).line, "the engine's sync names no vault")
        api.bad0.failing = false
        assertIs<ActionResult.Ok>(runBlocking { c.refresh() })
        assertTrue(fc.state.vaults.any { it.vaultId == BAD })
        crashes.none()
    }

    /**
     * Attack: the start or the return to the foreground throws, and the app's screens never come up. Each is
     * contained and said above the screen; the shared code is told of the return and of the network as before.
     */
    @Test
    fun theStartAndTheForegroundAreContained() {
        val crashes = Crashes()
        val first = fake(FakeScene.FIRST_RUN)
        var throwing = true
        var returned = 0
        var network = 0
        val api = object : AppApi by first {
            override fun start() = if (throwing) throw IllegalStateException(secret) else first.start()
            override fun returnedToForeground() {
                returned++
                if (throwing) throw IllegalStateException(secret)
            }
            override fun networkReturned() {
                network++
                if (throwing) throw IllegalStateException(secret)
            }
        }
        val m = model(api, crashes)
        m.start()
        assertEquals(ModelLine.WENT_WRONG, assertNotNull(m.wentWrong.value, "the start's fault is said").line)
        m.dismissWentWrong()
        m.returnedToForeground()
        assertEquals(1, returned)
        assertNotNull(m.wentWrong.value)
        m.dismissWentWrong()
        m.networkReturned()
        assertEquals(1, network)
        assertNotNull(m.wentWrong.value)
        m.dismissWentWrong()
        throwing = false
        m.start()
        m.returnedToForeground()
        m.networkReturned()
        assertEquals(2, returned)
        assertEquals(2, network)
        assertNull(m.wentWrong.value, "nothing went wrong")
        crashes.none()
    }

    /**
     * Attack: the content is handed to the screens while the vault is not open (locked, signed out, starting). It is
     * handed only while unlocked, as the engine's instance, each call contained.
     */
    @Test
    fun theContentIsHandedOnlyWhileUnlocked() {
        val api = fake(FakeScene.LOCKED)
        val m = model(api)
        assertNull(m.content.value, "locked: none")
        assertNull(m.contentNow())
        m.run({ unlock(assertNotNull(snapshot.locked), FakeScenes.PASSWORD) })
        m.onSnapshot(api.snapshot)
        val c = assertIs<GuardedContent>(m.content.value, "unlocked: the open vault's, guarded")
        assertSame(api.content, c.inner)
        assertSame(c, m.contentNow(), "the same one the screens draw")
        m.act { lock() }
        m.onSnapshot(api.snapshot)
        assertNull(m.content.value, "locked again: none")
        assertNull(m.contentNow())
        assertNull(model(fake(FakeScene.FIRST_RUN)).content.value, "signed out: none")

        // An engine that still answers a content in another phase: the model hands it only while unlocked.
        val stale = c.inner
        val lying = object : AppApi by api {
            override val content: VaultContent? get() = stale
        }
        val m2 = model(lying)
        assertEquals(AppPhase.LOCKED, lying.snapshot.phase)
        assertNull(m2.content.value, "locked: none, whatever the engine answers")
        m2.run({ unlock(assertNotNull(snapshot.locked), FakeScenes.PASSWORD) })
        m2.onSnapshot(lying.snapshot)
        assertNotNull(m2.content.value, "it could: unlocked, the content is handed")
    }

    /**
     * Attack: a screen keeps the content it was handed and goes on reading and writing through it after a lock or a
     * sign-out (the old opening's decrypted items, a save into a closed session). The kept content gives nothing more:
     * no detail, no secret, no list, and an act is not done. In the same bed, before the lock, it gave them; a new
     * opening's content gives them again, and the kept one still nothing. (Another account's opening is a new content
     * as the reopening is: the rule is the same, a content the model no longer hands.)
     */
    @Test
    fun aContentKeptOverALockOrASignOutGivesNothing() {
        val (api, m) = openVault()
        val fake = assertNotNull(api.fakeContent)
        val id = fake.seedLogin(FakeVaultContent.PERSONAL_VAULT_ID, "Bank", "me", "pw", "https://bank.example")
        val kept = assertNotNull(m.content.value)
        assertNotNull(kept.itemDetail(id), "it could: the open vault gives the item")
        assertEquals("pw", kept.revealSecret(id, SecretField.PASSWORD))
        m.act { lock() }
        m.onSnapshot(api.snapshot)
        assertNull(kept.itemDetail(id), "after the lock, nothing")
        assertNull(kept.revealSecret(id, SecretField.PASSWORD))
        assertTrue(kept.vaultsForNewItems().isEmpty())
        val input = LoginInput("New", "me", "pw2", listOf("https://new.example"), "", "", false)
        assertEquals(ActionResult.NotDone(null), runBlocking { kept.saveLogin(null, input, null) })

        m.run({ unlock(assertNotNull(snapshot.locked), FakeScenes.PASSWORD) })
        m.onSnapshot(api.snapshot)
        val again = assertNotNull(m.content.value)
        assertNotNull(again.itemDetail(id), "the new opening gives it")
        assertNull(kept.itemDetail(id), "the kept one still gives nothing")

        m.run({ signOut() })
        m.onSnapshot(api.snapshot)
        assertNull(m.content.value)
        assertNull(again.itemDetail(id), "after a sign-out, nothing")
        assertNull(again.revealSecret(id, SecretField.PASSWORD))
    }

    /** What ends the opening a screen kept its content from. */
    private enum class End { LOCK, SIGN_OUT, ANOTHER_ACCOUNT }

    /**
     * The vault open with one login ("Bank"), the content the model hands kept by a screen, [before] run on it while the
     * vault is open; then the opening ended by [end] (another account: signed out, and the other account's vault opened,
     * with a login of its own), and [after] run on the kept content.
     */
    private fun overAnEnd(
        end: End,
        before: (kept: VaultContent) -> Unit = {},
        after: (kept: VaultContent, api: FakeAppApi, m: IphoneTrustModel) -> Unit,
    ) {
        val (api, m) = openVault()
        assertNotNull(api.fakeContent).seedLogin(FakeVaultContent.PERSONAL_VAULT_ID, "Bank", "me", "pw", "https://bank.example")
        val kept = assertNotNull(m.content.value)
        assertTrue("Bank" in namesIn(kept.state), "it could: the open vault lists the item")
        before(kept)
        when (end) {
            End.LOCK -> m.act { lock() }
            End.SIGN_OUT, End.ANOTHER_ACCOUNT -> m.run({ signOut() })
        }
        m.onSnapshot(api.snapshot)
        assertNull(m.content.value, "$end: no content is handed")
        if (end == End.ANOTHER_ACCOUNT) {
            signInThroughTheModel(api, m)
            assertNotNull(api.fakeContent).seedLogin(FakeVaultContent.PERSONAL_VAULT_ID, "Mail", "bo", "pw2", "https://mail.example")
            assertTrue("Mail" in namesIn(assertNotNull(m.content.value).state), "it could: the other account's content lists its own item")
        }
        after(kept, api, m)
    }

    /**
     * Attack: a screen keeps the content it was handed and reads its state after a lock, a sign-out or another account's
     * sign-in: the last opening's item names, usernames, hosts and vault names. The kept content's state is the empty
     * one; before the end, in the same bed, it listed them.
     */
    @Test
    fun aKeptContentsStateListsNothingAfterALockASignOutOrAnotherAccount() {
        for (end in End.entries) overAnEnd(end) { kept, _, _ ->
            assertEquals(emptyList(), namesIn(kept.state), "$end: the kept content's state lists nothing")
            assertEquals(0, kept.state.queued)
            assertEquals(emptyList(), namesIn(kept.states.value), "$end: nor does a flow first taken afterwards")
        }
    }

    /**
     * Attack: a screen bound to the kept content's flow (taken while the vault was open, as a list view collects it)
     * goes on showing the last opening's list after a lock, a sign-out or another account's sign-in. That flow goes to
     * the empty state at the end, and the flow read afterwards is empty too.
     */
    @Test
    fun aKeptContentsFlowGoesEmptyAtALockASignOutOrAnotherAccount() {
        for (end in End.entries) {
            var bound: StateFlow<ContentState>? = null
            overAnEnd(end, before = { kept ->
                bound = kept.states
                assertTrue("Bank" in namesIn(assertNotNull(bound).value), "it could: the flow lists the item")
            }) { kept, _, _ ->
                assertEquals(emptyList(), namesIn(assertNotNull(bound).value), "$end: the flow a screen collected went empty")
                assertEquals(emptyList(), namesIn(kept.states.value), "$end: the flow read afterwards is empty")
            }
        }
    }

    /**
     * Attack: a listener of the kept content is handed the last opening's list after a lock, a sign-out or another
     * account's sign-in, or a listener registered afterwards is handed it at once. One registered before the end was
     * handed the list while the vault was open and nothing of it after (at most the empty state, once); one registered
     * afterwards is handed nothing, and its subscription closes without effect.
     */
    @Test
    fun aKeptContentsListenersAreHandedNothingAfterALockASignOutOrAnotherAccount() {
        for (end in End.entries) {
            val early = ArrayList<ContentState>()
            var atEnd = 0
            overAnEnd(end, before = { kept ->
                kept.observe { early += it }
                assertTrue(early.any { "Bank" in namesIn(it) }, "it could: the listener was handed the item")
                atEnd = early.size
            }) { kept, api, _ ->
                val handed = early.drop(atEnd)
                assertTrue(handed.size <= 1, "$end: at most the empty state, once: ${handed.map(::namesIn)}")
                assertTrue(handed.all { namesIn(it).isEmpty() }, "$end: the listener of before is handed nothing: ${handed.map(::namesIn)}")
                val late = ArrayList<ContentState>()
                val sub = kept.observe { late += it }
                assertEquals(emptyList(), late.map(::namesIn), "$end: a listener registered afterwards is handed nothing")
                sub.close()
                if (end == End.ANOTHER_ACCOUNT) assertNotNull(api.fakeContent).seedLogin(FakeVaultContent.PERSONAL_VAULT_ID, "Shop", "bo", "pw3", "https://shop.example")
                assertTrue(early.drop(atEnd).all { namesIn(it).isEmpty() }, "$end: still nothing")
                assertTrue(late.isEmpty())
            }
        }
    }

    /**
     * Attack: a screen asks for the content before the model has followed the unlock ([IphoneTrustModel.contentNow]),
     * keeps it, and reads the old opening through it after the lock. That content is the open vault's while the vault is
     * open, also once the model has followed the unlock, and is retired with the opening: it gives nothing afterwards.
     */
    @Test
    fun aContentHandedBeforeTheModelFollowedTheUnlockIsRetiredWithTheOpening() {
        val api = LateSnapshots(fake(FakeScene.LOCKED))
        val m = model(api)
        m.run({ unlock(assertNotNull(snapshot.locked), FakeScenes.PASSWORD) })
        val early = assertIs<GuardedContent>(m.contentNow(), "handed before the model followed the unlock")
        assertNull(m.content.value)
        m.onSnapshot(api.snapshot)
        val id = assertNotNull(api.fake.fakeContent).seedLogin(FakeVaultContent.PERSONAL_VAULT_ID, "Bank", "me", "pw", "https://bank.example")
        assertFalse(early.retired, "the vault is still open: it is still the open vault's")
        assertNotNull(early.itemDetail(id), "it could: it gives the item")
        assertTrue("Bank" in namesIn(early.state))
        m.act { lock() }
        m.onSnapshot(api.snapshot)
        assertTrue(early.retired, "retired at the lock, as the flow's one is")
        assertNull(early.itemDetail(id))
        assertEquals(emptyList(), namesIn(early.state))
    }

    /**
     * A content that goes on answering after its close (an engine whose close kept its state and its listeners): the
     * open vault's detail, secret, list and counts, and a new state to every listener it ever had.
     */
    private class StillAnswers(val inner: VaultContent) : VaultContent by inner {
        private var itemId: String? = null
        private var detail: ItemDetail? = null
        private var secret: String? = null
        private var list: ContentState? = null
        private var newItemVaults: List<VaultChoiceView> = emptyList()
        private val flow = MutableStateFlow(inner.state)
        private val listeners = ArrayList<(ContentState) -> Unit>()
        var closes = 0

        /** Answer what the open content answers now for [id], from now on, closed or not. */
        fun keep(id: String) {
            itemId = id
            detail = inner.itemDetail(id)
            secret = inner.revealSecret(id, SecretField.PASSWORD)
            list = inner.state
            flow.value = inner.state
            newItemVaults = inner.vaultsForNewItems()
            // As the engine's content does when its state changes: every listener it has is handed the new state.
            val now = inner.state
            for (l in listeners.toList()) l(now)
        }

        /** Hand the kept list once more to every listener it ever had, as a publish would. */
        fun publishAgain() {
            val s = assertNotNull(list)
            for (l in listeners.toList()) l(s)
        }

        override val state: ContentState get() = list ?: inner.state
        override val states: StateFlow<ContentState> get() = flow
        override fun observe(listener: (ContentState) -> Unit): Subscription {
            listeners += listener
            listener(state)
            // Its subscriptions never let go.
            return object : Subscription {
                override fun close() = Unit
            }
        }
        override fun close() {
            closes++
        }
        /** Calls of the members a closed content answers by itself (its records of saves and moves, the moves themselves). */
        val reached = ArrayList<String>()

        override fun keptSavesWaiting(): Int? = 3.also { reached += "keptSavesWaiting" }
        override fun movesWaiting(): Int? = 2.also { reached += "movesWaiting" }
        override fun markVaultClosedForWriting(vaultId: String, reason: io.silencelen.andvari.core.client.items.VaultClosedReason?) {
            reached += "markVaultClosedForWriting"
        }
        override suspend fun moveOrCopyItemWithId(itemId: String, targetVaultId: String, move: Boolean): io.silencelen.andvari.core.app.content.MoveMade =
            io.silencelen.andvari.core.app.content.MoveMade(ActionResult.Ok, "made-$itemId").also { reached += "moveOrCopyItemWithId" }
        override suspend fun bringHeldItemsInto(
            fromVaultId: String,
            targetVaultId: String,
            picks: List<io.silencelen.andvari.core.client.items.HeldPick>,
        ): io.silencelen.andvari.core.app.content.HeldBrought =
            io.silencelen.andvari.core.app.content.HeldBrought(ActionResult.Ok, emptyList()).also { reached += "bringHeldItemsInto" }
        override suspend fun spaceForMoveEverything(vaultId: String, newVaultName: String?, copiedItemIds: List<String>): io.silencelen.andvari.core.app.content.SpaceCheck? =
            inner.spaceForMoveEverything(vaultId, newVaultName, copiedItemIds).also { reached += "spaceForMoveEverything" }

        override fun itemDetail(itemId: String): ItemDetail? = if (itemId == this.itemId) detail else inner.itemDetail(itemId)
        override fun revealSecret(itemId: String, field: SecretField): String? = if (itemId == this.itemId) secret else inner.revealSecret(itemId, field)
        override fun vaultsForNewItems(): List<VaultChoiceView> = if (list != null) newItemVaults else inner.vaultsForNewItems()
    }

    /** The fake app API whose content is [StillAnswers] over the fake's. */
    private class Standing(val fake: FakeAppApi) : AppApi by fake {
        var stand: StillAnswers? = null

        override val content: VaultContent?
            get() {
                val c = fake.content ?: return null
                val s = stand
                return if (s != null && s.inner === c) s else StillAnswers(c).also { stand = it }
            }
    }

    /**
     * Attack: the content's own close is relied on to make a kept content give nothing, and an engine whose close keeps
     * its state hands the old opening on through the model's guard. Over a content that still answers after the lock
     * (detail, secret, list, flow, listeners), the content the model handed gives nothing: no detail, no secret, the
     * empty list and flow, nothing more to a listener; and its close does not reach the content under it.
     */
    @Test
    fun aRetiredContentGivesNothingEvenWhereTheContentUnderItStillAnswers() {
        val fake = fake(FakeScene.LOCKED)
        val api = Standing(fake)
        val m = model(api)
        m.run({ unlock(assertNotNull(snapshot.locked), FakeScenes.PASSWORD) })
        m.onSnapshot(api.snapshot)
        val id = assertNotNull(fake.fakeContent).seedLogin(FakeVaultContent.PERSONAL_VAULT_ID, "Bank", "me", "pw", "https://bank.example")
        val stand = assertNotNull(api.stand)
        stand.keep(id)
        val kept = assertNotNull(m.content.value)
        val heard = ArrayList<ContentState>()
        kept.observe { heard += it }
        val bound = kept.states
        assertNotNull(kept.itemDetail(id), "it could: the open vault gives the item")
        assertEquals("pw", kept.revealSecret(id, SecretField.PASSWORD))
        assertTrue("Bank" in namesIn(kept.state))
        assertTrue("Bank" in namesIn(bound.value))
        assertTrue(heard.any { "Bank" in namesIn(it) })
        assertTrue(kept.vaultsForNewItems().isNotEmpty())
        // The members a closed content answers by itself: while open, each reaches the content under it (the bed).
        fun sixOf(c: VaultContent): List<Any?> = runBlocking {
            listOf(
                c.keptSavesWaiting(),
                c.movesWaiting(),
                c.markVaultClosedForWriting(FakeVaultContent.PERSONAL_VAULT_ID, null),
                c.moveOrCopyItemWithId(id, FakeVaultContent.PERSONAL_VAULT_ID, true).madeItemId,
                c.bringHeldItemsInto(FakeVaultContent.PERSONAL_VAULT_ID, FakeVaultContent.PERSONAL_VAULT_ID, emptyList()).result,
                c.spaceForMoveEverything(FakeVaultContent.PERSONAL_VAULT_ID, null, emptyList()),
            )
        }
        sixOf(kept)
        assertEquals(
            listOf("keptSavesWaiting", "movesWaiting", "markVaultClosedForWriting", "moveOrCopyItemWithId", "bringHeldItemsInto", "spaceForMoveEverything"),
            stand.reached,
            "it could: while open, each reaches the content under it",
        )
        stand.reached.clear()
        val beforeLock = heard.size

        m.act { lock() }
        m.onSnapshot(api.snapshot)
        assertEquals(AppPhase.LOCKED, api.snapshot.phase)
        assertNotNull(stand.itemDetail(id), "the content under it still answers")
        assertTrue("Bank" in namesIn(stand.state))
        assertNull(kept.itemDetail(id), "the kept content gives no detail")
        assertNull(kept.revealSecret(id, SecretField.PASSWORD), "no secret")
        assertEquals(emptyList(), namesIn(kept.state), "no list")
        assertEquals(emptyList(), namesIn(bound.value), "the flow a screen collected is empty")
        assertTrue(kept.vaultsForNewItems().isEmpty())
        assertEquals(listOf(emptyList<String>()), heard.drop(beforeLock).map(::namesIn), "a listener of before is handed the empty state at the lock, once")
        val atLock = heard.size
        stand.publishAgain()
        assertEquals(atLock, heard.size, "and nothing more, though the content under it hands its list again")
        assertEquals(emptyList(), namesIn(bound.value), "and the flow stays empty")
        val closes = stand.closes
        kept.close()
        assertEquals(closes, stand.closes, "closing the retired content does nothing to the content under it")
        // The six a closed content answers by itself: answered by the guard as a closed content does, none reaching under.
        val six = sixOf(kept)
        assertEquals(emptyList(), stand.reached, "the retired content reaches nothing under it")
        assertEquals(listOf<Any?>(null, null, Unit, null, ActionResult.NotDone(null), null), six, "and answers as a closed content does")
    }

    /**
     * Attack: the state a retired content hands carries a notice, or a notice's token that a screen could report back as
     * shown to the content under it. It carries neither.
     */
    @Test
    fun aRetiredContentsStateCarriesNoNoticeAndNoToken() {
        val s = GuardedContent.NOTHING_SHOWN
        assertNull(s.notice, "no notice")
        assertNull(s.noticeKind, "of no kind")
        assertNull(s.noticeToken, "and no token")
        assertEquals(emptyList(), s.lockCut, "and nothing a lock cut short")
    }

    /** The fake, whose wait, snapshot or lock throws a fault of the shared code once, when armed. */
    private class ThrowsOnce(val fake: FakeAppApi) : AppApi by fake {
        var waitThrows = false
        var snapshotThrows = false
        var lockThrows = false

        private fun boom(): Nothing = throw IllegalStateException("hunter2-the-vault-key-text")

        override fun retryAfterSeconds(): Int {
            if (waitThrows) {
                waitThrows = false
                boom()
            }
            return fake.retryAfterSeconds()
        }

        override val snapshot: io.silencelen.andvari.core.app.AppSnapshot
            get() {
                if (snapshotThrows) {
                    snapshotThrows = false
                    boom()
                }
                return fake.snapshot
            }

        override fun lock() {
            if (lockThrows) {
                lockThrows = false
                boom()
            }
            fake.lock()
        }
    }

    /**
     * Attack: the shared code throws while the model reads how long to wait for the answer it is saying (a wrong
     * password), and the exception escapes the model: on the iPhone, a crash. It is said once in place as the model's
     * fault, nothing escapes, and the next unlock opens the vault.
     */
    @Test
    fun aThrowReadingTheWaitWhileAnAnswerIsSaidIsContained() {
        val crashes = Crashes()
        val api = ThrowsOnce(fake(FakeScene.LOCKED))
        val m = model(api, crashes)
        m.run({ unlock(assertNotNull(snapshot.locked), "not the password") })
        assertEquals(VaultUnlockResult.WRONG_PASSWORD, m.saidOn(api.snapshot)?.result, "it could: the answer is said")
        api.waitThrows = true
        m.run({ unlock(assertNotNull(snapshot.locked), "not the password") })
        crashes.none()
        assertEquals(ModelLine.WENT_WRONG, ownSaid(api, m), "said in place as the model's fault")
        m.run({ unlock(assertNotNull(snapshot.locked), FakeScenes.PASSWORD) })
        assertEquals(AppPhase.UNLOCKED, api.snapshot.phase, "the model acts afterwards")
        crashes.none()
    }

    /**
     * Attack: the shared code throws while the model reads the snapshot to say an answer (where it lands, which words),
     * and the exception escapes the model. It is said once in place as the model's fault, nothing escapes, and the model
     * acts afterwards.
     */
    @Test
    fun aThrowReadingTheSnapshotWhileAnAnswerIsSaidIsContained() {
        val crashes = Crashes()
        val (fake, _) = openVault(crashes)
        val api = ThrowsOnce(fake)
        val m = model(api, crashes)
        fake.script.forceNext(VaultActionResult.NOT_ALLOWED)
        m.run({ vaults.createVault("Trips") })
        assertEquals(VaultActionResult.NOT_ALLOWED, m.saidOn(api.snapshot)?.result, "it could: the answer is said")
        fake.script.forceNext(VaultActionResult.NOT_ALLOWED)
        m.run({ vaults.createVault("Trips").also { api.snapshotThrows = true } })
        crashes.none()
        assertEquals(ModelLine.WENT_WRONG, ownSaid(api, m), "said in place as the model's fault")
        m.act { lock() }
        assertEquals(AppPhase.LOCKED, api.snapshot.phase, "the model acts afterwards")
        crashes.none()
    }

    /**
     * Attack: the lock the model makes for work the keys being gone overtook throws, and the exception escapes the
     * model. It is said once in place as the model's fault, nothing escapes, and the model acts afterwards: its next lock
     * locks.
     */
    @Test
    fun aThrowOfTheLockWhileAnAnswerIsSaidIsContained() {
        val crashes = Crashes()
        val (fake, _) = openVault(crashes)
        val api = ThrowsOnce(fake)
        val m = model(api, crashes)
        api.lockThrows = true
        m.run<VaultActionResult>({ throw KeysGoneException() })
        crashes.none()
        assertEquals(ModelLine.WENT_WRONG, ownSaid(api, m), "said in place as the model's fault")
        m.run<VaultActionResult>({ throw KeysGoneException() })
        crashes.none()
        assertEquals(AppPhase.LOCKED, api.snapshot.phase, "the model acts afterwards: the lock locks")
        assertEquals(ModelLine.LOCK_OVERTOOK, ownSaid(api, m))
    }

    /**
     * Attack: a plain act is overtaken by the keys being gone, and the lock the model then makes throws: the exception
     * reaches the Swift caller (a crash). It is said once in place as the model's fault and nothing escapes; the model
     * acts afterwards (its next overtaken act locks, said as the lock); a cancellation thrown in an act is not contained.
     */
    @Test
    fun aThrowOfTheLockAfterAnOvertakenActIsContainedButNotACancellation() {
        val crashes = Crashes()
        val (fake, _) = openVault(crashes)
        val api = ThrowsOnce(fake)
        val m = model(api, crashes)
        api.lockThrows = true
        val thrown = runCatching { m.act { throw KeysGoneException() } }.exceptionOrNull()
        assertNull(thrown?.let { it::class.simpleName }, "nothing escapes")
        assertEquals(ModelLine.WENT_WRONG, ownSaid(api, m), "said in place as the model's fault")
        m.act { throw KeysGoneException() }
        assertEquals(AppPhase.LOCKED, api.snapshot.phase, "the model acts afterwards: the lock locks")
        assertEquals(ModelLine.LOCK_OVERTOOK, ownSaid(api, m))
        assertFailsWith<kotlinx.coroutines.CancellationException> { m.act { throw kotlinx.coroutines.CancellationException("ended") } }
        crashes.none()
    }

    /**
     * Attack: the screen's own step after an answer throws, and the exception escapes the model; or the lock or a
     * cancellation thrown there is contained as a fault. A fault is said once in place as the model's, nothing escapes,
     * and the model acts afterwards; the keys being gone is the lock, said as the lock; a cancellation ends the work and
     * is said as nothing.
     */
    @Test
    fun aThrowOfTheScreensOwnStepAfterAnAnswerIsContainedButNotTheLockOrACancellation() {
        val crashes = Crashes()
        val (api, m) = openVault(crashes)
        m.run({ vaults.createVault("Trips") }) { throw IllegalStateException(secret) }
        crashes.none()
        assertEquals(ModelLine.WENT_WRONG, ownSaid(api, m), "said in place as the model's fault")
        api.script.forceNext(VaultActionResult.NOT_ALLOWED)
        m.run({ vaults.createVault("Trips") })
        assertEquals(VaultActionResult.NOT_ALLOWED, m.saidOn(api.snapshot)?.result, "the model acts afterwards")

        val cancelled = m.run({ vaults.createVault("Trips") }) { throw kotlinx.coroutines.CancellationException("ended") }
        assertTrue(cancelled.isCancelled, "a cancellation ends the work")
        assertNull(ownSaid(api, m), "and is not said as a fault")
        crashes.none()

        m.run({ vaults.createVault("Trips") }) { throw KeysGoneException() }
        crashes.none()
        assertEquals(AppPhase.LOCKED, api.snapshot.phase, "the keys being gone is the lock")
        assertEquals(ModelLine.LOCK_OVERTOOK, ownSaid(api, m))
    }

    private companion object {
        const val BAD = "vault-bad"
        const val GOOD = "vault-good"
    }
}
