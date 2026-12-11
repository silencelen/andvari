package io.silencelen.andvari.cli.e2e

import io.silencelen.andvari.core.client.BackupPayload
import io.silencelen.andvari.core.client.BackupVault
import io.silencelen.andvari.core.client.restore.RestoreOpening
import io.silencelen.andvari.core.client.restore.RestoreResult
import io.silencelen.andvari.core.client.restore.RestoreStop
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue

/**
 * A backup whose attached files are arranged as no honest writer arranges them, the way a co-member's planted item made
 * them with the writers before this change: one file named twice under one item, one file id under items of two vaults,
 * an entry under an item whose document does not name it, an entry naming no part. The restore no longer refuses such a
 * file whole. It restores every item it can, leaves out only the entries (and, where an entry is ambiguous, the file
 * references) involved, never another item, and names each left out. Nothing crosses vaults: the bytes of a part under
 * an item of one vault never land under an item of another, and the restore fetches nothing from the server. A run
 * stopped half-way and run again stores no item twice.
 *
 * Bed: the shared restore ([io.silencelen.andvari.core.client.restore.BackupRestore]) over a real account of the test
 * server, as [RestoreRealPartsTest] runs it. The names of what is left out come from [BackupDupRefsCliSeam].
 */
class BackupDupRefsRestoreTest {
    private val f = DupRefsFiles
    private val personal = f.PERSONAL
    private val family = f.FAMILY
    private val x = "44444444-4444-4444-8444-4444444444c1"
    private val y = "44444444-4444-4444-8444-4444444444c2"
    private val z = "44444444-4444-4444-8444-4444444444c3"

    private fun vaults(vararg v: BackupVault) = v.toList()
    private val personalVault = BackupVault(personal, "personal", "Personal", "owner")
    private val familyVault = BackupVault(family, "shared", "Family", "owner")

    private fun payload(items: List<io.silencelen.andvari.core.client.BackupItem>, entries: List<io.silencelen.andvari.core.client.BackupAttachmentEntry>, vararg v: BackupVault) =
        BackupPayload(exportedAt = 1_760_000_000_000L, origin = "https://old.example", vaults = vaults(*v), items = items, attachments = entries)

    // ---- one file named twice ----

    @Test fun theSamePairTwiceUnderOneItem_opens_restoresEveryItem_theFileAtMostOnce_andNamesTheExtraEntry() {
        TestServer().use { it.journey {
            val w = watchedAlice()
            val k = List(3) { f.crypto.randomBytes(32) }
            val p = payload(
                listOf(f.item(1, personal, "Bank", f.ref(x, "scan.pdf", 4)), f.item(2, personal, "Mail", f.ref(y, "mail.pdf", 4))),
                listOf(f.entry(1, x, 1, "scan.pdf", 4, k[0]), f.entry(2, x, 1, "scan.pdf", 4, k[1]), f.entry(3, y, 2, "mail.pdf", 4, k[2])),
                personalVault,
            )
            val bytes = f.sealed(p, listOf(k[0] to "SCAN", k[1] to "SCAN", k[2] to "MAIL"), "eeeeeeee-eeee-4eee-8eee-eeeeeeeee301")
            val file = f.opened(bytes)
            val restore = w.restore()
            val preview = restore.preview(file)
            assertTrue(BackupDupRefsCliSeam.leftOutFiles(preview).names(1, FileLeftOutReason.DUPLICATE, "scan.pdf", 1, 2), "named before anything is sent: ${BackupDupRefsCliSeam.leftOutFiles(preview)}")
            val done = assertIs<RestoreResult.Done>(restore.restore(file, setOf(personal)))
            assertEquals(2, done.stored)
            assertEquals(emptyList(), done.refused, "the server refused nothing")
            assertTrue(BackupDupRefsCliSeam.leftOutFiles(done).names(1, FileLeftOutReason.DUPLICATE, "scan.pdf", 1, 2), "named at the end: ${BackupDupRefsCliSeam.leftOutFiles(done)}")
            val held = heldItems(w.session)
            val bank = held.single { i -> i.name == "Bank" }
            assertTrue(bank.fileIds.size <= 1, "the item names its file at most once: ${bank.fileIds}")
            assertTrue(bank.files.all { (n, t) -> n == "scan.pdf" && t == "SCAN" }, "${bank.files}")
            assertEquals(listOf("mail.pdf" to "MAIL"), held.single { i -> i.name == "Mail" }.files)
        } }
    }

