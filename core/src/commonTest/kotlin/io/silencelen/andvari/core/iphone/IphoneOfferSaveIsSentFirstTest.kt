package io.silencelen.andvari.core.iphone

import io.silencelen.andvari.core.app.ActionResult
import io.silencelen.andvari.core.app.AppApi
import io.silencelen.andvari.core.app.AppSnapshot
import io.silencelen.andvari.core.app.AskAgainApi
import io.silencelen.andvari.core.app.GeneratorSettings
import io.silencelen.andvari.core.app.HealthOfferView
import io.silencelen.andvari.core.app.HealthTilesView
import io.silencelen.andvari.core.app.HealthView
import io.silencelen.andvari.core.app.LoginInput
import io.silencelen.andvari.core.app.SecretField
import io.silencelen.andvari.core.app.Subscription
import io.silencelen.andvari.core.app.content.ContentState
import io.silencelen.andvari.core.app.content.FakeVaultContent
import io.silencelen.andvari.core.app.content.VaultContent
import io.silencelen.andvari.core.app.fake.FakeAppApi
import io.silencelen.andvari.core.app.fake.FakeScene
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The iPhone's offer of a new password for a login that refuses its own (makeBadOfferPassword) saves as the offer's
 * save: sent first, so it never waits in the copy's queue, and how it ended is told once. A lost answer (NotDone with no
 * words) is the content's to tell, so the page shows no failure for it. The content here is the shared code's own
 * (FakeVaultContent over its pretend server), wrapped only to hand a health view and to note what the offer asks.
 */
class IphoneOfferSaveIsSentFirstTest {
    /** The fake, handing its open content with a health view this bed sets; it notes each call the offer asks. */
    private class Healthy(val fake: FakeAppApi) : AppApi by fake, AskAgainApi by fake {
        var view: HealthView = view()
        val asked = ArrayList<String>()
        /** Where set, the save answers it, and the engine saves nothing. */
        var refused: ActionResult? = null
        private var handed: Content? = null

        inner class Content(val inner: VaultContent) : VaultContent by inner {
            var open = false

            override val state: ContentState get() = inner.state.with(if (open) view else null)

            private val listeners = LinkedHashMap<Int, (ContentState) -> Unit>()
            private var nextListener = 0

            override fun observe(listener: (ContentState) -> Unit): Subscription {
                val key = nextListener++
                listeners[key] = listener
                val under = inner.observe { listener(it.with(if (open) view else null)) }
                return object : Subscription {
                    override fun close() {
                        listeners.remove(key)
                        under.close()
                    }
                }
            }

            fun hand() {
                for (l in listeners.values.toList()) l(state)
            }

            override fun openHealth() {
                open = true
                hand()
            }

            override fun closeHealth() {
                if (open) asked += "close"
                open = false
                hand()
            }

            override fun refreshHealth() = Unit

            override fun answerBadOffer(opening: Boolean) {
                asked += "offer:bad:$opening"
            }

            override fun generatePassword(settings: GeneratorSettings): String {
                asked += "generate"
                return MADE
            }

            override suspend fun saveLogin(itemId: String?, input: LoginInput, vaultId: String?): ActionResult {
                asked += "save"
                return refused ?: inner.saveLogin(itemId, input, vaultId)
            }
        }

        override val snapshot: AppSnapshot get() = fake.snapshot

        val flow = MutableStateFlow(fake.snapshot)
        override val snapshots: StateFlow<AppSnapshot> get() = flow

        override val content: VaultContent?
            get() {
                val c = fake.content ?: return null
                val h = handed
                return if (h != null && h.inner === c) h else Content(c).also { handed = it }
            }
    }

    private class Bed {
        val crashes = Crashes()
        val api = Healthy(fake(FakeScene.VAULTS))
        val m = model(api, crashes)
        val screens = IphoneScreens(m, crashes.scope, {})
        val actions = screens.actions
        val login: String

        init {
            val f = assertNotNull(api.fake.fakeContent, "the bed: the vault is open")
            login = f.seedLogin(FakeVaultContent.PERSONAL_VAULT_ID, NAME, "of-user", STORED, "https://of.example")
            // These cases are of the offer's save, not of the ask: it is off.
            api.fake.askOff()
            seen()
        }

        fun seen() {
            api.flow.value = api.snapshot
            m.onSnapshot(api.snapshot)
        }

        fun all(): List<IphoneRow> = ArrayList<IphoneRow>().also { out -> IphoneForm.walk(screens.rows.rows) { out += it } }
        fun ids(): List<String> = all().map { it.id }.filter { !it.startsWith("frame.") }

