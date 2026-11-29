package io.silencelen.andvari.core.iphone

import io.silencelen.andvari.core.app.AppApi
import io.silencelen.andvari.core.app.EntryApi
import io.silencelen.andvari.core.app.EntryScreen
import io.silencelen.andvari.core.app.SignInAnswer
import io.silencelen.andvari.core.app.fake.FakeAppApi
import io.silencelen.andvari.core.app.fake.FakeScene
import kotlinx.coroutines.CompletableDeferred
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue

/**
 * A sign-in's two-step code is used up by the engine before it calls the server, so a code that got no DONE while the
 * screen still asks for one is spent: sending it, or another, again would be refused as stale. The engine is played by
 * hand here: its answer leaves the screen asking for the code, as the engine's does when the server cannot be reached.
 */
class IphoneSignInCodeTest {
    /** The fake on its code step, with the code's sending counted and answered by the case. */
    private class CodeBed {
        val inner: FakeAppApi = fake(FakeScene.SIGN_IN_CODE_NEEDED)
        val sent = ArrayList<String>()
        var answer: suspend () -> SignInAnswer = { SignInAnswer.UNREACHABLE }
        val api = object : AppApi by inner {
            override val entry: EntryApi = object : EntryApi by inner.entry {
                override suspend fun submitSignInCode(screen: EntryScreen.SignIn, code: String): SignInAnswer {
                    sent += code
                    return answer()
                }
            }
        }
        val crashes = Crashes()
        val m = model(api, crashes)

        val screen: EntryScreen.SignIn get() = assertIs<EntryScreen.SignIn>(api.snapshot.entry).also { assertTrue(it.codeNeeded) }
    }

    /**
     * Attack: the code is sent a second time after an answer that was not DONE, by a second tap while the first is
     * under way, or by a call of the model's after the field gave way. The bed: the first code is sent.
     */
    @Test
    fun aSpentSignInCodeIsNeverSentASecondTime() {
        val b = CodeBed()
        b.m.submitSignInCode(b.screen, "123456")
        assertEquals(listOf("123456"), b.sent, "the bed: the code is sent")
        assertTrue(b.m.signInCodeSpent.value, "not DONE while the screen still asks: spent")
        b.m.submitSignInCode(b.screen, "123456")
        b.m.submitSignInCode(b.screen, "654321")
        assertEquals(1, b.sent.size, "nothing is sent while the code is spent")

        val twice = CodeBed()
        val held = CompletableDeferred<SignInAnswer>()
        twice.answer = { held.await() }
        twice.m.submitSignInCode(twice.screen, "123456")
        twice.m.submitSignInCode(twice.screen, "123456")
        assertEquals(1, twice.sent.size, "a second tap while the first is under way sends nothing")
        held.complete(SignInAnswer.UNREACHABLE)
        assertTrue(twice.m.signInCodeSpent.value)
        twice.m.submitSignInCode(twice.screen, "123456")
        assertEquals(1, twice.sent.size)
        listOf(b, twice).forEach { it.crashes.none() }
    }

    /**
     * Attack: a lock, a fault or a return from the background in the middle of the sign-in clears the mark, or a
     * thrown code is taken as not sent, so the code goes out again. The mark goes only when the screen stops asking.
     */
    @Test
    fun aSpentSignInCodeIsNeverSentAgainAfterALockAFaultOrAReturn() {
        for (road in listOf("lock", "fault", "return")) {
            val b = CodeBed()
            val held = CompletableDeferred<SignInAnswer>()
            b.answer = { held.await() }
            b.m.submitSignInCode(b.screen, "123456")
            when (road) {
                "lock" -> b.m.act { lock() }
                "fault" -> Unit
                "return" -> {
                    b.m.backgrounded()
                    b.m.returnedToForeground()
                }
            }
            b.m.onSnapshot(b.api.snapshot)
            if (road == "fault") held.completeExceptionally(IllegalStateException("the engine's fault")) else held.complete(SignInAnswer.UNREACHABLE)
            b.m.onSnapshot(b.api.snapshot)
            b.m.tick()
            assertTrue(b.m.signInCodeSpent.value, "$road: spent")
            b.m.submitSignInCode(b.screen, "123456")
            assertEquals(1, b.sent.size, "$road: never sent again")
            b.crashes.none()
        }

        // The screen stops asking (the person went back): the mark goes, and a new code step may send.
        val b = CodeBed()
        b.m.submitSignInCode(b.screen, "123456")
        assertTrue(b.m.signInCodeSpent.value)
        b.m.act { entry.back() }
        b.m.onSnapshot(b.api.snapshot)
        assertFalse((b.api.snapshot.entry as? EntryScreen.SignIn)?.codeNeeded == true)
        assertFalse(b.m.signInCodeSpent.value, "the mark goes with the code step")
    }

    /**
     * Attack: the snapshot cannot be read at the tap of a code, before anything is sent: the fault leaves the model's
     * call (on the iPhone, the app ends), and the mark of a code under way stays set, so no code is ever sent from that
     * step again. Nothing escapes, nothing is spent, and the next tap sends the code once.
     */
    @Test
    fun aFaultAtTheTapOfACodeLeavesTheCodeStepUsable() {
        val inner = fake(FakeScene.SIGN_IN_CODE_NEEDED)
        val sent = ArrayList<String>()
        var fails = false
        val api = object : AppApi by inner {
            override val snapshot: io.silencelen.andvari.core.app.AppSnapshot get() = if (fails) throw IllegalStateException("the snapshot cannot be read") else inner.snapshot
            override val entry: EntryApi = object : EntryApi by inner.entry {
                override suspend fun submitSignInCode(screen: EntryScreen.SignIn, code: String): SignInAnswer {
                    sent += code
                    return SignInAnswer.UNREACHABLE
                }
            }
        }
        val crashes = Crashes()
        val m = model(api, crashes)
        val screen = assertIs<EntryScreen.SignIn>(inner.snapshot.entry)
        fails = true
        val thrown = runCatching { m.submitSignInCode(screen, "123456") }.exceptionOrNull()
        fails = false
        assertEquals(null, thrown?.let { it::class.simpleName }, "nothing escapes the tap")
        assertEquals(emptyList(), sent, "nothing was sent at the tap that failed")
        assertFalse(m.signInCodeSpent.value, "nor is the code spent")
        m.onSnapshot(api.snapshot)
        m.submitSignInCode(screen, "123456")
        assertEquals(listOf("123456"), sent, "the next tap sends the code, once")
        crashes.none()
    }
}
