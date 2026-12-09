package io.silencelen.andvari.core.app.content

import io.silencelen.andvari.core.app.ActionResult
import io.silencelen.andvari.core.app.AttachmentRules
import io.silencelen.andvari.core.client.ItemDoc
import io.silencelen.andvari.core.client.LoginData
import io.silencelen.andvari.core.client.PasskeyRecord
import io.silencelen.andvari.core.client.PasswordHistoryEntry
import io.silencelen.andvari.core.client.items.ItemResult
import io.silencelen.andvari.core.client.items.ItemRig
import io.silencelen.andvari.core.client.items.LogHeadStamp
import io.silencelen.andvari.core.client.items.VaultClosedReason
import io.silencelen.andvari.core.client.items.VaultStanding
import io.silencelen.andvari.core.client.items.VaultAccess
import io.silencelen.andvari.core.crypto.Bytes
import io.silencelen.andvari.core.crypto.KdfParams
import io.silencelen.andvari.core.model.wire.SyncItem
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * The create side of passkeys in the shared code (spec 08 §6, §7): the exclude list a site's creation is checked
 * against, and the save of a new record into the personal vault, which replaces the record of a login that already
 * holds one for the same site and account, keeps the replaced one in the item's versions, takes the site's address only
 * where it belongs to the site, and writes only a record the format reads back as it was.
 */
class PasskeyCreateTest {
    private class Host(val r: ItemRig) : ContentHost {
        override fun wallMs(): Long = r.now
        override fun attachmentLimits() = AttachmentRules.limits(null, null)
        override fun origin(): String = "https://vault.example.com"
        override fun userId(): String = r.userId
        override fun accountId(): String = "0123456789abcdef0123456789abcdef"
        override fun backupKdfParams(): KdfParams? = null
    }

    private val cred = "Y3JlZC1vbmUtc2l4dGVlbg"
    private val otherCred = "Y3JlZC10d28tc2l4dGVlbg"
    private val newCred = "bmV3LWNyZWQtc2l4dGVlbg"
    private val keyDer = "S0VZLUJZVEVTLU5PVC1QUklOVEVE"
    private val handle = "dXNlci1oYW5kbGU"

    private fun record(
        id: String = cred, rp: String = "example.com", at: Long = 1_000L, user: String = handle,
        rpName: String? = "Example", userName: String = "ana@example.com",
    ) = PasskeyRecord(
        credentialId = id, rpId = rp, rpName = rpName, userHandle = user, userName = userName,
        userDisplayName = "Ana", alg = -7, privateKey = keyDer, createdAt = at,
    )

    private fun login(name: String, pk: PasskeyRecord?) = ItemDoc(
        type = "login", name = name, notes = "n", favorite = true,
        login = LoginData(
            username = "ana", password = "pw-1", uris = listOf("https://example.com", "https://login.example.com"),
            passwordHistory = listOf(PasswordHistoryEntry("pw-0", 5L)), passkey = pk,
        ),
    )

    private fun personalRow(r: ItemRig, id: String, d: ItemDoc, rev: Long, updatedAt: Long = rev): SyncItem =
        r.itemRow(id, r.personal, r.personalKey, d, rev = rev).copy(updatedAt = updatedAt)

    private fun content(r: ItemRig, personal: List<SyncItem>, sharedRole: String? = null, shared: List<SyncItem> = emptyList()): EngineVaultContent {
        if (sharedRole != null) {
            r.keys.put(r.shared, r.sharedKey, sharedRole, VaultStanding.VERIFIED, LogHeadStamp(3, "ab".repeat(32)))
            r.server.queue.add(r.response(r.server.rev + 1, vaults = listOf(r.vaultRow(r.shared, r.sharedKey, "shared", "Family")), grants = listOf(r.grantRow(r.shared, sharedRole)), items = shared))
            runBlocking { check(r.engine.sync() is ItemResult.Ok) }
        }
        for (row in personal + shared) r.server.itemRows[row.itemId] = row
        r.server.queue.add(r.response(maxOf(r.server.rev, 50L) + 1, items = personal))
        runBlocking { check(r.engine.sync() is ItemResult.Ok) }
        r.server.echo = true
        val c = EngineVaultContent(r.engine, r.crypto, Host(r))
        runBlocking { c.syncQuietly() }
        return c
    }

