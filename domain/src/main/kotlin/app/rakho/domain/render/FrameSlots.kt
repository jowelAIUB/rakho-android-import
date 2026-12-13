package app.rakho.domain.render

import app.rakho.domain.time.FrameRate

/**
 * Places the encoded pictures of one rendered section on the project's frame grid.
 *
 * Phone cameras record at a variable frame rate: in four seconds of "30 fps" video there may be
 * 119 pictures, unevenly spaced. Media3 keeps those source timestamps, so a section cannot be
 * assumed to hold exactly one picture per project frame. Encoded pictures can't be dropped
 * either (later pictures depend on them). Instead each picture, in presentation order, takes the
 * nearest free frame slot; where the camera skipped a frame, the previous picture stays on screen
 * one slot longer, as any player does with camera footage. Section length, and therefore audio
 * sync, stays exact.
 *
 * The section verifier and the assembler both use this, so what is verified is what is written.
 */
object FrameSlots {
    /** How far, in frames, a picture may move from its own time: beyond this, sync would visibly suffer. */
    const val MAX_SHIFT_FRAMES = 4L

    /** The longest run of empty slots, in frames, that may be filled by holding a picture (half a second). */
    const val MAX_GAP_FRAMES = 15L

    sealed interface Result {
        /** [slots] holds the frame slot of each input picture, in the order the pictures were given. */
        data class Placed(val slots: LongArray, val heldFrames: Long) : Result {
            override fun equals(other: Any?) = other is Placed && slots.contentEquals(other.slots) && heldFrames == other.heldFrames
            override fun hashCode() = slots.contentHashCode() * 31 + heldFrames.hashCode()
        }

        data class Rejected(val reason: String) : Result
    }

    /**
     * @param ptsUs presentation time of each picture relative to the section start, in decode
     *   (file) order; B-frames make that differ from presentation order.
     * @param frames the number of project frames the section covers.
     */
    fun assign(ptsUs: LongArray, frames: Long, rate: FrameRate): Result {
        val n = ptsUs.size
        if (n == 0) return Result.Rejected("no pictures")
        if (n > frames) return Result.Rejected("$n pictures for $frames frames")
        val order = ptsUs.indices.sortedBy { ptsUs[it] }
        for (k in 1 until n) {
            if (ptsUs[order[k]] == ptsUs[order[k - 1]]) return Result.Rejected("two pictures at ${ptsUs[order[k]]} µs")
        }
        val nearest = LongArray(n) { k -> rate.nearestFrame(ptsUs[order[k]].coerceAtLeast(0)) }
        if (ptsUs[order[0]] < -rate.startUs(1)) return Result.Rejected("first picture at ${ptsUs[order[0]]} µs, before the section")
        if (nearest[n - 1] >= frames + MAX_SHIFT_FRAMES) return Result.Rejected("picture at ${ptsUs[order[n - 1]]} µs is after the section")

        // Forward: the first picture opens the section; every later one takes its nearest slot
        // or, if that is taken, the next free one. Backward: pull pictures that ran past the end
        // back inside, one slot apart. With n <= frames both passes always succeed.
        val slots = LongArray(n)
        slots[0] = 0
        for (k in 1 until n) slots[k] = maxOf(nearest[k], slots[k - 1] + 1)
        slots[n - 1] = minOf(slots[n - 1], frames - 1)
        for (k in n - 2 downTo 0) slots[k] = minOf(slots[k], slots[k + 1] - 1)

        var held = 0L
        for (k in 0 until n) {
            if (kotlin.math.abs(slots[k] - nearest[k]) > MAX_SHIFT_FRAMES) {
                return Result.Rejected("picture at ${ptsUs[order[k]]} µs would move from frame ${nearest[k]} to ${slots[k]}")
            }
            val gap = (if (k + 1 < n) slots[k + 1] else frames) - slots[k] - 1
            if (gap > MAX_GAP_FRAMES) return Result.Rejected("no picture for $gap frames after frame ${slots[k]}")
            held += gap
        }
        val placed = LongArray(n)
        for (k in 0 until n) placed[order[k]] = slots[k]
        return Result.Placed(placed, held)
    }
}