        /** The press of the offers [id] drawn now, whose id holds its login's, tapped. */
        fun tap(id: String) {
            assertIs<IphoneRow.Press>(all().single { it.id.startsWith("$id.") }, id).tap.press(emptyMap())
            seen()
        }

        fun open() {
            actions.openHealth()
            seen()
            assertTrue(BACK in ids(), "the bed: the page: ${ids()}")
        }

        /** The offer for the login [bad] refusing its password. */
        fun offerFor(bad: String) {
            api.view = api.view.copy(offerBad = HealthOfferView(bad, "of-bad-$bad"))
            seen()
        }

        fun content(): VaultContent = assertNotNull(api.content, "the bed: a content is handed")
        fun stored(): String = assertNotNull(api.fake.fakeContent).revealSecret(login, SecretField.PASSWORD).orEmpty()
    }

    private companion object {
        const val BACK = "vault.health.back"
        const val NEW = "vault.health.offer.bad.new"
        const val NAME = "of-bank"
        const val STORED = "of-Old1"
        const val MADE = "of-New2"

        fun view() = HealthView(HealthTilesView(1, 0, 0, null, null, 0, 0, 0), emptyList(), emptyList(), emptyList(), emptyList(), false, false, null, false, null, null, null, null)

        fun ContentState.with(h: HealthView?): ContentState = ContentState(
            revision = revision, items = items, query = query, vaults = vaults, vaultNotices = vaultNotices, sync = sync,
            queued = queued, serverStopped = serverStopped, syncing = syncing, busy = busy, error = error, notice = notice,
            trash = trash, history = history, attachmentDraft = attachmentDraft, upload = upload, held = held, copying = copying,
            csvImport = csvImport, exporting = exporting, health = h, pendingSaves = pendingSaves, appliedSaves = appliedSaves,
            deletedVaults = deletedVaults, space = space, storage = storage, noticeKind = noticeKind, lockCut = lockCut,
            noticeToken = noticeToken, removingLine = removingLine,
        )
    }

    /**
     * PROVES: the offer's save made while this device cannot reach the server leaves nothing of it in the copy's queue,
     * and how it ended is told once, on the page, as not saved: the login's editor opens holding the made password.
     * RED TODAY: the call hands its input as no editor's (`.fromNoEditor()`), not as the offer's, so the save is not sent
     * first: its put waits in the queue and the page says it waits. A lock then leaves the made password there, the next
     * sync sends it, and nothing tells the person.
     * GREEN once the call hands `.fromOffer()`: a save sent first is Ok only once the server took it, and one that would
     * wait in the queue fails instead and leaves nothing waiting.
     */
    @Test
    fun theOffersSaveOutOfReachIsNotLeftInTheQueueAndItsEndIsToldOnce() {
        val b = Bed()
        b.open()
        b.offerFor(b.login)
        assertNotNull(b.api.fake.fakeContent, "the bed: the vault is open").setOffline(true)
        b.seen()
        val queuedBefore = b.content().state.queued
        b.tap(NEW)
        assertEquals(listOf("offer:bad:true", "close", "generate", "save"), b.api.asked, "the bed: answered once, health let go, the password made, then saved")
        assertEquals(b.login, b.m.itemOnShow.value?.itemId, "the bed: that login's page")
        b.crashes.none()
        val queuedAfter = b.content().state.queued
        val toldNotSaved = b.m.itemOnShow.value?.editor != null
        assertEquals(
            queuedBefore to true, queuedAfter to toldNotSaved,
            "the offer's save out of reach: the queue as before it (first), and its end told on the page as not saved, the login's editor holding the made password (second): ${b.ids()}",
        )
    }

    /**
     * PROVES: a lost answer to the offer's save (NotDone with no words of its own) shows no failure on the page: it is the
     * content's to tell, and no editor opens holding the made password.
     * RED TODAY: the page reads it as a failed save and opens the login's editor holding the made password.
     */
    @Test
    fun aLostAnswerToTheOffersSaveShowsNoFailureOnThePage() {
        val b = Bed()
        b.open()
        b.offerFor(b.login)
        b.api.refused = ActionResult.NotDone(null)
        b.tap(NEW)
        assertEquals(listOf("offer:bad:true", "close", "generate", "save"), b.api.asked, "the bed: answered once, health let go, the password made, then the save asked")
        assertEquals(STORED, b.stored(), "the bed: the engine saved nothing")
        assertEquals(b.login, b.m.itemOnShow.value?.itemId, "the bed: that login's page")
        b.crashes.none()
        assertNull(b.m.itemOnShow.value?.editor, "a lost answer (NotDone with no words) is the content's to tell: the page shows no failure for it, and no editor opens holding the made password: ${b.ids()}")
    }
}
