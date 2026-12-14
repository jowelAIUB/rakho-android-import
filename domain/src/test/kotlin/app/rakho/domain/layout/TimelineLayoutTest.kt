package app.rakho.domain.layout

import com.google.common.truth.Truth.assertThat
import org.junit.Assert.assertThrows
import app.rakho.domain.time.FrameRange
import org.junit.Test

class TimelineLayoutTest {
    private val scale = TimelineScale(2f)

    @Test
    fun `the scroll offset of a frame puts it under the centre playhead`() {
        assertThat(scale.offsetOf(0)).isEqualTo(0f)
        assertThat(scale.offsetOf(30)).isEqualTo(60f)
        assertThat(scale.frameAt(60f, 100)).isEqualTo(30)
        assertThat(scale.frameAt(61.9f, 100)).isEqualTo(30)
    }

    @Test
    fun `scrubbing past either end stays on the first or last frame`() {
        assertThat(scale.frameAt(-10f, 100)).isEqualTo(0)
        assertThat(scale.frameAt(1_000f, 100)).isEqualTo(99)
        assertThat(scale.frameAt(50f, 0)).isEqualTo(0)
    }

    @Test
    fun `a frame must have a width`() {
        assertThrows(IllegalArgumentException::class.java) { TimelineScale(0f) }
    }

    @Test
    fun `tiles cover the clip and the last one is cut short`() {
        val tiles = Filmstrip.tiles(clipWidth = 100f, tileWidth = 40f, sourceStartUs = 0, durationUs = 10_000_000)
        assertThat(tiles.map { it.width }).containsExactly(40f, 40f, 20f).inOrder()
        // Centres at 20, 60 and 90 of 100 units: 2 s, 6 s and 9 s.
        assertThat(tiles.map { it.sourceUs }).containsExactly(2_000_000L, 6_000_000L, 9_000_000L).inOrder()
    }

    @Test
    fun `tile times start at the clip's cut and snap down to share cached frames`() {
        val tiles = Filmstrip.tiles(clipWidth = 40f, tileWidth = 40f, sourceStartUs = 5_100_000, durationUs = 1_000_000)
        // Centre 5.6 s snaps to 5.5 s.
        assertThat(tiles).containsExactly(Tile(40f, 5_500_000))
    }

    @Test
    fun `an empty clip has no tiles and bad sizes are refused`() {
        assertThat(Filmstrip.tiles(0f, 40f, 0, 1_000_000)).isEmpty()
        assertThat(Filmstrip.tiles(40f, 40f, 0, 0)).isEmpty()
        assertThrows(IllegalArgumentException::class.java) { Filmstrip.tiles(40f, 0f, 0, 1) }
        assertThrows(IllegalArgumentException::class.java) { Filmstrip.tiles(40f, 1f, 0, 1, snapUs = 0) }
    }

    @Test
    fun `a dragged clip lands after the centres it has passed`() {
        val widths = listOf(100f, 50f, 100f)
        assertThat(Reorder.target(widths, 0, 0f)).isEqualTo(0)
        // Clip 0's centre (50) moved past clip 1's centre (125) but not clip 2's (200).
        assertThat(Reorder.target(widths, 0, 80f)).isEqualTo(1)
        assertThat(Reorder.target(widths, 0, 500f)).isEqualTo(2)
        assertThat(Reorder.target(widths, 2, -160f)).isEqualTo(0)
        assertThat(Reorder.target(widths, 1, -30f)).isEqualTo(1)
        assertThrows(IllegalArgumentException::class.java) { Reorder.target(widths, 3, 0f) }
    }

    @Test
    fun `the clips it passed slide into its place`() {
        // Clip 0 (width 100) held over position 2: clips 1 and 2 slide left.
        assertThat((0..3).map { Reorder.shift(it, 0, 2, 100f) }).containsExactly(0f, -100f, -100f, 0f).inOrder()
        // Clip 3 held over position 1: clips 1 and 2 slide right.
        assertThat((0..3).map { Reorder.shift(it, 3, 1, 40f) }).containsExactly(0f, 40f, 40f, 0f).inOrder()
        assertThat((0..2).map { Reorder.shift(it, 1, 1, 40f) }).containsExactly(0f, 0f, 0f).inOrder()
    }

    @Test
    fun `a caption slides whole and stays inside the timeline`() {
        val r = FrameRange(30, 90)
        assertThat(CaptionTiming.move(r, 15, 300)).isEqualTo(FrameRange(45, 105))
        assertThat(CaptionTiming.move(r, -100, 300)).isEqualTo(FrameRange(0, 60))
        assertThat(CaptionTiming.move(r, 1_000, 300)).isEqualTo(FrameRange(240, 300))
        // Longer than the timeline (it shrank under it): clamped to the end.
        assertThat(CaptionTiming.move(FrameRange(0, 90), 5, 60)).isEqualTo(FrameRange(0, 60))
    }

    @Test
    fun `edges resize without crossing or leaving the timeline`() {
        val r = FrameRange(30, 90)
        assertThat(CaptionTiming.moveStart(r, -10)).isEqualTo(FrameRange(20, 90))
        assertThat(CaptionTiming.moveStart(r, -100)).isEqualTo(FrameRange(0, 90))
        assertThat(CaptionTiming.moveStart(r, 100)).isEqualTo(FrameRange(80, 90))
        assertThat(CaptionTiming.moveStart(FrameRange(0, 5), 3)).isEqualTo(FrameRange(0, 5))
        assertThat(CaptionTiming.moveEnd(r, 30, 300)).isEqualTo(FrameRange(30, 120))
        assertThat(CaptionTiming.moveEnd(r, -100, 300)).isEqualTo(FrameRange(30, 40))
        assertThat(CaptionTiming.moveEnd(r, 1_000, 300)).isEqualTo(FrameRange(30, 300))
        assertThat(CaptionTiming.moveEnd(FrameRange(295, 298), -10, 300)).isEqualTo(FrameRange(295, 300))
    }

    @Test
    fun `a new caption starts at the playhead and fits in the timeline`() {
        assertThat(CaptionTiming.at(30, 90, 300)).isEqualTo(FrameRange(30, 120))
        assertThat(CaptionTiming.at(280, 90, 300)).isEqualTo(FrameRange(210, 300))
        assertThat(CaptionTiming.at(0, 90, 40)).isEqualTo(FrameRange(0, 40))
        assertThat(CaptionTiming.at(0, 90, 0)).isNull()
    }
}
