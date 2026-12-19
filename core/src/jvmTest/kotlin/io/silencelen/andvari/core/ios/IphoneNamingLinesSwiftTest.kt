package io.silencelen.andvari.core.ios

import java.io.File
import kotlin.test.Test
import kotlin.test.assertTrue
import kotlin.test.fail

/**
 * The two quiet lines that name whose vault and which server a master-password step is for (`RowNamingView` in
 * RowWordViews.swift) are ids drawn whole, broken over lines only where the break adds no character, so that no line
 * ever ends in a hyphen of the id, which a reader may drop or take for one the system added. Checked here from the
 * Swift sources, as the iPhone's own tests run only on the Mac:
 *
 * 1. An id or an email address may break after an @, a full stop, a slash or an underscore; a server's address only
 *    after a slash or a full stop.
 * 2. No set of characters an id breaks after holds a hyphen.
 * 3. A hyphen is joined to the character after it by a word joiner, in a part that fits on a line and in a part wider
 *    than a line, where the joiner takes the place of the break mark.
 * 4. The server line is the server's full address in the fixed-width face and the account line is the email, each dim,
 *    centred, led by its symbol and found by its own id; neither line is ever cut.
 * 5. The list draws a naming row with that view.
 * 6. A field's description reaches VoiceOver: the secret field sets its accessibility hint from its hint, and the input
 *    row hands the row's description on to its field, secret or plain.
 *
 * The sources are read with their comments blanked, so a word in a comment never counts as code, and no check depends
 * on how the code is laid out.
 */
class IphoneNamingLinesSwiftTest {
    private val root: File = run {
        var dir: File? = File("").absoluteFile
        var steps = 0
        while (dir != null && steps < 64) {
            if (File(dir, "app-ios/project.yml").isFile && File(dir, "core/src").isDirectory) return@run dir
            dir = dir.parentFile
            steps++
        }
        fail("no app-ios/project.yml with core/src above ${File("").absolutePath}")
    }

    private fun source(path: String): String = File(root, path).also { assertTrue(it.isFile, "$it") }.readText()

    /** The Swift file at [path], its comments blanked. */
    private fun swift(path: String): String = blankComments(source(path))

    /** IdBreaks in RowIdWords.swift, from its head to its closing brace. */
    private fun idBreaks(): String =
        block(swift(ID_WORDS), Regex("""\benum\s+IdBreaks\b""")) ?: fail("$ID_WORDS has no enum IdBreaks")

    /** RowNamingView in RowWordViews.swift, from its head to its closing brace. */
    private fun namingView(): String =
        block(swift(WORD_VIEWS), Regex("""\bstruct\s+RowNamingView\b"""))
            ?: fail("$WORD_VIEWS has no struct RowNamingView")

    /**
     * The labelled arguments of the line that RowNamingView draws through RowIdWords with the accessibility id of the
     * row's own id and [suffix]. A line is a call of RowIdWords and the modifiers after it, up to the next such call.
     */
    private fun namingLine(suffix: String): Map<String, String> {
        val naming = namingView()
        val lines = calls(naming, "RowIdWords")
        assertTrue(
            lines.isNotEmpty(),
            "RowNamingView draws no line through RowIdWords, the view that never breaks an id with an added hyphen",
        )
        for ((i, line) in lines.withIndex()) {
            val tail = naming.substring(line.end + 1, if (i + 1 < lines.size) lines[i + 1].start else naming.length)
            val ids = calls(tail, "accessibilityIdentifier").map { squeeze(it.args) }
            if (ids.any { "RowNames.id(row)" in it && it.endsWith("$suffix\"") }) return arguments(line.args)
        }
        fail("RowNamingView draws no RowIdWords with the accessibility id RowNames.id(row) + \"$suffix\"")
    }

