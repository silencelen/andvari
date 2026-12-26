package io.silencelen.andvari.app.trust

import android.content.Context
import android.content.ContextWrapper
import android.content.res.Resources
import android.graphics.drawable.Drawable
import android.os.Looper
import android.util.TypedValue
import android.view.View
import android.view.ViewGroup
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Surface
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.node.RootForTest
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.text.AnnotatedString
import com.silencelen.andvari.R
import io.silencelen.andvari.app.AndvariTheme
import io.silencelen.andvari.app.store.ROBOLECTRIC_SDK
import io.silencelen.andvari.core.app.AppPlatform
import io.silencelen.andvari.core.app.AppSnapshot
import io.silencelen.andvari.core.app.content.FakeVaultContent
import io.silencelen.andvari.core.app.content.VaultContent
import io.silencelen.andvari.core.app.fake.FakeAppApi
import io.silencelen.andvari.core.app.fake.FakeScene
import io.silencelen.andvari.core.app.fake.FakeScenes
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.io.File
import java.time.Duration
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

/**
 * Two-step sign-in's Turn on, pressed in Settings, whose call is still out when the person goes Back to the vault, opens
 * a new item's editor and types into it. When the call then answers with the set-up's confirm step, the person's
 * typing is not dropped unasked: either the editor is still drawn holding what was typed, or the editor's own leave
 * question is drawn first. Keep editing keeps the typing and the editor's files, and Settings does not open later on its
 * own; Leave ends the editor and opens Settings. An answer that lands while the question already stands for another road
 * (a forget) leaves that road held and the page where it is. With no editor, or an editor that holds no work, the answer
 * opens Settings at once, as before.
 *
 * The new item's editor is opened through the screen images' seam ([FirstVaultView], a new login), not by pressing Add,
 * then Login: opening the editor through the seam is fine, because the Add menu is not what these tests prove. The seam
 * applies once each time the vault's page is composed anew. Each test starts on Settings, where the vault's page is not
 * composed, so the editor opens as Back returns to the vault, while the call is still out: the person went back to the
 * vault and opened a new item's editor. It never opens again while the vault's page stays (Keep editing, Save, the later
 * snapshots). The test with no editor does not provide the seam.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [ROBOLECTRIC_SDK], qualifiers = "w360dp-h3000dp")
class TwoStepAnswerOverEditorTest {
    private val twoStepTitle = UiText.ph(Placeholder.TWO_STEP_TITLE).shown().trim()
    private val passwordLabel = UiText.ph(Placeholder.PASSWORD_FIELD).shown()
    private val turnOn = UiText.ph(Placeholder.TURN_ON).shown().trim()
    private val add = UiText.ph(Placeholder.ITEM_ADD).shown().trim()
    private val nameLabel = UiText.ph(Placeholder.ITEM_NAME).shown()
    private val save = UiText.ph(Placeholder.ITEM_SAVE).shown().trim()
    private val question = UiText.ph(Placeholder.ITEM_DISCARD_TITLE).shown().trim()
    private val leave = UiText.ph(Placeholder.ITEM_DISCARD).shown().trim()
    private val keepEditing = UiText.ph(Placeholder.ITEM_KEEP_EDITING).shown().trim()
    private val typed = "Rowan's new login"
    private val fileName = "lease.txt"

    private val drawn = mutableListOf<PageMoveShell>()

    @After
    fun closeTheWindows() = drawn.forEach { it.close() }

    /** Settings with its two-step card open; the vault's page opens on a new item's editor when [newItemEditor]. */
    private fun settingsWithTwoStepOpen(newItemEditor: Boolean): PageMoveShell =
        PageMoveShell(SignedInPage.SETTINGS, twoStepOpen = true, newItemEditor = newItemEditor).also { s ->
            drawn += s
            assertNotNull(s.api.snapshot.account?.twoStep, "the bed: the two-step card is open")
            assertTrue(s.shows(twoStepTitle), "the bed: Settings is drawn with its two-step card: ${s.lines()}")
            assertFalse(s.shows(add) || s.shows(save), "the bed: the vault's page is not drawn under Settings: ${s.lines()}")
        }

    /** Turn on, pressed through the card's own button with the master password typed: its call is held, as a slow server holds it. */
    private fun turnOnHeld(s: PageMoveShell) {
        assertTrue(s.type(passwordLabel, FakeScenes.PASSWORD, after = twoStepTitle), "the bed: the master password is typed into the two-step card")
        s.api.script.holdNext()
        assertTrue(s.press(turnOn, after = twoStepTitle), "the bed: the two-step card's Turn on takes the press")
        assertTrue(s.api.script.holding, "the bed: the Turn on call is held")
        assertNull(s.api.snapshot.account?.twoStep?.enrolment, "the bed: no enrolment yet while the call is held")
        s.back()
        if (s.newItemEditor) {
            // The vault's page is composed anew as Back returns to it, and the seam opens the new item's editor there, in
            // place of the list (so Add is not drawn).
            assertTrue(
                s.shows(save) && !s.shows(twoStepTitle),
                "the bed: Back returned to the vault's page, the new item's editor open on it: ${s.lines()}",
            )
        } else {
            assertTrue(s.shows(add), "the bed: Back returned to the vault's page: ${s.lines()}")
        }
    }

    /** The new item's editor (a login) on the vault's page, typed into when [typing], while the call is still out. */
    private fun newLogin(s: PageMoveShell, typing: Boolean) {
        // Opened through the seam as Back returned to the vault, not by pressing Add, then Login: the Add menu is not what
        // these tests prove.
        assertTrue(s.newItemEditor, "the bed: the shell opens the vault's page on a new item's editor")
        assertTrue(s.shows(save), "the bed: the new item's editor is drawn: ${s.lines()}")
        if (typing) {
            assertTrue(s.type(nameLabel, typed), "the bed: the editor's Name is typed into")
            assertEquals(typed, s.typedIn(nameLabel), "the bed: the editor is drawn with what was typed")
        }
        assertTrue(s.api.script.holding, "the bed: the Turn on call is still held while the editor is open")
    }

    /** The call answers: the set-up's confirm step stands in the snapshot, and the shell was composed with it. */
    private fun answer(s: PageMoveShell) {
        s.act { s.api.script.releaseHold() }
        assertFalse(s.api.script.holding, "the bed: the Turn on call answered")
        assertNotNull(s.api.snapshot.account?.twoStep?.enrolment, "the bed: the enrolment stands in the snapshot")
        // The drawing took the answer in, so what follows reads a screen drawn after the answer, not one left from before it.
        assertNotNull(s.composedWith?.account?.twoStep?.enrolment, "the bed: the shell was composed with the enrolment's snapshot")
        assertTrue(s.lines().isNotEmpty(), "the bed: the screen is drawn after the answer")
    }

    private fun PageMoveShell.addedFiles(): List<String>? = content.state.attachmentDraft?.added?.map { it.name }

    @Test
    fun theTurnOnAnswerLandingOverATypedNewItemKeepsTheEditorOrAsksItsLeaveQuestion() {
        val s = settingsWithTwoStepOpen(newItemEditor = true)
        turnOnHeld(s)
        newLogin(s, typing = true)
        answer(s)

        val editorKept = s.shows(save) && s.typedIn(nameLabel) == typed
        val askedFirst = s.shows(question) && s.shows(leave)
        assertTrue(
            editorKept || askedFirst,
            "the answer over an editor holding typing keeps the editor with the typing, or asks the editor's leave question first; " +
                "drawn instead (Settings' two-step card on show: ${s.shows(twoStepTitle)}): ${s.lines()}",
        )
    }

    @Test
    fun keepEditingKeepsTheTypingAndTheFilesAndSettingsDoesNotOpenLaterOnItsOwn() {
        val s = settingsWithTwoStepOpen(newItemEditor = true)
        turnOnHeld(s)
        newLogin(s, typing = true)
        s.act { runBlocking { s.content.addAttachment(fileName, "the lease".encodeToByteArray()) } }
        assertEquals(listOf(fileName), s.addedFiles(), "the bed: a file is added in the editor before the answer")
        answer(s)

        assertTrue(s.shows(question) && s.shows(leave), "the editor's own leave question is drawn: ${s.lines()}")
        assertTrue(s.press(keepEditing), "the question offers Keep editing")
        assertFalse(s.shows(question), "Keep editing closes the question: ${s.lines()}")
        assertTrue(s.shows(save), "the editor is still drawn: ${s.lines()}")
        assertEquals(typed, s.typedIn(nameLabel), "with what was typed")
        assertEquals(listOf(fileName), s.addedFiles(), "and with its file")
        assertFalse(s.shows(twoStepTitle), "Settings is not opened: ${s.lines()}")

        // Later snapshots, with the enrolment still standing: nothing moves the page, and nothing asks again.
        repeat(2) { s.act { s.api.script.changed() } }
        assertNotNull(s.api.snapshot.account?.twoStep?.enrolment, "the bed: the enrolment still stands")
        assertFalse(s.shows(twoStepTitle), "Settings does not open at a later snapshot: ${s.lines()}")
        assertFalse(s.shows(question), "nor is the question asked again: ${s.lines()}")
        assertEquals(typed, s.typedIn(nameLabel), "the typing stays")

        // The editor ends by its own Save: the vault's page follows, and Settings still does not open on its own.
        assertTrue(s.press(save), "the bed: the editor's Save takes the press")
        s.act { }
        assertTrue(s.shows(add), "the bed: the editor ended by its own Save: ${s.lines()}")
        repeat(2) { s.act { s.api.script.changed() } }
        assertFalse(s.shows(twoStepTitle), "Settings does not open after the editor ended: ${s.lines()}")
        assertTrue(s.shows(add), "the vault's page stays: ${s.lines()}")
    }

    @Test
    fun leaveEndsTheEditorAndOpensSettings() {
        val s = settingsWithTwoStepOpen(newItemEditor = true)
        turnOnHeld(s)
        newLogin(s, typing = true)
        s.act { runBlocking { s.content.addAttachment(fileName, "the lease".encodeToByteArray()) } }
        assertEquals(listOf(fileName), s.addedFiles(), "the bed: a file is added in the editor before the answer")
        answer(s)

        assertTrue(s.shows(question) && s.shows(leave), "the editor's own leave question is drawn: ${s.lines()}")
        assertTrue(s.press(leave), "the question offers Leave")
        s.act { }
        assertTrue(s.shows(twoStepTitle), "Leave: Settings is drawn: ${s.lines()}")
        assertFalse(s.shows(question), "the question is gone: ${s.lines()}")
        assertNull(s.content.state.attachmentDraft, "the editor ended: its files were given up")
        assertNull(s.m.leaveAsked.value, "nothing waits behind the question any more")
    }

    @Test
    fun theAnswerLandingWhileAForgetWaitsBehindTheQuestionLeavesThatForgetHeld() {
        val s = settingsWithTwoStepOpen(newItemEditor = true)
        turnOnHeld(s)
        newLogin(s, typing = true)
        // "Forget this server", confirmed from the server's card while the editor holds typing: it waits behind the question.
        var notConfirmed = 0
        val shown = assertNotNull(s.api.snapshot.instance, "the bed: the server's card")
        s.act { s.m.forgetServerRoad(shown, s.api.instance.forgetServerCheck(shown)?.takeIf { it.needsConfirmation }) { notConfirmed++ } }
        val forget = assertNotNull(s.m.leaveAsked.value, "the bed: the Forget waits behind the editor's question")
        assertTrue(s.shows(question) && s.shows(leave), "the bed: the editor's own leave question is drawn: ${s.lines()}")
        assertNotNull(s.api.snapshot.account, "the bed: still signed in while the Forget waits")
        answer(s)

        assertSame(forget, s.m.leaveAsked.value, "the answer neither replaces nor drops the Forget held behind the question")
        assertFalse(s.shows(twoStepTitle), "nor moves the page on its own: ${s.lines()}")
        assertTrue(s.shows(question) && s.shows(leave), "the question still stands: ${s.lines()}")
        assertTrue(s.press(leave), "the question offers Leave")
        s.act { }
        assertNull(s.api.snapshot.account, "Leave: the held Forget ran, and the session ended with it")
        assertEquals(0, notConfirmed, "the Forget was not refused")
    }

    @Test
    fun theAnswerOverAnEditorHoldingNoWorkOpensSettingsAtOnce() {
        val s = settingsWithTwoStepOpen(newItemEditor = true)
        turnOnHeld(s)
        newLogin(s, typing = false)
        answer(s)
        assertTrue(s.shows(twoStepTitle), "nothing to lose: Settings opens at once: ${s.lines()}")
        assertFalse(s.shows(question), "with no question: ${s.lines()}")
    }

    @Test
    fun theAnswerWithNoEditorOpenOpensSettingsAtOnce() {
        val s = settingsWithTwoStepOpen(newItemEditor = false)
        turnOnHeld(s)
        answer(s)
        assertTrue(s.shows(twoStepTitle), "no editor: Settings opens at once: ${s.lines()}")
        assertFalse(s.shows(question), "with no question: ${s.lines()}")
    }
}

