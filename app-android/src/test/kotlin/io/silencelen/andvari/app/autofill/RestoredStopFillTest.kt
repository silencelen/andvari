package io.silencelen.andvari.app.autofill

import io.silencelen.andvari.app.trust.AndroidSaveQueue
import io.silencelen.andvari.app.trust.BuildConstants
import io.silencelen.andvari.app.trust.TrustModel
import io.silencelen.andvari.core.app.ActionResult
import io.silencelen.andvari.core.app.AppPhase
import io.silencelen.andvari.core.app.AppPlatform
import io.silencelen.andvari.core.app.content.ContentCopy
import io.silencelen.andvari.core.app.content.FakeVaultContent
import io.silencelen.andvari.core.app.fake.FakeAppApi
import io.silencelen.andvari.core.app.fake.FakeScene
import io.silencelen.andvari.core.app.fake.FakeScenes
import io.silencelen.andvari.core.client.autofill.FillTarget
import io.silencelen.andvari.core.crypto.createCryptoProvider
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import java.io.File
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * What autofill does from a copy stopped at a jump of the server's change counter: it fills from the copy, a pick is
 * recorded by the content, the open stopped copy takes no new login, the locked phone (which cannot tell) still captures
 * one into the queue beside the copy, and the open copy neither saves nor drops a capture while it is stopped.
 */
class RestoredStopFillTest {
    private val chrome = "com.android.chrome"

    private fun stopped(): Pair<FakeAppApi, TrustModel> {
        val api = FakeScenes.onPlatform(AppPlatform.ANDROID, FakeScene.LOCKED)
        val m = TrustModel(api, CoroutineScope(Dispatchers.Unconfined), BuildConstants.JOIN_BASE, { 0L })
        m.run({ unlock(assertNotNull(snapshot.locked), FakeScenes.PASSWORD) })
        assertEquals(AppPhase.UNLOCKED, api.snapshot.phase)
        assertNotNull(api.fakeContent).seedLogin(FakeVaultContent.PERSONAL_VAULT_ID, "Bank", "me", "bank-pass-1", "https://bank.example")
        api.script.jumpStopsTheCopy()
        m.onSnapshot(api.snapshot)
        return api to m
    }

    private fun creds() = SavedCredentials(username = "me@example.com", password = "hunter2-secret", webDomain = null, appPackage = "com.example.app", webScheme = null)

    @Test
    fun aStoppedCopyIsFilledFrom() {
        val (api, _) = stopped()
        val c = assertNotNull(api.content)
        assertTrue(c.state.serverStopped)
        assertIs<ContentFillSession.Access.Open>(ContentFillSession.accessOf(api.snapshot, c))
        val offers = ContentFill.offersFor(c, listOf(FillTarget(webHost = "bank.example", packageName = chrome)), listOf("bank.example"), cards = false)
        assertEquals(listOf("Bank"), offers.map { it.doc.name })
        assertEquals("bank-pass-1", ContentFill.release(c, offers.single().itemId)?.doc?.login?.password)
    }

    /** A pick is recorded by the content (in the fake, its host's list); the engine's ledger sends nothing while halted. */
    @Test
    fun aPickFromAStoppedCopyIsRecordedByTheContent() {
        val (api, _) = stopped()
        val c = assertNotNull(api.content)
        val fake = assertNotNull(api.fakeContent)
        val id = ContentFill.offersFor(c, listOf(FillTarget(webHost = "bank.example", packageName = chrome)), listOf("bank.example"), cards = false).single().itemId
        assertEquals(emptyList(), fake.recordedUses)
        ContentFill.recordPicked(c, listOf(id), 0L)
        assertEquals(listOf(id), fake.recordedUses)
        // The engine's ledger round trip refuses while the item engine is halted, as the content's own comment says.
        val vault = File("../core/src/commonMain/kotlin/io/silencelen/andvari/core/app/engine/EngineVault.kt").readText()
        assertTrue("SessionUsage(client, keys, crypto, userId) { items.halted }" in vault)
    }

    /** Open, a stopped copy takes no save and says "not now"; locked, the phone cannot tell, and takes one. */
    @Test
    fun aStoppedCopyTakesNoSaveUnlockedAndOneLocked() {
        val (forked, fm) = stopped()
        forked.script.cardForked()
        fm.onSnapshot(forked.snapshot)
        assertFalse(AutofillSave.sessionTakesSaves(forked.snapshot), "a fork takes none")

        val (api, m) = stopped()
        assertFalse(AutofillSave.sessionTakesSaves(api.snapshot), "unlocked and stopped")
        assertEquals(AutofillSave.Outcome.NOT_NOW, AutofillSave.saveSession(api.snapshot).refusedAs)
        m.act { lock() }
        assertEquals(AppPhase.LOCKED, api.snapshot.phase)
        assertTrue(AutofillSave.sessionTakesSaves(api.snapshot), "locked and stopped")
        assertNull(AutofillSave.saveSession(api.snapshot).refusedAs)
    }

