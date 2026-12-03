package dev.pockettts.core

/**
 * Text preparation and chunking, ported from `pocket_tts/models/text_chunking.py`.
 *
 * The model is trained on single sentences: long inputs are split on sentence boundaries and
 * regrouped into chunks of at most `maxTokens` tokens, each generated from a fresh voice state.
 */
object TextProcessor {
    data class Prepared(val text: String, val framesAfterEosGuess: Int)

    // Latin sentence marks plus the Devanagari danda and double danda (Hindi, Marathi, ...).
    private const val TERMINAL = ".!?…।॥"
    private const val WEAK = ",;:-–—"
    private const val CLOSERS = "\"'”’)]»"
    private const val OPENERS = "\"'“‘([«"
    private val TITLES = setOf("Mr.", "Mrs.", "Ms.", "Dr.", "Prof.", "Rev.", "vs.", "e.g.", "i.e.", "St.", "Jr.", "Sr.", "etc.")

    private val NON_ENGLISH_REPLACEMENTS = mapOf(
        "\"" to "", "“" to "", "”" to "", "„" to "", "«" to "", "»" to "",
        "’" to "'", "‘" to "'", "(" to "", ")" to "", "[" to "", "]" to "", "–" to ",",
    )

    /**
     * Characters absent from each language's training data, from the `replace_characters`
     * entries of the upstream model configs (they are not part of `bundle.json`).
     */
    fun replacementsFor(bundleName: String): Map<String, String> {
        val b = bundleName.lowercase()
        return when {
            b.startsWith("english") -> mapOf("’" to "'", "‘" to "'")
            b.startsWith("german") -> NON_ENGLISH_REPLACEMENTS + ("—" to ",")
            b.startsWith("french") -> NON_ENGLISH_REPLACEMENTS + (":" to ",")
            b.startsWith("spanish") -> NON_ENGLISH_REPLACEMENTS + mapOf("¡" to "", "¿" to "")
            b.startsWith("italian") || b.startsWith("portuguese") || b.startsWith("dutch") -> NON_ENGLISH_REPLACEMENTS
            else -> emptyMap()
        }
    }

    private val PUNCT_THEN_WEAK = Regex("([.!?…])\\s*[,;:]")

    /** Mirrors `prepare_text_prompt`. Returns null for blank text. */
    fun prepare(
        input: String,
        padWithSpacesForShortInputs: Boolean = false,
        removeSemicolons: Boolean = false,
        appendTerminalPunctuation: Boolean = true,
        capitalizeFirstLetter: Boolean = true,
        replaceCharacters: Map<String, String> = emptyMap(),
    ): Prepared? {
        var text = input.trim()
        if (replaceCharacters.isNotEmpty()) {
            for ((from, to) in replaceCharacters) text = text.replace(from, to)
            text = text.split(Regex("\\s+")).filter { it.isNotEmpty() }.joinToString(" ")
            text = PUNCT_THEN_WEAK.replace(text, "$1")
        }
        if (text.isEmpty()) return null
        text = text.replace('\n', ' ').replace('\r', ' ').replace("  ", " ")
        if (removeSemicolons) text = text.replace(';', ',')
        val words = text.split(' ').count { it.isNotBlank() }
        val guess = if (words <= 4) 3 else 1
        if (capitalizeFirstLetter) {
            val start = text.indexOfFirst { it !in OPENERS }
            if (start >= 0 && !text[start].isUpperCase()) {
                text = text.substring(0, start) + text[start].uppercaseChar() + text.substring(start + 1)
            }
        }
        if (appendTerminalPunctuation) text = ensureTerminalPunctuation(text)
        if (padWithSpacesForShortInputs && text.split(' ').count { it.isNotBlank() } < 5) {
            text = " ".repeat(8) + text
        }
        return Prepared(text, guess)
    }

    private fun ensureTerminalPunctuation(text: String): String {
        val core = text.trimEnd { it in CLOSERS || it == ' ' }
        val closers = text.substring(core.length).trim()
        if (core.isEmpty() || core.last() in TERMINAL) return text
        if (core.last() in WEAK) return core.trimEnd { it in WEAK || it == ' ' } + "." + closers
        return "$text."
    }

