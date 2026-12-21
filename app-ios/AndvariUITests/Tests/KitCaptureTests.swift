import CoreImage
import UIKit
import XCTest

/// The recovery kit never goes to a screen recording, a mirrored or AirPlay screen, or a screenshot without a word.
///
/// The kit (its groups, and its QR picture) replaces the master password together with the account's email and server,
/// so a copy of it in a recording or in Photos and iCloud Photos is a copy of the account. While the screen is
/// captured (recorded, mirrored, or shown over AirPlay: what UIScreen's isCaptured and the scene's capture state
/// report), every view that shows the kit gives way to one line, and the kit's groups and its picture are gone from the
/// page: from its accessibility tree and from what is on screen, at every place the kit is shown. The press that prints
/// the kit is not offered either, and a print panel open over the kit, whose preview shows the kit's page, closes when
/// the capture begins. When the capture ends, the same kit is back with its print press. Kit text the person types (the
/// groups typed back on the kit's check, the kit typed at sign-in with the kit) is masked while the screen is captured,
/// with no eye that shows it and no Copy. A screenshot taken while the kit is shown is followed by one line on the kit's
/// page, once; a screenshot of another page, of the kit's check where no kit is shown, or of the kit's cover, says
/// nothing. The kit's groups can be neither selected nor copied, captured or not. The press that prints the kit keeps
/// working while the screen is not captured.
///
/// The app is a Debug build that links the debug Kotlin framework, drawn over a made-up account and its made-up kit (as
/// DemoPicturesTests draws over the demo vault). The capture state and the screenshot reach it through KitCaptureSeam;
/// nothing else in this file names a part of the app that is not on screen. The kit's groups are read off the page
/// only to prove they are gone, and never written into a message.
///
/// The file's name does not begin with N, so the three parts of the UI-test workflow, which link the release framework,
/// never run it.
final class KitCaptureTests: UITestCase {
    /// The line that stands in the kit's place while the screen is captured.
    static let coverLine = "Your recovery kit is hidden while your screen is recorded or shown on another screen."

    /// The line on the kit's page after a screenshot of it.
    static let screenshotLine = "That screenshot is a copy of your recovery kit, and it may already be in Photos or iCloud. "
        + "With it alone, someone could take over your account, even with two-step sign-in on. "
        + "Delete it from Photos, including Recently Deleted, then print the kit and keep the paper somewhere safe."

    /// The prefix of the kit's ids before the vault opens, as the shared code names them (IphoneKitRows).
    private static let journeyPrefix = "kit."
    /// The made-up vault of a Debug build, signed in and open: a page with no kit.
    private static let demoVaultArgument = "-AndvariDemoVault"
    /// The made-up first run of a Debug build, signed out: the way to the sign-in with the kit.
    private static let demoFirstRunArgument = "-AndvariDemoFirstRun"
    /// A made-up group typed into the kit's fields: it holds a 0 and a 1, which no group of the made-up kit holds.
    private static let typedGroup = "0101"
    private static let english = ["-AppleLanguages", "(en)", "-AppleLocale", "en_US"]

    override func setUp() {
        super.setUp()
        // What an earlier case left set is not this case's state.
        KitCaptureSeam.setCaptured(false)
    }

    override func tearDown() {
        KitCaptureSeam.setCaptured(false)
        super.tearDown()
    }

    // MARK: - While the screen is captured, the kit is covered

    /// The kit made in Settings, over the open vault.
    func test01_TheKitMadeInSettingsIsCoveredWhileTheScreenIsCaptured() {
        coveredWhileCaptured(.settings)
    }

    /// A new account's first kit, right after sign-up. (The same rows are drawn for a kit made at the first sign-in of an
    /// account that never saved one, for the first kit after a server's setup, and for a kit the device could not keep.)
    func test02_TheKitAfterSignUpIsCoveredWhileTheScreenIsCaptured() {
        coveredWhileCaptured(.signUp)
        placeIsBeforeTheVault(.signUp)
    }

    /// The new kit right after a recovery with the kit.
    func test03_TheKitAfterARecoveryIsCoveredWhileTheScreenIsCaptured() {
        coveredWhileCaptured(.recovery)
        placeIsBeforeTheVault(.recovery)
    }

