package io.silencelen.andvari.app.trust

import io.silencelen.andvari.core.app.AppApi
import io.silencelen.andvari.core.app.AppPhase
import io.silencelen.andvari.core.app.AppPlatform
import io.silencelen.andvari.core.app.CodeResult
import io.silencelen.andvari.core.app.CopyKey
import io.silencelen.andvari.core.app.CreateAccountResult
import io.silencelen.andvari.core.app.EntryScreen
import io.silencelen.andvari.core.app.IntentResult
import io.silencelen.andvari.core.app.KitConfirmResult
import io.silencelen.andvari.core.app.NewAccountInput
import io.silencelen.andvari.core.app.ServerResult
import io.silencelen.andvari.core.app.SignUpStartResult
import io.silencelen.andvari.core.app.content.VaultContent
import io.silencelen.andvari.core.app.engine.AppEngine
import io.silencelen.andvari.core.app.engine.EngineAppApi
import io.silencelen.andvari.core.client.MemoryDeviceState
import io.silencelen.andvari.core.client.onboard.FakeInstance
import io.silencelen.andvari.core.client.session.BearerTransport
import io.silencelen.andvari.core.crypto.createCryptoProvider
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

/**
 * "Forget this server", confirmed from the server's card that is drawn above an open item editor, over the shared code's
 * REAL engine and its own test server. It ends the session, so an editor that holds work not saved asks its own leave
 * question first, as a link or a page of its own does ([TrustModel.leaveEditorFirst]): nothing is forgotten until the
 * answer, however long the app goes on. Leave forgets: the session ends and the server is gone from it, and the first
 * screen that follows does not say the editor's work was not kept: the person chose that themselves. Keep editing
 * forgets nothing, and nothing is forgotten either when the editor then saves and ends.
 * With no work held, the forget goes at once, as before.
 *
 * Every forget goes through [TrustModel.forgetServerRoad], the one road of each "Forget this server" button, with the
 * check its question reads. The editor is stood in for as the drawn one tells the content the screens are handed: its
 * draft opened, then its unsaved work reported (never a value); its Save, as it saves and ends.
 */
class ForgetServerOverEditorTest {
    private val crypto = createCryptoProvider()
    private val opened = ArrayList<EngineAppApi>()