    @Test fun aDocumentNamingOneFileTwiceWithOneEntry_comesBackWithTheFileOnce_andTheServerRefusesNothing() {
        // What a writer that writes each (item, file) once makes of the planted document: the document still names it twice.
        TestServer().use { it.journey {
            val w = watchedAlice()
            val k = f.crypto.randomBytes(32)
            val scan = f.ref(x, "scan.pdf", 4)
            val p = payload(listOf(f.item(1, personal, "Bank", scan, scan)), listOf(f.entry(1, x, 1, "scan.pdf", 4, k)), personalVault)
            val file = f.opened(f.sealed(p, listOf(k to "SCAN"), "eeeeeeee-eeee-4eee-8eee-eeeeeeeee302"))
            val done = assertIs<RestoreResult.Done>(w.restore().restore(file, setOf(personal)))
            assertEquals(emptyList(), done.refused, "the server refused nothing")
            assertEquals(1, done.stored)
            val bank = heldItems(w.session).single()
            assertEquals(listOf("scan.pdf" to "SCAN"), bank.files, "the file comes back once")
        } }
    }

    // ---- one file id under items of two vaults ----

    /** "A" (personal) and "C" (Family) name the file x, each with an entry and a part of its own; "B" (personal) names y. */
    private fun twoVaults(fileId: String): ByteArray {
        val k = List(3) { f.crypto.randomBytes(32) }
        val p = payload(
            listOf(f.item(1, personal, "A", f.ref(x, "a.txt", 4)), f.item(2, personal, "B", f.ref(y, "b.txt", 4)), f.item(3, family, "C", f.ref(x, "a.txt", 4))),
            listOf(f.entry(1, x, 1, "a.txt", 4, k[0]), f.entry(2, y, 2, "b.txt", 4, k[1]), f.entry(3, x, 3, "a.txt", 4, k[2])),
            personalVault, familyVault,
        )
        return f.sealed(p, listOf(k[0] to "AAAA", k[1] to "BBBB", k[2] to "EVIL"), fileId)
    }

    @Test fun oneFileIdUnderTwoVaults_opens_everyItemComesBack_theFileUnderNeither_bothNamed_nothingFetched() {
        TestServer().use { it.journey {
            val w = watchedAlice()
            val file = f.opened(twoVaults("eeeeeeee-eeee-4eee-8eee-eeeeeeeee303"))
            val restore = w.restore()
            val preview = restore.preview(file)
            val before = BackupDupRefsCliSeam.leftOutFiles(preview)
            assertTrue(before.names(1, FileLeftOutReason.OTHER_VAULT, "a.txt", 1) && before.names(3, FileLeftOutReason.OTHER_VAULT, "a.txt", 3), "$before")
            val gets = w.gets.get()
            val done = assertIs<RestoreResult.Done>(restore.restore(file, setOf(personal, family)))
            assertEquals(gets, w.gets.get(), "the restore fetched nothing from the server")
            assertEquals(3, done.stored)
            val after = BackupDupRefsCliSeam.leftOutFiles(done)
            assertTrue(after.names(1, FileLeftOutReason.OTHER_VAULT, "a.txt", 1) && after.names(3, FileLeftOutReason.OTHER_VAULT, "a.txt", 3), "$after")
            assertTrue(after.none { e -> e.itemId == f.id(2) }, "nothing of B is left out: $after")
            val held = heldItems(w.session)
            assertEquals(listOf("A", "B", "C"), held.map { i -> i.name }.sorted(), "every item comes back")
            assertEquals(emptyList(), held.single { i -> i.name == "A" }.files)
            assertEquals(emptyList(), held.single { i -> i.name == "C" }.files)
            assertEquals(listOf("b.txt" to "BBBB"), held.single { i -> i.name == "B" }.files)
            assertTrue(held.single { i -> i.name == "C" }.vaultId != w.session.personalVaultId, "C stays out of the personal vault")
        } }
    }

