package app.telecloud.cloud

/**
 * One subtitle cue. [text] may contain newlines for multi-line cues.
 * Times are milliseconds from the start of the video.
 */
data class SubtitleCue(
    val startMs: Long,
    val endMs: Long,
    val text: String
)

/** A parsed subtitle file: its display [name] and cues sorted by start time. */
data class SubtitleTrack(
    val name: String,
    val cues: List<SubtitleCue>
)

/**
 * Pure Kotlin subtitle parsing for .srt, .vtt and .ass/.ssa files.
 * No Android dependencies, so it is unit testable on the JVM.
 *
 * Formatting is stripped to plain text: HTML style tags in SRT/VTT and
 * override blocks such as {\an8} in ASS are removed, and ASS line breaks
 * (\N, \n) become real newlines. Cue positioning and styling from the
 * file are not kept; the player applies its own text size and
 * background box settings.
 */
object SubtitleParser {

    /** Extensions the subtitle file picker accepts. */
    val supportedExtensions: List<String> = listOf("srt", "vtt", "ass", "ssa")

    fun isSupportedFileName(fileName: String): Boolean =
        fileName.substringAfterLast('.', "").lowercase() in supportedExtensions

    /**
     * Parse [content] as a subtitle file named [fileName]. The format is
     * picked from the extension first, then from the content itself, so a
     * misnamed file still parses when its content is recognisable.
     * Returns cues sorted by start time; unparseable content gives an
     * empty list rather than throwing.
     */
    fun parse(content: String, fileName: String = ""): List<SubtitleCue> {
        val text = content.removePrefix("\uFEFF")
        val cues = when (fileName.substringAfterLast('.', "").lowercase()) {
            "srt" -> parseSrt(text)
            "vtt" -> parseVtt(text)
            "ass", "ssa" -> parseAss(text)
            else -> when {
                text.trimStart().startsWith("WEBVTT") -> parseVtt(text)
                text.contains("[Events]") && text.contains("Dialogue:") -> parseAss(text)
                else -> parseSrt(text)
            }
        }
        return cues
            .filter { it.endMs > it.startMs && it.text.isNotBlank() }
            .sortedBy { it.startMs }
    }

    /**
     * The cue to show at [positionMs], or null when no cue covers that
     * moment. When cues overlap, the one that started most recently wins.
     */
    fun cueAt(cues: List<SubtitleCue>, positionMs: Long): SubtitleCue? {
        if (cues.isEmpty() || positionMs < 0L) return null
        // Binary search for the last cue that starts at or before positionMs.
        var low = 0
        var high = cues.lastIndex
        var candidate = -1
        while (low <= high) {
            val mid = (low + high) / 2
            if (cues[mid].startMs <= positionMs) {
                candidate = mid
                low = mid + 1
            } else {
                high = mid - 1
            }
        }
        if (candidate < 0) return null
        // Walk back over overlapping cues that may still be on screen.
        var i = candidate
        while (i >= 0) {
            val cue = cues[i]
            if (positionMs < cue.endMs) return cue
            // Earlier cues end no later than a cue that started earlier and
            // already finished only if durations are sane; stop once starts
            // are far behind to keep this bounded on huge files.
            if (candidate - i > 64) break
            i--
        }
        return null
    }

    // ---- SRT ----

    fun parseSrt(content: String): List<SubtitleCue> {
        val cues = mutableListOf<SubtitleCue>()
        for (block in splitBlocks(content)) {
            val lines = block.lines().map { it.trim() }.filter { it.isNotEmpty() }
            if (lines.isEmpty()) continue
            val timingIndex = lines.indexOfFirst { it.contains("-->") }
            if (timingIndex < 0) continue
            val times = parseTimingLine(lines[timingIndex]) ?: continue
            val text = cleanMarkup(lines.drop(timingIndex + 1).joinToString("\n"))
            if (text.isNotBlank()) cues += SubtitleCue(times.first, times.second, text)
        }
        return cues
    }

    // ---- WebVTT ----

    fun parseVtt(content: String): List<SubtitleCue> {
        val cues = mutableListOf<SubtitleCue>()
        for (block in splitBlocks(content)) {
            val lines = block.lines().map { it.trim() }.filter { it.isNotEmpty() }
            if (lines.isEmpty()) continue
            val first = lines.first()
            // Header and non-cue blocks.
            if (first.startsWith("WEBVTT") || first.startsWith("NOTE") ||
                first == "STYLE" || first == "REGION"
            ) {
                continue
            }
            val timingIndex = lines.indexOfFirst { it.contains("-->") }
            if (timingIndex < 0) continue
            val times = parseTimingLine(lines[timingIndex]) ?: continue
            val text = cleanMarkup(lines.drop(timingIndex + 1).joinToString("\n"))
            if (text.isNotBlank()) cues += SubtitleCue(times.first, times.second, text)
        }
        return cues
    }

    // ---- ASS / SSA ----

