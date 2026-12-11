#if DEBUG
import AndvariCore
import SwiftUI

/// Whether the new root opens on the gallery of rows: a Debug build started with `-AndvariRowGallery` beside
/// `-AndvariNewEngine`. A Release build compiles none of this: it draws the new engine's screens with no gallery.
enum RowGallerySwitch {
    static let argument = "-AndvariRowGallery"
    /// `-AndvariRowGalleryPage <n>` beside it opens the gallery on its n-th page (from 1) instead of the first: a UI
    /// test that needs one page reaches it without stepping through the others. It selects the page only.
    static let pageArgument = "-AndvariRowGalleryPage"

    static var isOn: Bool {
        ProcessInfo.processInfo.arguments.contains(argument)
    }

    /// The page the gallery opens on, counted from 0: the one `pageArgument` names, else the first.
    static var startPage: Int {
        let arguments = ProcessInfo.processInfo.arguments
        guard let i = arguments.firstIndex(of: pageArgument), i + 1 < arguments.count,
              let n = Int(arguments[i + 1]), n >= 1 else { return 0 }
        return n - 1
    }
}

/// The shared code's gallery of rows, one page at a time, each drawn by `RowListView`, with a plain control under it to
/// step through the pages and to go back to the new root. Every change the shared code reports draws the page again.
/// Debug builds only, behind `NewEngineSwitch`.
struct RowGalleryView: View {
    @ObservedObject var model: IphoneModel
    let close: () -> Void
    @State private var page = RowGallerySwitch.startPage

    var body: some View {
        VStack(spacing: 0) {
            if let screens = model.rowScreens {
                let pages = max(RowNames.galleryPages(screens), 1)
                let shown = min(max(page, 0), pages - 1)
                RowListView(list: RowNames.gallery(screens, page: shown), screens: screens)
                bar(shown: shown, pages: pages)
            } else {
                Spacer()
                Text(verbatim: model.notBuilt ?? "")
                    .font(.footnote.monospaced())
                    .accessibilityIdentifier("rows-gallery-not-built")
                Spacer()
                bar(shown: 0, pages: 1)
            }
        }
    }

    private func bar(shown: Int, pages: Int) -> some View {
        HStack(spacing: 24) {
            Button {
                close()
            } label: {
                Image(systemName: "xmark")
            }
            .accessibilityIdentifier("rows-gallery-close")
            Spacer()
            Button {
                page = shown - 1
            } label: {
                Image(systemName: "chevron.left")
            }
            .disabled(shown <= 0)
            .accessibilityIdentifier("rows-gallery-previous")
            Text(verbatim: String(shown + 1) + " / " + String(pages))
                .font(.footnote.monospacedDigit())
                .foregroundStyle(Palette.inkDim)
                .accessibilityIdentifier("rows-gallery-page")
            Button {
                page = shown + 1
            } label: {
                Image(systemName: "chevron.right")
            }
            .disabled(shown >= pages - 1)
            .accessibilityIdentifier("rows-gallery-next")
        }
        .font(.title3)
        .foregroundStyle(Palette.goldText)
        .padding(.horizontal, 20)
        .padding(.vertical, 12)
        .background(Palette.raised)
    }
}
#endif