    /**
     * Splits [text] into chunks that each fit in [maxTokens] tokens. Paragraph breaks and
     * sentence ends are boundaries; overlong sentences are split on clause punctuation and,
     * as a last resort, between words.
     */
    fun splitIntoChunks(text: String, maxTokens: Int, countTokens: (String) -> Int): List<String> {
        val sentences = ArrayList<String>()
        for (para in text.split(Regex("\\n\\s*\\n|\\r\\n\\s*\\r\\n|\\n"))) {
            val p = para.replace(Regex("\\s+"), " ").trim()
            if (p.isEmpty()) continue
            sentences.addAll(splitSentences(p))
        }
        // Break up sentences that are too long on their own.
        val pieces = ArrayList<Pair<String, Int>>()
        for (s in sentences) {
            val n = countTokens(s)
            if (n <= maxTokens) {
                pieces.add(s to n); continue
            }
            for (clause in splitClauses(s)) {
                val cn = countTokens(clause)
                if (cn <= maxTokens) pieces.add(clause to cn) else splitWords(clause, maxTokens, countTokens, pieces)
            }
        }
        // Greedily regroup into chunks.
        val chunks = ArrayList<String>()
        val cur = StringBuilder()
        var curCount = 0
        for ((s, n) in pieces) {
            if (cur.isEmpty()) {
                cur.append(s); curCount = n
            } else if (curCount + n > maxTokens) {
                chunks.add(cur.toString().trim()); cur.setLength(0); cur.append(s); curCount = n
            } else {
                cur.append(' ').append(s); curCount += n
            }
        }
        if (cur.isNotBlank()) chunks.add(cur.toString().trim())
        return chunks
    }

    /** Sentence segmentation on terminal punctuation followed by whitespace. */
    fun splitSentences(p: String): List<String> {
        val out = ArrayList<String>()
        var start = 0
        var i = 0
        while (i < p.length) {
            val c = p[i]
            if (c in TERMINAL) {
                var j = i + 1
                while (j < p.length && (p[j] in TERMINAL || p[j] in CLOSERS)) j++
                val atEnd = j >= p.length
                if (atEnd || p[j] == ' ') {
                    val candidate = p.substring(start, j).trim()
                    val lastWord = candidate.substringAfterLast(' ')
                    val isTitle = c == '.' && (lastWord in TITLES || (lastWord.length == 2 && lastWord[0].isUpperCase()))
                    if (!isTitle || atEnd) {
                        if (candidate.isNotEmpty()) out.add(candidate)
                        start = j
                    }
                }
                i = j
                continue
            }
            i++
        }
        val tail = p.substring(start).trim()
        if (tail.isNotEmpty()) out.add(tail)
        return out
    }

    private fun splitClauses(s: String): List<String> {
        val out = ArrayList<String>()
        var start = 0
        for (i in s.indices) {
            val c = s[i]
            val boundary = (c == ',' || c == ';' || c == ':' || c == '—' || c == '–') &&
                (i + 1 >= s.length || s[i + 1] == ' ')
            if (boundary) {
                val piece = s.substring(start, i + 1).trim()
                if (piece.isNotEmpty()) out.add(piece)
                start = i + 1
            }
        }
        val tail = s.substring(start).trim()
        if (tail.isNotEmpty()) out.add(tail)
        return out
    }

    private fun splitWords(s: String, maxTokens: Int, countTokens: (String) -> Int, out: MutableList<Pair<String, Int>>) {
        val words = s.split(' ').filter { it.isNotEmpty() }
        val cur = StringBuilder()
        for (w in words) {
            val trial = if (cur.isEmpty()) w else "$cur $w"
            if (cur.isNotEmpty() && countTokens(trial) > maxTokens) {
                val t = cur.toString()
                out.add(t to countTokens(t))
                cur.setLength(0); cur.append(w)
            } else {
                cur.setLength(0); cur.append(trial)
            }
        }
        if (cur.isNotEmpty()) out.add(cur.toString() to countTokens(cur.toString()))
    }
}
