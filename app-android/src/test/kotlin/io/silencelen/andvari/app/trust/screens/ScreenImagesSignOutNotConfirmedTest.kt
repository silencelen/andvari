package io.silencelen.andvari.app.trust.screens

import androidx.activity.compose.LocalActivityResultRegistryOwner
import androidx.activity.result.ActivityResultRegistry
import androidx.activity.result.ActivityResultRegistryOwner
import androidx.activity.result.contract.ActivityResultContract
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.node.RootForTest
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.SemanticsOwner
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getAllSemanticsNodes
import androidx.compose.ui.semantics.getOrNull
import androidx.core.app.ActivityOptionsCompat
import app.cash.paparazzi.Paparazzi
import app.cash.paparazzi.SnapshotHandler
import app.cash.paparazzi.detectEnvironment
import io.silencelen.andvari.app.AndvariTheme
import io.silencelen.andvari.app.trust.BuildConstants
import io.silencelen.andvari.app.trust.LocalDrawnAsk
import io.silencelen.andvari.app.trust.LocalFirstPage
import io.silencelen.andvari.app.trust.LocalFirstVaultView
import io.silencelen.andvari.app.trust.LocalUpdateNotice
import io.silencelen.andvari.app.trust.TrustApp
import io.silencelen.andvari.app.trust.TrustModel
import io.silencelen.andvari.core.app.AppPlatform
import io.silencelen.andvari.core.app.fake.FakeScene
import io.silencelen.andvari.core.app.fake.FakeScenes
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import org.junit.Rule
import org.junit.Test
import java.io.File
import java.lang.reflect.Proxy

/**
 * The first screen after a sign-out the server did not confirm, with its one-time notice, drawn the way
 * [ScreenImagesTest] draws its shots: the same phones, themes and font scales ([ScreenDrawing.Variant]), the same
 * renderer settings, and the same 1000-pixel-high frames. Light and dark at the normal font scale, and light at the
 * largest (2.0), each on the small phone and the large one.
 *
 * Run on request only, as [ScreenImagesTest] is (the build leaves every `ScreenImages*` class out otherwise):
 * `:app-android:testDebugUnitTest -PandvariScreens -PandvariScreensOnly=first-run-sign-out-not-confirmed`.
 * The pictures land in `app-android/build/android-screens/sign-out-not-confirmed/<variant>/<shot>.png`. Beside each,
 * `<shot>.lines.tsv` lists every line of text inside the picture, top first, and marks a line that still shows a
 * placeholder (`⟦…⟧`) with the key it stands for; `failed-<variant>.tsv` lists any shot that could not be drawn.
 */
class ScreenImagesSignOutNotConfirmedTest {
    private val outDir: File = File(System.getProperty("andvari.screens.dir") ?: "build/android-screens", "sign-out-not-confirmed")

    private var target: File? = null

    /** Writes the frame to [target]; the same reflection as [ScreenDrawing]'s writer (the compile classpath has no AWT). */
    private val writer: SnapshotHandler = run {
        val loader = SnapshotHandler::class.java.classLoader
        fun objectMethod(proxy: Any, name: String, args: Array<out Any?>?): Any? = when (name) {
            "hashCode" -> System.identityHashCode(proxy)
            "equals" -> proxy === args?.get(0)
            "toString" -> "ScreenImagesSignOutNotConfirmedTest.writer"
            else -> null
        }
        Proxy.newProxyInstance(loader, arrayOf(SnapshotHandler::class.java)) { proxy, method, args ->
            if (method.name != "newFrameHandler") return@newProxyInstance objectMethod(proxy, method.name, args)
            Proxy.newProxyInstance(loader, arrayOf(SnapshotHandler.FrameHandler::class.java)) { frame, m, a ->
                if (m.name != "handle") return@newProxyInstance objectMethod(frame, m.name, a)
                val f = requireNotNull(target)
                f.parentFile.mkdirs()
                val rendered = Class.forName("java.awt.image.RenderedImage")
                Class.forName("javax.imageio.ImageIO").getMethod("write", rendered, String::class.java, File::class.java)
                    .invoke(null, a[0], "png", f)
                null
            }
        } as SnapshotHandler
    }

    @get:Rule
    val paparazzi = Paparazzi(
        environment = detectEnvironment().copy(compileSdkVersion = DRAWN_AT_API),
        deviceConfig = ScreenDrawing.Variant.all.first().config,
        snapshotHandler = writer,
        supportsRtl = true,
        useDeviceResolution = false,
    )

    @Test fun smallLightNormal() = drawAll("small-light-normal")

    @Test fun smallDarkNormal() = drawAll("small-dark-normal")

