@file:OptIn(InternalComposeUiApi::class, ExperimentalComposeUiApi::class)

package io.silencelen.andvari.desktop.trust

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.InternalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.asComposeCanvas
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.platform.PlatformContext
import androidx.compose.ui.scene.CanvasLayersComposeScene
import androidx.compose.ui.scene.ComposeSceneContext
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsOwner
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getAllSemanticsNodes
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import io.silencelen.andvari.core.app.fake.FakeDesktopAppApi
import io.silencelen.andvari.core.app.fake.FakeScene
import io.silencelen.andvari.core.app.fake.FakeScenes
import io.silencelen.andvari.desktop.AndvariDesktopTheme
import io.silencelen.andvari.desktop.ThemeMode
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import org.jetbrains.skia.EncodedImageFormat
import org.jetbrains.skia.Surface as SkiaSurface
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The vault page's top bar: its words beside its icons when, and only when, every control's word fits on one line in
 * the bar beside the name at its natural width; otherwise the icons alone, each naming itself in a tooltip on hover.
 * All or nothing, the operator panel's included. Each label is heard once. While a sync runs the spinner keeps the
 * worded Sync now's slot, with no word, so nothing in the bar moves. Import's icon is the arrow coming in.
 */
class BarWordsTest {
    private val labels = listOf(
        Placeholder.IMPORT_PASSWORDS, Placeholder.SHARING, Placeholder.TRASH, Placeholder.HEALTH,
        Placeholder.SETTINGS, Placeholder.SYNC_NOW, Placeholder.LOCK,
    ).map { UiText.ph(it).shown() }
    private val operatorLabel = UiText.ph(Placeholder.OPERATOR_CONSOLE).shown()
    private val syncNow = UiText.ph(Placeholder.SYNC_NOW).shown()
    private val lock = UiText.ph(Placeholder.LOCK).shown()

    @Test
    fun aWideWindowDrawsEveryLabelBesideItsIconAndSaysEachOnce() = demo(1600, 1000) { w ->
        for (label in labels) {
            val c = assertNotNull(
                w.barControls().firstOrNull { label in it.words },
                "at 1600x1000 the bar draws the word $label beside its icon: bar words ${w.barWords()}, bar controls ${w.barControls().map { it.names }}",
            )
            val word = assertNotNull(w.barTextBounds(label), "the word $label is drawn in the bar")
            assertTrue(word.left >= c.bounds.left + ICON - 0.5f, "the word $label ($word) leaves its icon's room at the start of its control (${c.bounds})")
            assertEquals(1, c.names.count { it == label }, "the control drawing $label says it once: ${c.names}")
        }
        for (n in w.barNodes()) {
            val both = n.words.toSet().intersect(n.described.toSet())
            assertTrue(both.isEmpty(), "no node of the bar carries a label both as its word and as its description: $both at ${n.bounds}")
        }
    }

    @Test
    fun aNarrowWindowDrawsNoWordsAndEachIconNamesItselfInATooltipOnHover() = demo(900, 800) { w ->
        val drawn = labels.filter { w.barTextBounds(it) != null }
        assertTrue(drawn.isEmpty(), "at 900x800 the bar draws no word: $drawn")
        for (label in labels) {
            assertNotNull(w.barControls().firstOrNull { label in it.described }, "at 900x800 an icon of the bar is described $label: ${w.barControls().map { it.names }}")
        }
        for (label in labels) {
            val c = assertNotNull(w.barControls().firstOrNull { label in it.described })
            w.hover(c.bounds.center)
            assertTrue(w.waitFor(3_000) { label in w.overWords() }, "hovering the icon described $label shows a tooltip drawing $label: drawn over the window ${w.overWords()}")
            w.hoverAway()
        }
    }

