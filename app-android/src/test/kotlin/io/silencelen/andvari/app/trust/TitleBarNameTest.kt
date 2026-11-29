package io.silencelen.andvari.app.trust

import org.junit.Test
import java.io.File
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * The vault's title bar on the phone shows the drawn name, not text in a serif, at the title style's size and in the
 * bar's own content color. What is held here is what this suite can read: the bar's source (it sets no text
 * "andvari", gives the drawing no color of its own so that the title slot's content color reaches it, and the other
 * bars and the sign-in head are as they were).
 *
 * The bar's layout is not held on the phone: this module's unit tests carry no compiled resources, so
 * `painterResource` of the wordmark is not found under Robolectric. The computer's `TitleBarNameTest` holds the same
 * layout cases.
 */
class TitleBarNameTest {
    private fun src(p: String) = File(kt + p).let { f -> if (f.isFile) f else File("app-android/${f.path}") }.readText()

    private fun vaultBar() = src("trust/VaultHome.kt").substringAfter("internal fun VaultTopBar(").substringBefore("\n}\n")

    @Test
    fun theDrawnNameGetsNoColorOfItsOwnSoItTakesTheBarsContentColorInBothThemes() {
        val bar = vaultBar()
        assertTrue(bar.contains("title = { Wordmark(MaterialTheme.typography.titleLarge.fontSize) }"), "the name is drawn, with no color given")
        assertFalse(bar.contains("colors ="), "the bar keeps its own colors")
        assertFalse(bar.contains("Color"), "no color is set on the bar")
    }

    @Test
    fun theBarSetsNoTextThatSaysAndvariSoAScreenReaderHearsTheDrawingOnce() {
        val bar = vaultBar()
        assertFalse(bar.contains("Text(\"andvari\""), "no text node repeats the drawing's name")
        assertTrue(bar.contains("Wordmark("), "the drawing is the one that says it")
        assertTrue(src("Theme.kt").substringAfter("fun Wordmark(").substringBefore("\n}\n").contains("contentDescription = \"andvari\""))
    }

    @Test
    fun theOtherBarsAndTheSignInHeadKeepWhatTheyHad() {
        assertTrue(src("trust/VaultHome.kt").substringAfter("internal fun PageTopBar(").substringBefore("\n}\n").contains("title = { Text(title.shown(), style = MaterialTheme.typography.titleLarge, maxLines = 1, overflow = TextOverflow.Ellipsis) }"), "a page's bar keeps its title as text")
        assertFalse(src("trust/VaultHome.kt").contains("Text(\"andvari\""), "no title bar sets the name as text")
        assertTrue(src("MainActivity.kt").substringAfter("internal fun Sigil(").substringBefore("\n}\n").contains("Wordmark(MaterialTheme.typography.titleLarge.fontSize)"))
    }

    private companion object {
        const val kt = "src/main/kotlin/io/silencelen/andvari/app/"
    }
}