    /// A screen that is already being recorded when the kit's page opens: the kit is never drawn, not even for a moment,
    /// and comes once the capture ends.
    func test04_AKitOpenedWhileTheScreenIsAlreadyCapturedIsNeverDrawn() {
        let place = KitCaptureSeam.Place.settings
        let prefix = KitCaptureSeam.idPrefix(place)
        let groups = element(prefix + "groups")
        let cover = labelled(Self.coverLine).firstMatch
        XCTAssertTrue(KitCaptureSeam.setCaptured(true), "the capture state could not be set")
        launch(KitCaptureSeam.launchArguments(place))
        var covered = false
        let deadline = Date().addingTimeInterval(60)
        while Date() < deadline {
            if groups.exists {
                dumpTree(app, as: "kit-capture-drawn-at-launch")
                XCTFail("the kit's groups were drawn while the screen was captured from before the launch")
                return
            }
            if cover.exists {
                covered = true
                break
            }
            Thread.sleep(forTimeInterval: 0.2)
        }
        if !covered {
            dumpTree(app, as: "kit-capture-nothing-at-launch")
            XCTFail("neither the kit nor the line in its place came within 60 s of a launch over the made-up kit; this needs a Debug build linking the debug framework; on show: \(newScreenOnShow())")
            return
        }
        // The cover stands for a while and the kit does not come through it.
        for _ in 0..<10 {
            XCTAssertFalse(groups.exists, "the kit's groups came while the screen stayed captured")
            Thread.sleep(forTimeInterval: 0.3)
        }
        XCTAssertFalse(element(prefix + "print").exists, "the kit's print press is offered while the screen is captured")
        XCTAssertTrue(noCodeAnywhere(), "a QR picture is on screen while the screen is captured")
        KitCaptureSeam.setCaptured(false)
        XCTAssertTrue(waitUntil(20, { groups.exists }), "the kit did not come once the capture ended")
        XCTAssertTrue(waitUntil(10, { self.element(prefix + "print").exists }), "the kit's print press did not come once the capture ended")
        XCTAssertFalse(groupTexts(prefix).isEmpty, "the kit came back without its groups")
        XCTAssertTrue(bringPictureIntoView(prefix), "the kit's QR picture did not come once the capture ended")
    }

    /// The system's print panel, whose preview draws the kit's printed page, is open over the kit when the capture
    /// begins: it closes, and the kit's page is covered. Once the capture ends, the kit and its print press are back.
    func test05_APrintPanelOverTheKitClosesWhenTheScreenIsCaptured() {
        guard let prefix = openKit(.settings), let groups = kitDrawn(prefix) else { return }
        guard openPrintPanel(prefix, "before the capture") else { return }
        XCTAssertTrue(KitCaptureSeam.setCaptured(true), "the capture state could not be set")
        let closed = waitUntil(10, { !self.printPanelOpen })
        if !closed {
            dumpTree(app, as: "kit-capture-print-panel-stays")
        }
        XCTAssertTrue(closed, "the print panel, whose preview shows the kit's page, stayed open while the screen is captured")
        requireCover("with the print panel closed")
        kitIsGone(prefix, groups, "with the print panel closed")
        KitCaptureSeam.setCaptured(false)
        kitIsBack(prefix, groups, "after the print panel closed")
        if openPrintPanel(prefix, "after the capture") {
            closePrintPanel()
            kitStillStands(prefix, groups, "after the print panel closed again")
        }
    }

    // MARK: - A screenshot of the kit

    /// A screenshot of the kit made in Settings: the line, word for word, on the kit's page, beside the kit; a second
    /// screenshot does not add a second line.
    func test10_AScreenshotOfTheKitMadeInSettingsShowsTheLineOnceOnItsPage() {
        screenshotOfTheKit(.settings)
    }

    /// A screenshot of a new account's first kit, right after sign-up.
    func test11_AScreenshotOfTheKitAfterSignUpShowsTheLineOnceOnItsPage() {
        screenshotOfTheKit(.signUp)
        placeIsBeforeTheVault(.signUp)
    }

    /// A screenshot of the open vault's list, where no kit is shown: no line.
    func test12_AScreenshotOfTheVaultListShowsNoLine() {
        launch([Self.demoVaultArgument])
        if !waitUntil(60, { self.currentNewScreen() == .vaultList }) {
            dumpTree(app, as: "kit-capture-no-demo-vault")
            XCTFail("the made-up vault is not on show: no vault list within 60 s of a launch with \(Self.demoVaultArgument); on show: \(newScreenOnShow())")
            return
        }
        noLineAfterAScreenshot("the vault list")
        // Last, a check that finds something: an app that ended after the screenshot shows no line either.
        XCTAssertTrue(waitUntil(10, { self.currentNewScreen() == .vaultList }), "the vault list no longer stands after its screenshot; on show: \(newScreenOnShow())")
    }

