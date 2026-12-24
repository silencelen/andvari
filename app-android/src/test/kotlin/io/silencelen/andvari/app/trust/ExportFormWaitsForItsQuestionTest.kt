package io.silencelen.andvari.app.trust

import android.os.Looper
import android.provider.Settings
import android.view.View
import android.view.ViewGroup
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Surface
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.node.RootForTest
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import io.silencelen.andvari.app.AndvariTheme
import io.silencelen.andvari.app.ComposeLiveness
import io.silencelen.andvari.app.store.ROBOLECTRIC_SDK
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.time.Duration
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * On the phone the question before an export and the export's form are two dialogs, and the form's opens after the
 * question's, once the export's sync is over. On show together, the form would lie over the question, and nobody could
 * answer it. So the form waits for the answer: the question stands alone, a yes brings the form, and a no closes the
 * export and brings none. Drawn over the shared code's REAL engine ([ExportUnderItsYesBed]) in a phone's activity, on
 * each of the two pages that draw the form: the vault's own, and Settings' "Vault backup".
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [ROBOLECTRIC_SDK], qualifiers = "w360dp-h3000dp")
class ExportFormWaitsForItsQuestionTest {
    private enum class Page { VAULT, SETTINGS }

    private val question = UiText.ph(Placeholder.ASK_TITLE_EXPORT).shown()

    /** The form's own press, which no other screen has. */
    private val formsPress = UiText.ph(Placeholder.EXPORT_CHOOSE_PLACE).shown()

    /** [phone]'s open vault drawn on [page], with the question's dialog after the page, in the order the app draws them. */
    private class Drawn(phone: ExportUnderItsYesBed, page: Page) {
        private val controller = Robolectric.buildActivity(WordsActivity::class.java).setup()
        private val activity: WordsActivity = controller.get()
        private val zwsp: String = Char(0x200B).toString()

        init {
            val m = phone.m
            activity.setContent {
                CompositionLocalProvider(LocalContext provides EditorGenerateRig.LibraryWordsStandIn(activity)) {
                    AndvariTheme {
                        Surface(Modifier.fillMaxSize()) {
                            val s by m.snapshots.collectAsState()
                            LaunchedEffect(s) { m.onSnapshot(s) }
                            when (page) {
                                Page.VAULT -> VaultItemsSection(m, header = {}) {}
                                Page.SETTINGS -> Column { VaultBackupSection(m) }
                            }
                            AskAgainDialog(m, s)
                        }
                    }
                }
            }
            settle()
        }

        /** Runs the main thread's frames for about two seconds. */
        fun settle() = repeat(120) { shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(16)) }

        private fun ofThisActivity(c: android.content.Context?): Boolean {
            var at = c
            while (at != null) {
                if (at === activity) return true
                at = (at as? android.content.ContextWrapper)?.baseContext
            }
            return false
        }

        private fun roots(v: View): List<RootForTest> = buildList {
            if (v is RootForTest) add(v)
            if (v is ViewGroup) for (i in 0 until v.childCount) addAll(roots(v.getChildAt(i)))
        }

        private fun walk(n: SemanticsNode): List<SemanticsNode> = listOf(n) + n.children.flatMap { walk(it) }

        /** The texts drawn in each window now (each trimmed): the page's first, then each dialog's in the order they came, so the one on top is last. */
        fun windows(): List<List<String>> {
            val global = Class.forName("android.view.WindowManagerGlobal").getMethod("getInstance").invoke(null)
            val views = global.javaClass.getDeclaredField("mViews").apply { isAccessible = true }.get(global) as List<*>
            val mine = views.filterIsInstance<View>().filter { ofThisActivity(it.context) }
            return (listOf(activity.window.decorView) + mine).distinct().map { window ->
                roots(window).flatMap { walk(it.semanticsOwner.unmergedRootSemanticsNode) }.mapNotNull { n ->
                    n.config.getOrNull(SemanticsProperties.Text).orEmpty().joinToString(" ") { it.text }.replace(zwsp, "").trim().takeIf { it.isNotEmpty() }
                }
            }
        }

