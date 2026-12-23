import XCTest

/// Settings, an item's editor and a new item's editor are drawn in a sheet over the page they were opened from, over the
/// made-up demo vault (a Debug build started with `-AndvariDemoVault`; no server). The page under a sheet is frozen: it
/// is in no reach of a tap, and none of its rows, the presses of its bar or its search field is found in the
/// accessibility tree while the sheet stands; once the sheet closes, they are back in the tree and in reach of a tap. A
/// sheet's way out stands in its bar where the system
/// puts its role (Done on Settings, Cancel on an editor, with Save beside it), and a swipe down of the sheet runs that
/// same way out: Settings closes, and an editor asks before anything is left, as its Cancel does, and stays while the
/// question stands. A card's page of Settings stands in the same sheet with a Back of its own and no Done, and a swipe
/// down there presses nothing, so the page stays; a page opened inside Settings stays in its sheet. A lock while a sheet
/// stands leaves the lock screen alone, with no sheet and no page under it: Settings locked by its own Lock, and a card's
/// page of Settings or an editor holding work not saved locked as the app leaves the front; after the unlock nothing of
/// the sheet, nor anything typed in it, comes back by itself.
final class SheetPagesTests: UITestCase {
    private static let demoVaultArgument = "-AndvariDemoVault"
    /// A login of the demo vault with a password, whose page `openNewEntry(named:)` opens.
    private static let demoLogin = "GitHub"
    /// The rows of the vault list that stand under a sheet opened over it, each of which a frozen page keeps out of the
    /// accessibility tree. Its Lock is looked up as the press of its bar ([listBarLock]).
    private static let vaultListRows = ["vault.search", "vault.new", "vault.settings", "vault.lock", "vault.syncNow"]
    /// The vault list's Lock, found as the press of the list's bar that it is. A page drawn in a sheet may hold a Lock
    /// row of its own under the same id (the new login's editor does, under its fields): that row is the sheet's, in
    /// reach by design, and looked up by its id anywhere it would be taken for the list's.
    private var listBarLock: XCUIElement { app.navigationBars.buttons.matching(identifier: "vault.lock").firstMatch }
    /// Settings' press of the devices card's page, that page's Back, its press that starts a link, and the page of a
    /// link it opens.
    private static let devicesOpen = "vault.settings.devices.open"
    private static let devicesBack = "vault.settings.devices.back"
    private static let devicesAdd = "vault.settings.devices.add"
    private static let deviceLinkBack = "vault.deviceLink.back"
    /// The way back of an item's page.
    private static let itemBack = "vault.item.back"
    /// Settings' press of the password change card's page, that page's Back, and its field of the current master
    /// password.
    private static let passChangeOpen = "vault.settings.passChange.open"
    private static let passChangeBack = "vault.settings.passChange.back"
    private static let passChangeCurrent = "vault.settings.passChange.current"
    /// What is typed into the password change page's field before a lock: made up, and no account's password.
    private static let typedOnThePage = "typed before the lock"
    /// The name on an item's page, and the start of the ids of the lines of the vault content's own notice.
    private static let itemName = "vault.item.name"
    private static let contentNotice = "vault.contentNotice."
    /// The demo vault's own made-up master password, which opens its lock screen: test data of the made-up engine; it
    /// opens nothing real.
    private static let demoMasterWord = "a made-up master password for the demo"

    // MARK: - Settings

    /// Settings opens as a sheet over the vault list: its Done stands in the sheet's bar, lower than the bar of the list
    /// under it, and no row of the list, nor its search field, is in the accessibility tree while the sheet stands, and
    /// so none is in reach of a tap.
    func test01_SettingsOpensAsASheetOverTheVaultListWhichIsOutOfReach() {
        guard launchOverDemoVault() else { return }
        listBarLockIsInReach()
        let rootBar = frameOf(newVaultSettingsPress, "the vault list's Settings press in its bar")
        step("01-settings-sheet") {
            openNewSettingsPage()
            require(newSettingsBack, "the Done of Settings in its sheet's bar")
            XCTAssertTrue(safelyHittable(newSettingsBack), "the Done of Settings cannot be tapped; \(newFeatureOnShow())")
            // The tree is kept once while Settings stands, whatever the checks find, so that a run that passes still
            // shows the list under the sheet with none of its parts in the tree.
            dumpTree(app, as: "sheet-frozen-base-under-Settings")
            listUnderTheSheetIsOutOfReach("Settings")
            if let rootBar, let done = frameOf(newSettingsBack, "the Done of Settings") {
                XCTAssertGreaterThan(done.minY, rootBar.minY + 4, "the bar of Settings stands where the vault list's bar stood, not in a sheet over it: \(done) against \(rootBar)")
            }
        }
    }

    /// Done in the sheet's bar closes Settings, and the vault list is in reach again.
    func test02_DoneInTheBarClosesSettings() {
        guard launchOverDemoVault() else { return }
        openNewSettingsPage()
        step("02-settings-done") {
            pressNew(newSettingsBack, "the Done of Settings")
            settingsClosed("its Done")
        }
    }

    /// A swipe down of the sheet runs Settings' Done: Settings closes, and the vault list is in reach again.
    func test03_ASwipeDownClosesSettings() {
        guard launchOverDemoVault() else { return }
        openNewSettingsPage()
        step("03-settings-swipe-down") {
            swipeSheetDown(by: newSettingsBack, "the sheet of Settings")
            settingsClosed("a swipe down of its sheet")
        }
    }