    @Test fun smallLightLargest() = drawAll("small-light-largest")

    @Test fun largeLightNormal() = drawAll("large-light-normal")

    @Test fun largeDarkNormal() = drawAll("large-dark-normal")

    @Test fun largeLightLargest() = drawAll("large-light-largest")

    private fun drawAll(variantId: String) {
        val variant = ScreenDrawing.Variant.all.first { it.id == variantId }
        paparazzi.unsafeUpdateConfig(deviceConfig = variant.config)
        val failed = mutableListOf<String>()
        // -PandvariScreensOnly: only the shots named there, as in ScreenImagesTest.
        val only = System.getProperty("andvari.screens.only")?.split(',')?.map { it.trim() }?.filter { it.isNotEmpty() }?.toSet()
        for (shot in SignOutNotConfirmedShots.all) {
            if (only != null && shot.name !in only) continue
            try {
                val drawn = shot.make()
                var lines: List<TextLine> = emptyList()
                target = File(outDir, "${variant.id}/${shot.name}.png")
                val forced = Forced.set(paparazzi.context, drawn)
                try {
                    paparazzi.snapshot(name = shot.name) {
                        val view = LocalView.current
                        CompositionLocalProvider(
                            LocalDrawnAsk provides drawn.ask,
                            LocalFirstPage provides drawn.page,
                            LocalFirstVaultView provides drawn.view,
                            LocalActivityResultRegistryOwner provides NoLaunches,
                            LocalUpdateNotice provides drawn.update,
                        ) {
                            AndvariTheme {
                                Box(
                                    Modifier.fillMaxSize().drawWithContent {
                                        drawContent()
                                        (view as? RootForTest)?.let { lines = linesDrawn(it.semanticsOwner, size.height) }
                                    },
                                ) { TrustApp(drawn.model) }
                            }
                        }
                    }
                } finally {
                    forced.putBack()
                }
                File(outDir, "${variant.id}/${shot.name}.lines.tsv").writeText(lines.joinToString("") { it.row() })
            } catch (t: Throwable) {
                failed += "${variant.id}\t${shot.name}\t${t.javaClass.name}: ${t.message?.lineSequence()?.firstOrNull()}"
            }
        }
        outDir.mkdirs()
        File(outDir, "failed-${variant.id}.tsv").writeText(failed.joinToString("") { "$it\n" })
        check(failed.isEmpty()) { "pictures not drawn: $failed" }
    }
}

/** The shots: the first screen with the notice, built as ScreenImagesTest builds a first-screen shot from its scene. */
internal object SignOutNotConfirmedShots {
    private fun at(scene: FakeScene): () -> Drawn = {
        val api = FakeScenes.onPlatform(AppPlatform.ANDROID, scene)
        val m = TrustModel(api, CoroutineScope(Dispatchers.Unconfined), BuildConstants.JOIN_BASE, { 0L }).also { it.onSnapshot(api.snapshot) }
        m.onSnapshot(api.snapshot)
        Drawn(m)
    }

    val all: List<Shot> = listOf(
        Shot(
            "1 First screen and choosing a server",
            "first-run-sign-out-not-confirmed",
            "The first screen after a sign-out the server did not confirm: its notice, with Dismiss under it, above the ways to start.",
            at(FakeScene.FIRST_RUN_SIGN_OUT_NOT_CONFIRMED),
        ),
    )
}

/** Every text drawn inside the visible [heightPx] of the window, top to bottom. */
private fun linesDrawn(owner: SemanticsOwner, heightPx: Float): List<TextLine> =
    owner.getAllSemanticsNodes(mergingEnabled = false).mapNotNull { node ->
        val b = node.boundsInRoot
        if (b.width <= 0f || b.height <= 0f || b.top >= heightPx || b.bottom <= 0f) return@mapNotNull null
        val text = (node.config.getOrNull(SemanticsProperties.Text).orEmpty() + listOfNotNull(node.config.getOrNull(SemanticsProperties.EditableText)))
            .joinToString(" ") { it.text }.takeIf { it.isNotBlank() } ?: return@mapNotNull null
        TextLine(text, b.top.toInt(), placeholderKeys(text))
    }.sortedBy { it.top }

/** The file pickers register for a result; in a picture nothing is ever launched. */
private object NoLaunches : ActivityResultRegistryOwner {
    override val activityResultRegistry: ActivityResultRegistry = object : ActivityResultRegistry() {
        override fun <I, O> onLaunch(requestCode: Int, contract: ActivityResultContract<I, O>, input: I, options: ActivityOptionsCompat?) {}
    }
}
