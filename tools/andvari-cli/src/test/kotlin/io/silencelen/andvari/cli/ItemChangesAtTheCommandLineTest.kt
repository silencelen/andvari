package io.silencelen.andvari.cli

import io.silencelen.andvari.cli.e2e.TestServer
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * Items changed at the command line, against the real server: a card and a note written again under their own id; a
 * login with a one-time key whose other fields change; one login shown in full beside another that a delete leaves
 * alone; and a shared vault, deleted and restored by its owner, that its member reads and writes again.
 */
class ItemChangesAtTheCommandLineTest {
    private fun stdin(text: String) = CliRun.lines(text)

    /** The id `item put` printed (`stored <id> (applied)`). */
    private fun storedId(out: String): String =
        Regex("stored (\\S+) \\(").find(out)?.groupValues?.get(1) ?: error("no item id in: $out")

    private fun doc(out: String): JsonObject = Json.parseToJsonElement(out.trim()).jsonObject

    private fun sub(o: JsonObject, key: String): JsonObject = o[key]!!.jsonObject

    private fun field(o: JsonObject, key: String): String = o[key]!!.jsonPrimitive.content

    /** The item ids `item list` printed for [vault], one per line. */
    private fun ids(w: CliWorld, home: java.io.File, vault: String): List<String> =
        w.run(home, "item", "list", vault).ok().lines().filter { it.isNotBlank() }.map { it.trim().substringBefore(' ') }

    @Test fun aCardWrittenAgainUnderItsIdShowsTheNewFieldsAndStaysOneItem() {
        TestServer().use { s ->
            val w = CliWorld(s)
            val me = w.account("cardchange@example.org")
            val first = """{"type":"card","name":"Travel card","card":{"cardholderName":"A Holder","number":"4111111111111111","expMonth":"12","expYear":"2031","securityCode":"123","brand":"visa"}}"""
            val id = storedId(w.run(me, "item", "put", "personal", stdin = stdin(first)).ok())

            val second = """{"type":"card","name":"Home card","card":{"cardholderName":"B Holder","number":"5555555555554444","expMonth":"03","expYear":"2033","securityCode":"456","brand":"mastercard"}}"""
            val again = storedId(w.run(me, "item", "put", "personal", "--id", id, stdin = stdin(second)).ok())
            assertEquals(id, again, "the change is stored under the same id")

            val got = doc(w.run(me, "item", "get", "personal", id).ok())
            assertEquals("card", field(got, "type"))
            assertEquals("Home card", field(got, "name"))
            val c = sub(got, "card")
            assertEquals("B Holder", field(c, "cardholderName"))
            assertEquals("5555555555554444", field(c, "number"))
            assertEquals("03", field(c, "expMonth"))
            assertEquals("2033", field(c, "expYear"))
            assertEquals("456", field(c, "securityCode"))
            assertEquals("mastercard", field(c, "brand"))

            val listed = w.run(me, "item", "list", "personal").ok()
            assertTrue(listed.contains("Home card") && !listed.contains("Travel card"), listed)
            assertEquals(1, ids(w, me, "personal").count { it == id }, listed)

            w.run(me, "item", "delete", "personal", id).ok()
            assertTrue(ids(w, me, "personal").none { it == id })
        }
    }

    @Test fun aNoteWrittenAgainUnderItsIdShowsTheNewTextAndStaysOneItem() {
        TestServer().use { s ->
            val w = CliWorld(s)
            val me = w.account("notechange@example.org")
            val first = """{"type":"note","name":"Door code","notes":"the spare key is under the blue pot"}"""
            val id = storedId(w.run(me, "item", "put", "personal", stdin = stdin(first)).ok())

            val second = """{"type":"note","name":"Gate code","notes":"the spare key is with the neighbour now"}"""
            assertEquals(id, storedId(w.run(me, "item", "put", "personal", "--id", id, stdin = stdin(second)).ok()))

            val got = doc(w.run(me, "item", "get", "personal", id).ok())
            assertEquals("note", field(got, "type"))
            assertEquals("Gate code", field(got, "name"))
            assertEquals("the spare key is with the neighbour now", field(got, "notes"))

            val listed = w.run(me, "item", "list", "personal").ok()
            assertTrue(listed.contains("Gate code") && !listed.contains("Door code"), listed)
            assertEquals(1, ids(w, me, "personal").count { it == id }, listed)
        }
    }

