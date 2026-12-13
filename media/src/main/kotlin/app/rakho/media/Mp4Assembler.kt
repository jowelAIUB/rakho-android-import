package app.rakho.media

import android.content.Context
import android.media.MediaExtractor
import android.media.MediaFormat
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.util.MediaFormatUtil
import androidx.media3.common.util.UnstableApi
import androidx.media3.container.Mp4OrientationData
import androidx.media3.inspector.MediaExtractorCompat
import androidx.media3.muxer.BufferInfo
import androidx.media3.muxer.Mp4Muxer
import androidx.media3.muxer.SeekableMuxerOutput
import app.rakho.domain.time.FrameRate
import java.io.File
import java.io.FileOutputStream
import java.nio.ByteBuffer
import kotlin.math.roundToLong

/** A verified video section and the timeline frames it covers. */
data class SectionFile(val file: File, val startFrame: Long, val frames: Long)

data class AssemblyReport(
    val videoSamples: Int,
    val audioSamples: Int,
    val videoDurationUs: Long,
    val audioEncoderDelaySamples: Int,
)

class AssemblyException(val reason: Reason, message: String) : Exception(message) {
    enum class Reason { CODEC_CONFIG_MISMATCH, MISSING_TRACK, FRAME_MISMATCH, NOT_SYNC_START, GAP }
}

/**
 * Joins verified video sections and one continuously rendered audio track into an MP4 by
 * copying encoded samples; nothing is decoded or re-encoded and file bytes are never
 * appended. Media3's own extractor and muxer are used instead of the platform
 * MediaExtractor/MediaMuxer so behaviour does not depend on the vendor build and the
 * assembly can be tested on the JVM with real files.
 *
 * Timing rules, each confirmed against the Media3 1.11 sources:
 * - Every video sample is placed on a project frame by [SectionTiming] and given the timestamp
 *   of that frame on the project clock, so rounding in each section's timescale cannot
 *   accumulate. A frame the camera never recorded shows the previous picture a little longer.
 * - Media3's MP4 parser reports AAC priming as `encoderDelay` and leaves timestamps
 *   unshifted, while Mp4Muxer only writes a priming edit list for negative timestamps. Audio
 *   samples are therefore shifted back by the encoder delay.
 * - End-of-stream samples set the exact duration of the last sample of each track.
 */
@OptIn(UnstableApi::class)
class Mp4Assembler(private val context: Context) {

    fun assemble(sections: List<SectionFile>, audio: File, rate: FrameRate, totalFrames: Long, output: File): AssemblyReport =
        assemble(sections, audio, rate, totalFrames, output, correctPriming = true)

    /** Test-only control: the same join without the priming shift, to prove the verifier catches it. */
    internal fun assembleWithoutPrimingCorrection(sections: List<SectionFile>, audio: File, rate: FrameRate, totalFrames: Long, output: File) =
        assemble(sections, audio, rate, totalFrames, output, correctPriming = false)

    private fun assemble(sections: List<SectionFile>, audio: File, rate: FrameRate, totalFrames: Long, output: File, correctPriming: Boolean): AssemblyReport {
        require(sections.isNotEmpty()) { "no sections" }
        var expected = 0L
        for (s in sections) {
            if (s.startFrame != expected) throw AssemblyException(AssemblyException.Reason.GAP, "section at ${s.startFrame} expected at $expected")
            expected += s.frames
        }
        if (expected != totalFrames) throw AssemblyException(AssemblyException.Reason.GAP, "sections cover $expected of $totalFrames frames")

        val audioReader = TrackReader.open(context, audio, "audio/")
        val videoFormat = TrackReader.open(context, sections.first().file, "video/").use { it.format }
        // Separate buffers: audio is drained between reading and writing each video sample.
        val buffer = ByteBuffer.allocateDirect(MAX_SAMPLE_BYTES)
        val audioBuffer = ByteBuffer.allocateDirect(MAX_AUDIO_SAMPLE_BYTES)
        var videoSamples = 0
        var audioSamples = 0
        val endUs = rate.startUs(totalFrames)
        val delayUs = if (!correctPriming) 0L else (audioReader.encoderDelay * C.MICROS_PER_SECOND.toDouble() / audioReader.format.sampleRate).roundToLong()

        run {
            // The muxer owns and closes the stream; durability is enforced afterwards by syncFile.
            // Batching off (also the default): each sample is written before writeSampleData
            // returns, so buffers may be reused. With batching on they could not be.
            val muxer = Mp4Muxer.Builder(SeekableMuxerOutput.of(FileOutputStream(output)))
                .setSampleBatchingEnabled(false)
                .build()
            try {
                // Sections encoded rotated (issue #47) carry a quarter-turn tag; the joined file must too.
                if (videoFormat.rotationDegrees != 0) muxer.addMetadataEntry(Mp4OrientationData(videoFormat.rotationDegrees))
                val videoTrack = muxer.addTrack(videoFormat)
                val audioTrack = muxer.addTrack(audioReader.format.buildUpon().setEncoderDelay(0).setEncoderPadding(0).build())
                for (section in sections) {
                    TrackReader.open(context, section.file, "video/").use { reader ->
                        if (!sameConfig(reader.format, videoFormat)) {
                            throw AssemblyException(AssemblyException.Reason.CODEC_CONFIG_MISMATCH, "${section.file.name} uses a different codec configuration")
                        }
                        if (!reader.isSync) {
                            throw AssemblyException(AssemblyException.Reason.NOT_SYNC_START, "${section.file.name} does not start with a sync sample")
                        }
                        // The same placement the verifier accepted: variable-rate camera footage may
                        // hold a picture over two frames; the section's length never changes.
                        val slots = when (val p = SectionTiming.place(context, section.file, section.frames, rate)) {
                            is SectionTiming.Placement.Ok -> p.slots
                            is SectionTiming.Placement.Bad -> throw AssemblyException(AssemblyException.Reason.FRAME_MISMATCH, "${section.file.name}: ${p.reason}")
                        }
                        var k = 0
                        while (true) {
                            val size = reader.read(buffer)
                            if (size < 0) break
                            val pts = rate.startUs(section.startFrame + slots[k++])
                            // Interleave: write audio up to this point of the timeline first.
                            audioSamples += drainAudio(audioReader, muxer, audioTrack, audioBuffer, untilUs = pts, delayUs = delayUs)
                            muxer.writeSampleData(videoTrack, buffer, BufferInfo(pts, size, if (reader.isSync) C.BUFFER_FLAG_KEY_FRAME else 0))
                            videoSamples++
                            reader.advance()
                        }
                    }
                }
                audioSamples += drainAudio(audioReader, muxer, audioTrack, audioBuffer, untilUs = Long.MAX_VALUE, delayUs = delayUs)
                muxer.writeSampleData(videoTrack, EMPTY, BufferInfo(endUs, 0, C.BUFFER_FLAG_END_OF_STREAM))
                muxer.writeSampleData(audioTrack, EMPTY, BufferInfo(endUs, 0, C.BUFFER_FLAG_END_OF_STREAM))
            } finally {
                audioReader.close()
                muxer.close()
            }
        }
        syncFile(output)
        return AssemblyReport(videoSamples, audioSamples, endUs, audioReader.encoderDelay)
    }

