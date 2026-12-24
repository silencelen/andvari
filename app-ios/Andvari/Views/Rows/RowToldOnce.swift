/// What VoiceOver has said since the app started of the notices that come up by themselves (their lines have a once
/// key), which someone who does not see the page would find only by chance. A notice can stand on several pages, on a
/// sheet and on the list under it, and again after a lock, so each line is said by its key, wherever it is drawn. Only
/// the keys are kept, and a key holds no word of the vault. Nothing here draws or says anything.
struct RowToldOnce {
    /// A line of a notice: the key it is said once by, and its words.
    struct Line: Equatable {
        let key: String
        let words: String
    }

    /// The page on show, and the lines of the notices on it.
    struct Stand: Equatable {
        let page: RowVoiceOverTarget.Page
        let lines: [Line]
    }

    private var told: Set<String> = []

    /// The words of those `lines` that were not said yet, in their order. From now on they count as said.
    mutating func next(of lines: [Line]) -> [String] {
        var words: [String] = []
        for line in lines where told.insert(line.key).inserted {
            words.append(line.words)
        }
        return words
    }
}
