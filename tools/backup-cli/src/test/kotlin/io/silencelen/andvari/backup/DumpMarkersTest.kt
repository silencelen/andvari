package io.silencelen.andvari.backup

import io.silencelen.andvari.core.client.Backup
import io.silencelen.andvari.core.client.BackupPayload
import io.silencelen.andvari.core.client.TerminalText
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

/**
 * What the default `dump` says about a value it does not show, the format numbers it does show,
 * and how it prints control characters that a co-member put into a shown text.
 */
class DumpMarkersTest {
    private val crypto = TestBackups.crypto
    private val mask = JsonPrimitive(Redact.MASK)

    private fun dumpOf(phrase: String, secrets: Boolean = false, edit: (BackupPayload) -> BackupPayload): Pair<BackupPayload, String> {
        val sample = TestBackups.buildSample(phrase, edit = edit)
        val opened = Backup.open(crypto, sample.passphrase, sample.file)
        return sample.payload to BackupInspect.dumpJson(opened.payload, secrets)
    }

    private fun routerPassword(pw: String?): (BackupPayload) -> BackupPayload = { p ->
        p.copy(
            items = p.items.map {
                if (it.itemId == TestBackups.ROUTER_ITEM) it.copy(doc = it.doc.copy(login = it.doc.login!!.copy(password = pw))) else it
            },
        )
    }

    private fun JsonElement.at(i: Int): JsonObject = jsonArray[i].jsonObject

    private fun routerPasswordIn(dump: String): JsonElement =
        Json.parseToJsonElement(dump).jsonObject["items"]!!.at(2)["doc"]!!.jsonObject["login"]!!.jsonObject["password"]!!

    @Test
    fun dump_anEmptyAndASetPasswordDifferOnlyByTheFixedWord() {
        val (_, unset) = dumpOf("marker phrase one", edit = routerPassword(null))
        val (_, blank) = dumpOf("marker phrase two", edit = routerPassword(""))
        val (_, set) = dumpOf("marker phrase three", edit = routerPassword("pw-a1"))

        assertEquals(mask, routerPasswordIn(set), "a set value shows as the mask")
        val word = routerPasswordIn(unset)
        assertTrue(word is JsonPrimitive && word.isString, "an unset value shows as a fixed word, not as null: $word")
        assertNotEquals(Redact.MASK, word.jsonPrimitive.content, "an unset value is told apart from a set one")
        assertTrue(word.jsonPrimitive.content.isNotEmpty())
        assertEquals(unset, blank, "an empty text and a missing value show the same word")

        val a = unset.lines()
        val b = set.lines()
        assertEquals(a.size, b.size)
        val differing = a.indices.filter { a[it] != b[it] }
        assertEquals(1, differing.size, "only the password line differs:\n$unset")
        val i = differing.single()
        assertEquals(b[i].replace(Redact.MASK, word.jsonPrimitive.content), a[i])
        assertTrue("pw-a1" !in set)
    }

    @Test
    fun dump_favoriteAndDupeAckStayMaskedSetOrNot() {
        val (_, dump) = dumpOf("flags phrase") { p ->
            p.copy(
                items = p.items.mapIndexed { i, it ->
                    when (i) {
                        0 -> it.copy(doc = it.doc.copy(favorite = true, dupeAck = "ack-1"))
                        1 -> it.copy(doc = it.doc.copy(favorite = false, dupeAck = null))
                        else -> it
                    }
                },
            )
        }
        val items = Json.parseToJsonElement(dump).jsonObject["items"]!!
        for (i in 0..1) {
            val doc = items.at(i)["doc"]!!.jsonObject
            assertEquals(mask, doc["favorite"], "item $i favorite")
            assertEquals(mask, doc["dupeAck"], "item $i dupeAck")
        }
    }

    @Test
    fun dump_printsFormatVersionAndSection() {
        val (p, dump) = dumpOf("format numbers phrase") { it }
        val out = Json.parseToJsonElement(dump).jsonObject
        p.items.forEachIndexed { i, it -> assertEquals(JsonPrimitive(it.formatVersion), out["items"]!!.at(i)["formatVersion"]) }
        p.attachments.forEachIndexed { i, a -> assertEquals(JsonPrimitive(a.section), out["attachments"]!!.at(i)["section"]) }
        val skipped = out["skipped"]!!.jsonObject["undecryptable"]!!
        p.skipped.undecryptable.forEachIndexed { i, s -> assertEquals(JsonPrimitive(s.formatVersion), skipped.at(i)["formatVersion"]) }
    }

    @Test
    fun dump_printsC1ControlsInShownTextAsVisibleEscapes() {
        val csi = Char(0x9B)
        val nel = Char(0x85)
        val type = "login$csi[2J"
        val laterKey = "later$nel"
        val edit: (BackupPayload) -> BackupPayload = { p ->
            p.copy(
                items = p.items.mapIndexed { i, it ->
                    if (i == 0) it.copy(doc = it.doc.copy(type = type, extras = mapOf(laterKey to JsonPrimitive(1)))) else it
                },
            )
        }
        for (secrets in listOf(false, true)) {
            val (_, dump) = dumpOf("c1 phrase $secrets", secrets, edit)
            val controls = dump.filter { it != '\n' && TerminalText.isControl(it) }
            assertEquals("", controls, "no control character reaches the terminal (secrets=$secrets)")
            assertTrue("login" + "\\" + "u009B[2J" in dump, "the control shows as its escape (secrets=$secrets):\n$dump")
            assertTrue("later" + "\\" + "u0085" in dump, "a key's control shows as its escape too (secrets=$secrets)")
            val doc = Json.parseToJsonElement(dump).jsonObject["items"]!!.at(0)["doc"]!!.jsonObject
            assertEquals(type, doc["type"]!!.jsonPrimitive.content, "the escape is JSON's own, so the value reads back whole")
        }
    }
}