    /// A page opened inside Settings stays in the same sheet. Settings' press of the devices card's page opens that
    /// page with its Back and no Done; its press that starts a link of this device opens the link's page, whose way
    /// back is the system's, in the sheet's bar where Settings' Done stood, while the vault list stays out of reach.
    /// That way back brings the card's page back in the same sheet, still with no Done, and the page's Back brings
    /// Settings back, whose Done then closes it.
    func test04_APageOpenedInsideSettingsStaysInItsSheet() {
        guard launchOverDemoVault() else { return }
        listBarLockIsInReach()
        openNewSettingsPage()
        guard let done = frameOf(newSettingsBack, "the Done of Settings") else { return }
        step("04-settings-inner-page") {
            pressNew(element(Self.devicesOpen), "Settings' press of the devices card's page")
            require(element(Self.devicesBack), "the Back of the devices card's page")
            XCTAssertFalse(newSettingsBack.exists, "the Done of Settings stands on the devices card's page")
            pressNew(element(Self.devicesAdd), "the press of Settings that starts a link of a device")
            let back = element(Self.deviceLinkBack)
            require(back, "the way back of the page of a device's link")
            XCTAssertFalse(newSettingsBack.exists, "the Done of Settings still stands over the page opened inside it")
            listUnderTheSheetIsOutOfReach("the page opened inside Settings")
            if let inner = frameOf(back, "the way back of the page opened inside Settings") {
                XCTAssertEqual(inner.midY, done.midY, accuracy: 3, "the page opened inside Settings has its bar elsewhere than the sheet's bar: \(inner) against \(done)")
            }
            pressNew(back, "the way back of the page opened inside Settings")
        }
        step("04-card-page-again") {
            let cardBack = element(Self.devicesBack)
            require(cardBack, "the Back of the devices card's page, back in its sheet")
            XCTAssertFalse(newSettingsBack.exists, "the Done of Settings stands over the devices card's page")
            listUnderTheSheetIsOutOfReach("the devices card's page, back from the page opened inside it")
            pressNew(cardBack, "the Back of the devices card's page")
        }
        step("04-settings-again") {
            require(newSettingsBack, "the Done of Settings, back in its sheet")
            listUnderTheSheetIsOutOfReach("Settings, back from the card's page")
            pressNew(newSettingsBack, "the Done of Settings")
            settingsClosed("its Done, after a card's page and a page opened inside it")
        }
    }

    // MARK: - An item's editor

    /// The editor of an item is a sheet over the item's page. Its Cancel asks before leaving whatever is typed, and the
    /// question's no keeps the sheet; a swipe down asks the same, and the no keeps it again; Cancel and the question's
    /// yes then close it onto the item's page.
    func test05_TheEditorsCancelAndASwipeDownAskAndTheNoKeepsTheSheet() {
        guard launchOverDemoVault() else { return }
        guard let root = openDemoLoginEditor() else { return }
        step("05-editor-cancel-asks") {
            itemPageUnderTheSheetIsOutOfReach()
            pressNew(element(root + ".back"), "the editor's Cancel")
            leaveQuestionKeeps(root, "after the editor's Cancel with nothing typed")
        }
        step("05-editor-typed-cancel-asks") {
            enter(" typed", into: nameField(root), what: "the editor's name field")
            pressNew(element(root + ".back"), "the editor's Cancel")
            leaveQuestionKeeps(root, "after the editor's Cancel with a name typed")
        }
        step("05-editor-typed-swipe-asks") {
            swipeSheetDown(by: element(root + ".back"), "the editor's sheet")
            leaveQuestionKeeps(root, "after a swipe down of the editor's sheet with a name typed")
        }
        step("05-editor-left") {
            pressNew(element(root + ".back"), "the editor's Cancel")
            pressNewOver(root + ".leave.yes", words: "Leave", "the yes of the editor's question before leaving")
            editorClosed(root, onto: .itemPage)
        }
    }

    /// Save in the editor's bar saves what was typed and closes the sheet onto the item's page.
    func test06_SaveInTheBarSavesAndClosesTheEditor() {
        guard launchOverDemoVault() else { return }
        guard let root = openDemoLoginEditor() else { return }
        step("06-editor-save") {
            enter(" saved", into: nameField(root), what: "the editor's name field")
            if saveNewItemEditor(root: root) {
                editorClosed(root, onto: .itemPage)
            }
        }
    }

    // MARK: - A new item

    /// A new login's editor is a sheet over the vault list, out of reach under it. Its Cancel asks, and the no keeps the
    /// sheet; with a name typed, a swipe down asks the same, and the yes closes it onto the vault list.
    func test07_ANewItemsCancelAndASwipeDownAskAndTheNoKeepsTheSheet() {
        guard launchOverDemoVault() else { return }
        listBarLockIsInReach()
        guard let root = openNewLoginForm() else { return }
        step("07-new-item-cancel-asks") {
            listUnderTheSheetIsOutOfReach("the new login's editor")
            pressNew(element(root + ".back"), "the new login's Cancel")
            leaveQuestionKeeps(root, "after the new login's Cancel with nothing typed")
        }
        step("07-new-item-typed-swipe-asks") {
            enter("Sheet test", into: nameField(root), what: "the new login's name field")
            swipeSheetDown(by: element(root + ".back"), "the new login's sheet")
            leaveQuestionKeeps(root, "after a swipe down of the new login's sheet with a name typed")
        }
        step("07-new-item-left") {
            swipeSheetDown(by: element(root + ".back"), "the new login's sheet")
            pressNewOver(root + ".leave.yes", words: "Leave", "the yes of the new login's question before leaving")
            editorClosed(root, onto: .vaultList)
        }
    }

    /// Save in a new login's bar adds it and closes the sheet onto the vault list.
    func test08_SaveInTheBarAddsANewItemAndClosesItsSheet() {
        guard launchOverDemoVault() else { return }
        step("08-new-item-save") {
            if addNewLogin(named: "Sheet saved", user: "sheet.user", password: "Sh7-Pq4") {
                XCTAssertFalse(newEditorBack.exists, "the new login's sheet still stands after its save")
                XCTAssertTrue(newVaultListShows("Sheet saved", listed: true), "the vault list does not list the login its sheet saved")
            }
        }
    }

    // MARK: - A lock, and the app going away

    /// A lock while Settings' sheet stands shows the lock screen alone: no sheet over it, nothing of Settings and nothing
    /// of the vault list under it, and the lock screen stands in the root, where the vault list stood before the sheet.
    func test09_ALockWhileASheetStandsShowsTheLockScreenWithNoSheetAndNoBase() {
        guard launchOverDemoVault() else { return }
        guard let root = rootListFrame() else { return }
        openNewSettingsPage()
        step("09-locked-from-the-sheet") {
            lockNewFromSettings()
            XCTAssertTrue(waitUntil(15, { self.safelyHittable(self.newLockPasswordField) }), "the lock screen's password field is out of reach: a sheet still stands over it; \(newScreenOnShow())")
            XCTAssertFalse(newSettingsTitle.exists, "the title of Settings stands over the lock screen")
            XCTAssertFalse(newSettingsBack.exists, "the Done of Settings stands over the lock screen")
            for id in Self.vaultListRows {
                XCTAssertFalse(element(id).exists, "\(id) of the vault list is drawn on the lock screen")
            }
            lockScreenStandsInTheRoot("after the lock from Settings' sheet", root: root)
        }
    }