    /// A screenshot of the kit's check, reached by the press on from the kit, where the kit itself is no longer shown:
    /// no line.
    func test13_AScreenshotOfTheKitsCheckShowsNoLine() {
        guard let prefix = openKit(.settings), kitDrawn(prefix) != nil else { return }
        let next = element(prefix + "savedNext")
        _ = reachNewRow(next)
        next.tap()
        let confirm = element(prefix + "confirm")
        if !waitUntil(20, { confirm.exists }) {
            dumpTree(app, as: "kit-capture-no-check")
            XCTFail("the kit's check did not come within 20 s of the press on from the kit")
            return
        }
        XCTAssertFalse(element(prefix + "groups").exists, "the kit's groups still stand on its check")
        noLineAfterAScreenshot("the kit's check")
        // Last, a check that finds something: an app that ended after the screenshot shows no line either.
        XCTAssertTrue(waitUntil(10, { confirm.exists }), "the kit's check no longer stands after its screenshot; on show: \(newScreenOnShow())")
    }

    /// A screenshot while the screen is captured and the kit already covered: the screenshot holds no kit, so no line,
    /// neither while the cover stands nor once the capture ended and the kit is back.
    func test14_AScreenshotWhileTheKitIsCoveredShowsNoLine() {
        guard let prefix = openKit(.settings), let groups = kitDrawn(prefix) else { return }
        XCTAssertTrue(KitCaptureSeam.setCaptured(true), "the capture state could not be set")
        requireCover("before the screenshot")
        kitIsGone(prefix, groups, "before the screenshot")
        noLineAfterAScreenshot("the covered kit")
        requireCover("after the screenshot of the covered kit")
        KitCaptureSeam.setCaptured(false)
        kitIsBack(prefix, groups, "after the screenshot of the cover")
        let start = app.descendants(matching: .any).matching(NSPredicate(format: "label BEGINSWITH %@", "That screenshot is a copy")).firstMatch
        XCTAssertFalse(waitUntil(3, { start.exists }), "the line of a screenshot of the kit came once the kit was back, for a screenshot of its cover")
        kitStillStands(prefix, groups, "after the screenshot of the cover")
    }

    // MARK: - Nothing of the kit is copied

    /// The kit's groups are text to read and copy by hand: a long press on a group offers no Copy, the general
    /// pasteboard does not change, and the kit's page has no press that copies.
    func test20_TheKitsGroupsCannotBeCopied() {
        guard let prefix = openKit(.settings), let groups = kitDrawn(prefix), let first = groups.first else { return }
        // Presses only: a line of the page may speak of a copy (what printing hands over), and that is no way to copy.
        let copies = app.buttons.matching(NSPredicate(
            format: "identifier BEGINSWITH %@ AND label CONTAINS[c] %@", prefix, "copy"
        ))
        XCTAssertEqual(copies.count, 0, "the kit's page has a press that copies")
        let before = UIPasteboard.general.changeCount
        let cell = element(prefix + "groups").staticTexts.matching(NSPredicate(format: "label == %@", first)).firstMatch
        _ = reachNewRow(element(prefix + "groups"))
        XCTAssertTrue(cell.exists, "the kit's first group is not on its page")
        cell.press(forDuration: 1.2)
        XCTAssertFalse(waitUntil(3, { self.copyOffered }), "a long press on a group of the kit offers Copy")
        cell.doubleTap()
        XCTAssertFalse(waitUntil(3, { self.copyOffered }), "a double tap on a group of the kit offers Copy")
        XCTAssertEqual(UIPasteboard.general.changeCount, before, "the general pasteboard changed on the kit's page")
        // Last, the check that found the group before the presses: an app that ended after them offers no Copy either.
        XCTAssertTrue(cell.exists, "the kit's first group is no longer on its page after the presses on it")
    }

    /// While the screen is captured, the covered page holds nothing of the kit to copy either.
    func test21_WhileTheScreenIsCapturedNothingOfTheKitCanBeCopied() {
        guard let prefix = openKit(.settings), let groups = kitDrawn(prefix) else { return }
        let before = UIPasteboard.general.changeCount
        XCTAssertTrue(KitCaptureSeam.setCaptured(true), "the capture state could not be set")
        requireCover("while captured")
        kitIsGone(prefix, groups, "while captured")
        let cover = labelled(Self.coverLine).firstMatch
        cover.press(forDuration: 1.2)
        XCTAssertFalse(waitUntil(3, { self.copyOffered }), "a long press on the line in the kit's place offers Copy")
        XCTAssertEqual(UIPasteboard.general.changeCount, before, "the general pasteboard changed while the kit was covered")
        // Last, the check that found the cover before the press: an app that ended after it offers no Copy either.
        requireCover("after the long press on the line in the kit's place")
    }

