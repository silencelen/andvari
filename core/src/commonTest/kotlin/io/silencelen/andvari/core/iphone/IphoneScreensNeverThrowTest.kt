package io.silencelen.andvari.core.iphone

import io.silencelen.andvari.core.app.fake.FakeScene
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Reading the screen on show ([IphoneScreens.rows]) and a gallery page ([IphoneScreens.gallery]) never throws: a build
 * that throws gives a list of one line under the screen's key, the fault is said above the screen once while the build
 * keeps throwing, and the next read builds anew.
 */
class IphoneScreensNeverThrowTest {
    /** A watcher whose screen and gallery page are built by [build], which throws while [throwing]. */
    private class Bed {
        val crashes = Crashes()
        val api = fake(FakeScene.FIRST_RUN)
        val m = model(api, crashes)
        val parts = ArrayList<IphoneScreenPart>()
        var throwing = false
        var readsOwnList = false
        var pressed = 0
        val screens = IphoneScreens(
            m,
            crashes.scope,
            { parts += it },
            screenOf = { f, _, place, _, _, _ -> f.list(IphoneScreenRows.keyOf(place), false, false, false) { build(f, IphoneScreenRows.keyOf(place)) } },
            galleryOf = { f -> { _ -> f.list(GALLERY_KEY, false, false, false) { build(f, GALLERY_KEY) } } },
        )

        /** The key of the screen on show. */
        val key: String get() = IphoneScreenRows.keyOf(m.placeOf(m.snapshots.value))

        fun build(f: IphoneForm, key: String): List<IphoneRow> {
            if (readsOwnList) f.list(key, false, false, false) { emptyList() }
            if (throwing) throw IllegalArgumentException("the build failed")
            return listOf(f.press("p", IphoneText.Plain("p"), null, IphonePressStyle.MAIN, true, false, emptyList()) { _, r -> pressed++; r.done() })
        }

        fun tapOf(l: IphoneRowList): IphoneTap = assertIs<IphoneRow.Press>(l.rows.single { it.id == "p" }).tap
    }

    /** [l] is the one line of a screen that could not be drawn, under [key], and offers nothing to tap. */
    private fun assertFailed(l: IphoneRowList, key: String) {
        assertEquals(key, l.screenKey)
        val line = assertIs<IphoneRow.Line>(l.rows.single(), "one line and nothing else")
        assertEquals(IphonePlaceholder.SCREEN_DRAW_FAILED, assertIs<IphoneText.Ph>(line.text).placeholder)
        assertTrue(line.id.endsWith(key), line.id)
    }

    @Test
    fun aScreenWhoseBuildThrowsReadsAsOneLineUnderItsKeyAndTheFaultIsSaid() {
        val b = Bed()
        b.throwing = true
        assertNull(b.m.wentWrong.value)
        assertFailed(b.screens.rows, b.key)
        assertNotNull(b.m.wentWrong.value, "said above the screen as a fault")
        b.crashes.none()
    }

    @Test
    fun aGalleryPageWhoseBuildThrowsReadsAsOneLineUnderItsKeyAndTheFaultIsSaid() {
        val b = Bed()
        b.throwing = true
        assertFailed(b.screens.gallery(0), GALLERY_KEY)
        assertNotNull(b.m.wentWrong.value, "said above the screen as a fault")
        b.crashes.none()
    }

    @Test
    fun aBuildThatThrowsAtEveryReadIsToldOnceNotOncePerRead() {
        val b = Bed()
        b.throwing = true
        // Fifty reads, the line above the screen put away after each: a fault said again at each read would be a
        // change at each read, and each change makes Swift read again.
        repeat(50) {
            assertFailed(b.screens.rows, b.key)
            b.m.dismissWentWrong()
        }
        assertEquals(listOf(IphoneScreenPart.WENT_WRONG, IphoneScreenPart.WENT_WRONG), b.parts, "said once and put away once")
        repeat(50) { assertFailed(b.screens.gallery(0), GALLERY_KEY) }
        assertEquals(3, b.parts.size, "the gallery's form says its own fault once")
        b.crashes.none()
    }

    @Test
    fun aBuildThatThrowsOnceThenBuildsShowsTheScreenAndItsTapActs() {
        val b = Bed()
        b.throwing = true
        assertFailed(b.screens.rows, b.key)
        b.throwing = false
        val l = b.screens.rows
        assertEquals(b.key, l.screenKey)
        b.tapOf(l).press(emptyMap())
        assertEquals(1, b.pressed, "the tap acts")
        // A build that throws again after one that built is said again.
        b.m.dismissWentWrong()
        b.throwing = true
        assertFailed(b.screens.rows, b.key)
        assertNotNull(b.m.wentWrong.value, "said again")
        b.crashes.none()
    }

    @Test
    fun aBuildThatReadsItsOwnFormsListReadsAsOneLine() {
        val b = Bed()
        b.readsOwnList = true
        assertFailed(b.screens.rows, b.key)
        assertNotNull(b.m.wentWrong.value, "said above the screen as a fault")
        assertFailed(b.screens.gallery(0), GALLERY_KEY)
        b.readsOwnList = false
        assertEquals(b.key, b.screens.rows.screenKey)
        assertEquals(listOf("p"), b.screens.rows.rows.map { it.id }, "the form builds again")
        b.crashes.none()
    }

    @Test
    fun aTapKeptFromTheReadBeforeDoesNothingWhileTheBuildThrows() {
        val b = Bed()
        val kept = b.tapOf(b.screens.rows)
        b.throwing = true
        assertFailed(b.screens.rows, b.key)
        val told = b.parts.size
        kept.press(emptyMap())
        kept.press(emptyMap())
        assertEquals(0, b.pressed, "nothing acts")
        assertEquals(told, b.parts.size, "and nothing more is told")
        b.crashes.none()
    }

    private companion object {
        const val GALLERY_KEY = "gallery:throws"
    }
}
