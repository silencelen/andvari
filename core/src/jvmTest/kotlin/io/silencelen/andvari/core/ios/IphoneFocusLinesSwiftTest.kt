package io.silencelen.andvari.core.ios

import java.io.File
import kotlin.test.Test
import kotlin.test.assertTrue
import kotlin.test.fail

/**
 * A line can be one that a screen reader has to meet before the person goes on (`IphoneRow.Line.focusKey`: what the yes
 * of a question would lose, how an import ended), and so can a question's own words. When one comes up on the page on
 * show, the iPhone app sends VoiceOver to it, whatever other such line already stands there. With VoiceOver on, no
 * press counts until the system reports VoiceOver on the line, or until the line was said instead and three seconds
 * have passed. Where VoiceOver goes, and when, is up to `RowVoiceOverTarget`, which the app's own tests check on a Mac.
 * This test can't compile Swift, so it reads the sources that use it, leaving out every line that is wholly a comment.
 */
class IphoneFocusLinesSwiftTest {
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

    /** Attack: a line with a focus key that the list's view never hears of, such as one below another that stands already. */
    @Test
    fun theListsShapeHoldsEveryLineVoiceOverHasToMeet() {
        assertHolds(
            "RowDesk.swift",
            "case let line as IphoneRow.Line:",
            "if let key = line.focusKey { meets.append(RowVoiceOverTarget.Line(id: RowNames.id(line), key: key))",
            "case let ask as IphoneRow.Ask:",
            "if let key = ask.focusKey { meets.append(RowVoiceOverTarget.Line(id: RowNames.heading(ask), key: key))",
            "walk(ask.body)",
        )
        assertHolds("RowListView.swift", "RowHeard( stand: RowVoiceOverTarget.Stand(page: page(list), lines: shape.meets), meetWords: shape.meetWords,")
    }

    /** Attack: a focus sent to an id that no drawn element holds, or a line the app can't tell VoiceOver is on. */
    @Test
    fun theLineAndTheQuestionsWordsTakeTheFocusUnderTheirIds() {
        assertHolds("RowListView.swift", "case let r as IphoneRow.Line: RowLineView(row: r, spoken: ctx.spoken)")
        assertHolds(
            "RowWordViews.swift",
            "struct RowLineView: View {",
            ".accessibilityIdentifier(RowNames.id(row))",
            ".modifier(RowSpokenFocus(focus: row.focusKey == nil ? nil : spoken, id: RowNames.id(row)))",
        )
        assertHolds(
            "RowAskView.swift",
            "VStack(alignment: .leading, spacing: 12) { question ForEach(RowItem.of(row.body))",
            "let words = RowWords(text: row.question",
            "if row.focusKey == nil { words } else { words .accessibilityIdentifier(RowNames.heading(row))",
            ".modifier(RowSpokenFocus(focus: ctx.spoken, id: RowNames.heading(row)))",
        )
    }

    /** Attack: a line that comes up on the page on show and is only drawn, or an announcement in the focus's place. */
    @Test
    fun theListSendsVoiceOverToTheLineThatCameUp() {
        assertHolds(
            "RowListView.swift",
            ".onChange(of: RowListView.heard(list, shape), initial: true) { before, now in",
            "guard let line = desk.hears(from: before, to: now) else { return }",
            "for turn in RowVoiceOverTarget.Turn.allCases { DispatchQueue.main.asyncAfter(deadline: .now() + turn.after) {",
            "guard desk.sendsVoiceOver(to: line, time: time, at: turn) else { return }",
            "spoken = line.id",
        )
    }

    /**
     * Attack: a second double-tap on the spot of the first that answers the next step before VoiceOver is on its line,
     * or a hold that only the clock ends, with the line never said, or cut off by a swipe on to the yes.
     */
    @Test
    fun noPressCountsBeforeVoiceOverHasMetTheLine() {
        assertHolds(
            "RowListView.swift",
            ".onReceive(NotificationCenter.default.publisher(for: UIAccessibility.elementFocusedNotification)) { note in",
            "desk.voiceOverStands(on: note.userInfo?[UIAccessibility.focusedElementUserInfoKey])",
        )
        assertHolds(
            "RowDesk.swift",
            "func voiceOverStands(on element: Any?) { guard let line = voiceOver.stands(on: RowVoiceOverTarget.identifier(of: element)) else { return }",
            "case .say: spoken[line.id] = standing[line.id]?.key if let words = meetWords[line.id] { say(words, instead: true) }",
            "case .letGo: voiceOver.letGo()",
            "if instead { said.accessibilitySpeechAnnouncementPriority = .high }",
            "func press(_ row: IphoneRow.Press, shape: RowShape) { guard canPress(row, shape: shape) else { return }",
            "guard voiceOver.pressCounts(voiceOver: UIAccessibility.isVoiceOverRunning) else { return }",
        )
    }
}
