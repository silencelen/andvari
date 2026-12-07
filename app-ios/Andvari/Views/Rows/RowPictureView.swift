import AndvariCore
import CoreImage.CIFilterBuiltins
import SwiftUI
import UIKit

// The view of a picture to scan.

/// A picture to scan: a QR code in byte mode of the bytes the row reads at this drawing, correction level M, black on
/// white with a white margin, scaled without smoothing, about 240 points square and never wider than the row. The bytes
/// and the image are locals of the drawing: nothing is kept and nothing is logged. No bytes: nothing stands in the
/// picture's place. With a label, the picture is one element that says it; without one, it is not announced.
struct RowPictureView: View {
    let row: IphoneRow.Picture

    var body: some View {
        if let data = RowNames.picture(row), let image = RowPictureView.image(data) {
            if let label = row.label {
                drawn(image)
                    .accessibilityElement(children: .ignore)
                    .accessibilityLabel(RowNames.words(label))
                    .accessibilityIdentifier(RowNames.id(row))
            } else {
                drawn(image)
                    .accessibilityHidden(true)
                    .accessibilityIdentifier(RowNames.id(row))
            }
        }
    }

    private func drawn(_ image: UIImage) -> some View {
        Image(uiImage: image)
            .interpolation(.none)
            .resizable()
            .scaledToFit()
            .padding(16)
            .background(Color.white)
            .frame(maxWidth: 240)
            .frame(maxWidth: .infinity)
    }

    /// The QR code of these bytes, made on this device for this drawing only.
    private static func image(_ data: Data) -> UIImage? {
        let filter = CIFilter.qrCodeGenerator()
        filter.message = data
        filter.correctionLevel = "M"
        guard let output = filter.outputImage?.transformed(by: CGAffineTransform(scaleX: 8, y: 8)),
              let cg = CIContext().createCGImage(output, from: output.extent) else { return nil }
        return UIImage(cgImage: cg)
    }
}
