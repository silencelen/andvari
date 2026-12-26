import AndvariCore
import SwiftUI
import UIKit

// An id drawn so that it never gains a character where it breaks over lines.

/// How the text of an id breaks over lines. An id (an email address, a server or site name, a username, a code) breaks
/// only where the break adds no character: after an @, a full stop, a slash or an underscore that is already in it (a
/// server's address only after a slash or a full stop, [addressBreaks]), and, inside a part that is wider than a whole
/// line, after any character. A hyphen is never a place to break, and a word joiner after each hyphen keeps the system
/// from breaking there: a line that ends in a hyphen reads as a word the system broke, so a reader may drop the hyphen
/// or type one that is not there. Left to itself, the system breaks a word that is wider than a line with a hyphen of
/// its own, which a reader can take for a character of the id. Plain words keep the system's own breaking. A hidden
/// value's mask (bullets, or two bullets and a card's last four digits) is kept whole. The marks that allow a break are
/// zero-width spaces and the marks that keep text together are word joiners; both go only into the text that is drawn,
/// never into what is copied or what a screen reader hears.
enum IdBreaks {
    /// The zero-width space: a place where a line may break, drawn as nothing.
    static let breakMark = Character(Unicode.Scalar(UInt32(0x200B))!)
    /// The word joiner: no line breaks on either side of it, drawn as nothing.
    static let joinMark = Character(Unicode.Scalar(UInt32(0x2060))!)
    /// The no-break space: a space no line breaks at, which keeps a line's leading symbol on the line of the words after
    /// it.
    static let keepSpace = Character(Unicode.Scalar(UInt32(0x00A0))!)
    /// The hyphen: never a place to break, and always joined to the character after it.
    static let hyphen: Character = "-"
    /// The characters after which an id or an email address may break: the set an id takes unless it is given another.
    static let idBreaks: Set<Character> = ["@", ".", "/", "_"]
    /// The characters after which a server's address may break.
    static let addressBreaks: Set<Character> = ["/", "."]
    /// The bullet of a hidden value's mask.
    static let maskDot: Character = "•"

    /// [text] without any mark that lets a line break or keeps a mask whole: what is heard and what a test reads.
    static func plain(_ text: String) -> String {
        String(String.UnicodeScalarView(text.unicodeScalars.filter { $0.value != 0x200B && $0.value != 0x2060 }))
    }

    /// [text] as it is drawn. It is split into tokens at its spaces. Where [whole] (a text that is an id as a whole),
    /// every token is an id; otherwise (an account line, a sentence that names an account and its server) only a token
    /// that [isId]. An id gets a break mark after each place it may break (after a character of [breaks]), each of its
    /// parts that does not [fits] on one line a break mark after each character, and every hyphen in it a word joiner in
    /// place of any break; a mask is kept whole; any other token stays as it is. The marks the text already holds are
    /// dropped first, so a text is never marked twice.
    static func drawn(_ text: String, whole: Bool, breaks: Set<Character> = IdBreaks.idBreaks, fits: (String) -> Bool) -> String {
        var out = ""
        var token: [Character] = []
        for c in plain(text) {
            if c.isWhitespace {
                out += drawnToken(token, whole: whole, breaks: breaks, fits: fits)
                token = []
                out.append(c)
            } else {
                token.append(c)
            }
        }
        out += drawnToken(token, whole: whole, breaks: breaks, fits: fits)
        return out
    }

    /// Whether [token], in an account line, reads as an id: it holds an @, a slash or an underscore, or a full stop with
    /// a letter after it. A plain word holds none of these, and a number never counts as an id ([isNumber]).
    static func isId(_ token: [Character]) -> Bool {
        if isNumber(token) {
            return false
        }
        for (i, c) in token.enumerated() {
            if c == "@" || c == "/" || c == "_" {
                return true
            }
            if c == ".", i + 1 < token.count, token[i + 1].isLetter {
                return true
            }
        }
        return false
    }

