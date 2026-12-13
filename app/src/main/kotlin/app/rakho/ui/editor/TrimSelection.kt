package app.rakho.ui.editor

import app.rakho.domain.model.Clip
import app.rakho.domain.time.FrameRate
import kotlin.math.roundToLong

/**
 * The in and out points being chosen in the trim view, in source frames: [start] inclusive,
 * [end] exclusive. Every change is clamped so the range is never empty and never leaves the
 * source, which are the same rules [app.rakho.domain.edit.TimelineEditor.trim] enforces.
 */
data class TrimSelection(val start: Long, val end: Long, val sourceFrames: Long) {
    init {
        require(sourceFrames >= 1) { "empty source" }
        require(start in 0 until end && end <= sourceFrames) { "bad range $start..$end of $sourceFrames" }
    }

    val length: Long get() = end - start

    fun withStart(frame: Long) = copy(start = frame.coerceIn(0, end - 1))
    fun withEnd(frame: Long) = copy(end = frame.coerceIn(start + 1, sourceFrames))

    /** Position of [frame] along the whole source, 0..1, for drawing the filmstrip. */
    fun fraction(frame: Long): Float = frame.toFloat() / sourceFrames

    /** The frame under [fraction] of the filmstrip's width. */
    fun frameAt(fraction: Float): Long = (fraction.coerceIn(0f, 1f) * sourceFrames).roundToLong()

    /**
     * Source start time and frame count for the domain edit. Frame start times are rounded up to
     * whole microseconds, so at a non-integer rate start + length can overshoot the end of the
     * source by a microsecond: then the range gives up its last frame, or if it is a single frame
     * at the very end, moves back one frame.
     */
    fun toEdit(rate: FrameRate, sourceDurationUs: Long): Pair<Long, Long> {
        var first = start
        var frames = length
        fun fits() = rate.startUs(first) + rate.startUs(frames) <= sourceDurationUs
        while (frames > 1 && !fits()) frames--
        while (first > 0 && !fits()) first--
        return rate.startUs(first) to frames
    }

    companion object {
        /** The selection matching [clip] as it is on the timeline now. */
        fun of(clip: Clip, rate: FrameRate, sourceDurationUs: Long): TrimSelection {
            val first = rate.frameAt(clip.sourceStartUs)
            val sourceFrames = rate.wholeFramesIn(sourceDurationUs).coerceAtLeast(first + clip.frames).coerceAtLeast(1)
            return TrimSelection(first, first + clip.frames.coerceAtLeast(1), sourceFrames)
        }
    }
}
