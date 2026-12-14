package app.rakho.domain.layout

import app.rakho.domain.time.FrameRange
import kotlin.math.ceil
import kotlin.math.floor

/**
 * Where frames sit on the editor's timeline (issue #36). The timeline scrolls under a fixed
 * centre playhead: scrolled by `offsetOf(frame)` units, [frame] is under the playhead. Units are
 * whatever the UI draws in (dp); one frame is [unitsPerFrame] wide.
 */
data class TimelineScale(val unitsPerFrame: Float) {
    init {
        require(unitsPerFrame > 0f) { "a frame must have a width" }
    }

    fun offsetOf(frame: Long): Float = frame * unitsPerFrame

    /** The frame under the centre playhead at scroll [offset], within a timeline of [durationFrames]. */
    fun frameAt(offset: Float, durationFrames: Long): Long {
        if (durationFrames <= 0) return 0
        return floor(offset / unitsPerFrame).toLong().coerceIn(0, durationFrames - 1)
    }
}

/** One thumbnail of a clip's filmstrip: how wide it is drawn and which source time it shows. */
data class Tile(val width: Float, val sourceUs: Long)

object Filmstrip {
    /**
     * Tiles covering a clip [clipWidth] units wide, each [tileWidth] wide with the last one cut
     * short, each showing the source time under its centre. The clip plays [durationUs] of its
     * source from [sourceStartUs]. Times snap down to [snapUs] so nearby tiles, splits of one
     * clip and repeated layouts ask for the same frames and hit the thumbnail cache.
     */
    fun tiles(clipWidth: Float, tileWidth: Float, sourceStartUs: Long, durationUs: Long, snapUs: Long = SNAP_US): List<Tile> {
        require(tileWidth > 0f && snapUs > 0) { "tiles need a width and a snap" }
        if (clipWidth <= 0f || durationUs <= 0) return emptyList()
        val count = ceil(clipWidth / tileWidth).toInt()
        return List(count) { i ->
            val left = i * tileWidth
            val width = minOf(tileWidth, clipWidth - left)
            val centre = (left + width / 2) / clipWidth
            val at = sourceStartUs + (durationUs * centre).toLong().coerceAtMost(durationUs - 1)
            Tile(width, at / snapUs * snapUs)
        }
    }

    const val SNAP_US = 250_000L
}

/** Dragging a clip to a new place on the timeline (issue #70). */
object Reorder {
    /**
     * Where the clip at [from] lands when dragged by [dx]: after every other clip whose centre
     * its own centre has passed. [widths] are the clips' drawn widths, in timeline order.
     */
    fun target(widths: List<Float>, from: Int, dx: Float): Int {
        require(from in widths.indices) { "no clip $from" }
        var start = 0f
        val centres = widths.map { w -> (start + w / 2).also { start += w } }
        val moved = centres[from] + dx
        return centres.indices.count { it != from && centres[it] < moved }
    }

    /**
     * How far the clip at [index] slides aside while the clip at [from] is held over [target]:
     * the clips it passed move back into its place, by its width.
     */
    fun shift(index: Int, from: Int, target: Int, draggedWidth: Float): Float = when {
        from < target && index in (from + 1)..target -> -draggedWidth
        target < from && index in target until from -> draggedWidth
        else -> 0f
    }
}

/** Moving and resizing a caption on the timeline (issue #71). Results stay inside the timeline. */
object CaptionTiming {
    /** The shortest caption a drag or a "Shorter" step can make: a third of a second at 30 fps. */
    const val MIN_FRAMES = 10L

    /** The caption slid by [delta] frames, kept whole inside [0, duration). */
    fun move(range: FrameRange, delta: Long, duration: Long): FrameRange {
        val start = (range.start + delta).coerceIn(0, (duration - range.length).coerceAtLeast(0))
        return FrameRange(start, (start + range.length).coerceAtMost(duration))
    }

    /** The caption's start moved by [delta] frames, never past its end minus [MIN_FRAMES] or before 0. */
    fun moveStart(range: FrameRange, delta: Long): FrameRange {
        val start = (range.start + delta).coerceIn(0, (range.end - MIN_FRAMES).coerceAtLeast(0))
        return FrameRange(start, range.end)
    }

    /** The caption's end moved by [delta] frames, never before its start plus [MIN_FRAMES] or past [duration]. */
    fun moveEnd(range: FrameRange, delta: Long, duration: Long): FrameRange {
        val end = (range.end + delta).coerceIn(minOf(range.start + MIN_FRAMES, duration), duration)
        return FrameRange(range.start, end)
    }

    /** A new caption at [playhead] lasting [frames], shortened to fit, or started earlier near the end. */
    fun at(playhead: Long, frames: Long, duration: Long): FrameRange? {
        if (duration <= 0) return null
        val length = frames.coerceIn(1, duration)
        val start = playhead.coerceIn(0, duration - length)
        return FrameRange(start, start + length)
    }
}
