package app.rakho.domain.layout

import app.rakho.domain.time.FrameRange
import app.rakho.domain.time.FrameRate

/** A recognised word and when it starts, in milliseconds from the start of the timeline. */
data class TimedWord(val text: String, val startMs: Long)

/** A caption made from speech: its frames and text, ready to add (issue #107). */
data class CaptionDraft(val range: FrameRange, val text: String)

/**
 * Turns recognised words into readable captions (issue #107), following common subtitle
 * guidance: at most two lines of [maxLineChars], shown for [minMs]–[maxMs]. A caption ends at
 * sentence punctuation, at a pause longer than [pauseMs], or when it is full. Each word lasts
 * until the next word starts; the last word of a caption lasts at most [lastWordMs]. Captions
 * never overlap and stay inside the timeline.
 */
object CaptionSegmenter {
    fun segment(
        words: List<TimedWord>,
        rate: FrameRate,
        durationFrames: Long,
        maxLineChars: Int = 42,
        minMs: Long = 1_000,
        maxMs: Long = 6_000,
        pauseMs: Long = 600,
        lastWordMs: Long = 700,
    ): List<CaptionDraft> {
        val clean = words.map { it.copy(text = it.text.trim()) }.filter { it.text.isNotEmpty() }.sortedBy { it.startMs }
        if (clean.isEmpty() || durationFrames <= 0) return emptyList()
        val endMs = rate.startUs(durationFrames) / 1000
        val groups = mutableListOf<MutableList<TimedWord>>()
        var current = mutableListOf<TimedWord>()
        for ((i, w) in clean.withIndex()) {
            if (current.isNotEmpty()) {
                val gap = w.startMs - clean[i - 1].startMs
                val full = lines(current.map { it.text } + w.text, maxLineChars) > 2
                val long = w.startMs - current.first().startMs >= maxMs
                if (gap > pauseMs + estimate(clean[i - 1].text) || full || long) {
                    groups += current
                    current = mutableListOf()
                }
            }
            current += w
            if (endsSentence(w.text)) {
                groups += current
                current = mutableListOf()
            }
        }
        if (current.isNotEmpty()) groups += current

        val drafts = mutableListOf<CaptionDraft>()
        for ((g, group) in groups.withIndex()) {
            val startMs = group.first().startMs
            val nextStart = groups.getOrNull(g + 1)?.first()?.startMs ?: endMs
            val spoken = group.last().startMs + lastWordMs
            val wanted = maxOf(spoken, startMs + minMs)
            val stopMs = minOf(wanted, nextStart, endMs, startMs + maxMs)
            val start = rate.frameAt(startMs * 1000).coerceIn(0, durationFrames - 1)
            val previousEnd = drafts.lastOrNull()?.range?.end ?: 0
            val from = maxOf(start, previousEnd)
            // Words after the end of the video (a recogniser's trailing guess) make no caption.
            if (from >= durationFrames || startMs >= endMs) break
            val to = rate.frameAt(stopMs * 1000).coerceIn(from + 1, durationFrames)
            drafts += CaptionDraft(FrameRange(from, to), wrap(group.map { it.text }, maxLineChars))
        }
        return drafts
    }

    /** Words joined into at most two balanced lines, broken at a space. */
    fun wrap(words: List<String>, maxLineChars: Int): String {
        val text = words.joinToString(" ")
        if (text.length <= maxLineChars || words.size < 2) return text
        // The break that makes the two lines most even.
        val best = (1 until words.size).minBy { k ->
            val a = words.take(k).joinToString(" ").length
            val b = words.drop(k).joinToString(" ").length
            maxOf(a, b) * 1000 + kotlin.math.abs(a - b)
        }
        return words.take(best).joinToString(" ") + "\n" + words.drop(best).joinToString(" ")
    }

    private fun lines(words: List<String>, maxLineChars: Int): Int {
        var lines = 1
        var width = 0
        for (w in words) {
            val add = if (width == 0) w.length else w.length + 1
            if (width + add > maxLineChars && width > 0) { lines++; width = w.length } else width += add
        }
        return lines
    }

    /** About how long a word takes to say, so its own length isn't mistaken for a pause. */
    private fun estimate(word: String): Long = word.length * 60L

    private fun endsSentence(word: String): Boolean = word.last() in ".!?।؟。！？"
}
