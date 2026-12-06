package io.silencelen.andvari.core.app.engine

import io.silencelen.andvari.core.app.DeletionResult
import io.silencelen.andvari.core.app.ForgetEarlierResult
import io.silencelen.andvari.core.app.PlainResult
import io.silencelen.andvari.core.app.SaveQueue
import io.silencelen.andvari.core.app.SaveQueued
import io.silencelen.andvari.core.app.SignInAnswer
import io.silencelen.andvari.core.app.content.ContentCapture
import io.silencelen.andvari.core.app.content.QueueEntries
import io.silencelen.andvari.core.app.content.QueueEntry
import io.silencelen.andvari.core.app.engine.RestoredStopRig.EMAIL
import io.silencelen.andvari.core.app.engine.RestoredStopRig.Env
import io.silencelen.andvari.core.app.engine.RestoredStopRig.STRONG
import io.silencelen.andvari.core.app.engine.RestoredStopRig.account
import io.silencelen.andvari.core.app.engine.RestoredStopRig.cache
import io.silencelen.andvari.core.app.engine.RestoredStopRig.copyAtRest
import io.silencelen.andvari.core.app.engine.RestoredStopRig.signInAgain
import io.silencelen.andvari.core.app.engine.RestoredStopRig.signUp
import io.silencelen.andvari.core.app.engine.RestoredStopRig.stoppedByMark
import io.silencelen.andvari.core.app.engine.RestoredStopRig.unlock
import io.silencelen.andvari.core.client.OriginCanon
import io.silencelen.andvari.core.client.items.CopyDeletion
import io.silencelen.andvari.core.client.net.WireResult
import io.silencelen.andvari.core.client.session.PolicyWipeMarks
import io.silencelen.andvari.core.client.session.SessionKeeper
import io.silencelen.andvari.core.crypto.createCryptoProvider
import io.silencelen.andvari.core.model.wire.WireRoute
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * An end of one account that the app's own stop cut part-way is finished at the next start (or at the next confirmation
 * of the same forgetting), and that finish takes of the logins the phone caught what the same end takes when nothing cuts
 * it: the going account's entries, or those of every account of a forgotten server; another
 * account's stay, sealed, and that account still opens them. Where the finish keeps a stopped copy held, it takes none,
 * and the person's confirmed end then takes the going account's.
 */
class EngineCaughtLoginsAfterACutEndTest {
    private val crypto = createCryptoProvider()
    private val site = assertNotNull(ContentCapture.appSite("com.example.shop"))

    /** The account whose end was cut, held on this device beside the account signed in. */
    private val going = "dddddddd-dddd-4ddd-8ddd-dddddddddddd"
    private val otherUser = "eeeeeeee-eeee-4eee-8eee-eeeeeeeeeeee"
    private val otherServer = "https://other.example"
    private val goingEmail = "dora@example.com"

    private fun Env.capture(password: String): SaveQueued = ContentCapture.queue(queue, crypto, site, "caught@example.com", password, instance.now)

    private fun Env.entryOf(origin: String, userId: String) {
        val bytes = QueueEntries.encode(QueueEntry(origin = OriginCanon.canonicalOrigin(origin), userId = userId, sealed = "AAAA"))
        assertTrue(queue.add(SaveQueue.newId(crypto), bytes))
    }

    private fun Env.queuedFor(): List<Pair<String, String>> =
        queue.entries().values.map { assertNotNull(QueueEntries.decode(it)) }.map { it.origin to it.userId }.sortedBy { "${it.first}|${it.second}" }

    private fun sorted(vararg p: Pair<String, String>) = p.toList().sortedBy { "${it.first}|${it.second}" }

    private class Bed(val staying: Pair<String, String>, val goingHere: Pair<String, String>, val goingThere: Pair<String, String>, val elsewhere: Pair<String, String>)

