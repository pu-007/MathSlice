package app.mathslice.mobile.core.anchor

/**
 * Parsed question numbering found at the start of a detected text line.
 *
 * [depth] 0 is the outermost number (`1.`, `(1)`, `①`), depth 1 is an inline child label such as
 * the `(x)` in `1.(x)`. Only depth 0 starts a new question; depth 1 is an optional finer split.
 */
data class QuestionNumber(
    val text: String,
    val depth: Int,
    /** Numeric value of the outermost label, used for monotonicity checks. */
    val primary: Int,
    /** Optional second level value, for `1.(a)` style labels. */
    val secondary: Int? = null,
    val kind: Kind,
    /** True when OCR settled on confusable characters and the prefix was repaired. */
    val approximate: Boolean = false,
    /** Readable form when characters were repaired, e.g. `5.C1)` -> `5.(1)`. */
    val repaired: String? = null
) {
    enum class Kind { DECIMAL, PAREN_NUMBER, PAREN_LETTER, ROMAN, CIRCLED, CJK_NUMERAL }

    /** What the UI shows: the repaired label when available, otherwise the raw OCR text. */
    val display get() = repaired ?: text
}

/**
 * Single tolerant reader for question-numbering prefixes.
 *
 * There used to be a strict regex pass running alongside a scanner; the two disagreed on OCR
 * output like `S.C1)` and the strict pass won with a bogus `S.` label. One tokenizer now handles
 * clean and garbled input alike: it reads at most two labels, tolerates one-sided brackets,
 * repairs known glyph confusions, and flags anything it had to rewrite.
 */
object QuestionNumberParser {
    /** Longest accepted prefix, in characters, before a number is considered text. */
    private const val MAX_LENGTH = 12

    private const val OPEN = "(（[【"
    private const val CLOSE = ")）]】"
    private const val SEPARATOR = ".．、。:："
    private const val OPEN_CONFUSABLE = "CcGgQq6"
    private const val CLOSE_CONFUSABLE = "DJj"
    private const val DIGIT_CONFUSABLE = "lI|!Oo"
    private const val LATIN = "abcdefghijklmnopqrstuvwxyzABCDEFGHIJKLMNOPQRSTUVWXYZ"

    private val cjkNumerals = mapOf(
        '一' to 1, '二' to 2, '三' to 3, '四' to 4, '五' to 5,
        '六' to 6, '七' to 7, '八' to 8, '九' to 9, '十' to 10
    )

    /** Parsed prefix, or null when the text does not start with a plausible label. */
    fun parse(text: String): QuestionNumber? {
        val trimmed = trim(text) ?: return null
        val head = trimmed.take(MAX_LENGTH)
        val tokens = tokenize(head) ?: return null
        val first = tokens.first()
        if (first.value < 1) return null
        val child = tokens.getOrNull(1)?.takeIf { it.bracketed }
        val consumed = tokens.joinToString("") { it.raw }.trim()
        val repaired = repairLabel(head, tokens)
        return QuestionNumber(
            text = head.take(consumed.length.coerceAtMost(head.length)),
            depth = 0,
            primary = first.value,
            secondary = child?.value,
            kind = first.kind,
            approximate = repaired != null,
            repaired = repaired
        )
    }

    /**
     * Parses a compound label such as `1.(a)`, `(2)①` or the OCR-garbled `5.C1)`, returning the
     * outer question number plus the inline child label.
     */
    fun parseCompound(text: String): Pair<QuestionNumber, QuestionNumber>? {
        val trimmed = trim(text) ?: return null
        val head = trimmed.take(MAX_LENGTH)
        val tokens = tokenize(head) ?: return null
        if (tokens.size < 2) return null
        val outer = parse(head) ?: return null
        val child = tokens[1]
        if (!child.bracketed || child.value < 1) return null
        val repaired = repairLabel(head, tokens)
        val childRepaired = repairLabel(child.raw, listOf(child))
        return outer to QuestionNumber(
            text = child.raw.trim(), depth = 1, primary = child.value, kind = child.kind,
            approximate = repaired != null || childRepaired != null, repaired = childRepaired
        )
    }