/**
 * The signed-in shell ([AccountShell]) over the fake's open vault, a login "Bank" seeded in it ([bank]), drawn in a
 * phone's activity opened on [firstPage] ([LocalFirstPage]; null: the vault), with the two-step card open when
 * [twoStepOpen], as the app draws it. When [newItemEditor], the vault's page opens on a new login's editor through the
 * screen images' seam ([LocalFirstVaultView]): VaultItemsSection reads the seam only for the first values of the state it
 * remembers for the vault's opening, so once each time the vault's page enters the composition (as it is first drawn, or
 * as a page of the shell returns to it), never at a later composition of a vault's page that stays. Read as a screen
 * reader reads it (the windows over the page included), and pressed and typed into through each node's own actions.
 * Every press, typing, Back and model call runs the main thread's frames after it. [composedWith] is the last snapshot
 * the shell was composed with. The words are the library-words stand-in's, with the build's passkey switch
 * ([PasskeysSwitchWords]).
 */
internal class PageMoveShell(firstPage: SignedInPage?, twoStepOpen: Boolean, val newItemEditor: Boolean) {
    val api: FakeAppApi = FakeScenes.onPlatform(AppPlatform.ANDROID, FakeScene.VAULTS)
    val m = TrustModel(api, CoroutineScope(Dispatchers.Unconfined), BuildConstants.JOIN_BASE, { 0L })
    val bank: String
    var composedWith: AppSnapshot? = null
        private set