    /**
     * The account signed in ([Bed.staying], a login really caught for it), and the going account's entries at this server
     * and at another one, and an entry of a third account at that other server.
     */
    private fun Env.bed(): Bed {
        val (o, u) = account()
        assertEquals(SaveQueued.QUEUED, capture("caught-pass"))
        entryOf(o, going)
        entryOf(otherServer, going)
        entryOf(otherServer, otherUser)
        val c = OriginCanon.canonicalOrigin(o)
        val x = OriginCanon.canonicalOrigin(otherServer)
        val b = Bed(c to u, c to going, x to going, x to otherUser)
        assertEquals(sorted(b.staying, b.goingHere, b.goingThere, b.elsewhere), queuedFor(), "four entries wait")
        return b
    }

    /** The app's own stop: this process ends with the vault locked, and [plant] is what the cut end left at rest. */
    private fun Env.restartAfter(plant: Env.() -> Unit): Env {
        app.lock()
        plant()
        app.close()
        return RestoredStopRig.env(crypto, from = this)
    }

    /** The account signed in opens its caught login at its next unlock: the entry is read and saved, and goes from the queue. */
    private suspend fun Env.opensItsOwn(b: Bed) {
        unlock()
        val c = assertNotNull(app.content)
        c.syncQuietly()
        assertEquals(1, c.state.appliedSaves.size + c.state.pendingSaves.size, "the caught login is offered to its account")
        assertTrue(b.staying !in queuedFor(), "and leaves the queue")
    }

    // ---- the roads that finish an end after the app's stop ----

    /** A deletion of the going account, cut after its own end was recorded: the start takes only that account's entries. */
    @Test fun aCutDeletionFinishedAtTheStartTakesOnlyTheDeletedAccountsEntries() = runBlocking<Unit> {
        val e = RestoredStopRig.env(crypto)
        e.copyAtRest()
        val b = e.bed()
        val o = e.account().first
        val next = e.restartAfter {
            app.noteHeld(o, going)
            state.set(SessionKeeper.OWN_ENDS_KEY, "$o|$going|${SessionKeeper.OWN_END_DELETED}")
        }
        assertEquals(sorted(b.staying, b.goingThere, b.elsewhere), next.queuedFor())
        next.opensItsOwn(b)
    }

    /** "Forget this server" of the going account's server, cut after its own end was recorded: that server's entries go. */
    @Test fun aCutForgettingOfAServerFinishedAtTheStartTakesOnlyThatServersEntries() = runBlocking<Unit> {
        val e = RestoredStopRig.env(crypto)
        e.copyAtRest()
        val b = e.bed()
        val next = e.restartAfter {
            app.noteHeld(otherServer, going)
            state.set(SessionKeeper.OWN_ENDS_KEY, "${OriginCanon.canonicalOrigin(otherServer)}|$going|${SessionKeeper.OWN_END_FORGOTTEN}")
        }
        assertEquals(sorted(b.staying, b.goingHere), next.queuedFor())
        next.opensItsOwn(b)
    }

    /** A sign-out of the going account, cut after its own end was recorded: the start takes only that account's entries. */
    @Test fun aCutSignOutFinishedAtTheStartTakesOnlyTheSigningOutAccountsEntries() = runBlocking<Unit> {
        val e = RestoredStopRig.env(crypto)
        e.copyAtRest()
        val b = e.bed()
        val o = e.account().first
        val next = e.restartAfter {
            app.noteHeld(o, going)
            state.set(SessionKeeper.OWN_ENDS_KEY, "$o|$going")
        }
        assertEquals(sorted(b.staying, b.goingThere, b.elsewhere), next.queuedFor())
        next.opensItsOwn(b)
    }

    /** A sign-out's wipe that waited behind a policy's run when the app stopped: made at the start, for that account only. */
    @Test fun aSignOutsWipeLeftByAStopTakesOnlyTheSigningOutAccountsEntries() = runBlocking<Unit> {
        val e = RestoredStopRig.env(crypto)
        e.copyAtRest()
        val b = e.bed()
        val o = e.account().first
        val next = e.restartAfter { PolicyWipeMarks(state).ownWipeWaits(o, going, CopyDeletion.SIGNED_OUT.name) }
        assertEquals(sorted(b.staying, b.goingThere, b.elsewhere), next.queuedFor())
        next.opensItsOwn(b)
    }