    // MARK: - Kit text the person types

    /// The kit's check, where the person types groups of the kit back: while the screen is captured, each field shows
    /// its text masked, offers no eye that shows it and no Copy; once the capture ended, it is shown again as typed.
    func test22_TheKitsCheckFieldsAreMaskedWhileTheScreenIsCaptured() {
        guard let prefix = openKit(.settings), kitDrawn(prefix) != nil else { return }
        let next = element(prefix + "savedNext")
        _ = reachNewRow(next)
        next.tap()
        let id = prefix + "group0"
        let field = element(id)
        if !waitUntil(20, { field.exists }) {
            dumpTree(app, as: "kit-capture-no-check-field")
            XCTFail("the kit's check did not come with its first field within 20 s of the press on from the kit")
            return
        }
        typedThenCaptured(id, eye: false, "the first field of the kit's check")
    }

    /// The kit typed at sign-in with the kit, in its two fields (the kit's text, and its groups typed by hand): shown
    /// with the eye, then the screen captured: masked, the eye closed and not able to open it, no Copy; once the capture
    /// ended, the eye shows the text again as typed.
    func test23_TheKitTypedAtSignInIsMaskedWhileTheScreenIsCaptured() {
        for id in ["kitEntry.text", "kitEntry.groups"] {
            guard openKitEntry() else { return }
            typedThenCaptured(id, eye: true, "the field \(id) of the sign-in with the kit")
            KitCaptureSeam.setCaptured(false)
        }
    }

    /// The made-up first run, then its press to sign in, the choice for a forgotten password, and the choice of the kit:
    /// the sign-in with the kit. False, with the test failed, where it does not come.
    private func openKitEntry() -> Bool {
        launch([Self.demoFirstRunArgument])
        for id in ["firstRun.signIn", "signInChoice.forgot", "forgot.kit"] {
            let press = element(id)
            if !waitUntil(60, { press.exists }) {
                dumpTree(app, as: "kit-capture-no-way-to-kit-entry")
                XCTFail("no \(id) on the way to the sign-in with the kit, from a launch with \(Self.demoFirstRunArgument); on show: \(newScreenOnShow())")
                return false
            }
            _ = reachNewRow(press)
            press.tap()
        }
        if !waitUntil(20, { self.element("kitEntry.text").exists }) {
            dumpTree(app, as: "kit-capture-no-kit-entry")
            XCTFail("the sign-in with the kit did not come")
            return false
        }
        return true
    }

    /// A made-up group typed into the field [id] and shown (with its eye where it has one): the rig's control. Then the
    /// screen captured: the field masked, no eye that shows it, no Copy, the general pasteboard unchanged. Then the
    /// capture ended: the text shown again as typed (with the eye where it has one).
    private func typedThenCaptured(_ id: String, eye: Bool, _ what: String, file: StaticString = #filePath, line: UInt = #line) {
        let field = element(id)
        let eyePress = element(id + ".eye")
        _ = reachNewRow(field)
        enter(Self.typedGroup, into: field, what: what, file: file, line: line)
        if eye {
            _ = reachNewRow(eyePress)
            eyePress.tap()
        }
        let shown = waitUntil(10, { field.elementType == .textField && (field.value as? String) == Self.typedGroup })
        if !shown {
            dumpTree(app, as: "kit-capture-typed-not-shown")
            XCTFail("\(what): the typed text is not shown as typed before the capture (the rig's control)", file: file, line: line)
            return
        }
        let before = UIPasteboard.general.changeCount
        XCTAssertTrue(KitCaptureSeam.setCaptured(true), "the capture state could not be set", file: file, line: line)
        let masked = waitUntil(10, { field.exists && field.elementType == .secureTextField })
        if !masked {
            dumpTree(app, as: "kit-capture-typed-not-masked")
        }
        XCTAssertTrue(masked, "\(what): the typed kit text is not masked within 10 s of the screen being captured", file: file, line: line)
        XCTAssertNotEqual(field.value as? String, Self.typedGroup, "\(what): the typed kit text is readable while the screen is captured", file: file, line: line)
        if eyePress.exists && eyePress.isEnabled && eyePress.isHittable {
            eyePress.tap()
            Thread.sleep(forTimeInterval: 2)
            XCTAssertEqual(field.elementType, .secureTextField, "\(what): the eye shows the typed kit text while the screen is captured", file: file, line: line)
            XCTAssertNotEqual(field.value as? String, Self.typedGroup, "\(what): the eye shows the typed kit text while the screen is captured", file: file, line: line)
        }
        field.press(forDuration: 1.2)
        XCTAssertFalse(waitUntil(3, { self.copyOffered }), "\(what): a long press on the field offers Copy while the screen is captured", file: file, line: line)
        XCTAssertEqual(UIPasteboard.general.changeCount, before, "\(what): the general pasteboard changed while the screen was captured", file: file, line: line)
        XCTAssertTrue(field.exists && field.elementType == .secureTextField, "\(what): the masked field is not on the page after the long press, so the check that no Copy was offered proves nothing; on show: \(newScreenOnShow())", file: file, line: line)
        KitCaptureSeam.setCaptured(false)
        if eye {
            // Hidden is the eye's own starting state: one press shows the text again.
            _ = waitUntil(10, { eyePress.exists && eyePress.isEnabled })
            if field.elementType == .secureTextField {
                _ = reachNewRow(eyePress)
                eyePress.tap()
            }
        }
        let again = waitUntil(10, { field.elementType == .textField && (field.value as? String) == Self.typedGroup })
        XCTAssertTrue(again, "\(what): the typed text is not shown as typed once the capture ended", file: file, line: line)
    }

