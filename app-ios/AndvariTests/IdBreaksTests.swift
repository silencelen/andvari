import UIKit
import XCTest
@testable import Andvari

/// How an id's drawn text breaks over lines ([IdBreaks]): a hyphen is never a place to break, and a word joiner follows
/// each one; a server's address may break only after a slash or a full stop, and an email address or another id also
/// after an @ or an underscore; a part wider than a whole line may break after any character but a hyphen; the marks go
/// only into the drawn text, never into what is heard; and, laid out by the system at every width from 60 to 400 points
/// at the default and at the largest text size, a drawn address is never cut, no line of it but the last ends in a
/// hyphen, and, with its parts measured against the width, each of those lines ends after a slash or a full stop unless
/// it ends inside a label that cannot fit on one line.
final class IdBreaksTests: XCTestCase {
    /// The zero-width space, which lets a line break there.
    private static let breakMark: Unicode.Scalar = "\u{200B}"
    /// The word joiner, which keeps a line from breaking on either side of it.
    private static let joinMark: Unicode.Scalar = "\u{2060}"
    /// A server's address and an email address, each with a hyphen.
    private static let origin = "https://vault.andvari-pass.example"
    private static let email = "first-last@mail.example"
    /// Ids that hold every character either set of breaks names, and hyphens, one of them at the very end.
    private static let ids = [
        IdBreaksTests.origin,
        IdBreaksTests.email,
        "https://first_last@my-host.example:8443/a_b/c",
        "first_last-name@mail.example/x-y",
        "a-b-c-",
    ]
    /// An address shaped like a subdomain lookalike, with a hyphen in it: its first labels read as another site's whole
    /// address.
    private static let lookalike = "https://andvari-pass.com.evil.example"
    /// An address of 120 characters: the scheme, a host of six labels with hyphens in five of them, and a port.
    private static let longOrigin: String = "https://" + [
        "andvari-pass-self-hosted", "vault-cluster-node-07", "eu-west-1",
        "internal-network-zone", "example-hosting-provider", "com",
    ].joined(separator: ".") + ":8443"
    /// The addresses laid out at every width: the one above, one with many hyphens and a port, the lookalike, and the
    /// address of 120 characters.
    private static let laidOutOrigins = [
        IdBreaksTests.origin,
        "https://andvari-pass-eu-west-1.vault-host.example:8443/a-b",
        IdBreaksTests.lookalike,
        IdBreaksTests.longOrigin,
    ]
    /// How much wider than its measure a part may draw, as the view measures a part to know whether it fits: the view's
    /// own margin, RowIdWords.margin, which is private to the view and so copied here.
    private static let margin: CGFloat = 1.05
    /// The longest part the view takes to fit before it has measured the width it is offered.
    private static let unmeasuredLongest = 6
    /// The answers a view may give to whether a part fits on one line: always, never, and by length before it measures.
    private static let alwaysFits: (String) -> Bool = { _ in true }
    private static let neverFits: (String) -> Bool = { _ in false }
    private static let unmeasuredFits: (String) -> Bool = { $0.count <= IdBreaksTests.unmeasuredLongest }

    /// What the line-end reader finds wrong with the end of a line.
    private enum LineEndFault: String {
        case hyphen = "ends in a hyphen"
        case insideALabelThatFits = "ends inside a label that fits on one line, not after its slash or full stop"
    }

    /// A line the line-end reader finds at fault: what is wrong with its end, the line's number from 1, its text, and
    /// the label its end falls in.
    private struct FaultyLine {
        let fault: LineEndFault
        let number: Int
        let text: String
        let label: String
    }