    @Test
    fun atEveryWidthTheBarDrawsEveryWordOrNone() {
        printTheRoomTheWordsNeed()
        val drawnAt = ArrayList<Int>()
        for (width in 900..1600 step 20) demo(width, 1000) { w ->
            val drawn = labels.filter { w.barTextBounds(it) != null }
            println("$TAG window=$width bar=${w.barWidth()} name=${w.nameWidth()} words=${drawn.size}")
            assertTrue(drawn.isEmpty() || drawn.size == labels.size, "at ${width}x1000 the bar draws every word or none: $drawn")
            if (drawn.isNotEmpty()) drawnAt += width
        }
        assertTrue(drawnAt.isNotEmpty(), "some width in 900..1600 draws the words (1600 has the room): none did")
    }

    @Test
    fun anOperatorAccountAtAWideWindowDrawsAllEightLabels() {
        val api = FakeScenes.desktopAt(FakeScene.OPERATOR_CONSOLE)
        val m = TrustModel(api, CoroutineScope(Dispatchers.Unconfined), { 0L }).also { it.onSnapshot(api.snapshot) }
        val w = BarWordsWindow(1600, 1000, m)
        try {
            w.settleBar("the operator's bar") { names -> lock in names && operatorLabel in names }
            val all = labels + operatorLabel
            val drawn = all.filter { w.barTextBounds(it) != null }
            assertEquals(all, drawn, "at 1600x1000 the operator's bar draws all eight words: bar words ${w.barWords()}, bar controls ${w.barControls().map { it.names }}")
        } finally {
            w.close()
        }
    }

    @Test
    fun whileASyncRunsTheSpinnerHoldsSyncNowsSlotWithNoWordAndLockStaysPut() {
        val api = FakeDesktopAppApi().also { DemoVault.build(it) }
        val m = TrustModel(api, CoroutineScope(Dispatchers.Unconfined), { 0L }).also { it.onSnapshot(api.snapshot) }
        val w = BarWordsWindow(1600, 1000, m)
        try {
            w.settle("the vault list") { l -> "Amazon" in l && "Google" in l }
            val before = assertNotNull(w.barControls().firstOrNull { lock in it.names }, "$lock in the bar: ${w.barControls().map { it.names }}").bounds
            assertNotNull(
                w.barTextBounds(syncNow),
                "before the sync the wide bar draws the word $syncNow, so the spinner's slot is held against the worded button: bar words ${w.barWords()}",
            )
            assertNotNull(api.fakeContent, "the vault is open").holdSyncs(true)
            m.syncNow()
            w.settleBar("the spinner in the bar") { _ -> w.spinning() }
            assertNull(w.barTextBounds(syncNow), "while the sync runs no word $syncNow is drawn: bar words ${w.barWords()}")
            val after = assertNotNull(w.barControls().firstOrNull { lock in it.names }, "$lock in the bar while syncing: ${w.barControls().map { it.names }}").bounds
            assertEquals(before.left, after.left, 0.5f, "$lock's left edge stays put while the sync runs: $before then $after")
            assertEquals(before.right, after.right, 0.5f, "$lock's right edge stays put while the sync runs: $before then $after")
            assertEquals(before.top, after.top, 0.5f, "$lock's top stays put while the sync runs: $before then $after")
            assertEquals(before.bottom, after.bottom, 0.5f, "$lock's bottom stays put while the sync runs: $before then $after")
        } finally {
            w.close()
        }
    }

    @Test
    fun importsIconIsTheArrowComingIn() {
        val src = File("src/main/kotlin/io/silencelen/andvari/desktop/trust/AccountScreens.kt").readText()
        val importLines = src.lines().filter { "Placeholder.IMPORT_PASSWORDS" in it }.map { it.trim() }
        assertTrue(importLines.any { "Icons.Default.FileDownload" in it }, "Import's control in the bar names Icons.Default.FileDownload: $importLines")
        assertFalse("Icons.Default.FileUpload" in src, "AccountScreens.kt no longer names Icons.Default.FileUpload: $importLines")
    }

