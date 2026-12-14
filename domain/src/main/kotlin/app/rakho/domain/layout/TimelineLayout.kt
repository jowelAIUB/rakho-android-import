package app.rakho.domain.layout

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