    fun parseAss(content: String): List<SubtitleCue> {
        val cues = mutableListOf<SubtitleCue>()
        var inEvents = false
        // Default ASS event column order, replaced by the Format line.
        var columns = listOf(
            "Layer", "Start", "End", "Style", "Name",
            "MarginL", "MarginR", "MarginV", "Effect", "Text"
        )
        for (rawLine in content.lines()) {
            val line = rawLine.trim()
            when {
                line.startsWith("[") && line.endsWith("]") -> {
                    inEvents = line.equals("[Events]", ignoreCase = true)
                }
                !inEvents -> Unit
                line.startsWith("Format:", ignoreCase = true) -> {
                    columns = line.substringAfter(':').split(',')
                        .map { it.trim() }
                }
                line.startsWith("Dialogue:", ignoreCase = true) -> {
                    val body = line.substringAfter(':').trimStart()
                    // Text is the last column and may itself contain commas,
                    // so split into at most columns.size parts.
                    val parts = body.split(",", limit = columns.size)
                    if (parts.size < columns.size) continue
                    val byColumn = columns.zip(parts).toMap()
                    val start = parseAssTime(byColumn["Start"]) ?: continue
                    val end = parseAssTime(byColumn["End"]) ?: continue
                    val text = cleanAssText(byColumn["Text"].orEmpty())
                    if (text.isNotBlank()) cues += SubtitleCue(start, end, text)
                }
                else -> Unit
            }
        }
        return cues
    }

    // ---- Helpers ----

    private fun splitBlocks(content: String): List<String> =
        content.replace("\r\n", "\n").replace('\r', '\n')
            .split(Regex("\n[ \t]*\n"))

    /** "00:01:02,500 --> 00:01:05,000" plus optional cue settings after the end time. */
    private fun parseTimingLine(line: String): Pair<Long, Long>? {
        val sides = line.split("-->")
        if (sides.size != 2) return null
        val start = parseClockTime(sides[0].trim()) ?: return null
        // VTT cue settings (position, align, ...) follow the end time.
        val endToken = sides[1].trim().split(Regex("\\s+")).firstOrNull() ?: return null
        val end = parseClockTime(endToken) ?: return null
        return start to end
    }

    /**
     * SRT/VTT clock time: HH:MM:SS,mmm or MM:SS.mmm. The fractional part
     * may have 1 to 3 digits and is scaled to milliseconds.
     */
    private fun parseClockTime(value: String): Long? {
        val mainAndFraction = value.trim().split('.', ',')
        if (mainAndFraction.size > 2) return null
        val parts = mainAndFraction[0].split(':')
        if (parts.size !in 2..3) return null
        val numbers = parts.map { it.toLongOrNull() ?: return null }
        val hours = if (numbers.size == 3) numbers[0] else 0L
        val minutes = if (numbers.size == 3) numbers[1] else numbers[0]
        val seconds = numbers.last()
        if (minutes !in 0..59 || seconds !in 0..59) return null
        val fraction = if (mainAndFraction.size == 2) {
            val digits = mainAndFraction[1].takeWhile { it.isDigit() }
            if (digits.isEmpty()) return null
            digits.padEnd(3, '0').take(3).toLong()
        } else {
            0L
        }
        return ((hours * 60 + minutes) * 60 + seconds) * 1000 + fraction
    }

    /** ASS clock time: H:MM:SS.cc with centiseconds (some files use .mmm). */
    private fun parseAssTime(value: String?): Long? {
        val trimmed = value?.trim().orEmpty()
        if (trimmed.isEmpty()) return null
        val mainAndFraction = trimmed.split('.')
        if (mainAndFraction.size > 2) return null
        val parts = mainAndFraction[0].split(':')
        if (parts.size != 3) return null
        val numbers = parts.map { it.toLongOrNull() ?: return null }
        val (hours, minutes, seconds) = numbers
        if (minutes !in 0..59 || seconds !in 0..59) return null
        val fractionMs = if (mainAndFraction.size == 2) {
            val digits = mainAndFraction[1].takeWhile { it.isDigit() }
            if (digits.isEmpty()) return null
            // Two digits are centiseconds, three are milliseconds.
            if (digits.length <= 2) digits.padEnd(2, '0').toLong() * 10
            else digits.take(3).toLong()
        } else {
            0L
        }
        return ((hours * 60 + minutes) * 60 + seconds) * 1000 + fractionMs
    }

    private val htmlTag = Regex("<[^>]*>")
    private val assOverride = Regex("\\{[^}]*\\}")

    /** Strip HTML style tags and decode the common entities. */
    private fun cleanMarkup(text: String): String = text
        .replace(htmlTag, "")
        .replace("&nbsp;", " ")
        .replace("&lt;", "<")
        .replace("&gt;", ">")
        .replace("&quot;", "\"")
        .replace("&#39;", "'")
        .replace("&amp;", "&")
        .lines().joinToString("\n") { it.trim() }
        .trim()

    /** Strip ASS override blocks and turn \N / \n / \h into real characters. */
    private fun cleanAssText(text: String): String = text
        .replace(assOverride, "")
        .replace("\\N", "\n")
        .replace("\\n", "\n")
        .replace("\\h", " ")
        .lines().joinToString("\n") { it.trim() }
        .trim()
}