        fun close() {
            controller.pause().stop().destroy()
            shadowOf(Looper.getMainLooper()).idle()
        }
    }

    private val phones = ArrayList<ExportUnderItsYesBed>()
    private val drawn = ArrayList<Drawn>()

    @Before
    fun rearm() {
        ComposeLiveness.rearm()
        ComposeLiveness.assertNoDialogShowing("before the test")
        // The phone's own "Remove animations": the vault's bar draws an endless one while a sync runs, and the main
        // thread, run here until no frame is due, would draw it for ever.
        Settings.Global.putFloat(RuntimeEnvironment.getApplication().contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 0f)
    }

    @After
    fun closeAll() {
        drawn.forEach { it.close() }
        phones.forEach { it.close() }
    }

    private fun Drawn.assertShown(asks: Boolean, form: Boolean, what: String) {
        settle()
        val now = windows()
        if (asks) assertTrue(question in now.last(), "$what: the question lies on top: $now")
        else assertFalse(question in now.flatten(), "$what: the question is gone: $now")
        if (form) assertTrue(formsPress in now.last(), "$what: the export's form lies on top: $now")
        else assertFalse(formsPress in now.flatten(), "$what: the export's form is not on show: $now")
        ComposeLiveness.assertLive(what)
    }

    /** [page] drawn over an open vault, and the backup's export pressed: its question is on show, its sync still runs. */
    private fun pressed(page: Page): Triple<ExportUnderItsYesBed, Drawn, ExportUnderItsYesBed.Opening> {
        val phone = ExportUnderItsYesBed().also { phones += it }
        val d = Drawn(phone, page).also { drawn += it }
        d.assertShown(asks = false, form = false, "bed: before the export")
        val opening = phone.startBackupExport()
        d.assertShown(asks = true, form = false, "bed: the export pressed, its sync still running")
        return Triple(phone, d, opening)
    }

    private fun theQuestionAloneThenTheForm(page: Page) {
        val (phone, d, opening) = pressed(page)
        opening.end()
        d.assertShown(asks = true, form = false, "the sync over")
        phone.answerYes()
        d.assertShown(asks = false, form = true, "the question answered yes")
    }

    private fun aNoLeavesNeither(page: Page) {
        val (phone, d, opening) = pressed(page)
        opening.end()
        d.settle()
        phone.answerNo()
        d.assertShown(asks = false, form = false, "the question answered no")
        assertNull(phone.c.state.exporting, "the export is closed")
    }

    private fun aNoDuringTheSyncBringsNoForm(page: Page) {
        val (phone, d, opening) = pressed(page)
        phone.answerNo()
        opening.end()
        d.assertShown(asks = false, form = false, "the question answered no, then the sync over")
        assertNull(phone.c.state.exporting, "no export opens after the no")
    }

    @Test
    fun onTheVaultsPage_theQuestionStandsAlone_andAYesBringsTheForm() = theQuestionAloneThenTheForm(Page.VAULT)

    @Test
    fun onTheVaultsPage_aNoClosesTheExport_andNoFormComes() = aNoLeavesNeither(Page.VAULT)

    @Test
    fun onTheVaultsPage_aNoWhileTheExportStillOpens_bringsNoForm() = aNoDuringTheSyncBringsNoForm(Page.VAULT)

    @Test
    fun inSettings_theQuestionStandsAlone_andAYesBringsTheForm() = theQuestionAloneThenTheForm(Page.SETTINGS)

    @Test
    fun inSettings_aNoClosesTheExport_andNoFormComes() = aNoLeavesNeither(Page.SETTINGS)

    @Test
    fun inSettings_aNoWhileTheExportStillOpens_bringsNoForm() = aNoDuringTheSyncBringsNoForm(Page.SETTINGS)
}
