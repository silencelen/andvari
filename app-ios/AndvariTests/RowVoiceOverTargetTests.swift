import Accessibility
import UIKit
import XCTest
@testable import Andvari

/// Where VoiceOver goes when the page on show changes in place (`RowVoiceOverTarget`): a new page keeps the screen
/// reader's own way; a return to a page that a press left goes back to that press, several pages up too; a lock, a new
/// sheet or a press no longer drawn keeps the screen reader's own way. A line VoiceOver has to meet takes VoiceOver
/// once each time it comes up on the page on show, whatever other such line stands there. With VoiceOver on, no press
/// counts until the system reports VoiceOver on that line, or until three seconds have passed.
final class RowVoiceOverTargetTests: XCTestCase {
    /// A page of the open vault, drawn in Settings' sheet unless another sheet, or none, is named.
    private func page(_ name: String, sheet: String? = "settings") -> RowVoiceOverTarget.Page {
        RowVoiceOverTarget.Page(key: "UNLOCKED:Vault+1", mark: "UNLOCKED:Vault+1/page:" + name, sheet: sheet)
    }

    private var settings: RowVoiceOverTarget.Page { page("settings") }
    private var health: RowVoiceOverTarget.Page { page("health") }
    private var item: RowVoiceOverTarget.Page { page("item") }
    private var editor: RowVoiceOverTarget.Page { page("item.editor") }

    func testANewPageAnswersNoPress() {
        var target = RowVoiceOverTarget()
        target.press("vault.settings.pages.health", on: settings.mark)
        XCTAssertEqual(target.change(from: settings, to: health, drawn: ["vault.settings.pages.health"]), .noPress)
    }

    func testAReturnAnswersThePressThatLeftThePage() {
        var target = RowVoiceOverTarget()
        target.press("item.edit", on: item.mark)
        XCTAssertEqual(target.change(from: item, to: editor, drawn: ["item.cancel", "item.save"]), .noPress)
        target.press("item.cancel", on: editor.mark)
        XCTAssertEqual(target.change(from: editor, to: item, drawn: ["item.edit"]), .press("item.edit"))
        // Answered once: the press is forgotten, and the editor's own press was never kept.
        XCTAssertEqual(target.openers, [])
    }

    func testAReturnTwoLevelsUpAnswersThePressThatLeftThatPage() {
        var target = RowVoiceOverTarget()
        target.press("vault.settings.pages.health", on: settings.mark)
        _ = target.change(from: settings, to: health, drawn: [])
        target.press("health.item.1", on: health.mark)
        _ = target.change(from: health, to: item, drawn: [])
        target.press("item.edit", on: item.mark)
        _ = target.change(from: item, to: editor, drawn: [])
        XCTAssertEqual(target.change(from: editor, to: health, drawn: ["health.item.1", "item.edit"]), .press("health.item.1"))
        // The pages left after it are forgotten too: the item's page comes next as a new page.
        XCTAssertEqual(target.openers.map(\.page), [settings.mark])
        XCTAssertEqual(target.change(from: health, to: item, drawn: ["item.edit"]), .noPress)
        XCTAssertEqual(target.change(from: item, to: settings, drawn: ["vault.settings.pages.health"]), .press("vault.settings.pages.health"))
    }

    func testALockClearsTheMemory() {
        var target = RowVoiceOverTarget()
        let list = page("list", sheet: nil)
        let opened = page("item", sheet: nil)
        let lock = RowVoiceOverTarget.Page(key: "LOCKED:Lock", mark: "LOCKED:Lock", sheet: nil)
        target.press("vault.item.1", on: list.mark)
        _ = target.change(from: list, to: opened, drawn: [])
        target.press("vault.lock", on: opened.mark)
        XCTAssertEqual(target.change(from: opened, to: lock, drawn: []), .noPress)
        XCTAssertEqual(target.openers, [])
        XCTAssertNil(target.pressed)
        XCTAssertEqual(target.change(from: lock, to: list, drawn: ["vault.item.1"]), .noPress)
    }

    func testAMissingPressAnswersNoPress() {
        var target = RowVoiceOverTarget()
        target.press("item.edit", on: item.mark)
        _ = target.change(from: item, to: editor, drawn: [])
        XCTAssertEqual(target.change(from: editor, to: item, drawn: ["item.copy"]), .noPress)
        // The return is spent all the same.
        XCTAssertEqual(target.openers, [])
    }

    func testANewSheetClearsTheMemory() {
        var target = RowVoiceOverTarget()
        target.press("item.edit", on: item.mark)
        _ = target.change(from: item, to: editor, drawn: [])
        XCTAssertEqual(target.change(from: editor, to: page("item", sheet: "item.edit"), drawn: ["item.edit"]), .noPress)
        XCTAssertEqual(target.openers, [])
    }

