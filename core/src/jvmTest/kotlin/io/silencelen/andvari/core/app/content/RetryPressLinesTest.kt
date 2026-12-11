package io.silencelen.andvari.core.app.content

import io.silencelen.andvari.core.app.ActionResult
import io.silencelen.andvari.core.app.AttachmentRules
import io.silencelen.andvari.core.app.CopyKey
import io.silencelen.andvari.core.app.InMemoryBlobs
import io.silencelen.andvari.core.app.InMemoryFillSnapshots
import io.silencelen.andvari.core.app.InMemorySaveQueue
import io.silencelen.andvari.core.app.LoginInput
import io.silencelen.andvari.core.client.InMemoryVaultCache
import io.silencelen.andvari.core.client.items.ItemRig
import io.silencelen.andvari.core.client.onboard.OpenedAccount
import io.silencelen.andvari.core.crypto.Bytes
import io.silencelen.andvari.core.crypto.KdfParams
import io.silencelen.andvari.core.trust.GenesisFieldsRig
import io.silencelen.andvari.core.trust.VerifiedGenesis
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlin.test.fail

/**
 * A line that sends the person to try again names the press that does it, in the proposed words byte for byte as the
 * fixtures hold them (one line per key: its name, a tab, its words; written from the wording page by a script, never
 * retyped). Each press of a copy that did not finish says its own line; an import interrupted before anything was
 * saved, and one that stopped part of the way, say theirs above the import's own button.
 *
 * Every case runs the real item engine under the real content.
 */
class RetryPressLinesTest {
    private class TestHost(val r: ItemRig) : ContentHost {
        override fun wallMs(): Long = r.now
        override fun attachmentLimits() = AttachmentRules.limits(null, null)
        override fun origin(): String = "https://vault.example.com"
        override fun userId(): String = r.userId
        override fun accountId(): String = "0123456789abcdef0123456789abcdef"
        override fun backupKdfParams(): KdfParams? = null
        override fun offlineCacheAllowed(): Boolean = true
    }

    private fun unlock(r: ItemRig): OpenedAccount {
        val seed = ByteArray(32) { 4 }
        val identity = r.crypto.boxKeypairFromSeed(seed)
        val genesis = VerifiedGenesis(GenesisFieldsRig.of(r.userId, Bytes.toB64(identity.publicKey), "instance", r.personal, 0), "00".repeat(32))
        return OpenedAccount(r.userId, ByteArray(32) { 1 }, identity, r.crypto.signKeypairFromSeed(seed), genesis, r.personal, ByteArray(32) { 7 })
    }

    private fun content(r: ItemRig): EngineVaultContent {
        r.server.echo = true
        r.server.journal = true
        return EngineVaultContent(r.engine, r.crypto, TestHost(r), ContentKeeping(unlock(r), InMemoryFillSnapshots(), InMemoryFillSnapshots(), InMemoryBlobs(), InMemoryFillSnapshots(), InMemorySaveQueue(), InMemoryFillSnapshots()))
    }

    private fun rows(resource: String): List<Pair<String, String>> =
        RetryPressLinesTest::class.java.getResource(resource)!!.readText(Charsets.UTF_8)
            .split('\n').filter { it.isNotEmpty() }.map {
                val tab = it.indexOf('\t')
                it.substring(0, tab) to it.substring(tab + 1)
            }

    private val retry = rows("/proposed-words-retry.tsv")

    private fun words(name: String): String = retry.single { it.first == name }.second

    private val restWords: String = rows("/proposed-words-2.tsv").single { it.first == CopyKey.IMPORT_RETRY_THE_REST.name }.second

    /** What the constant [name] ("Owner.NAME") holds, read by its name: a line not made yet is a red case, not a compile error. */
    private fun constant(name: String): String? {
        val owner = when (name.substringBefore('.')) {
            "ImportCopy" -> "io.silencelen.andvari.core.app.ImportCopy"
            "ContentCopy" -> "io.silencelen.andvari.core.app.content.ContentCopy"
            else -> fail("$name: no such owner")
        }
        return try {
            Class.forName(owner).getField(name.substringAfter('.')).get(null) as String
        } catch (e: NoSuchFieldException) {
            null
        }
    }

    private fun bytes(s: String) = s.toByteArray(Charsets.UTF_8)

    private fun login(name: String) = LoginInput(name, "me", "pw", listOf("https://example.com"), "", "", false)

    private val csv = "name,url,username,password,note\n" + (1..450).joinToString("") { "Site $it,https://s$it.test,user$it,pw$it,\n" }