    // Read before anything is drawn: Settings' passkeys card reads the switch as it is composed.
    private val passkeysSwitch: Boolean = buildPasskeysSwitch()
    private val controller = Robolectric.buildActivity(WordsActivity::class.java).setup()
    private val activity: WordsActivity = controller.get()
    private val zwsp: String = Char(0x200B).toString()

    init {
        m.onSnapshot(api.snapshot)
        bank = assertNotNull(api.fakeContent, "the bed: the vault's content")
            .seedLogin(FakeVaultContent.PERSONAL_VAULT_ID, "Bank", "rowan-k", "k7-held-word", "")
        m.onSnapshot(api.snapshot)
        if (twoStepOpen) m.run({ settings.openTwoStep() })
        m.onSnapshot(api.snapshot)
        // A new item's editor (no item to edit) where the test asks for one; null, the seam's own default, where it does not.
        val first = if (newItemEditor) FirstVaultView(editKind = "login", editItem = null) else null
        activity.setContent {
            CompositionLocalProvider(
                LocalContext provides PasskeysSwitchWords(EditorGenerateRig.LibraryWordsStandIn(activity), passkeysSwitch),
                LocalFirstPage provides firstPage,
                LocalFirstVaultView provides first,
            ) {
                AndvariTheme {
                    Surface(Modifier.fillMaxSize()) {
                        val s by m.snapshots.collectAsState()
                        LaunchedEffect(s) { m.onSnapshot(s) }
                        SideEffect { composedWith = s }
                        s.account?.let { AccountShell(m, s, it) }
                    }
                }
            }
        }
        settle()
    }