    private inner class Bed {
        val instance = FakeInstance(crypto)
        val api = EngineAppApi(
            AppEngine(
                AppPlatform.ANDROID, "Pixel", BearerTransport(mapOf(instance.origin to instance)), MemoryDeviceState(), MemoryDeviceState(), crypto,
                { instance.now }, baked = null, storeBuild = false, stores = null, main = Dispatchers.Unconfined, work = Dispatchers.Unconfined,
            ),
        ).also { opened += it }
        val m = TrustModel(api, CoroutineScope(Dispatchers.Unconfined), BuildConstants.JOIN_BASE, { 0L }).also {
            it.start()
            it.onSnapshot(api.snapshot)
        }

        /** How many times the forget's answer said its check no longer holds. */
        var notConfirmed = 0

        init {
            register()
        }

        private inline fun <reified T : EntryScreen> AppApi.at(): T = assertIs<T>(snapshot.entry, "the bed: on ${snapshot.entry}")

        private fun <R : IntentResult> done(intent: suspend AppApi.() -> R): R {
            var result: R? = null
            runBlocking { m.run(intent) { result = it }.join() }
            m.onSnapshot(api.snapshot)
            return assertNotNull(result, "the bed: the intent ended without a result: ${m.wentWrong.value?.text}")
        }

        private fun step(intent: AppApi.() -> Unit) {
            m.act(intent)
            m.onSnapshot(api.snapshot)
        }

        /** A new account through the first screens, its kit typed back: the vault is open. */
        private fun register() {
            step { entry.openOwnServer(at()) }
            assertEquals(ServerResult.DONE, done { entry.submitServerAddress(at(), "h.example") }, "the bed: the server's address")
            (api.snapshot.entry as? EntryScreen.TrustGate)?.let { gate -> assertEquals(ServerResult.DONE, done { entry.confirmTrustGate(gate) }, "the bed: the server trusted") }
            assertEquals(ServerResult.DONE, done { entry.createAccountHere(at()) }, "the bed: an account here")
            assertEquals(SignUpStartResult.DONE, done { entry.startSignUp(at(), EMAIL, true) }, "the bed: sign-up starts")
            val code = instance.codes.getValue(EMAIL)
            assertEquals(CodeResult.DONE, done { entry.verifySignUpCode(at(), code) }, "the bed: the code")
            assertEquals(CreateAccountResult.DONE, done { entry.createAccount(at(), NewAccountInput("", "Rowan", STRONG, true)) }, "the bed: the account")
            val reveal = api.at<EntryScreen.Kit>().kit
            val doc = assertNotNull(api.kit.kitDocument(reveal), "the bed: the kit")
            step { kit.proceedToConfirm(reveal) }
            val confirm = api.at<EntryScreen.Kit>().kit
            assertEquals(KitConfirmResult.DONE, done { kit.confirmKit(confirm, confirm.groupsToType.map { doc.groups[it - 1] }) }, "the bed: the kit confirmed")
            assertEquals(AppPhase.UNLOCKED, api.snapshot.phase, "the bed: the vault is open")
        }

        /** An item's editor drawn (a new item's: nothing need reach the server first): its draft opened, nothing typed. */
        fun editorOpen(): VaultContent {
            val c = assertNotNull(m.content.value, "the bed: the content the screens are handed")
            c.openAttachmentDraft(null)
            assertNotNull(c.state.attachmentDraft, "the bed: the editor's draft is open")
            return c
        }

        /** The editor drawn, and typed in: it tells the content it holds work not saved. */
        fun editorWithWork(): VaultContent = editorOpen().also { it.editorUnsaved(true) }

        /**
         * The new item's Save, as the drawn editor does it: the content saves the login, then the editor ends (it tells
         * the content it holds no work, drops any road held behind it, and gives up its draft).
         */
        /**
         * The editor ends by its own Leave, as its discard question's Leave does: the editor tells the content it holds no
         * work and closes, then the model runs only a road still held. This bed's server answers no sync, so a Save could
         * not end it here.
         */
        fun editorsOwnLeave(c: VaultContent) {
            c.editorUnsaved(false)
            c.closeAttachmentDraft()
            m.leaveAfterQuestion()
        }

        /** The app hears the engine's latest state again, as its listener does. */
        fun settle() {
            repeat(3) { m.onSnapshot(api.snapshot) }
        }

        /** "Forget this server" confirmed on the card of the server this phone is signed in to, as its question reads it. */
        fun forget() {
            val shown = assertNotNull(api.snapshot.instance, "the bed: the server's card")
            m.forgetServerRoad(shown, api.instance.forgetServerCheck(shown)?.takeIf { it.needsConfirmation }) { notConfirmed++ }
            m.onSnapshot(api.snapshot)
        }

        /** Every line on show now that says what the first screen and the model say after the forget. */
        fun toldAfter(): List<String> {
            val first = api.snapshot.entry as? EntryScreen.FirstRun
            return listOfNotNull(first?.editorNotKeptAtForget, m.said.value?.text?.shown())
        }
    }

    private fun walk(body: (Bed) -> Unit) = try {
        body(Bed())
    } finally {
        opened.forEach { runCatching { it.close() } }
    }

    @Test
    fun forgetThisServerOverAnEditorHoldingWorkAsksTheEditorsLeaveQuestionFirst() = walk { b ->
        b.editorWithWork()
        b.forget()
        // However long the app goes on, the forget waits for the answer.
        b.settle()
        assertEquals(AppPhase.UNLOCKED, b.api.snapshot.phase, "nothing is forgotten before the editor's question is answered")
        assertNotNull(b.m.leaveAsked.value, "the editor's own leave question is asked, the forget waiting behind it")
        assertNotNull(b.api.snapshot.account, "still signed in")
        assertEquals(b.instance.origin, b.api.snapshot.instance?.label?.origin, "the server is still known here")
        assertEquals(0, b.notConfirmed, "no forget was sent to be refused")
    }