    /** A session the server ended over a stopped copy takes none, locked or open read-only, as before the stop. */
    @Test
    fun anEndedSessionWithTheStopTakesNoSave() {
        val (api, m) = stopped()
        api.script.sessionEndedByServer()
        m.onSnapshot(api.snapshot)
        assertTrue(assertNotNull(api.snapshot.locked).signedOutByServer)
        assertFalse(AutofillSave.sessionTakesSaves(api.snapshot), "locked, ended by the server")
        assertEquals(AutofillSave.Outcome.NOT_NOW, AutofillSave.saveSession(api.snapshot).refusedAs)
        m.run({ unlock(assertNotNull(snapshot.locked), FakeScenes.PASSWORD) })
        m.onSnapshot(api.snapshot)
        assertEquals(AppPhase.UNLOCKED, api.snapshot.phase)
        assertTrue(assertNotNull(api.snapshot.account).signedOutByServer, "open read-only")
        assertFalse(AutofillSave.sessionTakesSaves(api.snapshot), "open read-only, ended by the server")
    }

    /**
     * Unlocked over a copy stopped at a jump of the server's counter, "Save to andvari?" takes no new login and says
     * "not now"; the same open copy before the stop takes it.
     */
    @Test
    fun anOpenStoppedCopyTakesNoNewLogin() {
        val api = FakeScenes.onPlatform(AppPlatform.ANDROID, FakeScene.LOCKED)
        val m = TrustModel(api, CoroutineScope(Dispatchers.Unconfined), BuildConstants.JOIN_BASE, { 0L })
        m.run({ unlock(assertNotNull(snapshot.locked), FakeScenes.PASSWORD) })
        assertEquals(AppPhase.UNLOCKED, api.snapshot.phase)
        assertTrue(AutofillSave.sessionTakesSaves(api.snapshot), "before the stop: the session takes saves")
        assertNull(AutofillSave.saveSession(api.snapshot).refusedAs)

        api.script.jumpStopsTheCopy()
        m.onSnapshot(api.snapshot)
        assertTrue(assertNotNull(api.snapshot.account).restoredStop.isNotEmpty(), "stopped")
        assertFalse(assertNotNull(api.snapshot.account).serverStopped)
        assertEquals(AutofillSave.Outcome.NOT_NOW, AutofillSave.saveSession(api.snapshot).refusedAs)
        assertFalse(AutofillSave.sessionTakesSaves(api.snapshot))
    }

    /**
     * A capture queued beside a stopped copy: the copy does not read the queue while it is stopped, so the capture is
     * neither saved into it nor listed nor dropped, and acting on the queue is refused with the stopped server's line.
     * Such a capture is one the locked phone took (it cannot tell that the copy is stopped).
     */
    @Test
    fun aCaptureQueuedBesideAStoppedCopyWaitsUntouched() {
        val crypto = createCryptoProvider()
        val dir = Files.createTempDirectory("andvari-restored-fill").toFile()
        val q = AndroidSaveQueue(File(dir, "save-queue"))
        val c = FakeVaultContent(crypto, q)
        assertEquals(ActionResult.Ok, runBlocking { c.readSaveQueue() }, "the key is published")
        assertNotNull(q.publication())
        c.stopAtJump()
        assertTrue(c.state.serverStopped)
        val signedIn = AutofillSave.SaveSession(null, AutofillSave.Outcome.REFUSED)
        assertEquals(AutofillSave.Outcome.QUEUED, AutofillSave.capture(q, crypto, creds(), false, signedIn, 1_000L))
        assertEquals(1, q.entries().size)
        val refused = assertIs<ActionResult.Failed>(runBlocking { c.readSaveQueue() })
        assertEquals(ContentCopy.SERVER_STOPPED, refused.message)
        runBlocking { c.refresh() }
        assertEquals(emptyList(), c.state.pendingSaves, "not listed")
        assertFalse(c.state.items.any { it.name.contains("example") }, "not saved into the copy")
        assertEquals(1, q.entries().size, "not dropped")
    }
}
