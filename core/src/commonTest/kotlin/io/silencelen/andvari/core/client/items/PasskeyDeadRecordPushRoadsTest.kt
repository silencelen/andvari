package io.silencelen.andvari.core.client.items

import io.silencelen.andvari.core.client.CsvImport
import io.silencelen.andvari.core.client.ItemClosed
import io.silencelen.andvari.core.client.ItemDoc
import io.silencelen.andvari.core.client.items.PasskeyKeptRig.BLANK_TEXTS
import io.silencelen.andvari.core.client.items.PasskeyKeptRig.KEY
import io.silencelen.andvari.core.client.items.PasskeyKeptRig.NOTES
import io.silencelen.andvari.core.client.items.PasskeyKeptRig.PASSWORD
import io.silencelen.andvari.core.client.items.PasskeyKeptRig.loginJson
import io.silencelen.andvari.core.client.items.PasskeyKeptRig.plantedRow
import io.silencelen.andvari.core.client.items.PasskeyKeptRig.recordJson
import io.silencelen.andvari.core.client.items.PasskeyKeptRig.str
import io.silencelen.andvari.core.model.wire.Mutation
import io.silencelen.andvari.core.model.wire.MutationOp
import io.silencelen.andvari.core.model.wire.SyncItem
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The item engine's outgoing seal and a stored passkey record whose private key is blank (it cannot sign): every road
 * that pushes a login through that seal sends it without the record, every other field kept, and never refuses for it:
 * the conflict copy and the put that clears a conflict mark, the conflict copy made from a value the server displaced, an
 * undelete, a copy, the one attempt of a kept save, and an import. A login of the personal vault that holds such a record
 * moves out of it like one without, and the copy goes without the record. The holding area keeps what this device holds
 * as it was sealed: a held vault's login still holds the record, never sealed again.
 */
