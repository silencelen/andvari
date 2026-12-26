package io.silencelen.andvari.core.ios

import java.io.File
import kotlin.test.Test
import kotlin.test.assertTrue
import kotlin.test.fail

/**
 * A notice that came up by itself carries a key on each of its lines (`IphoneRow.Line.onceKey`), and the iPhone app has
 * VoiceOver say the line once while the app runs: politely, without moving VoiceOver, and only where someone hears it.
 * Which lines are still to be said is up to `RowToldOnce`, which the app's own tests check on a Mac. This test can't
 * compile Swift, so it reads the sources that use it, leaving out every line that is wholly a comment.
 */
class IphoneNoticesSwiftTest {
    private val root: File = run {
        var dir: File? = File("").absoluteFile
        var steps = 0
        while (dir != null && steps < 64) {
            if (File(dir, "app-ios/project.yml").isFile && File(dir, "core/src").isDirectory) return@run dir
            dir = dir.parentFile
            steps++
        }
        fail("no app-ios/project.yml with core/src above ${File("").absolutePath}")
    }

    /** [name] among the rows' views holds each of [parts], in this order; white space and comment lines do not count. */
    private fun assertHolds(name: String, vararg parts: String) {
        val file = File(root, "app-ios/Andvari/Views/Rows/$name")
        assertTrue(file.isFile, "$file is there")
        val code = bare(file.readLines().filterNot { it.trimStart().startsWith("//") }.joinToString("\n"))
        var from = 0
        for (part in parts) {
            val at = code.indexOf(bare(part), from)
            assertTrue(at >= 0, "$name does not hold this where it belongs: $part")
            from = at + bare(part).length
        }
    }

    private fun bare(text: String): String = text.filterNot { it.isWhitespace() }

    /** Attack: a notice's line with a key that the list's view never hears of. */
    @Test
    fun theListsShapeHoldsEveryLineToTellOnce() {
        assertHolds(
            "RowDesk.swift",
            "case let line as IphoneRow.Line:",
            "if let key = line.onceKey { notices.append(RowToldOnce.Line(key: key, words: RowNames.words(line.text))) }",
            "self.notices = notices",
        )
        assertHolds(
            "RowListView.swift",
            "static func notices(_ list: IphoneRowList, _ shape: RowShape, frozen: Bool) -> RowToldOnce.Stand? { if frozen { return nil }",
            "return RowToldOnce.Stand(page: page(list), lines: shape.notices)",
        )
    }

    /**
     * Attack: a notice that comes up on the page is only drawn, one that came up while the app was away or under a
     * sheet is never said, or VoiceOver is turned on and says nothing of what stands there.
     */
    @Test
    fun theNoticesAreToldWhenTheyOrTheirPageChangeAndWhenSomeoneCanHearThem() {
        assertHolds(
            "RowListView.swift",
            ".modifier(RowNotices(stand: RowListView.notices(list, shape, frozen: frozen), desk: desk))",
            "struct RowNotices: ViewModifier {",
            ".onChange(of: stand, initial: true) { _, now in desk.stands(now?.lines ?? []) }",
            ".onReceive(NotificationCenter.default.publisher(for: UIApplication.didBecomeActiveNotification)) { _ in desk.stands(stand?.lines ?? []) }",
            ".onReceive(NotificationCenter.default.publisher(for: UIAccessibility.voiceOverStatusDidChangeNotification)) { _ in desk.stands(stand?.lines ?? []) }",
        )
    }

    /** Attack: one list repeats another's notice, one nobody heard counts as said, or it cuts VoiceOver off. */
    @Test
    fun aNoticeIsToldOnceForTheWholeAppAndOnlyWhereItIsHeard() {
        assertHolds(
            "RowDesk.swift",
            "private static var told = RowToldOnce()",
            "func voiceOverStands(on element: Any?) {",
            "self?.speak() self?.tell()",
            "case .letGo: voiceOver.letGo() speak() tell()",
            "func stands(_ lines: [RowToldOnce.Line]) { notices = lines noticesChanged += 1",
            "DispatchQueue.main.asyncAfter(deadline: .now() + 1) { [weak self] in guard let self, self.noticesChanged == change else { return } self.tell() }",
            "private func tell() { guard UIAccessibility.isVoiceOverRunning, UIApplication.shared.applicationState == .active, voiceOver.owed == nil else { return }",
            "for words in RowDesk.told.next(of: notices) { say(words) }",
            "said.accessibilitySpeechAnnouncementPriority = .low",
        )
    }
}