    /// The privacy cover stands over a sheet as over the root: with Settings' sheet up, the app switcher is opened from
    /// inside the app, its picture is taken, and a tap of the app's card brings the app back to the same sheet over the
    /// same frozen list. The switcher opened so leaves the app inactive, not in the background, and an inactive leave is
    /// the one that keeps the sheet: it does not lock the open vault, so Settings and its sheet stay under the cover. A
    /// trip to the background, as a Home press makes, locks the open vault at once, and the lock ends the sheet. The
    /// cover itself is hidden from accessibility, so the pictures show it.
    func test10_ThePrivacyCoverStandsOverTheSheet() {
        guard launchOverDemoVault() else { return }
        listBarLockIsInReach()
        openNewSettingsPage()
        step("10-away-with-the-sheet") {
            // The app switcher, as a person opens it from inside the app: from the bottom edge up to the middle, held.
            let bottom = springboard.coordinate(withNormalizedOffset: CGVector(dx: 0.5, dy: 0.998))
            let middle = springboard.coordinate(withNormalizedOffset: CGVector(dx: 0.5, dy: 0.55))
            bottom.press(forDuration: 0.1, thenDragTo: middle, withVelocity: .slow, thenHoldForDuration: 1.0)
            appStaysInFront("with the app switcher open over it")
        }
        step("10-back-to-the-sheet") {
            appStaysInFront("before a tap of its card in the app switcher")
            // Back as a person comes back from the app switcher: a tap of the app's card, which stands in its middle.
            springboard.coordinate(withNormalizedOffset: CGVector(dx: 0.5, dy: 0.5)).tap()
            if !waitUntil(15, { self.app.state == .runningForeground }) {
                dumpTree(springboard, as: "sheet-app-not-back")
                XCTFail("the app is not in front within 15 s of a tap of its card (state \(app.state.rawValue)); \(newScreenOnShow())")
            }
            dismissLeftoverSystemSheets()
            require(newSettingsBack, "the Done of Settings, back in its sheet")
            if !waitUntil(20, { self.safelyHittable(self.newSettingsBack) }) {
                dumpTree(app, as: "sheet-done-out-of-reach-after-the-return")
                dumpTree(springboard, as: "sheet-system-after-the-return")
                XCTFail("the Done of Settings is not in reach within 20 s of a tap of the app's card: the app switcher still stands, or something covers the sheet; \(newFeatureOnShow())")
            }
            listUnderTheSheetIsOutOfReach("Settings, after the app came back")
        }
    }

    // MARK: - A card's page of Settings

    /// A card's page of Settings (the devices card's) stands in Settings' sheet with its own Back and no Done, and
    /// a swipe down of the sheet presses nothing there: the card's page stays, Settings does not close, and the vault
    /// list stays out of reach under it.
    func test11_ACardsPageHasNoDoneAndASwipeDownKeepsIt() {
        guard launchOverDemoVault() else { return }
        listBarLockIsInReach()
        openNewSettingsPage()
        step("11-card-page-swipe-down") {
            pressNew(element(Self.devicesOpen), "Settings' press of the devices card's page")
            let back = element(Self.devicesBack)
            require(back, "the Back of the devices card's page")
            XCTAssertFalse(newSettingsBack.exists, "the Done of Settings stands on the devices card's page")
            swipeSheetDown(by: back, "the sheet of the devices card's page")
            XCTAssertTrue(waitUntil(5, { back.exists }), "a swipe down left the card's page")
            XCTAssertFalse(waitUntil(3, { self.currentNewScreen() == .vaultList }), "a swipe down closed Settings from a card's page")
            listUnderTheSheetIsOutOfReach("the devices card's page after a swipe down")
        }
    }

    // MARK: - The list under a sheet, and back again

    /// Two sheets of the one presenter in turn, Settings and then a new login's editor, each over the vault list. Before
    /// any sheet, the list's Settings, Lock and New presses and its search field are in the accessibility tree and in
    /// reach of a tap. While each sheet stands, its own first part and its way out are in the tree and in reach of a
    /// tap, and none of the list's presses, its search field or its items is in the tree. Once each sheet closes by its
    /// way out, those presses and the search field are back in the tree and in reach of a tap.
    func test12_TheListLeavesTheTreeUnderEachSheetAndComesBackWhenItCloses() {
        guard launchOverDemoVault() else { return }
        step("12-list-before-any-sheet") {
            listIsInReach("before any sheet")
        }
        openNewSettingsPage()
        step("12-settings-up") {
            sheetIsInReach([(newSettingsTitle, "the title of Settings"), (newSettingsBack, "the Done of Settings")], of: "Settings")
            listUnderTheSheetIsOutOfReach("Settings, the first of two sheets in turn")
            // Kept on a pass too: the tree under Settings, with the list's own elements gone from it.
            dumpTree(app, as: "12-tree-under-settings")
        }
        leaveNewSettingsPage()
        step("12-settings-closed") {
            listIsInReach("after Settings closed by its Done")
        }
        guard let root = openNewLoginForm() else { return }
        step("12-new-login-up") {
            sheetIsInReach([(nameField(root), "the new login's name field"), (element(root + ".back"), "the new login's Cancel")], of: "the new login's editor")
            listUnderTheSheetIsOutOfReach("the new login's editor, the second of two sheets in turn")
            // Kept on a pass too: the tree under the editor, with the list's own elements gone from it.
            dumpTree(app, as: "12-tree-under-new-login")
        }
        leaveNewEditor()
        step("12-new-login-closed") {
            editorClosed(root, onto: .vaultList)
            listIsInReach("after the new login's editor closed by its Cancel and the question's yes")
        }
    }

    // MARK: - A lock as the app leaves the front, over a card's page and over an editor

