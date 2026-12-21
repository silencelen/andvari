package io.silencelen.andvari.desktop.trust

import io.silencelen.andvari.core.app.ActionResult
import io.silencelen.andvari.core.app.AppPhase
import io.silencelen.andvari.core.app.CodeResult
import io.silencelen.andvari.core.app.CreateAccountResult
import io.silencelen.andvari.core.app.DesktopAppApi
import io.silencelen.andvari.core.app.EntryScreen
import io.silencelen.andvari.core.app.KitConfirmResult
import io.silencelen.andvari.core.app.LoginInput
import io.silencelen.andvari.core.app.NewAccountInput
import io.silencelen.andvari.core.app.ServerResult
import io.silencelen.andvari.core.app.SignUpStartResult
import io.silencelen.andvari.core.app.VaultUnlockResult
import io.silencelen.andvari.core.app.content.ContentStores
import io.silencelen.andvari.core.app.engine.AppEngine
import io.silencelen.andvari.core.app.engine.EngineDesktopAppApi
import io.silencelen.andvari.core.client.JsonDeviceState
import io.silencelen.andvari.core.client.net.WireClient
import io.silencelen.andvari.core.client.net.WireResult
import io.silencelen.andvari.core.client.net.passOn
import io.silencelen.andvari.core.client.onboard.FakeInstance
import io.silencelen.andvari.core.client.session.BearerTransport
import io.silencelen.andvari.core.crypto.KdfParams
import io.silencelen.andvari.core.crypto.createCryptoProvider
import io.silencelen.andvari.core.model.wire.ClientPolicy
import io.silencelen.andvari.core.model.wire.MutationOp
import io.silencelen.andvari.core.model.wire.MutationResult
import io.silencelen.andvari.core.model.wire.MutationStatus
import io.silencelen.andvari.core.model.wire.PushRequest
import io.silencelen.andvari.core.model.wire.PushResponse
import io.silencelen.andvari.core.model.wire.SignupMode
import io.silencelen.andvari.core.model.wire.SignupPolicy
import io.silencelen.andvari.core.model.wire.SyncItem
import io.silencelen.andvari.core.model.wire.SyncResponse
import io.silencelen.andvari.core.model.wire.SyncVault
import io.silencelen.andvari.core.model.wire.WireJson
import io.silencelen.andvari.core.model.wire.WireRoute
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import java.io.File
import java.util.Base64
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * The lock's record of what it cut short holds kinds and numbers only, also when what it cut short is an edit of a
 * SAVED item, which has a name (a new item's editor is noted with no name at all, so it cannot show a leak). Over the
 * real engine and this computer's real files: an item with a distinctive name and typed field markers is saved and
 * sent, its editor is opened again and holds work not saved, and the vault locks. The record's file is read from disk:
 * it is not empty (the cut was noted), and none of the item's name, its field values or the account's address is in
 * its bytes, read as plain text, as UTF-8, and as Base64 in either alphabet at each alignment. The record also holds
 * the cut edit itself, by its kind and number as the record writes a cut: `["EDIT",0,1]` in its list of cuts.
 * - The switch off (the default).
 * - The switch on.
 *
 * A pin, not a red: this class passes without the fix that keeps the lock's record out of memory. It checks that the
 * record names nothing, and that the edit's cut reaches it.
 */
class KeepOffLockNoteEditNamesNothingTest {
    private companion object {
        const val EMAIL = "alice@example.com"

        /** The item's distinctive name, and what was typed into its fields. */
        const val ITEM_NAME = "Brindlecove"
        const val USER_MARK = "vantrelmark"
        const val FIELD_MARK = "pw-Brindlecove"
        const val NOTE_MARK = "osprellane typed here"
        const val URL_MARK = "https://brindlecove.test"

        /** A record of what a lock cut short, by its name: `kept-<the copy's key>-unsaved`. */
        val UNSAVED_NAME = Regex("^kept-[0-9A-Fa-f]{32}" + Regex.escape(ContentStores.UNSAVED) + "$")

        /**
         * The record writes each cut in its "cuts" list as `["KIND",done,total]`, kinds and numbers only; a lock that
         * closes one editor of a saved item with work not saved adds this one.
         */
        const val EDIT_CUT = "[\"EDIT\",0,1]"
    }

    private val crypto = createCryptoProvider()
    private val strong = "correct horse Battery 9 staple"

    /** The model's item server (as the switch-off tests have it). */
    private class ItemServer(private val instance: FakeInstance) : WireClient {
        override val origin: String get() = instance.origin
        var rev = 1L
        val items = ArrayList<SyncItem>()

        private fun policy(): String = WireJson.json.encodeToString(
            ClientPolicy.serializer(),
            ClientPolicy(emptyMap(), KdfParams.DEFAULT, 300, 30, true, 3600, 30, 1_000_000, 1_000_000, instance.now, SignupPolicy(SignupMode.OPEN, false, true, 0), false),
        )

        override suspend fun <T> call(route: WireRoute, pathParams: Map<String, String>, query: String?, bodyJson: String?, authenticated: Boolean, decode: (String) -> T): WireResult<T> =
            callAsSent(route, pathParams, query, bodyJson, null, authenticated, decode)

        override suspend fun <T> callProved(route: WireRoute, pathParams: Map<String, String>, query: String?, bodyJson: String?, proof: String, authenticated: Boolean, decode: (String) -> T): WireResult<T> =
            callAsSent(route, pathParams, query, bodyJson, proof, authenticated, decode)

        private suspend fun <T> callAsSent(route: WireRoute, pathParams: Map<String, String>, query: String?, bodyJson: String?, proof: String?, authenticated: Boolean, decode: (String) -> T): WireResult<T> =
            when (route) {
                WireRoute.CLIENT_POLICY -> WireResult.Ok(decode(policy()), 200)
                WireRoute.SYNC -> {
                    val since = query?.substringAfter("since=")?.toLongOrNull() ?: 0L
                    val pv = instance.accounts.values.lastOrNull()?.personalWrap?.vaultId
                    val vaults = pv?.let { listOf(SyncVault(it, "personal", 1, "", instance.now)) }.orEmpty()
                    val r = SyncResponse(rev, since == 0L, vaults, emptyList(), items.filter { it.rev > since }, emptyList(), emptyList(), 0, 0, lastJumpRev = null)
                    WireResult.Ok(decode(WireJson.json.encodeToString(SyncResponse.serializer(), r)), 200)
                }
                WireRoute.PUSH -> {
                    val b = WireJson.json.decodeFromString(PushRequest.serializer(), bodyJson!!)
                    val results = b.mutations.map { m ->
                        rev++
                        items.removeAll { it.itemId == m.itemId }
                        val up = m.item
                        items += SyncItem(m.itemId, m.vaultId, rev, instance.now, instance.now, m.op == MutationOp.DELETE, false,
                            up?.formatVersion ?: 1, up?.attachmentIds.orEmpty(), up?.blob)
                        MutationResult(m.mutationId, MutationStatus.APPLIED, rev)
                    }
                    WireResult.Ok(decode(WireJson.json.encodeToString(PushResponse.serializer(), PushResponse(rev, results))), 200)
                }
                else -> instance.passOn(route, pathParams, query, bodyJson, proof, authenticated, decode)
            }
    }

    private class Run(val api: EngineDesktopAppApi, val m: TrustModel)

    /** One start of the app over [dir], as the switch-off tests build it. */
    private fun start(dir: File, instance: FakeInstance, server: ItemServer): Run {
        val home = DesktopHome(dir, NoKeyStore, log = {}, keyStorePause = {})
        val api = EngineDesktopAppApi(
            AppEngine(
                platform = TrustSeam.desktopPlatform(), deviceName = "test", transport = BearerTransport(mapOf(instance.origin to server)),
                state = JsonDeviceState(home.stateFile()), secure = JsonDeviceState(home.secureFile), requestStore = JsonDeviceState(home.requestFile),
                crypto = crypto, clock = { instance.now }, baked = null, storeBuild = false, stores = null,
                main = Dispatchers.Unconfined, work = Dispatchers.Unconfined,
                cacheFiles = home.cacheFiles, contentStores = home.content.stores, keepsAtRest = home::keepsAtRest,
            ),
        )
        home.consentWithdrawn = api::atRestConsentChanged
        val m = TrustModel(api, CoroutineScope(Dispatchers.Unconfined), { 0L }, HomeSignInKeeping(home), faultLog = {})
        m.start()
        m.onSnapshot(api.snapshot)
        return Run(api, m)
    }

    private inline fun <reified T : EntryScreen> DesktopAppApi.at(): T = assertIs<T>(snapshot.entry, "on ${snapshot.entry}")

    private suspend fun signUp(a: DesktopAppApi) {
        a.entry.openOwnServer(a.at())
        assertEquals(ServerResult.DONE, a.entry.submitServerAddress(a.at(), "h.example"))
        assertEquals(ServerResult.DONE, a.entry.confirmTrustGate(a.at()))
        assertEquals(ServerResult.DONE, a.entry.createAccountHere(a.at()))
        assertEquals(SignUpStartResult.DONE, a.entry.startSignUp(a.at(), EMAIL, true))
        assertEquals(CodeResult.DONE, a.entry.verifySignUpCode(a.at(), "482915"))
        assertEquals(CreateAccountResult.DONE, a.entry.createAccount(a.at(), NewAccountInput("", "Alice", strong, true)))
        val kit = a.at<EntryScreen.Kit>()
        val doc = assertNotNull(a.kit.kitDocument(kit.kit))
        a.kit.proceedToConfirm(kit.kit)
        val confirm = a.at<EntryScreen.Kit>().kit
        assertEquals(KitConfirmResult.DONE, a.kit.confirmKit(confirm, confirm.groupsToType.map { doc.groups[it - 1] }))
        assertEquals(AppPhase.UNLOCKED, a.snapshot.phase)
    }

    private suspend fun Run.unlock() {
        assertEquals(VaultUnlockResult.DONE, api.unlock(assertNotNull(api.snapshot.locked, "the lock screen is up"), strong))
        m.onSnapshot(api.snapshot)
    }

    private fun Run.lock() {
        api.lock()
        m.onSnapshot(api.snapshot)
        assertEquals(AppPhase.LOCKED, api.snapshot.phase)
    }

    /**
     * The Base64 forms of [mark] that any longer Base64 text holding it must contain: for each of the three alignments
     * it can start at, in both alphabets, the characters fixed by the mark's own bytes alone (the first group may mix in
     * the bytes before it and the last may be partial, so both are left out).
     */
    private fun base64Forms(mark: String): List<String> {
        val bytes = mark.encodeToByteArray()
        return listOf(Base64.getEncoder().withoutPadding(), Base64.getUrlEncoder().withoutPadding()).flatMap { enc ->
            (0..2).map { shift ->
                val s = enc.encodeToString(ByteArray(shift) + bytes)
                s.substring(if (shift == 0) 0 else 4, s.length - 4)
            }
        }.filter { it.length >= 4 }.distinct()
    }

    /** Signed up, the switch as [keep] says; a saved item's editor opened again with work not saved; then the lock. */
    private suspend fun editCutThenRead(name: String, keep: Boolean) {
        val what = if (keep) "the switch on" else "the switch off"
        val instance = FakeInstance(crypto)
        val dir = java.nio.file.Files.createTempDirectory("andvari-keepoff-note-edit-$name").toFile()
        try {
            val r = start(dir, instance, ItemServer(instance))
            signUp(r.api)
            r.m.onSnapshot(r.api.snapshot)
            if (keep) {
                r.m.setKeepSignIn(true)
                r.m.answerNoKeyStore(true)
            }
            assertEquals(keep, r.m.keepSignIn.value, "$what: the switch as set")
            r.lock()
            r.unlock()
            val c = assertNotNull(r.api.content, "$what: the vault is open")
            val login = LoginInput(ITEM_NAME, USER_MARK, FIELD_MARK, listOf(URL_MARK), NOTE_MARK, "", false)
            assertEquals(ActionResult.Ok, c.saveLogin(null, login, null), "$what: the item is saved")
            assertEquals(ActionResult.Ok, c.syncQuietly(), "$what: the item is sent")
            val id = c.state.items.single { it.name == ITEM_NAME }.itemId
            // The saved item's editor, opened again, holds work not saved when the lock comes.
            c.openAttachmentDraft(id)
            c.editorUnsaved(true)
            r.lock()

            val records = dir.walkTopDown().filter { it.isFile && UNSAVED_NAME.matches(it.name) }.toList()
            assertEquals(1, records.size, "$what: the lock's record of what it cut short lies on disk")
            val bytes = records.single().readBytes()
            assertTrue(bytes.isNotEmpty(), "$what: the record is not empty: the cut was noted")
            val plain = String(bytes, Charsets.ISO_8859_1)
            val utf8 = String(bytes, Charsets.UTF_8)
            // The mark that editorUnsaved(true) wrote before the lock makes the record not empty on its own; this is what
            // shows that the edit's cut reached the record: its kind and number, read from its list of cuts.
            val cuts = assertNotNull(
                runCatching { Json.parseToJsonElement(utf8).jsonObject.getValue("cuts").jsonArray.map { it.toString() } }.getOrNull(),
                "$what: the record reads as JSON with a list of cuts: $utf8",
            )
            assertTrue(EDIT_CUT in cuts, "$what: the record holds the cut edit by its kind and number, $EDIT_CUT: $utf8")
            for (mark in listOf(ITEM_NAME, USER_MARK, FIELD_MARK, NOTE_MARK, URL_MARK, EMAIL)) {
                assertFalse(plain.contains(mark, ignoreCase = true), "$what: the record's bytes as plain text hold '$mark'")
                assertFalse(utf8.contains(mark, ignoreCase = true), "$what: the record's bytes as UTF-8 hold '$mark'")
                for (form in base64Forms(mark)) {
                    assertFalse(plain.contains(form), "$what: the record's bytes hold '$mark' as Base64 ('$form')")
                }
            }
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun theSwitchOffACutEditOfASavedItemIsNotedWithNoneOfItsNameOrFields() = runBlocking<Unit> {
        editCutThenRead("off", keep = false)
    }

    @Test
    fun theSwitchOnACutEditOfASavedItemIsNotedWithNoneOfItsNameOrFields() = runBlocking<Unit> {
        editCutThenRead("on", keep = true)
    }
}
