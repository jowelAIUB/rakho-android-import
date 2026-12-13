package app.rakho.domain.render

import app.rakho.domain.render.FrameSlots.Result
import app.rakho.domain.time.FrameRate
import com.google.common.truth.Truth.assertThat
import org.junit.Test

class FrameSlotsTest {
    private val rate = FrameRate.FPS_30

    private fun placed(r: Result): Result.Placed {
        assertThat(r).isInstanceOf(Result.Placed::class.java)
        return r as Result.Placed
    }

    private fun rejected(r: Result): String {
        assertThat(r).isInstanceOf(Result.Rejected::class.java)
        return (r as Result.Rejected).reason
    }

    @Test
    fun `constant 30 fps maps one picture to each frame`() {
        val pts = LongArray(120) { rate.startUs(it.toLong()) }
        val p = placed(FrameSlots.assign(pts, 120, rate))
        assertThat(p.slots.toList()).isEqualTo((0L until 120L).toList())
        assertThat(p.heldFrames).isEqualTo(0)
    }

    @Test
    fun `a camera that skipped one frame holds the previous picture for one slot`() {
        // The tester's section: 119 pictures across 120 frames (frame 61 never recorded).
        val pts = (0L until 120L).filter { it != 61L }.map { rate.startUs(it) }.toLongArray()
        val p = placed(FrameSlots.assign(pts, 120, rate))
        assertThat(p.heldFrames).isEqualTo(1)
        assertThat(p.slots[60]).isEqualTo(60)
        assertThat(p.slots[61]).isEqualTo(62)
        assertThat(p.slots.last()).isEqualTo(119)
    }

    @Test
    fun `evenly slow footage spreads the held frames across the section`() {
        // 29.5 fps for four seconds: 118 pictures for 120 frames.
        val pts = LongArray(118) { (it * 1_000_000L / 29.5).toLong() }
        val p = placed(FrameSlots.assign(pts, 120, rate))
        assertThat(p.heldFrames).isEqualTo(2)
        assertThat(p.slots.toList()).isInOrder()
        assertThat(p.slots.toSet()).hasSize(118)
    }

    @Test
    fun `29_97 fps footage keeps every picture within a frame of its own time`() {
        val ntsc = FrameRate(30000, 1001)
        val pts = LongArray(119) { ntsc.startUs(it.toLong()) }
        val p = placed(FrameSlots.assign(pts, 120, rate))
        for (k in pts.indices) assertThat(kotlin.math.abs(p.slots[k] - rate.nearestFrame(pts[k]))).isAtMost(1L)
    }

    @Test
    fun `jitter that puts two pictures nearest the same frame moves the later one on`() {
        val pts = longArrayOf(0, 30_000, 45_000, 100_000)
        val p = placed(FrameSlots.assign(pts, 4, rate))
        assertThat(p.slots.toList()).containsExactly(0L, 1L, 2L, 3L).inOrder()
    }

    @Test
    fun `B-frames in decode order get slots in presentation order`() {
        // I P B B: decode order 0, 3, 1, 2 (frames).
        val pts = longArrayOf(rate.startUs(0), rate.startUs(3), rate.startUs(1), rate.startUs(2))
        val p = placed(FrameSlots.assign(pts, 4, rate))
        assertThat(p.slots.toList()).containsExactly(0L, 3L, 1L, 2L).inOrder()
    }

    @Test
    fun `pictures running past the end are pulled back inside`() {
        val pts = longArrayOf(0, rate.startUs(1), rate.startUs(2), rate.startUs(4))
        val p = placed(FrameSlots.assign(pts, 4, rate))
        assertThat(p.slots.toList()).containsExactly(0L, 1L, 2L, 3L).inOrder()
    }

    @Test
    fun `a first picture slightly late still opens the section`() {
        val pts = LongArray(119) { rate.startUs(it + 1L) }
        val p = placed(FrameSlots.assign(pts, 120, rate))
        assertThat(p.slots[0]).isEqualTo(0)
        assertThat(p.heldFrames).isEqualTo(1)
    }

    @Test
    fun `more pictures than frames are refused`() {
        assertThat(rejected(FrameSlots.assign(LongArray(121) { rate.startUs(it.toLong()) }, 120, rate))).isEqualTo("121 pictures for 120 frames")
    }

    @Test
    fun `an empty section is refused`() {
        assertThat(rejected(FrameSlots.assign(LongArray(0), 120, rate))).isEqualTo("no pictures")
    }

    @Test
    fun `two pictures at the same time are refused`() {
        assertThat(rejected(FrameSlots.assign(longArrayOf(0, 33_334, 33_334), 3, rate))).isEqualTo("two pictures at 33334 µs")
    }

    @Test
    fun `pictures before or after the section are refused`() {
        assertThat(rejected(FrameSlots.assign(longArrayOf(-100_000, 0), 4, rate))).contains("before the section")
        assertThat(rejected(FrameSlots.assign(longArrayOf(0, rate.startUs(10)), 4, rate))).contains("after the section")
        // A container rounding a few microseconds below zero is fine.
        placed(FrameSlots.assign(longArrayOf(-5, rate.startUs(1)), 2, rate))
    }

    @Test
    fun `a long stretch without pictures is refused rather than frozen`() {
        val pts = longArrayOf(0, rate.startUs(1), rate.startUs(30))
        assertThat(rejected(FrameSlots.assign(pts, 31, rate))).isEqualTo("no picture for 28 frames after frame 1")
        // The end of the section counts too.
        assertThat(rejected(FrameSlots.assign(longArrayOf(0), 20, rate))).isEqualTo("no picture for 19 frames after frame 0")
    }

    @Test
    fun `pictures crammed together that would move too far are refused`() {
        // 10 pictures in the first 100 ms of a 10-frame section: the last must move 7 frames.
        val pts = LongArray(10) { it * 10_000L }
        assertThat(rejected(FrameSlots.assign(pts, 10, rate))).contains("would move from frame")
    }

    @Test
    fun `placements compare by value`() {
        val a = FrameSlots.assign(longArrayOf(0, rate.startUs(1)), 2, rate)
        val b = FrameSlots.assign(longArrayOf(0, rate.startUs(1)), 2, rate)
        assertThat(a).isEqualTo(b)
        assertThat(a.hashCode()).isEqualTo(b.hashCode())
        assertThat(a).isNotEqualTo(FrameSlots.assign(longArrayOf(0, rate.startUs(2)), 3, rate))
        assertThat(a).isNotEqualTo(Result.Placed(longArrayOf(0, 1), 5))
        assertThat(a.equals("x")).isFalse()
    }
}