    /** A deletion's wipe that waited behind a policy's run when the app stopped: made at the start, for that account only. */
    @Test fun aDeletionsWipeLeftByAStopTakesOnlyTheDeletedAccountsEntries() = runBlocking<Unit> {
        val e = RestoredStopRig.env(crypto)
        e.copyAtRest()
        val b = e.bed()
        val o = e.account().first
        val next = e.restartAfter { PolicyWipeMarks(state).ownWipeWaits(o, going, CopyDeletion.ACCOUNT_DELETED.name) }
        assertEquals(sorted(b.staying, b.goingThere, b.elsewhere), next.queuedFor())
        next.opensItsOwn(b)
    }

    /** A forgetting's wipe that waited behind a policy's run when the app stopped: made at the start, for that account only. */
    @Test fun aForgettingsWipeLeftByAStopTakesOnlyTheForgottenAccountsEntries() = runBlocking<Unit> {
        val e = RestoredStopRig.env(crypto)
        e.copyAtRest()
        val b = e.bed()
        val o = e.account().first
        val next = e.restartAfter { PolicyWipeMarks(state).ownWipeWaits(o, going, CopyDeletion.FORGOT_SERVER.name) }
        assertEquals(sorted(b.staying, b.goingThere, b.elsewhere), next.queuedFor())
        next.opensItsOwn(b)
    }

    /** "Forget the earlier account", cut after the keeper forgot it: the start finishes it and takes only its entries. */
    @Test fun aCutForgettingOfAnEarlierAccountFinishedAtTheStartTakesOnlyItsEntries() = runBlocking<Unit> {
        val e = RestoredStopRig.env(crypto)
        e.copyAtRest()
        val b = e.bed()
        val o = e.account().first
        val next = e.restartAfter { state.set(EngineAppApi.FORGETTING_KEY, """[["$o","$goingEmail","$going","tie:no","$o"]]""") }
        assertEquals(null, next.state.get(EngineAppApi.FORGETTING_KEY), "the forgetting is finished")
        assertEquals(sorted(b.staying, b.goingThere, b.elsewhere), next.queuedFor())
        next.opensItsOwn(b)
    }

    /**
     * The earlier account's own forgetting confirmed while a cut forgetting of another account under the same address
     * still stands: that one is finished first, and takes only its own entries; then the confirmed one takes its own.
     */
    @Test fun aCutForgettingFinishedByTheNextConfirmationTakesOnlyItsEntries() = runBlocking<Unit> {
        val first = RestoredStopRig.env(crypto)
        first.copyAtRest()
        val (o, u) = first.account()
        assertEquals(SaveQueued.QUEUED, first.capture("caught-pass"))
        first.entryOf(o, going)
        first.entryOf(o, otherUser)
        first.entryOf(otherServer, otherUser)
        first.app.lock()
        first.app.close()
        first.secure.set(SessionKeeper.KEY, null)
        val e = RestoredStopRig.env(crypto, from = first)
        e.instance.accounts.remove(EMAIL)
        RestoredStopRig.env(crypto, from = e, otherDevice = true).signUp()
        assertEquals(SignInAnswer.IDENTITY_FAULT, e.signInAgain())
        assertTrue(e.app.entry.askToForgetEarlierAccount(assertNotNull(e.app.snapshot.earlierAccount)))
        val confirm = assertNotNull(e.app.snapshot.earlierAccount)
        assertEquals(u, confirm.earlierUserId)
        e.state.set(EngineAppApi.FORGETTING_KEY, """[["$o","${confirm.emailNorm}","$going","tie:no","$o"]]""")
        assertEquals(ForgetEarlierResult.FORGOTTEN, e.app.entry.forgetEarlierAccount(confirm))
        val c = OriginCanon.canonicalOrigin(o)
        assertEquals(sorted(c to otherUser, OriginCanon.canonicalOrigin(otherServer) to otherUser), e.queuedFor())
    }

    // ---- a road that keeps a stopped copy held takes none ----