    /**
     * Pictures to look at, no assertions of their own: the whole window in the light and the dark theme, saved to
     * build/desktop-screens/bar-words/<light|dark>-<what>-<w>x<h>.png. A normal account at 1020 and 1040 wide, the
     * operator's at 1180 and 1200 (around its cut) and at 1600 (all eight words), a sync held running at 1600 (the
     * spinner in Sync now's place), and at 900 the pointer resting on Import's icon until its tooltip is drawn.
     */
    @Test
    fun picturesOfTheBarAroundItsCutsWhileSyncingAndWithATooltipInBothThemes() {
        val dir = File("build/desktop-screens/bar-words")
        val importLabel = UiText.ph(Placeholder.IMPORT_PASSWORDS).shown()
        for (theme in listOf(ThemeMode.Light, ThemeMode.Dark)) {
            val name = if (theme == ThemeMode.Dark) "dark" else "light"
            for (wd in listOf(1020, 1040)) demo(wd, 800, theme) { w -> w.savePng(File(dir, "$name-normal-${wd}x800.png")) }
            for ((wd, ht) in listOf(1180 to 800, 1200 to 800, 1600 to 1000)) {
                operatorWindow(wd, ht, theme) { w -> w.savePng(File(dir, "$name-operator-${wd}x$ht.png")) }
            }
            val api = FakeDesktopAppApi().also { DemoVault.build(it) }
            val m = TrustModel(api, CoroutineScope(Dispatchers.Unconfined), { 0L }).also { it.onSnapshot(api.snapshot) }
            val w = BarWordsWindow(1600, 1000, m, theme)
            try {
                w.settle("the vault list") { l -> "Amazon" in l && "Google" in l }
                api.fakeContent?.holdSyncs(true)
                m.syncNow()
                w.settleBar("the spinner in the bar") { _ -> w.spinning() }
                w.savePng(File(dir, "$name-syncing-1600x1000.png"))
            } finally {
                w.close()
            }
            demo(900, 800, theme) { t ->
                val c = t.barControls().firstOrNull { importLabel in it.described }
                if (c != null) {
                    t.hover(c.bounds.center)
                    t.waitFor(3_000) { importLabel in t.overWords() }
                }
                t.savePng(File(dir, "$name-tooltip-900x800.png"))
            }
        }
    }

    /**
     * Prints the real cut for each account: the smallest window width, to 2 px, at which the bar draws its words, found
     * by bisection over 1000..1300 (the words are all or nothing and grow with width). Asserts only that each cut lies
     * in that range and that the operator's is the larger.
     */
    @Test
    fun eachAccountsCutLiesIn1000To1300AndTheOperatorsIsTheLarger() {
        val normal = cut(operator = false)
        println("$TAG cut normal=${normal?.second} (no words at ${normal?.first})")
        val operator = cut(operator = true)
        println("$TAG cut operator=${operator?.second} (no words at ${operator?.first})")
        val n = assertNotNull(normal, "a normal account's cut lies in 1000..1300: no words at 1000 and words at 1300")
        val o = assertNotNull(operator, "the operator's cut lies in 1000..1300: no words at 1000 and words at 1300")
        assertTrue(o.second > n.second, "the operator's cut (${o.second}) is larger than a normal account's (${n.second})")
    }

