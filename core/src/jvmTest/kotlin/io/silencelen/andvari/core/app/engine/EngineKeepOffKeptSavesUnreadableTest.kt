package io.silencelen.andvari.core.app.engine

import io.silencelen.andvari.core.app.AppPhase
import io.silencelen.andvari.core.app.AppPlatform
import io.silencelen.andvari.core.app.CopyKey
import io.silencelen.andvari.core.app.CopyLine
import io.silencelen.andvari.core.app.FillSnapshotStore
import io.silencelen.andvari.core.app.InMemorySaveQueue
import io.silencelen.andvari.core.app.KeepOffCheck
import io.silencelen.andvari.core.app.PlainResult
import io.silencelen.andvari.core.app.content.ContentStores
import io.silencelen.andvari.core.app.content.KeptStorage
import io.silencelen.andvari.core.app.content.StrictRecordStore
import io.silencelen.andvari.core.app.engine.RestoredStopRig.copyAtRest
import io.silencelen.andvari.core.app.engine.RestoredStopRig.stoppedByMark
import io.silencelen.andvari.core.client.MemoryDeviceState
import io.silencelen.andvari.core.client.items.ItemCacheNames
import io.silencelen.andvari.core.client.onboard.FakeInstance
import io.silencelen.andvari.core.client.session.BearerTransport
import io.silencelen.andvari.core.crypto.createCryptoProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNotSame
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

/**
 * On a computer, "Keep me signed in" turned off over the account's record of saves kept to finish later: the switch-off
 * would delete unsent work it has not read, so the app interface asks first, in the question a stopped copy gets. Open,
 * when the record cannot be read, with the open line; a record that reads asks nothing (it is carried into memory).
 * Locked, when the record lies at rest at all, read or not, with the locked line. A stopped copy with such a record gets
 * one question: the stopped copy's line first, unchanged, then the open line. The lines are the approved texts, copied in
 * as literals.
 */
class EngineKeepOffKeptSavesUnreadableTest {
    private companion object {
        /** The approved line while the vault is open and a record of unfinished work cannot be read. */
        const val OPEN_LINE = "andvari can't read some saves, changes or messages this computer kept for later, so it can't tell what's waiting. Turning this off deletes them for good, and a backup file doesn't have them. Cancel to keep them here."

        /** The approved line while the vault is locked and a record of unfinished work lies on this computer. */
        const val LOCKED_LINE = "While the vault is locked, andvari can't tell what saves, changes or messages this computer kept for later. Turning this off now deletes them for good. To keep them, cancel and unlock first."
    }

    private val crypto = createCryptoProvider()

    /** The rig's records, but the kept saves' record fails its strict read while [unreadable], as a file that is there and cannot be read. */
    private class UnreadableSaves(private val inner: RestoredStopRig.Records) : KeptStorage by inner {
        @Volatile
        var unreadable = false

        override fun record(name: String): FillSnapshotStore {
            val base = inner.record(name)
            return if (name.endsWith(ContentStores.KEPT_SAVES)) Strict(base) else base
        }

        /** A store that swallows the failure in its plain read and says it through the strict one, as a computer's file does. */
        private inner class Strict(private val base: FillSnapshotStore) : FillSnapshotStore by base, StrictRecordStore {
            override fun readOrThrow(): ByteArray? = if (unreadable) throw java.io.IOException("the kept record is there but could not be read") else base.read()

            override fun read(): ByteArray? = if (unreadable) null else base.read()
        }
    }

    private class Rig(val e: RestoredStopRig.Env, val saves: UnreadableSaves)

    /** A computer's process over [UnreadableSaves], built as the rig builds one. */
    private fun rig(): Rig {
        val records = RestoredStopRig.Records()
        val saves = UnreadableSaves(records)
        val instance = FakeInstance(crypto)
        val server = RestoredStopRig.Server(instance)
        val files = RestoredStopRig.Files()
        val state = MemoryDeviceState()
        val secure = MemoryDeviceState()
        val queue = InMemorySaveQueue()
        val consent = RestoredStopRig.Consent()
        val stop = RestoredStopRig.Stop()
        val engine = AppEngine(AppPlatform.LINUX, "Device", BearerTransport(mapOf(instance.origin to server)),
            RestoredStopRig.Stoppable(state, stop), RestoredStopRig.Stoppable(secure, stop), crypto,
            { instance.now }, baked = null, storeBuild = false, stores = null, main = Dispatchers.Unconfined, work = Dispatchers.Unconfined,
            cacheFiles = files, keepsAtRest = { consent.on }, contentStores = ContentStores(crypto, saves, queue), keyWrap = null, clocks = null)
        val app = EngineDesktopAppApi(engine).also { it.start() }
        return Rig(RestoredStopRig.Env(instance, server, files, state, secure, records, queue, consent, app, stop), saves)
    }

    private fun Rig.desktop() = assertIs<EngineDesktopAppApi>(e.app)

    /** The open account's record of kept saves, written so that it is there. */
    private fun Rig.keptSavesThere() {
        val v = assertNotNull(e.app.vault)
        saves.record(ItemCacheNames.keptPrefix(crypto, v.origin, v.userId) + ContentStores.KEPT_SAVES).write("kept".encodeToByteArray())
    }