    @Test fun oneFileIdUnderTwoVaults_withOnlyThePersonalVaultChosen_restoresItWhole_andNoOtherVaultsBytesLand() {
        TestServer().use { it.journey {
            val w = watchedAlice()
            val file = f.opened(twoVaults("eeeeeeee-eeee-4eee-8eee-eeeeeeeee304"))
            val gets = w.gets.get()
            val done = assertIs<RestoreResult.Done>(w.restore().restore(file, setOf(personal)))
            assertEquals(gets, w.gets.get(), "the restore fetched nothing from the server")
            assertEquals(2, done.stored)
            val held = heldItems(w.session)
            assertEquals(listOf("A", "B"), held.map { i -> i.name }.sorted())
            assertTrue(held.all { i -> i.vaultId == w.session.personalVaultId })
            assertTrue(held.flatMap { i -> i.files }.none { (_, t) -> t == "EVIL" }, "a part under another vault's item never lands here")
            assertEquals(listOf("b.txt" to "BBBB"), held.single { i -> i.name == "B" }.files)
        } }
    }

    @Test fun aRunStoppedHalfWayOverTwoVaultsAndRunAgain_storesNoItemTwice() {
        TestServer().use { it.journey {
            val w = watchedAlice()
            val bytes = twoVaults("eeeeeeee-eeee-4eee-8eee-eeeeeeeee305")
            w.loseNextPush.set(true)
            val first = w.restore().restore(f.opened(bytes), setOf(personal, family))
            assertIs<RestoreStop.BatchRefused>(assertIs<RestoreResult.Stopped>(first).stop)
            val again = w.restarted()
            assertIs<RestoreResult.Done>(w.restore(again).restore(f.opened(bytes), setOf(personal, family)))
            val third = assertIs<RestoreResult.Done>(w.restore(again).restore(f.opened(bytes), setOf(personal, family)))
            assertEquals(0, third.stored, "a third run stores nothing")
            val held = heldItems(again)
            assertEquals(listOf("A", "B", "C"), held.map { i -> i.name }.sorted(), "no item twice")
            assertEquals(1, again.vaultIds().count { v -> v != again.personalVaultId }, "no vault twice")
            assertTrue(held.flatMap { i -> i.files }.none { (_, t) -> t == "EVIL" || t == "AAAA" })
        } }
    }

    // ---- an entry under an item that does not name it ----

    @Test fun anEntryUnderAnItemWhoseDocumentDoesNotNameIt_isLeftOutAndNamed_andTheItemsComeBack() {
        TestServer().use { it.journey {
            val w = watchedAlice()
            val k = List(3) { f.crypto.randomBytes(32) }
            val p = payload(
                // Bank names x only; Mail names nothing.
                listOf(f.item(1, personal, "Bank", f.ref(x, "scan.pdf", 4)), f.item(2, personal, "Mail")),
                listOf(f.entry(1, x, 1, "scan.pdf", 4, k[0]), f.entry(2, y, 2, "other.pdf", 4, k[1]), f.entry(3, z, 1, "extra.pdf", 4, k[2])),
                personalVault,
            )
            val file = f.opened(f.sealed(p, listOf(k[0] to "SCAN", k[1] to "MAIL", k[2] to "ZZZZ"), "eeeeeeee-eeee-4eee-8eee-eeeeeeeee306"))
            val done = assertIs<RestoreResult.Done>(w.restore().restore(file, setOf(personal)))
            assertEquals(2, done.stored)
            val named = BackupDupRefsCliSeam.leftOutFiles(done)
            assertTrue(named.names(2, FileLeftOutReason.NOT_NAMED_BY_ITEM, "other.pdf", 2), "$named")
            assertTrue(named.names(1, FileLeftOutReason.NOT_NAMED_BY_ITEM, "extra.pdf", 3), "$named")
            val held = heldItems(w.session)
            assertEquals(listOf("scan.pdf" to "SCAN"), held.single { i -> i.name == "Bank" }.files)
            assertEquals(emptyList(), held.single { i -> i.name == "Mail" }.files)
        } }
    }