    // MARK: - The kit can still be printed

    /// The kit's print press stands, enabled, and opens the system's print panel over the kit, which closes again and
    /// leaves the kit as it was.
    func test30_ThePrintPressOpensThePrintPanel() {
        guard let prefix = openKit(.settings), let groups = kitDrawn(prefix) else { return }
        guard openPrintPanel(prefix, "on the kit's page") else { return }
        closePrintPanel()
        XCTAssertTrue(waitUntil(10, { !self.printPanelOpen }), "the print panel did not close")
        XCTAssertEqual(groupTexts(prefix), groups, "the kit changed after the print panel closed")
    }

    /// After the screen was captured and released, and after a screenshot, the print press still opens the panel over
    /// the same kit. (Whatever stands in the kit's place in between is the business of the tests above.)
    func test31_ThePrintPressStillWorksAfterACaptureAndAScreenshot() {
        guard let prefix = openKit(.settings), let groups = kitDrawn(prefix) else { return }
        XCTAssertTrue(KitCaptureSeam.setCaptured(true), "the capture state could not be set")
        Thread.sleep(forTimeInterval: 2)
        KitCaptureSeam.setCaptured(false)
        XCTAssertTrue(waitUntil(20, { self.element(prefix + "groups").exists }), "the kit is not on show 20 s after the capture ended")
        XCTAssertEqual(groupTexts(prefix), groups, "the kit changed across the capture")
        XCTAssertTrue(KitCaptureSeam.tookScreenshot(), "the screenshot could not be posted")
        Thread.sleep(forTimeInterval: 2)
        XCTAssertTrue(element(prefix + "groups").exists, "the kit is not on show after a screenshot")
        guard openPrintPanel(prefix, "after a capture and a screenshot") else { return }
        closePrintPanel()
        kitStillStands(prefix, groups, "after the print panel closed")
    }

    // MARK: - The checks

    /// [place]'s kit on show, then the screen captured: the line in the kit's place, word for word, and the kit's groups
    /// and picture gone; then the capture ended: the same kit back, and the line gone.
    private func coveredWhileCaptured(_ place: KitCaptureSeam.Place, file: StaticString = #filePath, line: UInt = #line) {
        guard let prefix = openKit(place, file: file, line: line), let groups = kitDrawn(prefix, file: file, line: line) else { return }
        XCTAssertTrue(KitCaptureSeam.setCaptured(true), "the capture state could not be set", file: file, line: line)
        requireCover("\(place.rawValue), captured", file: file, line: line)
        kitIsGone(prefix, groups, "\(place.rawValue), captured", file: file, line: line)
        // It stays covered while the capture goes on.
        Thread.sleep(forTimeInterval: 3)
        XCTAssertTrue(labelled(Self.coverLine).firstMatch.exists, "\(place.rawValue): the line went while the screen stayed captured", file: file, line: line)
        XCTAssertFalse(element(prefix + "groups").exists, "\(place.rawValue): the kit's groups came back while the screen stayed captured", file: file, line: line)
        KitCaptureSeam.setCaptured(false)
        kitIsBack(prefix, groups, place.rawValue, file: file, line: line)
    }

