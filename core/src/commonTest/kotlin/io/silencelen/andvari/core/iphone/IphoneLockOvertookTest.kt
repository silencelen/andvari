package io.silencelen.andvari.core.iphone

import io.silencelen.andvari.core.app.AppApi
import io.silencelen.andvari.core.app.AppPhase
import io.silencelen.andvari.core.app.AppSnapshot
import io.silencelen.andvari.core.app.PlainResult
import io.silencelen.andvari.core.app.fake.FakeAppApi
import io.silencelen.andvari.core.app.fake.FakeScene
import io.silencelen.andvari.core.crypto.KeysGoneException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The fake, whose snapshots reach the model's subscription only when the case delivers them, as the main queue would later. */
internal class LateSnapshots(val fake: FakeAppApi) : AppApi by fake {
    private val flow = MutableStateFlow(fake.snapshot)

    override val snapshots: StateFlow<AppSnapshot> get() = flow

    fun deliver() {
        flow.value = fake.snapshot
    }
}

class IphoneLockOvertookTest {
    /**
     * Attack: a lock overtakes work while the vault still shows open, and what the model holds outlives it until the
     * next snapshot is drawn: the kit's groups stay readable and the open vault's content is still handed. The lock the
     * model makes for it is its own lock, in the same call: the kit's hold is wiped and no content is handed, before any
     * snapshot reaches the model. The bed shows the kit read and the content handed before.
     */
    @Test
    fun aLockThatOvertookWorkWipesTheKitAndDropsTheContentInTheSameCall() {
        val crashes = Crashes()
        val api = LateSnapshots(fake(FakeScene.KIT_IN_SETTINGS))
        val m = model(api, crashes)
        val kit = assertNotNull(api.snapshot.account?.kit, "a kit made in Settings over the open vault")
        assertTrue(m.kitHold.reveal(kit), "the bed reads the kit")
        assertNotNull(m.kitHold.group(0))
        assertNotNull(m.content.value, "the bed hands the content")

        m.run<PlainResult>({ throw KeysGoneException() })
        crashes.none()
        assertEquals(AppPhase.LOCKED, api.snapshot.phase)
        assertNull(m.kitHold.group(0), "nothing of the kit can be read")
        assertEquals(0, m.kitHold.groupCount, "the hold is empty")
        assertNull(m.content.value, "no content is handed")
        assertEquals(ModelLine.LOCK_OVERTOOK, ownSaid(api, m))
    }

    /**
     * Attack: the screen's own step after an answer throws because the keys are gone, and the lock the model then makes
     * throws too: the fault escapes to the scope's handler, which on the iPhone is the end. Nothing escapes, and the
     * failed lock is said as a failed lock is said: the general line above the screen.
     */
    @Test
    fun theKeysGoneInTheScreensStepWithAFailingLockStaysContained() {
        val crashes = Crashes()
        val (fake, _) = openVault(crashes)
        var lockThrows = true
        val api = object : AppApi by fake {
            override fun lock() {
                if (lockThrows) {
                    lockThrows = false
                    throw IllegalStateException("the engine's lock failed")
                }
                fake.lock()
            }
        }
        val m = model(api, crashes)
        m.run({ vaults.createVault("Trips") }) { throw KeysGoneException() }
        assertEquals(emptyList(), crashes.seen.map { it::class.simpleName }, "nothing escapes to the scope")
        assertEquals(ModelLine.WENT_WRONG, assertNotNull(m.wentWrong.value, "the failed lock is said").line)
        assertNull(m.wentWrong.value?.vaultId)
    }

    /** The fake, one read of whose snapshot (the [failAt]th after [reads] was set to 0) throws [fault]. */
    private class SnapshotThrowsOnce(val inner: AppApi) : AppApi by inner {
        var reads = 0
        var failAt = 0
        var fault: () -> Throwable = { IllegalStateException("the snapshot cannot be read once") }
        override val snapshot: AppSnapshot
            get() {
                reads++
                if (failAt > 0 && reads == failAt) throw fault()
                return inner.snapshot
            }
    }

    /**
     * Attack: the account's keys are gone (the vault was locked) at the moment the person asks for work, before it is
     * launched, and the throw leaves the model's call: on the iPhone, the end of the app. The keys gone at the ask is
     * the lock: nothing is launched, the lock is said as the lock, and nothing escapes.
     */
    @Test
    fun theKeysGoneWhileWorkIsAskedIsTheLockAndNothingEscapes() {
        val crashes = Crashes()
        val (fake, _) = openVault(crashes)
        val api = SnapshotThrowsOnce(fake).also { it.fault = { KeysGoneException() } }
        val m = model(api, crashes)
        var ran = false
        api.reads = 0
        api.failAt = 1
        val thrown = runCatching { m.run({ ran = true; vaults.createVault("Trips") }) }.exceptionOrNull()
        api.failAt = 0
        assertNull(thrown?.let { it::class.simpleName }, "nothing escapes")
        assertFalse(ran, "nothing was launched")
        assertEquals(AppPhase.LOCKED, fake.snapshot.phase, "the keys gone at the ask is the lock")
        assertEquals(ModelLine.LOCK_OVERTOOK, ownSaid(api, m))
        crashes.none()
    }
}