    /// A lock while a card's page of Settings stands, the password change page with something typed into its field of
    /// the current master password, by the lock the app has for leaving: the app goes to the background, as a Home press
    /// sends it, and the open vault locks at once. Back in front, the lock screen stands alone in the root, with no
    /// sheet, nothing of the card's page or of Settings, and no element of the open vault. After the unlock nothing of
    /// it comes back by itself: Settings opens on its own rows, and the password change page, opened again, holds
    /// nothing in its field, which reads as it did before anything was typed into it. Quick unlock is off before the app
    /// leaves (`quickUnlockOffBeforeTheLeave`), so that the lock screen stands at the return.
    func test13_ALockOnLeavingWhileACardsPageStandsShowsTheLockScreenAloneAndKeepsNothingTyped() {
        guard launchOverDemoVault() else { return }
        guard let root = rootListFrame() else { return }
        guard quickUnlockOffBeforeTheLeave() else { return }
        openNewSettingsPage()
        let back = element(Self.passChangeBack)
        let field = element(Self.passChangeCurrent)
        // The card's page draws no title, so its Back and its field are what stand for it here; Settings' title stands
        // over Settings' own rows only, and stands for them.
        let gone: [(XCUIElement, String)] = [
            (back, "the Back of the password change page"),
            (field, "the password change page's field of the current master password"),
            (newSettingsTitle, "the title of Settings, over its own rows"),
        ]
        // What the field reads while it holds nothing, read before anything is typed into it: a secure field reads
        // what it holds as dots, and an empty one may read a stand-in.
        var emptyRead = ""
        step("13-card-page-before-the-lock") {
            pressNew(element(Self.passChangeOpen), "Settings' press of the password change card's page")
            sheetIsInReach([gone[0], gone[1]], of: "the password change page")
            emptyRead = fieldRead(field)
            enter(Self.typedOnThePage, into: field, what: "the password change page's field of the current master password")
            XCTAssertNotEqual(fieldRead(field), emptyRead, "the password change page's field reads the same after what was typed into it as before, so what it holds after the unlock could not be told; \(newFeatureOnShow())")
            vaultStandsBeforeTheLock(under: "the password change page")
        }
        step("13-locked-on-leaving") {
            guard lockOnLeaving("the password change page") else { return }
            lockScreenStandsAlone("after the lock on leaving with the password change page standing", gone: gone)
            lockScreenStandsInTheRoot("after the lock on leaving with the password change page standing", root: root)
        }
        step("13-unlocked") {
            typeNewUnlock(password: Self.demoMasterWord)
            guard nothingCameBack("after the unlock that followed the lock over the password change page", gone: gone) else { return }
            // Settings again by its press: its own rows, not the card's page left open from before the lock.
            pressNew(newVaultSettingsPress, "the vault list's Settings press, after the unlock")
            if !waitUntil(30, { self.newSettingsTitle.exists || back.exists }) {
                dumpTree(app, as: "sheet-unlock-no-settings")
                XCTFail("neither Settings nor the password change page stood within 30 s of the Settings press after the unlock; \(newScreenOnShow())")
                return
            }
            if back.exists {
                let read = fieldRead(field)
                let held = read == emptyRead ? "with its field reading as it did empty" : "with its field reading \(read.count) characters where it read \(emptyRead.count) empty"
                dumpTree(app, as: "sheet-card-page-kept-over-the-lock")
                XCTFail("the password change page stood in place of Settings' rows when Settings opened after the unlock, \(held): the lock left the card open")
                return
            }
            pressNew(element(Self.passChangeOpen), "Settings' press of the password change card's page, after the unlock")
            require(field, "the password change page's field of the current master password, after the unlock")
            let read = fieldRead(field)
            XCTAssertEqual(read, emptyRead, "the password change page's field, opened again after the unlock, reads \(read.count) characters where it read \(emptyRead.count) empty before the lock: it holds something; \(newFeatureOnShow())")
        }
    }

