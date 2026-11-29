package io.silencelen.andvari.core.ios

import io.silencelen.andvari.core.client.session.KeyWrapOpen
import io.silencelen.andvari.core.client.session.KeyWrapPrepare
import io.silencelen.andvari.core.client.session.quickUnlockAad
import io.silencelen.andvari.core.crypto.createCryptoProvider
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The first start of an install and the Face ID keys an earlier install left (the Keychain outlives an uninstall): the
 * session-grade item alone settles the start, the keys are deleted then and at every later start until that has once
 * succeeded, and until it has, the wrap makes no key and opens none. Over [FirstStart] with the real
 * [FaceIdEarlierInstall] and [FaceIdKeyWrap] on a stand-in Secure Enclave that outlives a "process", as the Keychain does.
 */
class FaceIdFirstStartTest {
    private val crypto = createCryptoProvider()
    private val aad = quickUnlockAad("https://vault.example", "123e4567-e89b-42d3-a456-426614174000")!!
    private val slot = "andvari.ovh." + "0123456789abcdef".repeat(2) + ".qk"
    private val otherSlot = "andvari.ovh." + "fedcba9876543210".repeat(2) + ".qk"
    private val oldAppTag = "io.silencelen.andvari.quickunlock.vault.example.user-1"
    private val secret = ByteArray(32) { (it * 11 + 5).toByte() }

    /** What outlives a process: the Keychain (its item and the enclave's keys) and the app's container (the two marks). */
    private inner class Device {
        var item: String? = "an earlier install's sign-in"
        var marker = false
        var keysMark = false
        val enclave = ScriptedEnclave(StandInEnclave(crypto))
        val log = ArrayList<String>()

        var readable = true
        var keysThrow = false
        var keysMarkWritable = true

        val steps = object : FirstStartSteps {
            override fun markerThere(): Boolean = marker

            override fun protectedDataReadable(): Boolean = readable

            override fun deleteEarlierInstall(): Boolean {
                log += "item"
                item = null
                return true
            }

            override fun writeMarker(): Boolean {
                log += "marker"
                marker = true
                return true
            }

            override fun earlierKeysMarkThere(): Boolean = keysMark

            override fun deleteEarlierKeys(): Boolean {
                log += "keys"
                if (keysThrow) throw IllegalStateException("the Keychain's listing threw")
                return FaceIdEarlierInstall.deleteKeys(enclave)
            }

            override fun writeEarlierKeysMark(): Boolean {
                if (!keysMarkWritable) return false
                log += "keys mark"
                keysMark = true
                return true
            }
        }

        /** A start as the host makes it: true when the app is built. */
        fun start(): Boolean = FirstStart.settled(steps).also { if (it) log += "built" }

        /** This process's wrap, as the host builds it: open only once the earlier install's keys are known to be gone. */
        fun wrap(): FaceIdKeyWrap = FaceIdKeyWrap(enclave, crypto, { keysMark }, ::standInWords)

        /** A key an earlier install left under [tag], with a record sealed under it that would open. */
        fun leftBehind(tag: String): ByteArray {
            enclave.inner.plant(tag)
            return enclave.inner.sealFor(tag, byteArrayOf(FaceIdFrame.VERSION) + crypto.sha256(aad) + secret)
        }
    }

    private suspend fun FaceIdKeyWrap.sealed(): ByteArray =
        assertNotNull(assertIs<KeyWrapPrepare.Prepared>(prepare(slot, aad)).sealer.seal(secret.copyOf()))

    /**
     * A listing of the keys that fails or throws must not keep the person from the app: the item's deletion alone
     * settles the first start, its marker is written as before, and the keys were tried. In the same bed, a listing that
     * works deletes the keys and writes their mark.
     */
    @Test fun theItemAloneSettlesTheFirstStartWhateverTheKeysAnswer() {
        for (failure in listOf("fails", "throws")) {
            val d = Device()
            d.leftBehind(slot)
            if (failure == "fails") d.enclave.inner.listFails = true else d.keysThrow = true
            assertTrue(d.start(), "$failure: the app is built")
            assertNull(d.item, "$failure: the earlier install's item went")
            assertTrue(d.marker, "$failure: the install marker is written as before")
            assertEquals(listOf("item", "marker", "keys", "built"), d.log, "$failure: the keys were tried")
            assertFalse(d.keysMark, "$failure: the keys are not known to be gone")
            assertTrue(d.enclave.inner.hasKey(slot), "$failure: the key is still there")
        }
        val d = Device()
        d.leftBehind(slot)
        assertTrue(d.start())
        assertEquals(listOf("item", "marker", "keys", "keys mark", "built"), d.log)
        assertFalse(d.enclave.inner.hasKey(slot), "a listing that works deletes the earlier install's key")
        assertTrue(d.keysMark)
    }

