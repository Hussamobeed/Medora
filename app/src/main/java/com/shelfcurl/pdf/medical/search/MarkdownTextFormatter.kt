package com.shelfcurl.pdf.medical.search

import android.graphics.Typeface
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.style.StyleSpan

/**
 * Cleans Markdown tokens (*, **, #, `) returned by language models into readable text
 * or styled Spannable output for Android TextViews without leaking literal asterisks.
 */
object MarkdownTextFormatter {

    private val HEADING_REGEX = Regex("""^\s{0,3}(#{1,6})\s+(.+?)\s*#*\s*$""")
    private val BULLET_REGEX = Regex("""^\s*[*+-]\s+(.*)$""")
    private val INLINE_CODE_REGEX = Regex("""`([^`]+)`""")
    private val BOLD_ASTERISK_REGEX = Regex("""\*\*(.+?)\*\*""")
    private val BOLD_UNDERSCORE_REGEX = Regex("""__(.+?)__""")
    private val ITALIC_ASTERISK_REGEX = Regex("""(?<!\*)\*(?!\s)(.+?)(?<!\s)\*(?!\*)""")

    fun toPlainText(raw: String): String {
        if (raw.isBlank()) return ""
        val lines = raw.replace("\r\n", "\n").replace('\r', '\n').lines()
        val out = StringBuilder(raw.length)
        for ((index, rawLine) in lines.withIndex()) {
            var line = rawLine.trimEnd()
            HEADING_REGEX.matchEntire(line)?.let { match ->
                line = match.groupValues[2].trim()
            } ?: BULLET_REGEX.matchEntire(line)?.let { match ->
                line = "• ${match.groupValues[1].trimStart()}"
            }
            line = stripInlineMarkdown(line)
            out.append(line)
            if (index < lines.lastIndex) out.append('\n')
        }
        return out.toString()
            .replace(Regex("""\n{3,}"""), "\n\n")
            .trim()
    }

    fun toSpannable(raw: String): CharSequence {
        if (raw.isBlank()) return ""
        val lines = raw.replace("\r\n", "\n").replace('\r', '\n').lines()
        val builder = SpannableStringBuilder()
        for ((index, rawLine) in lines.withIndex()) {
            val trimmed = rawLine.trimEnd()
            val headingMatch = HEADING_REGEX.matchEntire(trimmed)
            val bulletMatch = if (headingMatch == null) BULLET_REGEX.matchEntire(trimmed) else null

            val content = when {
                headingMatch != null -> headingMatch.groupValues[2].trim()
                bulletMatch != null -> "• ${bulletMatch.groupValues[1].trimStart()}"
                else -> trimmed
            }
            val startIdx = builder.length
            appendStyledLine(builder, content)
            val endIdx = builder.length
            if (headingMatch != null && endIdx > startIdx) {
                builder.setSpan(StyleSpan(Typeface.BOLD), startIdx, endIdx, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            }
            if (index < lines.lastIndex) {
                builder.append('\n')
            }
        }
        return builder
    }

    private fun stripInlineMarkdown(text: String): String {
        var clean = text.replace(INLINE_CODE_REGEX, "$1")
        clean = clean.replace(BOLD_ASTERISK_REGEX, "$1")
        clean = clean.replace(BOLD_UNDERSCORE_REGEX, "$1")
        clean = clean.replace(ITALIC_ASTERISK_REGEX, "$1")
        return clean.replace("*", "")
    }

    private fun appendStyledLine(builder: SpannableStringBuilder, line: String) {
        val noCode = line.replace(INLINE_CODE_REGEX, "$1")
        var i = 0
        while (i < noCode.length) {
            when {
                noCode.startsWith("**", i) -> {
                    val close = noCode.indexOf("**", i + 2)
                    if (close > i + 2) {
                        val inner = noCode.substring(i + 2, close).replace("*", "")
                        val start = builder.length
                        builder.append(inner)
                        if (builder.length > start) {
                            builder.setSpan(StyleSpan(Typeface.BOLD), start, builder.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                        }
                        i = close + 2
                    } else {
                        i += 2 // drop unclosed **
                    }
                }
                noCode.startsWith("__", i) -> {
                    val close = noCode.indexOf("__", i + 2)
                    if (close > i + 2) {
                        val inner = noCode.substring(i + 2, close).replace("*", "")
                        val start = builder.length
                        builder.append(inner)
                        if (builder.length > start) {
                            builder.setSpan(StyleSpan(Typeface.BOLD), start, builder.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                        }
                        i = close + 2
                    } else {
                        builder.append("__")
                        i += 2
                    }
                }
                noCode[i] == '*' -> {
                    val close = noCode.indexOf('*', i + 1)
                    if (close > i + 1 && noCode[i + 1] != ' ') {
                        val inner = noCode.substring(i + 1, close)
                        val start = builder.length
                        builder.append(inner)
                        if (builder.length > start) {
                            builder.setSpan(StyleSpan(Typeface.ITALIC), start, builder.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                        }
                        i = close + 1
                    } else {
                        i += 1 // drop stray *
                    }
                }
                else -> {
                    builder.append(noCode[i])
                    i += 1
                }
            }
        }
    }
}