    /// A lock while an item's editor stands holding work not saved, a marker of this run typed into its name field, by
    /// the lock the app has for leaving: the app goes to the background, as a Home press sends it, and the open vault
    /// locks at once. Back in front, the lock screen stands alone in the root, with no sheet, nothing of the editor and
    /// no element of the open vault, and the marker is in no element's label or value. After the unlock nothing of it
    /// comes back by itself: no editor stands, and the item's page shows its stored name, with the marker nowhere; and
    /// the vault list says the lock cut short the work not saved, naming the item by that stored name. Quick unlock is
    /// off before the app leaves (`quickUnlockOffBeforeTheLeave`), so that the lock screen stands at the return.
    func test14_ALockOnLeavingWhileAnEditorHoldsWorkNotSavedShowsTheLockScreenAloneAndKeepsNoneOfIt() {
        guard launchOverDemoVault() else { return }
        guard let rootList = rootListFrame() else { return }
        guard quickUnlockOffBeforeTheLeave() else { return }
        guard let root = openDemoLoginEditor() else { return }
        let marker = "Lock marker " + newRunStamp()
        let gone: [(XCUIElement, String)] = [
            (nameField(root), "the editor's name field"),
            (element(root + ".back"), "the editor's Cancel"),
        ]
        step("14-editor-before-the-lock") {
            sheetIsInReach(gone, of: "the editor")
            enter(" " + marker, into: nameField(root), what: "the editor's name field")
            XCTAssertNotNil(markerShows(marker), "the marker typed into the editor's name field is in no element's label or value before the lock, so the typing did not land; \(newItemLifeOnShow())")
            vaultStandsBeforeTheLock(under: "the editor")
        }
        step("14-locked-on-leaving") {
            guard lockOnLeaving("the editor holding work not saved") else { return }
            // The marker first: the lock screen's own checks after it find the app still there, so its absence counts.
            let shown = markerShows(marker)
            if shown != nil {
                dumpTree(app, as: "sheet-lock-marker-on-show")
            }
            XCTAssertNil(shown, "the marker typed into the editor before the lock is on the lock screen: \(shown ?? "")")
            lockScreenStandsAlone("after the lock on leaving with the editor holding work not saved", gone: gone)
            lockScreenStandsInTheRoot("after the lock on leaving with the editor holding work not saved", root: rootList)
        }
        step("14-unlocked") {
            typeNewUnlock(password: Self.demoMasterWord)
            guard nothingCameBack("after the unlock that followed the lock over the editor", gone: gone) else { return }
            let onTheList = markerShows(marker)
            if onTheList != nil {
                dumpTree(app, as: "sheet-unlock-marker-on-show")
            }
            XCTAssertNil(onTheList, "the marker typed into the editor before the lock is on show after the unlock: \(onTheList ?? "")")
            // The lock's own line on the work it cut short, naming the item by its stored name, on the vault list: read
            // while the list stands after the unlock, else after the item's page, by its Back; checked last.
            let notice = app.descendants(matching: .any).matching(NSPredicate(format: "identifier BEGINSWITH %@ AND label CONTAINS %@", Self.contentNotice, Self.demoLogin)).firstMatch
            let listStoodFirst = newVaultListStands
            var noticed = listStoodFirst && waitUntil(15, { notice.exists })
            if listStoodFirst && !noticed {
                dumpTree(app, as: "sheet-unlock-no-lock-notice")
            }
            // The lock ended the editor; where the item's page under it stands again, it shows the item, else the list
            // opens it.
            if !element(Self.itemBack).exists {
                guard openNewEntry(named: Self.demoLogin) != nil else { return }
            }
            let name = element(Self.itemName)
            let stood = waitUntil(15, { name.exists })
            let read = stood ? ((try? name.snapshot())?.label ?? "unread") : "none"
            XCTAssertEqual(read, Self.demoLogin, "the item's page shows the name \(read), not its stored name \(Self.demoLogin), after the unlock; \(newItemLifeOnShow())")
            let onThePage = markerShows(marker)
            if onThePage != nil {
                dumpTree(app, as: "sheet-unlock-marker-on-the-page")
            }
            XCTAssertNil(onThePage, "the marker typed into the editor before the lock is on the item's page after the unlock: \(onThePage ?? "")")
            // Where the item's page stood after the unlock in place of the list, the list is looked at now.
            var listStoodAfter = false
            if !listStoodFirst {
                pressNew(element(Self.itemBack), "the item's page's Back, to the vault list, after the unlock")
                listStoodAfter = waitUntil(15, { self.newVaultListStands })
                noticed = listStoodAfter && waitUntil(15, { notice.exists })
                if !noticed {
                    dumpTree(app, as: "sheet-unlock-no-lock-notice")
                }
            }
            let looked = listStoodFirst ? "the vault list stood after the unlock" : "the item's page stood after the unlock, and by its Back the vault list then \(listStoodAfter ? "stood" : "did not stand")"
            XCTAssertTrue(noticed, "no line of the vault list said after the unlock that the lock cut short the work not saved in the editor of \(Self.demoLogin) (\(looked)): the notice at the next unlock did not come")
        }
    }

    // MARK: - Helpers

    /// A new process over the demo vault, in English, and its list on show; false, with the test failed, where it is not.
    /// Every test here starts with it, so it also holds each to eight minutes, not XCTest's ten: the job that runs these
    /// on a push runs other classes beside them at ten, and only so does all of it fit that job's time limit, past which
    /// the job is cut and keeps nothing. The slowest of these has taken about four minutes.
    private func launchOverDemoVault(file: StaticString = #filePath, line: UInt = #line) -> Bool {
        executionTimeAllowance = 480
        app.terminate()
        app.launchArguments = [UITestCase.newScreensArgument, Self.demoVaultArgument, "-AppleLanguages", "(en)", "-AppleLocale", "en_US"]
        app.launch()
        if !waitUntil(60, { self.currentNewScreen() == .vaultList }) {
            dumpTree(app, as: "sheet-demo-no-list")
            XCTFail("no vault list came within 60 s of a launch over the demo vault; on show: \(newScreenOnShow())", file: file, line: line)
            return false
        }
        return true
    }

    /// The demo login's page, then its editor by the page's Edit; the root of the editor's ids, or nil after a failure.
    private func openDemoLoginEditor(file: StaticString = #filePath, line: UInt = #line) -> String? {
        guard let itemId = openNewEntry(named: Self.demoLogin, file: file, line: line) else {
            XCTFail("the demo login's page did not open; on show: \(newScreenOnShow())", file: file, line: line)
            return nil
        }
        return openNewItemEditor(itemId: itemId, file: file, line: line)
    }

    /// The name field of the editor of the id root [root].
    private func nameField(_ root: String) -> XCUIElement {
        element(root + ".name")
    }

    /// Where [item] stands now, in the window's points; nil, with the test failed, where it is not there.
    private func frameOf(_ item: XCUIElement, _ what: String, file: StaticString = #filePath, line: UInt = #line) -> CGRect? {
        if !waitUntil(20, { item.exists }) {
            dumpTree(app, as: "sheet-no-frame")
            XCTFail("\(what) is not there, so where it stands cannot be read; \(newScreenOnShow())", file: file, line: line)
            return nil
        }
        return (try? item.snapshot())?.frame
    }

    /// No row of the vault list is in the accessibility tree while [what] stands, nor its search field, found by its
    /// type, nor any of its items, and so none is in reach of a tap. Where the field is listed, the tree is kept once,
    /// before its check, so that its type and flags can be read.
    private func listUnderTheSheetIsOutOfReach(_ what: String, file: StaticString = #filePath, line: UInt = #line) {
        pageUnderTheSheetIsOutOfReach(Self.vaultListRows, of: "the vault list", under: what, file: file, line: line)
        let field = newVaultSearchField
        if field.exists {
            dumpTree(app, as: "sheet-search-field-listed-under-" + String(what.map { $0.isLetter || $0.isNumber ? $0 : "-" }))
        }
        XCTAssertFalse(field.exists, "the vault list's search field, found by its type, is in the accessibility tree under \(what); \(newScreenOnShow())", file: file, line: line)
        XCTAssertFalse(newVaultItem.exists, "an item of the vault list is in the accessibility tree under \(what)", file: file, line: line)
    }

    /// The item's page under the editor's sheet is out of reach of a tap: its way back is out of the accessibility tree.
    private func itemPageUnderTheSheetIsOutOfReach(file: StaticString = #filePath, line: UInt = #line) {
        pageUnderTheSheetIsOutOfReach([Self.itemBack], of: "the item's page", under: "the editor", file: file, line: line)
    }