    /**
     * Prints each label's width in the text button's style (labelLarge) at a density of 1, each worded control's width
     * (the text button's start and end padding, the icon, the gap, the word), their sums for a normal account and the
     * operator's, and the bar width they need with the bar's own padding and the name at its natural width.
     */
    private fun printTheRoomTheWordsNeed() {
        var widths: Map<String, Float> = emptyMap()
        var style = ""
        val scene = CanvasLayersComposeScene(
            Density(1f),
            LayoutDirection.Ltr,
            IntSize(800, 200),
            Dispatchers.Unconfined,
            object : ComposeSceneContext {
                override val platformContext: PlatformContext = PlatformContext.Empty
            },
            {},
        )
        try {
            scene.setContent {
                AndvariDesktopTheme(ThemeMode.Light) {
                    val measurer = rememberTextMeasurer()
                    val s = MaterialTheme.typography.labelLarge
                    style = "labelLarge size ${s.fontSize} weight ${s.fontWeight} spacing ${s.letterSpacing}"
                    widths = (labels + operatorLabel).associateWith { measurer.measure(AnnotatedString(it), style = s).size.width.toFloat() }
                }
            }
            scene.render(SkiaSurface.makeRasterN32Premul(800, 200).canvas.asComposeCanvas(), 50_000_000L)
        } finally {
            scene.close()
        }
        val p = ButtonDefaults.TextButtonContentPadding
        val start = p.calculateLeftPadding(LayoutDirection.Ltr).value
        val end = p.calculateRightPadding(LayoutDirection.Ltr).value
        val control = widths.mapValues { start + ICON + GAP + it.value + end }
        println("$TAG style $style; a worded control = start padding $start + icon $ICON + gap $GAP + word + end padding $end")
        for ((label, wd) in widths) println("$TAG word \"$label\" text=$wd control=${control.getValue(label)}")
        val normal = labels.sumOf { control.getValue(it).toDouble() }
        val operator = normal + control.getValue(operatorLabel)
        println("$TAG sum normal(7)=$normal operator(8)=$operator; bar padding $BAR_PADDING; name natural $NAME_NATURAL")
        println("$TAG needed bar width normal=${BAR_PADDING + NAME_NATURAL + normal} operator=${BAR_PADDING + NAME_NATURAL + operator}")
    }

    /** A window of [width] x [height] pixels over the demo vault with its list drawn, handed to [body], then closed. */
    private fun <T> demo(width: Int, height: Int, theme: ThemeMode = ThemeMode.Light, body: (BarWordsWindow) -> T): T {
        val api = FakeDesktopAppApi().also { DemoVault.build(it) }
        val m = TrustModel(api, CoroutineScope(Dispatchers.Unconfined), { 0L }).also { it.onSnapshot(api.snapshot) }
        val w = BarWordsWindow(width, height, m, theme)
        try {
            w.settle("the vault list") { l -> "Amazon" in l && "Google" in l }
            return body(w)
        } finally {
            w.close()
        }
    }

    /** A window of [width] x [height] pixels over the operator account with its bar drawn, handed to [body], then closed. */
    private fun <T> operatorWindow(width: Int, height: Int, theme: ThemeMode = ThemeMode.Light, body: (BarWordsWindow) -> T): T {
        val api = FakeScenes.desktopAt(FakeScene.OPERATOR_CONSOLE)
        val m = TrustModel(api, CoroutineScope(Dispatchers.Unconfined), { 0L }).also { it.onSnapshot(api.snapshot) }
        val w = BarWordsWindow(width, height, m, theme)
        try {
            w.settleBar("the operator's bar") { names -> lock in names && operatorLabel in names }
            return body(w)
        } finally {
            w.close()
        }
    }

    /** Whether a window [width] x 1000 draws every word of the bar, for the operator's account or a normal one. */
    private fun drawsWords(width: Int, operator: Boolean): Boolean =
        if (operator) {
            operatorWindow(width, 1000) { w -> (labels + operatorLabel).all { w.barTextBounds(it) != null } }
        } else {
            demo(width, 1000) { w -> labels.all { w.barTextBounds(it) != null } }
        }

    /**
     * The bar's cut by bisection over [from]..[to]: a width that draws no words and one at most 2 px wider that draws
     * them; null when [to] draws none or [from] already draws them.
     */
    private fun cut(operator: Boolean, from: Int = 1000, to: Int = 1300): Pair<Int, Int>? {
        if (!drawsWords(to, operator) || drawsWords(from, operator)) return null
        var lo = from
        var hi = to
        while (hi - lo > 2) {
            val mid = (lo + hi) / 2
            if (drawsWords(mid, operator)) hi = mid else lo = mid
        }
        return lo to hi
    }

    private companion object {
        const val TAG = "BARWORDS"
        const val ICON = 24f
        const val GAP = 8f
        const val BAR_PADDING = 24f

        /** The drawn name at the title's 22 sp and a density of 1: 0.98 of the em tall, 3017 : 980 wide. */
        const val NAME_NATURAL = 22f * 0.98f * 3017f / 980f
    }
}