    @Test
    fun forgetThisServerThenLeaveForgetsAndSaysNothingOfTheEditorsWorkAfter() = walk { b ->
        b.editorWithWork()
        b.forget()
        // Leave, as the model hears it: the editor ends, then the road goes on.
        b.m.leaveAfterQuestion()
        b.settle()
        assertEquals(AppPhase.ENTRY, b.api.snapshot.phase, "Leave: the server is forgotten")
        assertIs<EntryScreen.FirstRun>(b.api.snapshot.entry, "the first screen")
        assertNull(b.api.snapshot.account, "Leave: the session ended")
        assertNotEquals(b.instance.origin, b.api.snapshot.instance?.label?.origin, "Leave: the forget itself ran: the server is gone from this phone's state")
        assertEquals(0, b.notConfirmed, "the forget was not refused")
        assertNull(b.m.leaveAsked.value, "the question is answered")
        val told = b.toldAfter()
        for (key in listOf(CopyKey.FORGOT_SERVER_EDITOR_NOT_KEPT, CopyKey.EDITOR_NOT_KEPT)) {
            assertFalse(told.any { key.english in it }, "the person chose Leave: no line says the editor's work was not kept ($key): $told")
        }
    }

    @Test
    fun forgetThisServerThenKeepEditingKeepsTheEditorAndTheSession() = walk { b ->
        val c = b.editorWithWork()
        b.forget()
        b.m.keepEditing()
        b.settle()
        assertEquals(AppPhase.UNLOCKED, b.api.snapshot.phase, "Keep editing: nothing is forgotten")
        assertNotNull(b.api.snapshot.account, "still signed in")
        assertEquals(b.instance.origin, b.api.snapshot.instance?.label?.origin, "the server is still known here")
        assertNull(b.m.leaveAsked.value, "the forget is dropped")
        assertSame(c, b.m.content.value, "the same content is handed: the vault was not closed")
        assertNotNull(c.state.attachmentDraft, "the editor's draft stands")
        assertTrue(assertIs<GuardedContent>(c).editorHoldsWork, "the editor still holds its work")
        // Pressed again, it asks again.
        b.forget()
        assertNotNull(b.m.leaveAsked.value, "the question is asked again")
        assertEquals(AppPhase.UNLOCKED, b.api.snapshot.phase, "and nothing is forgotten")
        // Keep editing again, then the editor's own Leave: the editor ends, and no forget held before goes on with it.
        b.m.keepEditing()
        b.editorsOwnLeave(c)
        b.settle()
        assertEquals(AppPhase.UNLOCKED, b.api.snapshot.phase, "Keep editing then the editor's own Leave: still open, nothing forgotten")
        assertNotNull(b.api.snapshot.account, "still signed in after the editor ended")
        assertEquals(b.instance.origin, b.api.snapshot.instance?.label?.origin, "the server is still known here after the editor ended")
        assertNull(b.m.leaveAsked.value, "no forget is held once the editor ended")
        assertEquals(0, b.notConfirmed, "no forget was sent to be refused")
    }

    @Test
    fun forgetThisServerWithAnEditorHoldingNoWorkForgetsAtOnce() = walk { b ->
        b.editorOpen()
        b.forget()
        assertNull(b.m.leaveAsked.value, "nothing to lose: no question")
        assertEquals(AppPhase.ENTRY, b.api.snapshot.phase, "forgotten at once")
        assertIs<EntryScreen.FirstRun>(b.api.snapshot.entry, "the first screen")
        assertEquals(0, b.notConfirmed, "the forget was not refused")
    }

    private companion object {
        const val STRONG = "correct horse Battery 9 staple"
        const val EMAIL = "rowan@example.com"
    }
}
