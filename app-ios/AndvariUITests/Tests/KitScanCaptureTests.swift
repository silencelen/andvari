import XCTest

/// The camera of the sign-in with the kit never sends a printed kit to a screen recording, a mirrored screen or AirPlay.
///
/// A printed kit held up to that camera is the kit on screen: the camera's live picture shows its QR code. While the
/// screen is captured, a cover with the kit's hidden line stands in the place of that picture, and the picture is gone
/// from the accessibility tree; the camera may go on reading under it, since a read hands the code on and never draws
/// it. Once the capture ends, the picture is back.
///
/// The app is a Debug build that links the debug Kotlin framework, drawn over the made-up first run (the way to the
/// sign-in with the kit, as KitCaptureTests walks it); the capture state reaches it through KitCaptureSeam. The class's
/// name does not begin with N, so the three parts of the UI-test workflow, which link the release framework, never run
/// it: it runs in the workflow's kit-capture job.
///
/// Where the phone has no data scanner (every iOS simulator), the app is started with `-AndvariCameraStandIn`: a Debug
/// build then opens the camera's sheet over a stand-in for the camera's PICTURE only (`CameraStandIn`), so the cover
/// over it, its accessibility and the capture source under test are the Release code. On a device with a camera the
/// argument does nothing and the real picture is used. A press drawn off here is a FAILURE in a Debug build (which
/// always has the stand-in); only a build with neither a scanner nor the stand-in (not a Debug build) passes VACUOUSLY,
/// and says so in its activity log.
final class KitScanCaptureTests: UITestCase {
    /// The line in the place of the camera's picture while the screen is captured: the kit's own hidden line.
    static let coverLine = "Your recovery kit is hidden while your screen is recorded or shown on another screen."

    /// The camera sheet's control that closes it (the shared code's words for it).
    private static let stopLabel = "Stop scanning"
    /// The identifier of the camera's picture in its sheet.
    private static let previewId = "scan.preview"
    private static let demoFirstRunArgument = "-AndvariDemoFirstRun"
    /// The app's Debug argument for a stand-in of the camera's picture where the phone has no data scanner.
    private static let cameraStandInArgument = "-AndvariCameraStandIn"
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