    /** What is wrong with the declaration of the set [name] in [breaks] against [expected]; null where nothing is. */
    private fun declaredSet(breaks: String, name: String, expected: List<String>): String? {
        val heads = Regex("""\bstatic\s+let\s+$name\s*:\s*Set<Character>\s*=\s*\[""").findAll(breaks).toList()
        if (heads.size != 1) return "IdBreaks declares `static let $name: Set<Character> = [...]` ${heads.size} times"
        val open = heads[0].range.last
        val close = closing(breaks, open)
        if (close < 0) return "IdBreaks.$name: its set is never closed"
        val literal = breaks.substring(open + 1, close)
        val members = strings(literal)
        val others = outsideStrings(literal).filterNot { it.isWhitespace() || it == ',' }
        if (others.isNotEmpty()) return "IdBreaks.$name holds more than written characters: $others"
        if (members.size == expected.size && members.toSet() == expected.toSet()) return null
        return "IdBreaks.$name is ${show(members)}, not exactly ${show(expected)}"
    }

    /**
     * What is wrong with the builder [name] in [breaks], which builds [what], against [shape]; null where nothing is.
     */
    private fun builder(breaks: String, name: String, what: String, shape: Regex, does: String): String? {
        val body = block(breaks, Regex("""\bfunc\s+$name\s*\(""")) ?: return "IdBreaks has no func $name for $what"
        return if (shape.containsMatchIn(body)) null else "IdBreaks.$name, which builds $what, does not $does"
    }

    /**
     * Attack: a set that gains or loses a place to break, such as a hyphen among an id's, or a server's address that
     * breaks where an email does.
     */
    @Test
    fun theBreakSetsAreExactlyThoseOfAnIdAndOfAnAddress() {
        val breaks = idBreaks()
        val problems = listOfNotNull(
            declaredSet(breaks, "idBreaks", listOf("@", ".", "/", "_")),
            declaredSet(breaks, "addressBreaks", listOf("/", ".")),
        )
        assertTrue(problems.isEmpty(), problems.joinToString("\n"))
    }

    /** Attack: a hyphen put back among the places an id may break, so that a line may end in the id's own hyphen. */
    @Test
    fun noBreakSetHoldsAHyphen() {
        val text = swift(ID_WORDS)
        val heads = SET_LITERAL.findAll(text).toList()
        assertTrue(heads.isNotEmpty(), "the bed: $ID_WORDS writes out no set of characters an id breaks after")
        val holding = heads.mapNotNull { head ->
            val open = head.range.last
            val close = closing(text, open)
            if (close < 0) return@mapNotNull "$ID_WORDS:${line(text, open)}: a set of characters that is never closed"
            val literal = text.substring(open + 1, close)
            val members = strings(literal)
            val named = HYPHEN_NAME.containsMatchIn(outsideStrings(literal))
            if ("-" !in members && !named) return@mapNotNull null
            val set = head.groupValues[1].ifEmpty { "written out" }
            "$ID_WORDS:${line(text, open)}: the set $set holds \"-\": ${show(members)}" +
                if (named) " and the hyphen constant" else ""
        }
        assertTrue(holding.isEmpty(), holding.joinToString("\n"))
    }

    /**
     * Attack: a hyphen left without its word joiner in a part that fits on a line or in a part wider than a line, or a
     * break mark put after the hyphen of a part wider than a line, so that the system may end a line in the id's own
     * hyphen.
     */
    @Test
    fun aHyphenIsJoinedToTheCharacterAfterIt() {
        val breaks = idBreaks()
        val problems = mutableListOf<String>()
        val hyphen = HYPHEN.find(breaks)
        if (hyphen == null || strings(hyphen.groupValues[1]) != listOf("-")) {
            problems += "IdBreaks has no `static let hyphen: Character = \"-\"`"
        }
        if (!JOIN_MARK.containsMatchIn(breaks)) problems += "IdBreaks.joinMark is not the word joiner, 0x2060"
        val pick = PICK.find(breaks)
        if (pick == null) {
            problems += "IdBreaks picks no builder by whether a part fits: no `fits(String(part)) ? a(part) : b(part)`"
        } else {
            val (_, fitting, overWide) = pick.destructured
            builder(
                breaks, fitting, "a part that fits on a line", JOINED,
                "add the join mark right after each hyphen it appends",
            )?.let { problems += it }
            builder(
                breaks, overWide, "a part wider than a line", JOINED_IN_PLACE_OF_BREAK,
                "add the join mark right after each hyphen it appends, in place of the break mark",
            )?.let { problems += it }
        }
        assertTrue(problems.isEmpty(), problems.joinToString("\n"))
    }

