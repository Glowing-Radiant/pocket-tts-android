package dev.pockettts.android.data

/** The part of Markdown that release notes use: headings, lists, paragraphs, bold, italics, code and links. */
object ReleaseText {
    enum class Kind { HEADING, BULLET, PARAGRAPH }
    data class Span(val text: String, val bold: Boolean = false, val italic: Boolean = false, val code: Boolean = false, val url: String? = null)
    data class Block(val kind: Kind, val spans: List<Span>) {
        val text: String get() = spans.joinToString("") { it.text }
    }

    private val heading = Regex("""#{1,6}\s+(.*?)\s*#*""")
    private val bullet = Regex("""\s*[*+-]\s+(.*)""")
    private val numbered = Regex("""\s*\d+[.)]\s+.*""")
    private val inline = Regex("""\*\*(.+?)\*\*|`([^`]+)`|\[([^\]]+)]\(([^)\s]+)\)|(https://[^\s<>()]+[^\s<>().,;:!?])|\*([^*\s][^*]*)\*""")

    fun parse(markdown: String): List<Block> {
        val out = ArrayList<Pair<Kind, StringBuilder>>()
        var open = false // whether the next line of plain text continues the last block
        for (line in markdown.replace(Regex("<!--.*?-->", RegexOption.DOT_MATCHES_ALL), "").lines()) {
            val h = heading.matchEntire(line)
            val b = bullet.matchEntire(line)
            when {
                line.isBlank() -> open = false
                h != null -> { out.add(Kind.HEADING to StringBuilder(h.groupValues[1])); open = false }
                b != null -> { out.add(Kind.BULLET to StringBuilder(b.groupValues[1])); open = true }
                open && !numbered.matches(line) -> out.last().second.append(' ').append(line.trim())
                else -> { out.add(Kind.PARAGRAPH to StringBuilder(line.trim())); open = true }
            }
        }
        return out.map { (kind, text) -> Block(kind, spans(text.toString().trim())) }.filter { it.text.isNotBlank() }
    }

    private fun spans(text: String): List<Span> {
        val out = ArrayList<Span>()
        var at = 0
        for (m in inline.findAll(text)) {
            if (m.range.first > at) out.add(Span(text.substring(at, m.range.first)))
            val (bold, code, label, target, url, italic) = m.destructured
            when {
                bold.isNotEmpty() -> spans(bold).mapTo(out) { it.copy(bold = true) }
                code.isNotEmpty() -> out.add(Span(code, code = true))
                label.isNotEmpty() -> spans(label).mapTo(out) { it.copy(url = target.takeIf { t -> t.startsWith("https://") }) }
                url.isNotEmpty() -> out.add(Span(url, url = url))
                else -> out.add(Span(italic, italic = true))
            }
            at = m.range.last + 1
        }
        if (at < text.length) out.add(Span(text.substring(at)))
        return out
    }
}