    /// The camera of the sign-in with the kit, open: the screen captured, the cover line in the place of the picture
    /// and the picture gone; the capture ended, the picture back and the line gone.
    func test01_TheKitCamerasPictureIsCoveredWhileTheScreenIsCaptured() {
        guard openKitEntry() else { return }
        let scanRow = element("kitEntry.scan")
        _ = reachNewRow(scanRow)
        let press = scanRow.buttons.firstMatch
        XCTAssertTrue(waitUntil(10, { press.exists }), "the camera's press of the sign-in with the kit is not on its page")
        let cover = app.descendants(matching: .any).matching(NSPredicate(format: "label == %@", Self.coverLine)).firstMatch
        let preview = element(Self.previewId)
        let stop = app.buttons.matching(NSPredicate(format: "label == %@", Self.stopLabel)).firstMatch

        guard press.isEnabled else {
            #if DEBUG
            // A Debug build (this test target is built in the app's configuration) always has the stand-in of the
            // camera's picture: a press drawn off means neither the scanner nor the stand-in opened, and that is a fault.
            dumpTree(app, as: "kit-scan-press-off")
            XCTFail("the camera's press of the sign-in with the kit is off although this Debug build has the stand-in of the camera's picture (\(Self.cameraStandInArgument))")
            #else
            // VACUOUS: neither a data scanner nor the stand-in (a build that is not Debug), so no picture of a kit can be
            // drawn and there is nothing to cover. What can be checked is that none is drawn, captured or not.
            XCTContext.runActivity(named: "VACUOUS: neither a camera nor its stand-in can be opened; the cover was not exercised") { _ in }
            XCTAssertTrue(KitCaptureSeam.setCaptured(true), "the capture state could not be set")
            Thread.sleep(forTimeInterval: 2)
            XCTAssertFalse(preview.exists, "a camera picture is drawn where no camera can be opened")
            XCTAssertFalse(stop.exists, "the camera's sheet is open where no camera can be opened")
            #endif
            return
        }

        // The camera's sheet open (a first opening answers the system's question about the camera with Allow or OK).
        press.tap()
        if !waitUntil(20, { stop.exists }) {
            dumpTree(app, as: "kit-scan-no-sheet")
            XCTFail("the camera's sheet did not open within 20 s of its press on the sign-in with the kit")
            return
        }
        // Control: not captured, the picture drawn and no cover over it.
        XCTAssertTrue(waitUntil(10, { preview.exists }), "the camera's picture is not on the sheet before the screen is captured")
        XCTAssertFalse(cover.exists, "the line in the place of the camera's picture stands before the screen is captured")

        XCTAssertTrue(KitCaptureSeam.setCaptured(true), "the capture state could not be set")
        let covered = waitUntil(10, { cover.exists })
        if !covered {
            dumpTree(app, as: "kit-scan-not-covered")
        }
        XCTAssertTrue(covered, "the camera's live picture is drawn while the screen is captured: no line, word for word, in its place within 10 s")
        // The picture goes from the page's tree once the cover is up: read until it has, up to 5 s (round 89 read it
        // once, 0.13 s after the cover appeared, and found it). A picture still there is dumped with the tree, which
        // tells a late tree from a picture never hidden and from an id on the cover.
        // Nothing of the picture stays readable: neither its element nor the camera symbol drawn inside the Debug
        // stand-in (round 90's dump listed it, labelled Screenshot, inside the picture's element). By its identifier
        // alone, the only one of its kind in the app, so a renamed label can never make this half pass unread.
        let symbol = app.descendants(matching: .any).matching(identifier: "camera.viewfinder").firstMatch
        let pictureGone = waitUntil(5, { !preview.exists && !symbol.exists })
        if !pictureGone {
            dumpTree(app, as: "kit-scan-picture-under-the-cover")
        }
        XCTAssertTrue(pictureGone, "the camera's picture is still on the page 5 s after the screen was captured")
        XCTAssertTrue(stop.exists, "the camera's sheet closed when the screen was captured: it may go on reading under the cover")

        KitCaptureSeam.setCaptured(false)
        XCTAssertTrue(waitUntil(10, { !cover.exists }), "the line in the place of the camera's picture stayed after the capture ended")
        XCTAssertTrue(waitUntil(10, { preview.exists }), "the camera's picture did not come back once the capture ended")
        if stop.exists {
            tapWhereItIs(stop, in: app)
        }
    }

    // MARK: - Steps

    private func launch(_ arguments: [String]) {
        app.terminate()
        app.launchArguments = [UITestCase.newScreensArgument] + arguments + Self.english + KitCaptureSeam.captureArguments
        app.launch()
    }

    /// The made-up first run, then its press to sign in, the choice for a forgotten password, and the choice of the kit:
    /// the sign-in with the kit. False, with the test failed, where it does not come.
    private func openKitEntry() -> Bool {
        launch([Self.demoFirstRunArgument, Self.cameraStandInArgument])
        for id in ["firstRun.signIn", "signInChoice.forgot", "forgot.kit"] {
            let press = element(id)
            if !waitUntil(60, { press.exists }) {
                dumpTree(app, as: "kit-scan-no-way-to-kit-entry")
                XCTFail("no \(id) on the way to the sign-in with the kit, from a launch with \(Self.demoFirstRunArgument); on show: \(newScreenOnShow())")
                return false
            }
            _ = reachNewRow(press)
            press.tap()
        }
        if !waitUntil(20, { self.element("kitEntry.scan").exists }) {
            dumpTree(app, as: "kit-scan-no-kit-entry")
            XCTFail("the sign-in with the kit did not come with its camera's press")
            return false
        }
        return true
    }
}