    /// Whether [token] is a number, such as 1.5 or 25.0: digits, full stops and commas only, at least one digit. A number
    /// in words never breaks after its full stop.
    static func isNumber(_ token: [Character]) -> Bool {
        var digit = false
        for c in token {
            if c.isNumber {
                digit = true
            } else if c != "." && c != "," {
                return false
            }
        }
        return digit
    }

    /// The parts of an id [token]: a part ends after each character of [breaks], where the next character is not one of
    /// them too, so the two slashes of "https://" stay together. A part never ends after a hyphen, whatever [breaks]
    /// holds.
    static func parts(of token: [Character], breaks: Set<Character> = IdBreaks.idBreaks) -> [[Character]] {
        var parts: [[Character]] = []
        var part: [Character] = []
        for (i, c) in token.enumerated() {
            part.append(c)
            let next: Character? = i + 1 < token.count ? token[i + 1] : nil
            if c != hyphen, breaks.contains(c), let n = next, !breaks.contains(n) {
                parts.append(part)
                part = []
            }
        }
        if !part.isEmpty {
            parts.append(part)
        }
        return parts
    }

    private static func drawnToken(_ token: [Character], whole: Bool, breaks: Set<Character>, fits: (String) -> Bool) -> String {
        if token.isEmpty {
            return ""
        }
        if token[0] == maskDot {
            return joined(token, by: joinMark)
        }
        if !whole && !isId(token) {
            return String(token)
        }
        var out = ""
        for (i, part) in parts(of: token, breaks: breaks).enumerated() {
            if i > 0 {
                out.append(breakMark)
            }
            out += fits(String(part)) ? held(part) : brokenEverywhere(part)
        }
        return out
    }

    /// [part], which fits on one line, with a word joiner after each hyphen, so the system never breaks there.
    private static func held(_ part: [Character]) -> String {
        var out = ""
        for c in part {
            out.append(c)
            if c == hyphen {
                out.append(joinMark)
            }
        }
        return out
    }

    /// [part], which is wider than a whole line, with a break mark after each character but the last; a hyphen gets a
    /// word joiner in place of the break mark, so a line never ends in a hyphen.
    private static func brokenEverywhere(_ part: [Character]) -> String {
        var out = ""
        for (i, c) in part.enumerated() {
            out.append(c)
            if c == hyphen {
                out.append(joinMark)
            } else if i + 1 < part.count {
                out.append(breakMark)
            }
        }
        return out
    }

    private static func joined(_ chars: [Character], by mark: Character) -> String {
        var out = ""
        for (i, c) in chars.enumerated() {
            if i > 0 {
                out.append(mark)
            }
            out.append(c)
        }
        return out
    }
}

/// Which rows are ids, told by what the row is, never by guessing at its words. A line in the fixed-width look, a shown
/// field value in the fixed-width face, the vault list's second line, and the two quiet lines that name the account and
/// its server on a master-password step are ids as a whole; those views say so themselves. The account lines below are
/// sentences, lines or titles that name the account: the kit page's line of its email; Settings' line of the account's
/// email; the email on the page that asks for the code sent to it and on the page that asks the operator for help; the
/// title of the page that replaces the password; and the header of the notice that the kit was wiped. Every other title,
/// line and value is plain words and keeps the system's breaking.
enum IdRows {
    static let accountLines: Set<String> = [
        "vault.kit.email", "vault.settings.email", "signUpCode.email", "operatorHelp.email", "replacePassword.title",
        "frame.kitWiped.account",
    ]

    static func isAccountLine(_ row: IphoneRow) -> Bool {
        accountLines.contains(RowNames.id(row))
    }
}

/// How an id's text is set, for measuring its parts: its text style, and whether its face is fixed-width or serif. A
/// part is measured semibold (bold where the phone asks for bold text), as wide as or wider than any weight the rows
/// draw, so a part that is measured to fit does fit.
struct IdFace {
    let style: UIFont.TextStyle
    var mono: Bool = false
    var serif: Bool = false

