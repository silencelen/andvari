package io.silencelen.andvari.core.ios

import io.silencelen.andvari.core.app.content.ContentStores
import io.silencelen.andvari.core.client.items.ItemCacheNames
import io.silencelen.andvari.core.crypto.createCryptoProvider
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * The names of the content's kept records on the iPhone ([KeptNames]): every name core makes is a file name in the kept
 * records' folder, and nothing else is. Core names the records from [ItemCacheNames.keptPrefix] and the suffixes of
 * [ContentStores]; a name that could climb out of the folder or hide in it is refused before anything is opened.
 */
class KeptNamesTest {
    private val crypto = createCryptoProvider()

    private val suffixes = listOf(ContentStores.MOVES, ContentStores.KEPT_SAVES, ContentStores.FILES, ContentStores.APPLIED, ContentStores.RESTORES)

    /** (N5) Every name core makes, for each suffix, over several origins and accounts (hostile ones included), passes. */
    @Test fun everyNameCoreMakesPasses() {
        val origins = listOf("https://vault.andvaripass.com", "https://h.example:8443", "http://127.0.0.1:8080", "https://../..", "")
        val users = listOf("0123abcd-0000-4000-8000-0123456789ab", "u1", "../../escape", "a/b", "", "x".repeat(300))
        for (o in origins) for (u in users) for (s in suffixes) {
            val name = ItemCacheNames.keptPrefix(crypto, o, u) + s
            assertTrue(KeptNames.isSafe(name), name)
            assertEquals(name, KeptNames.safe(name))
        }
    }

    /**
     * (N5) A path part, `.`, `..`, the empty name, 129 characters, a NUL, a backslash, a space, a line end and a
     * non-ASCII letter are each refused; 128 characters of the grammar pass, as the control.
     */
    @Test fun pathPartsDotsEmptyOverLongNulBackslashSpaceAndNonAsciiAreRefused() {
        val bad = listOf(
            "a/b", "../x", "/", "kept-1/../../x", ".", "..", "", "x".repeat(129), "a\u0000b", "a\\b", "..\\x", "a b", " ",
            "kept-1\n", "café", "%2e%2e",
        )
        for (name in bad) {
            assertFalse(KeptNames.isSafe(name), "'$name' names no file")
            assertFailsWith<IllegalArgumentException>("'$name' names no file") { KeptNames.safe(name) }
        }
        for (good in listOf("x".repeat(128), "a", "kept-0a1b-moves", "...", "a.b_c-D9")) {
            assertTrue(KeptNames.isSafe(good), good)
            assertEquals(good, KeptNames.safe(good))
        }
    }
}
