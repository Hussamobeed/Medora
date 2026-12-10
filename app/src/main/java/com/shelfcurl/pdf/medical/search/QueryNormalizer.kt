package com.shelfcurl.pdf.medical.search

/**
 * Normalizes PDF-selected medical text by removing extraction artifacts,
 * line-break hyphens, ligatures, figure labels, and bounding punctuation
 * while preventing full-page text transmission.
 */
object QueryNormalizer {

    private const val MAX_QUERY_CHARS = 120
    private const val MAX_WORDS = 12

    private val LIGATURES = mapOf(
        "\uFB00" to "ff",
        "\uFB01" to "fi",
        "\uFB02" to "fl",
        "\uFB03" to "ffi",
        "\uFB04" to "ffl",
        "\uFB05" to "st",
        "\uFB06" to "st"
    )

    private val FIGURE_PREFIX_REGEX = Regex(
        """^(?:fig(?:ure)?|table|plate|diagram|box|chart)\.?\s*\d+(?:\.\d+)*\s*[:.\-–—]?\s*""",
        RegexOption.IGNORE_CASE
    )

    private val HYPHEN_LINEBREAK_REGEX = Regex("""([A-Za-z\u00C0-\u024F])-\s*[\r\n]+\s*([A-Za-z\u00C0-\u024F])""")
    private val LINEBREAK_REGEX = Regex("""[\r\n]+""")
    private val MULTI_SPACE_REGEX = Regex("""\s+""")
    private val EDGE_PUNCT_REGEX = Regex("""^[\p{Punct}\p{IsPunctuation}•·▪●◦►▶◀→←↑↓"'«»()\[\]{}]+|[\p{Punct}\p{IsPunctuation}•·▪●◦►▶◀→←↑↓"'«»()\[\]{}]+$""")

    fun normalize(rawText: String): String {
        if (rawText.isBlank()) return ""

        var text = java.text.Normalizer.normalize(rawText, java.text.Normalizer.Form.NFKC)
            .replace('\u2019', '\u0027')
            .replace('\u2011', '-')
            .replace("\u00AD", "") // soft hyphen
            .replace("\u200B", "") // zero-width space
            .replace("\uFEFF", "") // BOM

        for ((lig, replacement) in LIGATURES) {
            text = text.replace(lig, replacement)
        }

        // Rejoin hyphenated medical words split across PDF lines (e.g., "myringo-\nplasty")
        text = HYPHEN_LINEBREAK_REGEX.replace(text, "$1$2")

        // Replace remaining line breaks with spaces and collapse whitespace
        text = LINEBREAK_REGEX.replace(text, " ")
        text = MULTI_SPACE_REGEX.replace(text, " ").trim()

        // Remove figure/table prefixes such as "Fig. 1.6:"
        text = FIGURE_PREFIX_REGEX.replace(text, "")

        // Strip leading and trailing punctuation
        text = EDGE_PUNCT_REGEX.replace(text, "").trim()

        // Privacy & search-quality cap: never forward entire paragraphs/pages
        val words = text.split(' ').filter { it.isNotBlank() }
        if (words.size > MAX_WORDS) {
            text = words.take(MAX_WORDS).joinToString(" ")
        }
        if (text.length > MAX_QUERY_CHARS) {
            text = text.take(MAX_QUERY_CHARS).substringBeforeLast(' ').ifBlank { text.take(MAX_QUERY_CHARS) }
        }

        return text.trim()
    }
}
