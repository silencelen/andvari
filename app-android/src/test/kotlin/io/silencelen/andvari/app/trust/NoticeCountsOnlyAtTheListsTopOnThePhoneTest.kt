package io.silencelen.andvari.app.trust

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * The line that says a change was not saved counts as told only where it cannot be scrolled out of view: the vault's
 * list while it stands at its very top. The phone's suite draws no screen, so the wiring is held by reading the source.
 */
class NoticeCountsOnlyAtTheListsTopOnThePhoneTest {
    private val dir = File("src/main/kotlin/io/silencelen/andvari/app/trust")
    private val items = File(dir, "VaultItemsScreens.kt").readText()
    private val section = items.substringAfter("internal fun VaultItemsSection(").substringBefore("\n}\n")

    /** Every case here ends in ten seconds or is red: a list state that is not attached never hangs the suite. */
    private fun bounded(body: () -> Unit) = kotlinx.coroutines.runBlocking {
        kotlinx.coroutines.withTimeout(10_000) { body() }
    }

    @Test
    fun theListTellsTheModelOnlyWhileItStandsAtItsTop() = bounded {
        assertTrue(section.contains("header = { above(!listState.canScrollBackward); VaultListLines(c, state, endLineStands) }"))
        assertTrue(section.contains("listState = listState"), "the list's own state is the one the screen asks")
        assertTrue(File(dir, "VaultHome.kt").readText().contains("LazyColumn(Modifier.fillMaxSize(), state = listState,"))
        assertTrue(section.contains("remember(opening) { androidx.compose.foundation.lazy.LazyListState() }"), "a new opening starts at the top")
    }

    @Test
    fun whatAboveServesDoesNotTellTheModel() = bounded {
        val calls = Regex("""above\([^)]*\)""").findAll(section).map { it.value }.toList()
        assertEquals(listOf("above(!listState.canScrollBackward)", "above(false)"), calls, "the list at its top; every other screen never")
        assertTrue(section.contains("VaultNotice(model, c, state, told)"))
    }

    @Test
    fun onlyTheNoticeCallOnTheToldPathTellsTheModel() = bounded {
        val notice = items.substringAfter("internal fun VaultNotice(").substringBefore("\n}\n")
        assertTrue(notice.contains("if (told) state.noticeToken?.let { NoticeOnShow(model, it) }"))
        val callers = (dir.listFiles().orEmpty()).filter { it.name.endsWith(".kt") }
            .sumOf { Regex("""[^n] NoticeOnShow\(|\{ NoticeOnShow\(""").findAll(it.readText()).count() }
        assertEquals(1, callers, "no other place of the phone's screens draws the line telling the model")
    }
}