    /// The width of [text] in this face at the text size [size].
    func width(of text: String, at size: DynamicTypeSize, bold: Bool) -> CGFloat {
        (text as NSString).size(withAttributes: [.font: measured(at: size, bold: bold)]).width
    }

    /// The width a system symbol takes at the start of a line in this face at the text size [size], with the space no
    /// line breaks at after it ([IdBreaks.keepSpace]); where the system has no symbol of that [name], the text's size
    /// stands for the symbol.
    func width(ofSymbol name: String, at size: DynamicTypeSize, bold: Bool) -> CGFloat {
        let font = measured(at: size, bold: bold)
        let symbol = UIImage(systemName: name, withConfiguration: UIImage.SymbolConfiguration(font: font))?.size.width ?? font.pointSize
        let space = (String(IdBreaks.keepSpace) as NSString).size(withAttributes: [.font: font]).width
        return symbol + space
    }

    /// The font a part is measured in: this face at the text size [size], semibold, or bold where [bold].
    private func measured(at size: DynamicTypeSize, bold: Bool) -> UIFont {
        let traits = UITraitCollection(preferredContentSizeCategory: IdFace.category(size))
        let points = UIFont.preferredFont(forTextStyle: style, compatibleWith: traits).pointSize
        let weight: UIFont.Weight = bold ? .bold : .semibold
        var font = mono ? UIFont.monospacedSystemFont(ofSize: points, weight: weight) : UIFont.systemFont(ofSize: points, weight: weight)
        if serif, let descriptor = font.fontDescriptor.withDesign(.serif) {
            font = UIFont(descriptor: descriptor, size: points)
        }
        return font
    }

    /// The system's size category of a SwiftUI text size.
    static func category(_ size: DynamicTypeSize) -> UIContentSizeCategory {
        switch size {
        case .xSmall: return .extraSmall
        case .small: return .small
        case .medium: return .medium
        case .large: return .large
        case .xLarge: return .extraLarge
        case .xxLarge: return .extraExtraLarge
        case .xxxLarge: return .extraExtraExtraLarge
        case .accessibility1: return .accessibilityMedium
        case .accessibility2: return .accessibilityLarge
        case .accessibility3: return .accessibilityExtraLarge
        case .accessibility4: return .accessibilityExtraExtraLarge
        case .accessibility5: return .accessibilityExtraExtraExtraLarge
        @unknown default: return .accessibilityExtraExtraExtraLarge
        }
    }
}

/// A text of the shared code that is or holds an id, or a value the shared code hands as it is (an email address, a
/// server's address), drawn as [RowWords] draws a text, but broken over lines only where [IdBreaks] lets it: never with
/// an added hyphen, and never just after a hyphen. Used only for the rows [IdRows] names and the views that draw ids.
/// Where [whole], every token is taken for an id (a value in the fixed-width face); otherwise (an account line) only the
/// tokens that read as one, and its words and numbers keep the system's breaking. [breaks] are the characters an id may
/// break after: an id's and an email address's unless the view says otherwise, as a server's address does. The text
/// takes the whole width it is offered, and measures that width to know which parts of an id fit on one line; until it
/// is measured, a part longer than six characters is taken not to fit. Where [upper], its words are written in upper
/// case, as a section's header writes them. Where [centred], each of its lines is centred in that width. Where it has a
/// [symbol], that system symbol leads its first line as part of the text, in the text's size and colour, so a centred
/// line centres with it; each part is then measured against the width left beside the symbol. A screen reader hears
/// [spoken] where it is given, else the text itself without any mark, and never the symbol.
struct RowIdWords: View {
    /// The words as the shared code shows them, before any mark goes in.
    let words: String
    /// Whether the words are a placeholder, drawn in the italic gold of every row.
    let placeholder: Bool
    let face: IdFace
    var font: Font = .body
    var color: Color = Palette.ink
    var whole: Bool = false
    var upper: Bool = false
    var spoken: String? = nil
    var breaks: Set<Character> = IdBreaks.idBreaks
    var centred: Bool = false
    var symbol: String? = nil

