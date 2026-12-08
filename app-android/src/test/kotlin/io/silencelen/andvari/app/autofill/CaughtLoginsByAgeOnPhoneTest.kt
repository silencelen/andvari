package io.silencelen.andvari.app.autofill

import io.silencelen.andvari.app.trust.AndroidSaveQueue
import io.silencelen.andvari.app.trust.Placeholder
import io.silencelen.andvari.app.trust.UiText
import io.silencelen.andvari.core.app.SaveQueue
import io.silencelen.andvari.core.crypto.Bytes
import io.silencelen.andvari.core.crypto.createCryptoProvider
import java.io.File
import java.nio.file.Files
import org.junit.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue

/**
 * The logins caught on the phone wait in its own save queue on disk, one file per entry, for every account. Another
 * account's entries go by the time outside their seal, 30 days after it, at a read of any account; and the queue's
 * limit of 50 counts each account's own entries, so another account's never refuse a login caught for the account in use.
 */
class CaughtLoginsByAgeOnPhoneTest {
    private val base = Files.createTempDirectory("andvari-caught-by-age").toFile()
    private val crypto = createCryptoProvider()
    private val keys = crypto.boxKeypairFromSeed(ByteArray(32) { 9 })
    private val signedIn = AutofillSave.SaveSession(null, AutofillSave.Outcome.REFUSED)
    private val here = "https://vault.example.com"
    private val day = 24L * 60 * 60 * 1000
    private val t0 = 1_763_164_800_000L

    /** The phone's queue in a folder of its own, with the key of account `u-1` here published. */
    private fun queue(dir: File): AndroidSaveQueue = AndroidSaveQueue(dir).also { q ->
        q.publish("""{"v":2,"origin":"$here","userId":"u-1","identityPub":"${Bytes.toB64(keys.publicKey)}"}""".encodeToByteArray())
    }

    /** An entry written raw in the queue's current form, `v` 2 (the publication above is of that form too). */
    private fun entry(userId: String, at: Long?, sealed: String = "AAAA"): ByteArray =
        (if (at == null) """{"v":2,"origin":"$here","userId":"$userId","sealed":"$sealed"}""" else """{"v":2,"origin":"$here","userId":"$userId","sealed":"$sealed","caughtAtMs":$at}""").encodeToByteArray()

    private fun creds(n: Int) = SavedCredentials(username = "me@example.com", password = "pw-$n", webDomain = null, appPackage = "com.example.app$n")

    /** Point 1 on the phone's store: another account's entry of 31 days goes, unopened; one of 29 days stays as it was; one of the old form is filed again with the read's time. */
    @Test(timeout = 120_000)
    fun anotherAccountsEntriesGoByTheTimeOutside_onTheFilesOfThePhone() {
        val dir = File(base, "age")
        val q = queue(dir)
        assertTrue(q.add("old", entry("u-2", t0, "BBBB")))
        assertTrue(q.add("young", entry("u-2", t0 + 2 * day, "CCCC")))
        assertTrue(q.add("unstamped", entry("u-2", null)))
        assertEquals(AutofillSave.Outcome.QUEUED, AutofillSave.capture(q, crypto, creds(0), false, signedIn, t0))
        val own = q.entries().keys - setOf("old", "young", "unstamped")
        val youngBytes = File(dir, "entries/young").readBytes()

        val now = t0 + 31 * day
        SaveQueue.ageOthers(q, crypto, q.entriesOrThrow(), here, "u-1", now)
        assertFalse(File(dir, "entries/old").exists(), "31 days: its file goes")
        assertContentEquals(youngBytes, File(dir, "entries/young").readBytes(), "29 days: it stays, as it was")
        assertFalse(File(dir, "entries/unstamped").exists(), "the old form is filed again")
        val again = q.entries().filterKeys { it !in own && it != "young" }.values.single().decodeToString()
        assertTrue(again.contains("\"caughtAtMs\":$now") && again.contains("\"sealed\":\"AAAA\"") && again.contains("\"userId\":\"u-2\""), again)
        assertTrue(q.entries().keys.containsAll(own), "the account's own entry is left to its sealed time")

        SaveQueue.ageOthers(q, crypto, q.entriesOrThrow(), here, "u-1", now + 30 * day)
        assertEquals(own, q.entries().keys, "the one filed again goes 30 days after that read")
    }

    /** An entry of the old form with the account and the sealed part of a timed entry is the same login: it is only removed, not filed again, and the timed entry stays. */
    @Test(timeout = 120_000)
    fun anEntryWithoutATimeThatSharesASealWithATimedOneIsOnlyRemoved_onTheFilesOfThePhone() {
        val dir = File(base, "same-seal")
        val q = queue(dir)
        assertTrue(q.add("timed", entry("u-2", t0 + 2 * day, "DDDD")))
        assertTrue(q.add("unstamped", entry("u-2", null, "DDDD")))
        val timedBytes = File(dir, "entries/timed").readBytes()

        SaveQueue.ageOthers(q, crypto, q.entriesOrThrow(), here, "u-1", t0 + 31 * day)
        assertFalse(File(dir, "entries/unstamped").exists(), "the one without a time is removed")
        assertContentEquals(timedBytes, File(dir, "entries/timed").readBytes(), "the timed one stays, as it was")
        assertEquals(setOf("timed"), q.entries().keys, "nothing is filed again")
    }

    /** Point 5 on the phone: fifty entries of another account, then a login caught for the account in use: taken. Its own fifty-first is refused with the phone's line for it. */
    @Test(timeout = 120_000)
    fun fiftyEntriesOfAnotherAccountRefuseNothing_onThePhone() {
        val q = queue(File(base, "limit"))
        repeat(SaveQueue.MAX_ENTRIES) { assertTrue(q.add("other-$it", entry("u-2", t0))) }
        repeat(SaveQueue.MAX_ENTRIES) {
            val o = AutofillSave.capture(q, crypto, creds(it), false, signedIn, t0)
            assertEquals(AutofillSave.Outcome.QUEUED, o, "own entry ${it + 1}")
        }
        val refused = AutofillSave.capture(q, crypto, creds(99), false, signedIn, t0)
        assertEquals(AutofillSave.Outcome.REFUSED, refused, "the account's own fifty-first")
        assertEquals(Placeholder.SAVE_REFUSED, assertIs<UiText.Ph>(saveWords(refused)).placeholder)
        assertEquals(2 * SaveQueue.MAX_ENTRIES, q.entries().size)
    }
}