    /** Parses `i)`, `(iv)`, `II.` as roman numerals, rejecting non-canonical forms like `iiv`. */
    fun parseRoman(text: String): QuestionNumber? {
        val candidate = parse(text) ?: return null
        return candidate.takeIf { it.kind == QuestionNumber.Kind.ROMAN }
    }

    private fun trim(text: String): String? {
        val trimmed = text.trim().trimStart('*', '-', '·', '•', '|').trim()
        return trimmed.takeIf { it.isNotEmpty() && it.length <= 40 }
    }

    private data class Token(val raw: String, val value: Int, val kind: QuestionNumber.Kind, val bracketed: Boolean) {
        val trimmed get() = raw.trim()
    }

    private fun tokenize(text: String): List<Token>? {
        val tokens = mutableListOf<Token>()
        var i = 0
        while (i < text.length && tokens.size < 2) {
            while (i < text.length && text[i].isWhitespace()) i++
            if (i >= text.length) break
            val start = i

            val circled = circledValue(text[i])
            if (circled != null) {
                tokens += Token(text[i].toString(), circled, QuestionNumber.Kind.CIRCLED, true)
                i++
                continue
            }
            val cjk = cjkToken(text, i)
            if (cjk != null) {
                tokens += cjk.first
                i = cjk.second
                continue
            }

            var open = false
            if (text[i] in OPEN || looksLikeBracket(text, i)) {
                open = true
                i++
                while (i < text.length && text[i].isWhitespace()) i++
            }
            if (i >= text.length) return tokens.ifEmpty { null }

            // Roman numerals come first because `I`, `V`, `L`, `C`, `D`, `M` are also digit
            // confusables. A single `l`/`I` stays a misread 1 unless a bracket closes it.
            val roman = romanToken(text, i, open)
            if (roman != null) {
                tokens += Token(roman.raw, roman.value, QuestionNumber.Kind.ROMAN, open || roman.closed)
                i = roman.end
                continue
            }

            // A lone confusable letter before a bracket is a digit whose separator was lost:
            // `g(12)` is `9.(12)`, `S(3)` is `5.(3)`.
            val lone = leadingDigit(text[i])
            if (lone != null && lone != '0' && looksLikeBracket(text, i + 1)) {
                tokens += Token(text[i].toString(), lone - '0', QuestionNumber.Kind.DECIMAL, false)
                i++
                continue
            }

            val digits = StringBuilder()
            while (i < text.length && digits.length < 3) {
                val c = text[i]
                when {
                    c.isDigit() -> digits.append(c)
                    c in DIGIT_CONFUSABLE -> digits.append(if (c in "Oo") '0' else '1')
                    else -> break
                }
                i++
            }
            var close = false
            if (i < text.length && text[i] in CLOSE) { close = true; i++ }
            else if (i < text.length && text[i] in CLOSE_CONFUSABLE && (digits.isNotEmpty() || open)) { close = true; i++ }
            var separator = false
            if (i < text.length && text[i] in SEPARATOR) { separator = true; i++ }

            if (digits.isNotEmpty()) {
                val value = digits.toString().toInt()
                if (value < 1) return null
                if (!open && !close && !separator && !looksLikeBracket(text, i)) return tokens.ifEmpty { null }
                val next = text.getOrNull(i)
                if (separator && next != null && next.isDigit()) {
                    // `5.03` is `5.(3)` with a lost bracket; anything else is arithmetic like 3.5.
                    val child = text.drop(i).takeWhile { it.isDigit() }.toIntOrNull()
                    val suffix = text.drop(i).takeWhile { it.isDigit() }
                    if (suffix.isNotEmpty() && text.getOrNull(i + suffix.length)?.let { it in CLOSE } == true) {
                        tokens += Token(text.substring(start, i), value, QuestionNumber.Kind.DECIMAL, false)
                        continue
                    }
                    if (next == '0' && child != null && child >= 1) {
                        tokens += Token(text.substring(start, i), value, QuestionNumber.Kind.DECIMAL, false)
                        return tokens
                    }
                    return tokens.ifEmpty { null }
                }
                if (digits.length > 2 && !open && !close) return tokens.ifEmpty { null }
                val kind = if (open || close) QuestionNumber.Kind.PAREN_NUMBER else QuestionNumber.Kind.DECIMAL
                tokens += Token(text.substring(start, i), value, kind, open || close)
                continue
            }
            if (i >= text.length) return tokens.ifEmpty { null }


            if (text[i] in LATIN) {
                val letterStart = i
                while (i < text.length && text[i] in LATIN && i - letterStart < 7) i++
                val word = text.substring(letterStart, i)
                if (i < text.length && text[i] in CLOSE) { close = true; i++ }
                if (i < text.length && text[i] in SEPARATOR) { separator = true; i++ }
                // `S.` / `g)` are digits with a misread glyph, not letter labels.
                if (word.length == 1) {
                    val mapped = leadingDigit(word[0])
                    if (mapped != null && mapped != '0' && (close || separator)) {
                        tokens += Token(text.substring(start, i), mapped - '0', QuestionNumber.Kind.DECIMAL, false)
                        continue
                    }
                }
                val roman = if (word.length > 1) romanToInt(word) else null
                if (roman == null && word.length == 1 && word[0] in DIGIT_CONFUSABLE) return tokens.ifEmpty { null }
                val value = roman ?: (word[0].lowercaseChar().code - 'a'.code + 1)
                if (value < 1 || (!open && !close && !separator)) return tokens.ifEmpty { null }
                val kind = if (roman != null) QuestionNumber.Kind.ROMAN else QuestionNumber.Kind.PAREN_LETTER
                tokens += Token(text.substring(start, i), value, kind, open || close)
                continue
            }
            return tokens.ifEmpty { null }
        }
        return tokens.ifEmpty { null }
    }