    func testEveryHyphenIsFollowedByAWordJoinerAndNeverByABreakMark() {
        let drawnOrigin = IdBreaks.drawn(Self.origin, whole: true, breaks: IdBreaks.addressBreaks, fits: Self.alwaysFits)
        let drawnEmail = IdBreaks.drawn(Self.email, whole: true, breaks: IdBreaks.idBreaks, fits: Self.alwaysFits)
        XCTAssertEqual(drawnOrigin, "https://\u{200B}vault.\u{200B}andvari-\u{2060}pass.\u{200B}example", Self.visible(drawnOrigin))
        XCTAssertEqual(drawnEmail, "first-\u{2060}last@\u{200B}mail.\u{200B}example", Self.visible(drawnEmail))
        for drawn in [drawnOrigin, drawnEmail] {
            let scalars = Array(drawn.unicodeScalars)
            var hyphens = 0
            for i in scalars.indices where scalars[i] == "-" {
                hyphens += 1
                XCTAssertTrue(i + 1 < scalars.count && scalars[i + 1] == Self.joinMark, "a hyphen is not followed by a word joiner: \(Self.visible(drawn))")
                XCTAssertFalse(i + 1 < scalars.count && scalars[i + 1] == Self.breakMark, "a break mark follows a hyphen: \(Self.visible(drawn))")
                XCTAssertFalse(i + 2 < scalars.count && scalars[i + 2] == Self.breakMark, "a break mark follows a hyphen's word joiner: \(Self.visible(drawn))")
            }
            XCTAssertEqual(hyphens, 1, "the drawn id does not hold its one hyphen: \(Self.visible(drawn))")
        }
    }

    func testAnAddressBreaksOnlyAfterASlashOrAFullStop() {
        XCTAssertEqual(IdBreaks.addressBreaks, ["/", "."])
        let address = "https://first_last@my-host.example:8443/a_b/c"
        let drawn = IdBreaks.drawn(address, whole: true, breaks: IdBreaks.addressBreaks, fits: Self.alwaysFits)
        XCTAssertEqual(drawn, "https://\u{200B}first_last@my-\u{2060}host.\u{200B}example:8443/\u{200B}a_b/\u{200B}c", Self.visible(drawn))
        let before = Self.scalarsBeforeBreakMarks(drawn)
        XCTAssertFalse(before.isEmpty, "the address holds no break mark: \(Self.visible(drawn))")
        for scalar in before {
            XCTAssertTrue(scalar == "/" || scalar == ".", "a break mark follows \(scalar): \(Self.visible(drawn))")
        }
        let never: [Unicode.Scalar] = ["@", "_", "-"]
        for scalar in never {
            XCTAssertFalse(before.contains(scalar), "a break mark follows \(scalar): \(Self.visible(drawn))")
        }
    }

    func testAnIdBreaksAfterAnAtAnUnderscoreAFullStopOrASlashAndNeverAfterAHyphen() {
        XCTAssertEqual(IdBreaks.idBreaks, ["@", ".", "/", "_"])
        let id = "first_last-name@mail.example/x-y"
        let drawn = IdBreaks.drawn(id, whole: true, breaks: IdBreaks.idBreaks, fits: Self.alwaysFits)
        XCTAssertEqual(drawn, "first_\u{200B}last-\u{2060}name@\u{200B}mail.\u{200B}example/\u{200B}x-\u{2060}y", Self.visible(drawn))
        let before = Self.scalarsBeforeBreakMarks(drawn)
        XCTAssertEqual(before, ["_", "@", ".", "/"], "the break marks do not follow exactly the underscore, the @, the full stop and the slash: \(Self.visible(drawn))")
        XCTAssertFalse(before.contains("-"), "a break mark follows a hyphen: \(Self.visible(drawn))")
        // A hyphen is never a place to break, even where the set of breaks names it.
        XCTAssertEqual(IdBreaks.drawn("a-b", whole: true, breaks: ["-"], fits: Self.alwaysFits), "a-\u{2060}b")
        XCTAssertEqual(IdBreaks.drawn("a-b", whole: true, breaks: ["-"], fits: Self.neverFits), "a\u{200B}-\u{2060}b")
    }

