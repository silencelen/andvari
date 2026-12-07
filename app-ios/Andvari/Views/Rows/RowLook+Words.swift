import SwiftUI

// The measures of the rows of words: a notice's frame and the cells of a code's groups.
extension RowLook {
    /// A notice's corner radius and the space inside its frame.
    static let noticeRadius: CGFloat = 10
    static let noticePad: CGFloat = 14
    /// How strongly a notice's tone tints its fill, and how strongly it draws its border.
    static let noticeTint: Double = 0.12
    static let noticeEdge: Double = 0.6
    /// A code group's outlined cell: its corner radius, and the space inside it above and below and at its sides.
    static let codeCellRadius: CGFloat = 8
    static let codeCellPadV: CGFloat = 8
    static let codeCellPadH: CGFloat = 10
}