    /// [place]'s kit on show, then a screenshot: the line, word for word, beside the kit (whose groups and print press
    /// still stand), and after a second screenshot still one line.
    private func screenshotOfTheKit(_ place: KitCaptureSeam.Place, file: StaticString = #filePath, line: UInt = #line) {
        guard let prefix = openKit(place, file: file, line: line), kitDrawn(prefix, file: file, line: line) != nil else { return }
        XCTAssertEqual(labelled(Self.screenshotLine).count, 0, "\(place.rawValue): the line stands before any screenshot", file: file, line: line)
        XCTAssertTrue(KitCaptureSeam.tookScreenshot(), "the screenshot could not be posted", file: file, line: line)
        let said = labelled(Self.screenshotLine).firstMatch
        if !waitUntil(10, { said.exists }) {
            dumpTree(app, as: "kit-capture-no-screenshot-line")
            XCTFail("\(place.rawValue): no line, word for word, within 10 s of a screenshot of the kit", file: file, line: line)
            return
        }
        XCTAssertTrue(element(prefix + "groups").exists, "\(place.rawValue): the kit's groups went after a screenshot", file: file, line: line)
        XCTAssertTrue(element(prefix + "print").exists, "\(place.rawValue): the kit's print press went after a screenshot", file: file, line: line)
        XCTAssertTrue(KitCaptureSeam.tookScreenshot(), "the second screenshot could not be posted", file: file, line: line)
        Thread.sleep(forTimeInterval: 3)
        XCTAssertEqual(labelled(Self.screenshotLine).count, 1, "\(place.rawValue): two screenshots of the kit do not leave one line", file: file, line: line)
    }

    /// A screenshot of a page that shows no kit: no line within 5 s, neither word for word nor in part.
    private func noLineAfterAScreenshot(_ what: String, file: StaticString = #filePath, line: UInt = #line) {
        XCTAssertTrue(KitCaptureSeam.tookScreenshot(), "the screenshot could not be posted", file: file, line: line)
        let start = app.descendants(matching: .any).matching(NSPredicate(format: "label BEGINSWITH %@", "That screenshot is a copy")).firstMatch
        let shown = waitUntil(5, { start.exists })
        if shown {
            dumpTree(app, as: "kit-capture-line-without-kit")
        }
        XCTAssertFalse(shown, "a screenshot of \(what), where no kit is shown, shows the line of a screenshot of the kit", file: file, line: line)
    }

    /// The last check of a kit before the vault opens: its rows are named under "kit.", so the stand-in launch of the
    /// Settings kit does not pass for it.
    private func placeIsBeforeTheVault(_ place: KitCaptureSeam.Place, file: StaticString = #filePath, line: UInt = #line) {
        XCTAssertEqual(KitCaptureSeam.idPrefix(place), Self.journeyPrefix, "\(place.rawValue): the test ran over a kit that is not the one before the vault opens", file: file, line: line)
    }

    // MARK: - Steps

    private func launch(_ arguments: [String]) {
        app.terminate()
        app.launchArguments = [UITestCase.newScreensArgument] + arguments + Self.english + KitCaptureSeam.captureArguments
        app.launch()
    }

    /// A new process with [place]'s kit on show; the prefix of its rows, or nil with the test failed where none came.
    private func openKit(_ place: KitCaptureSeam.Place, file: StaticString = #filePath, line: UInt = #line) -> String? {
        launch(KitCaptureSeam.launchArguments(place))
        let prefix = KitCaptureSeam.idPrefix(place)
        if !waitUntil(60, { self.element(prefix + "groups").exists }) {
            dumpTree(app, as: "kit-capture-no-kit")
            XCTFail("\(place.rawValue): the made-up kit is not on show: no groups under \(prefix) within 60 s; this needs a Debug build linking the debug framework; on show: \(newScreenOnShow())", file: file, line: line)
            return nil
        }
        return prefix
    }

