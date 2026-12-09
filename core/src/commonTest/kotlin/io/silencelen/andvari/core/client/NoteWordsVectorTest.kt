package io.silencelen.andvari.core.client

import io.silencelen.andvari.core.crypto.Bytes
import io.silencelen.andvari.core.crypto.createCryptoProvider
import io.silencelen.andvari.core.readVector
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * Walks spec/test-vectors/note-words.json, the file the web vault checks too: the notes word index key derived from
 * the UVK, the whole words of each text and each word's keyed mark must be the same on every engine, or a search on
 * one device would find nothing in what another device indexed the same way.
 */
class NoteWordsVectorTest {
    private val crypto = createCryptoProvider()
    private val v: JsonObject = Json.parseToJsonElement(readVector("note-words.json")).jsonObject

    private fun key(): ByteArray {
        val uvk = assertNotNull(Bytes.fromHexLower(v.getValue("uvkHex").jsonPrimitive.content))
        return NoteWords.key(crypto, uvk)
    }

    @Test
    fun theLabelAndTheKey_areTheVectorsOwn() {
        assertEquals(v.getValue("info").jsonPrimitive.content, NoteWords.INFO)
        assertEquals(v.getValue("keyHex").jsonPrimitive.content, Bytes.toHexLower(key()))
    }

    @Test
    fun eachTextsWordsAndMarks_areTheVectorsOwn() {
        val key = key()
        val cases = v.getValue("cases").jsonArray
        assertTrue(cases.size >= 6, "the file holds its cases")
        for (c in cases.map { it.jsonObject }) {
            val text = c.getValue("text").jsonPrimitive.content
            val words = c.getValue("words").jsonArray.map { it.jsonPrimitive.content }
            val marks = c.getValue("marks").jsonArray.map { it.jsonPrimitive.content }
            assertEquals(words, NoteWords.words(text), "the words of case \"$text\"")
            assertEquals(marks, words.map { NoteWords.mark(crypto, key, it) }, "the marks of case \"$text\"")
        }
    }
}
