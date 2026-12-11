package io.silencelen.andvari.server

import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpMethod
import io.silencelen.andvari.core.trust.MemberRole
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals

/**
 * Keeping files changes who can reach them in no way. A file a live item names, one only a kept version names and one
 * only a tombstone names are each out of reach for an account outside the vault, for a reader (no upload, no binding)
 * and for a member who was removed, the files of the item they deleted while still a member included: no download, no
 * upload under the id, no put that binds it, no restore or purge of the item, no history. These are controls: they hold
 * on the server before the change too, where some of the files are already gone.
 */
class FileKeepAccessTest {
    private val get = HttpMethod.Get
    private val post = HttpMethod.Post

    @Test
    fun control_anOutsiderAndAReader_reachNoKeptFile() = fileKeepTest {
        val alice = member("alice@example.com")
        val dan = member("dan@example.com")
        val eve = member("eve@example.com")
        val v = sharedVault(alice)
        v.add(dan, MemberRole.READER)
        val live = uuid(); val edited = uuid(); val deleted = uuid()
        val f = send(alice, v.vaultId, live, 50)
        put(alice, v.vaultId, live, listOf(f), base = 0)
        val g = send(alice, v.vaultId, edited, 51)
        val editRev = put(alice, v.vaultId, edited, listOf(g), base = 0).newItemRev!!
        put(alice, v.vaultId, edited, emptyList(), base = editRev)
        val h = send(alice, v.vaultId, deleted, 52)
        val deadRev = put(alice, v.vaultId, deleted, listOf(h), base = 0).newItemRev!!
        delete(alice, v.vaultId, deleted, deadRev)

        val wrong = ArrayList<String>()
        suspend fun expect(what: String, status: Int, code: String?, actual: io.ktor.client.statement.HttpResponse) {
            if (actual.status.value != status || (code != null && actual.errorCode() != code)) {
                wrong += "$what: answered ${actual.status.value} ${actual.bodyAsText().take(120)}, expected $status ${code ?: ""}"
            }
        }
        suspend fun expectPut(what: String, status: String, reason: String?, r: io.silencelen.andvari.core.model.wire.MutationResult) {
            if (r.status != status || (reason != null && r.reason != reason)) wrong += "$what: ${r.status} ${r.reason}, expected $status ${reason ?: ""}"
        }

        for ((name, file, itemId) in listOf(Triple("live", f, live), Triple("version-kept", g, edited), Triple("tombstone-kept", h, deleted))) {
            // The outsider.
            expect("outsider downloads $name", 403, "no_grant", download(eve, file))
            expect("outsider uploads $name into the vault", 403, "no_grant", c.upload(eve.token, file.id, v.vaultId, itemId, file.bytes))
            expectPut("outsider binds $name in the vault", "denied", null, put(eve, v.vaultId, uuid(), listOf(file), base = 0))
            expectPut("outsider binds $name in their own vault", "rejected", "unknown_attachment", put(eve, eve.personalVaultId, uuid(), listOf(file), base = 0))
            expect("outsider restores the item of $name", 403, "no_grant", c.call(post, "/api/v1/items/$itemId/restore", fileKeepRestoreBody(listOf(file)), eve.token))
            expect("outsider reads the history of the item of $name", 403, "no_grant", c.call(get, "/api/v1/items/$itemId/versions", token = eve.token))
            // The reader: no upload, no binding, no restore.
            expect("reader uploads $name", 403, "no_write_grant", c.upload(dan.token, file.id, v.vaultId, itemId, file.bytes))
            expectPut("reader binds $name", "denied", null, put(dan, v.vaultId, uuid(), listOf(file), base = 0))
            expect("reader restores the item of $name", 403, "no_grant", c.call(post, "/api/v1/items/$itemId/restore", fileKeepRestoreBody(listOf(file)), dan.token))
        }
        // An id still stored in the vault cannot be taken for a file of the outsider's own (both servers store these two).
        for ((name, file) in listOf("live" to f, "version-kept" to g)) {
            expect("outsider takes the id of $name", 403, "no_grant", c.upload(eve.token, file.id, eve.personalVaultId, uuid(), attachmentBytes(64, 59)))
        }
        expect("outsider purges the deleted item", 403, "no_grant", c.call(post, "/api/v1/items/$deleted/purge", null, eve.token))
        expect("reader purges the deleted item", 403, "no_grant", c.call(post, "/api/v1/items/$deleted/purge", null, dan.token))
        assertEquals(emptyList(), wrong, wrong.joinToString("\n"))

        // Whatever is stored is still the owner's bytes.
        for (file in listOf(f, g, h)) {
            if (fileOnDisk(s, file)) assertContentEquals(file.bytes.copyOfRange(24, file.bytes.size), s.attachments.file(file.id).readBytes(), "the stored bytes are unchanged")
        }
        assertEveryRowHasItsFile("after the refusals")
    }

    @Test
    fun control_aRemovedMember_reachesNoFileOfTheItemTheyDeleted() = fileKeepTest {
        val alice = member("alice@example.com")
        val bob = member("bob@example.com")
        val v = sharedVault(alice, bob)
        val x = uuid(); val edited = uuid()
        val f = send(alice, v.vaultId, x, 60)
        val namedRev = put(alice, v.vaultId, x, listOf(f), base = 0).newItemRev!!
        assertDownloads(bob, f, "while a member, before the delete")
        val h = send(bob, v.vaultId, edited, 61)
        val editRev = put(bob, v.vaultId, edited, listOf(h), base = 0).newItemRev!!
        put(bob, v.vaultId, edited, emptyList(), base = editRev)
        delete(bob, v.vaultId, x, namedRev)
        v.remove(bob)

        val wrong = ArrayList<String>()
        suspend fun expect(what: String, status: Int, code: String?, actual: io.ktor.client.statement.HttpResponse) {
            if (actual.status.value != status || (code != null && actual.errorCode() != code)) {
                wrong += "$what: answered ${actual.status.value} ${actual.bodyAsText().take(120)}, expected $status ${code ?: ""}"
            }
        }
        expect("removed member downloads the deleted item's file", 403, "no_grant", download(bob, f))
        expect("removed member downloads a version-kept file", 403, "no_grant", download(bob, h))
        expect("removed member uploads the deleted item's file", 403, "no_grant", c.upload(bob.token, f.id, v.vaultId, x, f.bytes))
        expect("removed member restores the deleted item", 403, "no_grant", c.call(post, "/api/v1/items/$x/restore", fileKeepRestoreBody(listOf(f)), bob.token))
        expect("removed member purges the deleted item", 403, "no_grant", c.call(post, "/api/v1/items/$x/purge", null, bob.token))
        expect("removed member reads the history", 403, "no_grant", c.call(get, "/api/v1/items/$edited/versions", token = bob.token))
        expect("removed member takes a version-kept id", 403, "no_grant", c.upload(bob.token, h.id, bob.personalVaultId, uuid(), attachmentBytes(64, 62)))
        val revive = put(bob, v.vaultId, x, listOf(f), base = namedRev)
        if (revive.status != "denied") wrong += "removed member's edit over the delete: ${revive.status} ${revive.reason}, expected denied"
        val own = put(bob, bob.personalVaultId, uuid(), listOf(f), base = 0)
        if (own.status != "rejected" || own.reason != "unknown_attachment") wrong += "removed member binds the file in their own vault: ${own.status} ${own.reason}"
        assertEquals(emptyList(), wrong, wrong.joinToString("\n"))
        assertEveryRowHasItsFile("after the refusals")
    }
}
