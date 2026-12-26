package com.sahl.pdf

/**
 * Arabic-aware text normalization and search matching with surrounding snippets.
 * Strips Tashkeel/Tatweel, normalizes Alef variants (أ/إ/آ/ٱ -> ا), ى -> ي, ة -> ه,
 * and lowercases Latin characters while preserving exact character index mapping
 * back to the original PDF text for accurate bounding-box highlights.
 */
object ArabicSearch {

    data class TextMatch(
        val origStart: Int,
        val origEndExclusive: Int,
        val snippet: String,
        val matchStartInSnippet: Int,
        val matchEndInSnippet: Int,
    )

    private fun isIgnoredArabicMark(ch: Char): Boolean {
        val code = ch.code
        return (code in 0x064B..0x065F) ||
            code == 0x0670 ||
            (code in 0x06D6..0x06ED) ||
            code == 0x0640 // Tatweel / Kashida
    }

    private fun normalizeChar(ch: Char): Char = when (ch) {
        '\u0623', '\u0625', '\u0622', '\u0671' -> '\u0627' // أ إ آ ٱ -> ا
        '\u0649' -> '\u064A' // ى -> ي
        '\u0629' -> '\u0647' // ة -> ه
        in '\u0660'..'\u0669' -> ('0'.code + (ch.code - 0x0660)).toChar() // ٠-٩ -> 0-9
        in '\u06F0'..'\u06F9' -> ('0'.code + (ch.code - 0x06F0)).toChar() // ۰-۹ -> 0-9
        else -> ch.lowercaseChar()
    }

    fun normalize(s: String): String {
        if (s.isEmpty()) return ""
        val sb = StringBuilder(s.length)
        for (i in s.indices) {
            val ch = s[i]
            if (!isIgnoredArabicMark(ch)) sb.append(normalizeChar(ch))
        }
        return sb.toString()
    }

    fun findMatches(pageText: String, query: String): List<TextMatch> {
        val nq = normalize(query.trim())
        if (nq.isEmpty() || pageText.isEmpty()) return emptyList()

        val normSb = StringBuilder(pageText.length)
        val origMap = IntArray(pageText.length)
        var normLen = 0
        for (i in pageText.indices) {
            val ch = pageText[i]
            if (isIgnoredArabicMark(ch)) continue
            normSb.append(normalizeChar(ch))
            origMap[normLen++] = i
        }
        val normText = normSb.toString()
        if (normText.length < nq.length) return emptyList()

        val matches = ArrayList<TextMatch>()
        var searchFrom = 0
        while (searchFrom <= normText.length - nq.length) {
            val idx = normText.indexOf(nq, searchFrom)
            if (idx < 0) break
            val origStart = origMap[idx]
            var origEnd = origMap[idx + nq.length - 1] + 1
            while (origEnd < pageText.length && isIgnoredArabicMark(pageText[origEnd])) {
                origEnd++
            }
            val (snip, ms, me) = buildSnippet(pageText, origStart, origEnd)
            matches += TextMatch(origStart, origEnd, snip, ms, me)
            searchFrom = idx + nq.length
        }
        return matches
    }

    private fun buildSnippet(text: String, start: Int, end: Int): Triple<String, Int, Int> {
        val rawFrom = (start - 36).coerceAtLeast(0)
        val rawTo = (end + 48).coerceAtMost(text.length)
        val sb = StringBuilder(rawTo - rawFrom + 4)
        if (rawFrom > 0) sb.append('…')
        var matchStart = -1
        var matchEnd = -1
        for (i in rawFrom until rawTo) {
            if (i == start) matchStart = sb.length
            val ch = text[i]
            sb.append(if (ch == '\n' || ch == '\r' || ch == '\t') ' ' else ch)
            if (i + 1 == end) matchEnd = sb.length
        }
        if (rawTo < text.length) sb.append('…')
        val ms = matchStart.coerceIn(0, sb.length)
        val me = matchEnd.coerceIn(ms, sb.length)
        return Triple(sb.toString(), ms, me)
    }
}