/** A node of the bar: its drawn words, its descriptions, where it is drawn. */
private class BarNode(val words: List<String>, val described: List<String>, val bounds: Rect) {
    val names: List<String> get() = words + described
}

/** The vault window, drawn off screen in the light theme over [model]'s vault. */
private class BarWordsWindow(
    private val widthPx: Int,
    private val heightPx: Int,
    val model: TrustModel,
    private val theme: ThemeMode = ThemeMode.Light,
) {
    private val owners = LinkedHashSet<SemanticsOwner>()
    private val platform = object : PlatformContext by PlatformContext.Empty {
        // The window's size, so that a popup is placed by its anchor as in the app (the empty context's is zero,
        // which pushes every popup into the corner).
        override val windowInfo: androidx.compose.ui.platform.WindowInfo = object : androidx.compose.ui.platform.WindowInfo {
            override val isWindowFocused: Boolean = true

            @androidx.compose.ui.ExperimentalComposeUiApi
            override val containerSize: IntSize = IntSize(widthPx, heightPx)
        }

        override val semanticsOwnerListener: PlatformContext.SemanticsOwnerListener = object : PlatformContext.SemanticsOwnerListener {
            override fun onSemanticsOwnerAppended(semanticsOwner: SemanticsOwner) {
                owners += semanticsOwner
            }

            override fun onSemanticsOwnerRemoved(semanticsOwner: SemanticsOwner) {
                owners -= semanticsOwner
            }

            override fun onSemanticsChange(semanticsOwner: SemanticsOwner) {}

            override fun onLayoutChange(semanticsOwner: SemanticsOwner, semanticsNodeId: Int) {}
        }
    }
    private val scene = CanvasLayersComposeScene(
        Density(1f),
        LayoutDirection.Ltr,
        IntSize(widthPx, heightPx),
        Dispatchers.Unconfined,
        object : ComposeSceneContext {
            override val platformContext: PlatformContext = platform
        },
        {},
    )
    private val surface = SkiaSurface.makeRasterN32Premul(widthPx, heightPx)
    private var t = 0L

    init {
        scene.setContent {
            AndvariDesktopTheme(theme) { Surface { Column(Modifier.fillMaxSize()) { TrustApp(model, null, "log") } } }
        }
    }

    fun frames() = repeat(4) {
        t += 50_000_000L
        surface.canvas.clear(0)
        scene.render(surface.canvas.asComposeCanvas(), t)
    }

    private fun nodes(merged: Boolean): List<SemanticsNode> = owners.toList().flatMap { it.getAllSemanticsNodes(mergingEnabled = merged) }

    private fun wordsOf(n: SemanticsNode): List<String> = n.config.getOrNull(SemanticsProperties.Text).orEmpty().map { it.text }

    private fun describedOf(n: SemanticsNode): List<String> = n.config.getOrNull(SemanticsProperties.ContentDescription).orEmpty()

    private fun inBar(b: Rect) = b.width > 0f && b.height > 0f && b.top < BAR_BAND && b.bottom > 0f

    private fun barNodeOf(n: SemanticsNode) = BarNode(wordsOf(n), describedOf(n), n.boundsInRoot)

    /** Every node of the bar, merged and not. */
    fun barNodes(): List<BarNode> = (nodes(merged = true) + nodes(merged = false)).filter { inBar(it.boundsInRoot) }.map(::barNodeOf)

    /** The bar's clickable controls, merged, start first. */
    fun barControls(): List<BarNode> = nodes(merged = true)
        .filter { it.config.getOrNull(SemanticsActions.OnClick) != null && inBar(it.boundsInRoot) }
        .sortedBy { it.boundsInRoot.left }
        .map(::barNodeOf)

    /** Every word drawn in the bar. */
    fun barWords(): List<String> = nodes(merged = false).filter { inBar(it.boundsInRoot) }.flatMap(::wordsOf)

    /** Where the word [label] is drawn in the bar; null while it is not. */
    fun barTextBounds(label: String): Rect? =
        nodes(merged = false).firstOrNull { inBar(it.boundsInRoot) && wordsOf(it).any { w -> w == label } }?.boundsInRoot

    /** Whether a spinner is drawn in the bar. */
    fun spinning(): Boolean = nodes(merged = false).any {
        inBar(it.boundsInRoot) &&
            (it.config.getOrNull(SemanticsProperties.StateDescription) == "syncing" || it.config.getOrNull(SemanticsProperties.ProgressBarRangeInfo) != null)
    }

    /** The drawn name's box in the bar; null while it is not drawn. */
    private fun nameBounds(): Rect? = nodes(merged = true)
        .firstOrNull { inBar(it.boundsInRoot) && ("andvari" in describedOf(it) || "andvari" in wordsOf(it)) }?.boundsInRoot

    fun nameWidth(): Float? = nameBounds()?.width

    /** The bar's width: from the bar's start padding before the name to its end padding after the last control. */
    fun barWidth(): Float? {
        val name = nameBounds() ?: return null
        val last = barControls().maxByOrNull { it.bounds.right } ?: return null
        return (last.bounds.right + 12f) - (name.left - 12f)
    }

    /** Every word drawn over the window (a tooltip's or a menu's popup). */
    fun overWords(): List<String> = owners.toList().drop(1).flatMap { it.getAllSemanticsNodes(mergingEnabled = false) }.flatMap(::wordsOf)

    /** Moves the mouse pointer to [at] through the scene, then draws a few frames. */
    fun hover(at: Offset) {
        scene.sendPointerEvent(PointerEventType.Move, at)
        frames()
    }

    /** Moves the mouse pointer off the bar, to the window's bottom edge. */
    fun hoverAway() = hover(Offset(widthPx / 2f, heightPx - 4f))

    /** Draws frames until [ready] holds or [ms] milliseconds pass; whether it held. */
    fun waitFor(ms: Long, ready: () -> Boolean): Boolean {
        val end = System.nanoTime() + ms * 1_000_000L
        while (System.nanoTime() < end) {
            frames()
            if (ready()) return true
            Thread.sleep(25)
        }
        frames()
        return ready()
    }

    /** Every line of text inside the window now, top first. */
    fun shown(): List<String> = nodes(merged = false)
        .filter { it.boundsInRoot.let { b -> b.width > 0f && b.height > 0f && b.top < heightPx && b.bottom > 0f } }
        .mapNotNull { n -> textOf(n)?.let { n.boundsInRoot.top to it } }
        .sortedBy { it.first }
        .map { it.second }

    /** Waits until the window draws what a change made. */
    fun settle(what: String, ready: (List<String>) -> Boolean) =
        Settle.screen(what, { frames() }, { shown() }, { scene.hasInvalidations() }, ready)

    /** Waits until the bar's words and names hold what a change made. */
    fun settleBar(what: String, ready: (List<String>) -> Boolean) =
        Settle.screen(what, { frames() }, { barControls().flatMap { it.names } }, { scene.hasInvalidations() }, ready)

    /** Draws a few frames and saves the window's raster surface as a PNG at [file]. */
    fun savePng(file: File) {
        frames()
        file.parentFile.mkdirs()
        file.writeBytes(assertNotNull(surface.makeImageSnapshot().encodeToData(EncodedImageFormat.PNG)).bytes)
    }

    fun close() = scene.close()

    private fun textOf(n: SemanticsNode): String? =
        (n.config.getOrNull(SemanticsProperties.Text).orEmpty() + listOfNotNull(n.config.getOrNull(SemanticsProperties.EditableText)))
            .joinToString(" ") { it.text }.takeIf { it.isNotBlank() }

    private companion object {
        /** The bar's band at the window's top: its 8 dp padding, a 44 dp control and its 8 dp padding. */
        const val BAR_BAND = 60f
    }
}
