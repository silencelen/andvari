import AndvariCore
import CoreImage.CIFilterBuiltins
import SwiftUI
import UIKit

// The view of the camera's control.

/// The camera's control: its label over a press that opens the camera in a sheet. The first QR code read in one opening
/// is handed once to the row's reader and the sheet closes; the press is drawn off while the row is off and wherever
/// the camera may not be opened. A camera that reads a recovery kit (`kitCode`) shows the kit's hidden line in place of
/// its picture while the screen is captured.
struct RowScanView: View {
    let row: IphoneRow.Scan

    var body: some View {
        VStack(alignment: .leading, spacing: 8) {
            RowWords(text: row.label, font: .subheadline, color: Palette.inkDim)
            RowScanPress(label: RowNames.words(row.label), enabled: row.enabled, kitCode: row.kitCode) { text in
                RowNames.read(row, text: text)
            }
        }
        .frame(maxWidth: .infinity, alignment: .leading)
        .accessibilityElement(children: .contain)
        .accessibilityIdentifier(RowNames.id(row))
    }
}