    @Test
    fun theExcludeList_holdsThePersonalVaultsIdsForTheSite_once_andNoKey() = runBlocking<Unit> {
        val r = ItemRig()
        val ours = r.id()
        val c = content(
            r,
            listOf(
                personalRow(r, r.id(), login("A", record()), rev = 20),
                personalRow(r, r.id(), login("A copy", record(at = 2_000L)), rev = 21),
                personalRow(r, r.id(), login("B", record(id = otherCred, user = "b3RoZXI")), rev = 22),
                personalRow(r, r.id(), login("Elsewhere", record(id = "ZWxzZXdoZXJl", rp = "example.org")), rev = 23),
            ),
            sharedRole = "owner", shared = listOf(r.itemRow(ours, r.shared, r.sharedKey, login("Ours", record(id = "c2hhcmVkLW9uZQ")), rev = 24)),
        )
        val excludes = c.passkeyExcludes("example.com")
        assertEquals(setOf(cred, otherCred), excludes.toSet())
        assertEquals(2, excludes.size, "one per credential id")
        assertFalse(keyDer in excludes)
        assertEquals(listOf("ZWxzZXdoZXJl"), c.passkeyExcludes("example.org"))
        for (rp in listOf("Example.com", "www.example.com", "example.com.", "")) assertEquals(emptyList(), c.passkeyExcludes(rp), rp)
        val pushes = r.server.pushes.size
        c.close()
        assertEquals(emptyList(), c.passkeyExcludes("example.com"))
        assertEquals(pushes, r.server.pushes.size)
    }

    @Test
    fun aNewPasskey_isANewLoginInThePersonalVault_namedForTheSite_andReadsBackAsItWasGiven() = runBlocking<Unit> {
        val r = ItemRig()
        val c = content(r, emptyList(), sharedRole = "owner")
        val given = record(id = newCred, rpName = "Your Bank: sign in here", at = 5_000L)
        val before = r.server.pushes.size
        assertEquals(ActionResult.Ok, c.savePasskey(given, "https://login.example.com/signup", mustReachServer = false))
        assertEquals(before + 1, r.server.pushes.size)
        val m = r.server.pushes.last().single()
        assertEquals(r.personal, m.vaultId)
        val pushed = r.pushedDoc(m)
        assertEquals("login", pushed.type)
        assertEquals("example.com", pushed.name, "the site's id, never the name it gives itself")
        assertEquals("ana@example.com", pushed.login?.username)
        assertEquals(listOf("https://login.example.com/signup"), pushed.login?.uris)
        assertEquals(null, pushed.login?.password)
        assertEquals(given, pushed.login?.passkey, "the record read back through the reader is the one given")
        assertEquals(given, r.engine.open(m.itemId)?.doc?.login?.passkey)
        assertEquals(listOf(m.itemId), c.offerablePasskeys("example.com").map { it.itemId })
        assertEquals(listOf(newCred), c.passkeyExcludes("example.com"))
        assertTrue(r.engine.pendingSyncItemIds().isEmpty())
    }

    @Test
    fun aPasskeyForAnAccountTheVaultHolds_replacesThatLoginsRecord_andNothingElseOfIt() = runBlocking<Unit> {
        val r = ItemRig()
        val id = r.id()
        val other = r.id()
        val original = login("My bank", record())
        val c = content(
            r,
            listOf(
                personalRow(r, id, original, rev = 20),
                personalRow(r, other, login("Other user", record(id = otherCred, user = "b3RoZXI")), rev = 21),
            ),
        )
        val given = record(id = newCred, at = 9_000L)
        val before = r.server.pushes.size
        assertEquals(ActionResult.Ok, c.savePasskey(given, "https://example.com/", mustReachServer = false))
        assertEquals(before + 1, r.server.pushes.size)
        val m = r.server.pushes.last().single()
        assertEquals(id, m.itemId)
        assertEquals(original.copy(login = original.login!!.copy(passkey = given)), r.pushedDoc(m))
        assertEquals(setOf(id, other), c.state.items.map { it.itemId }.toSet(), "no new login")
        assertEquals(record(id = otherCred, user = "b3RoZXI"), r.engine.open(other)?.doc?.login?.passkey)
        assertEquals(setOf(newCred, otherCred), c.passkeyExcludes("example.com").toSet())
    }