    /**
     * A wipe left by a stop over the account's own stopped copy: the start keeps the copy held and takes none of the
     * entries. The person's confirmed "Forget this server" then takes that server's, and only those.
     */
    @Test fun aWipeLeftOverAStoppedCopyTakesNoneUntilThePersonConfirms() = runBlocking<Unit> {
        val e = RestoredStopRig.env(crypto)
        e.stoppedByMark()
        val b = e.bed()
        val (o, u) = e.account()
        val next = e.restartAfter { PolicyWipeMarks(state).ownWipeWaits(o, u, CopyDeletion.FORGOT_SERVER.name) }
        assertEquals(sorted(b.staying, b.goingHere, b.goingThere, b.elsewhere), next.queuedFor(), "none taken")
        assertNotNull(next.cache(), "the stopped copy stays at rest")
        next.unlock()
        val check = assertNotNull(next.app.instance.forgetServerCheck(assertNotNull(next.app.snapshot.instance)))
        assertTrue(check.restoredStop)
        assertEquals(PlainResult.DONE, next.app.instance.forgetServerConfirmed(check))
        assertEquals(sorted(b.goingThere, b.elsewhere), next.queuedFor())
    }

    // ---- the same ends, not cut ----

    /** The twin of the cut deletion: the deletion the server confirmed, not cut, takes only the deleted account's entries. */
    @Test fun aDeletionNotCutTakesOnlyTheDeletedAccountsEntries() = runBlocking<Unit> {
        val e = RestoredStopRig.env(crypto)
        e.copyAtRest()
        val b = e.bed()
        val personal = assertNotNull(e.app.keeper.established?.account?.personalVaultId)
        e.server.override[WireRoute.ACCOUNT_DELETE_PREVIEW] = WireResult.Ok(
            """{"blockers":[],"deletedVaults":["$personal"],"leftVaults":[],"memberships":[],"totpRequired":false}""", 200)
        e.server.override[WireRoute.ACCOUNT_DELETE] = WireResult.Ok("""{"deletedAt":1}""", 200)
        assertEquals(PlainResult.DONE, e.app.settings.openDeletion())
        assertEquals(DeletionResult.DONE, e.app.settings.deleteAccount(assertNotNull(e.app.snapshot.account?.deletion), EMAIL, STRONG, null))
        assertEquals(sorted(b.goingHere, b.goingThere, b.elsewhere), e.queuedFor())
    }

    /** The twin of the cut forgetting of a server: "Forget this server", not cut, takes that server's entries only. */
    @Test fun aForgettingOfTheServerNotCutTakesOnlyThatServersEntries() = runBlocking<Unit> {
        val e = RestoredStopRig.env(crypto)
        e.copyAtRest()
        val b = e.bed()
        assertEquals(PlainResult.DONE, e.app.instance.forgetServer(assertNotNull(e.app.snapshot.instance)))
        assertEquals(sorted(b.goingThere, b.elsewhere), e.queuedFor())
    }

    /**
     * The twin of the cut forgettings of an earlier account, and the case found red: the earlier account's copy is not
     * stopped; its forgetting takes its own entries and no other account's, at its server or at another.
     */
    @Test fun aForgettingOfAnEarlierAccountNotCutTakesOnlyItsEntries() = runBlocking<Unit> {
        val first = RestoredStopRig.env(crypto)
        first.copyAtRest()
        val (o, u) = first.account()
        assertEquals(SaveQueued.QUEUED, first.capture("caught-pass"))
        first.entryOf(o, otherUser)
        first.entryOf(otherServer, u)
        first.entryOf(otherServer, otherUser)
        first.app.lock()
        first.app.close()
        first.secure.set(SessionKeeper.KEY, null)
        val e = RestoredStopRig.env(crypto, from = first)
        e.instance.accounts.remove(EMAIL)
        RestoredStopRig.env(crypto, from = e, otherDevice = true).signUp()
        assertEquals(SignInAnswer.IDENTITY_FAULT, e.signInAgain())
        assertTrue(e.app.entry.askToForgetEarlierAccount(assertNotNull(e.app.snapshot.earlierAccount)))
        val confirm = assertNotNull(e.app.snapshot.earlierAccount)
        assertEquals(u, confirm.earlierUserId)
        assertEquals(ForgetEarlierResult.FORGOTTEN, e.app.entry.forgetEarlierAccount(confirm))
        val c = OriginCanon.canonicalOrigin(o)
        val x = OriginCanon.canonicalOrigin(otherServer)
        assertEquals(sorted(c to otherUser, x to u, x to otherUser), e.queuedFor())
    }
}
