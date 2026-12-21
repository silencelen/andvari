package io.silencelen.andvari.desktop.trust

import io.silencelen.andvari.core.app.content.ContentStores
import io.silencelen.andvari.core.app.content.KeptSwitch
import kotlinx.coroutines.runBlocking
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * "Keep it on this computer", answered to "could not read its settings" while the open account's policy forbids a copy:
 * the switch goes off, and the answer never takes the road of "Remove it from this computer". Nothing unread is deleted:
 * another account's copy with a change never sent stays at rest with its records.
 */
class KeepUnknownKeepUnderForbiddingPolicyTest {
    /** The key of another account's copy, of core's form. */
    private val other = "0123456789abcdef0123456789abcdef"

    /** A kept policy record that forbids a copy on this computer, as core keeps one. */
    private fun forbidding(now: Long) =
        """{"autoLockSeconds":300,"clipboardClearSeconds":30,"offlineCacheAllowed":false,"attachmentMaxBytes":1000000,"itemAttachmentsMaxBytes":1000000,"fetchedAtMs":$now}"""

    @Test
    fun keepUnderAForbiddingPolicyLeavesAnotherAccountsWorkAtRest() = runBlocking<Unit> {
        with(SparesRig) {
            val r = fresh("unknown-keep-forbidden")
            r.copyAtRest()
            r.queueAChange()
            val own = r.copyName()
            val ownKey = assertNotNull(KeptSwitch.keyOf(own), "bed: the copy's key")
            assertTrue(r.home.content.storage.record("kept-$other${ContentStores.MOVES}").write(byteArrayOf(1, 2, 3)), "bed: the other account's record is written")
            r.lock()
            // The other account's copy: this account's closed copy with its queued change, under the other key.
            for (f in assertNotNull(r.home.cacheDir.listFiles(), "bed: the copies' folder").filter { it.isFile && it.name.startsWith(own) }) {
                f.copyTo(File(f.parentFile, f.name.replace(ownKey, other)))
            }
            val s = r.restartWithDamagedSettings()
            assertTrue(s.m.keepUnknown.value, "bed: the settings cannot be read")
            if (s.api.snapshot.locked != null) s.unlock() else s.signIn()
            // The policy now forbids a copy: kept so, and the server gives no newer one at the next opening.
            s.state.set(POLICY_KEY + s.instance.origin, forbidding(s.instance.now))
            s.server.policyDown = true
            s.lock()
            s.unlock()
            assertTrue(s.m.keepForbidden(), "bed: the open account's policy forbids a copy")
            assertTrue(s.m.keepUnknown.value, "bed: the question is up")
            val before = s.work().filter { other in it }.toSet()
            assertTrue(before.any { it.endsWith(KeptSwitch.cacheFileOf(other)) }, "bed: the other account's copy is at rest: $before")
            assertTrue(before.any { it.endsWith("kept-$other${ContentStores.MOVES}") }, "bed: the other account's record is at rest: $before")
            assertTrue(s.home.cacheFiles.holdsWork(KeptSwitch.cacheFileOf(other)), "bed: the other account's copy holds work")

            s.m.answerKeepUnknown(true)
            s.m.onSnapshot(s.api.snapshot)

            val after = s.work().filter { other in it }.toSet()
            assertEquals(before, after, "\"Keep\" under a forbidding policy deletes no work file of another account")
        }
    }
}
