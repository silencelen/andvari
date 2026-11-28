package io.silencelen.andvari.app.trust

import android.content.Context
import android.content.ContextWrapper
import io.silencelen.andvari.app.store.ROBOLECTRIC_SDK
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import kotlin.io.path.createTempDirectory
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * What the phone answers to "does it hold a login caught by autofill": over the phone's one save queue (the folder
 * `ovh/save-queue` under the app's no-backup files), true when an entry is there, false when none is, and false
 * where the queue cannot be read or the context cannot give its folder.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [ROBOLECTRIC_SDK])
class PhoneHoldsCaughtLoginsTest {
    /** A context whose no-backup folder is [dir]; the process-wide queue is cleared before and after each case. */
    private class InFolder(private val dir: File) : ContextWrapper(null) {
        override fun getApplicationContext(): Context = this
        override fun getNoBackupFilesDir(): File = dir
    }

    private val queueField = TrustSeam::class.java.getDeclaredField("queue").also { it.isAccessible = true }

    @Before
    fun clearTheQueueOfTheProcess() = queueField.set(TrustSeam, null)

    @After
    fun clearItAgain() = queueField.set(TrustSeam, null)

    private fun folder(): File = createTempDirectory("andvari-held-logins").toFile()

    private fun queueIn(base: File) = AndroidSaveQueue(File(base, "ovh/save-queue"))

    @Test
    fun aPhoneHoldingACaughtLoginAnswersTrue() {
        val base = folder()
        assertTrue(queueIn(base).add("s-1", byteArrayOf(1)))
        assertTrue(phoneHoldsCaughtLogins(InFolder(base)))
    }

    @Test
    fun aPhoneHoldingNoneAnswersFalseWhetherTheQueueIsAbsentOrEmpty() {
        val absent = folder()
        assertFalse(phoneHoldsCaughtLogins(InFolder(absent)))
        queueField.set(TrustSeam, null)
        val emptied = folder()
        val q = queueIn(emptied)
        assertTrue(q.add("s-1", byteArrayOf(1)))
        q.remove("s-1")
        assertEquals(emptyMap(), q.entries())
        assertFalse(phoneHoldsCaughtLogins(InFolder(emptied)))
    }

    @Test
    fun aQueueThatCannotBeListedAnswersFalse() {
        val base = folder()
        val dir = File(base, "ovh/save-queue").also { it.mkdirs() }
        File(dir, "entries").writeText("not a directory")
        assertFalse(phoneHoldsCaughtLogins(InFolder(base)))
    }

    @Test
    fun aContextThatCannotGiveItsFolderAnswersFalse() {
        val broken = object : ContextWrapper(null) {
            override fun getApplicationContext(): Context = error("no application")
        }
        assertFalse(phoneHoldsCaughtLogins(broken))
    }
}