    @Test fun aLoginWithAOneTimeKeyKeepsItWhenItsPasswordChangesAndIsListedWithIt() {
        TestServer().use { s ->
            val w = CliWorld(s)
            val me = w.account("otpchange@example.org")
            val key = "JBSWY3DPEHPK3PXP"
            val first = """{"type":"login","name":"With key","login":{"username":"me","password":"pw-1","totp":"$key"}}"""
            val id = storedId(w.run(me, "item", "put", "personal", stdin = stdin(first)).ok())
            val second = """{"type":"login","name":"With key","login":{"username":"me","password":"pw-2","totp":"$key"}}"""
            w.run(me, "item", "put", "personal", "--id", id, stdin = stdin(second)).ok()

            val l = sub(doc(w.run(me, "item", "get", "personal", id).ok()), "login")
            assertEquals(key, field(l, "totp"))
            assertEquals("pw-2", field(l, "password"))

            val rows = Json.parseToJsonElement(w.run(me, "item", "list", "personal", "--json").ok()).jsonArray.map { it.jsonObject }
            val row = rows.single { field(it, "itemId") == id }
            assertEquals(key, field(sub(sub(row, "doc"), "login"), "totp"), "the list in JSON carries the key too")
        }
    }

    @Test fun getShowsEveryFieldOfALoginAndDeleteLeavesTheOtherLogin() {
        TestServer().use { s ->
            val w = CliWorld(s)
            val me = w.account("loginfull@example.org")
            val full = """{"type":"login","name":"Mail","notes":"the old address too","favorite":true,"login":{"username":"me@mail.test","password":"pw-m","uris":["https://mail.test/","https://old.mail.test/"]}}"""
            val id = storedId(w.run(me, "item", "put", "personal", stdin = stdin(full)).ok())
            val other = storedId(w.run(me, "item", "put", "personal", stdin = stdin("""{"type":"login","name":"Bank","login":{"username":"b","password":"pw-b"}}""")).ok())

            val got = doc(w.run(me, "item", "get", "personal", id).ok())
            assertEquals("login", field(got, "type"))
            assertEquals("Mail", field(got, "name"))
            assertEquals("the old address too", field(got, "notes"))
            assertEquals("true", field(got, "favorite"))
            val l = sub(got, "login")
            assertEquals("me@mail.test", field(l, "username"))
            assertEquals("pw-m", field(l, "password"))
            assertEquals(listOf("https://mail.test/", "https://old.mail.test/"), l["uris"]!!.jsonArray.map { it.jsonPrimitive.content })

            w.run(me, "item", "delete", "personal", id).ok()
            assertEquals(listOf(other), ids(w, me, "personal").filter { it == id || it == other })
            assertEquals("Bank", field(doc(w.run(me, "item", "get", "personal", other).ok()), "name"))
        }
    }

    @Test fun aSharedVaultDeletedAndRestoredByItsOwnerIsReadAndWrittenAgainByItsMember() {
        TestServer().use { s ->
            val w = CliWorld(s)
            val me = w.account("vaultowner@example.org")
            val bo = w.account("vaultmember@example.org")
            val (_, boId) = w.connect(me, bo)
            val v = CliWorld.vaultId(w.run(me, "vault", "create", "Family").ok())
            w.run(me, "vault", "add", v, boId).ok()
            w.run(bo, "vault", "incoming", v, "--accept").ok()
            val thing = """{"type":"login","name":"Shared thing","login":{"username":"u","password":"p"}}"""
            val id = storedId(w.run(me, "item", "put", v, stdin = stdin(thing)).ok())
            assertTrue(w.run(bo, "item", "list", v).ok().contains("Shared thing"), "the member reads it before")

            w.run(me, "vault", "delete", v).ok()
            assertTrue(w.run(me, "vault", "list").ok().lines().none { it.startsWith(v) }, "a deleted vault leaves the list")

            w.run(me, "vault", "restore", v).ok()
            assertTrue(w.run(me, "vault", "list").ok().lines().first { it.startsWith(v) }.contains("2 members"))
            val seen = w.run(bo, "item", "list", v).ok()
            assertTrue(seen.contains(id) && seen.contains("Shared thing"), seen)
            w.run(bo, "item", "put", v, stdin = stdin("""{"type":"note","name":"Member wrote","notes":"n"}""")).ok()
            assertTrue(w.run(me, "item", "list", v).ok().contains("Member wrote"))
        }
    }
}