    /** A roman numeral token plus where it ended, or null when the text is not one. */
    private data class Roman(val raw: String, val value: Int, val end: Int, val closed: Boolean)

    /**
     * Reads a roman numeral at [index]. Only canonical forms longer than one character count, so
     * `iv)`/`(II)`/`xii.` parse while `i)` and `l)` stay numeric confusions. In the latter case a
     * single letter followed by a closing bracket is still accepted as roman, because `i)` is a
     * real label style.
     */
    private fun romanToken(text: String, index: Int, open: Boolean): Roman? {
        var end = index
        while (end < text.length && text[end] in "ivxlcdmIVXLCDM" && end - index < 7) end++
        if (end == index) return null
        val word = text.substring(index, end)
        var closed = false
        var after = end
        if (after < text.length && text[after] in CLOSE) { closed = true; after++ }
        if (after < text.length && text[after] in SEPARATOR) after++
        // Single letters are treated as letter labels: `(x)` and `(i)` are far more often
        // sub-labels in a maths worksheet than roman numerals. Roman requires two or more
        // characters, e.g. `iv)`, `(II)`, `xii.`.
        if (word.length == 1) return null
        if (!open && !closed) return null
        val value = romanToInt(word) ?: return null
        return Roman(text.substring(index, after), value, after, closed)
    }

    private fun cjkToken(text: String, start: Int): Pair<Token, Int>? {
        val match = Regex("""^第?([一二三四五六七八九十]{1,3})\s*[题.．、]""").find(text.substring(start)) ?: return null
        val raw = match.groupValues[1]
        val value = when {
            raw.length == 1 -> cjkNumerals[raw[0]] ?: return null
            raw.length == 2 && raw[0] == '十' -> 10 + (cjkNumerals[raw[1]] ?: 0)
            raw.length == 2 && raw[1] == '十' -> (cjkNumerals[raw[0]] ?: 0) * 10
            raw.length == 3 && raw[1] == '十' -> (cjkNumerals[raw[0]] ?: 0) * 10 + (cjkNumerals[raw[2]] ?: 0)
            else -> return null
        }
        if (value !in 1..99) return null
        return Token(match.value, value, QuestionNumber.Kind.CJK_NUMERAL, false) to (start + match.value.length)
    }