    @Test
    fun eachLineCarriesItsWordsByteForByte() {
        assertEquals(
            listOf("ImportCopy.INTERRUPTED", "ContentCopy.MOVE_RETRY_COPY", "ContentCopy.MOVE_RETRY_MOVE", "ContentCopy.MOVE_RETRY_COPY_TO_PERSONAL"),
            retry.map { it.first },
            "one fixture row per line",
        )
        for ((name, words) in retry) {
            val held = assertNotNull(constant(name), "$name is a line of the shared code")
            assertTrue(bytes(words).contentEquals(bytes(held)), "$name: $held")
        }
        assertTrue(bytes(restWords).contentEquals(bytes(CopyKey.IMPORT_RETRY_THE_REST.english)), CopyKey.IMPORT_RETRY_THE_REST.english)
        assertEquals(3, retry.drop(1).map { it.second }.toSet().size, "each press has a line of its own")
    }

    @Test
    fun aCopyOfOneItemNotConfirmed_namesTheCopyPress() = runBlocking<Unit> {
        val r = ItemRig()
        r.openShared()
        val c = content(r)
        assertEquals(ActionResult.Ok, c.saveLogin(null, login("Wifi"), null))
        val id = c.state.items.single().itemId
        r.server.emptyResultsVaults.add(r.shared) // the copy is sent; its answer confirms nothing
        val said = assertIs<ActionResult.Failed>(c.moveOrCopyItem(id, r.shared, false))
        assertEquals(words("ContentCopy.MOVE_RETRY_COPY"), said.message)
    }

    @Test
    fun aMoveOfOneItemNotConfirmed_namesTheMovePress() = runBlocking<Unit> {
        val r = ItemRig()
        r.openShared()
        val c = content(r)
        assertEquals(ActionResult.Ok, c.saveLogin(null, login("Wifi"), null))
        val id = c.state.items.single().itemId
        r.server.emptyResultsVaults.add(r.shared)
        val said = assertIs<ActionResult.Failed>(c.moveOrCopyItem(id, r.shared, true))
        assertEquals(words("ContentCopy.MOVE_RETRY_MOVE"), said.message)
    }

    @Test
    fun aMoveWhoseDeleteGotNoAnswer_namesTheMovePress() = runBlocking<Unit> {
        val r = ItemRig()
        r.openShared()
        val c = content(r)
        assertEquals(ActionResult.Ok, c.saveLogin(null, login("Wifi"), null))
        val id = c.state.items.single().itemId
        r.server.offlineAfterNextPush = true // the copy lands; the delete leg gets no answer
        val said = assertIs<ActionResult.Failed>(c.moveOrCopyItem(id, r.shared, true))
        assertEquals(words("ContentCopy.MOVE_RETRY_MOVE"), said.message)
    }

    @Test
    fun aCopyOfAVaultsItemsIntoThePersonalVaultNotConfirmed_namesThatPress() = runBlocking<Unit> {
        val r = ItemRig()
        r.openShared()
        val c = content(r)
        assertEquals(ActionResult.Ok, c.saveLogin(null, login("Wifi"), r.shared))
        r.server.emptyResultsVaults.add(r.personal)
        val said = assertIs<ActionResult.Failed>(c.saveVaultItemsToPersonal(r.shared))
        assertEquals(words("ContentCopy.MOVE_RETRY_COPY_TO_PERSONAL"), said.message)
    }

    @Test
    fun anImportInterruptedBeforeAnythingWasSaved_saysItsLine_besideTheImportsOwnButton() = runBlocking<Unit> {
        val r = ItemRig(InMemoryVaultCache())
        val c = content(r)
        c.syncQuietly()
        assertEquals(ActionResult.Ok, c.importCsv(csv.encodeToByteArray()))
        r.server.hold = { route -> if (route == "push") r.server.offline = true }
        assertEquals(ActionResult.Ok, c.confirmImport())
        assertEquals(words("ImportCopy.INTERRUPTED"), c.state.csvImport?.error)
        assertTrue(c.state.csvImport!!.retryable, "the import's own button tries it again")
    }

    @Test
    fun anImportStoppedPartOfTheWay_endsWithItsLineForTheRest() = runBlocking<Unit> {
        val r = ItemRig(InMemoryVaultCache())
        val c = content(r)
        c.syncQuietly()
        assertEquals(ActionResult.Ok, c.importCsv(csv.encodeToByteArray()))
        var pushes = 0
        r.server.hold = { route -> if (route == "push" && ++pushes == 2) r.server.offline = true }
        assertEquals(ActionResult.Ok, c.confirmImport())
        r.server.hold = null
        val line = assertNotNull(c.state.csvImport?.error, "the import says why it stopped")
        assertTrue(line.endsWith(" $restWords"), line)
        assertTrue(c.state.csvImport!!.retryable, "the import's own button tries it again")
    }
}