    /**
     * The question's own paragraph for unfinished work it has not read, beside a stopped copy's line. It is a new
     * property, so it is read by its name, workLine, through reflection: this test then compiles on code that does not
     * have it yet, and fails there: a missing property throws here, and no default ever stands in for it.
     */
    private fun workLine(c: KeepOffCheck): CopyLine? {
        val getter = c.javaClass.methods.firstOrNull { it.name == "getWorkLine" && it.parameterCount == 0 } ?: throw AssertionError("the question has no paragraph for unfinished work it has not read (workLine): a missing property fails this test, and no default stands in for it")
        return getter.invoke(c) as CopyLine?
    }

    /** Open, the copy at rest not stopped, the record unreadable: asked, with the open line alone. */
    @Test fun anOpenCopyNotStoppedOverAnUnreadableKeptSavesRecordIsAskedWithTheOpenLine() = runBlocking<Unit> {
        val r = rig()
        r.e.copyAtRest()
        r.keptSavesThere()
        assertNull(r.desktop().keepOffCheck(), "a record that reads, the vault open: nothing asked")
        r.saves.unreadable = true
        val ask = assertNotNull(r.desktop().keepOffCheck(), "the record cannot be read: the switch-off would delete it, so it is asked first")
        assertEquals(OPEN_LINE, ask.line.english)
        assertFalse(ask.locked)
        assertNull(ask.countLine, "no count: nothing goes with the copy")
        assertNull(workLine(ask), "one line, not the same line twice")
        assertSame(ask, r.desktop().keepOffCheck(), "the same question while it holds")
        assertEquals(PlainResult.DONE, r.desktop().keepOffConfirmed(ask))
    }

    /** The question on show no longer holds once the record reads again: confirming it is refused. */
    @Test fun aConfirmationOfAQuestionThatNoLongerHoldsIsRefused() = runBlocking<Unit> {
        val r = rig()
        r.e.copyAtRest()
        r.keptSavesThere()
        r.saves.unreadable = true
        val ask = assertNotNull(r.desktop().keepOffCheck())
        r.saves.unreadable = false
        assertNull(r.desktop().keepOffCheck(), "it reads again: nothing to ask")
        assertEquals(PlainResult.STALE, r.desktop().keepOffConfirmed(ask))
    }

    /** Locked, the copy at rest not stopped, a record that reads at rest: nothing can be read while locked, so it is asked, as locked. */
    @Test fun lockedOverAReadableKeptSavesRecordAtRestIsAskedWithTheLockedLine() = runBlocking<Unit> {
        val r = rig()
        r.e.copyAtRest()
        r.keptSavesThere()
        r.e.app.lock()
        assertEquals(AppPhase.LOCKED, r.e.app.snapshot.phase)
        val ask = assertNotNull(r.desktop().keepOffCheck(), "locked, a record at rest: asked first")
        assertTrue(ask.locked)
        assertEquals(LOCKED_LINE, ask.line.english)
        assertNull(workLine(ask), "one line, not the same line twice")
    }

    /** Locked, the record there and unreadable: asked the same way, with the locked line. */
    @Test fun lockedOverAnUnreadableKeptSavesRecordIsAskedWithTheLockedLine() = runBlocking<Unit> {
        val r = rig()
        r.e.copyAtRest()
        r.keptSavesThere()
        r.saves.unreadable = true
        r.e.app.lock()
        assertEquals(AppPhase.LOCKED, r.e.app.snapshot.phase)
        val ask = assertNotNull(r.desktop().keepOffCheck(), "locked: asked the same")
        assertTrue(ask.locked)
        assertEquals(LOCKED_LINE, ask.line.english)
    }

    /** Open, a record that reads is carried into memory at the switch-off: nothing is asked. */
    @Test fun anOpenReadableKeptSavesRecordAsksNothing() = runBlocking<Unit> {
        val r = rig()
        r.e.copyAtRest()
        r.keptSavesThere()
        assertNull(r.desktop().keepOffCheck())
    }

    /** A stopped copy and an unreadable record: one question, the stopped copy's line as before, then the open line. */
    @Test fun aStoppedCopyWithAnUnreadableRecordGetsOneQuestionWithTheStoppedLineThenTheOpenLine() = runBlocking<Unit> {
        val r = rig()
        r.e.stoppedByMark()
        r.keptSavesThere()
        val stopped = assertNotNull(r.desktop().keepOffCheck())
        assertEquals(CopyKey.RESTORED_KEEP_OFF_OPEN, stopped.line.key)
        r.saves.unreadable = true
        val both = assertNotNull(r.desktop().keepOffCheck())
        assertNotSame(stopped, both, "a new question: what it says changed")
        assertEquals(CopyKey.RESTORED_KEEP_OFF_OPEN, both.line.key, "the stopped copy's line first")
        assertEquals(stopped.line.english, both.line.english, "unchanged")
        assertTrue(both.backupOffered)
        assertEquals(OPEN_LINE, workLine(both)?.english, "then the open line as its own paragraph")
        r.saves.unreadable = false
        assertNull(workLine(assertNotNull(r.desktop().keepOffCheck())), "a record that reads adds no line")
    }
}