    /// The rows [ids] of [page] under the sheet of [what]: none is in the accessibility tree, and so none is in reach of
    /// a tap. Where one is listed, the tree is kept once, before any check, so that its type and flags can be read.
    private func pageUnderTheSheetIsOutOfReach(_ ids: [String], of page: String, under what: String, file: StaticString = #filePath, line: UInt = #line) {
        if ids.contains(where: { underTheSheet($0).exists }) {
            dumpTree(app, as: "sheet-bar-press-listed-under-" + String(what.map { $0.isLetter || $0.isNumber ? $0 : "-" }))
        }
        for id in ids {
            let row = underTheSheet(id)
            XCTAssertFalse(row.exists, "\(id) of \(page) is in the accessibility tree under \(what); \(newScreenOnShow())", file: file, line: line)
            XCTAssertFalse(row.exists && row.isHittable, "\(id) of \(page) can be tapped under \(what)", file: file, line: line)
        }
    }

    /// The row [id] of a page under a sheet, as the checks of that page look it up: the vault list's Lock as the press of
    /// its bar ([listBarLock]), every other row by its id anywhere.
    private func underTheSheet(_ id: String) -> XCUIElement {
        id == "vault.lock" ? listBarLock : element(id)
    }

    /// The control of the Lock's check under a sheet: before any sheet, the vault list's Lock is found by the same
    /// query ([listBarLock]) and is in reach of a tap within 15 s, so its absence under a sheet is the absence of that
    /// very press and never a query that matches nothing. Where it is not, the tree is kept before the test fails.
    private func listBarLockIsInReach(file: StaticString = #filePath, line: UInt = #line) {
        if !waitUntil(15, { self.safelyHittable(self.listBarLock) }) {
            dumpTree(app, as: "sheet-list-bar-lock-out-of-reach")
            XCTFail("vault.lock of the vault list's bar is not in the accessibility tree and in reach of a tap before any sheet (in the tree: \(listBarLock.exists)); \(newScreenOnShow())", file: file, line: line)
        }
    }

    /// The vault list's Settings press, the Lock of its bar ([listBarLock]), its New press and its search field, found
    /// by its type, are each in the accessibility tree and in reach of a tap [when], each within 15 s. Where one is not,
    /// the tree is kept before the test fails.
    private func listIsInReach(_ when: String, file: StaticString = #filePath, line: UInt = #line) {
        let parts: [(XCUIElement, String)] = [
            (newVaultSettingsPress, "vault.settings of the vault list"),
            (listBarLock, "vault.lock of the vault list's bar"),
            (element("vault.new"), "vault.new of the vault list"),
            (newVaultSearchField, "the vault list's search field, found by its type"),
        ]
        for (part, name) in parts {
            if !waitUntil(15, { self.safelyHittable(part) }) {
                dumpTree(app, as: "sheet-list-out-of-reach-" + String(when.map { $0.isLetter || $0.isNumber ? $0 : "-" }))
                XCTFail("\(name) is not in the accessibility tree and in reach of a tap \(when) (in the tree: \(part.exists)); \(newScreenOnShow())", file: file, line: line)
            }
        }
    }

    /// Each of [parts], a part of the sheet of [what] with the words a failure names it by, is in the accessibility tree
    /// and in reach of a tap within 15 s. Where one is not, the tree is kept before the test fails.
    private func sheetIsInReach(_ parts: [(XCUIElement, String)], of what: String, file: StaticString = #filePath, line: UInt = #line) {
        for (part, name) in parts {
            if !waitUntil(15, { self.safelyHittable(part) }) {
                dumpTree(app, as: "sheet-own-part-out-of-reach-" + String(what.map { $0.isLetter || $0.isNumber ? $0 : "-" }))
                XCTFail("\(name) is not in the accessibility tree and in reach of a tap while the sheet of \(what) stands (in the tree: \(part.exists)); \(newScreenOnShow())", file: file, line: line)
            }
        }
    }

    /// The app is in front [when]: the app switcher opened from inside the app leaves it inactive, which reads as in
    /// front. In the background it is not, and there the open vault locks and the lock ends the sheet, so the test fails
    /// here, naming the state, rather than later at a missing sheet.
    private func appStaysInFront(_ when: String, file: StaticString = #filePath, line: UInt = #line) {
        let state = app.state
        if state != .runningForeground {
            dumpTree(springboard, as: "sheet-app-not-in-front")
            XCTFail("the app is not in front \(when) (state \(state.rawValue)): it went to the background, whose lock ends the sheet, or its process ended; \(newScreenOnShow())", file: file, line: line)
        }
    }

    /// The question before leaving stands over the editor of the id root [root], as the system's alert, [when]; its no
    /// closes it and the editor stays in its sheet with its Cancel.
    private func leaveQuestionKeeps(_ root: String, _ when: String, file: StaticString = #filePath, line: UInt = #line) {
        guard let keep = newOverButton(root + ".leave.keep", words: "Keep editing", "the no of the editor's question before leaving", timeout: 15, anywhere: false, required: false, file: file, line: line) else {
            dumpTree(app, as: "sheet-no-leave-question")
            XCTFail("no question before leaving came \(when); \(newItemLifeOnShow())", file: file, line: line)
            return
        }
        XCTAssertTrue(element(root + ".back").exists, "the editor closed \(when) while its question stood", file: file, line: line)
        keep.tap()
        XCTAssertTrue(waitUntil(15, { !keep.exists }), "the question before leaving stayed after its no", file: file, line: line)
        XCTAssertTrue(element(root + ".back").exists, "the editor closed with the no of its question \(when)", file: file, line: line)
        XCTAssertEqual(currentNewScreen(), .itemEditor, "the editor's sheet is not on show after the no of its question \(when)", file: file, line: line)
    }

    /// The editor of the id root [root] went, its sheet with it, and [screen] stands in reach.
    private func editorClosed(_ root: String, onto screen: NewScreen, file: StaticString = #filePath, line: UInt = #line) {
        if !waitUntil(30, { !self.element(root + ".back").exists && self.currentNewScreen() == screen }) {
            dumpTree(app, as: "sheet-editor-stayed")
            XCTFail("the editor's sheet did not close onto \(screen.rawValue) within 30 s; \(newItemLifeOnShow())", file: file, line: line)
        }
    }