    // ---- an entry naming no part ----

    @Test fun anEntryNamingNoPart_isLeftOutAndNamed_andTheItemsComeBackWithoutIt() {
        TestServer().use { it.journey {
            val w = watchedAlice()
            val k = List(3) { f.crypto.randomBytes(32) }
            val p = payload(
                listOf(f.item(1, personal, "Bank", f.ref(x, "scan.pdf", 4)), f.item(2, personal, "Mail", f.ref(y, "mail.pdf", 4)), f.item(3, personal, "Shop", f.ref(z, "shop.pdf", 4))),
                listOf(f.entry(0, x, 1, "scan.pdf", 4, k[0]), f.entry(-1, y, 2, "mail.pdf", 4, k[1]), f.entry(1, z, 3, "shop.pdf", 4, k[2])),
                personalVault,
            )
            val file = f.opened(f.sealed(p, listOf(k[2] to "SHOP"), "eeeeeeee-eeee-4eee-8eee-eeeeeeeee307"))
            val done = assertIs<RestoreResult.Done>(w.restore().restore(file, setOf(personal)))
            assertEquals(3, done.stored)
            val named = BackupDupRefsCliSeam.leftOutFiles(done)
            assertTrue(named.names(1, FileLeftOutReason.NO_SECTION, "scan.pdf", 0), "$named")
            assertTrue(named.names(2, FileLeftOutReason.NO_SECTION, "mail.pdf", -1), "$named")
            val held = heldItems(w.session)
            assertEquals(emptyList(), held.single { i -> i.name == "Bank" }.files)
            assertEquals(emptyList(), held.single { i -> i.name == "Mail" }.files)
            assertEquals(listOf("shop.pdf" to "SHOP"), held.single { i -> i.name == "Shop" }.files)
        } }
    }

    // ---- the personal vault always comes back ----

    @Test fun aBadArrangementInASharedVaultNeverKeepsThePersonalVaultFromOpening() {
        TestServer().use { it.journey {
            val w = watchedAlice()
            val k = List(4) { f.crypto.randomBytes(32) }
            // Every bad entry is in Family: the same pair twice under C, and an entry under D, which names nothing.
            val p = payload(
                listOf(f.item(1, personal, "Bank", f.ref(x, "scan.pdf", 4)), f.item(3, family, "C", f.ref(y, "c.txt", 4)), f.item(4, family, "D")),
                listOf(f.entry(1, x, 1, "scan.pdf", 4, k[0]), f.entry(2, y, 3, "c.txt", 4, k[1]), f.entry(3, y, 3, "c.txt", 4, k[2]), f.entry(4, z, 4, "d.txt", 4, k[3])),
                personalVault, familyVault,
            )
            val bytes = f.sealed(p, listOf(k[0] to "SCAN", k[1] to "CCCC", k[2] to "CCCC", k[3] to "DDDD"), "eeeeeeee-eeee-4eee-8eee-eeeeeeeee308")
            assertIs<RestoreOpening.Opened>(f.open(bytes), "the file opens")
            val done = assertIs<RestoreResult.Done>(w.restore().restore(f.opened(bytes), setOf(personal)))
            assertEquals(1, done.stored)
            assertEquals(listOf("scan.pdf" to "SCAN"), heldItems(w.session).single().files)
        } }
    }
}