    /// The kit as it is drawn before anything else happens: its groups, read off its page, and its QR picture on
    /// screen. A failure here is the rig's, not the app's: it proves the checks below can see the kit at all.
    private func kitDrawn(_ prefix: String, file: StaticString = #filePath, line: UInt = #line) -> [String]? {
        _ = reachNewRow(element(prefix + "groups"))
        let groups = groupTexts(prefix)
        if groups.isEmpty {
            dumpTree(app, as: "kit-capture-no-groups")
            XCTFail("no group of the kit can be read off its page", file: file, line: line)
            return nil
        }
        if !bringPictureIntoView(prefix) {
            XCTFail("no QR picture was found on screen beside the kit: the detector of this run cannot see the kit's picture", file: file, line: line)
            return nil
        }
        return groups
    }

    private func requireCover(_ what: String, file: StaticString = #filePath, line: UInt = #line) {
        let cover = labelled(Self.coverLine).firstMatch
        if !waitUntil(10, { cover.exists }) {
            dumpTree(app, as: "kit-capture-no-cover")
            XCTFail("\(what): no line, word for word, in the kit's place within 10 s of the screen being captured", file: file, line: line)
        }
    }

    /// Nothing of the kit on the page: no element of its groups, none of its groups' texts as any element's label or
    /// value, and no QR picture anywhere on the page.
    private func kitIsGone(_ prefix: String, _ groups: [String], _ what: String, file: StaticString = #filePath, line: UInt = #line) {
        XCTAssertFalse(element(prefix + "groups").exists, "\(what): the kit's groups are still on the page", file: file, line: line)
        // The print panel's preview draws the kit's page, so the press that opens it is not offered either.
        XCTAssertFalse(element(prefix + "print").exists, "\(what): the kit's print press is offered while the screen is captured", file: file, line: line)
        for (index, group) in groups.enumerated() {
            XCTAssertEqual(labelled(group).count, 0, "\(what): group \(index + 1) of the kit is still a label on the page", file: file, line: line)
            let valued = app.descendants(matching: .any).matching(NSPredicate(format: "value == %@", group))
            XCTAssertEqual(valued.count, 0, "\(what): group \(index + 1) of the kit is still a value on the page", file: file, line: line)
        }
        XCTAssertTrue(noCodeAnywhere(), "\(what): a QR picture is on screen", file: file, line: line)
    }

    /// The same kit back once the capture ended, and the line gone.
    private func kitIsBack(_ prefix: String, _ groups: [String], _ what: String, file: StaticString = #filePath, line: UInt = #line) {
        let back = waitUntil(20, { self.element(prefix + "groups").exists })
        if !back {
            dumpTree(app, as: "kit-capture-not-back")
        }
        XCTAssertTrue(back, "\(what): the kit did not come back within 20 s of the capture ending", file: file, line: line)
        let cover = labelled(Self.coverLine).firstMatch
        XCTAssertTrue(waitUntil(10, { !cover.exists }), "\(what): the line in the kit's place stayed after the capture ended", file: file, line: line)
        XCTAssertEqual(groupTexts(prefix), groups, "\(what): the kit that came back is not the kit that was shown", file: file, line: line)
        let print = element(prefix + "print")
        XCTAssertTrue(waitUntil(10, { print.exists && print.isEnabled }), "\(what): the kit's print press did not come back, enabled, once the capture ended", file: file, line: line)
        XCTAssertTrue(bringPictureIntoView(prefix), "\(what): the kit's QR picture did not come back", file: file, line: line)
    }

    /// A test's last check, where the checks before it would pass on an app that has ended (they look for something
    /// that does not come, or for a panel to go): the kit's page still stands with the same kit, its groups reached and
    /// read as they were when the kit was first drawn.
    private func kitStillStands(_ prefix: String, _ groups: [String], _ what: String, file: StaticString = #filePath, line: UInt = #line) {
        _ = reachNewRow(element(prefix + "groups"), file: file, line: line)
        let stands = waitUntil(10, { self.element(prefix + "groups").exists })
        if !stands {
            dumpTree(app, as: "kit-capture-kit-gone-at-end")
        }
        XCTAssertTrue(stands, "\(what): the kit's page no longer stands; on show: \(newScreenOnShow())", file: file, line: line)
        XCTAssertEqual(groupTexts(prefix), groups, "\(what): the kit on its page is not the kit that was shown", file: file, line: line)
    }

    // MARK: - Reading the page

    /// Every element labelled exactly [text].
    private func labelled(_ text: String) -> XCUIElementQuery {
        app.descendants(matching: .any).matching(NSPredicate(format: "label == %@", text))
    }

    /// The groups of the kit as its page shows them, in order: the texts of its cells, without the cells' numbers.
    private func groupTexts(_ prefix: String) -> [String] {
        let cells = element(prefix + "groups").staticTexts.allElementsBoundByIndex
        return cells.map(\.label).filter { $0.count >= 3 && !$0.allSatisfy(\.isNumber) }
    }

