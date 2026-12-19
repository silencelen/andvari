package io.silencelen.andvari.app.autofill

import android.app.Activity
import android.content.Intent
import android.os.Looper
import android.service.autofill.Dataset
import android.service.autofill.FillResponse
import android.view.autofill.AutofillId
import android.view.autofill.AutofillManager
import android.view.autofill.AutofillValue
import android.widget.RemoteViews
import com.silencelen.andvari.R
import io.silencelen.andvari.app.autofill.BrowserTrustRig.Companion.FIREFOX
import io.silencelen.andvari.app.autofill.BrowserTrustRig.Source
import io.silencelen.andvari.app.trust.BuildConstants
import io.silencelen.andvari.app.trust.TrustModel
import io.silencelen.andvari.app.trust.TrustSeam
import io.silencelen.andvari.core.app.ActionResult
import io.silencelen.andvari.core.app.AppApi
import io.silencelen.andvari.core.app.AppPhase
import io.silencelen.andvari.core.app.AppPlatform
import io.silencelen.andvari.core.app.AskState
import io.silencelen.andvari.core.app.CardInput
import io.silencelen.andvari.core.app.CodeResult
import io.silencelen.andvari.core.app.CreateAccountResult
import io.silencelen.andvari.core.app.EntryScreen
import io.silencelen.andvari.core.app.FillRequester
import io.silencelen.andvari.core.app.KitConfirmResult
import io.silencelen.andvari.core.app.NewAccountInput
import io.silencelen.andvari.core.app.SecretUse
import io.silencelen.andvari.core.app.ServerResult
import io.silencelen.andvari.core.app.SignUpStartResult
import io.silencelen.andvari.core.app.engine.AppEngine
import io.silencelen.andvari.core.app.engine.EngineAppApi
import io.silencelen.andvari.core.app.engine.VaultCacheFiles
import io.silencelen.andvari.core.client.CardData
import io.silencelen.andvari.core.client.InMemoryVaultCache
import io.silencelen.andvari.core.client.ItemDoc
import io.silencelen.andvari.core.client.MemoryDeviceState
import io.silencelen.andvari.core.client.VaultCache
import io.silencelen.andvari.core.client.autofill.CardFill
import io.silencelen.andvari.core.client.net.NoAnswerKind
import io.silencelen.andvari.core.client.net.WireClient
import io.silencelen.andvari.core.client.net.WireResult
import io.silencelen.andvari.core.client.onboard.FakeInstance
import io.silencelen.andvari.core.client.session.BearerTransport
import io.silencelen.andvari.core.client.session.Clocks
import io.silencelen.andvari.core.crypto.createCryptoProvider
import io.silencelen.andvari.core.model.wire.AccountStatePut
import io.silencelen.andvari.core.model.wire.AccountStateResponse
import io.silencelen.andvari.core.model.wire.MutationResult
import io.silencelen.andvari.core.model.wire.PushRequest
import io.silencelen.andvari.core.model.wire.PushResponse
import io.silencelen.andvari.core.model.wire.SyncItem
import io.silencelen.andvari.core.model.wire.SyncResponse
import io.silencelen.andvari.core.model.wire.SyncVault
import io.silencelen.andvari.core.model.wire.WireError
import io.silencelen.andvari.core.model.wire.WireJson
import io.silencelen.andvari.core.model.wire.WireRoute
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ActivityController
import org.robolectric.annotation.Config
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * A verified browser's card rows with the real engine behind the app's one session, Ask Again on, on a phone, for a
 * checkout page in an approved browser, the vault open and no fill unlock (so no fill passes without the ask):
 * - the direct response and the unlock's result each offer the card's own row, showing the masked line, and building
 *   them raises no ask; the row's pick goes through the value gate, which asks, and the yes fills the card within the
 *   row's fields;
 * - after a fill unlock for this form, building the result's rows takes nothing from it: the card's pick goes at once;
 * - the row's title is the card's masked line and nothing more: no expiry, no holder, no digits beyond the last four.
 *
 * The engine runs over a made-up server, as in the value gate's ask tests; the browser is installed and approved
 * through [BrowserTrustRig]. The responses are built through [CardRowSeam].
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class VerifiedBrowserCardRowsTest {
    private val rig = BrowserTrustRig()
    private val ctx get() = rig.ctx
    private val crypto = createCryptoProvider()
    private val master = "correct horse Battery 9 staple"
    private val cardNumber = "4111111111111111"

    /** The engine's and the model's monotonic clock, moved by the cases. */
    private val mono = longArrayOf(1_000_000L)

    private val builtField = TrustSeam::class.java.getDeclaredField("built").also { it.isAccessible = true }

    private lateinit var api: EngineAppApi
    private lateinit var model: TrustModel

    private class Files : VaultCacheFiles {
        val caches = HashMap<String, VaultCache>()
        override fun open(fileName: String, userId: String): VaultCache =
            caches.getOrPut(fileName) { object : VaultCache by InMemoryVaultCache() { override val durable: Boolean get() = true } }
        override fun delete(fileName: String): Boolean {
            caches.remove(fileName)
            return true
        }
    }

    /** One account's item plane over the made-up instance. */
    private class Server(val instance: FakeInstance) : WireClient by instance {
        val items = LinkedHashMap<String, SyncItem>()
        val states = HashMap<String, Pair<String?, Long>>()
        var rev = 1L

        override suspend fun <T> call(route: WireRoute, pathParams: Map<String, String>, query: String?, bodyJson: String?, authenticated: Boolean, decode: (String) -> T): WireResult<T> {
            val user = instance.accounts.values.firstOrNull()?.userId
            fun ok(text: String): WireResult<T> = WireResult.Ok(decode(text), 200)
            return when (route) {
                WireRoute.ACCOUNT_STATE_GET -> {
                    val (sealed, seq) = states[user] ?: (null to 0L)
                    ok(WireJson.json.encodeToString(AccountStateResponse.serializer(), AccountStateResponse(sealed, seq)))
                }
                WireRoute.ACCOUNT_STATE_PUT -> {
                    val put = WireJson.json.decodeFromString(AccountStatePut.serializer(), bodyJson!!)
                    val seq = states[user]?.second ?: 0L
                    if (put.baseSeq != seq) return WireResult.Refused(409, WireError("stale_state", "m"))
                    states[user!!] = put.sealedState to seq + 1
                    ok(WireJson.json.encodeToString(AccountStateResponse.serializer(), AccountStateResponse(put.sealedState, seq + 1)))
                }
                WireRoute.SYNC -> {
                    val since = query?.removePrefix("since=")?.toLongOrNull()
                    val personal = instance.accounts.values.firstOrNull()?.personalWrap?.vaultId
                    val vaults = personal?.let { listOf(SyncVault(it, "personal", 1, "", instance.now)) }.orEmpty()
                    val served = items.values.filter { it.vaultId == personal }
                    ok(WireJson.json.encodeToString(SyncResponse.serializer(), SyncResponse(rev++, since == 0L, vaults, emptyList(), served, emptyList<String>(), emptyList(), 0, 0)))
                }
                WireRoute.PUSH -> {
                    val req = WireJson.json.decodeFromString(PushRequest.serializer(), bodyJson!!)
                    val results = req.mutations.map { m ->
                        val r = rev++
                        val body = m.item
                        items[m.itemId] = SyncItem(m.itemId, m.vaultId, r, instance.now, instance.now, m.op == "delete", false,
                            body?.formatVersion ?: 1, body?.attachmentIds ?: emptyList(), body?.blob)
                        MutationResult(m.mutationId, "applied", newItemRev = r)
                    }
                    ok(WireJson.json.encodeToString(PushResponse.serializer(), PushResponse(rev, results)))
                }
                WireRoute.VAULTS_DELETED -> ok("[]")
                WireRoute.VAULT_META -> WireResult.NoAnswer(NoAnswerKind.TRANSPORT)
                else -> instance.call(route, pathParams, query, bodyJson, authenticated, decode)
            }
        }
    }

    private inline fun <reified T : EntryScreen> AppApi.at(): T = assertIs<T>(snapshot.entry, "on ${snapshot.entry}")

    private suspend fun register(a: AppApi, email: String) {
        a.entry.openOwnServer(a.at())
        assertEquals(ServerResult.DONE, a.entry.submitServerAddress(a.at(), "h.example"))
        (a.snapshot.entry as? EntryScreen.TrustGate)?.let { assertEquals(ServerResult.DONE, a.entry.confirmTrustGate(it)) }
        assertEquals(ServerResult.DONE, a.entry.createAccountHere(a.at()))
        assertEquals(SignUpStartResult.DONE, a.entry.startSignUp(a.at(), email, true))
        assertEquals(CodeResult.DONE, a.entry.verifySignUpCode(a.at(), "482915"))
        assertEquals(CreateAccountResult.DONE, a.entry.createAccount(a.at(), NewAccountInput("", "Someone", master, true)))
        val kit = a.at<EntryScreen.Kit>()
        val doc = assertNotNull(a.kit.kitDocument(kit.kit))
        a.kit.proceedToConfirm(kit.kit)
        val confirm = a.at<EntryScreen.Kit>().kit
        assertEquals(KitConfirmResult.DONE, a.kit.confirmKit(confirm, confirm.groupsToType.map { doc.groups[it - 1] }))
        assertEquals(AppPhase.UNLOCKED, a.snapshot.phase)
    }

    @Before
    fun setUp() {
        rig.setUp()
        val server = Server(FakeInstance(crypto))
        val clocks = object : Clocks {
            override fun wallMs(): Long = server.instance.now
            override fun monotonicMs(): Long = mono[0]
            override fun bootId(): String? = "boot-one"
        }
        api = EngineAppApi(
            AppEngine(
                AppPlatform.ANDROID, "Pixel", BearerTransport(mapOf(server.instance.origin to server)), MemoryDeviceState(), MemoryDeviceState(),
                crypto, { server.instance.now }, baked = null, storeBuild = false, stores = null, main = Dispatchers.Unconfined,
                work = Dispatchers.Unconfined, clocks = clocks, cacheFiles = Files(), keepsAtRest = { true },
            ),
        )
        runBlocking {
            api.start()
            register(api, "someone@example.com")
        }
        model = TrustModel(api, CoroutineScope(Dispatchers.Unconfined), BuildConstants.JOIN_BASE, { mono[0] }).also {
            it.start()
            it.onSnapshot(api.snapshot)
        }
        builtField.set(TrustSeam, model)

        val content = assertNotNull(api.content, "rig: the vault is open")
        val personal = assertNotNull(content.vaultsForNewItems().firstOrNull { it.personal }, "rig: a personal vault").vaultId
        assertEquals(ActionResult.Ok, runBlocking { content.saveCard(null, CardInput("Visa", "Me Example", cardNumber, "07", "2031", "123", "", "", false), personal) })

        rig.install(FIREFOX, Source.PLAY_STORE, rig.cert("the browser's own certificate"))
        assertTrue(BrowserTrustSeam.approve(ctx, FIREFOX, rig.digestOf(FIREFOX)), "rig: the browser is approved")
    }

    /** Every gate this test launched: each is destroyed after the test, so none stays started into the next test. */
    private val launched = ArrayList<ActivityController<FillValueGateActivity>>()

    @After
    fun tearDown() {
        for (c in launched) runCatching { if (!c.get().isDestroyed) c.pause().stop().destroy() }
        launched.clear()
        rig.tearDown()
        runCatching { api.close() }
    }

    /** The vault is locked and opened again by a fill unlock bound to [requester]. */
    private fun fillUnlock(requester: FillRequester) {
        api.lock()
        val locked = assertNotNull(api.snapshot.locked, "rig: the vault is locked")
        runBlocking { api.unlockForFilling(locked, master, requester) }
        model.onSnapshot(api.snapshot)
        assertEquals(AppPhase.UNLOCKED, api.snapshot.phase, "rig: the fill unlock opened the vault")
    }

    /** Fires the gate as the platform does on a pick of the row behind [intent]; a gate that stays is brought to the front. */
    private fun launch(intent: Intent): Activity {
        val c = Robolectric.buildActivity(FillValueGateActivity::class.java, Intent(intent)).create()
        launched += c
        if (!c.get().isFinishing) c.start().resume()
        shadowOf(Looper.getMainLooper()).idle()
        return c.get()
    }

    /** The seeded card, as the working set lists it: its id and its masked line. */
    private fun seededCard() = assertNotNull(assertNotNull(api.content, "rig: the vault is open").fillCards().singleOrNull { it.name == "Visa" }, "rig: the seeded card")

    private fun idOf(d: Dataset): String? = Dataset::class.java.getMethod("getId").invoke(d) as String?

    @Suppress("UNCHECKED_CAST")
    private fun fieldIdsOf(d: Dataset): List<AutofillId> = (Dataset::class.java.getMethod("getFieldIds").invoke(d) as List<AutofillId>?).orEmpty()

    /** The fields [d] writes a value into. */
    private fun filledIdsOf(d: Dataset): List<AutofillId> = fieldIdsOf(d).zip(rig.values(d)).filter { it.second != null }.map { it.first }

    /**
     * The title [d] shows in the platform's menu: the text its presentation sets on the title view. It is read from
     * the presentation's own actions, as CardRowShowsNoExpiryTest reads a row's texts, because the test runner cannot
     * inflate the row's layout here.
     */
    private fun titleOf(d: Dataset): String {
        val f = Dataset::class.java.getDeclaredField("mPresentation").also { it.isAccessible = true }
        val rv = assertNotNull(f.get(d) as RemoteViews?, "rig: the row has a menu presentation")
        val actions = RemoteViews::class.java.getDeclaredField("mActions").apply { isAccessible = true }.get(rv) as List<*>? ?: emptyList<Any>()
        val titles = ArrayList<String>()
        for (action in actions.filterNotNull()) {
            var viewId: Int? = null
            val texts = ArrayList<String>()
            var c: Class<*>? = action.javaClass
            while (c != null && c != Any::class.java) {
                for (x in c.declaredFields) {
                    // The action's own method name ("setText") is a text field too; it is not what the row shows.
                    if (java.lang.reflect.Modifier.isStatic(x.modifiers) || x.name.contains("methodName", ignoreCase = true)) continue
                    x.isAccessible = true
                    val v = x.get(action)
                    if ((x.name == "mViewId" || x.name == "viewId") && v is Int) viewId = v
                    (v as? CharSequence)?.toString()?.takeIf { it.isNotEmpty() }?.let(texts::add)
                }
                c = c.superclass
            }
            if (viewId == R.id.andvari_autofill_title) titles += texts
        }
        return assertNotNull(titles.singleOrNull(), "rig: the row sets one title text; it sets $titles")
    }

    /** The card's own row in [r], found by its dataset id (the item it names), not by a count. */
    private fun cardRowOf(case: String, r: FillResponse?, cardId: String): Dataset {
        val rows = rig.datasets(r)
        val seen = rows.map { "id=${idOf(it)} opens=${rig.launchOf(it)}" }
        return assertNotNull(rows.singleOrNull { idOf(it) == cardId }, "$case: one row is the card's own (dataset id $cardId); the rows: $seen")
    }

    /** The row's pick: the value gate asks, and the yes hands back the card, within the row's fields. */
    private fun assertPickAsksThenFills(case: String, row: Dataset) {
        val gateIntent = assertNotNull(BrowserTrustSeam.valueGateOf(row), "$case: the card row is behind the value gate")
        assertEquals(FillValueGateActivity::class.java.name, gateIntent.component?.className, "$case: the row's gate is the value gate")
        val a = launch(gateIntent)
        val asking = assertIs<AskState.Asking>(api.snapshot.ask, "$case: the pick put the fill ask on show")
        assertEquals(SecretUse.FILL, asking.use, "$case: the ask is for filling")
        assertFalse(a.isFinishing, "$case: the gate waits on the ask")
        assertNull(shadowOf(a).resultIntent, "$case: nothing is handed back before the answer")
        model.answerAsk(master.toCharArray())
        shadowOf(Looper.getMainLooper()).idle()
        assertTrue(a.isFinishing, "$case, after the yes: the gate finished")
        assertEquals(Activity.RESULT_OK, shadowOf(a).resultCode, "$case, after the yes: the gate handed back no values")
        val filled = assertNotNull(handedBack(a), "$case, after the yes: a row is handed back")
        assertTrue(cardNumber in rig.texts(filled), "$case, after the yes: the values hold the card's number, got ${rig.texts(filled).size} values")
        val filledIds = filledIdsOf(filled)
        val rowIds = fieldIdsOf(row)
        assertTrue(filledIds.isNotEmpty() && rowIds.containsAll(filledIds), "$case, after the yes: the filled fields $filledIds are within the row's $rowIds")
    }

    private fun handedBack(a: Activity): Dataset? {
        @Suppress("DEPRECATION")
        return shadowOf(a).resultIntent?.getParcelableExtra<Dataset>(AutofillManager.EXTRA_AUTHENTICATION_RESULT)
    }

    @Test
    fun theDirectResponseOffersTheCardRowWithNoAskAndItsPickAsksThenFills() {
        val card = seededCard()
        mono[0] += 31_000L
        val cardForm = rig.pageCardForm(FIREFOX, "shop.example")
        val row = cardRowOf("direct response", CardRowSeam.directResponse(ctx, assertNotNull(api.content), cardForm), card.itemId)
        assertNull(api.snapshot.ask, "direct response: building the rows raised no ask")
        assertEquals(card.subtitle, titleOf(row), "direct response: the card row shows the card's masked line")
        assertPickAsksThenFills("direct response", row)
    }

    @Test
    fun theUnlocksResultOffersTheCardRowWithNoAskAndItsPickAsksThenFills() {
        val card = seededCard()
        mono[0] += 31_000L
        val cardForm = rig.pageCardForm(FIREFOX, "shop.example")
        val row = cardRowOf("unlock's result", CardRowSeam.unlockResult(ctx, assertNotNull(api.content), cardForm), card.itemId)
        assertNull(api.snapshot.ask, "unlock's result: building the rows raised no ask")
        assertEquals(card.subtitle, titleOf(row), "unlock's result: the card row shows the card's masked line")
        assertPickAsksThenFills("unlock's result", row)
    }

    @Test
    fun afterAFillUnlockForThisFormBuildingTheResultTakesNothingAndTheCardPickGoesAtOnce() {
        val cardId = seededCard().itemId
        // Past the opening unlock's window: what lets a fill through from here is the fill unlock alone.
        mono[0] += 31_000L
        val cardForm = rig.pageCardForm(FIREFOX, "shop.example")
        fillUnlock(fillRequester(cardForm))
        val row = cardRowOf("after a fill unlock for this form", CardRowSeam.unlockResult(ctx, assertNotNull(api.content), cardForm), cardId)
        assertNull(api.snapshot.ask, "after a fill unlock for this form: building the rows raised no ask")
        val gateIntent = assertNotNull(BrowserTrustSeam.valueGateOf(row), "after a fill unlock for this form: the card row is behind the value gate")
        val a = launch(gateIntent)
        assertNull(api.snapshot.ask, "after a fill unlock for this form: building the rows took nothing, so the pick shows no ask")
        assertTrue(a.isFinishing, "after a fill unlock for this form: the pick went at once")
        assertEquals(Activity.RESULT_OK, shadowOf(a).resultCode, "after a fill unlock for this form: the gate handed back no values")
        val filled = assertNotNull(handedBack(a), "after a fill unlock for this form: a row is handed back")
        assertTrue(cardNumber in rig.texts(filled), "after a fill unlock for this form: the values hold the card's number")
    }

    @Test
    fun theCardRowsTitleIsTheMaskedLineAndNothingMore() {
        val card = seededCard()
        // The clock is not moved. This checks the card row's title only: it is the card's masked line, with no holder,
        // no expiry and no digits beyond the last four.
        val cardForm = rig.pageCardForm(FIREFOX, "shop.example")
        val row = cardRowOf("title", CardRowSeam.directResponse(ctx, assertNotNull(api.content), cardForm), card.itemId)
        val title = titleOf(row)
        val seeded = ItemDoc("card", "Visa", card = CardData(cardholderName = "Me Example", number = cardNumber, expMonth = "07", expYear = "2031", securityCode = "123"))
        assertEquals(CardFill.presentationLine(seeded), title, "title: the row's title is the card's presentation line")
        assertFalse("Me Example" in title || "Example" in title, "title: no holder, got $title")
        assertFalse("2031" in title || "07/" in title || "/31" in title, "title: no expiry, got $title")
        assertEquals(cardNumber.takeLast(4), title.filter { it.isDigit() }, "title: no digits beyond the last four, got $title")
    }
}
