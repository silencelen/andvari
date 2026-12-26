package io.silencelen.andvari.core.iphone

import io.silencelen.andvari.core.app.AppPhase
import io.silencelen.andvari.core.app.AppSnapshot
import io.silencelen.andvari.core.app.CopyKey
import io.silencelen.andvari.core.app.EntryScreen
import io.silencelen.andvari.core.app.FirstRunNotice
import io.silencelen.andvari.core.app.InstanceLabel
import io.silencelen.andvari.core.app.LateRecoveryNotice
import io.silencelen.andvari.core.app.LateRecoveryResult
import io.silencelen.andvari.core.app.RecoveryRoute
import io.silencelen.andvari.core.app.ServerKind
import io.silencelen.andvari.core.app.fake.FakeScene
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * The first screen after Forget this server chosen while an editor held work not saved
 * ([EntryScreen.FirstRun.editorNotKeptAtForget]): alone, its own plain notice above the Mark with one Dismiss; beside a
 * standing plain notice, that notice's second paragraph under the same one Dismiss; never joined to an error notice.
 */
class IphoneFirstRunEditorNotKeptTest {
    private val own = "firstRun.editorNotKept"
    private val forgot = IphoneText.of(CopyKey.FORGOT_SERVER_EDITOR_NOT_KEPT).shown()
    private val label = InstanceLabel("Example", "https://example.com", ServerKind.PUBLIC_SERVER, false)

    private class Bed {
        val b = RowsBed(FakeScene.FIRST_RUN)
        val form = IphoneForm(b.m, null, {}, {})
        val base: EntryScreen.FirstRun = assertIs(b.api.snapshot.entry, "the bed: the first screen is on show")
        private var set: AppSnapshot? = null

        fun show(screen: EntryScreen.FirstRun) {
            val s = b.api.snapshot
            set = AppSnapshot(AppPhase.ENTRY, screen, null, null, s.instance, s.oldData, false)
        }

        fun rows(): List<IphoneRow> {
            val list = IphoneEntryRows.firstRun(form, "case", { set ?: b.api.snapshot }, b.screens.actions)
            return ArrayList<IphoneRow>().also { out -> IphoneForm.walk(list.rows) { out += it } }
        }

        fun notices(): List<IphoneRow.Notice> = rows().filterIsInstance<IphoneRow.Notice>()

        fun dismisses(): List<String> = rows().map { it.id }.filter { it.endsWith(".dismiss") }
    }

    private fun Bed.screen(notice: FirstRunNotice? = null, late: LateRecoveryResult? = null, forgotWords: String? = null) =
        EntryScreen.FirstRun(
            signup = base.signup,
            takesSetupLinks = base.takesSetupLinks,
            operatorHelpWaiting = base.operatorHelpWaiting,
            offersPublicInstance = base.offersPublicInstance,
            notice = notice,
            lateRecovery = late?.let { LateRecoveryNotice("ada@example.com", label, RecoveryRoute.OPERATOR_HELP, it) },
            editorNotKeptAtForget = forgotWords,
        )

    /** The words [id]'s notice says on [screen] with nothing joined. */
    private fun Bed.wordsOf(screen: EntryScreen.FirstRun, id: String): String {
        show(screen)
        return assertNotNull(notices().singleOrNull { it.id == id }, "the bed: $id stands").text.shown()
    }

    /** Attack: the paragraph unsaid with no other notice, below the Mark, in an error tone, or with no Dismiss. */
    @Test
    fun aloneItIsItsOwnPlainNoticeAboveTheMarkWithOneDismiss() {
        val bed = Bed()
        bed.show(bed.screen(forgotWords = forgot))
        // Before this change: no row firstRun.editorNotKept is drawn, so this singleOrNull is null.
        val n = assertNotNull(bed.notices().singleOrNull { it.id == own }, "its own notice: ${bed.rows().map { it.id }}")
        assertEquals(listOf(own), bed.notices().map { it.id }, "the only notice")
        assertEquals(forgot, n.text.shown(), "its words, naming nothing")
        assertEquals(IphoneTone.PLAIN, n.tone, "plain")
        assertTrue(n.announce, "announced")
        assertEquals("$own.dismiss", assertNotNull(n.dismiss, "a Dismiss").id)
        assertEquals(listOf("$own.dismiss"), bed.dismisses(), "one Dismiss")
        val ids = bed.rows().map { it.id }
        assertTrue(ids.indexOf(own) in 0 until ids.indexOf("firstRun.mark"), "above the Mark: $ids")
        bed.b.crashes.none()
    }

    /** Attack: the paragraph a notice of its own beside a plain notice, a second Dismiss, or the plain notice's words lost. */
    @Test
    fun besideAPlainNoticeItIsThatNoticesSecondParagraph() {
        val bed = Bed()
        val first = bed.wordsOf(bed.screen(notice = FirstRunNotice.SIGNED_OUT_BY_SERVER), "firstRun.notice")
        bed.show(bed.screen(notice = FirstRunNotice.SIGNED_OUT_BY_SERVER, forgotWords = forgot))
        val n = assertNotNull(bed.notices().singleOrNull { it.id == "firstRun.notice" }, "the plain notice stands")
        // Before this change: the plain notice's words alone, with no second paragraph.
        assertEquals("$first\n\n$forgot", n.text.shown(), "the notice, a blank line, then the paragraph")
        assertEquals(IphoneTone.PLAIN, n.tone, "still plain")
        assertEquals(listOf("firstRun.notice"), bed.notices().map { it.id }, "one notice: no row of its own")
        assertEquals(listOf("firstRun.notice.dismiss"), bed.dismisses(), "one Dismiss")
        bed.b.crashes.none()
    }

    /** Attack: the paragraph joined to an error notice, or the error's words changed. */
    @Test
    fun itNeverJoinsAnErrorNotice() {
        val bed = Bed()
        val late = "firstRun.lateRecovery"
        val error = bed.wordsOf(bed.screen(late = LateRecoveryResult.REFUSED), late)
        bed.show(bed.screen(late = LateRecoveryResult.REFUSED, forgotWords = forgot))
        val e = assertNotNull(bed.notices().singleOrNull { it.id == late }, "the bed: the late recovery's notice")
        assertEquals(IphoneTone.ERROR, e.tone, "the bed: a refused recovery is an error")
        assertEquals(error, e.text.shown(), "the error's words alone")
        // Before this change: no row firstRun.editorNotKept is drawn.
        val n = assertNotNull(bed.notices().singleOrNull { it.id == own }, "the paragraph stands alone: ${bed.notices().map { it.id }}")
        assertEquals(forgot, n.text.shown())
        assertEquals(IphoneTone.PLAIN, n.tone)
        assertEquals(listOf(own, late), bed.notices().map { it.id }, "first, before the error")
        assertEquals(1, bed.notices().count { forgot in it.text.shown() }, "said once")
        bed.b.crashes.none()
    }

    /** Attack: with a plain and an error notice, the paragraph under the error, or said twice. */
    @Test
    fun withAPlainAndAnErrorNoticeItJoinsThePlainOne() {
        val bed = Bed()
        bed.show(bed.screen(notice = FirstRunNotice.SIGNED_OUT_BY_SERVER, late = LateRecoveryResult.REFUSED, forgotWords = forgot))
        val said = bed.notices().filter { forgot in it.text.shown() }
        // Before this change: no notice says the paragraph (an empty list).
        assertEquals(listOf("firstRun.notice"), said.map { it.id }, "said once, in the plain notice")
        assertFalse(bed.notices().any { it.id == own }, "no row of its own")
        bed.b.crashes.none()
    }
}