    /**
     * Attack: the server line drawn from another value, in another face or colour, off centre, without its symbol, or
     * with an email's breaks in place of an address's.
     */
    @Test
    fun theServerLineIsTheFullAddressCentredInTheFixedWidthFace() {
        val problems = expect(namingLine(".server"), "RowNamingView's server line", SERVER_LINE)
        assertTrue(problems.isEmpty(), problems.joinToString("\n"))
    }

    /** Attack: the account line in another face or colour, off centre, without its symbol, or with other breaks. */
    @Test
    fun theAccountLineIsTheEmailCentredAfterAPerson() {
        val problems = expect(namingLine(".account"), "RowNamingView's account line", ACCOUNT_LINE)
        assertTrue(problems.isEmpty(), problems.joinToString("\n"))
    }

    /** Attack: a line limit on either naming line, which cuts a long email or server address short. */
    @Test
    fun neitherNamingLineIsEverCut() {
        assertTrue("lineLimit" !in namingView(), "RowNamingView limits its lines, which cuts a long email or address")
    }

    /** Attack: a naming line made selectable, so that a copy carries the break marks drawn into it, not the raw value. */
    @Test
    fun neitherNamingLineCanBeSelectedAndCopied() {
        assertTrue("textSelection" !in namingView(), "RowNamingView makes its lines selectable")
        assertTrue("textSelection" !in swift(ID_WORDS), "$ID_WORDS makes the lines it draws selectable")
    }

    /** Attack: a naming row the list does not draw with its view, so that it shows as an unknown row or not at all. */
    @Test
    fun theListDrawsANamingRowWithItsView() {
        val view = block(swift(LIST_VIEW), Regex("""\bstruct\s+RowView\b"""))
            ?: fail("$LIST_VIEW has no struct RowView")
        assertTrue(
            NAMING_CASE.containsMatchIn(view),
            "RowView has no `case let r as IphoneRow.Naming:` that draws RowNamingView(row: r)",
        )
    }

    /** Attack: a secret field whose description VoiceOver never reads, so one who cannot see the screen misses it. */
    @Test
    fun theSecretFieldSetsItsAccessibilityHintFromItsHint() {
        val field = block(swift(SECRET_FIELDS), Regex("""\bstruct\s+SecretTextField\b"""))
            ?: fail("$SECRET_FIELDS has no struct SecretTextField")
        val problems = mutableListOf<String>()
        if (!HINT_VAR.containsMatchIn(field)) problems += "SecretTextField has no `var hint: String?`"
        if (!HINT_SET.containsMatchIn(field)) {
            problems += "SecretTextField never sets its field's accessibilityHint from its hint"
        }
        assertTrue(problems.isEmpty(), problems.joinToString("\n"))
    }

