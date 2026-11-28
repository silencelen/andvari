package io.silencelen.andvari.core.app.engine

import io.silencelen.andvari.core.app.AppPhase
import io.silencelen.andvari.core.app.CodeResult
import io.silencelen.andvari.core.app.CopyKey
import io.silencelen.andvari.core.app.CreateAccountResult
import io.silencelen.andvari.core.app.EntryScreen
import io.silencelen.andvari.core.app.KitConfirmResult
import io.silencelen.andvari.core.app.NewAccountInput
import io.silencelen.andvari.core.app.PlainResult
import io.silencelen.andvari.core.app.ServerResult
import io.silencelen.andvari.core.app.SignInAnswer
import io.silencelen.andvari.core.app.SignUpStartResult
import io.silencelen.andvari.core.app.engine.RestoredStopRig.Env
import io.silencelen.andvari.core.app.engine.RestoredStopRig.at
import io.silencelen.andvari.core.app.engine.RestoredStopRig.cacheName
import io.silencelen.andvari.core.app.engine.RestoredStopRig.copyAtRest
import io.silencelen.andvari.core.model.wire.WireRoute
import io.silencelen.andvari.core.app.engine.RestoredStopRig.signInAgain
import io.silencelen.andvari.core.app.engine.RestoredStopRig.stoppedByMark
import io.silencelen.andvari.core.client.items.ItemStore
import io.silencelen.andvari.core.client.session.SessionKeeper
import io.silencelen.andvari.core.crypto.createCryptoProvider
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * A vault opened beside a copy at rest that is stopped at a jump of the server's change counter, where the open vault is
 * not that copy (composed in memory: the platform's consent to keep a copy is off or cannot be read, as under a settings
 * file the computer cannot read). The sign-out deletes a stopped copy at rest only where the open vault is that copy, and
 * asks its question about the backup file only there (decided on 26 November 2026: "no copy goes without its person").
 */
class EngineRestoredStopBesideTest {
    private val crypto = createCryptoProvider()

    /**
     * A stopped copy at rest, the app closed with no session kept (the session record could not be read at the start),
     * then a new process whose platform consent to keep a copy is off: at its first screen. Returns it and the copy's name.
     */
    private suspend fun besideAStoppedCopy(): Pair<Env, String> {
        val first = RestoredStopRig.env(crypto)
        first.stoppedByMark()
        val name = first.cacheName()
        first.app.lock()
        first.app.close()
        first.secure.set(SessionKeeper.KEY, null)
        first.consent.on = false
        val e = RestoredStopRig.env(crypto, from = first)
        assertEquals(AppPhase.ENTRY, e.app.snapshot.phase)
        assertNotNull(e.files.caches[name]?.clientState(ItemStore.RESTORED_STOP), "the stopped copy is at rest with its mark")
        return e to name
    }

    /**
     * The sign-in opens the account in memory, beside its stopped copy at rest, where the platform hands no file for that
     * copy: the sign-out's check asks no question
     * about a backup file (the backup it would offer is not of that copy), and the answered sign-out leaves the stopped
     * copy at rest with its mark. The twin first, in a bed of its own: with the stopped copy itself open, the check asks.
     */
    @Test fun theSignOutOfAVaultInMemoryLeavesTheStoppedCopyAtRest() = runBlocking<Unit> {
        val twin = RestoredStopRig.env(crypto)
        twin.stoppedByMark()
        val asked = assertNotNull(twin.app.signOutCheck())
        assertTrue(asked.restoredStop, "twin: the stopped copy open, the check carries the stop")
        assertEquals(CopyKey.RESTORED_KEEP_SAVES, asked.restoredLine?.key, "twin: and asks about the backup file")

        val (e, name) = besideAStoppedCopy()
        // The platform hands no file to this process's openings (as the computer under a settings file it cannot read).
        e.files.memoryOnly = true
        assertEquals(SignInAnswer.DONE, e.signInAgain())
        val v = assertNotNull(e.app.vault)
        assertFalse(v.keptAtRest || v.items.stoppedAtJump, "the vault open is in memory, not the stopped copy")
        val check = assertNotNull(e.app.signOutCheck())
        assertFalse(check.restoredStop, "no stop said for a copy that is not the open one")
        assertNull(check.restoredLine, "and no question about a backup file")
        e.files.deleted.clear()
        assertEquals(PlainResult.DONE, e.app.signOutConfirmed(check))
        assertEquals(AppPhase.ENTRY, e.app.snapshot.phase)
        assertFalse(name in e.files.deleted, "the stopped copy is not deleted")
        assertNotNull(e.files.caches[name]?.clientState(ItemStore.RESTORED_STOP), "it stays at rest with its mark")
    }

