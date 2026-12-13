package app.rakho

import app.rakho.domain.edit.EditResult
import app.rakho.domain.edit.IdGenerator
import app.rakho.domain.edit.TimelineEditor
import app.rakho.domain.model.Clip
import app.rakho.domain.model.ClipId
import app.rakho.domain.model.SourceId
import app.rakho.domain.model.SourceInfo
import app.rakho.domain.model.Timeline
import app.rakho.domain.time.FrameRate
import app.rakho.ui.editor.TrimSelection
import com.google.common.truth.Truth.assertThat
import org.junit.Assert.assertThrows
import org.junit.Test

class TrimSelectionTest {
    private val rate = FrameRate(30, 1)

    @Test
    fun `starts from the clip as it is on the timeline`() {
        val clip = Clip(ClipId("c"), SourceId("s"), sourceStartUs = 1_000_000, frames = 90)
        val sel = TrimSelection.of(clip, rate, sourceDurationUs = 10_000_000)
        assertThat(sel).isEqualTo(TrimSelection(30, 120, 300))
        assertThat(sel.length).isEqualTo(90)
    }

    @Test
    fun `a clip running past a short probe still opens`() {
        // Probed duration can round below the clip's last frame; the view must not reject it.
        val clip = Clip(ClipId("c"), SourceId("s"), 0, frames = 301)
        val sel = TrimSelection.of(clip, rate, sourceDurationUs = 10_000_000)
        assertThat(sel.sourceFrames).isEqualTo(301)
    }

    @Test
    fun `handles cannot cross, empty the range or leave the source`() {
        val sel = TrimSelection(30, 120, 300)
        assertThat(sel.withStart(500).start).isEqualTo(119)
        assertThat(sel.withStart(-5).start).isEqualTo(0)
        assertThat(sel.withEnd(10).end).isEqualTo(31)
        assertThat(sel.withEnd(999).end).isEqualTo(300)
        assertThat(sel.withStart(60).length).isEqualTo(60)
    }

    @Test
    fun `invalid ranges are refused`() {
        assertThrows(IllegalArgumentException::class.java) { TrimSelection(5, 5, 10) }
        assertThrows(IllegalArgumentException::class.java) { TrimSelection(0, 11, 10) }
        assertThrows(IllegalArgumentException::class.java) { TrimSelection(-1, 3, 10) }
        assertThrows(IllegalArgumentException::class.java) { TrimSelection(0, 0, 0) }
    }

    @Test
    fun `filmstrip positions map to frames and back`() {
        val sel = TrimSelection(0, 300, 300)
        assertThat(sel.fraction(150)).isEqualTo(0.5f)
        assertThat(sel.frameAt(0.5f)).isEqualTo(150)
        assertThat(sel.frameAt(-1f)).isEqualTo(0)
        assertThat(sel.frameAt(2f)).isEqualTo(300)
    }

    @Test
    fun `the edit it produces is accepted by the domain, even at the very end of the source`() {
        // 29.97 fps: frame start times are rounded up, so start + length can overshoot by 1 µs.
        val ntsc = FrameRate(30000, 1001)
        val durationUs = ntsc.startUs(300)
        val info = SourceInfo(SourceId("s"), durationUs)
        val timeline = Timeline(rate = ntsc, clips = listOf(Clip(ClipId("c"), SourceId("s"), 0, 300)))
        val editor = TimelineEditor({ info }, IdGenerator { "x" })
        for (start in 0L until 300L) {
            val (startUs, frames) = TrimSelection(start, 300, 300).toEdit(ntsc, durationUs)
            val result = editor.trim(timeline, ClipId("c"), startUs, frames)
            assertThat(result).isInstanceOf(EditResult.Applied::class.java)
            assertThat(frames).isAtLeast(299 - start)
        }
    }

    @Test
    fun `a whole-frame edit keeps its length`() {
        assertThat(TrimSelection(30, 120, 300).toEdit(rate, 10_000_000)).isEqualTo(1_000_000L to 90L)
    }
}