    /** The open vault's content, as the screens are handed it. */
    val content: VaultContent get() = assertNotNull(m.content.value, "the bed: the vault's content is handed to the screens")

    /** Anything the model or the fake is told, then the frames after it. */
    fun act(block: () -> Unit) {
        block()
        m.onSnapshot(api.snapshot)
        settle()
    }

    /** The system Back, as the phone's back gesture sends it. */
    fun back() {
        activity.onBackPressedDispatcher.onBackPressed()
        settle()
    }

    fun close() {
        controller.pause().stop().destroy()
        shadowOf(Looper.getMainLooper()).idle()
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

    private fun nodes(): List<SemanticsNode> {
        val windows = runCatching {
            val global = Class.forName("android.view.WindowManagerGlobal").getMethod("getInstance").invoke(null)
            val views = global.javaClass.getDeclaredField("mViews").apply { isAccessible = true }.get(global) as List<*>
            views.filterIsInstance<View>().filter { ofThisActivity(it.context) }
        }.getOrDefault(emptyList())
        return (listOf(activity.window.decorView) + windows).distinct().flatMap { roots(it) }.distinct()
            .flatMap { walk(it.semanticsOwner.unmergedRootSemanticsNode) }
    }

    /** The nodes drawn after the first one that draws [anchor], in reading order; all of them when [anchor] is null. */
    private fun from(anchor: String?): List<SemanticsNode> {
        val all = nodes()
        if (anchor == null) return all
        val at = all.indexOfFirst { textOf(it) == asDrawn(anchor) }
        return if (at < 0) emptyList() else all.drop(at + 1)
    }

    private fun textOf(n: SemanticsNode): String? =
        n.config.getOrNull(SemanticsProperties.Text).orEmpty().joinToString(" ") { it.text }.replace(zwsp, "").trim().takeIf { it.isNotEmpty() }

    private fun describes(n: SemanticsNode, description: String): Boolean =
        n.config.getOrNull(SemanticsProperties.ContentDescription).orEmpty().any { asDrawn(it) == asDrawn(description) }

    private fun asDrawn(text: String): String = text.replace(zwsp, "").trim()

    /** The texts drawn now (each trimmed), the windows over the page included. */
    fun lines(): List<String> = nodes().mapNotNull { textOf(it) }

    /** Whether [text] is drawn now. */
    fun shows(text: String): Boolean = asDrawn(text) in lines()

    /** Whether something drawn now is described as [description] (an icon's words), the windows over the page included. */
    fun showsDescribed(description: String): Boolean = nodes().any { describes(it, description) }

    private fun clickable(from: SemanticsNode?): SemanticsNode? {
        var n = from
        while (n != null) {
            if (n.config.getOrNull(SemanticsActions.OnClick) != null) return n
            n = n.parent
        }
        return null
    }

    private fun click(node: SemanticsNode?): Boolean {
        val action = clickable(node)?.config?.getOrNull(SemanticsActions.OnClick)?.action ?: return false
        return action().also { settle() }
    }

    /**
     * Presses what draws [text] (its nearest node that takes a click), the first drawn after [after], or the last one
     * drawn when [last] (a menu's window is read after the page); false when nothing does.
     */
    fun press(text: String, after: String? = null, last: Boolean = false): Boolean {
        val hits = from(after).filter { textOf(it) == asDrawn(text) }
        return click(if (last) hits.lastOrNull() else hits.firstOrNull())
    }

    /** Presses the first thing described as [description] (an icon's words); false when nothing is. */
    fun pressDescribed(description: String): Boolean = click(nodes().firstOrNull { describes(it, description) })

    /** Types [value] into the field labelled [label], the first drawn after [after], through its own text action. */
    fun type(label: String, value: String, after: String? = null): Boolean {
        var n: SemanticsNode? = from(after).firstOrNull { textOf(it) == asDrawn(label) }
        while (n != null) {
            val set = n.config.getOrNull(SemanticsActions.SetText)?.action
            if (set != null) return set(AnnotatedString(value)).also { settle() }
            n = n.parent
        }
        return false
    }

    /** What the field labelled [label] holds now; null when no field is labelled so. */
    fun typedIn(label: String): String? {
        var n: SemanticsNode? = nodes().firstOrNull { textOf(it) == asDrawn(label) }
        while (n != null) {
            n.config.getOrNull(SemanticsProperties.EditableText)?.let { return it.text }
            n = n.parent
        }
        return null
    }

    /**
     * The library-words stand-in ([EditorGenerateRig.LibraryWordsStandIn], unchanged) with one read more: the build's
     * passkey switch. The build writes that switch as a resource value of its own, build.gradle.kts :321
     * `resValue("bool", "passkeys_switch", PASSKEYS_ENABLED.toString())`, the value defined at :239. This module's unit
     * tests carry no compiled resources, so Settings' passkeys card ([passkeysSwitchOn]) finds no such resource, and
     * [Resources.getBoolean] does not go through the stand-in's own [Resources.getValue]. So [Resources.getBoolean] is
     * answered here for `R.bool.passkeys_switch` only: the compiled value where there is one, else [switchOn], read from
     * the build file's definition ([buildPasskeysSwitch]). Any other boolean is read through the stand-in, untouched: a
     * missing one still throws its NotFoundException. The texts, values and drawables the stand-in answers are read
     * through it as before; every other read uses the same assets, as the stand-in's own does.
     */
    private class PasskeysSwitchWords(private val standIn: Context, private val switchOn: Boolean) : ContextWrapper(standIn) {
        @Suppress("DEPRECATION")
        private val words = object : Resources(standIn.resources.assets, standIn.resources.displayMetrics, standIn.resources.configuration) {
            override fun getBoolean(id: Int): Boolean {
                if (id != R.bool.passkeys_switch) return standIn.resources.getBoolean(id)
                return try { standIn.resources.getBoolean(id) } catch (_: NotFoundException) { switchOn }
            }

            override fun getText(id: Int): CharSequence = standIn.resources.getText(id)
            override fun getString(id: Int): String = standIn.resources.getString(id)
            override fun getValue(id: Int, outValue: TypedValue, resolveRefs: Boolean) = standIn.resources.getValue(id, outValue, resolveRefs)
            override fun getDrawable(id: Int, theme: Resources.Theme?): Drawable = standIn.resources.getDrawable(id, theme)
        }

        override fun getResources(): Resources = words
    }

    private companion object {
        /**
         * The build's passkey switch as the build file defines it: `val PASSKEYS_ENABLED = ...` (build.gradle.kts :239),
         * written into every build by `resValue("bool", "passkeys_switch", PASSKEYS_ENABLED.toString())` (:321); the
         * closed-test bundle writes "true" again (:396). The file is read from app-android, where this module's tests run,
         * as ReleaseMinifyBuildFileTest reads it. Every build has the same value, so only that one value has a road here:
         * no test draws the switch the other way. The bed fails when the definition is not found, or when any build would
         * write the switch with another value.
         */
        fun buildPasskeysSwitch(): Boolean {
            val buildFile = File("build.gradle.kts")
            assertTrue(buildFile.isFile, "the bed: the build file is read from app-android, where the tests run: ${buildFile.absolutePath}")
            val build = buildFile.readText()
            val defined = Regex("""(?m)^val\s+PASSKEYS_ENABLED\s*=\s*(true|false)\s*$""").findAll(build).map { it.groupValues[1] }.toList()
            assertEquals(1, defined.size, "the bed: the build file defines PASSKEYS_ENABLED once, as true or false: $defined")
            val value = defined.single()
            val written = Regex("""(?m)^\s*resValue\(\s*"bool"\s*,\s*"passkeys_switch"\s*,\s*(.+?)\s*\)\s*$""").findAll(build).map { it.groupValues[1] }.toList()
            assertTrue("PASSKEYS_ENABLED.toString()" in written, "the bed: the build writes PASSKEYS_ENABLED as passkeys_switch: $written")
            assertTrue(
                written.all { (if (it == "PASSKEYS_ENABLED.toString()") value else it.removeSurrounding("\"")) == value },
                "the bed: every build writes passkeys_switch as PASSKEYS_ENABLED ($value): $written",
            )
            return value.toBooleanStrict()
        }
    }
}
