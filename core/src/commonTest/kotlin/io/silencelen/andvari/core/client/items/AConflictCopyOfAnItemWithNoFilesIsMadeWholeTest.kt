package io.silencelen.andvari.core.client.items

import io.silencelen.andvari.core.client.CardData
import io.silencelen.andvari.core.client.ConflictCopy
import io.silencelen.andvari.core.client.ItemCheck
import io.silencelen.andvari.core.client.ItemDoc
import io.silencelen.andvari.core.client.LoginData
import io.silencelen.andvari.core.client.PasskeyRecord
import io.silencelen.andvari.core.client.PasswordHistoryEntry
import io.silencelen.andvari.core.client.passkey.toKeyRecord
import io.silencelen.andvari.core.crypto.Bytes
import io.silencelen.andvari.core.crypto.P256
import io.silencelen.andvari.core.crypto.P256PrivateKey
import io.silencelen.andvari.core.crypto.P256PublicKey
import io.silencelen.andvari.core.model.wire.Mutation
import io.silencelen.andvari.core.model.wire.MutationOp
import io.silencelen.andvari.core.model.wire.MutationStatus
import io.silencelen.andvari.core.model.wire.SyncItem
import io.silencelen.andvari.core.model.wire.WireErrors
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonPrimitive
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * A conflict copy of an item that names no file, made by the item engine the apps run ([ItemEngine]: the app engine
 * builds one for each account it opens), on two roads:
 *
 * - The push road: two devices hold the item at one version and each changes it. The other device's change lands
 *   first; this device then saves from the version it holds, and the server keeps that later put, marks the row and
 *   hands back the change it displaced. This device makes the copy from that answer, before it reads anything back.
 * - The pull road: the other device's change lands, and this device never pulls it; a third device's put, made from the
 *   same version, wins over it, and that device never makes the copy. The row is marked, and the item's history keeps the
 *   change as the newest version below the mark. This device pulls the marked row and makes the copy from that history.
 *
 * On each road, for a login and for a card, the copy must be made and hold the displaced change whole: every field of the
 * document the other device saved, its name with " (conflict YYYY-MM-DD)" added. Every field the kind has is filled in each
 * of the three versions with a value of its own, so a field left out or taken from another version shows; a passkey in the
 * copy must still sign.
 *
 * A history read that is refused (no answer, a fault, a 404, a 403) makes no copy on the pull road and leaves the mark
 * for a later sync, at which the copy is made whole. On the push road the copy comes from the push answer, so the same
 * refusal holds no copy back; the mark stays while the read is refused and comes off once it is answered.
 *
 * Both devices are real item engines over one fake server ([BoundFilesServer] over the rig's scripted server), each
 * with a fake store of its own, as the rig's other conflict-copy tests run them ([ConflictFilesRig]). The third device's
 * put is written straight into the server's rows, already marked ([ConflictFilesRig.peerWrites]).
 *
 * What the person is told of the copy is not judged here.
 */
class AConflictCopyOfAnItemWithNoFilesIsMadeWholeTest {
    // ---- the item, in its three versions ----

    /**
     * One kind of item, with no file, in three versions: before the conflict, the other device's change (the one the
     * conflict displaces) and the change that wins (this device's on the push road, a third device's on the pull road).
     * Every field the kind has is filled in each ([assertEveryFieldTellsTheVersionsApart]). [displacedPasskey]: the public
     * key of the passkey the displaced version of a login holds; null for a card.
     */
    private class Versions(val kind: String, val base: ItemDoc, val displaced: ItemDoc, val winning: ItemDoc, val displacedPasskey: P256PublicKey?)

    /** A key this version of andvari does not know, as a later one may write it at [level] of a document. */
    private fun unknownKey(level: String, who: String): Map<String, JsonElement> = mapOf("aLaterField" to JsonPrimitive("$level of $who"))

    private fun checkOf(who: String, n: Int) =
        ItemCheck(at = 5_000L + n, result = "result-$who", okAt = 4_000L + n, until = 6_000L + n, extras = unknownKey("check", who))

    /** A login with every field filled with [who]'s own values; [n] (0, 1 or 2) makes its numbers and bytes its own too. */
    private fun login(who: String, n: Int, favorite: Boolean, passkey: P256PrivateKey) = ItemDoc(
        type = "login",
        name = "Router $who",
        notes = "note of $who",
        favorite = favorite,
        login = LoginData(
            username = "user-$who",
            password = "pw-$who",
            uris = listOf("https://$who.router.home.example", "https://$who.wifi.home.example"),
            totp = ('A' + n).toString().repeat(16),
            passwordHistory = listOf(PasswordHistoryEntry("old-$who", 1_000L + n, unknownKey("history", who))),
            passkey = PasskeyRecord(
                credentialId = Bytes.toB64(ByteArray(16) { (it * 7 + n).toByte() }),
                rpId = "$who.router.home.example",
                rpName = "Router of $who",
                userHandle = Bytes.toB64(ByteArray(8) { (it * 5 + n).toByte() }),
                userName = "user-$who",
                userDisplayName = "User $who",
                alg = -7,
                privateKey = Bytes.toB64(passkey.pkcs8()),
                createdAt = 2_000L + n,
                extras = unknownKey("passkey", who),
            ),
            extras = unknownKey("login", who),
        ),
        dupeAck = "ack-$who",
        check = checkOf(who, n),
        extras = unknownKey("item", who),
    )

    /** A card with every field filled, as [login] is. */
    private fun card(who: String, n: Int, favorite: Boolean) = ItemDoc(
        type = "card",
        name = "Card $who",
        notes = "note of $who",
        favorite = favorite,
        card = CardData(
            cardholderName = "Holder $who",
            number = (4 + n).toString().repeat(16),
            expMonth = "0${1 + n}",
            expYear = "${2031 + n}",
            securityCode = (1 + n).toString().repeat(3),
            brand = listOf("visa", "mastercard", "discover")[n],
            postalCode = "P-$who",
            extras = unknownKey("card", who),
        ),
        dupeAck = "ack-$who",
        check = checkOf(who, n),
        extras = unknownKey("item", who),
    )

    private fun logins(): Versions {
        val keys = List(3) { P256.generate() }
        return Versions(LOGIN, login("base", 0, false, keys[0]), login("displaced", 1, true, keys[1]), login("winning", 2, false, keys[2]), keys[1].publicKey)
    }

    private fun cards() = Versions(CARD, card("base", 0, false), card("displaced", 1, true), card("winning", 2, false), null)

    /** The extra keys of [d] as a save wrote them: without the item counter and the log head, which the engine adds. */
    private fun savedKeys(d: ItemDoc): Map<String, JsonElement> = d.extras - ItemCounterSeam.K - ItemCodec.LOG_HEAD

    /** Every field of [d] by name, with its value. */
    private fun fieldsOf(d: ItemDoc): Map<String, Any?> {
        val l = d.login
        val p = l?.passkey
        val c = d.card
        val k = d.check
        return linkedMapOf(
            "type" to d.type,
            "name" to d.name,
            "notes" to d.notes,
            "favorite" to d.favorite,
            "login.username" to l?.username,
            "login.password" to l?.password,
            "login.uris" to l?.uris,
            "login.totp" to l?.totp,
            "login.passwordHistory" to l?.passwordHistory,
            "login.passkey.credentialId" to p?.credentialId,
            "login.passkey.rpId" to p?.rpId,
            "login.passkey.rpName" to p?.rpName,
            "login.passkey.userHandle" to p?.userHandle,
            "login.passkey.userName" to p?.userName,
            "login.passkey.userDisplayName" to p?.userDisplayName,
            "login.passkey.alg" to p?.alg,
            "login.passkey.privateKey" to p?.privateKey,
            "login.passkey.createdAt" to p?.createdAt,
            "login.passkey.extras" to p?.extras,
            "login.extras" to l?.extras,
            "card.cardholderName" to c?.cardholderName,
            "card.number" to c?.number,
            "card.expMonth" to c?.expMonth,
            "card.expYear" to c?.expYear,
            "card.securityCode" to c?.securityCode,
            "card.brand" to c?.brand,
            "card.postalCode" to c?.postalCode,
            "card.extras" to c?.extras,
            "attachments" to d.attachments,
            "dupeAck" to d.dupeAck,
            "check.at" to k?.at,
            "check.result" to k?.result,
            "check.okAt" to k?.okAt,
            "check.until" to k?.until,
            "check.extras" to k?.extras,
            "extras" to savedKeys(d),
        )
    }

    /** The fields of [held] whose value is not the one [saved] was saved with. One that [fieldsOf] does not name is told too. */
    private fun differing(saved: ItemDoc, held: ItemDoc): List<String> {
        val want = fieldsOf(saved)
        val have = fieldsOf(held)
        val named = want.keys.filter { want[it] != have[it] }
        return if (named.isEmpty() && saved.copy(extras = savedKeys(saved)) != held.copy(extras = savedKeys(held))) listOf("a field with no name here") else named
    }

    /**
     * What "whole" rests on: every field of the kind is filled in the displaced version, with a value neither other version
     * has. Alike in all three are only the type, the absent files and a passkey's algorithm (one is in use); a favorite
     * mark is on or off, so the displaced version's is on and both others' are off.
     */
    private fun assertEveryFieldTellsTheVersionsApart(v: Versions) {
        val otherKind = if (v.kind == LOGIN) "card." else "login."
        val base = fieldsOf(v.base)
        val winning = fieldsOf(v.winning)
        for ((field, value) in fieldsOf(v.displaced)) {
            if (field in ALIKE || field.startsWith(otherKind)) continue
            assertTrue(value != null && value != emptyList<Any>() && value != emptyMap<String, Any>(), "bed: $field of the displaced ${v.kind} is filled")
            assertNotEquals(value, base[field], "bed: $field of the displaced ${v.kind} is not the first version's")
            assertNotEquals(value, winning[field], "bed: $field of the displaced ${v.kind} is not the winning version's")
        }
    }

    // ---- the two devices ----

    /** The ways the fake server refuses a read of an item's history here. */
    private val refusals = listOf("no answer", "503", "404", "403")

    /** The rig (this device is its engine), the item and its versions, and the other device's engine. */
    private class Scene(val rig: ConflictFilesRig, val itemId: String, val other: ItemEngine, val v: Versions)

    /** Another device of the same account, with a durable store of its own, past its first pull of the whole list. */
    private fun secondDevice(rig: ConflictFilesRig): ItemEngine {
        val r = rig.r
        val engine = ItemEngine(rig.server, r.keys, r.gate, DurableCache(), r.userId, r.crypto, { r.now })
        r.server.queue.add(
            r.response(
                r.server.rev, full = true,
                vaults = listOf(r.vaultRow(r.personal, r.personalKey, "personal", "Personal"), r.vaultRow(r.shared, r.sharedKey, "shared", "Family")),
                grants = listOf(r.personalGrant, r.grantRow(r.shared, "writer")), items = r.server.itemRows.values.toList(),
            ),
        )
        runBlocking { engine.sync().ok() }
        return engine
    }

    /** Both devices hold the item at its first version, in the shared vault. */
    private fun twoDevicesHoldTheItem(v: Versions): Scene {
        assertEveryFieldTellsTheVersionsApart(v)
        val rig = ConflictFilesRig()
        val x = rig.r.id()
        rig.peerWrites(x, v.base)
        runBlocking { rig.engine.sync().ok() }
        val other = secondDevice(rig)
        assertNotNull(rig.engine.item(x), "rig: this device holds the item")
        assertNotNull(other.item(x), "rig: the other device holds the item")
        return Scene(rig, x, other, v)
    }

    /** Two syncs of [engine]. Their answers are not judged: a refused history read may fail them. */
    private fun syncs(engine: ItemEngine) = repeat(2) { runBlocking { engine.sync() } }

    /** The other device saves its change while online: it lands, unmarked, before anything of this device's. */
    private fun otherDeviceSavesFirst(s: Scene) {
        runBlocking { s.other.save(s.itemId, s.v.displaced, s.rig.shared) }
        val row = s.rig.r.server.itemRows.getValue(s.itemId)
        assertEquals(emptyList<String>(), differing(s.v.displaced, s.rig.open(row)), "rig: the other device's change landed whole")
        assertFalse(row.conflict, "rig: the other device's change landed unmarked")
    }

    /** A put of a new item in the shared vault as it reached the server, and how many pulls this device made since its save began. */
    private class CopySent(val put: Mutation, val pullsSinceTheSave: Int)

    /**
     * This device saves its own change from the version it holds; its put is the one the server marks. Answers the first
     * put of a new item this device sent since that save began, or null when the save sent none. Then it syncs twice.
     */
    private fun thisDeviceSavesOverIt(s: Scene): CopySent? {
        val server = s.rig.r.server
        val pulls = server.pullsSince.size
        var sent: CopySent? = null
        // It looks only: every put is taken, and nothing is judged inside the engine's own call.
        s.rig.server.refuseRow = { m ->
            if (sent == null && s.rig.isNewItemPut(m, s.itemId)) sent = CopySent(m, server.pullsSince.size - pulls)
            null
        }
        runBlocking { s.rig.engine.save(s.itemId, s.v.winning, s.rig.shared) }
        s.rig.server.refuseRow = null
        val marked = "${MutationOp.PUT}:${s.itemId}:${MutationStatus.CONFLICT}"
        assertTrue(marked in s.rig.server.trail, "rig: this device's put was the one the server marked: ${s.rig.server.trail}")
        syncs(s.rig.engine)
        return sent
    }

    /**
     * A third device's put, made from the first version, wins over the other device's change, and that device never makes
     * the copy. The row is marked, and the history keeps that change as the newest version below the mark. Answers the
     * marked revision.
     */
    private fun aThirdDevicesPutIsMarkedOverIt(s: Scene): Long {
        val marked = s.rig.peerWrites(s.itemId, s.v.winning, conflict = true)
        val below = assertNotNull(
            s.rig.r.server.versions.getValue(s.itemId).filter { it.rev < marked.rev }.maxByOrNull { it.rev },
            "rig: the history keeps a version below the mark",
        )
        val kept = s.rig.open(SyncItem(s.itemId, s.rig.shared, below.rev, 0, 0, false, false, below.formatVersion, emptyList(), below.blob))
        assertEquals(emptyList<String>(), differing(s.v.displaced, kept), "rig: the newest version below the mark is the other device's change")
        return marked.rev
    }

    private fun refuseHistory(rig: ConflictFilesRig, how: String) {
        when (how) {
            "no answer" -> rig.server.historyUnreachable = true
            "503" -> rig.server.historyFault = 503 to "unavailable"
            "404" -> rig.server.historyFault = 404 to "not_found"
            "403" -> rig.server.historyFault = 403 to WireErrors.NO_GRANT
            else -> throw AssertionError("rig: no such refusal: $how")
        }
    }

    private fun answerHistory(rig: ConflictFilesRig) {
        rig.server.historyUnreachable = false
        rig.server.historyFault = null
    }

    // ---- what must be on the server ----

    /** Every live row the server holds, whatever its vault, read under the guard a push writes them under. */
    private fun liveRows(rig: ConflictFilesRig): List<SyncItem> =
        kotlinx.atomicfu.locks.synchronized(rig.r.server.rowsLock) { rig.r.server.itemRows.values.filter { !it.deleted } }

    /** Whether [name] is [of] followed by " (conflict YYYY-MM-DD)". */
    private fun isConflictName(name: String, of: String): Boolean {
        val head = "$of (conflict "
        return name.startsWith(head) && name.endsWith(")") && DAY.matches(name.substring(head.length, name.length - 1))
    }

    /** [copy] is a conflict copy of the displaced change: named after it, holding every field of it, and its passkey signs. */
    private fun assertHoldsTheDisplacedChange(s: Scene, copy: ItemDoc, why: String) {
        val saved = s.v.displaced
        val differ = differing(saved, copy.copy(name = saved.name))
        assertTrue(isConflictName(copy.name, saved.name), "the copy is named \"${saved.name} (conflict YYYY-MM-DD)\": ${copy.name} ($why)")
        assertEquals(emptyList<String>(), differ, "the copy holds every field of the displaced change as that device saved it ($why): saved $saved, copy $copy")
        s.v.displacedPasskey?.let { pair ->
            val record = assertNotNull(assertNotNull(copy.login?.passkey, "the copy holds a passkey ($why)").toKeyRecord(), "the copy's passkey is one that can be used ($why)")
            val key = assertNotNull(P256.fromPkcs8(record.privateKeyPkcs8()), "the copy's private key is whole ($why)")
            val message = "a site's challenge".encodeToByteArray()
            assertTrue(pair.verify(message, key.sign(message)), "what the copy's passkey signs is good for the displaced change's public key ($why)")
        }
    }

    /** The one copy on the server, whatever the vault: in the item's own vault, whole, and naming no file. Answers its row. */
    private fun assertCopyWhole(s: Scene, why: String): SyncItem {
        val copies = liveRows(s.rig).filter { it.itemId != s.itemId }
        assertEquals(
            1, copies.size,
            "exactly one copy, in any vault ($why): ${copies.map { "${it.vaultId} ${runCatching { s.rig.open(it).name }.getOrNull()}" }}; trail ${s.rig.server.trail}",
        )
        val row = copies.single()
        assertEquals(s.rig.shared, row.vaultId, "the copy is in the item's own vault ($why)")
        assertHoldsTheDisplacedChange(s, s.rig.open(row), why)
        assertTrue(row.attachmentIds.isEmpty(), "the copy's row names no file ($why)")
        return row
    }

    /** The item itself holds the change that won, whole. */
    private fun assertItemHoldsTheWinner(s: Scene, why: String) {
        val now = s.rig.open(s.rig.r.server.itemRows.getValue(s.itemId))
        assertEquals(emptyList<String>(), differing(s.v.winning, now), "the item keeps the change that won, whole ($why)")
    }

    private fun markedNow(s: Scene): Boolean = s.rig.r.server.itemRows.getValue(s.itemId).conflict

    /** The other device syncs twice. Then it shows the item as the change that won, and the copy whole. */
    private fun assertTheOtherDeviceShowsBoth(s: Scene, why: String) {
        syncs(s.other)
        val shown = assertNotNull(s.other.open(s.itemId)?.doc, "the other device shows the item ($why)")
        assertEquals(emptyList<String>(), differing(s.v.winning, shown), "the other device shows the item as the change that won ($why)")
        val copy = liveRows(s.rig).single { it.itemId != s.itemId }
        val copyShown = assertNotNull(s.other.open(copy.itemId)?.doc, "the other device shows the copy ($why)")
        assertHoldsTheDisplacedChange(s, copyShown, "$why, on the other device")
    }

    // ---- the cases ----

    private fun pushRoad(v: Versions) {
        val why = "push road, ${v.kind}"
        val s = twoDevicesHoldTheItem(v)
        otherDeviceSavesFirst(s)
        val sent = assertNotNull(thisDeviceSavesOverIt(s), "this device sent a copy in the same save ($why): ${s.rig.server.trail}")
        assertEquals(0, sent.pullsSinceTheSave, "the copy went from the push answer, before this device read anything back ($why)")
        assertHoldsTheDisplacedChange(s, s.rig.r.pushedDoc(sent.put, s.rig.r.sharedKey), "$why, as this device sent it")
        assertCopyWhole(s, why)
        assertItemHoldsTheWinner(s, why)
        assertTheOtherDeviceShowsBoth(s, why)
    }

    private fun pullRoad(v: Versions) {
        val why = "pull road, ${v.kind}"
        val s = twoDevicesHoldTheItem(v)
        otherDeviceSavesFirst(s)
        aThirdDevicesPutIsMarkedOverIt(s)
        syncs(s.rig.engine)
        val row = assertCopyWhole(s, why)
        assertTrue(s.itemId in s.rig.r.server.versionsRead, "this device read the item's history, for the copy or to clear the mark ($why)")
        assertItemHoldsTheWinner(s, why)
        assertFalse(markedNow(s), "the mark comes off ($why): ${s.rig.server.trail}")
        val t = s.rig.server.trail
        val put = t.indexOf("${MutationOp.PUT}:${row.itemId}:${MutationStatus.APPLIED}")
        assertTrue(put >= 0 && t.indexOf("unmarked:${s.itemId}") > put, "the mark came off only after the copy was applied ($why): $t")
        assertTheOtherDeviceShowsBoth(s, why)
    }

    /**
     * PROVES: on the push road, this device sends the copy of the other device's change from the push answer, in the same
     * save and before any pull; the copy is named as a conflict copy and holds every field that device saved, as sent and
     * as the server holds it, and its passkey signs; there is no other copy in any vault; the item keeps this device's
     * change; and the other device then shows both.
     */
    @Test
    fun onThePushRoad_theCopyHoldsTheDisplacedChangeWhole() = pushRoad(logins())

    /** The same for a card. */
    @Test
    fun onThePushRoad_theCopyOfACardHoldsTheDisplacedChangeWhole() = pushRoad(cards())

    /**
     * PROVES: on the pull road, this device makes the copy of the other device's change, named as a conflict copy and
     * holding every field that device saved. This device never held that change and no push of its own answered with it, so
     * its fields in the copy came from the item's history. The item keeps the marked value, and the mark comes off only
     * after the copy was applied. (That the history was read is no proof by itself: clearing the mark reads it as well.)
     * The other device then shows both.
     */
    @Test
    fun onThePullRoad_theCopyHoldsTheDisplacedChangeWhole() = pullRoad(logins())

    /** The same for a card. */
    @Test
    fun onThePullRoad_theCopyOfACardHoldsTheDisplacedChangeWhole() = pullRoad(cards())

    /**
     * PROVES: on the pull road, for each of the [refusals] of a history read, in a fresh rig: this device asks for the
     * history and is refused, makes no copy (none in any vault, nothing under the copy id, no put sent), and the row stays
     * marked with the value that won. Once the read is answered, the next two syncs make the copy under the copy id of the
     * marked revision, holding every field of the other device's change, and the item keeps the value that won.
     */
    @Test
    fun onThePullRoad_aRefusedHistoryReadMakesNoCopyYetAndKeepsTheMark_andALaterSyncMakesTheCopyWhole() {
        val v = logins()
        for (how in refusals) {
            val why = "pull road, history read: $how"
            val s = twoDevicesHoldTheItem(v)
            otherDeviceSavesFirst(s)
            val markedRev = aThirdDevicesPutIsMarkedOverIt(s)
            val copyId = ConflictCopy.id(s.rig.r.crypto, s.itemId, markedRev)
            refuseHistory(s.rig, how)
            val from = s.rig.server.trail.size
            syncs(s.rig.engine)
            val sent = s.rig.server.trail.drop(from)
            assertTrue(sent.any { it.startsWith("refused-versions:${s.itemId}:") }, "this device asked for the item's history and was refused ($why): $sent")
            assertTrue(liveRows(s.rig).none { it.itemId != s.itemId }, "no copy yet, in any vault ($why)")
            assertNull(s.rig.r.server.itemRows[copyId], "nothing under the copy id ($why)")
            assertTrue(sent.none { it.startsWith("${MutationOp.PUT}:") }, "no put was sent, neither a copy nor a clear of the mark ($why): $sent")
            assertTrue(markedNow(s), "the mark stays for a later sync ($why)")
            assertItemHoldsTheWinner(s, why)

            answerHistory(s.rig)
            syncs(s.rig.engine)
            val answered = "$why, then answered"
            val row = assertCopyWhole(s, answered)
            assertEquals(copyId, row.itemId, "the copy is made under the copy id of the marked revision ($answered)")
            assertItemHoldsTheWinner(s, answered)
        }
    }

    /**
     * PROVES: on the push road, for each of the [refusals] of a history read, in a fresh rig with the read refused from
     * before this device's save: the copy is made at once from the push answer, holding every field of the other
     * device's change; this device asks for the history and is refused, and the row stays marked for as long; once the
     * read is answered, the next two syncs leave one copy, still whole, and the mark comes off. The item keeps this
     * device's change all along.
     */
    @Test
    fun onThePushRoad_aRefusedHistoryReadHoldsNoCopyBack_andTheMarkComesOffOnceTheReadIsAnswered() {
        val v = logins()
        for (how in refusals) {
            val why = "push road, history read: $how"
            val s = twoDevicesHoldTheItem(v)
            otherDeviceSavesFirst(s)
            refuseHistory(s.rig, how)
            val from = s.rig.server.trail.size
            assertNotNull(thisDeviceSavesOverIt(s), "this device sent a copy in the same save ($why): ${s.rig.server.trail}")
            val asked = s.rig.server.trail.drop(from).filter { it.startsWith("refused-versions:${s.itemId}:") }
            assertCopyWhole(s, why)
            assertItemHoldsTheWinner(s, why)
            assertTrue(asked.isNotEmpty(), "this device asked for the item's history and was refused ($why): ${s.rig.server.trail}")
            assertTrue(markedNow(s), "the mark stays while the read is refused ($why): ${s.rig.server.trail}")

            answerHistory(s.rig)
            syncs(s.rig.engine)
            val answered = "$why, then answered"
            assertCopyWhole(s, answered)
            assertItemHoldsTheWinner(s, answered)
            assertFalse(markedNow(s), "the mark comes off once the read is answered ($answered): ${s.rig.server.trail}")
        }
    }

    companion object {
        private const val LOGIN = "login"
        private const val CARD = "card"

        /** The fields that are alike in all three versions of an item ([assertEveryFieldTellsTheVersionsApart]). */
        private val ALIKE = setOf("type", "attachments", "login.passkey.alg")

        private val DAY = Regex("""\d{4}-\d{2}-\d{2}""")
    }
}