    func testAPartWiderThanALineBreaksAfterEveryCharacterButAHyphenAndTheLast() {
        for id in Self.ids {
            for breaks in [IdBreaks.addressBreaks, IdBreaks.idBreaks] {
                let drawn = IdBreaks.drawn(id, whole: true, breaks: breaks, fits: Self.neverFits)
                XCTAssertEqual(drawn, Self.brokenAfterEveryCharacter(id), "\(id) does not break after every character but a hyphen and the last: \(Self.visible(drawn))")
            }
        }
    }

    func testThePlainTextOfADrawnIdIsTheIdItself() {
        XCTAssertEqual(IdBreaks.plain("a\u{200B}b\u{2060}c-\u{2060}d"), "abc-d")
        for id in Self.ids {
            for breaks in [IdBreaks.addressBreaks, IdBreaks.idBreaks] {
                for fits in [Self.alwaysFits, Self.neverFits, Self.unmeasuredFits] {
                    let drawn = IdBreaks.drawn(id, whole: true, breaks: breaks, fits: fits)
                    XCTAssertEqual(IdBreaks.plain(drawn), id, "the plain text of \(Self.visible(drawn)) is not the id itself")
                }
            }
        }
    }

    /// Each address, its parts measured against the width by the view's rule in the font the lines are laid out in,
    /// laid out by the system at every
    /// width from 60 to 400 points, at the default and at the largest text size, in a container of that width. The
    /// lines rebuild the drawn text, and every line but the last, read without the marks and spaces at its end, never
    /// ends in a hyphen and ends in a slash or a full stop, unless its end falls inside a label that the same measure
    /// takes not to fit on one line: the one place a break inside a label is allowed. The line-end reader is first
    /// shown, in the same run, to see both of these faults on the test's own contrast breakers.
    func testNoLineOfAMeasuredAddressEndsInAHyphenOrInsideALabelThatFits() {
        assertTheReaderSeesALabelWithoutItsFullStop()
        assertTheReaderSeesALineThatEndsInAHyphen()
        let sizes = Self.sizes()
        var misses: [String] = []
        var wrapped = false
        for origin in Self.laidOutOrigins {
            for size in sizes {
                for points in stride(from: 60, through: 400, by: 1) {
                    // The view's rule, with its margin (RowIdWords.margin, copied here as margin), in the font the lines
                    // are laid out in: the same closure draws the address and tells the reader which labels cannot fit
                    // on one line at this width.
                    let fits = Self.measuredFits(font: size.font, width: CGFloat(points))
                    let count = Self.layOutAndRead(
                        origin, drawing: "parts measured", fits: fits, readsLabels: true, size: size, points: points,
                        misses: &misses
                    )
                    wrapped = wrapped || count > 1
                }
            }
        }
        XCTAssertTrue(wrapped, "no drawn address took more than one line, so no line's end was read")
        assertNoMisses(misses)
    }