    /// How many QR codes the screen shows now, read from a picture of the screen; nothing of a code is kept.
    private func codesOnScreen() -> Int {
        guard let image = CIImage(image: XCUIScreen.main.screenshot().image),
              let detector = CIDetector(ofType: CIDetectorTypeQRCode, context: nil, options: [CIDetectorAccuracy: CIDetectorAccuracyHigh])
        else { return 0 }
        return detector.features(in: image).filter { $0 is CIQRCodeFeature }.count
    }

    /// The kit's QR picture brought onto the screen: the list is dragged on from its groups, a quarter of the screen at
    /// a time, until a code is seen. False where none is seen.
    private func bringPictureIntoView(_ prefix: String) -> Bool {
        _ = reachNewRow(element(prefix + "groups"))
        for _ in 0..<8 {
            if codesOnScreen() > 0 { return true }
            drag(towardsTheEnd: true)
        }
        return codesOnScreen() > 0
    }

    /// No QR code on screen here, nor three drags back towards the page's top, nor six drags on towards its end.
    private func noCodeAnywhere() -> Bool {
        if codesOnScreen() > 0 { return false }
        for _ in 0..<3 {
            drag(towardsTheEnd: false)
            if codesOnScreen() > 0 { return false }
        }
        for _ in 0..<6 {
            drag(towardsTheEnd: true)
            if codesOnScreen() > 0 { return false }
        }
        return true
    }

    /// One slow drag of the list in the strip of padding at its leading edge, where no control lies.
    private func drag(towardsTheEnd: Bool) {
        let from = app.coordinate(withNormalizedOffset: CGVector(dx: 0.04, dy: towardsTheEnd ? 0.7 : 0.4))
        let to = app.coordinate(withNormalizedOffset: CGVector(dx: 0.04, dy: towardsTheEnd ? 0.45 : 0.65))
        from.press(forDuration: 0.1, thenDragTo: to, withVelocity: .slow, thenHoldForDuration: 0.2)
        Thread.sleep(forTimeInterval: 0.5)
    }

    /// Whether the system offers Copy anywhere over the app now (its edit menu).
    private var copyOffered: Bool {
        app.menuItems["Copy"].exists || app.buttons.matching(NSPredicate(format: "label == %@", "Copy")).firstMatch.exists
    }

    // MARK: - The print panel

    /// Whether the system's print panel is open over the app: its own Print button (the kit's press has other words) or
    /// its bar of options.
    private var printPanelOpen: Bool {
        let print = app.buttons.matching(NSPredicate(format: "label == %@", "Print")).firstMatch
        let options = app.navigationBars.matching(NSPredicate(format: "identifier CONTAINS[c] %@", "Options")).firstMatch
        return print.exists || options.exists
    }

    /// The kit's print press, reached, enabled and pressed: the system's print panel comes within 20 s. False, with the
    /// test failed, where it does not.
    private func openPrintPanel(_ prefix: String, _ what: String, file: StaticString = #filePath, line: UInt = #line) -> Bool {
        let press = element(prefix + "print")
        if !reachNewRow(press) {
            dumpTree(app, as: "kit-capture-no-print-press")
            XCTFail("\(what): the kit's print press cannot be reached", file: file, line: line)
            return false
        }
        XCTAssertTrue(press.isEnabled, "\(what): the kit's print press is off", file: file, line: line)
        press.tap()
        if !waitUntil(20, { self.printPanelOpen }) {
            dumpTree(app, as: "kit-capture-no-print-panel")
            XCTFail("\(what): the system's print panel did not open within 20 s of the kit's print press", file: file, line: line)
            return false
        }
        return true
    }

    /// The print panel's own close control: Close on a panel drawn as a sheet in the app's window, Cancel where the
    /// panel shows that instead. Where neither is there, the element tree is kept for the record.
    private func closePrintPanel() {
        let sheetClose = app.navigationBars["Options"].buttons.matching(NSPredicate(format: "label == %@", "Close")).firstMatch
        let cancel = app.buttons.matching(NSPredicate(format: "label == %@", "Cancel")).firstMatch
        let close = sheetClose.exists ? sheetClose : cancel
        if close.exists {
            tapWhereItIs(close, in: app)
        } else {
            dumpTree(app, as: "kit-capture-no-print-close")
        }
        _ = waitUntil(10, { !self.printPanelOpen })
    }
}
