package io.silencelen.andvari.core.client.items

import io.silencelen.andvari.core.client.ItemDoc
import io.silencelen.andvari.core.client.items.PasskeyKeptRig.BLANK_TEXTS
import io.silencelen.andvari.core.client.items.PasskeyKeptRig.KEY
import io.silencelen.andvari.core.client.items.PasskeyKeptRig.NOTES
import io.silencelen.andvari.core.client.items.PasskeyKeptRig.PASSWORD
import io.silencelen.andvari.core.client.items.PasskeyKeptRig.loginJson
import io.silencelen.andvari.core.client.items.PasskeyKeptRig.plantedRow
import io.silencelen.andvari.core.client.items.PasskeyKeptRig.recordJson
import io.silencelen.andvari.core.client.items.PasskeyKeptRig.str
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The item engine's save (the one road every core platform saves an item through) and a passkey record whose private key
 * is a blank text (empty, white space, or padding with nothing before it), which cannot sign:
 * - a save that would ADD such a record (a new login, or a login that had no passkey) or CHANGE a passkey to one is
 *   refused before anything is queued or sent, and the item stays as it was;
 * - a save of a login that ALREADY holds one, carrying it unchanged (every core save builds its document from the stored
 *   item), drops the dead record and saves the login, every other field kept;
 * - a record with its key, and a record with no key or a null key (no passkey by the shape rule, kept as written), save
 *   as before.
 */