    /**
     * A sign-in for the account of a stopped copy at rest opens that copy, stopped and read-only, whatever the platform's
     * consent says: the rule of what a stopped copy sends holds for it from the opening on (nothing but the allowed routes
     * leaves), the stop's lines are said, and the sign-out's question and backup are the copy's. The twin first, in the
     * same kind of bed: the same sign-in over a copy at rest that is not stopped opens in memory, as the consent says.
     */
    @Test fun aSignInForTheAccountOfAStoppedCopyAtRestOpensThatCopyStopped() = runBlocking<Unit> {
        val (twin, _) = besideACopy(stopped = false)
        assertEquals(SignInAnswer.DONE, twin.signInAgain())
        val t = assertNotNull(twin.app.vault)
        assertFalse(t.keptAtRest || t.items.stoppedAtJump, "twin: a copy that is not stopped, in memory as the consent says")

        val (e, name) = besideACopy(stopped = true)
        e.server.items.clear()
        val before = e.server.seen.size
        assertEquals(SignInAnswer.DONE, e.signInAgain())
        val signIn = e.server.seen.drop(before)
        assertEquals(emptyList(), signIn.dropWhile { it != WireRoute.LOGIN }.drop(1).filter { it !in allowed },
            "the sign-in is the person's own act; after its login nothing but the allowed routes leaves: $signIn")
        val after = e.server.seen.size
        val v = assertNotNull(e.app.vault)
        assertTrue(v.keptAtRest && v.items.stoppedAtJump, "the stopped copy itself is open, stopped")
        val c = assertNotNull(e.app.content)
        assertTrue(c.state.serverStopped, "read-only")
        assertEquals(listOf("Bank"), c.state.items.map { it.name }, "it reads as the copy holds it")
        assertEquals(3, assertNotNull(e.app.snapshot.account).restoredStop.size, "the stop's lines are said")
        c.syncQuietly()
        val left = e.server.seen.drop(after).filter { it !in allowed }
        assertEquals(emptyList(), left, "nothing but the allowed routes leaves after the opening")
        val check = assertNotNull(e.app.signOutCheck())
        assertTrue(check.restoredStop, "the sign-out asks about the backup file of that copy")
        assertEquals(CopyKey.RESTORED_KEEP_SAVES, check.restoredLine?.key)
        assertNotNull(e.files.caches[name]?.clientState(ItemStore.RESTORED_STOP), "the copy keeps its mark")
    }

    /**
     * Another account's sign-in beside a stopped copy at rest stays an ordinary one: its vault is in memory as the consent
     * says, not stopped, and its sign-out asks nothing about a backup file and leaves the stopped copy at rest.
     */
    @Test fun anotherAccountsSignInBesideAStoppedCopyIsAnOrdinaryOne() = runBlocking<Unit> {
        val (e, name) = besideAStoppedCopy()
        // Bob's account at the same server, made on another device.
        RestoredStopRig.env(crypto, from = e, otherDevice = true).signUpAs(BOB)
        assertEquals(SignInAnswer.DONE, e.signInAgainAs(BOB))
        val v = assertNotNull(e.app.vault)
        assertFalse(v.keptAtRest || v.items.stoppedAtJump, "an ordinary vault, in memory as the consent says")
        assertEquals(emptyList(), assertNotNull(e.app.snapshot.account).restoredStop, "no stop said")
        val check = assertNotNull(e.app.signOutCheck())
        assertFalse(check.restoredStop, "no question about a backup file")
        e.files.deleted.clear()
        assertEquals(PlainResult.DONE, e.app.signOutConfirmed(check))
        assertFalse(name in e.files.deleted, "the stopped copy is not deleted")
        assertNotNull(e.files.caches[name]?.clientState(ItemStore.RESTORED_STOP), "it stays at rest with its mark")
    }

    private val allowed = setOf(WireRoute.ACCOUNT_KEYS, WireRoute.ACCOUNT_RECOVERY_REQUESTS, WireRoute.REFRESH, WireRoute.LOGOUT, WireRoute.END_SESSION)

    /** [besideAStoppedCopy], or the same bed over a copy at rest that is not stopped, where not [stopped]. */
    private suspend fun besideACopy(stopped: Boolean): Pair<Env, String> {
        if (stopped) return besideAStoppedCopy()
        val first = RestoredStopRig.env(crypto)
        first.copyAtRest()
        val name = first.cacheName()
        first.app.lock()
        first.app.close()
        first.secure.set(SessionKeeper.KEY, null)
        first.consent.on = false
        return RestoredStopRig.env(crypto, from = first) to name
    }

    private companion object {
        const val BOB = "bob@example.com"
    }

    /** Signs up [email] through the screens and confirms the kit, as [RestoredStopRig.signUp] does for its own address. */
    private suspend fun Env.signUpAs(email: String) {
        val a = app
        a.entry.openOwnServer(a.at())
        assertEquals(ServerResult.DONE, a.entry.submitServerAddress(a.at(), "h.example"))
        assertEquals(ServerResult.DONE, a.entry.confirmTrustGate(a.at()))
        assertEquals(ServerResult.DONE, a.entry.createAccountHere(a.at()))
        assertEquals(SignUpStartResult.DONE, a.entry.startSignUp(a.at(), email, true))
        assertEquals(CodeResult.DONE, a.entry.verifySignUpCode(a.at(), "482915"))
        assertEquals(CreateAccountResult.DONE, a.entry.createAccount(a.at(), NewAccountInput("", "Bob", RestoredStopRig.STRONG, true)))
        val kit = a.at<EntryScreen.Kit>()
        val doc = assertNotNull(a.kit.kitDocument(kit.kit))
        a.kit.proceedToConfirm(kit.kit)
        val confirm = a.at<EntryScreen.Kit>().kit
        assertEquals(KitConfirmResult.DONE, a.kit.confirmKit(confirm, confirm.groupsToType.map { doc.groups[it - 1] }))
    }

    /** From the first screen, a sign-in of [email] at this server, as [RestoredStopRig.signInAgain] does for its own. */
    private suspend fun Env.signInAgainAs(email: String): SignInAnswer {
        val a = app
        a.entry.openSignIn(a.at())
        a.entry.openPasswordSignIn(a.at())
        assertEquals(ServerResult.DONE, a.entry.chooseOwnServer(a.at(), server.origin))
        (a.snapshot.entry as? EntryScreen.TrustGate)?.let { assertEquals(ServerResult.DONE, a.entry.confirmTrustGate(it)) }
        return a.entry.submitSignIn(a.at(), email, RestoredStopRig.STRONG)
    }
}