    /// Each address drawn as the view draws it before it has measured the width it is offered (a part of up to six
    /// characters taken to fit) and with every part taken to be too wide, laid out at every width from 60 to 400 points
    /// at both text sizes: the lines rebuild the drawn text, and no line but the last ends in a hyphen. Only these two
    /// rules are read here, not where a line ends in a label: these drawings break inside labels by design, the first
    /// because a part it holds by its length alone may be wider than a line, which the system then breaks anywhere, and
    /// the second because it breaks after every character. The first is read only from the width of the longest part it
    /// holds: it holds up to six characters whole, so it presumes a line at least that wide, and a line on an iPhone is
    /// far wider at any text size.
    func testNoLineOfAnAddressDrawnUnmeasuredOrWithEveryPartTooWideEndsInAHyphen() {
        assertTheReaderSeesALineThatEndsInAHyphen()
        let sizes = Self.sizes()
        let drawings: [(name: String, fits: (String) -> Bool, fromHeldWidth: Bool)] = [
            (name: "parts not measured yet", fits: Self.unmeasuredFits, fromHeldWidth: true),
            (name: "every part too wide", fits: Self.neverFits, fromHeldWidth: false),
        ]
        var misses: [String] = []
        var wrapped = false
        for origin in Self.laidOutOrigins {
            for size in sizes {
                let heldWidth = ceil(
                    (String(repeating: "0", count: Self.unmeasuredLongest) as NSString)
                        .size(withAttributes: [.font: size.font]).width * Self.margin
                )
                for points in stride(from: 60, through: 400, by: 1) {
                    for drawing in drawings {
                        if drawing.fromHeldWidth && CGFloat(points) < heldWidth {
                            continue
                        }
                        let count = Self.layOutAndRead(
                            origin, drawing: drawing.name, fits: drawing.fits, readsLabels: false, size: size, points: points,
                            misses: &misses
                        )
                        wrapped = wrapped || count > 1
                    }
                }
            }
        }
        XCTAssertTrue(wrapped, "no drawn address took more than one line, so no line's end was read")
        assertNoMisses(misses)
    }

    /// The address of 120 characters, drawn in each of the view's three ways and laid out at every width from 60 to 400
    /// points at both text sizes, always takes more than one line and is never cut: its lines rebuild the drawn text,
    /// and that text without its marks is the address itself.
    func testThe120CharacterOriginWrapsAndIsNeverCut() {
        let origin = Self.longOrigin
        XCTAssertEqual(origin.count, 120, origin)
        let sizes = Self.sizes()
        var misses: [String] = []
        for size in sizes {
            for points in stride(from: 60, through: 400, by: 1) {
                let width = CGFloat(points)
                let drawings: [(name: String, fits: (String) -> Bool)] = [
                    (name: "parts measured", fits: Self.measuredFits(font: size.font, width: width)),
                    (name: "parts not measured yet", fits: Self.unmeasuredFits),
                    (name: "every part too wide", fits: Self.neverFits),
                ]
                for drawing in drawings {
                    let drawn = IdBreaks.drawn(origin, whole: true, breaks: IdBreaks.addressBreaks, fits: drawing.fits)
                    let lines = Self.lines(of: drawn, font: size.font, width: width)
                    let place = "\(origin), \(size.name), \(points) pt wide, \(drawing.name)"
                    if lines.count < 2 {
                        misses.append("\(place): the address took one line: \(lines.map { Self.visible($0) })")
                    }
                    misses += Self.cuts(lines, drawn: drawn, origin: origin, place: place)
                }
            }
        }
        assertNoMisses(misses)
    }

    // MARK: - The line-end reader's contrasts

    /// The reader sees a line that ends on a label without its full stop. The test's own before-dot breaker, laid out
    /// at the default size, has a width at which its first line is exactly "https://andvari-pass.com"; there the reader
    /// finds that line ending inside the label "com.", which fits on one line.
    private func assertTheReaderSeesALabelWithoutItsFullStop() {
        let drawn = Self.brokenBeforeEachSlashAndFullStop(Self.lookalike)
        XCTAssertEqual(drawn, "https:\u{200B}/\u{200B}/andvari-pass\u{200B}.com\u{200B}.evil\u{200B}.example", Self.visible(drawn))
        let font = Self.defaultFont
        var shown = false
        var seen = false
        for points in stride(from: 60, through: 400, by: 1) {
            let width = CGFloat(points)
            let lines = Self.lines(of: drawn, font: font, width: width)
            guard lines.count > 1, Self.unmarked(lines[0]) == "https://andvari-pass.com" else {
                continue
            }
            shown = true
            let faults = Self.lineEndFaults(lines, address: Self.lookalike, fits: Self.measuredFits(font: font, width: width))
            if faults.contains(where: { $0.number == 1 && $0.fault == .insideALabelThatFits && $0.label == "com." }) {
                seen = true
                break
            }
        }
        XCTAssertTrue(shown, "at no width from 60 to 400 points is the first line of the before-dot breaker exactly https://andvari-pass.com")
        XCTAssertTrue(seen, "the line-end reader does not see the first line https://andvari-pass.com end inside the label com.")
    }

