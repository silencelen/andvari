package io.silencelen.andvari.core.app.engine

import io.silencelen.andvari.core.app.content.ContentNoticeKind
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
import io.silencelen.andvari.core.app.engine.RestoredStopRig.copyAtRest
import io.silencelen.andvari.core.app.engine.RestoredStopRig.signInAgain
import io.silencelen.andvari.core.app.engine.RestoredStopRig.signUp
import io.silencelen.andvari.core.app.engine.RestoredStopRig.stoppedByMark
import io.silencelen.andvari.core.app.engine.RestoredStopRig.unlock
import io.silencelen.andvari.core.client.OriginCanon
import io.silencelen.andvari.core.client.session.SessionKeeper
import io.silencelen.andvari.core.crypto.createCryptoProvider
import io.silencelen.andvari.core.model.wire.WireRoute
import io.silencelen.andvari.core.client.net.WireResult
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The logins the phone caught ("Save to andvari?") wait in one save queue for every account on the phone, each sealed
 * to the account it was caught for. Each of four ends removes only the entries of the account that goes:
 * "Forget this server" those of every account of that server on this device, a deletion the server
 * confirmed, "Forget the earlier account" and a sign-out those of that account (a sign-out over a stopped copy whose
 * question was answered keeps them all). Another account's entries stay, sealed, for its next
 * sign-in; the published key goes only where it is the going account's own. And the content of one account neither
 * removes nor counts the entries sealed to another. The stand-in engine keeps no save queue beside its accounts and has
 * none of these ends that take it, so these cases run on the engine alone, on the phone's road.
 */
class EngineCaughtLoginsOfTheAccountThatGoesTest {
    private val crypto = createCryptoProvider()
    private val site = assertNotNull(ContentCapture.appSite("com.example.shop"))

    private val otherUser = "eeeeeeee-eeee-4eee-8eee-eeeeeeeeeeee"
    private val otherServer = "https://other.example"

    /** What the phone's autofill service does on "Save to andvari?": the login sealed into the queue to the account published. */
    private fun Env.capture(password: String): SaveQueued = ContentCapture.queue(queue, crypto, site, "caught@example.com", password, instance.now)

    /** An entry filed for [userId] at [origin], as the phone keeps one caught for that account (its seal is not read here). */
    private fun Env.entryOf(origin: String, userId: String): String {
        val id = SaveQueue.newId(crypto)
        val bytes = QueueEntries.encode(QueueEntry(origin = OriginCanon.canonicalOrigin(origin), userId = userId, sealed = "AAAA"))
        assertTrue(queue.add(id, bytes))
        return id
    }

    /** The accounts named outside the entries of the queue, as (origin, user id), sorted. */
    private fun Env.queuedFor(): List<Pair<String, String>> =
        queue.entries().values.map { assertNotNull(QueueEntries.decode(it)) }.map { it.origin to it.userId }.sortedBy { "${it.first}|${it.second}" }

    /** One entry of this account (caught while its key is published), one of another account at the same server, one of an account at another server. */
    private fun Env.threeEntries(): Triple<Pair<String, String>, Pair<String, String>, Pair<String, String>> {
        val (o, u) = account()
        assertEquals(SaveQueued.QUEUED, capture("caught-pass"))
        entryOf(o, otherUser)
        entryOf(otherServer, u)
        val own = OriginCanon.canonicalOrigin(o) to u
        val sameServer = OriginCanon.canonicalOrigin(o) to otherUser
        val elsewhere = OriginCanon.canonicalOrigin(otherServer) to u
        assertEquals(listOf(own, sameServer, elsewhere).sortedBy { "${it.first}|${it.second}" }, queuedFor(), "the three entries wait")
        return Triple(own, sameServer, elsewhere)
    }

