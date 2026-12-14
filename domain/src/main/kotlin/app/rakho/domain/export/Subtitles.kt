package app.rakho.domain.export

import app.rakho.domain.model.Caption
import app.rakho.domain.time.FrameRate

/**
 * Subtitle files saved next to an exported video (issue #105). SubRip (.srt) is the format
 * YouTube, Facebook and most players accept as a selectable subtitle track.
 */
object Subtitles {
    /** The captions in [language] (null: the original) as SubRip text, in time order. */
    fun srt(captions: List<Caption>, rate: FrameRate, language: String?): String = buildString {
        var n = 0
        for (c in captions.sortedWith(compareBy({ it.range.start }, { it.range.end }))) {
            val text = c.textIn(language).trim()
            if (text.isEmpty()) continue
            n++
            append(n).append('\n')
            append(time(rate.startUs(c.range.start))).append(" --> ").append(time(rate.startUs(c.range.end))).append('\n')
            append(text.replace("\r\n", "\n")).append("\n\n")
        }
    }

    /** "Dhaka Diaries" + "es" → "Dhaka Diaries.es.srt"; the original is "<name>.srt". Unsafe characters become "_". */
    fun fileName(projectName: String, language: String?): String {
        val base = projectName.replace(Regex("[\\\\/:*?\"<>|\\p{Cntrl}]"), "_").trim().ifEmpty { "Rakho" }.take(MAX_NAME)
        return if (language == null) "$base.srt" else "$base.$language.srt"
    }

    private fun time(us: Long): String {
        val ms = us / 1000
        return "%02d:%02d:%02d,%03d".format(java.util.Locale.ROOT, ms / 3_600_000, ms / 60_000 % 60, ms / 1000 % 60, ms % 1000)
    }

    private const val MAX_NAME = 80
}
