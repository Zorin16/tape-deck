package app.tapedeck.core

/**
 * Minimal TTML (Apple Music timed-text) reader.
 *
 * Apple-style lyrics arrive as TTML with per-word/syllable <span> timings.
 * Players on Android mostly understand LRC, so we convert:
 *  - word timings  -> enhanced LRC:  [01:23.45] <01:23.45>word <01:23.80>word
 *  - line timings  -> plain LRC:     [01:23.45] whole line
 * The original TTML is kept in the log/player layer, never thrown away.
 */
object Ttml {

    data class Word(val startMs: Long, val text: String)
    data class Line(val startMs: Long, val endMs: Long, val words: List<Word>, val text: String)

    private val pRegex = Regex(
        "<p\\b[^>]*\\bbegin=\"([^\"]+)\"[^>]*?(?:\\bend=\"([^\"]+)\")?[^>]*>(.*?)</p>",
        setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE),
    )
    private val spanRegex = Regex(
        "<span\\b[^>]*\\bbegin=\"([^\"]+)\"[^>]*>(.*?)</span>",
        setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE),
    )
    private val tagRegex = Regex("<[^>]+>")

    /** "1:23.456", "01:23.45", "23.4s" -> milliseconds. */
    fun parseTime(value: String): Long {
        val v = value.trim()
        if (v.endsWith("s")) {
            return ((v.dropLast(1).toDoubleOrNull() ?: 0.0) * 1000).toLong()
        }
        val parts = v.split(":")
        return try {
            when (parts.size) {
                3 -> ((parts[0].toLong() * 3600 + parts[1].toLong() * 60) * 1000 +
                    (parts[2].toDouble() * 1000).toLong())
                2 -> (parts[0].toLong() * 60 * 1000 + (parts[1].toDouble() * 1000).toLong())
                else -> (v.toDouble() * 1000).toLong()
            }
        } catch (e: Exception) {
            0L
        }
    }

    private fun cleanText(raw: String): String =
        raw.replace(tagRegex, "")
            .replace("&amp;", "&")
            .replace("&lt;", "<")
            .replace("&gt;", ">")
            .replace("&quot;", "\"")
            .replace("&apos;", "'")
            .replace(Regex("\\s+"), " ")
            .trim()

    fun parse(ttml: String): List<Line> {
        val lines = mutableListOf<Line>()
        for (match in pRegex.findAll(ttml)) {
            val begin = parseTime(match.groupValues[1])
            val end = match.groupValues[2].takeIf { it.isNotBlank() }
                ?.let { parseTime(it) } ?: (begin + 4000)
            val inner = match.groupValues[3]
            val words = spanRegex.findAll(inner).map { span ->
                Word(parseTime(span.groupValues[1]), cleanText(span.groupValues[2]))
            }.filter { it.text.isNotBlank() }.toList()
            val text = if (words.isNotEmpty()) {
                words.joinToString(" ") { it.text }
            } else {
                cleanText(inner)
            }
            if (text.isNotBlank()) lines += Line(begin, end, words, text)
        }
        return lines.sortedBy { it.startMs }
    }

    fun hasWordTiming(lines: List<Line>): Boolean =
        lines.any { it.words.size > 1 }

    private fun stamp(ms: Long): String {
        val totalSeconds = ms / 1000
        val minutes = totalSeconds / 60
        val seconds = totalSeconds % 60
        val centis = (ms % 1000) / 10
        return "%02d:%02d.%02d".format(minutes, seconds, centis)
    }

    /** Enhanced LRC with <mm:ss.xx> word stamps; falls back per-line. */
    fun toEnhancedLrc(lines: List<Line>): String =
        lines.joinToString("\n") { line ->
            if (line.words.size > 1) {
                val words = line.words.joinToString(" ") { "<${stamp(it.startMs)}>${it.text}" }
                "[${stamp(line.startMs)}] $words"
            } else {
                "[${stamp(line.startMs)}] ${line.text}"
            }
        }

    fun toLineLrc(lines: List<Line>): String =
        lines.joinToString("\n") { "[${stamp(it.startMs)}] ${it.text}" }

    fun toPlain(lines: List<Line>): String =
        lines.joinToString("\n") { it.text }
}

/** Parses embedded LRC/enhanced-LRC back for the player screen. */
object Lrc {
    data class TimedLine(val startMs: Long, val text: String, val words: List<Ttml.Word>)

    private val lineRegex = Regex("^\\[(\\d+):(\\d+(?:\\.\\d+)?)](.*)$")
    private val wordRegex = Regex("<(\\d+):(\\d+(?:\\.\\d+)?)>([^<]*)")

    fun parse(text: String): List<TimedLine> {
        val out = mutableListOf<TimedLine>()
        for (raw in text.lineSequence()) {
            val match = lineRegex.find(raw.trim()) ?: continue
            val start = match.groupValues[1].toLong() * 60_000 +
                (match.groupValues[2].toDouble() * 1000).toLong()
            val body = match.groupValues[3].trim()
            val words = wordRegex.findAll(body).map { w ->
                Ttml.Word(
                    w.groupValues[1].toLong() * 60_000 +
                        (w.groupValues[2].toDouble() * 1000).toLong(),
                    w.groupValues[3].trim(),
                )
            }.filter { it.text.isNotBlank() }.toList()
            val plain = body.replace(wordRegex, "$3").replace(Regex("\\s+"), " ").trim()
                .ifBlank { words.joinToString(" ") { it.text } }
            if (plain.isNotBlank()) out += TimedLine(start, plain, words)
        }
        return out.sortedBy { it.startMs }
    }
}