    func testAPressVoiceOverMovedOffOnItsPageDoesNotLeaveIt() {
        var target = RowVoiceOverTarget()
        target.press("vault.settings.sync", on: settings.mark)
        target.heard(nil, on: settings.mark)
        _ = target.change(from: settings, to: health, drawn: [])
        XCTAssertEqual(target.change(from: health, to: settings, drawn: ["vault.settings.sync"]), .noPress)
    }

    func testAFocusLostWithThePageItLeftKeepsThePress() {
        var target = RowVoiceOverTarget()
        target.press("item.edit", on: item.mark)
        target.heard(nil, on: editor.mark)
        _ = target.change(from: item, to: editor, drawn: [])
        XCTAssertEqual(target.change(from: editor, to: item, drawn: ["item.edit"]), .press("item.edit"))
    }

    // MARK: A line VoiceOver has to meet

    private let first = RowVoiceOverTarget.Line(id: "vault.settings.signOutAsk.line.0", key: "first")
    private let second = RowVoiceOverTarget.Line(id: "vault.settings.signOutAsk.line.0", key: "second")
    private let plan = RowVoiceOverTarget.Line(id: "vault.settings.deletion.whatGoes", key: "asked")

    /// Settings on show with `lines` on it, in this order.
    private func stand(_ lines: RowVoiceOverTarget.Line...) -> RowVoiceOverTarget.Stand {
        RowVoiceOverTarget.Stand(page: settings, lines: lines)
    }

    func testEachStepOfAQuestionTakesVoiceOverOnce() {
        var target = RowVoiceOverTarget()
        XCTAssertEqual(target.meets(from: stand(), to: stand(first)), first)
        XCTAssertEqual(target.stands(on: first.id), first)
        XCTAssertNil(target.stands(on: first.id), "a line takes VoiceOver only once")
        XCTAssertNil(target.meets(from: stand(first), to: stand(first)), "the line was already there")
        // The next step's line stands under the same id: its key makes it a new one.
        XCTAssertEqual(target.meets(from: stand(first), to: stand(second)), second)
        XCTAssertEqual(target.stands(on: second.id), second)
    }

    func testALineUnderOneThatStandsAlreadyTakesVoiceOver() {
        var target = RowVoiceOverTarget()
        _ = target.meets(from: stand(), to: stand(plan))
        XCTAssertEqual(target.stands(on: plan.id), plan)
        XCTAssertNil(target.meets(from: stand(plan), to: stand(plan)), "nothing new came up")
        XCTAssertEqual(target.meets(from: stand(plan), to: stand(plan, first)), first, "the line that came up, not the one above it")
        XCTAssertFalse(target.pressCounts(voiceOver: true), "the line that came up is waiting for VoiceOver")
        XCTAssertEqual(target.meets(from: stand(plan, first), to: stand(plan, second)), second, "the next step's line")
        XCTAssertFalse(target.pressCounts(voiceOver: true), "the next step's line is waiting for VoiceOver")
    }

    func testAWaitingLineWaitsOnWhileItStands() {
        var target = RowVoiceOverTarget()
        _ = target.meets(from: stand(plan), to: stand(plan, first))
        XCTAssertNil(target.meets(from: stand(plan, first), to: stand(first)), "no line came up")
        XCTAssertFalse(target.pressCounts(voiceOver: true), "the line still waits, though another went")
        XCTAssertEqual(target.stands(on: first.id), first)
    }

    func testNoPressCountsWithVoiceOverOnUntilTheSystemReportsItOnTheLine() {
        var target = RowVoiceOverTarget()
        XCTAssertTrue(target.pressCounts(voiceOver: true), "no line is waiting for VoiceOver")
        _ = target.meets(from: stand(), to: stand(first))
        XCTAssertFalse(target.pressCounts(voiceOver: true), "the line is waiting for VoiceOver")
        XCTAssertTrue(target.pressCounts(voiceOver: false), "without VoiceOver every press counts")
        XCTAssertNil(target.stands(on: "vault.settings.signOutAsk.yes.first"), "VoiceOver is on another element")
        XCTAssertNil(target.stands(on: nil), "VoiceOver is on an element without an identifier")
        XCTAssertFalse(target.pressCounts(voiceOver: true), "the line still waits")
        XCTAssertEqual(target.stands(on: first.id), first)
        XCTAssertTrue(target.pressCounts(voiceOver: true), "VoiceOver has been there")
    }

    func testALineVoiceOverIsNotReportedOnHoldsPressesForThreeSecondsAtMost() {
        let turns = RowVoiceOverTarget.Turn.allCases
        XCTAssertEqual(turns, [.move, .moveAgain, .say, .letGo])
        XCTAssertEqual(turns.map(\.after), turns.map(\.after).sorted(), "each turn comes after the one before")
        XCTAssertEqual(turns.last?.after, 3)
        var target = RowVoiceOverTarget()
        _ = target.meets(from: stand(), to: stand(first))
        XCTAssertTrue(target.waits(target.cameUp))
        target.letGo()
        XCTAssertFalse(target.waits(target.cameUp))
        XCTAssertTrue(target.pressCounts(voiceOver: true))
    }