class PasskeyDeadRecordPushRoadsTest {
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }

    private fun decoded(text: String): ItemDoc = json.decodeFromString(ItemDoc.serializer(), text)

    /** A rig whose personal vault holds the login [docJson] as an older client sealed it, at [rev]; and its id. */
    private fun stored(docJson: String, rev: Long = 6, conflict: Boolean = false): Pair<ItemRig, String> {
        val rig = ItemRig()
        val id = rig.id()
        rig.serve(plantedRow(rig, id, docJson, rev).copy(conflict = conflict))
        runBlocking { rig.engine.sync().ok() }
        return rig to id
    }

    /** Each put of [puts] decoded under [key]: it holds no passkey record and no passkey value at all. */
    private fun assertNoneCarries(label: String, rig: ItemRig, puts: List<Mutation>, key: ByteArray = rig.personalKey) {
        assertTrue(puts.isNotEmpty(), "$label: the road pushed a put")
        for (m in puts) {
            val doc = rig.pushedDoc(m, key)
            val login = assertNotNull(doc.login, "$label: ${doc.name} is a login")
            assertNull(login.passkey, "$label: ${doc.name} is sent without the record")
            assertNull(login.extras["passkey"], "$label: ${doc.name} is sent without any passkey value")
            assertEquals(listOf("sam", PASSWORD, NOTES), listOf(login.username, login.password, doc.notes), "$label: ${doc.name} keeps every other field")
        }
    }

    private fun puts(rig: ItemRig): List<Mutation> = rig.server.pushes.flatten().filter { it.op == MutationOp.PUT && it.item != null }

    @Test
    fun theConflictCopyAndThePutThatClearsTheMarkAreSentWithoutADeadRecord() {
        for ((text, label) in BLANK_TEXTS) {
            val (rig, id) = stored(loginJson("Shed", recordJson(str(text))), conflict = true)
            val sent = puts(rig)
            assertTrue(sent.any { it.itemId == id }, "$label: the mark was cleared by a put")
            assertTrue(sent.any { it.itemId != id && rig.pushedDoc(it).name.startsWith("Shed (conflict") }, "$label: a conflict copy was made")
            assertNoneCarries(label, rig, sent)
        }
    }

    @Test
    fun theConflictCopyMadeFromADisplacedValueIsSentWithoutADeadRecord() {
        for ((text, label) in BLANK_TEXTS) {
            val (rig, id) = stored(loginJson("Shed", recordJson(str(text))))
            // Another device wrote the item since: the server holds a newer row this device has not pulled.
            rig.server.itemRows[id] = plantedRow(rig, id, loginJson("Shed elsewhere", recordJson(str(text))), rev = 9)
            rig.server.rev = maxOf(rig.server.rev, 9)
            val before = assertNotNull(rig.engine.open(id), label)
            runBlocking { rig.engine.save(id, before.doc.copy(name = "Shed 2"), rig.personal).ok() }
            val sent = puts(rig)
            assertTrue(sent.any { rig.pushedDoc(it).name.startsWith("Shed elsewhere (conflict") }, "$label: the displaced value was kept as a copy")
            assertNoneCarries(label, rig, sent)
        }
    }

    @Test
    fun anUndeleteIsSentWithoutADeadRecord() {
        for ((text, label) in BLANK_TEXTS) {
            val rig = ItemRig()
            val id = rig.id()
            rig.server.itemRows[id] = rig.tombstone(id, rig.personal, 7)
            runBlocking { rig.engine.restoreDeleted(id, rig.personal, decoded(loginJson("Shed", recordJson(str(text))))).ok() }
            val (restoredId, upload) = rig.server.restored.single()
            assertEquals(id, restoredId, label)
            assertNoneCarries(label, rig, listOf(Mutation(rig.id(), MutationOp.PUT, id, rig.personal, 0, upload)))
        }
    }

    @Test
    fun aCopyIsSentWithoutADeadRecord() {
        for ((text, label) in BLANK_TEXTS) {
            val (rig, id) = stored(loginJson("Shed", recordJson(str(text))))
            val plan = rig.engine.planMove(id, rig.personal, deleteSource = false).ok()
            runBlocking { rig.engine.runMove(plan).ok() }
            val sent = puts(rig).filter { it.itemId == plan.targetItemId }
            assertEquals(1, sent.size, "$label: the copy was pushed")
            assertNoneCarries(label, rig, sent)
        }
    }

    @Test
    fun theOneAttemptOfAKeptSaveIsSealedWithoutADeadRecord() {
        for ((text, label) in BLANK_TEXTS) {
            val (rig, id) = stored(loginJson("Shed", recordJson(str(text))))
            val doc = decoded(loginJson("Shed 2", recordJson(str(text))))
            val m = rig.engine.sealedPut(rig.id(), id, doc, rig.personal, 6, isNew = false).ok()
            assertNoneCarries(label, rig, listOf(m))
        }
    }

    @Test
    fun anImportIsSentWithoutADeadRecord() {
        for ((text, label) in BLANK_TEXTS) {
            val rig = ItemRig()
            val row = CsvImport.PlannedItem(rig.id(), decoded(loginJson("Shed", recordJson(str(text)))))
            runBlocking { rig.engine.importAll(listOf(row)).ok() }
            val sent = puts(rig).filter { it.itemId == row.itemId }
            assertEquals(1, sent.size, "$label: the row was pushed")
            assertNoneCarries(label, rig, sent)
        }
    }

    @Test
    fun aLoginOfThePersonalVaultHoldingADeadRecordMovesOutLikeOneWithoutAndTheCopyGoesWithoutIt() {
        for ((text, label) in BLANK_TEXTS) {
            val (rig, id) = stored(loginJson("Shed", recordJson(str(text))))
            rig.openShared()
            val plan = rig.engine.planMove(id, rig.shared, deleteSource = true).ok()
            runBlocking { rig.engine.runMove(plan).ok() }
            val sent = puts(rig).filter { it.itemId == plan.targetItemId }
            assertEquals(listOf(rig.shared), sent.map { it.vaultId }, "$label: the copy went into the shared vault")
            assertNoneCarries(label, rig, sent, rig.sharedKey)
            assertTrue(rig.server.pushes.flatten().any { it.op == MutationOp.DELETE && it.itemId == id }, "$label: the source was removed")
        }
    }

    @Test
    fun controlALoginOfThePersonalVaultHoldingAKeyedPasskeyStillStaysThere() {
        val (rig, id) = stored(loginJson("Shed", recordJson(str(KEY))))
        rig.openShared()
        assertEquals(ItemFailure.NotAllowed(ItemRefusal.PASSKEY_STAYS_MOVE), rig.engine.planMove(id, rig.shared, deleteSource = true).failure())
        assertEquals(ItemFailure.NotAllowed(ItemRefusal.PASSKEY_STAYS_COPY), rig.engine.planMove(id, rig.shared, deleteSource = false).failure())
        assertEquals(emptyList<Mutation>(), rig.server.pushes.flatten().filter { it.vaultId == rig.shared }, "nothing sent")
    }

    @Test
    fun theBorderCountsADeadRecordAsNoPasskeyButNeverReadsAClosedFormsRecordAsDead() {
        for ((text, label) in BLANK_TEXTS) {
            val dead = decoded(loginJson("Shed", recordJson(str(text))))
            assertEquals(PasskeyBorder.CARRY, PasskeyBorder.of(dead, fromPersonal = true, toPersonal = false), label)
        }
        val keyed = decoded(loginJson("Shed", recordJson(str(KEY))))
        assertEquals(PasskeyBorder.REFUSE, PasskeyBorder.of(keyed, fromPersonal = true, toPersonal = false), "a keyed record")
        assertEquals(PasskeyBorder.REFUSE, PasskeyBorder.of(ItemClosed.close(keyed), fromPersonal = true, toPersonal = false), "a closed form")
        assertEquals(PasskeyBorder.DROP, PasskeyBorder.of(ItemClosed.close(keyed), fromPersonal = false, toPersonal = true), "a closed form, inward")
    }

    @Test
    fun controlAKeyedRecordIsSentWithItsKeyOnTheseRoads() {
        val (rig, id) = stored(loginJson("Shed", recordJson(str(KEY))))
        val m = rig.engine.sealedPut(rig.id(), id, decoded(loginJson("Shed 2", recordJson(str(KEY)))), rig.personal, 6, isNew = false).ok()
        assertEquals(KEY, rig.pushedDoc(m).login?.passkey?.privateKey, "a kept save")
        val plan = rig.engine.planMove(id, rig.personal, deleteSource = false).ok()
        runBlocking { rig.engine.runMove(plan).ok() }
        assertEquals(KEY, rig.pushedDoc(puts(rig).single { it.itemId == plan.targetItemId }).login?.passkey?.privateKey, "a copy")
    }

    @Test
    fun theHeldCopyOfARemovedVaultKeepsTheRecordAsItWasSealed() {
        for ((text, label) in BLANK_TEXTS) {
            val rig = ItemRig()
            val id = rig.id()
            val row: SyncItem = plantedRow(rig.crypto, rig.sharedKey, rig.shared, id, loginJson("Shed", recordJson(str(text))), 6)
            rig.openShared(items = listOf(row))
            rig.keys.onServed = { report -> if (rig.shared in report.lostAccess) rig.keys.depart(rig.shared, VaultDeparture.DELETED, true) }
            rig.server.queue.add(rig.response(rig.server.rev + 1, removed = listOf(rig.shared)))
            runBlocking { rig.engine.sync().ok() }
            val held = assertNotNull(rig.cache.getHeld(rig.shared), "$label: the vault is held")
            assertEquals(listOf(row.blob), held.items.map { it.blob }, "$label: the held row is the one served, never sealed again")
            assertEquals(text, rig.engine.openHeldItem(rig.shared, id)?.doc?.login?.passkey?.privateKey, "$label: the held login keeps the record")
            assertEquals(emptyList<Mutation>(), rig.server.pushes.flatten(), "$label: nothing was sent")
        }
    }
}