class PasskeyKeptSaveTest {
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }

    private fun decoded(text: String): ItemDoc = json.decodeFromString(ItemDoc.serializer(), text)

    /** A rig whose personal vault holds the login [docJson] as an older client sealed it; its id and the row. */
    private fun stored(docJson: String): Triple<ItemRig, String, io.silencelen.andvari.core.model.wire.SyncItem> {
        val rig = ItemRig()
        val id = rig.id()
        val row = plantedRow(rig, id, docJson)
        rig.serve(row)
        runBlocking { rig.engine.sync().ok() }
        return Triple(rig, id, row)
    }

    private fun assertRefusedAndUnchanged(label: String, rig: ItemRig, id: String, row: io.silencelen.andvari.core.model.wire.SyncItem, edit: (ItemDoc) -> ItemDoc) {
        val before = assertNotNull(rig.engine.open(id), "$label: the planted login reached the engine")
        val storedRev = rig.cache.getItem(id)?.rev
        val r = runBlocking { rig.engine.save(id, edit(before.doc), rig.personal) }
        assertTrue(r is ItemResult.Failed && PasskeyKeptTestSeam.isEngineRefusal(r.why), "$label: refused, got $r")
        assertEquals(emptyList<String>(), rig.server.pushes.flatten().map { it.itemId }, "$label: nothing sent")
        assertEquals(emptyList<String>(), rig.cache.pending().map { it.itemId }, "$label: nothing queued")
        assertEquals(before.doc, rig.engine.open(id)?.doc, "$label: the item stays as it was")
        assertEquals(storedRev, rig.cache.getItem(id)?.rev, "$label: the stored row is the same revision")
        assertEquals(row.blob, rig.server.itemRows[id]?.blob, "$label: the server holds the row as it was")
    }

    @Test
    fun aNewLoginWhosePasskeyKeyIsBlankIsRefusedBeforeAnythingIsQueuedOrSent() {
        for ((text, label) in BLANK_TEXTS) {
            val rig = ItemRig()
            val doc = decoded(loginJson("Dead key", recordJson(str(text))))
            assertNotNull(doc.login?.passkey, "$label: the rig's document holds a typed record")
            val r = runBlocking { rig.engine.save(null, doc, rig.personal) }
            assertTrue(r is ItemResult.Failed && PasskeyKeptTestSeam.isEngineRefusal(r.why), "$label: refused, got $r")
            assertEquals(emptyList<String>(), rig.server.pushes.flatten().map { it.itemId }, "$label: nothing sent")
            assertEquals(emptyList<String>(), rig.cache.pending().map { it.itemId }, "$label: nothing queued")
            assertEquals(emptyList<String>(), rig.engine.items().map { it.doc.name }, "$label: nothing kept")
        }
    }

    @Test
    fun anEditPuttingABlankKeyRecordOnALoginThatHadNoPasskeyIsRefused() {
        val blank = decoded(loginJson("x", recordJson(str("")))).login!!.passkey!!
        for ((text, label) in BLANK_TEXTS) {
            val (rig, id, row) = stored(loginJson("Shed", null))
            assertRefusedAndUnchanged(label, rig, id, row) { d -> d.copy(login = d.login!!.copy(passkey = blank.copy(privateKey = text))) }
        }
    }

    @Test
    fun anEditChangingAKeyedPasskeyToABlankKeyIsRefused() {
        for ((text, label) in BLANK_TEXTS) {
            val (rig, id, row) = stored(loginJson("Shed", recordJson(str(KEY))))
            assertRefusedAndUnchanged(label, rig, id, row) { d -> d.copy(login = d.login!!.copy(passkey = d.login!!.passkey!!.copy(privateKey = text))) }
        }
    }

    /** The choice for the core road: a refusal here would leave the login unsavable on every core platform. */
    @Test
    fun aSaveOfALoginThatAlreadyHoldsABlankKeyRecordDropsItAndSavesTheLogin() {
        for ((text, label) in BLANK_TEXTS) {
            val (rig, id, _) = stored(loginJson("Shed", recordJson(str(text))))
            val before = assertNotNull(rig.engine.open(id), "$label: the planted login reached the engine")
            assertNotNull(before.doc.login?.passkey, "$label: the stored login holds the dead record")
            val r = runBlocking { rig.engine.save(id, before.doc.copy(name = "Shed 2"), rig.personal) }
            assertTrue(r is ItemResult.Ok, "$label: saved, got $r")
            val sent = rig.pushedDoc(rig.server.pushes.flatten().single { it.itemId == id })
            val login = assertNotNull(sent.login, label)
            assertNull(login.passkey, "$label: no record is sent")
            assertNull(login.extras["passkey"], "$label: nor any passkey value")
            assertEquals(
                listOf("Shed 2", NOTES, "sam", PASSWORD, listOf("https://example.com/")),
                listOf(sent.name, sent.notes, login.username, login.password, login.uris),
                "$label: every other field kept",
            )
            assertNull(rig.engine.open(id)?.doc?.login?.passkey, "$label: the engine holds the login without it")
        }
    }

    @Test
    fun controlAnEditOfALoginWhosePasskeyHasItsKeyIsSentWithTheKey() {
        val (rig, id, _) = stored(loginJson("Shed", recordJson(str(KEY))))
        val before = assertNotNull(rig.engine.open(id))
        runBlocking { rig.engine.save(id, before.doc.copy(name = "Shed 2"), rig.personal).ok() }
        val sent = rig.pushedDoc(rig.server.pushes.flatten().single { it.itemId == id })
        assertEquals("Shed 2" to KEY, sent.name to sent.login?.passkey?.privateKey)
    }

    @Test
    fun controlARecordWithNoKeyOrANullKeyIsNoPasskeyAndTravelsAsWritten() {
        for ((keyJson, label) in listOf(null to "no key at all", "null" to "a null key")) {
            val value = json.parseToJsonElement(recordJson(keyJson))
            val rig = ItemRig()
            val doc = decoded(loginJson("Kept value", recordJson(keyJson)))
            assertTrue(doc.login?.passkey == null && doc.login?.extras?.get("passkey") == value, "$label: the rig's document keeps the value")
            val saved = runBlocking { rig.engine.save(null, doc, rig.personal).ok() }
            assertEquals(value, rig.pushedDoc(rig.server.pushes.flatten().single { it.itemId == saved.itemId }).login?.extras?.get("passkey"), "$label: new")
            val (rig2, id, _) = stored(loginJson("Shed", recordJson(keyJson)))
            val before = assertNotNull(rig2.engine.open(id))
            runBlocking { rig2.engine.save(id, before.doc.copy(name = "Shed 2"), rig2.personal).ok() }
            assertEquals(value, rig2.pushedDoc(rig2.server.pushes.flatten().single { it.itemId == id }).login?.extras?.get("passkey"), "$label: edited")
        }
    }
}