    @Test
    fun ofTwoLoginsForOneAccount_exactlyOneIsReplaced_inTheOrderOfTheLookup() = runBlocking<Unit> {
        val r = ItemRig()
        val older = r.id()
        val stale = r.id()
        val fresh = r.id()
        val docs = mapOf(
            older to login("Older", record(id = "b2xkZXItcmVjb3Jk", at = 1_000L)),
            stale to login("Stale", record(id = "c3RhbGUtcmVjb3Jk", at = 3_000L)),
            fresh to login("Fresh", record(id = "ZnJlc2gtcmVjb3Jk", at = 3_000L)),
        )
        val c = content(
            r,
            listOf(
                personalRow(r, older, docs.getValue(older), rev = 20, updatedAt = 900),
                personalRow(r, stale, docs.getValue(stale), rev = 21, updatedAt = 200),
                personalRow(r, fresh, docs.getValue(fresh), rev = 22, updatedAt = 300),
            ),
        )
        val given = record(id = newCred, at = 9_000L)
        val before = r.server.pushes.size
        assertEquals(ActionResult.Ok, c.savePasskey(given, null, mustReachServer = false))
        assertEquals(before + 1, r.server.pushes.size)
        assertEquals(fresh, r.server.pushes.last().single().itemId, "record created last, then the item changed last")
        assertEquals(given, r.engine.open(fresh)?.doc?.login?.passkey)
        for (id in listOf(older, stale)) assertEquals(docs.getValue(id).login?.passkey, r.engine.open(id)?.doc?.login?.passkey)
        assertEquals(3, c.state.items.size)

        // Two of one record time and one change time: the smaller item id is the one.
        val r2 = ItemRig()
        val a = r2.id()
        val b = r2.id()
        val c2 = content(
            r2,
            listOf(
                personalRow(r2, a, login("A", record(id = "YS1yZWNvcmQ", at = 3_000L)), rev = 20, updatedAt = 300),
                personalRow(r2, b, login("B", record(id = "Yi1yZWNvcmQ", at = 3_000L)), rev = 21, updatedAt = 300),
            ),
        )
        assertEquals(ActionResult.Ok, c2.savePasskey(given, null, mustReachServer = false))
        assertEquals(minOf(a, b), r2.server.pushes.last().single().itemId)
    }

    @Test
    fun theReplacedRecord_staysInTheLoginsEarlierVersion_andComesBackWithIt() = runBlocking<Unit> {
        val r = ItemRig()
        val id = r.id()
        val c = content(r, listOf(personalRow(r, id, login("My bank", record()), rev = 20)))
        val given = record(id = newCred, at = 9_000L)
        assertEquals(ActionResult.Ok, c.savePasskey(given, null, mustReachServer = false))
        assertEquals(given, r.engine.open(id)?.doc?.login?.passkey)

        assertEquals(ActionResult.Ok, c.openItemHistory(id))
        val earlier = assertNotNull(r.server.versions[id]).first()
        assertEquals(record(), r.codec.openVersion(r.personalKey, r.personal, id, earlier).login?.passkey)
        assertEquals(ActionResult.Ok, c.restoreItemVersion(id, earlier.rev))
        assertEquals(record(), r.engine.open(id)?.doc?.login?.passkey)
        assertEquals(listOf(cred), c.passkeyExcludes("example.com"))
    }

    @Test
    fun aRecordTheFormatWouldNotReadBack_isRefused_andNothingIsWritten() = runBlocking<Unit> {
        val r = ItemRig()
        val id = r.id()
        val c = content(r, listOf(personalRow(r, id, login("My bank", record()), rev = 20)))
        val lone = Char(0xD800).toString()
        val bad = listOf(
            record(id = newCred, at = 9_007_199_254_740_992L, user = "bmV3LXVzZXI"),
            record(id = newCred, userName = "ana$lone", user = "bmV3LXVzZXI"),
            record(id = newCred, rpName = "Bank$lone", user = "bmV3LXVzZXI"),
            // The same for the login it would replace: refused, the login as it was.
            record(id = newCred, userName = "ana$lone"),
            record(id = newCred, at = 9_007_199_254_740_992L),
        )
        val before = r.server.pushes.size
        for (pk in bad) {
            assertIs<ActionResult.Failed>(c.savePasskey(pk, null, mustReachServer = false), pk.toString())
            assertEquals(before, r.server.pushes.size, pk.toString())
            assertTrue(r.engine.pendingSyncItemIds().isEmpty())
        }
        assertEquals(listOf(id), c.state.items.map { it.itemId })
        assertEquals(record(), r.engine.open(id)?.doc?.login?.passkey)
    }