    /**
     * Attack: an input row whose description never reaches its field, secret or plain, so that VoiceOver reads the
     * field without it.
     */
    @Test
    fun theInputRowHandsItsDescriptionToItsField() {
        val text = swift(INPUT_VIEW)
        val problems = mutableListOf<String>()
        val input = block(text, Regex("""\bstruct\s+RowInputView\b"""))
            ?: fail("$INPUT_VIEW has no struct RowInputView")
        val handed = calls(input, "RowLineField").map { arguments(it.args)["described"] }
        if (handed.isEmpty() || handed.any { it == null || !ROW_DESCRIBED.containsMatchIn(it) }) {
            problems += "RowInputView does not hand the row's described to RowLineField: described = $handed"
        }
        val field = block(text, Regex("""\bstruct\s+RowLineField\b"""))
            ?: fail("$INPUT_VIEW has no struct RowLineField")
        val hints = calls(field, "SecretTextField").map { arguments(it.args)["hint"] }
        if (hints.isEmpty() || hints.any { it != "described" }) {
            problems += "RowLineField does not hand its description to SecretTextField as its hint: hint = $hints"
        }
        if (!SPOKEN_HINT_USE.containsMatchIn(field)) {
            problems += "RowLineField's plain field does not read its description: no SpokenHint(words: described)"
        }
        val spoken = block(text, Regex("""\bstruct\s+SpokenHint\b"""))
        if (spoken == null || ".accessibilityHint(" !in spoken) {
            problems += "SpokenHint does not set the accessibilityHint of the field it is on"
        }
        assertTrue(problems.isEmpty(), problems.joinToString("\n"))
    }

