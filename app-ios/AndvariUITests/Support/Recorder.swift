import Foundation
import XCTest

/// What the job reads afterwards: one entry per try of a test with its status, failure text, the kinds of its issues
/// and the screenshots it took. A retried test has one entry per try, in the order the tries ran.
/// Written to `UITEST_OUT_DIR/uitest-summary.json` when every try starts and when it finishes, so a run that dies keeps
/// what it had: from its start until it finishes, a try stands in the file as failed with [unfinishedMessage].
/// xcodebuild starts a new test runner after a crash or a timeout; the new runner reads the file back and adds to it,
/// so the folder must not hold a summary of another run when a run starts.
final class Recorder: NSObject, XCTestObservation {
    static let shared = Recorder()

    /// The message a try keeps in the file when it never finishes: the test runner stopped during it, which is a crash
    /// or a timeout. uitest/summarize.py looks for this text.
    static let unfinishedMessage = "did not finish: the test runner stopped during this try (a crash or a timeout)"

    /// One issue of a try: its XCTIssue type as a stable string, and whether its source location is a file of this test
    /// bundle. An issue that XCTest raises on its own, such as a crash or a lost connection, has no location here.
    private struct IssueKind: Codable {
        var type: String
        var inBundle: Bool
    }

    private struct Entry: Codable {
        var test: String
        var status: String
        var message: String?
        var seconds: Double
        var screenshots: [String]
        /// The kinds of the issues behind [message], in the same order; empty for a try that did not fail. Files written
        /// before the kinds were kept lack it, so it is optional.
        var issues: [IssueKind]?
    }

    private var entries: [Entry] = []
    private var failures: [String: [String]] = [:]
    private var issueKinds: [String: [IssueKind]] = [:]
    private var skips: [String: String] = [:]
    private var shots: [String: [String]] = [:]
    private var starts: [String: Int] = [:]
    /// Where in [entries] the try of each test that has started and not finished stands.
    private var unfinished: [String: Int] = [:]
    private var registered = false

    /// The directory on the Mac that runs the simulator. A simulator process can write there.
    static var outDirectory: URL? {
        guard let path = ProcessInfo.processInfo.environment["UITEST_OUT_DIR"], !path.isEmpty else { return nil }
        return URL(fileURLWithPath: path, isDirectory: true)
    }

    private static var summaryFile: URL? {
        outDirectory?.appendingPathComponent("uitest-summary.json")
    }

    func register() {
        guard !registered else { return }
        registered = true
        readEarlierEntries()
        XCTestObservationCenter.shared.addTestObserver(self)
    }

    static func name(of test: XCTestCase) -> String {
        // "-[T1AppFlowTests test01_FirstLaunch]" -> "T1AppFlowTests.test01_FirstLaunch"
        test.name
            .trimmingCharacters(in: CharacterSet(charactersIn: "-[]"))
            .replacingOccurrences(of: " ", with: ".")
    }

    /// How many times this process has started [test], this start included. The recorder lives as long as the test
    /// runner's process, so this counts the tries of a case only where the tries share one process.
    func noteStart(of test: XCTestCase) -> Int {
        let name = Recorder.name(of: test)
        starts[name, default: 0] += 1
        return starts[name] ?? 1
    }

    func noteScreenshot(_ file: String, for test: XCTestCase) {
        shots[Recorder.name(of: test), default: []].append(file)
    }

    func noteSkip(_ reason: String, for test: XCTestCase) {
        skips[Recorder.name(of: test)] = reason
    }

    func testCase(_ testCase: XCTestCase, didRecord issue: XCTIssue) {
        var text = issue.compactDescription
        var inBundle = false
        if let location = issue.sourceCodeContext.location {
            text += " (\(location.fileURL.lastPathComponent):\(location.lineNumber))"
            inBundle = location.fileURL.path.contains("/AndvariUITests/")
        }
        let name = Recorder.name(of: testCase)
        failures[name, default: []].append(text)
        issueKinds[name, default: []].append(IssueKind(type: Recorder.typeName(of: issue.type), inBundle: inBundle))
    }

    func testCaseWillStart(_ testCase: XCTestCase) {
        // Stands as failed until the try finishes: a runner that crashes or is stopped at a time limit never says so.
        let name = Recorder.name(of: testCase)
        unfinished[name] = entries.count
        entries.append(Entry(test: name, status: "failed", message: Recorder.unfinishedMessage, seconds: 0, screenshots: [], issues: []))
        write()
    }

    func testCaseDidFinish(_ testCase: XCTestCase) {
        let name = Recorder.name(of: testCase)
        let run = testCase.testRun
        let status: String
        var message: String?
        var issues: [IssueKind] = []
        if run?.hasBeenSkipped == true {
            status = "skipped"
            message = skips[name] ?? "skipped"
        } else if run?.hasSucceeded == true {
            status = "passed"
        } else {
            status = "failed"
            // XCTest appends whole UI trees to some failures; the result bundle keeps them.
            message = failures[name]?.map { String($0.prefix(1500)) }.joined(separator: "\n") ?? "failed"
            issues = issueKinds[name] ?? []
        }
        let entry = Entry(test: name, status: status, message: message, seconds: run?.totalDuration ?? 0, screenshots: shots[name] ?? [], issues: issues)
        if let index = unfinished.removeValue(forKey: name), index < entries.count, entries[index].test == name {
            entries[index] = entry
        } else {
            entries.append(entry)
        }
        write()
    }

    /// The issue's type as a stable string; a type that a later XCTest adds reads "unknown".
    private static func typeName(of type: XCTIssue.IssueType) -> String {
        switch type {
        case .assertionFailure: return "assertionFailure"
        case .thrownError: return "thrownError"
        case .uncaughtException: return "uncaughtException"
        case .performanceRegression: return "performanceRegression"
        case .system: return "system"
        case .unmatchedExpectedFailure: return "unmatchedExpectedFailure"
        @unknown default: return "unknown"
        }
    }

    /// The tries that the runners before this one wrote, when xcodebuild started this runner after a crash or a timeout.
    private func readEarlierEntries() {
        guard let file = Recorder.summaryFile,
              let data = try? Data(contentsOf: file),
              let earlier = try? JSONDecoder().decode([Entry].self, from: data) else { return }
        entries = earlier + entries
    }

    private func write() {
        guard let directory = Recorder.outDirectory, let file = Recorder.summaryFile else { return }
        let encoder = JSONEncoder()
        encoder.outputFormatting = [.prettyPrinted, .sortedKeys, .withoutEscapingSlashes]
        guard let data = try? encoder.encode(entries) else { return }
        try? FileManager.default.createDirectory(at: directory, withIntermediateDirectories: true)
        try? data.write(to: file, options: .atomic)
    }
}