    /**
     * "Forget this server" on a stopped copy: it asks first, and the first call removes nothing. Once confirmed, the
     * entries of every account of that server go, its own and another's; an entry of an account at another server stays,
     * sealed. The key goes: it is the forgotten account's.
     */
    @Test fun forgettingTheServerTakesOnlyTheEntriesOfItsAccounts() = runBlocking<Unit> {
        val e = RestoredStopRig.env(crypto)
        e.stoppedByMark()
        val (own, sameServer, elsewhere) = e.threeEntries()
        assertNotNull(e.queue.publication(), "the key is published")
        assertEquals(PlainResult.UNSENT_NOT_CONFIRMED, e.app.instance.forgetServer(assertNotNull(e.app.snapshot.instance)))
        assertEquals(listOf(own, sameServer, elsewhere).sortedBy { "${it.first}|${it.second}" }, e.queuedFor(), "unconfirmed: the three entries still wait")
        assertNotNull(e.queue.publication(), "unconfirmed: the key is still published")
        val check = assertNotNull(e.app.instance.forgetServerCheck(assertNotNull(e.app.snapshot.instance)))
        assertEquals(PlainResult.DONE, e.app.instance.forgetServerConfirmed(check))
        assertEquals(listOf(elsewhere), e.queuedFor(), "only the entry of the account at another server stays")
        assertNull(e.queue.publication(), "the forgotten account's key goes")
    }

    /**
     * "Forget this server" on a copy that is not stopped: the same. The twin is the first case: on a stopped copy.
     */
    @Test fun forgettingTheServerOfACopyNotStoppedTakesOnlyTheEntriesOfItsAccounts() = runBlocking<Unit> {
        val e = RestoredStopRig.env(crypto)
        e.copyAtRest()
        val (_, _, elsewhere) = e.threeEntries()
        assertEquals(PlainResult.DONE, e.app.instance.forgetServer(assertNotNull(e.app.snapshot.instance)))
        assertEquals(listOf(elsewhere), e.queuedFor())
        assertNull(e.queue.publication())
    }

    /**
     * The deletion of the account its server confirmed: only that account's entries go; another account's at the same
     * server and the one at another server stay, sealed.
     */
    @Test fun aConfirmedDeletionTakesOnlyTheDeletedAccountsEntries() = runBlocking<Unit> {
        val e = RestoredStopRig.env(crypto)
        e.copyAtRest()
        val (own, sameServer, elsewhere) = e.threeEntries()
        val personal = assertNotNull(e.app.keeper.established?.account?.personalVaultId)
        e.server.override[WireRoute.ACCOUNT_DELETE_PREVIEW] = WireResult.Ok(
            """{"blockers":[],"deletedVaults":["$personal"],"leftVaults":[],"memberships":[],"totpRequired":false}""", 200)
        e.server.override[WireRoute.ACCOUNT_DELETE] = WireResult.Ok("""{"deletedAt":1}""", 200)
        assertEquals(PlainResult.DONE, e.app.settings.openDeletion())
        assertEquals(DeletionResult.DONE, e.app.settings.deleteAccount(assertNotNull(e.app.snapshot.account?.deletion), EMAIL, STRONG, null))
        val left = e.queuedFor()
        assertTrue(own !in left, "the deleted account's entry goes")
        assertEquals(listOf(sameServer, elsewhere).sortedBy { "${it.first}|${it.second}" }, left, "the other accounts' entries stay")
    }

    /**
     * A sign-out of a copy that is not stopped: only the entries of the account signing out go, and its key; another
     * account's at the same server and one at another server stay, sealed, for that account's own next sign-in.
     */
    @Test fun aPlainSignOutTakesOnlyTheSigningOutAccountsEntries() = runBlocking<Unit> {
        val e = RestoredStopRig.env(crypto)
        e.copyAtRest()
        val (own, sameServer, elsewhere) = e.threeEntries()
        e.app.lock()
        assertNotNull(e.queue.publication(), "the key is published")
        assertEquals(PlainResult.DONE, e.app.signOutConfirmed(assertNotNull(e.app.signOutCheck())))
        val left = e.queuedFor()
        assertTrue(own !in left, "the entry of the account signing out goes")
        assertEquals(listOf(sameServer, elsewhere).sortedBy { "${it.first}|${it.second}" }, left, "the other accounts' entries stay")
        assertNull(e.queue.publication(), "the key of the account signing out goes")
    }