    /// Settings went, its sheet with it, after [how], and the vault list is in reach again.
    private func settingsClosed(_ how: String, file: StaticString = #filePath, line: UInt = #line) {
        if !waitUntil(30, { !self.newSettingsTitle.exists && self.currentNewScreen() == .vaultList }) {
            dumpTree(app, as: "sheet-settings-stayed")
            XCTFail("Settings did not close within 30 s of \(how); \(newFeatureOnShow())", file: file, line: line)
            return
        }
        XCTAssertTrue(waitUntil(15, { self.safelyHittable(self.newVaultSettingsPress) }), "the vault list is not in reach after Settings closed by \(how)", file: file, line: line)
    }

    /// Quick unlock off before the app leaves, by the Turn off on Settings' quick unlock card (`turnOffNewQuickUnlock`),
    /// then Settings closed by its Done onto the vault list. The demo vault starts with quick unlock on, a return from
    /// the background asks for it once by itself, and the demo grants it with no face: the vault would open again before
    /// the lock screen could be looked at. With it off, the lock screen stands until the password is typed. False, with
    /// the test failed, where quick unlock does not turn off or Settings does not close.
    private func quickUnlockOffBeforeTheLeave(file: StaticString = #filePath, line: UInt = #line) -> Bool {
        guard turnOffNewQuickUnlock(file: file, line: line) else { return false }
        pressNew(newSettingsBack, "the Done of Settings, after quick unlock was turned off", file: file, line: line)
        if waitUntil(30, { !self.newSettingsTitle.exists && self.currentNewScreen() == .vaultList }) { return true }
        dumpTree(app, as: "sheet-quick-off-settings-stayed")
        XCTFail("Settings did not close onto the vault list within 30 s of its Done, after quick unlock was turned off; \(newFeatureOnShow())", file: file, line: line)
        return false
    }

    /// Any element of the open vault: the ids of its pages, its sheets and their rows all start with vault.
    private var anyVaultElement: XCUIElement {
        app.descendants(matching: .any).matching(NSPredicate(format: "identifier BEGINSWITH %@", "vault.")).firstMatch
    }

    /// Before a lock, with [what] standing: a sheet stands, and an element of the open vault is in the accessibility
    /// tree, found by the same query that then must find none on the lock screen.
    private func vaultStandsBeforeTheLock(under what: String, file: StaticString = #filePath, line: UInt = #line) {
        XCTAssertNotNil(newSheetOnShow, "no sheet stands with \(what) on show before the lock; \(newScreenOnShow())", file: file, line: line)
        XCTAssertTrue(anyVaultElement.exists, "no element whose id starts with vault. is in the accessibility tree with \(what) on show before the lock, so none after it would prove nothing; \(newScreenOnShow())", file: file, line: line)
    }

    /// What the field [field] reads now: its value, nothing where it has none or is not there.
    private func fieldRead(_ field: XCUIElement) -> String {
        guard field.exists, let value = (try? field.snapshot())?.value as? String else { return "" }
        return value
    }

    /// The lock the app has for leaving, with [what] standing: the app goes to the background, as a Home press sends it,
    /// which locks the open vault at once, stays there at least 2 s, and comes back to the front in the same process
    /// (`bringNewScreensBack`); the lock screen's password field must then be in the tree within 30 s. False, with the
    /// test failed, where any of it does not come.
    private func lockOnLeaving(_ what: String, file: StaticString = #filePath, line: UInt = #line) -> Bool {
        let pressed = Date()
        XCUIDevice.shared.press(.home)
        let away = waitUntil(45) {
            let state = self.app.state
            return (state == .runningBackground || state == .runningBackgroundSuspended) && Date().timeIntervalSince(pressed) >= 2
        }
        if !away {
            dumpTree(springboard, as: "sheet-lock-app-not-away")
            XCTFail("the app did not stay in the background for 2 s within 45 s of a Home press with \(what) standing (state \(app.state.rawValue)); \(newScreenOnShow())", file: file, line: line)
            return false
        }
        guard bringNewScreensBack(file: file, line: line) else { return false }
        if !waitUntil(30, { self.newLockPasswordField.exists }) {
            dumpTree(app, as: "sheet-lock-no-lock-screen")
            XCTFail("no lock screen came within 30 s of the app's return from the background with \(what) standing when it left: the lock on leaving did not come; \(newScreenOnShow())", file: file, line: line)
            return false
        }
        return true
    }

    /// The lock screen stands alone [when]: its password field is in the accessibility tree within 15 s, with the app in
    /// front; no sheet stands (`newSheetOnShow`), none of [gone] is in the tree, each by the query that found it before
    /// the lock, and no element whose id starts with vault. is either; and the field and the app are still there after
    /// those looks, so a process that ended while they were made passes none of them. The field is not asked to take a
    /// tap: after a return from the background the system's own ask for a face may stand over it, which is no part of
    /// the app. Where any fails, the tree is kept before the test fails.
    private func lockScreenStandsAlone(_ when: String, gone: [(XCUIElement, String)], file: StaticString = #filePath, line: UInt = #line) {
        let present = waitUntil(15, { self.app.state == .runningForeground && self.newLockPasswordField.exists })
        let sheet = newSheetOnShow
        let left = gone.filter { $0.0.exists }.map { $0.1 }
        let vault = anyVaultElement
        let vaultLeft: String? = vault.exists ? ((try? vault.snapshot())?.identifier ?? "one that went as it was read") : nil
        let stillThere = app.state == .runningForeground && newLockPasswordField.exists
        if !present || sheet != nil || !left.isEmpty || vaultLeft != nil || !stillThere {
            dumpTree(app, as: "sheet-lock-screen-not-alone")
        }
        XCTAssertTrue(present, "the lock screen's password field is not in the tree with the app in front \(when); \(newScreenOnShow())", file: file, line: line)
        XCTAssertNil(sheet, "\(sheet ?? "a sheet") stands over the lock screen \(when)", file: file, line: line)
        for name in left {
            XCTFail("\(name) is in the accessibility tree over the lock screen \(when)", file: file, line: line)
        }
        XCTAssertNil(vaultLeft, "an element of the open vault, \(vaultLeft ?? ""), is in the accessibility tree on the lock screen \(when)", file: file, line: line)
        XCTAssertTrue(stillThere, "the lock screen's password field went, or the app left the front (state \(app.state.rawValue)), while the looks for a sheet and the open vault were made \(when), so they prove nothing; \(newScreenOnShow())", file: file, line: line)
    }