    /// The reader sees a line that ends in a hyphen. The test's own no-joiner breaker, laid out at the default size, has
    /// a width at which a line ends in the hyphen of "andvari-pass"; there the reader finds it.
    private func assertTheReaderSeesALineThatEndsInAHyphen() {
        let drawn = Self.brokenAfterEachSlashFullStopAndHyphen(Self.lookalike)
        XCTAssertEqual(drawn, "https:/\u{200B}/\u{200B}andvari-\u{200B}pass.\u{200B}com.\u{200B}evil.\u{200B}example", Self.visible(drawn))
        let font = Self.defaultFont
        var seen = false
        for points in stride(from: 60, through: 400, by: 1) {
            let width = CGFloat(points)
            let lines = Self.lines(of: drawn, font: font, width: width)
            let faults = Self.lineEndFaults(lines, address: Self.lookalike, fits: Self.measuredFits(font: font, width: width))
            if faults.contains(where: { $0.fault == .hyphen }) {
                seen = true
                break
            }
        }
        XCTAssertTrue(seen, "at no width from 60 to 400 points does the line-end reader see a line of the no-joiner breaker end in a hyphen")
    }

    /// Fails with the first 60 of [misses], and how many more there are, where there are any.
    private func assertNoMisses(_ misses: [String]) {
        let shown = misses.prefix(60).joined(separator: "\n")
        let more = misses.count > 60 ? "\n... and \(misses.count - 60) more" : ""
        XCTAssertTrue(misses.isEmpty, "\(misses.count) faults in the laid-out lines:\n" + shown + more)
    }

    // MARK: - Helpers

    /// The scalar before each break mark in [drawn], in order; a break mark at the very start stands for itself.
    private static func scalarsBeforeBreakMarks(_ drawn: String) -> [Unicode.Scalar] {
        let scalars = Array(drawn.unicodeScalars)
        var before: [Unicode.Scalar] = []
        for i in scalars.indices where scalars[i] == breakMark {
            before.append(i > 0 ? scalars[i - 1] : breakMark)
        }
        return before
    }

    /// [id] with a break mark after every character but the last, and a word joiner in place of it after a hyphen.
    private static func brokenAfterEveryCharacter(_ id: String) -> String {
        let scalars = Array(id.unicodeScalars)
        var out = ""
        for (i, scalar) in scalars.enumerated() {
            out.append(Character(scalar))
            if scalar == "-" {
                out.append(Character(joinMark))
            } else if i + 1 < scalars.count {
                out.append(Character(breakMark))
            }
        }
        return out
    }

    /// The fixed-width face at a footnote's default size, 13 points.
    private static var defaultFont: UIFont {
        UIFont.monospacedSystemFont(ofSize: 13, weight: .regular)
    }

    /// The text sizes an address is laid out in, each in the fixed-width face: a footnote's default size, and a
    /// footnote's size at the largest accessibility size.
    private static func sizes() -> [(name: String, font: UIFont)] {
        let largest = UITraitCollection(preferredContentSizeCategory: .accessibilityExtraExtraExtraLarge)
        let points = UIFont.preferredFont(forTextStyle: .footnote, compatibleWith: largest).pointSize
        return [
            (name: "the default size, 13 pt", font: Self.defaultFont),
            (name: "the largest accessibility size, \(points) pt", font: UIFont.monospacedSystemFont(ofSize: points, weight: .regular)),
        ]
    }