    @Environment(\.dynamicTypeSize) private var typeSize
    @Environment(\.legibilityWeight) private var legibility
    @State private var lineWidth: CGFloat = 0

    /// How much wider than its measure a part may draw: the measure's face is close to the drawn one, not the same.
    private static let margin: CGFloat = 1.05
    /// The longest part taken to fit before the width is measured.
    private static let unmeasuredLongest = 6

    var body: some View {
        let plain = IdBreaks.plain(upper ? words.uppercased() : words)
        placed(drawnWords(IdBreaks.drawn(plain, whole: whole, breaks: breaks, fits: fits)))
            .background {
                GeometryReader { geometry in
                    Color.clear
                        .onAppear {
                            lineWidth = geometry.size.width
                        }
                        .onChange(of: geometry.size.width) { _, now in
                            lineWidth = now
                        }
                }
                .accessibilityHidden(true)
            }
            .accessibilityLabel(Text(verbatim: spoken ?? plain))
    }

    private func fits(_ part: String) -> Bool {
        if lineWidth <= 0 {
            return part.count <= RowIdWords.unmeasuredLongest
        }
        let bold = legibility == .bold
        // The symbol shares the first line with the first part, with no place to break between them, so every part is
        // measured against the width left beside the symbol.
        let room = lineWidth - (symbol.map { face.width(ofSymbol: $0, at: typeSize, bold: bold) } ?? 0)
        return face.width(of: part, at: typeSize, bold: bold) * RowIdWords.margin <= room
    }

    /// The drawn text across the whole width it is offered: at the leading edge, or with each line centred where
    /// [centred].
    @ViewBuilder private func placed<V: View>(_ drawn: V) -> some View {
        if centred {
            drawn
                .multilineTextAlignment(.center)
                .frame(maxWidth: .infinity, alignment: .center)
        } else {
            drawn
                .frame(maxWidth: .infinity, alignment: .leading)
        }
    }

    /// Words not approved yet keep the italic gold of every row.
    @ViewBuilder private func drawnWords(_ drawn: String) -> some View {
        if placeholder {
            led(Text(verbatim: drawn))
                .font(font)
                .italic()
                .foregroundStyle(Palette.goldText)
        } else {
            led(Text(verbatim: drawn))
                .font(font)
                .foregroundStyle(color)
        }
    }

    /// [line] led by the symbol where there is one, joined to it as one text by a space no line breaks at: the symbol
    /// takes the text's size and colour and stays on the text's first line.
    private func led(_ line: Text) -> Text {
        guard let symbol else {
            return line
        }
        return Text(Image(systemName: symbol)) + Text(verbatim: String(IdBreaks.keepSpace)) + line
    }
}

extension RowIdWords {
    /// A text of the shared code, drawn in its words as shown; a placeholder keeps its marks and the italic gold.
    init(
        text: IphoneText,
        face: IdFace,
        font: Font = .body,
        color: Color = Palette.ink,
        whole: Bool = false,
        upper: Bool = false,
        spoken: String? = nil,
        breaks: Set<Character> = IdBreaks.idBreaks,
        centred: Bool = false,
        symbol: String? = nil
    ) {
        self.init(
            words: RowNames.words(text), placeholder: RowNames.isPlaceholder(text), face: face, font: font, color: color,
            whole: whole, upper: upper, spoken: spoken, breaks: breaks, centred: centred, symbol: symbol
        )
    }

    /// A value the shared code hands as it is, such as an email address or a server's address: never a placeholder.
    init(
        value: String,
        face: IdFace,
        font: Font = .body,
        color: Color = Palette.ink,
        whole: Bool = false,
        upper: Bool = false,
        spoken: String? = nil,
        breaks: Set<Character> = IdBreaks.idBreaks,
        centred: Bool = false,
        symbol: String? = nil
    ) {
        self.init(
            words: value, placeholder: false, face: face, font: font, color: color, whole: whole, upper: upper,
            spoken: spoken, breaks: breaks, centred: centred, symbol: symbol
        )
    }
}