    /// The frame of the scroll view the vault list's rows stand in, read in the root before any sheet stands: where a
    /// list drawn in the root has its top, for the lock screen's own list to be held against
    /// (`lockScreenStandsInTheRoot`). Nil, with the tree kept and the test failed, where it cannot be read.
    private func rootListFrame(file: StaticString = #filePath, line: UInt = #line) -> CGRect? {
        let list = app.scrollViews.containing(.any, identifier: "vault.title").firstMatch
        if waitUntil(15, { list.exists }), let frame = (try? list.snapshot())?.frame, frame.height >= 1 {
            return frame
        }
        dumpTree(app, as: "sheet-root-list-not-read")
        XCTFail("the scroll view of the vault list's rows could not be read in the root before the sheet, so where the lock screen stands cannot be held against it; \(newScreenOnShow())", file: file, line: line)
        return nil
    }

    /// The lock screen stands in the root [when]: the scroll view its password field stands in has its top no lower
    /// than the vault list's own had it in the root before the sheet ([root]), with four points of slack. A lock screen
    /// drawn in a sheet stands lower, its list starting at the sheet's top, and a page kept under that sheet is hidden
    /// from the accessibility tree, where no look for an element of the open vault can find it; so this is read by
    /// frames, not by that tree. Where it does not hold, or the list cannot be read, the tree is kept before the test
    /// fails.
    private func lockScreenStandsInTheRoot(_ when: String, root: CGRect, file: StaticString = #filePath, line: UInt = #line) {
        let list = app.scrollViews.containing(.any, identifier: "lock.password").firstMatch
        guard list.exists, let frame = (try? list.snapshot())?.frame, frame.height >= 1 else {
            dumpTree(app, as: "sheet-lock-list-not-read")
            XCTFail("the scroll view the lock screen's password field stands in could not be read \(when), so whether the lock screen stands in the root is not shown; \(newScreenOnShow())", file: file, line: line)
            return
        }
        if frame.minY > root.minY + 4 {
            dumpTree(app, as: "sheet-lock-screen-not-in-the-root")
            XCTFail("the lock screen's list has its top at \(frame.minY), lower than the vault list's list had its top in the root before the sheet, at \(root.minY): the lock screen stands in a sheet \(when), over whatever is kept under it; its list's frame: \(frame); \(newScreenOnShow())", file: file, line: line)
        }
    }

    /// After the unlock [when]: within 60 s the open vault stands again, its list or the item's page, and nothing of the
    /// sheet that stood before the lock comes back by itself, looked for over 3 s, as one would come back as the vault
    /// opens: no sheet stands, and none of [gone] is in the tree; and the open vault still stands after those looks, so a
    /// process that ended while they were made passes none of them. False, with the test failed, where the vault does not
    /// stand or something came back.
    private func nothingCameBack(_ when: String, gone: [(XCUIElement, String)], file: StaticString = #filePath, line: UInt = #line) -> Bool {
        let vaultStands = { self.newVaultListStands || self.element(Self.itemBack).exists }
        if !waitUntil(60, { vaultStands() || self.newSheetOnShow != nil }) {
            dumpTree(app, as: "sheet-unlock-no-vault")
            XCTFail("the open vault did not stand within 60 s \(when); \(newScreenOnShow())", file: file, line: line)
            return false
        }
        _ = waitUntil(3) { self.newSheetOnShow != nil || gone.contains(where: { $0.0.exists }) }
        let sheet = newSheetOnShow
        let back = gone.filter { $0.0.exists }.map { $0.1 }
        if sheet != nil || !back.isEmpty {
            dumpTree(app, as: "sheet-came-back-after-the-unlock")
            XCTFail("\(sheet ?? "no sheet") stands, and \(back.isEmpty ? "nothing" : back.joined(separator: ", ")) of what stood before the lock is in the tree, \(when): it came back by itself", file: file, line: line)
            return false
        }
        if app.state != .runningForeground || !vaultStands() {
            dumpTree(app, as: "sheet-unlock-vault-went")
            XCTFail("the open vault went, or the app left the front (state \(app.state.rawValue)), while the looks for what came back were made \(when), so they prove nothing; \(newScreenOnShow())", file: file, line: line)
            return false
        }
        return true
    }

    /// Where [marker] is on show: the first element whose label or value holds it, by its id, or by its type where it
    /// has none, with what it holds; nil where none does. Where the app's elements cannot be read, the test fails here,
    /// so a check that wants none never passes on an app it could not read.
    private func markerShows(_ marker: String, file: StaticString = #filePath, line: UInt = #line) -> String? {
        guard let root = try? app.snapshot() else {
            XCTFail("the app's elements could not be read to look for the marker; \(newScreenOnShow())", file: file, line: line)
            return nil
        }
        var pending: [XCUIElementSnapshot] = [root]
        var visited = 0
        while let next = pending.popLast(), visited < 20000 {
            visited += 1
            pending.append(contentsOf: next.children)
            let value = next.value.map { String(describing: $0) } ?? ""
            if next.label.contains(marker) || value.contains(marker) {
                let name = next.identifier.isEmpty ? "an element of type \(next.elementType.rawValue)" : next.identifier
                return "\(name), which holds \(next.label.contains(marker) ? next.label : value)"
            }
        }
        return nil
    }

    /// A swipe down of the sheet on show, as a person pulls a sheet down by its bar: from the bar's middle, at the height
    /// of [inBar] (an element of the sheet's bar), down to near the bottom of the window, fast.
    private func swipeSheetDown(by inBar: XCUIElement, _ what: String, file: StaticString = #filePath, line: UInt = #line) {
        guard let bar = frameOf(inBar, "the bar of \(what)", file: file, line: line),
              let window = (try? app.windows.firstMatch.snapshot())?.frame
        else { return }
        let origin = app.coordinate(withNormalizedOffset: .zero)
        let from = origin.withOffset(CGVector(dx: window.midX, dy: bar.midY))
        let to = origin.withOffset(CGVector(dx: window.midX, dy: window.minY + window.height * 0.85))
        from.press(forDuration: 0.05, thenDragTo: to, withVelocity: .fast, thenHoldForDuration: 0)
    }
}
