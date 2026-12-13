package app.rakho.media

import android.content.Context
import app.rakho.domain.render.FrameSlots
import app.rakho.domain.time.FrameRate
import java.io.File

/**
 * Where each picture of a rendered section goes on the project's frame grid. The verifier and
 * the assembler both ask this, so a section is written exactly as it was verified.
 */
internal object SectionTiming {
    sealed interface Placement {
        /** [slots] in decode order, as the file stores the pictures. */
        data class Ok(val slots: LongArray, val heldFrames: Long) : Placement
        data class Bad(val reason: String) : Placement
    }

    private const val END = -1L

    fun place(context: Context, file: File, frames: Long, rate: FrameRate): Placement {
        val pts = ArrayList<Long>()
        var firstSync = false
        TrackReader.open(context, file, "video/").use { r ->
            // MediaExtractor reports -1 once the track has no more samples.
            while (!r.ended && r.sampleTimeUs != END) {
                if (pts.isEmpty()) firstSync = r.isSync
                pts += r.sampleTimeUs
                r.advance()
            }
        }
        if (pts.isNotEmpty() && !firstSync) return Placement.Bad("first sample is not a sync sample")
        return when (val r = FrameSlots.assign(pts.toLongArray(), frames, rate)) {
            is FrameSlots.Result.Placed -> Placement.Ok(r.slots, r.heldFrames)
            is FrameSlots.Result.Rejected -> Placement.Bad(r.reason)
        }
    }
}
