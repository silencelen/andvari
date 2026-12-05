import XCTest

/// What another device of the account and another account do on the server, as the new engine's screens show it after a
/// sync (a Debug build started with the new screens' argument): a shared vault made, deleted and restored by another
/// device of the account, and a vault another account shares with this one to read only. The other side is driven
/// through the job's test site (Backend.swift), never pressed in the app; a call of it that fails ends the test at once
/// with the site's own answer. Each test starts the app anew, reaches the open vault list by its own way, works under
/// names of its own for each run, and ends on the vault list. What the other side made stays on the throwaway server.
final class N6OtherSideTests: UITestCase {
    /// A shared vault another device of the account makes stands among the account's shared vaults after a sync; deleted
    /// there, the vault list says so in a notice of its own, which its Close takes away; restored there, the vault list
    /// says that in another notice, and the vault stands among the shared vaults again, not marked deleted.
    func test01_ASharedVaultMadeDeletedAndRestoredElsewhereIsShownHere() {
        let stamp = newRunStamp()
        let vault = "Other Side Vault " + stamp
        var deletedNotice = ""
        var restoredNotice = ""
        launchNewScreens()
        step("vault") {
            reachNewVault()
        }
        step("created-elsewhere") {
            if let error = OtherDevice.vault("create", vault) {
                XCTFail("another device of the account could not create the shared vault \(vault); the test site answered: \(error)")
                return
            }
        }
        step("shown-among-the-shared-vaults") {
            syncNewUntilSharedVault(named: vault, "the shared vault made by another device")
        }
        step("deleted-elsewhere") {
            if let error = OtherDevice.vault("delete", vault) {
                XCTFail("another device of the account could not delete the shared vault \(vault); the test site answered: \(error)")
                return
            }
            guard let id = syncNewUntilVaultNotice(holding: vault, otherThan: nil, "the notice that the shared vault \(vault) was deleted") else { return }
            deletedNotice = id
        }
        if deletedNotice.isEmpty { return }
        step("deleted-notice-closed") {
            closeNewVaultNotice(id: deletedNotice, "the notice that the shared vault \(vault) was deleted")
        }
        step("restored-elsewhere") {
            if let error = OtherDevice.vault("restore", vault) {
                XCTFail("another device of the account could not restore the shared vault \(vault); the test site answered: \(error)")
                return
            }
            // This device held the vault open when its deletion came, so it keeps a held copy of it, and the engine adds
            // a notice where a held copy's vault is served again.
            guard let id = syncNewUntilVaultNotice(holding: vault, otherThan: deletedNotice, "the notice that the shared vault \(vault) was restored") else { return }
            restoredNotice = id
        }
        if restoredNotice.isEmpty { return }
        step("restored-notice-closed") {
            closeNewVaultNotice(id: restoredNotice, "the notice that the shared vault \(vault) was restored")
        }
        step("shown-again-among-the-shared-vaults") {
            syncNewUntilSharedVault(named: vault, "the restored shared vault")
        }
        step("back-to-list") {
            expectNewScreen(.vaultList, timeout: 30)
        }
    }

    /// A login in a vault another account shares with this one to read only: its page offers no Edit, its kind line
    /// carries a mark after the vault's name, and its press of a move or copy opens choices that offer a copy into the
    /// personal vault and no move anywhere; the copy then stands in the personal vault, where it can be edited.
    func test02_ALoginOfAVaultSharedToReadOffersACopyAndNoMove() {
        let stamp = newRunStamp()
        let vault = "Reader Vault " + stamp
        let item = "Reader Login " + stamp
        var readerVaultId = ""
        var originalId = ""
        var personalId = ""
        launchNewScreens()
        step("vault") {
            reachNewVault()
            chooseNewListAllVaults()
        }
        step("shared-to-read-elsewhere") {
            if let error = OtherDevice.shareReadOnly(vault: vault, item: item) {
                XCTFail("another account could not share the vault \(vault) to read with this account; the test site answered: \(error)")
                return
            }
        }
        step("shown-in-the-vault-shared-to-read") {
            guard let found = syncNewUntilListedInVault(named: vault, item: item, "the login of the vault shared to read") else { return }
            readerVaultId = found
        }
        if readerVaultId.isEmpty { return }
        step("no-edit-and-a-mark-of-reading-only") {
            guard let opened = openNewEntryByItsMovePress(named: item) else { return }
            originalId = opened
            let edit = newElement(beginningWith: "vault.item.edit.")
            XCTAssertFalse(edit.exists, "the login of a vault this account only reads offers an Edit press; \(newOtherSideOnShow(edit))")
            let kind = element("vault.item.kind")
            if !expectNewFeatureRow(kind, "the kind line of the login of the vault shared to read") { return }
            let parts = kind.label.components(separatedBy: " · ")
            let markFollows = parts.firstIndex(of: vault).map { $0 < parts.count - 1 } ?? false
            XCTAssertTrue(markFollows, "the kind line of the login of a vault this account only reads carries no mark after the vault's name \(vault); it reads: \(kind.label); \(newOtherSideOnShow(kind))")
        }
        if originalId.isEmpty { return }
        step("choices-offer-a-copy-and-no-move") {
            openNewMoveChoices(itemId: originalId)
            guard let found = newPersonalMoveTarget() else { return }
            personalId = found
            XCTAssertTrue(newItemMoveBack.exists, "the item's choices of another vault were not open when their presses were looked at; \(newOtherSideOnShow(newItemMoveBack))")
            let anyMove = app.descendants(matching: .any).matching(NSPredicate(
                format: "identifier BEGINSWITH %@ AND identifier ENDSWITH %@",
                "vault.item.move.to.", ".move"
            )).firstMatch
            XCTAssertFalse(anyMove.exists, "the login of a vault this account only reads offers a move to another vault; \(newOtherSideOnShow(anyMove))")
            let own = element("vault.item.move.to." + readerVaultId + ".name")
            XCTAssertFalse(own.exists, "the login of a vault this account only reads offers its own vault as a place to go; \(newOtherSideOnShow(own))")
        }
        if personalId.isEmpty { return }
        step("copied-into-the-personal-vault") {
            let copy = element("vault.item.move.to." + personalId + ".copy")
            if !expectNewFeatureRow(copy, "the copy press of the personal vault") { return }
            pressNew(copy, "the copy press of the personal vault")
            let back = newItemMoveBack
            let said = newItemMoveSaid
            let ended = waitUntil(60) { !back.exists || said.exists }
            if said.exists {
                dumpTree(app, as: "reader-copy-not-done")
                XCTFail("the copy into the personal vault was not done; \(newOtherSideOnShow(said))")
                return
            }
            if !ended {
                dumpTree(app, as: "reader-copy-choices-stayed")
                XCTFail("the item's choices of another vault still stood 60 s after the copy press; \(newOtherSideOnShow(back))")
                return
            }
            // A copy done closes the choices and keeps the item's page.
            leaveNewItemPage()
        }
        step("copy-in-the-personal-vault-can-be-edited") {
            chooseNewListVault(id: personalId, "the personal vault")
            guard let copyId = openNewEntryByItsMovePress(named: item) else { return }
            XCTAssertNotEqual(copyId, originalId, "the personal vault's list shows the login of the vault shared to read, not a copy of it; \(newOtherSideOnShow())")
            let edit = element("vault.item.edit." + copyId)
            expectNewFeatureRow(edit, "the Edit press of the copy in the personal vault")
            leaveNewItemPage()
        }
        step("back-to-every-vault") {
            chooseNewListAllVaults()
            expectNewScreen(.vaultList, timeout: 30)
        }
    }
}
