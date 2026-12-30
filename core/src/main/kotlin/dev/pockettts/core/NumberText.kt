package dev.pockettts.core

import java.math.BigDecimal

/**
 * Writes numbers, times and a few signs as words, for models trained on spelled-out text only: to
 * them a digit is an unknown character, and "7:45" or "50%" would be lost or garbled.
 *
 * [spell] writes a number in words, or returns null if it cannot. [digits] are the names of 0 to 9
 * for languages where it never can; there every number is read digit by digit.
 */
class NumberText(language: String, private val digits: List<String>? = null, private val spell: (BigDecimal) -> String?) {
    private val words = WORDS[language]
    private val decimal = if (language in POINT_LANGUAGES) '.' else ','
    private val group = if (decimal == ',') '.' else ','
    private val hour = HOUR[language]
    /** 1.234.567 or 1,234,567; India also groups by two: 12,34,567. */
    private val grouped = Regex("\\d{1,3}(${Regex.escape(group.toString())}\\d{${if (decimal == '.') "2,3" else "3"}})*${Regex.escape(group.toString())}\\d{3}(${Regex.escape(decimal.toString())}\\d+)?")

    /** [knows] tells which characters the model can read itself. */
    fun apply(text: String, knows: (Char) -> Boolean): String {
        if (text.none { it.isDigit() || it in SIGNS }) return text
        // Other scripts' digits, e.g. Devanagari.
        var t = buildString(text.length) { for (c in text) append(if (c.isDigit()) '0' + Character.digit(c, 10) else c) }
        t = GROUPING_SPACE.replace(t, "")
        t = TIME.replace(t) { m -> " ${time(m.groupValues[1], m.groupValues[2], m.groupValues[3])} " }
        words?.let { w ->
            t = MONEY_FIRST.replace(t) { m -> w.sign(m.groupValues[1][0])?.let { "${m.groupValues[2]} $it" } ?: m.value }
            if (w.percentFirst) t = PERCENT.replace(t) { m -> "${w.percent} ${m.groupValues[1]}" }
        }
        t = NEGATIVE.replace(t) { m -> number(m.groupValues[1], negative = true) }
        t = NUMBER.replace(t) { m -> " ${number(m.value)} " }
        t = buildString(t.length) {
            for (c in t) {
                val word = if (c in SIGNS && !knows(c)) words?.sign(c) else null
                if (word != null) append(' ').append(word).append(' ') else append(c)
            }
        }
        return SPACES.replace(SPACE_BEFORE_MARK.replace(t, "$1"), " ").trim()
    }

    private fun time(h: String, m: String, s: String): String {
        val hours = say(h.toBigDecimal())
        val minutes = if (m.startsWith("0")) byDigit(m) else say(m.toBigDecimal())
        val start = when {
            hour == null -> "$hours $minutes"
            m == "00" -> "$hours $hour"
            else -> "$hours $hour ${say(m.toBigDecimal())}"
        }
        return if (s.isEmpty()) start else "$start ${say(s.toBigDecimal())}"
    }

    private fun number(s: String, negative: Boolean = false): String {
        val sign = if (negative) BigDecimal(-1) else BigDecimal.ONE
        fun value(x: String) = say(BigDecimal(x) * sign)
        val whole = s.substringBefore('.').substringBefore(',')
        val separators = s.count { it == '.' || it == ',' }
        return when {
            grouped.matches(s) -> value(s.replace(group.toString(), "").replace(decimal, '.'))
            // Long numbers are phone numbers and codes; a leading zero is meant to be heard.
            separators == 0 -> if (s.length > 6 || (s.length > 1 && s[0] == '0')) byDigit(s) else value(s)
            separators == 1 && !(whole.length > 1 && whole[0] == '0') && whole.length <= 9 -> value(s.replace(',', '.'))
            // Dates, versions, addresses.
            else -> s.split('.', ',').joinToString(" ") { number(it) }
        }
    }

