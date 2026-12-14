package app.rakho.domain.layout

import com.google.common.truth.Truth.assertThat
import org.junit.Assert.assertThrows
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
}
