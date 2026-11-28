package io.silencelen.andvari.cli

import io.silencelen.andvari.cli.e2e.TestServer
import io.silencelen.andvari.core.model.wire.WireRoute
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals

/**
 * A shared vault a restore makes under the id its record chose: when that vault's first entry left the device and was
 * refused after the server looked, the id is spent. The next restore of the file reads it, signs nothing for it, makes the
 * vault under a new id, and puts the vault's items there. Over the real server, the refusal made by a proxy.
 */
class RestoreSpentIdTest {
    private val env = RestoreFiles.env

    /** The vault ids of every log append that passed the proxy, in order. */
    private fun appendsTo(p: LyingProxy): List<String> = p.seen.filter { it.startsWith("POST /api/v1/vaults/") && it.endsWith("/log") }
        .map { it.removePrefix("POST /api/v1/vaults/").removeSuffix("/log") }

    private fun vaults(w: CliWorld, home: File): List<JsonObject> = Json.parseToJsonElement(w.run(home, "vault", "list", "--json").ok()).jsonArray.map { it.jsonObject }

    private fun itemNames(w: CliWorld, home: File, vault: String): List<String> =
        Json.parseToJsonElement(w.run(home, "item", "list", vault, "--json").ok()).jsonArray.map { it.jsonObject.getValue("doc").jsonObject.getValue("name").jsonPrimitive.content }

    @Test fun aVaultWhoseFirstEntryWasRefusedIsMadeUnderANewIdByTheNextRestoreAndItsItemsGoThere() {
        TestServer().use { s -> LyingProxy(s).use { p ->
            val w = CliWorld(s)
            val me = w.account("me@example.org")
            val file = RestoreFiles.write(w.tmp, "three.andvari", RestoreFiles.bytes(RestoreFiles.threeVaults()))
            fun restore() = w.run(me, "restore", "--backup", file.path, "--vaults", RestoreFiles.FAMILY, env = { env[it] }, dial = p.address)

            // The first entry of "Family" is refused after the look, nothing stored: the restore stops there.
            p.answer = mapOf(WireRoute.LOG_APPEND to { _, _ -> 403 to """{"error":"quota_exceeded","message":"full"}""" })
            val first = restore()
            p.answer = emptyMap()
            val spent = appendsTo(p).single()

            val second = restore()
            val family = vaults(w, me).filter { it.getValue("name").jsonPrimitive.content == "Family" }.map { it.getValue("vaultId").jsonPrimitive.content }
            assertEquals(
                listOf("first stopped" to true, "second" to 0, "posts for the spent id" to 1, "one Family" to 1).toString(),
                listOf("first stopped" to (first.code != 0), "second" to second.code, "posts for the spent id" to appendsTo(p).count { it == spent },
                    "one Family" to family.size).toString(),
                "first: ${first.err}\nsecond: ${second.out}${second.err}",
            )
            assertNotEquals(spent, family.single(), "made under a new id")
            assertEquals(listOf("Router", "Wifi"), itemNames(w, me, family.single()).sorted(), "the vault's items went there")
        } }
    }

    /**
     * The same restore, whose next run makes the vault under a new id: that run stops after the new id's first entry was
     * sent, which the server stores while its answer is lost. The run after it asks again for that same id, so the vault
     * the server stored is the restore's vault: no third id, one "Family", and the items there. The new id was saved with
     * the record before its first send; unsaved, the run after the stop would start again from the spent id and make a
     * second "Family".
     */
    @Test fun aRestoreStoppedAfterTheFirstSendUnderItsNewIdAsksForThatIdAgainAndMakesNoSecondVault() {
        TestServer().use { s -> LyingProxy(s).use { p ->
            val w = CliWorld(s)
            val me = w.account("me@example.org")
            val file = RestoreFiles.write(w.tmp, "three.andvari", RestoreFiles.bytes(RestoreFiles.threeVaults()))
            fun restore() = w.run(me, "restore", "--backup", file.path, "--vaults", RestoreFiles.FAMILY, env = { env[it] }, dial = p.address)

            p.answer = mapOf(WireRoute.LOG_APPEND to { _, _ -> 403 to """{"error":"quota_exceeded","message":"full"}""" })
            val first = restore()
            val spent = appendsTo(p).single()
            // Stored by the server, and the connection closed before any answer.
            p.answer = mapOf(WireRoute.LOG_APPEND to { _, forward -> forward(); throw java.io.IOException("answer lost after the server stored it") })
            val second = restore()
            p.answer = emptyMap()
            val sentUnder = appendsTo(p).last()

            val third = restore()
            val family = vaults(w, me).filter { it.getValue("name").jsonPrimitive.content == "Family" }.map { it.getValue("vaultId").jsonPrimitive.content }
            assertEquals(
                listOf("first stopped" to true, "second stopped" to true, "third" to 0, "ids sent to" to 2, "one Family" to 1, "under the id sent before the stop" to true).toString(),
                listOf("first stopped" to (first.code != 0), "second stopped" to (second.code != 0), "third" to third.code, "ids sent to" to appendsTo(p).distinct().size,
                    "one Family" to family.size, "under the id sent before the stop" to (family.singleOrNull() == sentUnder && sentUnder != spent)).toString(),
                "second: ${second.out}${second.err}\nthird: ${third.out}${third.err}",
            )
            assertEquals(listOf("Router", "Wifi"), itemNames(w, me, family.single()).sorted(), "the vault's items went there")
        } }
    }
}