    /** The sign-out answered over a stopped copy keeps every entry, its own account's too, as it did before. */
    @Test fun theAnsweredSignOutOfAStoppedCopyKeepsEveryEntry() = runBlocking<Unit> {
        val e = RestoredStopRig.env(crypto)
        e.stoppedByMark()
        val (own, sameServer, elsewhere) = e.threeEntries()
        e.app.lock()
        val check = assertNotNull(e.app.signOutCheck())
        assertTrue(check.restoredStop, "the question asks about the backup file")
        assertEquals(PlainResult.DONE, e.app.signOutConfirmed(check))
        assertEquals(listOf(own, sameServer, elsewhere).sortedBy { "${it.first}|${it.second}" }, e.queuedFor(), "every entry waits")
    }

    /**
     * "Forget the earlier account on this device", for an account whose stopped copy this device holds: only that
     * account's entries go. The key published (none here: nobody is signed in) is not another account's to lose.
     */
    @Test fun forgettingTheEarlierAccountTakesOnlyItsEntries() = runBlocking<Unit> {
        val first = RestoredStopRig.env(crypto)
        first.stoppedByMark()
        val (own, sameServer, elsewhere) = first.threeEntries()
        first.app.lock()
        first.app.close()
        first.secure.set(SessionKeeper.KEY, null)
        val e = RestoredStopRig.env(crypto, from = first)
        e.instance.accounts.remove(EMAIL)
        RestoredStopRig.env(crypto, from = e, otherDevice = true).signUp()
        assertEquals(SignInAnswer.IDENTITY_FAULT, e.signInAgain())
        assertTrue(e.app.entry.askToForgetEarlierAccount(assertNotNull(e.app.snapshot.earlierAccount)))
        val confirm = assertNotNull(e.app.snapshot.earlierAccount)
        assertEquals(own.second, confirm.earlierUserId, "the earlier account is the one the entry was caught for")
        assertEquals(ForgetEarlierResult.FORGOTTEN, e.app.entry.forgetEarlierAccount(confirm))
        assertEquals(listOf(sameServer, elsewhere).sortedBy { "${it.first}|${it.second}" }, e.queuedFor(), "the other accounts' entries stay")
    }

    /**
     * The content of one account reads the queue and neither removes nor counts an entry sealed to another account: it
     * waits for that account's next sign-in. The twin, in the same bed first: an entry filed for this account that it
     * cannot open is removed and counted, said in the notice of kept records.
     */
    @Test fun anAccountsContentLeavesAnotherAccountsEntriesUncounted() = runBlocking<Unit> {
        val e = RestoredStopRig.env(crypto)
        e.copyAtRest()
        val (o, u) = e.account()
        e.app.lock()
        e.entryOf(o, u)
        e.unlock()
        val c = assertNotNull(e.app.content)
        c.syncQuietly()
        assertEquals(ContentNoticeKind.RECORDS, c.state.noticeKind, "twin: this account's entry it cannot open is counted")
        assertEquals(emptyList(), e.queuedFor(), "twin: and removed")
        c.dismissNotice()

        e.app.lock()
        e.entryOf(o, otherUser)
        e.entryOf(otherServer, u)
        e.unlock()
        val again = assertNotNull(e.app.content)
        again.syncQuietly()
        assertNotEquals(ContentNoticeKind.RECORDS, again.state.noticeKind, "another account's entries are not counted")
        assertEquals(2, e.queuedFor().size, "nor removed")
    }
}