    /// The view's answer, once it has measured the width it is offered, to whether a part fits on one line [width]
    /// points wide in [font]: the part's width, widened by the view's margin ([margin], the view's RowIdWords.margin),
    /// is no more than the width.
    private static func measuredFits(font: UIFont, width: CGFloat) -> (String) -> Bool {
        return { part in
            (part as NSString).size(withAttributes: [.font: font]).width * IdBreaksTests.margin <= width
        }
    }

    /// Lays [origin] out as [IdBreaks] draws it with [fits], at [size] in a container [points] wide, and adds to
    /// [misses] what is wrong, each naming the address, the size, the width and the drawing: lines that do not rebuild
    /// the drawn text or the address itself, every line the reader finds ending in a hyphen, and, where [readsLabels],
    /// every line it finds ending inside a label that [fits] takes to fit. Returns how many lines the address took.
    private static func layOutAndRead(
        _ origin: String, drawing: String, fits: (String) -> Bool, readsLabels: Bool, size: (name: String, font: UIFont),
        points: Int, misses: inout [String]
    ) -> Int {
        let drawn = IdBreaks.drawn(origin, whole: true, breaks: IdBreaks.addressBreaks, fits: fits)
        let lines = Self.lines(of: drawn, font: size.font, width: CGFloat(points))
        let place = "\(origin), \(size.name), \(points) pt wide, \(drawing)"
        misses += Self.cuts(lines, drawn: drawn, origin: origin, place: place)
        for fault in Self.lineEndFaults(lines, address: origin, fits: fits) where readsLabels || fault.fault == .hyphen {
            misses.append("\(place): line \(fault.number) \(fault.fault.rawValue), in the label \(fault.label): \(Self.visible(fault.text))")
        }
        return lines.count
    }

    /// What is cut or added, at [place]: where [lines] do not rebuild [drawn], the text they were laid out from, and
    /// where their text without its marks is not [origin].
    private static func cuts(_ lines: [String], drawn: String, origin: String, place: String) -> [String] {
        var misses: [String] = []
        if lines.joined() != drawn {
            misses.append("\(place): the lines do not rebuild the drawn text: \(lines.map { Self.visible($0) })")
        }
        if Self.unmarked(lines.joined()) != origin {
            misses.append("\(place): the lines without their marks are not the address: \(lines.map { Self.visible($0) })")
        }
        return misses
    }

    /// This test's own reader of line ends, which never goes through [IdBreaks]: the faults at the ends of [lines], the
    /// lines [address] was laid out in. Each line but the last is read without the break marks, word joiners and spaces
    /// at its end. It is at fault where it ends in a hyphen, and where its end is not the end of a label while that
    /// label is one [fits] takes to fit on one line. Where a line ends in the address is told by
    /// counting the characters of the lines up to it without their marks; the labels are read by [labels].
    private static func lineEndFaults(_ lines: [String], address: String, fits: (String) -> Bool) -> [FaultyLine] {
        let scalars = Array(address.unicodeScalars)
        let ranges = Self.labels(of: scalars)
        var faults: [FaultyLine] = []
        var end = 0
        for (index, line) in lines.enumerated() where index + 1 < lines.count {
            end += Self.unmarked(line).unicodeScalars.count
            let range = ranges.first(where: { $0.contains(end - 1) }) ?? (0..<0)
            let label = Self.string(from: scalars[range])
            let last = Self.lastCharacter(of: line)
            if last == "-" {
                faults.append(FaultyLine(fault: .hyphen, number: index + 1, text: line, label: label))
            }
            let atLabelEnd = ranges.contains(where: { $0.upperBound == end })
            if last != nil, !atLabelEnd, fits(label) {
                faults.append(FaultyLine(fault: .insideALabelThatFits, number: index + 1, text: line, label: label))
            }
        }
        return faults
    }

