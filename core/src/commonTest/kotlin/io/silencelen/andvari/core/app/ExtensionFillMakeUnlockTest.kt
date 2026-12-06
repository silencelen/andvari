package io.silencelen.andvari.core.app

import io.silencelen.andvari.core.app.content.ContentFillSnapshot
import io.silencelen.andvari.core.app.engine.FillUnlockRig
import io.silencelen.andvari.core.client.onboard.VaultKeySeal
import io.silencelen.andvari.core.client.session.KeyWrapPrepare
import io.silencelen.andvari.core.client.session.TestClocks
import io.silencelen.andvari.core.client.session.TestKeyWrap
import io.silencelen.andvari.core.crypto.Bytes
import io.silencelen.andvari.core.crypto.createCryptoProvider
import io.silencelen.andvari.core.ios.IosHostChoices
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The unlock before making a passkey ([ExtensionFill.unlockToMakePasskey]): one confirmation prompt that names the site
 * id, cut as a prompt cuts a name; a site id with nothing to show is refused before any prompt; and nothing is made
 * until that unlock has opened the fill.
 */
class ExtensionFillMakeUnlockTest {
    private val crypto = createCryptoProvider()
    private val identity = crypto.boxKeypairFromSeed(ByteArray(32) { 5 })
    private val handle = byteArrayOf(1, 2, 3, 4)
    private val hash = ByteArray(32) { (it * 3).toByte() }

    private fun c(code: Int): String = Char(code).toString()

    private inner class Bed {
        val wrap = TestKeyWrap()
        val clocks = TestClocks()
        val record = FillUnlockRig.WatchedStore()
        val fill = InMemoryFillSnapshots()
        val saves = InMemorySaveQueue()
        val waiting = InMemorySaveQueue()
        val uvk = ByteArray(32) { (it * 7 + 3).toByte() }
        val slot = "andvari.ovh.test.qk"

        init {
            saves.publish(
                Json.encodeToString(SaveKeyPublication.serializer(), SaveKeyPublication(origin = ORIGIN, userId = USER, identityPub = Bytes.toB64(identity.publicKey)))
                    .encodeToByteArray(),
            )
            val aad = "andvari/ovh|quick-unlock|$ORIGIN|$USER".encodeToByteArray()
            val prepared = assertIs<KeyWrapPrepare.Prepared>(runBlocking { wrap.prepare(slot, aad) })
            val sealed = assertNotNull(prepared.sealer.seal(uvk))
            fill.write(VaultKeySeal.seal(crypto, uvk, USER, ContentFillSnapshot.PURPOSE, ContentFillSnapshot(origin = ORIGIN, userId = USER, items = emptyList(), writtenAtMs = 1).encode()))
            val now = clocks.wall
            record.write(
                FillUnlockRecord(
                    FillUnlockRecord.VERSION, FillUnlockRecord.KIND, ORIGIN, USER, "alice@example.com", slot, Bytes.toB64(sealed), now, clocks.mono,
                    now - clocks.mono, clocks.boot, now, true, now,
                ).encode(),
            )
        }

        fun extension(): ExtensionFill = ExtensionFill(crypto, record, fill, saves, wrap, clocks, passkeys = waiting)
    }

    private fun ExtensionFill.make(): PasskeyMade? =
        makePasskey(SITE, null, handle, "ana@example.com", null, listOf(-7L), emptyList(), hash, true, null)

    @Test
    fun theMakeUnlockAsksOneConfirmationThatNamesTheCutSiteId() = runBlocking<Unit> {
        val bed = Bed()
        val prompts = bed.wrap.prompts
        val ext = bed.extension()
        assertNull(ext.make(), "nothing is made before the unlock")
        assertEquals(ExtensionUnlock.Unlocked, ext.unlockToMakePasskey("exa" + c(0x200B) + "mple.com"))
        assertEquals(prompts + 1, bed.wrap.prompts, "one prompt")
        assertEquals(1, bed.wrap.confirmPrompts, "the prompt is a confirmation")
        assertEquals(IosHostChoices.makePasskeyReason(SITE), bed.wrap.reasons.single())
        assertTrue(bed.wrap.released.single().all { it == 0.toByte() }, "the released key was zeroed")
        assertIs<PasskeyMade.Made>(ext.make(), "made once this unlock opened the fill")
        ext.close()
        assertNull(ext.make(), "nothing is made once closed")
    }

    @Test
    fun aSiteIdWithNothingToShowIsRefusedBeforeAnyPrompt() = runBlocking<Unit> {
        val bed = Bed()
        val prompts = bed.wrap.prompts
        for (siteId in listOf("", "   ", c(0x200B) + c(0x202E) + c(0x0A))) {
            val ext = bed.extension()
            assertEquals(ExtensionGate.NOTHING_TO_FILL, assertIs<ExtensionUnlock.Refused>(ext.unlockToMakePasskey(siteId), "length ${siteId.length}").gate)
            assertNull(ext.make(), "length ${siteId.length}")
        }
        assertEquals(prompts, bed.wrap.prompts, "no prompt")
        assertEquals(0, bed.wrap.confirmPrompts)
        assertTrue(bed.waiting.map.isEmpty(), "nothing written")
    }

    @Test
    fun aCancelledOrRefusedMakeUnlockOpensNothing() = runBlocking<Unit> {
        val bed = Bed()
        val ext = bed.extension()
        bed.wrap.next = TestKeyWrap.Next.CANCEL
        assertEquals(ExtensionUnlock.Cancelled, ext.unlockToMakePasskey(SITE))
        assertNull(ext.make())
        bed.wrap.next = TestKeyWrap.Next.REFUSE
        assertEquals(ExtensionUnlock.UseApp, ext.unlockToMakePasskey(SITE))
        assertNull(ext.make())
        assertTrue(bed.waiting.map.isEmpty(), "nothing written")
    }

    private companion object {
        const val ORIGIN = "https://vault.example.com"
        const val USER = "0b0b0b0b-0000-4000-8000-000000000001"
        const val SITE = "example.com"
    }
}