    private companion object {
        const val ID_WORDS = "app-ios/Andvari/Views/Rows/RowIdWords.swift"
        const val WORD_VIEWS = "app-ios/Andvari/Views/Rows/RowWordViews.swift"
        const val LIST_VIEW = "app-ios/Andvari/Views/Rows/RowListView.swift"
        const val INPUT_VIEW = "app-ios/Andvari/Views/Rows/RowInputView.swift"
        const val SECRET_FIELDS = "app-ios/Andvari/Support/SecretFields.swift"

        /** The server line: the server's full address in the fixed-width face, dim, centred, led by a server. */
        val SERVER_LINE = mapOf(
            "value" to "row.origin",
            "font" to ".footnote.monospaced()",
            "color" to "Palette.inkDim",
            "breaks" to "IdBreaks.addressBreaks",
            "centred" to "true",
            "symbol" to "\"server.rack\"",
        )

        /** The account line: the email in the footnote face, dim, centred, led by a person. */
        val ACCOUNT_LINE = mapOf(
            "font" to ".footnote",
            "color" to "Palette.inkDim",
            "breaks" to "IdBreaks.idBreaks",
            "centred" to "true",
            "symbol" to "\"person\"",
        )

        /** A set of characters written out: its name where it has one, then the bracket that opens its members. */
        val SET_LITERAL = Regex("""(?:(\w+)\s*:\s*)?Set<Character>\s*(?:=\s*|\(\s*)\[""")

        /** The hyphen constant named in code. */
        val HYPHEN_NAME = Regex("""\bhyphen\b""")

        /** The hyphen constant's declaration, with its value. */
        val HYPHEN = Regex("""\bstatic\s+let\s+hyphen\s*:\s*Character\s*=\s*("[^"\n]*")""")

        /** The join mark's declaration as the word joiner. */
        val JOIN_MARK = Regex("""\bstatic\s+let\s+joinMark\b[^\n]*\b0x2060\b""")

        /** The choice between the builder of a part that fits on a line and the builder of a part wider than one. */
        val PICK = Regex("""\bfits\(\s*String\(\s*(\w+)\s*\)\s*\)\s*\?\s*(\w+)\(\s*\1\s*\)\s*:\s*(\w+)\(\s*\1\s*\)""")

        /** A character appended and then, where it is the hyphen, the join mark appended right after it. */
        const val APPENDED_THEN_JOINED =
            """\.append\(\s*(\w+)\s*\)\s*if\s+(?:\1\s*==\s*(?:\w+\.)?hyphen|(?:\w+\.)?hyphen\s*==\s*\1)\s*""" +
                """\{\s*\w+\.append\(\s*(?:\w+\.)?joinMark\s*\)\s*\}"""
        val JOINED = Regex(APPENDED_THEN_JOINED)

        /** The same, with any other mark only in the branch for a character that is not the hyphen. */
        val JOINED_IN_PLACE_OF_BREAK = Regex(APPENDED_THEN_JOINED + """\s*else\b""")

        val NAMING_CASE =
            Regex("""\bcase\s+let\s+(\w+)\s+as\s+IphoneRow\.Naming\s*:\s*RowNamingView\(\s*row\s*:\s*\1\s*\)""")
        val HINT_VAR = Regex("""\bvar\s+hint\s*:\s*String\?""")
        val HINT_SET = Regex("""\.accessibilityHint\s*=\s*hint\b""")
        val ROW_DESCRIBED = Regex("""^row\.described\b""")
        val SPOKEN_HINT_USE = Regex("""\bSpokenHint\(\s*words\s*:\s*described\s*\)""")
        val LABELLED = Regex("""^\s*(\w+)\s*:(.*)$""", RegexOption.DOT_MATCHES_ALL)

        /** A call: where its name starts, the text between its brackets, and where its closing bracket is. */
        class Call(val start: Int, val args: String, val end: Int)

        /**
         * [text] with each comment, of a line or a block, turned into spaces and its line breaks kept, so that a word
         * in a comment never counts as code and an index still points at the same place in the file. String literals
         * are kept as they are.
         */
        fun blankComments(text: String): String {
            val out = StringBuilder(text)
            var i = 0
            while (i < text.length) {
                when {
                    text[i] == '"' -> i = stringEnd(text, i)
                    text.startsWith("//", i) -> while (i < text.length && text[i] != '\n') out.setCharAt(i++, ' ')
                    text.startsWith("/*", i) -> {
                        var depth = 0
                        do {
                            val opens = text.startsWith("/*", i)
                            val closes = !opens && text.startsWith("*/", i)
                            if (opens || closes) {
                                depth += if (opens) 1 else -1
                                out.setCharAt(i, ' ')
                                out.setCharAt(i + 1, ' ')
                                i += 2
                            } else {
                                if (text[i] != '\n') out.setCharAt(i, ' ')
                                i++
                            }
                        } while (depth > 0 && i < text.length)
                    }
                    else -> i++
                }
            }
            return out.toString()
        }

        /** The index just past the string literal that opens at [start] in [text], of one line or of several. */
        fun stringEnd(text: String, start: Int): Int {
            if (text.startsWith("\"\"\"", start)) {
                val end = text.indexOf("\"\"\"", start + 3)
                return if (end < 0) text.length else end + 3
            }
            var i = start + 1
            while (i < text.length) {
                when (text[i]) {
                    '\\' -> i += 2
                    '"' -> return i + 1
                    '\n' -> return i
                    else -> i++
                }
            }
            return text.length
        }

        /** The index of the bracket in [text] that closes the one at [open], skipping strings; -1 if none does. */
        fun closing(text: String, open: Int): Int {
            val opener = text[open]
            val closer = when (opener) {
                '{' -> '}'
                '(' -> ')'
                '[' -> ']'
                else -> fail("not an opening bracket: $opener")
            }
            var depth = 0
            var i = open
            while (i < text.length) {
                val c = text[i]
                if (c == '"') {
                    i = stringEnd(text, i)
                    continue
                }
                if (c == opener) depth++
                if (c == closer) {
                    depth--
                    if (depth == 0) return i
                }
                i++
            }
            return -1
        }

        /** The declaration [head] finds in [text], from its head to the brace that closes its body; null if none. */
        fun block(text: String, head: Regex): String? {
            val found = head.find(text) ?: return null
            val open = text.indexOf('{', found.range.last + 1)
            if (open < 0) return null
            val close = closing(text, open)
            return if (close < 0) null else text.substring(found.range.first, close + 1)
        }

        /** Each call of [name] in [text]. */
        fun calls(text: String, name: String): List<Call> =
            Regex("""\b$name\s*\(""").findAll(text).mapNotNull { found ->
                val open = found.range.last
                val close = closing(text, open)
                if (close < 0) null else Call(found.range.first, text.substring(open + 1, close), close)
            }.toList()

        /** [args], the text between a call's brackets, cut at each comma that is not inside a bracket or a string. */
        fun pieces(args: String): List<String> {
            val out = mutableListOf<String>()
            var depth = 0
            var from = 0
            var i = 0
            while (i < args.length) {
                val c = args[i]
                if (c == '"') {
                    i = stringEnd(args, i)
                    continue
                }
                if (c in "([{") depth++
                if (c in ")]}") depth--
                if (c == ',' && depth == 0) {
                    out += args.substring(from, i)
                    from = i + 1
                }
                i++
            }
            out += args.substring(from)
            return out
        }

        /**
         * The labelled arguments in [args], each label to its value without the whitespace outside its strings, so that
         * a check never depends on how the call is laid out; an argument without a label is left out.
         */
        fun arguments(args: String): Map<String, String> =
            pieces(args).mapNotNull { LABELLED.find(it) }.associate { it.groupValues[1] to squeeze(it.groupValues[2]) }

        /** [text] without the whitespace outside its string literals. */
        fun squeeze(text: String): String {
            val out = StringBuilder()
            var i = 0
            while (i < text.length) {
                if (text[i] == '"') {
                    val end = stringEnd(text, i)
                    out.append(text, i, end)
                    i = end
                } else {
                    if (!text[i].isWhitespace()) out.append(text[i])
                    i++
                }
            }
            return out.toString()
        }

        /** [text] with its string literals taken out. */
        fun outsideStrings(text: String): String {
            val out = StringBuilder()
            var i = 0
            while (i < text.length) {
                if (text[i] == '"') {
                    i = stringEnd(text, i)
                } else {
                    out.append(text[i])
                    i++
                }
            }
            return out.toString()
        }

        /** The string literals in [text], in order, each with its escapes decoded. */
        fun strings(text: String): List<String> {
            val out = mutableListOf<String>()
            var i = 0
            while (i < text.length) {
                if (text[i] == '"') {
                    val end = stringEnd(text, i)
                    val closed = end - 1 > i && text[end - 1] == '"'
                    out += unescape(text.substring(i + 1, if (closed) end - 1 else end))
                    i = end
                } else {
                    i++
                }
            }
            return out
        }

        /**
         * [body], the text inside a Swift string literal, with its escapes decoded, so that a character written as its
         * code point in braces reads as the character itself.
         */
        fun unescape(body: String): String {
            val out = StringBuilder()
            var i = 0
            while (i < body.length) {
                val c = body[i]
                if (c != '\\' || i + 1 >= body.length) {
                    out.append(c)
                    i++
                    continue
                }
                val e = body[i + 1]
                if (e == 'u' && body.startsWith("{", i + 2)) {
                    val close = body.indexOf('}', i + 3)
                    val point = if (close < 0) null else body.substring(i + 3, close).toIntOrNull(16)
                    if (point != null && point in 0..0x10FFFF) {
                        out.appendCodePoint(point)
                        i = close + 1
                        continue
                    }
                }
                out.append(
                    when (e) {
                        'n' -> '\n'
                        't' -> '\t'
                        'r' -> '\r'
                        else -> e
                    },
                )
                i += 2
            }
            return out.toString()
        }

        /** The line of [text] that [index] is on, counted from one. */
        fun line(text: String, index: Int): Int = text.take(index).count { it == '\n' } + 1

        /** [members] written as a Swift set literal. */
        fun show(members: List<String>): String = members.joinToString(", ", "[", "]") { "\"$it\"" }

        /** Each argument of [wanted] that [args], a line's labelled arguments, does not have as wanted, for [what]. */
        fun expect(args: Map<String, String>, what: String, wanted: Map<String, String>): List<String> =
            wanted.mapNotNull { (label, value) ->
                val has = args[label]
                if (has == value) null else "$what has `$label: ${has ?: "(none)"}`, not `$label: $value`"
            }
    }
}