    @Test
    fun theSitesAddress_isTakenOnlyWhenItIsHttpsOnTheSiteOrItsSubdomain() = runBlocking<Unit> {
        val r = ItemRig()
        val c = content(r, emptyList())
        val cases = listOf(
            "https://example.com/register" to "https://example.com/register",
            "https://login.example.com/a?b=c" to "https://login.example.com/a?b=c",
            "https://a.b.example.com" to "https://a.b.example.com",
            null to "https://example.com",
            "http://example.com/register" to "https://example.com",
            "https://example.org/" to "https://example.com",
            "https://notexample.com/" to "https://example.com",
            "https://example.com.evil.test/" to "https://example.com",
            "https://someone@example.com/" to "https://example.com",
            "https://example.com@example.org/" to "https://example.com",
            "android:apk-key-hash:c2lnbmF0dXJl" to "https://example.com",
            "ios:bundle-id:com.example.app" to "https://example.com",
            "" to "https://example.com",
            "https://example.com/\nnext" to "https://example.com",
            " https://example.com/" to "https://example.com",
            "HTTPS://EXAMPLE.COM/" to "https://example.com",
        )
        for ((i, case) in cases.withIndex()) {
            val (given, written) = case
            val user = io.silencelen.andvari.core.crypto.Bytes.toB64(byteArrayOf(i.toByte(), 1, 2))
            assertEquals(ActionResult.Ok, c.savePasskey(record(id = newCred + i, user = user), given, mustReachServer = false), "$given")
            assertEquals(listOf(written), r.pushedDoc(r.server.pushes.last().single()).login?.uris, "$given")
        }
    }

    @Test
    fun whereThePersonalVaultCannotBeWritten_theSaveIsRefused_andNothingIsWritten() = runBlocking<Unit> {
        val given = record(id = newCred)
        suspend fun refusedOn(why: String, setUp: suspend (FakeVaultContent) -> Unit) {
            val f = FakeVaultContent()
            val held = f.seed(FakeVaultContent.PERSONAL_VAULT_ID, login("My bank", record()))
            f.refresh()
            val opened = f.state.items.map { it.itemId }
            setUp(f)
            val items = f.state.items.map { it.itemId }
            val r = f.savePasskey(given, null, mustReachServer = false)
            assertNotEquals<ActionResult>(ActionResult.Ok, r, why)
            assertEquals(record(), f.serverDoc(held)?.login?.passkey, why)
            assertEquals(emptySet(), f.waitingChanges(FakeVaultContent.PERSONAL_VAULT_ID), why)
            if (why == "locked") {
                val next = f.reopened()
                next.refresh()
                assertEquals(opened, next.state.items.map { it.itemId }, why)
            } else {
                assertEquals(items, f.state.items.map { it.itemId }, why)
            }
        }
        refusedOn("stopped at a fork") { it.stopServer() }
        refusedOn("stopped at a jump") { it.stopAtJump() }
        refusedOn("closed for writing") { it.markVaultClosedForWriting(FakeVaultContent.PERSONAL_VAULT_ID, VaultClosedReason.DELETION_WAITING) }
        refusedOn("locked") { it.close() }
        refusedOn("no personal vault") { it.dropPersonalVault() }
        refusedOn("only a shared vault to write") {
            it.dropPersonalVault()
            it.addSharedVault("dddddddd-dddd-4ddd-8ddd-dddddddddddd", "Personal", VaultAccess.ROLE_OWNER, VaultStanding.VERIFIED)
        }

        // Before the content's first read it cannot tell a replace from a new login: refused.
        val f = FakeVaultContent()
        val held = f.seed(FakeVaultContent.PERSONAL_VAULT_ID, login("My bank", record()))
        assertEquals(emptyList(), f.passkeyExcludes("example.com"))
        assertNotEquals<ActionResult>(ActionResult.Ok, f.savePasskey(given, null, mustReachServer = false))
        assertEquals(emptySet(), f.waitingChanges(FakeVaultContent.PERSONAL_VAULT_ID))
        assertEquals(record(), f.serverDoc(held)?.login?.passkey)
        f.refresh()
        assertEquals(listOf(held), f.state.items.map { it.itemId })
    }

    private fun handleNo(i: Int): String = Bytes.toB64(byteArrayOf(7, i.toByte(), 3))

