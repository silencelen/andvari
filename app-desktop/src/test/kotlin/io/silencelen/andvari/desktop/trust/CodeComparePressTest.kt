package io.silencelen.andvari.desktop.trust

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import io.silencelen.andvari.core.app.CompareScreen
import io.silencelen.andvari.core.app.CopyKey
import io.silencelen.andvari.core.app.fake.FakeDesktopAppApi
import io.silencelen.andvari.core.app.fake.FakeScene
import io.silencelen.andvari.core.app.fake.FakeScenes
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Comparing the six-digit codes with a person, on the People section as the window draws it, over the stand-in: this
 * device's own code is drawn to read out, the other person's code is typed into the drawn field and checked with the
 * drawn button; a match marks the person compared, a wrong code is said and leaves them not compared.
 */
class CodeComparePressTest {
    private fun at(): Pair<FakeDesktopAppApi, TrustModel> {
        val api = FakeScenes.desktopAt(FakeScene.COMPARE_READY)
        val m = TrustModel(api, CoroutineScope(Dispatchers.Unconfined), { 0L })
        m.onSnapshot(api.snapshot)
        // The list of people is open under the comparison, so each person's compared line is drawn too.
        m.run({ contacts.openContacts() })
        m.onSnapshot(api.snapshot)
        return api to m
    }

    /** The People section with what is said at the top of the shell, drawn from whatever snapshot [refresh] last handed it. */
    private class Page(private val api: FakeDesktopAppApi, private val m: TrustModel) {
        private var snap by mutableStateOf(api.snapshot)
        val drawn = RestoreTestKit.Drawn {
            val s = snap
            SaidHere(m, s)
            PeopleSection(m, s, assertNotNull(s.account))
        }

        fun refresh() {
            m.onSnapshot(api.snapshot)
            snap = api.snapshot
        }

        fun lines(): List<String> = drawn.lines()

        fun press(text: String): Boolean {
            val hit = drawn.press(text)
            refresh()
            return hit
        }

        fun close() = drawn.close()
    }

    private fun ready(api: FakeDesktopAppApi) = assertIs<CompareScreen.Ready>(assertNotNull(api.snapshot.account).comparing)

    private val field = UiText.ph(Placeholder.COMPARE_THEIR_CODE).shown()
    private val check = UiText.ph(Placeholder.VERIFY_CODE).shown()
    private val matched = UiText.ph(Placeholder.COMPARE_MATCHED).shown()
    private val noMatch = UiText.of(CopyKey.CODES_DO_NOT_MATCH).shown()

    private fun compared(label: String) = UiText.ph(Placeholder.CONTACT_COMPARED, label).shown()
    private fun notCompared(label: String) = UiText.ph(Placeholder.CONTACT_NOT_COMPARED, label).shown()

    @Test
    fun theirCodeTypedIntoTheDrawnFieldAndCheckedMarksThePersonCompared() {
        val (api, m) = at()
        val c = ready(api)
        val theirs = assertNotNull(api.script.codeTheyReadOut(c.userId))
        val p = Page(api, m).also { it.refresh() }
        try {
            val before = p.lines()
            assertTrue(c.code.chunked(3).joinToString(" ") in before, "this device's own code is drawn to read out: $before")
            assertTrue(notCompared(c.label) in before, "the person is not compared yet: $before")
            assertEquals(true, p.drawn.disabled(check), "with nothing typed the check is not offered yet")
            assertTrue(p.drawn.type(field, theirs), "the field for their code takes typing")
            assertEquals(false, p.drawn.disabled(check), "six digits typed: the check is offered")
            assertTrue(p.press(check), "the check is a button that takes the press")
            assertIs<CompareScreen.Matched>(assertNotNull(api.snapshot.account).comparing, "the codes matched")
            val after = p.lines()
            assertTrue(matched in after, "the match is drawn: $after")
            assertTrue(compared(c.label) in after, "the person is now listed as compared: $after")
            assertFalse(notCompared(c.label) in after, "and no longer as not compared: $after")
            assertFalse(check in after, "nothing is left to check: $after")
            assertNull(m.saidOn(api.snapshot), "nothing else is said")
        } finally {
            p.close()
        }
    }

    @Test
    fun aWrongCodeIsSaidLeavesThePersonNotComparedAndTheRightOneThenMatches() {
        val (api, m) = at()
        val c = ready(api)
        val theirs = assertNotNull(api.script.codeTheyReadOut(c.userId))
        val wrong = if (theirs == "000000") "111111" else "000000"
        val p = Page(api, m).also { it.refresh() }
        try {
            assertTrue(p.drawn.type(field, wrong))
            assertTrue(p.press(check))
            assertEquals(c.userId, ready(api).userId, "a wrong code is no verdict: the comparison stays open")
            val after = p.lines()
            assertTrue(noMatch in after, "the mismatch is said: $after")
            assertFalse(matched in after, "no match is drawn: $after")
            assertTrue(notCompared(c.label) in after, "the person is still not compared: $after")
            assertTrue(field in after && check in after, "the field and the check stay for another try: $after")

            assertTrue(p.drawn.type(field, theirs), "their code typed again")
            assertTrue(p.press(check))
            assertIs<CompareScreen.Matched>(assertNotNull(api.snapshot.account).comparing, "the right code then matches")
            assertTrue(compared(c.label) in p.lines(), "and the person is compared")
        } finally {
            p.close()
        }
    }
}
