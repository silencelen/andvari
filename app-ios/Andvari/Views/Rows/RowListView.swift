#if DEBUG
import AndvariCore
import SwiftUI
import UIKit
import UniformTypeIdentifiers

/// Any list of rows of the shared code, drawn from top to bottom in a scroll view. The list decides everything: which
/// row shows, its words, whether a press is enabled. This view keeps only what a person types, the focus, and a file
/// waiting to be saved, and obeys the list's own properties: centred rows on a first screen, a refused way back, and a
/// screen that does not dim. A new screen key forgets every typed text and tells a screen reader that the screen
/// changed. Debug builds only, behind `NewEngineSwitch`.
struct RowListView: View {
    let list: IphoneRowList
    let screens: IphoneScreens
    @StateObject private var desk = RowDesk()
    @FocusState private var focused: String?

    var body: some View {
        let shape = RowShape(list)
        let ctx = RowContext(shape: shape, screens: screens, focus: $focused)
        NavigationStack {
            GeometryReader { geometry in
                ScrollView {
                    VStack(alignment: .leading, spacing: 14) {
                        ForEach(RowItem.of(list.rows)) { item in
                            RowView(row: item.row, ctx: ctx, desk: desk)
                        }
                    }
                    .padding(.horizontal, 20)
                    .padding(.vertical, 16)
                    .frame(
                        maxWidth: .infinity,
                        minHeight: list.centred ? geometry.size.height : 0,
                        alignment: list.centred ? .center : .top
                    )
                }
                .scrollDismissesKeyboard(.interactively)
            }
            .background(TreasuryBackground())
            .navigationBarTitleDisplayMode(.inline)
            .navigationBarBackButtonHidden(true)
            .toolbar {
                ToolbarItem(placement: .topBarLeading) {
                    if let back = shape.back {
                        RowBackView(row: back)
                    }
                }
            }
        }
        .interactiveDismissDisabled(list.backRefused)
        .alert(
            Text(verbatim: shape.over.map { RowNames.words($0.question) } ?? ""),
            isPresented: Binding(get: { shape.over != nil }, set: { _ in }),
            presenting: shape.over
        ) { ask in
            Button(role: RowListView.role(of: ask.no, otherwise: .cancel)) {
                desk.press(ask.no, shape: shape)
            } label: {
                Text(verbatim: RowNames.words(ask.no.label))
            }
            .accessibilityIdentifier(RowNames.id(ask.no))
            Button(role: RowListView.role(of: ask.yes, otherwise: nil)) {
                desk.press(ask.yes, shape: shape)
            } label: {
                Text(verbatim: RowNames.words(ask.yes.label))
            }
            .accessibilityIdentifier(RowNames.id(ask.yes))
        } message: { ask in
            Text(verbatim: RowListView.message(of: ask))
        }
        .fileExporter(
            isPresented: Binding(get: { desk.fileToSave != nil }, set: { shown in
                if !shown {
                    desk.fileToSave = nil
                }
            }),
            document: desk.fileToSave.map { MemoryFile(data: $0.data) },
            contentType: .data,
            defaultFilename: desk.fileToSave?.name
        ) { _ in
            // The exporter writes the bytes to a file of its own for the system's sheet; none is left behind.
            TemporaryFiles.clear()
            desk.fileToSave = nil
        }
        .onAppear {
            UIApplication.shared.isIdleTimerDisabled = list.keepAwake
            desk.keep(shape)
        }
        .onDisappear {
            UIApplication.shared.isIdleTimerDisabled = false
        }
        .onChange(of: list.keepAwake) { _, awake in
            UIApplication.shared.isIdleTimerDisabled = awake
        }
        .onChange(of: list.screenKey) { _, _ in
            focused = nil
            UIAccessibility.post(notification: .screenChanged, argument: nil)
        }
        .onChange(of: shape.signature) { _, _ in
            desk.keep(shape)
        }
    }

    /// The role of an answer of the iPhone's own question: a danger press is destructive.
    static func role(of press: IphoneRow.Press, otherwise: ButtonRole?) -> ButtonRole? {
        press.style == RowNames.styleDanger ? ButtonRole.destructive : otherwise
    }

    /// The words of a question over the screen's body: the iPhone's own question carries words only, so the lines and
    /// notices of the body are its message, one to a line.
    static func message(of ask: IphoneRow.Ask) -> String {
        var lines: [String] = []
        for row in ask.body {
            if let line = row as? IphoneRow.Line {
                lines.append(RowNames.words(line.text))
            } else if let notice = row as? IphoneRow.Notice {
                lines.append(RowNames.words(notice.text))
            }
        }
        return lines.joined(separator: "\n")
    }
}

/// One row, drawn by the view of its kind. A kind this build does not know is drawn as a marked line with its class
/// name and id. The way back is drawn in the bar and a question over the screen by the list, so neither is drawn here.
struct RowView: View {
    let row: IphoneRow
    let ctx: RowContext
    let desk: RowDesk

    var body: some View {
        switch row {
        case let r as IphoneRow.Title:
            RowTitleView(row: r)
        case let r as IphoneRow.Line:
            RowLineView(row: r)
        case let r as IphoneRow.Moment:
            RowMomentView(row: r)
        case let r as IphoneRow.Notice:
            RowNoticeView(row: r, ctx: ctx, desk: desk)
        case let r as IphoneRow.Press:
            RowPressView(row: r, ctx: ctx, desk: desk)
        case let r as IphoneRow.Back:
            if let drawn = ctx.shape.back, drawn === r {
                EmptyView()
            } else {
                RowBackView(row: r)
            }
        case let r as IphoneRow.Input:
            RowInputView(row: r, ctx: ctx, desk: desk)
        case let r as IphoneRow.Tick:
            RowTickView(row: r, ctx: ctx)
        case let r as IphoneRow.Pick:
            RowPickView(row: r)
        case let r as IphoneRow.Waiting:
            RowWaitingView(row: r)
        case let r as IphoneRow.Code:
            RowCodeView(row: r)
        case let r as IphoneRow.Scan:
            RowScanView(row: r)
        case let r as IphoneRow.Ask:
            if let drawn = ctx.shape.over, drawn === r {
                EmptyView()
            } else {
                RowAskView(row: r, ctx: ctx, desk: desk)
            }
        case let r as IphoneRow.Mark:
            RowMarkView(row: r)
        case let r as IphoneRow.Gap:
            RowGapView(row: r)
        case let r as IphoneRow.Many:
            RowManyView(row: r)
        default:
            RowUnknownView(row: row)
        }
    }
}
#endif
