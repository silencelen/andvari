import XCTest

/// What one accessibility audit found, kept while the audit runs: the audit hands each issue to its handler, and the
/// issues are read once the audit has ended.
private final class AccessibilityAuditFindings {
    var issues: [XCUIAccessibilityAuditIssue] = []
}

/// The accessibility audit of the screen on show, written down as text for the people who read the results. What it
/// finds never fails a test; an app that is not in front for it does.
extension UITestCase {
    /// What the audit checks: contrast, elements a reader cannot find, hit areas, descriptions, clipped text and traits.
    /// The Dynamic Type check is left out: it may change the app's text size while it runs, which would move the screen
    /// under the test's next step. The largest text size is pictured and audited in looks of its own.
    static let accessibilityAuditTypes: XCUIAccessibilityAuditType = [
        .contrast, .elementDetection, .hitRegion, .sufficientElementDescription, .textClipped, .trait,
    ]

    /// Audits the screen on show with XCUITest's `performAccessibilityAudit(for:_:)` and writes what it found as text, to
    /// `ax-audit/<Class>.<test>__<name>.txt` in the out folder (a later try of the same test writes `__try2`, `__try3` and
    /// on, so no try writes over another's) and to an attachment of the same text. The test log gets one line:
    /// `AX audit <name>: <n> findings`. Each finding is one line: its type, its short description, and the element it
    /// names, read from one snapshot: the element's identifier, label, type and frame. An element's value is never
    /// written, as a field can hold a test's secret, and nor is the label of an element whose words may show one: only
    /// that label's length is written (`accessibilityLabelWithheld`). The file is written when nothing was found too, and
    /// says so.
    ///
    /// What the audit finds never fails the test or throws out of it: the issue handler keeps every issue and answers
    /// that it is handled, so the audit records no failure for it; an error the audit throws is caught and written as a
    /// line of the file; an element that cannot be read is written as such; and a write that fails is passed over.
    ///
    /// An app that is not in front does fail the test, at [file] and [line], the caller's own by default: the audit is
    /// of a screen of the app, so an app that is not in front before the audit, or no longer in front after it, has
    /// ended or left the screen, and a test must not pass on that. Such a screen is not audited (or what the audit found
    /// before the app left is kept), the file and the log line give the app's state, and the test fails once both are
    /// written, saying that the app's process is gone where that state is one in which it does not stand
    /// ([goneProcessWords]). This holds whether or not [reason] is given.
    ///
    /// Where [reason] is given and the app is in front, the screen is not audited, and the file and the log line say
    /// why. Returns the seconds this took, the reading of every finding's element and the writing included, so a caller
    /// can hold its audits to a share of its test's time.
    @discardableResult
    func auditAccessibility(_ name: String, notRun reason: String? = nil, file: StaticString = #filePath, line: UInt = #line) -> TimeInterval {
        let started = Date()
        let safeName = String(name.map { $0.isLetter || $0.isNumber || $0 == "-" ? $0 : "-" })
        let found = AccessibilityAuditFindings()
        let stateBefore = app.state
        var stopped: String?
        if stateBefore != .runningForeground {
            stopped = "Not audited: the app is not in front (state \(stateBefore.rawValue))."
        } else if let reason {
            stopped = "Not audited: \(reason)."
        } else {
            do {
                // UI tests run on the main thread. This says so to the compiler, whatever isolation the SDK gives the
                // audit.
                try MainActor.assumeIsolated {
                    try app.performAccessibilityAudit(for: UITestCase.accessibilityAuditTypes) { issue in
                        found.issues.append(issue)
                        return true
                    }
                }
            } catch {
                stopped = "The audit stopped with an error: \(UITestCase.oneAuditLine(error.localizedDescription))"
            }
        }
        // Read again once the audit has run: an app that ended or left the front while it ran fails the test too.
        let stateAfter = stateBefore == .runningForeground ? app.state : stateBefore
        if stateBefore == .runningForeground && stateAfter != .runningForeground {
            stopped = (stopped.map { $0 + " " } ?? "") + "The app is not in front once the audit has run (state \(stateAfter.rawValue))."
        }
        var lines = [
            "Accessibility audit \(safeName) of \(Recorder.name(of: self))",
            "Checks: \(UITestCase.accessibilityAuditTypeName(UITestCase.accessibilityAuditTypes))",
        ]
        if let stopped {
            lines.append(stopped)
        }
        lines.append(found.issues.isEmpty ? "No findings." : "Findings: \(found.issues.count)")
        lines += found.issues.map { UITestCase.accessibilityAuditLine($0) }
        let text = lines.joined(separator: "\n") + "\n"

        let attachment = XCTAttachment(string: text)
        attachment.name = "ax-audit__" + safeName + ".txt"
        attachment.lifetime = .keepAlways
        add(attachment)
        if let directory = Recorder.outDirectory {
            let folder = directory.appendingPathComponent("ax-audit", isDirectory: true)
            try? FileManager.default.createDirectory(at: folder, withIntermediateDirectories: true)
            let stem = Recorder.name(of: self) + "__" + safeName
            var file = folder.appendingPathComponent(stem + ".txt")
            var number = 2
            while FileManager.default.fileExists(atPath: file.path) && number < 100 {
                file = folder.appendingPathComponent(stem + "__try\(number).txt")
                number += 1
            }
            try? text.write(to: file, atomically: true, encoding: .utf8)
        }
        let note = stopped.map { "; " + $0 } ?? ""
        print("AX audit \(safeName): \(found.issues.count) findings\(note)")
        if stateAfter != .runningForeground {
            // The state read for this failure: where the process does not stand in it, the failure says that it is gone.
            let gone = goneProcessWords(stateAfter).map { "; " + $0 } ?? ""
            XCTFail("the accessibility audit \(safeName) found the app not in front (state \(stateAfter.rawValue)): it has ended or left the screen\(gone)", file: file, line: line)
        }
        return Date().timeIntervalSince(started)
    }