    private fun circledValue(c: Char): Int? = when (c.code) {
        in 0x2460..0x2473 -> c.code - 0x2460 + 1
        in 0x2474..0x2487 -> c.code - 0x2474 + 1
        in 0x2488..0x249B -> c.code - 0x2488 + 1
        else -> null
    }

    /** True when an opening or confusable opening bracket starts at [index] and has digits after. */
    private fun looksLikeBracket(text: String, index: Int): Boolean {
        val c = text.getOrNull(index) ?: return false
        if (c in OPEN) return true
        if (c !in OPEN_CONFUSABLE) return false
        val next = text.getOrNull(index + 1) ?: return false
        return next.isDigit() || next in DIGIT_CONFUSABLE
    }

    private fun leadingDigit(c: Char): Char? = when (c) {
        'S', 's' -> '5'
        'Z', 'z' -> '2'
        'g', 'G', 'q', 'Q' -> '9'
        'O', 'o' -> '0'
        'l', 'I' -> '1'
        else -> null
    }

    /**
     * Rebuilds a readable label from the parsed tokens, or returns null when nothing needed repair.
     * Only the numbering prefix is rewritten; the rest of the OCR text is never stored or shown.
     */
    private fun repairLabel(head: String, tokens: List<Token>): String? {
        val consumed = tokens.joinToString("") { it.raw }.trim()
        val repaired = buildString {
            tokens.forEachIndexed { index, token ->
                val body = repairConfusables(token.trimmed)
                if (index == 0) {
                    append(body)
                } else {
                    // The child label is always rendered as a balanced bracket pair, even when one
                    // side was lost (`9c4` -> `9(4)`); never duplicate a bracket that survived.
                    // A child label always renders as one balanced pair. Token text can already
                    // contain a repaired bracket, so strip both sides before re-wrapping.
                    append('(')
                    append(body.trim('(', '（', '[', '【', ')', '）', ']', '】'))
                    append(')')
                }
            }
        }
        val leading = head.firstOrNull()?.let(::leadingDigit)
        val normalized = if (leading != null && tokens.first().kind == QuestionNumber.Kind.DECIMAL) {
            leading + repaired.drop(1)
        } else repaired
        return normalized.takeIf { it != consumed }
    }

    /** Repairs bracket/digit confusions inside a short prefix. */
    fun repairConfusables(text: String): String {
        val out = StringBuilder(text)
        for (i in out.indices) {
            val next = out.getOrNull(i + 1)
            val previous = if (i > 0) out[i - 1] else null
            when {
                out[i] in OPEN_CONFUSABLE && next != null && (next.isDigit() || next in DIGIT_CONFUSABLE) -> out.setCharAt(i, '(')
                out[i] in CLOSE_CONFUSABLE && previous != null && (previous.isDigit() || previous in CLOSE) -> out.setCharAt(i, ')')
            }
        }
        val open = out.indexOfFirst { it in OPEN }
        val close = out.indexOfLast { it in CLOSE }
        if (open in 0 until close) {
            for (i in open + 1 until close) {
                when (out[i]) {
                    in "lI|!" -> out.setCharAt(i, '1')
                    in "Oo" -> out.setCharAt(i, '0')
                }
            }
        }
        return out.toString()
    }

    private fun romanToInt(raw: String): Int? {
        if (raw.isEmpty() || raw.length > 7) return null
        val map = mapOf('i' to 1, 'v' to 5, 'x' to 10, 'l' to 50, 'c' to 100, 'd' to 500, 'm' to 1000)
        var total = 0
        var previous = 0
        for (c in raw.lowercase().reversed()) {
            val value = map[c] ?: return null
            if (value < previous) total -= value else { total += value; previous = value }
        }
        return total.takeIf { toRoman(it) == raw.lowercase() }
    }

    private fun toRoman(value: Int): String {
        val table = listOf(
            1000 to "m", 900 to "cm", 500 to "d", 400 to "cd", 100 to "c", 90 to "xc",
            50 to "l", 40 to "xl", 10 to "x", 9 to "ix", 5 to "v", 4 to "iv", 1 to "i"
        )
        var remaining = value
        return buildString {
            for ((amount, symbol) in table) while (remaining >= amount) { append(symbol); remaining -= amount }
        }
    }
}