    /// The list's desk, with one line VoiceOver has to meet and one that is only said. The first is said in VoiceOver's
    /// place, so that nothing cuts it off, not even a swipe on to the yes before it ends.
    @MainActor
    func testALineSaidInVoiceOversPlaceIsNotCutOff() {
        let desk = RowDesk()
        var said: [AttributedString] = []
        desk.announce = { said.append($0) }
        let lost = "What is lost."
        let before = RowHeard(stand: stand(), meetWords: [:], statuses: [:])
        let now = RowHeard(
            stand: stand(first),
            meetWords: [first.id: lost],
            statuses: [first.id: RowStatus(key: first.key, words: lost), "other": RowStatus(key: "other", words: "What else.")]
        )
        XCTAssertEqual(desk.hears(from: before, to: now), first)
        XCTAssertEqual(said.count, 0, "nothing is said while VoiceOver is on its way to the line")
        XCTAssertFalse(desk.sendsVoiceOver(to: first, time: desk.voiceOver.cameUp, at: .say))
        let line = said.first { String($0.characters) == lost }
        XCTAssertEqual(line?.accessibilitySpeechAnnouncementPriority, .high, "nothing cuts the line off")
        XCTAssertFalse(desk.voiceOver.pressCounts(voiceOver: true), "no press counts yet")
        XCTAssertFalse(desk.sendsVoiceOver(to: first, time: desk.voiceOver.cameUp, at: .letGo))
        XCTAssertEqual(said.map { String($0.characters) }, [lost, "What else."], "the other line comes after it, and neither is said twice")
        XCTAssertEqual(said.last?.accessibilitySpeechAnnouncementPriority, .low, "the other line waits for it")
        XCTAssertTrue(desk.voiceOver.pressCounts(voiceOver: true))
    }

    func testALineThatComesBackWaitsItsOwnTime() {
        var target = RowVoiceOverTarget()
        _ = target.meets(from: stand(), to: stand(first))
        let before = target.cameUp
        XCTAssertTrue(target.waits(before), "it waits the first time it comes up")
        _ = target.meets(from: stand(first), to: stand())
        _ = target.meets(from: stand(), to: stand(first))
        XCTAssertFalse(target.waits(before), "a turn left from its first time")
        XCTAssertTrue(target.waits(target.cameUp))
    }

    /// A guard: a new page keeps the page's own order.
    func testALineThatComesWithItsPageIsLeftToThePage() {
        var target = RowVoiceOverTarget()
        let other = RowVoiceOverTarget.Stand(page: health, lines: [first])
        XCTAssertNil(target.meets(from: stand(), to: other))
        XCTAssertNil(target.meets(from: other, to: other), "the list's first drawing changes nothing")
        XCTAssertTrue(target.pressCounts(voiceOver: true))
    }

    func testALineThatGoesBeforeVoiceOverMetItWaitsNoMore() {
        var target = RowVoiceOverTarget()
        _ = target.meets(from: stand(), to: stand(first))
        XCTAssertNil(target.meets(from: stand(first), to: stand()))
        XCTAssertTrue(target.pressCounts(voiceOver: true))
        // It comes back: a new appearance.
        XCTAssertEqual(target.meets(from: stand(), to: stand(first)), first)
    }

    func testTheNextStepReplacesALineThatStillWaited() {
        var target = RowVoiceOverTarget()
        _ = target.meets(from: stand(), to: stand(plan))
        _ = target.meets(from: stand(plan), to: stand(second))
        XCTAssertNil(target.stands(on: plan.id), "the first line's turn has passed")
        XCTAssertFalse(target.pressCounts(voiceOver: true), "the line that came up last still waits")
        XCTAssertEqual(target.stands(on: second.id), second)
    }

    /// An element that answers for its identifier but is of no class that says so, as SwiftUI's own are.
    private final class QuietElement: NSObject {
        @objc let accessibilityIdentifier: String? = "line.quiet"
    }

    @MainActor
    func testTheIdentifierOfTheElementVoiceOverStandsOn() {
        let element = UIAccessibilityElement(accessibilityContainer: UIView())
        element.accessibilityIdentifier = "line.0"
        XCTAssertEqual(RowVoiceOverTarget.identifier(of: element), "line.0")
        XCTAssertEqual(RowVoiceOverTarget.identifier(of: QuietElement()), "line.quiet")
        XCTAssertNil(RowVoiceOverTarget.identifier(of: NSObject()))
        XCTAssertNil(RowVoiceOverTarget.identifier(of: nil))
    }
}
