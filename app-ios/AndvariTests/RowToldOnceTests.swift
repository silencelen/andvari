import XCTest
@testable import Andvari

/// What VoiceOver says of the notices that came up by themselves (`RowToldOnce`): each line once while the app runs, by
/// its key, whichever page shows it first. A line with another key is said too, and lines that come up together are
/// said in the list's order.
final class RowToldOnceTests: XCTestCase {
    private func line(_ key: String, _ words: String) -> RowToldOnce.Line {
        RowToldOnce.Line(key: key, words: words)
    }

    func testANoticeIsToldOnce() {
        var told = RowToldOnce()
        XCTAssertEqual(told.next(of: [line("waiting.1", "It went through after all.")]), ["It went through after all."])
        // The same notice on another page, or after a lock: its key is the same.
        XCTAssertEqual(told.next(of: [line("waiting.1", "It went through after all.")]), [])
    }

    func testAnotherNoticeInTheSameWordsIsTold() {
        var told = RowToldOnce()
        _ = told.next(of: [line("waiting.1", "It went through after all.")])
        XCTAssertEqual(
            told.next(of: [line("waiting.1", "It went through after all."), line("waiting.2", "It went through after all.")]),
            ["It went through after all."]
        )
    }

    func testANoticeThatGoesAndComesBackIsNotToldAgain() {
        var told = RowToldOnce()
        XCTAssertEqual(told.next(of: [line("waiting.1", "It went through after all.")]), ["It went through after all."], "it is said the first time")
        XCTAssertEqual(told.next(of: []), [])
        XCTAssertEqual(told.next(of: [line("waiting.1", "It went through after all.")]), [])
    }

    func testTheLinesAreToldInTheListsOrder() {
        var told = RowToldOnce()
        _ = told.next(of: [line("b", "second")])
        XCTAssertEqual(told.next(of: [line("c", "first"), line("b", "second"), line("a", "third")]), ["first", "third"])
        var other = RowToldOnce()
        _ = other.next(of: [line("b", "second")])
        XCTAssertEqual(other.next(of: [line("a", "third"), line("b", "second"), line("c", "first")]), ["third", "first"], "they are said in the order they are drawn")
    }
}
