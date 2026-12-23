package io.silencelen.andvari.core.iphone

import io.silencelen.andvari.core.app.AppApi
import io.silencelen.andvari.core.app.AppPhase
import io.silencelen.andvari.core.app.AppSnapshot
import io.silencelen.andvari.core.app.CopyKey
import io.silencelen.andvari.core.app.CopyLine
import io.silencelen.andvari.core.app.LockedScreen
import io.silencelen.andvari.core.app.MasterPasswordPrompt
import io.silencelen.andvari.core.app.fake.FakeAppApi
import io.silencelen.andvari.core.app.fake.FakeScene
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * The lock screen's notice of the session's end (`lock.end`): a state, so one announced plain notice above the mark, never
 * a red line; where the end came while an editor held work not saved, the same second paragraph under whichever end line
 * is drawn, naming nothing; and the engine hears once that it stood.
 */
class IphoneLockEndNoticeTest {
    /** The engine's fake on a lock screen, counting the reports that the paragraph stood. */
    private class Told(val fake: FakeAppApi) : AppApi by fake {
        var told = 0

        override fun editorNotKeptShown() {
            told++
        }
    }

    private class Bed {
        val crashes = Crashes()
        val api = Told(fake(FakeScene.LOCKED))
        val m = model(api, crashes)
        val screens = IphoneScreens(m, crashes.scope, {})
        val form = IphoneForm(m, null, {}, {})
        private var set: AppSnapshot? = null

        fun screen(notKept: Boolean, notConfirmed: Boolean = false, keys: CopyLine? = null): LockedScreen {
            val p = assertNotNull(api.snapshot.locked, "the bed: the lock screen is on show").prompt
            return LockedScreen(
                MasterPasswordPrompt(p.email, p.instance, ""),
                quickUnlock = false,
                signedOutByServer = true,
                sessionNotConfirmed = notConfirmed,
                keysAtServerLine = keys,
                editorNotKept = notKept,
            )
        }

        fun lockWith(locked: LockedScreen) {
            val s = api.snapshot
            set = AppSnapshot(AppPhase.LOCKED, null, locked, null, s.instance, s.oldData, false)
        }

        fun rows(): List<IphoneRow> {
            val list = IphoneLockRows.locked(form, m, "case", { set ?: api.snapshot }, screens.actions)
            return ArrayList<IphoneRow>().also { out -> IphoneForm.walk(list.rows) { out += it } }
        }

        fun end(): IphoneRow.Notice = assertIs<IphoneRow.Notice>(rows().single { it.id == "lock.end" }, "lock.end")
    }

    /** Looked up by name, so this file reads on a tree without the key and says why it fails there. */
    private val notKept by lazy { IphoneText.of(assertNotNull(CopyKey.entries.firstOrNull { it.name == "EDITOR_NOT_KEPT" }, "the key EDITOR_NOT_KEPT")).shown() }

    /** Attack: the end drawn red, as a line, or with no announcement; the notice standing under the mark. */
    @Test
    fun theEndIsOnePlainAnnouncedNoticeAboveTheMark() {
        val b = Bed()
        b.lockWith(b.screen(notKept = false))
        // Before this change: lock.end is an ERROR Line, so this assertIs fails.
        val end = b.end()
        assertEquals(IphoneTone.PLAIN, end.tone, "a state is plain")
        assertTrue(end.announce, "announced")
        assertEquals(null, end.dismiss, "no close")
        assertEquals(IphoneSentences.placeholder(IphonePlaceholder.SIGNED_OUT_BY_SERVER).shown(), end.text.shown(), "the end line alone")
        val ids = b.rows().map { it.id }
        assertTrue(ids.indexOf("lock.end") < ids.indexOf("lock.mark"), "above the mark: $ids")
        assertEquals(0, b.api.told, "nothing to report without the paragraph")
        b.crashes.none()
    }

    /** Attack: the paragraph missing, inside the end line, under one end line only, or naming something. */
    @Test
    fun theNotKeptParagraphStandsUnderWhicheverEndLineIsDrawn() {
        val b = Bed()
        val cases = listOf(
            b.screen(notKept = true) to IphoneSentences.placeholder(IphonePlaceholder.SIGNED_OUT_BY_SERVER).shown(),
            b.screen(notKept = true, notConfirmed = true) to IphoneText.of(CopyKey.SESSION_NOT_CONFIRMED).shown(),
            b.screen(notKept = true, keys = CopyLine.of(CopyKey.UNLOCK_KEYS_AT_SERVER)) to IphoneText.of(CopyKey.SIGNED_OUT_KEYS_AT_SERVER).shown(),
        )
        for ((screen, endLine) in cases) {
            b.lockWith(screen)
            // Before this change: lock.end is a Line with the end line alone.
            val end = b.end()
            assertEquals("$endLine\n\n$notKept", end.text.shown(), "the end line, a blank line, then the paragraph")
            assertEquals(IphoneTone.PLAIN, end.tone, "plain with the paragraph too")
        }
        b.crashes.none()
    }

    /** Attack: the engine never told the paragraph stood, or told it at every build of the same lock screen. */
    @Test
    fun theEngineHearsOnceThatTheParagraphStood() {
        val b = Bed()
        b.lockWith(b.screen(notKept = true))
        b.rows()
        // Before this change: the iPhone never reports it (0).
        assertEquals(1, b.api.told, "reported once it was built for show")
        b.rows()
        b.lockWith(b.screen(notKept = true))
        b.rows()
        assertEquals(1, b.api.told, "not again while the lock screens stand")
        b.lockWith(b.screen(notKept = false))
        b.rows()
        assertEquals(1, b.api.told, "nothing for a screen without the paragraph")
        assertFalse(b.end().text.shown().contains(notKept), "no paragraph without the flag")
        b.crashes.none()
    }
}