    private fun drainAudio(reader: TrackReader, muxer: Mp4Muxer, track: Int, buffer: ByteBuffer, untilUs: Long, delayUs: Long): Int {
        var n = 0
        while (!reader.ended && reader.sampleTimeUs - delayUs <= untilUs) {
            val size = reader.read(buffer)
            if (size < 0) break
            muxer.writeSampleData(track, buffer, BufferInfo(reader.sampleTimeUs - delayUs, size, C.BUFFER_FLAG_KEY_FRAME))
            reader.advance()
            n++
        }
        return n
    }

    private fun sameConfig(a: Format, b: Format): Boolean =
        a.sampleMimeType == b.sampleMimeType && a.width == b.width && a.height == b.height && a.rotationDegrees == b.rotationDegrees &&
            a.initializationData.size == b.initializationData.size &&
            a.initializationData.indices.all { a.initializationData[it].contentEquals(b.initializationData[it]) }

    companion object {
        private const val MAX_SAMPLE_BYTES = 8 * 1024 * 1024
        private const val MAX_AUDIO_SAMPLE_BYTES = 64 * 1024
        private val EMPTY: ByteBuffer = ByteBuffer.allocateDirect(0)

    }
}

/** Reads one track of a file in decode order. */
@OptIn(UnstableApi::class)
internal class TrackReader private constructor(private val extractor: MediaExtractorCompat, mediaFormat: MediaFormat) : AutoCloseable {
    val format: Format = MediaFormatUtil.createFormatFromMediaFormat(mediaFormat)

    /** Priming samples the container's edit list asks players to skip. */
    val encoderDelay: Int = if (mediaFormat.containsKey(ENCODER_DELAY)) mediaFormat.getInteger(ENCODER_DELAY) else 0

    var ended = false
        private set
    val sampleTimeUs: Long get() = extractor.sampleTime
    val isSync: Boolean get() = extractor.sampleFlags and MediaExtractor.SAMPLE_FLAG_SYNC != 0

    /** Copies the current sample into [buffer] (positioned at 0) and returns its size, or -1 at the end. */
    fun read(buffer: ByteBuffer): Int {
        buffer.clear()
        val size = extractor.readSampleData(buffer, 0)
        if (size < 0) {
            ended = true
            return -1
        }
        buffer.position(0).limit(size)
        return size
    }

    fun advance() {
        if (!extractor.advance()) ended = true
    }

    override fun close() = extractor.release()

    companion object {
        /**
         * MediaFormat.KEY_ENCODER_DELAY's value. The constant is API 30, but the key is a plain
         * string that MediaExtractorCompat sets on every release, including API 29.
         */
        private const val ENCODER_DELAY = "encoder-delay"

        fun open(context: Context, file: File, mimePrefix: String): TrackReader {
            val extractor = MediaExtractorCompat(context)
            extractor.setDataSource(file.absolutePath)
            for (i in 0 until extractor.trackCount) {
                val f = extractor.getTrackFormat(i)
                if (f.getString(MediaFormat.KEY_MIME)?.startsWith(mimePrefix) == true) {
                    extractor.selectTrack(i)
                    return TrackReader(extractor, f)
                }
            }
            extractor.release()
            throw AssemblyException(AssemblyException.Reason.MISSING_TRACK, "${file.name} has no ${mimePrefix.trimEnd('/')} track")
        }
    }
}