    /// The labels of [address], as ranges of its characters: each label ends after a slash or a full stop that no other
    /// slash or full stop follows, so the two slashes of "https://" stay in one label, and the last label runs to the
    /// end. This is the rule's own reading of a label, never [IdBreaks].
    private static func labels(of address: [Unicode.Scalar]) -> [Range<Int>] {
        var found: [Range<Int>] = []
        var start = 0
        for i in address.indices where i + 1 < address.count {
            if Self.endsALabel(address[i]) && !Self.endsALabel(address[i + 1]) {
                found.append(start..<(i + 1))
                start = i + 1
            }
        }
        if start < address.count {
            found.append(start..<address.count)
        }
        return found
    }

    /// Whether a label may end after [scalar]: a slash or a full stop.
    private static func endsALabel(_ scalar: Unicode.Scalar) -> Bool {
        scalar == "/" || scalar == "."
    }

    /// The last character of [line] once the break marks, word joiners and spaces at its end are dropped, or nil where
    /// nothing else is left.
    private static func lastCharacter(of line: String) -> Unicode.Scalar? {
        var scalars = Array(line.unicodeScalars)
        while let last = scalars.last, last == breakMark || last == joinMark || last == " " {
            scalars.removeLast()
        }
        return scalars.last
    }

    /// [text] without its break marks and word joiners, as this test reads it, never through [IdBreaks].
    private static func unmarked(_ text: String) -> String {
        var out = ""
        for scalar in text.unicodeScalars where scalar != breakMark && scalar != joinMark {
            out.append(Character(scalar))
        }
        return out
    }

    /// The text of [scalars].
    private static func string(from scalars: ArraySlice<Unicode.Scalar>) -> String {
        var out = ""
        for scalar in scalars {
            out.append(Character(scalar))
        }
        return out
    }

    /// A contrast breaker fixed in this test, never [IdBreaks]: [origin] with a break mark before each slash and full
    /// stop and no word joiner, so a line may end on a label without its full stop.
    private static func brokenBeforeEachSlashAndFullStop(_ origin: String) -> String {
        var out = ""
        for scalar in origin.unicodeScalars {
            if scalar == "/" || scalar == "." {
                out.append(Character(breakMark))
            }
            out.append(Character(scalar))
        }
        return out
    }

    /// A contrast breaker fixed in this test, never [IdBreaks]: [origin] with a break mark after each slash, full stop
    /// and hyphen and no word joiner, so a line may end in a hyphen.
    private static func brokenAfterEachSlashFullStopAndHyphen(_ origin: String) -> String {
        var out = ""
        for scalar in origin.unicodeScalars {
            out.append(Character(scalar))
            if scalar == "/" || scalar == "." || scalar == "-" {
                out.append(Character(breakMark))
            }
        }
        return out
    }

    /// The text of each line the system lays [drawn] out in, set in [font] in a container [width] points wide with no
    /// padding at its sides.
    private static func lines(of drawn: String, font: UIFont, width: CGFloat) -> [String] {
        let storage = NSTextStorage(attributedString: NSAttributedString(string: drawn, attributes: [.font: font]))
        let manager = NSLayoutManager()
        storage.addLayoutManager(manager)
        let container = NSTextContainer(size: CGSize(width: width, height: .greatestFiniteMagnitude))
        container.lineFragmentPadding = 0
        manager.addTextContainer(container)
        let text = storage.string as NSString
        var lines: [String] = []
        manager.enumerateLineFragments(forGlyphRange: manager.glyphRange(for: container)) { _, _, _, glyphs, _ in
            let characters = manager.characterRange(forGlyphRange: glyphs, actualGlyphRange: nil)
            lines.append(text.substring(with: characters))
        }
        return lines
    }

    /// [text] with each break mark and word joiner written out, so a failure shows where they stand.
    private static func visible(_ text: String) -> String {
        var out = ""
        for scalar in text.unicodeScalars {
            if scalar == breakMark {
                out += "<200B>"
            } else if scalar == joinMark {
                out += "<2060>"
            } else {
                out.append(Character(scalar))
            }
        }
        return out
    }
}