    /// One finding as one line: its type, its short description, and the element it names, read from one snapshot
    /// (identifier, label, type and frame), never its value, and its label only as a length where that label is withheld
    /// (`accessibilityLabelWithheld`). A snapshot that cannot be read throws, and is written so.
    private static func accessibilityAuditLine(_ issue: XCUIAccessibilityAuditIssue) -> String {
        let head = "\(accessibilityAuditTypeName(issue.auditType)) | \(oneAuditLine(issue.compactDescription))"
        guard let element = issue.element else { return "\(head) | no element" }
        guard let seen = try? element.snapshot() else { return "\(head) | the element could not be read" }
        let id = oneAuditLine(seen.identifier)
        let label = accessibilityLabelWithheld(seen.identifier)
            ? "label withheld (\(seen.label.count) characters)"
            : "label \"\(oneAuditLine(seen.label))\""
        let type = accessibilityElementTypeName(seen.elementType)
        return "\(head) | id \"\(id)\" | \(label) | \(type) | frame \(seen.frame)"
    }

    /// Whether the label of the element [identifier] names is withheld from the file, as its words may be a secret the
    /// element shows: a field's value (an identifier that ends with ".value"), the one-time code (one that starts with
    /// "vault.item.code"), and anything of a recovery kit (one that holds "kit", in any case). The files are kept where
    /// anyone can read them.
    private static func accessibilityLabelWithheld(_ identifier: String) -> Bool {
        identifier.hasSuffix(".value") || identifier.hasPrefix("vault.item.code")
            || identifier.lowercased().contains("kit")
    }

    /// The names of the checks in [types], or its raw value where it holds none of them.
    private static func accessibilityAuditTypeName(_ types: XCUIAccessibilityAuditType) -> String {
        let named: [(XCUIAccessibilityAuditType, String)] = [
            (.contrast, "contrast"), (.elementDetection, "element detection"), (.hitRegion, "hit region"),
            (.sufficientElementDescription, "element description"), (.textClipped, "clipped text"), (.trait, "trait"),
        ]
        let names = named.filter { types.contains($0.0) }.map { $0.1 }
        return names.isEmpty ? "audit type \(types.rawValue)" : names.joined(separator: ", ")
    }

    /// The name of an element's type, or its raw value for a type not named here.
    private static func accessibilityElementTypeName(_ type: XCUIElement.ElementType) -> String {
        switch type {
        case .other: return "other"
        case .application: return "application"
        case .window: return "window"
        case .group: return "group"
        case .alert: return "alert"
        case .sheet: return "sheet"
        case .button: return "button"
        case .link: return "link"
        case .staticText: return "staticText"
        case .textField: return "textField"
        case .secureTextField: return "secureTextField"
        case .textView: return "textView"
        case .searchField: return "searchField"
        case .image: return "image"
        case .icon: return "icon"
        case .cell: return "cell"
        case .`switch`: return "switch"
        case .toggle: return "toggle"
        case .segmentedControl: return "segmentedControl"
        case .slider: return "slider"
        case .picker: return "picker"
        case .menu: return "menu"
        case .menuItem: return "menuItem"
        case .navigationBar: return "navigationBar"
        case .toolbar: return "toolbar"
        case .tabBar: return "tabBar"
        case .statusBar: return "statusBar"
        case .scrollView: return "scrollView"
        case .collectionView: return "collectionView"
        case .table: return "table"
        case .activityIndicator: return "activityIndicator"
        case .progressIndicator: return "progressIndicator"
        case .pageIndicator: return "pageIndicator"
        case .keyboard: return "keyboard"
        case .key: return "key"
        case .webView: return "webView"
        default: return "type \(type.rawValue)"
        }
    }

    /// [text] on one line: each line break becomes a space, so a finding never takes more than one line of the file.
    private static func oneAuditLine(_ text: String) -> String {
        text.components(separatedBy: .newlines).joined(separator: " ")
    }
}