    @Test
    fun aSiteIdThatNamesOneSiteAndPointsAtAnother_isRefused_andNothingIsWritten() = runBlocking<Unit> {
        val r = ItemRig()
        val c = content(r, emptyList())
        val before = r.server.pushes.size
        val twoSites = "example.com" + "@" + "evil.test"
        assertEquals(ActionResult.Failed(ContentCopy.SOMETHING_WENT_WRONG), c.savePasskey(record(id = newCred, rp = twoSites), null, mustReachServer = false))
        assertEquals(before, r.server.pushes.size)
        assertTrue(r.engine.pendingSyncItemIds().isEmpty())
        assertEquals(emptyList(), c.state.items.map { it.itemId })
    }

    @Test
    fun onlyAPlainLowerCaseHostName_isTakenAsTheSiteId() = runBlocking<Unit> {
        val r = ItemRig()
        val c = content(r, emptyList())
        val longest = listOf("a".repeat(63), "b".repeat(63), "c".repeat(63), "d".repeat(61)).joinToString(".")
        assertEquals(253, longest.length)
        val refused = listOf(
            "evil.test/x", "example.com:443", "example .com", "Example.com",
            ".example.com", "example.com.", "example..com", longest + "e",
        )
        val before = r.server.pushes.size
        for (rp in refused) {
            assertEquals(ActionResult.Failed(ContentCopy.SOMETHING_WENT_WRONG), c.savePasskey(record(id = newCred, rp = rp), null, mustReachServer = false), rp)
            assertEquals(before, r.server.pushes.size, rp)
            assertTrue(r.engine.pendingSyncItemIds().isEmpty(), rp)
            assertEquals(emptyList(), c.state.items.map { it.itemId }, rp)
        }
        val taken = listOf(longest, "intranet", "xn--bcher-kva.example")
        for ((i, rp) in taken.withIndex()) {
            assertEquals(ActionResult.Ok, c.savePasskey(record(id = newCred + i, rp = rp, user = handleNo(i)), null, mustReachServer = false), rp)
            val pushed = r.pushedDoc(r.server.pushes.last().single())
            assertEquals(rp, pushed.name, rp)
            assertEquals(listOf("https://$rp"), pushed.login?.uris, rp)
        }
        assertEquals(taken.size, c.state.items.size)
    }

    @Test
    fun anAddressWithABackslashInItsAuthority_isNotTaken() = runBlocking<Unit> {
        val r = ItemRig()
        val c = content(r, emptyList())
        assertEquals(ActionResult.Ok, c.savePasskey(record(id = newCred), "https://evil.test\\.example.com/", mustReachServer = false))
        assertEquals(listOf("https://example.com"), r.pushedDoc(r.server.pushes.last().single()).login?.uris)
    }

    @Test
    fun anAddressIsTakenOnlyWithAPlainAuthority_andAtMostOnePortOfOneToFiveDigits() = runBlocking<Unit> {
        val r = ItemRig()
        val c = content(r, emptyList())
        val cases = listOf(
            "https://login.example.com:8443/a" to "https://login.example.com:8443/a",
            "https://example.com:/a" to "https://example.com",
            "https://example.com:844300/a" to "https://example.com",
            "https://example.com:84:43/a" to "https://example.com",
            "https://lo%67in.example.com/a" to "https://example.com",
            "https://ana" + "@" + "example.com/a" to "https://example.com",
        )
        for ((i, case) in cases.withIndex()) {
            val (given, written) = case
            assertEquals(ActionResult.Ok, c.savePasskey(record(id = newCred + i, user = handleNo(i)), given, mustReachServer = false), given)
            assertEquals(listOf(written), r.pushedDoc(r.server.pushes.last().single()).login?.uris, given)
        }
    }

    @Test
    fun aSiteIdThatABrowserReadsAsANumber_isRefused_andOneWithDigitsElsewhereIsTaken() = runBlocking<Unit> {
        val r = ItemRig()
        val c = content(r, emptyList())
        val before = r.server.pushes.size
        for (rp in listOf("1", "127.0.0.1", "example.123", "example.0x7f")) {
            assertEquals(ActionResult.Failed(ContentCopy.SOMETHING_WENT_WRONG), c.savePasskey(record(id = newCred, rp = rp), null, mustReachServer = false), rp)
            assertEquals(before, r.server.pushes.size, rp)
            assertTrue(r.engine.pendingSyncItemIds().isEmpty(), rp)
            assertEquals(emptyList(), c.state.items.map { it.itemId }, rp)
        }
        val taken = listOf("1example.com", "example.co1", "a1.example")
        for ((i, rp) in taken.withIndex()) {
            assertEquals(ActionResult.Ok, c.savePasskey(record(id = newCred + i, rp = rp, user = handleNo(i)), null, mustReachServer = false), rp)
            assertEquals(listOf("https://$rp"), r.pushedDoc(r.server.pushes.last().single()).login?.uris, rp)
        }
    }