    private fun say(n: BigDecimal): String =
        (if (digits == null) spell(n)?.replace("\u00AD", "") else null) // German words come with soft hyphens
            ?: byDigit(n.toPlainString())

    private fun byDigit(s: String) = s.mapNotNull { c ->
        when (c) {
            '-' -> words?.minus
            '.' -> words?.point
            else -> digits?.get(c - '0') ?: spell(BigDecimal(c - '0')) ?: c.toString()
        }
    }.joinToString(" ")

    private class Words(
        val percent: String, val and: String, val at: String, val plus: String, val euro: String, val dollar: String,
        val rupee: String? = null, val percentFirst: Boolean = false,
        /** Only for languages read digit by digit. */
        val minus: String? = null, val point: String? = null,
    ) {
        fun sign(c: Char) = when (c) {
            '%' -> percent; '&' -> and; '@' -> at; '+' -> plus; '€' -> euro; '$' -> dollar; '₹' -> rupee; else -> null
        }
    }

    companion object {
        private const val SIGNS = "%&@+€$₹"
        private val POINT_LANGUAGES = setOf("en", "hi", "mr", "ta", "te", "kn", "ml")
        private val HOUR = mapOf("de" to "Uhr", "fr" to "heures", "nl" to "uur")
        private val WORDS = mapOf(
            "pl" to Words("procent", "i", "małpa", "plus", "euro", "dolarów"),
            "de" to Words("Prozent", "und", "ät", "plus", "Euro", "Dollar"),
            "fr" to Words("pour cent", "et", "arobase", "plus", "euros", "dollars"),
            "es" to Words("por ciento", "y", "arroba", "más", "euros", "dólares"),
            "it" to Words("per cento", "e", "chiocciola", "più", "euro", "dollari"),
            "pt" to Words("por cento", "e", "arroba", "mais", "euros", "dólares"),
            "nl" to Words("procent", "en", "apenstaartje", "plus", "euro", "dollar"),
            "hi" to Words("प्रतिशत", "और", "ऐट", "प्लस", "यूरो", "डॉलर", "रुपये"),
            "ta" to Words("சதவீதம்", "மற்றும்", "அட்", "பிளஸ்", "யூரோ", "டாலர்", "ரூபாய்"),
            "te" to Words("శాతం", "మరియు", "ఎట్", "ప్లస్", "యూరో", "డాలర్", "రూపాయలు", minus = "మైనస్", point = "పాయింట్"),
            "id" to Words("persen", "dan", "et", "plus", "euro", "dolar"),
            "eu" to Words("ehuneko", "eta", "a bildua", "gehi", "euro", "dolar", percentFirst = true, minus = "minus", point = "koma"),
        )

        /** Digit names for languages Android cannot spell numbers in. */
        fun digitNames(language: String): List<String>? = when (language) {
            "te" -> listOf("సున్నా", "ఒకటి", "రెండు", "మూడు", "నాలుగు", "ఐదు", "ఆరు", "ఏడు", "ఎనిమిది", "తొమ్మిది")
            "eu" -> listOf("zero", "bat", "bi", "hiru", "lau", "bost", "sei", "zazpi", "zortzi", "bederatzi")
            else -> null
        }

        private const val ANY = "\\d+(?:[.,]\\d+)*"
        private val NUMBER = Regex(ANY)
        private val NEGATIVE = Regex("(?<![^\\s(])[-−]($ANY)")
        private val PERCENT = Regex("($ANY)\\s?%")
        private val MONEY_FIRST = Regex("([€$₹])\\s?($ANY)")
        private val TIME = Regex("(?<![\\d:.,])([01]?\\d|2[0-3]):([0-5]\\d)(?::([0-5]\\d))?(?![\\d:])")
        private val GROUPING_SPACE = Regex("(?<=\\d)[\\u00A0\\u202F](?=\\d{3}(?!\\d))")
        private val SPACE_BEFORE_MARK = Regex("\\s+([.,;:!?)\\]])")
        private val SPACES = Regex("[ \\u00A0\\u202F]+")
    }
}