    /**
     * The earlier install's keys are deleted at the first start; when that fails, at every later start until it has once
     * succeeded, and never again after. The item is deleted once only, and the app of today's key is never asked to go.
     */
    @Test fun theEarlierKeysAreTriedAgainAtEveryStartUntilOnceGone() {
        val d = Device()
        d.leftBehind(slot)
        d.leftBehind(otherSlot)
        d.enclave.inner.plant(oldAppTag)
        d.enclave.inner.listFails = true
        assertTrue(d.start())
        assertTrue(d.start(), "a later start is built too")
        assertEquals(listOf("item", "marker", "keys", "built", "keys", "built"), d.log, "tried at the first start and again at the next")
        assertTrue(d.enclave.inner.hasKey(slot) && d.enclave.inner.hasKey(otherSlot))
        d.enclave.inner.listFails = false
        d.item = "this install's sign-in"
        assertTrue(d.start())
        assertFalse(d.enclave.inner.hasKey(slot), "the earlier install's keys went")
        assertFalse(d.enclave.inner.hasKey(otherSlot))
        assertTrue(d.keysMark)
        assertTrue(d.start())
        assertEquals(
            listOf("item", "marker", "keys", "built", "keys", "built", "keys", "keys mark", "built", "built"),
            d.log,
            "once gone, never tried again",
        )
        assertEquals(1, d.log.count { it == "item" }, "the item was deleted once only")
        assertEquals("this install's sign-in", d.item, "this install's item is kept")
        assertTrue(d.enclave.inner.hasKey(oldAppTag), "the app of today's key stays")
        assertFalse(oldAppTag in d.enclave.asked, "and was never asked to go")
    }

    /**
     * Until the earlier install's keys are known to be gone, the wrap makes no key and opens none: a preparation fails
     * before any key is made and before any prompt; an open and a confirmation are refused with no prompt and nothing
     * destroyed; a destroy still destroys. In the same bed, once the keys are gone, everything works as before.
     */
    @Test fun untilTheEarlierKeysAreKnownGoneTheWrapMakesAndOpensNoKey() = runBlocking<Unit> {
        val d = Device()
        val left = d.leftBehind(slot)
        d.enclave.inner.plant(otherSlot)
        d.enclave.inner.listFails = true
        assertTrue(d.start())
        val wrap = d.wrap()
        assertEquals(KeyWrapPrepare.Failed, wrap.prepare(slot, aad))
        assertTrue(d.enclave.made.isEmpty(), "no key was made")
        assertEquals(KeyWrapOpen.Refused, wrap.open(slot, left, aad), "an earlier install's record does not open")
        assertEquals(KeyWrapOpen.Refused, wrap.openToConfirm(slot, left, aad, "a new phone"))
        assertEquals(KeyWrapOpen.Refused, wrap.openToConfirm(slot, left, aad, null))
        assertEquals(0, d.enclave.prompts, "no prompt was shown")
        assertTrue(d.enclave.decrypted.isEmpty(), "nothing was decrypted")
        assertTrue(d.enclave.asked.isEmpty(), "nothing was destroyed for it")
        assertTrue(d.enclave.inner.hasKey(slot))
        wrap.destroy(otherSlot)
        assertFalse(d.enclave.inner.hasKey(otherSlot), "a destroy still destroys")

        d.enclave.inner.listFails = false
        assertTrue(d.start())
        assertTrue(d.keysMark)
        assertFalse(d.enclave.inner.hasKey(slot), "the earlier install's key went at this start")
        val sealed = wrap.sealed()
        assertContentEquals(secret, assertIs<KeyWrapOpen.Opened>(wrap.open(slot, sealed, aad)).secret, "once they are gone, a key is made and opens")
        assertIs<KeyWrapOpen.Opened>(wrap.openToConfirm(slot, sealed, aad, null))
        assertEquals(KeyWrapOpen.Invalidated, wrap.open(slot, left, aad), "the earlier install's record opens nothing under the new key")
    }

    /**
     * The keys went but their mark could not be written: the wrap stays closed in this process, so this install makes no
     * key the next start could delete; the next start deletes again and writes the mark. A key this install made after
     * that survives every later start.
     */
    @Test fun aKeysMarkThatCouldNotBeWrittenKeepsTheWrapClosedUntilTheNextStart() = runBlocking<Unit> {
        val d = Device()
        d.leftBehind(slot)
        d.keysMarkWritable = false
        assertTrue(d.start())
        assertFalse(d.enclave.inner.hasKey(slot), "the keys went")
        assertFalse(d.keysMark, "but their mark is not there")
        assertEquals(KeyWrapPrepare.Failed, d.wrap().prepare(slot, aad), "so no key is made")
        assertTrue(d.enclave.made.isEmpty())
        d.keysMarkWritable = true
        d.leftBehind(otherSlot)
        assertTrue(d.start())
        assertFalse(d.enclave.inner.hasKey(otherSlot), "the next start deleted again")
        assertTrue(d.keysMark)
        val wrap = d.wrap()
        val sealed = wrap.sealed()
        repeat(3) { assertTrue(d.start()) }
        assertTrue(d.enclave.inner.hasKey(slot), "this install's key survives later starts")
        assertIs<KeyWrapOpen.Opened>(wrap.open(slot, sealed, aad))
        assertEquals(2, d.log.count { it == "keys" }, "the keys were deleted at two starts only")
    }

    /**
     * A later start the system made before the first unlock does not try the keys (the Keychain may not answer for them
     * then); the next start that can read the protected data does.
     */
    @Test fun beforeTheFirstUnlockTheEarlierKeysAreNotTried() {
        val d = Device()
        d.leftBehind(slot)
        d.enclave.inner.listFails = true
        assertTrue(d.start())
        d.enclave.inner.listFails = false
        d.readable = false
        assertTrue(d.start(), "a marker settles it before the first unlock")
        assertEquals(listOf("item", "marker", "keys", "built", "built"), d.log, "the keys were not tried")
        assertTrue(d.enclave.inner.hasKey(slot))
        d.readable = true
        assertTrue(d.start())
        assertFalse(d.enclave.inner.hasKey(slot), "once the data can be read, they are")
        assertTrue(d.keysMark)
    }
}