    @Test
    fun anAddressWithABackslashOnlyInItsPath_isNotTaken() = runBlocking<Unit> {
        val r = ItemRig()
        val c = content(r, emptyList())
        assertEquals(ActionResult.Ok, c.savePasskey(record(id = newCred), "https://example.com/a\\b", mustReachServer = false))
        assertEquals(listOf("https://example.com"), r.pushedDoc(r.server.pushes.last().single()).login?.uris)
    }

    @Test
    fun anAddressWithABackslashOnlyInItsQuery_isNotTaken() = runBlocking<Unit> {
        val r = ItemRig()
        val c = content(r, emptyList())
        assertEquals(ActionResult.Ok, c.savePasskey(record(id = newCred), "https://example.com/a?b=c\\d", mustReachServer = false))
        assertEquals(listOf("https://example.com"), r.pushedDoc(r.server.pushes.last().single()).login?.uris)
    }

    @Test
    fun aPortAbove65535_isNotTaken_andTheHighestOneIs() = runBlocking<Unit> {
        val r = ItemRig()
        val c = content(r, emptyList())
        val cases = listOf(
            "https://example.com:65536/a" to "https://example.com",
            "https://example.com:99999/a" to "https://example.com",
            "https://example.com:65535/a" to "https://example.com:65535/a",
        )
        for ((i, case) in cases.withIndex()) {
            val (given, written) = case
            assertEquals(ActionResult.Ok, c.savePasskey(record(id = newCred + i, user = handleNo(i)), given, mustReachServer = false), given)
            assertEquals(listOf(written), r.pushedDoc(r.server.pushes.last().single()).login?.uris, given)
        }
    }

    @Test
    fun aSharedVaultsLoginForTheSameAccount_isLeftAsItWas_andANewPersonalLoginIsWritten() = runBlocking<Unit> {
        val r = ItemRig()
        val ours = r.id()
        val sharedDoc = login("Ours", record())
        val c = content(r, emptyList(), sharedRole = "owner", shared = listOf(r.itemRow(ours, r.shared, r.sharedKey, sharedDoc, rev = 24)))
        val rowBefore = assertNotNull(r.server.itemRows[ours])
        val given = record(id = newCred, at = 9_000L)
        assertEquals(ActionResult.Ok, c.savePasskey(given, null, mustReachServer = false))
        assertEquals(rowBefore, r.server.itemRows[ours])
        assertEquals(sharedDoc, r.engine.open(ours)?.doc)
        val m = r.server.pushes.last().single()
        assertEquals(r.personal, m.vaultId)
        assertNotEquals(ours, m.itemId)
        assertEquals(given, r.engine.open(m.itemId)?.doc?.login?.passkey)
    }

    @Test
    fun aLoginForAnotherSiteWithTheSameUserHandle_isLeftAsItWas_andANewLoginIsWritten() = runBlocking<Unit> {
        val r = ItemRig()
        val elsewhere = r.id()
        val otherSite = login("Elsewhere", record(id = otherCred, rp = "example.org"))
        val c = content(r, listOf(personalRow(r, elsewhere, otherSite, rev = 20)))
        val rowBefore = assertNotNull(r.server.itemRows[elsewhere])
        val given = record(id = newCred, at = 9_000L)
        assertEquals(ActionResult.Ok, c.savePasskey(given, null, mustReachServer = false))
        assertEquals(rowBefore, r.server.itemRows[elsewhere])
        assertEquals(otherSite, r.engine.open(elsewhere)?.doc)
        val m = r.server.pushes.last().single()
        assertNotEquals(elsewhere, m.itemId)
        assertEquals(given, r.engine.open(m.itemId)?.doc?.login?.passkey)
        assertEquals(2, c.state.items.size)
    }

    @Test
    fun theFakeSavesAsTheEngineDoes() = runBlocking<Unit> {
        val f = FakeVaultContent()
        f.refresh()
        assertEquals(ActionResult.Ok, f.savePasskey(record(id = newCred), "https://example.com/x", mustReachServer = false))
        val id = f.state.items.single().itemId
        assertEquals(record(id = newCred), f.serverDoc(id)?.login?.passkey)
        assertEquals("example.com", f.serverDoc(id)?.name)
        assertEquals(listOf(newCred), f.passkeyExcludes("example.com"))
    }
}
